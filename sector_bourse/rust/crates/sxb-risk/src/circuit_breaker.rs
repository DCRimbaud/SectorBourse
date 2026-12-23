//! 单标的异常报价、日累计和三日累计熔断状态机。
//!
//! 该组件只消费已提交价格、tick、游戏日和近 20 tick 正常波动估计，返回风险价是否可用、暂停
//! 结束 tick、交易权限以及三个尺度的变动证据。异常 tick 只用于图表和诊断，不更新权威风险价；
//! 单日 12% 保留风险价但关闭市价新开仓，三日 25% 进入三日限价/减仓冷却。每个状态只属于一个
//! 标的，因此一个标的熔断不会阻塞其他标的。
//!
//! 本模块不生成订单、不撤单、不修改账户、不执行持久化 I/O，也不访问游戏 API。状态和最近
//! 波动样本由严格 canonical codec 交给外层保存；读档 I/O 和 UI 展示不在本组件范围内。
//!
//! 最近修改：2026-12-08 07:12:39 +08:00

use std::collections::BTreeMap;
use std::error::Error;
use std::fmt::{Display, Formatter};

use serde::{Deserialize, Serialize};
use sxb_canonical::{decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind};

use sxb_types::{Price, RateBps, RATE_BPS_RATIO_DENOMINATOR};

/// 当前熔断状态机的 schema 版本。
pub const CIRCUIT_BREAKER_SCHEMA_VERSION: u32 = 1;
const MAX_VOLATILITY_SAMPLES: usize = 20;

/// 熔断输入或状态转换的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CircuitBreakerErrorCode {
    /// 标的身份为空、过长或包含不可见 ASCII。
    InvalidIdentifier,
    /// 阈值、倍数或持续时间无效。
    InvalidPolicy,
    /// tick、游戏日或价格证据倒退。
    InvalidObservation,
    /// 内部受检算术溢出。
    Overflow,
}

/// 熔断状态机的稳定错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CircuitBreakerError {
    code: CircuitBreakerErrorCode,
    field: &'static str,
}

impl CircuitBreakerError {
    const fn new(code: CircuitBreakerErrorCode, field: &'static str) -> Self {
        Self { code, field }
    }

    const fn overflow(field: &'static str) -> Self {
        Self::new(CircuitBreakerErrorCode::Overflow, field)
    }

    /// 返回失败类别。
    #[must_use]
    pub const fn code(self) -> CircuitBreakerErrorCode {
        self.code
    }

    /// 返回失败字段。
    #[must_use]
    pub const fn field(self) -> &'static str {
        self.field
    }
}

impl Display for CircuitBreakerError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:?} failure at {}", self.code, self.field)
    }
}

impl Error for CircuitBreakerError {}

/// 单标的熔断策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CircuitBreakerPolicyV1 {
    schema_version: u32,
    abnormal_tick_move_bps: RateBps,
    volatility_multiple: u32,
    volatility_lookback_ticks: u16,
    pause_ticks: i64,
    daily_limit_move_bps: RateBps,
    multi_day_limit_move_bps: RateBps,
    cooldown_days: i64,
}

impl CircuitBreakerPolicyV1 {
    /// 创建已校验的单标的熔断策略。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        abnormal_tick_move_bps: RateBps,
        volatility_multiple: u32,
        volatility_lookback_ticks: u16,
        pause_ticks: i64,
        daily_limit_move_bps: RateBps,
        multi_day_limit_move_bps: RateBps,
        cooldown_days: i64,
    ) -> Result<Self, CircuitBreakerError> {
        if abnormal_tick_move_bps.minor_units() <= 0
            || volatility_multiple == 0
            || volatility_lookback_ticks == 0
            || pause_ticks <= 0
            || daily_limit_move_bps.minor_units() <= 0
            || multi_day_limit_move_bps.minor_units() <= 0
            || cooldown_days <= 0
            || abnormal_tick_move_bps >= daily_limit_move_bps
            || daily_limit_move_bps >= multi_day_limit_move_bps
        {
            return Err(CircuitBreakerError::new(
                CircuitBreakerErrorCode::InvalidPolicy,
                "circuitBreakerPolicy",
            ));
        }
        Ok(Self {
            schema_version: CIRCUIT_BREAKER_SCHEMA_VERSION,
            abnormal_tick_move_bps,
            volatility_multiple,
            volatility_lookback_ticks,
            pause_ticks,
            daily_limit_move_bps,
            multi_day_limit_move_bps,
            cooldown_days,
        })
    }

    /// 返回当前产品默认的 6%/12%/25% 策略。
    pub fn current_default() -> Result<Self, CircuitBreakerError> {
        Self::new(
            RateBps::from_minor_units(6_000_000).map_err(|_| {
                CircuitBreakerError::new(
                    CircuitBreakerErrorCode::InvalidPolicy,
                    "abnormalTickMoveBps",
                )
            })?,
            3,
            20,
            3,
            RateBps::from_minor_units(12_000_000).map_err(|_| {
                CircuitBreakerError::new(
                    CircuitBreakerErrorCode::InvalidPolicy,
                    "dailyLimitMoveBps",
                )
            })?,
            RateBps::from_minor_units(25_000_000).map_err(|_| {
                CircuitBreakerError::new(
                    CircuitBreakerErrorCode::InvalidPolicy,
                    "multiDayLimitMoveBps",
                )
            })?,
            3,
        )
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(self) -> u32 {
        self.schema_version
    }

    /// 返回单 tick 异常门槛。
    #[must_use]
    pub const fn abnormal_tick_move_bps(self) -> RateBps {
        self.abnormal_tick_move_bps
    }

    /// 返回正常波动倍数。
    #[must_use]
    pub const fn volatility_multiple(self) -> u32 {
        self.volatility_multiple
    }

    /// 返回正常波动估计窗口。
    #[must_use]
    pub const fn volatility_lookback_ticks(self) -> u16 {
        self.volatility_lookback_ticks
    }

    /// 返回异常报价暂停 tick 数。
    #[must_use]
    pub const fn pause_ticks(self) -> i64 {
        self.pause_ticks
    }

    /// 返回单日累计门槛。
    #[must_use]
    pub const fn daily_limit_move_bps(self) -> RateBps {
        self.daily_limit_move_bps
    }

    /// 返回三日累计门槛。
    #[must_use]
    pub const fn multi_day_limit_move_bps(self) -> RateBps {
        self.multi_day_limit_move_bps
    }

    /// 返回冷却天数。
    #[must_use]
    pub const fn cooldown_days(self) -> i64 {
        self.cooldown_days
    }
}

