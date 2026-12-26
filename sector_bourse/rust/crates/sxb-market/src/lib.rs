//! Sector Bourse 市场领域共享的标的、流动性、冲击、参与者和稳定错误契约。
//! 边界：crate 只处理不可变市场值、校验和规范哈希，不读取游戏市场、不持久化也不执行成交。
//! 风险：schema、枚举持久化名称、单位和大端/规范字段顺序必须与共享 fixture 一致。

#![deny(missing_docs)]

use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_types::RateBps;

mod day_state;
mod fill_evidence;
mod impact_policy;
mod instrument;
mod liquidity_impact_cost;
mod market_day_open_observation;
mod market_day_open_quote;
mod market_lane_state;
mod market_liquidity_bootstrap_math;
mod market_price_transition;
mod market_session_clock;
mod market_state;
mod market_tick_allocation;
mod participant_liquidity;
mod participant_market_context;
mod participant_open;
mod player_market_impact_projection;
mod price_path;
mod snapshot;

pub use day_state::LiquidityDayState;
pub use fill_evidence::{FillJournalEntryV1, FillParticipantImpactRecordV1};
pub use impact_policy::FillImpactProjectionV1;
pub use impact_policy::FillImpactTransitionPolicyV1;
pub use instrument::{
    InstrumentKind, InstrumentSpec, MarketBaseSnapshot, SettlementMode, VolatilityState,
};
pub use liquidity_impact_cost::{
    liquidity_impact_average_execution_impact, liquidity_impact_curve_amplitude_bps,
    liquidity_impact_impacted_price, liquidity_impact_pressure_after_fill,
    liquidity_impact_pressure_after_fill_with_amplitude,
    LIQUIDITY_IMPACT_CURVE_AMPLITUDE_MINOR_UNITS, LIQUIDITY_IMPACT_MODEL_ID,
};
pub use market_day_open_observation::{
    MarketDayOpenFrozenLaneV1, MarketDayOpenLaneObservationV1, MarketDayOpenLiquidityPolicyV1,
    MarketDayOpenObservationV1, MarketDayOpenObservedLaneV1, MarketDayOpenParticipantLiquidityV1,
    MarketDayOpenParticipantObservationV1, MarketDayOpenParticipantOpenV1,
    MarketDayOpenTickPolicyV1,
};
pub use market_day_open_quote::{
    calculate_market_day_open_quote_v1, MarketDayOpenQuoteErrorV1, MarketDayOpenQuoteV1,
};
pub use market_lane_state::{
    advance_all_snapshots_to_next_tick_v1, advance_snapshot_to_next_tick_v1,
    apply_fill_to_market_lane_v1, apply_next_day_open_v1, close_all_snapshots_to_day_end_v1,
    close_day_v1, hash_market_day_open_bundle_lanes_v1, validate_market_lane_state_v1,
    MarketDayOpenBundleLaneEvidenceV1, MarketDayOpenBundleV1, MarketLaneErrorCodeV1,
    MarketLaneErrorV1, MarketLaneSetV1,
};
pub use market_liquidity_bootstrap_math::{
    calculate_market_liquidity_bootstrap, MarketLiquidityBootstrapErrorV1,
    MarketLiquidityBootstrapPolicyV1, MarketLiquidityBootstrapResultV1,
};
pub use market_price_transition::{
    transition_market_price_v1, MarketPriceTransitionErrorV1, MarketPriceTransitionInputV1,
    MarketPriceTransitionV1,
};
pub use market_session_clock::{
    build_market_day_open_lane_v1, MarketClockAdvanceRequestV1, MarketClockAdvanceStatusV1,
    MarketClockAdvanceV1, MarketClockBackwardPolicyV1, MarketClockDayOpenReceiptV1,
    MarketClockErrorCodeV1, MarketClockErrorV1, MarketClockMultiDayPolicyV1, MarketClockPolicyV1,
    MarketClockTargetV1, MarketDayOpenFactsV1, MarketDayOpenLaneContextV1,
    MarketDayOpenLaneFactsV1, MarketDayOpenLaneInputV1, MarketLaneImpactInputV1,
    MarketPathLaneQuoteV1, MarketSessionClockV1,
};
pub use market_state::{FillStagedCommitMarketStateV1, InstrumentAvailability, InstrumentStatus};
pub use market_tick_allocation::{
    derive_market_tick_allocation_v1, DerivedMarketTickAllocationV1, MarketTickAllocationInputV1,
};
pub use participant_liquidity::ParticipantLiquidityInput;
pub use participant_market_context::{
    decode_participant_market_context_v1, decode_participant_market_context_v1_binary,
    encode_participant_market_context_v1_binary, ConflictAdaptationStateV1,
    ParticipantDataQualityV1, ParticipantFlowPolicyV1, ParticipantFlowStateV1,
    ParticipantMarketContextErrorV1, ParticipantMarketContextV1, ParticipantMarketOpenInputV1,
    ParticipantPublicSignalKindV1, PublicMarketSignalV1,
};
pub use participant_open::{DataQuality, ParticipantOpenInput};
pub use player_market_impact_projection::{
    project_player_market_impact, PlayerMarketImpactProjectionV1,
};
pub use price_path::{
    advance_step, apply_fill_on_path, finish_day, preview_fill_on_path, DailyPricePathAggregateV1,
    DailyPricePathPlanInputV1, DailyPricePathPlanV1, PricePathDayStateInputV1, PricePathDayStateV1,
    PricePathErrorCodeV1, PricePathErrorV1, PricePathFillProjectionV1, PricePathParametersInputV1,
    PricePathParametersV1, PricePathStepQuoteV1, PRICE_PATH_CANONICAL_ENCODING_VERSION,
    PRICE_PATH_MODEL_VERSION, PRICE_PATH_SCHEMA_VERSION,
};
pub use snapshot::LiquiditySnapshot;

