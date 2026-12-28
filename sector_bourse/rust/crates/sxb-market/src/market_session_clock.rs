//! 单权威多 lane 市场会话时钟与整日推进。
//!
//! 职责：以当前已提交 lane 集合和宿主目标 campaign day/local tick 为输入，按确定顺序执行
//! 逐 tick 推进、日终闭市、外部日开事实闭合和次日开盘，并在每步消费已提交玩家/成交影响输入。
//! 边界：只拥有不可变市场会话值，不读取游戏 API、不生成订单或账本、不读取外部最终报价。
//! 失败语义：所有转换先在候选映射上执行，任一校验、哈希、日开事实、影响、时钟或溢出失败都不返回
//! 部分结果；重复目标返回幂等重放，倒退与跨多日由显式策略处理。

use crate::{
    advance_all_snapshots_to_next_tick_v1, apply_fill_to_market_lane_v1, apply_next_day_open_v1,
    calculate_market_day_open_quote_v1, close_all_snapshots_to_day_end_v1, close_day_v1,
    require_lower_identifier, require_non_genesis_hash, require_non_negative_rate,
    require_visible_identifier, validate_market_lane_state_v1, FillImpactTransitionPolicyV1,
    FillStagedCommitMarketStateV1, ImpactState, InstrumentAvailability, InstrumentStatus,
    LiquidityDayState, LiquiditySnapshot, MarketDayOpenBundleV1, MarketError,
    MarketLaneErrorCodeV1, MarketLaneErrorV1, MarketLaneSetV1, ParticipantMarketContextV1,
    MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use std::collections::{BTreeMap, BTreeSet};
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_types::{GenerationId, OrderSide, Price, Quantity, RateBps, RatePpm};

const SESSION_STATE_HASH_DOMAIN: &str = "MARKET_SESSION_CLOCK_V1";
const DAY_OPEN_LANE_FACT_HASH_DOMAIN: &str = "MARKET_DAY_OPEN_LANE_FACTS_V1";
const DAY_OPEN_FACTS_HASH_DOMAIN: &str = "MARKET_DAY_OPEN_FACTS_V1";
const PPM_DENOMINATOR: i128 = 1_000_000;
const PHASE_OPEN: &str = "OPEN";
const PHASE_CLOSED: &str = "CLOSED";

/// 市场会话时钟推进的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum MarketClockErrorCodeV1 {
    /// 当前 lane 集合或候选状态违反市场状态不变量。
    InvalidState,
    /// 下层单 lane 或多 lane 状态转换拒绝请求。
    LaneTransition,
    /// 目标 campaign day/local tick 不在合法范围。
    InvalidTarget,
    /// 目标早于当前已提交时钟，且策略要求拒绝倒退。
    BackwardsTarget,
    /// 目标跨越多个市场日，且策略禁止自动跨多日推进。
    MultiDayTargetRejected,
    /// 跨日推进缺少某一天的完整外部日开事实。
    MissingDayOpenFacts,
    /// 请求携带了本次推进不会使用的额外日开事实。
    UnexpectedDayOpenFacts,
    /// 外部日开事实、哈希、版本、预算或 lane 集合闭合失败。
    InvalidDayOpenFacts,
    /// 玩家/成交影响输入自身不合法，或与目标 lane/tick 不匹配。
    InvalidImpact,
    /// 同一次请求内出现重复 fill 身份。
    DuplicateImpact,
    /// 影响输入位于本次实际推进路径之外，或指向不可执行的闭市游标。
    ImpactPositionOutOfRange,
    /// 当前日尚未到达最后可执行 tick，不能显式闭市。
    DayNotComplete,
    /// 受检整数或规范有符号 long 范围溢出。
    ArithmeticOverflow,
    /// 规范哈希编码失败。
    HashEncoding,
}

impl MarketClockErrorCodeV1 {
    /// 返回跨调用稳定的诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidState => "SXB-MARKET-CLOCK-STATE",
            Self::LaneTransition => "SXB-MARKET-CLOCK-LANE",
            Self::InvalidTarget => "SXB-MARKET-CLOCK-TARGET",
            Self::BackwardsTarget => "SXB-MARKET-CLOCK-BACKWARDS",
            Self::MultiDayTargetRejected => "SXB-MARKET-CLOCK-MULTIDAY",
            Self::MissingDayOpenFacts => "SXB-MARKET-CLOCK-OPEN-MISSING",
            Self::UnexpectedDayOpenFacts => "SXB-MARKET-CLOCK-OPEN-EXTRA",
            Self::InvalidDayOpenFacts => "SXB-MARKET-CLOCK-OPEN-INVALID",
            Self::InvalidImpact => "SXB-MARKET-CLOCK-IMPACT",
            Self::DuplicateImpact => "SXB-MARKET-CLOCK-IMPACT-DUPLICATE",
            Self::ImpactPositionOutOfRange => "SXB-MARKET-CLOCK-IMPACT-POSITION",
            Self::DayNotComplete => "SXB-MARKET-CLOCK-DAY-END",
            Self::ArithmeticOverflow => "SXB-MARKET-CLOCK-OVERFLOW",
            Self::HashEncoding => "SXB-MARKET-CLOCK-HASH",
        }
    }
}

/// 市场会话时钟推进失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketClockErrorV1 {
    code: MarketClockErrorCodeV1,
    diagnostic: String,
}

impl MarketClockErrorV1 {
    fn new(code: MarketClockErrorCodeV1, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> MarketClockErrorCodeV1 {
        self.code
    }

    /// 返回稳定诊断码。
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

impl Display for MarketClockErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.diagnostic_code(), self.diagnostic)
    }
}

impl Error for MarketClockErrorV1 {}

/// 宿主提交的目标 campaign day 与 local tick。
///
/// `local_tick == ticksPerDay` 是显式闭市游标；否则必须位于可执行 tick 范围内。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct MarketClockTargetV1 {
    day_id: u64,
    local_tick: u32,
}

impl MarketClockTargetV1 {
    /// 创建目标时点；日编号必须在规范有符号 long 范围内。
    pub fn new(day_id: u64, local_tick: u32) -> Result<Self, MarketClockErrorV1> {
        if i64::try_from(day_id).is_err() {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidTarget,
                "campaign day exceeds the signed long range",
            ));
        }
        Ok(Self { day_id, local_tick })
    }

    /// 返回目标 campaign day。
    #[must_use]
    pub const fn day_id(self) -> u64 {
        self.day_id
    }

    /// 返回目标 local tick；等于当日 tick 总数时表示闭市游标。
    #[must_use]
    pub const fn local_tick(self) -> u32 {
        self.local_tick
    }
}

/// 目标早于当前已提交时钟时的策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarketClockBackwardPolicyV1 {
    /// 拒绝倒退并返回稳定错误。
    Reject,
    /// 保持最后已提交时钟不变并返回 `IgnoredBackward`。
    RetainCommitted,
}

/// 目标跨越多个 campaign day 时的策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarketClockMultiDayPolicyV1 {
    /// 只允许目标位于当前日或下一市场日。
    Reject,
    /// 允许逐日推进，但每个新交易日都必须有精确外部日开事实。
    RequireDayOpenFacts,
}

/// 市场时钟推进策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MarketClockPolicyV1 {
    backward: MarketClockBackwardPolicyV1,
    multi_day: MarketClockMultiDayPolicyV1,
}

impl MarketClockPolicyV1 {
    /// 创建显式策略。
    #[must_use]
    pub const fn new(
        backward: MarketClockBackwardPolicyV1,
        multi_day: MarketClockMultiDayPolicyV1,
    ) -> Self {
        Self {
            backward,
            multi_day,
        }
    }

    /// 返回 fail-closed 策略：拒绝倒退和多日跳跃。
    #[must_use]
    pub const fn strict() -> Self {
        Self {
            backward: MarketClockBackwardPolicyV1::Reject,
            multi_day: MarketClockMultiDayPolicyV1::Reject,
        }
    }

    /// 返回宿主追赶策略：倒退保留最后观察，多日要求逐日完整事实。
    #[must_use]
    pub const fn host_catch_up() -> Self {
        Self {
            backward: MarketClockBackwardPolicyV1::RetainCommitted,
            multi_day: MarketClockMultiDayPolicyV1::RequireDayOpenFacts,
        }
    }

    /// 返回倒退策略。
    #[must_use]
    pub const fn backward(self) -> MarketClockBackwardPolicyV1 {
        self.backward
    }

    /// 返回跨多日策略。
    #[must_use]
    pub const fn multi_day(self) -> MarketClockMultiDayPolicyV1 {
        self.multi_day
    }
}

impl Default for MarketClockPolicyV1 {
    fn default() -> Self {
        Self::strict()
    }
}

/// 宿主提交的单 lane 外部日开原始事实。
///
/// 输入只包含参考价、价差、预算、上游身份/哈希和状态；bid/ask、day state、impact state、
/// 快照哈希与 bundle hash 全部由 Rust 构造。禁止宿主传入已计算最终报价。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketDayOpenLaneInputV1 {
    /// 规范 lane 标的身份。
    pub instrument_id: String,
    /// 外部基准参考价；只作为开日参考，不是最终 bid/ask。
    pub reference_price: Price,
    /// 基础完整价差。
    pub spread_bps: RateBps,
    /// 有效完整价差。
    pub effective_spread_bps: RateBps,
    /// 开日期初基础活动量。
    pub base_volume_at_open: Quantity,
    /// 按 tick 排列的玩家活动预算；长度必须等于当日 tick 总数。
    pub tick_budgets: Vec<Quantity>,
    /// 流动性策略版本。
    pub liquidity_policy_version: u64,
    /// 流动性策略规范哈希。
    pub liquidity_policy_hash: String,
    /// tick 分配策略版本。
    pub tick_allocation_policy_version: u64,
    /// tick 分配策略规范哈希。
    pub tick_allocation_policy_hash: String,
    /// tick 分配曲线规范哈希。
    pub tick_allocation_curve_hash: String,
    /// 参与者开日输入身份。
    pub participant_open_input_id: String,
    /// 参与者开日输入规范哈希。
    pub participant_open_input_hash: String,
    /// 参与者流动性输入身份。
    pub participant_liquidity_input_id: String,
    /// 参与者流动性输入规范哈希。
    pub participant_liquidity_input_hash: String,
    /// 市场基准快照规范哈希。
    pub market_base_snapshot_hash: String,
    /// 开日标的状态。
    pub instrument_status: InstrumentStatus,
    /// 开日执行可用性。
    pub instrument_availability: InstrumentAvailability,
    /// 可选的完整参与者市场上下文。
    pub participant_context: Option<ParticipantMarketContextV1>,
}

