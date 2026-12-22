//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/reconstruction.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   在第一段预览通过后，重建可独立验证的根与六域只读业务模型，并为缺少业务解码器的域输出稳定缺口。
//!
//! 边界与不变量：
//!   只消费内存中的原始字节并调用不可变解码器，不写 StateStore、JNI 或生产路径；缺域或解码失败不补空对象。
//!
//! 已知风险：
//!   非空参与者上下文由生产参与者模型严格解码并以只读位置视图保留，可按需合并到生产市场状态；
//!   ACCOUNTS 引用的 ORDER fill-policy 按生产订单 owner 校验。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use crate::encoding::{decompress_stored, hash_text};
use crate::importer::preview;
use crate::json::{parse_object, JsonValue};
use crate::legacy_accounts_codec::{
    decode_accounts as decode_legacy_accounts, extract_accounts_ledger, AccountsCodecError,
};
use crate::legacy_fill_snapshot::LegacyParticipantFillPortfolioV1;
use crate::legacy_journal_codec::decode_journal_v3_plus;
use crate::legacy_json::LegacyLedgerIndex;
use crate::legacy_live_runtime::{
    decode_legacy_live_cash_stock_snapshot, decode_legacy_live_quotes_array_json,
    has_legacy_market_fields,
};
use crate::legacy_market_codec::{
    decode_market as decode_legacy_market, DecodedMarket, MarketCodecError,
};
use crate::legacy_participant_context::{
    LegacyMarketParticipantContextV1, LegacyParticipantContextScopeV1,
};
use crate::legacy_sealed_market_codec::LegacySealedMarketPortfolioV1;
use crate::model::{
    LegacyDomain, LegacyDomainSummary, LegacyHistoryKind, LegacyImportPreview, LegacyImportStatus,
    LegacySnapshotInput, ROOT_KEY,
};
use crate::root::{parse_root, ParsedRoot};
use serde::Serialize;
use std::collections::BTreeMap;
use sxb_application::{
    decode_history_part, decode_live_cash_stock_snapshot, decode_sector_bourse_journal,
    encode_live_cash_stock_snapshot, encode_sector_bourse_journal, HistoryPartV1,
    RuntimeFillPortfolioSnapshotV1, RuntimeMarketPartV1, RustAuthorityHistoryOwnerV1,
};
use sxb_corporate::{
    decode_dividend_runtime_snapshot, encode_company_lifecycle_snapshot, CompaniesStatePartV1,
    CompanyLifecycleSnapshotV1, CorporateStatePartV1,
};
use sxb_funds::{decode_fund_book, decode_fund_runtime_snapshot};
use sxb_ledger::LedgerSnapshot;
use sxb_products::{decode_commodity_quotes, decode_product_catalog};
use sxb_settlement::{decode_termination_event_snapshot, decode_termination_store_snapshot};
use sxb_statestore::{
    decode_accounts_part, decode_root, encode_accounts_part, encode_root, AccountsPartV1,
};
use sxb_types::GenerationId;

const ROOT_DECODER_EVIDENCE: &[&str] = &[
    "rust/crates/sxb-statestore/src/root.rs:decode_root",
    "rust/crates/sxb-statestore/src/root.rs:encode_root",
];
const MARKET_DECODER_EVIDENCE: &[&str] = &[
    "rust/crates/sxb-application/src/runtime_market_part.rs:RuntimeMarketPartV1::decode",
    "rust/crates/sxb-application/src/runtime_fill_portfolio_snapshot_codec.rs:decode_market_part",
];
const MARKET_REFERENCED_EVIDENCE: &[&str] = &[
    "rust/crates/sxb-application/src/runtime_fill_snapshot_codec.rs:decode",
    "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeFillPortfolioSnapshotCodec.java:decodeCompactWithLedger",
    "src/main/java/org/sectorbourse/adapters/persistence/memory/CoreSessionRuntimeStateStoreMapper.java:decodeMarketPart",
    "src/test/java/org/sectorbourse/adapters/persistence/memory/RuntimeFillPortfolioSealedMigrationTest.java:acceptsFullV1V2V4PortfoliosAndLegacySingleMarketSources",
];
const MARKET_SEALED_EVIDENCE: &[&str] = &[
    "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeFillPortfolioSnapshotCodec.java:decodeSealedCompactWithLedger",
    "src/main/java/org/sectorbourse/contracts/runtime/RuntimeFillSealedSnapshotV1.java:computeStateHash",
];
const MARKET_LEDGER_EVIDENCE: &[&str] = &[
    "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeFillPortfolioSnapshotCodec.java:decodeWithLedger",
    "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeAccountsPartCodec.java:decodeObject",
];
const ACCOUNTS_DECODER_EVIDENCE: &[&str] = &[
    "rust/crates/sxb-statestore/src/accounts_part.rs:decode_accounts_part",
    "rust/crates/sxb-statestore/src/accounts_part.rs:CANONICAL_ENCODING_VERSION",
];
const ACCOUNTS_GAP_EVIDENCE: &[&str] = &[
    "rust/crates/sxb-statestore/src/accounts_part.rs:decode_accounts_part",
    "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeAccountsPartCodec.java:CANONICAL_ENCODING_VERSION_V2/V3",
];
const ACCOUNTS_REFERENCED_EVIDENCE: &[&str] = &[
    "rust/crates/sxb-statestore/src/accounts_part.rs:decode_accounts_part",
    "rust/crates/sxb-orders/src/decode.rs:decode_order_snapshot",
    "src/main/java/org/sectorbourse/adapters/persistence/memory/RuntimeAccountsPartCodec.java:decodeObject",
];
const COMPANIES_DECODER_EVIDENCE: &[&str] = &[
    "rust/crates/sxb-corporate/src/state_parts.rs:CompaniesStatePartV1::from_state_store",
    "rust/crates/sxb-corporate/src/state_parts.rs:CompaniesStatePartV1::decoded_snapshot",
];
const CORPORATE_DECODER_EVIDENCE: &[&str] =
    &["rust/crates/sxb-corporate/src/state_parts.rs:CorporateStatePartV1::from_state_store"];
const HISTORY_WRAPPER_EVIDENCE: &[&str] = &[
    "rust/crates/sxb-application/src/generation_assembly.rs:decode_history_part",
    "src/main/java/org/sectorbourse/adapters/persistence/memory/RustLiveHistoryPartCodec.java:PREFIX..PREFIX_V6",
];
const HISTORY_AUTHORITY_EVIDENCE: &[&str] = &[
    "rust/crates/sxb-application/src/rust_authority_history_owner.rs:RustAuthorityHistoryOwnerV1::decode",
    "rust/crates/sxb-application/src/generation_assembly.rs:decode_history_part",
    "src/main/java/org/sectorbourse/adapters/persistence/memory/RustLiveHistoryPartCodec.java:PREFIX..PREFIX_V6",
];
const JOURNAL_DECODER_EVIDENCE: &[&str] =
    &["rust/crates/sxb-application/src/sector_bourse_journal.rs:decode_sector_bourse_journal"];
const JOURNAL_V3_PLUS_EVIDENCE: &[&str] = &[
    "rust/crates/sxb-application/src/sector_bourse_journal.rs:decode_sector_bourse_journal",
    "src/main/java/org/sectorbourse/adapters/persistence/memory/SectorBourseJournalCodec.java:decode",
];
const JOURNAL_GAP_EVIDENCE: &[&str] = &[
    "rust/crates/sxb-application/src/sector_bourse_journal.rs:decode_sector_bourse_journal",
    "src/main/java/org/sectorbourse/adapters/persistence/memory/SectorBourseJournalCodec.java:SCHEMA_V3..V5",
];

/// 根与六域结构化重建的总体状态；所有有效状态都不授权写入。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyReconstructionStatus {
    /// 根与六域均已由强类型业务解码器重建，仍需后续显式确认。
    ReadyForConfirmation,
    /// 根与至少一个域已重建，但仍有域缺少当前 Rust 完整业务解码器。
    PartialGaps,
    /// 第一段预览未通过，或根业务解码失败，禁止发布任何重建结果。
    Blocked,
}

impl LegacyReconstructionStatus {
    /// 返回稳定大写标识。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::ReadyForConfirmation => "READY_FOR_CONFIRMATION",
            Self::PartialGaps => "PARTIAL_GAPS",
            Self::Blocked => "BLOCKED",
        }
    }
}

/// 域级重建结果使用的稳定缺口码。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyGapCode {
    /// 第一段预览未通过，整体重建被阻断。
    InputPreviewBlocked,
    /// 根未通过现有 Rust 强类型解码器。
    RootBusinessDecoderFailed,
    /// MARKET 已识别但当前 Rust 缺少该版本完整业务解码器。
    MarketBusinessDecoderUnavailable,
    /// MARKET v2-v5 事务引用需要已成功解码的同代 ACCOUNTS 账本。
    MarketLedgerIndexUnavailable,
    /// MARKET 旧载体形状无法由当前只读导入模型表达。
    MarketReferencedShapeUnsupported,
    /// MARKET 强类型业务解码失败。
    MarketBusinessDecoderFailed,
    /// ACCOUNTS 已识别但当前 Rust 缺少该版本完整业务解码器。
    AccountsBusinessDecoderUnavailable,
    /// ACCOUNTS v1 强类型解码失败。
    AccountsBusinessDecoderFailed,
    /// COMPANIES 强类型解码失败。
    CompaniesBusinessDecoderFailed,
    /// CORPORATE 缺少已成功重建的 COMPANIES 交叉引用对象。
    CorporateRequiresCompaniesReconstruction,
    /// CORPORATE 强类型解码或跨 owner 校验失败。
    CorporateBusinessDecoderFailed,
    /// HISTORY 包装器的段形状无法重建。
    HistoryWrapperShapeInvalid,
    /// HISTORY 内嵌 live 运行时载荷无法通过现有 Rust 解码器。
    HistoryLiveRuntimeDecoderFailed,
    /// HISTORY 内嵌产品目录载荷无法通过现有 Rust 解码器。
    HistoryProductCatalogDecoderFailed,
    /// HISTORY 内嵌商品报价载荷无法通过现有 Rust 解码器。
    HistoryProductQuoteDecoderFailed,
    /// HISTORY 内嵌基金载荷无法通过现有 Rust 解码器。
    HistoryFundDecoderFailed,
    /// HISTORY 内嵌分红运行时载荷无法通过现有 Rust 解码器。
    HistoryDividendRuntimeDecoderFailed,
    /// HISTORY owner、占位符或旧阶段载体的强类型解码失败。
    HistoryAuthorityDecoderFailed,
    /// JOURNAL 已识别但当前 Rust 缺少该版本完整业务解码器。
    JournalBusinessDecoderUnavailable,
    /// JOURNAL v1/v2 强类型解码失败。
    JournalBusinessDecoderFailed,
}

