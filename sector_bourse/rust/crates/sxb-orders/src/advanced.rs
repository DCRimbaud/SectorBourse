//! 阶段 5 高级条件单的不可变参数、触发锁存和移动止损状态。
//!
//! 本模块只计算订单条款和市场观测结果，不持有订单、预占或账本。所有价格使用定点
//! `Price`，所有阈值使用 `RateBps`，计算结果必须能无损放回共享标量类型。

use crate::error::error;
use crate::text::{optional_identifier, require_non_negative_i64, require_sha256};
use crate::{OrderError, OrderErrorCode, OrderSide, OrderStatus, OrderType, TimeInForce};
use sxb_math::mul_div_ceiling;
use sxb_types::{Price, RateBps, RATE_BPS_RATIO_DENOMINATOR};

/// 阶段 5 新增的高级条件单类型。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum AdvancedOrderKindV1 {
    /// 价格达到目标后尝试执行。
    TakeProfit,
    /// 根据已提交最高价或最低价单向推进保护线。
    TrailingStop,
}

impl AdvancedOrderKindV1 {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::TakeProfit => "TAKE_PROFIT",
            Self::TrailingStop => "TRAILING_STOP",
        }
    }
}

/// 移动止损的不可变策略参数。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TrailingStopParametersV1 {
    activation_price: Price,
    trailing_distance_bps: RateBps,
    minimum_step_bps: RateBps,
}

impl TrailingStopParametersV1 {
    /// 创建移动止损参数。
    pub fn new(
        activation_price: Price,
        trailing_distance_bps: RateBps,
        minimum_step_bps: RateBps,
    ) -> Result<Self, OrderError> {
        if trailing_distance_bps.minor_units() <= 0
            || trailing_distance_bps.minor_units() >= RATE_BPS_RATIO_DENOMINATOR
            || minimum_step_bps.minor_units() < 0
            || minimum_step_bps.minor_units() >= RATE_BPS_RATIO_DENOMINATOR
        {
            return Err(error(
                OrderErrorCode::InvalidPolicy,
                "移动止损距离和最小推进步长必须位于 [0, 100%) 且距离为正",
            ));
        }
        Ok(Self {
            activation_price,
            trailing_distance_bps,
            minimum_step_bps,
        })
    }

    /// 返回初始参考价。
    #[must_use]
    pub const fn activation_price(&self) -> Price {
        self.activation_price
    }

    /// 返回回撤或回升距离。
    #[must_use]
    pub const fn trailing_distance_bps(&self) -> RateBps {
        self.trailing_distance_bps
    }

    /// 返回参考价继续向有利方向推进所需的最小步长。
    #[must_use]
    pub const fn minimum_step_bps(&self) -> RateBps {
        self.minimum_step_bps
    }

    fn validate_for_side(&self, side: OrderSide) -> Result<(), OrderError> {
        self.protection_price(side).map(|_| ())
    }

    fn protection_price(&self, side: OrderSide) -> Result<Price, OrderError> {
        let distance = scaled_price_delta(
            self.activation_price,
            self.trailing_distance_bps,
            "移动止损保护距离",
        )?;
        let raw = match side {
            OrderSide::Sell => self
                .activation_price
                .raw()
                .checked_sub(distance)
                .ok_or_else(|| error(OrderErrorCode::Overflow, "移动止损卖出保护价下溢"))?,
            OrderSide::Buy => self
                .activation_price
                .raw()
                .checked_add(distance)
                .ok_or_else(|| error(OrderErrorCode::Overflow, "移动止损买入保护价上溢"))?,
        };
        Price::from_raw(raw).map_err(|_| {
            error(
                OrderErrorCode::InvalidPolicy,
                "移动止损保护价超出共享价格范围",
            )
        })
    }
}

/// 高级条件单的不可变业务参数。
///
/// `kind=None` 表示该条款只承载 GTD 或 OCO 关系，订单主体仍是基础止损。这样
/// 不需要修改跨 crate 的 `OrderType` 与 `TimeInForce` 枚举，也不会改变旧订单的
/// 持久化名称。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedOrderSpecV1 {
    kind: Option<AdvancedOrderKindV1>,
    expires_at_moment: Option<u64>,
    oco_group_id: Option<String>,
    trailing: Option<TrailingStopParametersV1>,
}