#[cfg(test)]
mod test_support;

/// 当前市场 schema 版本。
pub const MARKET_SCHEMA_VERSION: u32 = 1;

/// 当前规范市场编码版本。
pub const MARKET_CANONICAL_ENCODING_VERSION: u32 = 1;

/// 冻结市场 mathematics 身份使用由阶段 2A。
pub const MARKET_MATH_ALGORITHM_VERSION: &str =
    "fixedpoint-v1.strictmath-exp-q30-v1.strictmath-sqrt-q30-v1";

const IMPACT_STATE_DOMAIN: &str = "IMPACT_STATE_V1";
const GENESIS_HASH: &str = "0000000000000000000000000000000000000000000000000000000000000000";

/// 稳定市场-值错误类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum MarketErrorCode {
    /// schema 或规范编码版本不同从冻结值。
    InvalidVersion,
    /// 市场标识符是 不规范。
    InvalidIdentifier,
    /// 市场文本值不是规范编码。
    InvalidText,
    /// 哈希引用是格式错误或使用 genesis sentinel。
    InvalidHash,
    /// 利率是 out 的 bounds 用于其字段。
    InvalidRate,
    /// 两个 nullable 字段 violate their 必需 pairing。
    InvalidState,
    /// 规范哈希编码失败内部。
    HashEncoding,
}

/// 一个稳定市场-值失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketError {
    code: MarketErrorCode,
    diagnostic: String,
}

impl MarketError {
    pub(crate) fn new(code: MarketErrorCode, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> MarketErrorCode {
        self.code
    }

    /// 返回稳定诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for MarketError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.diagnostic)
    }
}

impl Error for MarketError {}

impl From<sxb_types::DomainError> for MarketError {
    fn from(failure: sxb_types::DomainError) -> Self {
        error(MarketErrorCode::InvalidState, failure.to_string())
    }
}

/// 不可变规范市场冲击状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ImpactState {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    permanent_impact: RateBps,
    permanent_impact_cap_bps: RateBps,
    inventory_pressure_bps: RateBps,
    inventory_pressure_cap_bps: RateBps,
    last_pressure_input_hash: Option<String>,
    last_pressure_fill_id: Option<String>,
    last_decay_tick: u64,
    last_fill_seq: u64,
    math_algorithm_version: String,
    state_version: u64,
    impact_state_hash: String,
}

