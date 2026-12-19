//! 单个 tick 的不可变流动性快照及规范状态哈希。
//! 边界：值绑定 bid/ask、点差、预算、冲击投影和上游引用，不生成报价或写成交。
//! 风险：价格范围、预算上限、状态版本和字段顺序必须符合冻结快照合同。

use super::{
    error, map_canonical, require_lower_identifier, require_non_genesis_hash,
    require_non_negative_rate, require_within_cap, to_i64, MarketError, MarketErrorCode,
    MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use std::collections::BTreeMap;
use sxb_canonical::CanonicalWriter;
use sxb_types::{Price, Quantity, RateBps};

const DOMAIN: &str = "LIQUIDITY_SNAPSHOT_V1";

/// 不可变最终 per-tick 流动性快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquiditySnapshot {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    tick: u64,
    day_id: u64,
    generation_id: String,
    clean_mark: Price,
    bid: Price,
    ask: Price,
    spread_bps: RateBps,
    effective_spread_bps: RateBps,
    lot_size_units: Quantity,
    base_volume_at_open: Quantity,
    tick_budget: Quantity,
    daily_player_budget: Quantity,
    daily_player_consumed: Quantity,
    permanent_impact: RateBps,
    temporary_impact_cap_bps: RateBps,
    permanent_impact_cap_bps: RateBps,
    inventory_pressure_bps: RateBps,
    inventory_pressure_cap_bps: RateBps,
    impact_state_version: u64,
    impact_state_hash: String,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    market_base_snapshot_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    participant_liquidity_input_id: String,
    participant_liquidity_input_hash: String,
    state_version: u64,
    snapshot_hash: String,
}

