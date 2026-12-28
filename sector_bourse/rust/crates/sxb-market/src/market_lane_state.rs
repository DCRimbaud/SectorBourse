//! 文件：rust/crates/sxb-market/src/market_lane_state.rs
//! 模块：sxb-market::market_lane_state
//!
//! 职责：对不可变市场 lane 及其同步集合执行 tick 推进、日终关闭和次日开盘 bundle 应用，
//! 并校验组件规范 hash、版本、时钟、预算和报价投影。所有转换只返回新值，不修改输入或共享状态。
//!
//! 失败语义：任何非法状态、时钟分歧、日界不满足、版本或算术溢出、价格转移失败都返回稳定错误；
//! 失败的集合转换不会返回部分结果。线程与生命周期：值完全由调用方持有，无全局状态、I/O、ABI 或线程策略。
//!
//! 限制：市场组合值不携带参与者上下文；bundle hash 覆盖当前组合的规范组件 hash、状态枚举与可执行价。
//! 最近修改：2026-12-19 21:15:00 +08:00。

use crate::market_price_transition::{transition_market_price_v1, MarketPriceTransitionInputV1};
use crate::{FillStagedCommitMarketStateV1, ImpactState, LiquiditySnapshot, MarketError};
use std::collections::BTreeMap;
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_types::Quantity;

const MARKET_DAY_OPEN_BUNDLE_HASH_DOMAIN_V1: &str = "SECTOR_BOURSE_MARKET_DAY_OPEN_BUNDLE_V1";

/// 市场 lane 状态转换的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum MarketLaneErrorCodeV1 {
    /// 单个 lane 的 hash、身份、预算、报价或状态投影不一致。
    InvalidState,
    /// lane 映射为空、键与状态身份不符，或与 bundle/当前集合不一致。
    LaneSetMismatch,
    /// 多 lane 的 generation、day、tick、ticksPerDay 或闭市游标不一致。
    LaneClockDiverged,
    /// lane 尚未位于可关闭的最后 tick 或完整日终边界。
    DayNotComplete,
    /// 次日开盘 bundle 的日期、生成代、游标或消耗证据不满足开盘不变量。
    InvalidDayOpenBundle,
    /// 受检整数或规范有符号 long 范围溢出。
    ArithmeticOverflow,
    /// 价格转移算法拒绝输入。
    PriceTransition,
}

impl MarketLaneErrorCodeV1 {
    /// 返回跨调用稳定的诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidState => "SXB-MARKET-LANE-STATE",
            Self::LaneSetMismatch => "SXB-MARKET-LANE-SET",
            Self::LaneClockDiverged => "SXB-MARKET-LANE-CLOCK",
            Self::DayNotComplete => "SXB-MARKET-LANE-DAY-END",
            Self::InvalidDayOpenBundle => "SXB-MARKET-LANE-DAY-OPEN",
            Self::ArithmeticOverflow => "SXB-MARKET-LANE-OVERFLOW",
            Self::PriceTransition => "SXB-MARKET-LANE-PRICE",
        }
    }
}

/// 市场 lane 状态转换失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketLaneErrorV1 {
    code: MarketLaneErrorCodeV1,
    diagnostic: String,
}

impl MarketLaneErrorV1 {
    fn new(code: MarketLaneErrorCodeV1, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> MarketLaneErrorCodeV1 {
        self.code
    }

    /// 返回稳定错误诊断码。
    #[must_use]
    pub const fn diagnostic_code(&self) -> &'static str {
        self.code.diagnostic_code()
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for MarketLaneErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.diagnostic_code(), self.diagnostic)
    }
}

impl Error for MarketLaneErrorV1 {}

/// 已校验的不可变下一市场交易日开盘 bundle。
///
/// 构造时要求 lane 非空、键与状态身份一致、全部 lane 位于指定日期的 tick 0 和空游标、
/// 消耗证据全为零且共享同一 generation。排序映射同时固定了规范 hash 的字段顺序。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketDayOpenBundleV1 {
    day_id: u64,
    markets: BTreeMap<String, FillStagedCommitMarketStateV1>,
    instrument_ids: Vec<String>,
    bundle_hash: String,
}

/// 次日开盘包规范哈希所需的单通道摘要证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketDayOpenBundleLaneEvidenceV1 {
    /// 按字典序参与哈希的通道标识。
    pub instrument_id: String,
    /// 已提交市场快照哈希。
    pub snapshot_hash: String,
    /// 已提交日状态哈希。
    pub day_state_hash: String,
    /// 已提交冲击状态哈希。
    pub impact_state_hash: String,
    /// 持久化工具状态名称。
    pub instrument_status: String,
    /// 持久化可交易性名称。
    pub availability: String,
    /// 已提交可执行价格 raw。
    pub executable_price_raw: i64,
}

