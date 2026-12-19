//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/model.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   定义旧六域快照的原始输入、不可变预览、源证据、域摘要、版本集合与稳定拒绝码。
//!
//! 边界与不变量：
//!   所有字段对外只读；预览不携带写入能力，不静默补零，原值集合在构造后固定排序。
//!
//! 已知风险：
//!   新增原因码或摘要字段会扩展离线诊断契约，调用方需要按稳定字符串处理。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use serde::Serialize;
use sha2::{Digest, Sha256};
use std::cmp::Ordering;
use std::fmt::{Display, Formatter};
use std::sync::Arc;

/// 规范根在旧持久化输入中的精确键名。
pub const ROOT_KEY: &str = "sector_bourse.root";

/// 调用方交给只读导入器的单条原始键值 bytes。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LegacyStorageEntry {
    key: Vec<u8>,
    value: Vec<u8>,
}

impl LegacyStorageEntry {
    /// 使用原始键值 bytes 创建条目；不在此处解释文本或执行规范化。
    #[must_use]
    pub fn new(key: impl Into<Vec<u8>>, value: impl Into<Vec<u8>>) -> Self {
        Self {
            key: key.into(),
            value: value.into(),
        }
    }

    /// 使用 UTF-8 文本键值创建测试或薄包装输入。
    #[must_use]
    pub fn from_text(key: impl Into<String>, value: impl Into<String>) -> Self {
        Self {
            key: key.into().into_bytes(),
            value: value.into().into_bytes(),
        }
    }

    /// 返回未修改的原始键 bytes。
    #[must_use]
    pub fn key_bytes(&self) -> &[u8] {
        &self.key
    }

    /// 返回未修改的原始值 bytes。
    #[must_use]
    pub fn value_bytes(&self) -> &[u8] {
        &self.value
    }
}

/// 旧六域快照的只读输入集合。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct LegacySnapshotInput {
    entries: Vec<LegacyStorageEntry>,
}

impl LegacySnapshotInput {
    /// 创建一个条目顺序保持原样的只读输入。
    #[must_use]
    pub fn new(entries: Vec<LegacyStorageEntry>) -> Self {
        Self { entries }
    }

    /// 返回输入条目。
    #[must_use]
    pub fn entries(&self) -> &[LegacyStorageEntry] {
        &self.entries
    }
}

/// 旧六域 generation 的规范域集合。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum LegacyDomain {
    /// 市场与成交组合域。
    Market,
    /// 运行时账户、持仓、订单与账本域。
    Accounts,
    /// 公司生命周期域。
    Companies,
    /// 终止事件与执行状态域。
    Corporate,
    /// 可选但运行时恢复必需的 Rust live 历史载体域。
    History,
    /// 期初余额、钱包、档案、停产基线与开局配置域。
    Journal,
}

impl LegacyDomain {
    pub(crate) const MANIFEST_ORDER: [Self; 6] = [
        Self::Accounts,
        Self::Companies,
        Self::Corporate,
        Self::History,
        Self::Journal,
        Self::Market,
    ];

    pub(crate) const PHYSICAL_ORDER: [Self; 6] = [
        Self::Market,
        Self::Accounts,
        Self::Companies,
        Self::Corporate,
        Self::History,
        Self::Journal,
    ];

    /// 返回持久化键后缀。
    #[must_use]
    pub const fn key_suffix(self) -> &'static str {
        match self {
            Self::Market => "market",
            Self::Accounts => "accounts",
            Self::Companies => "companies",
            Self::Corporate => "corporate",
            Self::History => "history",
            Self::Journal => "journal",
        }
    }

    pub(crate) fn from_suffix(value: &str) -> Option<Self> {
        match value {
            "market" => Some(Self::Market),
            "accounts" => Some(Self::Accounts),
            "companies" => Some(Self::Companies),
            "corporate" => Some(Self::Corporate),
            "history" => Some(Self::History),
            "journal" => Some(Self::Journal),
            _ => None,
        }
    }

    pub(crate) const fn manifest_required(self) -> bool {
        !matches!(self, Self::History)
    }

    pub(crate) fn key(self, generation_id: &str) -> String {
        format!("sector_bourse.gen.{generation_id}.{}", self.key_suffix())
    }
}