impl ImpactState {
    /// 创建一个已校验不可变冲击状态带有其 派生规范哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        schema_version: u32,
        canonical_encoding_version: u32,
        instrument_id: String,
        permanent_impact: RateBps,
        permanent_impact_cap_bps: RateBps,
        inventory_pressure_bps: RateBps,
        inventory_pressure_cap_bps: RateBps,
        last_pressure_input_hash: Option<String>,
        last_pressure_fill_id: Option<String>,
        last_decay_tick: u64,
        last_fill_seq: u64,
        math_algorithm_version: String,
        state_version: u64,
    ) -> Result<Self, MarketError> {
        if schema_version != MARKET_SCHEMA_VERSION
            || canonical_encoding_version != MARKET_CANONICAL_ENCODING_VERSION
        {
            return Err(error(
                MarketErrorCode::InvalidVersion,
                "ImpactState schema or canonical encoding version mismatch",
            ));
        }
        let instrument_id = require_lower_identifier(instrument_id, "instrumentId", 64)?;
        let permanent_impact_cap_bps =
            require_non_negative_rate(permanent_impact_cap_bps, "permanentImpactCapBps")?;
        let inventory_pressure_cap_bps =
            require_non_negative_rate(inventory_pressure_cap_bps, "inventoryPressureCapBps")?;
        require_within_cap(
            permanent_impact.minor_units(),
            permanent_impact_cap_bps.minor_units(),
            "permanentImpact",
        )?;
        require_within_cap(
            inventory_pressure_bps.minor_units(),
            inventory_pressure_cap_bps.minor_units(),
            "inventoryPressureBps",
        )?;
        let last_pressure_input_hash =
            require_optional_non_genesis_hash(last_pressure_input_hash, "lastPressureInputHash")?;
        let last_pressure_fill_id =
            require_optional_stable_id(last_pressure_fill_id, "lastPressureFillId")?;
        if last_pressure_input_hash.is_some() != last_pressure_fill_id.is_some() {
            return Err(error(
                MarketErrorCode::InvalidState,
                "lastPressureInputHash and lastPressureFillId must be paired",
            ));
        }
        let math_algorithm_version =
            require_lower_identifier(math_algorithm_version, "mathAlgorithmVersion", 96)?;
        let mut state = Self {
            schema_version,
            canonical_encoding_version,
            instrument_id,
            permanent_impact,
            permanent_impact_cap_bps,
            inventory_pressure_bps,
            inventory_pressure_cap_bps,
            last_pressure_input_hash,
            last_pressure_fill_id,
            last_decay_tick,
            last_fill_seq,
            math_algorithm_version,
            state_version,
            impact_state_hash: String::new(),
        };
        state.impact_state_hash = state.compute_hash()?;
        Ok(state)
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

    /// 返回规范标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回有符号永久冲击。
    #[must_use]
    pub const fn permanent_impact(&self) -> RateBps {
        self.permanent_impact
    }

    /// 返回非负永久冲击上限。
    #[must_use]
    pub const fn permanent_impact_cap_bps(&self) -> RateBps {
        self.permanent_impact_cap_bps
    }

    /// 返回有符号库存压力。
    #[must_use]
    pub const fn inventory_pressure_bps(&self) -> RateBps {
        self.inventory_pressure_bps
    }

    /// 返回非负库存压力上限。
    #[must_use]
    pub const fn inventory_pressure_cap_bps(&self) -> RateBps {
        self.inventory_pressure_cap_bps
    }

    /// 返回可选压力输入哈希。
    #[must_use]
    pub fn last_pressure_input_hash(&self) -> Option<&str> {
        self.last_pressure_input_hash.as_deref()
    }

    /// 返回可选压力成交身份。
    #[must_use]
    pub fn last_pressure_fill_id(&self) -> Option<&str> {
        self.last_pressure_fill_id.as_deref()
    }

    /// 返回最后 decay tick。
    #[must_use]
    pub const fn last_decay_tick(&self) -> u64 {
        self.last_decay_tick
    }

    /// 返回最后成交序列。
    #[must_use]
    pub const fn last_fill_seq(&self) -> u64 {
        self.last_fill_seq
    }

    /// 返回冻结 math algorithm 身份。
    #[must_use]
    pub fn math_algorithm_version(&self) -> &str {
        &self.math_algorithm_version
    }

    /// 返回状态版本。
    #[must_use]
    pub const fn state_version(&self) -> u64 {
        self.state_version
    }

    /// 返回派生规范冲击-状态哈希。
    #[must_use]
    pub fn impact_state_hash(&self) -> &str {
        &self.impact_state_hash
    }

    /// 重新计算规范哈希从 当前不可变字段。
    pub fn recompute_hash(&self) -> Result<String, MarketError> {
        self.compute_hash()
    }

    fn compute_hash(&self) -> Result<String, MarketError> {
        let mut writer = CanonicalWriter::new(IMPACT_STATE_DOMAIN).map_err(map_canonical)?;
        writer
            .unsigned_int("schemaVersion", self.schema_version)
            .map_err(map_canonical)?;
        writer
            .unsigned_int("canonicalEncodingVersion", self.canonical_encoding_version)
            .map_err(map_canonical)?;
        writer.text("instrumentId").map_err(map_canonical)?;
        writer.text(&self.instrument_id).map_err(map_canonical)?;
        writer
            .signed_long("permanentImpact", self.permanent_impact.minor_units())
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "permanentImpactCapBps",
                self.permanent_impact_cap_bps.minor_units(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "inventoryPressureBps",
                self.inventory_pressure_bps.minor_units(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "inventoryPressureCapBps",
                self.inventory_pressure_cap_bps.minor_units(),
            )
            .map_err(map_canonical)?;
        writer
            .optional_hash_reference(
                "lastPressureInputHash",
                self.last_pressure_input_hash.as_deref(),
            )
            .map_err(map_canonical)?;
        writer
            .optional_text("lastPressureFillId", self.last_pressure_fill_id.as_deref())
            .map_err(map_canonical)?;
        writer
            .signed_long("lastDecayTick", to_i64(self.last_decay_tick)?)
            .map_err(map_canonical)?;
        writer
            .signed_long("lastFillSeq", to_i64(self.last_fill_seq)?)
            .map_err(map_canonical)?;
        writer.text("mathAlgorithmVersion").map_err(map_canonical)?;
        writer
            .text(&self.math_algorithm_version)
            .map_err(map_canonical)?;
        writer
            .signed_long("stateVersion", to_i64(self.state_version)?)
            .map_err(map_canonical)?;
        Ok(writer.finish_hex())
    }
}

pub(crate) fn require_lower_identifier(
    value: String,
    label: &str,
    maximum_length: usize,
) -> Result<String, MarketError> {
    let bytes = value.as_bytes();
    if bytes.is_empty()
        || bytes.len() > maximum_length
        || !bytes[0].is_ascii_lowercase()
        || !bytes[1..].iter().all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(byte, b'_' | b'.' | b':' | b'-')
        })
    {
        return Err(error(
            MarketErrorCode::InvalidIdentifier,
            format!("{label} must be a canonical lower-case identifier"),
        ));
    }
    Ok(value)
}