impl LiquiditySnapshot {
    /// 创建一个完整地已校验流动性快照且 派生其 规范哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        schema_version: u32,
        canonical_encoding_version: u32,
        instrument_id: String,
        tick: u64,
        day_id: u64,
        generation_id: String,
        clean_mark: Price,
        bid: Price,
        ask: Price,
        spread_bps: RateBps,
        effective_spread_bps: RateBps,
        lot_size_units: Quantity,
        base_volume_at_open: Quantity,
        tick_budget: Quantity,
        daily_player_budget: Quantity,
        daily_player_consumed: Quantity,
        permanent_impact: RateBps,
        temporary_impact_cap_bps: RateBps,
        permanent_impact_cap_bps: RateBps,
        inventory_pressure_bps: RateBps,
        inventory_pressure_cap_bps: RateBps,
        impact_state_version: u64,
        impact_state_hash: String,
        liquidity_policy_version: u64,
        liquidity_policy_hash: String,
        market_base_snapshot_hash: String,
        participant_open_input_id: String,
        participant_open_input_hash: String,
        participant_liquidity_input_id: String,
        participant_liquidity_input_hash: String,
        state_version: u64,
    ) -> Result<Self, MarketError> {
        if schema_version != MARKET_SCHEMA_VERSION
            || canonical_encoding_version != MARKET_CANONICAL_ENCODING_VERSION
        {
            return Err(error(
                MarketErrorCode::InvalidVersion,
                "LiquiditySnapshot schema or canonical encoding version mismatch",
            ));
        }
        let instrument_id = require_lower_identifier(instrument_id, "instrumentId", 64)?;
        let generation_id = require_generation_id(generation_id)?;
        if ask.raw() < bid.raw() {
            return Err(error(
                MarketErrorCode::InvalidState,
                "ask must not be below bid",
            ));
        }
        let spread_bps = require_non_negative_rate(spread_bps, "spreadBps")?;
        let effective_spread_bps =
            require_non_negative_rate(effective_spread_bps, "effectiveSpreadBps")?;
        if lot_size_units.units() <= 0 {
            return Err(error(
                MarketErrorCode::InvalidState,
                "lotSizeUnits must be positive",
            ));
        }
        if daily_player_budget.units() > base_volume_at_open.units() {
            return Err(error(
                MarketErrorCode::InvalidState,
                "dailyPlayerBudget must not exceed baseVolumeAtOpen",
            ));
        }
        if tick_budget.units() > daily_player_budget.units() {
            return Err(error(
                MarketErrorCode::InvalidState,
                "tickBudget must not exceed dailyPlayerBudget",
            ));
        }
        if daily_player_consumed.units() > daily_player_budget.units() {
            return Err(error(
                MarketErrorCode::InvalidState,
                "dailyPlayerConsumed must not exceed dailyPlayerBudget",
            ));
        }
        let temporary_impact_cap_bps =
            require_non_negative_rate(temporary_impact_cap_bps, "temporaryImpactCapBps")?;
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
        let impact_state_hash = require_non_genesis_hash(impact_state_hash, "impactStateHash")?;
        let liquidity_policy_hash =
            require_non_genesis_hash(liquidity_policy_hash, "liquidityPolicyHash")?;
        let market_base_snapshot_hash =
            require_non_genesis_hash(market_base_snapshot_hash, "marketBaseSnapshotHash")?;
        let participant_open_input_id =
            require_lower_identifier(participant_open_input_id, "participantOpenInputId", 96)?;
        let participant_open_input_hash =
            require_non_genesis_hash(participant_open_input_hash, "participantOpenInputHash")?;
        let participant_liquidity_input_id = require_lower_identifier(
            participant_liquidity_input_id,
            "participantLiquidityInputId",
            96,
        )?;
        let participant_liquidity_input_hash = require_non_genesis_hash(
            participant_liquidity_input_hash,
            "participantLiquidityInputHash",
        )?;
        let mut snapshot = Self {
            schema_version,
            canonical_encoding_version,
            instrument_id,
            tick,
            day_id,
            generation_id,
            clean_mark,
            bid,
            ask,
            spread_bps,
            effective_spread_bps,
            lot_size_units,
            base_volume_at_open,
            tick_budget,
            daily_player_budget,
            daily_player_consumed,
            permanent_impact,
            temporary_impact_cap_bps,
            permanent_impact_cap_bps,
            inventory_pressure_bps,
            inventory_pressure_cap_bps,
            impact_state_version,
            impact_state_hash,
            liquidity_policy_version,
            liquidity_policy_hash,
            market_base_snapshot_hash,
            participant_open_input_id,
            participant_open_input_hash,
            participant_liquidity_input_id,
            participant_liquidity_input_hash,
            state_version,
            snapshot_hash: String::new(),
        };
        snapshot.snapshot_hash = snapshot.compute_hash()?;
        Ok(snapshot)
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

    /// 返回快照 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回快照日 身份。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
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

    /// 返回 bid。
    #[must_use]
    pub const fn bid(&self) -> Price {
        self.bid
    }

    /// 返回 ask。
    #[must_use]
    pub const fn ask(&self) -> Price {
        self.ask
    }

    /// 返回基准 spread。
    #[must_use]
    pub const fn spread_bps(&self) -> RateBps {
        self.spread_bps
    }

    /// 返回 effective spread。
    #[must_use]
    pub const fn effective_spread_bps(&self) -> RateBps {
        self.effective_spread_bps
    }

    /// 返回交易批次 size。
    #[must_use]
    pub const fn lot_size_units(&self) -> Quantity {
        self.lot_size_units
    }

    /// 返回冻结期初基准 volume。
    #[must_use]
    pub const fn base_volume_at_open(&self) -> Quantity {
        self.base_volume_at_open
    }

    /// 返回 tick 预算。
    #[must_use]
    pub const fn tick_budget(&self) -> Quantity {
        self.tick_budget
    }

    /// 返回每日玩家预算。
    #[must_use]
    pub const fn daily_player_budget(&self) -> Quantity {
        self.daily_player_budget
    }

    /// 返回已消耗每日玩家预算。
    #[must_use]
    pub const fn daily_player_consumed(&self) -> Quantity {
        self.daily_player_consumed
    }

    /// 返回永久冲击投影。
    #[must_use]
    pub const fn permanent_impact(&self) -> RateBps {
        self.permanent_impact
    }

    /// 返回 temporary 冲击上限。
    #[must_use]
    pub const fn temporary_impact_cap_bps(&self) -> RateBps {
        self.temporary_impact_cap_bps
    }

    /// 返回永久冲击上限。
    #[must_use]
    pub const fn permanent_impact_cap_bps(&self) -> RateBps {
        self.permanent_impact_cap_bps
    }

    /// 返回库存压力投影。
    #[must_use]
    pub const fn inventory_pressure_bps(&self) -> RateBps {
        self.inventory_pressure_bps
    }

    /// 返回库存压力上限。
    #[must_use]
    pub const fn inventory_pressure_cap_bps(&self) -> RateBps {
        self.inventory_pressure_cap_bps
    }

    /// 返回 projected 冲击-状态版本。
    #[must_use]
    pub const fn impact_state_version(&self) -> u64 {
        self.impact_state_version
    }

    /// 返回 projected 冲击-状态哈希。
    #[must_use]
    pub fn impact_state_hash(&self) -> &str {
        &self.impact_state_hash
    }

    /// 返回流动性策略版本。
    #[must_use]
    pub const fn liquidity_policy_version(&self) -> u64 {
        self.liquidity_policy_version
    }

    /// 返回流动性策略哈希。
    #[must_use]
    pub fn liquidity_policy_hash(&self) -> &str {
        &self.liquidity_policy_hash
    }

    /// 返回 market-base 快照哈希。
    #[must_use]
    pub fn market_base_snapshot_hash(&self) -> &str {
        &self.market_base_snapshot_hash
    }

    /// 返回参与者开盘-输入身份。
    #[must_use]
    pub fn participant_open_input_id(&self) -> &str {
        &self.participant_open_input_id
    }

    /// 返回参与者开盘-输入哈希。
    #[must_use]
    pub fn participant_open_input_hash(&self) -> &str {
        &self.participant_open_input_hash
    }

    /// 返回参与者流动性-输入身份。
    #[must_use]
    pub fn participant_liquidity_input_id(&self) -> &str {
        &self.participant_liquidity_input_id
    }

    /// 返回参与者流动性-输入哈希。
    #[must_use]
    pub fn participant_liquidity_input_hash(&self) -> &str {
        &self.participant_liquidity_input_hash
    }

    /// 返回快照状态版本。
    #[must_use]
    pub const fn state_version(&self) -> u64 {
        self.state_version
    }

    /// 返回派生规范快照哈希。
    #[must_use]
    pub fn snapshot_hash(&self) -> &str {
        &self.snapshot_hash
    }

    /// 重新计算规范快照哈希。
    pub fn recompute_hash(&self) -> Result<String, MarketError> {
        self.compute_hash()
    }

    /// 按公司目录股票身份与显式派生哈希映射重建流动性快照。
    ///
    /// 股票工具改变时必须同时提供旧→新 impact/open hash；非股票工具和非股票哈希引用保持不变。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
        impact_state_hashes: &BTreeMap<String, String>,
        participant_open_input_hashes: &BTreeMap<String, String>,
    ) -> Result<Self, MarketError> {
        if !self.instrument_id.starts_with("equity:") && !self.instrument_id.starts_with("eq.") {
            return Ok(self.clone());
        }
        let target_instrument = instrument_ids.get(&self.instrument_id).ok_or_else(|| {
            error(
                MarketErrorCode::InvalidState,
                "missing company catalog migration mapping for instrumentId",
            )
        })?;
        if target_instrument == &self.instrument_id {
            return Ok(self.clone());
        }
        let impact_state_hash = impact_state_hashes
            .get(&self.impact_state_hash)
            .ok_or_else(|| {
                error(
                    MarketErrorCode::InvalidState,
                    "missing company catalog migration mapping for impactStateHash",
                )
            })?;
        let participant_open_input_hash = participant_open_input_hashes
            .get(&self.participant_open_input_hash)
            .ok_or_else(|| {
                error(
                    MarketErrorCode::InvalidState,
                    "missing company catalog migration mapping for participantOpenInputHash",
                )
            })?;
        Self::new(
            self.schema_version,
            self.canonical_encoding_version,
            target_instrument.clone(),
            self.tick,
            self.day_id,
            self.generation_id.clone(),
            self.clean_mark,
            self.bid,
            self.ask,
            self.spread_bps,
            self.effective_spread_bps,
            self.lot_size_units,
            self.base_volume_at_open,
            self.tick_budget,
            self.daily_player_budget,
            self.daily_player_consumed,
            self.permanent_impact,
            self.temporary_impact_cap_bps,
            self.permanent_impact_cap_bps,
            self.inventory_pressure_bps,
            self.inventory_pressure_cap_bps,
            self.impact_state_version,
            impact_state_hash.clone(),
            self.liquidity_policy_version,
            self.liquidity_policy_hash.clone(),
            self.market_base_snapshot_hash.clone(),
            self.participant_open_input_id.clone(),
            participant_open_input_hash.clone(),
            self.participant_liquidity_input_id.clone(),
            self.participant_liquidity_input_hash.clone(),
            self.state_version,
        )
    }

    fn compute_hash(&self) -> Result<String, MarketError> {
        let mut writer = CanonicalWriter::new(DOMAIN).map_err(map_canonical)?;
        writer
            .unsigned_int("schemaVersion", self.schema_version)
            .map_err(map_canonical)?;
        writer
            .unsigned_int("canonicalEncodingVersion", self.canonical_encoding_version)
            .map_err(map_canonical)?;
        tagged_text(&mut writer, "instrumentId", &self.instrument_id)?;
        writer
            .signed_long("tick", to_i64(self.tick)?)
            .map_err(map_canonical)?;
        writer
            .signed_long("dayId", to_i64(self.day_id)?)
            .map_err(map_canonical)?;
        tagged_text(&mut writer, "generationId", &self.generation_id)?;
        writer
            .signed_long("cleanMark", self.clean_mark.raw())
            .map_err(map_canonical)?;
        writer
            .signed_long("bid", self.bid.raw())
            .map_err(map_canonical)?;
        writer
            .signed_long("ask", self.ask.raw())
            .map_err(map_canonical)?;
        writer
            .signed_long("spreadBps", self.spread_bps.minor_units())
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "effectiveSpreadBps",
                self.effective_spread_bps.minor_units(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long("lotSizeUnits", self.lot_size_units.units())
            .map_err(map_canonical)?;
        writer
            .signed_long("baseVolumeAtOpen", self.base_volume_at_open.units())
            .map_err(map_canonical)?;
        writer
            .signed_long("tickBudget", self.tick_budget.units())
            .map_err(map_canonical)?;
        writer
            .signed_long("dailyPlayerBudget", self.daily_player_budget.units())
            .map_err(map_canonical)?;
        writer
            .signed_long("dailyPlayerConsumed", self.daily_player_consumed.units())
            .map_err(map_canonical)?;
        writer
            .signed_long("permanentImpact", self.permanent_impact.minor_units())
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "temporaryImpactCapBps",
                self.temporary_impact_cap_bps.minor_units(),
            )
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
            .signed_long("impactStateVersion", to_i64(self.impact_state_version)?)
            .map_err(map_canonical)?;
        writer
            .hash_reference("impactStateHash", &self.impact_state_hash)
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "liquidityPolicyVersion",
                to_i64(self.liquidity_policy_version)?,
            )
            .map_err(map_canonical)?;
        writer
            .hash_reference("liquidityPolicyHash", &self.liquidity_policy_hash)
            .map_err(map_canonical)?;
        writer
            .hash_reference("marketBaseSnapshotHash", &self.market_base_snapshot_hash)
            .map_err(map_canonical)?;
        tagged_text(
            &mut writer,
            "participantOpenInputId",
            &self.participant_open_input_id,
        )?;
        writer
            .hash_reference(
                "participantOpenInputHash",
                &self.participant_open_input_hash,
            )
            .map_err(map_canonical)?;
        tagged_text(
            &mut writer,
            "participantLiquidityInputId",
            &self.participant_liquidity_input_id,
        )?;
        writer
            .hash_reference(
                "participantLiquidityInputHash",
                &self.participant_liquidity_input_hash,
            )
            .map_err(map_canonical)?;
        writer
            .signed_long("stateVersion", to_i64(self.state_version)?)
            .map_err(map_canonical)?;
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

