//! 持仓批次 owner、规范快照、原子候选发布和稳定失败码。
//! 边界：只管理不可变持仓批次和提交引用，不提交账本、不生成成交，也不访问游戏或文件。
//! 风险：FIFO 顺序、批次版本、状态哈希和多账户引用必须与冻结持仓快照合同闭合。

#![deny(missing_docs)]

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
};
use sxb_orders::PositionLotV1;

const STATE_HASH_DOMAIN: &str = "SECTOR_BOURSE_RUNTIME_POSITION_SNAPSHOT_V1";
const MAX_POSITION_VERSION: u64 = i64::MAX as u64;

/// 稳定 position-store 错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PositionError {
    code: PositionErrorCode,
    diagnostic: Option<String>,
}

impl PositionError {
    fn new(code: PositionErrorCode, diagnostic: impl Into<String>) -> Self {
        Self {
            code,
            diagnostic: Some(diagnostic.into()),
        }
    }

    /// 返回稳定错误代码。
    #[must_use]
    pub const fn code(&self) -> PositionErrorCode {
        self.code
    }

    /// 返回可选诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> Option<&str> {
        self.diagnostic.as_deref()
    }
}

impl Display for PositionError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(match self.code {
            PositionErrorCode::InvalidAccount => "invalid position account",
            PositionErrorCode::InvalidVersion => "invalid position version",
            PositionErrorCode::InvalidHash => "invalid position hash",
            PositionErrorCode::DuplicateLot => "duplicate position lot",
            PositionErrorCode::VersionConflict => "position version conflict",
            PositionErrorCode::PayloadConflict => "position payload conflict",
            PositionErrorCode::SnapshotMismatch => "position snapshot mismatch",
            PositionErrorCode::Overflow => "position arithmetic overflow",
            PositionErrorCode::InvalidJson => "invalid position JSON",
            PositionErrorCode::InvalidField => "invalid position JSON field",
        })?;
        if let Some(diagnostic) = &self.diagnostic {
            write!(formatter, ": {diagnostic}")?;
        }
        Ok(())
    }
}

impl Error for PositionError {}

/// 稳定持仓错误类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum PositionErrorCode {
    /// 账户身份不是可见 ASCII，或长度超过上限。
    InvalidAccount,
    /// 版本或 counter 是无效。
    InvalidVersion,
    /// 载荷或 状态哈希是 格式错误。
    InvalidHash,
    /// 批次身份出现更多比一次。
    DuplicateLot,
    /// 请求的版本是 不下一个已提交版本。
    VersionConflict,
    /// 相同-版本载荷不同从 已提交载荷。
    PayloadConflict,
    /// 快照 reconstruction 不同从提供快照。
    SnapshotMismatch,
    /// 受检算术操作溢出。
    Overflow,
    /// JSON 文档是 syntactically 无效。
    InvalidJson,
    /// 必需 JSON 字段或 schema 结构是无效。
    InvalidField,
}

/// 不可变已提交状态用于一个账户。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AccountPositionSnapshotV1 {
    account_id: String,
    version: u64,
    payload_hash: String,
    lots: Vec<PositionLotV1>,
}

impl AccountPositionSnapshotV1 {
    /// 创建一个账户快照。
    pub fn new(
        account_id: String,
        version: u64,
        payload_hash: String,
        lots: Vec<PositionLotV1>,
    ) -> Result<Self, PositionError> {
        if version > MAX_POSITION_VERSION {
            return Err(error(
                PositionErrorCode::InvalidVersion,
                "position version exceeds signed 64-bit range",
            ));
        }
        let account_id = require_account(account_id)?;
        let payload_hash = require_sha256(payload_hash)?;
        Ok(Self {
            account_id,
            version,
            payload_hash,
            lots,
        })
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回已提交版本。
    #[must_use]
    pub const fn version(&self) -> u64 {
        self.version
    }

    /// 返回载荷哈希。
    #[must_use]
    pub fn payload_hash(&self) -> &str {
        &self.payload_hash
    }

    /// 返回有序已提交批次。
    #[must_use]
    pub fn lots(&self) -> &[PositionLotV1] {
        &self.lots
    }
}

/// 不可变完整持仓快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RuntimePositionSnapshotV1 {
    accounts: BTreeMap<String, AccountPositionSnapshotV1>,
    state_hash: String,
}

impl RuntimePositionSnapshotV1 {
    /// 创建一个规范 full-position 快照。
    pub fn new(
        accounts: BTreeMap<String, AccountPositionSnapshotV1>,
    ) -> Result<Self, PositionError> {
        let mut checked = BTreeMap::new();
        for (key, account) in accounts {
            let key = require_account(key)?;
            if key != account.account_id() {
                return Err(error(
                    PositionErrorCode::InvalidAccount,
                    "position account key differs from snapshot identity",
                ));
            }
            checked.insert(key, account);
        }
        let state_hash = compute_state_hash(&checked)?;
        Ok(Self {
            accounts: checked,
            state_hash,
        })
    }