/// HISTORY 域可确认的载体类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyHistoryKind {
    /// `SXB-RUST-LIVE-V1..V6` 换行分隔载体。
    RustLiveWrapper,
    /// Rust 权威装配层保存的 JSON HISTORY owner v1-v6。
    RustAuthorityOwner,
    /// `stage1.history.v1` 旧平铺钱包历史证据。
    Stage1Evidence,
    /// 显式 `history` 空域占位载荷。
    Placeholder,
}

/// 第一段只读校验预览的稳定结论。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyImportStatus {
    /// 第一段结构、版本与密码学校验通过；仍需后续显式确认，不授权写入。
    NeedsConfirmation,
    /// 存在至少一项阻断，不得进入后续写入阶段。
    Blocked,
}

impl LegacyImportStatus {
    /// 返回稳定大写标识。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::NeedsConfirmation => "NEEDS_CONFIRMATION",
            Self::Blocked => "BLOCKED",
        }
    }
}

/// 离线诊断与拒绝使用的稳定原因码。
#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyIssueCode {
    /// 缺少 `sector_bourse.root`。
    MissingRoot,
    /// 缺少活动 generation 的某个域条目。
    MissingDomain,
    /// manifest 未声明运行时恢复所需的域。
    MissingManifestPart,
    /// 必需 JSON 字段缺失。
    MissingField,
    /// 输入中出现重复物理键。
    DuplicateStorageKey,
    /// 同一域出现多个物理条目或同一集合内身份重复。
    DuplicateDomain,
    /// `sector_bourse.gen.*` 使用未知域后缀。
    UnknownDomain,
    /// 输入包含按活动 generation 范围过滤的旧代、恢复、边车或其他键。
    OutOfScope,
    /// 键或文档不是合法 UTF-8。
    InvalidUtf8,
    /// 存储键或规范标识含非法字符。
    InvalidStorageKey,
    /// 字符串包含控制字符或规范要求禁止的不可见字符。
    ControlCharacter,
    /// JSON 文法非法或不是对象。
    JsonSyntaxInvalid,
    /// JSON 截断于值或字符串结束之前。
    TruncatedJson,
    /// 同一 JSON 对象层出现重复键。
    JsonDuplicateKey,
    /// 声明长度与原始 UTF-8/UTF-16 度量不一致。
    DeclaredLengthMismatch,
    /// manifest 声明的域哈希与原始 bytes 不一致。
    DeclaredHashMismatch,
    /// root commit id 无法由规范根载荷重算。
    RootHashMismatch,
    /// manifest hash 无法由规范 parts 载荷重算。
    ManifestHashMismatch,
    /// 域自身包装哈希无法重算。
    DomainHashMismatch,
    /// 活动 generation、域键与域内身份不一致。
    GenerationMismatch,
    /// 物理域集合与根内 manifest 声明不一致。
    ManifestConflict,
    /// 两个已支持域给出互斥的同一身份事实。
    CrossDomainConflict,
    /// 压缩信封、长度、编码或展开内容损坏。
    CompressionInvalid,
    /// 已识别但当前第一段核心不支持的版本或格式。
    Unsupported,
    /// 已识别版本与根、外层信封或期望格式不匹配。
    VersionMismatch,
    /// 已支持版本违反固定字段集合、类型或规范约束。
    SchemaInvalid,
    /// 旧 CORPORATE 缺少存储域，不能以隐式空存储替代源证据。
    LegacyImplicitEmpty,
    /// HISTORY 包装器的段边界、保留哨兵或哈希不匹配。
    HistoryHashMismatch,
    /// 组合 journal 的外层 schema、字段或规范哈希不匹配。
    JournalHashMismatch,
    /// 旧格式展开达到 128 MiB 兼容保护上限；该阈值不是业务状态容量限制。
    LegacyExpansionLimitExceeded,
}