impl AdvancedOrderSpecV1 {
    /// 创建高级条件单参数。
    pub fn new(
        kind: Option<AdvancedOrderKindV1>,
        expires_at_moment: Option<u64>,
        oco_group_id: Option<String>,
        trailing: Option<TrailingStopParametersV1>,
    ) -> Result<Self, OrderError> {
        if kind.is_none() && expires_at_moment.is_none() && oco_group_id.is_none() {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "高级条件单参数不能全部为空",
            ));
        }
        if (kind == Some(AdvancedOrderKindV1::TrailingStop)) != trailing.is_some() {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "TRAILING_STOP 必须且只能携带移动止损参数",
            ));
        }
        Ok(Self {
            kind,
            expires_at_moment: expires_at_moment
                .map(|value| require_non_negative_i64(value, "expiresAtMoment"))
                .transpose()?,
            oco_group_id: optional_identifier(oco_group_id, "ocoGroupId", 128)?,
            trailing,
        })
    }

    /// 创建只带明确到期时刻的参数。
    pub fn gtd(expires_at_moment: u64) -> Result<Self, OrderError> {
        Self::new(None, Some(expires_at_moment), None, None)
    }

    /// 创建止盈参数。
    pub fn take_profit(
        expires_at_moment: Option<u64>,
        oco_group_id: Option<String>,
    ) -> Result<Self, OrderError> {
        Self::new(
            Some(AdvancedOrderKindV1::TakeProfit),
            expires_at_moment,
            oco_group_id,
            None,
        )
    }

    /// 创建移动止损参数。
    pub fn trailing_stop(
        trailing: TrailingStopParametersV1,
        expires_at_moment: Option<u64>,
        oco_group_id: Option<String>,
    ) -> Result<Self, OrderError> {
        Self::new(
            Some(AdvancedOrderKindV1::TrailingStop),
            expires_at_moment,
            oco_group_id,
            Some(trailing),
        )
    }

    /// 创建 OCO 中的基础止损腿。
    pub fn oco_basic_stop(
        oco_group_id: String,
        expires_at_moment: Option<u64>,
    ) -> Result<Self, OrderError> {
        Self::new(None, expires_at_moment, Some(oco_group_id), None)
    }

    /// 返回高级类型。
    #[must_use]
    pub const fn kind(&self) -> Option<AdvancedOrderKindV1> {
        self.kind
    }

    /// 返回明确的游戏时间到期点。
    #[must_use]
    pub const fn expires_at_moment(&self) -> Option<u64> {
        self.expires_at_moment
    }

    /// 返回 OCO 组身份。
    #[must_use]
    pub fn oco_group_id(&self) -> Option<&str> {
        self.oco_group_id.as_deref()
    }

    /// 返回移动止损参数。
    #[must_use]
    pub const fn trailing(&self) -> Option<&TrailingStopParametersV1> {
        self.trailing.as_ref()
    }

    /// 判断参数是否表达 GTD。
    #[must_use]
    pub const fn is_gtd(&self) -> bool {
        self.expires_at_moment.is_some()
    }

    pub(crate) fn validate_for_order(
        &self,
        order_type: OrderType,
        side: OrderSide,
        trigger_price: Option<Price>,
        time_in_force: TimeInForce,
        created_moment: u64,
        protection_bps: Option<RateBps>,
    ) -> Result<(), OrderError> {
        if let Some(expires_at_moment) = self.expires_at_moment {
            if time_in_force != TimeInForce::Gtc || expires_at_moment <= created_moment {
                return Err(error(
                    OrderErrorCode::InvalidOrderShape,
                    "GTD 必须使用 GTC 基础有效期并晚于创建时刻",
                ));
            }
        }
        match self.kind {
            Some(AdvancedOrderKindV1::TakeProfit | AdvancedOrderKindV1::TrailingStop)
                if order_type != OrderType::BasicStop
                    || trigger_price.is_none()
                    || protection_bps.is_none() =>
            {
                return Err(error(
                    OrderErrorCode::InvalidOrderShape,
                    "高级条件退出必须使用 BASIC_STOP 字段形状",
                ));
            }
            Some(AdvancedOrderKindV1::TakeProfit | AdvancedOrderKindV1::TrailingStop) | None => {}
        }
        if let Some(trailing) = self.trailing.as_ref() {
            if trigger_price != Some(trailing.activation_price()) {
                return Err(error(
                    OrderErrorCode::InvalidOrderShape,
                    "移动止损初始参考价必须与订单触发价一致",
                ));
            }
            trailing.validate_for_side(side)?;
        }
        Ok(())
    }
}

