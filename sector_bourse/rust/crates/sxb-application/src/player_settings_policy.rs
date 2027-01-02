//! 玩家可见运行时配置的默认值、范围校验和冻结策略。
//!
//! 职责：把原始配置输入归一为市场、公司、订单、产业指数、终端交易和商品合约策略。
//! 边界：不读取文件、游戏 API、JNI、UI 或持久化；非法字段逐项回退并返回稳定警告码。

use crate::economy_company_projection::{
    canonicalize_economy_company_projection_policy, EconomyCompanyProjectionPolicyFactV1,
    EconomyCompanyProjectionPolicyV1, EconomyIndustryKindV1,
};
use crate::economy_sector_classifier::EconomySectorRoleV1;
use crate::npc_equity_bootstrap_valuation::{
    NpcEquityBootstrapValuationPolicyV1, DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
    DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS,
};
use std::collections::BTreeMap;
use sxb_canonical::CanonicalWriter;
use sxb_orders::OrderReservationPolicyV1;
use sxb_types::{
    Money, Price, RateBps, MAX_LEVERAGE_HALF_UNITS, MAX_QUANTITY_UNITS, MAX_WHOLE_CREDITS,
    MIN_LEVERAGE_HALF_UNITS, RATE_BPS_RATIO_DENOMINATOR,
};

const MARKET_DEFAULT_MULTI_INSTRUMENT_ENABLED: bool = true;
/// 默认市场范围偏好；`0` 表示返回全部合格公司，不构成业务硬上限。
const MARKET_DEFAULT_MAXIMUM_INSTRUMENT_COUNT: i64 = 100;
const MARKET_MINIMUM_INSTRUMENT_COUNT: i64 = 0;
/// 市场数量配置的协议表示上限，只约束可编码数值宽度，不是业务容量上限。
const MARKET_MAXIMUM_INSTRUMENT_COUNT_VALUE_LIMIT: i64 = u32::MAX as i64;
const MARKET_DEFAULT_TICKS_PER_DAY: i64 = 1;
const MARKET_MINIMUM_TICKS_PER_DAY: i64 = 1;
const MARKET_MAXIMUM_TICKS_PER_DAY: i64 = 4096;
const MARKET_DEFAULT_MAXIMUM_CATCH_UP_TICKS_PER_FRAME: i64 = 4;
const MARKET_MINIMUM_MAXIMUM_CATCH_UP_TICKS_PER_FRAME: i64 = 1;
const MARKET_MAXIMUM_MAXIMUM_CATCH_UP_TICKS_PER_FRAME: i64 = 32;
const MARKET_DEFAULT_BOARD_LOT_SIZE: i64 = 100;
const MARKET_MINIMUM_BOARD_LOT_SIZE: i64 = 1;
const MARKET_MAXIMUM_BOARD_LOT_SIZE: i64 = 1_000_000;

const COMPANY_PROJECTION_POLICY_VERSION: &str = "npc-equity-operating-company-starsector-v2";
const COMPANY_DEFAULT_PLAYER_OWNED: bool = true;
const COMPANY_DEFAULT_NON_FUNCTIONAL: bool = false;
const COMPANY_DEFAULT_BUILDING: bool = false;
const COMPANY_DEFAULT_UPGRADING: bool = false;
const COMPANY_DEFAULT_ROLES: [EconomySectorRoleV1; 7] = [
    EconomySectorRoleV1::Productive,
    EconomySectorRoleV1::Processing,
    EconomySectorRoleV1::Manufacturing,
    EconomySectorRoleV1::Logistics,
    EconomySectorRoleV1::Services,
    EconomySectorRoleV1::Research,
    EconomySectorRoleV1::Finance,
];
const COMPANY_DEFAULT_SHARES_OUTSTANDING_BILLIONS: f64 = 0.01;
const COMPANY_MINIMUM_SHARES_OUTSTANDING_BILLIONS: f64 = 0.000001;
const COMPANY_MAXIMUM_SHARES_OUTSTANDING_BILLIONS: f64 = 1_000.0;
const COMPANY_MINIMUM_SHARES_OUTSTANDING_UNITS: i64 = 1_000;
const COMPANY_MAXIMUM_SHARES_OUTSTANDING_UNITS: i64 = 1_000_000_000_000;
const COMPANY_DEFAULT_MINIMUM_MARKET_CAP_BILLIONS: f64 = 6.3;
const COMPANY_DEFAULT_MAXIMUM_MARKET_CAP_BILLIONS: f64 = 1_000_000.0;
const COMPANY_MINIMUM_MARKET_CAP_BILLIONS: f64 = 0.1;
const COMPANY_MAXIMUM_MARKET_CAP_BILLIONS: f64 = 1_000_000.0;
const COMPANY_DEFAULT_FALLBACK_PRICE_CREDITS: f64 = 1_000.0;
const COMPANY_MINIMUM_FALLBACK_PRICE_CREDITS: f64 = 0.0001;
const COMPANY_MAXIMUM_FALLBACK_PRICE_CREDITS: f64 = 100_000_000.0;
const COMPANY_DEFAULT_FALLBACK_PRICE_RAW: i64 = 10_000_000;

const ORDER_RESERVATION_POLICY_ID: &str = "starsector-reservation-v1";
const ORDER_CAPACITY_POLICY_ID: &str = "starsector-order-capacity-v1";
const ORDER_DEFAULT_PRICE_BUFFER_BPS: i64 = 10;
const ORDER_DEFAULT_IMPACT_BUFFER_BPS: i64 = 400;
const ORDER_DEFAULT_FEE_BPS: i64 = 10;
const ORDER_DEFAULT_MINIMUM_FEE_CREDITS: i64 = 1;
const ORDER_DEFAULT_MAXIMUM_ACTIVE_ORDERS: i64 = 20;
const ORDER_MINIMUM_MAXIMUM_ACTIVE_ORDERS: i64 = 1;
/// 活跃订单玩法策略的协议表示上限；`0` 仍为非法值。
const ORDER_MAXIMUM_ACTIVE_ORDERS_VALUE_LIMIT: i64 = u32::MAX as i64;

const INDEX_DEFAULT_COMPOSITE_ENABLED: bool = true;
const INDEX_DEFAULT_INDUSTRY_ENABLED: bool = true;
const INDEX_DEFAULT_FACTION_READ_ONLY_ENABLED: bool = true;
const INDEX_DEFAULT_MINIMUM_GROUP_COMPONENTS: i64 = 2;
const INDEX_MINIMUM_GROUP_COMPONENTS: i64 = 1;
const INDEX_MAXIMUM_GROUP_COMPONENTS: i64 = 32;
const INDEX_DEFAULT_MAXIMUM_INDUSTRY_INDICES: i64 = 12;
const INDEX_DEFAULT_MAXIMUM_FACTION_INDICES: i64 = 8;
const INDEX_MINIMUM_INDICES: i64 = 1;
const INDEX_MAXIMUM_INDICES: i64 = 32;

const TERMINAL_DEFAULT_WALLET_DEPOSIT_CREDITS: i64 = 1_000;
const TERMINAL_DEFAULT_WALLET_WITHDRAWAL_CREDITS: i64 = 1_000;
const TERMINAL_DEFAULT_PRIMARY_ORDER_QUANTITY: i64 = 100;
const TERMINAL_DEFAULT_SECONDARY_ORDER_QUANTITY: i64 = 1_000;
const TERMINAL_DEFAULT_MARGIN_LONG_ENABLED: bool = true;
const TERMINAL_DEFAULT_SHORT_SELLING_ENABLED: bool = true;
const TERMINAL_DEFAULT_MAXIMUM_LEVERAGE_HALF_UNITS: i64 =
    sxb_types::DEFAULT_MAXIMUM_LEVERAGE_HALF_UNITS;
const TERMINAL_DEFAULT_STOP_PERCENT_MINOR_UNITS: i64 = 5_000_000;
const TERMINAL_MAXIMUM_STOP_MINOR_UNITS: i64 = RATE_BPS_RATIO_DENOMINATOR;