impl LegacyGapCode {
    /// 返回稳定大写标识。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::InputPreviewBlocked => "INPUT_PREVIEW_BLOCKED",
            Self::RootBusinessDecoderFailed => "ROOT_BUSINESS_DECODER_FAILED",
            Self::MarketBusinessDecoderUnavailable => "MARKET_BUSINESS_DECODER_UNAVAILABLE",
            Self::MarketLedgerIndexUnavailable => "MARKET_LEDGER_INDEX_UNAVAILABLE",
            Self::MarketReferencedShapeUnsupported => "MARKET_REFERENCED_SHAPE_UNSUPPORTED",
            Self::MarketBusinessDecoderFailed => "MARKET_BUSINESS_DECODER_FAILED",
            Self::AccountsBusinessDecoderUnavailable => "ACCOUNTS_BUSINESS_DECODER_UNAVAILABLE",
            Self::AccountsBusinessDecoderFailed => "ACCOUNTS_BUSINESS_DECODER_FAILED",
            Self::CompaniesBusinessDecoderFailed => "COMPANIES_BUSINESS_DECODER_FAILED",
            Self::CorporateRequiresCompaniesReconstruction => {
                "CORPORATE_REQUIRES_COMPANIES_RECONSTRUCTION"
            }
            Self::CorporateBusinessDecoderFailed => "CORPORATE_BUSINESS_DECODER_FAILED",
            Self::HistoryWrapperShapeInvalid => "HISTORY_WRAPPER_SHAPE_INVALID",
            Self::HistoryLiveRuntimeDecoderFailed => "HISTORY_LIVE_RUNTIME_DECODER_FAILED",
            Self::HistoryProductCatalogDecoderFailed => "HISTORY_PRODUCT_CATALOG_DECODER_FAILED",
            Self::HistoryProductQuoteDecoderFailed => "HISTORY_PRODUCT_QUOTE_DECODER_FAILED",
            Self::HistoryFundDecoderFailed => "HISTORY_FUND_DECODER_FAILED",
            Self::HistoryDividendRuntimeDecoderFailed => "HISTORY_DIVIDEND_RUNTIME_DECODER_FAILED",
            Self::HistoryAuthorityDecoderFailed => "HISTORY_AUTHORITY_DECODER_FAILED",
            Self::JournalBusinessDecoderUnavailable => "JOURNAL_BUSINESS_DECODER_UNAVAILABLE",
            Self::JournalBusinessDecoderFailed => "JOURNAL_BUSINESS_DECODER_FAILED",
        }
    }
}

/// 已闭合 MARKET v1-v5 载体在规范化前后的结构类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyMarketRepresentation {
    /// 多工具 portfolio 载体或其紧凑信封。
    Portfolio,
    /// 单工具裸 fill 快照载体，规范输出包装为单 lane portfolio。
    LegacySingleMarket,
}

/// 根信封的不可变只读重建模型。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyRootModel {
    root_schema_version: u32,
    state_schema_version: u32,
    root_commit_sequence: u64,
    root_commit_id: String,
    lineage_id: String,
    opening_basis_id: Option<String>,
    active_generation_id: String,
    active_manifest_sha256: String,
    previous_generation_id: Option<String>,
    terminal_state: Option<String>,
    normalized_output: String,
}

impl LegacyRootModel {
    /// 返回根 schema 版本。
    #[must_use]
    pub const fn root_schema_version(&self) -> u32 {
        self.root_schema_version
    }
    /// 返回状态 schema 版本。
    #[must_use]
    pub const fn state_schema_version(&self) -> u32 {
        self.state_schema_version
    }
    /// 返回根提交序列。
    #[must_use]
    pub const fn root_commit_sequence(&self) -> u64 {
        self.root_commit_sequence
    }
    /// 返回规范根提交标识。
    #[must_use]
    pub fn root_commit_id(&self) -> &str {
        &self.root_commit_id
    }
    /// 返回谱系身份。
    #[must_use]
    pub fn lineage_id(&self) -> &str {
        &self.lineage_id
    }
    /// 返回可选的期初基准身份。
    #[must_use]
    pub fn opening_basis_id(&self) -> Option<&str> {
        self.opening_basis_id.as_deref()
    }
    /// 返回活动 generation 身份。
    #[must_use]
    pub fn active_generation_id(&self) -> &str {
        &self.active_generation_id
    }
    /// 返回活动 manifest 的大小写敏感摘要。
    #[must_use]
    pub fn active_manifest_sha256(&self) -> &str {
        &self.active_manifest_sha256
    }
    /// 返回可选前一代 identity。
    #[must_use]
    pub fn previous_generation_id(&self) -> Option<&str> {
        self.previous_generation_id.as_deref()
    }
    /// 返回可选终态名称。
    #[must_use]
    pub fn terminal_state(&self) -> Option<&str> {
        self.terminal_state.as_deref()
    }
    /// 返回现有 Rust root 编码器生成的规范 JSON。
    #[must_use]
    pub fn normalized_output(&self) -> &str {
        &self.normalized_output
    }
}

/// 已闭合 MARKET v1-v5 的不可变只读业务模型。
///
/// 除兼容查询用的计数与 hash 外，模型保留完整强类型载荷；v5 sealed 载荷包含近期市场状态、
/// 完整保留记录、归档封条、展示历史与移除前缀承诺，不以摘要替代已保留的源历史。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyMarketModel {
    encoding_version: u32,
    representation: LegacyMarketRepresentation,
    generation_id: String,
    primary_instrument_id: String,
    instrument_ids: Vec<String>,
    market_state_count: u64,
    fill_record_count: u64,
    state_hash: String,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    participant_contexts: Vec<LegacyMarketParticipantContextV1>,
    #[serde(skip)]
    payload: LegacyMarketPayload,
}

/// MARKET 强类型重建载荷。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum LegacyMarketPayload {
    /// v1-v4 完整历史 portfolio，包含裸单市场的单 lane 包装结果。
    Full(RuntimeFillPortfolioSnapshotV1),
    /// v2-v4 带非空旧参与者上下文 sidecar 的完整历史 portfolio。
    ParticipantContextFull(LegacyParticipantFillPortfolioV1),
    /// v5 sealed portfolio，包含近期窗口、归档封条和展示历史。
    Sealed(LegacySealedMarketPortfolioV1),
}

impl LegacyMarketModel {
    /// 返回源编码版本。
    #[must_use]
    pub const fn encoding_version(&self) -> u32 {
        self.encoding_version
    }
    /// 返回源载体结构类别。
    #[must_use]
    pub const fn representation(&self) -> LegacyMarketRepresentation {
        self.representation
    }
    /// 返回共同 generation 身份。
    #[must_use]
    pub fn generation_id(&self) -> &str {
        &self.generation_id
    }
    /// 返回主标的。
    #[must_use]
    pub fn primary_instrument_id(&self) -> &str {
        &self.primary_instrument_id
    }
    /// 返回按 lexical 顺序排列的工具身份。
    #[must_use]
    pub fn instrument_ids(&self) -> &[String] {
        &self.instrument_ids
    }
    /// 返回完整重建载荷中可验证的市场状态总数；v5 仅计近期窗口内仍保存的完整状态。
    #[must_use]
    pub const fn market_state_count(&self) -> u64 {
        self.market_state_count
    }
    /// 返回完整记录与归档封条的总数；v5 归档记录由其不可逆封条计数。
    #[must_use]
    pub const fn fill_record_count(&self) -> u64 {
        self.fill_record_count
    }
    /// 返回组合状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
    /// 返回完整强类型重建载荷。
    #[must_use]
    pub const fn payload(&self) -> &LegacyMarketPayload {
        &self.payload
    }
    /// 返回不带旧参与者上下文的 v1-v4 portfolio；含上下文或 v5 sealed 载荷返回空。
    ///
    /// 含上下文的完整组合必须通过 [`Self::legacy_participant_portfolio`] 读取，避免调用方静默丢失载荷。
    #[must_use]
    pub const fn full_portfolio(&self) -> Option<&RuntimeFillPortfolioSnapshotV1> {
        match &self.payload {
            LegacyMarketPayload::Full(portfolio) => Some(portfolio),
            LegacyMarketPayload::ParticipantContextFull(_) | LegacyMarketPayload::Sealed(_) => None,
        }
    }
    /// 返回带旧参与者上下文 sidecar 的完整 portfolio；无上下文或 v5 sealed 载荷返回空。
    #[must_use]
    pub const fn legacy_participant_portfolio(&self) -> Option<&LegacyParticipantFillPortfolioV1> {
        match &self.payload {
            LegacyMarketPayload::ParticipantContextFull(portfolio) => Some(portfolio),
            LegacyMarketPayload::Full(_) | LegacyMarketPayload::Sealed(_) => None,
        }
    }
    /// 返回 v5 sealed portfolio；v1-v4 载荷返回空。
    #[must_use]
    pub const fn sealed_portfolio(&self) -> Option<&LegacySealedMarketPortfolioV1> {
        match &self.payload {
            LegacyMarketPayload::Full(_) | LegacyMarketPayload::ParticipantContextFull(_) => None,
            LegacyMarketPayload::Sealed(portfolio) => Some(portfolio),
        }
    }
    /// 返回按所属标的、作用域和市场状态下标保留的旧参与者上下文。
    #[must_use]
    pub fn participant_contexts(&self) -> &[LegacyMarketParticipantContextV1] {
        &self.participant_contexts
    }
}

/// ACCOUNTS v1 的不可变只读业务摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyAccountsModel {
    encoding_version: u32,
    runtime_id: String,
    generation_id: String,
    component_ids: Vec<String>,
    reservation_policy_hash: String,
    positions_state_hash: String,
    orders_state_hash: String,
    ledger_state_hash: String,
    state_hash: String,
}