/// 一次条件触发的不可变锁存证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TriggerLockV1 {
    trigger_moment: u64,
    trigger_price: Price,
    snapshot_hash: String,
}

impl TriggerLockV1 {
    /// 创建触发锁存。
    pub fn new(
        trigger_moment: u64,
        trigger_price: Price,
        snapshot_hash: String,
    ) -> Result<Self, OrderError> {
        Ok(Self {
            trigger_moment: require_non_negative_i64(trigger_moment, "triggerMoment")?,
            trigger_price,
            snapshot_hash: require_sha256(snapshot_hash, "snapshotHash")?,
        })
    }

    /// 返回触发时刻。
    #[must_use]
    pub const fn trigger_moment(&self) -> u64 {
        self.trigger_moment
    }

    /// 返回触发时使用的可执行买价或卖价。
    #[must_use]
    pub const fn trigger_price(&self) -> Price {
        self.trigger_price
    }

    /// 返回触发快照哈希。
    #[must_use]
    pub fn snapshot_hash(&self) -> &str {
        &self.snapshot_hash
    }
}

/// 高级条件单的可变、可恢复状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedOrderStateV1 {
    trailing_extreme_price: Option<Price>,
    trigger_lock: Option<TriggerLockV1>,
    last_moment: u64,
}

impl AdvancedOrderStateV1 {
    pub(crate) fn new(
        trailing_extreme_price: Option<Price>,
        trigger_lock: Option<TriggerLockV1>,
        last_moment: u64,
    ) -> Result<Self, OrderError> {
        if trigger_lock
            .as_ref()
            .is_some_and(|value| value.trigger_moment() > last_moment)
        {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "触发锁存时刻晚于高级订单状态时刻",
            ));
        }
        Ok(Self {
            trailing_extreme_price,
            trigger_lock,
            last_moment: require_non_negative_i64(last_moment, "lastMoment")?,
        })
    }

    /// 返回移动止损已提交的单调极值。
    #[must_use]
    pub const fn trailing_extreme_price(&self) -> Option<Price> {
        self.trailing_extreme_price
    }

    /// 返回一次性触发锁存。
    #[must_use]
    pub const fn trigger_lock(&self) -> Option<&TriggerLockV1> {
        self.trigger_lock.as_ref()
    }

    /// 返回最近一次成功写入的市场时刻。
    #[must_use]
    pub const fn last_moment(&self) -> u64 {
        self.last_moment
    }

    fn with_moment(&self, moment: u64) -> Self {
        Self {
            trailing_extreme_price: self.trailing_extreme_price,
            trigger_lock: self.trigger_lock.clone(),
            last_moment: moment,
        }
    }

    fn with_trailing_extreme(&self, price: Price, moment: u64) -> Self {
        Self {
            trailing_extreme_price: Some(price),
            trigger_lock: self.trigger_lock.clone(),
            last_moment: moment,
        }
    }

    fn with_trigger_lock(&self, lock: TriggerLockV1) -> Self {
        Self {
            trailing_extreme_price: self.trailing_extreme_price,
            trigger_lock: Some(lock),
            last_moment: self
                .trigger_lock
                .as_ref()
                .map_or(self.last_moment, |value| value.trigger_moment())
                .max(self.last_moment),
        }
    }
}

/// 单个订单的高级条件条款和当前状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedOrderTermsV1 {
    spec: AdvancedOrderSpecV1,
    state: AdvancedOrderStateV1,
}

impl AdvancedOrderTermsV1 {
    /// 从不可变参数创建初始状态。
    pub fn new(spec: AdvancedOrderSpecV1, created_moment: u64) -> Result<Self, OrderError> {
        let created_moment = require_non_negative_i64(created_moment, "createdMoment")?;
        Ok(Self {
            state: AdvancedOrderStateV1 {
                trailing_extreme_price: spec
                    .trailing
                    .as_ref()
                    .map(TrailingStopParametersV1::activation_price),
                trigger_lock: None,
                last_moment: created_moment,
            },
            spec,
        })
    }