    /// 返回账户 snapshots 在规范账户订单。
    #[must_use]
    pub const fn accounts(&self) -> &BTreeMap<String, AccountPositionSnapshotV1> {
        &self.accounts
    }

    /// 返回规范完整-状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 按股票 instrument 映射重建全部账户持仓批次和载荷哈希。
    ///
    /// 只有股票主键发生变化时重写批次并重算账户载荷；映射缺失、非股票主键不变。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, PositionError> {
        let mut mapped_accounts = BTreeMap::new();
        for account in self.accounts().values() {
            let mut lots = Vec::with_capacity(account.lots().len());
            let mut changed = false;
            for lot in account.lots() {
                let target = mapped_instrument(lot.instrument_id(), instrument_ids)?;
                if target == lot.instrument_id() {
                    lots.push(lot.clone());
                } else {
                    changed = true;
                    lots.push(
                        PositionLotV1::new(
                            lot.lot_id().to_owned(),
                            target,
                            lot.signed_quantity(),
                            lot.opened_tick(),
                            lot.cost_per_unit(),
                            lot.source_fill_id().to_owned(),
                        )
                        .map_err(|failure| {
                            error(PositionErrorCode::InvalidField, failure.to_string())
                        })?,
                    );
                }
            }
            let payload_hash = if changed {
                compute_payload_hash(account.account_id(), account.version(), &lots)?
            } else {
                account.payload_hash().to_owned()
            };
            let migrated = AccountPositionSnapshotV1::new(
                account.account_id().to_owned(),
                account.version(),
                payload_hash,
                lots,
            )?;
            mapped_accounts.insert(migrated.account_id().to_owned(), migrated);
        }
        Self::new(mapped_accounts)
    }
}

fn mapped_instrument(
    legacy: &str,
    instrument_ids: &BTreeMap<String, String>,
) -> Result<String, PositionError> {
    if !is_stock_instrument(legacy) {
        return Ok(legacy.to_owned());
    }
    instrument_ids.get(legacy).cloned().ok_or_else(|| {
        error(
            PositionErrorCode::InvalidField,
            "missing company catalog migration mapping for instrumentId",
        )
    })
}

fn is_stock_instrument(instrument_id: &str) -> bool {
    instrument_id.starts_with("equity:") || instrument_id.starts_with("eq.")
}

/// 内存中已提交 position-lot owner。
#[derive(Clone, Debug)]
pub struct InMemoryPositionLotStore {
    accounts: BTreeMap<String, AccountPositionSnapshotV1>,
    // 持仓只在真实发布/回滚时变化；无变化的市场推进直接复用完整状态哈希。
    state_hash: Option<String>,
}

impl InMemoryPositionLotStore {
    /// 创建一个空 持仓存储。
    #[must_use]
    pub fn empty() -> Self {
        Self {
            accounts: BTreeMap::new(),
            state_hash: None,
        }
    }

    /// 恢复一个完整快照到 fresh 存储。
    pub fn restore_snapshot(snapshot: &RuntimePositionSnapshotV1) -> Result<Self, PositionError> {
        let mut lot_ids = BTreeSet::new();
        let mut accounts = BTreeMap::new();
        for account in snapshot.accounts().values() {
            if account.version() == 0 && !account.lots().is_empty() {
                return Err(error(
                    PositionErrorCode::InvalidVersion,
                    "non-empty account has zero position version",
                ));
            }
            for lot in account.lots() {
                if !lot_ids.insert(lot.lot_id().to_owned()) {
                    return Err(error(
                        PositionErrorCode::DuplicateLot,
                        "snapshot has duplicate lot identity",
                    ));
                }
            }
            let computed =
                compute_payload_hash(account.account_id(), account.version(), account.lots())?;
            if computed != account.payload_hash() {
                return Err(error(
                    PositionErrorCode::InvalidHash,
                    "position account payload hash mismatch",
                ));
            }
            accounts.insert(
                account.account_id().to_owned(),
                AccountPositionSnapshotV1::new(
                    account.account_id().to_owned(),
                    account.version(),
                    account.payload_hash().to_owned(),
                    account.lots().to_vec(),
                )?,
            );
        }
        let reconstructed = RuntimePositionSnapshotV1::new(accounts.clone())?;
        if &reconstructed != snapshot {
            return Err(error(
                PositionErrorCode::SnapshotMismatch,
                "restored position snapshot does not match",
            ));
        }
        Ok(Self {
            accounts,
            state_hash: Some(snapshot.state_hash().to_owned()),
        })
    }

    /// 捕获完整已提交快照。
    pub fn capture_snapshot(&self) -> Result<RuntimePositionSnapshotV1, PositionError> {
        RuntimePositionSnapshotV1::new(self.accounts.clone())
    }