impl LegacyAccountsModel {
    /// 返回源编码版本。
    #[must_use]
    pub const fn encoding_version(&self) -> u32 {
        self.encoding_version
    }
    /// 返回运行时身份。
    #[must_use]
    pub fn runtime_id(&self) -> &str {
        &self.runtime_id
    }
    /// 返回 generation 身份。
    #[must_use]
    pub fn generation_id(&self) -> &str {
        &self.generation_id
    }
    /// 返回组件身份列表。
    #[must_use]
    pub fn component_ids(&self) -> &[String] {
        &self.component_ids
    }
    /// 返回现金预占策略哈希。
    #[must_use]
    pub fn reservation_policy_hash(&self) -> &str {
        &self.reservation_policy_hash
    }
    /// 返回持仓快照哈希。
    #[must_use]
    pub fn positions_state_hash(&self) -> &str {
        &self.positions_state_hash
    }
    /// 返回订单快照哈希。
    #[must_use]
    pub fn orders_state_hash(&self) -> &str {
        &self.orders_state_hash
    }
    /// 返回账本快照哈希。
    #[must_use]
    pub fn ledger_state_hash(&self) -> &str {
        &self.ledger_state_hash
    }
    /// 返回 ACCOUNTS 组合状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// COMPANIES v1 的不可变只读业务摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyCompaniesModel {
    environment_generation: i64,
    state_hash: String,
    state_count: usize,
    event_count: usize,
    batch_count: usize,
}

impl LegacyCompaniesModel {
    /// 返回环境代次。
    #[must_use]
    pub const fn environment_generation(&self) -> i64 {
        self.environment_generation
    }
    /// 返回生命周期快照状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
    /// 返回公司状态数。
    #[must_use]
    pub const fn state_count(&self) -> usize {
        self.state_count
    }
    /// 返回生命周期事件数。
    #[must_use]
    pub const fn event_count(&self) -> usize {
        self.event_count
    }
    /// 返回观察批次记录数。
    #[must_use]
    pub const fn batch_count(&self) -> usize {
        self.batch_count
    }
}

/// CORPORATE v1 的不可变只读业务摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyCorporateModel {
    state_hash: String,
    termination_events_state_hash: String,
    termination_store_state_hash: String,
    termination_event_count: usize,
    termination_store_counts: BTreeMap<String, usize>,
}

impl LegacyCorporateModel {
    /// 返回 CORPORATE 包装状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
    /// 返回 termination-events 子快照哈希。
    #[must_use]
    pub fn termination_events_state_hash(&self) -> &str {
        &self.termination_events_state_hash
    }
    /// 返回 termination-store 子快照哈希。
    #[must_use]
    pub fn termination_store_state_hash(&self) -> &str {
        &self.termination_store_state_hash
    }
    /// 返回终止事件数。
    #[must_use]
    pub const fn termination_event_count(&self) -> usize {
        self.termination_event_count
    }
    /// 返回终止存储指定集合的条目数。
    #[must_use]
    pub fn termination_store_count(&self, collection: &str) -> Option<usize> {
        self.termination_store_counts.get(collection).copied()
    }
}

/// HISTORY 单个载荷槽的不可变摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyHistoryComponentSummary {
    slot: String,
    schema_version: Option<u32>,
    state_hash: Option<String>,
    identity: Option<String>,
    item_count: Option<u64>,
    utf8_bytes: u64,
}

impl LegacyHistoryComponentSummary {
    /// 返回稳定槽位名称。
    #[must_use]
    pub fn slot(&self) -> &str {
        &self.slot
    }
    /// 返回可选业务 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> Option<u32> {
        self.schema_version
    }
    /// 返回可选状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> Option<&str> {
        self.state_hash.as_deref()
    }
    /// 返回可选身份，例如 live generation 或摘要哈希。
    #[must_use]
    pub fn identity(&self) -> Option<&str> {
        self.identity.as_deref()
    }
    /// 返回可选条目数量。
    #[must_use]
    pub const fn item_count(&self) -> Option<u64> {
        self.item_count
    }
    /// 返回载荷 UTF-8 字节数。
    #[must_use]
    pub const fn utf8_bytes(&self) -> u64 {
        self.utf8_bytes
    }
}

/// JOURNAL v3+ 公司新闻档案的不可变摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyJournalArchiveModel {
    entry_count: usize,
    state_hash: String,
}

impl LegacyJournalArchiveModel {
    /// 返回归档条目数量。
    #[must_use]
    pub const fn entry_count(&self) -> usize {
        self.entry_count
    }
    /// 返回档案规范状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// JOURNAL v4+ 停产基线的不可变摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyJournalDisruptionModel {
    last_game_day: i64,
    facility_count: usize,
    observation_hash: String,
    state_hash: String,
}

impl LegacyJournalDisruptionModel {
    /// 返回最近观察日。
    #[must_use]
    pub const fn last_game_day(&self) -> i64 {
        self.last_game_day
    }
    /// 返回设施证据数量。
    #[must_use]
    pub const fn facility_count(&self) -> usize {
        self.facility_count
    }
    /// 返回观察集合哈希。
    #[must_use]
    pub fn observation_hash(&self) -> &str {
        &self.observation_hash
    }
    /// 返回停产基线状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }
}

/// JOURNAL v5 开局冻结配置的不可变摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyJournalCampaignStartModel {
    ticks_per_day: i64,
    board_lot_size: i64,
    maximum_instrument_count: i64,
    eligible_role_count: usize,
    eligible_kind_count: usize,
    configuration_hash: String,
}

impl LegacyJournalCampaignStartModel {
    /// 返回每个游戏日的同步 tick 上限。
    #[must_use]
    pub const fn ticks_per_day(&self) -> i64 {
        self.ticks_per_day
    }
    /// 返回每手股数。
    #[must_use]
    pub const fn board_lot_size(&self) -> i64 {
        self.board_lot_size
    }
    /// 返回最大工具数量。
    #[must_use]
    pub const fn maximum_instrument_count(&self) -> i64 {
        self.maximum_instrument_count
    }
    /// 返回允许的经济角色数量。
    #[must_use]
    pub const fn eligible_role_count(&self) -> usize {
        self.eligible_role_count
    }
    /// 返回允许的行业类型数量。
    #[must_use]
    pub const fn eligible_kind_count(&self) -> usize {
        self.eligible_kind_count
    }
    /// 返回冻结配置哈希。
    #[must_use]
    pub fn configuration_hash(&self) -> &str {
        &self.configuration_hash
    }
}

/// HISTORY 当前支持载体的不可变只读模型。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyHistoryModel {
    kind: LegacyHistoryKind,
    version: u32,
    components: Vec<LegacyHistoryComponentSummary>,
    owner_hash: Option<String>,
    wallet_intent_id: Option<String>,
    intent_account_id: Option<String>,
    wallet_state: Option<String>,
}

impl LegacyHistoryModel {
    /// 返回 HISTORY 载体类别。
    #[must_use]
    pub const fn kind(&self) -> LegacyHistoryKind {
        self.kind
    }
    /// 返回源 HISTORY 版本。
    #[must_use]
    pub const fn version(&self) -> u32 {
        self.version
    }
    /// 返回已重建载荷槽摘要。
    #[must_use]
    pub fn components(&self) -> &[LegacyHistoryComponentSummary] {
        &self.components
    }
    /// 返回可选 HISTORY owner 哈希。
    #[must_use]
    pub fn owner_hash(&self) -> Option<&str> {
        self.owner_hash.as_deref()
    }
    /// 返回 stage1 旧证据的钱包意图身份。
    #[must_use]
    pub fn wallet_intent_id(&self) -> Option<&str> {
        self.wallet_intent_id.as_deref()
    }
    /// 返回 stage1 旧证据的账户身份。
    #[must_use]
    pub fn intent_account_id(&self) -> Option<&str> {
        self.intent_account_id.as_deref()
    }
    /// 返回 stage1 旧证据的 saga 状态。
    #[must_use]
    pub fn wallet_state(&self) -> Option<&str> {
        self.wallet_state.as_deref()
    }
}

/// JOURNAL v1/v2 的不可变只读业务摘要。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyJournalModel {
    version: u32,
    opening_basis_id: String,
    opening_snapshot_hash: String,
    opening_intent_count: usize,
    wallet_intent_count: usize,
    wallet_snapshot_hash: Option<String>,
    binding_count: usize,
    journal_snapshot_hash: String,
    company_news_archive: Option<LegacyJournalArchiveModel>,
    industry_disruption: Option<LegacyJournalDisruptionModel>,
    campaign_start_configuration: Option<LegacyJournalCampaignStartModel>,
}

impl LegacyJournalModel {
    /// 返回 JOURNAL schema 版本。
    #[must_use]
    pub const fn version(&self) -> u32 {
        self.version
    }
    /// 返回 opening-basis 身份。
    #[must_use]
    pub fn opening_basis_id(&self) -> &str {
        &self.opening_basis_id
    }
    /// 返回期初日志快照哈希。
    #[must_use]
    pub fn opening_snapshot_hash(&self) -> &str {
        &self.opening_snapshot_hash
    }
    /// 返回期初意图数量。
    #[must_use]
    pub const fn opening_intent_count(&self) -> usize {
        self.opening_intent_count
    }
    /// 返回钱包意图数量。
    #[must_use]
    pub const fn wallet_intent_count(&self) -> usize {
        self.wallet_intent_count
    }
    /// 返回可选钱包合同快照哈希。
    #[must_use]
    pub fn wallet_snapshot_hash(&self) -> Option<&str> {
        self.wallet_snapshot_hash.as_deref()
    }
    /// 返回公司目录绑定数量。
    #[must_use]
    pub const fn binding_count(&self) -> usize {
        self.binding_count
    }
    /// 返回组合 JOURNAL 快照哈希。
    #[must_use]
    pub fn journal_snapshot_hash(&self) -> &str {
        &self.journal_snapshot_hash
    }
    /// 返回可选公司新闻档案摘要。
    #[must_use]
    pub const fn company_news_archive(&self) -> Option<&LegacyJournalArchiveModel> {
        self.company_news_archive.as_ref()
    }
    /// 返回可选停产基线摘要。
    #[must_use]
    pub const fn industry_disruption(&self) -> Option<&LegacyJournalDisruptionModel> {
        self.industry_disruption.as_ref()
    }
    /// 返回可选开局冻结配置摘要。
    #[must_use]
    pub const fn campaign_start_configuration(&self) -> Option<&LegacyJournalCampaignStartModel> {
        self.campaign_start_configuration.as_ref()
    }
}

/// 单个旧域的强类型只读业务模型。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyDomainModel {
    /// MARKET v1-v5 完整模型。
    Market(LegacyMarketModel),
    /// ACCOUNTS v1 完整模型摘要。
    Accounts(LegacyAccountsModel),
    /// COMPANIES v1 完整模型摘要。
    Companies(LegacyCompaniesModel),
    /// CORPORATE v1 完整模型摘要。
    Corporate(LegacyCorporateModel),
    /// HISTORY 完整模型摘要。
    History(LegacyHistoryModel),
    /// JOURNAL v1/v2 完整模型摘要。
    Journal(LegacyJournalModel),
}

