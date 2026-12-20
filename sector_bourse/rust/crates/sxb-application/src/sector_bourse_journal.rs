//! 期初余额账本与旧钱包账本兼容格式的 generation 级组合载荷。
//!
//! 新 authority journal owner 只使用 `new_without_wallet`；本模块同时保留旧钱包字段的
//! 只读兼容解码，供隔离旧档导入器使用，不接入钱包短事务或新的持久化写入路径。
//!
//! 本模块不写 StateStore、不触碰存档、不读取钱包，也不提交账本。物理 generation 发布和存档
//! 恢复仍由外层组合根负责，子账本编解码器继续独占各自的字段契约。
//!
//! 最近修改：2026-12-19

use crate::{
    decode_opening_journal, decode_wallet_journal, encode_opening_journal, encode_wallet_journal,
    OpeningBalanceIntentJournalSnapshotV1, WalletSagaJournalSnapshotV1,
};
use crate::{ApplicationError, ApplicationErrorCode};
use serde::Deserialize;
use serde_json::value::RawValue;
use std::collections::BTreeMap;
use sxb_canonical::CanonicalWriter;

const SCHEMA_V1: &str = "sector_bourse.journal.v1";
const SCHEMA_V2: &str = "sector_bourse.journal.v2";
const HASH_DOMAIN: &str = "SXB_SECTOR_BOURSE_JOURNAL_V1";
const WALLET_MARKER: &str = "WALLET_JOURNAL";
const BINDINGS_MARKER: &str = "COMPANY_CATALOG_BINDINGS";

/// 旧公司键到 portable catalog 编号的兼容绑定。
#[derive(Clone, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub struct CompanyCatalogBindingV1 {
    legacy_company_id: String,
    portable_company_id: String,
}

impl CompanyCatalogBindingV1 {
    /// 创建一条经过词法校验的绑定。
    pub fn new(
        legacy_company_id: impl Into<String>,
        portable_company_id: impl Into<String>,
    ) -> Result<Self, ApplicationError> {
        let legacy = legacy_company_id.into();
        let portable = portable_company_id.into();
        if legacy.is_empty()
            || legacy.len() > 128
            || !legacy.bytes().all(|value| (0x21..=0x7e).contains(&value))
        {
            return Err(failure(
                "legacy catalog binding id must be 1 to 128 visible ASCII characters",
            ));
        }
        let valid_portable = portable.strip_prefix("company.v1.").is_some_and(|suffix| {
            suffix.len() == 64
                && suffix
                    .bytes()
                    .all(|value| value.is_ascii_digit() || (b'a'..=b'f').contains(&value))
        });
        if !valid_portable {
            return Err(failure(
                "portable catalog binding id must be company.v1 plus 64 lower-case hex",
            ));
        }
        Ok(Self {
            legacy_company_id: legacy,
            portable_company_id: portable,
        })
    }

    /// 返回旧公司业务键。
    #[must_use]
    pub fn legacy_company_id(&self) -> &str {
        &self.legacy_company_id
    }

    /// 返回 portable 目录编号。
    #[must_use]
    pub fn portable_company_id(&self) -> &str {
        &self.portable_company_id
    }
}

/// 由期初余额和钱包证据组成的 generation 级不可变账本。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SectorBourseJournalSnapshotV1 {
    opening_balance: OpeningBalanceIntentJournalSnapshotV1,
    wallet_journal: WalletSagaJournalSnapshotV1,
    company_catalog_bindings: Vec<CompanyCatalogBindingV1>,
    snapshot_hash: String,
}

impl SectorBourseJournalSnapshotV1 {
    /// 组合一个已校验的账本快照并派生领域分离哈希。
    pub fn new(
        opening_balance: OpeningBalanceIntentJournalSnapshotV1,
        wallet_journal: WalletSagaJournalSnapshotV1,
    ) -> Result<Self, ApplicationError> {
        let mut value = Self {
            opening_balance,
            wallet_journal,
            company_catalog_bindings: Vec::new(),
            snapshot_hash: String::new(),
        };
        value.snapshot_hash = value.compute_hash()?;
        Ok(value)
    }

