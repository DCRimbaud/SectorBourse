//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/ui_data_chain_validator.rs
//! Crate：sxb-application
//!
//! 职责：
//!   校验 UI 动态字段、交互控件和装饰常量的完整数据链清单，并汇总稳定错误码与覆盖率摘要。
//!
//! 边界与不变量：
//!   只处理不可变清单；动态项必须闭合 Rust committed 来源、ABI 字段、严格解析、只读 ViewModel 与处理器，
//!   交互项必须声明成功动作后的 committed 刷新后置条件，视口截断必须可滚动、分页或虚拟化访问。
//!
//! 已知风险：
//!   本模块只验证声明清单，不读取 Java/UI 源码证明清单本身没有遗漏；调用方仍需生成完整 inventory。
//!
//! 最近修改：2026-12-20 07:54:41 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::collections::{BTreeMap, BTreeSet};

use serde::{Deserialize, Serialize};

/// 当前 UI 数据链清单 schema 版本。
pub const UI_DATA_CHAIN_MANIFEST_SCHEMA_VERSION_V1: &str = "SXB_UI_DATA_CHAIN_MANIFEST_V1";

const ALL_CHAIN_STATES: [UiDataChainStateV1; 6] = [
    UiDataChainStateV1::Available,
    UiDataChainStateV1::Empty,
    UiDataChainStateV1::Unavailable,
    UiDataChainStateV1::Stale,
    UiDataChainStateV1::Unsupported,
    UiDataChainStateV1::Unbound,
];

/// 动态字段和交互控件必须显式表达的 UI 数据状态。
#[derive(Clone, Copy, Debug, Deserialize, Eq, Ord, PartialEq, PartialOrd, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum UiDataChainStateV1 {
    /// 数据可用并可绘制。
    Available,
    /// 数据成功读取但当前为空。
    Empty,
    /// 数据当前不可用。
    Unavailable,
    /// 当前只可展示旧 committed 快照。
    Stale,
    /// 当前输入形态或能力不受支持。
    Unsupported,
    /// 必要来源或绑定尚未建立。
    Unbound,
}

impl UiDataChainStateV1 {
    /// 返回稳定大写状态名。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Available => "AVAILABLE",
            Self::Empty => "EMPTY",
            Self::Unavailable => "UNAVAILABLE",
            Self::Stale => "STALE",
            Self::Unsupported => "UNSUPPORTED",
            Self::Unbound => "UNBOUND",
        }
    }
}

/// 清单项类型。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum UiDataChainEntryKindV1 {
    /// 页面中展示的动态字段。
    DynamicField,
    /// 可点击、按键或指针命中的交互控件。
    InteractiveControl,
    /// 仅引用装饰常量白名单的静态项。
    DecorationConstant,
}

/// 数据来源所属权威。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum UiDataChainSourceOwnerV1 {
    /// Rust 已提交、不可变的只读快照。
    RustCommittedSnapshot,
    /// 明确禁止的非 Rust committed 宿主状态读取。
    LegacyJavaState,
    /// 明确禁止的 Java 侧 UI 状态读取。
    JavaUiState,
    /// 固定装饰常量；不能作为动态值来源。
    DecorationConstant,
}

/// 视口截断后的访问策略。
#[derive(Clone, Copy, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum UiViewportOverflowPolicyV1 {
    /// 通过滚动访问视口外内容。
    Scroll,
    /// 通过分页访问视口外内容。
    Page,
    /// 通过虚拟化访问完整数据集。
    Virtualize,
    /// 直接丢弃视口外内容；清单校验必须拒绝。
    SilentTruncate,
}

/// 完整 UI 数据链清单。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct UiDataChainManifestV1 {
    /// 清单 schema 版本。
    pub schema_version: String,
    /// 工作台或页面的稳定清单标识。
    pub manifest_id: String,
    /// 当前清单覆盖范围。
    pub inventory: UiDataChainInventoryV1,
    /// 允许装饰项引用的固定常量白名单。
    pub decoration_constants: Vec<UiDecorationConstantV1>,
    /// 待校验的动态字段、交互控件和装饰常量项。
    pub entries: Vec<UiDataChainEntryV1>,
}

/// 100% 覆盖清单。
#[derive(Clone, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct UiDataChainInventoryV1 {
    /// 清单生成方是否确认全集已经枚举完整。
    #[serde(default)]
    pub complete: bool,
    /// 必须被条目逐一覆盖的动态字段和交互控件。
    #[serde(default)]
    pub expected: Vec<UiDataChainInventoryItemV1>,
}

/// 覆盖清单中的单个预期项。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct UiDataChainInventoryItemV1 {
    /// 对应清单条目的稳定 ID。
    pub id: String,
    /// 所属页面或区域。
    pub surface: String,
    /// 预期条目类型，只能是动态字段或交互控件。
    pub kind: UiDataChainEntryKindV1,
}

/// 单条 UI 数据链或装饰常量声明。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct UiDataChainEntryV1 {
    /// 条目稳定 ID。
    pub id: String,
    /// 条目类型。
    pub kind: UiDataChainEntryKindV1,
    /// 动态值来源；动态字段和交互控件至少需要一个 Rust committed 来源。
    #[serde(default)]
    pub sources: Vec<UiDataChainSourceV1>,
    /// 严格解析的 ABI 字段名。
    #[serde(default)]
    pub abi_field: Option<String>,
    /// 从 ABI 字段到 ViewModel 的严格解析器。
    #[serde(default)]
    pub parser: Option<UiStrictParserV1>,
    /// 只读 ViewModel 字段及其消费者。
    #[serde(default)]
    pub view_model: Option<UiReadOnlyViewModelV1>,
    /// 绘制与命中的处理器绑定。
    #[serde(default)]
    pub handlers: UiDataChainHandlersV1,
    /// 六种 UI 状态的显式语义。
    #[serde(default)]
    pub state_semantics: BTreeMap<UiDataChainStateV1, String>,
    /// 交互控件发出的动作及成功后置条件。
    #[serde(default)]
    pub action: Option<UiActionContractV1>,
    /// 集合型视口的容量、访问策略和溢出语义。
    #[serde(default)]
    pub viewport: Option<UiViewportContractV1>,
    /// 装饰项引用的白名单键。
    #[serde(default)]
    pub decoration_key: Option<String>,
    /// 条目内联固定常量；动态字段和交互控件不得填写。
    #[serde(default)]
    pub constant_value: Option<String>,
}