/// 一个已提交市场观察。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CircuitBreakerInputV1 {
    tick: i64,
    game_day: u64,
    price: Price,
    recent_normal_volatility_bps: RateBps,
}

impl CircuitBreakerInputV1 {
    /// 创建一个已校验的市场观察。
    pub fn new(
        tick: i64,
        game_day: u64,
        price: Price,
        recent_normal_volatility_bps: RateBps,
    ) -> Result<Self, CircuitBreakerError> {
        if tick < 0 || recent_normal_volatility_bps.minor_units() < 0 {
            return Err(CircuitBreakerError::new(
                CircuitBreakerErrorCode::InvalidObservation,
                "observation",
            ));
        }
        Ok(Self {
            tick,
            game_day,
            price,
            recent_normal_volatility_bps,
        })
    }

    /// 返回市场 tick。
    #[must_use]
    pub const fn tick(self) -> i64 {
        self.tick
    }

    /// 返回游戏日。
    #[must_use]
    pub const fn game_day(self) -> u64 {
        self.game_day
    }

    /// 返回观察价格。
    #[must_use]
    pub const fn price(self) -> Price {
        self.price
    }

    /// 返回近 20 tick 正常波动估计。
    #[must_use]
    pub const fn recent_normal_volatility_bps(self) -> RateBps {
        self.recent_normal_volatility_bps
    }
}

/// 熔断后的稳定动作。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CircuitBreakerActionV1 {
    /// 价格通过风险门。
    Accepted,
    /// 异常 tick 仅用于展示，并启动短时暂停。
    DisplayOnlyPause,
    /// 标的仍在异常 tick 暂停窗口内。
    Paused,
    /// 当前游戏日已触发 12% 限制。
    DailyLimitOnly,
    /// 三日累计触发冷却。
    MultiDayCooldown,
}

/// 以规范 bps 原始单位表示的绝对价格变动证据。
///
/// 该值允许超过 `RateBps` 的 100% 上限，用于极端错误报价；超过 `i64` 的比值会饱和，仍足以触发
/// 当前所有远低于饱和值的熔断门槛。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub struct MoveBpsEvidenceV1 {
    raw: i64,
}

impl MoveBpsEvidenceV1 {
    /// 从非负原始 bps 单位构造证据。
    pub fn from_raw(raw: i64) -> Result<Self, CircuitBreakerError> {
        if raw < 0 {
            return Err(CircuitBreakerError::new(
                CircuitBreakerErrorCode::InvalidObservation,
                "moveBpsEvidence",
            ));
        }
        Ok(Self { raw })
    }

    /// 返回规范原始 bps 单位。
    #[must_use]
    pub const fn raw(self) -> i64 {
        self.raw
    }
}

impl CircuitBreakerActionV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Accepted => "ACCEPTED",
            Self::DisplayOnlyPause => "DISPLAY_ONLY_PAUSE",
            Self::Paused => "PAUSED",
            Self::DailyLimitOnly => "DAILY_LIMIT_ONLY",
            Self::MultiDayCooldown => "MULTI_DAY_COOLDOWN",
        }
    }
}

/// 一次熔断判断的完整结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CircuitBreakerDecisionV1 {
    action: CircuitBreakerActionV1,
    instrument_id: String,
    tick: i64,
    game_day: u64,
    risk_price_valid: bool,
    accepted_risk_price: Option<Price>,
    allow_market_open: bool,
    allow_limit_open: bool,
    allow_risk_reduction: bool,
    tick_move_bps: Option<MoveBpsEvidenceV1>,
    day_move_bps: Option<MoveBpsEvidenceV1>,
    multi_day_move_bps: Option<MoveBpsEvidenceV1>,
    paused_until_tick: Option<i64>,
    cooldown_until_day: Option<u64>,
}

