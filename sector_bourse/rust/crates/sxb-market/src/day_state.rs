//! 每日流动性预算、tick 分配、累计消耗和规范状态哈希。
//! 边界：只保存不可变日状态并验证预算单调性，不模拟参与者或生成报价。
//! 风险：tick 数组长度、累计预算和 consumed cursor 必须符合冻结状态机合同。

use super::{
    error, map_canonical, require_lower_identifier, require_non_genesis_hash, to_i64, MarketError,
    MarketErrorCode, MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use sxb_canonical::CanonicalWriter;
use sxb_types::{Quantity, RatePpm};

const DOMAIN: &str = "LIQUIDITY_DAY_STATE_V1";

/// 不可变每日流动性预算, 分配, 且消耗状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LiquidityDayState {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    day_id: u64,
    generation_id: String,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    base_volume_at_open: Quantity,
    ticks_per_day: u32,
    tick_allocation_policy_version: u64,
    tick_allocation_policy_hash: String,
    tick_cumulative_budget: Vec<Quantity>,
    tick_budget: Vec<Quantity>,
    tick_allocation_curve_hash: String,
    effective_player_participation_ppm: RatePpm,
    daily_player_budget: Quantity,
    daily_player_consumed: Quantity,
    tick_consumed: Vec<Quantity>,
    tick_cursor: u64,
    last_committed_fill_seq: u64,
    state_version: u64,
    liquidity_day_state_hash: String,
}