/// 已校验并派生规范哈希的单 lane 外部日开事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketDayOpenLaneFactsV1 {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    reference_price: Price,
    spread_bps: RateBps,
    effective_spread_bps: RateBps,
    base_volume_at_open: Quantity,
    tick_budgets: Vec<Quantity>,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    tick_allocation_policy_version: u64,
    tick_allocation_policy_hash: String,
    tick_allocation_curve_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    participant_liquidity_input_id: String,
    participant_liquidity_input_hash: String,
    market_base_snapshot_hash: String,
    instrument_status: InstrumentStatus,
    instrument_availability: InstrumentAvailability,
    participant_context: Option<ParticipantMarketContextV1>,
    fact_hash: String,
}

impl MarketDayOpenLaneFactsV1 {
    /// 校验原始日开事实并派生规范事实哈希。
    pub fn new(input: MarketDayOpenLaneInputV1) -> Result<Self, MarketClockErrorV1> {
        let instrument_id = require_lower_identifier(input.instrument_id, "instrumentId", 64)
            .map_err(domain_fact)?;
        let spread_bps =
            require_non_negative_rate(input.spread_bps, "spreadBps").map_err(domain_fact)?;
        let effective_spread_bps =
            require_non_negative_rate(input.effective_spread_bps, "effectiveSpreadBps")
                .map_err(domain_fact)?;
        if input.tick_budgets.is_empty() {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidDayOpenFacts,
                "day-open tickBudgets must not be empty",
            ));
        }
        let budget_total = input
            .tick_budgets
            .iter()
            .try_fold(0_i64, |total, quantity| total.checked_add(quantity.units()))
            .ok_or_else(|| overflow("day-open tick budget sum"))?;
        if budget_total > input.base_volume_at_open.units() {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidDayOpenFacts,
                "day-open tick budget sum must not exceed baseVolumeAtOpen",
            ));
        }
        let liquidity_policy_hash =
            require_non_genesis_hash(input.liquidity_policy_hash, "liquidityPolicyHash")
                .map_err(domain_fact)?;
        let tick_allocation_policy_hash = require_non_genesis_hash(
            input.tick_allocation_policy_hash,
            "tickAllocationPolicyHash",
        )
        .map_err(domain_fact)?;
        let tick_allocation_curve_hash =
            require_non_genesis_hash(input.tick_allocation_curve_hash, "tickAllocationCurveHash")
                .map_err(domain_fact)?;
        let participant_open_input_id = require_lower_identifier(
            input.participant_open_input_id,
            "participantOpenInputId",
            96,
        )
        .map_err(domain_fact)?;
        let participant_open_input_hash = require_non_genesis_hash(
            input.participant_open_input_hash,
            "participantOpenInputHash",
        )
        .map_err(domain_fact)?;
        let participant_liquidity_input_id = require_lower_identifier(
            input.participant_liquidity_input_id,
            "participantLiquidityInputId",
            96,
        )
        .map_err(domain_fact)?;
        let participant_liquidity_input_hash = require_non_genesis_hash(
            input.participant_liquidity_input_hash,
            "participantLiquidityInputHash",
        )
        .map_err(domain_fact)?;
        let market_base_snapshot_hash =
            require_non_genesis_hash(input.market_base_snapshot_hash, "marketBaseSnapshotHash")
                .map_err(domain_fact)?;
        if let Some(context) = input.participant_context.as_ref() {
            context.to_current_open_input().map_err(|error| {
                failure(
                    MarketClockErrorCodeV1::InvalidDayOpenFacts,
                    format!("participant context binding is invalid: {error}"),
                )
            })?;
            let open = context.open_input();
            if open.input_id != participant_open_input_id
                || open.input_hash != participant_open_input_hash
                || open.instrument_id != instrument_id
            {
                return Err(failure(
                    MarketClockErrorCodeV1::InvalidDayOpenFacts,
                    "participant context does not match lane open-input fields",
                ));
            }
        }
        let mut facts = Self {
            schema_version: MARKET_SCHEMA_VERSION,
            canonical_encoding_version: MARKET_CANONICAL_ENCODING_VERSION,
            instrument_id,
            reference_price: input.reference_price,
            spread_bps,
            effective_spread_bps,
            base_volume_at_open: input.base_volume_at_open,
            tick_budgets: input.tick_budgets,
            liquidity_policy_version: input.liquidity_policy_version,
            liquidity_policy_hash,
            tick_allocation_policy_version: input.tick_allocation_policy_version,
            tick_allocation_policy_hash,
            tick_allocation_curve_hash,
            participant_open_input_id,
            participant_open_input_hash,
            participant_liquidity_input_id,
            participant_liquidity_input_hash,
            market_base_snapshot_hash,
            instrument_status: input.instrument_status,
            instrument_availability: input.instrument_availability,
            participant_context: input.participant_context,
            fact_hash: String::new(),
        };
        facts.fact_hash = facts.compute_hash()?;
        Ok(facts)
    }

    /// 返回规范标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回外部参考价。
    #[must_use]
    pub const fn reference_price(&self) -> Price {
        self.reference_price
    }

    /// 返回 fact schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回 fact 规范编码版本。
    #[must_use]
    pub const fn canonical_encoding_version(&self) -> u32 {
        self.canonical_encoding_version
    }

    /// 返回已派生的事实哈希。
    #[must_use]
    pub fn fact_hash(&self) -> &str {
        &self.fact_hash
    }

    /// 重新派生并返回事实哈希。
    pub fn recompute_hash(&self) -> Result<String, MarketClockErrorV1> {
        self.compute_hash()
    }

    fn compute_hash(&self) -> Result<String, MarketClockErrorV1> {
        let mut writer =
            CanonicalWriter::new(DAY_OPEN_LANE_FACT_HASH_DOMAIN).map_err(clock_canonical)?;
        writer
            .unsigned_int("schemaVersion", self.schema_version)
            .map_err(clock_canonical)?;
        writer
            .unsigned_int("canonicalEncodingVersion", self.canonical_encoding_version)
            .map_err(clock_canonical)?;
        tagged_text(&mut writer, "instrumentId", &self.instrument_id)?;
        writer
            .signed_long("referencePrice", self.reference_price.raw())
            .map_err(clock_canonical)?;
        writer
            .signed_long("spreadBps", self.spread_bps.minor_units())
            .map_err(clock_canonical)?;
        writer
            .signed_long(
                "effectiveSpreadBps",
                self.effective_spread_bps.minor_units(),
            )
            .map_err(clock_canonical)?;
        writer
            .signed_long("baseVolumeAtOpen", self.base_volume_at_open.units())
            .map_err(clock_canonical)?;
        let tick_budgets = self
            .tick_budgets
            .iter()
            .map(|quantity| quantity.units())
            .collect::<Vec<_>>();
        writer
            .signed_long_list("tickBudgets", &tick_budgets)
            .map_err(clock_canonical)?;
        writer
            .signed_long(
                "liquidityPolicyVersion",
                i64_from_u64(self.liquidity_policy_version)?,
            )
            .map_err(clock_canonical)?;
        writer
            .hash_reference("liquidityPolicyHash", &self.liquidity_policy_hash)
            .map_err(clock_canonical)?;
        writer
            .signed_long(
                "tickAllocationPolicyVersion",
                i64_from_u64(self.tick_allocation_policy_version)?,
            )
            .map_err(clock_canonical)?;
        writer
            .hash_reference(
                "tickAllocationPolicyHash",
                &self.tick_allocation_policy_hash,
            )
            .map_err(clock_canonical)?;
        writer
            .hash_reference("tickAllocationCurveHash", &self.tick_allocation_curve_hash)
            .map_err(clock_canonical)?;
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
            .map_err(clock_canonical)?;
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
            .map_err(clock_canonical)?;
        writer
            .hash_reference("marketBaseSnapshotHash", &self.market_base_snapshot_hash)
            .map_err(clock_canonical)?;
        tagged_text(
            &mut writer,
            "instrumentStatus",
            self.instrument_status.persisted_name(),
        )?;
        tagged_text(
            &mut writer,
            "instrumentAvailability",
            self.instrument_availability.persisted_name(),
        )?;
        if let Some(context) = &self.participant_context {
            writer
                .hash_reference("participantContextHash", context.context_hash())
                .map_err(clock_canonical)?;
        }
        Ok(writer.finish_hex())
    }

    /// 返回可选的完整参与者上下文。
    #[must_use]
    pub fn participant_context(&self) -> Option<&ParticipantMarketContextV1> {
        self.participant_context.as_ref()
    }
}

/// 构造单 lane 日开状态时使用的历史上下文。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarketDayOpenLaneContextV1<'a> {
    /// 使用已有已提交 lane 的交易单位、冲击上限和数学版本继续开日。
    PriorCommitted(&'a FillStagedCommitMarketStateV1),
    /// 没有前日已提交 lane，全部静态约束显式来自工具描述和策略。
    NoPriorCommittedLane {
        /// 目标市场代次；必须与日开事实一致。
        generation_id: &'a str,
        /// 静态工具交易单位。
        lot_size_units: Quantity,
        /// 静态临时冲击上限。
        temporary_impact_cap_bps: RateBps,
        /// 静态永久冲击上限。
        permanent_impact_cap_bps: RateBps,
        /// 静态库存压力上限。
        inventory_pressure_cap_bps: RateBps,
        /// 静态冲击数学算法版本。
        math_algorithm_version: &'a str,
    },
}

