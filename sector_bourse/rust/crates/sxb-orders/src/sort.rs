//! 不可变确定性订单 sort 键。

use crate::text::{require_identifier, require_non_negative_i64};
use crate::{OrderError, OrderRiskPriority};
use sxb_types::Price;

/// 不可变确定性 ordering 键用于执行 planning。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderSortKeyV1 {
    risk_priority: OrderRiskPriority,
    price_priority: Price,
    created_moment: u64,
    sequence_no: u64,
    order_id: String,
}

impl OrderSortKeyV1 {
    /// 创建一个完整地已校验 sort 键。
    pub fn new(
        risk_priority: OrderRiskPriority,
        price_priority: Price,
        created_moment: u64,
        sequence_no: u64,
        order_id: String,
    ) -> Result<Self, OrderError> {
        Ok(Self {
            risk_priority,
            price_priority,
            created_moment: require_non_negative_i64(created_moment, "createdMoment")?,
            sequence_no: require_non_negative_i64(sequence_no, "sequenceNo")?,
            order_id: require_identifier(order_id, "orderId", 128)?,
        })
    }

    /// 返回风险 priority。
    #[must_use]
    pub const fn risk_priority(&self) -> OrderRiskPriority {
        self.risk_priority
    }

    /// 返回价格 priority。
    #[must_use]
    pub const fn price_priority(&self) -> Price {
        self.price_priority
    }

    /// 返回创建 tick。
    #[must_use]
    pub const fn created_moment(&self) -> u64 {
        self.created_moment
    }

    /// 返回账户序列。
    #[must_use]
    pub const fn sequence_no(&self) -> u64 {
        self.sequence_no
    }

    /// 返回订单身份。
    #[must_use]
    pub fn order_id(&self) -> &str {
        &self.order_id
    }
}