/// 一个数据来源声明。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct UiDataChainSourceV1 {
    /// Rust authority 中的稳定来源路径。
    pub name: String,
    /// 来源所有者。
    pub owner: UiDataChainSourceOwnerV1,
    /// 来源是否只能读取；Rust committed 来源必须为真。
    #[serde(default)]
    pub read_only: bool,
}

/// ABI 到 ViewModel 的严格解析器声明。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct UiStrictParserV1 {
    /// 严格解析器稳定名称。
    pub name: String,
    /// 是否严格解析；缺失或为假都会拒绝。
    #[serde(default)]
    pub strict: bool,
}

/// 只读 ViewModel 字段及显式消费者。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct UiReadOnlyViewModelV1 {
    /// ViewModel 字段名。
    pub field: String,
    /// ViewModel 是否创建后只读。
    #[serde(default)]
    pub read_only: bool,
    /// 读取该字段的绘制或命中消费者名称。
    #[serde(default)]
    pub consumers: Vec<String>,
}

/// 绘制与命中处理器名称。
#[derive(Clone, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct UiDataChainHandlersV1 {
    /// 绘制处理器名称。
    #[serde(default)]
    pub draw: Option<String>,
    /// 交互命中的处理器名称。
    #[serde(default)]
    pub hit: Option<String>,
}

/// 交互控件动作和成功后置条件。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct UiActionContractV1 {
    /// 玩家意图对应的稳定动作名。
    pub action_id: String,
    /// 成功动作后必须可观察到的 committed ViewModel 变化。
    #[serde(default)]
    pub postcondition: Option<UiActionPostconditionV1>,
}

/// 成功动作后的可观察刷新结果。
#[derive(Clone, Debug, Default, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct UiActionPostconditionV1 {
    /// 成功动作后必须发生变化的 ViewModel 字段。
    #[serde(default)]
    pub changed_view_model_fields: Vec<String>,
    /// 刷新必须来自新的 committed snapshot。
    #[serde(default)]
    pub requires_committed_refresh: bool,
}

/// 集合视口的完整访问语义。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct UiViewportContractV1 {
    /// 单次绘制的视口容量。
    pub capacity: u64,
    /// 视口外数据的访问方式。
    pub overflow_policy: UiViewportOverflowPolicyV1,
    /// 完整数据总量的 ViewModel 字段。
    #[serde(default)]
    pub total_count_field: Option<String>,
    /// 当前可见数量的 ViewModel 字段。
    #[serde(default)]
    pub visible_count_field: Option<String>,
}

/// 允许装饰项引用的固定常量。
#[derive(Clone, Debug, Deserialize, Eq, PartialEq, Serialize)]
#[serde(deny_unknown_fields)]
pub struct UiDecorationConstantV1 {
    /// 白名单稳定键。
    pub key: String,
    /// 固定常量的规范值。
    pub value: String,
}

/// UI 数据链清单的稳定错误码。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd, Serialize)]
pub enum UiDataChainErrorCodeV1 {
    /// JSON 无法严格解析或包含未知字段。
    #[serde(rename = "SXB-UI-CHAIN-INVALID-JSON")]
    InvalidJson,
    /// 清单 schema 版本不受支持。
    #[serde(rename = "SXB-UI-CHAIN-SCHEMA-VERSION")]
    UnsupportedSchemaVersion,
    /// 清单标识为空。
    #[serde(rename = "SXB-UI-CHAIN-MANIFEST-ID")]
    MissingManifestId,
    /// 覆盖清单未声明完整或没有预期项。
    #[serde(rename = "SXB-UI-CHAIN-INVENTORY-INCOMPLETE")]
    InventoryIncomplete,
    /// 覆盖清单存在重复 ID。
    #[serde(rename = "SXB-UI-CHAIN-INVENTORY-DUPLICATE")]
    DuplicateInventoryId,
    /// 覆盖清单项缺少 ID、区域或使用了非法类型。
    #[serde(rename = "SXB-UI-CHAIN-INVENTORY-ITEM")]
    InvalidInventoryItem,
    /// 清单条目 ID 重复。
    #[serde(rename = "SXB-UI-CHAIN-ENTRY-DUPLICATE")]
    DuplicateEntryId,
    /// 清单条目缺少 ID。
    #[serde(rename = "SXB-UI-CHAIN-ENTRY-ID")]
    MissingEntryId,
    /// 覆盖清单项没有对应条目。
    #[serde(rename = "SXB-UI-CHAIN-INVENTORY-UNCOVERED")]
    UncoveredInventoryItem,
    /// 动态条目没有进入覆盖清单。
    #[serde(rename = "SXB-UI-CHAIN-ENTRY-NOT-INVENTORIED")]
    EntryNotInInventory,
    /// 清单条目的类型与覆盖清单不一致。
    #[serde(rename = "SXB-UI-CHAIN-INVENTORY-KIND")]
    InventoryKindMismatch,
    /// 动态条目没有数据来源。
    #[serde(rename = "SXB-UI-CHAIN-SOURCE-MISSING")]
    MissingSource,
    /// 数据来源缺少稳定名称。
    #[serde(rename = "SXB-UI-CHAIN-SOURCE-NAME")]
    InvalidSourceName,
    /// 动态条目声明了非 Rust committed 宿主状态来源。
    #[serde(rename = "SXB-UI-CHAIN-LEGACY-JAVA-STATE")]
    LegacyJavaStateSource,
    /// 数据来源不是只读 committed 快照。
    #[serde(rename = "SXB-UI-CHAIN-SOURCE-MUTABLE")]
    SourceNotReadOnly,
    /// 固定装饰常量被声明为动态值。
    #[serde(rename = "SXB-UI-CHAIN-CONSTANT-AS-DYNAMIC")]
    ConstantAsDynamicValue,
    /// 缺少 ABI 字段。
    #[serde(rename = "SXB-UI-CHAIN-ABI-FIELD-MISSING")]
    MissingAbiField,
    /// 缺少具名严格解析器。
    #[serde(rename = "SXB-UI-CHAIN-PARSER-MISSING")]
    MissingStrictParser,
    /// 解析器未声明严格模式。
    #[serde(rename = "SXB-UI-CHAIN-PARSER-NON-STRICT")]
    NonStrictParser,
    /// 缺少只读 ViewModel 字段。
    #[serde(rename = "SXB-UI-CHAIN-VIEW-MODEL-MISSING")]
    MissingReadOnlyViewModel,
    /// ViewModel 未声明只读。
    #[serde(rename = "SXB-UI-CHAIN-VIEW-MODEL-MUTABLE")]
    ViewModelNotReadOnly,
    /// ViewModel 没有显式消费者。
    #[serde(rename = "SXB-UI-CHAIN-VIEW-MODEL-CONSUMER-MISSING")]
    MissingViewModelConsumer,
    /// 绘制或命中处理器未登记为该 ViewModel 的消费者。
    #[serde(rename = "SXB-UI-CHAIN-HANDLER-NOT-CONSUMER")]
    HandlerNotViewModelConsumer,
    /// 缺少绘制处理器。
    #[serde(rename = "SXB-UI-CHAIN-DRAW-HANDLER-MISSING")]
    MissingDrawHandler,
    /// 交互控件缺少命中处理器。
    #[serde(rename = "SXB-UI-CHAIN-HIT-HANDLER-MISSING")]
    MissingHitHandler,
    /// 交互控件缺少可执行动作。
    #[serde(rename = "SXB-UI-CHAIN-ACTION-HANDLER-MISSING")]
    MissingActionHandler,
    /// 非交互条目声明了点击动作。
    #[serde(rename = "SXB-UI-CHAIN-ACTION-KIND")]
    ActionKindMismatch,
    /// 点击成功后没有可观察效果。
    #[serde(rename = "SXB-UI-CHAIN-CLICK-WITHOUT-EFFECT")]
    ClickWithoutEffect,
    /// 成功动作后不要求从 committed snapshot 刷新。
    #[serde(rename = "SXB-UI-CHAIN-POSTCONDITION-NOT-COMMITTED")]
    PostconditionNotCommitted,
    /// 动作后置条件引用了清单中不存在的 ViewModel 字段。
    #[serde(rename = "SXB-UI-CHAIN-POSTCONDITION-FIELD")]
    UnknownPostconditionViewModelField,
    /// 动态项缺少某个状态语义。
    #[serde(rename = "SXB-UI-CHAIN-STATE-SEMANTICS-MISSING")]
    MissingStateSemantics,
    /// 状态语义为空文本。
    #[serde(rename = "SXB-UI-CHAIN-STATE-SEMANTIC-EMPTY")]
    EmptyStateSemantic,
    /// 视口策略会静默丢弃数据。
    #[serde(rename = "SXB-UI-CHAIN-VIEWPORT-SILENT-TRUNCATION")]
    SilentViewportTruncation,
    /// 视口容量为零。
    #[serde(rename = "SXB-UI-CHAIN-VIEWPORT-CAPACITY")]
    InvalidViewportCapacity,
    /// 非截断视口没有暴露总量与可见数量字段。
    #[serde(rename = "SXB-UI-CHAIN-VIEWPORT-OVERFLOW-SEMANTICS")]
    MissingViewportOverflowSemantics,
    /// 视口计数字段未在清单的只读 ViewModel 中声明。
    #[serde(rename = "SXB-UI-CHAIN-VIEWPORT-FIELD")]
    UnknownViewportViewModelField,
    /// 装饰常量白名单项缺少键或值。
    #[serde(rename = "SXB-UI-CHAIN-DECORATION-WHITELIST")]
    InvalidDecorationWhitelist,
    /// 装饰常量白名单键重复。
    #[serde(rename = "SXB-UI-CHAIN-DECORATION-DUPLICATE")]
    DuplicateDecorationKey,
    /// 装饰项引用了白名单之外的常量。
    #[serde(rename = "SXB-UI-CHAIN-DECORATION-NOT-WHITELISTED")]
    DecorationNotWhitelisted,
    /// 装饰项内联值与白名单值不一致。
    #[serde(rename = "SXB-UI-CHAIN-DECORATION-VALUE")]
    DecorationValueMismatch,
    /// 装饰项声明了只允许动态条目使用的数据链字段。
    #[serde(rename = "SXB-UI-CHAIN-DECORATION-DYNAMIC-FIELD")]
    DecorationDeclaresDynamicChain,
}

