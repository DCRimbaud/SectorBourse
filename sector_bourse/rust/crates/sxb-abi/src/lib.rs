//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/lib.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   导出 ABI41 的普通 C/JNI 入口；生产 live 使用 16 字节 FlatBuffers typed 帧与显式分片，
//!   legacy/shadow 边界保留有界 UTF-8/DirectByteBuffer 调度。
//!
//! 边界与不变量：
//!   JNI panic 不得越过 extern 边界；每个 handle 只能由其所属线程使用，generation/sequence
//!   必须匹配；仅市场日切可通过一次性 worker 租约临时移交 owner，租约外跨线程仍失败关闭。
//!   缓冲区和 handle 只在调用期间借用，返回值必须遵守固定字节上限。
//!   ABI59/60/89/105 的 NPC bootstrap 估值、估值投影与流动性旧槽位不再分派，调用返回
//!   STATUS_INVALID_OPERATION；替代入口统一为无状态 ABI126。
//!   ABI112 ledger snapshot digest 槽位不再分派，任何调用返回 STATUS_INVALID_OPERATION；
//!   权威账本交易只通过 typed camelCase 对象回传，金额为 minor units、数量为 units。
//!   公司生命周期命令、只读与迁移共享 camelCase typed 快照对象，由 Rust 重建并校验哈希闭包。
//!   ABI126 以无状态单入口统一承载 NPC equity bootstrap 计划、fallback 和冻结策略读取。
//!   ABI129 以无状态单入口统一归一玩家运行时设置并返回逐项回退诊断。
//!   ABI130 以无状态单入口统一冻结、规范编解码开局配置并核对估值政策版本与哈希。
//!   ABI131 以无状态单入口把经济快照、公司投影与公开事件合成为公开市场信号批次。
//!   ABI132 原子写入影响市场信号的公开事件事实；ABI133 只读返回当前及前一游戏日的信号窗口。
//!   ABI134 以无状态单入口把终端票据类型、报价、杠杆与高级条款构造成完整现金订单命令。
//!   ABI135 以无状态单入口承载图表移动平均、MACD、KDJ、价格轴整档刻度与轴模型纯计算。
//!   ABI136 以无状态单入口承载图表周期投影、视口、价格轴、覆盖层、事件标记与渲染序列投影。
//!   ABI138 以无状态单入口承载经济分类、五类游戏观察来源哈希/停产证据批量投影与公司日观察装配。
//!   ABI139 以无状态单入口组合管理事件、已持久化事件与经济事实并生成生产公开市场信号批次。
//!   ABI140 以无状态单入口承载玩家诊断命令解析、用法、报告与紧凑失败摘要渲染。
//!   ABI141 以无状态单入口派生参与者模型 tick 投影、事件应用和闭合规范哈希。
//!   ABI142 以无状态单入口投影行情周期的回看窗口与 committed 历史样本预算。
//!   ABI143 以无状态单入口投影订单整数数量规则、现金买入预占与最大可买数量。
//!   ABI144–147 承载会话独占诊断句柄打开、宿主故障 incident 捕获、显式刷盘恢复与关闭；
//!   ABI148–154 承载会话市场/工作台/Presenter、日终、钱包、公司新闻档案与市场订单风险聚合投影；
//!   live 请求顶层 `diagnosticSessionHandleId` 在原生请求边界自动记录 flight 与故障 incident。
//!
//! 已知风险：
//!   大响应仍可能分配大量内存；测试专用影子入口不属于正式存档权威。
//!
//! 最近修改：2027-01-02
//! SXB-RUST-FILE-HEADER:END
#![allow(unsafe_code)] // 安全性：导出的 JNI 函数必须使用平台 C ABI 属性。
#![deny(missing_docs)]

use jni::errors::ThrowRuntimeExAndDefault;
use jni::objects::{JByteBuffer, JClass, JString};
use jni::sys::{jint, jlong, jstring};
use jni::EnvUnowned;
use serde::{Deserialize, Serialize};
#[cfg(test)]
use std::thread;
use sxb_statestore::{
    decode_root, decode_save_attempt_recovery, encode_save_attempt_recovery,
    SaveAttemptSettlementCasV1, SaveAttemptSettlementRequestV1, SaveAttemptSettlementStatusV1,
    SAVE_ATTEMPT_SIDECAR_KEY,
};
mod buffer_bridge;
mod generation_assembly_shadow;
mod live_protocol_jni;
mod live_protocol_result_models;
mod live_runtime_campaign_start_configuration;
mod live_runtime_cash_order_ticket_factory;
mod live_runtime_company_lifecycle_wire;
mod live_runtime_diagnostic_report;
mod live_runtime_diagnostics;
mod live_runtime_economy_observation_assembly;
mod live_runtime_fill_impact_transition;
mod live_runtime_fill_market_state_transition;
mod live_runtime_handle;
mod live_runtime_industry_disruption_valuation;
mod live_runtime_ledger_wire;
mod live_runtime_market_lane_set_transition;
mod live_runtime_market_lane_transition;
mod live_runtime_npc_equity_bootstrap_plan;
mod live_runtime_operation_context;
mod live_runtime_participant_derived_tick;
mod live_runtime_participant_market;
mod live_runtime_participant_market_bootstrap;
mod live_runtime_player_settings_policy;
mod live_runtime_price_chart_calculations;
mod live_runtime_price_chart_projections;
mod live_runtime_production_public_signal_assembly;
mod live_runtime_runtime_composition_identity;
mod live_runtime_wallet_credit_limit_policy;
mod stateful_shadow;

/// 当前 Sector Bourse 原生 ABI 版本。
pub const ABI_VERSION: u32 = 41;

const MAX_STATEFUL_RESPONSE_UTF8_BYTES: usize = 16 * 1024 * 1024;
const BUFFER_OPERATION_CREATE: jint = 0;
const BUFFER_OPERATION_OPEN: jint = 1;
const BUFFER_OPERATION_COMMAND: jint = 2;
const BUFFER_OPERATION_SAVE: jint = 3;
const BUFFER_OPERATION_SNAPSHOT: jint = 4;
const BUFFER_OPERATION_CLOSE: jint = 5;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_INITIALIZE: jint = 0;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_RESTORE: jint = 1;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PREVIEW: jint = 2;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_SUBMIT: jint = 3;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_CANCEL: jint = 4;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_SET_QUOTES: jint = 5;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_ADVANCE_TICK: jint = 6;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_SNAPSHOT: jint = 7;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_CLOSE: jint = 8;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_VIEW: jint = 9;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_RISK: jint = 10;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_ACCOUNT_SNAPSHOT: jint = 11;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_ORDER_SNAPSHOT: jint = 12;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_COMMIT_LEDGER: jint = 13;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_SETTLE_TERMINATION: jint = 14;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_TERMINATION_RECEIPT: jint = 15;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_RESERVE_MARGIN_CAPACITY: jint = 16;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_SETTLE_MARGIN_CAPACITY: jint = 17;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PREVIEW_MARGIN_LONG: jint = 18;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_SUBMIT_MARGIN_LONG: jint = 19;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_BORROW_POOLS: jint = 20;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PREVIEW_OPEN_SHORT: jint = 21;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_SUBMIT_OPEN_SHORT: jint = 22;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PREVIEW_CLOSE_SHORT: jint = 23;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_SUBMIT_CLOSE_SHORT: jint = 24;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_RECALL_BORROW: jint = 25;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_EXECUTE_BUY_IN: jint = 26;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_ACCRUE_BORROW_FEE: jint = 27;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_REPAY_DEBT: jint = 28;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_CATALOG: jint = 29;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_PRODUCT_CATALOG: jint = 30;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_CATALOG: jint = 31;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_REPLACE_PRODUCT_INDICES: jint = 32;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_CURRENT_COMMODITY_CONTRACTS: jint = 33;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_QUOTES: jint = 34;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_PRODUCT_QUOTES: jint = 35;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_QUOTES: jint = 36;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_PRODUCT_QUOTE_SNAPSHOT: jint = 37;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_PRODUCT_INDEX_LEVELS: jint = 38;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_FUND_COMMAND: jint = 39;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_FUND_SNAPSHOT: jint = 40;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_FUND_VIEW: jint = 41;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_DIVIDEND_COMMAND: jint = 42;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_DIVIDEND_SNAPSHOT: jint = 43;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_DIVIDEND_VIEW: jint = 44;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PREVIEW_COMMODITY_ORDER: jint = 45;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION: jint = 46;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_CLOSE_COMMODITY_POSITION: jint = 47;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_MARK_COMMODITY_CONTRACTS: jint = 48;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_SETTLE_COMMODITY_EXPIRY: jint = 49;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_COMMODITY_BOOK: jint = 50;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_OFFICIAL_CLOSE_HISTORY: jint = 51;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_DAY_CONSUMED: jint = 52;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_SET_EXTERNAL_QUOTES: jint = 53;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_HAS_COMMITTED_TRANSACTION: jint = 54;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_ADVANCE_AND_SET_EXTERNAL_QUOTES: jint = 55;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_REKEY_COMPANY_CATALOG_HISTORY: jint = 56;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_COMPANY_VALUATION: jint = 57;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_CONVERGE_FUNDAMENTAL_PRICE: jint = 58;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERIOD_RETURN_REFERENCE: jint = 61;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PARSE_PRICE_DIRECTION_COLOR_CONVENTION: jint = 62;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_FORMAT_CREDIT_AMOUNT: jint = 63;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CATALOG_CANDIDATES: jint = 64;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_ATTRIBUTION: jint = 65;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_ESTIMATE_STOCK_LIQUIDATION_PRICE: jint = 66;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_CASH_SELLABLE_QUANTITY: jint = 67;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_FORMAT_HOLDING_AVERAGE_COST: jint = 68;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_PLAYER_MARKET_IMPACT: jint = 69;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_CALCULATE_MARKET_LIQUIDITY_BOOTSTRAP: jint = 70;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PARSE_PLAYER_NUMERIC_INPUT: jint = 71;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_ALLOCATE_ECONOMY_METRIC: jint = 72;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD: jint = 73;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_MARKET_RETURN_PRESENTATION: jint = 74;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CATALOG_ELIGIBILITY: jint = 75;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_MONTHLY_DIVIDEND_INCOME: jint = 76;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_RISK_EVENT_TIMELINE: jint = 77;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CONDITION_NEWS_ROWS: jint = 78;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_COMPANY_NEWS_FEED: jint = 79;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_DIVIDEND_UI: jint = 80;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_DIVIDEND_UI_VIEW: jint = 81;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_PRICE_CHART_TRADE_SUMMARY: jint = 82;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_INTERPRET_PUBLIC_MARKET_SIGNAL: jint = 83;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_RESOLVE_TERMINAL_DISPLAY_SETTINGS: jint = 84;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_NORMALIZE_TERMINAL_ACCEPTANCE_CHECK: jint = 85;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_TERMINAL_ACCEPTANCE_REPORT: jint = 86;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_EVALUATE_COMMITTED_STOCK_RISK: jint = 87;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_CLASSIFY_ECONOMY_SECTORS: jint = 88;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PLAN_PRODUCT_INDEX_DEFINITIONS: jint = 90;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_SIGNAL: jint = 92;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_ACCUMULATE_PARTICIPANT_DAY: jint = 93;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PREPARE_OPENING_BALANCE_BOOTSTRAP: jint = 94;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_FLOW: jint = 95;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_CONFLICT_ADAPTATION: jint = 96;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PREPARE_PARTICIPANT_MARKET_DAY_PLAN: jint = 97;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_SELECT_PARTICIPANT_MARKET_SIGNALS: jint = 98;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_RESOLVE_DEFAULT_PARTICIPANT_FLOW_POLICY: jint = 99;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_COMPANY_LIFECYCLE_COMMAND: jint = 100;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_COMPANY_LIFECYCLE_SNAPSHOT: jint = 101;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_PROJECT_ECONOMY_COMPANY: jint = 102;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_TRANSITION_MARKET_PRICE: jint = 103;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_CALCULATE_MARKET_DAY_OPEN_QUOTE: jint = 104;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_EVALUATE_INDUSTRY_DISRUPTION_VALUATION: jint = 106;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_TRANSITION_MARKET_LANE: jint = 107;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_TRANSITION_FILL_IMPACT: jint = 108;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_TRANSITION_FILL_MARKET_STATE: jint = 109;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_MIGRATE_COMPANY_CATALOG_LIFECYCLE: jint = 110;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_TRANSITION_MARKET_LANE_SET: jint = 111;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_DERIVE_RUNTIME_COMPOSITION_IDENTITY: jint = 113;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME: jint = 114;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW: jint = 115;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_OBSERVE_COMPANY_DAY: jint = 116;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_ADVANCE_MARKET_SESSION: jint = 117;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_TERMINATION_COMMAND: jint = 118;
#[cfg(test)]
const LIVE_BUFFER_OPERATION_READ_TERMINATION_STATE: jint = 119;
/// ABI120：把完整 `LiveCommittedStateV1` 导出为单个 `sector_bourse.save` 不透明文本；请求为空，
/// 不推进 sequence，结果位于 `result.singleKeySnapshot`。
pub const LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT: jint = 120;
/// ABI121：把 ABI120 导出的 `SXB1:` 文本作为原样请求，完整解码并通过全部域交叉校验后原子创建
/// 新 handle，保留 observation 与 sequence；不接受 JSON 包装或旧多字段恢复载荷。
pub const LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT: jint = 121;
/// ABI122：从同一 committed observation 返回闭合市场、公司、停产、新闻、账户、订单、风险与
/// Rust 持有价格历史窗口。
pub const LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_SNAPSHOT: jint = 122;
/// ABI123：以一次 Rust 命令完成 NPC 退市终止事件、参考价、计划、报价、哈希闭合与结算回执。
pub const LIVE_BUFFER_OPERATION_EXECUTE_NPC_TERMINATION: jint = 123;
/// ABI124：读取 Rust handle 持有的有界 committed 价格历史样本。
pub const LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY: jint = 124;
/// ABI125：owner 线程钱包短事务，覆盖 PREPARE、COMPLETE_EFFECT、显式补偿与只读状态。
pub const LIVE_BUFFER_OPERATION_WALLET_SHORT_TRANSACTION: jint = 125;
/// ABI126：无状态 NPC 股票 bootstrap 计划、公开市场 fallback、估值政策与生命周期策略。
pub const LIVE_BUFFER_OPERATION_PLAN_NPC_EQUITY_BOOTSTRAP: jint = 126;
/// ABI127：无状态解析钱包信用额度策略。
pub const LIVE_BUFFER_OPERATION_RESOLVE_WALLET_CREDIT_LIMIT: jint = 127;
/// ABI128：无状态判定余额是否符合冻结的钱包信用额度策略。
pub const LIVE_BUFFER_OPERATION_EVALUATE_WALLET_CREDIT_LIMIT: jint = 128;
/// ABI129：无状态归一玩家可见运行时设置（市场、公司、订单、指数、终端交易与商品合约）。
pub const LIVE_BUFFER_OPERATION_RESOLVE_PLAYER_SETTINGS_POLICY: jint = 129;
/// ABI130：无状态冻结、规范编解码战役开局配置并核对估值政策版本与哈希。
pub const LIVE_BUFFER_OPERATION_CAMPAIGN_START_CONFIGURATION: jint = 130;
/// ABI131：无状态把经济快照、公司投影与公开事件观察合成为按标的分组的公开市场信号批次。
pub const LIVE_BUFFER_OPERATION_ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES: jint = 131;
/// ABI132：以来源哈希幂等写入公开事件事实，并在内容变化时原子更新 committed 状态。
pub const LIVE_BUFFER_OPERATION_RECORD_PUBLIC_EVENT: jint = 132;
/// ABI133：只读返回当前及前一游戏日仍可参与市场信号的公开事件事实。
pub const LIVE_BUFFER_OPERATION_READ_PENDING_PUBLIC_EVENTS: jint = 133;
/// ABI134：无状态把终端票据类型、已提交报价或显式条件字段构造成完整现金订单命令。
pub const LIVE_BUFFER_OPERATION_CREATE_CASH_ORDER_TICKET: jint = 134;
/// ABI135：无状态计算图表移动平均、MACD、KDJ、价格轴整档刻度与轴模型锚点。
pub const LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART: jint = 135;
/// ABI136：无状态计算图表周期投影、时间/价格视口、覆盖层、事件标记与渲染序列。
pub const LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART_PROJECTION: jint = 136;
/// ABI137：无状态编排参与者市场日初 bootstrap、流投影、冲突状态和上下文哈希。
pub const LIVE_BUFFER_OPERATION_BOOTSTRAP_PARTICIPANT_MARKET_DAY: jint = 137;
/// ABI138：无状态完成原始市场经济分类、公司投影、覆盖集合与停产证据装配。
pub const LIVE_BUFFER_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION: jint = 138;
/// ABI139：无状态组合管理事件、已持久化事件与经济投影并生成生产公开市场信号批次。
pub const LIVE_BUFFER_OPERATION_ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS: jint = 139;
/// ABI140：无状态解析玩家只读诊断命令、返回用法、渲染持久化摘要或编码紧凑失败摘要。
pub const LIVE_BUFFER_OPERATION_RESOLVE_DIAGNOSTICS: jint = 140;
/// ABI141：无状态派生参与者模型 tick 投影、事件应用与闭合规范哈希。
pub const LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_DERIVED_TICK: jint = 141;
/// ABI142：无状态投影行情周期回看窗口与 committed 历史样本预算。
pub const LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE: jint = 142;
/// ABI143：无状态投影订单整数数量规则、现金买入预占与最大可买数量。
pub const LIVE_BUFFER_OPERATION_PROJECT_ORDER_TICKET_QUANTITY: jint = 143;
/// ABI144：打开单个 Campaign 会话独占的诊断句柄并恢复固定配额 incident store。
pub const LIVE_BUFFER_OPERATION_OPEN_DIAGNOSTIC_SESSION: jint = 144;
/// ABI145：捕获 Java 宿主侧故障边界、更新重复 incident 累计并发布不可变 incident 包。
pub const LIVE_BUFFER_OPERATION_CAPTURE_DIAGNOSTIC_INCIDENT: jint = 145;
/// ABI146：显式恢复 incident store 并原子写出可离线解析的最后完整 flight 快照。
pub const LIVE_BUFFER_OPERATION_FLUSH_DIAGNOSTIC_SESSION: jint = 146;
/// ABI147：关闭诊断句柄并留下永久关闭水位，迟到回调不得写入或复活新会话。
pub const LIVE_BUFFER_OPERATION_CLOSE_DIAGNOSTIC_SESSION: jint = 147;
#[cfg(test)]
const MAX_LIVE_RUNTIME_RESPONSE_UTF8_BYTES: usize = 192 * 1024 * 1024;

