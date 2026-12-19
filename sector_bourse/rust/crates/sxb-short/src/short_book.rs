//! 账户级空头批次集合与开仓/回补幂等应用。
//!
//! 本模块只更新 `ShortPositionBookV1` 自身的空头批次索引，不提交账本、不修改借券池或现金。
//! 调用方必须先把开仓/回补计划与空头批次变更放入同一事务，再按事务身份应用。相同计划重放只
//! 返回原结果；同事务不同载荷、重复批次或基于旧批次状态的回补均失败关闭。
//!
//! 最近修改：2026-12-08 04:21:03 +08:00

use std::collections::{BTreeMap, BTreeSet};
use std::error::Error;
use std::fmt::{Display, Formatter};

use crate::{ShortCoverFillPlanV1, ShortOpenFillPlanV1, ShortPositionLotV1, ShortTradeError};

/// 当前空头批次账本 schema 版本。
pub const SHORT_BOOK_SCHEMA_VERSION: u32 = 1;

/// 空头账本应用失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ShortBookErrorCode {
    /// 账户身份无效或与计划不一致。
    AccountMismatch,
    /// 同一事务身份出现不同载荷。
    IdempotencyConflict,
    /// 同一空头批次被重复开仓。
    DuplicateLot,
    /// 回补来源批次不存在或已被移除。
    LotNotFound,
    /// 回补计划基于旧数量、旧担保或旧身份。
    StaleLot,
    /// 内部状态没有闭合。
    ContractMismatch,
    /// 快照 JSON 无法解析、字段不完整或数据类型错误。
    InvalidSnapshot,
    /// 快照 schema 或 canonical encoding 版本不受支持。
    UnsupportedSnapshotVersion,
    /// 快照不是实现生成的逐字 canonical JSON。
    NonCanonicalSnapshot,
    /// 快照超过允许的持久化大小。
    SnapshotTooLarge,
}

/// 空头账本应用错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ShortBookError {
    code: ShortBookErrorCode,
    field: &'static str,
}

impl ShortBookError {
    pub(crate) const fn new(code: ShortBookErrorCode, field: &'static str) -> Self {
        Self { code, field }
    }

    /// 返回失败类别。
    #[must_use]
    pub const fn code(self) -> ShortBookErrorCode {
        self.code
    }

    /// 返回失败字段。
    #[must_use]
    pub const fn field(self) -> &'static str {
        self.field
    }
}

impl Display for ShortBookError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:?} failure at {}", self.code, self.field)
    }
}

impl Error for ShortBookError {}

impl From<ShortTradeError> for ShortBookError {
    fn from(_: ShortTradeError) -> Self {
        Self::new(ShortBookErrorCode::ContractMismatch, "shortTrade")
    }
}

/// 开仓或回补计划是否首次应用。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ShortBookApplyStatusV1 {
    /// 空头批次索引已更新。
    Applied,
    /// 相同交易身份和载荷已应用。
    Replayed,
}

/// 开仓或回补应用结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ShortBookApplyResultV1 {
    status: ShortBookApplyStatusV1,
    lot: Option<ShortPositionLotV1>,
}

impl ShortBookApplyResultV1 {
    /// 返回应用状态。
    #[must_use]
    pub const fn status(&self) -> ShortBookApplyStatusV1 {
        self.status
    }

    /// 返回开仓后或部分回补后的批次。
    #[must_use]
    pub const fn lot(&self) -> Option<&ShortPositionLotV1> {
        self.lot.as_ref()
    }
}

/// 单账户空头批次集合。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ShortPositionBookV1 {
    schema_version: u32,
    account_id: String,
    lots: BTreeMap<String, ShortPositionLotV1>,
    known_lot_ids: BTreeSet<String>,
    open_records: BTreeMap<String, ShortOpenFillPlanV1>,
    cover_records: BTreeMap<String, ShortCoverFillPlanV1>,
}

impl ShortPositionBookV1 {
    /// 创建单账户空头账本。
    pub fn new(account_id: String) -> Result<Self, ShortBookError> {
        Ok(Self {
            schema_version: SHORT_BOOK_SCHEMA_VERSION,
            account_id: require_identifier(account_id, "accountId", 64)?,
            lots: BTreeMap::new(),
            known_lot_ids: BTreeSet::new(),
            open_records: BTreeMap::new(),
            cover_records: BTreeMap::new(),
        })
    }

