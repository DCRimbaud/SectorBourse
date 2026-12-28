//! 现金订单类型、状态、预占状态、原因和风险优先级词汇。
//! 边界：只定义合法迁移和持久化名称，不提交订单、不预留现金，也不访问持久化。
//! 风险：枚举名称和迁移矩阵必须符合冻结订单生命周期合同。

/// MVP 可执行订单类型。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum OrderType {
    /// 按受保护方向的报价执行。
    Market,
    /// 仅当报价满足限价时执行。
    Limit,
    /// 到达止损触发价后按保护边界执行。
    BasicStop,
}

impl OrderType {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Market => "MARKET",
            Self::Limit => "LIMIT",
            Self::BasicStop => "BASIC_STOP",
        }
    }
}

/// 显式 remainder 策略。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum OrderFillPolicy {
    /// 部分成交后取消剩余数量。
    PartialCancel,
    /// 部分成交后保持剩余数量活动并重新校验。
    RemainingActive,
    /// 日-有效投影。
    Day,
}

impl OrderFillPolicy {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::PartialCancel => "PARTIAL_CANCEL",
            Self::RemainingActive => "REMAINING_ACTIVE",
            Self::Day => "DAY",
        }
    }
}

/// Persistent 现金订单生命周期状态。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum OrderStatus {
    /// 基础止损订单等待触发。
    PendingTrigger,
    /// 活动用于 later tick。
    Active,
    /// 非终态部分成交 received。
    PartiallyFilled,
    /// 已触发订单违反保护边界。
    PendingProtection,
    /// 暂停状态阻止执行。
    Suspended,
    /// Entire 数量已完成。
    Completed,
    /// 剩余数量已取消。
    Cancelled,
    /// 部分成交后取消了剩余数量。
    PartiallyFilledCancelled,
    /// DAY 订单已过期。
    Expired,
    /// 提交已拒绝。
    Rejected,
}

impl OrderStatus {
    /// 判断此 状态是 终态。
    #[must_use]
    pub const fn is_terminal(self) -> bool {
        matches!(
            self,
            Self::Completed
                | Self::Cancelled
                | Self::PartiallyFilledCancelled
                | Self::Expired
                | Self::Rejected
        )
    }

    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::PendingTrigger => "PENDING_TRIGGER",
            Self::Active => "ACTIVE",
            Self::PartiallyFilled => "PARTIALLY_FILLED",
            Self::PendingProtection => "PENDING_PROTECTION",
            Self::Suspended => "SUSPENDED",
            Self::Completed => "COMPLETED",
            Self::Cancelled => "CANCELLED",
            Self::PartiallyFilledCancelled => "PARTIALLY_FILLED_CANCELLED",
            Self::Expired => "EXPIRED",
            Self::Rejected => "REJECTED",
        }
    }

    /// 测试冻结 persistent 迁移 matrix。
    #[must_use]
    pub const fn can_transition_to(self, target: Self) -> bool {
        if self.is_terminal()
            || (self as u8 == target as u8 && self as u8 != Self::PartiallyFilled as u8)
        {
            return false;
        }
        match self {
            Self::PendingTrigger => matches!(
                target,
                Self::Active
                    | Self::PendingProtection
                    | Self::Suspended
                    | Self::Cancelled
                    | Self::Expired
                    | Self::Rejected
            ),
            Self::Active => matches!(
                target,
                Self::PartiallyFilled
                    | Self::PendingProtection
                    | Self::Suspended
                    | Self::Completed
                    | Self::Cancelled
                    | Self::PartiallyFilledCancelled
                    | Self::Expired
            ),
            Self::PartiallyFilled => matches!(
                target,
                Self::PartiallyFilled
                    | Self::Active
                    | Self::PendingProtection
                    | Self::Suspended
                    | Self::Completed
                    | Self::Cancelled
                    | Self::PartiallyFilledCancelled
                    | Self::Expired
            ),
            Self::PendingProtection => matches!(
                target,
                Self::Active
                    | Self::PendingTrigger
                    | Self::Suspended
                    | Self::Completed
                    | Self::Cancelled
                    | Self::PartiallyFilledCancelled
                    | Self::Expired
            ),
            Self::Suspended => matches!(
                target,
                Self::Active
                    | Self::PendingTrigger
                    | Self::PendingProtection
                    | Self::Cancelled
                    | Self::Expired
                    | Self::Rejected
            ),
            Self::Completed
            | Self::Cancelled
            | Self::PartiallyFilledCancelled
            | Self::Expired
            | Self::Rejected => false,
        }
    }
}

/// DAY 或 GTC 订单有效期限。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum TimeInForce {
    /// Expire 在日 end。
    Day,
    /// 保持活动直到撤单或完成。
    Gtc,
}

/// 稳定结果类别用于一个订单生命周期命令。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum OrderCommandStatus {
    /// 新订单已经提交。
    Accepted,
    /// 相同先前命令曾 返回。
    Replayed,
    /// 非终态订单曾 updated。
    Updated,
    /// 订单已撤销。
    Cancelled,
    /// DAY 订单已过期。
    Expired,
    /// 恢复证据是 必需。
    RecoveryRequired,
    /// 命令已拒绝不包含变更。
    Rejected,
}