impl LegacyIssueCode {
    /// 返回稳定的大写字符串。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::MissingRoot => "MISSING_ROOT",
            Self::MissingDomain => "MISSING_DOMAIN",
            Self::MissingManifestPart => "MISSING_MANIFEST_PART",
            Self::MissingField => "MISSING_FIELD",
            Self::DuplicateStorageKey => "DUPLICATE_STORAGE_KEY",
            Self::DuplicateDomain => "DUPLICATE_DOMAIN",
            Self::UnknownDomain => "UNKNOWN_DOMAIN",
            Self::OutOfScope => "OUT_OF_SCOPE",
            Self::InvalidUtf8 => "INVALID_UTF8",
            Self::InvalidStorageKey => "INVALID_STORAGE_KEY",
            Self::ControlCharacter => "CONTROL_CHARACTER",
            Self::JsonSyntaxInvalid => "JSON_SYNTAX_INVALID",
            Self::TruncatedJson => "TRUNCATED_JSON",
            Self::JsonDuplicateKey => "JSON_DUPLICATE_KEY",
            Self::DeclaredLengthMismatch => "DECLARED_LENGTH_MISMATCH",
            Self::DeclaredHashMismatch => "DECLARED_HASH_MISMATCH",
            Self::RootHashMismatch => "ROOT_HASH_MISMATCH",
            Self::ManifestHashMismatch => "MANIFEST_HASH_MISMATCH",
            Self::DomainHashMismatch => "DOMAIN_HASH_MISMATCH",
            Self::GenerationMismatch => "GENERATION_MISMATCH",
            Self::ManifestConflict => "MANIFEST_CONFLICT",
            Self::CrossDomainConflict => "CROSS_DOMAIN_CONFLICT",
            Self::CompressionInvalid => "COMPRESSION_INVALID",
            Self::Unsupported => "UNSUPPORTED",
            Self::VersionMismatch => "VERSION_MISMATCH",
            Self::SchemaInvalid => "SCHEMA_INVALID",
            Self::LegacyImplicitEmpty => "LEGACY_IMPLICIT_EMPTY",
            Self::HistoryHashMismatch => "HISTORY_HASH_MISMATCH",
            Self::JournalHashMismatch => "JOURNAL_HASH_MISMATCH",
            Self::LegacyExpansionLimitExceeded => "LEGACY_EXPANSION_LIMIT_EXCEEDED",
        }
    }
}

impl Display for LegacyIssueCode {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.as_str())
    }
}

/// 一条在稳定路径上解释缺失、冲突或拒绝原因的证据。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyFinding {
    code: LegacyIssueCode,
    path: String,
    message: String,
    code_evidence: Vec<String>,
}

impl LegacyFinding {
    pub(crate) fn new(
        code: LegacyIssueCode,
        path: impl Into<String>,
        message: impl Into<String>,
    ) -> Self {
        Self {
            code,
            path: path.into(),
            message: message.into(),
            code_evidence: Vec::new(),
        }
    }

    pub(crate) fn with_code_evidence(
        mut self,
        evidence: impl IntoIterator<Item = impl Into<String>>,
    ) -> Self {
        self.code_evidence = evidence.into_iter().map(Into::into).collect();
        self
    }

    /// 返回稳定原因码。
    #[must_use]
    pub const fn code(&self) -> LegacyIssueCode {
        self.code
    }

    /// 返回诊断定位路径。
    #[must_use]
    pub fn path(&self) -> &str {
        &self.path
    }

    /// 返回中文契约说明与具体观察值。
    #[must_use]
    pub fn message(&self) -> &str {
        &self.message
    }

    /// 返回支持该诊断的源码证据路径和符号。
    #[must_use]
    pub fn code_evidence(&self) -> &[String] {
        &self.code_evidence
    }
}

/// 单条输入键值的不可变源证据。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacySourceRecord {
    key_text: Option<String>,
    key_sha256: String,
    value_sha256: String,
    utf8_bytes: u64,
    java_chars: Option<u64>,
    #[serde(skip)]
    key_bytes: Arc<[u8]>,
    #[serde(skip)]
    value_bytes: Arc<[u8]>,
}

impl LegacySourceRecord {
    pub(crate) fn capture(entry: &LegacyStorageEntry) -> Self {
        let key_bytes: Arc<[u8]> = Arc::from(entry.key_bytes());
        let value_bytes: Arc<[u8]> = Arc::from(entry.value_bytes());
        let key_text = std::str::from_utf8(&key_bytes).ok().map(str::to_owned);
        let value_text = std::str::from_utf8(&value_bytes).ok();
        Self {
            key_text,
            key_sha256: prefixed_sha256(&key_bytes),
            value_sha256: prefixed_sha256(&value_bytes),
            utf8_bytes: u64::try_from(value_bytes.len()).unwrap_or(u64::MAX),
            java_chars: value_text
                .map(|text| u64::try_from(text.encode_utf16().count()).unwrap_or(u64::MAX)),
            key_bytes,
            value_bytes,
        }
    }

    /// 返回原始键 bytes。
    #[must_use]
    pub fn key_bytes(&self) -> &[u8] {
        &self.key_bytes
    }

    /// 返回原始值 bytes。
    #[must_use]
    pub fn value_bytes(&self) -> &[u8] {
        &self.value_bytes
    }