/// 单域无法完成强类型重建时的稳定诊断。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyReconstructionGap {
    code: LegacyGapCode,
    domain: Option<LegacyDomain>,
    version: Option<u32>,
    message: String,
    code_evidence: Vec<String>,
}

impl LegacyReconstructionGap {
    fn new(
        code: LegacyGapCode,
        domain: Option<LegacyDomain>,
        version: Option<u32>,
        message: impl Into<String>,
        evidence: &[&str],
    ) -> Self {
        Self {
            code,
            domain,
            version,
            message: message.into(),
            code_evidence: evidence.iter().map(|value| (*value).to_owned()).collect(),
        }
    }

    /// 返回稳定缺口码。
    #[must_use]
    pub const fn code(&self) -> LegacyGapCode {
        self.code
    }
    /// 返回相关域；根缺口为空。
    #[must_use]
    pub const fn domain(&self) -> Option<LegacyDomain> {
        self.domain
    }
    /// 返回识别到的源版本。
    #[must_use]
    pub const fn version(&self) -> Option<u32> {
        self.version
    }
    /// 返回缺口说明。
    #[must_use]
    pub fn message(&self) -> &str {
        &self.message
    }
    /// 返回源码证据路径和符号。
    #[must_use]
    pub fn code_evidence(&self) -> &[String] {
        &self.code_evidence
    }
}

/// 单域重建结果；完整或缺口二选一。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyDomainOutcome {
    /// 已由强类型业务解码器完整重建。
    Complete(Box<LegacyDomainModel>),
    /// 当前 Rust 依赖缺少完整解码能力，保留只读输入并报告缺口。
    Gap(LegacyReconstructionGap),
}

/// 单个旧域的规范化只读输出与重建结果。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyDomainReconstruction {
    domain: LegacyDomain,
    version: Option<u32>,
    normalized_output: Option<String>,
    normalized_output_is_canonical: bool,
    outcome: LegacyDomainOutcome,
}

impl LegacyDomainReconstruction {
    /// 返回域身份。
    #[must_use]
    pub const fn domain(&self) -> LegacyDomain {
        self.domain
    }
    /// 返回源版本。
    #[must_use]
    pub const fn version(&self) -> Option<u32> {
        self.version
    }
    /// 返回可继续交给后续确认层的只读规范或展开文本。
    #[must_use]
    pub fn normalized_output(&self) -> Option<&str> {
        self.normalized_output.as_deref()
    }
    /// 判断规范输出是否来自完整强类型解码后的规范重编码。
    #[must_use]
    pub const fn normalized_output_is_canonical(&self) -> bool {
        self.normalized_output_is_canonical
    }
    /// 返回完整或缺口结果。
    #[must_use]
    pub const fn outcome(&self) -> &LegacyDomainOutcome {
        &self.outcome
    }
    /// 返回完整模型；缺口域为空。
    #[must_use]
    pub fn model(&self) -> Option<&LegacyDomainModel> {
        match &self.outcome {
            LegacyDomainOutcome::Complete(model) => Some(model.as_ref()),
            LegacyDomainOutcome::Gap(_) => None,
        }
    }
    /// 返回缺口；完整域为空。
    #[must_use]
    pub const fn gap(&self) -> Option<&LegacyReconstructionGap> {
        match &self.outcome {
            LegacyDomainOutcome::Complete(_) => None,
            LegacyDomainOutcome::Gap(gap) => Some(gap),
        }
    }
    /// 判断该域是否完整重建。
    #[must_use]
    pub const fn is_complete(&self) -> bool {
        matches!(self.outcome, LegacyDomainOutcome::Complete(_))
    }
}

/// 根与活动 generation 六域的不可变结构化只读重建结果。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyReconstruction {
    preview: LegacyImportPreview,
    status: LegacyReconstructionStatus,
    root: Option<LegacyRootModel>,
    domains: Vec<LegacyDomainReconstruction>,
    gaps: Vec<LegacyReconstructionGap>,
}

impl LegacyReconstruction {
    /// 返回重建总体状态；任何状态都不授权写入。
    #[must_use]
    pub const fn status(&self) -> LegacyReconstructionStatus {
        self.status
    }
    /// 返回第一段预览及其完整源证据与 `OUT_OF_SCOPE` 诊断。
    #[must_use]
    pub const fn preview(&self) -> &LegacyImportPreview {
        &self.preview
    }
    /// 返回根强类型模型；预览阻断时为空。
    #[must_use]
    pub const fn root(&self) -> Option<&LegacyRootModel> {
        self.root.as_ref()
    }
    /// 返回按固定域顺序排列的六个域重建结果。
    #[must_use]
    pub fn domains(&self) -> &[LegacyDomainReconstruction] {
        &self.domains
    }
    /// 返回指定域的重建结果。
    #[must_use]
    pub fn domain(&self, domain: LegacyDomain) -> Option<&LegacyDomainReconstruction> {
        self.domains
            .iter()
            .find(|reconstruction| reconstruction.domain == domain)
    }
    /// 返回根与域缺口集合。
    #[must_use]
    pub fn gaps(&self) -> &[LegacyReconstructionGap] {
        &self.gaps
    }
    /// 返回预览保留的越界键诊断，绝不静默丢弃。
    #[must_use]
    pub fn out_of_scope(&self) -> &[crate::model::LegacyFinding] {
        self.preview.out_of_scope()
    }
    /// 判断根与六域是否全部完整重建并等待显式确认。
    #[must_use]
    pub const fn is_ready_for_confirmation(&self) -> bool {
        matches!(
            self.status,
            LegacyReconstructionStatus::ReadyForConfirmation
        )
    }
}

struct CompleteAttempt {
    model: Box<LegacyDomainModel>,
    normalized_output: String,
    normalized_output_is_canonical: bool,
}

enum DomainAttempt {
    Complete(CompleteAttempt),
    Gap {
        normalized_output: Option<String>,
        gap: LegacyReconstructionGap,
    },
}

/// 在第一段预览通过后重建根与六域只读业务模型。
///
/// 该函数只使用输入内存字节和不可变 Rust 解码器，不写状态、不接 JNI，也不授权生产写入。
#[must_use]
pub fn reconstruct(input: &LegacySnapshotInput) -> LegacyReconstruction {
    let preview = preview(input);
    if preview.status() != LegacyImportStatus::NeedsConfirmation {
        let gap = LegacyReconstructionGap::new(
            LegacyGapCode::InputPreviewBlocked,
            None,
            None,
            "第一段只读预览未通过，禁止发布根或任何域的业务重建结果。",
            &["sxb-legacy-snapshot-import::preview"],
        );
        return LegacyReconstruction {
            preview,
            status: LegacyReconstructionStatus::Blocked,
            root: None,
            domains: Vec::new(),
            gaps: vec![gap],
        };
    }

    let Some(root_source) = raw_value_for_key(&preview, ROOT_KEY) else {
        return blocked_preview(preview, "预览通过但源证据缺少根原文字节。");
    };
    let root_outcome = parse_root(root_source);
    let Some(parsed_root) = root_outcome.root else {
        return blocked_preview(preview, "根未通过现有 Rust 业务解析器。");
    };
    let Ok(root_model) = build_root_model(root_source, &parsed_root) else {
        return blocked_preview(preview, "根无法由现有 Rust 根编码器规范重建。");
    };
    let Ok(generation_id) = GenerationId::parse(root_model.active_generation_id()) else {
        return blocked_preview(preview, "活动 generation 无法解析为 GenerationId。");
    };

    let mut domains = Vec::with_capacity(6);
    let mut companies_snapshot: Option<CompanyLifecycleSnapshotV1> = None;
    let mut accounts_ledger: Option<LedgerSnapshot> = None;
    for domain in LegacyDomain::MANIFEST_ORDER {
        let Some(summary) = domain_summary(&preview, domain) else {
            let gap = LegacyReconstructionGap::new(
                LegacyGapCode::InputPreviewBlocked,
                Some(domain),
                None,
                "预览通过但缺少域摘要，停止该域重建。",
                &["sxb-legacy-snapshot-import::preview"],
            );
            domains.push(LegacyDomainReconstruction {
                domain,
                version: None,
                normalized_output: None,
                normalized_output_is_canonical: false,
                outcome: LegacyDomainOutcome::Gap(gap),
            });
            continue;
        };
        let version = summary.version();
        let Some(key) = summary.key() else {
            let gap = LegacyReconstructionGap::new(
                LegacyGapCode::InputPreviewBlocked,
                Some(domain),
                version,
                "预览通过但域摘要缺少物理键，停止该域重建。",
                &["sxb-legacy-snapshot-import::preview"],
            );
            domains.push(LegacyDomainReconstruction {
                domain,
                version,
                normalized_output: None,
                normalized_output_is_canonical: false,
                outcome: LegacyDomainOutcome::Gap(gap),
            });
            continue;
        };
        let Some(source) = raw_value_for_key(&preview, key) else {
            let gap = LegacyReconstructionGap::new(
                LegacyGapCode::InputPreviewBlocked,
                Some(domain),
                version,
                "预览通过但源证据缺少域原文字节，停止该域重建。",
                &["sxb-legacy-snapshot-import::preview"],
            );
            domains.push(LegacyDomainReconstruction {
                domain,
                version,
                normalized_output: None,
                normalized_output_is_canonical: false,
                outcome: LegacyDomainOutcome::Gap(gap),
            });
            continue;
        };

        let (attempt, decoded_companies) = match domain {
            LegacyDomain::Market => (
                reconstruct_market(source, version, generation_id, accounts_ledger.as_ref()),
                None,
            ),
            LegacyDomain::Accounts => {
                let (attempt, ledger) = reconstruct_accounts(source, version);
                accounts_ledger = ledger;
                (attempt, None)
            }
            LegacyDomain::Companies => {
                let (attempt, snapshot) = reconstruct_companies(key, source, version);
                (attempt, snapshot)
            }
            LegacyDomain::Corporate => (
                reconstruct_corporate(key, source, version, companies_snapshot.as_ref()),
                None,
            ),
            LegacyDomain::History => (reconstruct_history(source, version, generation_id), None),
            LegacyDomain::Journal => (reconstruct_journal(source, version), None),
        };
        if domain == LegacyDomain::Companies {
            companies_snapshot = decoded_companies;
        }
        domains.push(domain_reconstruction(domain, version, attempt));
    }
    domains.sort_by_key(|reconstruction| reconstruction.domain);

    let mut gaps = Vec::new();
    for domain in &domains {
        if let Some(gap) = domain.gap() {
            gaps.push(gap.clone());
        }
    }
    gaps.sort_by(|left, right| {
        left.domain
            .cmp(&right.domain)
            .then_with(|| left.code.cmp(&right.code))
            .then_with(|| left.message.cmp(&right.message))
    });
    let status = if domains.iter().all(LegacyDomainReconstruction::is_complete) {
        LegacyReconstructionStatus::ReadyForConfirmation
    } else {
        LegacyReconstructionStatus::PartialGaps
    };
    LegacyReconstruction {
        preview,
        status,
        root: Some(root_model),
        domains,
        gaps,
    }
}