const CONTRACT_DEFAULT_ENABLED: bool = true;
const CONTRACT_DEFAULT_CYCLE_GAME_DAYS: i64 = 30;
const CONTRACT_MINIMUM_CYCLE_GAME_DAYS: i64 = 7;
const CONTRACT_MAXIMUM_CYCLE_GAME_DAYS: i64 = 365;
const CONTRACT_DEFAULT_SETTLEMENT_WINDOW_GAME_DAYS: i64 = 2;
const CONTRACT_MINIMUM_SETTLEMENT_WINDOW_GAME_DAYS: i64 = 1;
const CONTRACT_MAXIMUM_SETTLEMENT_WINDOW_GAME_DAYS: i64 = 30;
const CONTRACT_DEFAULT_MULTIPLIER_UNITS: i64 = 100;
const CONTRACT_MINIMUM_MULTIPLIER_UNITS: i64 = 1;
const CONTRACT_MAXIMUM_MULTIPLIER_UNITS: i64 = 1_000_000;
const CONTRACT_POLICY_ID: &str = "commodity-contract-v1";
const CONTRACT_MARGIN_POLICY_ID: &str = "commodity-margin-v1";
/// 玩家公司名配置键到九个语义行业公司编号的映射。
///
/// 旧五宽类目录行已经退出正式目录，因此四个仍存在的宽类配置键需要同时作用到该宽类下的
/// 全部语义行业公司，避免设置继续指向已删除的公司编号而静默失效；`playerFrontier` 没有
/// 对应的九行业条目，保留输入解析但在解析策略中明确给出退役警告，不伪造新公司。
const PLAYER_CATALOG_OVERRIDE_KEYS: [(&str, &[&str]); 5] = [
    (
        "playerCivil",
        &[
            "company.v1.852892ba1e598f273237d8e550262ff5047bb6afc31c8daa41356e2e00207ab1",
            "company.v1.24641080df820b4fb4a8adcc1d12b7edc44a989e5909de6b6f0ed494ae5b0b01",
            "company.v1.595c4370287b21e9319b4714e8d1639a0f3bcceadc91d048cff75ffa8c4d48dc",
        ],
    ),
    (
        "playerResources",
        &[
            "company.v1.ffb53de6a0cafa526ba014cd7743abf63d867e8157d54473c075eefce0f9e171",
            "company.v1.89ed5842e9eb2d51ac1fc964b30340de0e04bae49f4efc721fc6d065d714873a",
            "company.v1.f837161c74acd21cc7ab10349160353d04f36777ed8438590f20b1998fd4df09",
        ],
    ),
    (
        "playerIndustry",
        &[
            "company.v1.346371f7ea5033aa6ce7667ea65c4ea533d8785abacbf20a7b7a54ce66d1d747",
            "company.v1.d773734af431357f5de6587a78422ff5b754cfc8467da3394e1cf246a52168cd",
        ],
    ),
    (
        "playerMedicalResearch",
        &["company.v1.705eb9550a2540d11dbd917f81759052f8ba30deca9eedb435692cf53a4b2cf0"],
    ),
    ("playerFrontier", &[]),
];

/// 市场运行时配置的原始可选字段；缺失或类型错误均表示为 `None`。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct MarketRuntimeSettingsInputV1 {
    /// 多标的市场总开关。
    pub multi_instrument_enabled: Option<bool>,
    /// 最大市场通道数；`0` 表示无业务上限，保留全部合格公司。
    pub maximum_instrument_count: Option<i64>,
    /// 每游戏日同步 tick 数。
    pub ticks_per_day: Option<i64>,
    /// 单帧最多追赶 tick 数。
    pub maximum_catch_up_ticks_per_frame: Option<i64>,
    /// 每手股票股数。
    pub board_lot_size: Option<i64>,
}

/// 已校验并回退的市场运行时设置策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketRuntimeSettingsPolicyV1 {
    /// 多标的市场总开关。
    pub multi_instrument_enabled: bool,
    /// 最大市场通道数；`0` 表示无业务上限，保留全部合格公司。
    pub maximum_instrument_count: i64,
    /// 是否要求所有市场通道共享同步时钟。
    pub synchronized_clock_required: bool,
    /// 是否允许动态注册市场通道。
    pub dynamic_instrument_registration_enabled: bool,
    /// 每游戏日同步 tick 数。
    pub ticks_per_day: i64,
    /// 单帧最多追赶 tick 数。
    pub maximum_catch_up_ticks_per_frame: i64,
    /// 每手股票股数。
    pub board_lot_size: i64,
}

/// 市场运行时设置解析结果及逐项回退警告。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketRuntimeSettingsResolutionV1 {
    /// 已归一的设置策略。
    pub policy: MarketRuntimeSettingsPolicyV1,
    /// 稳定回退警告码。
    pub warnings: Vec<&'static str>,
}

/// 公司设置解析的原始输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct CompanySettingsInputV1 {
    /// 是否纳入玩家拥有的市场。
    pub include_player_owned: Option<bool>,
    /// 是否纳入非功能性行业。
    pub include_non_functional: Option<bool>,
    /// 是否纳入建设中的行业。
    pub include_building: Option<bool>,
    /// 是否纳入升级中的行业。
    pub include_upgrading: Option<bool>,
    /// 是否显式提供 bootstrap 股本（以十亿股计）；该键存在时不再读取旧键。
    pub bootstrap_shares_outstanding_billions_present: bool,
    /// bootstrap 股本（以十亿股计）。
    pub bootstrap_shares_outstanding_billions: Option<f64>,
    /// 旧版 bootstrap 股本（以整股计）。
    pub bootstrap_shares_outstanding_units: Option<i64>,
    /// 模型 bootstrap 市值下限（以十亿信用点计）。
    pub bootstrap_minimum_market_cap_billions: Option<f64>,
    /// 模型 bootstrap 市值上限（以十亿信用点计）。
    pub bootstrap_maximum_market_cap_billions: Option<f64>,
    /// 无可用 mark 时的回退价格（以信用点计）。
    pub bootstrap_fallback_price_credits: Option<f64>,
}

/// 公司设置解析后的全部不可变策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanySettingsPolicyV1 {
    /// 公司投影资格策略。
    pub projection_policy: EconomyCompanyProjectionPolicyV1,
    /// bootstrap 发行股本。
    pub bootstrap_shares_outstanding_units: i64,
    /// bootstrap 估值政策。
    pub valuation_policy: NpcEquityBootstrapValuationPolicyV1,
    /// 无 mark 时的正数回退价格。
    pub bootstrap_fallback_price: Price,
    /// 稳定回退警告码。
    pub warnings: Vec<&'static str>,
}

/// 订单设置解析的原始输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct OrderSettingsInputV1 {
    /// 每账户最大活跃订单数。
    pub maximum_active_orders_per_account: Option<i64>,
}

/// 订单设置解析后的预占和容量策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderSettingsPolicyV1 {
    /// 固定保守现金预占策略。
    pub reservation_policy: OrderReservationPolicyV1,
    /// 活动订单容量策略标识。
    pub capacity_policy_id: &'static str,
    /// 每账户最大活跃订单数。
    pub maximum_active_orders_per_account: i64,
    /// 稳定回退警告码。
    pub warnings: Vec<&'static str>,
}

/// 产业指数设置解析的原始输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct ProductIndexSettingsInputV1 {
    /// 是否启用综合指数。
    pub composite_enabled: Option<bool>,
    /// 是否启用行业指数。
    pub industry_enabled: Option<bool>,
    /// 是否启用势力只读指数。
    pub faction_read_only_enabled: Option<bool>,
    /// 指数最少成分公司数。
    pub minimum_group_components: Option<i64>,
    /// 行业指数数量软预算。
    pub maximum_industry_indices: Option<i64>,
    /// 势力只读指数数量软预算。
    pub maximum_faction_indices: Option<i64>,
}

/// 产业指数设置解析后的不可变策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProductIndexSettingsPolicyV1 {
    /// 是否启用综合指数。
    pub composite_enabled: bool,
    /// 是否启用行业指数。
    pub industry_enabled: bool,
    /// 是否启用势力只读指数。
    pub faction_read_only_enabled: bool,
    /// 指数最少成分公司数。
    pub minimum_group_components: i64,
    /// 行业指数数量软预算。
    pub maximum_industry_indices: i64,
    /// 势力只读指数数量软预算。
    pub maximum_faction_indices: i64,
    /// 稳定回退警告码。
    pub warnings: Vec<&'static str>,
}

/// 终端默认订单有效期。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminalTimeInForceV1 {
    /// 当日有效。
    Day,
    /// 撤销前有效。
    Gtc,
}

impl TerminalTimeInForceV1 {
    /// 返回稳定协议名称。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Day => "DAY",
            Self::Gtc => "GTC",
        }
    }
}

/// 终端交易设置解析的原始输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct TerminalTradingSettingsInputV1 {
    /// 默认钱包存入金额（整信用点）。
    pub wallet_deposit_credits: Option<i64>,
    /// 默认钱包取出金额（整信用点）。
    pub wallet_withdrawal_credits: Option<i64>,
    /// 主数量快捷值。
    pub primary_order_quantity: Option<i64>,
    /// 次数量快捷值。
    pub secondary_order_quantity: Option<i64>,
    /// 是否启用保证金多头票据。
    pub margin_long_enabled: Option<bool>,
    /// 是否允许建立新的借券空头。
    pub short_selling_enabled: Option<bool>,
    /// 玩家允许的最大保证金杠杆倍数。
    pub maximum_margin_leverage: Option<f64>,
    /// 默认订单有效期原始文本。
    pub default_time_in_force: Option<String>,
    /// 止损触发距离（百分点）。
    pub stop_loss_percent: Option<f64>,
    /// 止损保护距离（百分点）。
    pub stop_protection_percent: Option<f64>,
}