impl OrderCommandStatus {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Accepted => "ACCEPTED",
            Self::Replayed => "REPLAYED",
            Self::Updated => "UPDATED",
            Self::Cancelled => "CANCELLED",
            Self::Expired => "EXPIRED",
            Self::RecoveryRequired => "RECOVERY_REQUIRED",
            Self::Rejected => "REJECTED",
        }
    }
}

impl TimeInForce {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Day => "DAY",
            Self::Gtc => "GTC",
        }
    }
}

/// Cash-reservation purpose.
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum ReservationKind {
    /// 预留可用现金用于买入。
    OpenCashBuy,
    /// 为保证金多头开仓预留影子风险容量和费用缓冲。
    OpenMarginLong,
    /// 为股票空头开仓预留借券额度、风险容量和费用缓冲。
    OpenShort,
    /// 预留持有多头数量用于卖出。
    CloseLong,
    /// 为买入回补空头预留现金，并锁定对应空头批次数量。
    CloseShort,
}

impl ReservationKind {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::OpenCashBuy => "OPEN_CASH_BUY",
            Self::OpenMarginLong => "OPEN_MARGIN_LONG",
            Self::OpenShort => "OPEN_SHORT",
            Self::CloseLong => "CLOSE_LONG",
            Self::CloseShort => "CLOSE_SHORT",
        }
    }

    /// 判断该预占是否只能用于买入订单。
    #[must_use]
    pub const fn is_buy_side(self) -> bool {
        matches!(
            self,
            Self::OpenCashBuy | Self::OpenMarginLong | Self::CloseShort
        )
    }

    /// 判断该预占是否只能用于卖出订单。
    #[must_use]
    pub const fn is_sell_side(self) -> bool {
        matches!(self, Self::OpenShort | Self::CloseLong)
    }

    /// 判断预占是否占用影子保证金容量而不是现金本金。
    #[must_use]
    pub const fn is_margin_open(self) -> bool {
        matches!(self, Self::OpenMarginLong | Self::OpenShort)
    }

    /// 判断预占是否用于建立新的空头活动。
    #[must_use]
    pub const fn is_short_open(self) -> bool {
        matches!(self, Self::OpenShort)
    }

    /// 判断预占是否用于买入回补现有空头。
    #[must_use]
    pub const fn is_short_close(self) -> bool {
        matches!(self, Self::CloseShort)
    }
}

/// 预占的生命周期状态。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum ReservationState {
    /// 冻结现金或已持有数量。
    Held,
    /// 完整地已消耗由 成交。
    Consumed,
    /// Released 不包含 consuming 全部容量。
    Released,
    /// 要求显式恢复。
    Quarantined,
}

impl ReservationState {
    /// 测试冻结预占迁移 matrix。
    #[must_use]
    pub const fn can_transition_to(self, target: Self) -> bool {
        match self {
            Self::Held => matches!(target, Self::Consumed | Self::Released | Self::Quarantined),
            Self::Quarantined => matches!(target, Self::Released),
            Self::Consumed | Self::Released => false,
        }
    }

    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Held => "HELD",
            Self::Consumed => "CONSUMED",
            Self::Released => "RELEASED",
            Self::Quarantined => "QUARANTINED",
        }
    }
}

/// 确定性执行风险 priority。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum OrderRiskPriority {
    /// Risk-reducing 执行第一。
    RiskReduction,
    /// 终止-符合条件库存之前 ordinary 订单。
    TerminationEligible,
    /// 正常玩家流量。
    Normal,
}