fn blocked_preview(preview: LegacyImportPreview, message: &str) -> LegacyReconstruction {
    let gap = LegacyReconstructionGap::new(
        LegacyGapCode::RootBusinessDecoderFailed,
        None,
        preview.versions().root_schema(),
        message,
        ROOT_DECODER_EVIDENCE,
    );
    LegacyReconstruction {
        preview,
        status: LegacyReconstructionStatus::Blocked,
        root: None,
        domains: Vec::new(),
        gaps: vec![gap],
    }
}

fn raw_value_for_key<'a>(preview: &'a LegacyImportPreview, key: &str) -> Option<&'a str> {
    preview
        .evidence()
        .entries()
        .iter()
        .find(|record| record.key_bytes() == key.as_bytes())
        .and_then(|record| std::str::from_utf8(record.value_bytes()).ok())
}

fn domain_summary(
    preview: &LegacyImportPreview,
    domain: LegacyDomain,
) -> Option<&LegacyDomainSummary> {
    preview
        .domains()
        .iter()
        .find(|summary| summary.domain() == domain)
}

fn build_root_model(source: &str, parsed: &ParsedRoot) -> Result<LegacyRootModel, ()> {
    let root = decode_root(source).map_err(|_| ())?;
    let normalized_output = encode_root(&root);
    let active = parsed.active_generation.as_ref().ok_or(())?;
    Ok(LegacyRootModel {
        root_schema_version: parsed.root_schema_version,
        state_schema_version: parsed.state_schema_version,
        root_commit_sequence: parsed.root_commit_sequence,
        root_commit_id: parsed.root_commit_id.clone(),
        lineage_id: parsed.metadata.lineage_id.clone(),
        opening_basis_id: parsed.metadata.opening_basis_id.clone(),
        active_generation_id: active.generation_id.clone(),
        active_manifest_sha256: active.manifest_sha256.clone(),
        previous_generation_id: parsed
            .previous_generation
            .as_ref()
            .map(|manifest| manifest.generation_id.clone()),
        terminal_state: parsed
            .terminal
            .as_ref()
            .map(|terminal| terminal.state.clone()),
        normalized_output,
    })
}

fn reconstruct_market(
    source: &str,
    version: Option<u32>,
    generation_id: GenerationId,
    ledger: Option<&LedgerSnapshot>,
) -> DomainAttempt {
    if version == Some(1) {
        return match RuntimeMarketPartV1::decode(generation_id, source) {
            Ok(part) => match part.encode() {
                Ok(normalized_output) => {
                    let representation = market_representation(source);
                    let model = market_model(
                        LegacyMarketPayload::Full(part.portfolio().clone()),
                        1,
                        representation,
                    );
                    DomainAttempt::Complete(CompleteAttempt {
                        model: Box::new(LegacyDomainModel::Market(model)),
                        normalized_output,
                        normalized_output_is_canonical: true,
                    })
                }
                Err(error) => market_failure(source, version, error.to_string()),
            },
            Err(error) => market_failure(source, version, error.to_string()),
        };
    }
    let Some(version) = version else {
        return market_failure(source, None, "MARKET 版本缺失。".to_owned());
    };
    let Some(ledger) = ledger else {
        return DomainAttempt::Gap {
            normalized_output: normalized_market_output(source),
            gap: LegacyReconstructionGap::new(
                LegacyGapCode::MarketLedgerIndexUnavailable,
                Some(LegacyDomain::Market),
                Some(version),
                "MARKET v2-v5 的事务引用需要同代 ACCOUNTS 强类型账本索引；ACCOUNTS 未成功重建，禁止跳过引用校验。",
                MARKET_LEDGER_EVIDENCE,
            ),
        };
    };
    let index = match LegacyLedgerIndex::from_snapshot(ledger) {
        Ok(index) => index,
        Err(error) => {
            return market_failure(
                source,
                Some(version),
                format!("同代账本事务索引构建失败：{error}"),
            );
        }
    };
    match decode_legacy_market(source, version, generation_id, &index) {
        Ok(decoded) => {
            let (payload, normalized_output) = match decoded {
                DecodedMarket::Full {
                    portfolio,
                    normalized_output,
                } => (LegacyMarketPayload::Full(portfolio), normalized_output),
                DecodedMarket::ParticipantContextFull {
                    portfolio,
                    normalized_output,
                } => (
                    LegacyMarketPayload::ParticipantContextFull(portfolio),
                    normalized_output,
                ),
                DecodedMarket::Sealed {
                    portfolio,
                    normalized_output,
                } => (LegacyMarketPayload::Sealed(portfolio), normalized_output),
            };
            DomainAttempt::Complete(CompleteAttempt {
                model: Box::new(LegacyDomainModel::Market(market_model(
                    payload,
                    version,
                    market_representation(source),
                ))),
                normalized_output,
                normalized_output_is_canonical: true,
            })
        }
        Err(MarketCodecError::Invalid(message)) => DomainAttempt::Gap {
            normalized_output: normalized_market_output(source),
            gap: LegacyReconstructionGap::new(
                LegacyGapCode::MarketBusinessDecoderFailed,
                Some(LegacyDomain::Market),
                Some(version),
                format!("MARKET v{version} 引用式业务解码失败：{message}"),
                if version == 5 {
                    MARKET_SEALED_EVIDENCE
                } else {
                    MARKET_REFERENCED_EVIDENCE
                },
            ),
        },
    }
}

fn market_representation(source: &str) -> LegacyMarketRepresentation {
    if parse_object(source)
        .is_ok_and(|object| object.contains_key("markets") || object.contains_key("payload"))
    {
        LegacyMarketRepresentation::Portfolio
    } else {
        LegacyMarketRepresentation::LegacySingleMarket
    }
}

fn market_model(
    payload: LegacyMarketPayload,
    encoding_version: u32,
    representation: LegacyMarketRepresentation,
) -> LegacyMarketModel {
    let (
        generation_id,
        primary_instrument_id,
        instrument_ids,
        market_state_count,
        fill_record_count,
        state_hash,
    ) = match &payload {
        LegacyMarketPayload::Full(portfolio) => (
            portfolio.generation_id().to_owned(),
            portfolio.primary_instrument_id().to_owned(),
            portfolio.instrument_ids().to_vec(),
            portfolio
                .markets()
                .values()
                .map(|lane| lane.market_history().len() as u64)
                .sum(),
            portfolio
                .markets()
                .values()
                .map(|lane| lane.records().len() as u64)
                .sum(),
            portfolio.state_hash().to_owned(),
        ),
        LegacyMarketPayload::ParticipantContextFull(portfolio) => (
            portfolio.base().generation_id().to_owned(),
            portfolio.base().primary_instrument_id().to_owned(),
            portfolio.base().instrument_ids().to_vec(),
            portfolio
                .base()
                .markets()
                .values()
                .map(|lane| lane.market_history().len() as u64)
                .sum(),
            portfolio
                .base()
                .markets()
                .values()
                .map(|lane| lane.records().len() as u64)
                .sum(),
            portfolio.state_hash().to_owned(),
        ),
        LegacyMarketPayload::Sealed(portfolio) => (
            portfolio.generation_id().to_owned(),
            portfolio.primary_instrument_id().to_owned(),
            portfolio.instrument_ids().to_vec(),
            portfolio.retained_market_state_count(),
            portfolio
                .retained_fill_record_count()
                .saturating_add(portfolio.archived_fill_record_count()),
            portfolio.state_hash().to_owned(),
        ),
    };
    let participant_contexts = collect_participant_contexts(&payload);
    LegacyMarketModel {
        encoding_version,
        representation,
        generation_id,
        primary_instrument_id,
        instrument_ids,
        market_state_count,
        fill_record_count,
        state_hash,
        participant_contexts,
        payload,
    }
}

fn collect_participant_contexts(
    payload: &LegacyMarketPayload,
) -> Vec<LegacyMarketParticipantContextV1> {
    let mut result = Vec::new();
    match payload {
        LegacyMarketPayload::Full(_) => {}
        LegacyMarketPayload::ParticipantContextFull(portfolio) => {
            for (instrument_id, fills) in portfolio.markets() {
                append_lane_contexts(
                    &mut result,
                    LegacyParticipantContextScopeV1::MarketState,
                    instrument_id,
                    fills.participant_contexts(),
                );
            }
        }
        LegacyMarketPayload::Sealed(portfolio) => {
            for (instrument_id, lane) in portfolio.markets() {
                if let Some(context) = lane.initial_participant_context() {
                    result.push(LegacyMarketParticipantContextV1::new(
                        LegacyParticipantContextScopeV1::SealedInitialMarketState,
                        instrument_id.clone(),
                        0,
                        context.clone(),
                    ));
                }
                append_lane_contexts(
                    &mut result,
                    LegacyParticipantContextScopeV1::MarketState,
                    instrument_id,
                    lane.retained_participant_contexts(),
                );
            }
        }
    }
    result
}

fn append_lane_contexts(
    output: &mut Vec<LegacyMarketParticipantContextV1>,
    scope: LegacyParticipantContextScopeV1,
    instrument_id: &str,
    contexts: &[Option<crate::legacy_participant_context::LegacyParticipantMarketContextV1>],
) {
    for (index, context) in contexts.iter().enumerate() {
        if let Some(context) = context {
            output.push(LegacyMarketParticipantContextV1::new(
                scope,
                instrument_id.to_owned(),
                index,
                context.clone(),
            ));
        }
    }
}

fn market_failure(source: &str, version: Option<u32>, message: String) -> DomainAttempt {
    DomainAttempt::Gap {
        normalized_output: normalized_market_output(source),
        gap: LegacyReconstructionGap::new(
            LegacyGapCode::MarketBusinessDecoderFailed,
            Some(LegacyDomain::Market),
            version,
            format!("MARKET 强类型解码失败：{message}"),
            MARKET_DECODER_EVIDENCE,
        ),
    }
}

fn normalized_market_output(source: &str) -> Option<String> {
    expand_compact_json(source)
}

