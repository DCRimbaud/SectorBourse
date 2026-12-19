//! 玩家交易终端显示配置策略。
//!
//! 职责：把缺失或越界的显示配置归一到固定的玩家呈现默认值。
//! 边界：只影响 UI 呈现、日志和初始工作区，不修改账本、订单、风险或存档。

use crate::price_direction_color_convention::PriceDirectionColorConventionV1;

const DEFAULT_ABBREVIATE_LARGE_CREDIT_AMOUNTS: bool = true;
const DEFAULT_VISIBLE_ORDER_LIMIT: i64 = 5;
const MIN_VISIBLE_ORDER_LIMIT: i64 = 1;
const MAX_VISIBLE_ORDER_LIMIT: i64 = 100;
const DEFAULT_VISIBLE_FILL_LIMIT: i64 = 5;
const MIN_VISIBLE_FILL_LIMIT: i64 = 1;
const MAX_VISIBLE_FILL_LIMIT: i64 = 100;
const DEFAULT_VISIBLE_MARKET_LIMIT: i64 = 8;
const MIN_VISIBLE_MARKET_LIMIT: i64 = 1;
const MAX_VISIBLE_MARKET_LIMIT: i64 = 64;
const DEFAULT_VISIBLE_INDUSTRY_LIMIT: i64 = 16;
const MIN_VISIBLE_INDUSTRY_LIMIT: i64 = 1;
const MAX_VISIBLE_INDUSTRY_LIMIT: i64 = 128;
const DEFAULT_INDUSTRY_NAMES_PER_MARKET_LIMIT: i64 = 4;
const MIN_INDUSTRY_NAMES_PER_MARKET_LIMIT: i64 = 1;
const MAX_INDUSTRY_NAMES_PER_MARKET_LIMIT: i64 = 32;
const DEFAULT_SHOW_ECONOMY_PREVIEW: bool = true;
const DEFAULT_SHOW_PARTICIPANT_ATTRIBUTION: bool = true;
const DEFAULT_SHOW_DIAGNOSTICS_WORKSPACE: bool = true;
const DEFAULT_UI_LOGGING_ENABLED: bool = true;
const DEFAULT_UI_LOGGING_DETAILED: bool = false;
const DEFAULT_REDUCE_MOTION: bool = false;

/// 终端一级工作区的稳定标识。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminalWorkspaceV1 {
    /// 市场与账户总览；进入导航时折叠到行情工作区。
    Overview,
    /// 市场目录。
    Markets,
    /// 行情工作区。
    Instrument,
    /// 订单工作区。
    Orders,
    /// 账户工作区。
    Account,
    /// 公司与研究工作区。
    CompanyResearch,
    /// 只读诊断工作区。
    Diagnostics,
}

impl TerminalWorkspaceV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Overview => "overview",
            Self::Markets => "markets",
            Self::Instrument => "instrument",
            Self::Orders => "orders",
            Self::Account => "account",
            Self::CompanyResearch => "company_research",
            Self::Diagnostics => "diagnostics",
        }
    }

    fn parse(value: &str) -> Option<Self> {
        match value.trim().to_ascii_lowercase().as_str() {
            "overview" => Some(Self::Overview),
            "markets" => Some(Self::Markets),
            "instrument" => Some(Self::Instrument),
            "orders" => Some(Self::Orders),
            "account" => Some(Self::Account),
            "company_research" => Some(Self::CompanyResearch),
            "diagnostics" => Some(Self::Diagnostics),
            _ => None,
        }
    }

    fn canonical_for_navigation(self) -> Self {
        if self == Self::Overview {
            Self::Instrument
        } else {
            self
        }
    }
}

/// 显示配置回退的稳定诊断码。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminalDisplaySettingsWarningV1 {
    /// 活动订单可见行数越界。
    InvalidVisibleOrderLimit,
    /// 近期成交可见行数越界。
    InvalidVisibleFillLimit,
    /// 市场列表可见行数越界。
    InvalidVisibleMarketLimit,
    /// 单行行业标识数越界。
    InvalidVisibleIndustryLimit,
    /// 单市场行业名称数越界。
    InvalidIndustryNamesPerMarketLimit,
    /// 涨跌配色值未命中已登记别名。
    InvalidDirectionColorConvention,
    /// 初始工作区不是已知稳定标识。
    InvalidInitialWorkspace,
    /// 隐藏诊断页时请求从诊断页启动，已回到行情页。
    HiddenDiagnosticsWorkspace,
}