    /// 返回当前持仓规范状态哈希；持仓未变化时复用已校验缓存。
    pub fn state_hash(&self) -> Result<String, PositionError> {
        if let Some(cached) = self.state_hash.as_ref() {
            return Ok(cached.clone());
        }
        compute_state_hash(&self.accounts)
    }

    /// 返回已提交批次用于一个账户。
    #[must_use]
    pub fn lots(&self, account_id: &str) -> &[PositionLotV1] {
        self.accounts
            .get(account_id)
            .map_or(&[], AccountPositionSnapshotV1::lots)
    }

    /// 返回已提交版本用于一个账户。
    #[must_use]
    pub fn committed_version(&self, account_id: &str) -> u64 {
        self.accounts
            .get(account_id)
            .map_or(0, AccountPositionSnapshotV1::version)
    }

    /// 返回已提交载荷哈希用于一个账户。
    pub fn committed_payload_hash(&self, account_id: &str) -> Result<String, PositionError> {
        if let Some(account) = self.accounts.get(account_id) {
            return Ok(account.payload_hash().to_owned());
        }
        compute_payload_hash(account_id, 0, &[])
    }

    /// Prepares 一个 versioned replacement 不包含 publishing it。
    pub fn prepare_lots(
        &self,
        account_id: &str,
        expected_version: u64,
        lots: Vec<PositionLotV1>,
    ) -> Result<PositionLotCandidate, PositionError> {
        let account_id = require_account(account_id.to_owned())?;
        validate_candidate_lot_ids(&self.accounts, &account_id, &lots)?;
        let previous = self.accounts.get(&account_id).cloned();
        let current_version = previous
            .as_ref()
            .map_or(0, AccountPositionSnapshotV1::version);
        let next_hash = compute_payload_hash(&account_id, expected_version, &lots)?;
        if expected_version == current_version {
            let current_hash = previous.as_ref().map_or_else(
                || compute_payload_hash(&account_id, 0, &[]),
                |value| Ok(value.payload_hash().to_owned()),
            )?;
            if next_hash == current_hash {
                return Ok(PositionLotCandidate {
                    account_id: account_id.clone(),
                    previous,
                    next: AccountPositionSnapshotV1::new(
                        self.accounts
                            .get(&account_id)
                            .map_or(account_id.clone(), |value| value.account_id().to_owned()),
                        expected_version,
                        next_hash,
                        lots,
                    )?,
                    idempotent: true,
                    published: false,
                });
            }
            return Err(error(
                PositionErrorCode::PayloadConflict,
                "position payload differs at same version",
            ));
        }
        if expected_version < current_version {
            return Err(error(
                PositionErrorCode::VersionConflict,
                "position version moved backwards",
            ));
        }
        let expected_next = current_version
            .checked_add(1)
            .ok_or_else(|| error(PositionErrorCode::Overflow, "position version overflow"))?;
        if expected_version != expected_next {
            return Err(error(
                PositionErrorCode::VersionConflict,
                "position version must advance exactly once",
            ));
        }
        Ok(PositionLotCandidate {
            account_id: account_id.clone(),
            previous,
            next: AccountPositionSnapshotV1::new(account_id, expected_version, next_hash, lots)?,
            idempotent: false,
            published: false,
        })
    }

    /// 发布已准备候选之后 checking 其先前版本。
    pub fn publish_prepared(
        &mut self,
        candidate: &mut PositionLotCandidate,
    ) -> Result<(), PositionError> {
        if candidate.idempotent || candidate.published {
            return Ok(());
        }
        let observed = self
            .accounts
            .get(&candidate.account_id)
            .map_or(0, AccountPositionSnapshotV1::version);
        let expected_previous = candidate
            .previous
            .as_ref()
            .map_or(0, AccountPositionSnapshotV1::version);
        if observed != expected_previous {
            return Err(error(
                PositionErrorCode::VersionConflict,
                "position candidate became stale",
            ));
        }
        validate_candidate_lot_ids(&self.accounts, &candidate.account_id, candidate.next.lots())?;
        self.accounts
            .insert(candidate.account_id.clone(), candidate.next.clone());
        match compute_state_hash(&self.accounts) {
            Ok(state_hash) => self.state_hash = Some(state_hash),
            Err(error) => {
                // 哈希失败时恢复候选前账户快照，不能留下已发布持仓与旧汇总并存。
                if let Some(previous) = &candidate.previous {
                    self.accounts
                        .insert(candidate.account_id.clone(), previous.clone());
                } else {
                    self.accounts.remove(&candidate.account_id);
                }
                return Err(error);
            }
        }
        candidate.published = true;
        Ok(())
    }

