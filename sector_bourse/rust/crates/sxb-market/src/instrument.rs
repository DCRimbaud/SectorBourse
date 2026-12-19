//! 标的规格、结算模式、波动率分类和参与者处理前的市场基准快照。
//! 边界：只拥有市场身份、范围和规范哈希，不生成报价、不成交或持久化。
//! 风险：生命周期、结算模式、tick 预算和规范字段顺序变化会破坏哈希兼容。

use super::{
    error, map_canonical, require_hash_reference, require_lower_identifier,
    require_non_genesis_hash, to_i64, MarketError, MarketErrorCode,
    MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use crate::market_state::{InstrumentAvailability, InstrumentStatus};
use sxb_canonical::CanonicalWriter;
use sxb_types::{Price, Quantity};

const INSTRUMENT_SPEC_DOMAIN: &str = "INSTRUMENT_SPEC_V1";
const MARKET_BASE_DOMAIN: &str = "MARKET_BASE_SNAPSHOT_V1";
const MAX_EVENT_TAGS: usize = 64;

/// 标的 kinds reachable 在阶段 2A 市场 schema。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum InstrumentKind {
    /// Common 权益标的。
    Stock,
    /// 市场 index 标的。
    Index,
}

impl InstrumentKind {
    /// 返回持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Stock => "STOCK",
            Self::Index => "INDEX",
        }
    }
}

/// 当前与未来 schema 版本共享的规范结算模式名称。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum SettlementMode {
    /// 没有附加的合约结算。
    None,
    /// 只执行现金结算。
    CashOnly,
    /// 市场结算先于现金结算。
    MarketThenCash,
}

impl SettlementMode {
    /// 返回持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::None => "NONE",
            Self::CashOnly => "CASH_ONLY",
            Self::MarketThenCash => "MARKET_THEN_CASH",
        }
    }
}

/// 波动率分类已发布带有市场基准快照。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum VolatilityState {
    /// Low 波动率。
    Low,
    /// 正常波动率。
    Normal,
    /// High 波动率。
    High,
    /// Extreme 波动率。
    Extreme,
}

impl VolatilityState {
    /// 返回持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Low => "LOW",
            Self::Normal => "NORMAL",
            Self::High => "HIGH",
            Self::Extreme => "EXTREME",
        }
    }
}

/// 不可变阶段 2A 标的规格带有派生规范哈希。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct InstrumentSpec {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    kind: InstrumentKind,
    code: String,
    lot_size_units: Quantity,
    tick_size: Price,
    expiry_day: Option<u64>,
    settlement_mode: SettlementMode,
    margin_policy_id: String,
    liquidity_policy_id: String,
    display_name_key: String,
    status: InstrumentStatus,
    termination_policy_id: Option<String>,
    instrument_spec_hash: String,
}