impl UiDataChainErrorCodeV1 {
    /// 返回稳定诊断码文本。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::InvalidJson => "SXB-UI-CHAIN-INVALID-JSON",
            Self::UnsupportedSchemaVersion => "SXB-UI-CHAIN-SCHEMA-VERSION",
            Self::MissingManifestId => "SXB-UI-CHAIN-MANIFEST-ID",
            Self::InventoryIncomplete => "SXB-UI-CHAIN-INVENTORY-INCOMPLETE",
            Self::DuplicateInventoryId => "SXB-UI-CHAIN-INVENTORY-DUPLICATE",
            Self::InvalidInventoryItem => "SXB-UI-CHAIN-INVENTORY-ITEM",
            Self::DuplicateEntryId => "SXB-UI-CHAIN-ENTRY-DUPLICATE",
            Self::MissingEntryId => "SXB-UI-CHAIN-ENTRY-ID",
            Self::UncoveredInventoryItem => "SXB-UI-CHAIN-INVENTORY-UNCOVERED",
            Self::EntryNotInInventory => "SXB-UI-CHAIN-ENTRY-NOT-INVENTORIED",
            Self::InventoryKindMismatch => "SXB-UI-CHAIN-INVENTORY-KIND",
            Self::MissingSource => "SXB-UI-CHAIN-SOURCE-MISSING",
            Self::InvalidSourceName => "SXB-UI-CHAIN-SOURCE-NAME",
            Self::LegacyJavaStateSource => "SXB-UI-CHAIN-LEGACY-JAVA-STATE",
            Self::SourceNotReadOnly => "SXB-UI-CHAIN-SOURCE-MUTABLE",
            Self::ConstantAsDynamicValue => "SXB-UI-CHAIN-CONSTANT-AS-DYNAMIC",
            Self::MissingAbiField => "SXB-UI-CHAIN-ABI-FIELD-MISSING",
            Self::MissingStrictParser => "SXB-UI-CHAIN-PARSER-MISSING",
            Self::NonStrictParser => "SXB-UI-CHAIN-PARSER-NON-STRICT",
            Self::MissingReadOnlyViewModel => "SXB-UI-CHAIN-VIEW-MODEL-MISSING",
            Self::ViewModelNotReadOnly => "SXB-UI-CHAIN-VIEW-MODEL-MUTABLE",
            Self::MissingViewModelConsumer => "SXB-UI-CHAIN-VIEW-MODEL-CONSUMER-MISSING",
            Self::HandlerNotViewModelConsumer => "SXB-UI-CHAIN-HANDLER-NOT-CONSUMER",
            Self::MissingDrawHandler => "SXB-UI-CHAIN-DRAW-HANDLER-MISSING",
            Self::MissingHitHandler => "SXB-UI-CHAIN-HIT-HANDLER-MISSING",
            Self::MissingActionHandler => "SXB-UI-CHAIN-ACTION-HANDLER-MISSING",
            Self::ActionKindMismatch => "SXB-UI-CHAIN-ACTION-KIND",
            Self::ClickWithoutEffect => "SXB-UI-CHAIN-CLICK-WITHOUT-EFFECT",
            Self::PostconditionNotCommitted => "SXB-UI-CHAIN-POSTCONDITION-NOT-COMMITTED",
            Self::UnknownPostconditionViewModelField => "SXB-UI-CHAIN-POSTCONDITION-FIELD",
            Self::MissingStateSemantics => "SXB-UI-CHAIN-STATE-SEMANTICS-MISSING",
            Self::EmptyStateSemantic => "SXB-UI-CHAIN-STATE-SEMANTIC-EMPTY",
            Self::SilentViewportTruncation => "SXB-UI-CHAIN-VIEWPORT-SILENT-TRUNCATION",
            Self::InvalidViewportCapacity => "SXB-UI-CHAIN-VIEWPORT-CAPACITY",
            Self::MissingViewportOverflowSemantics => "SXB-UI-CHAIN-VIEWPORT-OVERFLOW-SEMANTICS",
            Self::UnknownViewportViewModelField => "SXB-UI-CHAIN-VIEWPORT-FIELD",
            Self::InvalidDecorationWhitelist => "SXB-UI-CHAIN-DECORATION-WHITELIST",
            Self::DuplicateDecorationKey => "SXB-UI-CHAIN-DECORATION-DUPLICATE",
            Self::DecorationNotWhitelisted => "SXB-UI-CHAIN-DECORATION-NOT-WHITELISTED",
            Self::DecorationValueMismatch => "SXB-UI-CHAIN-DECORATION-VALUE",
            Self::DecorationDeclaresDynamicChain => "SXB-UI-CHAIN-DECORATION-DYNAMIC-FIELD",
        }
    }
}