    pub(crate) fn from_parts(
        spec: AdvancedOrderSpecV1,
        state: AdvancedOrderStateV1,
    ) -> Result<Self, OrderError> {
        let trailing_required = spec.kind() == Some(AdvancedOrderKindV1::TrailingStop);
        if trailing_required != state.trailing_extreme_price().is_some() {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "移动止损类型与极值状态不一致",
            ));
        }
        Ok(Self { spec, state })
    }

    pub(crate) fn validate_state(
        &self,
        side: OrderSide,
        status: OrderStatus,
    ) -> Result<(), OrderError> {
        match (
            self.spec.kind == Some(AdvancedOrderKindV1::TrailingStop),
            self.state.trailing_extreme_price,
            self.spec.trailing.as_ref(),
        ) {
            (true, Some(extreme), Some(parameters)) => {
                if side == OrderSide::Sell && extreme < parameters.activation_price() {
                    return Err(error(
                        OrderErrorCode::InvalidOrderShape,
                        "卖出移动止损极值低于初始参考价",
                    ));
                }
                if side == OrderSide::Buy && extreme > parameters.activation_price() {
                    return Err(error(
                        OrderErrorCode::InvalidOrderShape,
                        "买入移动止损极值高于初始参考价",
                    ));
                }
            }
            (false, None, None) => {}
            _ => {
                return Err(error(
                    OrderErrorCode::InvalidOrderShape,
                    "移动止损类型与极值状态不一致",
                ));
            }
        }
        if self.state.trigger_lock.is_some() && status == OrderStatus::PendingTrigger {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "等待触发订单不得预先携带触发锁存",
            ));
        }
        let conditional = self.spec.kind.is_some() || self.spec.oco_group_id.is_some();
        if conditional
            && matches!(
                status,
                OrderStatus::Active
                    | OrderStatus::PartiallyFilled
                    | OrderStatus::Completed
                    | OrderStatus::PartiallyFilledCancelled
            )
            && self.state.trigger_lock.is_none()
        {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "已触发高级订单缺少触发锁存",
            ));
        }
        Ok(())
    }

    /// 返回高级参数。
    #[must_use]
    pub const fn spec(&self) -> &AdvancedOrderSpecV1 {
        &self.spec
    }

    /// 返回当前状态。
    #[must_use]
    pub const fn state(&self) -> &AdvancedOrderStateV1 {
        &self.state
    }

    /// 返回 OCO 组身份。
    #[must_use]
    pub fn oco_group_id(&self) -> Option<&str> {
        self.spec.oco_group_id()
    }

    /// 返回到期时刻。
    #[must_use]
    pub const fn expires_at_moment(&self) -> Option<u64> {
        self.spec.expires_at_moment()
    }

    /// 返回高级类型。
    #[must_use]
    pub const fn kind(&self) -> Option<AdvancedOrderKindV1> {
        self.spec.kind()
    }

    /// 返回已锁存的触发证据。
    #[must_use]
    pub const fn trigger_lock(&self) -> Option<&TriggerLockV1> {
        self.state.trigger_lock()
    }

    /// 返回移动止损当前极值。
    #[must_use]
    pub const fn trailing_extreme_price(&self) -> Option<Price> {
        self.state.trailing_extreme_price()
    }

    /// 返回最近市场时刻。
    #[must_use]
    pub const fn last_moment(&self) -> u64 {
        self.state.last_moment()
    }

    pub(crate) fn evaluate(
        &self,
        side: OrderSide,
        trigger_price: Option<Price>,
        observation: &MarketObservationV1,
    ) -> Result<AdvancedEvaluationV1, OrderError> {
        let trigger_price = trigger_price.ok_or_else(|| {
            error(
                OrderErrorCode::InvalidOrderShape,
                "高级条件单缺少基础触发价",
            )
        })?;
        let mut state = self.state.with_moment(observation.moment());
        let mut updated_terms = Self {
            spec: self.spec.clone(),
            state: state.clone(),
        };
        let trigger = match self.spec.kind {
            Some(AdvancedOrderKindV1::TakeProfit) => match side {
                OrderSide::Sell if observation.bid() >= trigger_price => Some(observation.bid()),
                OrderSide::Buy if observation.ask() <= trigger_price => Some(observation.ask()),
                _ => None,
            },
            Some(AdvancedOrderKindV1::TrailingStop) => {
                let parameters =
                    self.spec.trailing.as_ref().ok_or_else(|| {
                        error(OrderErrorCode::InvalidOrderShape, "移动止损参数缺失")
                    })?;
                let current_extreme = state
                    .trailing_extreme_price
                    .unwrap_or(parameters.activation_price());
                let next_extreme =
                    next_trailing_extreme(side, current_extreme, observation, parameters)?;
                if next_extreme != current_extreme {
                    state = state.with_trailing_extreme(next_extreme, observation.moment());
                    updated_terms.state = state.clone();
                }
                let protection = trailing_protection_price(side, next_extreme, parameters)?;
                match side {
                    OrderSide::Sell if observation.bid() <= protection => Some(observation.bid()),
                    OrderSide::Buy if observation.ask() >= protection => Some(observation.ask()),
                    _ => None,
                }
            }
            None => match side {
                OrderSide::Sell if observation.bid() <= trigger_price => Some(observation.bid()),
                OrderSide::Buy if observation.ask() >= trigger_price => Some(observation.ask()),
                _ => None,
            },
        };
        let trigger_lock = trigger
            .map(|price| {
                TriggerLockV1::new(
                    observation.moment(),
                    price,
                    observation.snapshot_hash().to_owned(),
                )
            })
            .transpose()?;
        if let Some(lock) = trigger_lock.clone() {
            state = state.with_trigger_lock(lock);
            updated_terms.state = state;
        }
        Ok(AdvancedEvaluationV1 {
            terms: updated_terms,
            trigger_lock,
        })
    }

    pub(crate) fn with_last_moment(&self, moment: u64) -> Result<Self, OrderError> {
        if moment < self.state.last_moment {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "高级条件单时刻发生回退",
            ));
        }
        Ok(Self {
            spec: self.spec.clone(),
            state: self
                .state
                .with_moment(require_non_negative_i64(moment, "lastMoment")?),
        })
    }
}

