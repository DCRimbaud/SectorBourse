//! 玩家涨跌配色配置的规范化解析。
//!
//! 职责：把 AUTO、国际市场绿涨红跌、中国市场红涨绿跌及历史别名归一化为稳定枚举。
//! 边界：只影响颜色约定，不改变价格符号、排序、风险或业务哈希；未知值确定性回退国际市场。

/// 玩家可选的涨跌配色约定。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceDirectionColorConventionV1 {
    /// 根据已解析 UI 区域自动选择。
    Auto,
    /// 绿涨红跌。
    International,
    /// 红涨绿跌。
    Chinese,
}

impl PriceDirectionColorConventionV1 {
    /// 返回稳定枚举名。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Auto => "AUTO",
            Self::International => "INTERNATIONAL",
            Self::Chinese => "CHINESE",
        }
    }

    /// 解析配置字符串；缺失、空值和未知值按既定策略回退。
    #[must_use]
    pub fn from_setting(value: Option<&str>) -> Self {
        Self::parse_setting_with_validity(value).0
    }

    /// 解析配置字符串并返回是否命中已登记别名。
    #[must_use]
    pub fn parse_setting_with_validity(value: Option<&str>) -> (Self, bool) {
        let Some(value) = value else {
            return (Self::International, false);
        };
        let normalized = value.trim().to_ascii_lowercase().replace('_', "-");
        if normalized == "auto" {
            return (Self::Auto, true);
        }
        if normalized.is_empty() {
            return (Self::Auto, false);
        }
        match normalized.as_str() {
            "international" | "green-up-red-down" | "greenupreddown" => (Self::International, true),
            "chinese" | "red-up-green-down" | "redupgreendown" => (Self::Chinese, true),
            _ => (Self::International, false),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::PriceDirectionColorConventionV1;

    #[test]
    fn parses_auto_international_and_chinese_with_aliases() {
        assert_eq!(
            PriceDirectionColorConventionV1::from_setting(Some("auto")),
            PriceDirectionColorConventionV1::Auto
        );
        assert_eq!(
            PriceDirectionColorConventionV1::from_setting(Some("green-up-red-down")),
            PriceDirectionColorConventionV1::International
        );
        assert_eq!(
            PriceDirectionColorConventionV1::from_setting(Some("red_up_green_down")),
            PriceDirectionColorConventionV1::Chinese
        );
        assert_eq!(
            PriceDirectionColorConventionV1::from_setting(Some("redUpGreenDown")),
            PriceDirectionColorConventionV1::Chinese
        );
    }

    #[test]
    fn missing_empty_and_unknown_values_follow_stable_defaults() {
        assert_eq!(
            PriceDirectionColorConventionV1::from_setting(None),
            PriceDirectionColorConventionV1::International
        );
        assert_eq!(
            PriceDirectionColorConventionV1::from_setting(Some("  ")),
            PriceDirectionColorConventionV1::Auto
        );
        assert_eq!(
            PriceDirectionColorConventionV1::from_setting(Some("unexpected")),
            PriceDirectionColorConventionV1::International
        );
    }
}