impl InstrumentSpec {
    /// 创建一个已校验阶段 2A 标的规格。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        schema_version: u32,
        canonical_encoding_version: u32,
        instrument_id: String,
        kind: InstrumentKind,
        code: String,
        lot_size_units: Quantity,
        tick_size: Price,
        expiry_day: Option<u64>,
        settlement_mode: SettlementMode,
        margin_policy_id: String,
        liquidity_policy_id: String,
        display_name_key: String,
        status: InstrumentStatus,
        termination_policy_id: Option<String>,
    ) -> Result<Self, MarketError> {
        if schema_version != MARKET_SCHEMA_VERSION
            || canonical_encoding_version != MARKET_CANONICAL_ENCODING_VERSION
        {
            return Err(error(
                MarketErrorCode::InvalidVersion,
                "InstrumentSpec schema or canonical encoding version mismatch",
            ));
        }
        if lot_size_units.units() <= 0 {
            return Err(error(
                MarketErrorCode::InvalidState,
                "lotSizeUnits must be positive",
            ));
        }
        if expiry_day.is_some() {
            return Err(error(
                MarketErrorCode::InvalidState,
                "Stage 2A expiryDay must be empty",
            ));
        }
        if settlement_mode != SettlementMode::None {
            return Err(error(
                MarketErrorCode::InvalidState,
                "STOCK and INDEX require settlementMode NONE",
            ));
        }
        if status == InstrumentStatus::LegacyPriceContract {
            return Err(error(
                MarketErrorCode::InvalidState,
                "LEGACY_PRICE_CONTRACT is not reachable in Stage 2A",
            ));
        }
        let termination_policy_id = termination_policy_id
            .map(|value| require_lower_identifier(value, "terminationPolicyId", 96))
            .transpose()?;
        if termination_policy_id
            .as_deref()
            .is_some_and(is_termination_placeholder)
        {
            return Err(error(
                MarketErrorCode::InvalidState,
                "terminationPolicyId must not be a placeholder value",
            ));
        }
        if requires_termination_policy(status) && termination_policy_id.is_none() {
            return Err(error(
                MarketErrorCode::InvalidState,
                "status requires terminationPolicyId",
            ));
        }
        let mut spec = Self {
            schema_version,
            canonical_encoding_version,
            instrument_id: require_lower_identifier(instrument_id, "instrumentId", 64)?,
            kind,
            code: require_code(code)?,
            lot_size_units,
            tick_size,
            expiry_day,
            settlement_mode,
            margin_policy_id: require_lower_identifier(margin_policy_id, "marginPolicyId", 96)?,
            liquidity_policy_id: require_lower_identifier(
                liquidity_policy_id,
                "liquidityPolicyId",
                96,
            )?,
            display_name_key: require_display_name_key(display_name_key)?,
            status,
            termination_policy_id,
            instrument_spec_hash: String::new(),
        };
        spec.instrument_spec_hash = spec.compute_hash()?;
        Ok(spec)
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回规范编码版本。
    #[must_use]
    pub const fn canonical_encoding_version(&self) -> u32 {
        self.canonical_encoding_version
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回标的种类。
    #[must_use]
    pub const fn kind(&self) -> InstrumentKind {
        self.kind
    }

    /// 返回标的代码。
    #[must_use]
    pub fn code(&self) -> &str {
        &self.code
    }

    /// 返回批次 size。
    #[must_use]
    pub const fn lot_size_units(&self) -> Quantity {
        self.lot_size_units
    }

    /// 返回 tick size。
    #[must_use]
    pub const fn tick_size(&self) -> Price {
        self.tick_size
    }

    /// 返回可选 expiry 日。
    #[must_use]
    pub const fn expiry_day(&self) -> Option<u64> {
        self.expiry_day
    }

    /// 返回结算模式。
    #[must_use]
    pub const fn settlement_mode(&self) -> SettlementMode {
        self.settlement_mode
    }

    /// 返回保证金策略身份。
    #[must_use]
    pub fn margin_policy_id(&self) -> &str {
        &self.margin_policy_id
    }

    /// 返回流动性策略身份。
    #[must_use]
    pub fn liquidity_policy_id(&self) -> &str {
        &self.liquidity_policy_id
    }

    /// 返回 display-name resource 键。
    #[must_use]
    pub fn display_name_key(&self) -> &str {
        &self.display_name_key
    }

    /// 返回生命周期状态。
    #[must_use]
    pub const fn status(&self) -> InstrumentStatus {
        self.status
    }

    /// 返回可选终止策略身份。
    #[must_use]
    pub fn termination_policy_id(&self) -> Option<&str> {
        self.termination_policy_id.as_deref()
    }

    /// 返回派生规格哈希。
    #[must_use]
    pub fn instrument_spec_hash(&self) -> &str {
        &self.instrument_spec_hash
    }

    /// 重新计算规范规格哈希。
    pub fn recompute_hash(&self) -> Result<String, MarketError> {
        self.compute_hash()
    }

    fn compute_hash(&self) -> Result<String, MarketError> {
        let mut writer = CanonicalWriter::new(INSTRUMENT_SPEC_DOMAIN).map_err(map_canonical)?;
        writer
            .unsigned_int("schemaVersion", self.schema_version)
            .map_err(map_canonical)?;
        writer
            .unsigned_int("canonicalEncodingVersion", self.canonical_encoding_version)
            .map_err(map_canonical)?;
        tagged_text(&mut writer, "instrumentId", &self.instrument_id)?;
        tagged_text(&mut writer, "kind", self.kind.persisted_name())?;
        tagged_text(&mut writer, "code", &self.code)?;
        writer
            .signed_long("lotSizeUnits", self.lot_size_units.units())
            .map_err(map_canonical)?;
        writer
            .signed_long("tickSize", self.tick_size.raw())
            .map_err(map_canonical)?;
        writer
            .optional_signed_long("expiryDay", self.expiry_day.map(to_i64).transpose()?)
            .map_err(map_canonical)?;
        tagged_text(
            &mut writer,
            "settlementMode",
            self.settlement_mode.persisted_name(),
        )?;
        tagged_text(&mut writer, "marginPolicyId", &self.margin_policy_id)?;
        tagged_text(&mut writer, "liquidityPolicyId", &self.liquidity_policy_id)?;
        tagged_text(&mut writer, "displayNameKey", &self.display_name_key)?;
        tagged_text(&mut writer, "status", self.status.persisted_name())?;
        writer
            .optional_text("terminationPolicyId", self.termination_policy_id.as_deref())
            .map_err(map_canonical)?;
        Ok(writer.finish_hex())
    }
}

/// 先于参与者流动性处理的不可变市场基准快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketBaseSnapshot {
    instrument_id: String,
    instrument_spec_hash: String,
    day_id: u64,
    tick: u64,
    generation_id: String,
    clean_mark: Price,
    volatility_state: VolatilityState,
    event_tags: Vec<String>,
    instrument_availability: InstrumentAvailability,
    previous_market_base_snapshot_hash: String,
    market_base_snapshot_hash: String,
}