impl MarketDayOpenBundleV1 {
    /// 校验并创建一个完整的次日开盘 bundle。
    pub fn new(
        day_id: u64,
        markets: BTreeMap<String, FillStagedCommitMarketStateV1>,
    ) -> Result<Self, MarketLaneErrorV1> {
        if i64::try_from(day_id).is_err() {
            return Err(failure(
                MarketLaneErrorCodeV1::InvalidDayOpenBundle,
                "day-open bundle dayId exceeds the signed long range",
            ));
        }
        if markets.is_empty() {
            return Err(failure(
                MarketLaneErrorCodeV1::InvalidDayOpenBundle,
                "day-open bundle markets must not be empty",
            ));
        }
        let mut generation_id: Option<&str> = None;
        for (instrument_id, state) in &markets {
            validate_market_lane_state_v1(state).map_err(|error| {
                failure(
                    MarketLaneErrorCodeV1::InvalidDayOpenBundle,
                    format!(
                        "day-open lane {instrument_id} is invalid: {}",
                        error.diagnostic()
                    ),
                )
            })?;
            let snapshot = state.snapshot();
            let day_state = state.day_state();
            if instrument_id != snapshot.instrument_id()
                || snapshot.day_id() != day_id
                || day_state.day_id() != day_id
                || snapshot.tick() != 0
                || day_state.tick_cursor() != 0
                || snapshot.daily_player_consumed().units() != 0
                || day_state.daily_player_consumed().units() != 0
                || day_state
                    .tick_consumed()
                    .iter()
                    .any(|quantity| quantity.units() != 0)
            {
                return Err(failure(
                    MarketLaneErrorCodeV1::InvalidDayOpenBundle,
                    "day-open lane must match its key, day, tick 0, and empty consumption",
                ));
            }
            if let Some(required_generation) = generation_id {
                if required_generation != snapshot.generation_id() {
                    return Err(failure(
                        MarketLaneErrorCodeV1::InvalidDayOpenBundle,
                        "day-open lanes must share one generation",
                    ));
                }
            } else {
                generation_id = Some(snapshot.generation_id());
            }
        }
        let instrument_ids = markets.keys().cloned().collect::<Vec<_>>();
        let bundle_hash = compute_day_open_bundle_hash(day_id, &markets)?;
        Ok(Self {
            day_id,
            markets,
            instrument_ids,
            bundle_hash,
        })
    }

    /// 返回新市场日编号。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回按标的字典序排列的不可变开盘状态。
    #[must_use]
    pub const fn markets(&self) -> &BTreeMap<String, FillStagedCommitMarketStateV1> {
        &self.markets
    }

    /// 返回按字典序排列的 lane 标识。
    #[must_use]
    pub fn instrument_ids(&self) -> &[String] {
        &self.instrument_ids
    }

    /// 返回规范开盘 bundle hash。
    #[must_use]
    pub fn bundle_hash(&self) -> &str {
        &self.bundle_hash
    }

    /// 重新校验全部 lane 并重算规范 bundle hash。
    pub fn recompute_hash(&self) -> Result<String, MarketLaneErrorV1> {
        for state in self.markets.values() {
            validate_market_lane_state_v1(state)?;
        }
        compute_day_open_bundle_hash(self.day_id, &self.markets)
    }
}

/// 已校验且共享当前市场时钟的不可变 lane 集合。
///
/// 集合允许各 lane 的 fill 游标不同，以支持逐订单推进后的时钟追赶；集合推进不会修改原值，
/// 闭市则要求全部 lane 的游标与最后可执行 tick 一致。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketLaneSetV1 {
    markets: BTreeMap<String, FillStagedCommitMarketStateV1>,
    instrument_ids: Vec<String>,
}

impl MarketLaneSetV1 {
    /// 校验并创建一个共享同一当前 tick 的非空 lane 集合。
    pub fn new(
        markets: BTreeMap<String, FillStagedCommitMarketStateV1>,
    ) -> Result<Self, MarketLaneErrorV1> {
        let _ = validate_lane_map(&markets, false)?;
        let instrument_ids = markets.keys().cloned().collect::<Vec<_>>();
        Ok(Self {
            markets,
            instrument_ids,
        })
    }

    /// 返回按标的字典序排列的不可变 lane 状态。
    #[must_use]
    pub const fn markets(&self) -> &BTreeMap<String, FillStagedCommitMarketStateV1> {
        &self.markets
    }

    /// 返回按字典序排列的 lane 标识。
    #[must_use]
    pub fn instrument_ids(&self) -> &[String] {
        &self.instrument_ids
    }

    /// 按精确标的标识查找当前状态。
    #[must_use]
    pub fn current_market_state(
        &self,
        instrument_id: &str,
    ) -> Option<&FillStagedCommitMarketStateV1> {
        self.markets.get(instrument_id)
    }

    /// 将全部 lane 推进到下一可执行 tick；全部已位于日终时返回空。
    pub fn advance_all_snapshots_to_next_tick(&self) -> Result<Option<Self>, MarketLaneErrorV1> {
        match advance_all_snapshots_to_next_tick_v1(&self.markets)? {
            Some(next) => Ok(Some(Self::new(next)?)),
            None => Ok(None),
        }
    }