    /// 从严格快照解码出的部件重建账户空头账本。
    ///
    /// 该入口要求开仓历史完整覆盖当前批次，且每个回补记录只能沿同一批次链应用一次。账本、
    /// 借券池和现金仍需由上层事务协调器另行闭合。
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_snapshot_parts(
        account_id: String,
        lots: BTreeMap<String, ShortPositionLotV1>,
        known_lot_ids: BTreeSet<String>,
        open_records: BTreeMap<String, ShortOpenFillPlanV1>,
        cover_records: BTreeMap<String, ShortCoverFillPlanV1>,
    ) -> Result<Self, ShortBookError> {
        let account_id = require_identifier(account_id, "accountId", 64)?;
        let mut expected_known = BTreeSet::new();
        let mut open_lots = BTreeMap::new();
        for (transaction_id, plan) in &open_records {
            if plan.transaction().transaction_id() != transaction_id {
                return Err(ShortBookError::new(
                    ShortBookErrorCode::ContractMismatch,
                    "openRecords.transactionId",
                ));
            }
            if plan.lot().account_id() != account_id {
                return Err(ShortBookError::new(
                    ShortBookErrorCode::AccountMismatch,
                    "openRecords.accountId",
                ));
            }
            if !expected_known.insert(plan.lot().lot_id().to_owned())
                || open_lots
                    .insert(plan.lot().lot_id().to_owned(), plan.lot().clone())
                    .is_some()
            {
                return Err(ShortBookError::new(
                    ShortBookErrorCode::DuplicateLot,
                    "openRecords.lotId",
                ));
            }
        }
        if expected_known != known_lot_ids {
            return Err(ShortBookError::new(
                ShortBookErrorCode::ContractMismatch,
                "knownLotIds",
            ));
        }
        for (transaction_id, plan) in &cover_records {
            if plan.transaction().transaction_id() != transaction_id {
                return Err(ShortBookError::new(
                    ShortBookErrorCode::ContractMismatch,
                    "coverRecords.transactionId",
                ));
            }
            if plan.source_account_id() != account_id {
                return Err(ShortBookError::new(
                    ShortBookErrorCode::AccountMismatch,
                    "coverRecords.accountId",
                ));
            }
            if open_records.contains_key(transaction_id) {
                return Err(ShortBookError::new(
                    ShortBookErrorCode::IdempotencyConflict,
                    "coverRecords.transactionId",
                ));
            }
        }
        for lot_id in lots.keys() {
            if !known_lot_ids.contains(lot_id) {
                return Err(ShortBookError::new(
                    ShortBookErrorCode::ContractMismatch,
                    "lots.lotId",
                ));
            }
        }
        let expected_lots = replay_snapshot_lots(&open_lots, &cover_records)?;
        if expected_lots != lots {
            return Err(ShortBookError::new(
                ShortBookErrorCode::ContractMismatch,
                "lots",
            ));
        }
        Ok(Self {
            schema_version: SHORT_BOOK_SCHEMA_VERSION,
            account_id,
            lots,
            known_lot_ids,
            open_records,
            cover_records,
        })
    }

    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回指定空头批次。
    #[must_use]
    pub fn lot(&self, lot_id: &str) -> Option<&ShortPositionLotV1> {
        self.lots.get(lot_id)
    }

    /// 返回全部空头批次。
    #[must_use]
    pub fn lots(&self) -> &BTreeMap<String, ShortPositionLotV1> {
        &self.lots
    }

    /// 返回按交易身份索引的首次开仓记录。
    #[must_use]
    pub fn open_records(&self) -> &BTreeMap<String, ShortOpenFillPlanV1> {
        &self.open_records
    }

    /// 返回按交易身份索引的回补记录。
    #[must_use]
    pub fn cover_records(&self) -> &BTreeMap<String, ShortCoverFillPlanV1> {
        &self.cover_records
    }

    /// 返回曾经出现过的空头批次身份，包括已经全部回补的批次。
    #[must_use]
    pub fn known_lot_ids(&self) -> &BTreeSet<String> {
        &self.known_lot_ids
    }