fn reconstruct_accounts(
    source: &str,
    version: Option<u32>,
) -> (DomainAttempt, Option<LedgerSnapshot>) {
    if version == Some(1) {
        return match decode_accounts_part(source)
            .and_then(|part| encode_accounts_part(&part).map(|encoded| (part, encoded)))
        {
            Ok((part, normalized_output)) => {
                let ledger = Some(part.ledger().clone());
                (
                    DomainAttempt::Complete(CompleteAttempt {
                        model: Box::new(LegacyDomainModel::Accounts(accounts_model(&part, 1))),
                        normalized_output,
                        normalized_output_is_canonical: true,
                    }),
                    ledger,
                )
            }
            Err(error) => (
                DomainAttempt::Gap {
                    normalized_output: Some(source.to_owned()),
                    gap: LegacyReconstructionGap::new(
                        LegacyGapCode::AccountsBusinessDecoderFailed,
                        Some(LegacyDomain::Accounts),
                        version,
                        format!("ACCOUNTS v1 强类型解码失败：{error}"),
                        ACCOUNTS_DECODER_EVIDENCE,
                    ),
                },
                None,
            ),
        };
    }
    let Some(version) = version else {
        return (
            DomainAttempt::Gap {
                normalized_output: Some(source.to_owned()),
                gap: LegacyReconstructionGap::new(
                    LegacyGapCode::AccountsBusinessDecoderFailed,
                    Some(LegacyDomain::Accounts),
                    None,
                    "ACCOUNTS 版本缺失，无法重建业务对象。",
                    ACCOUNTS_REFERENCED_EVIDENCE,
                ),
            },
            None,
        );
    };
    if version != 2 && version != 3 {
        return (
            DomainAttempt::Gap {
                normalized_output: Some(source.to_owned()),
                gap: LegacyReconstructionGap::new(
                    LegacyGapCode::AccountsBusinessDecoderUnavailable,
                    Some(LegacyDomain::Accounts),
                    Some(version),
                    format!("ACCOUNTS v{version} 不在当前只读 codec 支持范围。"),
                    ACCOUNTS_GAP_EVIDENCE,
                ),
            },
            None,
        );
    }
    let ledger = extract_accounts_ledger(source, version);
    let normalized = expand_accounts_output(source, version);
    match decode_legacy_accounts(source, version) {
        Ok(decoded) => (
            DomainAttempt::Complete(CompleteAttempt {
                model: Box::new(LegacyDomainModel::Accounts(accounts_model(
                    &decoded.part,
                    version,
                ))),
                normalized_output: decoded.normalized_output,
                normalized_output_is_canonical: true,
            }),
            Some(decoded.part.ledger().clone()),
        ),
        Err(AccountsCodecError::Invalid(message)) => (
            DomainAttempt::Gap {
                normalized_output: normalized,
                gap: LegacyReconstructionGap::new(
                    LegacyGapCode::AccountsBusinessDecoderFailed,
                    Some(LegacyDomain::Accounts),
                    Some(version),
                    format!("ACCOUNTS v{version} 引用式业务解码失败：{message}"),
                    ACCOUNTS_REFERENCED_EVIDENCE,
                ),
            },
            ledger,
        ),
    }
}

fn accounts_model(part: &AccountsPartV1, encoding_version: u32) -> LegacyAccountsModel {
    LegacyAccountsModel {
        encoding_version,
        runtime_id: part.runtime_id().to_owned(),
        generation_id: part.generation_id().to_string(),
        component_ids: part.component_ids().to_vec(),
        reservation_policy_hash: part.reservation_policy().policy_hash().to_owned(),
        positions_state_hash: part.positions().state_hash().to_owned(),
        orders_state_hash: part.orders().state_hash().to_owned(),
        ledger_state_hash: part.ledger().state_hash().to_owned(),
        state_hash: part.state_hash().to_owned(),
    }
}

fn expand_accounts_output(source: &str, version: u32) -> Option<String> {
    if version == 3 {
        expand_compact_json(source)
    } else {
        Some(source.to_owned())
    }
}

fn reconstruct_companies(
    key: &str,
    source: &str,
    version: Option<u32>,
) -> (DomainAttempt, Option<CompanyLifecycleSnapshotV1>) {
    let result = CompaniesStatePartV1::from_state_store(key, source)
        .and_then(|part| part.decoded_snapshot());
    match result {
        Ok(snapshot) => match encode_company_lifecycle_snapshot(&snapshot) {
            Ok(normalized_output) => {
                let model = LegacyCompaniesModel {
                    environment_generation: snapshot.environment_generation(),
                    state_hash: snapshot.state_hash().to_owned(),
                    state_count: snapshot.states().len(),
                    event_count: snapshot.events().len(),
                    batch_count: snapshot.batches().len(),
                };
                (
                    DomainAttempt::Complete(CompleteAttempt {
                        model: Box::new(LegacyDomainModel::Companies(model)),
                        normalized_output,
                        normalized_output_is_canonical: true,
                    }),
                    Some(snapshot),
                )
            }
            Err(error) => (
                companies_failure(source, version, error.to_string()),
                Some(snapshot),
            ),
        },
        Err(error) => (companies_failure(source, version, error.to_string()), None),
    }
}

fn companies_failure(source: &str, version: Option<u32>, message: String) -> DomainAttempt {
    DomainAttempt::Gap {
        normalized_output: Some(source.to_owned()),
        gap: LegacyReconstructionGap::new(
            LegacyGapCode::CompaniesBusinessDecoderFailed,
            Some(LegacyDomain::Companies),
            version,
            format!("COMPANIES v1 强类型解码失败：{message}"),
            COMPANIES_DECODER_EVIDENCE,
        ),
    }
}

fn reconstruct_corporate(
    key: &str,
    source: &str,
    version: Option<u32>,
    companies: Option<&CompanyLifecycleSnapshotV1>,
) -> DomainAttempt {
    let Some(companies) = companies else {
        return DomainAttempt::Gap {
            normalized_output: Some(source.to_owned()),
            gap: LegacyReconstructionGap::new(
                LegacyGapCode::CorporateRequiresCompaniesReconstruction,
                Some(LegacyDomain::Corporate),
                version,
                "CORPORATE 需要已成功重建的 COMPANIES 快照执行跨 owner 引用校验；未使用空公司状态替代。",
                CORPORATE_DECODER_EVIDENCE,
            ),
        };
    };
    match CorporateStatePartV1::from_state_store(key, source, companies) {
        Ok(part) => match corporate_model(&part) {
            Ok(model) => DomainAttempt::Complete(CompleteAttempt {
                model: Box::new(LegacyDomainModel::Corporate(model)),
                normalized_output: part.payload().to_owned(),
                normalized_output_is_canonical: true,
            }),
            Err(error) => DomainAttempt::Gap {
                normalized_output: Some(source.to_owned()),
                gap: LegacyReconstructionGap::new(
                    LegacyGapCode::CorporateBusinessDecoderFailed,
                    Some(LegacyDomain::Corporate),
                    version,
                    format!("CORPORATE v1 子快照强类型重建失败：{error}"),
                    CORPORATE_DECODER_EVIDENCE,
                ),
            },
        },
        Err(error) => DomainAttempt::Gap {
            normalized_output: Some(source.to_owned()),
            gap: LegacyReconstructionGap::new(
                LegacyGapCode::CorporateBusinessDecoderFailed,
                Some(LegacyDomain::Corporate),
                version,
                format!("CORPORATE v1 强类型解码或跨 owner 校验失败：{error}"),
                CORPORATE_DECODER_EVIDENCE,
            ),
        },
    }
}

fn corporate_model(part: &CorporateStatePartV1) -> Result<LegacyCorporateModel, String> {
    let events = decode_termination_event_snapshot(part.termination_events_payload())
        .map_err(|error| format!("termination-events 快照解码失败：{error}"))?;
    let store = decode_termination_store_snapshot(part.termination_store_payload())
        .map_err(|error| format!("termination-store 快照解码失败：{error}"))?;
    let termination_store_counts = BTreeMap::from([
        ("quotes".to_owned(), store.quotes().len()),
        ("price_records".to_owned(), store.price_records().len()),
        ("plans".to_owned(), store.plans().len()),
        ("queues".to_owned(), store.queues().len()),
        ("batches".to_owned(), store.batches().len()),
        ("cashflows".to_owned(), store.cashflows().len()),
        (
            "settlement_entries".to_owned(),
            store.settlement_entries().len(),
        ),
    ]);
    Ok(LegacyCorporateModel {
        state_hash: part.state_hash().to_owned(),
        termination_events_state_hash: part.termination_events_state_hash().to_owned(),
        termination_store_state_hash: part.termination_store_state_hash().to_owned(),
        termination_event_count: events.events().len(),
        termination_store_counts,
    })
}