    /// 将全部同步 lane 推到收盘游标；全部已闭市时返回空。
    pub fn close_all_snapshots_to_day_end(&self) -> Result<Option<Self>, MarketLaneErrorV1> {
        match close_all_snapshots_to_day_end_v1(&self.markets)? {
            Some(next) => Ok(Some(Self::new(next)?)),
            None => Ok(None),
        }
    }

    /// 将完整校验的次日 bundle 作为单一结果应用到当前 lane 集合。
    pub fn apply_next_day_open(
        &self,
        bundle: &MarketDayOpenBundleV1,
    ) -> Result<Self, MarketLaneErrorV1> {
        Self::new(apply_next_day_open_v1(&self.markets, bundle)?)
    }

    /// 消费包装并返回底层不可变映射。
    #[must_use]
    pub fn into_markets(self) -> BTreeMap<String, FillStagedCommitMarketStateV1> {
        self.markets
    }
}

/// 校验单个 lane 的规范 hash、跨组件身份、版本投影、预算、游标与价格边界。
pub fn validate_market_lane_state_v1(
    state: &FillStagedCommitMarketStateV1,
) -> Result<(), MarketLaneErrorV1> {
    let snapshot = state.snapshot();
    let day_state = state.day_state();
    let impact_state = state.impact_state();

    let snapshot_hash = snapshot
        .recompute_hash()
        .map_err(|error| component_failure("snapshot hash", &error))?;
    if snapshot_hash != snapshot.snapshot_hash() {
        return Err(invalid_state("snapshot hash does not re-derive"));
    }
    let day_hash = day_state
        .recompute_hash()
        .map_err(|error| component_failure("day-state hash", &error))?;
    if day_hash != day_state.liquidity_day_state_hash() {
        return Err(invalid_state("day-state hash does not re-derive"));
    }
    let impact_hash = impact_state
        .recompute_hash()
        .map_err(|error| component_failure("impact-state hash", &error))?;
    if impact_hash != impact_state.impact_state_hash() {
        return Err(invalid_state("impact-state hash does not re-derive"));
    }

    if snapshot.instrument_id() != day_state.instrument_id()
        || snapshot.instrument_id() != impact_state.instrument_id()
        || snapshot.day_id() != day_state.day_id()
        || snapshot.generation_id() != day_state.generation_id()
        || snapshot.impact_state_hash() != impact_state.impact_state_hash()
        || snapshot.impact_state_version() != impact_state.state_version()
    {
        return Err(invalid_state("market state component identities disagree"));
    }
    if snapshot.permanent_impact() != impact_state.permanent_impact()
        || snapshot.permanent_impact_cap_bps() != impact_state.permanent_impact_cap_bps()
        || snapshot.inventory_pressure_bps() != impact_state.inventory_pressure_bps()
        || snapshot.inventory_pressure_cap_bps() != impact_state.inventory_pressure_cap_bps()
    {
        return Err(invalid_state(
            "snapshot impact projection differs from impact state",
        ));
    }

    let ticks_per_day = day_state.ticks_per_day();
    let last_tick = ticks_per_day
        .checked_sub(1)
        .map(u64::from)
        .ok_or_else(|| invalid_state("ticksPerDay must be positive"))?;
    let ticks_per_day_u64 = u64::from(ticks_per_day);
    let tick_cursor = day_state.tick_cursor();
    if tick_cursor > ticks_per_day_u64
        || snapshot.tick() >= ticks_per_day_u64
        || snapshot.tick() > tick_cursor
    {
        return Err(invalid_state(
            "snapshot tick or day cursor is outside the market-day bounds",
        ));
    }
    if tick_cursor == ticks_per_day_u64 && snapshot.tick() != last_tick {
        return Err(invalid_state(
            "closed market day must retain the last executable tick",
        ));
    }

    let tick_index = usize::try_from(snapshot.tick())
        .map_err(|_| invalid_state("snapshot tick exceeds addressable range"))?;
    let expected_tick_budget = day_state
        .tick_budget()
        .get(tick_index)
        .ok_or_else(|| invalid_state("snapshot tick budget is missing"))?;
    if snapshot.tick_budget() != *expected_tick_budget
        || snapshot.daily_player_consumed() != day_state.daily_player_consumed()
        || snapshot.daily_player_budget() != day_state.daily_player_budget()
        || snapshot.base_volume_at_open() != day_state.base_volume_at_open()
        || snapshot.liquidity_policy_version() != day_state.liquidity_policy_version()
        || snapshot.liquidity_policy_hash() != day_state.liquidity_policy_hash()
        || snapshot.participant_open_input_id() != day_state.participant_open_input_id()
        || snapshot.participant_open_input_hash() != day_state.participant_open_input_hash()
    {
        return Err(invalid_state(
            "snapshot and day-state upstream references disagree",
        ));
    }
    if snapshot.bid() > snapshot.clean_mark()
        || snapshot.clean_mark() > snapshot.ask()
        || state.executable_price() < snapshot.bid()
        || state.executable_price() > snapshot.ask()
    {
        return Err(invalid_state(
            "market quote, clean mark, and executable price ordering is invalid",
        ));
    }
    Ok(())
}