/// 单个订单的不可变市场观测。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketObservationV1 {
    moment: u64,
    calendar_moment: u64,
    bid: Price,
    ask: Price,
    high: Price,
    low: Price,
    snapshot_hash: String,
}

impl MarketObservationV1 {
    /// 创建经过范围校验的市场观测。
    pub fn new(
        moment: u64,
        bid: Price,
        ask: Price,
        high: Price,
        low: Price,
        snapshot_hash: String,
    ) -> Result<Self, OrderError> {
        Self::new_with_calendar_moment(moment, moment, bid, ask, high, low, snapshot_hash)
    }

    /// 创建同时携带执行子步时刻与外部日历时刻的市场观测。
    ///
    /// `moment` 用于触发锁存、移动止损与调度顺序，可在同一外部账本 tick 内递增；
    /// `calendar_moment` 用于 GTD 到期、事件时间与订单/账本的日历高水位，保持外部时钟语义。
    pub fn new_with_calendar_moment(
        moment: u64,
        calendar_moment: u64,
        bid: Price,
        ask: Price,
        high: Price,
        low: Price,
        snapshot_hash: String,
    ) -> Result<Self, OrderError> {
        if high < low || bid < low || bid > high || ask < low || ask > high || bid > ask {
            return Err(error(
                OrderErrorCode::InvalidOrderShape,
                "买卖价必须位于同一观测高低区间且不得交叉",
            ));
        }
        Ok(Self {
            moment: require_non_negative_i64(moment, "moment")?,
            calendar_moment: require_non_negative_i64(calendar_moment, "calendarMoment")?,
            bid,
            ask,
            high,
            low,
            snapshot_hash: require_sha256(snapshot_hash, "snapshotHash")?,
        })
    }

    /// 返回观测时刻。
    #[must_use]
    pub const fn moment(&self) -> u64 {
        self.moment
    }

    /// 返回观测对应的外部日历时刻。
    #[must_use]
    pub const fn calendar_moment(&self) -> u64 {
        self.calendar_moment
    }

    /// 返回买价。
    #[must_use]
    pub const fn bid(&self) -> Price {
        self.bid
    }

    /// 返回卖价。
    #[must_use]
    pub const fn ask(&self) -> Price {
        self.ask
    }