    /// 返回合法 UTF-8 键文本；非法输入为空。
    #[must_use]
    pub fn key_text(&self) -> Option<&str> {
        self.key_text.as_deref()
    }

    /// 返回原始键 bytes 的带前缀哈希。
    #[must_use]
    pub fn key_sha256(&self) -> &str {
        &self.key_sha256
    }

    /// 返回原始值 bytes 的带前缀哈希。
    #[must_use]
    pub fn value_sha256(&self) -> &str {
        &self.value_sha256
    }

    /// 返回原始值 UTF-8 字节数。
    #[must_use]
    pub const fn utf8_bytes(&self) -> u64 {
        self.utf8_bytes
    }

    /// 返回原始值 UTF-16 code-unit 数；非法 UTF-8 时为空。
    #[must_use]
    pub const fn java_chars(&self) -> Option<u64> {
        self.java_chars
    }
}

/// 全部输入条目的聚合证据，保留每条原始 bytes 与稳定摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyEvidence {
    aggregate_sha256: String,
    entries: Vec<LegacySourceRecord>,
}

impl LegacyEvidence {
    pub(crate) fn capture(entries: &[LegacyStorageEntry]) -> Self {
        let mut digest = Sha256::new();
        digest.update(b"SXB_LEGACY_SNAPSHOT_IMPORT_INPUT_V1");
        let records = entries
            .iter()
            .map(|entry| {
                append_length_prefixed(&mut digest, entry.key_bytes());
                append_length_prefixed(&mut digest, entry.value_bytes());
                LegacySourceRecord::capture(entry)
            })
            .collect();
        Self {
            aggregate_sha256: format!("sha256:{}", lower_hex(digest.finalize())),
            entries: records,
        }
    }

    /// 返回按输入顺序绑定所有键值 bytes 的聚合 SHA-256。
    #[must_use]
    pub fn aggregate_sha256(&self) -> &str {
        &self.aggregate_sha256
    }

    /// 返回按原输入顺序冻结的逐条证据。
    #[must_use]
    pub fn entries(&self) -> &[LegacySourceRecord] {
        &self.entries
    }
}

/// 从根、各域外层信封与 HISTORY 载体识别出的旧版本集合。
#[derive(Clone, Debug, Default, Eq, PartialEq, Serialize)]
pub struct LegacyVersions {
    root_schema: Option<u32>,
    state_schema: Option<u32>,
    market_encoding: Option<u32>,
    accounts_encoding: Option<u32>,
    companies_schema: Option<u32>,
    corporate_schema: Option<u32>,
    history_version: Option<u32>,
    history_kind: Option<LegacyHistoryKind>,
    journal_schema: Option<u32>,
}

impl LegacyVersions {
    pub(crate) fn set_root(&mut self, root: Option<u32>, state: Option<u32>) {
        self.root_schema = root;
        self.state_schema = state;
    }

    pub(crate) fn set_domain_encoding(&mut self, domain: LegacyDomain, version: Option<u32>) {
        match domain {
            LegacyDomain::Market => self.market_encoding = version,
            LegacyDomain::Accounts => self.accounts_encoding = version,
            LegacyDomain::Companies => self.companies_schema = version,
            LegacyDomain::Corporate => self.corporate_schema = version,
            LegacyDomain::History => self.history_version = version,
            LegacyDomain::Journal => self.journal_schema = version,
        }
    }

    pub(crate) fn set_history_kind(&mut self, kind: Option<LegacyHistoryKind>) {
        self.history_kind = kind;
    }

    /// 返回 `root_schema_version`。
    #[must_use]
    pub const fn root_schema(&self) -> Option<u32> {
        self.root_schema
    }

    /// 返回 `state_schema_version`。
    #[must_use]
    pub const fn state_schema(&self) -> Option<u32> {
        self.state_schema
    }

    /// 返回 MARKET 外层 `canonical_encoding_version`。
    #[must_use]
    pub const fn market_encoding(&self) -> Option<u32> {
        self.market_encoding
    }

    /// 返回 ACCOUNTS 外层 `canonical_encoding_version`。
    #[must_use]
    pub const fn accounts_encoding(&self) -> Option<u32> {
        self.accounts_encoding
    }

    /// 返回 COMPANIES `schema_version`。
    #[must_use]
    pub const fn companies_schema(&self) -> Option<u32> {
        self.companies_schema
    }

    /// 返回 CORPORATE `schema_version`。
    #[must_use]
    pub const fn corporate_schema(&self) -> Option<u32> {
        self.corporate_schema
    }