/// 稳定现金订单生命周期原因。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum OrderReasonCode {
    /// 提交已接受。
    Accepted,
    /// 输入校验失败。
    InvalidCommand,
    /// 幂等 conflict。
    IdempotencyConflict,
    /// 活动订单上限达到。
    ActiveOrderLimit,
    /// 标的不可交易。
    InstrumentNotTradable,
    /// 可用现金不足。
    InsufficientCash,
    /// 持仓不足。
    InsufficientPosition,
    /// 账本预占已拒绝。
    ReservationRejected,
    /// Optimistic 版本是过期。
    StaleVersion,
    /// 订单不 found。
    OrderNotFound,
    /// 订单是 终态。
    TerminalOrder,
    /// Stop 触发不达到。
    PendingTrigger,
    /// 保护边界阻止执行。
    PendingProtection,
    /// 流动性预算 stalled。
    LiquidityStall,
    /// 玩家撤销。
    UserCancelled,
    /// DAY 有效期已过期。
    DayExpired,
    /// GTD 明确到期时刻已到达。
    GtdExpired,
    /// 止盈条件已达到。
    TakeProfitTriggered,
    /// 基础止损条件已达到。
    BasicStopTriggered,
    /// 移动止损保护线已命中。
    TrailingStopTriggered,
    /// 移动止损极值已向有利方向推进。
    TrailingReferenceUpdated,
    /// OCO 同组另一条腿已触发。
    OcoSiblingTriggered,
    /// OCO 同组另一条腿已撤销。
    OcoSiblingCancelled,
    /// OCO 同组另一条腿已到期。
    OcoSiblingExpired,
    /// OCO 同组另一条腿已完成或部分完成后撤销余量。
    OcoSiblingFilled,
    /// 明确游戏时间发生回退。
    TimeRegression,
    /// 调度观测序列发生回退。
    ObservationRegression,
    /// 同一观测序列对应不同载荷。
    ObservationConflict,
    /// 观测账户或标的没有对应订单流。
    SchedulerStreamMismatch,
    /// 同一交易日执行了不同日切命令。
    DayBoundaryConflict,
    /// 标的暂停。
    InstrumentSuspended,
    /// 标的 delisted。
    InstrumentDelisted,
    /// 数量已完成。
    Completed,
    /// 取消剩余数量。
    PartialCancel,
    /// 成交 economics 已拒绝。
    FillRejected,
    /// 账本发布已拒绝。
    LedgerRejected,
    /// 成交已精确重放。
    FillReplayed,
    /// 恢复必需。
    RecoveryRequired,
    /// 可用保证金不足以建立新风险。
    InsufficientMargin,
    /// 账户仍有未清偿欠款或费用应付，禁止新交易。
    AccountIndebted,
}

impl OrderReasonCode {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Accepted => "ACCEPTED",
            Self::InvalidCommand => "INVALID_COMMAND",
            Self::IdempotencyConflict => "IDEMPOTENCY_CONFLICT",
            Self::ActiveOrderLimit => "ACTIVE_ORDER_LIMIT",
            Self::InstrumentNotTradable => "INSTRUMENT_NOT_TRADABLE",
            Self::InsufficientCash => "INSUFFICIENT_CASH",
            Self::InsufficientPosition => "INSUFFICIENT_POSITION",
            Self::ReservationRejected => "RESERVATION_REJECTED",
            Self::StaleVersion => "STALE_VERSION",
            Self::OrderNotFound => "ORDER_NOT_FOUND",
            Self::TerminalOrder => "TERMINAL_ORDER",
            Self::PendingTrigger => "PENDING_TRIGGER",
            Self::PendingProtection => "PENDING_PROTECTION",
            Self::LiquidityStall => "LIQUIDITY_STALL",
            Self::UserCancelled => "USER_CANCELLED",
            Self::DayExpired => "DAY_EXPIRED",
            Self::GtdExpired => "GTD_EXPIRED",
            Self::TakeProfitTriggered => "TAKE_PROFIT_TRIGGERED",
            Self::BasicStopTriggered => "BASIC_STOP_TRIGGERED",
            Self::TrailingStopTriggered => "TRAILING_STOP_TRIGGERED",
            Self::TrailingReferenceUpdated => "TRAILING_REFERENCE_UPDATED",
            Self::OcoSiblingTriggered => "OCO_SIBLING_TRIGGERED",
            Self::OcoSiblingCancelled => "OCO_SIBLING_CANCELLED",
            Self::OcoSiblingExpired => "OCO_SIBLING_EXPIRED",
            Self::OcoSiblingFilled => "OCO_SIBLING_FILLED",
            Self::TimeRegression => "TIME_REGRESSION",
            Self::ObservationRegression => "OBSERVATION_REGRESSION",
            Self::ObservationConflict => "OBSERVATION_CONFLICT",
            Self::SchedulerStreamMismatch => "SCHEDULER_STREAM_MISMATCH",
            Self::DayBoundaryConflict => "DAY_BOUNDARY_CONFLICT",
            Self::InstrumentSuspended => "INSTRUMENT_SUSPENDED",
            Self::InstrumentDelisted => "INSTRUMENT_DELISTED",
            Self::Completed => "COMPLETED",
            Self::PartialCancel => "PARTIAL_CANCEL",
            Self::FillRejected => "FILL_REJECTED",
            Self::LedgerRejected => "LEDGER_REJECTED",
            Self::FillReplayed => "FILL_REPLAYED",
            Self::RecoveryRequired => "RECOVERY_REQUIRED",
            Self::InsufficientMargin => "INSUFFICIENT_MARGIN",
            Self::AccountIndebted => "ACCOUNT_INDEBTED",
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{OrderStatus, ReservationState};

    #[test]
    fn transition_matrices_match_frozen_java_edges() {
        assert!(OrderStatus::Active.can_transition_to(OrderStatus::Completed));
        assert!(!OrderStatus::Active.can_transition_to(OrderStatus::PendingTrigger));
        assert!(!OrderStatus::Completed.can_transition_to(OrderStatus::Cancelled));
        assert!(ReservationState::Held.can_transition_to(ReservationState::Released));
        assert!(ReservationState::Quarantined.can_transition_to(ReservationState::Released));
        assert!(!ReservationState::Released.can_transition_to(ReservationState::Consumed));
    }
}