fn reconstruct_history(
    source: &str,
    version: Option<u32>,
    expected_generation: GenerationId,
) -> DomainAttempt {
    if source.starts_with("SXB-RUST-LIVE-") {
        return reconstruct_live_history_wrapper(source, version, expected_generation);
    }
    let decoded = if is_rust_authority_history_owner(source) {
        match RustAuthorityHistoryOwnerV1::decode_standalone(source) {
            Ok(value) => HistoryPartV1::RustAuthorityLive {
                value: Box::new(value),
                source: source.to_owned(),
            },
            Err(error) => return history_authority_failure(source, version, &error),
        }
    } else {
        match decode_history_part(source) {
            Ok(decoded) => decoded,
            Err(error) => return history_authority_failure(source, version, &error),
        }
    };
    match decoded {
        HistoryPartV1::RustAuthorityLive { value, .. } => {
            let normalized_output = match value.encode() {
                Ok(normalized) => normalized,
                Err(error) => return history_authority_failure(source, version, &error),
            };
            let mut components = vec![component(
                "live_runtime",
                Some(value.live_runtime().schema_version()),
                Some(value.live_runtime().state_hash()),
                Some(&value.generation_id().to_string()),
                value.live_runtime_payload().len() as u64,
            )];
            if let Some(catalog) = value.product_catalog() {
                components.push(component(
                    "product_catalog",
                    Some(catalog.schema_version()),
                    Some(catalog.state_hash()),
                    None,
                    value
                        .product_catalog_payload()
                        .map_or(0, |payload| payload.len() as u64),
                ));
            }
            if let Some(quotes) = value.product_quotes() {
                components.push(component(
                    "product_quotes",
                    Some(quotes.schema_version()),
                    Some(quotes.registry().state_hash()),
                    None,
                    value
                        .product_quote_payload()
                        .map_or(0, |payload| payload.len() as u64),
                ));
            }
            if let Some(book) = value.fund_book() {
                components.push(component(
                    "fund_book",
                    Some(book.schema_version()),
                    Some(book.state_hash()),
                    None,
                    value
                        .fund_book_payload()
                        .map_or(0, |payload| payload.len() as u64),
                ));
            }
            if let Some(runtime) = value.fund_runtime() {
                components.push(component(
                    "fund_runtime",
                    Some(runtime.schema_version()),
                    Some(runtime.state_hash()),
                    None,
                    value
                        .fund_runtime_payload()
                        .map_or(0, |payload| payload.len() as u64),
                ));
            }
            if let Some(dividend) = value.dividend_runtime() {
                components.push(component(
                    "dividend_runtime",
                    Some(dividend.schema_version()),
                    Some(dividend.state_hash()),
                    None,
                    value
                        .dividend_runtime_payload()
                        .map_or(0, |payload| payload.len() as u64),
                ));
            }
            if let Some(legacy_payload) = value.legacy_history_payload() {
                components.push(component(
                    "legacy_history",
                    None,
                    None,
                    value.legacy_history_payload_hash(),
                    legacy_payload.len() as u64,
                ));
            }
            let model = LegacyHistoryModel {
                kind: LegacyHistoryKind::RustAuthorityOwner,
                version: value.schema_version(),
                components,
                owner_hash: Some(value.owner_hash().to_owned()),
                wallet_intent_id: None,
                intent_account_id: None,
                wallet_state: None,
            };
            DomainAttempt::Complete(CompleteAttempt {
                model: Box::new(LegacyDomainModel::History(model)),
                normalized_output,
                normalized_output_is_canonical: true,
            })
        }
        HistoryPartV1::Placeholder { source, .. } => DomainAttempt::Complete(CompleteAttempt {
            model: Box::new(LegacyDomainModel::History(LegacyHistoryModel {
                kind: LegacyHistoryKind::Placeholder,
                version: 1,
                components: Vec::new(),
                owner_hash: None,
                wallet_intent_id: None,
                intent_account_id: None,
                wallet_state: None,
            })),
            normalized_output: source,
            normalized_output_is_canonical: true,
        }),
        HistoryPartV1::Legacy(legacy) => {
            let value = serde_json::from_str::<serde_json::Value>(legacy.source()).ok();
            let model = LegacyHistoryModel {
                kind: LegacyHistoryKind::Stage1Evidence,
                version: 1,
                components: Vec::new(),
                owner_hash: None,
                wallet_intent_id: value
                    .as_ref()
                    .and_then(|value| value.get("walletIntentId"))
                    .and_then(serde_json::Value::as_str)
                    .map(str::to_owned),
                intent_account_id: value
                    .as_ref()
                    .and_then(|value| value.get("intentAccountId"))
                    .and_then(serde_json::Value::as_str)
                    .map(str::to_owned),
                wallet_state: value
                    .as_ref()
                    .and_then(|value| value.get("walletState"))
                    .and_then(serde_json::Value::as_str)
                    .map(str::to_owned),
            };
            DomainAttempt::Complete(CompleteAttempt {
                model: Box::new(LegacyDomainModel::History(model)),
                normalized_output: legacy.source().to_owned(),
                normalized_output_is_canonical: true,
            })
        }
    }
}

fn is_rust_authority_history_owner(source: &str) -> bool {
    let Ok(object) = parse_object(source) else {
        return false;
    };
    object
        .get("owner_kind")
        .and_then(JsonValue::as_str)
        .is_some_and(|kind| kind == "RUST_AUTHORITY_LIVE_HISTORY_V1")
}

fn reconstruct_live_history_wrapper(
    source: &str,
    version: Option<u32>,
    expected_generation: GenerationId,
) -> DomainAttempt {
    let Some(version) = version else {
        return history_wrapper_failure(source, None);
    };
    let Some(payloads) = split_history_wrapper(source, version) else {
        return history_wrapper_failure(source, Some(version));
    };

    let (
        live_schema_version,
        live_state_hash,
        live_generation_id,
        live_item_count,
        mut normalized_output_is_canonical,
    ) = if has_legacy_market_fields(payloads.live) {
        match decode_legacy_live_cash_stock_snapshot(payloads.live) {
            Ok(live) if live.generation_id() != expected_generation => {
                return history_payload_gap(
                    source,
                    version,
                    LegacyGapCode::HistoryLiveRuntimeDecoderFailed,
                    format!(
                        "HISTORY v{version} live runtime generation {} 与活动 generation {expected_generation} 不一致。",
                        live.generation_id()
                    ),
                );
            }
            Ok(live) => (
                live.schema_version(),
                live.state_hash().to_owned(),
                live.generation_id().to_string(),
                Some(live.quote_count() as u64),
                live.normalized_encoding_matches(),
            ),
            Err(error) => {
                return history_payload_gap(
                    source,
                    version,
                    LegacyGapCode::HistoryLiveRuntimeDecoderFailed,
                    format!("HISTORY v{version} 旧 live runtime 业务解码失败：{error}"),
                );
            }
        }
    } else {
        match decode_live_cash_stock_snapshot(payloads.live) {
            Ok(live) if live.generation_id() != expected_generation => {
                return history_payload_gap(
                    source,
                    version,
                    LegacyGapCode::HistoryLiveRuntimeDecoderFailed,
                    format!(
                        "HISTORY v{version} live runtime generation {} 与活动 generation {expected_generation} 不一致。",
                        live.generation_id()
                    ),
                );
            }
            Ok(live) => {
                let canonical = encode_live_cash_stock_snapshot(&live)
                    .is_ok_and(|encoded| encoded == payloads.live);
                (
                    live.schema_version(),
                    live.state_hash().to_owned(),
                    live.generation_id().to_string(),
                    None,
                    canonical,
                )
            }
            Err(error) => {
                return history_payload_gap(
                    source,
                    version,
                    LegacyGapCode::HistoryLiveRuntimeDecoderFailed,
                    format!("HISTORY v{version} live runtime 业务解码失败：{error}"),
                );
            }
        }
    };
    let mut components = vec![component_with_count(
        "live_runtime",
        Some(live_schema_version),
        Some(&live_state_hash),
        Some(&live_generation_id),
        live_item_count,
        payloads.live.len() as u64,
    )];
    if let Some(catalog_payload) = payloads.catalog {
        let catalog = match decode_product_catalog(catalog_payload) {
            Ok(value) => value,
            Err(error) => {
                return history_payload_gap(
                    source,
                    version,
                    LegacyGapCode::HistoryProductCatalogDecoderFailed,
                    format!("HISTORY v{version} 产品目录业务解码失败：{error}"),
                );
            }
        };
        components.push(component(
            "product_catalog",
            Some(catalog.schema_version()),
            Some(catalog.state_hash()),
            None,
            catalog_payload.len() as u64,
        ));
    }
    if let Some(quotes_payload) = payloads.quotes {
        if let Ok(quotes) = decode_commodity_quotes(quotes_payload) {
            components.push(component_with_count(
                "product_quotes",
                Some(quotes.schema_version()),
                Some(quotes.registry().state_hash()),
                None,
                Some(quotes.registry().series().len() as u64),
                quotes_payload.len() as u64,
            ));
        } else if let Ok(quotes) = decode_legacy_live_quotes_array_json(quotes_payload) {
            normalized_output_is_canonical = false;
            components.push(component_with_count(
                "product_quotes",
                None,
                None,
                Some("legacy_live_quotes_array"),
                Some(quotes.len() as u64),
                quotes_payload.len() as u64,
            ));
        } else {
            return history_payload_gap(
                source,
                version,
                    LegacyGapCode::HistoryProductQuoteDecoderFailed,
                format!(
                    "HISTORY v{version} 商品报价既不是 CommodityQuoteSnapshotV1，也不是兼容的 live quotes 数组，无法完整重建。"
                ),
            );
        }
    }
    match payloads.fund {
        Some(HistoryFundPayload::Book(payload)) => {
            let book = match decode_fund_book(payload) {
                Ok(value) => value,
                Err(error) => {
                    return history_payload_gap(
                        source,
                        version,
                        LegacyGapCode::HistoryFundDecoderFailed,
                        format!("HISTORY v{version} 基金状态书业务解码失败：{error}"),
                    );
                }
            };
            components.push(component(
                "fund_book",
                Some(book.schema_version()),
                Some(book.state_hash()),
                None,
                payload.len() as u64,
            ));
        }
        Some(HistoryFundPayload::Runtime(payload)) => {
            let runtime = match decode_fund_runtime_snapshot(payload) {
                Ok(value) => value,
                Err(error) => {
                    return history_payload_gap(
                        source,
                        version,
                        LegacyGapCode::HistoryFundDecoderFailed,
                        format!("HISTORY v{version} 基金 runtime 业务解码失败：{error}"),
                    );
                }
            };
            components.push(component(
                "fund_runtime",
                Some(runtime.schema_version()),
                Some(runtime.state_hash()),
                None,
                payload.len() as u64,
            ));
        }
        None => {}
    }
    if let Some(dividend_payload) = payloads.dividend {
        let dividend = match decode_dividend_runtime_snapshot(dividend_payload) {
            Ok(value) => value,
            Err(error) => {
                return history_payload_gap(
                    source,
                    version,
                    LegacyGapCode::HistoryDividendRuntimeDecoderFailed,
                    format!("HISTORY v{version} 分红 runtime 业务解码失败：{error}"),
                );
            }
        };
        components.push(component(
            "dividend_runtime",
            Some(dividend.schema_version()),
            Some(dividend.state_hash()),
            None,
            dividend_payload.len() as u64,
        ));
    }
    DomainAttempt::Complete(CompleteAttempt {
        model: Box::new(LegacyDomainModel::History(LegacyHistoryModel {
            kind: LegacyHistoryKind::RustLiveWrapper,
            version,
            components,
            owner_hash: None,
            wallet_intent_id: None,
            intent_account_id: None,
            wallet_state: None,
        })),
        normalized_output: source.to_owned(),
        normalized_output_is_canonical,
    })
}

fn history_wrapper_failure(source: &str, version: Option<u32>) -> DomainAttempt {
    DomainAttempt::Gap {
        normalized_output: Some(source.to_owned()),
        gap: LegacyReconstructionGap::new(
            LegacyGapCode::HistoryWrapperShapeInvalid,
            Some(LegacyDomain::History),
            version,
            "HISTORY 包装器无法按已识别版本切分为规范段。",
            HISTORY_WRAPPER_EVIDENCE,
        ),
    }
}

fn history_payload_gap(
    source: &str,
    version: u32,
    code: LegacyGapCode,
    message: String,
) -> DomainAttempt {
    DomainAttempt::Gap {
        normalized_output: Some(source.to_owned()),
        gap: LegacyReconstructionGap::new(
            code,
            Some(LegacyDomain::History),
            Some(version),
            message,
            HISTORY_WRAPPER_EVIDENCE,
        ),
    }
}

