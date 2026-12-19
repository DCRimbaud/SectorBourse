//! 单个流动性 tick 的参与者输入及规范哈希。
//!
//! 输入绑定开盘输入、标的、日、tick、generation、seed、配置、参与者/标的状态、市场基准、
//! 前一流动性快照和任务集哈希，并记录零售、机构、势力流量与参与率、借贷供给提示、压力、
//! attention 和数据质量。构造要求哈希非 genesis 且规范字段可重新推导。
//!
//! 本模块不模拟参与者、不生成报价、不成交、不持久化，也不访问 UI 或游戏 API。排序、单位、
//! 枚举持久化名称和哈希字段顺序必须与冻结兼容向量一致。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use super::{
    error, map_canonical, require_hash_reference, require_lower_identifier,
    require_non_genesis_hash, to_i64, DataQuality, MarketError, MarketErrorCode,
    MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use sxb_canonical::CanonicalWriter;
use sxb_types::{Quantity, RateBps, RatePpm};

const DOMAIN: &str = "PARTICIPANT_LIQUIDITY_INPUT_V1";

/// 不可变参与者输入用于一个流动性 tick。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantLiquidityInput {
    schema_version: u32,
    input_id: String,
    open_input_id: String,
    open_input_hash: String,
    instrument_id: String,
    day_id: u64,
    tick: u64,
    generation_id: String,
    seed: i64,
    config_hash: String,
    participant_policy_version: u64,
    instrument_state_version: u64,
    participant_state_hash: String,
    market_base_snapshot_hash: String,
    previous_liquidity_snapshot_hash: String,
    task_set_hash: String,
    canonical_encoding_version: u32,
    retail_flow_ppm: RatePpm,
    institution_flow_ppm: RatePpm,
    faction_flow_ppm: RatePpm,
    retail_participation_ppm: RatePpm,
    institution_participation_ppm: RatePpm,
    faction_participation_ppm: RatePpm,
    borrow_supply_hint_units: Quantity,
    flow_pressure_bps: RateBps,
    attention_ppm: RatePpm,
    liquidity_stress_ppm: RatePpm,
    data_quality: DataQuality,
    input_hash: String,
}