/// 终端交易设置解析后的不可变策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminalTradingSettingsPolicyV1 {
    /// 默认钱包存入金额（整信用点）。
    pub wallet_deposit_credits: i64,
    /// 默认钱包取出金额（整信用点）。
    pub wallet_withdrawal_credits: i64,
    /// 主数量快捷值。
    pub primary_order_quantity: i64,
    /// 次数量快捷值。
    pub secondary_order_quantity: i64,
    /// 是否启用保证金多头票据。
    pub margin_long_enabled: bool,
    /// 是否允许建立新的借券空头。
    pub short_selling_enabled: bool,
    /// 最大杠杆半倍值。
    pub maximum_margin_leverage_half_units: i64,
    /// 默认订单有效期。
    pub default_time_in_force: TerminalTimeInForceV1,
    /// 止损触发距离（规范基点原始单位）。
    pub stop_trigger_discount_minor_units: i64,
    /// 止损保护距离（规范基点原始单位）。
    pub stop_protection_minor_units: i64,
    /// 稳定回退警告码。
    pub warnings: Vec<&'static str>,
}

/// 商品合约设置解析的原始输入。
#[derive(Clone, Debug, Default, PartialEq)]
pub struct CommodityContractSettingsInputV1 {
    /// 是否对玩家开放商品现金结算合约。
    pub enabled: Option<bool>,
    /// 合约周期（游戏日）。
    pub cycle_game_days: Option<i64>,
    /// 到期前停止新开仓的窗口（游戏日）。
    pub settlement_window_game_days: Option<i64>,
    /// 每张合约的数量乘数。
    pub multiplier_units: Option<i64>,
}

/// 商品合约设置解析后的不可变策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CommodityContractSettingsPolicyV1 {
    /// 是否对玩家开放商品现金结算合约。
    pub enabled: bool,
    /// 合约策略标识。
    pub policy_id: &'static str,
    /// 合约周期（游戏日）。
    pub cycle_game_days: i64,
    /// 到期前停止新开仓的窗口（游戏日）。
    pub settlement_window_game_days: i64,
    /// 每张合约的数量乘数。
    pub multiplier_units: i64,
    /// 保证金策略标识。
    pub margin_policy_id: &'static str,
    /// 稳定回退警告码。
    pub warnings: Vec<&'static str>,
}

/// 公司显示名覆盖解析的原始输入。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CompanyDisplayNameSettingsInputV1 {
    /// 中文显示名覆盖原始文本。
    pub chinese_overrides: Option<String>,
    /// 英文显示名覆盖原始文本。
    pub english_overrides: Option<String>,
}

/// 已校验并归一的中英文公司显示名覆盖表。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CompanyDisplayNameSettingsPolicyV1 {
    /// 按稳定公司编号或 `name:` 显示名别名索引的中文覆盖。
    pub chinese: BTreeMap<String, String>,
    /// 按稳定公司编号或 `name:` 显示名别名索引的英文覆盖。
    pub english: BTreeMap<String, String>,
}

/// 公司目录玩家名称覆盖解析的原始输入。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CompanyCatalogNameSettingsInputV1 {
    /// 玩家民生公司名称。
    pub player_civil: Option<String>,
    /// 玩家资源公司名称。
    pub player_resources: Option<String>,
    /// 玩家工业公司名称。
    pub player_industry: Option<String>,
    /// 玩家医疗研究公司名称。
    pub player_medical_research: Option<String>,
    /// 玩家边境公司名称。
    pub player_frontier: Option<String>,
}

/// 公司目录玩家名称覆盖策略。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct CompanyCatalogNameSettingsPolicyV1 {
    /// 稳定公司编号到已校验显示名覆盖的映射；任一值非法时整体为空。
    pub overrides: BTreeMap<String, String>,
    /// 稳定回退警告码。
    pub warnings: Vec<&'static str>,
}

/// 归一市场运行时设置。
#[must_use]
pub fn resolve_market_runtime_settings(
    input: &MarketRuntimeSettingsInputV1,
) -> MarketRuntimeSettingsResolutionV1 {
    let mut warnings = Vec::new();
    let maximum_instrument_count = bounded(
        input.maximum_instrument_count,
        MARKET_DEFAULT_MAXIMUM_INSTRUMENT_COUNT,
        MARKET_MINIMUM_INSTRUMENT_COUNT,
        MARKET_MAXIMUM_INSTRUMENT_COUNT_VALUE_LIMIT,
        "MARKET_MAXIMUM_INSTRUMENT_COUNT_INVALID",
        &mut warnings,
    );
    let ticks_per_day = bounded(
        input.ticks_per_day,
        MARKET_DEFAULT_TICKS_PER_DAY,
        MARKET_MINIMUM_TICKS_PER_DAY,
        MARKET_MAXIMUM_TICKS_PER_DAY,
        "MARKET_TICKS_PER_DAY_INVALID",
        &mut warnings,
    );
    let maximum_catch_up_ticks_per_frame = bounded(
        input.maximum_catch_up_ticks_per_frame,
        MARKET_DEFAULT_MAXIMUM_CATCH_UP_TICKS_PER_FRAME,
        MARKET_MINIMUM_MAXIMUM_CATCH_UP_TICKS_PER_FRAME,
        MARKET_MAXIMUM_MAXIMUM_CATCH_UP_TICKS_PER_FRAME,
        "MARKET_MAXIMUM_CATCH_UP_TICKS_PER_FRAME_INVALID",
        &mut warnings,
    );
    let board_lot_size = bounded(
        input.board_lot_size,
        MARKET_DEFAULT_BOARD_LOT_SIZE,
        MARKET_MINIMUM_BOARD_LOT_SIZE,
        MARKET_MAXIMUM_BOARD_LOT_SIZE,
        "MARKET_BOARD_LOT_SIZE_INVALID",
        &mut warnings,
    );
    MarketRuntimeSettingsResolutionV1 {
        policy: MarketRuntimeSettingsPolicyV1 {
            multi_instrument_enabled: input
                .multi_instrument_enabled
                .unwrap_or(MARKET_DEFAULT_MULTI_INSTRUMENT_ENABLED),
            maximum_instrument_count,
            synchronized_clock_required: true,
            dynamic_instrument_registration_enabled: false,
            ticks_per_day,
            maximum_catch_up_ticks_per_frame,
            board_lot_size,
        },
        warnings,
    }
}

/// 归一公司投影、bootstrap 股本、估值政策和回退价格设置。
pub fn resolve_company_settings(
    input: &CompanySettingsInputV1,
) -> Result<CompanySettingsPolicyV1, &'static str> {
    let mut warnings = Vec::new();
    let fact = EconomyCompanyProjectionPolicyFactV1 {
        policy_version: COMPANY_PROJECTION_POLICY_VERSION.to_owned(),
        eligible_roles: COMPANY_DEFAULT_ROLES.to_vec(),
        eligible_kinds: vec![EconomyIndustryKindV1::Industry],
        allow_player_owned: input
            .include_player_owned
            .unwrap_or(COMPANY_DEFAULT_PLAYER_OWNED),
        allow_non_functional: input
            .include_non_functional
            .unwrap_or(COMPANY_DEFAULT_NON_FUNCTIONAL),
        allow_building: input.include_building.unwrap_or(COMPANY_DEFAULT_BUILDING),
        allow_upgrading: input.include_upgrading.unwrap_or(COMPANY_DEFAULT_UPGRADING),
    };
    let projection_policy = canonicalize_economy_company_projection_policy(&fact)
        .map_err(|_| "SXB-PLAYER-SETTINGS-COMPANY-POLICY")?;
    let bootstrap_shares_outstanding_units = resolve_bootstrap_shares(input, &mut warnings);
    let valuation_policy = resolve_valuation_policy(input, &mut warnings)?;
    let bootstrap_fallback_price = resolve_fallback_price(input, &mut warnings)?;
    Ok(CompanySettingsPolicyV1 {
        projection_policy,
        bootstrap_shares_outstanding_units,
        valuation_policy,
        bootstrap_fallback_price,
        warnings,
    })
}