/// 同一 generation/day 的完整多 lane 外部日开事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketDayOpenFactsV1 {
    day_id: u64,
    generation_id: GenerationId,
    ticks_per_day: u32,
    lanes: BTreeMap<String, MarketDayOpenLaneFactsV1>,
    facts_hash: String,
}

impl MarketDayOpenFactsV1 {
    /// 校验日期、generation、tick 总数和各 lane 事实并派生闭合哈希。
    pub fn new(
        day_id: u64,
        generation_id: String,
        ticks_per_day: u32,
        lanes: BTreeMap<String, MarketDayOpenLaneFactsV1>,
    ) -> Result<Self, MarketClockErrorV1> {
        if i64::try_from(day_id).is_err() {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidDayOpenFacts,
                "day-open dayId exceeds the signed long range",
            ));
        }
        if ticks_per_day == 0 {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidDayOpenFacts,
                "day-open ticksPerDay must be positive",
            ));
        }
        let generation_id = GenerationId::parse(&generation_id).map_err(|_| {
            failure(
                MarketClockErrorCodeV1::InvalidDayOpenFacts,
                "day-open generationId must be a canonical ten-digit identifier",
            )
        })?;
        if lanes.is_empty() {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidDayOpenFacts,
                "day-open facts must contain at least one lane",
            ));
        }
        for (instrument_id, facts) in &lanes {
            if instrument_id != facts.instrument_id() {
                return Err(failure(
                    MarketClockErrorCodeV1::InvalidDayOpenFacts,
                    "day-open lane key differs from its fact instrument",
                ));
            }
            if facts.tick_budgets.len()
                != usize::try_from(ticks_per_day).map_err(|_| {
                    failure(
                        MarketClockErrorCodeV1::InvalidDayOpenFacts,
                        "ticksPerDay exceeds addressable range",
                    )
                })?
            {
                return Err(failure(
                    MarketClockErrorCodeV1::InvalidDayOpenFacts,
                    "day-open tickBudgets length differs from ticksPerDay",
                ));
            }
            if facts.recompute_hash()? != facts.fact_hash() {
                return Err(failure(
                    MarketClockErrorCodeV1::InvalidDayOpenFacts,
                    "day-open lane fact hash does not re-derive",
                ));
            }
            if let Some(context) = facts.participant_context() {
                context
                    .validate_snapshot_binding(
                        instrument_id,
                        day_id,
                        &generation_id.to_string(),
                        &facts.participant_open_input_id,
                        &facts.participant_open_input_hash,
                    )
                    .map_err(|error| {
                        failure(
                            MarketClockErrorCodeV1::InvalidDayOpenFacts,
                            format!("participant context does not match day-open facts: {error}"),
                        )
                    })?;
            }
        }
        let mut facts = Self {
            day_id,
            generation_id,
            ticks_per_day,
            lanes,
            facts_hash: String::new(),
        };
        facts.facts_hash = facts.compute_hash()?;
        Ok(facts)
    }

    /// 返回目标市场日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回目标保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回当日 tick 总数。
    #[must_use]
    pub const fn ticks_per_day(&self) -> u32 {
        self.ticks_per_day
    }

    /// 返回按标的排序的不可变日开事实映射。
    #[must_use]
    pub const fn lanes(&self) -> &BTreeMap<String, MarketDayOpenLaneFactsV1> {
        &self.lanes
    }

    /// 返回多 lane 日开事实的闭合哈希。
    #[must_use]
    pub fn facts_hash(&self) -> &str {
        &self.facts_hash
    }

    /// 重新派生并返回闭合哈希。
    pub fn recompute_hash(&self) -> Result<String, MarketClockErrorV1> {
        self.compute_hash()
    }

    fn compute_hash(&self) -> Result<String, MarketClockErrorV1> {
        let mut writer =
            CanonicalWriter::new(DAY_OPEN_FACTS_HASH_DOMAIN).map_err(clock_canonical)?;
        writer
            .unsigned_int("schemaVersion", MARKET_SCHEMA_VERSION)
            .map_err(clock_canonical)?;
        writer
            .unsigned_int(
                "canonicalEncodingVersion",
                MARKET_CANONICAL_ENCODING_VERSION,
            )
            .map_err(clock_canonical)?;
        writer
            .signed_long("dayId", i64_from_u64(self.day_id)?)
            .map_err(clock_canonical)?;
        tagged_text(&mut writer, "generationId", &self.generation_id.to_string())?;
        writer
            .unsigned_int("ticksPerDay", self.ticks_per_day)
            .map_err(clock_canonical)?;
        writer
            .unsigned_int(
                "laneCount",
                u32::try_from(self.lanes.len()).map_err(|_| {
                    failure(
                        MarketClockErrorCodeV1::ArithmeticOverflow,
                        "day-open lane count exceeds u32",
                    )
                })?,
            )
            .map_err(clock_canonical)?;
        for (instrument_id, facts) in &self.lanes {
            tagged_text(&mut writer, "instrumentId", instrument_id)?;
            writer
                .hash_reference("factHash", &facts.fact_hash)
                .map_err(clock_canonical)?;
        }
        Ok(writer.finish_hex())
    }
}

/// 一步玩家/成交影响输入。
///
/// 输入只描述已经决定执行的影响事实，不含账户、订单或账本；下层仍由
/// `FillImpactTransitionPolicyV1` 与 `apply_fill_to_market_lane_v1` 独占计算。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketLaneImpactInputV1 {
    instrument_id: String,
    fill_id: String,
    fill_sequence: u64,
    participant_input_hash: String,
    side: OrderSide,
    quantity: Quantity,
    realized_permanent_impact: RateBps,
    policy: FillImpactTransitionPolicyV1,
}

impl MarketLaneImpactInputV1 {
    /// 创建经严格值域校验的影响输入。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        instrument_id: String,
        fill_id: String,
        fill_sequence: u64,
        participant_input_hash: String,
        side: OrderSide,
        quantity: Quantity,
        realized_permanent_impact: RateBps,
        policy: FillImpactTransitionPolicyV1,
    ) -> Result<Self, MarketClockErrorV1> {
        let instrument_id =
            require_lower_identifier(instrument_id, "instrumentId", 64).map_err(domain_impact)?;
        let fill_id = require_visible_identifier(fill_id, "fillId", 128).map_err(domain_impact)?;
        if i64::try_from(fill_sequence).is_err() {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidImpact,
                "impact fillSequence exceeds the signed long range",
            ));
        }
        let participant_input_hash =
            require_non_genesis_hash(participant_input_hash, "participantInputHash")
                .map_err(domain_impact)?;
        if quantity.units() <= 0 {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidImpact,
                "impact quantity must be positive",
            ));
        }
        if realized_permanent_impact.minor_units() < 0 {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidImpact,
                "realizedPermanentImpact must be non-negative",
            ));
        }
        Ok(Self {
            instrument_id,
            fill_id,
            fill_sequence,
            participant_input_hash,
            side,
            quantity,
            realized_permanent_impact,
            policy,
        })
    }

    /// 返回目标 lane 标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回成交影响身份。
    #[must_use]
    pub fn fill_id(&self) -> &str {
        &self.fill_id
    }

    /// 返回 lane 当日单调成交影响序列；首笔从 1 开始。
    #[must_use]
    pub const fn fill_sequence(&self) -> u64 {
        self.fill_sequence
    }

    /// 返回买卖方向。
    #[must_use]
    pub const fn side(&self) -> OrderSide {
        self.side
    }

    /// 返回影响数量。
    #[must_use]
    pub const fn quantity(&self) -> Quantity {
        self.quantity
    }

    /// 返回版本化冲击策略。
    #[must_use]
    pub const fn policy(&self) -> &FillImpactTransitionPolicyV1 {
        &self.policy
    }
}

/// 宿主提交的一次市场时钟推进请求。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketClockAdvanceRequestV1 {
    target: MarketClockTargetV1,
    policy: MarketClockPolicyV1,
    day_open_facts: BTreeMap<u64, MarketDayOpenFactsV1>,
    impacts: BTreeMap<MarketClockTargetV1, Vec<MarketLaneImpactInputV1>>,
}

impl MarketClockAdvanceRequestV1 {
    /// 创建只含目标与策略的空请求。
    #[must_use]
    pub fn new(target: MarketClockTargetV1, policy: MarketClockPolicyV1) -> Self {
        Self {
            target,
            policy,
            day_open_facts: BTreeMap::new(),
            impacts: BTreeMap::new(),
        }
    }

    /// 添加某日完整外部日开事实；重复日或日期键不一致时拒绝。
    pub fn push_day_open_facts(
        &mut self,
        facts: MarketDayOpenFactsV1,
    ) -> Result<(), MarketClockErrorV1> {
        let day_id = facts.day_id();
        if self.day_open_facts.contains_key(&day_id) {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidDayOpenFacts,
                "duplicate day-open facts for the same market day",
            ));
        }
        self.day_open_facts.insert(day_id, facts);
        Ok(())
    }

    /// 添加指定时钟位置的一批影响输入，执行时按 lane/fill 身份稳定排序。
    pub fn push_impacts(
        &mut self,
        position: MarketClockTargetV1,
        impacts: impl IntoIterator<Item = MarketLaneImpactInputV1>,
    ) {
        self.impacts.entry(position).or_default().extend(impacts);
    }

    /// 返回目标时点。
    #[must_use]
    pub const fn target(&self) -> MarketClockTargetV1 {
        self.target
    }

    /// 返回推进策略。
    #[must_use]
    pub const fn policy(&self) -> MarketClockPolicyV1 {
        self.policy
    }

    /// 返回按日排序的外部日开事实。
    #[must_use]
    pub const fn day_open_facts(&self) -> &BTreeMap<u64, MarketDayOpenFactsV1> {
        &self.day_open_facts
    }

    /// 返回按位置排序的影响批次。
    #[must_use]
    pub const fn impacts(&self) -> &BTreeMap<MarketClockTargetV1, Vec<MarketLaneImpactInputV1>> {
        &self.impacts
    }
}

/// 一次推进的状态类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarketClockAdvanceStatusV1 {
    /// 状态发生了确定性推进。
    Advanced,
    /// 目标等于当前已提交时点，返回原状态与哈希。
    Replayed,
    /// 目标倒退且策略要求保留最后已提交状态。
    IgnoredBackward,
}