/// 单条清单违例。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct UiDataChainViolationV1 {
    /// 稳定错误码。
    pub code: UiDataChainErrorCodeV1,
    /// 关联条目 ID；顶层错误为空。
    pub entry_id: Option<String>,
    /// 清单内字段路径。
    pub path: String,
    /// 便于诊断的中文细节。
    pub message: String,
}

/// 校验摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct UiDataChainValidationSummaryV1 {
    /// 去除首尾空白后的清单标识。
    pub manifest_id: String,
    /// 清单条目总数。
    pub entry_count: usize,
    /// 动态字段数。
    pub dynamic_field_count: usize,
    /// 交互控件数。
    pub interactive_control_count: usize,
    /// 装饰常量条目数。
    pub decoration_constant_count: usize,
    /// 覆盖清单预期项数。
    pub expected_inventory_count: usize,
    /// 已被清单条目按 ID 和类型覆盖的预期项数。
    pub covered_inventory_count: usize,
    /// 是否达到 100% inventory 覆盖。
    pub coverage_complete: bool,
    /// 无条目级错误的清单项数。
    pub passed_entry_count: usize,
    /// 存在条目级错误的清单项数。
    pub failed_entry_count: usize,
    /// 违例总数。
    pub violation_count: usize,
    /// 稳定单行摘要。
    pub text: String,
}

/// 一次清单校验的完整结果。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct UiDataChainValidationReportV1 {
    /// 是否完全通过。
    pub passed: bool,
    /// 去重并按文本排序的稳定错误码列表。
    pub error_codes: Vec<UiDataChainErrorCodeV1>,
    /// 全部违例，按条目、路径和错误码稳定排序。
    pub violations: Vec<UiDataChainViolationV1>,
    /// 覆盖率与计数摘要。
    pub summary: UiDataChainValidationSummaryV1,
}

/// 严格解析 JSON 清单但不执行语义校验。
pub fn parse_ui_data_chain_manifest_json(
    source: &str,
) -> Result<UiDataChainManifestV1, serde_json::Error> {
    serde_json::from_str(source)
}

/// 严格解析 JSON 清单并返回稳定错误码、违例与摘要。
pub fn validate_ui_data_chain_json(source: &str) -> UiDataChainValidationReportV1 {
    match parse_ui_data_chain_manifest_json(source) {
        Ok(manifest) => validate_ui_data_chain(&manifest),
        Err(error) => invalid_json_report(&error),
    }
}