    /// 创建不含钱包 intent/journal 的新代次 journal。
    ///
    /// 该入口供 authority owner 使用；钱包短事务只存在于 Rust owner 线程内存状态机，
    /// 不进入持久化快照。旧 `new`/`with_bindings` 入口仅为隔离旧档只读导入保留。
    pub fn new_without_wallet(
        opening_balance: OpeningBalanceIntentJournalSnapshotV1,
    ) -> Result<Self, ApplicationError> {
        let empty_wallet = WalletSagaJournalSnapshotV1::new(Vec::new())?;
        Self::new(opening_balance, empty_wallet)
    }

    /// 创建带公司目录绑定且不含钱包 intent/journal 的新代次 journal。
    pub fn with_bindings_without_wallet(
        opening_balance: OpeningBalanceIntentJournalSnapshotV1,
        bindings: Vec<CompanyCatalogBindingV1>,
    ) -> Result<Self, ApplicationError> {
        let empty_wallet = WalletSagaJournalSnapshotV1::new(Vec::new())?;
        Self::with_bindings(opening_balance, empty_wallet, bindings)
    }

    /// 创建带公司目录兼容绑定的 journal，并按旧公司键稳定排序。
    pub fn with_bindings(
        opening_balance: OpeningBalanceIntentJournalSnapshotV1,
        wallet_journal: WalletSagaJournalSnapshotV1,
        bindings: Vec<CompanyCatalogBindingV1>,
    ) -> Result<Self, ApplicationError> {
        let mut by_legacy = BTreeMap::new();
        for binding in bindings {
            if let Some(previous) = by_legacy.get(binding.legacy_company_id()) {
                if previous != &binding {
                    return Err(failure("legacy company has conflicting catalog bindings"));
                }
            }
            by_legacy.insert(binding.legacy_company_id().to_owned(), binding);
        }
        let mut value = Self {
            opening_balance,
            wallet_journal,
            company_catalog_bindings: by_legacy.into_values().collect(),
            snapshot_hash: String::new(),
        };
        value.snapshot_hash = value.compute_hash()?;
        Ok(value)
    }

    /// 返回 opening-balance journal 组件。
    #[must_use]
    pub const fn opening_balance(&self) -> &OpeningBalanceIntentJournalSnapshotV1 {
        &self.opening_balance
    }

    /// 返回 wallet-saga journal 组件。
    #[must_use]
    pub const fn wallet_journal(&self) -> &WalletSagaJournalSnapshotV1 {
        &self.wallet_journal
    }

    pub(crate) fn has_empty_legacy_wallet_journal(&self) -> bool {
        self.wallet_journal.intents().is_empty()
    }

    /// 返回旧公司键到 portable 目录编号的兼容绑定。
    #[must_use]
    pub fn company_catalog_bindings(&self) -> &[CompanyCatalogBindingV1] {
        &self.company_catalog_bindings
    }

    /// 返回规范组合快照哈希。
    #[must_use]
    pub fn snapshot_hash(&self) -> &str {
        &self.snapshot_hash
    }

    fn compute_hash(&self) -> Result<String, ApplicationError> {
        let mut writer = CanonicalWriter::new(HASH_DOMAIN)
            .map_err(|error| failure(format!("journal canonical encoding failed: {error}")))?;
        text(&mut writer, self.opening_balance.snapshot_hash())?;
        if !self.wallet_journal.intents().is_empty() {
            text(&mut writer, WALLET_MARKER)?;
            text(&mut writer, self.wallet_journal.snapshot_hash())?;
        }
        if !self.company_catalog_bindings.is_empty() {
            text(&mut writer, BINDINGS_MARKER)?;
            text(
                &mut writer,
                &self.company_catalog_bindings.len().to_string(),
            )?;
            for binding in &self.company_catalog_bindings {
                text(&mut writer, binding.legacy_company_id())?;
                text(&mut writer, binding.portable_company_id())?;
            }
        }
        Ok(writer.finish_hex())
    }
}