/// 一次实际开盘所使用的外部事实与开盘 bundle 闭合证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketClockDayOpenReceiptV1 {
    day_id: u64,
    facts_hash: String,
    bundle_hash: String,
}

impl MarketClockDayOpenReceiptV1 {
    /// 返回实际打开的市场日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回该日外部事实闭合哈希。
    #[must_use]
    pub fn facts_hash(&self) -> &str {
        &self.facts_hash
    }

    /// 返回由 Rust 构造并校验的开盘 bundle hash。
    #[must_use]
    pub fn bundle_hash(&self) -> &str {
        &self.bundle_hash
    }
}

/// 市场时钟推进的原子结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketClockAdvanceV1 {
    state: MarketSessionClockV1,
    status: MarketClockAdvanceStatusV1,
    closed_days: Vec<u64>,
    opened_days: Vec<MarketClockDayOpenReceiptV1>,
    ticks_advanced: u64,
    impacts_applied: u64,
}

impl MarketClockAdvanceV1 {
    /// 返回推进后的新已提交会话时钟；失败时调用方不会获得此值。
    #[must_use]
    pub const fn state(&self) -> &MarketSessionClockV1 {
        &self.state
    }

    /// 消费结果并返回新会话时钟。
    #[must_use]
    pub fn into_state(self) -> MarketSessionClockV1 {
        self.state
    }

    /// 返回状态类别。
    #[must_use]
    pub const fn status(&self) -> MarketClockAdvanceStatusV1 {
        self.status
    }

    /// 返回本次推进实际关闭的旧市场日，按发生顺序排列。
    #[must_use]
    pub fn closed_days(&self) -> &[u64] {
        &self.closed_days
    }

    /// 返回本次实际打开的新市场日证据，按发生顺序排列。
    #[must_use]
    pub fn opened_days(&self) -> &[MarketClockDayOpenReceiptV1] {
        &self.opened_days
    }

    /// 返回本次执行的逐 tick 转换数量。
    #[must_use]
    pub const fn ticks_advanced(&self) -> u64 {
        self.ticks_advanced
    }

    /// 返回本次应用的玩家/成交影响数量。
    #[must_use]
    pub const fn impacts_applied(&self) -> u64 {
        self.impacts_applied
    }
}

/// 外部市场 tick 边界上的单标的路径报价投影。
///
/// 路径核在每个内部步产出新的真实报价与冲击状态；应用层在外部 tick 边界把同一组
/// 值交给市场时钟，替换旧的价格转移输出，同时保持外部预算、tick 游标和日消耗不变。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketPathLaneQuoteV1 {
    clean_mark: Price,
    bid: Price,
    ask: Price,
    impact_state: ImpactState,
}

impl MarketPathLaneQuoteV1 {
    /// 创建并校验一组路径报价；价格必须满足 `bid <= clean <= ask`，冲击状态哈希必须可重算。
    pub fn new(
        clean_mark: Price,
        bid: Price,
        ask: Price,
        impact_state: ImpactState,
    ) -> Result<Self, MarketClockErrorV1> {
        if bid > clean_mark || clean_mark > ask {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidState,
                "path quote bid, clean mark, and ask are not ordered",
            ));
        }
        let impact_hash = impact_state.recompute_hash().map_err(|error| {
            failure(
                MarketClockErrorCodeV1::InvalidState,
                format!("path impact state hash failed: {error}"),
            )
        })?;
        if impact_hash != impact_state.impact_state_hash() {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidState,
                "path impact state hash does not re-derive",
            ));
        }
        Ok(Self {
            clean_mark,
            bid,
            ask,
            impact_state,
        })
    }

    /// 返回路径 clean mark。
    #[must_use]
    pub const fn clean_mark(&self) -> Price {
        self.clean_mark
    }

    /// 返回路径 bid。
    #[must_use]
    pub const fn bid(&self) -> Price {
        self.bid
    }

    /// 返回路径 ask。
    #[must_use]
    pub const fn ask(&self) -> Price {
        self.ask
    }

    /// 返回路径冲击状态。
    #[must_use]
    pub const fn impact_state(&self) -> &ImpactState {
        &self.impact_state
    }
}

/// 已校验、带有闭合状态哈希的不可变多 lane 市场会话时钟。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketSessionClockV1 {
    lanes: MarketLaneSetV1,
    generation_id: GenerationId,
    day_id: u64,
    local_tick: u32,
    ticks_per_day: u32,
    closed: bool,
    state_hash: String,
}

impl MarketSessionClockV1 {
    /// 从已提交 lane 集合创建同步市场会话时钟。
    pub fn from_lanes(lanes: MarketLaneSetV1) -> Result<Self, MarketClockErrorV1> {
        let closed = lanes.markets().values().all(|state| {
            state.day_state().tick_cursor() == u64::from(state.day_state().ticks_per_day())
        });
        Self::from_lanes_with_closed(lanes, closed)
    }

