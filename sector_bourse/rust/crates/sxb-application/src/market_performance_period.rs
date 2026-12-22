//! 行情周期回看窗口与历史样本预算。
//!
//! 职责：把 UI 行情观察周期映射为参考价回看天数与加载 committed 价格历史所需的最小样本预算。
//! 边界：只投影周期参数，不读取市场、价格、账户、订单或持久化状态。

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
    /// 返回相对当前已提交交易日向前回看的自然日窗口。
    #[must_use]
    pub const fn lookback_days(self) -> i64 {
        match self {
            Self::Week => 7,
            Self::Month => 30,
            Self::Quarter => 90,
            Self::HalfYear => 180,
            Self::Year => 365,
        }
    }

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
    fn maps_each_ui_period_to_stable_lookback_and_history_sample_budget() {
        let expected = [
            ("WEEK", 7, 14),
            ("MONTH", 30, 31),
            ("QUARTER", 90, 91),
            ("HALF_YEAR", 180, 181),
            ("YEAR", 365, 366),
        ];
        for (name, lookback_days, limit) in expected {
            let period = parse_market_performance_period(name).expect("known period");
            assert_eq!(period.lookback_days(), lookback_days);
            assert_eq!(period.history_sample_limit(), limit);
            assert!(period.lookback_days() < period.history_sample_limit());
        }
        assert_eq!(parse_market_performance_period("OTHER"), None);
    }
}