/// 校验已解析的 UI 数据链清单。
pub fn validate_ui_data_chain(manifest: &UiDataChainManifestV1) -> UiDataChainValidationReportV1 {
    let mut collector = Collector::default();
    let manifest_id = manifest.manifest_id.trim().to_owned();

    if manifest.schema_version != UI_DATA_CHAIN_MANIFEST_SCHEMA_VERSION_V1 {
        collector.global(
            UiDataChainErrorCodeV1::UnsupportedSchemaVersion,
            "schema_version",
            format!(
                "schema_version 必须为 {}",
                UI_DATA_CHAIN_MANIFEST_SCHEMA_VERSION_V1
            ),
        );
    }
    if manifest_id.is_empty() {
        collector.global(
            UiDataChainErrorCodeV1::MissingManifestId,
            "manifest_id",
            "manifest_id 不能为空",
        );
    }

    let decoration_map =
        validate_decoration_whitelist(manifest.decoration_constants.as_slice(), &mut collector);

    let mut entries_by_id: BTreeMap<String, Vec<(usize, UiDataChainEntryKindV1)>> = BTreeMap::new();
    let mut declared_view_model_fields = BTreeSet::new();

    for (index, entry) in manifest.entries.iter().enumerate() {
        let entry_id = entry.id.trim();
        if entry_id.is_empty() {
            collector.entry_error(
                index,
                "",
                UiDataChainErrorCodeV1::MissingEntryId,
                format!("entries[{index}].id"),
                "清单条目必须声明稳定 ID",
            );
        } else {
            if entries_by_id.contains_key(entry_id) {
                collector.entry_error(
                    index,
                    entry_id,
                    UiDataChainErrorCodeV1::DuplicateEntryId,
                    format!("entries[{index}].id"),
                    format!("清单条目 ID 重复：{entry_id}"),
                );
            }
            entries_by_id
                .entry(entry_id.to_owned())
                .or_default()
                .push((index, entry.kind));
        }

        validate_entry(entry, index, &decoration_map, &mut collector);
        if matches!(
            entry.kind,
            UiDataChainEntryKindV1::DynamicField | UiDataChainEntryKindV1::InteractiveControl
        ) {
            if let Some(view_model) = &entry.view_model {
                let field = view_model.field.trim();
                if !field.is_empty() {
                    declared_view_model_fields.insert(field.to_owned());
                }
            }
        }
    }

    let dynamic_field_count = manifest
        .entries
        .iter()
        .filter(|entry| entry.kind == UiDataChainEntryKindV1::DynamicField)
        .count();
    let interactive_control_count = manifest
        .entries
        .iter()
        .filter(|entry| entry.kind == UiDataChainEntryKindV1::InteractiveControl)
        .count();
    let decoration_constant_count = manifest
        .entries
        .iter()
        .filter(|entry| entry.kind == UiDataChainEntryKindV1::DecorationConstant)
        .count();

    let inventory = &manifest.inventory;
    if !inventory.complete {
        collector.global(
            UiDataChainErrorCodeV1::InventoryIncomplete,
            "inventory.complete",
            "inventory.complete 必须为 true，才能声明 100% 覆盖",
        );
    }
    if inventory.expected.is_empty() {
        collector.global(
            UiDataChainErrorCodeV1::InventoryIncomplete,
            "inventory.expected",
            "inventory.expected 不能为空",
        );
    }

    let mut expected_ids = BTreeSet::new();
    let mut covered_inventory_ids = BTreeSet::new();
    let mut invalid_inventory_item = false;
    for (index, item) in inventory.expected.iter().enumerate() {
        let item_id = item.id.trim();
        let surface = item.surface.trim();
        let valid_kind = matches!(
            item.kind,
            UiDataChainEntryKindV1::DynamicField | UiDataChainEntryKindV1::InteractiveControl
        );
        let valid_item = !item_id.is_empty() && !surface.is_empty() && valid_kind;
        if !valid_item {
            invalid_inventory_item = true;
            collector.global(
                UiDataChainErrorCodeV1::InvalidInventoryItem,
                format!("inventory.expected[{index}]"),
                "覆盖清单项必须包含 ID、区域以及 DYNAMIC_FIELD 或 INTERACTIVE_CONTROL 类型",
            );
        }
        if item_id.is_empty() {
            continue;
        }
        if !expected_ids.insert(item_id.to_owned()) {
            collector.global(
                UiDataChainErrorCodeV1::DuplicateInventoryId,
                format!("inventory.expected[{index}].id"),
                format!("覆盖清单 ID 重复：{item_id}"),
            );
            continue;
        }
        let Some(candidates) = entries_by_id.get(item_id) else {
            collector.global(
                UiDataChainErrorCodeV1::UncoveredInventoryItem,
                format!("inventory.expected[{index}]"),
                format!("inventory 项没有对应清单条目：{item_id}"),
            );
            continue;
        };
        if !valid_kind || !candidates.iter().any(|(_, kind)| *kind == item.kind) {
            collector.global(
                UiDataChainErrorCodeV1::InventoryKindMismatch,
                format!("inventory.expected[{index}].kind"),
                format!("清单条目类型与 inventory 不一致：{item_id}"),
            );
            continue;
        }
        covered_inventory_ids.insert(item_id.to_owned());
    }
    let covered_inventory_count = covered_inventory_ids.len();

    let mut has_uninventoried_entry = false;
    for (entry_id, candidates) in &entries_by_id {
        for (index, kind) in candidates {
            if matches!(
                kind,
                UiDataChainEntryKindV1::DynamicField | UiDataChainEntryKindV1::InteractiveControl
            ) && !expected_ids.contains(entry_id)
            {
                has_uninventoried_entry = true;
                collector.entry_error(
                    *index,
                    entry_id,
                    UiDataChainErrorCodeV1::EntryNotInInventory,
                    format!("entries[{index}].id"),
                    format!("动态清单条目未登记到 inventory：{entry_id}"),
                );
            }
        }
    }

    validate_view_model_references(manifest, &declared_view_model_fields, &mut collector);

    let coverage_complete = inventory.complete
        && !inventory.expected.is_empty()
        && covered_inventory_count == inventory.expected.len()
        && !invalid_inventory_item
        && !has_uninventoried_entry;

    finish_report(
        manifest,
        ReportInputs {
            manifest_id,
            dynamic_field_count,
            interactive_control_count,
            decoration_constant_count,
            covered_inventory_count,
            coverage_complete,
        },
        collector,
    )
}

fn validate_decoration_whitelist(
    constants: &[UiDecorationConstantV1],
    collector: &mut Collector,
) -> BTreeMap<String, String> {
    let mut map = BTreeMap::new();
    for (index, constant) in constants.iter().enumerate() {
        let key = constant.key.trim();
        let value = constant.value.trim();
        if key.is_empty() || value.is_empty() {
            collector.global(
                UiDataChainErrorCodeV1::InvalidDecorationWhitelist,
                format!("decoration_constants[{index}]"),
                "装饰常量白名单项必须包含非空 key 和 value",
            );
            continue;
        }
        if map.contains_key(key) {
            collector.global(
                UiDataChainErrorCodeV1::DuplicateDecorationKey,
                format!("decoration_constants[{index}].key"),
                format!("装饰常量白名单键重复：{key}"),
            );
            continue;
        }
        map.insert(key.to_owned(), value.to_owned());
    }
    map
}

fn validate_entry(
    entry: &UiDataChainEntryV1,
    index: usize,
    decoration_map: &BTreeMap<String, String>,
    collector: &mut Collector,
) {
    match entry.kind {
        UiDataChainEntryKindV1::DynamicField | UiDataChainEntryKindV1::InteractiveControl => {
            validate_dynamic_chain(entry, index, collector);
        }
        UiDataChainEntryKindV1::DecorationConstant => {
            validate_decoration_entry(entry, index, decoration_map, collector);
        }
    }
}

