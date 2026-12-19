//! 订单生命周期命令的不可变结果值。
//! 边界：状态、可选订单、原因和恢复证据必须一致配对，不执行命令。
//! 风险：恢复必需和拒绝语义不能被调用方误解释为成功。

use crate::error::error;
use crate::{OrderCommandStatus, OrderError, OrderErrorCode, OrderReasonCode, OrderV2};

/// 不可变生命周期-命令结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderResultV1 {
    status: OrderCommandStatus,
    order: Option<OrderV2>,
    reason_code: Option<OrderReasonCode>,
    recovery_evidence: Option<String>,
}

impl OrderResultV1 {
    /// 创建一个状态、订单和原因一致配对的结果。
    pub fn new(
        status: OrderCommandStatus,
        order: Option<OrderV2>,
        reason_code: Option<OrderReasonCode>,
        recovery_evidence: Option<String>,
    ) -> Result<Self, OrderError> {
        if matches!(
            status,
            OrderCommandStatus::Rejected | OrderCommandStatus::RecoveryRequired
        ) {
            if order.is_some() || reason_code.is_none() {
                return Err(error(
                    OrderErrorCode::InvalidStatus,
                    "failed order result requires only a reason",
                ));
            }
        } else if order.is_none() {
            return Err(error(
                OrderErrorCode::InvalidStatus,
                "successful order result requires an order",
            ));
        }
        if status == OrderCommandStatus::RecoveryRequired {
            if recovery_evidence
                .as_deref()
                .is_none_or(|value| value.trim().is_empty())
            {
                return Err(error(
                    OrderErrorCode::InvalidStatus,
                    "recovery-required result needs evidence",
                ));
            }
        } else if recovery_evidence.is_some() {
            return Err(error(
                OrderErrorCode::InvalidStatus,
                "recovery evidence is only valid for recovery-required",
            ));
        }
        Ok(Self {
            status,
            order,
            reason_code,
            recovery_evidence,
        })
    }

    /// 创建一个拒绝。
    #[must_use]
    pub fn rejected(reason: OrderReasonCode) -> Self {
        Self {
            status: OrderCommandStatus::Rejected,
            order: None,
            reason_code: Some(reason),
            recovery_evidence: None,
        }
    }

    /// 返回命令状态。
    #[must_use]
    pub const fn status(&self) -> OrderCommandStatus {
        self.status
    }

    /// 返回可选已提交订单。
    #[must_use]
    pub const fn order(&self) -> Option<&OrderV2> {
        self.order.as_ref()
    }

    /// 返回可选原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<OrderReasonCode> {
        self.reason_code
    }

    /// 返回可选进程内恢复证据。
    #[must_use]
    pub fn recovery_evidence(&self) -> Option<&str> {
        self.recovery_evidence.as_deref()
    }
}

/// OCO 两条互斥腿的原子提交结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OcoPairResultV1 {
    status: OrderCommandStatus,
    orders: Vec<OrderV2>,
    reason_code: Option<OrderReasonCode>,
}

impl OcoPairResultV1 {
    /// 创建一条 OCO 双订单结果。
    pub fn new(
        status: OrderCommandStatus,
        orders: Vec<OrderV2>,
        reason_code: Option<OrderReasonCode>,
    ) -> Result<Self, OrderError> {
        match status {
            OrderCommandStatus::Accepted | OrderCommandStatus::Replayed
                if orders.len() == 2 && reason_code.is_none() => {}
            OrderCommandStatus::Rejected if orders.is_empty() && reason_code.is_some() => {}
            _ => {
                return Err(error(
                    OrderErrorCode::InvalidStatus,
                    "OCO 双订单结果状态与载荷不一致",
                ));
            }
        }
        Ok(Self {
            status,
            orders,
            reason_code,
        })
    }

    /// 返回命令状态。
    #[must_use]
    pub const fn status(&self) -> OrderCommandStatus {
        self.status
    }

    /// 返回两条已提交订单。
    #[must_use]
    pub fn orders(&self) -> &[OrderV2] {
        &self.orders
    }

    /// 返回第一条已提交订单。
    #[must_use]
    pub fn left(&self) -> Option<&OrderV2> {
        self.orders.first()
    }

    /// 返回第二条已提交订单。
    #[must_use]
    pub fn right(&self) -> Option<&OrderV2> {
        self.orders.get(1)
    }

    /// 返回拒绝原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<OrderReasonCode> {
        self.reason_code
    }
}

/// 一个账户 GTD 到期扫描的原子结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AdvancedExpirySweepResultV1 {
    status: OrderCommandStatus,
    expired_orders: Vec<OrderV2>,
    reason_code: Option<OrderReasonCode>,
}

impl AdvancedExpirySweepResultV1 {
    /// 创建一条到期扫描结果。
    pub fn new(
        status: OrderCommandStatus,
        expired_orders: Vec<OrderV2>,
        reason_code: Option<OrderReasonCode>,
    ) -> Result<Self, OrderError> {
        match status {
            OrderCommandStatus::Expired if !expired_orders.is_empty() && reason_code.is_none() => {}
            OrderCommandStatus::Replayed if expired_orders.is_empty() && reason_code.is_none() => {}
            OrderCommandStatus::Rejected if expired_orders.is_empty() && reason_code.is_some() => {}
            _ => {
                return Err(error(
                    OrderErrorCode::InvalidStatus,
                    "到期扫描结果状态与载荷不一致",
                ));
            }
        }
        Ok(Self {
            status,
            expired_orders,
            reason_code,
        })
    }

    /// 返回命令状态。
    #[must_use]
    pub const fn status(&self) -> OrderCommandStatus {
        self.status
    }

    /// 返回本次原子到期的订单。
    #[must_use]
    pub fn expired_orders(&self) -> &[OrderV2] {
        &self.expired_orders
    }

    /// 返回拒绝原因。
    #[must_use]
    pub const fn reason_code(&self) -> Option<OrderReasonCode> {
        self.reason_code
    }
}
