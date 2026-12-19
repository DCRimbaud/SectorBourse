//! 只追加订单生命周期事件值。
//! 边界：只保存前后状态、原因、序号和规范哈希，不修改订单 owner。
//! 风险：事件顺序、可选前后状态和哈希字段必须符合冻结事件流合同。

use crate::text::{
    optional_identifier, require_identifier, require_non_negative_i64, require_positive_i64,
    require_sha256,
};
use crate::{OrderError, OrderReasonCode, OrderStatus};
use sxb_types::Money;

/// 不可变仅追加订单生命周期事件。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderEventV1 {
    event_id: String,
    order_id: String,
    event_sequence: u64,
    from_status: Option<OrderStatus>,
    to_status: OrderStatus,
    tick: u64,
    attempt_id: Option<String>,
    reservation_delta: Money,
    trade_id: Option<String>,
    reason_code: Option<OrderReasonCode>,
    correlation_id: String,
    snapshot_hash: Option<String>,
}

impl OrderEventV1 {
    /// 创建一个已校验事件。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        event_id: String,
        order_id: String,
        event_sequence: u64,
        from_status: Option<OrderStatus>,
        to_status: OrderStatus,
        tick: u64,
        attempt_id: Option<String>,
        reservation_delta: Money,
        trade_id: Option<String>,
        reason_code: Option<OrderReasonCode>,
        correlation_id: String,
        snapshot_hash: Option<String>,
    ) -> Result<Self, OrderError> {
        Ok(Self {
            event_id: require_identifier(event_id, "eventId", 128)?,
            order_id: require_identifier(order_id, "orderId", 128)?,
            event_sequence: require_positive_i64(event_sequence, "eventSequence")?,
            from_status,
            to_status,
            tick: require_non_negative_i64(tick, "tick")?,
            attempt_id: optional_identifier(attempt_id, "attemptId", 128)?,
            reservation_delta,
            trade_id: optional_identifier(trade_id, "tradeId", 128)?,
            reason_code,
            correlation_id: require_identifier(correlation_id, "correlationId", 128)?,
            snapshot_hash: snapshot_hash
                .map(|value| require_sha256(value, "snapshotHash"))
                .transpose()?,
        })
    }

    /// 返回事件身份。
    #[must_use]
    pub fn event_id(&self) -> &str {
        &self.event_id
    }

    /// 返回订单身份。
    #[must_use]
    pub fn order_id(&self) -> &str {
        &self.order_id
    }

    /// 返回正 事件序列。
    #[must_use]
    pub const fn event_sequence(&self) -> u64 {
        self.event_sequence
    }

    /// 返回可选先前状态。
    #[must_use]
    pub const fn from_status(&self) -> Option<OrderStatus> {
        self.from_status
    }

    /// 返回结果状态。
    #[must_use]
    pub const fn to_status(&self) -> OrderStatus {
        self.to_status
    }

    /// 返回事件 tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回可选尝试身份。
    #[must_use]
    pub fn attempt_id(&self) -> Option<&str> {
        self.attempt_id.as_deref()
    }

    /// 返回有符号预占 delta。
    #[must_use]
    pub const fn reservation_delta(&self) -> Money {
        self.reservation_delta
    }

    /// 返回可选 trade 身份。
    #[must_use]
    pub fn trade_id(&self) -> Option<&str> {
        self.trade_id.as_deref()
    }

    /// 返回可选原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<OrderReasonCode> {
        self.reason_code
    }

    /// 返回 correlation 身份。
    #[must_use]
    pub fn correlation_id(&self) -> &str {
        &self.correlation_id
    }

    /// 返回可选已提交快照哈希。
    #[must_use]
    pub fn snapshot_hash(&self) -> Option<&str> {
        self.snapshot_hash.as_deref()
    }
}