fn history_authority_failure(
    source: &str,
    version: Option<u32>,
    error: &impl std::fmt::Display,
) -> DomainAttempt {
    DomainAttempt::Gap {
        normalized_output: Some(source.to_owned()),
        gap: LegacyReconstructionGap::new(
            LegacyGapCode::HistoryAuthorityDecoderFailed,
            Some(LegacyDomain::History),
            version,
            format!("HISTORY 无法由现有 Rust HISTORY owner、占位符或旧阶段解码器完整重建：{error}"),
            HISTORY_AUTHORITY_EVIDENCE,
        ),
    }
}

fn component(
    slot: &str,
    schema_version: Option<u32>,
    state_hash: Option<&str>,
    identity: Option<&str>,
    utf8_bytes: u64,
) -> LegacyHistoryComponentSummary {
    component_with_count(slot, schema_version, state_hash, identity, None, utf8_bytes)
}

fn component_with_count(
    slot: &str,
    schema_version: Option<u32>,
    state_hash: Option<&str>,
    identity: Option<&str>,
    item_count: Option<u64>,
    utf8_bytes: u64,
) -> LegacyHistoryComponentSummary {
    LegacyHistoryComponentSummary {
        slot: slot.to_owned(),
        schema_version,
        state_hash: state_hash.map(str::to_owned),
        identity: identity.map(str::to_owned),
        item_count,
        utf8_bytes,
    }
}

enum HistoryFundPayload<'a> {
    Book(&'a str),
    Runtime(&'a str),
}

struct HistoryWrapperPayloads<'a> {
    live: &'a str,
    catalog: Option<&'a str>,
    quotes: Option<&'a str>,
    fund: Option<HistoryFundPayload<'a>>,
    dividend: Option<&'a str>,
}

fn split_history_wrapper(source: &str, version: u32) -> Option<HistoryWrapperPayloads<'_>> {
    if source.contains('\r') {
        return None;
    }
    let segment_count: usize = match version {
        1 => 1,
        2 => 2,
        3 => 3,
        4 | 5 => 4,
        6 => 5,
        _ => return None,
    };
    let expected_segments = segment_count.checked_mul(2)?.checked_add(1)?;
    let segments: Vec<&str> = source.split('\n').collect();
    if segments.len() != expected_segments {
        return None;
    }
    let hash_end = segment_count.checked_add(1)?;
    let hashes = segments.get(1..hash_end)?;
    let payloads = segments.get(hash_end..)?;
    for (hash, payload) in hashes.iter().zip(payloads.iter()) {
        if *payload == "none" {
            if version != 6 || *hash != "none" {
                return None;
            }
        } else if *hash == "none" || *hash != hash_text(payload) {
            return None;
        }
    }
    match version {
        1 => Some(HistoryWrapperPayloads {
            live: payloads[0],
            catalog: None,
            quotes: None,
            fund: None,
            dividend: None,
        }),
        2 => Some(HistoryWrapperPayloads {
            live: payloads[0],
            catalog: Some(payloads[1]),
            quotes: None,
            fund: None,
            dividend: None,
        }),
        3 => Some(HistoryWrapperPayloads {
            live: payloads[0],
            catalog: Some(payloads[1]),
            quotes: Some(payloads[2]),
            fund: None,
            dividend: None,
        }),
        4 => Some(HistoryWrapperPayloads {
            live: payloads[0],
            catalog: Some(payloads[1]),
            quotes: Some(payloads[2]),
            fund: Some(HistoryFundPayload::Book(payloads[3])),
            dividend: None,
        }),
        5 => Some(HistoryWrapperPayloads {
            live: payloads[0],
            catalog: Some(payloads[1]),
            quotes: Some(payloads[2]),
            fund: Some(HistoryFundPayload::Runtime(payloads[3])),
            dividend: None,
        }),
        6 => Some(HistoryWrapperPayloads {
            live: payloads[0],
            catalog: Some(payloads[1]),
            quotes: Some(payloads[2]),
            fund: if payloads[3] == "none" {
                None
            } else {
                Some(HistoryFundPayload::Runtime(payloads[3]))
            },
            dividend: Some(payloads[4]),
        }),
        _ => None,
    }
}

fn reconstruct_journal(source: &str, version: Option<u32>) -> DomainAttempt {
    if matches!(version, Some(1 | 2)) {
        return match decode_sector_bourse_journal(source).and_then(|snapshot| {
            encode_sector_bourse_journal(&snapshot).map(|encoded| (snapshot, encoded))
        }) {
            Ok((snapshot, normalized_output)) => {
                let wallet_snapshot_hash = if snapshot.wallet_journal().intents().is_empty() {
                    None
                } else {
                    Some(snapshot.wallet_journal().snapshot_hash().to_owned())
                };
                DomainAttempt::Complete(CompleteAttempt {
                    model: Box::new(LegacyDomainModel::Journal(LegacyJournalModel {
                        version: version.unwrap_or(1),
                        opening_basis_id: snapshot.opening_balance().opening_basis_id().to_owned(),
                        opening_snapshot_hash: snapshot
                            .opening_balance()
                            .snapshot_hash()
                            .to_owned(),
                        opening_intent_count: snapshot.opening_balance().intents().len(),
                        wallet_intent_count: snapshot.wallet_journal().intents().len(),
                        wallet_snapshot_hash,
                        binding_count: snapshot.company_catalog_bindings().len(),
                        journal_snapshot_hash: snapshot.snapshot_hash().to_owned(),
                        company_news_archive: None,
                        industry_disruption: None,
                        campaign_start_configuration: None,
                    })),
                    normalized_output,
                    normalized_output_is_canonical: true,
                })
            }
            Err(error) => DomainAttempt::Gap {
                normalized_output: Some(source.to_owned()),
                gap: LegacyReconstructionGap::new(
                    LegacyGapCode::JournalBusinessDecoderFailed,
                    Some(LegacyDomain::Journal),
                    version,
                    format!("JOURNAL 强类型解码失败：{error}"),
                    JOURNAL_DECODER_EVIDENCE,
                ),
            },
        };
    }
    if let Some(version @ 3..=5) = version {
        return match decode_journal_v3_plus(source, version) {
            Ok(decoded) => {
                let company_news_archive =
                    decoded.archive.map(|summary| LegacyJournalArchiveModel {
                        entry_count: summary.entry_count,
                        state_hash: summary.state_hash,
                    });
                let industry_disruption =
                    decoded
                        .disruption
                        .map(|summary| LegacyJournalDisruptionModel {
                            last_game_day: summary.last_game_day,
                            facility_count: summary.facility_count,
                            observation_hash: summary.observation_hash,
                            state_hash: summary.state_hash,
                        });
                let campaign_start_configuration =
                    decoded
                        .campaign_start
                        .map(|summary| LegacyJournalCampaignStartModel {
                            ticks_per_day: summary.ticks_per_day,
                            board_lot_size: summary.board_lot_size,
                            maximum_instrument_count: summary.maximum_instrument_count,
                            eligible_role_count: summary.eligible_role_count,
                            eligible_kind_count: summary.eligible_kind_count,
                            configuration_hash: summary.configuration_hash,
                        });
                DomainAttempt::Complete(CompleteAttempt {
                    model: Box::new(LegacyDomainModel::Journal(LegacyJournalModel {
                        version,
                        opening_basis_id: decoded.opening_basis_id,
                        opening_snapshot_hash: decoded.opening_snapshot_hash,
                        opening_intent_count: decoded.opening_intent_count,
                        wallet_intent_count: decoded.wallet_intent_count,
                        wallet_snapshot_hash: decoded.wallet_snapshot_hash,
                        binding_count: decoded.binding_count,
                        journal_snapshot_hash: decoded.journal_snapshot_hash,
                        company_news_archive,
                        industry_disruption,
                        campaign_start_configuration,
                    })),
                    normalized_output: decoded.normalized_output,
                    normalized_output_is_canonical: true,
                })
            }
            Err(error) => DomainAttempt::Gap {
                normalized_output: Some(source.to_owned()),
                gap: LegacyReconstructionGap::new(
                    LegacyGapCode::JournalBusinessDecoderFailed,
                    Some(LegacyDomain::Journal),
                    Some(version),
                    format!("JOURNAL v{version} 业务重建失败：{error}"),
                    JOURNAL_V3_PLUS_EVIDENCE,
                ),
            },
        };
    }
    DomainAttempt::Gap {
        normalized_output: Some(source.to_owned()),
        gap: LegacyReconstructionGap::new(
            LegacyGapCode::JournalBusinessDecoderUnavailable,
            Some(LegacyDomain::Journal),
            version,
            format!(
                "JOURNAL v{} 已通过只读结构和组合哈希预检，但当前 Rust decode_sector_bourse_journal 只覆盖 v1/v2；未伪造 archive/ledger/configuration 强类型对象。",
                version.unwrap_or(0)
            ),
            JOURNAL_GAP_EVIDENCE,
        ),
    }
}

fn expand_compact_json(source: &str) -> Option<String> {
    let object = parse_object(source).ok()?;
    let Some(JsonValue::String(payload)) = object.get("payload") else {
        return Some(source.to_owned());
    };
    decompress_stored(payload)
        .ok()
        .map(|(expanded, _)| expanded)
}

fn domain_reconstruction(
    domain: LegacyDomain,
    version: Option<u32>,
    attempt: DomainAttempt,
) -> LegacyDomainReconstruction {
    match attempt {
        DomainAttempt::Complete(attempt) => LegacyDomainReconstruction {
            domain,
            version,
            normalized_output: Some(attempt.normalized_output),
            normalized_output_is_canonical: attempt.normalized_output_is_canonical,
            outcome: LegacyDomainOutcome::Complete(attempt.model),
        },
        DomainAttempt::Gap {
            normalized_output,
            gap,
        } => LegacyDomainReconstruction {
            domain,
            version,
            normalized_output,
            normalized_output_is_canonical: false,
            outcome: LegacyDomainOutcome::Gap(gap),
        },
    }
}

/// 仅测试构建可用：按生产 HISTORY 重建入口与固定 generation 返回单域结果。
#[cfg(test)]
pub(crate) fn reconstruct_history_for_test(
    source: &str,
    version: u32,
    expected_generation: GenerationId,
) -> LegacyDomainReconstruction {
    domain_reconstruction(
        LegacyDomain::History,
        Some(version),
        reconstruct_history(source, Some(version), expected_generation),
    )
}