impl CircuitBreakerDecisionV1 {
    /// 返回动作。
    #[must_use]
    pub const fn action(&self) -> CircuitBreakerActionV1 {
        self.action
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回观察 tick。
    #[must_use]
    pub const fn tick(&self) -> i64 {
        self.tick
    }

    /// 返回游戏日。
    #[must_use]
    pub const fn game_day(&self) -> u64 {
        self.game_day
    }

    /// 判断该观察价格能否进入风险快照。
    #[must_use]
    pub const fn risk_price_valid(&self) -> bool {
        self.risk_price_valid
    }

    /// 返回本次接受的风险价。
    #[must_use]
    pub const fn accepted_risk_price(&self) -> Option<Price> {
        self.accepted_risk_price
    }

    /// 判断是否允许市价新开风险。
    #[must_use]
    pub const fn allow_market_open(&self) -> bool {
        self.allow_market_open
    }

    /// 判断是否允许限价新开风险。
    #[must_use]
    pub const fn allow_limit_open(&self) -> bool {
        self.allow_limit_open
    }

    /// 判断是否允许风险降低操作。
    #[must_use]
    pub const fn allow_risk_reduction(&self) -> bool {
        self.allow_risk_reduction
    }

    /// 返回单 tick 变动证据。
    #[must_use]
    pub const fn tick_move_bps(&self) -> Option<MoveBpsEvidenceV1> {
        self.tick_move_bps
    }

    /// 返回单日累计变动证据。
    #[must_use]
    pub const fn day_move_bps(&self) -> Option<MoveBpsEvidenceV1> {
        self.day_move_bps
    }

    /// 返回三日累计变动证据。
    #[must_use]
    pub const fn multi_day_move_bps(&self) -> Option<MoveBpsEvidenceV1> {
        self.multi_day_move_bps
    }

    /// 返回暂停结束 tick，恢复从该 tick 开始。
    #[must_use]
    pub const fn paused_until_tick(&self) -> Option<i64> {
        self.paused_until_tick
    }

    /// 返回冷却结束游戏日，恢复从该日零点开始。
    #[must_use]
    pub const fn cooldown_until_day(&self) -> Option<u64> {
        self.cooldown_until_day
    }
}

/// 单标的可持久化熔断状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CircuitBreakerStateV1 {
    schema_version: u32,
    instrument_id: String,
    policy: CircuitBreakerPolicyV1,
    last_tick: Option<i64>,
    last_day: Option<u64>,
    last_accepted_tick: Option<i64>,
    last_accepted_risk_price: Option<Price>,
    last_accepted_bid: Option<Price>,
    last_accepted_ask: Option<Price>,
    last_observed_price: Option<Price>,
    current_day_reference_price: Option<Price>,
    day_reference_prices: BTreeMap<u64, Price>,
    recent_absolute_moves_bps: Vec<i64>,
    paused_until_tick: Option<i64>,
    daily_limit_day: Option<u64>,
    cooldown_until_day: Option<u64>,
}

impl CircuitBreakerStateV1 {
    /// 为单个标的创建空状态。
    pub fn new(
        instrument_id: String,
        policy: CircuitBreakerPolicyV1,
    ) -> Result<Self, CircuitBreakerError> {
        Ok(Self {
            schema_version: CIRCUIT_BREAKER_SCHEMA_VERSION,
            instrument_id: require_identifier(instrument_id, "instrumentId", 128)?,
            policy,
            last_tick: None,
            last_day: None,
            last_accepted_tick: None,
            last_accepted_risk_price: None,
            last_accepted_bid: None,
            last_accepted_ask: None,
            last_observed_price: None,
            current_day_reference_price: None,
            day_reference_prices: BTreeMap::new(),
            recent_absolute_moves_bps: Vec::new(),
            paused_until_tick: None,
            daily_limit_day: None,
            cooldown_until_day: None,
        })
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回策略。
    #[must_use]
    pub const fn policy(&self) -> CircuitBreakerPolicyV1 {
        self.policy
    }

    /// 返回最后接受的 tick。
    #[must_use]
    pub const fn last_tick(&self) -> Option<i64> {
        self.last_tick
    }

    /// 返回最后接受为权威风险价的 tick。
    #[must_use]
    pub const fn last_accepted_tick(&self) -> Option<i64> {
        self.last_accepted_tick
    }

    /// 返回最后接受的游戏日。
    #[must_use]
    pub const fn last_day(&self) -> Option<u64> {
        self.last_day
    }

    /// 返回最后接受的权威风险价。
    #[must_use]
    pub const fn last_accepted_risk_price(&self) -> Option<Price> {
        self.last_accepted_risk_price
    }

    /// 返回最后接受的风险退出买价。
    #[must_use]
    pub const fn last_accepted_bid(&self) -> Option<Price> {
        self.last_accepted_bid
    }

    /// 返回最后接受的风险退出卖价。
    #[must_use]
    pub const fn last_accepted_ask(&self) -> Option<Price> {
        self.last_accepted_ask
    }

    /// 返回最后观察到的展示价格。
    #[must_use]
    pub const fn last_observed_price(&self) -> Option<Price> {
        self.last_observed_price
    }

    /// 返回当前游戏日的风险参考价。
    #[must_use]
    pub const fn current_day_reference_price(&self) -> Option<Price> {
        self.current_day_reference_price
    }

    /// 返回近三日风险参考价历史。
    #[must_use]
    pub const fn day_reference_prices(&self) -> &BTreeMap<u64, Price> {
        &self.day_reference_prices
    }

    /// 返回已保留的正常波动样本，单位为规范 bps 原始值。
    #[must_use]
    pub fn recent_absolute_moves_bps(&self) -> &[i64] {
        &self.recent_absolute_moves_bps
    }

    /// 返回暂停结束 tick。
    #[must_use]
    pub const fn paused_until_tick(&self) -> Option<i64> {
        self.paused_until_tick
    }

    /// 返回当前日累计限制所属日。
    #[must_use]
    pub const fn daily_limit_day(&self) -> Option<u64> {
        self.daily_limit_day
    }

    /// 返回三日冷却结束日。
    #[must_use]
    pub const fn cooldown_until_day(&self) -> Option<u64> {
        self.cooldown_until_day
    }

    /// 按公司目录股票主键映射重建熔断状态，并保持价格、日历史和暂停窗口不变。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, CircuitBreakerError> {
        Ok(Self {
            schema_version: self.schema_version,
            instrument_id: map_stock_instrument_id(&self.instrument_id, instrument_ids)?,
            policy: self.policy,
            last_tick: self.last_tick,
            last_day: self.last_day,
            last_accepted_tick: self.last_accepted_tick,
            last_accepted_risk_price: self.last_accepted_risk_price,
            last_accepted_bid: self.last_accepted_bid,
            last_accepted_ask: self.last_accepted_ask,
            last_observed_price: self.last_observed_price,
            current_day_reference_price: self.current_day_reference_price,
            day_reference_prices: self.day_reference_prices.clone(),
            recent_absolute_moves_bps: self.recent_absolute_moves_bps.clone(),
            paused_until_tick: self.paused_until_tick,
            daily_limit_day: self.daily_limit_day,
            cooldown_until_day: self.cooldown_until_day,
        })
    }