    /// Rolls back 一个已发布候选到其已捕获先前账户状态。
    pub fn rollback_prepared(&mut self, candidate: &mut PositionLotCandidate) {
        if !candidate.published {
            return;
        }
        if let Some(previous) = &candidate.previous {
            self.accounts
                .insert(candidate.account_id.clone(), previous.clone());
        } else {
            self.accounts.remove(&candidate.account_id);
        }
        self.state_hash = None;
        candidate.published = false;
    }

    /// Commits 一个 replacement immediately。
    pub fn commit(
        &mut self,
        account_id: &str,
        expected_version: u64,
        lots: Vec<PositionLotV1>,
    ) -> Result<(), PositionError> {
        let mut candidate = self.prepare_lots(account_id, expected_version, lots)?;
        self.publish_prepared(&mut candidate)
    }
}

fn validate_candidate_lot_ids(
    accounts: &BTreeMap<String, AccountPositionSnapshotV1>,
    account_id: &str,
    lots: &[PositionLotV1],
) -> Result<(), PositionError> {
    let mut candidate_ids = BTreeSet::new();
    for lot in lots {
        if !candidate_ids.insert(lot.lot_id()) {
            return Err(error(
                PositionErrorCode::DuplicateLot,
                "candidate has duplicate lot identity",
            ));
        }
    }
    for (other_account_id, account) in accounts {
        if other_account_id == account_id {
            continue;
        }
        if account
            .lots()
            .iter()
            .any(|lot| candidate_ids.contains(lot.lot_id()))
        {
            return Err(error(
                PositionErrorCode::DuplicateLot,
                "candidate lot identity already exists in another account",
            ));
        }
    }
    Ok(())
}

/// 编码一个完整持仓快照为精确规范 JSON。
pub fn encode_position_snapshot(
    snapshot: &RuntimePositionSnapshotV1,
) -> Result<String, PositionError> {
    let mut result = String::with_capacity(1024);
    result.push_str("{\"schema_version\":1,\"canonical_encoding_version\":1,\"accounts\":[");
    let mut first_account = true;
    for account in snapshot.accounts().values() {
        if !first_account {
            result.push(',');
        }
        first_account = false;
        result.push_str("{\"account_id\":");
        append_json_string(&mut result, account.account_id())?;
        result.push_str(",\"version\":");
        result.push_str(&account.version().to_string());
        result.push_str(",\"payload_hash\":");
        append_json_string(&mut result, account.payload_hash())?;
        result.push_str(",\"lots\":[");
        let mut first_lot = true;
        for lot in account.lots() {
            if !first_lot {
                result.push(',');
            }
            first_lot = false;
            result.push_str("{\"lot_id\":");
            append_json_string(&mut result, lot.lot_id())?;
            result.push_str(",\"instrument_id\":");
            append_json_string(&mut result, lot.instrument_id())?;
            result.push_str(",\"signed_quantity\":");
            result.push_str(&lot.signed_quantity().to_string());
            result.push_str(",\"opened_tick\":");
            result.push_str(&lot.opened_tick().to_string());
            result.push_str(",\"cost_per_unit\":");
            result.push_str(&lot.cost_per_unit().minor_units().to_string());
            result.push_str(",\"source_fill_id\":");
            append_json_string(&mut result, lot.source_fill_id())?;
            result.push('}');
        }
        result.push_str("]}");
    }
    result.push_str("],\"state_hash\":");
    append_json_string(&mut result, snapshot.state_hash())?;
    result.push('}');
    Ok(result)
}