/// 通过普通 C 符号返回原生 ABI 版本，供构建探针读取。
#[unsafe(no_mangle)]
pub extern "C" fn sxb_abi_version() -> u32 {
    ABI_VERSION
}

/// 通过 JNI 返回原生 ABI 版本。
///
/// Java 侧由 `org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge`
/// 声明 `static native int abiVersion();`，该符号只返回编译期固定的 ABI 版本。
///
/// `with_env` 守卫安装 jni-rs 的 panic 到异常转换边界；panic 不得穿过 `extern "system"`。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_abiVersion<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
) -> jint {
    unowned_env
        .with_env(|_env| -> Result<jint, jni::errors::Error> {
            jint::try_from(ABI_VERSION)
                .map_err(|_| jni::errors::Error::JniCall(jni::errors::JniError::Unknown))
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 返回当前仍活动的 live handle 数量，供真实 JNI 生命周期探针核验关闭不泄漏。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_activeLiveHandleCountNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
) -> jlong {
    unowned_env
        .with_env(|_env| -> Result<jlong, jni::errors::Error> {
            Ok(jlong::try_from(live_runtime_handle::active_handle_count()).unwrap_or(jlong::MAX))
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 执行一次仅测试用的保存尝试 CAS 影子，不接触生产状态。
///
/// 请求是有界 JSON 对象，包含精确的 sidecar、根、下一记录文本和调用方预期的 CAS 身份。
/// 返回 JSON 只用于诊断，不会被游戏加载，也不会选择正式存档或释放生产写入屏障。
///
/// # 错误
///
/// JNI 边界把无效输入和原生失败转换为 JSON 结果或 Java 运行时错误；panic 不得越过
/// `extern "system"`。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_settleSaveAttemptShadow<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    request_json: JString<'caller>,
) -> jstring {
    unowned_env
        .with_env(|env| -> jni::errors::Result<jstring> {
            let request = request_json.try_to_string(env)?;
            let result = shadow_settlement(&request);
            let output = env.new_string(result)?;
            Ok(output.into_raw())
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 执行一次仅测试用的六域生成装配和根最后写入计划影子。
///
/// 请求是有界 JSON，包含 generation、保存尝试身份、精确六域载荷、规范根模板和显式根技术字段。
/// 结果只用于诊断，绝不写入映射或选择生产根。
///
/// # 错误
///
/// JNI 转换失败会变成 Java 运行时异常；值级失败返回写入数量为零的稳定 JSON 结果。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_assembleGenerationShadow<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    request_json: JString<'caller>,
) -> jstring {
    unowned_env
        .with_env(|env| -> jni::errors::Result<jstring> {
            let request = request_json.try_to_string(env)?;
            let result = generation_assembly_shadow::shadow_generation_assembly(&request);
            let output = env.new_string(result)?;
            Ok(output.into_raw())
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 通过旧版字符串边界创建有状态内存影子句柄。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_createStatefulShadowNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    request_json: JString<'caller>,
) -> jstring {
    unowned_env
        .with_env(|env| -> jni::errors::Result<jstring> {
            let request = request_json.try_to_string(env)?;
            let result = stateful_shadow::create(&request);
            Ok(env.new_string(result)?.into_raw())
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 通过旧版字符串边界打开有状态内存影子句柄。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_openStatefulShadowNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
) -> jstring {
    unowned_env
        .with_env(|env| -> jni::errors::Result<jstring> {
            let result = stateful_shadow::open(handle_id.max(0) as u64);
            Ok(env.new_string(result)?.into_raw())
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 通过旧版字符串边界应用一个命令。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_commandStatefulShadowNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
    request_json: JString<'caller>,
) -> jstring {
    unowned_env
        .with_env(|env| -> jni::errors::Result<jstring> {
            let request = request_json.try_to_string(env)?;
            let result = stateful_shadow::command(handle_id.max(0) as u64, &request);
            Ok(env.new_string(result)?.into_raw())
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 通过旧版字符串边界保存有状态影子句柄。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_saveStatefulShadowNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
    request_json: JString<'caller>,
) -> jstring {
    unowned_env
        .with_env(|env| -> jni::errors::Result<jstring> {
            let request = request_json.try_to_string(env)?;
            let result = stateful_shadow::save(handle_id.max(0) as u64, &request);
            Ok(env.new_string(result)?.into_raw())
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 通过旧版字符串边界返回有状态影子快照。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_snapshotStatefulShadowNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
) -> jstring {
    unowned_env
        .with_env(|env| -> jni::errors::Result<jstring> {
            let result = stateful_shadow::snapshot(handle_id.max(0) as u64);
            Ok(env.new_string(result)?.into_raw())
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 通过旧版字符串边界关闭有状态影子句柄。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_closeStatefulShadowNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
) -> jstring {
    unowned_env
        .with_env(|env| -> jni::errors::Result<jstring> {
            let result = stateful_shadow::close(handle_id.max(0) as u64);
            Ok(env.new_string(result)?.into_raw())
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 通过调用方持有的直接 UTF-8 缓冲区执行一个有状态操作。
///
/// 请求长度由调用方显式给出，不得超过请求缓冲区容量。响应能放入当前缓冲区时直接写入；
/// 否则返回 [`buffer_bridge::STATUS_RESPONSE_TOO_SMALL`]，并把精确所需字节数写入响应前四个字节。
/// 两个缓冲区在整个 JNI 调用期间必须保持有效且不得被并发修改；Rust 返回后不保留任何指针。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_invokeStatefulShadowBufferNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
    operation: jint,
    request_length: jint,
    request_buffer: JByteBuffer<'caller>,
    response_buffer: JByteBuffer<'caller>,
) -> jint {
    unowned_env
        .with_env(|env| -> jni::errors::Result<jint> {
            let request_length = match usize::try_from(request_length) {
                Ok(length) if length <= stateful_shadow::MAX_STATEFUL_REQUEST_BYTES => length,
                _ => return Ok(buffer_bridge::STATUS_INVALID_REQUEST),
            };
            let request_capacity = env.get_direct_buffer_capacity(&request_buffer)?;
            if request_length > request_capacity {
                return Ok(buffer_bridge::STATUS_INVALID_REQUEST);
            }
            let request_address = if request_length == 0 {
                std::ptr::null_mut()
            } else {
                env.get_direct_buffer_address(&request_buffer)?
            };
            if request_length > 0 && request_address.is_null() {
                return Ok(buffer_bridge::STATUS_INVALID_BUFFER);
            }
            // 安全性：JNI 调用已证明直接缓冲区至少有 `request_length` 字节。
            // Java 包装保持缓冲区存活，并在本次调用期间不得并发访问。
            let request_bytes: &[u8] = if request_length == 0 {
                &[]
            } else {
                unsafe { std::slice::from_raw_parts(request_address, request_length) }
            };
            let request_text = match buffer_bridge::request_text(request_bytes) {
                Ok(text) => text,
                Err(status) => return Ok(status),
            };
            let handle_id = match u64::try_from(handle_id) {
                Ok(handle_id) => handle_id,
                Err(_) => return Ok(buffer_bridge::STATUS_INVALID_REQUEST),
            };
            let output =
                match dispatch_stateful_buffer_operation(handle_id, operation, request_text) {
                    Ok(output) => output,
                    Err(status) => return Ok(status),
                };
            if output.len() > MAX_STATEFUL_RESPONSE_UTF8_BYTES {
                return Ok(buffer_bridge::STATUS_RESPONSE_TOO_LARGE);
            }

            let response_capacity = env.get_direct_buffer_capacity(&response_buffer)?;
            let response_address = if response_capacity == 0 {
                std::ptr::null_mut()
            } else {
                env.get_direct_buffer_address(&response_buffer)?
            };
            if response_capacity > 0 && response_address.is_null() {
                return Ok(buffer_bridge::STATUS_INVALID_BUFFER);
            }
            // 安全性：JNI 调用已证明直接缓冲区有 `response_capacity` 个可写字节。
            // 返回指针只可在此原生方法返回前使用。
            let response_bytes: &mut [u8] = if response_capacity == 0 {
                &mut []
            } else {
                unsafe { std::slice::from_raw_parts_mut(response_address, response_capacity) }
            };
            Ok(buffer_bridge::write_utf8_response(&output, response_bytes))
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 通过调用方持有的直接字节缓冲区执行 typed FlatBuffers live 操作。
///
/// 单个调用接收一个编码 envelope，并写入首个响应 envelope；较大响应会在当前线程排队，
/// 由 `pullLiveProtocolFrameNative` 逐帧拉取。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_invokeLiveProtocolFrameNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
    request_length: jint,
    request_buffer: JByteBuffer<'caller>,
    response_buffer: JByteBuffer<'caller>,
) -> jint {
    unowned_env
        .with_env(|env| -> jni::errors::Result<jint> {
            let request_length = match usize::try_from(request_length) {
                Ok(length) if length > 0 && length <= sxb_protocol::MAX_ENCODED_FRAME_BYTES => {
                    length
                }
                _ => return Ok(buffer_bridge::STATUS_INVALID_REQUEST),
            };
            let request_capacity = env.get_direct_buffer_capacity(&request_buffer)?;
            if request_length > request_capacity {
                return Ok(buffer_bridge::STATUS_INVALID_REQUEST);
            }
            let request_address = env.get_direct_buffer_address(&request_buffer)?;
            if request_address.is_null() {
                return Ok(buffer_bridge::STATUS_INVALID_BUFFER);
            }
            // 安全性：JNI 已证明请求直接缓冲至少有 request_length 个可读字节，
            // 且该切片不跨 JNI 调用存活。
            let request_bytes =
                unsafe { std::slice::from_raw_parts(request_address, request_length) };
            let handle_id = match u64::try_from(handle_id) {
                Ok(value) => value,
                Err(_) => return Ok(buffer_bridge::STATUS_INVALID_REQUEST),
            };
            let response_capacity = env.get_direct_buffer_capacity(&response_buffer)?;
            let response_address = if response_capacity == 0 {
                std::ptr::null_mut()
            } else {
                env.get_direct_buffer_address(&response_buffer)?
            };
            if response_capacity > 0 && response_address.is_null() {
                return Ok(buffer_bridge::STATUS_INVALID_BUFFER);
            }
            // 安全性：JNI 已证明响应直接缓冲有 response_capacity 个可写字节；
            // Rust 不保留该指针。
            let response_bytes = if response_capacity == 0 {
                &mut []
            } else {
                unsafe { std::slice::from_raw_parts_mut(response_address, response_capacity) }
            };
            Ok(live_protocol_jni::invoke_to_buffer(
                handle_id,
                request_bytes,
                sxb_protocol::MAX_LOGICAL_FRAME_BYTES,
                response_bytes,
            ))
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 拉取当前线程上一条 typed 响应尚未消费的下一帧；没有待取帧时返回 0。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_pullLiveProtocolFrameNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
    response_buffer: JByteBuffer<'caller>,
) -> jint {
    unowned_env
        .with_env(|env| -> jni::errors::Result<jint> {
            let handle_id = match u64::try_from(handle_id) {
                Ok(value) => value,
                Err(_) => return Ok(buffer_bridge::STATUS_INVALID_REQUEST),
            };
            let capacity = env.get_direct_buffer_capacity(&response_buffer)?;
            let address = if capacity == 0 {
                std::ptr::null_mut()
            } else {
                env.get_direct_buffer_address(&response_buffer)?
            };
            if capacity > 0 && address.is_null() {
                return Ok(buffer_bridge::STATUS_INVALID_BUFFER);
            }
            // 安全性：JNI 已证明响应直接缓冲可写 capacity 字节，指针不跨调用保留。
            let response_bytes = if capacity == 0 {
                &mut []
            } else {
                unsafe { std::slice::from_raw_parts_mut(address, capacity) }
            };
            Ok(live_protocol_jni::pull_to_buffer(handle_id, response_bytes))
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 清理当前线程指定 handle 尚未拉完的协议响应帧。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_clearLiveProtocolPendingNative<
    'caller,
>(
    _unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
) {
    if let Ok(handle_id) = u64::try_from(handle_id) {
        live_protocol_jni::clear_pending(handle_id);
    }
}

/// 由 live handle owner 签发一次性 worker 租约；成功返回正整数令牌，失败返回负状态码。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_beginLiveHandleLeaseNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
) -> jlong {
    unowned_env
        .with_env(|_env| -> Result<jlong, jni::errors::Error> {
            let handle_id = match u64::try_from(handle_id) {
                Ok(value) if value > 0 => value,
                _ => {
                    return Ok(i64::from(
                        live_runtime_handle::HandleLeaseError::NotFound.status_code(),
                    ))
                }
            };
            Ok(
                match live_runtime_handle::begin_handle_worker_lease(handle_id) {
                    Ok(token) => i64::try_from(token).unwrap_or_else(|_| {
                        i64::from(live_runtime_handle::HandleLeaseError::Exhausted.status_code())
                    }),
                    Err(error) => i64::from(error.status_code()),
                },
            )
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 由 worker 线程认领已签发的租约；零表示成功，负值表示稳定失败分类。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_claimLiveHandleLeaseNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
    lease_token: jlong,
) -> jint {
    unowned_env
        .with_env(|_env| -> Result<jint, jni::errors::Error> {
            let (Ok(handle_id), Ok(lease_token)) =
                (u64::try_from(handle_id), u64::try_from(lease_token))
            else {
                return Ok(live_runtime_handle::HandleLeaseError::InvalidToken.status_code());
            };
            Ok(
                match live_runtime_handle::claim_handle_worker_lease(handle_id, lease_token) {
                    Ok(()) => 0,
                    Err(error) => error.status_code(),
                },
            )
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 由 worker 在租约作用域退出时归还原 owner；零表示成功，负值表示稳定失败分类。
#[unsafe(no_mangle)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_releaseLiveHandleLeaseNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
    lease_token: jlong,
) -> jint {
    unowned_env
        .with_env(|_env| -> Result<jint, jni::errors::Error> {
            let (Ok(handle_id), Ok(lease_token)) =
                (u64::try_from(handle_id), u64::try_from(lease_token))
            else {
                return Ok(live_runtime_handle::HandleLeaseError::InvalidToken.status_code());
            };
            Ok(
                match live_runtime_handle::release_handle_worker_lease(handle_id, lease_token) {
                    Ok(()) => 0,
                    Err(error) => error.status_code(),
                },
            )
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

/// 通过调用方持有的直接 UTF-8 缓冲区执行真实 live runtime 操作。
///
/// 变更操作在 live 句柄注册表内部受 generation/sequence 栅栏保护。快照响应在
/// `snapshotJson` 中嵌入精确规范 JSON；初始化和恢复还返回第一份规范快照。小响应缓冲区使用
/// 共享的所需长度重试协议。
#[unsafe(no_mangle)]
#[cfg(test)]
pub extern "system" fn Java_org_sectorbourse_adapters_starsector_nativebridge_SectorBourseNativeBridge_invokeLiveCashStockBufferNative<
    'caller,
>(
    mut unowned_env: EnvUnowned<'caller>,
    _class: JClass<'caller>,
    handle_id: jlong,
    operation: jint,
    request_length: jint,
    request_buffer: JByteBuffer<'caller>,
    response_buffer: JByteBuffer<'caller>,
) -> jint {
    unowned_env
        .with_env(|env| -> jni::errors::Result<jint> {
            let request_length = match usize::try_from(request_length) {
                Ok(length) if length <= live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES => {
                    length
                }
                _ => return Ok(buffer_bridge::STATUS_INVALID_REQUEST),
            };
            let request_capacity = env.get_direct_buffer_capacity(&request_buffer)?;
            if request_length > request_capacity {
                return Ok(buffer_bridge::STATUS_INVALID_REQUEST);
            }
            let request_address = if request_length == 0 {
                std::ptr::null_mut()
            } else {
                env.get_direct_buffer_address(&request_buffer)?
            };
            if request_length > 0 && request_address.is_null() {
                return Ok(buffer_bridge::STATUS_INVALID_BUFFER);
            }
            // 安全性：JNI 已证明直接缓冲区至少有 request_length 字节。Java 不得并发修改请求，
            // Rust 也绝不保留指针。
            let request_bytes: &[u8] = if request_length == 0 {
                &[]
            } else {
                unsafe { std::slice::from_raw_parts(request_address, request_length) }
            };
            let request_text = match buffer_bridge::request_text(request_bytes) {
                Ok(text) => text,
                Err(status) => return Ok(status),
            };
            let handle_id = match u64::try_from(handle_id) {
                Ok(handle_id) => handle_id,
                Err(_) => return Ok(buffer_bridge::STATUS_INVALID_REQUEST),
            };
            let response_capacity = env.get_direct_buffer_capacity(&response_buffer)?;
            let response_address = if response_capacity == 0 {
                std::ptr::null_mut()
            } else {
                env.get_direct_buffer_address(&response_buffer)?
            };
            if response_capacity > 0 && response_address.is_null() {
                return Ok(buffer_bridge::STATUS_INVALID_BUFFER);
            }
            // 安全性：JNI 已证明直接可写缓冲区有 response_capacity 字节。
            // 指针只可在此调用返回前使用。
            let response_bytes: &mut [u8] = if response_capacity == 0 {
                &mut []
            } else {
                unsafe { std::slice::from_raw_parts_mut(response_address, response_capacity) }
            };
            let owner = thread::current().id();
            if is_mutating_live_operation(operation) {
                if let Some(output) = buffer_bridge::take_pending_live_response(
                    owner,
                    handle_id,
                    operation,
                    request_text,
                ) {
                    let status = buffer_bridge::write_utf8_response(&output, response_bytes);
                    if status == buffer_bridge::STATUS_RESPONSE_TOO_SMALL {
                        buffer_bridge::store_pending_live_response(
                            owner,
                            handle_id,
                            operation,
                            request_text,
                            &output,
                        );
                    }
                    return Ok(status);
                }
            }
            // 新请求不再对应旧精确重试，先释放旧大响应，避免关闭或替换会话后继续驻留进程内存。
            buffer_bridge::clear_pending_live_response(owner);
            let output =
                match dispatch_live_runtime_buffer_operation(handle_id, operation, request_text) {
                    Ok(output) => output,
                    Err(status) => return Ok(status),
                };
            if output.len() > MAX_LIVE_RUNTIME_RESPONSE_UTF8_BYTES {
                return Ok(buffer_bridge::STATUS_RESPONSE_TOO_LARGE);
            }
            let status = buffer_bridge::write_utf8_response(&output, response_bytes);
            if status == buffer_bridge::STATUS_RESPONSE_TOO_SMALL
                && is_mutating_live_operation(operation)
            {
                buffer_bridge::store_pending_live_response(
                    owner,
                    handle_id,
                    operation,
                    request_text,
                    &output,
                );
            }
            Ok(status)
        })
        .resolve::<ThrowRuntimeExAndDefault>()
}

#[cfg(test)]
fn dispatch_live_runtime_buffer_operation(
    handle_id: u64,
    operation: jint,
    request: &str,
) -> Result<String, i32> {
    let outcome = live_runtime_handle::dispatch_with_operation_context(
        handle_id,
        operation,
        request,
        |payload| dispatch_live_runtime_buffer_operation_inner(handle_id, operation, payload),
    );
    live_runtime_diagnostics::record_live_dispatch(
        outcome.diagnostics_handle_id,
        handle_id,
        operation,
        &outcome,
    );
    outcome.output
}

#[cfg(test)]
fn dispatch_live_runtime_buffer_operation_inner(
    handle_id: u64,
    operation: jint,
    request: &str,
) -> Result<String, i32> {
    match operation {
        LIVE_BUFFER_OPERATION_INITIALIZE => Ok(live_runtime_handle::initialize(request)),
        LIVE_BUFFER_OPERATION_RESTORE => Ok(live_runtime_handle::restore(request)),
        LIVE_BUFFER_OPERATION_PREVIEW => Ok(live_runtime_handle::preview(handle_id, request)),
        LIVE_BUFFER_OPERATION_SUBMIT => Ok(live_runtime_handle::submit(handle_id, request)),
        LIVE_BUFFER_OPERATION_CANCEL => Ok(live_runtime_handle::cancel(handle_id, request)),
        LIVE_BUFFER_OPERATION_SET_QUOTES => Ok(live_runtime_handle::set_quotes(handle_id, request)),
        LIVE_BUFFER_OPERATION_ADVANCE_TICK => {
            Ok(live_runtime_handle::advance_tick(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_READ_VIEW => Ok(live_runtime_handle::read_view(handle_id, request)),
        LIVE_BUFFER_OPERATION_READ_RISK => Ok(live_runtime_handle::read_risk(handle_id, request)),
        LIVE_BUFFER_OPERATION_ACCOUNT_SNAPSHOT => {
            Ok(live_runtime_handle::account_snapshot(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_ORDER_SNAPSHOT => {
            Ok(live_runtime_handle::order_snapshot(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_COMMIT_LEDGER => {
            Ok(live_runtime_handle::commit_ledger(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_SETTLE_TERMINATION => {
            Ok(live_runtime_handle::settle_termination(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_READ_TERMINATION_RECEIPT => Ok(
            live_runtime_handle::read_termination_receipt(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_RESERVE_MARGIN_CAPACITY => Ok(
            live_runtime_handle::reserve_margin_capacity(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_SETTLE_MARGIN_CAPACITY => Ok(
            live_runtime_handle::settle_margin_capacity(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_PREVIEW_MARGIN_LONG => {
            Ok(live_runtime_handle::preview_margin_long(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_SUBMIT_MARGIN_LONG => {
            Ok(live_runtime_handle::submit_margin_long(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_READ_BORROW_POOLS => {
            Ok(live_runtime_handle::read_borrow_pools(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_PREVIEW_OPEN_SHORT => {
            Ok(live_runtime_handle::preview_open_short(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_SUBMIT_OPEN_SHORT => {
            Ok(live_runtime_handle::submit_open_short(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_PREVIEW_CLOSE_SHORT => {
            Ok(live_runtime_handle::preview_close_short(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_SUBMIT_CLOSE_SHORT => {
            Ok(live_runtime_handle::submit_close_short(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_RECALL_BORROW => {
            Ok(live_runtime_handle::recall_borrow(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_EXECUTE_BUY_IN => {
            Ok(live_runtime_handle::execute_buy_in(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_ACCRUE_BORROW_FEE => {
            Ok(live_runtime_handle::accrue_borrow_fee(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_REPAY_DEBT => Ok(live_runtime_handle::repay_debt(handle_id, request)),
        LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_CATALOG => Ok(
            live_runtime_handle::install_product_catalog(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_READ_PRODUCT_CATALOG => Ok(
            live_runtime_handle::read_product_catalog(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_CATALOG => Ok(
            live_runtime_handle::observe_product_catalog(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_REPLACE_PRODUCT_INDICES => Ok(
            live_runtime_handle::replace_product_indices(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_READ_CURRENT_COMMODITY_CONTRACTS => Ok(
            live_runtime_handle::read_current_commodity_contracts(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_QUOTES => Ok(
            live_runtime_handle::observe_product_quotes(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_READ_PRODUCT_QUOTES => {
            Ok(live_runtime_handle::read_product_quotes(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_QUOTES => Ok(
            live_runtime_handle::install_product_quotes(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_READ_PRODUCT_QUOTE_SNAPSHOT => Ok(
            live_runtime_handle::read_product_quote_snapshot(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_READ_PRODUCT_INDEX_LEVELS => Ok(
            live_runtime_handle::read_product_index_levels(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_FUND_COMMAND => {
            Ok(live_runtime_handle::fund_command(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_READ_FUND_SNAPSHOT => {
            Ok(live_runtime_handle::read_fund_snapshot(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_READ_FUND_VIEW => {
            Ok(live_runtime_handle::read_fund_view(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_DIVIDEND_COMMAND => {
            Ok(live_runtime_handle::dividend_command(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_READ_DIVIDEND_SNAPSHOT => Ok(
            live_runtime_handle::read_dividend_snapshot(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_READ_DIVIDEND_VIEW => {
            Ok(live_runtime_handle::read_dividend_view(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_PREVIEW_COMMODITY_ORDER => Ok(
            live_runtime_handle::preview_commodity_order(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION => Ok(
            live_runtime_handle::open_commodity_position(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_CLOSE_COMMODITY_POSITION => Ok(
            live_runtime_handle::close_commodity_position(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_MARK_COMMODITY_CONTRACTS => Ok(
            live_runtime_handle::mark_commodity_contracts(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_SETTLE_COMMODITY_EXPIRY => Ok(
            live_runtime_handle::settle_commodity_expiry(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_READ_COMMODITY_BOOK => {
            Ok(live_runtime_handle::read_commodity_book(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_READ_OFFICIAL_CLOSE_HISTORY => Ok(
            live_runtime_handle::read_official_close_history(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_READ_DAY_CONSUMED => {
            Ok(live_runtime_handle::read_day_consumed(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_SET_EXTERNAL_QUOTES => {
            Ok(live_runtime_handle::set_external_quotes(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_HAS_COMMITTED_TRANSACTION => Ok(
            live_runtime_handle::has_committed_transaction(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_ADVANCE_AND_SET_EXTERNAL_QUOTES => Ok(
            live_runtime_handle::advance_and_set_external_quotes(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_REKEY_COMPANY_CATALOG_HISTORY if handle_id == 0 => {
            Ok(live_runtime_handle::rekey_company_catalog_history(request))
        }
        LIVE_BUFFER_OPERATION_REKEY_COMPANY_CATALOG_HISTORY => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_READ_COMPANY_VALUATION => Ok(
            live_runtime_handle::read_company_valuation(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_CONVERGE_FUNDAMENTAL_PRICE if handle_id == 0 => Ok(
            live_runtime_handle::converge_fundamental_price_json(request),
        ),
        LIVE_BUFFER_OPERATION_CONVERGE_FUNDAMENTAL_PRICE => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERIOD_RETURN_REFERENCE if handle_id == 0 => {
            Ok(live_runtime_handle::reference_price_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERIOD_RETURN_REFERENCE => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PARSE_PRICE_DIRECTION_COLOR_CONVENTION if handle_id == 0 => {
            Ok(live_runtime_handle::parse_convention_json(request))
        }
        LIVE_BUFFER_OPERATION_PARSE_PRICE_DIRECTION_COLOR_CONVENTION => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_FORMAT_CREDIT_AMOUNT if handle_id == 0 => {
            Ok(live_runtime_handle::format_json(request))
        }
        LIVE_BUFFER_OPERATION_FORMAT_CREDIT_AMOUNT => Err(buffer_bridge::STATUS_INVALID_REQUEST),
        LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CATALOG_CANDIDATES if handle_id == 0 => Ok(
            live_runtime_handle::project_company_candidates_json(request),
        ),
        LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CATALOG_CANDIDATES => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_ATTRIBUTION if handle_id == 0 => Ok(
            live_runtime_handle::project_participant_attribution_json(request),
        ),
        LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_ATTRIBUTION => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_ESTIMATE_STOCK_LIQUIDATION_PRICE if handle_id == 0 => Ok(
            live_runtime_handle::estimate_stock_liquidation_price_json(request),
        ),
        LIVE_BUFFER_OPERATION_ESTIMATE_STOCK_LIQUIDATION_PRICE => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_CASH_SELLABLE_QUANTITY if handle_id == 0 => {
            Ok(live_runtime_handle::cash_sellable_long_units_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_CASH_SELLABLE_QUANTITY => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_FORMAT_HOLDING_AVERAGE_COST if handle_id == 0 => {
            Ok(live_runtime_handle::format_holding_price_json(request))
        }
        LIVE_BUFFER_OPERATION_FORMAT_HOLDING_AVERAGE_COST => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_PLAYER_MARKET_IMPACT if handle_id == 0 => Ok(
            live_runtime_handle::project_player_market_impact_json(request),
        ),
        LIVE_BUFFER_OPERATION_PROJECT_PLAYER_MARKET_IMPACT => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_CALCULATE_MARKET_LIQUIDITY_BOOTSTRAP if handle_id == 0 => {
            Ok(live_runtime_handle::calculate_market_liquidity_bootstrap_json(request))
        }
        LIVE_BUFFER_OPERATION_CALCULATE_MARKET_LIQUIDITY_BOOTSTRAP => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PARSE_PLAYER_NUMERIC_INPUT if handle_id == 0 => Ok(
            live_runtime_handle::parse_player_numeric_input_json(request),
        ),
        LIVE_BUFFER_OPERATION_PARSE_PLAYER_NUMERIC_INPUT => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_ALLOCATE_ECONOMY_METRIC if handle_id == 0 => {
            Ok(live_runtime_handle::allocate_economy_metric_json(request))
        }
        LIVE_BUFFER_OPERATION_ALLOCATE_ECONOMY_METRIC => Err(buffer_bridge::STATUS_INVALID_REQUEST),
        LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD if handle_id == 0 => Ok(
            live_runtime_handle::project_market_performance_period_json(request),
        ),
        LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE if handle_id == 0 => {
            Ok(live_runtime_handle::project_market_performance_period_profile_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_ORDER_TICKET_QUANTITY if handle_id == 0 => Ok(
            live_runtime_handle::project_order_ticket_quantity_json(request),
        ),
        LIVE_BUFFER_OPERATION_PROJECT_ORDER_TICKET_QUANTITY => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_MARKET_RETURN_PRESENTATION if handle_id == 0 => {
            Ok(live_runtime_handle::project_market_return_presentation_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_MARKET_RETURN_PRESENTATION => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CATALOG_ELIGIBILITY if handle_id == 0 => {
            Ok(live_runtime_handle::project_company_catalog_eligibility_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CATALOG_ELIGIBILITY => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_MONTHLY_DIVIDEND_INCOME if handle_id == 0 => Ok(
            live_runtime_handle::project_monthly_dividend_income_json(request),
        ),
        LIVE_BUFFER_OPERATION_PROJECT_MONTHLY_DIVIDEND_INCOME => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_RISK_EVENT_TIMELINE if handle_id == 0 => Ok(
            live_runtime_handle::project_risk_event_timeline_json(request),
        ),
        LIVE_BUFFER_OPERATION_PROJECT_RISK_EVENT_TIMELINE => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CONDITION_NEWS_ROWS if handle_id == 0 => {
            Ok(live_runtime_handle::project_company_condition_news_rows_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CONDITION_NEWS_ROWS => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_COMPANY_NEWS_FEED if handle_id == 0 => {
            Ok(live_runtime_handle::project_company_news_feed_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_COMPANY_NEWS_FEED => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_DIVIDEND_UI if handle_id == 0 => {
            Ok(live_runtime_handle::project_dividend_ui_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_DIVIDEND_UI => Err(buffer_bridge::STATUS_INVALID_REQUEST),
        LIVE_BUFFER_OPERATION_PROJECT_DIVIDEND_UI_VIEW if handle_id == 0 => {
            Ok(live_runtime_handle::project_dividend_ui_view_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_DIVIDEND_UI_VIEW => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_PRICE_CHART_TRADE_SUMMARY if handle_id == 0 => Ok(
            live_runtime_handle::project_price_chart_trade_summary_json(request),
        ),
        LIVE_BUFFER_OPERATION_PROJECT_PRICE_CHART_TRADE_SUMMARY => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_INTERPRET_PUBLIC_MARKET_SIGNAL if handle_id == 0 => Ok(
            live_runtime_handle::interpret_public_market_signal_json(request),
        ),
        LIVE_BUFFER_OPERATION_INTERPRET_PUBLIC_MARKET_SIGNAL => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_RESOLVE_TERMINAL_DISPLAY_SETTINGS if handle_id == 0 => Ok(
            live_runtime_handle::resolve_terminal_display_settings_json(request),
        ),
        LIVE_BUFFER_OPERATION_RESOLVE_TERMINAL_DISPLAY_SETTINGS => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_NORMALIZE_TERMINAL_ACCEPTANCE_CHECK if handle_id == 0 => {
            Ok(live_runtime_handle::normalize_check_json(request))
        }
        LIVE_BUFFER_OPERATION_NORMALIZE_TERMINAL_ACCEPTANCE_CHECK => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_TERMINAL_ACCEPTANCE_REPORT if handle_id == 0 => {
            Ok(live_runtime_handle::project_report_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_TERMINAL_ACCEPTANCE_REPORT => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_EVALUATE_COMMITTED_STOCK_RISK if handle_id == 0 => Ok(
            live_runtime_handle::evaluate_committed_stock_risk_json(request),
        ),
        LIVE_BUFFER_OPERATION_EVALUATE_COMMITTED_STOCK_RISK => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_CLASSIFY_ECONOMY_SECTORS if handle_id == 0 => {
            Ok(live_runtime_handle::classify_economy_sectors_json(request))
        }
        LIVE_BUFFER_OPERATION_CLASSIFY_ECONOMY_SECTORS => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PLAN_PRODUCT_INDEX_DEFINITIONS if handle_id == 0 => {
            Ok(live_runtime_handle::plan_product_indices_json(request))
        }
        LIVE_BUFFER_OPERATION_PLAN_PRODUCT_INDEX_DEFINITIONS => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_SIGNAL if handle_id == 0 => Ok(
            live_runtime_handle::project_participant_signal_json(request),
        ),
        LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_SIGNAL => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_ACCUMULATE_PARTICIPANT_DAY if handle_id == 0 => Ok(
            live_runtime_handle::accumulate_participant_day_json(request),
        ),
        LIVE_BUFFER_OPERATION_ACCUMULATE_PARTICIPANT_DAY => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PREPARE_OPENING_BALANCE_BOOTSTRAP if handle_id == 0 => Ok(
            live_runtime_handle::prepare_opening_balance_bootstrap_json(request),
        ),
        LIVE_BUFFER_OPERATION_PREPARE_OPENING_BALANCE_BOOTSTRAP => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_FLOW if handle_id == 0 => {
            Ok(live_runtime_handle::project_participant_flow_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_FLOW => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PROJECT_CONFLICT_ADAPTATION if handle_id == 0 => Ok(
            live_runtime_handle::project_conflict_adaptation_json(request),
        ),
        LIVE_BUFFER_OPERATION_PROJECT_CONFLICT_ADAPTATION => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_PREPARE_PARTICIPANT_MARKET_DAY_PLAN if handle_id == 0 => {
            Ok(live_runtime_handle::prepare_participant_market_day_plan_json(request))
        }
        LIVE_BUFFER_OPERATION_PREPARE_PARTICIPANT_MARKET_DAY_PLAN => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_SELECT_PARTICIPANT_MARKET_SIGNALS if handle_id == 0 => Ok(
            live_runtime_handle::select_participant_market_signals_json(request),
        ),
        LIVE_BUFFER_OPERATION_SELECT_PARTICIPANT_MARKET_SIGNALS => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_RESOLVE_DEFAULT_PARTICIPANT_FLOW_POLICY if handle_id == 0 => Ok(
            live_runtime_handle::default_participant_flow_policy_json(request),
        ),
        LIVE_BUFFER_OPERATION_RESOLVE_DEFAULT_PARTICIPANT_FLOW_POLICY => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_BOOTSTRAP_PARTICIPANT_MARKET_DAY if handle_id == 0 => Ok(
            live_runtime_participant_market_bootstrap::bootstrap_json(request),
        ),
        LIVE_BUFFER_OPERATION_BOOTSTRAP_PARTICIPANT_MARKET_DAY => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION if handle_id == 0 => Ok(
            live_runtime_economy_observation_assembly::evaluate_json(request),
        ),
        LIVE_BUFFER_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_COMPANY_LIFECYCLE_COMMAND => Ok(
            live_runtime_handle::company_lifecycle_command(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_READ_COMPANY_LIFECYCLE_SNAPSHOT => Ok(
            live_runtime_handle::read_company_lifecycle_snapshot(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_PROJECT_ECONOMY_COMPANY if handle_id == 0 => {
            Ok(live_runtime_handle::project_economy_company_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_ECONOMY_COMPANY => Err(buffer_bridge::STATUS_INVALID_REQUEST),
        LIVE_BUFFER_OPERATION_TRANSITION_MARKET_PRICE if handle_id == 0 => {
            Ok(live_runtime_handle::transition_market_price_json(request))
        }
        LIVE_BUFFER_OPERATION_TRANSITION_MARKET_PRICE => Err(buffer_bridge::STATUS_INVALID_REQUEST),
        LIVE_BUFFER_OPERATION_CALCULATE_MARKET_DAY_OPEN_QUOTE if handle_id == 0 => Ok(
            live_runtime_handle::calculate_market_day_open_quote_json(request),
        ),
        LIVE_BUFFER_OPERATION_CALCULATE_MARKET_DAY_OPEN_QUOTE => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_EVALUATE_INDUSTRY_DISRUPTION_VALUATION if handle_id == 0 => Ok(
            live_runtime_industry_disruption_valuation::evaluate_json(request),
        ),
        LIVE_BUFFER_OPERATION_EVALUATE_INDUSTRY_DISRUPTION_VALUATION => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_TRANSITION_MARKET_LANE if handle_id == 0 => {
            Ok(live_runtime_market_lane_transition::evaluate_json(request))
        }
        LIVE_BUFFER_OPERATION_TRANSITION_MARKET_LANE => Err(buffer_bridge::STATUS_INVALID_REQUEST),
        LIVE_BUFFER_OPERATION_TRANSITION_FILL_IMPACT if handle_id == 0 => {
            Ok(live_runtime_fill_impact_transition::evaluate_json(request))
        }
        LIVE_BUFFER_OPERATION_TRANSITION_FILL_IMPACT => Err(buffer_bridge::STATUS_INVALID_REQUEST),
        LIVE_BUFFER_OPERATION_TRANSITION_FILL_MARKET_STATE if handle_id == 0 => Ok(
            live_runtime_fill_market_state_transition::evaluate_json(request),
        ),
        LIVE_BUFFER_OPERATION_TRANSITION_FILL_MARKET_STATE => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_MIGRATE_COMPANY_CATALOG_LIFECYCLE if handle_id == 0 => Ok(
            live_runtime_handle::migrate_company_catalog_lifecycle_json(request),
        ),
        LIVE_BUFFER_OPERATION_MIGRATE_COMPANY_CATALOG_LIFECYCLE => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_TRANSITION_MARKET_LANE_SET if handle_id == 0 => Ok(
            live_runtime_market_lane_set_transition::evaluate_json(request),
        ),
        LIVE_BUFFER_OPERATION_TRANSITION_MARKET_LANE_SET => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_DERIVE_RUNTIME_COMPOSITION_IDENTITY if handle_id == 0 => Ok(
            live_runtime_runtime_composition_identity::evaluate_json(request),
        ),
        LIVE_BUFFER_OPERATION_DERIVE_RUNTIME_COMPOSITION_IDENTITY => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME if handle_id == 0 => {
            Ok(live_runtime_handle::bootstrap_host_runtime(request))
        }
        LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME => Err(buffer_bridge::STATUS_INVALID_REQUEST),
        LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW => {
            Ok(live_runtime_handle::committed_host_view(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_OBSERVE_COMPANY_DAY => {
            Ok(live_runtime_handle::observe_company_day(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_ADVANCE_MARKET_SESSION => Ok(
            live_runtime_handle::advance_market_session(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_TERMINATION_COMMAND => {
            Ok(live_runtime_handle::termination_command(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_READ_TERMINATION_STATE => Ok(
            live_runtime_handle::read_termination_state(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT if request.is_empty() => {
            Ok(live_runtime_handle::export_committed_snapshot(handle_id))
        }
        LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT if handle_id == 0 => {
            Ok(live_runtime_handle::restore_committed_snapshot(request))
        }
        LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_SNAPSHOT => Ok(
            live_runtime_handle::read_host_runtime_snapshot(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_EXECUTE_NPC_TERMINATION => Ok(
            live_runtime_handle::execute_npc_termination(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY => Ok(
            live_runtime_handle::read_host_runtime_price_history(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_WALLET_SHORT_TRANSACTION => Ok(
            live_runtime_handle::wallet_short_transaction(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_PLAN_NPC_EQUITY_BOOTSTRAP if handle_id == 0 => Ok(
            live_runtime_npc_equity_bootstrap_plan::evaluate_json(request),
        ),
        LIVE_BUFFER_OPERATION_PLAN_NPC_EQUITY_BOOTSTRAP => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_RESOLVE_WALLET_CREDIT_LIMIT if handle_id == 0 => Ok(
            live_runtime_wallet_credit_limit_policy::resolve_json(request),
        ),
        LIVE_BUFFER_OPERATION_EVALUATE_WALLET_CREDIT_LIMIT if handle_id == 0 => Ok(
            live_runtime_wallet_credit_limit_policy::evaluate_json(request),
        ),
        LIVE_BUFFER_OPERATION_RESOLVE_WALLET_CREDIT_LIMIT
        | LIVE_BUFFER_OPERATION_EVALUATE_WALLET_CREDIT_LIMIT => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_RESOLVE_PLAYER_SETTINGS_POLICY if handle_id == 0 => {
            Ok(live_runtime_player_settings_policy::resolve_json(request))
        }
        LIVE_BUFFER_OPERATION_RESOLVE_PLAYER_SETTINGS_POLICY => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_CAMPAIGN_START_CONFIGURATION => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES if handle_id == 0 => {
            Ok(live_runtime_handle::adapt_public_market_signal_sources_json(request))
        }
        LIVE_BUFFER_OPERATION_ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS if handle_id == 0 => {
            Ok(live_runtime_production_public_signal_assembly::assemble_json(request))
        }
        LIVE_BUFFER_OPERATION_ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_RESOLVE_DIAGNOSTICS if handle_id == 0 => {
            Ok(live_runtime_diagnostic_report::resolve_json(request))
        }
        LIVE_BUFFER_OPERATION_RESOLVE_DIAGNOSTICS => Err(buffer_bridge::STATUS_INVALID_REQUEST),
        LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_DERIVED_TICK if handle_id == 0 => {
            Ok(live_runtime_participant_derived_tick::project_json(request))
        }
        LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_DERIVED_TICK => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_RECORD_PUBLIC_EVENT if handle_id != 0 => {
            Ok(live_runtime_handle::record_public_event(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_READ_PENDING_PUBLIC_EVENTS if handle_id != 0 => Ok(
            live_runtime_handle::read_pending_public_events(handle_id, request),
        ),
        LIVE_BUFFER_OPERATION_RECORD_PUBLIC_EVENT
        | LIVE_BUFFER_OPERATION_READ_PENDING_PUBLIC_EVENTS => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_CREATE_CASH_ORDER_TICKET if handle_id == 0 => {
            Ok(live_runtime_cash_order_ticket_factory::create_json(request))
        }
        LIVE_BUFFER_OPERATION_CREATE_CASH_ORDER_TICKET => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART if handle_id == 0 => Ok(
            live_runtime_price_chart_calculations::calculate_json(request),
        ),
        LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART => Err(buffer_bridge::STATUS_INVALID_REQUEST),
        LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART_PROJECTION if handle_id == 0 => Ok(
            live_runtime_price_chart_projections::calculate_json(request),
        ),
        LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART_PROJECTION => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT
        | LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_OPEN_DIAGNOSTIC_SESSION if handle_id == 0 => {
            Ok(live_runtime_diagnostics::open(request))
        }
        LIVE_BUFFER_OPERATION_OPEN_DIAGNOSTIC_SESSION => Err(buffer_bridge::STATUS_INVALID_REQUEST),
        LIVE_BUFFER_OPERATION_CAPTURE_DIAGNOSTIC_INCIDENT if handle_id != 0 => {
            Ok(live_runtime_diagnostics::capture(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_CAPTURE_DIAGNOSTIC_INCIDENT => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_FLUSH_DIAGNOSTIC_SESSION if handle_id != 0 => {
            Ok(live_runtime_diagnostics::flush(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_FLUSH_DIAGNOSTIC_SESSION => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_CLOSE_DIAGNOSTIC_SESSION if handle_id != 0 => {
            Ok(live_runtime_diagnostics::close(handle_id, request))
        }
        LIVE_BUFFER_OPERATION_CLOSE_DIAGNOSTIC_SESSION => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        LIVE_BUFFER_OPERATION_SNAPSHOT if request.is_empty() => {
            Ok(live_runtime_handle::snapshot(handle_id))
        }
        LIVE_BUFFER_OPERATION_CLOSE if request.is_empty() => {
            Ok(live_runtime_handle::close(handle_id))
        }
        LIVE_BUFFER_OPERATION_SNAPSHOT | LIVE_BUFFER_OPERATION_CLOSE => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        _ => Err(buffer_bridge::STATUS_INVALID_OPERATION),
    }
}

#[cfg(test)]
fn is_mutating_live_operation(operation: jint) -> bool {
    matches!(
        operation,
        LIVE_BUFFER_OPERATION_INITIALIZE
            | LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME
            | LIVE_BUFFER_OPERATION_RESTORE
            | LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT
            | LIVE_BUFFER_OPERATION_SUBMIT
            | LIVE_BUFFER_OPERATION_SUBMIT_MARGIN_LONG
            | LIVE_BUFFER_OPERATION_SUBMIT_OPEN_SHORT
            | LIVE_BUFFER_OPERATION_SUBMIT_CLOSE_SHORT
            | LIVE_BUFFER_OPERATION_RECALL_BORROW
            | LIVE_BUFFER_OPERATION_EXECUTE_BUY_IN
            | LIVE_BUFFER_OPERATION_ACCRUE_BORROW_FEE
            | LIVE_BUFFER_OPERATION_REPAY_DEBT
            | LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_CATALOG
            | LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_CATALOG
            | LIVE_BUFFER_OPERATION_REPLACE_PRODUCT_INDICES
            | LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_QUOTES
            | LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_QUOTES
            | LIVE_BUFFER_OPERATION_FUND_COMMAND
            | LIVE_BUFFER_OPERATION_DIVIDEND_COMMAND
            | LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION
            | LIVE_BUFFER_OPERATION_CLOSE_COMMODITY_POSITION
            | LIVE_BUFFER_OPERATION_MARK_COMMODITY_CONTRACTS
            | LIVE_BUFFER_OPERATION_SETTLE_COMMODITY_EXPIRY
            | LIVE_BUFFER_OPERATION_CANCEL
            | LIVE_BUFFER_OPERATION_SET_QUOTES
            | LIVE_BUFFER_OPERATION_SET_EXTERNAL_QUOTES
            | LIVE_BUFFER_OPERATION_ADVANCE_AND_SET_EXTERNAL_QUOTES
            | LIVE_BUFFER_OPERATION_ADVANCE_TICK
            | LIVE_BUFFER_OPERATION_COMMIT_LEDGER
            | LIVE_BUFFER_OPERATION_SETTLE_TERMINATION
            | LIVE_BUFFER_OPERATION_RESERVE_MARGIN_CAPACITY
            | LIVE_BUFFER_OPERATION_SETTLE_MARGIN_CAPACITY
            | LIVE_BUFFER_OPERATION_COMPANY_LIFECYCLE_COMMAND
            | LIVE_BUFFER_OPERATION_OBSERVE_COMPANY_DAY
            | LIVE_BUFFER_OPERATION_ADVANCE_MARKET_SESSION
            | LIVE_BUFFER_OPERATION_TERMINATION_COMMAND
            | LIVE_BUFFER_OPERATION_WALLET_SHORT_TRANSACTION
            | LIVE_BUFFER_OPERATION_EXECUTE_NPC_TERMINATION
            | LIVE_BUFFER_OPERATION_RECORD_PUBLIC_EVENT
            | LIVE_BUFFER_OPERATION_CLOSE
            | LIVE_BUFFER_OPERATION_OPEN_DIAGNOSTIC_SESSION
            | LIVE_BUFFER_OPERATION_CAPTURE_DIAGNOSTIC_INCIDENT
            | LIVE_BUFFER_OPERATION_FLUSH_DIAGNOSTIC_SESSION
            | LIVE_BUFFER_OPERATION_CLOSE_DIAGNOSTIC_SESSION
    )
}

fn dispatch_stateful_buffer_operation(
    handle_id: u64,
    operation: jint,
    request: &str,
) -> Result<String, i32> {
    match operation {
        BUFFER_OPERATION_CREATE => Ok(stateful_shadow::create(request)),
        BUFFER_OPERATION_OPEN if request.is_empty() => Ok(stateful_shadow::open(handle_id)),
        BUFFER_OPERATION_COMMAND => Ok(stateful_shadow::command(handle_id, request)),
        BUFFER_OPERATION_SAVE => Ok(stateful_shadow::save(handle_id, request)),
        BUFFER_OPERATION_SNAPSHOT if request.is_empty() => Ok(stateful_shadow::snapshot(handle_id)),
        BUFFER_OPERATION_CLOSE if request.is_empty() => Ok(stateful_shadow::close(handle_id)),
        BUFFER_OPERATION_OPEN | BUFFER_OPERATION_SNAPSHOT | BUFFER_OPERATION_CLOSE => {
            Err(buffer_bridge::STATUS_INVALID_REQUEST)
        }
        _ => Err(buffer_bridge::STATUS_INVALID_OPERATION),
    }
}

#[derive(Debug, Deserialize)]
struct SaveAttemptSettlementShadowRequest {
    current_sidecar: Option<String>,
    root_json: String,
    expected_attempt_id: String,
    expected_record_version: u32,
    expected_record_hash: String,
    expected_root_commit_id: String,
    next_record_json: String,
}

#[derive(Debug, Serialize)]
struct SaveAttemptSettlementShadowResult {
    status: String,
    diagnostic_code: Option<String>,
    current_record_json: Option<String>,
    writes_allowed: bool,
}

impl SaveAttemptSettlementShadowResult {
    fn invalid(diagnostic: impl Into<String>) -> Self {
        Self {
            status: "INVALID_INPUT".to_owned(),
            diagnostic_code: Some(diagnostic.into()),
            current_record_json: None,
            writes_allowed: false,
        }
    }
}

fn shadow_settlement(source: &str) -> String {
    if source.len() > generation_assembly_shadow::MAX_REQUEST_BYTES {
        return "{\"status\":\"INVALID_INPUT\",\"diagnostic_code\":\"SXB-ABI-CAPACITY\",\"current_record_json\":null,\"writes_allowed\":false}".to_owned();
    }
    let output = match shadow_settlement_inner(source) {
        Ok(result) => result,
        Err(diagnostic) => SaveAttemptSettlementShadowResult::invalid(diagnostic),
    };
    match serde_json::to_string(&output) {
        Ok(json) => json,
        Err(_) => {
            "{\"status\":\"INVALID_INPUT\",\"diagnostic_code\":\"SXB-ABI-SERIALIZE\",\"current_record_json\":null,\"writes_allowed\":false}".to_owned()
        }
    }
}

fn shadow_settlement_inner(source: &str) -> Result<SaveAttemptSettlementShadowResult, String> {
    let request: SaveAttemptSettlementShadowRequest =
        serde_json::from_str(source).map_err(|failure| format!("request JSON: {failure}"))?;
    let root = decode_root(request.root_json.trim_end_matches(['\r', '\n']))
        .map_err(|failure| format!("root JSON: {failure}"))?;
    let next_record =
        decode_save_attempt_recovery(request.next_record_json.trim_end_matches(['\r', '\n']))
            .map_err(|failure| format!("next record JSON: {failure}"))?;
    let expected_root = sxb_statestore::RootCommitId::parse(request.expected_root_commit_id)
        .map_err(|failure| format!("expected root: {failure}"))?;
    let settlement_request = SaveAttemptSettlementRequestV1::new(
        request.expected_attempt_id,
        request.expected_record_version,
        request.expected_record_hash,
        expected_root,
        next_record,
    )
    .map_err(|failure| format!("settlement request: {failure}"))?;
    let mut store = std::collections::BTreeMap::new();
    if let Some(sidecar) = request.current_sidecar {
        store.insert(SAVE_ATTEMPT_SIDECAR_KEY.to_owned(), sidecar);
    }
    let result = SaveAttemptSettlementCasV1::settle(&mut store, &settlement_request, &root);
    Ok(SaveAttemptSettlementShadowResult {
        status: status_name(result.status()).to_owned(),
        diagnostic_code: result.diagnostic_code().map(str::to_owned),
        current_record_json: result.current_record().map(encode_save_attempt_recovery),
        writes_allowed: result.writes_allowed(),
    })
}

fn status_name(status: SaveAttemptSettlementStatusV1) -> &'static str {
    match status {
        SaveAttemptSettlementStatusV1::Applied => "APPLIED",
        SaveAttemptSettlementStatusV1::Replayed => "REPLAYED",
        SaveAttemptSettlementStatusV1::CasConflict => "CAS_CONFLICT",
        SaveAttemptSettlementStatusV1::NoRecord => "NO_RECORD",
        SaveAttemptSettlementStatusV1::ValidationRejected => "VALIDATION_REJECTED",
        SaveAttemptSettlementStatusV1::StorageFailed => "STORAGE_FAILED",
        SaveAttemptSettlementStatusV1::WriteLocked => "WRITE_LOCKED",
    }
}

#[cfg(test)]
mod tests {
    use super::{
        is_mutating_live_operation, shadow_settlement, sxb_abi_version, ABI_VERSION,
        LIVE_BUFFER_OPERATION_ACCRUE_BORROW_FEE, LIVE_BUFFER_OPERATION_ACCUMULATE_PARTICIPANT_DAY,
        LIVE_BUFFER_OPERATION_ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES,
        LIVE_BUFFER_OPERATION_ADVANCE_AND_SET_EXTERNAL_QUOTES,
        LIVE_BUFFER_OPERATION_ADVANCE_MARKET_SESSION,
        LIVE_BUFFER_OPERATION_ALLOCATE_ECONOMY_METRIC,
        LIVE_BUFFER_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION,
        LIVE_BUFFER_OPERATION_ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS,
        LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
        LIVE_BUFFER_OPERATION_BOOTSTRAP_PARTICIPANT_MARKET_DAY,
        LIVE_BUFFER_OPERATION_CALCULATE_MARKET_DAY_OPEN_QUOTE,
        LIVE_BUFFER_OPERATION_CALCULATE_MARKET_LIQUIDITY_BOOTSTRAP,
        LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART,
        LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART_PROJECTION,
        LIVE_BUFFER_OPERATION_CAMPAIGN_START_CONFIGURATION,
        LIVE_BUFFER_OPERATION_CLASSIFY_ECONOMY_SECTORS,
        LIVE_BUFFER_OPERATION_CLOSE_COMMODITY_POSITION,
        LIVE_BUFFER_OPERATION_COMPANY_LIFECYCLE_COMMAND,
        LIVE_BUFFER_OPERATION_CONVERGE_FUNDAMENTAL_PRICE,
        LIVE_BUFFER_OPERATION_CREATE_CASH_ORDER_TICKET,
        LIVE_BUFFER_OPERATION_DERIVE_RUNTIME_COMPOSITION_IDENTITY,
        LIVE_BUFFER_OPERATION_ESTIMATE_STOCK_LIQUIDATION_PRICE,
        LIVE_BUFFER_OPERATION_EVALUATE_COMMITTED_STOCK_RISK,
        LIVE_BUFFER_OPERATION_EVALUATE_INDUSTRY_DISRUPTION_VALUATION,
        LIVE_BUFFER_OPERATION_EVALUATE_WALLET_CREDIT_LIMIT,
        LIVE_BUFFER_OPERATION_EXECUTE_NPC_TERMINATION,
        LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT,
        LIVE_BUFFER_OPERATION_FORMAT_CREDIT_AMOUNT,
        LIVE_BUFFER_OPERATION_FORMAT_HOLDING_AVERAGE_COST,
        LIVE_BUFFER_OPERATION_HAS_COMMITTED_TRANSACTION,
        LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_CATALOG,
        LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_QUOTES,
        LIVE_BUFFER_OPERATION_INTERPRET_PUBLIC_MARKET_SIGNAL,
        LIVE_BUFFER_OPERATION_MARK_COMMODITY_CONTRACTS,
        LIVE_BUFFER_OPERATION_MIGRATE_COMPANY_CATALOG_LIFECYCLE,
        LIVE_BUFFER_OPERATION_NORMALIZE_TERMINAL_ACCEPTANCE_CHECK,
        LIVE_BUFFER_OPERATION_OBSERVE_COMPANY_DAY, LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_CATALOG,
        LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_QUOTES,
        LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION,
        LIVE_BUFFER_OPERATION_PARSE_PLAYER_NUMERIC_INPUT,
        LIVE_BUFFER_OPERATION_PARSE_PRICE_DIRECTION_COLOR_CONVENTION,
        LIVE_BUFFER_OPERATION_PLAN_NPC_EQUITY_BOOTSTRAP,
        LIVE_BUFFER_OPERATION_PLAN_PRODUCT_INDEX_DEFINITIONS,
        LIVE_BUFFER_OPERATION_PREPARE_OPENING_BALANCE_BOOTSTRAP,
        LIVE_BUFFER_OPERATION_PREPARE_PARTICIPANT_MARKET_DAY_PLAN,
        LIVE_BUFFER_OPERATION_PREVIEW_COMMODITY_ORDER, LIVE_BUFFER_OPERATION_PREVIEW_OPEN_SHORT,
        LIVE_BUFFER_OPERATION_PROJECT_CASH_SELLABLE_QUANTITY,
        LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CATALOG_CANDIDATES,
        LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CATALOG_ELIGIBILITY,
        LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CONDITION_NEWS_ROWS,
        LIVE_BUFFER_OPERATION_PROJECT_COMPANY_NEWS_FEED,
        LIVE_BUFFER_OPERATION_PROJECT_CONFLICT_ADAPTATION,
        LIVE_BUFFER_OPERATION_PROJECT_DIVIDEND_UI, LIVE_BUFFER_OPERATION_PROJECT_DIVIDEND_UI_VIEW,
        LIVE_BUFFER_OPERATION_PROJECT_ECONOMY_COMPANY,
        LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD,
        LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE,
        LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERIOD_RETURN_REFERENCE,
        LIVE_BUFFER_OPERATION_PROJECT_MARKET_RETURN_PRESENTATION,
        LIVE_BUFFER_OPERATION_PROJECT_MONTHLY_DIVIDEND_INCOME,
        LIVE_BUFFER_OPERATION_PROJECT_ORDER_TICKET_QUANTITY,
        LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_ATTRIBUTION,
        LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_DERIVED_TICK,
        LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_FLOW,
        LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_SIGNAL,
        LIVE_BUFFER_OPERATION_PROJECT_PLAYER_MARKET_IMPACT,
        LIVE_BUFFER_OPERATION_PROJECT_PRICE_CHART_TRADE_SUMMARY,
        LIVE_BUFFER_OPERATION_PROJECT_RISK_EVENT_TIMELINE,
        LIVE_BUFFER_OPERATION_PROJECT_TERMINAL_ACCEPTANCE_REPORT,
        LIVE_BUFFER_OPERATION_READ_BORROW_POOLS, LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
        LIVE_BUFFER_OPERATION_READ_COMMODITY_BOOK,
        LIVE_BUFFER_OPERATION_READ_COMPANY_LIFECYCLE_SNAPSHOT,
        LIVE_BUFFER_OPERATION_READ_COMPANY_VALUATION,
        LIVE_BUFFER_OPERATION_READ_CURRENT_COMMODITY_CONTRACTS,
        LIVE_BUFFER_OPERATION_READ_DAY_CONSUMED, LIVE_BUFFER_OPERATION_READ_DIVIDEND_VIEW,
        LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY,
        LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_SNAPSHOT,
        LIVE_BUFFER_OPERATION_READ_OFFICIAL_CLOSE_HISTORY,
        LIVE_BUFFER_OPERATION_READ_PENDING_PUBLIC_EVENTS,
        LIVE_BUFFER_OPERATION_READ_PRODUCT_CATALOG, LIVE_BUFFER_OPERATION_READ_PRODUCT_QUOTES,
        LIVE_BUFFER_OPERATION_READ_PRODUCT_QUOTE_SNAPSHOT,
        LIVE_BUFFER_OPERATION_READ_TERMINATION_STATE, LIVE_BUFFER_OPERATION_RECORD_PUBLIC_EVENT,
        LIVE_BUFFER_OPERATION_REPAY_DEBT, LIVE_BUFFER_OPERATION_REPLACE_PRODUCT_INDICES,
        LIVE_BUFFER_OPERATION_RESERVE_MARGIN_CAPACITY,
        LIVE_BUFFER_OPERATION_RESOLVE_DEFAULT_PARTICIPANT_FLOW_POLICY,
        LIVE_BUFFER_OPERATION_RESOLVE_DIAGNOSTICS,
        LIVE_BUFFER_OPERATION_RESOLVE_PLAYER_SETTINGS_POLICY,
        LIVE_BUFFER_OPERATION_RESOLVE_TERMINAL_DISPLAY_SETTINGS,
        LIVE_BUFFER_OPERATION_RESOLVE_WALLET_CREDIT_LIMIT,
        LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
        LIVE_BUFFER_OPERATION_SELECT_PARTICIPANT_MARKET_SIGNALS,
        LIVE_BUFFER_OPERATION_SETTLE_COMMODITY_EXPIRY,
        LIVE_BUFFER_OPERATION_SETTLE_MARGIN_CAPACITY, LIVE_BUFFER_OPERATION_SET_EXTERNAL_QUOTES,
        LIVE_BUFFER_OPERATION_SUBMIT_CLOSE_SHORT, LIVE_BUFFER_OPERATION_SUBMIT_MARGIN_LONG,
        LIVE_BUFFER_OPERATION_SUBMIT_OPEN_SHORT, LIVE_BUFFER_OPERATION_TERMINATION_COMMAND,
        LIVE_BUFFER_OPERATION_TRANSITION_FILL_IMPACT,
        LIVE_BUFFER_OPERATION_TRANSITION_FILL_MARKET_STATE,
        LIVE_BUFFER_OPERATION_TRANSITION_MARKET_LANE,
        LIVE_BUFFER_OPERATION_TRANSITION_MARKET_LANE_SET,
        LIVE_BUFFER_OPERATION_TRANSITION_MARKET_PRICE,
        LIVE_BUFFER_OPERATION_WALLET_SHORT_TRANSACTION,
    };

    const ROOT_JSON: &str = include_str!("../../../fixtures/statestore/root-envelope-v1.json");
    const RECORD_JSON: &str = include_str!("../../../fixtures/save/save-attempt-recovery-v1.json");

    #[test]
    fn c_probe_reports_current_abi() {
        assert_eq!(sxb_abi_version(), ABI_VERSION);
        assert_eq!(ABI_VERSION, 41);
    }

    #[test]
    fn commodity_operations_are_continuous_and_preserve_v31_numbers() {
        assert_eq!(LIVE_BUFFER_OPERATION_READ_DIVIDEND_VIEW, 44);
        assert_eq!(LIVE_BUFFER_OPERATION_PREVIEW_COMMODITY_ORDER, 45);
        assert_eq!(LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION, 46);
        assert_eq!(LIVE_BUFFER_OPERATION_CLOSE_COMMODITY_POSITION, 47);
        assert_eq!(LIVE_BUFFER_OPERATION_MARK_COMMODITY_CONTRACTS, 48);
        assert_eq!(LIVE_BUFFER_OPERATION_SETTLE_COMMODITY_EXPIRY, 49);
        assert_eq!(LIVE_BUFFER_OPERATION_READ_COMMODITY_BOOK, 50);
        assert_eq!(LIVE_BUFFER_OPERATION_READ_OFFICIAL_CLOSE_HISTORY, 51);
        assert_eq!(LIVE_BUFFER_OPERATION_READ_DAY_CONSUMED, 52);
        assert_eq!(LIVE_BUFFER_OPERATION_SET_EXTERNAL_QUOTES, 53);
        assert_eq!(LIVE_BUFFER_OPERATION_HAS_COMMITTED_TRANSACTION, 54);
        assert_eq!(LIVE_BUFFER_OPERATION_ADVANCE_AND_SET_EXTERNAL_QUOTES, 55);
        assert_eq!(LIVE_BUFFER_OPERATION_READ_COMPANY_VALUATION, 57);
        assert_eq!(LIVE_BUFFER_OPERATION_CONVERGE_FUNDAMENTAL_PRICE, 58);
        assert_eq!(
            LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERIOD_RETURN_REFERENCE,
            61
        );
        assert_eq!(
            LIVE_BUFFER_OPERATION_PARSE_PRICE_DIRECTION_COLOR_CONVENTION,
            62
        );
        assert_eq!(LIVE_BUFFER_OPERATION_FORMAT_CREDIT_AMOUNT, 63);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CATALOG_CANDIDATES, 64);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_ATTRIBUTION, 65);
        assert_eq!(LIVE_BUFFER_OPERATION_ESTIMATE_STOCK_LIQUIDATION_PRICE, 66);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_CASH_SELLABLE_QUANTITY, 67);
        assert_eq!(LIVE_BUFFER_OPERATION_FORMAT_HOLDING_AVERAGE_COST, 68);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_PLAYER_MARKET_IMPACT, 69);
        assert_eq!(
            LIVE_BUFFER_OPERATION_CALCULATE_MARKET_LIQUIDITY_BOOTSTRAP,
            70
        );
        assert_eq!(LIVE_BUFFER_OPERATION_PARSE_PLAYER_NUMERIC_INPUT, 71);
        assert_eq!(LIVE_BUFFER_OPERATION_ALLOCATE_ECONOMY_METRIC, 72);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD, 73);
        assert_eq!(
            LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE,
            142
        );
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_MARKET_RETURN_PRESENTATION, 74);
        assert_eq!(
            LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CATALOG_ELIGIBILITY,
            75
        );
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_MONTHLY_DIVIDEND_INCOME, 76);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_RISK_EVENT_TIMELINE, 77);
        assert_eq!(
            LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CONDITION_NEWS_ROWS,
            78
        );
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_COMPANY_NEWS_FEED, 79);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_DIVIDEND_UI, 80);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_DIVIDEND_UI_VIEW, 81);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_PRICE_CHART_TRADE_SUMMARY, 82);
        assert_eq!(LIVE_BUFFER_OPERATION_INTERPRET_PUBLIC_MARKET_SIGNAL, 83);
        assert_eq!(LIVE_BUFFER_OPERATION_RESOLVE_TERMINAL_DISPLAY_SETTINGS, 84);
        assert_eq!(
            LIVE_BUFFER_OPERATION_NORMALIZE_TERMINAL_ACCEPTANCE_CHECK,
            85
        );
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_TERMINAL_ACCEPTANCE_REPORT, 86);
        assert_eq!(LIVE_BUFFER_OPERATION_EVALUATE_COMMITTED_STOCK_RISK, 87);
        assert_eq!(LIVE_BUFFER_OPERATION_CLASSIFY_ECONOMY_SECTORS, 88);
        assert_eq!(LIVE_BUFFER_OPERATION_PLAN_PRODUCT_INDEX_DEFINITIONS, 90);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_SIGNAL, 92);
        assert_eq!(LIVE_BUFFER_OPERATION_ACCUMULATE_PARTICIPANT_DAY, 93);
        assert_eq!(LIVE_BUFFER_OPERATION_PREPARE_OPENING_BALANCE_BOOTSTRAP, 94);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_FLOW, 95);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_CONFLICT_ADAPTATION, 96);
        assert_eq!(
            LIVE_BUFFER_OPERATION_PREPARE_PARTICIPANT_MARKET_DAY_PLAN,
            97
        );
        assert_eq!(LIVE_BUFFER_OPERATION_SELECT_PARTICIPANT_MARKET_SIGNALS, 98);
        assert_eq!(
            LIVE_BUFFER_OPERATION_RESOLVE_DEFAULT_PARTICIPANT_FLOW_POLICY,
            99
        );
        assert_eq!(LIVE_BUFFER_OPERATION_COMPANY_LIFECYCLE_COMMAND, 100);
        assert_eq!(LIVE_BUFFER_OPERATION_READ_COMPANY_LIFECYCLE_SNAPSHOT, 101);
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_ECONOMY_COMPANY, 102);
        assert_eq!(LIVE_BUFFER_OPERATION_TRANSITION_MARKET_PRICE, 103);
        assert_eq!(LIVE_BUFFER_OPERATION_CALCULATE_MARKET_DAY_OPEN_QUOTE, 104);
        assert_eq!(
            LIVE_BUFFER_OPERATION_EVALUATE_INDUSTRY_DISRUPTION_VALUATION,
            106
        );
        assert_eq!(LIVE_BUFFER_OPERATION_TRANSITION_MARKET_LANE, 107);
        assert_eq!(LIVE_BUFFER_OPERATION_TRANSITION_FILL_IMPACT, 108);
        assert_eq!(LIVE_BUFFER_OPERATION_TRANSITION_FILL_MARKET_STATE, 109);
        assert_eq!(LIVE_BUFFER_OPERATION_MIGRATE_COMPANY_CATALOG_LIFECYCLE, 110);
        assert_eq!(LIVE_BUFFER_OPERATION_TRANSITION_MARKET_LANE_SET, 111);
        assert_eq!(
            LIVE_BUFFER_OPERATION_DERIVE_RUNTIME_COMPOSITION_IDENTITY,
            113
        );
        assert_eq!(LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME, 114);
        assert_eq!(LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW, 115);
        assert_eq!(LIVE_BUFFER_OPERATION_OBSERVE_COMPANY_DAY, 116);
    }

    #[test]
    fn host_runtime_operations_use_abi_114_to_116() {
        assert_eq!(LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME, 114);
        assert_eq!(LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW, 115);
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW
        ));
        assert_eq!(LIVE_BUFFER_OPERATION_OBSERVE_COMPANY_DAY, 116);
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_OBSERVE_COMPANY_DAY
        ));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn market_and_termination_operations_preserve_abi_117_to_119() {
        assert_eq!(LIVE_BUFFER_OPERATION_ADVANCE_MARKET_SESSION, 117);
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_ADVANCE_MARKET_SESSION
        ));
        assert_eq!(LIVE_BUFFER_OPERATION_TERMINATION_COMMAND, 118);
        assert_eq!(LIVE_BUFFER_OPERATION_READ_TERMINATION_STATE, 119);
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_TERMINATION_COMMAND
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_TERMINATION_STATE
        ));
    }

    #[test]
    fn committed_snapshot_operations_use_abi_120_and_121() {
        assert_eq!(LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT, 120);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT
        ));
        assert_eq!(LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT, 121);
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT
        ));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
                "SXB1:AAAA",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn host_runtime_snapshot_and_termination_operations_use_abi_122_to_124() {
        assert_eq!(LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_SNAPSHOT, 122);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_SNAPSHOT
        ));
        assert_eq!(LIVE_BUFFER_OPERATION_EXECUTE_NPC_TERMINATION, 123);
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_EXECUTE_NPC_TERMINATION
        ));
        assert_eq!(LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY, 124);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY
        ));
    }

    #[test]
    fn wallet_short_transaction_uses_abi_125_and_is_buffered_as_mutating() {
        assert_eq!(LIVE_BUFFER_OPERATION_WALLET_SHORT_TRANSACTION, 125);
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_WALLET_SHORT_TRANSACTION
        ));
    }

    #[test]
    fn npc_equity_bootstrap_plan_uses_stateless_abi_126() {
        assert_eq!(LIVE_BUFFER_OPERATION_PLAN_NPC_EQUITY_BOOTSTRAP, 126);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PLAN_NPC_EQUITY_BOOTSTRAP
        ));
        let response = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_PLAN_NPC_EQUITY_BOOTSTRAP,
            "{}",
        )
        .expect("stateless response");
        assert!(response.contains("\"diagnosticCode\":\"SXB-NPC-EQUITY-BOOTSTRAP-REQUEST\""));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_PLAN_NPC_EQUITY_BOOTSTRAP,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn wallet_credit_limit_uses_stateless_abi_127_and_128() {
        assert_eq!(LIVE_BUFFER_OPERATION_RESOLVE_WALLET_CREDIT_LIMIT, 127);
        assert_eq!(LIVE_BUFFER_OPERATION_EVALUATE_WALLET_CREDIT_LIMIT, 128);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_RESOLVE_WALLET_CREDIT_LIMIT
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_EVALUATE_WALLET_CREDIT_LIMIT
        ));
        let resolved = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_RESOLVE_WALLET_CREDIT_LIMIT,
            r#"{"configuredExtended":false}"#,
        )
        .expect("resolve response");
        assert!(resolved.contains("\"status\":\"RESOLVED\""));
        assert!(resolved.contains("\"extended\":false"));
        let evaluated = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_EVALUATE_WALLET_CREDIT_LIMIT,
            r#"{"policyVersion":"wallet-credit-limit-v1","extended":true,"balanceMinorUnits":0}"#,
        )
        .expect("evaluate response");
        assert!(evaluated.contains("\"allowed\":true"));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_RESOLVE_WALLET_CREDIT_LIMIT,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_EVALUATE_WALLET_CREDIT_LIMIT,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn player_settings_policy_uses_stateless_abi_129() {
        assert_eq!(LIVE_BUFFER_OPERATION_RESOLVE_PLAYER_SETTINGS_POLICY, 129);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_RESOLVE_PLAYER_SETTINGS_POLICY
        ));
        let resolved = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_RESOLVE_PLAYER_SETTINGS_POLICY,
            r#"{"operation":"MARKET_RUNTIME","settings":{}}"#,
        )
        .expect("player settings response");
        assert!(resolved.contains("\"status\":\"RESOLVED\""));
        assert!(resolved.contains("\"operation\":\"MARKET_RUNTIME\""));
        assert!(resolved.contains("\"maximumInstrumentCount\":100"));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_RESOLVE_PLAYER_SETTINGS_POLICY,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn campaign_start_configuration_uses_stateless_abi_130() {
        assert_eq!(LIVE_BUFFER_OPERATION_CAMPAIGN_START_CONFIGURATION, 130);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_CAMPAIGN_START_CONFIGURATION
        ));
        let mut request =
            sxb_protocol::generated::sxb::protocol::SxbOp130CampaignStartConfigurationRequestV1T::default();
        request.operation = Some("FREEZE".to_owned());
        request.settings = Some(Box::new(
            sxb_protocol::generated::sxb::protocol::SxbCampaignStartConfigurationCampaignStartSettingsInputV1T::default(),
        ));
        let (status, diagnostic_code, _, result) =
            crate::live_runtime_campaign_start_configuration::invoke_op_130(0, &request)
                .expect("typed freeze response");
        assert_eq!(
            status,
            sxb_protocol::generated::sxb::protocol::LiveStatus::RESOLVED
        );
        assert_eq!(diagnostic_code, None);
        let configuration = result.configuration.expect("configuration");
        assert_eq!(configuration.ticks_per_day, 1);
        assert_eq!(
            configuration.configuration_hash.as_deref().map(str::len),
            Some(64)
        );
        assert!(configuration
            .canonical_snapshot
            .is_some_and(|bytes| !bytes.is_empty()));
        assert_eq!(
            crate::live_runtime_campaign_start_configuration::invoke_op_130(1, &request)
                .expect_err("nonzero handle must be rejected"),
            "operation 130 requires handleId 0"
        );
        let mut unknown =
            sxb_protocol::generated::sxb::protocol::SxbOp130CampaignStartConfigurationRequestV1T::default();
        unknown.operation = Some("UNKNOWN".to_owned());
        let (status, diagnostic_code, _, _) =
            crate::live_runtime_campaign_start_configuration::invoke_op_130(0, &unknown)
                .expect("unknown operation response");
        assert_eq!(
            status,
            sxb_protocol::generated::sxb::protocol::LiveStatus::INVALID_INPUT
        );
        assert_eq!(
            diagnostic_code.as_deref(),
            Some("SXB-CAMPAIGN-START-REQUEST")
        );
    }

    #[test]
    fn public_market_signal_sources_use_stateless_abi_131() {
        assert_eq!(
            LIVE_BUFFER_OPERATION_ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES,
            131
        );
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES
        ));
        let response = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES,
            r#"{"currentDay":0,"markets":[],"classifications":[],"companies":[],"events":[]}"#,
        )
        .expect("public signal response");
        assert!(response.contains("\"status\":\"ADAPTED\""));
        assert!(response.contains("\"batches\":[]"));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
        let invalid = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_ADAPT_PUBLIC_MARKET_SIGNAL_SOURCES,
            "{}",
        )
        .expect("invalid request response");
        assert!(invalid.contains("\"diagnosticCode\":\"SXB-PUBLIC-SIGNAL-SOURCE-REQUEST\""));
    }

    #[test]
    fn production_public_market_signal_assembly_uses_stateless_abi_139() {
        assert_eq!(
            LIVE_BUFFER_OPERATION_ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS,
            139
        );
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS
        ));
        let invalid = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS,
            "{}",
        )
        .unwrap_or_default();
        assert!(invalid.contains("\"status\":\"INVALID_INPUT\""));
        assert!(invalid.contains("\"diagnosticCode\":\"SXB-PUBLIC-SIGNAL-SOURCE-REQUEST\""));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn diagnostic_rendering_uses_stateless_abi_140() {
        assert_eq!(LIVE_BUFFER_OPERATION_RESOLVE_DIAGNOSTICS, 140);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_RESOLVE_DIAGNOSTICS
        ));
        let response = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_RESOLVE_DIAGNOSTICS,
            r#"{"schemaVersion":1,"operation":"COMMAND_USAGE"}"#,
        )
        .expect("diagnostic response");
        assert!(response.contains("\"status\":\"RESOLVED\""));
        assert!(response.contains(
            "\"text\":\"sxb check | sxb dump | sxb recover inspect | sxb recover export | sxb help\""
        ));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_RESOLVE_DIAGNOSTICS,
                r#"{"schemaVersion":1,"operation":"COMMAND_USAGE"}"#,
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn participant_derived_tick_projection_uses_stateless_abi_141() {
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_DERIVED_TICK, 141);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_DERIVED_TICK
        ));
        let response = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_DERIVED_TICK,
            r#"{"participantContextPayload":null,"marketBaseSnapshotHash":"5555555555555555555555555555555555555555555555555555555555555555","previousLiquiditySnapshotHash":"6666666666666666666666666666666666666666666666666666666666666666","syntheticActivityUnits":1000000,"tick":2}"#,
        )
        .expect("derived tick response");
        assert!(response.contains("\"status\":\"UNAVAILABLE\""));
        assert!(response.contains("\"result\":null"));

        let invalid = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_DERIVED_TICK,
            "{}",
        )
        .expect("invalid derived tick response");
        assert!(invalid.contains("\"diagnosticCode\":\"SXB-PARTICIPANT-DERIVED-REQUEST\""));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_DERIVED_TICK,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn market_period_profile_uses_stateless_abi_142() {
        assert_eq!(
            LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE,
            142
        );
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE
        ));
        let response = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE,
            r#"{"period":"YEAR"}"#,
        )
        .expect("market period profile response");
        assert!(response.contains("\"status\":\"PROJECTED\""));
        assert!(response.contains("\"lookbackDays\":365"));
        assert!(response.contains("\"historySampleLimit\":366"));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE,
                r#"{"period":"YEAR"}"#,
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn order_ticket_quantity_uses_stateless_abi_143() {
        assert_eq!(LIVE_BUFFER_OPERATION_PROJECT_ORDER_TICKET_QUANTITY, 143);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_ORDER_TICKET_QUANTITY
        ));
        let response = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_PROJECT_ORDER_TICKET_QUANTITY,
            r#"{"schemaVersion":1,"side":"BUY","lotSizeUnits":100,"quantityUnits":100,"rawMaximumUnits":44444}"#,
        )
        .expect("order ticket quantity response");
        assert!(response.contains("\"status\":\"PROJECTED\""));
        assert!(response.contains("\"boundedMaximumBuyQuantityUnits\":44400"));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_PROJECT_ORDER_TICKET_QUANTITY,
                r#"{"schemaVersion":1,"side":"BUY","lotSizeUnits":100,"quantityUnits":100}"#,
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn public_event_facts_use_handle_abi_132_and_133() {
        assert_eq!(LIVE_BUFFER_OPERATION_RECORD_PUBLIC_EVENT, 132);
        assert_eq!(LIVE_BUFFER_OPERATION_READ_PENDING_PUBLIC_EVENTS, 133);
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_RECORD_PUBLIC_EVENT
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_PENDING_PUBLIC_EVENTS
        ));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                0,
                LIVE_BUFFER_OPERATION_RECORD_PUBLIC_EVENT,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                0,
                LIVE_BUFFER_OPERATION_READ_PENDING_PUBLIC_EVENTS,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn cash_order_ticket_factory_uses_stateless_abi_134() {
        assert_eq!(LIVE_BUFFER_OPERATION_CREATE_CASH_ORDER_TICKET, 134);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_CREATE_CASH_ORDER_TICKET
        ));
        let request = r#"{"mode":"QUOTED","accountId":"account-a","instrumentId":"equity:test","generationId":"0000000001","marketTick":17,"ticketType":"LIMIT_BUY","quantityUnits":3,"idempotencyKey":"ticket-1","timeInForce":"GTC","marginLeverageHalfUnits":4,"quote":{"bidRaw":100000,"askRaw":101000,"stopTriggerDiscountBps":5000000,"stopProtectionBps":5000000},"conditionalPriceRaw":null,"protectionBps":null,"advancedSpec":null}"#;
        let response = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_CREATE_CASH_ORDER_TICKET,
            request,
        )
        .expect("ticket response");
        assert!(response.contains("\"status\":\"CREATED\""));
        assert!(response.contains("\"orderType\":\"LIMIT\""));
        assert!(response.contains("\"limitPriceRaw\":100000"));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_CREATE_CASH_ORDER_TICKET,
                request,
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
        let invalid = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_CREATE_CASH_ORDER_TICKET,
            "{}",
        )
        .expect("invalid request response");
        assert!(invalid.contains("\"diagnosticCode\":\"SXB-ORDER-TICKET-REQUEST\""));
    }

    #[test]
    fn price_chart_calculations_use_stateless_abi_135() {
        assert_eq!(LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART, 135);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART
        ));
        let response = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART,
            r#"{"operation":"MOVING_AVERAGE","values":[10,20,30,40],"period":3}"#,
        )
        .expect("stateless price chart response");
        assert!(response.contains("\"status\":\"CALCULATED\""));
        assert!(response.contains("\"values\":[null,null,20,30]"));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
        let invalid = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART,
            "{}",
        )
        .expect("invalid price chart request response");
        assert!(invalid.contains("\"diagnosticCode\":\"SXB-PRICE-CHART-REQUEST\""));
    }

    #[test]
    fn price_chart_projections_use_stateless_abi_136() {
        assert_eq!(LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART_PROJECTION, 136);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART_PROJECTION
        ));
        let response = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART_PROJECTION,
            r#"{"operation":"VIEWPORT_INITIAL","totalPoints":12}"#,
        )
        .expect("stateless price chart projection response");
        assert!(response.contains("\"status\":\"CALCULATED\""));
        assert!(response.contains("\"visiblePointCount\":12"));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART_PROJECTION,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
        let invalid = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_CALCULATE_PRICE_CHART_PROJECTION,
            "{}",
        )
        .expect("invalid projection request response");
        assert!(invalid.contains("\"diagnosticCode\":\"SXB-PRICE-CHART-PROJECTION-REQUEST\""));
    }

    #[test]
    fn participant_market_bootstrap_uses_stateless_abi_137() {
        assert_eq!(LIVE_BUFFER_OPERATION_BOOTSTRAP_PARTICIPANT_MARKET_DAY, 137);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_BOOTSTRAP_PARTICIPANT_MARKET_DAY
        ));
        let invalid = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_PARTICIPANT_MARKET_DAY,
            "{}",
        )
        .expect("invalid bootstrap request response");
        assert!(invalid.contains("\"status\":\"INVALID_INPUT\""));
        assert!(invalid.contains("\"diagnosticCode\":\"SXB-PARTICIPANT-BOOTSTRAP-REQUEST\""));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_BOOTSTRAP_PARTICIPANT_MARKET_DAY,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn economy_observation_assembly_uses_stateless_abi_138() {
        assert_eq!(LIVE_BUFFER_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION, 138);
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION
        ));
        let invalid = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION,
            "{}",
        )
        .expect("invalid observation request response");
        assert!(invalid.contains("\"status\":\"INVALID_INPUT\""));
        assert!(invalid.contains("\"diagnosticCode\":\"SXB-ECONOMY-OBSERVATION-REQUEST\""));
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(
                1,
                LIVE_BUFFER_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION,
                "{}",
            ),
            Err(super::buffer_bridge::STATUS_INVALID_REQUEST)
        );
    }

    #[test]
    fn runtime_composition_identity_operation_is_stateless_abi_113() {
        assert_eq!(
            LIVE_BUFFER_OPERATION_DERIVE_RUNTIME_COMPOSITION_IDENTITY,
            113
        );
        let invalid = super::dispatch_live_runtime_buffer_operation(
            0,
            LIVE_BUFFER_OPERATION_DERIVE_RUNTIME_COMPOSITION_IDENTITY,
            "{}",
        )
        .expect("stateless dispatch");
        assert!(
            invalid.contains("\"status\":\"INVALID_INPUT\""),
            "{invalid}"
        );
        assert!(
            invalid.contains("\"diagnosticCode\":\"SXB-RUNTIME-COMPOSITION-REQUEST\""),
            "{invalid}"
        );
        assert!(super::dispatch_live_runtime_buffer_operation(
            1,
            LIVE_BUFFER_OPERATION_DERIVE_RUNTIME_COMPOSITION_IDENTITY,
            "{}",
        )
        .is_err());
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_DERIVE_RUNTIME_COMPOSITION_IDENTITY
        ));
    }

    #[test]
    fn retired_ledger_digest_abi_112_fails_closed() {
        assert_eq!(
            super::dispatch_live_runtime_buffer_operation(0, 112, "{}"),
            Err(super::buffer_bridge::STATUS_INVALID_OPERATION)
        );
    }

    #[test]
    fn retired_npc_bootstrap_equity_operations_fail_closed() {
        for operation in [59, 60, 89, 105] {
            assert_eq!(
                super::dispatch_live_runtime_buffer_operation(0, operation, "{}"),
                Err(super::buffer_bridge::STATUS_INVALID_OPERATION),
                "operation {operation}"
            );
        }
    }

    #[test]
    fn shadow_abi_reports_no_record_without_mutating_the_fixture() {
        let request = format!(
            "{{\"current_sidecar\":null,\"root_json\":{},\"expected_attempt_id\":\"sxb-save-session-a-00000000000000000001\",\"expected_record_version\":1,\"expected_record_hash\":\"b870ffa2ce75a8aae5267c7f63a4ae0805b61133a6637d5daa977c39d7f6ee9b\",\"expected_root_commit_id\":\"sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\",\"next_record_json\":{}}}",
            serde_json::to_string(ROOT_JSON.trim_end_matches(['\r', '\n']))
                .unwrap_or_else(|_| "\"\"".to_owned()),
            serde_json::to_string(RECORD_JSON.trim_end_matches(['\r', '\n']))
                .unwrap_or_else(|_| "\"\"".to_owned())
        );
        let result = shadow_settlement(&request);
        assert!(result.contains("\"status\":\"NO_RECORD\""), "{result}");
    }

    #[test]
    fn settlement_shadow_rejects_oversized_request() {
        let result = shadow_settlement(
            &"x".repeat(super::generation_assembly_shadow::MAX_REQUEST_BYTES + 1),
        );
        assert!(result.contains("\"diagnostic_code\":\"SXB-ABI-CAPACITY\""));
    }

    #[test]
    fn margin_capacity_operations_are_mutating() {
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_RESERVE_MARGIN_CAPACITY
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_SETTLE_MARGIN_CAPACITY
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_SUBMIT_MARGIN_LONG
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_SUBMIT_OPEN_SHORT
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_SUBMIT_CLOSE_SHORT
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_ACCRUE_BORROW_FEE
        ));
        assert!(is_mutating_live_operation(LIVE_BUFFER_OPERATION_REPAY_DEBT));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_CATALOG
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_CATALOG
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_REPLACE_PRODUCT_INDICES
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_OBSERVE_PRODUCT_QUOTES
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_INSTALL_PRODUCT_QUOTES
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_BORROW_POOLS
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_PRODUCT_CATALOG
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_CURRENT_COMMODITY_CONTRACTS
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_PRODUCT_QUOTES
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_PRODUCT_QUOTE_SNAPSHOT
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PREVIEW_OPEN_SHORT
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PREVIEW_COMMODITY_ORDER
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_OPEN_COMMODITY_POSITION
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_CLOSE_COMMODITY_POSITION
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_MARK_COMMODITY_CONTRACTS
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_SETTLE_COMMODITY_EXPIRY
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_COMMODITY_BOOK
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_OFFICIAL_CLOSE_HISTORY
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_DAY_CONSUMED
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_SET_EXTERNAL_QUOTES
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_HAS_COMMITTED_TRANSACTION
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_READ_COMPANY_VALUATION
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_CONVERGE_FUNDAMENTAL_PRICE
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERIOD_RETURN_REFERENCE
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PARSE_PRICE_DIRECTION_COLOR_CONVENTION
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_FORMAT_CREDIT_AMOUNT
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CATALOG_CANDIDATES
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CATALOG_ELIGIBILITY
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_ATTRIBUTION
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_SIGNAL
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_ACCUMULATE_PARTICIPANT_DAY
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PREPARE_OPENING_BALANCE_BOOTSTRAP
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_PARTICIPANT_FLOW
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_CONFLICT_ADAPTATION
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PREPARE_PARTICIPANT_MARKET_DAY_PLAN
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_SELECT_PARTICIPANT_MARKET_SIGNALS
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_RESOLVE_DEFAULT_PARTICIPANT_FLOW_POLICY
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_ESTIMATE_STOCK_LIQUIDATION_PRICE
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_CASH_SELLABLE_QUANTITY
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_FORMAT_HOLDING_AVERAGE_COST
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_PLAYER_MARKET_IMPACT
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_CALCULATE_MARKET_LIQUIDITY_BOOTSTRAP
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PARSE_PLAYER_NUMERIC_INPUT
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_ALLOCATE_ECONOMY_METRIC
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_MARKET_RETURN_PRESENTATION
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_MONTHLY_DIVIDEND_INCOME
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_RISK_EVENT_TIMELINE
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_COMPANY_CONDITION_NEWS_ROWS
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_COMPANY_NEWS_FEED
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_DIVIDEND_UI
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_DIVIDEND_UI_VIEW
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_PRICE_CHART_TRADE_SUMMARY
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_INTERPRET_PUBLIC_MARKET_SIGNAL
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_RESOLVE_TERMINAL_DISPLAY_SETTINGS
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_NORMALIZE_TERMINAL_ACCEPTANCE_CHECK
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PROJECT_TERMINAL_ACCEPTANCE_REPORT
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_EVALUATE_COMMITTED_STOCK_RISK
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_CLASSIFY_ECONOMY_SECTORS
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_PLAN_PRODUCT_INDEX_DEFINITIONS
        ));
        assert!(!is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_MIGRATE_COMPANY_CATALOG_LIFECYCLE
        ));
        assert!(is_mutating_live_operation(
            LIVE_BUFFER_OPERATION_ADVANCE_AND_SET_EXTERNAL_QUOTES
        ));
    }
}