    /// 使用状态自身最近 20 个已接受价格估计正常波动，并消费一个已提交报价。
    ///
    /// 该方法面向生产运行时；调用方只需提供严格前进的 tick、游戏日和展示价格。异常 tick 不会
    /// 进入波动样本，因此一次插针不会提高后续熔断门槛。输入时间倒退或算术溢出时状态保持不变。
    pub fn observe_market_price(
        &mut self,
        tick: i64,
        game_day: u64,
        price: Price,
    ) -> Result<CircuitBreakerDecisionV1, CircuitBreakerError> {
        let volatility = self.current_normal_volatility_bps()?;
        let decision = self.observe(CircuitBreakerInputV1::new(
            tick, game_day, price, volatility,
        )?)?;
        if decision.risk_price_valid() {
            if let Some(accepted) = decision.accepted_risk_price() {
                self.last_accepted_bid = Some(accepted);
                self.last_accepted_ask = Some(accepted);
            }
        }
        Ok(decision)
    }

    /// 使用已提交报价的 clean mark、bid 和 ask 推进状态，并保存可恢复的保守退出价。
    ///
    /// 异常报价不会覆盖上一组已接受报价；暂停期间多头应读取 lastAcceptedBid，空头应读取
    /// lastAcceptedAsk。只有风险价有效的观测才更新这三个值。
    pub fn observe_market_quote(
        &mut self,
        tick: i64,
        game_day: u64,
        clean_mark: Price,
        bid: Price,
        ask: Price,
    ) -> Result<CircuitBreakerDecisionV1, CircuitBreakerError> {
        if ask < bid {
            return Err(CircuitBreakerError::new(
                CircuitBreakerErrorCode::InvalidObservation,
                "marketQuote.ask",
            ));
        }
        let decision = self.observe_market_price(tick, game_day, clean_mark)?;
        if decision.risk_price_valid() {
            self.last_accepted_bid = Some(bid);
            self.last_accepted_ask = Some(ask);
        }
        Ok(decision)
    }

    /// 返回当前正常波动估计；样本为空时为 0。
    pub fn current_normal_volatility_bps(&self) -> Result<RateBps, CircuitBreakerError> {
        if self.recent_absolute_moves_bps.is_empty() {
            return RateBps::from_minor_units(0).map_err(|_| {
                CircuitBreakerError::new(
                    CircuitBreakerErrorCode::InvalidPolicy,
                    "recentNormalVolatilityBps",
                )
            });
        }
        let total = self
            .recent_absolute_moves_bps
            .iter()
            .try_fold(0_i128, |sum, value| sum.checked_add(i128::from(*value)))
            .ok_or_else(|| CircuitBreakerError::overflow("recentNormalVolatilityBps"))?;
        let count = i128::try_from(self.recent_absolute_moves_bps.len())
            .map_err(|_| CircuitBreakerError::overflow("recentNormalVolatilityBps"))?;
        let rounded_up = total
            .checked_add(
                count
                    .checked_sub(1)
                    .ok_or_else(|| CircuitBreakerError::overflow("recentNormalVolatilityBps"))?,
            )
            .ok_or_else(|| CircuitBreakerError::overflow("recentNormalVolatilityBps"))?
            .div_euclid(count);
        let raw = i64::try_from(rounded_up)
            .map_err(|_| CircuitBreakerError::overflow("recentNormalVolatilityBps"))?;
        RateBps::from_minor_units(raw).map_err(|_| {
            CircuitBreakerError::new(
                CircuitBreakerErrorCode::InvalidPolicy,
                "recentNormalVolatilityBps",
            )
        })
    }

    /// 消费一个已提交市场观察并更新熔断状态。
    pub fn observe(
        &mut self,
        input: CircuitBreakerInputV1,
    ) -> Result<CircuitBreakerDecisionV1, CircuitBreakerError> {
        let mut next = self.clone();
        let decision = next.observe_validated(input)?;
        *self = next;
        Ok(decision)
    }