impl LiquidityDayState {
    /// 创建一个完整地已校验日状态且 派生其 规范哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        schema_version: u32,
        canonical_encoding_version: u32,
        instrument_id: String,
        day_id: u64,
        generation_id: String,
        liquidity_policy_version: u64,
        liquidity_policy_hash: String,
        participant_open_input_id: String,
        participant_open_input_hash: String,
        base_volume_at_open: Quantity,
        ticks_per_day: u32,
        tick_allocation_policy_version: u64,
        tick_allocation_policy_hash: String,
        tick_cumulative_budget: Vec<Quantity>,
        tick_budget: Vec<Quantity>,
        tick_allocation_curve_hash: String,
        effective_player_participation_ppm: RatePpm,
        daily_player_budget: Quantity,
        daily_player_consumed: Quantity,
        tick_consumed: Vec<Quantity>,
        tick_cursor: u64,
        last_committed_fill_seq: u64,
        state_version: u64,
    ) -> Result<Self, MarketError> {
        if schema_version != MARKET_SCHEMA_VERSION
            || canonical_encoding_version != MARKET_CANONICAL_ENCODING_VERSION
        {
            return Err(error(
                MarketErrorCode::InvalidVersion,
                "LiquidityDayState schema or canonical encoding version mismatch",
            ));
        }
        if ticks_per_day == 0 {
            return Err(error(
                MarketErrorCode::InvalidState,
                "ticksPerDay must be positive",
            ));
        }
        let instrument_id = require_lower_identifier(instrument_id, "instrumentId", 64)?;
        let generation_id = require_generation_id(generation_id)?;
        let participant_open_input_id =
            require_lower_identifier(participant_open_input_id, "participantOpenInputId", 96)?;
        let liquidity_policy_hash =
            require_non_genesis_hash(liquidity_policy_hash, "liquidityPolicyHash")?;
        let participant_open_input_hash =
            require_non_genesis_hash(participant_open_input_hash, "participantOpenInputHash")?;
        let tick_allocation_policy_hash =
            require_non_genesis_hash(tick_allocation_policy_hash, "tickAllocationPolicyHash")?;
        let tick_allocation_curve_hash =
            require_non_genesis_hash(tick_allocation_curve_hash, "tickAllocationCurveHash")?;
        if !(0..=1_000_000).contains(&effective_player_participation_ppm.ppm()) {
            return Err(error(
                MarketErrorCode::InvalidRate,
                "effectivePlayerParticipationPpm must be in [0, 1000000]",
            ));
        }
        let mut state = Self {
            schema_version,
            canonical_encoding_version,
            instrument_id,
            day_id,
            generation_id,
            liquidity_policy_version,
            liquidity_policy_hash,
            participant_open_input_id,
            participant_open_input_hash,
            base_volume_at_open,
            ticks_per_day,
            tick_allocation_policy_version,
            tick_allocation_policy_hash,
            tick_cumulative_budget,
            tick_budget,
            tick_allocation_curve_hash,
            effective_player_participation_ppm,
            daily_player_budget,
            daily_player_consumed,
            tick_consumed,
            tick_cursor,
            last_committed_fill_seq,
            state_version,
            liquidity_day_state_hash: String::new(),
        };
        state.validate_algebra()?;
        state.liquidity_day_state_hash = state.compute_hash()?;
        Ok(state)
    }

    /// 返回派生状态带有 progressed cursor 且消耗。
    #[allow(clippy::too_many_arguments)]
    pub fn with_progress(
        &self,
        daily_player_consumed: Quantity,
        tick_consumed: Vec<Quantity>,
        tick_cursor: u64,
        last_committed_fill_seq: u64,
        state_version: u64,
    ) -> Result<Self, MarketError> {
        Self::new(
            self.schema_version,
            self.canonical_encoding_version,
            self.instrument_id.clone(),
            self.day_id,
            self.generation_id.clone(),
            self.liquidity_policy_version,
            self.liquidity_policy_hash.clone(),
            self.participant_open_input_id.clone(),
            self.participant_open_input_hash.clone(),
            self.base_volume_at_open,
            self.ticks_per_day,
            self.tick_allocation_policy_version,
            self.tick_allocation_policy_hash.clone(),
            self.tick_cumulative_budget.clone(),
            self.tick_budget.clone(),
            self.tick_allocation_curve_hash.clone(),
            self.effective_player_participation_ppm,
            self.daily_player_budget,
            daily_player_consumed,
            tick_consumed,
            tick_cursor,
            last_committed_fill_seq,
            state_version,
        )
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

    /// 返回冻结期初基准 volume。
    #[must_use]
    pub const fn base_volume_at_open(&self) -> Quantity {
        self.base_volume_at_open
    }

    /// 返回编号的 tick 在日。
    #[must_use]
    pub const fn ticks_per_day(&self) -> u32 {
        self.ticks_per_day
    }

    /// 返回 tick 分配策略版本。
    #[must_use]
    pub const fn tick_allocation_policy_version(&self) -> u64 {
        self.tick_allocation_policy_version
    }

    /// 返回 tick 分配策略哈希。
    #[must_use]
    pub fn tick_allocation_policy_hash(&self) -> &str {
        &self.tick_allocation_policy_hash
    }

    /// 返回 cumulative tick budgets。
    #[must_use]
    pub fn tick_cumulative_budget(&self) -> &[Quantity] {
        &self.tick_cumulative_budget
    }

    /// 返回 per-tick budgets。
    #[must_use]
    pub fn tick_budget(&self) -> &[Quantity] {
        &self.tick_budget
    }

    /// 返回 tick 分配曲线哈希。
    #[must_use]
    pub fn tick_allocation_curve_hash(&self) -> &str {
        &self.tick_allocation_curve_hash
    }

    /// 返回 effective 玩家参与率。
    #[must_use]
    pub const fn effective_player_participation_ppm(&self) -> RatePpm {
        self.effective_player_participation_ppm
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

    /// 返回 per-tick 已消耗 budgets。
    #[must_use]
    pub fn tick_consumed(&self) -> &[Quantity] {
        &self.tick_consumed
    }

    /// 返回下一个 unprocessed tick。
    #[must_use]
    pub const fn tick_cursor(&self) -> u64 {
        self.tick_cursor
    }

    /// 返回最后已提交成交序列。
    #[must_use]
    pub const fn last_committed_fill_seq(&self) -> u64 {
        self.last_committed_fill_seq
    }

    /// 返回状态版本。
    #[must_use]
    pub const fn state_version(&self) -> u64 {
        self.state_version
    }

    /// 返回派生规范日-状态哈希。
    #[must_use]
    pub fn liquidity_day_state_hash(&self) -> &str {
        &self.liquidity_day_state_hash
    }

    /// 重新计算规范哈希。
    pub fn recompute_hash(&self) -> Result<String, MarketError> {
        self.compute_hash()
    }

    fn validate_algebra(&self) -> Result<(), MarketError> {
        let count = self.tick_cumulative_budget.len();
        if self.tick_budget.len() != count
            || self.tick_consumed.len() != count
            || count != usize::try_from(self.ticks_per_day).unwrap_or(usize::MAX)
        {
            return Err(error(
                MarketErrorCode::InvalidState,
                "tick budget lists must have lengths equal to ticksPerDay",
            ));
        }
        if self.tick_cursor > u64::from(self.ticks_per_day) {
            return Err(error(
                MarketErrorCode::InvalidState,
                "tickCursor must be in [0, ticksPerDay]",
            ));
        }
        let mut previous_cumulative = 0_i64;
        let mut budget_total = 0_i64;
        let mut consumed_total = 0_i64;
        for index in 0..count {
            let cumulative = self.tick_cumulative_budget[index].units();
            let budget = self.tick_budget[index].units();
            let consumed = self.tick_consumed[index].units();
            if index > 0 && cumulative < previous_cumulative {
                return Err(error(
                    MarketErrorCode::InvalidState,
                    "tickCumulativeBudget must be non-decreasing",
                ));
            }
            let expected_budget = if index == 0 {
                cumulative
            } else {
                cumulative.checked_sub(previous_cumulative).ok_or_else(|| {
                    error(
                        MarketErrorCode::InvalidState,
                        "tick cumulative budget overflow",
                    )
                })?
            };
            if budget != expected_budget || consumed > budget {
                return Err(error(
                    MarketErrorCode::InvalidState,
                    "tick budget or consumption algebra mismatch",
                ));
            }
            if u64::try_from(index).unwrap_or(u64::MAX) >= self.tick_cursor && consumed != 0 {
                return Err(error(
                    MarketErrorCode::InvalidState,
                    "tickConsumed must be zero at and after tickCursor",
                ));
            }
            budget_total = budget_total
                .checked_add(budget)
                .ok_or_else(|| error(MarketErrorCode::InvalidState, "tick budget sum overflow"))?;
            consumed_total = consumed_total.checked_add(consumed).ok_or_else(|| {
                error(MarketErrorCode::InvalidState, "tick consumed sum overflow")
            })?;
            previous_cumulative = cumulative;
        }
        if budget_total != self.daily_player_budget.units()
            || previous_cumulative != self.daily_player_budget.units()
            || consumed_total != self.daily_player_consumed.units()
            || self.daily_player_budget.units() > self.base_volume_at_open.units()
            || self.daily_player_consumed.units() > self.daily_player_budget.units()
        {
            return Err(error(
                MarketErrorCode::InvalidState,
                "daily budget totals or opening-volume algebra mismatch",
            ));
        }
        Ok(())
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
            .signed_long("dayId", to_i64(self.day_id)?)
            .map_err(map_canonical)?;
        tagged_text(&mut writer, "generationId", &self.generation_id)?;
        writer
            .signed_long(
                "liquidityPolicyVersion",
                to_i64(self.liquidity_policy_version)?,
            )
            .map_err(map_canonical)?;
        writer
            .hash_reference("liquidityPolicyHash", &self.liquidity_policy_hash)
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
        writer
            .signed_long("baseVolumeAtOpen", self.base_volume_at_open.units())
            .map_err(map_canonical)?;
        writer
            .unsigned_int("ticksPerDay", self.ticks_per_day)
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "tickAllocationPolicyVersion",
                to_i64(self.tick_allocation_policy_version)?,
            )
            .map_err(map_canonical)?;
        writer
            .hash_reference(
                "tickAllocationPolicyHash",
                &self.tick_allocation_policy_hash,
            )
            .map_err(map_canonical)?;
        writer
            .signed_long_list(
                "tickCumulativeBudget",
                &self
                    .tick_cumulative_budget
                    .iter()
                    .map(|value| value.units())
                    .collect::<Vec<_>>(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long_list(
                "tickBudget",
                &self
                    .tick_budget
                    .iter()
                    .map(|value| value.units())
                    .collect::<Vec<_>>(),
            )
            .map_err(map_canonical)?;
        writer
            .hash_reference("tickAllocationCurveHash", &self.tick_allocation_curve_hash)
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "effectivePlayerParticipationPpm",
                self.effective_player_participation_ppm.ppm(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long("dailyPlayerBudget", self.daily_player_budget.units())
            .map_err(map_canonical)?;
        writer
            .signed_long("dailyPlayerConsumed", self.daily_player_consumed.units())
            .map_err(map_canonical)?;
        writer
            .signed_long_list(
                "tickConsumed",
                &self
                    .tick_consumed
                    .iter()
                    .map(|value| value.units())
                    .collect::<Vec<_>>(),
            )
            .map_err(map_canonical)?;
        writer
            .signed_long("tickCursor", to_i64(self.tick_cursor)?)
            .map_err(map_canonical)?;
        writer
            .signed_long(
                "lastCommittedFillSeq",
                to_i64(self.last_committed_fill_seq)?,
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

    const FIXTURE: &str =
        include_str!("../../../fixtures/market/liquidity-day-state-v1.properties");

    fn value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    fn quantities(key: &str) -> Result<Vec<Quantity>, Box<dyn std::error::Error>> {
        value(key)?
            .split(',')
            .map(|part| Ok(Quantity::from_units(part.parse()?)?))
            .collect()
    }

    fn fixture_state() -> Result<LiquidityDayState, Box<dyn std::error::Error>> {
        Ok(LiquidityDayState::new(
            value("SchemaVersion")?.parse()?,
            value("CanonicalEncodingVersion")?.parse()?,
            value("InstrumentId")?.to_owned(),
            value("DayId")?.parse()?,
            value("GenerationId")?.to_owned(),
            value("LiquidityPolicyVersion")?.parse()?,
            value("LiquidityPolicyHash")?.to_owned(),
            value("ParticipantOpenInputId")?.to_owned(),
            value("ParticipantOpenInputHash")?.to_owned(),
            Quantity::from_units(value("BaseVolumeAtOpen")?.parse()?)?,
            value("TicksPerDay")?.parse()?,
            value("TickAllocationPolicyVersion")?.parse()?,
            value("TickAllocationPolicyHash")?.to_owned(),
            quantities("TickCumulativeBudget")?,
            quantities("TickBudget")?,
            value("TickAllocationCurveHash")?.to_owned(),
            RatePpm::from_unit_interval(value("EffectivePlayerParticipationPpm")?.parse()?)?,
            Quantity::from_units(value("DailyPlayerBudget")?.parse()?)?,
            Quantity::from_units(value("DailyPlayerConsumed")?.parse()?)?,
            quantities("TickConsumed")?,
            value("TickCursor")?.parse()?,
            value("LastCommittedFillSeq")?.parse()?,
            value("StateVersion")?.parse()?,
        )?)
    }

    fn hardcoded(
        daily_consumed: i64,
        tick_consumed: Vec<Quantity>,
        tick_cursor: u64,
    ) -> Result<LiquidityDayState, MarketError> {
        LiquidityDayState::new(
            1,
            1,
            "equity:aaa".to_owned(),
            1,
            "0000000001".to_owned(),
            2,
            "b".repeat(64),
            "participant.open.0001".to_owned(),
            "d".repeat(64),
            Quantity::from_units(1_000_000)?,
            3,
            1,
            "f".repeat(64),
            vec![
                Quantity::from_units(400_000)?,
                Quantity::from_units(700_000)?,
                Quantity::from_units(1_000_000)?,
            ],
            vec![
                Quantity::from_units(400_000)?,
                Quantity::from_units(300_000)?,
                Quantity::from_units(300_000)?,
            ],
            "c".repeat(64),
            RatePpm::from_unit_interval(500_000)?,
            Quantity::from_units(1_000_000)?,
            Quantity::from_units(daily_consumed)?,
            tick_consumed,
            tick_cursor,
            2,
            3,
        )
    }

    #[test]
    fn liquidity_day_state_hash_matches_java() -> Result<(), Box<dyn std::error::Error>> {
        let state = fixture_state()?;
        assert_eq!(state.liquidity_day_state_hash(), value("ExpectedHash")?);
        assert_eq!(state.recompute_hash()?, value("ExpectedHash")?);
        Ok(())
    }

    #[test]
    fn day_state_progress_changes_hash_and_preserves_algebra(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let state = fixture_state()?;
        let progressed = state.with_progress(
            Quantity::from_units(200_000)?,
            vec![
                Quantity::from_units(200_000)?,
                Quantity::from_units(0)?,
                Quantity::from_units(0)?,
            ],
            1,
            3,
            4,
        )?;
        assert_eq!(progressed.state_version(), 4);
        assert_ne!(
            progressed.liquidity_day_state_hash(),
            state.liquidity_day_state_hash()
        );
        Ok(())
    }

    #[test]
    fn day_state_rejects_mismatched_daily_and_tick_consumption(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let failure = match hardcoded(
            100_000,
            vec![
                Quantity::from_units(200_000)?,
                Quantity::from_units(0)?,
                Quantity::from_units(0)?,
            ],
            1,
        ) {
            Ok(_) => return Err("mismatched day-state totals unexpectedly accepted".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), MarketErrorCode::InvalidState);
        Ok(())
    }
}