    /// 从已提交 lane 集合创建显式阶段的市场会话时钟。
    ///
    /// 同一外部 tick 内运行多个内部路径步时，最后可执行 tick 的成交会把 `tickCursor`
    /// 推进到 `ticksPerDay`，但外部日尚未关闭；`closed=false` 表示仍需继续内部路径并显式闭市。
    pub fn from_lanes_with_closed(
        lanes: MarketLaneSetV1,
        closed: bool,
    ) -> Result<Self, MarketClockErrorV1> {
        let first = lanes.markets().values().next().ok_or_else(|| {
            failure(
                MarketClockErrorCodeV1::InvalidState,
                "market session clock requires at least one lane",
            )
        })?;
        let ticks_per_day = first.day_state().ticks_per_day();
        let day_id = first.snapshot().day_id();
        let snapshot_tick = first.snapshot().tick();
        let generation_id =
            GenerationId::parse(first.snapshot().generation_id()).map_err(|_| {
                failure(
                    MarketClockErrorCodeV1::InvalidState,
                    "market lane generationId is not canonical",
                )
            })?;
        for state in lanes.markets().values() {
            validate_market_lane_state_v1(state).map_err(lane_failure)?;
            let snapshot = state.snapshot();
            let day_state = state.day_state();
            if snapshot.generation_id() != generation_id.to_string()
                || snapshot.day_id() != day_id
                || snapshot.tick() != snapshot_tick
                || day_state.ticks_per_day() != ticks_per_day
            {
                return Err(failure(
                    MarketClockErrorCodeV1::InvalidState,
                    "market lane generation, day, tick, or ticksPerDay diverged",
                ));
            }
        }
        let exhausted = lanes
            .markets()
            .values()
            .all(|state| state.day_state().tick_cursor() == u64::from(ticks_per_day));
        if closed && !exhausted {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidState,
                "closed market clock requires every lane tick cursor at day end",
            ));
        }
        if !closed && snapshot_tick >= u64::from(ticks_per_day) {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidState,
                "open market clock cannot carry a closed snapshot tick",
            ));
        }
        let local_tick = u32::try_from(snapshot_tick).map_err(|_| {
            failure(
                MarketClockErrorCodeV1::ArithmeticOverflow,
                "market snapshot tick exceeds u32",
            )
        })?;
        let mut clock = Self {
            lanes,
            generation_id,
            day_id,
            local_tick,
            ticks_per_day,
            closed,
            state_hash: String::new(),
        };
        clock.state_hash = clock.compute_hash()?;
        Ok(clock)
    }

    /// 返回当前已提交保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回当前市场日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回当前已提交 local tick；闭市后仍保留最后可执行 tick。
    #[must_use]
    pub const fn local_tick(&self) -> u32 {
        self.local_tick
    }

    /// 返回当日 tick 总数。
    #[must_use]
    pub const fn ticks_per_day(&self) -> u32 {
        self.ticks_per_day
    }

    /// 返回当前是否所有 lane 都已闭市。
    #[must_use]
    pub const fn is_closed(&self) -> bool {
        self.closed
    }

    /// 返回当前时钟目标/位置值。
    #[must_use]
    pub const fn position(&self) -> MarketClockTargetV1 {
        MarketClockTargetV1 {
            day_id: self.day_id,
            local_tick: self.local_tick,
        }
    }

    /// 返回当前 lane 集合。
    #[must_use]
    pub const fn lanes(&self) -> &MarketLaneSetV1 {
        &self.lanes
    }

    /// 返回覆盖全部 lane 哈希、时钟相位和可执行报价的会话状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 重新校验全部 lane 并派生会话状态哈希。
    pub fn recompute_hash(&self) -> Result<String, MarketClockErrorV1> {
        for state in self.lanes.markets().values() {
            validate_market_lane_state_v1(state).map_err(lane_failure)?;
        }
        self.compute_hash()
    }

    /// 按请求原子推进到目标 campaign day/local tick。
    ///
    /// 执行顺序固定为：在当前可执行位置先应用影响，再逐 tick 推进；到达最后 tick 后闭市；
    /// 跨日时要求逐日完整外部日开事实并由 Rust 构造开盘 bundle。重复目标直接返回原状态；
    /// 已闭市会话拒绝非空影响输入，下一日必须先显式打开或在无影响请求中推进。
    pub fn advance(
        &self,
        request: &MarketClockAdvanceRequestV1,
    ) -> Result<MarketClockAdvanceV1, MarketClockErrorV1> {
        let ticks_per_day = self.ticks_per_day;
        let last_executable_tick = ticks_per_day.checked_sub(1).ok_or_else(|| {
            failure(
                MarketClockErrorCodeV1::InvalidState,
                "market session ticksPerDay must be positive",
            )
        })?;
        if request.target.local_tick > ticks_per_day {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidTarget,
                "target localTick exceeds ticksPerDay",
            ));
        }
        let current = self.position();
        let target = request.target;
        let target_is_closed_sentinel = target.local_tick == ticks_per_day;
        if self.closed && request.impacts.values().any(|inputs| !inputs.is_empty()) {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidImpact,
                "cannot apply impacts to a closed market day",
            ));
        }
        let same_day = target.day_id == self.day_id;
        if target.day_id < current.day_id || (same_day && target.local_tick < current.local_tick) {
            return match request.policy.backward {
                MarketClockBackwardPolicyV1::Reject => Err(failure(
                    MarketClockErrorCodeV1::BackwardsTarget,
                    "target market clock precedes the committed clock",
                )),
                MarketClockBackwardPolicyV1::RetainCommitted => Ok(self.result(
                    MarketClockAdvanceStatusV1::IgnoredBackward,
                    Vec::new(),
                    Vec::new(),
                    0,
                    0,
                )),
            };
        }
        if same_day && target_is_closed_sentinel && self.closed {
            return Ok(self.result(
                MarketClockAdvanceStatusV1::Replayed,
                Vec::new(),
                Vec::new(),
                0,
                0,
            ));
        }
        if same_day && self.closed && target.local_tick > current.local_tick {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidTarget,
                "cannot advance within a closed market day",
            ));
        }
        let day_distance = target.day_id.saturating_sub(self.day_id);
        if day_distance > 1 && request.policy.multi_day == MarketClockMultiDayPolicyV1::Reject {
            return Err(failure(
                MarketClockErrorCodeV1::MultiDayTargetRejected,
                "multi-day market clock advancement is disabled by policy",
            ));
        }
        let at_current_position =
            same_day && !target_is_closed_sentinel && target.local_tick == current.local_tick;

        if target.day_id > self.day_id {
            let required_days = required_open_days(self.day_id, target.day_id)?;
            let required_day_set = required_days.iter().copied().collect::<BTreeSet<_>>();
            for day_id in request.day_open_facts.keys() {
                if !required_day_set.contains(day_id) {
                    return Err(failure(
                        MarketClockErrorCodeV1::UnexpectedDayOpenFacts,
                        format!("day-open facts for day {day_id} are outside this transition"),
                    ));
                }
            }
            for day_id in &required_days {
                let facts = request.day_open_facts.get(day_id).ok_or_else(|| {
                    failure(
                        MarketClockErrorCodeV1::MissingDayOpenFacts,
                        format!("day-open facts for day {day_id} are missing"),
                    )
                })?;
                validate_day_open_facts(facts, *day_id, self, self.lanes.markets())?;
            }
        } else if !at_current_position && !request.day_open_facts.is_empty() {
            return Err(failure(
                MarketClockErrorCodeV1::UnexpectedDayOpenFacts,
                "day-open facts cannot be used without opening a new market day",
            ));
        }

        let mut pending_impacts =
            validate_impacts(self, target, &request.impacts, at_current_position)?;
        if at_current_position && pending_impacts.is_empty() {
            return Ok(self.result(
                MarketClockAdvanceStatusV1::Replayed,
                Vec::new(),
                Vec::new(),
                0,
                0,
            ));
        }
        let mut lanes = self.lanes.markets().clone();
        let mut day_id = self.day_id;
        let mut local_tick = if self.closed && target.day_id > self.day_id {
            ticks_per_day
        } else {
            self.local_tick
        };
        let mut closed_days = Vec::new();
        let mut opened_days = Vec::new();
        let mut ticks_advanced = 0_u64;
        let mut impacts_applied = 0_u64;

        loop {
            let position = MarketClockTargetV1 { day_id, local_tick };
            if let Some(impacts) = pending_impacts.remove(&position) {
                for impact in impacts {
                    if apply_impact(&mut lanes, day_id, local_tick, &impact)? {
                        impacts_applied = impacts_applied
                            .checked_add(1)
                            .ok_or_else(|| overflow("market clock applied impact count"))?;
                    }
                }
            }
            if (target_is_closed_sentinel && day_id == target.day_id && local_tick == ticks_per_day)
                || (!target_is_closed_sentinel && position == target)
            {
                break;
            }
            if day_id < target.day_id {
                if local_tick < last_executable_tick {
                    advance_lanes_one_tick(&mut lanes)?;
                    local_tick = local_tick
                        .checked_add(1)
                        .ok_or_else(|| overflow("market clock local tick"))?;
                    ticks_advanced = ticks_advanced
                        .checked_add(1)
                        .ok_or_else(|| overflow("market clock tick count"))?;
                    continue;
                }
                if local_tick == last_executable_tick {
                    close_lanes_for_clock(&mut lanes)?;
                    local_tick = ticks_per_day;
                    record_closed_day(&mut closed_days, day_id);
                    continue;
                }
                record_closed_day(&mut closed_days, day_id);
                let next_day = day_id
                    .checked_add(1)
                    .ok_or_else(|| overflow("next market day"))?;
                let facts = request.day_open_facts.get(&next_day).ok_or_else(|| {
                    failure(
                        MarketClockErrorCodeV1::MissingDayOpenFacts,
                        format!("day-open facts for day {next_day} are missing"),
                    )
                })?;
                let bundle = build_day_open_bundle(next_day, &lanes, facts)?;
                lanes = apply_next_day_open_v1(&lanes, &bundle).map_err(lane_failure)?;
                opened_days.push(MarketClockDayOpenReceiptV1 {
                    day_id: next_day,
                    facts_hash: facts.facts_hash().to_owned(),
                    bundle_hash: bundle.bundle_hash().to_owned(),
                });
                day_id = next_day;
                local_tick = 0;
                continue;
            }

            if local_tick < last_executable_tick && local_tick < target.local_tick {
                advance_lanes_one_tick(&mut lanes)?;
                local_tick = local_tick
                    .checked_add(1)
                    .ok_or_else(|| overflow("market clock local tick"))?;
                ticks_advanced = ticks_advanced
                    .checked_add(1)
                    .ok_or_else(|| overflow("market clock tick count"))?;
                continue;
            }
            if local_tick == last_executable_tick && target_is_closed_sentinel {
                close_lanes_for_clock(&mut lanes)?;
                local_tick = ticks_per_day;
                record_closed_day(&mut closed_days, day_id);
                continue;
            }
            return Err(failure(
                MarketClockErrorCodeV1::InvalidState,
                "market clock transition reached an inconsistent position",
            ));
        }
        if !pending_impacts.is_empty() {
            return Err(failure(
                MarketClockErrorCodeV1::ImpactPositionOutOfRange,
                "impact inputs remain outside the traversed market clock path",
            ));
        }
        let lane_set = MarketLaneSetV1::new(lanes).map_err(lane_failure)?;
        let state = Self::from_lanes(lane_set)?;
        let target_reached = if target_is_closed_sentinel {
            state.day_id() == target.day_id && state.is_closed()
        } else {
            state.day_id() == target.day_id && state.local_tick() == target.local_tick
        };
        if !target_reached {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidState,
                "derived market clock position differs from the requested target",
            ));
        }
        if state.is_closed()
            && closed_days.last().copied() != Some(state.day_id())
            && (!self.closed || self.day_id != state.day_id())
        {
            closed_days.push(state.day_id());
        }
        let status = if ticks_advanced == 0
            && impacts_applied == 0
            && opened_days.is_empty()
            && state == *self
        {
            MarketClockAdvanceStatusV1::Replayed
        } else {
            MarketClockAdvanceStatusV1::Advanced
        };
        Ok(MarketClockAdvanceV1 {
            state,
            status,
            closed_days,
            opened_days,
            ticks_advanced,
            impacts_applied,
        })
    }

    /// 显式把当前市场日推进到闭市游标；已闭市时幂等重放。
    pub fn close_day(&self) -> Result<MarketClockAdvanceV1, MarketClockErrorV1> {
        let target = MarketClockTargetV1::new(self.day_id, self.ticks_per_day)?;
        self.advance(&MarketClockAdvanceRequestV1::new(
            target,
            MarketClockPolicyV1::strict(),
        ))
    }

    /// 用路径核产出的真实报价推进到下一外部 tick。
    ///
    /// 转换只替换报价、冲击状态与可执行价，外部 tick 预算、日消耗、成交游标和参与者上下文
    /// 全部保持原值；任一 lane 缺失、身份不符、哈希失败或报价倒置时整次转换拒绝。
    pub fn advance_to_next_tick_with_path_quotes(
        &self,
        quotes: &BTreeMap<String, MarketPathLaneQuoteV1>,
    ) -> Result<MarketClockAdvanceV1, MarketClockErrorV1> {
        if self.closed {
            return Err(failure(
                MarketClockErrorCodeV1::DayNotComplete,
                "closed market day cannot advance to another tick",
            ));
        }
        let next_tick = self.local_tick.checked_add(1).ok_or_else(|| {
            failure(
                MarketClockErrorCodeV1::ArithmeticOverflow,
                "path-driven market tick overflow",
            )
        })?;
        if next_tick >= self.ticks_per_day {
            return Err(failure(
                MarketClockErrorCodeV1::DayNotComplete,
                "path-driven tick advance cannot pass the last executable tick",
            ));
        }
        if quotes.len() != self.lanes.markets().len()
            || quotes.keys().ne(self.lanes.markets().keys())
        {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidState,
                "path quote set differs from the committed lane identities",
            ));
        }
        let mut next_lanes = BTreeMap::new();
        for (instrument_id, before) in self.lanes.markets() {
            validate_market_lane_state_v1(before).map_err(lane_failure)?;
            let path_quote = quotes.get(instrument_id).ok_or_else(|| {
                failure(
                    MarketClockErrorCodeV1::InvalidState,
                    format!("path quote is missing lane {instrument_id}"),
                )
            })?;
            if path_quote.impact_state.instrument_id() != instrument_id {
                return Err(failure(
                    MarketClockErrorCodeV1::InvalidState,
                    format!("path impact identity differs for lane {instrument_id}"),
                ));
            }
            let before_snapshot = before.snapshot();
            let before_day = before.day_state();
            let next_day_version = before_day
                .state_version()
                .checked_add(1)
                .ok_or_else(|| overflow("path day-state version"))?;
            require_signed_version(next_day_version, "path day-state version")?;
            let next_snapshot_version = before_snapshot
                .state_version()
                .checked_add(1)
                .ok_or_else(|| overflow("path snapshot version"))?;
            require_signed_version(next_snapshot_version, "path snapshot version")?;
            let target_cursor = before_day.tick_cursor().max(u64::from(next_tick));
            let next_day = before_day
                .with_progress(
                    before_day.daily_player_consumed(),
                    before_day.tick_consumed().to_vec(),
                    target_cursor,
                    before_day.last_committed_fill_seq(),
                    next_day_version,
                )
                .map_err(|error| {
                    failure(
                        MarketClockErrorCodeV1::InvalidState,
                        format!("path day state failed: {error}"),
                    )
                })?;
            let tick_index = usize::try_from(next_tick).map_err(|_| {
                failure(
                    MarketClockErrorCodeV1::ArithmeticOverflow,
                    "path tick exceeds addressable range",
                )
            })?;
            let tick_budget = next_day
                .tick_budget()
                .get(tick_index)
                .copied()
                .ok_or_else(|| {
                    failure(
                        MarketClockErrorCodeV1::InvalidState,
                        "path tick budget is missing",
                    )
                })?;
            let next_snapshot = LiquiditySnapshot::new(
                before_snapshot.schema_version(),
                before_snapshot.canonical_encoding_version(),
                before_snapshot.instrument_id().to_owned(),
                u64::from(next_tick),
                before_snapshot.day_id(),
                before_snapshot.generation_id().to_owned(),
                path_quote.clean_mark,
                path_quote.bid,
                path_quote.ask,
                before_snapshot.spread_bps(),
                before_snapshot.effective_spread_bps(),
                before_snapshot.lot_size_units(),
                before_snapshot.base_volume_at_open(),
                tick_budget,
                before_snapshot.daily_player_budget(),
                before_snapshot.daily_player_consumed(),
                path_quote.impact_state.permanent_impact(),
                before_snapshot.temporary_impact_cap_bps(),
                path_quote.impact_state.permanent_impact_cap_bps(),
                path_quote.impact_state.inventory_pressure_bps(),
                path_quote.impact_state.inventory_pressure_cap_bps(),
                path_quote.impact_state.state_version(),
                path_quote.impact_state.impact_state_hash().to_owned(),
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
            .map_err(|error| {
                failure(
                    MarketClockErrorCodeV1::InvalidState,
                    format!("path snapshot failed: {error}"),
                )
            })?;
            let next_state = FillStagedCommitMarketStateV1::with_execution(
                next_snapshot,
                next_day,
                path_quote.impact_state.clone(),
                before.instrument_status(),
                before.availability(),
                path_quote.clean_mark,
            )
            .and_then(|state| state.with_participant_context(before.participant_context().cloned()))
            .map_err(|error| {
                failure(
                    MarketClockErrorCodeV1::InvalidState,
                    format!("path lane composite failed: {error}"),
                )
            })?;
            validate_market_lane_state_v1(&next_state).map_err(lane_failure)?;
            next_lanes.insert(instrument_id.clone(), next_state);
        }
        let lane_set = MarketLaneSetV1::new(next_lanes).map_err(lane_failure)?;
        let state = Self::from_lanes(lane_set)?;
        Ok(MarketClockAdvanceV1 {
            state,
            status: MarketClockAdvanceStatusV1::Advanced,
            closed_days: Vec::new(),
            opened_days: Vec::new(),
            ticks_advanced: 1,
            impacts_applied: 0,
        })
    }

    /// 在当前日已闭市后，使用完整外部日开事实打开下一市场日。
    pub fn open_next_day(
        &self,
        facts: MarketDayOpenFactsV1,
    ) -> Result<MarketClockAdvanceV1, MarketClockErrorV1> {
        if !self.closed {
            return Err(failure(
                MarketClockErrorCodeV1::DayNotComplete,
                "market day must be closed before opening the next day",
            ));
        }
        if facts.day_id()
            != self
                .day_id
                .checked_add(1)
                .ok_or_else(|| overflow("next market day"))?
        {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidDayOpenFacts,
                "day-open facts are not for the next market day",
            ));
        }
        let target = MarketClockTargetV1::new(facts.day_id(), 0)?;
        let mut request = MarketClockAdvanceRequestV1::new(target, MarketClockPolicyV1::strict());
        request.push_day_open_facts(facts)?;
        self.advance(&request)
    }

    fn result(
        &self,
        status: MarketClockAdvanceStatusV1,
        closed_days: Vec<u64>,
        opened_days: Vec<MarketClockDayOpenReceiptV1>,
        ticks_advanced: u64,
        impacts_applied: u64,
    ) -> MarketClockAdvanceV1 {
        MarketClockAdvanceV1 {
            state: self.clone(),
            status,
            closed_days,
            opened_days,
            ticks_advanced,
            impacts_applied,
        }
    }

    fn compute_hash(&self) -> Result<String, MarketClockErrorV1> {
        let mut writer =
            CanonicalWriter::new(SESSION_STATE_HASH_DOMAIN).map_err(clock_canonical)?;
        writer
            .unsigned_int("schemaVersion", MARKET_SCHEMA_VERSION)
            .map_err(clock_canonical)?;
        writer
            .unsigned_int(
                "canonicalEncodingVersion",
                MARKET_CANONICAL_ENCODING_VERSION,
            )
            .map_err(clock_canonical)?;
        tagged_text(&mut writer, "generationId", &self.generation_id.to_string())?;
        writer
            .signed_long("dayId", i64_from_u64(self.day_id)?)
            .map_err(clock_canonical)?;
        tagged_text(
            &mut writer,
            "phase",
            if self.closed {
                PHASE_CLOSED
            } else {
                PHASE_OPEN
            },
        )?;
        writer
            .unsigned_int("localTick", self.local_tick)
            .map_err(clock_canonical)?;
        writer
            .unsigned_int("ticksPerDay", self.ticks_per_day)
            .map_err(clock_canonical)?;
        writer
            .unsigned_int(
                "laneCount",
                u32::try_from(self.lanes.markets().len()).map_err(|_| {
                    failure(
                        MarketClockErrorCodeV1::ArithmeticOverflow,
                        "market lane count exceeds u32",
                    )
                })?,
            )
            .map_err(clock_canonical)?;
        for (instrument_id, state) in self.lanes.markets() {
            tagged_text(&mut writer, "instrumentId", instrument_id)?;
            writer
                .hash_reference("snapshotHash", state.snapshot().snapshot_hash())
                .map_err(clock_canonical)?;
            writer
                .hash_reference("dayStateHash", state.day_state().liquidity_day_state_hash())
                .map_err(clock_canonical)?;
            writer
                .hash_reference("impactStateHash", state.impact_state().impact_state_hash())
                .map_err(clock_canonical)?;
            tagged_text(
                &mut writer,
                "instrumentStatus",
                state.instrument_status().persisted_name(),
            )?;
            tagged_text(
                &mut writer,
                "instrumentAvailability",
                state.availability().persisted_name(),
            )?;
            writer
                .signed_long("executablePrice", state.executable_price().raw())
                .map_err(clock_canonical)?;
            if let Some(context) = state.participant_context() {
                writer
                    .hash_reference("participantContextHash", context.context_hash())
                    .map_err(clock_canonical)?;
            }
        }
        Ok(writer.finish_hex())
    }
}