impl TerminalDisplaySettingsWarningV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::InvalidVisibleOrderLimit => "INVALID_VISIBLE_ORDER_LIMIT",
            Self::InvalidVisibleFillLimit => "INVALID_VISIBLE_FILL_LIMIT",
            Self::InvalidVisibleMarketLimit => "INVALID_VISIBLE_MARKET_LIMIT",
            Self::InvalidVisibleIndustryLimit => "INVALID_VISIBLE_INDUSTRY_LIMIT",
            Self::InvalidIndustryNamesPerMarketLimit => "INVALID_INDUSTRY_NAMES_PER_MARKET_LIMIT",
            Self::InvalidDirectionColorConvention => "INVALID_DIRECTION_COLOR_CONVENTION",
            Self::InvalidInitialWorkspace => "INVALID_INITIAL_WORKSPACE",
            Self::HiddenDiagnosticsWorkspace => "HIDDEN_DIAGNOSTICS_WORKSPACE",
        }
    }
}

/// 从配置源提取的原始显示字段；缺失和类型错误均表示为 `None`。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct TerminalDisplaySettingsInputV1 {
    /// 大额信用点缩写开关。
    pub abbreviate_large_credit_amounts: Option<bool>,
    /// 原始涨跌配色配置值。
    pub direction_color_convention: Option<String>,
    /// 活动订单可见行数。
    pub visible_order_limit: Option<i64>,
    /// 近期成交可见行数。
    pub visible_fill_limit: Option<i64>,
    /// 市场列表可见行数。
    pub visible_market_limit: Option<i64>,
    /// 单行行业标识数。
    pub visible_industry_limit: Option<i64>,
    /// 单市场行业名称数。
    pub industry_names_per_market_limit: Option<i64>,
    /// 经济预览开关。
    pub show_economy_preview: Option<bool>,
    /// NPC 参与者归因开关。
    pub show_participant_attribution: Option<bool>,
    /// 诊断工作区可见性。
    pub show_diagnostics_workspace: Option<bool>,
    /// 原始初始工作区配置值。
    pub initial_workspace: Option<String>,
    /// UI 日志总开关。
    pub ui_logging_enabled: Option<bool>,
    /// UI 详细日志开关。
    pub ui_logging_detailed: Option<bool>,
    /// 开发者模式开关。
    pub developer_mode: Option<bool>,
    /// 减少动效开关。
    pub reduce_motion: Option<bool>,
}

/// 已归一且可供 UI 构造的显示设置。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminalDisplaySettingsV1 {
    /// 大额信用点缩写开关。
    pub abbreviate_large_credit_amounts: bool,
    /// 涨跌配色约定稳定枚举名。
    pub direction_color_convention: PriceDirectionColorConventionV1,
    /// 活动订单可见行数。
    pub visible_order_limit: i64,
    /// 近期成交可见行数。
    pub visible_fill_limit: i64,
    /// 市场列表可见行数。
    pub visible_market_limit: i64,
    /// 单行行业标识数。
    pub visible_industry_limit: i64,
    /// 单市场行业名称数。
    pub industry_names_per_market_limit: i64,
    /// 经济预览开关。
    pub show_economy_preview: bool,
    /// NPC 参与者归因开关。
    pub show_participant_attribution: bool,
    /// 诊断工作区可见性。
    pub show_diagnostics_workspace: bool,
    /// 规范初始工作区。
    pub initial_workspace: TerminalWorkspaceV1,
    /// UI 日志总开关。
    pub ui_logging_enabled: bool,
    /// 受总开关约束的详细日志/开发者模式状态。
    pub ui_logging_detailed: bool,
    /// 减少动效开关。
    pub reduce_motion: bool,
}

/// 归一结果及逐项回退诊断。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminalDisplaySettingsResolutionV1 {
    /// 已归一显示设置。
    pub settings: TerminalDisplaySettingsV1,
    /// 本次发生的回退诊断。
    pub warnings: Vec<TerminalDisplaySettingsWarningV1>,
}