/// 归一现金订单预占与活跃订单容量设置。
pub fn resolve_order_settings(
    input: &OrderSettingsInputV1,
) -> Result<OrderSettingsPolicyV1, &'static str> {
    let mut warnings = Vec::new();
    let maximum_active_orders_per_account = bounded(
        input.maximum_active_orders_per_account,
        ORDER_DEFAULT_MAXIMUM_ACTIVE_ORDERS,
        ORDER_MINIMUM_MAXIMUM_ACTIVE_ORDERS,
        ORDER_MAXIMUM_ACTIVE_ORDERS_VALUE_LIMIT,
        "ORDER_MAXIMUM_ACTIVE_ORDERS_INVALID",
        &mut warnings,
    );
    let reservation_policy = OrderReservationPolicyV1::new(
        ORDER_RESERVATION_POLICY_ID.to_owned(),
        RateBps::from_bps(ORDER_DEFAULT_PRICE_BUFFER_BPS)
            .map_err(|_| "SXB-PLAYER-SETTINGS-ORDER-POLICY")?,
        RateBps::from_bps(ORDER_DEFAULT_IMPACT_BUFFER_BPS)
            .map_err(|_| "SXB-PLAYER-SETTINGS-ORDER-POLICY")?,
        RateBps::from_bps(ORDER_DEFAULT_FEE_BPS).map_err(|_| "SXB-PLAYER-SETTINGS-ORDER-POLICY")?,
        Money::from_whole_credits(ORDER_DEFAULT_MINIMUM_FEE_CREDITS)
            .map_err(|_| "SXB-PLAYER-SETTINGS-ORDER-POLICY")?,
    )
    .map_err(|_| "SXB-PLAYER-SETTINGS-ORDER-POLICY")?;
    Ok(OrderSettingsPolicyV1 {
        reservation_policy,
        capacity_policy_id: ORDER_CAPACITY_POLICY_ID,
        maximum_active_orders_per_account,
        warnings,
    })
}

/// 归一产品指数功能开关与软预算设置。
#[must_use]
pub fn resolve_product_index_settings(
    input: &ProductIndexSettingsInputV1,
) -> ProductIndexSettingsPolicyV1 {
    let mut warnings = Vec::new();
    let minimum_group_components = bounded(
        input.minimum_group_components,
        INDEX_DEFAULT_MINIMUM_GROUP_COMPONENTS,
        INDEX_MINIMUM_GROUP_COMPONENTS,
        INDEX_MAXIMUM_GROUP_COMPONENTS,
        "INDEX_MINIMUM_GROUP_COMPONENTS_INVALID",
        &mut warnings,
    );
    let maximum_industry_indices = bounded(
        input.maximum_industry_indices,
        INDEX_DEFAULT_MAXIMUM_INDUSTRY_INDICES,
        INDEX_MINIMUM_INDICES,
        INDEX_MAXIMUM_INDICES,
        "INDEX_MAXIMUM_INDUSTRY_INDICES_INVALID",
        &mut warnings,
    );
    let maximum_faction_indices = bounded(
        input.maximum_faction_indices,
        INDEX_DEFAULT_MAXIMUM_FACTION_INDICES,
        INDEX_MINIMUM_INDICES,
        INDEX_MAXIMUM_INDICES,
        "INDEX_MAXIMUM_FACTION_INDICES_INVALID",
        &mut warnings,
    );
    ProductIndexSettingsPolicyV1 {
        composite_enabled: input
            .composite_enabled
            .unwrap_or(INDEX_DEFAULT_COMPOSITE_ENABLED),
        industry_enabled: input
            .industry_enabled
            .unwrap_or(INDEX_DEFAULT_INDUSTRY_ENABLED),
        faction_read_only_enabled: input
            .faction_read_only_enabled
            .unwrap_or(INDEX_DEFAULT_FACTION_READ_ONLY_ENABLED),
        minimum_group_components,
        maximum_industry_indices,
        maximum_faction_indices,
        warnings,
    }
}

/// 归一终端默认交易设置。
#[must_use]
pub fn resolve_terminal_trading_settings(
    input: &TerminalTradingSettingsInputV1,
) -> TerminalTradingSettingsPolicyV1 {
    let mut warnings = Vec::new();
    let wallet_deposit_credits = bounded(
        input.wallet_deposit_credits,
        TERMINAL_DEFAULT_WALLET_DEPOSIT_CREDITS,
        1,
        MAX_WHOLE_CREDITS,
        "TRADING_WALLET_DEPOSIT_INVALID",
        &mut warnings,
    );
    let wallet_withdrawal_credits = bounded(
        input.wallet_withdrawal_credits,
        TERMINAL_DEFAULT_WALLET_WITHDRAWAL_CREDITS,
        1,
        MAX_WHOLE_CREDITS,
        "TRADING_WALLET_WITHDRAWAL_INVALID",
        &mut warnings,
    );
    let primary_order_quantity = bounded(
        input.primary_order_quantity,
        TERMINAL_DEFAULT_PRIMARY_ORDER_QUANTITY,
        1,
        MAX_QUANTITY_UNITS,
        "TRADING_PRIMARY_ORDER_QUANTITY_INVALID",
        &mut warnings,
    );
    let secondary_order_quantity = bounded(
        input.secondary_order_quantity,
        TERMINAL_DEFAULT_SECONDARY_ORDER_QUANTITY,
        1,
        MAX_QUANTITY_UNITS,
        "TRADING_SECONDARY_ORDER_QUANTITY_INVALID",
        &mut warnings,
    );
    let maximum_margin_leverage_half_units =
        leverage_half_units(input.maximum_margin_leverage, &mut warnings);
    let default_time_in_force =
        time_in_force(input.default_time_in_force.as_deref(), &mut warnings);
    let stop_trigger_discount_minor_units = percentage_minor_units(
        input.stop_loss_percent,
        TERMINAL_DEFAULT_STOP_PERCENT_MINOR_UNITS,
        false,
        "TRADING_STOP_LOSS_PERCENT_INVALID",
        &mut warnings,
    );
    let stop_protection_minor_units = percentage_minor_units(
        input.stop_protection_percent,
        TERMINAL_DEFAULT_STOP_PERCENT_MINOR_UNITS,
        true,
        "TRADING_STOP_PROTECTION_PERCENT_INVALID",
        &mut warnings,
    );
    TerminalTradingSettingsPolicyV1 {
        wallet_deposit_credits,
        wallet_withdrawal_credits,
        primary_order_quantity,
        secondary_order_quantity,
        margin_long_enabled: input
            .margin_long_enabled
            .unwrap_or(TERMINAL_DEFAULT_MARGIN_LONG_ENABLED),
        short_selling_enabled: input
            .short_selling_enabled
            .unwrap_or(TERMINAL_DEFAULT_SHORT_SELLING_ENABLED),
        maximum_margin_leverage_half_units,
        default_time_in_force,
        stop_trigger_discount_minor_units,
        stop_protection_minor_units,
        warnings,
    }
}

/// 校验终端交易默认值并计算与 Java 合约逐字段一致的配置哈希。
#[allow(clippy::too_many_arguments)]
pub fn terminal_trading_settings_configuration_hash_v1(
    wallet_deposit_credits: i64,
    wallet_withdrawal_credits: i64,
    primary_order_quantity: i64,
    secondary_order_quantity: i64,
    margin_long_enabled: bool,
    short_selling_enabled: bool,
    maximum_margin_leverage_half_units: i64,
    default_time_in_force: &str,
    stop_trigger_discount_minor_units: i64,
    stop_protection_minor_units: i64,
) -> Result<String, &'static str> {
    if !(1..=MAX_WHOLE_CREDITS).contains(&wallet_deposit_credits)
        || !(1..=MAX_WHOLE_CREDITS).contains(&wallet_withdrawal_credits)
        || !(1..=MAX_QUANTITY_UNITS).contains(&primary_order_quantity)
        || !(1..=MAX_QUANTITY_UNITS).contains(&secondary_order_quantity)
        || !(MIN_LEVERAGE_HALF_UNITS..=MAX_LEVERAGE_HALF_UNITS)
            .contains(&maximum_margin_leverage_half_units)
        || !matches!(default_time_in_force, "DAY" | "GTC")
        || !(1..RATE_BPS_RATIO_DENOMINATOR).contains(&stop_trigger_discount_minor_units)
        || !(0..=RATE_BPS_RATIO_DENOMINATOR).contains(&stop_protection_minor_units)
    {
        return Err("SXB-CONTRACT-TERMINAL-SETTINGS");
    }
    let mut writer = CanonicalWriter::new("SECTOR_BOURSE_TERMINAL_TRADING_SETTINGS_V1")
        .map_err(|_| "SXB-CONTRACT-TERMINAL-SETTINGS")?;
    for value in [
        wallet_deposit_credits.to_string(),
        wallet_withdrawal_credits.to_string(),
        primary_order_quantity.to_string(),
        secondary_order_quantity.to_string(),
        margin_long_enabled.to_string(),
        short_selling_enabled.to_string(),
        maximum_margin_leverage_half_units.to_string(),
        default_time_in_force.to_owned(),
        stop_trigger_discount_minor_units.to_string(),
        stop_protection_minor_units.to_string(),
    ] {
        writer
            .text(&value)
            .map_err(|_| "SXB-CONTRACT-TERMINAL-SETTINGS")?;
    }
    Ok(writer.finish_hex())
}