fn required_open_days(current_day: u64, target_day: u64) -> Result<Vec<u64>, MarketClockErrorV1> {
    if target_day <= current_day {
        return Ok(Vec::new());
    }
    let mut days = Vec::new();
    let mut day = current_day
        .checked_add(1)
        .ok_or_else(|| overflow("next market day"))?;
    loop {
        days.push(day);
        if day == target_day {
            return Ok(days);
        }
        day = day
            .checked_add(1)
            .ok_or_else(|| overflow("next market day"))?;
    }
}

fn validate_day_open_facts(
    facts: &MarketDayOpenFactsV1,
    expected_day: u64,
    clock: &MarketSessionClockV1,
    lanes: &BTreeMap<String, FillStagedCommitMarketStateV1>,
) -> Result<(), MarketClockErrorV1> {
    if facts.day_id() != expected_day
        || facts.generation_id() != clock.generation_id()
        || facts.ticks_per_day() != clock.ticks_per_day()
        || facts.lanes().len() < lanes.len()
    {
        return Err(failure(
            MarketClockErrorCodeV1::InvalidDayOpenFacts,
            "day-open facts do not cover generation, day, tick count, or current lanes",
        ));
    }
    if facts.recompute_hash()? != facts.facts_hash() {
        return Err(failure(
            MarketClockErrorCodeV1::InvalidDayOpenFacts,
            "day-open facts hash does not re-derive",
        ));
    }
    for instrument_id in lanes.keys() {
        let lane_facts = facts.lanes().get(instrument_id).ok_or_else(|| {
            failure(
                MarketClockErrorCodeV1::InvalidDayOpenFacts,
                format!("day-open facts are missing lane {instrument_id}"),
            )
        })?;
        if lane_facts.instrument_id() != instrument_id {
            return Err(failure(
                MarketClockErrorCodeV1::InvalidDayOpenFacts,
                "day-open lane fact identity differs from the current lane set",
            ));
        }
    }
    Ok(())
}

fn validate_impacts(
    clock: &MarketSessionClockV1,
    target: MarketClockTargetV1,
    impacts: &BTreeMap<MarketClockTargetV1, Vec<MarketLaneImpactInputV1>>,
    allow_superseded: bool,
) -> Result<BTreeMap<MarketClockTargetV1, Vec<MarketLaneImpactInputV1>>, MarketClockErrorV1> {
    let current = clock.position();
    let mut pending = BTreeMap::new();
    let mut fill_ids = BTreeSet::new();
    for (position, inputs) in impacts {
        if inputs.is_empty() {
            continue;
        }
        if position.local_tick >= clock.ticks_per_day() {
            return Err(failure(
                MarketClockErrorCodeV1::ImpactPositionOutOfRange,
                "impact input points at a non-executable closed cursor",
            ));
        }
        if allow_superseded && *position < current {
            continue;
        }
        if position.day_id < current.day_id
            || position.day_id > target.day_id
            || (position.day_id == current.day_id && *position < current)
            || (position.day_id == target.day_id && *position > target)
        {
            return Err(failure(
                MarketClockErrorCodeV1::ImpactPositionOutOfRange,
                "impact input position is outside the traversed executable ticks",
            ));
        }
        let mut ordered = inputs.clone();
        ordered.sort_by(|left, right| {
            left.instrument_id()
                .cmp(right.instrument_id())
                .then_with(|| left.fill_sequence().cmp(&right.fill_sequence()))
                .then_with(|| left.fill_id().cmp(right.fill_id()))
        });
        for input in &ordered {
            if !clock.lanes().markets().contains_key(input.instrument_id()) {
                return Err(failure(
                    MarketClockErrorCodeV1::InvalidImpact,
                    format!(
                        "impact references unknown market lane {}",
                        input.instrument_id()
                    ),
                ));
            }
            if !fill_ids.insert(input.fill_id().to_owned()) {
                return Err(failure(
                    MarketClockErrorCodeV1::DuplicateImpact,
                    format!("duplicate impact fillId {}", input.fill_id()),
                ));
            }
        }
        pending.insert(*position, ordered);
    }
    Ok(pending)
}