    /// 返回 HISTORY 包装器版本或占位符版本。
    #[must_use]
    pub const fn history_version(&self) -> Option<u32> {
        self.history_version
    }

    /// 返回 HISTORY 已识别载体类别。
    #[must_use]
    pub const fn history_kind(&self) -> Option<LegacyHistoryKind> {
        self.history_kind
    }

    /// 返回 JOURNAL schema 版本。
    #[must_use]
    pub const fn journal_schema(&self) -> Option<u32> {
        self.journal_schema
    }
}

/// 单个旧域的原始摘要、清单声明与实际接受情况。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyDomainSummary {
    domain: LegacyDomain,
    key: Option<String>,
    present: bool,
    accepted: bool,
    actual_sha256: Option<String>,
    actual_utf8_bytes: Option<u64>,
    actual_java_chars: Option<u64>,
    declared_sha256: Option<String>,
    declared_utf8_bytes: Option<u64>,
    declared_java_chars: Option<u64>,
    version: Option<u32>,
}

impl LegacyDomainSummary {
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn observed(
        domain: LegacyDomain,
        key: String,
        actual_sha256: String,
        actual_utf8_bytes: u64,
        actual_java_chars: Option<u64>,
        declared_sha256: Option<String>,
        declared_utf8_bytes: Option<u64>,
        declared_java_chars: Option<u64>,
        version: Option<u32>,
        accepted: bool,
    ) -> Self {
        Self {
            domain,
            key: Some(key),
            present: true,
            accepted,
            actual_sha256: Some(actual_sha256),
            actual_utf8_bytes: Some(actual_utf8_bytes),
            actual_java_chars,
            declared_sha256,
            declared_utf8_bytes,
            declared_java_chars,
            version,
        }
    }

    pub(crate) fn missing(domain: LegacyDomain, key: Option<String>) -> Self {
        Self {
            domain,
            key,
            present: false,
            accepted: false,
            actual_sha256: None,
            actual_utf8_bytes: None,
            actual_java_chars: None,
            declared_sha256: None,
            declared_utf8_bytes: None,
            declared_java_chars: None,
            version: None,
        }
    }

    pub(crate) fn with_declaration(
        mut self,
        sha256: Option<String>,
        utf8_bytes: Option<u64>,
        java_chars: Option<u64>,
    ) -> Self {
        self.declared_sha256 = sha256;
        self.declared_utf8_bytes = utf8_bytes;
        self.declared_java_chars = java_chars;
        self
    }

    /// 返回域枚举。
    #[must_use]
    pub const fn domain(&self) -> LegacyDomain {
        self.domain
    }

    /// 返回观察到的物理键；域完全缺项且无候选时为空。
    #[must_use]
    pub fn key(&self) -> Option<&str> {
        self.key.as_deref()
    }

    /// 判断输入是否存在该域条目。
    #[must_use]
    pub const fn present(&self) -> bool {
        self.present
    }

    /// 判断该域是否通过全部已接线校验。
    #[must_use]
    pub const fn accepted(&self) -> bool {
        self.accepted
    }

    /// 返回原始值 bytes 的带前缀 SHA-256。
    #[must_use]
    pub fn actual_sha256(&self) -> Option<&str> {
        self.actual_sha256.as_deref()
    }

    /// 返回实际 UTF-8 字节数。
    #[must_use]
    pub const fn actual_utf8_bytes(&self) -> Option<u64> {
        self.actual_utf8_bytes
    }

    /// 返回实际 UTF-16 code-unit 数。
    #[must_use]
    pub const fn actual_java_chars(&self) -> Option<u64> {
        self.actual_java_chars
    }

    /// 返回 manifest 声明的带前缀哈希。
    #[must_use]
    pub fn declared_sha256(&self) -> Option<&str> {
        self.declared_sha256.as_deref()
    }

    /// 返回 manifest 声明的 UTF-8 字节数。
    #[must_use]
    pub const fn declared_utf8_bytes(&self) -> Option<u64> {
        self.declared_utf8_bytes
    }

    /// 返回 manifest 声明的 UTF-16 code-unit 数。
    #[must_use]
    pub const fn declared_java_chars(&self) -> Option<u64> {
        self.declared_java_chars
    }

    /// 返回已识别的域外层版本。
    #[must_use]
    pub const fn version(&self) -> Option<u32> {
        self.version
    }
}