pub(crate) fn require_visible_identifier(
    value: String,
    label: &str,
    maximum_length: usize,
) -> Result<String, MarketError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(error(
            MarketErrorCode::InvalidIdentifier,
            format!("{label} must be visible ASCII without spaces"),
        ));
    }
    Ok(value)
}

fn require_optional_stable_id(
    value: Option<String>,
    label: &str,
) -> Result<Option<String>, MarketError> {
    value
        .map(|value| require_lower_identifier(value, label, 96))
        .transpose()
}

pub(crate) fn require_non_genesis_hash(value: String, label: &str) -> Result<String, MarketError> {
    let value = require_hash_reference(value, label)?;
    if value == GENESIS_HASH {
        return Err(error(
            MarketErrorCode::InvalidHash,
            format!("{label} must be a non-genesis lower-case SHA-256 value"),
        ));
    }
    Ok(value)
}

pub(crate) fn require_hash_reference(value: String, label: &str) -> Result<String, MarketError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(error(
            MarketErrorCode::InvalidHash,
            format!("{label} must be a lower-case SHA-256 value"),
        ));
    }
    Ok(value)
}

fn require_optional_non_genesis_hash(
    value: Option<String>,
    label: &str,
) -> Result<Option<String>, MarketError> {
    value
        .map(|value| require_non_genesis_hash(value, label))
        .transpose()
}

pub(crate) fn require_non_negative_rate(
    value: RateBps,
    label: &str,
) -> Result<RateBps, MarketError> {
    if value.minor_units() < 0 {
        return Err(error(
            MarketErrorCode::InvalidRate,
            format!("{label} must be non-negative"),
        ));
    }
    Ok(value)
}

pub(crate) fn require_within_cap(value: i64, cap: i64, label: &str) -> Result<(), MarketError> {
    let cap = u64::try_from(cap).map_err(|_| {
        error(
            MarketErrorCode::InvalidRate,
            format!("{label} cap must be non-negative"),
        )
    })?;
    if value.unsigned_abs() > cap {
        return Err(error(
            MarketErrorCode::InvalidRate,
            format!("{label} absolute value exceeds its cap"),
        ));
    }
    Ok(())
}

pub(crate) fn to_i64(value: u64) -> Result<i64, MarketError> {
    i64::try_from(value).map_err(|_| {
        error(
            MarketErrorCode::InvalidState,
            "market state integer exceeds the signed Java long range",
        )
    })
}

pub(crate) fn map_canonical(failure: sxb_canonical::CanonicalError) -> MarketError {
    error(
        MarketErrorCode::HashEncoding,
        format!("canonical ImpactState encoding failed: {failure}"),
    )
}