/// 归一商品合约开关、周期、结算窗口和乘数。
#[must_use]
pub fn resolve_commodity_contract_settings(
    input: &CommodityContractSettingsInputV1,
) -> CommodityContractSettingsPolicyV1 {
    let mut warnings = Vec::new();
    let mut cycle_game_days = bounded(
        input.cycle_game_days,
        CONTRACT_DEFAULT_CYCLE_GAME_DAYS,
        CONTRACT_MINIMUM_CYCLE_GAME_DAYS,
        CONTRACT_MAXIMUM_CYCLE_GAME_DAYS,
        "CONTRACT_CYCLE_GAME_DAYS_INVALID",
        &mut warnings,
    );
    let mut settlement_window_game_days = bounded(
        input.settlement_window_game_days,
        CONTRACT_DEFAULT_SETTLEMENT_WINDOW_GAME_DAYS,
        CONTRACT_MINIMUM_SETTLEMENT_WINDOW_GAME_DAYS,
        CONTRACT_MAXIMUM_SETTLEMENT_WINDOW_GAME_DAYS,
        "CONTRACT_SETTLEMENT_WINDOW_GAME_DAYS_INVALID",
        &mut warnings,
    );
    let multiplier_units = bounded(
        input.multiplier_units,
        CONTRACT_DEFAULT_MULTIPLIER_UNITS,
        CONTRACT_MINIMUM_MULTIPLIER_UNITS,
        CONTRACT_MAXIMUM_MULTIPLIER_UNITS,
        "CONTRACT_MULTIPLIER_UNITS_INVALID",
        &mut warnings,
    );
    if settlement_window_game_days >= cycle_game_days {
        warnings.push("CONTRACT_SETTLEMENT_WINDOW_NOT_SHORTER_THAN_CYCLE");
        cycle_game_days = CONTRACT_DEFAULT_CYCLE_GAME_DAYS;
        settlement_window_game_days = CONTRACT_DEFAULT_SETTLEMENT_WINDOW_GAME_DAYS;
    }
    CommodityContractSettingsPolicyV1 {
        enabled: input.enabled.unwrap_or(CONTRACT_DEFAULT_ENABLED),
        policy_id: CONTRACT_POLICY_ID,
        cycle_game_days,
        settlement_window_game_days,
        multiplier_units,
        margin_policy_id: CONTRACT_MARGIN_POLICY_ID,
        warnings,
    }
}

/// 解析中英文公司显示名覆盖文本；非法条目忽略，后出现的合法条目覆盖先前条目。
#[must_use]
pub fn resolve_company_display_name_overrides(
    input: &CompanyDisplayNameSettingsInputV1,
) -> CompanyDisplayNameSettingsPolicyV1 {
    CompanyDisplayNameSettingsPolicyV1 {
        chinese: parse_display_name_entries(input.chinese_overrides.as_deref()),
        english: parse_display_name_entries(input.english_overrides.as_deref()),
    }
}

/// 将玩家公司名称配置映射到稳定语义行业公司编号；任一无效值使整组覆盖回退为空。
///
/// 旧宽类配置键按当前九行业归属展开，例如 `playerCivil` 同时覆盖食品生产、消费品与舰队
/// 勤务三家公司；`playerFrontier` 已无对应行业，非空值只产生退役警告而不写入无效编号。
#[must_use]
pub fn resolve_company_catalog_name_overrides(
    input: &CompanyCatalogNameSettingsInputV1,
) -> CompanyCatalogNameSettingsPolicyV1 {
    let mut staged = Vec::new();
    let mut warnings = Vec::new();
    for (setting_key, company_ids) in PLAYER_CATALOG_OVERRIDE_KEYS {
        let value = match setting_key {
            "playerCivil" => input.player_civil.as_deref(),
            "playerResources" => input.player_resources.as_deref(),
            "playerIndustry" => input.player_industry.as_deref(),
            "playerMedicalResearch" => input.player_medical_research.as_deref(),
            "playerFrontier" => input.player_frontier.as_deref(),
            _ => None,
        };
        let Some(raw) = value else {
            continue;
        };
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            continue;
        }
        if !valid_display_name(trimmed) {
            return CompanyCatalogNameSettingsPolicyV1 {
                overrides: BTreeMap::new(),
                warnings: vec!["COMPANY_CATALOG_NAME_OVERRIDE_INVALID"],
            };
        }
        if company_ids.is_empty() {
            if !warnings.contains(&"COMPANY_CATALOG_NAME_OVERRIDE_FRONTIER_RETIRED") {
                warnings.push("COMPANY_CATALOG_NAME_OVERRIDE_FRONTIER_RETIRED");
            }
            continue;
        }
        for company_id in company_ids {
            staged.push((*company_id, trimmed));
        }
    }
    let mut overrides = BTreeMap::new();
    for (company_id, name) in staged {
        overrides.insert(company_id.to_owned(), name.to_owned());
    }
    CompanyCatalogNameSettingsPolicyV1 {
        overrides,
        warnings,
    }
}

/// 归一股票优先产品范围开关；缺失配置默认启用。
#[must_use]
pub fn resolve_stock_only_product_scope(configured: Option<bool>) -> bool {
    configured.unwrap_or(true)
}

fn parse_display_name_entries(raw: Option<&str>) -> BTreeMap<String, String> {
    let mut parsed = BTreeMap::new();
    let Some(raw) = raw else {
        return parsed;
    };
    for entry in raw.split([';', '\r', '\n']) {
        let trimmed = entry.trim();
        let Some(separator) = trimmed.find('=') else {
            continue;
        };
        if separator == 0 || separator >= trimmed.len().saturating_sub(1) {
            continue;
        }
        let key = trimmed[..separator].trim();
        let Some(name) = trimmed
            .get(separator..)
            .and_then(|rest| rest.strip_prefix('='))
        else {
            continue;
        };
        let name = name.trim();
        if !valid_override_key(key) || name.is_empty() || !valid_display_name(name) {
            continue;
        }
        parsed.insert(key.to_owned(), name.to_owned());
    }
    parsed
}

fn valid_override_key(value: &str) -> bool {
    if is_stable_company_id(value) {
        return true;
    }
    let Some(display_name) = value.strip_prefix("name:") else {
        return false;
    };
    let display_name = display_name.trim();
    !display_name.is_empty()
        && utf16_length(display_name) <= 64
        && !contains_iso_control(display_name)
}

fn is_stable_company_id(value: &str) -> bool {
    if value.starts_with("company.") {
        return true;
    }
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn valid_display_name(value: &str) -> bool {
    utf16_length(value) <= 64 && !contains_iso_control(value)
}

fn utf16_length(value: &str) -> usize {
    value.encode_utf16().count()
}

fn contains_iso_control(value: &str) -> bool {
    value.chars().any(char::is_control)
}

fn bounded(
    value: Option<i64>,
    fallback: i64,
    minimum: i64,
    maximum: i64,
    warning: &'static str,
    warnings: &mut Vec<&'static str>,
) -> i64 {
    match value {
        None => fallback,
        Some(configured) if (minimum..=maximum).contains(&configured) => configured,
        Some(_) => {
            warnings.push(warning);
            fallback
        }
    }
}

fn resolve_bootstrap_shares(
    input: &CompanySettingsInputV1,
    warnings: &mut Vec<&'static str>,
) -> i64 {
    let default_units = scaled_decimal_half_up(COMPANY_DEFAULT_SHARES_OUTSTANDING_BILLIONS, 9)
        .unwrap_or(COMPANY_MINIMUM_SHARES_OUTSTANDING_UNITS);
    if input.bootstrap_shares_outstanding_billions_present {
        if let Some(billions) = input.bootstrap_shares_outstanding_billions {
            if billions.is_finite()
                && (COMPANY_MINIMUM_SHARES_OUTSTANDING_BILLIONS
                    ..=COMPANY_MAXIMUM_SHARES_OUTSTANDING_BILLIONS)
                    .contains(&billions)
            {
                if let Some(units) = scaled_decimal_half_up(billions, 9) {
                    if (COMPANY_MINIMUM_SHARES_OUTSTANDING_UNITS
                        ..=COMPANY_MAXIMUM_SHARES_OUTSTANDING_UNITS)
                        .contains(&units)
                    {
                        return units;
                    }
                }
            }
        }
        warnings.push("COMPANY_BOOTSTRAP_SHARES_OUTSTANDING_INVALID");
        return default_units;
    }
    match input.bootstrap_shares_outstanding_units {
        None => default_units,
        Some(configured)
            if (COMPANY_MINIMUM_SHARES_OUTSTANDING_UNITS
                ..=COMPANY_MAXIMUM_SHARES_OUTSTANDING_UNITS)
                .contains(&configured) =>
        {
            configured
        }
        Some(_) => {
            warnings.push("COMPANY_BOOTSTRAP_SHARES_OUTSTANDING_INVALID");
            default_units
        }
    }
}

fn resolve_valuation_policy(
    input: &CompanySettingsInputV1,
    warnings: &mut Vec<&'static str>,
) -> Result<NpcEquityBootstrapValuationPolicyV1, &'static str> {
    let minimum = input
        .bootstrap_minimum_market_cap_billions
        .unwrap_or(COMPANY_DEFAULT_MINIMUM_MARKET_CAP_BILLIONS);
    let maximum = input
        .bootstrap_maximum_market_cap_billions
        .unwrap_or(COMPANY_DEFAULT_MAXIMUM_MARKET_CAP_BILLIONS);
    let valid = minimum.is_finite()
        && maximum.is_finite()
        && (COMPANY_MINIMUM_MARKET_CAP_BILLIONS..=COMPANY_MAXIMUM_MARKET_CAP_BILLIONS)
            .contains(&minimum)
        && (COMPANY_MINIMUM_MARKET_CAP_BILLIONS..=COMPANY_MAXIMUM_MARKET_CAP_BILLIONS)
            .contains(&maximum)
        && maximum >= minimum;
    if valid {
        if let (Some(minimum_credits), Some(maximum_credits)) = (
            scaled_decimal_half_up(minimum, 9),
            scaled_decimal_half_up(maximum, 9),
        ) {
            if let Ok(policy) =
                NpcEquityBootstrapValuationPolicyV1::new(minimum_credits, maximum_credits)
            {
                return Ok(policy);
            }
        }
    }
    warnings.push("COMPANY_BOOTSTRAP_VALUATION_RANGE_INVALID");
    NpcEquityBootstrapValuationPolicyV1::new(
        DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS,
        DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
    )
    .map_err(|_| "SXB-PLAYER-SETTINGS-COMPANY-VALUATION")
}