fn apply_impact(
    lanes: &mut BTreeMap<String, FillStagedCommitMarketStateV1>,
    day_id: u64,
    local_tick: u32,
    input: &MarketLaneImpactInputV1,
) -> Result<bool, MarketClockErrorV1> {
    let state = lanes.get_mut(input.instrument_id()).ok_or_else(|| {
        failure(
            MarketClockErrorCodeV1::InvalidImpact,
            format!("impact lane {} is unavailable", input.instrument_id()),
        )
    })?;
    validate_market_lane_state_v1(state).map_err(lane_failure)?;
    if state.snapshot().day_id() != day_id || state.snapshot().tick() != u64::from(local_tick) {
        return Err(failure(
            MarketClockErrorCodeV1::InvalidImpact,
            "impact position differs from the committed lane clock",
        ));
    }
    let committed_sequence = state.day_state().last_committed_fill_seq();
    if input.fill_sequence < committed_sequence {
        return Ok(false);
    }
    if input.fill_sequence == committed_sequence {
        if state.impact_state().last_pressure_fill_id() == Some(input.fill_id()) {
            return Ok(false);
        }
        return Err(failure(
            MarketClockErrorCodeV1::DuplicateImpact,
            "impact fillSequence was reused with a different fillId",
        ));
    }
    let expected_sequence = committed_sequence
        .checked_add(1)
        .ok_or_else(|| overflow("impact fill sequence"))?;
    if input.fill_sequence > expected_sequence {
        return Err(failure(
            MarketClockErrorCodeV1::InvalidImpact,
            "impact fillSequence skips a committed lane fill",
        ));
    }
    let fill_sequence = input.fill_sequence;
    let next_impact_version = state
        .impact_state()
        .state_version()
        .checked_add(1)
        .ok_or_else(|| overflow("impact state version"))?;
    let after_impact = input
        .policy
        .transition(
            state.impact_state(),
            input.side,
            input.quantity,
            state.snapshot().base_volume_at_open(),
            input.participant_input_hash.clone(),
            input.fill_id.clone(),
            u64::from(local_tick),
            fill_sequence,
            input.realized_permanent_impact,
            next_impact_version,
        )
        .map_err(|error| map_impact_error(error, "impact policy transition failed"))?;
    if after_impact
        .recompute_hash()
        .map_err(|error| map_impact_error(error, "after-impact state hash cannot re-derive"))?
        != after_impact.impact_state_hash()
    {
        return Err(failure(
            MarketClockErrorCodeV1::InvalidImpact,
            "after-impact state hash does not re-derive",
        ));
    }
    let tick_index = usize::try_from(local_tick).map_err(|_| {
        failure(
            MarketClockErrorCodeV1::InvalidImpact,
            "impact local tick exceeds addressable range",
        )
    })?;
    let before_tick_consumed = state
        .day_state()
        .tick_consumed()
        .get(tick_index)
        .copied()
        .ok_or_else(|| {
            failure(
                MarketClockErrorCodeV1::InvalidImpact,
                "impact tick consumption slot is missing",
            )
        })?;
    let after_tick_consumed = Quantity::from_units(
        before_tick_consumed
            .units()
            .checked_add(input.quantity.units())
            .ok_or_else(|| overflow("impact tick consumption"))?,
    )
    .map_err(|error| domain_impact_failure(error, "impact tick consumption is invalid"))?;
    let after_day_consumed = Quantity::from_units(
        state
            .day_state()
            .daily_player_consumed()
            .units()
            .checked_add(input.quantity.units())
            .ok_or_else(|| overflow("impact daily consumption"))?,
    )
    .map_err(|error| domain_impact_failure(error, "impact daily consumption is invalid"))?;
    let next = apply_fill_to_market_lane_v1(
        state,
        u64::from(local_tick),
        after_tick_consumed,
        after_day_consumed,
        fill_sequence,
        &after_impact,
    )
    .map_err(|error| {
        if error.code() == MarketLaneErrorCodeV1::ArithmeticOverflow {
            lane_failure(error)
        } else {
            failure(
                MarketClockErrorCodeV1::InvalidImpact,
                format!("impact cannot be applied to the committed lane: {error}"),
            )
        }
    })?;
    validate_market_lane_state_v1(&next).map_err(lane_failure)?;
    *state = next;
    Ok(true)
}

fn advance_lanes_one_tick(
    lanes: &mut BTreeMap<String, FillStagedCommitMarketStateV1>,
) -> Result<(), MarketClockErrorV1> {
    let next = advance_all_snapshots_to_next_tick_v1(lanes)
        .map_err(lane_failure)?
        .ok_or_else(|| {
            failure(
                MarketClockErrorCodeV1::DayNotComplete,
                "market lanes cannot advance beyond the last executable tick",
            )
        })?;
    *lanes = next;
    Ok(())
}

fn close_lanes_for_clock(
    lanes: &mut BTreeMap<String, FillStagedCommitMarketStateV1>,
) -> Result<(), MarketClockErrorV1> {
    match close_all_snapshots_to_day_end_v1(lanes) {
        Ok(Some(closed)) => {
            *lanes = closed;
            Ok(())
        }
        Ok(None) => Ok(()),
        Err(error) if error.code() == MarketLaneErrorCodeV1::LaneClockDiverged => {
            let mut closed = BTreeMap::new();
            for (instrument_id, state) in lanes.iter() {
                let next = match close_day_v1(state).map_err(lane_failure)? {
                    Some(next) => next,
                    None => state.clone(),
                };
                closed.insert(instrument_id.clone(), next);
            }
            let _ = MarketLaneSetV1::new(closed.clone()).map_err(lane_failure)?;
            *lanes = closed;
            Ok(())
        }
        Err(error) => Err(lane_failure(error)),
    }
}

fn build_day_open_bundle(
    day_id: u64,
    previous_lanes: &BTreeMap<String, FillStagedCommitMarketStateV1>,
    facts: &MarketDayOpenFactsV1,
) -> Result<MarketDayOpenBundleV1, MarketClockErrorV1> {
    let mut opened = BTreeMap::new();
    for (instrument_id, before) in previous_lanes {
        let state = build_market_day_open_lane_v1(
            facts,
            instrument_id,
            MarketDayOpenLaneContextV1::PriorCommitted(before),
        )?;
        opened.insert(instrument_id.clone(), state);
    }
    // 新上市标的没有前日 lane，沿用同一市场已有 lane 的静态交易单位与冲击约束，
    // 但所有当日报价、流动性和参与者输入仍必须来自新的完整日开事实。
    let static_source = previous_lanes.values().next().ok_or_else(|| {
        failure(
            MarketClockErrorCodeV1::InvalidState,
            "market clock requires at least one committed lane before admitting a new instrument",
        )
    })?;
    let generation_id = facts.generation_id().to_string();
    for (instrument_id, _) in facts
        .lanes()
        .iter()
        .filter(|(instrument_id, _)| !previous_lanes.contains_key(*instrument_id))
    {
        let state = build_market_day_open_lane_v1(
            facts,
            instrument_id,
            MarketDayOpenLaneContextV1::NoPriorCommittedLane {
                generation_id: &generation_id,
                lot_size_units: static_source.snapshot().lot_size_units(),
                temporary_impact_cap_bps: static_source.snapshot().temporary_impact_cap_bps(),
                permanent_impact_cap_bps: static_source.impact_state().permanent_impact_cap_bps(),
                inventory_pressure_cap_bps: static_source
                    .impact_state()
                    .inventory_pressure_cap_bps(),
                math_algorithm_version: static_source.impact_state().math_algorithm_version(),
            },
        )?;
        opened.insert(instrument_id.clone(), state);
    }
    MarketDayOpenBundleV1::new(day_id, opened).map_err(lane_failure)
}