/// 解码且校验一个精确规范持仓快照 JSON 文档。
pub fn decode_position_snapshot(source: &str) -> Result<RuntimePositionSnapshotV1, PositionError> {
    let value: serde_json::Value = serde_json::from_str(source)
        .map_err(|failure| error(PositionErrorCode::InvalidJson, failure.to_string()))?;
    let root = value.as_object().ok_or_else(|| {
        error(
            PositionErrorCode::InvalidField,
            "position root must be an object",
        )
    })?;
    require_exact_keys(
        root,
        &[
            "schema_version",
            "canonical_encoding_version",
            "accounts",
            "state_hash",
        ],
        "position root",
    )?;
    if require_u64(root.get("schema_version"), "schema_version")? != 1
        || require_u64(
            root.get("canonical_encoding_version"),
            "canonical_encoding_version",
        )? != 1
    {
        return Err(error(
            PositionErrorCode::InvalidVersion,
            "position JSON schema version mismatch",
        ));
    }
    let encoded_accounts = root
        .get("accounts")
        .and_then(serde_json::Value::as_array)
        .ok_or_else(|| error(PositionErrorCode::InvalidField, "accounts must be an array"))?;
    let mut accounts = BTreeMap::new();
    for encoded_account in encoded_accounts {
        let account = encoded_account.as_object().ok_or_else(|| {
            error(
                PositionErrorCode::InvalidField,
                "position account must be an object",
            )
        })?;
        require_exact_keys(
            account,
            &["account_id", "version", "payload_hash", "lots"],
            "position account",
        )?;
        let account_id = require_string(account.get("account_id"), "account_id")?;
        let version = require_u64(account.get("version"), "version")?;
        let payload_hash = require_string(account.get("payload_hash"), "payload_hash")?;
        let encoded_lots = account
            .get("lots")
            .and_then(serde_json::Value::as_array)
            .ok_or_else(|| error(PositionErrorCode::InvalidField, "lots must be an array"))?;
        let mut lots = Vec::with_capacity(encoded_lots.len());
        for encoded_lot in encoded_lots {
            let lot = encoded_lot.as_object().ok_or_else(|| {
                error(
                    PositionErrorCode::InvalidField,
                    "position lot must be an object",
                )
            })?;
            require_exact_keys(
                lot,
                &[
                    "lot_id",
                    "instrument_id",
                    "signed_quantity",
                    "opened_tick",
                    "cost_per_unit",
                    "source_fill_id",
                ],
                "position lot",
            )?;
            lots.push(
                PositionLotV1::new(
                    require_string(lot.get("lot_id"), "lot_id")?,
                    require_string(lot.get("instrument_id"), "instrument_id")?,
                    require_u64(lot.get("signed_quantity"), "signed_quantity")?,
                    require_u64(lot.get("opened_tick"), "opened_tick")?,
                    sxb_types::Money::from_minor_units(require_i64(
                        lot.get("cost_per_unit"),
                        "cost_per_unit",
                    )?),
                    require_string(lot.get("source_fill_id"), "source_fill_id")?,
                )
                .map_err(|failure| error(PositionErrorCode::InvalidField, failure.to_string()))?,
            );
        }
        let account_snapshot =
            AccountPositionSnapshotV1::new(account_id, version, payload_hash, lots)?;
        if accounts
            .insert(account_snapshot.account_id().to_owned(), account_snapshot)
            .is_some()
        {
            return Err(error(
                PositionErrorCode::DuplicateLot,
                "duplicate position account",
            ));
        }
    }
    let snapshot = RuntimePositionSnapshotV1::new(accounts)?;
    let stored_hash = require_string(root.get("state_hash"), "state_hash")?;
    if stored_hash != snapshot.state_hash() {
        return Err(error(
            PositionErrorCode::InvalidHash,
            "position snapshot hash mismatch",
        ));
    }
    InMemoryPositionLotStore::restore_snapshot(&snapshot)?;
    if encode_position_snapshot(&snapshot)? != source {
        return Err(error(
            PositionErrorCode::SnapshotMismatch,
            "position snapshot JSON is not canonical",
        ));
    }
    Ok(snapshot)
}

/// 把完整持仓快照编码为版本化强类型二进制载荷。
pub fn encode_position_snapshot_binary(
    snapshot: &RuntimePositionSnapshotV1,
) -> Result<Vec<u8>, PositionError> {
    let document = PositionBinaryDocument {
        schema_version: 1,
        canonical_encoding_version: 1,
        accounts: snapshot
            .accounts()
            .values()
            .map(|account| PositionAccountBinaryDocument {
                account_id: account.account_id().to_owned(),
                version: account.version(),
                payload_hash: account.payload_hash().to_owned(),
                lots: account
                    .lots()
                    .iter()
                    .map(|lot| PositionLotBinaryDocument {
                        lot_id: lot.lot_id().to_owned(),
                        instrument_id: lot.instrument_id().to_owned(),
                        signed_quantity: lot.signed_quantity(),
                        opened_tick: lot.opened_tick(),
                        cost_per_unit_minor_units: lot.cost_per_unit().minor_units(),
                        source_fill_id: lot.source_fill_id().to_owned(),
                    })
                    .collect(),
            })
            .collect(),
        state_hash: snapshot.state_hash().to_owned(),
    };
    encode_binary_snapshot(BinarySnapshotKind::Positions, &document, 64 * 1024 * 1024)
        .map_err(|failure| error(PositionErrorCode::InvalidField, failure.to_string()))
}

