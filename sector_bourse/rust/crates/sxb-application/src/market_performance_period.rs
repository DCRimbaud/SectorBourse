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
    /// 三年。
    ThreeYear,
    /// 开局至今；不设固定回看窗口，取该市场最早保留的已提交样本。
    SinceStart,
}

impl MarketPerformancePeriodV1 {
    /// 返回相对当前已提交交易日向前回看的自然日窗口。
    ///
    /// `SinceStart` 没有固定的天数上限，因此返回 `None`；调用方必须走“最早已提交样本”
    /// 查询，不能伪造一个足够大的天数再依赖样本分页上限。
    #[must_use]
    pub const fn lookback_days(self) -> Option<i64> {
        match self {
            Self::Week => Some(7),
            Self::Month => Some(30),
            Self::Quarter => Some(90),
            Self::HalfYear => Some(180),
            Self::Year => Some(365),
            Self::ThreeYear => Some(1095),
            Self::SinceStart => None,
        }
    }

    /// 返回当前周期读取 committed 历史所需的最小样本预算。
    ///
    /// 该值只描述“每个交易日至少一个样本”时的最小参考预算，不是持久化裁剪上限；
    /// 多 tick 日和更长历史由结构化历史查询直接定位，`SinceStart` 则返回 `None`。
    #[must_use]
    pub const fn history_sample_limit(self) -> Option<i64> {
        match self {
            Self::Week => Some(14),
            Self::Month => Some(31),
            Self::Quarter => Some(91),
            Self::HalfYear => Some(181),
            Self::Year => Some(366),
            Self::ThreeYear => Some(1096),
            Self::SinceStart => None,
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
        "THREE_YEAR" => Some(MarketPerformancePeriodV1::ThreeYear),
        "SINCE_START" => Some(MarketPerformancePeriodV1::SinceStart),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::parse_market_performance_period;

    #[test]
    fn maps_each_ui_period_to_stable_lookback_and_history_sample_budget() {
        let expected = [
            ("WEEK", Some(7), Some(14)),
            ("MONTH", Some(30), Some(31)),
            ("QUARTER", Some(90), Some(91)),
            ("HALF_YEAR", Some(180), Some(181)),
            ("YEAR", Some(365), Some(366)),
            ("THREE_YEAR", Some(1095), Some(1096)),
            ("SINCE_START", None, None),
        ];
        for (name, lookback_days, limit) in expected {
            let period = parse_market_performance_period(name).expect("known period");
            assert_eq!(period.lookback_days(), lookback_days);
            assert_eq!(period.history_sample_limit(), limit);
            if let (Some(lookback_days), Some(limit)) = (lookback_days, limit) {
                assert!(lookback_days < limit);
            }
        }
        assert_eq!(parse_market_performance_period("OTHER"), None);
    }
}
