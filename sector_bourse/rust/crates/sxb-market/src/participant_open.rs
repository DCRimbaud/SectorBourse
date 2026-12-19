//! 市场开盘时冻结的参与者输入、数据质量分类和规范哈希。
//!
//! 输入要求单位区间参与率、attention 和压力位于 `[0, 1_000_000]`，身份规范、哈希非 genesis，
//! 更新/开盘派生标量按冻结字段顺序编码。VALID、DEGRADED、INVALID 必须与后续执行可用性一致。
//!
//! 本模块只保存不可变开盘输入，不模拟参与者、不生成报价、不构造市场基准、不持久化，也不访问
//! 游戏 API。下游不得把降级或无效输入解释为正常执行许可。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use super::{
    error, map_canonical, require_lower_identifier, require_non_genesis_hash, to_i64, MarketError,
    MarketErrorCode, MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use sxb_canonical::CanonicalWriter;
use sxb_types::{Quantity, RateBps, RatePpm};

const DOMAIN: &str = "PARTICIPANT_OPEN_INPUT_V1";

/// 质量分类用于参与者市场 inputs。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum DataQuality {
    /// 完整正常输入。
    Valid,
    /// 保守 degraded 输入。
    Degraded,
    /// 无效输入该 不可授权正常执行。
    Invalid,
}

impl DataQuality {
    /// 返回持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Valid => "VALID",
            Self::Degraded => "DEGRADED",
            Self::Invalid => "INVALID",
        }
    }

    /// 解析一个精确持久化名称。
    #[must_use]
    pub fn from_persisted_name(value: &str) -> Option<Self> {
        match value {
            "VALID" => Some(Self::Valid),
            "DEGRADED" => Some(Self::Degraded),
            "INVALID" => Some(Self::Invalid),
            _ => None,
        }
    }
}

/// 不可变参与者输入冻结在 市场打开。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantOpenInput {
    schema_version: u32,
    input_id: String,
    instrument_id: String,
    instrument_spec_hash: String,
    day_id: u64,
    generation_id: String,
    seed: i64,
    config_hash: String,
    participant_policy_version: u64,
    instrument_state_version: u64,
    participant_state_hash: String,
    previous_day_summary_hash: Option<String>,
    market_open_base_snapshot_hash: String,
    canonical_encoding_version: u32,
    retail_activity_delta_ppm: RatePpm,
    institution_activity_delta_ppm: RatePpm,
    faction_activity_delta_ppm: RatePpm,
    retail_participation_ppm: RatePpm,
    institution_participation_ppm: RatePpm,
    faction_participation_ppm: RatePpm,
    external_flow_pressure_bps: RateBps,
    attention_ppm: RatePpm,
    liquidity_stress_ppm: RatePpm,
    borrow_supply_hint_units: Quantity,
    data_quality: DataQuality,
    input_hash: String,
}

