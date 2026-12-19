//! 行情周期历史样本预算。
//!
//! 职责：把 UI 行情观察周期映射为加载 committed 价格历史所需的最小样本预算。
//! 边界：只计算读取预算，不读取市场、价格、账户、订单或持久化状态。

/// 行情表可切换的收益观察周期。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarketPerformancePeriodV1 {
    /// 一周。
    Week,
    /// 一月。
    Month,
    /// 一季。
    Quarter,
    /// 半年。
    HalfYear,
    /// 一年。
    Year,
}

impl MarketPerformancePeriodV1 {
    /// 返回当前周期读取 committed 历史所需的最小样本预算。
    #[must_use]
    pub const fn history_sample_limit(self) -> i64 {
        match self {
            Self::Week => 14,
            Self::Month => 31,
            Self::Quarter => 91,
            Self::HalfYear => 181,
            Self::Year => 366,
        }
    }
}

/// 从稳定枚举名解析行情周期。
#[must_use]
pub fn parse_market_performance_period(period: &str) -> Option<MarketPerformancePeriodV1> {
    match period {
        "WEEK" => Some(MarketPerformancePeriodV1::Week),
        "MONTH" => Some(MarketPerformancePeriodV1::Month),
        "QUARTER" => Some(MarketPerformancePeriodV1::Quarter),
        "HALF_YEAR" => Some(MarketPerformancePeriodV1::HalfYear),
        "YEAR" => Some(MarketPerformancePeriodV1::Year),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::parse_market_performance_period;

    #[test]
    fn maps_each_ui_period_to_stable_history_sample_budget() {
        let expected = [
            ("WEEK", 14),
            ("MONTH", 31),
            ("QUARTER", 91),
            ("HALF_YEAR", 181),
            ("YEAR", 366),
        ];
        for (name, limit) in expected {
            assert_eq!(
                parse_market_performance_period(name).map(|period| period.history_sample_limit()),
                Some(limit)
            );
        }
        assert_eq!(parse_market_performance_period("OTHER"), None);
    }
}