fn resolve_fallback_price(
    input: &CompanySettingsInputV1,
    warnings: &mut Vec<&'static str>,
) -> Result<Price, &'static str> {
    let configured = input
        .bootstrap_fallback_price_credits
        .unwrap_or(COMPANY_DEFAULT_FALLBACK_PRICE_CREDITS);
    if configured.is_finite()
        && (COMPANY_MINIMUM_FALLBACK_PRICE_CREDITS..=COMPANY_MAXIMUM_FALLBACK_PRICE_CREDITS)
            .contains(&configured)
    {
        if let Some(raw) = scaled_decimal_half_up(configured, 4) {
            if let Ok(price) = Price::from_raw(raw) {
                return Ok(price);
            }
        }
    }
    warnings.push("COMPANY_BOOTSTRAP_FALLBACK_PRICE_INVALID");
    Price::from_raw(COMPANY_DEFAULT_FALLBACK_PRICE_RAW)
        .map_err(|_| "SXB-PLAYER-SETTINGS-COMPANY-FALLBACK-PRICE")
}

#[allow(clippy::arithmetic_side_effects)] // 杠杆倍率由有限配置乘 2 后转为半倍整数，边界由后续范围检查闭合。
fn leverage_half_units(value: Option<f64>, warnings: &mut Vec<&'static str>) -> i64 {
    let Some(configured) = value else {
        return TERMINAL_DEFAULT_MAXIMUM_LEVERAGE_HALF_UNITS;
    };
    if configured.is_finite() {
        if let Some(half_units) = scaled_decimal_half_up(configured * 2.0, 0) {
            if (sxb_types::MIN_LEVERAGE_HALF_UNITS..=sxb_types::MAX_LEVERAGE_HALF_UNITS)
                .contains(&half_units)
            {
                return half_units;
            }
        }
    }
    warnings.push("TRADING_MAXIMUM_LEVERAGE_INVALID");
    TERMINAL_DEFAULT_MAXIMUM_LEVERAGE_HALF_UNITS
}

fn time_in_force(value: Option<&str>, warnings: &mut Vec<&'static str>) -> TerminalTimeInForceV1 {
    let Some(configured) = value else {
        return TerminalTimeInForceV1::Gtc;
    };
    match configured.to_ascii_uppercase().as_str() {
        "DAY" => TerminalTimeInForceV1::Day,
        "GTC" => TerminalTimeInForceV1::Gtc,
        _ => {
            warnings.push("TRADING_DEFAULT_TIME_IN_FORCE_INVALID");
            TerminalTimeInForceV1::Gtc
        }
    }
}

fn percentage_minor_units(
    value: Option<f64>,
    fallback: i64,
    allow_zero: bool,
    warning: &'static str,
    warnings: &mut Vec<&'static str>,
) -> i64 {
    let Some(configured) = value else {
        return fallback;
    };
    if configured.is_finite() {
        if let Some(minor_units) = scaled_decimal_half_up(configured, 6) {
            let valid = if allow_zero {
                (0..=TERMINAL_MAXIMUM_STOP_MINOR_UNITS).contains(&minor_units)
            } else {
                minor_units > 0 && minor_units < TERMINAL_MAXIMUM_STOP_MINOR_UNITS
            };
            if valid {
                return minor_units;
            }
        }
    }
    warnings.push(warning);
    fallback
}

#[allow(clippy::arithmetic_side_effects)] // 有界 JSON 数值解析使用受检整数转换，只做局部十进制移位。
fn scaled_decimal_half_up(value: f64, power: u32) -> Option<i64> {
    if !value.is_finite() {
        return None;
    }
    let text = value.to_string();
    let trimmed = text.trim();
    let (negative, body) = match trimmed.strip_prefix('-') {
        Some(rest) => (true, rest),
        None => (false, trimmed),
    };
    let (mantissa, exponent) = match body.find(['e', 'E']) {
        Some(index) => {
            let exponent = body.get(index + 1..)?.parse::<i32>().ok()?;
            (body.get(..index)?, exponent)
        }
        None => (body, 0),
    };
    let mut parts = mantissa.split('.');
    let integer = parts.next().unwrap_or("");
    let fraction = parts.next().unwrap_or("");
    if parts.next().is_some() || (integer.is_empty() && fraction.is_empty()) {
        return None;
    }
    let mut digits = String::with_capacity(integer.len() + fraction.len());
    for character in integer.chars().chain(fraction.chars()) {
        if !character.is_ascii_digit() {
            return None;
        }
        digits.push(character);
    }
    let digits = digits.trim_start_matches('0');
    let mut value = if digits.is_empty() {
        0_i128
    } else {
        digits.parse::<i128>().ok()?
    };
    let decimal_shift = exponent
        .checked_sub(i32::try_from(fraction.len()).ok()?)?
        .checked_add(i32::try_from(power).ok()?)?;
    if decimal_shift >= 0 {
        let scale = 10_i128.checked_pow(u32::try_from(decimal_shift).ok()?)?;
        value = value.checked_mul(scale)?;
    } else {
        let divisor = 10_i128.checked_pow(u32::try_from(-decimal_shift).ok()?)?;
        let quotient = value.checked_div(divisor)?;
        let remainder = value.checked_rem(divisor)?;
        value = if remainder.checked_mul(2)? >= divisor {
            quotient.checked_add(1)?
        } else {
            quotient
        };
    }
    if negative {
        value = value.checked_neg()?;
    }
    i64::try_from(value).ok()
}

#[cfg(test)]
mod tests {
    use super::{
        resolve_commodity_contract_settings, resolve_company_catalog_name_overrides,
        resolve_company_display_name_overrides, resolve_company_settings,
        resolve_market_runtime_settings, resolve_order_settings, resolve_product_index_settings,
        resolve_stock_only_product_scope, resolve_terminal_trading_settings,
        scaled_decimal_half_up, CommodityContractSettingsInputV1,
        CompanyCatalogNameSettingsInputV1, CompanyDisplayNameSettingsInputV1,
        CompanySettingsInputV1, MarketRuntimeSettingsInputV1, OrderSettingsInputV1,
        ProductIndexSettingsInputV1, TerminalTimeInForceV1, TerminalTradingSettingsInputV1,
    };