impl ParticipantOpenInput {
    /// 创建一个已校验参与者开盘输入且 派生其 规范哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        schema_version: u32,
        input_id: String,
        instrument_id: String,
        instrument_spec_hash: String,
        day_id: u64,
        generation_id: String,
        seed: i64,
        config_hash: String,
        participant_policy_version: u64,
        instrument_state_version: u64,
        participant_state_hash: String,
        previous_day_summary_hash: Option<String>,
        market_open_base_snapshot_hash: String,
        canonical_encoding_version: u32,
        retail_activity_delta_ppm: RatePpm,
        institution_activity_delta_ppm: RatePpm,
        faction_activity_delta_ppm: RatePpm,
        retail_participation_ppm: RatePpm,
        institution_participation_ppm: RatePpm,
        faction_participation_ppm: RatePpm,
        external_flow_pressure_bps: RateBps,
        attention_ppm: RatePpm,
        liquidity_stress_ppm: RatePpm,
        borrow_supply_hint_units: Quantity,
        data_quality: DataQuality,
    ) -> Result<Self, MarketError> {
        if schema_version != MARKET_SCHEMA_VERSION
            || canonical_encoding_version != MARKET_CANONICAL_ENCODING_VERSION
        {
            return Err(error(
                MarketErrorCode::InvalidVersion,
                "ParticipantOpenInput schema or canonical encoding version mismatch",
            ));
        }
        let input_id = require_lower_identifier(input_id, "inputId", 96)?;
        let instrument_id = require_lower_identifier(instrument_id, "instrumentId", 64)?;
        let generation_id = require_generation_id(generation_id)?;
        let instrument_spec_hash =
            require_non_genesis_hash(instrument_spec_hash, "instrumentSpecHash")?;
        let config_hash = require_non_genesis_hash(config_hash, "configHash")?;
        let participant_state_hash =
            require_non_genesis_hash(participant_state_hash, "participantStateHash")?;
        let previous_day_summary_hash = previous_day_summary_hash
            .map(|value| require_non_genesis_hash(value, "previousDaySummaryHash"))
            .transpose()?;
        let market_open_base_snapshot_hash =
            require_non_genesis_hash(market_open_base_snapshot_hash, "marketOpenBaseSnapshotHash")?;
        require_unit_interval(retail_participation_ppm, "retailParticipationPpm")?;
        require_unit_interval(institution_participation_ppm, "institutionParticipationPpm")?;
        require_unit_interval(faction_participation_ppm, "factionParticipationPpm")?;
        require_unit_interval(attention_ppm, "attentionPpm")?;
        require_unit_interval(liquidity_stress_ppm, "liquidityStressPpm")?;
        let mut input = Self {
            schema_version,
            input_id,
            instrument_id,
            instrument_spec_hash,
            day_id,
            generation_id,
            seed,
            config_hash,
            participant_policy_version,
            instrument_state_version,
            participant_state_hash,
            previous_day_summary_hash,
            market_open_base_snapshot_hash,
            canonical_encoding_version,
            retail_activity_delta_ppm,
            institution_activity_delta_ppm,
            faction_activity_delta_ppm,
            retail_participation_ppm,
            institution_participation_ppm,
            faction_participation_ppm,
            external_flow_pressure_bps,
            attention_ppm,
            liquidity_stress_ppm,
            borrow_supply_hint_units,
            data_quality,
            input_hash: String::new(),
        };
        input.input_hash = input.compute_hash()?;
        Ok(input)
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回调用方提供的稳定输入身份。
    #[must_use]
    pub fn input_id(&self) -> &str {
        &self.input_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回标的规格哈希。
    #[must_use]
    pub fn instrument_spec_hash(&self) -> &str {
        &self.instrument_spec_hash
    }

    /// 返回日 身份。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回代身份。
    #[must_use]
    pub fn generation_id(&self) -> &str {
        &self.generation_id
    }

    /// 返回确定性 seed。
    #[must_use]
    pub const fn seed(&self) -> i64 {
        self.seed
    }

    /// 返回配置哈希。
    #[must_use]
    pub fn config_hash(&self) -> &str {
        &self.config_hash
    }

    /// 返回参与者策略版本。
    #[must_use]
    pub const fn participant_policy_version(&self) -> u64 {
        self.participant_policy_version
    }

    /// 返回标的状态版本。
    #[must_use]
    pub const fn instrument_state_version(&self) -> u64 {
        self.instrument_state_version
    }

    /// 返回参与者状态哈希。
    #[must_use]
    pub fn participant_state_hash(&self) -> &str {
        &self.participant_state_hash
    }

    /// 返回可选先前-日 summary 哈希。
    #[must_use]
    pub fn previous_day_summary_hash(&self) -> Option<&str> {
        self.previous_day_summary_hash.as_deref()
    }

    /// 返回 market-open 基准哈希。
    #[must_use]
    pub fn market_open_base_snapshot_hash(&self) -> &str {
        &self.market_open_base_snapshot_hash
    }

    /// 返回规范编码版本。
    #[must_use]
    pub const fn canonical_encoding_version(&self) -> u32 {
        self.canonical_encoding_version
    }

    /// 返回零售 activity delta。
    #[must_use]
    pub const fn retail_activity_delta_ppm(&self) -> RatePpm {
        self.retail_activity_delta_ppm
    }

    /// 返回 institution activity delta。
    #[must_use]
    pub const fn institution_activity_delta_ppm(&self) -> RatePpm {
        self.institution_activity_delta_ppm
    }

    /// 返回势力 activity delta。
    #[must_use]
    pub const fn faction_activity_delta_ppm(&self) -> RatePpm {
        self.faction_activity_delta_ppm
    }

    /// 返回零售参与率。
    #[must_use]
    pub const fn retail_participation_ppm(&self) -> RatePpm {
        self.retail_participation_ppm
    }

    /// 返回 institution 参与率。
    #[must_use]
    pub const fn institution_participation_ppm(&self) -> RatePpm {
        self.institution_participation_ppm
    }

    /// 返回势力参与率。
    #[must_use]
    pub const fn faction_participation_ppm(&self) -> RatePpm {
        self.faction_participation_ppm
    }

    /// 返回外部流量压力。
    #[must_use]
    pub const fn external_flow_pressure_bps(&self) -> RateBps {
        self.external_flow_pressure_bps
    }

    /// 返回 attention。
    #[must_use]
    pub const fn attention_ppm(&self) -> RatePpm {
        self.attention_ppm
    }

    /// 返回流动性 stress。
    #[must_use]
    pub const fn liquidity_stress_ppm(&self) -> RatePpm {
        self.liquidity_stress_ppm
    }

    /// 返回 borrow supply hint。
    #[must_use]
    pub const fn borrow_supply_hint_units(&self) -> Quantity {
        self.borrow_supply_hint_units
    }

    /// 返回输入质量。
    #[must_use]
    pub const fn data_quality(&self) -> DataQuality {
        self.data_quality
    }

    /// 返回派生规范输入哈希。
    #[must_use]
    pub fn input_hash(&self) -> &str {
        &self.input_hash
    }

    /// 重新计算规范输入哈希。
    pub fn recompute_hash(&self) -> Result<String, MarketError> {
        self.compute_hash()
    }

    fn compute_hash(&self) -> Result<String, MarketError> {
        let mut writer = CanonicalWriter::new(DOMAIN).map_err(map_canonical)?;
        writer
            .unsigned_int("schemaVersion", self.schema_version)
            .map_err(map_canonical)?;
        tagged_text(&mut writer, "inputId", &self.input_id)?;
        tagged_text(&mut writer, "instrumentId", &self.instrument_id)?;
        writer
            .hash_reference("instrumentSpecHash", &self.instrument_spec_hash)
            .map_err(map_canonical)?;
        writer
            .signed_long("dayId", to_i64(self.day_id)?)
            .map_err(map_canonical)?;
        tagged_text(&mut writer, "generationId", &self.generation_id)?;
        writer
            .signed_long("seed", self.seed)
            .map_err(map_canonical)?;
        writer
            .hash_reference("configHash", &self.config_hash)
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "participantPolicyVersion",
                to_i64(self.participant_policy_version)?,
            )
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "instrumentStateVersion",
                to_i64(self.instrument_state_version)?,
            )
            .map_err(map_canonical)?;
        writer
            .hash_reference("participantStateHash", &self.participant_state_hash)
            .map_err(map_canonical)?;
        writer
            .optional_hash_reference(
                "previousDaySummaryHash",
                self.previous_day_summary_hash.as_deref(),
            )
            .map_err(map_canonical)?;
        writer
            .hash_reference(
                "marketOpenBaseSnapshotHash",
                &self.market_open_base_snapshot_hash,
            )
            .map_err(map_canonical)?;
        writer
            .unsigned_int("canonicalEncodingVersion", self.canonical_encoding_version)
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "retailActivityDeltaPpm",
                self.retail_activity_delta_ppm.ppm(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "institutionActivityDeltaPpm",
                self.institution_activity_delta_ppm.ppm(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "factionActivityDeltaPpm",
                self.faction_activity_delta_ppm.ppm(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "retailParticipationPpm",
                self.retail_participation_ppm.ppm(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "institutionParticipationPpm",
                self.institution_participation_ppm.ppm(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "factionParticipationPpm",
                self.faction_participation_ppm.ppm(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "externalFlowPressureBps",
                self.external_flow_pressure_bps.minor_units(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long("attentionPpm", self.attention_ppm.ppm())
            .map_err(map_canonical)?;
        writer
            .signed_long("liquidityStressPpm", self.liquidity_stress_ppm.ppm())
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "borrowSupplyHintUnits",
                self.borrow_supply_hint_units.units(),
            )
            .map_err(map_canonical)?;
        tagged_text(
            &mut writer,
            "dataQuality",
            self.data_quality.persisted_name(),
        )?;
        Ok(writer.finish_hex())
    }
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

fn require_unit_interval(value: RatePpm, label: &str) -> Result<(), MarketError> {
    if !(0..=1_000_000).contains(&value.ppm()) {
        return Err(error(
            MarketErrorCode::InvalidRate,
            format!("{label} must be in [0, 1000000]"),
        ));
    }
    Ok(())
}

fn tagged_text(writer: &mut CanonicalWriter, tag: &str, value: &str) -> Result<(), MarketError> {
    writer.text(tag).map_err(map_canonical)?;
    writer.text(value).map_err(map_canonical)
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIXTURE: &str =
        include_str!("../../../fixtures/market/participant-open-input-v1.properties");

    fn value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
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

    fn fixture_input(prefix: &str) -> Result<ParticipantOpenInput, Box<dyn std::error::Error>> {
        Ok(ParticipantOpenInput::new(
            value(&format!("{prefix}SchemaVersion"))?.parse()?,
            value(&format!("{prefix}InputId"))?.to_owned(),
            value(&format!("{prefix}InstrumentId"))?.to_owned(),
            value(&format!("{prefix}InstrumentSpecHash"))?.to_owned(),
            value(&format!("{prefix}DayId"))?.parse()?,
            value(&format!("{prefix}GenerationId"))?.to_owned(),
            value(&format!("{prefix}Seed"))?.parse()?,
            value(&format!("{prefix}ConfigHash"))?.to_owned(),
            value(&format!("{prefix}ParticipantPolicyVersion"))?.parse()?,
            value(&format!("{prefix}InstrumentStateVersion"))?.parse()?,
            value(&format!("{prefix}ParticipantStateHash"))?.to_owned(),
            optional(prefix, "PreviousDaySummaryHash")?,
            value(&format!("{prefix}MarketOpenBaseSnapshotHash"))?.to_owned(),
            value(&format!("{prefix}CanonicalEncodingVersion"))?.parse()?,
            RatePpm::from_ppm(value(&format!("{prefix}RetailActivityDeltaPpm"))?.parse()?)?,
            RatePpm::from_ppm(value(&format!("{prefix}InstitutionActivityDeltaPpm"))?.parse()?)?,
            RatePpm::from_ppm(value(&format!("{prefix}FactionActivityDeltaPpm"))?.parse()?)?,
            RatePpm::from_unit_interval(
                value(&format!("{prefix}RetailParticipationPpm"))?.parse()?,
            )?,
            RatePpm::from_unit_interval(
                value(&format!("{prefix}InstitutionParticipationPpm"))?.parse()?,
            )?,
            RatePpm::from_unit_interval(
                value(&format!("{prefix}FactionParticipationPpm"))?.parse()?,
            )?,
            RateBps::from_minor_units(
                value(&format!("{prefix}ExternalFlowPressureBps"))?.parse()?,
            )?,
            RatePpm::from_unit_interval(value(&format!("{prefix}AttentionPpm"))?.parse()?)?,
            RatePpm::from_unit_interval(value(&format!("{prefix}LiquidityStressPpm"))?.parse()?)?,
            Quantity::from_units(value(&format!("{prefix}BorrowSupplyHintUnits"))?.parse()?)?,
            DataQuality::from_persisted_name(value(&format!("{prefix}DataQuality"))?)
                .ok_or("invalid data quality fixture")?,
        )?)
    }

    fn hardcoded(
        attention: RatePpm,
        previous_summary: Option<String>,
    ) -> Result<ParticipantOpenInput, MarketError> {
        ParticipantOpenInput::new(
            1,
            "participant.open.0001".to_owned(),
            "equity:aaa".to_owned(),
            "b".repeat(64),
            42,
            "0000000001".to_owned(),
            -20261201,
            "c".repeat(64),
            3,
            9,
            "d".repeat(64),
            previous_summary,
            "f".repeat(64),
            1,
            RatePpm::from_ppm(-250_000)?,
            RatePpm::from_ppm(100_000)?,
            RatePpm::from_ppm(0)?,
            RatePpm::from_unit_interval(500_000)?,
            RatePpm::from_unit_interval(300_000)?,
            RatePpm::from_unit_interval(200_000)?,
            RateBps::from_minor_units(-12_345)?,
            attention,
            RatePpm::from_unit_interval(250_000)?,
            Quantity::from_units(1_000)?,
            DataQuality::Valid,
        )
    }

    #[test]
    fn participant_open_hashes_match_java() -> Result<(), Box<dyn std::error::Error>> {
        for prefix in ["base", "summary"] {
            let input = fixture_input(prefix)?;
            assert_eq!(input.input_hash(), value(&format!("{prefix}ExpectedHash"))?);
            assert_eq!(
                input.recompute_hash()?,
                value(&format!("{prefix}ExpectedHash"))?
            );
        }
        Ok(())
    }

    #[test]
    fn participant_open_rejects_bad_unit_interval_and_summary_hash(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let bad_attention = match hardcoded(RatePpm::from_ppm(1_000_001)?, None) {
            Ok(_) => return Err("out-of-range attention unexpectedly accepted".into()),
            Err(failure) => failure,
        };
        assert_eq!(bad_attention.code(), MarketErrorCode::InvalidRate);

        let bad_summary =
            match hardcoded(RatePpm::from_unit_interval(750_000)?, Some("0".repeat(64))) {
                Ok(_) => return Err("genesis summary hash unexpectedly accepted".into()),
                Err(failure) => failure,
            };
        assert_eq!(bad_summary.code(), MarketErrorCode::InvalidHash);
        Ok(())
    }
}