fn validate_dynamic_chain(entry: &UiDataChainEntryV1, index: usize, collector: &mut Collector) {
    let entry_id = entry.id.trim();
    if entry.sources.is_empty() {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::MissingSource,
            format!("entries[{index}].sources"),
            "动态字段和交互控件必须声明至少一个 Rust committed 数据来源",
        );
    }
    for (source_index, source) in entry.sources.iter().enumerate() {
        let path = format!("entries[{index}].sources[{source_index}]");
        if source.name.trim().is_empty() {
            collector.entry_error(
                index,
                entry_id,
                UiDataChainErrorCodeV1::InvalidSourceName,
                format!("{path}.name"),
                "数据来源必须包含稳定路径",
            );
        }
        match source.owner {
            UiDataChainSourceOwnerV1::RustCommittedSnapshot => {
                if !source.read_only {
                    collector.entry_error(
                        index,
                        entry_id,
                        UiDataChainErrorCodeV1::SourceNotReadOnly,
                        format!("{path}.read_only"),
                        "Rust committed 来源必须声明 read_only=true",
                    );
                }
            }
            UiDataChainSourceOwnerV1::LegacyJavaState | UiDataChainSourceOwnerV1::JavaUiState => {
                collector.entry_error(
                    index,
                    entry_id,
                    UiDataChainErrorCodeV1::LegacyJavaStateSource,
                    format!("{path}.owner"),
                    "动态 UI 数据链只允许 Rust committed 只读来源",
                );
            }
            UiDataChainSourceOwnerV1::DecorationConstant => {
                collector.entry_error(
                    index,
                    entry_id,
                    UiDataChainErrorCodeV1::ConstantAsDynamicValue,
                    format!("{path}.owner"),
                    "装饰常量不能冒充动态值来源",
                );
            }
        }
    }
    if entry.constant_value.is_some() {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::ConstantAsDynamicValue,
            format!("entries[{index}].constant_value"),
            "动态字段和交互控件不能声明内联固定常量",
        );
    }
    if entry.decoration_key.as_deref().is_some() {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::ConstantAsDynamicValue,
            format!("entries[{index}].decoration_key"),
            "动态字段和交互控件不能引用装饰常量白名单",
        );
    }

    if entry
        .abi_field
        .as_deref()
        .map(str::trim)
        .unwrap_or("")
        .is_empty()
    {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::MissingAbiField,
            format!("entries[{index}].abi_field"),
            "链路必须声明 ABI 字段",
        );
    }

    match &entry.parser {
        None => collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::MissingStrictParser,
            format!("entries[{index}].parser"),
            "链路必须声明具名严格解析器",
        ),
        Some(parser) if parser.name.trim().is_empty() => collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::MissingStrictParser,
            format!("entries[{index}].parser.name"),
            "严格解析器必须具名",
        ),
        Some(parser) if !parser.strict => collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::NonStrictParser,
            format!("entries[{index}].parser.strict"),
            "ABI 到 ViewModel 的解析必须声明 strict=true",
        ),
        Some(_) => {}
    }

    validate_view_model(entry, index, collector);
    validate_handlers(entry, index, collector);
    if entry.kind == UiDataChainEntryKindV1::InteractiveControl {
        validate_interaction(entry, index, collector);
    } else if entry.action.is_some() {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::ActionKindMismatch,
            format!("entries[{index}].action"),
            "只有 INTERACTIVE_CONTROL 可以声明点击动作",
        );
    }
    validate_states(entry, index, collector);
    validate_viewport(entry, index, collector);
}

fn validate_view_model(entry: &UiDataChainEntryV1, index: usize, collector: &mut Collector) {
    let entry_id = entry.id.trim();
    let Some(view_model) = &entry.view_model else {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::MissingReadOnlyViewModel,
            format!("entries[{index}].view_model"),
            "链路必须声明只读 ViewModel 消费者",
        );
        return;
    };
    if view_model.field.trim().is_empty() {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::MissingReadOnlyViewModel,
            format!("entries[{index}].view_model.field"),
            "ViewModel 字段名不能为空",
        );
    }
    if !view_model.read_only {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::ViewModelNotReadOnly,
            format!("entries[{index}].view_model.read_only"),
            "ViewModel 必须声明 read_only=true",
        );
    }

    if view_model.consumers.is_empty() {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::MissingViewModelConsumer,
            format!("entries[{index}].view_model.consumers"),
            "ViewModel 必须声明至少一个绘制或命中消费者",
        );
        return;
    }
    let mut consumers = Vec::new();
    for (consumer_index, consumer) in view_model.consumers.iter().enumerate() {
        let consumer = consumer.trim();
        if consumer.is_empty() {
            collector.entry_error(
                index,
                entry_id,
                UiDataChainErrorCodeV1::MissingViewModelConsumer,
                format!("entries[{index}].view_model.consumers[{consumer_index}]"),
                "ViewModel 消费者名称不能为空",
            );
            continue;
        }
        consumers.push(consumer);
    }
    if consumers.is_empty() {
        return;
    }
    validate_handler_consumer(
        index,
        entry_id,
        "draw",
        entry.handlers.draw.as_deref(),
        &consumers,
        collector,
    );
    validate_handler_consumer(
        index,
        entry_id,
        "hit",
        entry.handlers.hit.as_deref(),
        &consumers,
        collector,
    );
}

fn validate_handler_consumer(
    index: usize,
    entry_id: &str,
    handler_kind: &str,
    handler: Option<&str>,
    consumers: &[&str],
    collector: &mut Collector,
) {
    let Some(handler) = handler.map(str::trim).filter(|name| !name.is_empty()) else {
        return;
    };
    if !consumers.contains(&handler) {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::HandlerNotViewModelConsumer,
            format!("entries[{index}].handlers.{handler_kind}"),
            format!("{handler_kind} 处理器未登记为 ViewModel 消费者：{handler}"),
        );
    }
}

fn validate_handlers(entry: &UiDataChainEntryV1, index: usize, collector: &mut Collector) {
    let entry_id = entry.id.trim();
    if entry
        .handlers
        .draw
        .as_deref()
        .map(str::trim)
        .unwrap_or("")
        .is_empty()
    {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::MissingDrawHandler,
            format!("entries[{index}].handlers.draw"),
            "动态字段和交互控件必须声明绘制处理器",
        );
    }
    if entry.kind == UiDataChainEntryKindV1::InteractiveControl
        && entry
            .handlers
            .hit
            .as_deref()
            .map(str::trim)
            .unwrap_or("")
            .is_empty()
    {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::MissingHitHandler,
            format!("entries[{index}].handlers.hit"),
            "交互控件必须声明命中处理器",
        );
    }
}

fn validate_interaction(entry: &UiDataChainEntryV1, index: usize, collector: &mut Collector) {
    let entry_id = entry.id.trim();
    let Some(action) = &entry.action else {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::MissingActionHandler,
            format!("entries[{index}].action"),
            "交互控件必须声明可执行动作",
        );
        return;
    };
    if action.action_id.trim().is_empty() {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::MissingActionHandler,
            format!("entries[{index}].action.action_id"),
            "交互动作必须包含稳定 action_id",
        );
        return;
    }
    let Some(postcondition) = &action.postcondition else {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::ClickWithoutEffect,
            format!("entries[{index}].action.postcondition"),
            "交互动作缺少成功后的可观察 postcondition",
        );
        return;
    };
    if postcondition.changed_view_model_fields.is_empty() {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::ClickWithoutEffect,
            format!("entries[{index}].action.postcondition.changed_view_model_fields"),
            "点击成功后必须至少改变一个 ViewModel 字段",
        );
    } else {
        for (field_index, field) in postcondition.changed_view_model_fields.iter().enumerate() {
            if field.trim().is_empty() {
                collector.entry_error(
                    index,
                    entry_id,
                    UiDataChainErrorCodeV1::ClickWithoutEffect,
                    format!(
                        "entries[{index}].action.postcondition.changed_view_model_fields[{field_index}]"
                    ),
                    "成功后置条件中的 ViewModel 字段名不能为空",
                );
            }
        }
    }
    if !postcondition.requires_committed_refresh {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::PostconditionNotCommitted,
            format!("entries[{index}].action.postcondition.requires_committed_refresh"),
            "成功动作后必须要求从新的 committed snapshot 刷新",
        );
    }
}