/// 归一终端显示设置；越界项逐项回退并记录稳定诊断码。
#[must_use]
pub fn resolve_terminal_display_settings(
    input: &TerminalDisplaySettingsInputV1,
) -> TerminalDisplaySettingsResolutionV1 {
    let mut warnings = Vec::new();
    let direction = match input.direction_color_convention.as_deref() {
        None => PriceDirectionColorConventionV1::Chinese,
        Some(value) => {
            let (parsed, recognized) =
                PriceDirectionColorConventionV1::parse_setting_with_validity(Some(value));
            if !recognized {
                warnings.push(TerminalDisplaySettingsWarningV1::InvalidDirectionColorConvention);
            }
            parsed
        }
    };
    let visible_order_limit = bounded(
        input.visible_order_limit,
        DEFAULT_VISIBLE_ORDER_LIMIT,
        MIN_VISIBLE_ORDER_LIMIT,
        MAX_VISIBLE_ORDER_LIMIT,
        TerminalDisplaySettingsWarningV1::InvalidVisibleOrderLimit,
        &mut warnings,
    );
    let visible_fill_limit = bounded(
        input.visible_fill_limit,
        DEFAULT_VISIBLE_FILL_LIMIT,
        MIN_VISIBLE_FILL_LIMIT,
        MAX_VISIBLE_FILL_LIMIT,
        TerminalDisplaySettingsWarningV1::InvalidVisibleFillLimit,
        &mut warnings,
    );
    let visible_market_limit = bounded(
        input.visible_market_limit,
        DEFAULT_VISIBLE_MARKET_LIMIT,
        MIN_VISIBLE_MARKET_LIMIT,
        MAX_VISIBLE_MARKET_LIMIT,
        TerminalDisplaySettingsWarningV1::InvalidVisibleMarketLimit,
        &mut warnings,
    );
    let visible_industry_limit = bounded(
        input.visible_industry_limit,
        DEFAULT_VISIBLE_INDUSTRY_LIMIT,
        MIN_VISIBLE_INDUSTRY_LIMIT,
        MAX_VISIBLE_INDUSTRY_LIMIT,
        TerminalDisplaySettingsWarningV1::InvalidVisibleIndustryLimit,
        &mut warnings,
    );
    let industry_names_per_market_limit = bounded(
        input.industry_names_per_market_limit,
        DEFAULT_INDUSTRY_NAMES_PER_MARKET_LIMIT,
        MIN_INDUSTRY_NAMES_PER_MARKET_LIMIT,
        MAX_INDUSTRY_NAMES_PER_MARKET_LIMIT,
        TerminalDisplaySettingsWarningV1::InvalidIndustryNamesPerMarketLimit,
        &mut warnings,
    );
    let show_diagnostics_workspace = input
        .show_diagnostics_workspace
        .unwrap_or(DEFAULT_SHOW_DIAGNOSTICS_WORKSPACE);
    let mut initial_workspace = match input.initial_workspace.as_deref() {
        None => TerminalWorkspaceV1::Instrument,
        Some(value) => match TerminalWorkspaceV1::parse(value) {
            Some(parsed) => parsed.canonical_for_navigation(),
            None => {
                warnings.push(TerminalDisplaySettingsWarningV1::InvalidInitialWorkspace);
                TerminalWorkspaceV1::Instrument
            }
        },
    };
    if !show_diagnostics_workspace && initial_workspace == TerminalWorkspaceV1::Diagnostics {
        warnings.push(TerminalDisplaySettingsWarningV1::HiddenDiagnosticsWorkspace);
        initial_workspace = TerminalWorkspaceV1::Instrument;
    }
    let ui_logging_enabled = input
        .ui_logging_enabled
        .unwrap_or(DEFAULT_UI_LOGGING_ENABLED);
    let developer_mode = input.developer_mode.unwrap_or(false);
    let ui_logging_detailed = ui_logging_enabled
        && (input
            .ui_logging_detailed
            .unwrap_or(DEFAULT_UI_LOGGING_DETAILED)
            || developer_mode);

    TerminalDisplaySettingsResolutionV1 {
        settings: TerminalDisplaySettingsV1 {
            abbreviate_large_credit_amounts: input
                .abbreviate_large_credit_amounts
                .unwrap_or(DEFAULT_ABBREVIATE_LARGE_CREDIT_AMOUNTS),
            direction_color_convention: direction,
            visible_order_limit,
            visible_fill_limit,
            visible_market_limit,
            visible_industry_limit,
            industry_names_per_market_limit,
            show_economy_preview: input
                .show_economy_preview
                .unwrap_or(DEFAULT_SHOW_ECONOMY_PREVIEW),
            show_participant_attribution: input
                .show_participant_attribution
                .unwrap_or(DEFAULT_SHOW_PARTICIPANT_ATTRIBUTION),
            show_diagnostics_workspace,
            initial_workspace,
            ui_logging_enabled,
            ui_logging_detailed,
            reduce_motion: input.reduce_motion.unwrap_or(DEFAULT_REDUCE_MOTION),
        },
        warnings,
    }
}

fn bounded(
    value: Option<i64>,
    fallback: i64,
    minimum: i64,
    maximum: i64,
    warning: TerminalDisplaySettingsWarningV1,
    warnings: &mut Vec<TerminalDisplaySettingsWarningV1>,
) -> i64 {
    let Some(configured) = value else {
        return fallback;
    };
    if (minimum..=maximum).contains(&configured) {
        configured
    } else {
        warnings.push(warning);
        fallback
    }
}

#[cfg(test)]
mod tests {
    use super::{
        resolve_terminal_display_settings, TerminalDisplaySettingsInputV1,
        TerminalDisplaySettingsWarningV1, TerminalWorkspaceV1,
    };
    use crate::price_direction_color_convention::PriceDirectionColorConventionV1;