impl MarketBaseSnapshot {
    /// 创建一个已校验市场基准快照。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        instrument_id: String,
        instrument_spec_hash: String,
        day_id: u64,
        tick: u64,
        generation_id: String,
        clean_mark: Price,
        volatility_state: VolatilityState,
        event_tags: Vec<String>,
        instrument_availability: InstrumentAvailability,
        previous_market_base_snapshot_hash: String,
    ) -> Result<Self, MarketError> {
        let mut snapshot = Self {
            instrument_id: require_lower_identifier(instrument_id, "instrumentId", 64)?,
            instrument_spec_hash: require_non_genesis_hash(
                instrument_spec_hash,
                "instrumentSpecHash",
            )?,
            day_id,
            tick,
            generation_id: require_generation_id(generation_id)?,
            clean_mark,
            volatility_state,
            event_tags: require_event_tags(event_tags)?,
            instrument_availability,
            previous_market_base_snapshot_hash: require_hash_reference(
                previous_market_base_snapshot_hash,
                "previousMarketBaseSnapshotHash",
            )?,
            market_base_snapshot_hash: String::new(),
        };
        snapshot.market_base_snapshot_hash = snapshot.compute_hash()?;
        Ok(snapshot)
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回来源规格哈希。
    #[must_use]
    pub fn instrument_spec_hash(&self) -> &str {
        &self.instrument_spec_hash
    }

    /// 返回日 身份。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回代身份。
    #[must_use]
    pub fn generation_id(&self) -> &str {
        &self.generation_id
    }

    /// 返回 clean 标记。
    #[must_use]
    pub const fn clean_mark(&self) -> Price {
        self.clean_mark
    }

    /// 返回波动率状态。
    #[must_use]
    pub const fn volatility_state(&self) -> VolatilityState {
        self.volatility_state
    }

    /// 返回事件 tags。
    #[must_use]
    pub fn event_tags(&self) -> &[String] {
        &self.event_tags
    }

    /// 返回标的可用性。
    #[must_use]
    pub const fn instrument_availability(&self) -> InstrumentAvailability {
        self.instrument_availability
    }

    /// 返回先前基准哈希。
    #[must_use]
    pub fn previous_market_base_snapshot_hash(&self) -> &str {
        &self.previous_market_base_snapshot_hash
    }

    /// 返回派生 market-base 哈希。
    #[must_use]
    pub fn market_base_snapshot_hash(&self) -> &str {
        &self.market_base_snapshot_hash
    }

    /// 重新计算 market-base 哈希。
    pub fn recompute_hash(&self) -> Result<String, MarketError> {
        self.compute_hash()
    }

    fn compute_hash(&self) -> Result<String, MarketError> {
        let mut writer = CanonicalWriter::new(MARKET_BASE_DOMAIN).map_err(map_canonical)?;
        tagged_text(&mut writer, "instrumentId", &self.instrument_id)?;
        writer
            .hash_reference("instrumentSpecHash", &self.instrument_spec_hash)
            .map_err(map_canonical)?;
        writer
            .signed_long("dayId", to_i64(self.day_id)?)
            .map_err(map_canonical)?;
        writer
            .signed_long("tick", to_i64(self.tick)?)
            .map_err(map_canonical)?;
        tagged_text(&mut writer, "generationId", &self.generation_id)?;
        writer
            .signed_long("cleanMark", self.clean_mark.raw())
            .map_err(map_canonical)?;
        tagged_text(
            &mut writer,
            "volatilityState",
            self.volatility_state.persisted_name(),
        )?;
        let tags = self
            .event_tags
            .iter()
            .map(String::as_str)
            .collect::<Vec<_>>();
        writer
            .text_list("eventTags", &tags)
            .map_err(map_canonical)?;
        tagged_text(
            &mut writer,
            "instrumentAvailability",
            self.instrument_availability.persisted_name(),
        )?;
        writer
            .hash_reference(
                "previousMarketBaseSnapshotHash",
                &self.previous_market_base_snapshot_hash,
            )
            .map_err(map_canonical)?;
        Ok(writer.finish_hex())
    }
}