/// 按精确规范字段顺序编码组合 journal。
pub fn encode_sector_bourse_journal(
    snapshot: &SectorBourseJournalSnapshotV1,
) -> Result<String, ApplicationError> {
    let opening = encode_opening_journal(&snapshot.opening_balance)?;
    let schema = if snapshot.company_catalog_bindings.is_empty() {
        SCHEMA_V1
    } else {
        SCHEMA_V2
    };
    let mut result = format!(
        "{{\"schema\":\"{}\",\"opening_balance\":{}",
        schema, opening
    );
    if !snapshot.wallet_journal.intents().is_empty() {
        result.push_str(",\"wallet_journal\":");
        result.push_str(&encode_wallet_journal(&snapshot.wallet_journal)?);
    }
    if !snapshot.company_catalog_bindings.is_empty() {
        result.push_str(",\"company_catalog_bindings\":[");
        for (index, binding) in snapshot.company_catalog_bindings.iter().enumerate() {
            if index > 0 {
                result.push(',');
            }
            result.push_str("{\"legacy_company_id\":\"");
            result.push_str(binding.legacy_company_id());
            result.push_str("\",\"portable_company_id\":\"");
            result.push_str(binding.portable_company_id());
            result.push_str("\"}");
        }
        result.push(']');
    }
    result.push_str(",\"snapshot_hash\":\"");
    result.push_str(snapshot.snapshot_hash());
    result.push_str("\"}");
    Ok(result)
}

/// 解码且验证一个精确 combined journal 载荷。
pub fn decode_sector_bourse_journal(
    source: &str,
) -> Result<SectorBourseJournalSnapshotV1, ApplicationError> {
    let document: SectorBourseJournalDto = serde_json::from_str(source)
        .map_err(|error| failure(format!("combined journal JSON decoding failed: {error}")))?;
    if document.schema != SCHEMA_V1 && document.schema != SCHEMA_V2 {
        return Err(failure("combined journal schema mismatch"));
    }
    if document.schema == SCHEMA_V1 && document.company_catalog_bindings.is_some() {
        return Err(failure(
            "journal v1 cannot contain company catalog bindings",
        ));
    }
    if document.schema == SCHEMA_V2 && document.company_catalog_bindings.is_none() {
        return Err(failure("journal v2 requires company catalog bindings"));
    }
    let opening_balance = decode_opening_journal(document.opening_balance.get())?;
    let wallet_journal = match document.wallet_journal {
        Some(value) => decode_wallet_journal(value.get())?,
        None => WalletSagaJournalSnapshotV1::new(Vec::new())?,
    };
    let bindings = document
        .company_catalog_bindings
        .unwrap_or_default()
        .into_iter()
        .map(|binding| {
            CompanyCatalogBindingV1::new(binding.legacy_company_id, binding.portable_company_id)
        })
        .collect::<Result<Vec<_>, _>>()?;
    let snapshot =
        SectorBourseJournalSnapshotV1::with_bindings(opening_balance, wallet_journal, bindings)?;
    if document.snapshot_hash != snapshot.snapshot_hash()
        || encode_sector_bourse_journal(&snapshot)? != source
    {
        return Err(failure(
            "combined journal snapshot hash or canonical JSON mismatch",
        ));
    }
    Ok(snapshot)
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct SectorBourseJournalDto {
    schema: String,
    opening_balance: Box<RawValue>,
    #[serde(default)]
    wallet_journal: Option<Box<RawValue>>,
    #[serde(default)]
    company_catalog_bindings: Option<Vec<CompanyCatalogBindingDto>>,
    snapshot_hash: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct CompanyCatalogBindingDto {
    legacy_company_id: String,
    portable_company_id: String,
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), ApplicationError> {
    writer
        .text(value)
        .map_err(|error| failure(format!("journal canonical encoding failed: {error}")))
}

fn failure(message: impl Into<String>) -> ApplicationError {
    ApplicationError::new(ApplicationErrorCode::StateStore, message)
}