    fn observe_validated(
        &mut self,
        input: CircuitBreakerInputV1,
    ) -> Result<CircuitBreakerDecisionV1, CircuitBreakerError> {
        self.validate_order(input)?;
        if self.last_day.is_none() {
            self.last_day = Some(input.game_day);
        } else if self.last_day != Some(input.game_day) {
            self.start_day(input.game_day)?;
        }

        if self
            .paused_until_tick
            .is_some_and(|until| input.tick < until)
        {
            self.last_observed_price = Some(input.price);
            self.record_tick(input.tick);
            return Ok(self.paused_decision(input));
        }
        self.paused_until_tick = None;

        let Some(previous_risk_price) = self.last_accepted_risk_price else {
            self.accept_price(input)?;
            return Ok(self.accepted_decision(input, None, None, None));
        };
        let previous_observed_price = self.last_observed_price.unwrap_or(previous_risk_price);
        let tick_move = move_bps(previous_observed_price, input.price)?;
        let volatility_threshold = volatility_threshold(
            input.recent_normal_volatility_bps,
            self.policy.volatility_multiple,
        )?;
        if tick_move.raw() >= self.policy.abnormal_tick_move_bps.minor_units()
            && tick_move.raw() >= volatility_threshold
        {
            let paused_until_tick = input
                .tick
                .checked_add(self.policy.pause_ticks)
                .ok_or_else(|| CircuitBreakerError::overflow("pausedUntilTick"))?;
            self.paused_until_tick = Some(paused_until_tick);
            self.last_observed_price = Some(input.price);
            self.record_tick(input.tick);
            return Ok(self.display_only_decision(input, tick_move, paused_until_tick));
        }

        let day_reference = self
            .current_day_reference_price
            .unwrap_or(previous_risk_price);
        let day_move = move_bps(day_reference, input.price)?;
        let multi_day_reference = self.multi_day_reference(input.game_day, previous_risk_price);
        let multi_day_move = move_bps(multi_day_reference, input.price)?;
        self.accept_price(input)?;

        if self
            .cooldown_until_day
            .is_some_and(|until| input.game_day < until)
        {
            return Ok(self.cooldown_decision(
                input,
                Some(tick_move),
                Some(day_move),
                Some(multi_day_move),
            ));
        }
        self.cooldown_until_day = None;
        if multi_day_move.raw() >= self.policy.multi_day_limit_move_bps.minor_units() {
            let until = input
                .game_day
                .checked_add(
                    u64::try_from(self.policy.cooldown_days)
                        .map_err(|_| CircuitBreakerError::overflow("cooldownUntilDay"))?,
                )
                .ok_or_else(|| CircuitBreakerError::overflow("cooldownUntilDay"))?;
            self.cooldown_until_day = Some(until);
            return Ok(self.cooldown_decision(
                input,
                Some(tick_move),
                Some(day_move),
                Some(multi_day_move),
            ));
        }
        if day_move.raw() >= self.policy.daily_limit_move_bps.minor_units() {
            self.daily_limit_day = Some(input.game_day);
            return Ok(self.daily_limit_decision(
                input,
                Some(tick_move),
                Some(day_move),
                Some(multi_day_move),
            ));
        }
        if self.daily_limit_day == Some(input.game_day) {
            return Ok(self.daily_limit_decision(
                input,
                Some(tick_move),
                Some(day_move),
                Some(multi_day_move),
            ));
        }
        self.daily_limit_day = None;
        Ok(self.accepted_decision(input, Some(tick_move), Some(day_move), Some(multi_day_move)))
    }

    fn validate_order(&self, input: CircuitBreakerInputV1) -> Result<(), CircuitBreakerError> {
        if self.last_tick.is_some_and(|tick| input.tick <= tick)
            || self.last_day.is_some_and(|day| input.game_day < day)
        {
            return Err(CircuitBreakerError::new(
                CircuitBreakerErrorCode::InvalidObservation,
                "observation.order",
            ));
        }
        Ok(())
    }

    fn start_day(&mut self, game_day: u64) -> Result<(), CircuitBreakerError> {
        let reference = self.last_accepted_risk_price.ok_or_else(|| {
            CircuitBreakerError::new(
                CircuitBreakerErrorCode::InvalidObservation,
                "dayReferencePrice",
            )
        })?;
        self.current_day_reference_price = Some(reference);
        self.day_reference_prices.insert(game_day, reference);
        self.last_day = Some(game_day);
        self.daily_limit_day = self.daily_limit_day.filter(|day| *day == game_day);
        self.cooldown_until_day = self.cooldown_until_day.filter(|day| *day > game_day);
        let keep_from = game_day.saturating_sub(3);
        self.day_reference_prices.retain(|day, _| *day >= keep_from);
        Ok(())
    }

    fn multi_day_reference(&self, game_day: u64, fallback: Price) -> Price {
        let anchor_day = game_day.saturating_sub(3);
        self.day_reference_prices
            .range(..=anchor_day)
            .next_back()
            .map(|(_, price)| *price)
            .unwrap_or(fallback)
    }

    fn accept_price(&mut self, input: CircuitBreakerInputV1) -> Result<(), CircuitBreakerError> {
        if let Some(previous) = self.last_accepted_risk_price {
            let movement = move_bps(previous, input.price)?;
            self.recent_absolute_moves_bps.push(movement.raw());
            if self.recent_absolute_moves_bps.len() > MAX_VOLATILITY_SAMPLES {
                let excess = self
                    .recent_absolute_moves_bps
                    .len()
                    .saturating_sub(MAX_VOLATILITY_SAMPLES);
                self.recent_absolute_moves_bps.drain(..excess);
            }
        }
        self.last_accepted_risk_price = Some(input.price);
        self.last_accepted_bid = Some(input.price);
        self.last_accepted_ask = Some(input.price);
        self.last_accepted_tick = Some(input.tick);
        self.last_observed_price = Some(input.price);
        if self.current_day_reference_price.is_none() {
            self.current_day_reference_price = Some(input.price);
            self.day_reference_prices
                .insert(input.game_day, input.price);
        }
        self.last_day = Some(input.game_day);
        self.record_tick(input.tick);
        Ok(())
    }

    fn record_tick(&mut self, tick: i64) {
        self.last_tick = Some(tick);
    }

    fn accepted_decision(
        &self,
        input: CircuitBreakerInputV1,
        tick_move: Option<MoveBpsEvidenceV1>,
        day_move: Option<MoveBpsEvidenceV1>,
        multi_day_move: Option<MoveBpsEvidenceV1>,
    ) -> CircuitBreakerDecisionV1 {
        self.decision(
            input,
            CircuitBreakerActionV1::Accepted,
            true,
            Some(input.price),
            true,
            true,
            true,
            tick_move,
            day_move,
            multi_day_move,
        )
    }

    fn display_only_decision(
        &self,
        input: CircuitBreakerInputV1,
        tick_move: MoveBpsEvidenceV1,
        paused_until_tick: i64,
    ) -> CircuitBreakerDecisionV1 {
        self.decision(
            input,
            CircuitBreakerActionV1::DisplayOnlyPause,
            false,
            None,
            false,
            false,
            true,
            Some(tick_move),
            None,
            None,
        )
        .with_pause(paused_until_tick)
    }