fn require_code(value: String) -> Result<String, MarketError> {
    let bytes = value.as_bytes();
    if bytes.is_empty()
        || bytes.len() > 16
        || !bytes[0].is_ascii_uppercase()
        || !bytes[1..].iter().all(|byte| {
            byte.is_ascii_uppercase()
                || byte.is_ascii_digit()
                || matches!(*byte, b'.' | b'_' | b'-')
        })
    {
        return Err(error(
            MarketErrorCode::InvalidIdentifier,
            "code must be a canonical upper-case instrument code",
        ));
    }
    Ok(value)
}

fn require_generation_id(value: String) -> Result<String, MarketError> {
    if value.len() != 10 || !value.bytes().all(|byte| byte.is_ascii_digit()) {
        return Err(error(
            MarketErrorCode::InvalidIdentifier,
            "generationId must be a canonical ten-digit identifier",
        ));
    }
    Ok(value)
}

fn require_display_name_key(value: String) -> Result<String, MarketError> {
    let segments = value.split('.').collect::<Vec<_>>();
    if value.len() > 128
        || segments.len() < 4
        || segments[0] != "sxb"
        || segments.iter().skip(1).any(|segment| {
            segment.is_empty()
                || !segment.as_bytes()[0].is_ascii_lowercase()
                || !segment
                    .bytes()
                    .all(|byte| byte.is_ascii_lowercase() || byte.is_ascii_digit() || byte == b'_')
        })
    {
        return Err(error(
            MarketErrorCode::InvalidIdentifier,
            "displayNameKey must be a canonical sxb resource key",
        ));
    }
    Ok(value)
}

fn require_event_tags(values: Vec<String>) -> Result<Vec<String>, MarketError> {
    if values.len() > MAX_EVENT_TAGS {
        return Err(error(
            MarketErrorCode::InvalidState,
            "eventTags must contain at most 64 entries",
        ));
    }
    let mut previous: Option<String> = None;
    let mut result = Vec::with_capacity(values.len());
    for (index, value) in values.into_iter().enumerate() {
        let bytes = value.as_bytes();
        if bytes.is_empty()
            || bytes.len() > 48
            || !bytes[0].is_ascii_uppercase()
            || !bytes[1..]
                .iter()
                .all(|byte| byte.is_ascii_uppercase() || byte.is_ascii_digit() || *byte == b'_')
        {
            return Err(error(
                MarketErrorCode::InvalidState,
                format!("eventTags[{index}] must be a canonical event tag"),
            ));
        }
        if previous
            .as_deref()
            .is_some_and(|prior| prior >= value.as_str())
        {
            return Err(error(
                MarketErrorCode::InvalidState,
                "eventTags must be strictly ASCII ascending",
            ));
        }
        previous = Some(value.clone());
        result.push(value);
    }
    Ok(result)
}

fn is_termination_placeholder(value: &str) -> bool {
    matches!(value, "none" | "null" | "tbd")
}