impl ParticipantLiquidityInput {
    /// 创建一个已校验 tick-level 参与者输入且派生其规范哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        schema_version: u32,
        input_id: String,
        open_input_id: String,
        open_input_hash: String,
        instrument_id: String,
        day_id: u64,
        tick: u64,
        generation_id: String,
        seed: i64,
        config_hash: String,
        participant_policy_version: u64,
        instrument_state_version: u64,
        participant_state_hash: String,
        market_base_snapshot_hash: String,
        previous_liquidity_snapshot_hash: String,
        task_set_hash: String,
        canonical_encoding_version: u32,
        retail_flow_ppm: RatePpm,
        institution_flow_ppm: RatePpm,
        faction_flow_ppm: RatePpm,
        retail_participation_ppm: RatePpm,
        institution_participation_ppm: RatePpm,
        faction_participation_ppm: RatePpm,
        borrow_supply_hint_units: Quantity,
        flow_pressure_bps: RateBps,
        attention_ppm: RatePpm,
        liquidity_stress_ppm: RatePpm,
        data_quality: DataQuality,
    ) -> Result<Self, MarketError> {
        if schema_version != MARKET_SCHEMA_VERSION
            || canonical_encoding_version != MARKET_CANONICAL_ENCODING_VERSION
        {
            return Err(error(
                MarketErrorCode::InvalidVersion,
                "ParticipantLiquidityInput schema or canonical encoding version mismatch",
            ));
        }
        let input_id = require_lower_identifier(input_id, "inputId", 96)?;
        let open_input_id = require_lower_identifier(open_input_id, "openInputId", 96)?;
        let open_input_hash = require_non_genesis_hash(open_input_hash, "openInputHash")?;
        let instrument_id = require_lower_identifier(instrument_id, "instrumentId", 64)?;
        let generation_id = require_generation_id(generation_id)?;
        let config_hash = require_non_genesis_hash(config_hash, "configHash")?;
        let participant_state_hash =
            require_non_genesis_hash(participant_state_hash, "participantStateHash")?;
        let market_base_snapshot_hash =
            require_non_genesis_hash(market_base_snapshot_hash, "marketBaseSnapshotHash")?;
        let previous_liquidity_snapshot_hash = require_hash_reference(
            previous_liquidity_snapshot_hash,
            "previousLiquiditySnapshotHash",
        )?;
        let task_set_hash = require_non_genesis_hash(task_set_hash, "taskSetHash")?;
        require_unit_interval(retail_participation_ppm, "retailParticipationPpm")?;
        require_unit_interval(institution_participation_ppm, "institutionParticipationPpm")?;
        require_unit_interval(faction_participation_ppm, "factionParticipationPpm")?;
        require_unit_interval(attention_ppm, "attentionPpm")?;
        require_unit_interval(liquidity_stress_ppm, "liquidityStressPpm")?;
        let mut input = Self {
            schema_version,
            input_id,
            open_input_id,
            open_input_hash,
            instrument_id,
            day_id,
            tick,
            generation_id,
            seed,
            config_hash,
            participant_policy_version,
            instrument_state_version,
            participant_state_hash,
            market_base_snapshot_hash,
            previous_liquidity_snapshot_hash,
            task_set_hash,
            canonical_encoding_version,
            retail_flow_ppm,
            institution_flow_ppm,
            faction_flow_ppm,
            retail_participation_ppm,
            institution_participation_ppm,
            faction_participation_ppm,
            borrow_supply_hint_units,
            flow_pressure_bps,
            attention_ppm,
            liquidity_stress_ppm,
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

    /// 返回输入身份。
    #[must_use]
    pub fn input_id(&self) -> &str {
        &self.input_id
    }

    /// 返回 open-input 身份。
    #[must_use]
    pub fn open_input_id(&self) -> &str {
        &self.open_input_id
    }

    /// 返回 open-input 哈希。
    #[must_use]
    pub fn open_input_hash(&self) -> &str {
        &self.open_input_hash
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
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

    /// 返回有符号确定性 seed。
    #[must_use]
    pub const fn seed(&self) -> i64 {
        self.seed
    }

    /// 返回 config 哈希。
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

    /// 返回市场基准快照哈希。
    #[must_use]
    pub fn market_base_snapshot_hash(&self) -> &str {
        &self.market_base_snapshot_hash
    }

    /// 返回先前流动性快照哈希, 或 genesis。
    #[must_use]
    pub fn previous_liquidity_snapshot_hash(&self) -> &str {
        &self.previous_liquidity_snapshot_hash
    }

    /// 返回 task-set 哈希。
    #[must_use]
    pub fn task_set_hash(&self) -> &str {
        &self.task_set_hash
    }

    /// 返回规范编码版本。
    #[must_use]
    pub const fn canonical_encoding_version(&self) -> u32 {
        self.canonical_encoding_version
    }

    /// 返回零售流量。
    #[must_use]
    pub const fn retail_flow_ppm(&self) -> RatePpm {
        self.retail_flow_ppm
    }

    /// 返回 institution 流量。
    #[must_use]
    pub const fn institution_flow_ppm(&self) -> RatePpm {
        self.institution_flow_ppm
    }

    /// 返回势力流量。
    #[must_use]
    pub const fn faction_flow_ppm(&self) -> RatePpm {
        self.faction_flow_ppm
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

    /// 返回 borrow supply hint。
    #[must_use]
    pub const fn borrow_supply_hint_units(&self) -> Quantity {
        self.borrow_supply_hint_units
    }

    /// 返回流量压力。
    #[must_use]
    pub const fn flow_pressure_bps(&self) -> RateBps {
        self.flow_pressure_bps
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

    /// 重新计算规范哈希。
    pub fn recompute_hash(&self) -> Result<String, MarketError> {
        self.compute_hash()
    }

    fn compute_hash(&self) -> Result<String, MarketError> {
        let mut writer = CanonicalWriter::new(DOMAIN).map_err(map_canonical)?;
        writer
            .unsigned_int("schemaVersion", self.schema_version)
            .map_err(map_canonical)?;
        tagged_text(&mut writer, "inputId", &self.input_id)?;
        tagged_text(&mut writer, "openInputId", &self.open_input_id)?;
        writer
            .hash_reference("openInputHash", &self.open_input_hash)
            .map_err(map_canonical)?;
        tagged_text(&mut writer, "instrumentId", &self.instrument_id)?;
        writer
            .signed_long("dayId", to_i64(self.day_id)?)
            .map_err(map_canonical)?;
        writer
            .signed_long("tick", to_i64(self.tick)?)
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
            .hash_reference("marketBaseSnapshotHash", &self.market_base_snapshot_hash)
            .map_err(map_canonical)?;
        writer
            .hash_reference(
                "previousLiquiditySnapshotHash",
                &self.previous_liquidity_snapshot_hash,
            )
            .map_err(map_canonical)?;
        writer
            .hash_reference("taskSetHash", &self.task_set_hash)
            .map_err(map_canonical)?;
        writer
            .unsigned_int("canonicalEncodingVersion", self.canonical_encoding_version)
            .map_err(map_canonical)?;
        writer
            .signed_long("retailFlowPpm", self.retail_flow_ppm.ppm())
            .map_err(map_canonical)?;
        writer
            .signed_long("institutionFlowPpm", self.institution_flow_ppm.ppm())
            .map_err(map_canonical)?;
        writer
            .signed_long("factionFlowPpm", self.faction_flow_ppm.ppm())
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
                "borrowSupplyHintUnits",
                self.borrow_supply_hint_units.units(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long("flowPressureBps", self.flow_pressure_bps.minor_units())
            .map_err(map_canonical)?;
        writer
            .signed_long("attentionPpm", self.attention_ppm.ppm())
            .map_err(map_canonical)?;
        writer
            .signed_long("liquidityStressPpm", self.liquidity_stress_ppm.ppm())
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
        include_str!("../../../fixtures/market/participant-liquidity-input-v1.properties");

    fn value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    fn fixture_input(
        prefix: &str,
    ) -> Result<ParticipantLiquidityInput, Box<dyn std::error::Error>> {
        Ok(ParticipantLiquidityInput::new(
            value(&format!("{prefix}SchemaVersion"))?.parse()?,
            value(&format!("{prefix}InputId"))?.to_owned(),
            value(&format!("{prefix}OpenInputId"))?.to_owned(),
            value(&format!("{prefix}OpenInputHash"))?.to_owned(),
            value(&format!("{prefix}InstrumentId"))?.to_owned(),
            value(&format!("{prefix}DayId"))?.parse()?,
            value(&format!("{prefix}Tick"))?.parse()?,
            value(&format!("{prefix}GenerationId"))?.to_owned(),
            value(&format!("{prefix}Seed"))?.parse()?,
            value(&format!("{prefix}ConfigHash"))?.to_owned(),
            value(&format!("{prefix}ParticipantPolicyVersion"))?.parse()?,
            value(&format!("{prefix}InstrumentStateVersion"))?.parse()?,
            value(&format!("{prefix}ParticipantStateHash"))?.to_owned(),
            value(&format!("{prefix}MarketBaseSnapshotHash"))?.to_owned(),
            value(&format!("{prefix}PreviousLiquiditySnapshotHash"))?.to_owned(),
            value(&format!("{prefix}TaskSetHash"))?.to_owned(),
            value(&format!("{prefix}CanonicalEncodingVersion"))?.parse()?,
            RatePpm::from_ppm(value(&format!("{prefix}RetailFlowPpm"))?.parse()?)?,
            RatePpm::from_ppm(value(&format!("{prefix}InstitutionFlowPpm"))?.parse()?)?,
            RatePpm::from_ppm(value(&format!("{prefix}FactionFlowPpm"))?.parse()?)?,
            RatePpm::from_unit_interval(
                value(&format!("{prefix}RetailParticipationPpm"))?.parse()?,
            )?,
            RatePpm::from_unit_interval(
                value(&format!("{prefix}InstitutionParticipationPpm"))?.parse()?,
            )?,
            RatePpm::from_unit_interval(
                value(&format!("{prefix}FactionParticipationPpm"))?.parse()?,
            )?,
            Quantity::from_units(value(&format!("{prefix}BorrowSupplyHintUnits"))?.parse()?)?,
            RateBps::from_minor_units(value(&format!("{prefix}FlowPressureBps"))?.parse()?)?,
            RatePpm::from_unit_interval(value(&format!("{prefix}AttentionPpm"))?.parse()?)?,
            RatePpm::from_unit_interval(value(&format!("{prefix}LiquidityStressPpm"))?.parse()?)?,
            DataQuality::from_persisted_name(value(&format!("{prefix}DataQuality"))?)
                .ok_or("invalid data quality fixture")?,
        )?)
    }

    fn hardcoded(
        attention: RatePpm,
        previous_snapshot: String,
    ) -> Result<ParticipantLiquidityInput, MarketError> {
        ParticipantLiquidityInput::new(
            1,
            "participant.liquidity.0001".to_owned(),
            "participant.open.0001".to_owned(),
            "1ae9feea5336afb8327205eabef191128222143883695849629aaf5026c2adf8".to_owned(),
            "equity:aaa".to_owned(),
            42,
            7,
            "0000000001".to_owned(),
            -20261202,
            "c".repeat(64),
            3,
            9,
            "d".repeat(64),
            "f".repeat(64),
            previous_snapshot,
            "e".repeat(64),
            1,
            RatePpm::from_ppm(-100_000)?,
            RatePpm::from_ppm(125_000)?,
            RatePpm::from_ppm(0)?,
            RatePpm::from_unit_interval(500_000)?,
            RatePpm::from_unit_interval(300_000)?,
            RatePpm::from_unit_interval(200_000)?,
            Quantity::from_units(900)?,
            RateBps::from_minor_units(6_789)?,
            attention,
            RatePpm::from_unit_interval(200_000)?,
            DataQuality::Valid,
        )
    }

    #[test]
    fn participant_liquidity_hashes_match_java() -> Result<(), Box<dyn std::error::Error>> {
        for prefix in ["genesis", "linked"] {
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
    fn participant_liquidity_rejects_bad_unit_and_previous_hash(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let bad_attention = match hardcoded(RatePpm::from_ppm(1_000_001)?, "0".repeat(64)) {
            Ok(_) => return Err("out-of-range attention unexpectedly accepted".into()),
            Err(failure) => failure,
        };
        assert_eq!(bad_attention.code(), MarketErrorCode::InvalidRate);

        let bad_previous = match hardcoded(
            RatePpm::from_unit_interval(800_000)?,
            "not-a-hash".to_owned(),
        ) {
            Ok(_) => return Err("malformed previous snapshot hash unexpectedly accepted".into()),
            Err(failure) => failure,
        };
        assert_eq!(bad_previous.code(), MarketErrorCode::InvalidHash);
        Ok(())
    }
}