/// 严格解码版本化二进制持仓快照并重建全部账户与状态哈希。
pub fn decode_position_snapshot_binary(
    source: &[u8],
) -> Result<RuntimePositionSnapshotV1, PositionError> {
    let document: PositionBinaryDocument =
        decode_binary_snapshot(BinarySnapshotKind::Positions, source, 64 * 1024 * 1024)
            .map_err(|failure| error(PositionErrorCode::InvalidField, failure.to_string()))?;
    if document.schema_version != 1 || document.canonical_encoding_version != 1 {
        return Err(error(
            PositionErrorCode::InvalidVersion,
            "position binary snapshot version mismatch",
        ));
    }
    let mut accounts = BTreeMap::new();
    for account in document.accounts {
        let lots = account
            .lots
            .into_iter()
            .map(|lot| {
                PositionLotV1::new(
                    lot.lot_id,
                    lot.instrument_id,
                    lot.signed_quantity,
                    lot.opened_tick,
                    sxb_types::Money::from_minor_units(lot.cost_per_unit_minor_units),
                    lot.source_fill_id,
                )
                .map_err(|failure| error(PositionErrorCode::InvalidField, failure.to_string()))
            })
            .collect::<Result<Vec<_>, _>>()?;
        let account = AccountPositionSnapshotV1::new(
            account.account_id,
            account.version,
            account.payload_hash,
            lots,
        )?;
        if accounts
            .insert(account.account_id().to_owned(), account)
            .is_some()
        {
            return Err(error(
                PositionErrorCode::DuplicateLot,
                "duplicate position account in binary snapshot",
            ));
        }
    }
    let snapshot = RuntimePositionSnapshotV1::new(accounts)?;
    if snapshot.state_hash() != document.state_hash {
        return Err(error(
            PositionErrorCode::InvalidHash,
            "position binary snapshot hash mismatch",
        ));
    }
    InMemoryPositionLotStore::restore_snapshot(&snapshot)?;
    Ok(snapshot)
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct PositionBinaryDocument {
    schema_version: u32,
    canonical_encoding_version: u32,
    accounts: Vec<PositionAccountBinaryDocument>,
    state_hash: String,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct PositionAccountBinaryDocument {
    account_id: String,
    version: u64,
    payload_hash: String,
    lots: Vec<PositionLotBinaryDocument>,
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct PositionLotBinaryDocument {
    lot_id: String,
    instrument_id: String,
    signed_quantity: u64,
    opened_tick: u64,
    cost_per_unit_minor_units: i64,
    source_fill_id: String,
}

/// Opaque position-lot 发布 capability。
#[derive(Clone, Debug)]
pub struct PositionLotCandidate {
    account_id: String,
    previous: Option<AccountPositionSnapshotV1>,
    next: AccountPositionSnapshotV1,
    idempotent: bool,
    published: bool,
}

impl PositionLotCandidate {
    /// 判断候选是 相同-版本重放。
    #[must_use]
    pub const fn idempotent(&self) -> bool {
        self.idempotent
    }
}

fn append_json_string(target: &mut String, value: &str) -> Result<(), PositionError> {
    let encoded = serde_json::to_string(value)
        .map_err(|failure| error(PositionErrorCode::InvalidJson, failure.to_string()))?;
    target.push_str(&encoded);
    Ok(())
}

fn require_exact_keys(
    object: &serde_json::Map<String, serde_json::Value>,
    expected: &[&str],
    label: &str,
) -> Result<(), PositionError> {
    if object.len() != expected.len() || expected.iter().any(|key| !object.contains_key(*key)) {
        return Err(error(
            PositionErrorCode::InvalidField,
            format!("{label} schema mismatch"),
        ));
    }
    Ok(())
}

fn require_string(value: Option<&serde_json::Value>, label: &str) -> Result<String, PositionError> {
    value
        .and_then(serde_json::Value::as_str)
        .map(str::to_owned)
        .ok_or_else(|| {
            error(
                PositionErrorCode::InvalidField,
                format!("{label} must be a string"),
            )
        })
}

fn require_u64(value: Option<&serde_json::Value>, label: &str) -> Result<u64, PositionError> {
    value.and_then(serde_json::Value::as_u64).ok_or_else(|| {
        error(
            PositionErrorCode::InvalidField,
            format!("{label} must be u64"),
        )
    })
}

fn require_i64(value: Option<&serde_json::Value>, label: &str) -> Result<i64, PositionError> {
    value.and_then(serde_json::Value::as_i64).ok_or_else(|| {
        error(
            PositionErrorCode::InvalidField,
            format!("{label} must be i64"),
        )
    })
}

fn compute_state_hash(
    accounts: &BTreeMap<String, AccountPositionSnapshotV1>,
) -> Result<String, PositionError> {
    let mut writer = CanonicalWriter::new(STATE_HASH_DOMAIN).map_err(map_canonical)?;
    writer
        .text(&accounts.len().to_string())
        .map_err(map_canonical)?;
    for (account_id, account) in accounts {
        writer.text(account_id).map_err(map_canonical)?;
        writer
            .text(&account.version().to_string())
            .map_err(map_canonical)?;
        writer.text(account.payload_hash()).map_err(map_canonical)?;
        writer
            .text(&account.lots().len().to_string())
            .map_err(map_canonical)?;
        for lot in account.lots() {
            writer.text(lot.lot_id()).map_err(map_canonical)?;
            writer.text(lot.instrument_id()).map_err(map_canonical)?;
            writer
                .text(&lot.signed_quantity().to_string())
                .map_err(map_canonical)?;
            writer
                .text(&lot.opened_tick().to_string())
                .map_err(map_canonical)?;
            writer
                .text(&lot.cost_per_unit().minor_units().to_string())
                .map_err(map_canonical)?;
            writer.text(lot.source_fill_id()).map_err(map_canonical)?;
        }
    }
    Ok(writer.finish_hex())
}

fn compute_payload_hash(
    account_id: &str,
    version: u64,
    lots: &[PositionLotV1],
) -> Result<String, PositionError> {
    let account_id = require_account(account_id.to_owned())?;
    let mut digest = Sha256::new();
    update(&mut digest, &account_id)?;
    update(&mut digest, &version.to_string())?;
    for lot in lots {
        update(&mut digest, lot.lot_id())?;
        update(&mut digest, lot.instrument_id())?;
        update(&mut digest, &lot.signed_quantity().to_string())?;
        update(&mut digest, &lot.opened_tick().to_string())?;
        update(&mut digest, &lot.cost_per_unit().minor_units().to_string())?;
        update(&mut digest, lot.source_fill_id())?;
    }
    Ok(lower_hex(digest.finalize().as_slice()))
}

fn update(digest: &mut Sha256, value: &str) -> Result<(), PositionError> {
    let bytes = value.as_bytes();
    let length = u32::try_from(bytes.len()).map_err(|_| {
        error(
            PositionErrorCode::Overflow,
            "position payload text length overflow",
        )
    })?;
    digest.update(length.to_be_bytes());
    digest.update(bytes);
    Ok(())
}

fn lower_hex(bytes: &[u8]) -> String {
    let mut result = String::with_capacity(bytes.len().saturating_mul(2));
    for value in bytes {
        result.push(char::from_digit(u32::from(value >> 4), 16).unwrap_or('0'));
        result.push(char::from_digit(u32::from(value & 0x0f), 16).unwrap_or('0'));
    }
    result
}

fn require_account(value: String) -> Result<String, PositionError> {
    if value.is_empty()
        || value.len() > 64
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(error(
            PositionErrorCode::InvalidAccount,
            "account must be visible ASCII without spaces and at most 64 bytes",
        ));
    }
    Ok(value)
}

fn require_sha256(value: String) -> Result<String, PositionError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(error(
            PositionErrorCode::InvalidHash,
            "hash must be lower-case SHA-256",
        ));
    }
    Ok(value)
}