    #[test]
    fn market_runtime_defaults_and_invalid_fields_fallback() {
        let defaults = resolve_market_runtime_settings(&MarketRuntimeSettingsInputV1::default());
        assert!(defaults.warnings.is_empty());
        assert_eq!(defaults.policy.maximum_instrument_count, 100);
        assert_eq!(defaults.policy.ticks_per_day, 1);
        assert_eq!(defaults.policy.maximum_catch_up_ticks_per_frame, 4);
        assert_eq!(defaults.policy.board_lot_size, 100);
        assert!(defaults.policy.multi_instrument_enabled);
        assert!(defaults.policy.synchronized_clock_required);
        assert!(!defaults.policy.dynamic_instrument_registration_enabled);

        let invalid = resolve_market_runtime_settings(&MarketRuntimeSettingsInputV1 {
            multi_instrument_enabled: Some(false),
            maximum_instrument_count: Some(-1),
            ticks_per_day: Some(0),
            maximum_catch_up_ticks_per_frame: Some(33),
            board_lot_size: Some(0),
        });
        assert!(!invalid.policy.multi_instrument_enabled);
        assert_eq!(invalid.policy.maximum_instrument_count, 100);
        assert_eq!(invalid.policy.ticks_per_day, 1);
        assert_eq!(invalid.policy.maximum_catch_up_ticks_per_frame, 4);
        assert_eq!(invalid.policy.board_lot_size, 100);
        assert_eq!(invalid.warnings.len(), 4);

        let zero = resolve_market_runtime_settings(&MarketRuntimeSettingsInputV1 {
            maximum_instrument_count: Some(0),
            ..MarketRuntimeSettingsInputV1::default()
        });
        assert_eq!(zero.policy.maximum_instrument_count, 0);
        assert!(zero.warnings.is_empty());

        let large = resolve_market_runtime_settings(&MarketRuntimeSettingsInputV1 {
            maximum_instrument_count: Some(257),
            ..MarketRuntimeSettingsInputV1::default()
        });
        assert_eq!(large.policy.maximum_instrument_count, 257);
        assert!(large.warnings.is_empty());
        let wire_limit = resolve_market_runtime_settings(&MarketRuntimeSettingsInputV1 {
            maximum_instrument_count: Some(i64::from(u32::MAX)),
            ..MarketRuntimeSettingsInputV1::default()
        });
        assert_eq!(
            wire_limit.policy.maximum_instrument_count,
            i64::from(u32::MAX)
        );
        assert!(wire_limit.warnings.is_empty());
    }

    #[test]
    fn company_defaults_and_custom_ranges_match_contract_constants() {
        let defaults = resolve_company_settings(&CompanySettingsInputV1::default())
            .expect("default company settings");
        assert!(defaults.warnings.is_empty());
        assert_eq!(
            defaults.projection_policy.policy_version(),
            "npc-equity-operating-company-starsector-v2"
        );
        assert!(defaults.projection_policy.allow_player_owned());
        assert!(!defaults.projection_policy.allow_non_functional());
        assert_eq!(defaults.projection_policy.policy_hash().len(), 64);
        assert_eq!(defaults.bootstrap_shares_outstanding_units, 10_000_000);
        assert_eq!(
            defaults.valuation_policy.minimum_market_cap_credits(),
            6_300_000_000
        );
        assert_eq!(
            defaults.valuation_policy.maximum_market_cap_credits(),
            1_000_000_000_000_000
        );
        assert_eq!(defaults.bootstrap_fallback_price.raw(), 10_000_000);

        let custom = resolve_company_settings(&CompanySettingsInputV1 {
            include_player_owned: Some(false),
            include_non_functional: Some(true),
            include_building: Some(true),
            include_upgrading: Some(true),
            bootstrap_shares_outstanding_billions_present: true,
            bootstrap_shares_outstanding_billions: Some(0.25),
            bootstrap_shares_outstanding_units: None,
            bootstrap_minimum_market_cap_billions: Some(10.0),
            bootstrap_maximum_market_cap_billions: Some(30.0),
            bootstrap_fallback_price_credits: Some(12.3456),
        })
        .expect("custom company settings");
        assert_eq!(custom.bootstrap_shares_outstanding_units, 250_000_000);
        assert_eq!(
            custom.valuation_policy.minimum_market_cap_credits(),
            10_000_000_000
        );
        assert_eq!(
            custom.valuation_policy.maximum_market_cap_credits(),
            30_000_000_000
        );
        assert_eq!(custom.bootstrap_fallback_price.raw(), 123_456);
        assert!(!custom.projection_policy.allow_player_owned());
        assert!(custom.projection_policy.allow_non_functional());
        assert!(custom.projection_policy.allow_building());
        assert!(custom.projection_policy.allow_upgrading());

        let invalid = resolve_company_settings(&CompanySettingsInputV1 {
            bootstrap_shares_outstanding_billions_present: true,
            bootstrap_shares_outstanding_billions: Some(0.0000001),
            bootstrap_shares_outstanding_units: Some(2_000_000_000_000),
            bootstrap_minimum_market_cap_billions: Some(50.0),
            bootstrap_maximum_market_cap_billions: Some(20.0),
            bootstrap_fallback_price_credits: Some(0.0),
            ..CompanySettingsInputV1::default()
        })
        .expect("fallback company settings");
        assert_eq!(invalid.bootstrap_shares_outstanding_units, 10_000_000);
        assert_eq!(
            invalid.valuation_policy.minimum_market_cap_credits(),
            6_300_000_000
        );
        assert_eq!(invalid.bootstrap_fallback_price.raw(), 10_000_000);
        assert_eq!(invalid.warnings.len(), 3);
    }

    #[test]
    fn order_settings_keep_fixed_reservation_and_explicit_gameplay_limit() {
        let defaults = resolve_order_settings(&OrderSettingsInputV1::default())
            .expect("default order settings");
        assert!(defaults.warnings.is_empty());
        assert_eq!(defaults.capacity_policy_id, "starsector-order-capacity-v1");
        assert_eq!(defaults.maximum_active_orders_per_account, 20);
        assert_eq!(
            defaults.reservation_policy.policy_id(),
            "starsector-reservation-v1"
        );
        assert_eq!(
            defaults.reservation_policy.price_buffer_bps().minor_units(),
            100_000
        );
        assert_eq!(
            defaults
                .reservation_policy
                .impact_buffer_bps()
                .minor_units(),
            4_000_000
        );
        assert_eq!(
            defaults.reservation_policy.fee_rate_bps().minor_units(),
            100_000
        );
        assert_eq!(
            defaults.reservation_policy.minimum_fee().minor_units(),
            10_000
        );

        let configured = resolve_order_settings(&OrderSettingsInputV1 {
            maximum_active_orders_per_account: Some(257),
        })
        .expect("configured order settings");
        assert_eq!(configured.maximum_active_orders_per_account, 257);
        assert!(configured.warnings.is_empty());

        let high = resolve_order_settings(&OrderSettingsInputV1 {
            maximum_active_orders_per_account: Some(i64::from(u32::MAX)),
        })
        .expect("high order settings");
        assert_eq!(high.maximum_active_orders_per_account, i64::from(u32::MAX));
        assert!(high.warnings.is_empty());

        let invalid = resolve_order_settings(&OrderSettingsInputV1 {
            maximum_active_orders_per_account: Some(0),
        })
        .expect("zero order limit falls back");
        assert_eq!(invalid.maximum_active_orders_per_account, 20);
        assert_eq!(invalid.warnings.len(), 1);
    }

    #[test]
    fn product_index_settings_validate_each_bound() {
        let defaults = resolve_product_index_settings(&ProductIndexSettingsInputV1::default());
        assert!(defaults.warnings.is_empty());
        assert_eq!(defaults.minimum_group_components, 2);
        assert_eq!(defaults.maximum_industry_indices, 12);
        assert_eq!(defaults.maximum_faction_indices, 8);
        let invalid = resolve_product_index_settings(&ProductIndexSettingsInputV1 {
            composite_enabled: Some(false),
            industry_enabled: Some(false),
            faction_read_only_enabled: Some(false),
            minimum_group_components: Some(33),
            maximum_industry_indices: Some(0),
            maximum_faction_indices: Some(33),
        });
        assert!(!invalid.composite_enabled);
        assert!(!invalid.industry_enabled);
        assert!(!invalid.faction_read_only_enabled);
        assert_eq!(invalid.minimum_group_components, 2);
        assert_eq!(invalid.maximum_industry_indices, 12);
        assert_eq!(invalid.maximum_faction_indices, 8);
        assert_eq!(invalid.warnings.len(), 3);
    }