    /// 按公司目录股票主键与终止批次映射重建空头批次、开仓和回补记录。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
        termination_batch_identity_hashes: &BTreeMap<String, String>,
    ) -> Result<Self, ShortBookError> {
        let mut lots = BTreeMap::new();
        for (lot_id, lot) in &self.lots {
            let mapped = lot
                .rekey_company_catalog(instrument_ids)
                .map_err(map_trade_error)?;
            if lots.insert(lot_id.clone(), mapped).is_some() {
                return Err(ShortBookError::new(
                    ShortBookErrorCode::DuplicateLot,
                    "rekey.lots",
                ));
            }
        }
        let mut open_records = BTreeMap::new();
        for plan in self.open_records.values() {
            let mapped = plan
                .rekey_company_catalog(instrument_ids, termination_batch_identity_hashes)
                .map_err(map_trade_error)?;
            let key = mapped.transaction().transaction_id().to_owned();
            if open_records.insert(key, mapped).is_some() {
                return Err(ShortBookError::new(
                    ShortBookErrorCode::ContractMismatch,
                    "rekey.openRecords",
                ));
            }
        }
        let mut cover_records = BTreeMap::new();
        for plan in self.cover_records.values() {
            let mapped = plan
                .rekey_company_catalog(instrument_ids, termination_batch_identity_hashes)
                .map_err(map_trade_error)?;
            let key = mapped.transaction().transaction_id().to_owned();
            if cover_records.insert(key, mapped).is_some() {
                return Err(ShortBookError::new(
                    ShortBookErrorCode::ContractMismatch,
                    "rekey.coverRecords",
                ));
            }
        }
        Self::from_snapshot_parts(
            self.account_id.clone(),
            lots,
            self.known_lot_ids.clone(),
            open_records,
            cover_records,
        )
    }

    /// 应用已提交的空头开仓计划。
    pub fn apply_open(
        &mut self,
        plan: ShortOpenFillPlanV1,
    ) -> Result<ShortBookApplyResultV1, ShortBookError> {
        let transaction_id = plan.transaction().transaction_id();
        if let Some(existing) = self.open_records.get(transaction_id) {
            if existing == &plan {
                return Ok(ShortBookApplyResultV1 {
                    status: ShortBookApplyStatusV1::Replayed,
                    lot: Some(existing.lot().clone()),
                });
            }
            return Err(ShortBookError::new(
                ShortBookErrorCode::IdempotencyConflict,
                "open.transactionId",
            ));
        }
        if self.cover_records.contains_key(transaction_id) {
            return Err(ShortBookError::new(
                ShortBookErrorCode::IdempotencyConflict,
                "transactionId",
            ));
        }
        if plan.lot().account_id() != self.account_id {
            return Err(ShortBookError::new(
                ShortBookErrorCode::AccountMismatch,
                "open.lot.accountId",
            ));
        }
        let lot_id = plan.lot().lot_id();
        if self.known_lot_ids.contains(lot_id) {
            return Err(ShortBookError::new(
                ShortBookErrorCode::DuplicateLot,
                "open.lotId",
            ));
        }
        let lot = plan.lot().clone();
        self.known_lot_ids.insert(lot_id.to_owned());
        self.lots.insert(lot_id.to_owned(), lot.clone());
        self.open_records.insert(transaction_id.to_owned(), plan);
        Ok(ShortBookApplyResultV1 {
            status: ShortBookApplyStatusV1::Applied,
            lot: Some(lot),
        })
    }

    /// 应用已提交的空头回补计划。
    pub fn apply_cover(
        &mut self,
        plan: ShortCoverFillPlanV1,
    ) -> Result<ShortBookApplyResultV1, ShortBookError> {
        let transaction_id = plan.transaction().transaction_id();
        if let Some(existing) = self.cover_records.get(transaction_id) {
            if existing == &plan {
                return Ok(ShortBookApplyResultV1 {
                    status: ShortBookApplyStatusV1::Replayed,
                    lot: existing.remaining_lot().cloned(),
                });
            }
            return Err(ShortBookError::new(
                ShortBookErrorCode::IdempotencyConflict,
                "cover.transactionId",
            ));
        }
        if self.open_records.contains_key(transaction_id) {
            return Err(ShortBookError::new(
                ShortBookErrorCode::IdempotencyConflict,
                "transactionId",
            ));
        }
        if plan.source_account_id() != self.account_id {
            return Err(ShortBookError::new(
                ShortBookErrorCode::AccountMismatch,
                "cover.accountId",
            ));
        }
        let current = self
            .lots
            .get(plan.source_lot_id())
            .ok_or_else(|| ShortBookError::new(ShortBookErrorCode::LotNotFound, "cover.lotId"))?;
        if current.account_id() != plan.source_account_id()
            || current.instrument_id() != plan.source_instrument_id()
            || current.borrow_id() != plan.source_borrow_id()
            || current.opened_tick() != plan.source_opened_tick()
            || current.quantity() != plan.source_quantity()
            || current.collateral() != plan.source_collateral()
            || current.source_fill_id() != plan.source_fill_id()
        {
            return Err(ShortBookError::new(
                ShortBookErrorCode::StaleLot,
                "cover.sourceLot",
            ));
        }
        match plan.remaining_lot() {
            Some(remaining) => {
                self.lots
                    .insert(plan.source_lot_id().to_owned(), remaining.clone());
            }
            None => {
                self.lots.remove(plan.source_lot_id());
            }
        }
        let result_lot = plan.remaining_lot().cloned();
        self.cover_records.insert(transaction_id.to_owned(), plan);
        Ok(ShortBookApplyResultV1 {
            status: ShortBookApplyStatusV1::Applied,
            lot: result_lot,
        })
    }
}