fn tagged_text(writer: &mut CanonicalWriter, tag: &str, value: &str) -> Result<(), MarketError> {
    writer.text(tag).map_err(map_canonical)?;
    writer.text(value).map_err(map_canonical)
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIXTURE: &str = include_str!("../../../fixtures/market/liquidity-snapshot-v1.properties");

    fn value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    fn fixture_snapshot() -> Result<LiquiditySnapshot, Box<dyn std::error::Error>> {
        Ok(LiquiditySnapshot::new(
            value("SchemaVersion")?.parse()?,
            value("CanonicalEncodingVersion")?.parse()?,
            value("InstrumentId")?.to_owned(),
            value("Tick")?.parse()?,
            value("DayId")?.parse()?,
            value("GenerationId")?.to_owned(),
            Price::from_raw(value("CleanMark")?.parse()?)?,
            Price::from_raw(value("Bid")?.parse()?)?,
            Price::from_raw(value("Ask")?.parse()?)?,
            RateBps::from_minor_units(value("SpreadBps")?.parse()?)?,
            RateBps::from_minor_units(value("EffectiveSpreadBps")?.parse()?)?,
            Quantity::from_units(value("LotSizeUnits")?.parse()?)?,
            Quantity::from_units(value("BaseVolumeAtOpen")?.parse()?)?,
            Quantity::from_units(value("TickBudget")?.parse()?)?,
            Quantity::from_units(value("DailyPlayerBudget")?.parse()?)?,
            Quantity::from_units(value("DailyPlayerConsumed")?.parse()?)?,
            RateBps::from_minor_units(value("PermanentImpact")?.parse()?)?,
            RateBps::from_minor_units(value("TemporaryImpactCapBps")?.parse()?)?,
            RateBps::from_minor_units(value("PermanentImpactCapBps")?.parse()?)?,
            RateBps::from_minor_units(value("InventoryPressureBps")?.parse()?)?,
            RateBps::from_minor_units(value("InventoryPressureCapBps")?.parse()?)?,
            value("ImpactStateVersion")?.parse()?,
            value("ImpactStateHash")?.to_owned(),
            value("LiquidityPolicyVersion")?.parse()?,
            value("LiquidityPolicyHash")?.to_owned(),
            value("MarketBaseSnapshotHash")?.to_owned(),
            value("ParticipantOpenInputId")?.to_owned(),
            value("ParticipantOpenInputHash")?.to_owned(),
            value("ParticipantLiquidityInputId")?.to_owned(),
            value("ParticipantLiquidityInputHash")?.to_owned(),
            value("StateVersion")?.parse()?,
        )?)
    }

    fn hardcoded(ask: Price, impact_state_hash: String) -> Result<LiquiditySnapshot, MarketError> {
        LiquiditySnapshot::new(
            1,
            1,
            "equity:aaa".to_owned(),
            5,
            2,
            "0000000001".to_owned(),
            Price::from_raw(100_000)?,
            Price::from_raw(99_900)?,
            ask,
            RateBps::from_minor_units(10_000)?,
            RateBps::from_minor_units(12_000)?,
            Quantity::from_units(1)?,
            Quantity::from_units(1_000_000)?,
            Quantity::from_units(10_000)?,
            Quantity::from_units(100_000)?,
            Quantity::from_units(5_000)?,
            RateBps::from_minor_units(25_000)?,
            RateBps::from_minor_units(50_000)?,
            RateBps::from_minor_units(50_000)?,
            RateBps::from_minor_units(-40_000)?,
            RateBps::from_minor_units(40_000)?,
            4,
            impact_state_hash,
            3,
            "b".repeat(64),
            "c".repeat(64),
            "participant.open.0001".to_owned(),
            "d".repeat(64),
            "participant.liquidity.0001".to_owned(),
            "e".repeat(64),
            7,
        )
    }

    #[test]
    fn liquidity_snapshot_hash_matches_java() -> Result<(), Box<dyn std::error::Error>> {
        let snapshot = fixture_snapshot()?;
        assert_eq!(snapshot.snapshot_hash(), value("ExpectedHash")?);
        assert_eq!(snapshot.recompute_hash()?, value("ExpectedHash")?);
        Ok(())
    }

    #[test]
    fn liquidity_snapshot_rejects_bad_price_order() -> Result<(), Box<dyn std::error::Error>> {
        let bad_ask = Price::from_raw(99_899)?;
        let failure = match hardcoded(
            bad_ask,
            "1379558ccae2f546093101e08dfe8a215b7ff430c18241b98ace256a5e92bc23".to_owned(),
        ) {
            Ok(_) => return Err("ask below bid unexpectedly accepted".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), MarketErrorCode::InvalidState);
        Ok(())
    }

    #[test]
    fn liquidity_snapshot_rejects_genesis_hash() -> Result<(), Box<dyn std::error::Error>> {
        let failure = match hardcoded(Price::from_raw(100_100)?, "0".repeat(64)) {
            Ok(_) => return Err("genesis snapshot hash unexpectedly accepted".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), MarketErrorCode::InvalidHash);
        Ok(())
    }

    #[test]
    fn rekey_company_catalog_requires_and_applies_derived_hash_mappings(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source = hardcoded(
            Price::from_raw(100_100)?,
            "1379558ccae2f546093101e08dfe8a215b7ff430c18241b98ace256a5e92bc23".to_owned(),
        )?;
        let old_instrument = source.instrument_id().to_owned();
        let new_instrument = "eq.company.v1.target".to_owned();
        let new_impact = "1".repeat(64);
        let new_open = "2".repeat(64);
        let instruments = BTreeMap::from([(old_instrument.clone(), new_instrument.clone())]);
        let impacts = BTreeMap::from([(source.impact_state_hash().to_owned(), new_impact.clone())]);
        let opens = BTreeMap::from([(
            source.participant_open_input_hash().to_owned(),
            new_open.clone(),
        )]);

        let migrated = source.rekey_company_catalog(&instruments, &impacts, &opens)?;
        assert_eq!(migrated.instrument_id(), new_instrument);
        assert_eq!(migrated.impact_state_hash(), new_impact);
        assert_eq!(migrated.participant_open_input_hash(), new_open);
        assert_ne!(migrated.snapshot_hash(), source.snapshot_hash());
        assert_eq!(source.instrument_id(), old_instrument);
        assert!(source
            .rekey_company_catalog(&BTreeMap::new(), &impacts, &opens)
            .is_err());
        assert!(source
            .rekey_company_catalog(&instruments, &BTreeMap::new(), &opens)
            .is_err());
        assert!(source
            .rekey_company_catalog(&instruments, &impacts, &BTreeMap::new())
            .is_err());
        Ok(())
    }
}