fn requires_termination_policy(status: InstrumentStatus) -> bool {
    matches!(
        status,
        InstrumentStatus::DelistPending
            | InstrumentStatus::TerminationPending
            | InstrumentStatus::Settled
    )
}

fn tagged_text(writer: &mut CanonicalWriter, tag: &str, value: &str) -> Result<(), MarketError> {
    writer.text(tag).map_err(map_canonical)?;
    writer.text(value).map_err(map_canonical)
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIXTURE: &str = include_str!("../../../fixtures/market/instrument-base-v1.properties");

    fn value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    fn spec() -> Result<InstrumentSpec, Box<dyn std::error::Error>> {
        Ok(InstrumentSpec::new(
            1,
            1,
            value("InstrumentId")?.to_owned(),
            InstrumentKind::Stock,
            value("Code")?.to_owned(),
            Quantity::from_units(value("LotSizeUnits")?.parse()?)?,
            Price::from_raw(value("TickSize")?.parse()?)?,
            None,
            SettlementMode::None,
            value("MarginPolicyId")?.to_owned(),
            value("LiquidityPolicyId")?.to_owned(),
            value("DisplayNameKey")?.to_owned(),
            InstrumentStatus::Active,
            None,
        )?)
    }

    fn base(
        spec: &InstrumentSpec,
        previous: &str,
    ) -> Result<MarketBaseSnapshot, Box<dyn std::error::Error>> {
        Ok(MarketBaseSnapshot::new(
            spec.instrument_id().to_owned(),
            spec.instrument_spec_hash().to_owned(),
            value("BaseDayId")?.parse()?,
            value("BaseTick")?.parse()?,
            value("BaseGenerationId")?.to_owned(),
            Price::from_raw(value("CleanMark")?.parse()?)?,
            VolatilityState::Normal,
            value("EventTags")?.split(',').map(str::to_owned).collect(),
            InstrumentAvailability::Tradable,
            previous.to_owned(),
        )?)
    }

    #[test]
    fn instrument_spec_hash_matches_java() -> Result<(), Box<dyn std::error::Error>> {
        let spec = spec()?;
        assert_eq!(spec.instrument_spec_hash(), value("InstrumentSpecHash")?);
        assert_eq!(spec.recompute_hash()?, value("InstrumentSpecHash")?);
        Ok(())
    }

    #[test]
    fn market_base_hashes_match_java_genesis_and_link() -> Result<(), Box<dyn std::error::Error>> {
        let spec = spec()?;
        let genesis = base(&spec, value("GenesisPreviousBaseHash")?)?;
        assert_eq!(
            genesis.market_base_snapshot_hash(),
            value("GenesisBaseHash")?
        );
        let linked = base(&spec, value("LinkedPreviousBaseHash")?)?;
        assert_eq!(linked.market_base_snapshot_hash(), value("LinkedBaseHash")?);
        assert_eq!(linked.recompute_hash()?, value("LinkedBaseHash")?);
        Ok(())
    }

    #[test]
    fn instrument_rejects_expiry_settlement_and_unsorted_tags(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let invalid_spec = InstrumentSpec::new(
            1,
            1,
            "sxb.equity.alpha".to_owned(),
            InstrumentKind::Stock,
            "SXB-ALPHA".to_owned(),
            Quantity::from_units(10)?,
            Price::from_raw(50_000)?,
            Some(1),
            SettlementMode::CashOnly,
            "margin.policy.v1".to_owned(),
            "liquidity.policy.v1".to_owned(),
            "sxb.market.equity.stock.alpha".to_owned(),
            InstrumentStatus::Active,
            None,
        );
        assert_eq!(
            invalid_spec.map_err(|failure| failure.code()),
            Err(MarketErrorCode::InvalidState)
        );

        let invalid_base = MarketBaseSnapshot::new(
            "sxb.equity.alpha".to_owned(),
            "a".repeat(64),
            42,
            7,
            "0000000042".to_owned(),
            Price::from_raw(123_400)?,
            VolatilityState::Normal,
            vec!["GUIDANCE".to_owned(), "DIVIDEND".to_owned()],
            InstrumentAvailability::Tradable,
            "0".repeat(64),
        );
        assert_eq!(
            invalid_base.map_err(|failure| failure.code()),
            Err(MarketErrorCode::InvalidState)
        );
        Ok(())
    }
}