pub(crate) fn error(code: MarketErrorCode, diagnostic: impl Into<String>) -> MarketError {
    MarketError::new(code, diagnostic)
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIXTURE: &str = include_str!("../../../fixtures/market/impact-state-v1.properties");

    fn value<'a>(key: &str) -> Result<&'a str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    fn optional(prefix: &str, field: &str) -> Result<Option<String>, Box<dyn std::error::Error>> {
        let value = value(&format!("{prefix}{field}"))?;
        Ok(if value.is_empty() {
            None
        } else {
            Some(value.to_owned())
        })
    }

    fn fixture_state(prefix: &str) -> Result<ImpactState, Box<dyn std::error::Error>> {
        Ok(ImpactState::new(
            value(&format!("{prefix}SchemaVersion"))?.parse()?,
            value(&format!("{prefix}CanonicalEncodingVersion"))?.parse()?,
            value(&format!("{prefix}InstrumentId"))?.to_owned(),
            RateBps::from_minor_units(value(&format!("{prefix}PermanentImpact"))?.parse()?)?,
            RateBps::from_minor_units(value(&format!("{prefix}PermanentImpactCapBps"))?.parse()?)?,
            RateBps::from_minor_units(value(&format!("{prefix}InventoryPressureBps"))?.parse()?)?,
            RateBps::from_minor_units(
                value(&format!("{prefix}InventoryPressureCapBps"))?.parse()?,
            )?,
            optional(prefix, "LastPressureInputHash")?,
            optional(prefix, "LastPressureFillId")?,
            value(&format!("{prefix}LastDecayTick"))?.parse()?,
            value(&format!("{prefix}LastFillSeq"))?.parse()?,
            value(&format!("{prefix}MathAlgorithmVersion"))?.to_owned(),
            value(&format!("{prefix}StateVersion"))?.parse()?,
        )?)
    }

    #[test]
    fn impact_hashes_match_java_with_absent_and_present_pressure(
    ) -> Result<(), Box<dyn std::error::Error>> {
        for prefix in ["base", "pressure"] {
            let state = fixture_state(prefix)?;
            let expected = value(&format!("{prefix}ExpectedHash"))?;
            assert_eq!(state.impact_state_hash(), expected);
            assert_eq!(state.recompute_hash()?, expected);
        }
        Ok(())
    }

    #[test]
    fn impact_state_rejects_unpaired_pressure_and_cap_overflow(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let unpaired = ImpactState::new(
            1,
            1,
            "equity:aaa".to_owned(),
            RateBps::from_minor_units(1)?,
            RateBps::from_minor_units(1)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(1)?,
            Some("a".repeat(64)),
            None,
            0,
            0,
            MARKET_MATH_ALGORITHM_VERSION.to_owned(),
            0,
        );
        assert_eq!(
            unpaired.map_err(|failure| failure.code()),
            Err(MarketErrorCode::InvalidState)
        );

        let over_cap = ImpactState::new(
            1,
            1,
            "equity:aaa".to_owned(),
            RateBps::from_minor_units(2)?,
            RateBps::from_minor_units(1)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(1)?,
            None,
            None,
            0,
            0,
            MARKET_MATH_ALGORITHM_VERSION.to_owned(),
            0,
        );
        assert_eq!(
            over_cap.map_err(|failure| failure.code()),
            Err(MarketErrorCode::InvalidRate)
        );
        Ok(())
    }

    #[test]
    fn impact_state_rejects_genesis_hash_and_bad_instrument() {
        let genesis = ImpactState::new(
            1,
            1,
            "equity:aaa".to_owned(),
            RateBps::default(),
            RateBps::default(),
            RateBps::default(),
            RateBps::default(),
            Some(GENESIS_HASH.to_owned()),
            Some("fill.pressure.0001".to_owned()),
            0,
            0,
            MARKET_MATH_ALGORITHM_VERSION.to_owned(),
            0,
        );
        assert_eq!(
            genesis.map_err(|failure| failure.code()),
            Err(MarketErrorCode::InvalidHash)
        );

        let instrument = ImpactState::new(
            1,
            1,
            "Equity AAA".to_owned(),
            RateBps::default(),
            RateBps::default(),
            RateBps::default(),
            RateBps::default(),
            None,
            None,
            0,
            0,
            MARKET_MATH_ALGORITHM_VERSION.to_owned(),
            0,
        );
        assert_eq!(
            instrument.map_err(|failure| failure.code()),
            Err(MarketErrorCode::InvalidIdentifier)
        );
    }
}