fn map_trade_error(_failure: ShortTradeError) -> ShortBookError {
    ShortBookError::new(ShortBookErrorCode::ContractMismatch, "rekey.shortTrade")
}

fn replay_snapshot_lots(
    open_lots: &BTreeMap<String, ShortPositionLotV1>,
    cover_records: &BTreeMap<String, ShortCoverFillPlanV1>,
) -> Result<BTreeMap<String, ShortPositionLotV1>, ShortBookError> {
    let mut used_covers = BTreeSet::new();
    let mut result = BTreeMap::new();
    for (lot_id, initial) in open_lots {
        let mut current = Some(initial.clone());
        while let Some(lot) = current.clone() {
            let matches = cover_records
                .iter()
                .filter(|(transaction_id, plan)| {
                    !used_covers.contains(*transaction_id) && cover_matches_source(plan, &lot)
                })
                .map(|(transaction_id, plan)| (transaction_id.as_str(), plan))
                .collect::<Vec<_>>();
            if matches.len() > 1 {
                return Err(ShortBookError::new(
                    ShortBookErrorCode::ContractMismatch,
                    "coverRecords.branch",
                ));
            }
            let Some((transaction_id, plan)) = matches.first().copied() else {
                break;
            };
            used_covers.insert(transaction_id.to_owned());
            current = plan.remaining_lot().cloned();
        }
        if let Some(lot) = current.filter(|lot| !lot.quantity().units().eq(&0)) {
            result.insert(lot_id.clone(), lot);
        }
    }
    if used_covers.len() != cover_records.len() {
        return Err(ShortBookError::new(
            ShortBookErrorCode::ContractMismatch,
            "coverRecords.orphan",
        ));
    }
    Ok(result)
}

fn cover_matches_source(plan: &ShortCoverFillPlanV1, lot: &ShortPositionLotV1) -> bool {
    plan.source_lot_id() == lot.lot_id()
        && plan.source_account_id() == lot.account_id()
        && plan.source_instrument_id() == lot.instrument_id()
        && plan.source_borrow_id() == lot.borrow_id()
        && plan.source_opened_tick() == lot.opened_tick()
        && plan.source_quantity() == lot.quantity()
        && plan.source_collateral() == lot.collateral()
        && plan.source_fill_id() == lot.source_fill_id()
}

fn require_identifier(
    value: String,
    field: &'static str,
    maximum_length: usize,
) -> Result<String, ShortBookError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(ShortBookError::new(
            ShortBookErrorCode::AccountMismatch,
            field,
        ));
    }
    Ok(value)
}