fn validate_states(entry: &UiDataChainEntryV1, index: usize, collector: &mut Collector) {
    let entry_id = entry.id.trim();
    for state in ALL_CHAIN_STATES {
        let path = format!("entries[{index}].state_semantics.{}", state.as_str());
        match entry.state_semantics.get(&state) {
            None => collector.entry_error(
                index,
                entry_id,
                UiDataChainErrorCodeV1::MissingStateSemantics,
                path,
                format!("缺少 {} 状态语义", state.as_str()),
            ),
            Some(semantics) if semantics.trim().is_empty() => collector.entry_error(
                index,
                entry_id,
                UiDataChainErrorCodeV1::EmptyStateSemantic,
                path,
                format!("{} 状态语义不能为空", state.as_str()),
            ),
            Some(_) => {}
        }
    }
}

fn validate_viewport(entry: &UiDataChainEntryV1, index: usize, collector: &mut Collector) {
    let entry_id = entry.id.trim();
    let Some(viewport) = &entry.viewport else {
        return;
    };
    if viewport.capacity == 0 {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::InvalidViewportCapacity,
            format!("entries[{index}].viewport.capacity"),
            "视口容量必须大于零",
        );
    }
    match viewport.overflow_policy {
        UiViewportOverflowPolicyV1::SilentTruncate => collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::SilentViewportTruncation,
            format!("entries[{index}].viewport.overflow_policy"),
            "视口禁止静默截断，必须使用 SCROLL、PAGE 或 VIRTUALIZE",
        ),
        UiViewportOverflowPolicyV1::Scroll
        | UiViewportOverflowPolicyV1::Page
        | UiViewportOverflowPolicyV1::Virtualize => {
            let total_missing = viewport
                .total_count_field
                .as_deref()
                .map(str::trim)
                .unwrap_or("")
                .is_empty();
            let visible_missing = viewport
                .visible_count_field
                .as_deref()
                .map(str::trim)
                .unwrap_or("")
                .is_empty();
            if total_missing || visible_missing {
                collector.entry_error(
                    index,
                    entry_id,
                    UiDataChainErrorCodeV1::MissingViewportOverflowSemantics,
                    format!("entries[{index}].viewport"),
                    "非截断视口必须暴露完整总量与当前可见数量字段",
                );
            } else if viewport.total_count_field.as_deref().map(str::trim)
                == viewport.visible_count_field.as_deref().map(str::trim)
            {
                collector.entry_error(
                    index,
                    entry_id,
                    UiDataChainErrorCodeV1::MissingViewportOverflowSemantics,
                    format!("entries[{index}].viewport"),
                    "非截断视口的总量与当前可见数量必须使用不同 ViewModel 字段",
                );
            }
        }
    }
}

fn validate_view_model_references(
    manifest: &UiDataChainManifestV1,
    declared_view_model_fields: &BTreeSet<String>,
    collector: &mut Collector,
) {
    for (entry_index, entry) in manifest.entries.iter().enumerate() {
        if !matches!(
            entry.kind,
            UiDataChainEntryKindV1::DynamicField | UiDataChainEntryKindV1::InteractiveControl
        ) {
            continue;
        }
        let entry_id = entry.id.trim();
        if entry.kind == UiDataChainEntryKindV1::InteractiveControl {
            if let Some(postcondition) = entry
                .action
                .as_ref()
                .and_then(|action| action.postcondition.as_ref())
            {
                for (field_index, field) in
                    postcondition.changed_view_model_fields.iter().enumerate()
                {
                    let field = field.trim();
                    if !field.is_empty() && !declared_view_model_fields.contains(field) {
                        collector.entry_error(
                            entry_index,
                            entry_id,
                            UiDataChainErrorCodeV1::UnknownPostconditionViewModelField,
                            format!(
                                "entries[{entry_index}].action.postcondition.changed_view_model_fields[{field_index}]"
                            ),
                            format!("成功后置条件引用了未声明的 ViewModel 字段：{field}"),
                        );
                    }
                }
            }
        }
        let Some(viewport) = &entry.viewport else {
            continue;
        };
        if viewport.overflow_policy == UiViewportOverflowPolicyV1::SilentTruncate {
            continue;
        }
        for (field_name, field_value) in [
            ("total_count_field", viewport.total_count_field.as_deref()),
            (
                "visible_count_field",
                viewport.visible_count_field.as_deref(),
            ),
        ] {
            let field = field_value.map(str::trim).unwrap_or("");
            if !field.is_empty() && !declared_view_model_fields.contains(field) {
                collector.entry_error(
                    entry_index,
                    entry_id,
                    UiDataChainErrorCodeV1::UnknownViewportViewModelField,
                    format!("entries[{entry_index}].viewport.{field_name}"),
                    format!("视口字段未在清单的只读 ViewModel 中声明：{field}"),
                );
            }
        }
    }
}