    fn paused_decision(&self, input: CircuitBreakerInputV1) -> CircuitBreakerDecisionV1 {
        self.decision(
            input,
            CircuitBreakerActionV1::Paused,
            false,
            None,
            false,
            false,
            true,
            None,
            None,
            None,
        )
        .with_pause(self.paused_until_tick.unwrap_or(input.tick))
    }

    fn daily_limit_decision(
        &self,
        input: CircuitBreakerInputV1,
        tick_move: Option<MoveBpsEvidenceV1>,
        day_move: Option<MoveBpsEvidenceV1>,
        multi_day_move: Option<MoveBpsEvidenceV1>,
    ) -> CircuitBreakerDecisionV1 {
        self.decision(
            input,
            CircuitBreakerActionV1::DailyLimitOnly,
            true,
            Some(input.price),
            false,
            true,
            true,
            tick_move,
            day_move,
            multi_day_move,
        )
    }

    fn cooldown_decision(
        &self,
        input: CircuitBreakerInputV1,
        tick_move: Option<MoveBpsEvidenceV1>,
        day_move: Option<MoveBpsEvidenceV1>,
        multi_day_move: Option<MoveBpsEvidenceV1>,
    ) -> CircuitBreakerDecisionV1 {
        self.decision(
            input,
            CircuitBreakerActionV1::MultiDayCooldown,
            true,
            Some(input.price),
            false,
            true,
            true,
            tick_move,
            day_move,
            multi_day_move,
        )
        .with_cooldown(self.cooldown_until_day.unwrap_or(input.game_day))
    }

    #[allow(clippy::too_many_arguments)]
    fn decision(
        &self,
        input: CircuitBreakerInputV1,
        action: CircuitBreakerActionV1,
        risk_price_valid: bool,
        accepted_risk_price: Option<Price>,
        allow_market_open: bool,
        allow_limit_open: bool,
        allow_risk_reduction: bool,
        tick_move_bps: Option<MoveBpsEvidenceV1>,
        day_move_bps: Option<MoveBpsEvidenceV1>,
        multi_day_move_bps: Option<MoveBpsEvidenceV1>,
    ) -> CircuitBreakerDecisionV1 {
        CircuitBreakerDecisionV1 {
            action,
            instrument_id: self.instrument_id.clone(),
            tick: input.tick,
            game_day: input.game_day,
            risk_price_valid,
            accepted_risk_price,
            allow_market_open,
            allow_limit_open,
            allow_risk_reduction,
            tick_move_bps,
            day_move_bps,
            multi_day_move_bps,
            paused_until_tick: None,
            cooldown_until_day: None,
        }
    }
}

impl CircuitBreakerDecisionV1 {
    fn with_pause(mut self, paused_until_tick: i64) -> Self {
        self.paused_until_tick = Some(paused_until_tick);
        self
    }

    fn with_cooldown(mut self, cooldown_until_day: u64) -> Self {
        self.cooldown_until_day = Some(cooldown_until_day);
        self
    }
}

fn move_bps(previous: Price, current: Price) -> Result<MoveBpsEvidenceV1, CircuitBreakerError> {
    let difference = i128::from(current.raw())
        .checked_sub(i128::from(previous.raw()))
        .ok_or_else(|| CircuitBreakerError::overflow("moveBps.difference"))?
        .checked_abs()
        .ok_or_else(|| CircuitBreakerError::overflow("moveBps.absolute"))?;
    let numerator = difference
        .checked_mul(i128::from(RATE_BPS_RATIO_DENOMINATOR))
        .ok_or_else(|| CircuitBreakerError::overflow("moveBps.numerator"))?;
    let raw = i64::try_from(numerator.div_euclid(i128::from(previous.raw()))).unwrap_or(i64::MAX);
    MoveBpsEvidenceV1::from_raw(raw)
}

fn volatility_threshold(
    normal_volatility: RateBps,
    multiple: u32,
) -> Result<i64, CircuitBreakerError> {
    i128::from(normal_volatility.minor_units())
        .checked_mul(i128::from(multiple))
        .and_then(|value| i64::try_from(value).ok())
        .ok_or_else(|| CircuitBreakerError::overflow("volatilityThreshold"))
}

fn require_identifier(
    value: String,
    field: &'static str,
    maximum_length: usize,
) -> Result<String, CircuitBreakerError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(CircuitBreakerError::new(
            CircuitBreakerErrorCode::InvalidIdentifier,
            field,
        ));
    }
    Ok(value)
}

/// 将单个熔断状态编码为严格 canonical JSON。
pub fn encode_circuit_breaker_state(
    state: &CircuitBreakerStateV1,
) -> Result<String, CircuitBreakerError> {
    validate_persisted_state(state)?;
    serde_json::to_string(&CircuitBreakerStateDto::from(state)).map_err(|_| {
        CircuitBreakerError::new(
            CircuitBreakerErrorCode::InvalidObservation,
            "circuitBreakerState.encode",
        )
    })
}

/// 从严格 canonical JSON 恢复单个熔断状态。
pub fn decode_circuit_breaker_state(
    source: &str,
) -> Result<CircuitBreakerStateV1, CircuitBreakerError> {
    if source.is_empty() || source.len() > 1024 * 1024 {
        return Err(CircuitBreakerError::new(
            CircuitBreakerErrorCode::InvalidObservation,
            "circuitBreakerState.size",
        ));
    }
    let value: CircuitBreakerStateDto = serde_json::from_str(source).map_err(|_| {
        CircuitBreakerError::new(
            CircuitBreakerErrorCode::InvalidObservation,
            "circuitBreakerState.json",
        )
    })?;
    let state = value.into_state()?;
    if encode_circuit_breaker_state(&state)? != source {
        return Err(CircuitBreakerError::new(
            CircuitBreakerErrorCode::InvalidObservation,
            "circuitBreakerState.nonCanonical",
        ));
    }
    Ok(state)
}