    #[test]
    fn terminal_trading_settings_round_decimal_fields_and_fallback() {
        let defaults =
            resolve_terminal_trading_settings(&TerminalTradingSettingsInputV1::default());
        assert!(defaults.warnings.is_empty());
        assert_eq!(defaults.wallet_deposit_credits, 1_000);
        assert_eq!(defaults.wallet_withdrawal_credits, 1_000);
        assert_eq!(defaults.primary_order_quantity, 100);
        assert_eq!(defaults.secondary_order_quantity, 1_000);
        assert_eq!(defaults.maximum_margin_leverage_half_units, 10);
        assert_eq!(defaults.default_time_in_force, TerminalTimeInForceV1::Gtc);
        assert_eq!(defaults.stop_trigger_discount_minor_units, 5_000_000);
        assert_eq!(defaults.stop_protection_minor_units, 5_000_000);

        let configured = resolve_terminal_trading_settings(&TerminalTradingSettingsInputV1 {
            wallet_deposit_credits: Some(2_500),
            wallet_withdrawal_credits: Some(3_000),
            primary_order_quantity: Some(250),
            secondary_order_quantity: Some(5_000),
            margin_long_enabled: Some(false),
            short_selling_enabled: Some(false),
            maximum_margin_leverage: Some(3.5),
            default_time_in_force: Some("day".to_owned()),
            stop_loss_percent: Some(2.5),
            stop_protection_percent: Some(0.0),
        });
        assert!(configured.warnings.is_empty());
        assert_eq!(configured.wallet_deposit_credits, 2_500);
        assert_eq!(configured.wallet_withdrawal_credits, 3_000);
        assert_eq!(configured.primary_order_quantity, 250);
        assert_eq!(configured.secondary_order_quantity, 5_000);
        assert!(!configured.margin_long_enabled);
        assert!(!configured.short_selling_enabled);
        assert_eq!(configured.maximum_margin_leverage_half_units, 7);
        assert_eq!(configured.default_time_in_force, TerminalTimeInForceV1::Day);
        assert_eq!(configured.stop_trigger_discount_minor_units, 2_500_000);
        assert_eq!(configured.stop_protection_minor_units, 0);

        let invalid = resolve_terminal_trading_settings(&TerminalTradingSettingsInputV1 {
            wallet_deposit_credits: Some(0),
            wallet_withdrawal_credits: Some(-1),
            primary_order_quantity: Some(0),
            secondary_order_quantity: Some(0),
            maximum_margin_leverage: Some(10.5),
            default_time_in_force: Some("bad".to_owned()),
            stop_loss_percent: Some(100.0),
            stop_protection_percent: Some(101.0),
            ..TerminalTradingSettingsInputV1::default()
        });
        assert_eq!(invalid.wallet_deposit_credits, 1_000);
        assert_eq!(invalid.wallet_withdrawal_credits, 1_000);
        assert_eq!(invalid.primary_order_quantity, 100);
        assert_eq!(invalid.secondary_order_quantity, 1_000);
        assert_eq!(invalid.maximum_margin_leverage_half_units, 10);
        assert_eq!(invalid.default_time_in_force, TerminalTimeInForceV1::Gtc);
        assert_eq!(invalid.stop_trigger_discount_minor_units, 5_000_000);
        assert_eq!(invalid.stop_protection_minor_units, 5_000_000);
        assert_eq!(invalid.warnings.len(), 8);
    }

    #[test]
    fn commodity_contract_settings_fallback_and_conflict_rule() {
        let defaults =
            resolve_commodity_contract_settings(&CommodityContractSettingsInputV1::default());
        assert!(defaults.warnings.is_empty());
        assert!(defaults.enabled);
        assert_eq!(defaults.cycle_game_days, 30);
        assert_eq!(defaults.settlement_window_game_days, 2);
        assert_eq!(defaults.multiplier_units, 100);

        let configured = resolve_commodity_contract_settings(&CommodityContractSettingsInputV1 {
            enabled: Some(false),
            cycle_game_days: Some(90),
            settlement_window_game_days: Some(10),
            multiplier_units: Some(250),
        });
        assert!(!configured.enabled);
        assert_eq!(configured.cycle_game_days, 90);
        assert_eq!(configured.settlement_window_game_days, 10);
        assert_eq!(configured.multiplier_units, 250);

        let conflict = resolve_commodity_contract_settings(&CommodityContractSettingsInputV1 {
            cycle_game_days: Some(10),
            settlement_window_game_days: Some(10),
            multiplier_units: Some(1_000_001),
            ..CommodityContractSettingsInputV1::default()
        });
        assert_eq!(conflict.cycle_game_days, 30);
        assert_eq!(conflict.settlement_window_game_days, 2);
        assert_eq!(conflict.multiplier_units, 100);
        assert_eq!(conflict.warnings.len(), 2);
    }

    #[test]
    fn decimal_scaling_rounds_half_up_without_binary_float_drift() {
        assert_eq!(scaled_decimal_half_up(0.01, 9), Some(10_000_000));
        assert_eq!(scaled_decimal_half_up(6.3, 9), Some(6_300_000_000));
        assert_eq!(scaled_decimal_half_up(12.3456, 4), Some(123_456));
        assert_eq!(scaled_decimal_half_up(0.00005, 4), Some(1));
        assert_eq!(scaled_decimal_half_up(0.00004999, 4), Some(0));
        assert_eq!(scaled_decimal_half_up(f64::NAN, 4), None);
    }

    #[test]
    fn display_name_overrides_filter_malformed_entries_and_last_valid_wins() {
        let legacy_id = "c8a7cf95111db2ad985f9449998de3b8c5f8b9460a28624f7d91d16266369aa2";
        let policy = resolve_company_display_name_overrides(&CompanyDisplayNameSettingsInputV1 {
            chinese_overrides: Some(format!(
                "company.a=旧名;company.a=新名; broken; other=无效; company.b=; {legacy_id}=旧编号公司; name:天工集团=新天工智造"
            )),
            english_overrides: Some(
                "company.a=Old;company.a=New; company.b=Blue Sea Two; name:TianGong Group=New TianGong Works".to_owned(),
            ),
        });
        assert_eq!(
            policy.chinese.get("company.a").map(String::as_str),
            Some("新名")
        );
        assert!(!policy.chinese.contains_key("other"));
        assert!(!policy.chinese.contains_key("company.b"));
        assert_eq!(
            policy.chinese.get(legacy_id).map(String::as_str),
            Some("旧编号公司")
        );
        assert_eq!(
            policy.chinese.get("name:天工集团").map(String::as_str),
            Some("新天工智造")
        );
        assert_eq!(
            policy.english.get("company.a").map(String::as_str),
            Some("New")
        );
        assert_eq!(
            policy.english.get("company.b").map(String::as_str),
            Some("Blue Sea Two")
        );
        assert_eq!(
            policy
                .english
                .get("name:TianGong Group")
                .map(String::as_str),
            Some("New TianGong Works")
        );
        assert!(resolve_company_display_name_overrides(
            &CompanyDisplayNameSettingsInputV1::default()
        )
        .chinese
        .is_empty());
    }

    #[test]
    fn catalog_name_overrides_map_stable_ids_and_rollback_invalid_values() {
        let policy = resolve_company_catalog_name_overrides(&CompanyCatalogNameSettingsInputV1 {
            player_civil: Some("  天穹民生  ".to_owned()),
            player_resources: Some("   ".to_owned()),
            player_industry: Some("苍穹工业".to_owned()),
            ..CompanyCatalogNameSettingsInputV1::default()
        });
        assert!(policy.warnings.is_empty());
        assert_eq!(
            policy
                .overrides
                .get("company.v1.852892ba1e598f273237d8e550262ff5047bb6afc31c8daa41356e2e00207ab1")
                .map(String::as_str),
            Some("天穹民生")
        );
        assert_eq!(
            policy
                .overrides
                .get("company.v1.24641080df820b4fb4a8adcc1d12b7edc44a989e5909de6b6f0ed494ae5b0b01")
                .map(String::as_str),
            Some("天穹民生")
        );
        assert_eq!(
            policy
                .overrides
                .get("company.v1.595c4370287b21e9319b4714e8d1639a0f3bcceadc91d048cff75ffa8c4d48dc")
                .map(String::as_str),
            Some("天穹民生")
        );
        assert_eq!(
            policy
                .overrides
                .get("company.v1.346371f7ea5033aa6ce7667ea65c4ea533d8785abacbf20a7b7a54ce66d1d747")
                .map(String::as_str),
            Some("苍穹工业")
        );
        assert_eq!(
            policy
                .overrides
                .get("company.v1.d773734af431357f5de6587a78422ff5b754cfc8467da3394e1cf246a52168cd")
                .map(String::as_str),
            Some("苍穹工业")
        );
        assert_eq!(policy.overrides.len(), 5);
        assert!(!policy.overrides.contains_key(
            "company.v1.ffb53de6a0cafa526ba014cd7743abf63d867e8157d54473c075eefce0f9e171"
        ));

        let invalid = resolve_company_catalog_name_overrides(&CompanyCatalogNameSettingsInputV1 {
            player_civil: Some("合法名称".to_owned()),
            player_resources: Some("非法\n名称".to_owned()),
            ..CompanyCatalogNameSettingsInputV1::default()
        });
        assert!(invalid.overrides.is_empty());
        assert_eq!(
            invalid.warnings,
            vec!["COMPANY_CATALOG_NAME_OVERRIDE_INVALID"]
        );

        let frontier = resolve_company_catalog_name_overrides(&CompanyCatalogNameSettingsInputV1 {
            player_frontier: Some("边疆探索".to_owned()),
            ..CompanyCatalogNameSettingsInputV1::default()
        });
        assert!(frontier.overrides.is_empty());
        assert_eq!(
            frontier.warnings,
            vec!["COMPANY_CATALOG_NAME_OVERRIDE_FRONTIER_RETIRED"]
        );
    }

    #[test]
    fn stock_only_product_scope_defaults_true_and_honors_false() {
        assert!(resolve_stock_only_product_scope(None));
        assert!(resolve_stock_only_product_scope(Some(true)));
        assert!(!resolve_stock_only_product_scope(Some(false)));
    }
}
