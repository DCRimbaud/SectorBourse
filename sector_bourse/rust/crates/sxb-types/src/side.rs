//! 订单和市场组件共享的现金买卖方向。
//! 边界：只提供 BUY/SELL 值及持久化名称，不包含执行语义。
//! 风险：枚举名称必须与共享序列化 fixture 一致。

/// 订单和市场组件共享的现金执行方向。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum OrderSide {
    /// 使用现金买入。
    Buy,
    /// 卖出已持有库存。
    Sell,
}

impl OrderSide {
    /// 返回持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Buy => "BUY",
            Self::Sell => "SELL",
        }
    }

    /// 按精确持久化名称解析方向。
    #[must_use]
    pub fn from_persisted_name(value: &str) -> Option<Self> {
        match value {
            "BUY" => Some(Self::Buy),
            "SELL" => Some(Self::Sell),
            _ => None,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::OrderSide;

    #[test]
    fn persisted_names_round_trip() {
        for side in [OrderSide::Buy, OrderSide::Sell] {
            assert_eq!(
                OrderSide::from_persisted_name(side.persisted_name()),
                Some(side)
            );
        }
    }
}