/// 将单条 lane 推进到下一可执行 tick；位于日终时返回空。
///
/// 转换保持 impact、状态、可用性和消耗证据不变，仅更新快照 tick、报价、tick budget、
/// 日游标以及 snapshot/day 版本。调用方可用同一不可变输入重复计算并得到完全相同结果。
pub fn advance_snapshot_to_next_tick_v1(
    before: &FillStagedCommitMarketStateV1,
) -> Result<Option<FillStagedCommitMarketStateV1>, MarketLaneErrorV1> {
    validate_market_lane_state_v1(before)?;
    let before_snapshot = before.snapshot();
    let before_day = before.day_state();
    let next_tick = before_snapshot
        .tick()
        .checked_add(1)
        .ok_or_else(|| overflow("market tick"))?;
    let ticks_per_day = u64::from(before_day.ticks_per_day());
    if next_tick >= ticks_per_day {
        return Ok(None);
    }

    let next_tick_index = usize::try_from(next_tick)
        .map_err(|_| invalid_state("next tick exceeds addressable range"))?;
    let target_cursor = before_day.tick_cursor().max(next_tick);
    let next_day_version = next_signed_version(before_day.state_version(), "day-state version")?;
    let next_snapshot_version =
        next_signed_version(before_snapshot.state_version(), "snapshot version")?;
    let day_id =
        i64::try_from(before_snapshot.day_id()).map_err(|_| overflow("market day identifier"))?;
    let next_tick_i64 = i64::try_from(next_tick).map_err(|_| overflow("market tick identifier"))?;
    let transition = transition_market_price_v1(MarketPriceTransitionInputV1 {
        instrument_id: before_snapshot.instrument_id(),
        generation_id: before_snapshot.generation_id(),
        day_id,
        next_tick: next_tick_i64,
        current_clean_mark_raw: before_snapshot.clean_mark().raw(),
        tick_budget_units: before_snapshot.tick_budget().units(),
        spread_bps: before_snapshot.spread_bps().minor_units(),
        effective_spread_bps: before_snapshot.effective_spread_bps().minor_units(),
    })
    .map_err(|error| {
        failure(
            MarketLaneErrorCodeV1::PriceTransition,
            format!(
                "market price transition failed: {}",
                error.diagnostic_code()
            ),
        )
    })?;
    let next_clean_mark = transition.clean_mark();
    let next_bid = transition.bid();
    let next_ask = transition.ask();
    if next_bid > next_clean_mark || next_clean_mark > next_ask {
        return Err(invalid_state(
            "market price transition returned inconsistent quotes",
        ));
    }

    let next_day = before_day
        .with_progress(
            before_day.daily_player_consumed(),
            before_day.tick_consumed().to_vec(),
            target_cursor,
            before_day.last_committed_fill_seq(),
            next_day_version,
        )
        .map_err(|error| component_failure("derived day state", &error))?;
    let tick_budget = before_day
        .tick_budget()
        .get(next_tick_index)
        .copied()
        .ok_or_else(|| invalid_state("next tick budget is missing"))?;
    let next_snapshot = LiquiditySnapshot::new(
        before_snapshot.schema_version(),
        before_snapshot.canonical_encoding_version(),
        before_snapshot.instrument_id().to_owned(),
        next_tick,
        before_snapshot.day_id(),
        before_snapshot.generation_id().to_owned(),
        next_clean_mark,
        next_bid,
        next_ask,
        before_snapshot.spread_bps(),
        before_snapshot.effective_spread_bps(),
        before_snapshot.lot_size_units(),
        before_snapshot.base_volume_at_open(),
        tick_budget,
        before_snapshot.daily_player_budget(),
        before_snapshot.daily_player_consumed(),
        before_snapshot.permanent_impact(),
        before_snapshot.temporary_impact_cap_bps(),
        before_snapshot.permanent_impact_cap_bps(),
        before_snapshot.inventory_pressure_bps(),
        before_snapshot.inventory_pressure_cap_bps(),
        before_snapshot.impact_state_version(),
        before_snapshot.impact_state_hash().to_owned(),
        before_snapshot.liquidity_policy_version(),
        before_snapshot.liquidity_policy_hash().to_owned(),
        before_snapshot.market_base_snapshot_hash().to_owned(),
        before_snapshot.participant_open_input_id().to_owned(),
        before_snapshot.participant_open_input_hash().to_owned(),
        before_snapshot.participant_liquidity_input_id().to_owned(),
        before_snapshot
            .participant_liquidity_input_hash()
            .to_owned(),
        next_snapshot_version,
    )
    .map_err(|error| component_failure("derived snapshot", &error))?;
    let next = FillStagedCommitMarketStateV1::with_execution(
        next_snapshot,
        next_day,
        before.impact_state().clone(),
        before.instrument_status(),
        before.availability(),
        next_clean_mark,
    )
    .and_then(|state| state.with_participant_context(before.participant_context().cloned()))
    .map_err(|error| component_failure("derived market state", &error))?;
    validate_market_lane_state_v1(&next)?;
    Ok(Some(next))
}