fn validate_decoration_entry(
    entry: &UiDataChainEntryV1,
    index: usize,
    decoration_map: &BTreeMap<String, String>,
    collector: &mut Collector,
) {
    let entry_id = entry.id.trim();
    let key = entry.decoration_key.as_deref().map(str::trim).unwrap_or("");
    let whitelisted = decoration_map.get(key);
    if key.is_empty() || whitelisted.is_none() {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::DecorationNotWhitelisted,
            format!("entries[{index}].decoration_key"),
            "装饰常量项必须引用白名单中的 key",
        );
    } else if let Some(whitelisted_value) = whitelisted {
        match entry.constant_value.as_deref().map(str::trim) {
            Some(value) if value == whitelisted_value => {}
            Some(_) => {
                collector.entry_error(
                    index,
                    entry_id,
                    UiDataChainErrorCodeV1::DecorationValueMismatch,
                    format!("entries[{index}].constant_value"),
                    "装饰项内联值与白名单值不一致",
                );
            }
            None => {
                collector.entry_error(
                    index,
                    entry_id,
                    UiDataChainErrorCodeV1::DecorationValueMismatch,
                    format!("entries[{index}].constant_value"),
                    "装饰项必须显式声明与白名单一致的 constant_value",
                );
            }
        }
    }

    let mut dynamic_paths = Vec::new();
    if !entry.sources.is_empty() {
        dynamic_paths.push(format!("entries[{index}].sources"));
        for (source_index, source) in entry.sources.iter().enumerate() {
            if matches!(
                source.owner,
                UiDataChainSourceOwnerV1::LegacyJavaState | UiDataChainSourceOwnerV1::JavaUiState
            ) {
                collector.entry_error(
                    index,
                    entry_id,
                    UiDataChainErrorCodeV1::LegacyJavaStateSource,
                    format!("entries[{index}].sources[{source_index}].owner"),
                    "装饰项不得携带非 Rust committed 状态来源",
                );
            }
        }
    }
    if entry.abi_field.is_some() {
        dynamic_paths.push(format!("entries[{index}].abi_field"));
    }
    if entry.parser.is_some() {
        dynamic_paths.push(format!("entries[{index}].parser"));
    }
    if entry.view_model.is_some() {
        dynamic_paths.push(format!("entries[{index}].view_model"));
    }
    if entry.handlers.draw.is_some() || entry.handlers.hit.is_some() {
        dynamic_paths.push(format!("entries[{index}].handlers"));
    }
    if !entry.state_semantics.is_empty() {
        dynamic_paths.push(format!("entries[{index}].state_semantics"));
    }
    if entry.action.is_some() {
        dynamic_paths.push(format!("entries[{index}].action"));
    }
    if entry.viewport.is_some() {
        dynamic_paths.push(format!("entries[{index}].viewport"));
    }
    for path in dynamic_paths {
        collector.entry_error(
            index,
            entry_id,
            UiDataChainErrorCodeV1::DecorationDeclaresDynamicChain,
            path,
            "装饰条目只能声明白名单常量和常量值，不能携带动态数据链字段",
        );
    }
}

fn finish_report(
    manifest: &UiDataChainManifestV1,
    inputs: ReportInputs,
    mut collector: Collector,
) -> UiDataChainValidationReportV1 {
    collector.violations.sort_by(|left, right| {
        let left_entry = left.entry_id.as_deref().unwrap_or("");
        let right_entry = right.entry_id.as_deref().unwrap_or("");
        left_entry
            .cmp(right_entry)
            .then_with(|| left.path.cmp(&right.path))
            .then_with(|| left.code.as_str().cmp(right.code.as_str()))
            .then_with(|| left.message.cmp(&right.message))
    });

    let mut error_codes = Vec::new();
    for violation in &collector.violations {
        if !error_codes.contains(&violation.code) {
            error_codes.push(violation.code);
        }
    }
    error_codes.sort_by_key(|code| code.as_str());

    let passed = collector.violations.is_empty();
    let failed_entry_count = collector.failed_entries.len();
    let passed_entry_count = (0..manifest.entries.len())
        .filter(|index| !collector.failed_entries.contains(index))
        .count();
    let violation_count = collector.violations.len();
    let label = if inputs.manifest_id.is_empty() {
        "-"
    } else {
        inputs.manifest_id.as_str()
    };
    let text = format!(
        "UI DATA CHAIN {} | manifest={} entries={} passed={} failed={} violations={} coverage={}/{} complete={}",
        if passed { "PASS" } else { "FAIL" },
        label,
        manifest.entries.len(),
        passed_entry_count,
        failed_entry_count,
        violation_count,
        inputs.covered_inventory_count,
        manifest.inventory.expected.len(),
        inputs.coverage_complete
    );
    let summary = UiDataChainValidationSummaryV1 {
        manifest_id: inputs.manifest_id,
        entry_count: manifest.entries.len(),
        dynamic_field_count: inputs.dynamic_field_count,
        interactive_control_count: inputs.interactive_control_count,
        decoration_constant_count: inputs.decoration_constant_count,
        expected_inventory_count: manifest.inventory.expected.len(),
        covered_inventory_count: inputs.covered_inventory_count,
        coverage_complete: inputs.coverage_complete,
        passed_entry_count,
        failed_entry_count,
        violation_count,
        text,
    };
    UiDataChainValidationReportV1 {
        passed,
        error_codes,
        violations: collector.violations,
        summary,
    }
}

fn invalid_json_report(error: &serde_json::Error) -> UiDataChainValidationReportV1 {
    let violation = UiDataChainViolationV1 {
        code: UiDataChainErrorCodeV1::InvalidJson,
        entry_id: None,
        path: "$".to_owned(),
        message: format!("JSON 严格解析失败：{error}"),
    };
    let text = "UI DATA CHAIN FAIL | manifest=- entries=0 passed=0 failed=0 violations=1 coverage=0/0 complete=false".to_owned();
    let summary = UiDataChainValidationSummaryV1 {
        manifest_id: String::new(),
        entry_count: 0,
        dynamic_field_count: 0,
        interactive_control_count: 0,
        decoration_constant_count: 0,
        expected_inventory_count: 0,
        covered_inventory_count: 0,
        coverage_complete: false,
        passed_entry_count: 0,
        failed_entry_count: 0,
        violation_count: 1,
        text,
    };
    UiDataChainValidationReportV1 {
        passed: false,
        error_codes: vec![UiDataChainErrorCodeV1::InvalidJson],
        violations: vec![violation],
        summary,
    }
}

struct ReportInputs {
    manifest_id: String,
    dynamic_field_count: usize,
    interactive_control_count: usize,
    decoration_constant_count: usize,
    covered_inventory_count: usize,
    coverage_complete: bool,
}

#[derive(Default)]
struct Collector {
    violations: Vec<UiDataChainViolationV1>,
    failed_entries: BTreeSet<usize>,
}

impl Collector {
    fn global(
        &mut self,
        code: UiDataChainErrorCodeV1,
        path: impl Into<String>,
        message: impl Into<String>,
    ) {
        self.violations.push(UiDataChainViolationV1 {
            code,
            entry_id: None,
            path: path.into(),
            message: message.into(),
        });
    }

    fn entry_error(
        &mut self,
        index: usize,
        entry_id: &str,
        code: UiDataChainErrorCodeV1,
        path: impl Into<String>,
        message: impl Into<String>,
    ) {
        self.failed_entries.insert(index);
        let trimmed_id = entry_id.trim();
        self.violations.push(UiDataChainViolationV1 {
            code,
            entry_id: (!trimmed_id.is_empty()).then(|| trimmed_id.to_owned()),
            path: path.into(),
            message: message.into(),
        });
    }
}