    #[test]
    fn defaults_match_player_settings() {
        let resolved =
            resolve_terminal_display_settings(&TerminalDisplaySettingsInputV1::default());
        assert!(resolved.warnings.is_empty());
        assert!(resolved.settings.abbreviate_large_credit_amounts);
        assert_eq!(
            resolved.settings.direction_color_convention,
            PriceDirectionColorConventionV1::Chinese
        );
        assert_eq!(resolved.settings.visible_order_limit, 5);
        assert_eq!(resolved.settings.visible_market_limit, 8);
        assert_eq!(resolved.settings.industry_names_per_market_limit, 4);
        assert_eq!(
            resolved.settings.initial_workspace,
            TerminalWorkspaceV1::Instrument
        );
        assert!(resolved.settings.ui_logging_enabled);
        assert!(!resolved.settings.ui_logging_detailed);
    }

    #[test]
    fn applies_valid_values_aliases_and_workspace_canonicalization() {
        let resolved = resolve_terminal_display_settings(&TerminalDisplaySettingsInputV1 {
            direction_color_convention: Some("red_up_green_down".to_owned()),
            visible_order_limit: Some(12),
            visible_fill_limit: Some(14),
            visible_market_limit: Some(20),
            visible_industry_limit: Some(40),
            industry_names_per_market_limit: Some(6),
            initial_workspace: Some(" OVERVIEW ".to_owned()),
            show_participant_attribution: Some(false),
            reduce_motion: Some(true),
            ..TerminalDisplaySettingsInputV1::default()
        });
        assert!(resolved.warnings.is_empty());
        assert_eq!(
            resolved.settings.direction_color_convention,
            PriceDirectionColorConventionV1::Chinese
        );
        assert_eq!(resolved.settings.visible_order_limit, 12);
        assert_eq!(resolved.settings.visible_fill_limit, 14);
        assert_eq!(resolved.settings.visible_market_limit, 20);
        assert_eq!(resolved.settings.visible_industry_limit, 40);
        assert_eq!(resolved.settings.industry_names_per_market_limit, 6);
        assert_eq!(
            resolved.settings.initial_workspace,
            TerminalWorkspaceV1::Instrument
        );
        assert!(!resolved.settings.show_participant_attribution);
        assert!(resolved.settings.reduce_motion);
    }

    #[test]
    fn invalid_values_fall_back_individually_with_warnings() {
        let resolved = resolve_terminal_display_settings(&TerminalDisplaySettingsInputV1 {
            direction_color_convention: Some("unexpected".to_owned()),
            visible_order_limit: Some(0),
            visible_fill_limit: Some(101),
            visible_market_limit: Some(65),
            visible_industry_limit: Some(129),
            industry_names_per_market_limit: Some(33),
            initial_workspace: Some("missing".to_owned()),
            ..TerminalDisplaySettingsInputV1::default()
        });
        assert_eq!(
            resolved.settings.direction_color_convention,
            PriceDirectionColorConventionV1::International
        );
        assert_eq!(resolved.settings.visible_order_limit, 5);
        assert_eq!(resolved.settings.visible_fill_limit, 5);
        assert_eq!(resolved.settings.visible_market_limit, 8);
        assert_eq!(resolved.settings.visible_industry_limit, 16);
        assert_eq!(resolved.settings.industry_names_per_market_limit, 4);
        assert_eq!(
            resolved.settings.initial_workspace,
            TerminalWorkspaceV1::Instrument
        );
        assert_eq!(resolved.warnings.len(), 7);
        assert!(resolved
            .warnings
            .contains(&TerminalDisplaySettingsWarningV1::InvalidDirectionColorConvention));
        assert!(resolved
            .warnings
            .contains(&TerminalDisplaySettingsWarningV1::InvalidInitialWorkspace));
    }

    #[test]
    fn hidden_diagnostics_workspace_falls_back_and_developer_logging_is_gated() {
        let resolved = resolve_terminal_display_settings(&TerminalDisplaySettingsInputV1 {
            show_diagnostics_workspace: Some(false),
            initial_workspace: Some("diagnostics".to_owned()),
            ui_logging_enabled: Some(false),
            developer_mode: Some(true),
            ..TerminalDisplaySettingsInputV1::default()
        });
        assert_eq!(
            resolved.settings.initial_workspace,
            TerminalWorkspaceV1::Instrument
        );
        assert!(!resolved.settings.ui_logging_enabled);
        assert!(!resolved.settings.ui_logging_detailed);
        assert!(resolved
            .warnings
            .contains(&TerminalDisplaySettingsWarningV1::HiddenDiagnosticsWorkspace));
    }
}