/// 从已校验的单 lane 日开事实构造完整市场状态。
///
/// 后续交易日通过 `PriorCommitted` 复用已提交 lane 的静态约束；首日无前日状态时通过
/// `NoPriorCommittedLane` 显式提供同一组静态约束。报价、预算、day state、impact state、
/// snapshot 和 lane 校验均在此处统一派生。
pub fn build_market_day_open_lane_v1(
    facts: &MarketDayOpenFactsV1,
    instrument_id: &str,
    context: MarketDayOpenLaneContextV1<'_>,
) -> Result<FillStagedCommitMarketStateV1, MarketClockErrorV1> {
    if facts.recompute_hash()? != facts.facts_hash() {
        return Err(failure(
            MarketClockErrorCodeV1::InvalidDayOpenFacts,
            "day-open facts hash does not re-derive",
        ));
    }
    let day_id = facts.day_id();
    let ticks_per_day = facts.ticks_per_day();
    let facts_generation = facts.generation_id().to_string();
    let facts = facts.lanes().get(instrument_id).ok_or_else(|| {
        failure(
            MarketClockErrorCodeV1::InvalidDayOpenFacts,
            format!("day-open facts are missing lane {instrument_id}"),
        )
    })?;
    if facts.instrument_id() != instrument_id {
        return Err(failure(
            MarketClockErrorCodeV1::InvalidDayOpenFacts,
            "day-open lane key differs from fact instrumentId",
        ));
    }
    if facts.recompute_hash()? != facts.fact_hash() {
        return Err(failure(
            MarketClockErrorCodeV1::InvalidDayOpenFacts,
            "day-open lane fact hash does not re-derive",
        ));
    }
    let expected_ticks = usize::try_from(ticks_per_day).map_err(|_| {
        failure(
            MarketClockErrorCodeV1::InvalidDayOpenFacts,
            "day-open ticksPerDay exceeds addressable range",
        )
    })?;
    if ticks_per_day == 0 || facts.tick_budgets.len() != expected_ticks {
        return Err(failure(
            MarketClockErrorCodeV1::InvalidDayOpenFacts,
            "day-open tickBudgets length differs from ticksPerDay",
        ));
    }
    let (
        generation_id,
        lot_size_units,
        temporary_impact_cap_bps,
        permanent_impact_cap_bps,
        inventory_pressure_cap_bps,
        math_algorithm_version,
    ) = match context {
        MarketDayOpenLaneContextV1::PriorCommitted(before) => {
            if before.snapshot().generation_id() != facts_generation
                || before.day_state().ticks_per_day() != ticks_per_day
            {
                return Err(failure(
                    MarketClockErrorCodeV1::InvalidDayOpenFacts,
                    "prior committed lane does not match day-open generation or ticksPerDay",
                ));
            }
            (
                facts_generation.as_str(),
                before.snapshot().lot_size_units(),
                before.snapshot().temporary_impact_cap_bps(),
                before.impact_state().permanent_impact_cap_bps(),
                before.impact_state().inventory_pressure_cap_bps(),
                before.impact_state().math_algorithm_version(),
            )
        }
        MarketDayOpenLaneContextV1::NoPriorCommittedLane {
            generation_id,
            lot_size_units,
            temporary_impact_cap_bps,
            permanent_impact_cap_bps,
            inventory_pressure_cap_bps,
            math_algorithm_version,
        } => {
            if generation_id != facts_generation {
                return Err(failure(
                    MarketClockErrorCodeV1::InvalidDayOpenFacts,
                    "no-prior lane generation differs from day-open facts",
                ));
            }
            (
                facts_generation.as_str(),
                lot_size_units,
                temporary_impact_cap_bps,
                permanent_impact_cap_bps,
                inventory_pressure_cap_bps,
                math_algorithm_version,
            )
        }
    };
    let quote = calculate_market_day_open_quote_v1(
        facts.reference_price.raw(),
        facts
            .effective_spread_bps
            .minor_units()
            .max(facts.spread_bps.minor_units()),
    )
    .map_err(|error| {
        failure(
            MarketClockErrorCodeV1::InvalidDayOpenFacts,
            format!("day-open quote failed: {}", error.diagnostic_code()),
        )
    })?;
    let mut cumulative = Vec::with_capacity(facts.tick_budgets.len());
    let mut running = 0_i64;
    for budget in &facts.tick_budgets {
        running = running
            .checked_add(budget.units())
            .ok_or_else(|| overflow("day-open cumulative tick budget"))?;
        cumulative.push(Quantity::from_units(running).map_err(|error| {
            domain_day_open_failure(error, "day-open cumulative tick budget is invalid")
        })?);
    }
    let daily_budget = *cumulative.last().ok_or_else(|| {
        failure(
            MarketClockErrorCodeV1::InvalidDayOpenFacts,
            "day-open tick budgets are empty",
        )
    })?;
    let base_volume = facts.base_volume_at_open.units();
    if daily_budget.units() > base_volume {
        return Err(failure(
            MarketClockErrorCodeV1::InvalidDayOpenFacts,
            "day-open daily budget exceeds baseVolumeAtOpen",
        ));
    }
    let participation_ppm = if base_volume == 0 {
        0
    } else {
        i64::try_from(
            i128::from(daily_budget.units())
                .checked_mul(PPM_DENOMINATOR)
                .ok_or_else(|| overflow("day-open participation ratio"))?
                .checked_div(i128::from(base_volume))
                .ok_or_else(|| {
                    failure(
                        MarketClockErrorCodeV1::InvalidDayOpenFacts,
                        "day-open participation ratio division failed",
                    )
                })?,
        )
        .map_err(|_| overflow("day-open participation ratio"))?
    };
    let participation = RatePpm::from_unit_interval(participation_ppm).map_err(|error| {
        domain_day_open_failure(error, "day-open participation ratio is invalid")
    })?;
    let tick_consumed = vec![Quantity::default(); facts.tick_budgets.len()];
    let day_state = LiquidityDayState::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        facts.instrument_id.clone(),
        day_id,
        generation_id.to_owned(),
        facts.liquidity_policy_version,
        facts.liquidity_policy_hash.clone(),
        facts.participant_open_input_id.clone(),
        facts.participant_open_input_hash.clone(),
        facts.base_volume_at_open,
        ticks_per_day,
        facts.tick_allocation_policy_version,
        facts.tick_allocation_policy_hash.clone(),
        cumulative,
        facts.tick_budgets.clone(),
        facts.tick_allocation_curve_hash.clone(),
        participation,
        daily_budget,
        Quantity::default(),
        tick_consumed,
        0,
        0,
        1,
    )
    .map_err(domain_fact)?;
    let impact_state = ImpactState::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        facts.instrument_id.clone(),
        RateBps::default(),
        permanent_impact_cap_bps,
        RateBps::default(),
        inventory_pressure_cap_bps,
        None,
        None,
        0,
        0,
        math_algorithm_version.to_owned(),
        1,
    )
    .map_err(domain_fact)?;
    let snapshot = LiquiditySnapshot::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        facts.instrument_id.clone(),
        0,
        day_id,
        generation_id.to_owned(),
        facts.reference_price,
        quote.bid(),
        quote.ask(),
        facts.spread_bps,
        facts.effective_spread_bps,
        lot_size_units,
        facts.base_volume_at_open,
        facts.tick_budgets[0],
        daily_budget,
        Quantity::default(),
        impact_state.permanent_impact(),
        temporary_impact_cap_bps,
        impact_state.permanent_impact_cap_bps(),
        impact_state.inventory_pressure_bps(),
        impact_state.inventory_pressure_cap_bps(),
        impact_state.state_version(),
        impact_state.impact_state_hash().to_owned(),
        facts.liquidity_policy_version,
        facts.liquidity_policy_hash.clone(),
        facts.market_base_snapshot_hash.clone(),
        facts.participant_open_input_id.clone(),
        facts.participant_open_input_hash.clone(),
        facts.participant_liquidity_input_id.clone(),
        facts.participant_liquidity_input_hash.clone(),
        1,
    )
    .map_err(domain_fact)?;
    let state = FillStagedCommitMarketStateV1::with_execution(
        snapshot,
        day_state,
        impact_state,
        facts.instrument_status,
        facts.instrument_availability,
        quote.ask(),
    )
    .map_err(domain_fact)?;
    let state = state
        .with_participant_context(facts.participant_context().cloned())
        .map_err(domain_fact)?;
    validate_market_lane_state_v1(&state).map_err(lane_failure)?;
    Ok(state)
}

fn record_closed_day(closed_days: &mut Vec<u64>, day_id: u64) {
    if closed_days.last().copied() != Some(day_id) {
        closed_days.push(day_id);
    }
}

fn tagged_text(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: &str,
) -> Result<(), MarketClockErrorV1> {
    writer.text(tag).map_err(clock_canonical)?;
    writer.text(value).map_err(clock_canonical)
}

fn i64_from_u64(value: u64) -> Result<i64, MarketClockErrorV1> {
    i64::try_from(value).map_err(|_| overflow("market clock signed long"))
}

fn domain_fact(error: MarketError) -> MarketClockErrorV1 {
    failure(
        MarketClockErrorCodeV1::InvalidDayOpenFacts,
        format!("{error}"),
    )
}

fn domain_impact(error: MarketError) -> MarketClockErrorV1 {
    failure(MarketClockErrorCodeV1::InvalidImpact, format!("{error}"))
}

fn domain_impact_failure(error: sxb_types::DomainError, label: &str) -> MarketClockErrorV1 {
    failure(
        MarketClockErrorCodeV1::InvalidImpact,
        format!("{label}: {error}"),
    )
}

fn domain_day_open_failure(error: sxb_types::DomainError, label: &str) -> MarketClockErrorV1 {
    failure(
        MarketClockErrorCodeV1::InvalidDayOpenFacts,
        format!("{label}: {error}"),
    )
}

fn map_impact_error(error: MarketError, label: &str) -> MarketClockErrorV1 {
    failure(
        MarketClockErrorCodeV1::InvalidImpact,
        format!("{label}: {error}"),
    )
}

fn lane_failure(error: MarketLaneErrorV1) -> MarketClockErrorV1 {
    let code = match error.code() {
        MarketLaneErrorCodeV1::ArithmeticOverflow => MarketClockErrorCodeV1::ArithmeticOverflow,
        MarketLaneErrorCodeV1::DayNotComplete => MarketClockErrorCodeV1::DayNotComplete,
        MarketLaneErrorCodeV1::InvalidDayOpenBundle => MarketClockErrorCodeV1::InvalidDayOpenFacts,
        _ => MarketClockErrorCodeV1::LaneTransition,
    };
    failure(code, format!("{error}"))
}

fn clock_canonical(error: sxb_canonical::CanonicalError) -> MarketClockErrorV1 {
    failure(
        MarketClockErrorCodeV1::HashEncoding,
        format!("market clock canonical encoding failed: {error}"),
    )
}

fn overflow(label: &str) -> MarketClockErrorV1 {
    failure(
        MarketClockErrorCodeV1::ArithmeticOverflow,
        format!("{label} overflow"),
    )
}

fn require_signed_version(value: u64, label: &str) -> Result<(), MarketClockErrorV1> {
    if i64::try_from(value).is_err() {
        return Err(overflow(label));
    }
    Ok(())
}

pub(crate) fn failure(
    code: MarketClockErrorCodeV1,
    diagnostic: impl Into<String>,
) -> MarketClockErrorV1 {
    MarketClockErrorV1::new(code, diagnostic)
}