    /// 返回观测最高价。
    #[must_use]
    pub const fn high(&self) -> Price {
        self.high
    }

    /// 返回观测最低价。
    #[must_use]
    pub const fn low(&self) -> Price {
        self.low
    }

    /// 返回观测快照哈希。
    #[must_use]
    pub fn snapshot_hash(&self) -> &str {
        &self.snapshot_hash
    }
}

/// 一次市场观测对高级条款的确定性结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedEvaluationV1 {
    terms: AdvancedOrderTermsV1,
    trigger_lock: Option<TriggerLockV1>,
}

/// 计算普通无附加条款 `BASIC_STOP` 的触发价。
///
/// 卖出止损在买价触及或跌破触发价时触发，买入止损在卖价触及或升破触发价时触发；
/// 返回值始终是当前执行侧真实盘口，不构造虚拟 OCO 或高级条款。
pub(crate) fn basic_stop_trigger_price(
    side: OrderSide,
    trigger_price: Price,
    observation: &MarketObservationV1,
) -> Option<Price> {
    match side {
        OrderSide::Sell if observation.bid() <= trigger_price => Some(observation.bid()),
        OrderSide::Buy if observation.ask() >= trigger_price => Some(observation.ask()),
        _ => None,
    }
}

impl AdvancedEvaluationV1 {
    /// 返回写入订单的下一状态。
    #[must_use]
    pub const fn terms(&self) -> &AdvancedOrderTermsV1 {
        &self.terms
    }

    /// 返回可选触发锁存。
    #[must_use]
    pub const fn trigger_lock(&self) -> Option<&TriggerLockV1> {
        self.trigger_lock.as_ref()
    }

    /// 判断本观测是否触发。
    #[must_use]
    pub const fn triggered(&self) -> bool {
        self.trigger_lock.is_some()
    }
}

fn next_trailing_extreme(
    side: OrderSide,
    current: Price,
    observation: &MarketObservationV1,
    parameters: &TrailingStopParametersV1,
) -> Result<Price, OrderError> {
    let (candidate, improvement) = match side {
        OrderSide::Sell => {
            let candidate = current.max(observation.high());
            (
                candidate,
                candidate
                    .raw()
                    .checked_sub(current.raw())
                    .ok_or_else(|| error(OrderErrorCode::Overflow, "移动止损极值差值下溢"))?,
            )
        }
        OrderSide::Buy => {
            let candidate = current.min(observation.low());
            (
                candidate,
                current
                    .raw()
                    .checked_sub(candidate.raw())
                    .ok_or_else(|| error(OrderErrorCode::Overflow, "移动止损极值差值下溢"))?,
            )
        }
    };
    let minimum_step = scaled_price_delta(
        current,
        parameters.minimum_step_bps(),
        "移动止损最小推进步长",
    )?;
    if improvement >= minimum_step {
        Ok(candidate)
    } else {
        Ok(current)
    }
}

fn trailing_protection_price(
    side: OrderSide,
    extreme: Price,
    parameters: &TrailingStopParametersV1,
) -> Result<Price, OrderError> {
    let distance = scaled_price_delta(
        extreme,
        parameters.trailing_distance_bps(),
        "移动止损当前保护距离",
    )?;
    let raw = match side {
        OrderSide::Sell => extreme
            .raw()
            .checked_sub(distance)
            .ok_or_else(|| error(OrderErrorCode::Overflow, "移动止损卖出保护价下溢"))?,
        OrderSide::Buy => extreme
            .raw()
            .checked_add(distance)
            .ok_or_else(|| error(OrderErrorCode::Overflow, "移动止损买入保护价上溢"))?,
    };
    Price::from_raw(raw).map_err(|_| {
        error(
            OrderErrorCode::InvalidPolicy,
            "移动止损当前保护价超出共享价格范围",
        )
    })
}

fn scaled_price_delta(price: Price, rate: RateBps, label: &str) -> Result<i64, OrderError> {
    let value = mul_div_ceiling(price.raw(), rate.minor_units(), RATE_BPS_RATIO_DENOMINATOR)
        .map_err(|_| error(OrderErrorCode::Overflow, &format!("{label}计算溢出")))?;
    if value < 0 {
        return Err(error(
            OrderErrorCode::NegativeValue,
            &format!("{label}不得为负"),
        ));
    }
    Ok(value)
}