/// 将单条 lane 的收盘游标推进到 `ticksPerDay`；已经闭市时返回空。
///
/// 该转换不改变最后报价、消耗、impact、状态、可用性或可执行价，只推进 snapshot/day 版本；
/// 未位于最后可执行 tick 时 fail closed。
pub fn close_day_v1(
    before: &FillStagedCommitMarketStateV1,
) -> Result<Option<FillStagedCommitMarketStateV1>, MarketLaneErrorV1> {
    validate_market_lane_state_v1(before)?;
    let before_snapshot = before.snapshot();
    let before_day = before.day_state();
    let ticks_per_day = before_day.ticks_per_day();
    let closed_cursor = u64::from(ticks_per_day);
    if before_day.tick_cursor() == closed_cursor {
        return Ok(None);
    }
    let last_tick = u64::from(
        ticks_per_day
            .checked_sub(1)
            .ok_or_else(|| invalid_state("ticksPerDay must be positive"))?,
    );
    if before_day.tick_cursor() != last_tick || before_snapshot.tick() != last_tick {
        return Err(failure(
            MarketLaneErrorCodeV1::DayNotComplete,
            "market day cannot close before its last committed tick",
        ));
    }

    let next_day_version = next_signed_version(before_day.state_version(), "day-state version")?;
    let next_snapshot_version =
        next_signed_version(before_snapshot.state_version(), "snapshot version")?;
    let next_day = before_day
        .with_progress(
            before_day.daily_player_consumed(),
            before_day.tick_consumed().to_vec(),
            closed_cursor,
            before_day.last_committed_fill_seq(),
            next_day_version,
        )
        .map_err(|error| component_failure("closed day state", &error))?;
    let last_tick_index = usize::try_from(last_tick)
        .map_err(|_| invalid_state("last tick exceeds addressable range"))?;
    let tick_budget = before_day
        .tick_budget()
        .get(last_tick_index)
        .copied()
        .ok_or_else(|| invalid_state("last tick budget is missing"))?;
    let next_snapshot = LiquiditySnapshot::new(
        before_snapshot.schema_version(),
        before_snapshot.canonical_encoding_version(),
        before_snapshot.instrument_id().to_owned(),
        before_snapshot.tick(),
        before_snapshot.day_id(),
        before_snapshot.generation_id().to_owned(),
        before_snapshot.clean_mark(),
        before_snapshot.bid(),
        before_snapshot.ask(),
        before_snapshot.spread_bps(),
        before_snapshot.effective_spread_bps(),
        before_snapshot.lot_size_units(),
        before_snapshot.base_volume_at_open(),
        tick_budget,
        before_snapshot.daily_player_budget(),
        before_snapshot.daily_player_consumed(),
        before_snapshot.permanent_impact(),
        before_snapshot.temporary_impact_cap_bps(),
        before_snapshot.permanent_impact_cap_bps(),
        before_snapshot.inventory_pressure_bps(),
        before_snapshot.inventory_pressure_cap_bps(),
        before_snapshot.impact_state_version(),
        before_snapshot.impact_state_hash().to_owned(),
        before_snapshot.liquidity_policy_version(),
        before_snapshot.liquidity_policy_hash().to_owned(),
        before_snapshot.market_base_snapshot_hash().to_owned(),
        before_snapshot.participant_open_input_id().to_owned(),
        before_snapshot.participant_open_input_hash().to_owned(),
        before_snapshot.participant_liquidity_input_id().to_owned(),
        before_snapshot
            .participant_liquidity_input_hash()
            .to_owned(),
        next_snapshot_version,
    )
    .map_err(|error| component_failure("closed snapshot", &error))?;
    let next = FillStagedCommitMarketStateV1::with_execution(
        next_snapshot,
        next_day,
        before.impact_state().clone(),
        before.instrument_status(),
        before.availability(),
        before.executable_price(),
    )
    .and_then(|state| state.with_participant_context(before.participant_context().cloned()))
    .map_err(|error| component_failure("closed market state", &error))?;
    validate_market_lane_state_v1(&next)?;
    Ok(Some(next))
}