/// 将单个熔断状态编码为版本化强类型二进制快照。
pub fn encode_circuit_breaker_state_binary(
    state: &CircuitBreakerStateV1,
) -> Result<Vec<u8>, CircuitBreakerError> {
    validate_persisted_state(state)?;
    encode_binary_snapshot(
        BinarySnapshotKind::CircuitBreaker,
        &CircuitBreakerStateDto::from(state),
        1024 * 1024,
    )
    .map_err(|_| {
        CircuitBreakerError::new(
            CircuitBreakerErrorCode::InvalidObservation,
            "circuitBreakerState.binary",
        )
    })
}

/// 从版本化强类型二进制快照恢复单个熔断状态。
pub fn decode_circuit_breaker_state_binary(
    source: &[u8],
) -> Result<CircuitBreakerStateV1, CircuitBreakerError> {
    let value: CircuitBreakerStateDto =
        decode_binary_snapshot(BinarySnapshotKind::CircuitBreaker, source, 1024 * 1024).map_err(
            |_| {
                CircuitBreakerError::new(
                    CircuitBreakerErrorCode::InvalidObservation,
                    "circuitBreakerState.binary",
                )
            },
        )?;
    let state = value.into_state()?;
    validate_persisted_state(&state)?;
    Ok(state)
}

fn validate_persisted_state(state: &CircuitBreakerStateV1) -> Result<(), CircuitBreakerError> {
    if state.schema_version != CIRCUIT_BREAKER_SCHEMA_VERSION
        || state.policy.schema_version != CIRCUIT_BREAKER_SCHEMA_VERSION
        || state.instrument_id.is_empty()
        || state.instrument_id.len() > 128
        || !state
            .instrument_id
            .bytes()
            .all(|byte| (0x21..=0x7e).contains(&byte))
        || state.recent_absolute_moves_bps.len() > MAX_VOLATILITY_SAMPLES
        || state
            .recent_absolute_moves_bps
            .iter()
            .any(|value| *value < 0)
        || state.last_tick.is_some_and(|tick| tick < 0)
        || state.last_accepted_tick.is_some_and(|tick| tick < 0)
        || state.last_day.is_some_and(|day| day > i64::MAX as u64)
        || state
            .day_reference_prices
            .keys()
            .any(|day| *day > i64::MAX as u64)
    {
        return Err(CircuitBreakerError::new(
            CircuitBreakerErrorCode::InvalidObservation,
            "circuitBreakerState.policy",
        ));
    }
    let accepted_present = state.last_accepted_risk_price.is_some();
    if accepted_present != state.last_accepted_tick.is_some()
        || accepted_present != state.last_accepted_bid.is_some()
        || accepted_present != state.last_accepted_ask.is_some()
        || accepted_present != state.last_observed_price.is_some()
        || state.last_tick.is_some() != state.last_day.is_some()
    {
        return Err(CircuitBreakerError::new(
            CircuitBreakerErrorCode::InvalidObservation,
            "circuitBreakerState.acceptedPriceCoupling",
        ));
    }
    if state
        .last_accepted_bid
        .zip(state.last_accepted_ask)
        .is_some_and(|(bid, ask)| ask < bid)
    {
        return Err(CircuitBreakerError::new(
            CircuitBreakerErrorCode::InvalidObservation,
            "circuitBreakerState.acceptedQuote",
        ));
    }
    if let (Some(last_tick), Some(accepted_tick)) = (state.last_tick, state.last_accepted_tick) {
        if accepted_tick > last_tick {
            return Err(CircuitBreakerError::new(
                CircuitBreakerErrorCode::InvalidObservation,
                "circuitBreakerState.acceptedTick",
            ));
        }
    }
    if let (Some(last_day), Some(current_day_reference_price)) =
        (state.last_day, state.current_day_reference_price)
    {
        if state.day_reference_prices.get(&last_day) != Some(&current_day_reference_price) {
            return Err(CircuitBreakerError::new(
                CircuitBreakerErrorCode::InvalidObservation,
                "circuitBreakerState.dayReference",
            ));
        }
    }
    if state.last_day.is_none()
        && (state.current_day_reference_price.is_some()
            || !state.day_reference_prices.is_empty()
            || state.last_accepted_risk_price.is_some())
    {
        return Err(CircuitBreakerError::new(
            CircuitBreakerErrorCode::InvalidObservation,
            "circuitBreakerState.emptyCoupling",
        ));
    }
    if state.last_day.is_some() && state.current_day_reference_price.is_none() {
        return Err(CircuitBreakerError::new(
            CircuitBreakerErrorCode::InvalidObservation,
            "circuitBreakerState.currentDayReference",
        ));
    }
    if state
        .paused_until_tick
        .zip(state.last_tick)
        .is_some_and(|(until, last_tick)| until < last_tick)
    {
        return Err(CircuitBreakerError::new(
            CircuitBreakerErrorCode::InvalidObservation,
            "circuitBreakerState.pausedUntilTick",
        ));
    }
    Ok(())
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CircuitBreakerStateDto {
    schema_version: u32,
    instrument_id: String,
    policy: CircuitBreakerPolicyDto,
    last_tick: Option<i64>,
    last_day: Option<u64>,
    last_accepted_tick: Option<i64>,
    last_accepted_risk_price: Option<i64>,
    last_accepted_bid: Option<i64>,
    last_accepted_ask: Option<i64>,
    last_observed_price: Option<i64>,
    current_day_reference_price: Option<i64>,
    day_reference_prices: BTreeMap<String, i64>,
    recent_absolute_moves_bps: Vec<i64>,
    paused_until_tick: Option<i64>,
    daily_limit_day: Option<u64>,
    cooldown_until_day: Option<u64>,
}

#[derive(Serialize, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CircuitBreakerPolicyDto {
    schema_version: u32,
    abnormal_tick_move_bps: i64,
    volatility_multiple: u32,
    volatility_lookback_ticks: u16,
    pause_ticks: i64,
    daily_limit_move_bps: i64,
    multi_day_limit_move_bps: i64,
    cooldown_days: i64,
}