/// 只读导入预检的不可变结果。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyImportPreview {
    status: LegacyImportStatus,
    evidence: LegacyEvidence,
    versions: LegacyVersions,
    missing: Vec<LegacyFinding>,
    conflicts: Vec<LegacyFinding>,
    rejections: Vec<LegacyFinding>,
    out_of_scope: Vec<LegacyFinding>,
    domains: Vec<LegacyDomainSummary>,
}

impl LegacyImportPreview {
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new(
        evidence: LegacyEvidence,
        versions: LegacyVersions,
        mut missing: Vec<LegacyFinding>,
        mut conflicts: Vec<LegacyFinding>,
        mut rejections: Vec<LegacyFinding>,
        mut out_of_scope: Vec<LegacyFinding>,
        mut domains: Vec<LegacyDomainSummary>,
    ) -> Self {
        sort_findings(&mut missing);
        sort_findings(&mut conflicts);
        sort_findings(&mut rejections);
        sort_findings(&mut out_of_scope);
        domains.sort_by_key(|summary| summary.domain);
        let status = if missing.is_empty() && conflicts.is_empty() && rejections.is_empty() {
            LegacyImportStatus::NeedsConfirmation
        } else {
            LegacyImportStatus::Blocked
        };
        Self {
            status,
            evidence,
            versions,
            missing,
            conflicts,
            rejections,
            out_of_scope,
            domains,
        }
    }

    /// 返回稳定总体状态。
    #[must_use]
    pub const fn status(&self) -> LegacyImportStatus {
        self.status
    }

    /// 判断第一段结构、版本与闭包校验是否通过；通过后仍不授权写入。
    #[must_use]
    pub const fn is_validated_preview(&self) -> bool {
        matches!(self.status, LegacyImportStatus::NeedsConfirmation)
    }

    /// 判断预览是否已通过第一段校验且等待后续显式确认。
    #[must_use]
    pub const fn needs_confirmation(&self) -> bool {
        matches!(self.status, LegacyImportStatus::NeedsConfirmation)
    }

    /// 返回原始输入证据。
    #[must_use]
    pub const fn evidence(&self) -> &LegacyEvidence {
        &self.evidence
    }

    /// 返回识别到的旧版本集合。
    #[must_use]
    pub const fn versions(&self) -> &LegacyVersions {
        &self.versions
    }

    /// 返回缺项。
    #[must_use]
    pub fn missing(&self) -> &[LegacyFinding] {
        &self.missing
    }

    /// 返回冲突。
    #[must_use]
    pub fn conflicts(&self) -> &[LegacyFinding] {
        &self.conflicts
    }

    /// 返回格式拒绝与 UNSUPPORTED 原因。
    #[must_use]
    pub fn rejections(&self) -> &[LegacyFinding] {
        &self.rejections
    }

    /// 返回已保留在源证据中、但不属于活动根加六域范围的条目诊断。
    #[must_use]
    pub fn out_of_scope(&self) -> &[LegacyFinding] {
        &self.out_of_scope
    }

    /// 返回按固定域顺序排列的原始域摘要。
    #[must_use]
    pub fn domains(&self) -> &[LegacyDomainSummary] {
        &self.domains
    }
}

fn sort_findings(findings: &mut [LegacyFinding]) {
    findings.sort_by(|left, right| {
        left.path
            .cmp(&right.path)
            .then_with(|| left.code.as_str().cmp(right.code.as_str()))
            .then_with(|| left.message.cmp(&right.message))
    });
}

fn append_length_prefixed(digest: &mut Sha256, value: &[u8]) {
    let length = u64::try_from(value.len()).unwrap_or(u64::MAX);
    digest.update(length.to_be_bytes());
    digest.update(value);
}

fn prefixed_sha256(value: &[u8]) -> String {
    format!("sha256:{}", lower_hex(Sha256::digest(value)))
}

fn lower_hex(value: impl AsRef<[u8]>) -> String {
    let mut output = String::with_capacity(value.as_ref().len().saturating_mul(2));
    for byte in value.as_ref() {
        use std::fmt::Write as _;
        let _ = write!(&mut output, "{byte:02x}");
    }
    output
}

impl Ord for LegacyDomainSummary {
    fn cmp(&self, other: &Self) -> Ordering {
        self.domain.cmp(&other.domain)
    }
}

impl PartialOrd for LegacyDomainSummary {
    fn partial_cmp(&self, other: &Self) -> Option<Ordering> {
        Some(self.cmp(other))
    }
}