/// 将一笔已实现成交的预算与冲击事实应用到当前市场 lane。
///
/// 转换推进目标 tick 的消耗、日消耗、成交序列和游标，并把成交后冲击投影写入快照；
/// 报价、tick 预算和其他上游引用保持不变。任何身份、预算、版本或哈希不一致都返回稳定错误。
pub fn apply_fill_to_market_lane_v1(
    before: &FillStagedCommitMarketStateV1,
    before_budget_tick: u64,
    after_tick_consumed: Quantity,
    after_day_consumed: Quantity,
    fill_sequence: u64,
    after_impact: &ImpactState,
) -> Result<FillStagedCommitMarketStateV1, MarketLaneErrorV1> {
    validate_market_lane_state_v1(before)?;
    let before_snapshot = before.snapshot();
    let before_day = before.day_state();
    if before_budget_tick != before_snapshot.tick()
        || before_day.day_id() != before_snapshot.day_id()
        || before_day.instrument_id() != before_snapshot.instrument_id()
        || after_impact.instrument_id() != before_snapshot.instrument_id()
    {
        return Err(invalid_state(
            "fill transition identity or tick does not match the committed lane",
        ));
    }
    let impact_hash = after_impact
        .recompute_hash()
        .map_err(|error| component_failure("after impact state hash", &error))?;
    if impact_hash != after_impact.impact_state_hash() {
        return Err(invalid_state("after impact state hash does not re-derive"));
    }
    if after_impact.last_fill_seq() != fill_sequence {
        return Err(invalid_state(
            "after impact fill sequence does not match the transition",
        ));
    }

    let ticks_per_day = before_day.ticks_per_day();
    if before_budget_tick >= u64::from(ticks_per_day) {
        return Err(invalid_state("fill tick is outside the market day"));
    }
    let tick_index = usize::try_from(before_budget_tick)
        .map_err(|_| invalid_state("fill tick exceeds addressable range"))?;
    let before_tick_consumed = before_day
        .tick_consumed()
        .get(tick_index)
        .copied()
        .ok_or_else(|| invalid_state("fill tick consumption slot is missing"))?;
    if after_tick_consumed.units() < before_tick_consumed.units()
        || after_day_consumed.units() < before_day.daily_player_consumed().units()
        || fill_sequence < before_day.last_committed_fill_seq()
    {
        return Err(invalid_state(
            "fill transition cannot decrease committed consumption or sequence",
        ));
    }
    let mut consumed = before_day.tick_consumed().to_vec();
    consumed[tick_index] = after_tick_consumed;
    let next_cursor = before_day.tick_cursor().max(
        before_budget_tick
            .checked_add(1)
            .ok_or_else(|| overflow("fill tick cursor"))?,
    );
    let next_day_version = next_signed_version(before_day.state_version(), "day-state version")?;
    let next_snapshot_version =
        next_signed_version(before_snapshot.state_version(), "snapshot version")?;
    let next_day = before_day
        .with_progress(
            after_day_consumed,
            consumed,
            next_cursor,
            fill_sequence,
            next_day_version,
        )
        .map_err(|error| component_failure("fill day state", &error))?;
    let next_snapshot = LiquiditySnapshot::new(
        before_snapshot.schema_version(),
        before_snapshot.canonical_encoding_version(),
        before_snapshot.instrument_id().to_owned(),
        before_snapshot.tick(),
        before_snapshot.day_id(),
        before_snapshot.generation_id().to_owned(),
        before_snapshot.clean_mark(),
        before_snapshot.bid(),
        before_snapshot.ask(),
        before_snapshot.spread_bps(),
        before_snapshot.effective_spread_bps(),
        before_snapshot.lot_size_units(),
        before_snapshot.base_volume_at_open(),
        before_snapshot.tick_budget(),
        before_snapshot.daily_player_budget(),
        after_day_consumed,
        after_impact.permanent_impact(),
        before_snapshot.temporary_impact_cap_bps(),
        after_impact.permanent_impact_cap_bps(),
        after_impact.inventory_pressure_bps(),
        after_impact.inventory_pressure_cap_bps(),
        after_impact.state_version(),
        after_impact.impact_state_hash().to_owned(),
        before_snapshot.liquidity_policy_version(),
        before_snapshot.liquidity_policy_hash().to_owned(),
        before_snapshot.market_base_snapshot_hash().to_owned(),
        before_snapshot.participant_open_input_id().to_owned(),
        before_snapshot.participant_open_input_hash().to_owned(),
        before_snapshot.participant_liquidity_input_id().to_owned(),
        before_snapshot
            .participant_liquidity_input_hash()
            .to_owned(),
        next_snapshot_version,
    )
    .map_err(|error| component_failure("fill snapshot", &error))?;
    let next = FillStagedCommitMarketStateV1::with_execution(
        next_snapshot,
        next_day,
        after_impact.clone(),
        before.instrument_status(),
        before.availability(),
        before.executable_price(),
    )
    .and_then(|state| state.with_participant_context(before.participant_context().cloned()))
    .map_err(|error| component_failure("fill market state", &error))?;
    validate_market_lane_state_v1(&next)?;
    Ok(next)
}

/// 将全部共享当前 tick 的 lane 作为 all-or-none 转换推进到下一 tick。
pub fn advance_all_snapshots_to_next_tick_v1(
    current: &BTreeMap<String, FillStagedCommitMarketStateV1>,
) -> Result<Option<BTreeMap<String, FillStagedCommitMarketStateV1>>, MarketLaneErrorV1> {
    let _ = validate_lane_map(current, false)?;
    let mut next_states = BTreeMap::new();
    for (instrument_id, state) in current {
        let Some(next) = advance_snapshot_to_next_tick_v1(state)? else {
            return Ok(None);
        };
        next_states.insert(instrument_id.clone(), next);
    }
    let _ = validate_lane_map(&next_states, false)?;
    Ok(Some(next_states))
}