impl From<&CircuitBreakerStateV1> for CircuitBreakerStateDto {
    fn from(state: &CircuitBreakerStateV1) -> Self {
        Self {
            schema_version: state.schema_version,
            instrument_id: state.instrument_id.clone(),
            policy: CircuitBreakerPolicyDto {
                schema_version: state.policy.schema_version,
                abnormal_tick_move_bps: state.policy.abnormal_tick_move_bps.minor_units(),
                volatility_multiple: state.policy.volatility_multiple,
                volatility_lookback_ticks: state.policy.volatility_lookback_ticks,
                pause_ticks: state.policy.pause_ticks,
                daily_limit_move_bps: state.policy.daily_limit_move_bps.minor_units(),
                multi_day_limit_move_bps: state.policy.multi_day_limit_move_bps.minor_units(),
                cooldown_days: state.policy.cooldown_days,
            },
            last_tick: state.last_tick,
            last_day: state.last_day,
            last_accepted_tick: state.last_accepted_tick,
            last_accepted_risk_price: state.last_accepted_risk_price.map(Price::raw),
            last_accepted_bid: state.last_accepted_bid.map(Price::raw),
            last_accepted_ask: state.last_accepted_ask.map(Price::raw),
            last_observed_price: state.last_observed_price.map(Price::raw),
            current_day_reference_price: state.current_day_reference_price.map(Price::raw),
            day_reference_prices: state
                .day_reference_prices
                .iter()
                .map(|(day, price)| (day.to_string(), price.raw()))
                .collect(),
            recent_absolute_moves_bps: state.recent_absolute_moves_bps.clone(),
            paused_until_tick: state.paused_until_tick,
            daily_limit_day: state.daily_limit_day,
            cooldown_until_day: state.cooldown_until_day,
        }
    }
}

impl CircuitBreakerStateDto {
    fn into_state(self) -> Result<CircuitBreakerStateV1, CircuitBreakerError> {
        let policy = CircuitBreakerPolicyV1::new(
            RateBps::from_minor_units(self.policy.abnormal_tick_move_bps)
                .map_err(|_| invalid_state("policy.abnormalTickMoveBps"))?,
            self.policy.volatility_multiple,
            self.policy.volatility_lookback_ticks,
            self.policy.pause_ticks,
            RateBps::from_minor_units(self.policy.daily_limit_move_bps)
                .map_err(|_| invalid_state("policy.dailyLimitMoveBps"))?,
            RateBps::from_minor_units(self.policy.multi_day_limit_move_bps)
                .map_err(|_| invalid_state("policy.multiDayLimitMoveBps"))?,
            self.policy.cooldown_days,
        )?;
        if self.policy.schema_version != CIRCUIT_BREAKER_SCHEMA_VERSION {
            return Err(invalid_state("policy.schemaVersion"));
        }
        let instrument_id = require_identifier(self.instrument_id, "instrumentId", 128)?;
        let day_reference_prices = self
            .day_reference_prices
            .into_iter()
            .map(|(day, price)| {
                let day = day
                    .parse::<u64>()
                    .map_err(|_| invalid_state("dayReferencePrices.day"))?;
                let price = Price::from_raw(price)
                    .map_err(|_| invalid_state("dayReferencePrices.price"))?;
                Ok((day, price))
            })
            .collect::<Result<BTreeMap<_, _>, CircuitBreakerError>>()?;
        let state = CircuitBreakerStateV1 {
            schema_version: self.schema_version,
            instrument_id,
            policy,
            last_tick: self.last_tick,
            last_day: self.last_day,
            last_accepted_tick: self.last_accepted_tick,
            last_accepted_risk_price: self
                .last_accepted_risk_price
                .map(Price::from_raw)
                .transpose()
                .map_err(|_| invalid_state("lastAcceptedRiskPrice"))?,
            last_accepted_bid: self
                .last_accepted_bid
                .map(Price::from_raw)
                .transpose()
                .map_err(|_| invalid_state("lastAcceptedBid"))?,
            last_accepted_ask: self
                .last_accepted_ask
                .map(Price::from_raw)
                .transpose()
                .map_err(|_| invalid_state("lastAcceptedAsk"))?,
            last_observed_price: self
                .last_observed_price
                .map(Price::from_raw)
                .transpose()
                .map_err(|_| invalid_state("lastObservedPrice"))?,
            current_day_reference_price: self
                .current_day_reference_price
                .map(Price::from_raw)
                .transpose()
                .map_err(|_| invalid_state("currentDayReferencePrice"))?,
            day_reference_prices,
            recent_absolute_moves_bps: self.recent_absolute_moves_bps,
            paused_until_tick: self.paused_until_tick,
            daily_limit_day: self.daily_limit_day,
            cooldown_until_day: self.cooldown_until_day,
        };
        validate_persisted_state(&state)?;
        Ok(state)
    }
}

fn map_stock_instrument_id(
    legacy: &str,
    instrument_ids: &BTreeMap<String, String>,
) -> Result<String, CircuitBreakerError> {
    if !legacy.starts_with("equity:") && !legacy.starts_with("eq.") {
        return Ok(legacy.to_owned());
    }
    instrument_ids.get(legacy).cloned().ok_or_else(|| {
        CircuitBreakerError::new(CircuitBreakerErrorCode::InvalidIdentifier, "instrumentId")
    })
}

fn invalid_state(field: &'static str) -> CircuitBreakerError {
    CircuitBreakerError::new(CircuitBreakerErrorCode::InvalidObservation, field)
}