fn map_canonical(value: sxb_canonical::CanonicalError) -> PositionError {
    error(
        PositionErrorCode::InvalidHash,
        format!("position canonical encoding failed: {value}"),
    )
}

fn error(code: PositionErrorCode, diagnostic: impl Into<String>) -> PositionError {
    PositionError::new(code, diagnostic)
}

#[cfg(test)]
mod tests {
    use super::*;
    use sxb_orders::PositionLotV1;
    use sxb_types::Money;

    const FIXTURE: &str = include_str!("../../../fixtures/position/position-v1.properties");
    const JSON_FIXTURE: &str = include_str!("../../../fixtures/position/position-v1.json");

    fn value<'a>(key: &str) -> Result<&'a str, PositionError> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| {
                PositionError::new(
                    PositionErrorCode::SnapshotMismatch,
                    format!("missing fixture key {key}"),
                )
            })
    }

    fn lot(id: &str, quantity: u64, cost: i64) -> Result<PositionLotV1, PositionError> {
        lot_at(id, quantity, cost, 1)
    }

    fn lot_at(
        id: &str,
        quantity: u64,
        cost: i64,
        opened_tick: u64,
    ) -> Result<PositionLotV1, PositionError> {
        let source_fill_id = match id.strip_prefix("lot-") {
            Some(suffix) => format!("fill-{suffix}"),
            None => format!("fill-{id}"),
        };
        PositionLotV1::new(
            id.to_owned(),
            "equity:A".to_owned(),
            quantity,
            opened_tick,
            Money::from_minor_units(cost),
            source_fill_id,
        )
        .map_err(|error| PositionError::new(PositionErrorCode::InvalidVersion, error.to_string()))
    }

    #[test]
    fn payload_hash_and_versioned_restore_match_java_vectors(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let first = lot("lot-1", 5, 100_000)?;
        let second = lot_at("lot-2", 3, 110_000, 2)?;
        let lots = vec![first, second];
        let account_a_payload = compute_payload_hash("account-a", 1, &lots)?;
        assert_eq!(account_a_payload, value("accountAPayloadHash")?);
        let account_b_payload = compute_payload_hash("account-b", 1, &[])?;
        assert_eq!(account_b_payload, value("accountBPayloadHash")?);
        let account_a =
            AccountPositionSnapshotV1::new("account-a".to_owned(), 1, account_a_payload, lots)?;
        let account_b = AccountPositionSnapshotV1::new(
            "account-b".to_owned(),
            1,
            account_b_payload,
            Vec::new(),
        )?;
        let mut accounts = BTreeMap::new();
        accounts.insert("account-a".to_owned(), account_a);
        accounts.insert("account-b".to_owned(), account_b);
        let snapshot = RuntimePositionSnapshotV1::new(accounts)?;
        assert_eq!(snapshot.state_hash(), value("stateHash")?);
        assert_eq!(
            encode_position_snapshot(&snapshot)?,
            JSON_FIXTURE.trim_end_matches(['\r', '\n'])
        );
        assert_eq!(
            decode_position_snapshot(JSON_FIXTURE.trim_end_matches(['\r', '\n']))?,
            snapshot
        );
        let restored = InMemoryPositionLotStore::restore_snapshot(&snapshot)?;
        assert_eq!(restored.capture_snapshot()?, snapshot);
        assert_eq!(restored.lots("account-a").len(), 2);
        Ok(())
    }

    #[test]
    fn same_version_payload_conflict_and_rollback_are_fail_closed(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut store = InMemoryPositionLotStore::empty();
        let original = vec![lot("lot-1", 5, 100_000)?];
        store.commit("account", 1, original.clone())?;
        assert_eq!(store.state_hash()?, store.capture_snapshot()?.state_hash());
        let mut replay = store.prepare_lots("account", 1, original.clone())?;
        assert!(replay.idempotent());
        store.publish_prepared(&mut replay)?;
        assert!(store
            .prepare_lots("account", 1, vec![lot("lot-2", 5, 100_000)?])
            .is_err());

        let mut candidate = store.prepare_lots("account", 2, vec![lot("lot-2", 4, 120_000)?])?;
        store.publish_prepared(&mut candidate)?;
        assert_eq!(store.committed_version("account"), 2);
        assert_eq!(store.state_hash()?, store.capture_snapshot()?.state_hash());
        store.rollback_prepared(&mut candidate);
        assert_eq!(store.committed_version("account"), 1);
        assert_eq!(store.lots("account"), original.as_slice());
        assert_eq!(store.state_hash()?, store.capture_snapshot()?.state_hash());
        Ok(())
    }

    #[test]
    fn snapshot_rejects_duplicate_lots_and_bad_payload_hashes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source = lot("lot-1", 5, 100_000)?;
        let payload = compute_payload_hash("account", 1, std::slice::from_ref(&source))?;
        let account = AccountPositionSnapshotV1::new(
            "account".to_owned(),
            1,
            payload,
            vec![source.clone(), source],
        )?;
        let mut accounts = BTreeMap::new();
        accounts.insert("account".to_owned(), account);
        let snapshot = RuntimePositionSnapshotV1::new(accounts)?;
        assert!(InMemoryPositionLotStore::restore_snapshot(&snapshot).is_err());
        Ok(())
    }

    #[test]
    fn canonical_json_rejects_hash_tamper_and_whitespace() -> Result<(), Box<dyn std::error::Error>>
    {
        let original = JSON_FIXTURE.trim_end_matches(['\r', '\n']);
        let tampered = original.replace(value("stateHash")?, &"0".repeat(64));
        assert!(decode_position_snapshot(&tampered).is_err());
        assert!(decode_position_snapshot(&format!(" {original}")).is_err());
        Ok(())
    }

    #[test]
    fn rekey_company_catalog_rebuilds_lot_and_payload_hashes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let source_lot = PositionLotV1::new(
            "lot-legacy".to_owned(),
            "eq.legacy-company".to_owned(),
            5,
            1,
            Money::from_minor_units(100_000),
            "fill-1".to_owned(),
        )?;
        let source_hash = compute_payload_hash("account-a", 1, std::slice::from_ref(&source_lot))?;
        let source_account = AccountPositionSnapshotV1::new(
            "account-a".to_owned(),
            1,
            source_hash,
            vec![source_lot],
        )?;
        let mut accounts = BTreeMap::new();
        accounts.insert("account-a".to_owned(), source_account);
        let source = RuntimePositionSnapshotV1::new(accounts)?;
        let instrument_map = BTreeMap::from([(
            "eq.legacy-company".to_owned(),
            "eq.company.v1.portable".to_owned(),
        )]);

        let migrated = source.rekey_company_catalog(&instrument_map)?;
        assert_eq!(
            migrated.accounts()["account-a"].lots()[0].instrument_id(),
            "eq.company.v1.portable"
        );
        assert_ne!(
            migrated.accounts()["account-a"].payload_hash(),
            source.accounts()["account-a"].payload_hash()
        );
        assert_ne!(migrated.state_hash(), source.state_hash());
        assert_eq!(
            source.accounts()["account-a"].lots()[0].instrument_id(),
            "eq.legacy-company"
        );
        assert!(source.rekey_company_catalog(&BTreeMap::new()).is_err());
        Ok(())
    }
}