/// 将全部同步 lane 推到完整日终；已全部闭市时返回空。
pub fn close_all_snapshots_to_day_end_v1(
    current: &BTreeMap<String, FillStagedCommitMarketStateV1>,
) -> Result<Option<BTreeMap<String, FillStagedCommitMarketStateV1>>, MarketLaneErrorV1> {
    let clock = validate_lane_map(current, true)?;
    let closed_cursor = u64::from(clock.ticks_per_day);
    if clock.tick_cursor == closed_cursor {
        return Ok(None);
    }
    let last_tick = u64::from(
        clock
            .ticks_per_day
            .checked_sub(1)
            .ok_or_else(|| invalid_state("ticksPerDay must be positive"))?,
    );
    if clock.tick_cursor != last_tick || clock.tick != last_tick {
        return Err(failure(
            MarketLaneErrorCodeV1::DayNotComplete,
            "market lanes are not at the last committed tick",
        ));
    }
    let mut closed_states = BTreeMap::new();
    for (instrument_id, state) in current {
        let next = close_day_v1(state)?.ok_or_else(|| {
            invalid_state("validated open lane did not produce a day-close state")
        })?;
        closed_states.insert(instrument_id.clone(), next);
    }
    let _ = validate_lane_map(&closed_states, true)?;
    Ok(Some(closed_states))
}

/// 将完整校验的下一交易日 bundle 作为单一结果应用到当前 lane 集合。
pub fn apply_next_day_open_v1(
    current: &BTreeMap<String, FillStagedCommitMarketStateV1>,
    bundle: &MarketDayOpenBundleV1,
) -> Result<BTreeMap<String, FillStagedCommitMarketStateV1>, MarketLaneErrorV1> {
    let clock = validate_lane_map(current, false)?;
    if current
        .keys()
        .any(|current_id| !bundle.markets.contains_key(current_id))
    {
        return Err(failure(
            MarketLaneErrorCodeV1::LaneSetMismatch,
            "day-open bundle is missing a current lane",
        ));
    }

    let last_tick = u64::from(
        clock
            .ticks_per_day
            .checked_sub(1)
            .ok_or_else(|| invalid_state("ticksPerDay must be positive"))?,
    );
    let closed_cursor = u64::from(clock.ticks_per_day);
    for state in current.values() {
        if state.day_state().tick_cursor() != closed_cursor || state.snapshot().tick() != last_tick
        {
            return Err(failure(
                MarketLaneErrorCodeV1::DayNotComplete,
                "current lanes are not at a complete day end",
            ));
        }
    }

    let expected_day = clock
        .day_id
        .checked_add(1)
        .ok_or_else(|| overflow("next market day"))?;
    if i64::try_from(expected_day).is_err() {
        return Err(overflow("next market day"));
    }
    if bundle.day_id != expected_day {
        return Err(failure(
            MarketLaneErrorCodeV1::InvalidDayOpenBundle,
            "day-open bundle is not the next market day",
        ));
    }

    let mut opened = BTreeMap::new();
    for (instrument_id, before) in current {
        let next = bundle.markets.get(instrument_id).ok_or_else(|| {
            failure(
                MarketLaneErrorCodeV1::LaneSetMismatch,
                "day-open bundle is missing a current lane",
            )
        })?;
        if before.snapshot().generation_id() != next.snapshot().generation_id()
            || before.snapshot().instrument_id() != next.snapshot().instrument_id()
            || before.day_state().ticks_per_day() != next.day_state().ticks_per_day()
            || next.snapshot().day_id() != expected_day
        {
            return Err(failure(
                MarketLaneErrorCodeV1::InvalidDayOpenBundle,
                "day-open bundle lane identity differs from the current lane",
            ));
        }
        opened.insert(instrument_id.clone(), next.clone());
    }
    for (instrument_id, next) in &bundle.markets {
        if current.contains_key(instrument_id) {
            continue;
        }
        if next.snapshot().generation_id() != clock.generation_id
            || next.day_state().ticks_per_day() != clock.ticks_per_day
            || next.snapshot().day_id() != expected_day
        {
            return Err(failure(
                MarketLaneErrorCodeV1::InvalidDayOpenBundle,
                "newly opened lane does not match the current generation, tick count, or day",
            ));
        }
        validate_market_lane_state_v1(next)?;
        opened.insert(instrument_id.clone(), next.clone());
    }
    let _ = validate_lane_map(&opened, false)?;
    Ok(opened)
}

#[derive(Clone, Copy)]
struct LaneClock<'a> {
    generation_id: &'a str,
    day_id: u64,
    tick: u64,
    ticks_per_day: u32,
    tick_cursor: u64,
}

fn validate_lane_map<'a>(
    markets: &'a BTreeMap<String, FillStagedCommitMarketStateV1>,
    require_shared_cursor: bool,
) -> Result<LaneClock<'a>, MarketLaneErrorV1> {
    if markets.is_empty() {
        return Err(failure(
            MarketLaneErrorCodeV1::LaneSetMismatch,
            "market lane set must not be empty",
        ));
    }
    let mut clock: Option<LaneClock<'a>> = None;
    for (instrument_id, state) in markets {
        validate_market_lane_state_v1(state)?;
        let snapshot = state.snapshot();
        let day_state = state.day_state();
        if instrument_id != snapshot.instrument_id() {
            return Err(failure(
                MarketLaneErrorCodeV1::LaneSetMismatch,
                "market lane key differs from state instrument",
            ));
        }
        let current_clock = LaneClock {
            generation_id: snapshot.generation_id(),
            day_id: snapshot.day_id(),
            tick: snapshot.tick(),
            ticks_per_day: day_state.ticks_per_day(),
            tick_cursor: day_state.tick_cursor(),
        };
        if let Some(baseline) = clock {
            if baseline.generation_id != current_clock.generation_id
                || baseline.day_id != current_clock.day_id
                || baseline.tick != current_clock.tick
                || baseline.ticks_per_day != current_clock.ticks_per_day
                || (require_shared_cursor && baseline.tick_cursor != current_clock.tick_cursor)
            {
                return Err(failure(
                    MarketLaneErrorCodeV1::LaneClockDiverged,
                    "market lane clocks diverged",
                ));
            }
        } else {
            clock = Some(current_clock);
        }
    }
    clock.ok_or_else(|| {
        failure(
            MarketLaneErrorCodeV1::LaneSetMismatch,
            "market lane clock is unavailable",
        )
    })
}

fn compute_day_open_bundle_hash(
    day_id: u64,
    markets: &BTreeMap<String, FillStagedCommitMarketStateV1>,
) -> Result<String, MarketLaneErrorV1> {
    let lanes = markets
        .iter()
        .map(|(instrument_id, state)| MarketDayOpenBundleLaneEvidenceV1 {
            instrument_id: instrument_id.clone(),
            snapshot_hash: state.snapshot().snapshot_hash().to_owned(),
            day_state_hash: state.day_state().liquidity_day_state_hash().to_owned(),
            impact_state_hash: state.impact_state().impact_state_hash().to_owned(),
            instrument_status: state.instrument_status().persisted_name().to_owned(),
            availability: state.availability().persisted_name().to_owned(),
            executable_price_raw: state.executable_price().raw(),
        })
        .collect::<Vec<_>>();
    hash_market_day_open_bundle_lanes_v1(day_id, &lanes)
}

/// 对按通道标识排序的摘要证据计算规范开盘包哈希。
pub fn hash_market_day_open_bundle_lanes_v1(
    day_id: u64,
    lanes: &[MarketDayOpenBundleLaneEvidenceV1],
) -> Result<String, MarketLaneErrorV1> {
    let mut writer =
        CanonicalWriter::new(MARKET_DAY_OPEN_BUNDLE_HASH_DOMAIN_V1).map_err(|error| {
            failure(
                MarketLaneErrorCodeV1::InvalidDayOpenBundle,
                format!("day-open bundle canonical hash domain failed: {error}"),
            )
        })?;
    write_hash_text(&mut writer, &day_id.to_string())?;
    write_hash_text(&mut writer, &lanes.len().to_string())?;
    for lane in lanes {
        write_hash_text(&mut writer, &lane.instrument_id)?;
        write_hash_text(&mut writer, &lane.snapshot_hash)?;
        write_hash_text(&mut writer, &lane.day_state_hash)?;
        write_hash_text(&mut writer, &lane.impact_state_hash)?;
        write_hash_text(&mut writer, &lane.instrument_status)?;
        write_hash_text(&mut writer, &lane.availability)?;
        write_hash_text(&mut writer, &lane.executable_price_raw.to_string())?;
    }
    Ok(writer.finish_hex())
}

fn write_hash_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), MarketLaneErrorV1> {
    writer.text(value).map_err(|error| {
        failure(
            MarketLaneErrorCodeV1::InvalidDayOpenBundle,
            format!("day-open bundle canonical hash field failed: {error}"),
        )
    })
}

fn next_signed_version(current: u64, label: &str) -> Result<u64, MarketLaneErrorV1> {
    let next = current.checked_add(1).ok_or_else(|| overflow(label))?;
    if i64::try_from(next).is_err() {
        return Err(overflow(label));
    }
    Ok(next)
}

fn component_failure(label: &str, error: &MarketError) -> MarketLaneErrorV1 {
    invalid_state(format!("{label} failed: {error}"))
}

fn invalid_state(diagnostic: impl Into<String>) -> MarketLaneErrorV1 {
    failure(MarketLaneErrorCodeV1::InvalidState, diagnostic)
}

fn overflow(label: &str) -> MarketLaneErrorV1 {
    failure(
        MarketLaneErrorCodeV1::ArithmeticOverflow,
        format!("{label} overflow"),
    )
}

fn failure(code: MarketLaneErrorCodeV1, diagnostic: impl Into<String>) -> MarketLaneErrorV1 {
    MarketLaneErrorV1::new(code, diagnostic)
}
