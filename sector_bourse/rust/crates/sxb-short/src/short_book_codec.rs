//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-short/src/short_book_codec.rs
//! Crate：sxb-short
//!
//! 职责：
//!   为账户级空头批次账本提供严格 canonical JSON 编解码、状态哈希和批次历史重建。
//!
//! 边界与不变量：
//!   解码拒绝超限、未知或缺失字段、重复键、非规范排版和哈希漂移；首批次必须由开仓记录覆盖，
//!   回补记录只能形成单一无分叉链，当前批次必须等于历史链终点。模块不访问文件、存档、借券池、
//!   现金、游戏或 JNI。
//!
//! 已知风险：
//!   编解码会为每个开仓/回补记录保留完整 canonical 账本交易 JSON；存档体积随历史成交线性增长，
//!   在接入物理 Save 前必须设置运行时历史上限或实现经过审计的归档规则。
//!
//! 最近修改：2026-12-08 05:04:18 +08:00
//! SXB-RUST-FILE-HEADER:END
//! 账户空头批次账本的严格 canonical 快照编解码。

use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use sxb_canonical::{
    decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind, CanonicalWriter,
};
use sxb_ledger::{
    decode_transaction_binary, decode_transaction_json, encode_transaction_binary,
    encode_transaction_json,
};
use sxb_types::{Money, Price, Quantity};

use crate::{
    ShortBookError, ShortBookErrorCode, ShortCoverFillPlanV1, ShortOpenFeeSourceV1,
    ShortOpenFillPlanV1, ShortPositionBookV1, ShortPositionLotV1,
};

const SHORT_BOOK_CANONICAL_ENCODING_VERSION: u32 = 2;
const SHORT_BOOK_HASH_DOMAIN: &str = "SECTOR_BOURSE_SHORT_POSITION_BOOK_V1";
const MAX_SHORT_BOOK_SNAPSHOT_BYTES: usize = 64 * 1024 * 1024;

/// 把账户空头批次账本编码为精确紧凑 canonical JSON。
pub fn encode_short_position_book_snapshot(
    book: &ShortPositionBookV1,
) -> Result<String, ShortBookError> {
    let wire = BookWire::from_book(book)?;
    let encoded = serde_json::to_string(&wire).map_err(invalid_json)?;
    require_size(encoded.len())?;
    Ok(encoded)
}

/// 解码并验证账户空头批次账本快照。
pub fn decode_short_position_book_snapshot(
    source: &str,
) -> Result<ShortPositionBookV1, ShortBookError> {
    require_size(source.len())?;
    let wire: BookWire = serde_json::from_str(source).map_err(invalid_json)?;
    if wire.schema_version != crate::SHORT_BOOK_SCHEMA_VERSION
        || wire.canonical_encoding_version != SHORT_BOOK_CANONICAL_ENCODING_VERSION
    {
        return Err(error(
            ShortBookErrorCode::UnsupportedSnapshotVersion,
            "shortBook.version",
        ));
    }
    let book = wire.into_book()?;
    let canonical = encode_short_position_book_snapshot(&book)?;
    if canonical != source {
        return Err(error(
            ShortBookErrorCode::NonCanonicalSnapshot,
            "shortBook.canonicalJson",
        ));
    }
    Ok(book)
}

/// 把账户空头批次账本编码为版本化强类型二进制载荷。
pub fn encode_short_position_book_snapshot_binary(
    book: &ShortPositionBookV1,
) -> Result<Vec<u8>, ShortBookError> {
    let canonical = BookWire::from_book(book)?;
    let document = BinaryBookWire::from_book(book, canonical.state_hash)?;
    encode_binary_snapshot(
        BinarySnapshotKind::ShortPositionBook,
        &document,
        MAX_SHORT_BOOK_SNAPSHOT_BYTES,
    )
    .map_err(|_| error(ShortBookErrorCode::InvalidSnapshot, "shortBook.binary"))
}

/// 解码并验证版本化强类型二进制空头批次账本。
pub fn decode_short_position_book_snapshot_binary(
    source: &[u8],
) -> Result<ShortPositionBookV1, ShortBookError> {
    let document: BinaryBookWire = decode_binary_snapshot(
        BinarySnapshotKind::ShortPositionBook,
        source,
        MAX_SHORT_BOOK_SNAPSHOT_BYTES,
    )
    .map_err(|_| error(ShortBookErrorCode::InvalidSnapshot, "shortBook.binary"))?;
    if document.schema_version != crate::SHORT_BOOK_SCHEMA_VERSION
        || document.canonical_encoding_version != SHORT_BOOK_CANONICAL_ENCODING_VERSION
    {
        return Err(error(
            ShortBookErrorCode::UnsupportedSnapshotVersion,
            "shortBook.version",
        ));
    }
    let expected_state_hash = document.state_hash.clone();
    let book = document.into_book()?;
    let canonical = BookWire::from_book(&book)?;
    if canonical.state_hash != expected_state_hash {
        return Err(error(
            ShortBookErrorCode::ContractMismatch,
            "shortBook.stateHash",
        ));
    }
    Ok(book)
}

fn require_size(length: usize) -> Result<(), ShortBookError> {
    if length > MAX_SHORT_BOOK_SNAPSHOT_BYTES {
        return Err(error(
            ShortBookErrorCode::SnapshotTooLarge,
            "shortBook.length",
        ));
    }
    Ok(())
}

fn invalid_json(_: serde_json::Error) -> ShortBookError {
    error(ShortBookErrorCode::InvalidSnapshot, "shortBook.json")
}

fn error(code: ShortBookErrorCode, field: &'static str) -> ShortBookError {
    ShortBookError::new(code, field)
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct BinaryBookWire {
    schema_version: u32,
    canonical_encoding_version: u32,
    account_id: String,
    lots: Vec<LotWire>,
    known_lot_ids: Vec<String>,
    open_records: Vec<BinaryOpenRecordWire>,
    cover_records: Vec<BinaryCoverRecordWire>,
    state_hash: String,
}

impl BinaryBookWire {
    fn from_book(book: &ShortPositionBookV1, state_hash: String) -> Result<Self, ShortBookError> {
        Ok(Self {
            schema_version: crate::SHORT_BOOK_SCHEMA_VERSION,
            canonical_encoding_version: SHORT_BOOK_CANONICAL_ENCODING_VERSION,
            account_id: book.account_id().to_owned(),
            lots: book.lots().values().map(LotWire::from_lot).collect(),
            known_lot_ids: book.known_lot_ids().iter().cloned().collect(),
            open_records: book
                .open_records()
                .values()
                .map(BinaryOpenRecordWire::from_plan)
                .collect::<Result<Vec<_>, _>>()?,
            cover_records: book
                .cover_records()
                .values()
                .map(BinaryCoverRecordWire::from_plan)
                .collect::<Result<Vec<_>, _>>()?,
            state_hash,
        })
    }

    fn into_book(self) -> Result<ShortPositionBookV1, ShortBookError> {
        let lots = self
            .lots
            .into_iter()
            .map(|lot| lot.into_lot().map(|lot| (lot.lot_id().to_owned(), lot)))
            .collect::<Result<BTreeMap<_, _>, _>>()?;
        let known_lot_ids = self.known_lot_ids.into_iter().collect::<BTreeSet<_>>();
        let open_records = self
            .open_records
            .into_iter()
            .map(|record| {
                record
                    .into_plan()
                    .map(|plan| (plan.transaction().transaction_id().to_owned(), plan))
            })
            .collect::<Result<BTreeMap<_, _>, _>>()?;
        let cover_records = self
            .cover_records
            .into_iter()
            .map(|record| {
                record
                    .into_plan()
                    .map(|plan| (plan.transaction().transaction_id().to_owned(), plan))
            })
            .collect::<Result<BTreeMap<_, _>, _>>()?;
        ShortPositionBookV1::from_snapshot_parts(
            self.account_id,
            lots,
            known_lot_ids,
            open_records,
            cover_records,
        )
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct BinaryOpenRecordWire {
    transaction_binary: Vec<u8>,
    lot: LotWire,
    fee_source: OpenFeeSourceWire,
    cash_reservation_release_minor_units: i64,
    restricted_cash_increase_minor_units: i64,
    fee_minor_units: i64,
    short_liability_minor_units: i64,
}

impl BinaryOpenRecordWire {
    fn from_plan(plan: &ShortOpenFillPlanV1) -> Result<Self, ShortBookError> {
        Ok(Self {
            transaction_binary: encode_transaction_binary(plan.transaction()).map_err(|_| {
                error(
                    ShortBookErrorCode::ContractMismatch,
                    "shortBook.open.transaction",
                )
            })?,
            lot: LotWire::from_lot(plan.lot()),
            fee_source: OpenFeeSourceWire::from_source(plan.fee_source()),
            cash_reservation_release_minor_units: plan.cash_reservation_release().minor_units(),
            restricted_cash_increase_minor_units: plan.restricted_cash_increase().minor_units(),
            fee_minor_units: plan.fee().minor_units(),
            short_liability_minor_units: plan.short_liability().minor_units(),
        })
    }

    fn into_plan(self) -> Result<ShortOpenFillPlanV1, ShortBookError> {
        let transaction = decode_transaction_binary(&self.transaction_binary).map_err(|_| {
            error(
                ShortBookErrorCode::InvalidSnapshot,
                "shortBook.open.transaction",
            )
        })?;
        ShortOpenFillPlanV1::from_snapshot_parts(
            transaction,
            self.lot.into_lot()?,
            Money::from_minor_units(self.restricted_cash_increase_minor_units),
            Money::from_minor_units(self.fee_minor_units),
            Money::from_minor_units(self.short_liability_minor_units),
            self.fee_source.into_source(),
            Money::from_minor_units(self.cash_reservation_release_minor_units),
        )
        .map_err(ShortBookError::from)
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct BinaryCoverRecordWire {
    transaction_binary: Vec<u8>,
    source_lot: LotWire,
    remaining_lot: Option<LotWire>,
    realized_pnl_minor_units: i64,
    cash_free_delta_minor_units: i64,
    restricted_cash_release_minor_units: i64,
    fee_minor_units: i64,
    cash_reservation_release_minor_units: i64,
}

impl BinaryCoverRecordWire {
    fn from_plan(plan: &ShortCoverFillPlanV1) -> Result<Self, ShortBookError> {
        let source_lot = ShortPositionLotV1::new(
            plan.source_lot_id().to_owned(),
            plan.source_account_id().to_owned(),
            plan.source_instrument_id().to_owned(),
            plan.source_borrow_id().to_owned(),
            plan.source_quantity(),
            plan.source_opened_tick(),
            source_entry_price(plan)?,
            plan.source_collateral(),
            plan.source_fill_id().to_owned(),
        )
        .map_err(ShortBookError::from)?;
        Ok(Self {
            transaction_binary: encode_transaction_binary(plan.transaction()).map_err(|_| {
                error(
                    ShortBookErrorCode::ContractMismatch,
                    "shortBook.cover.transaction",
                )
            })?,
            source_lot: LotWire::from_lot(&source_lot),
            remaining_lot: plan.remaining_lot().map(LotWire::from_lot),
            realized_pnl_minor_units: plan.realized_pnl().minor_units(),
            cash_free_delta_minor_units: plan.cash_free_delta().minor_units(),
            restricted_cash_release_minor_units: plan.restricted_cash_release().minor_units(),
            fee_minor_units: plan.fee().minor_units(),
            cash_reservation_release_minor_units: plan.cash_reservation_release().minor_units(),
        })
    }

    fn into_plan(self) -> Result<ShortCoverFillPlanV1, ShortBookError> {
        let transaction = decode_transaction_binary(&self.transaction_binary).map_err(|_| {
            error(
                ShortBookErrorCode::InvalidSnapshot,
                "shortBook.cover.transaction",
            )
        })?;
        ShortCoverFillPlanV1::from_snapshot_parts(
            transaction,
            self.source_lot.into_lot()?,
            self.remaining_lot.map(LotWire::into_lot).transpose()?,
            Money::from_minor_units(self.realized_pnl_minor_units),
            Money::from_minor_units(self.cash_free_delta_minor_units),
            Money::from_minor_units(self.restricted_cash_release_minor_units),
            Money::from_minor_units(self.fee_minor_units),
            Money::from_minor_units(self.cash_reservation_release_minor_units),
        )
        .map_err(ShortBookError::from)
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct BookWire {
    schema_version: u32,
    canonical_encoding_version: u32,
    account_id: String,
    lots: Vec<LotWire>,
    known_lot_ids: Vec<String>,
    open_records: Vec<OpenRecordWire>,
    cover_records: Vec<CoverRecordWire>,
    state_hash: String,
}

impl BookWire {
    fn from_book(book: &ShortPositionBookV1) -> Result<Self, ShortBookError> {
        let lots = book
            .lots()
            .values()
            .map(LotWire::from_lot)
            .collect::<Vec<_>>();
        let known_lot_ids = book.known_lot_ids().iter().cloned().collect::<Vec<_>>();
        let open_records = book
            .open_records()
            .values()
            .map(OpenRecordWire::from_plan)
            .collect::<Result<Vec<_>, _>>()?;
        let cover_records = book
            .cover_records()
            .values()
            .map(CoverRecordWire::from_plan)
            .collect::<Result<Vec<_>, _>>()?;
        let state_hash = compute_state_hash(
            book.account_id(),
            &lots,
            &known_lot_ids,
            &open_records,
            &cover_records,
        )?;
        Ok(Self {
            schema_version: crate::SHORT_BOOK_SCHEMA_VERSION,
            canonical_encoding_version: SHORT_BOOK_CANONICAL_ENCODING_VERSION,
            account_id: book.account_id().to_owned(),
            lots,
            known_lot_ids,
            open_records,
            cover_records,
            state_hash,
        })
    }

    fn into_book(self) -> Result<ShortPositionBookV1, ShortBookError> {
        let expected_hash = compute_state_hash(
            &self.account_id,
            &self.lots,
            &self.known_lot_ids,
            &self.open_records,
            &self.cover_records,
        )?;
        if expected_hash != self.state_hash {
            return Err(error(
                ShortBookErrorCode::ContractMismatch,
                "shortBook.stateHash",
            ));
        }
        let lots = self
            .lots
            .into_iter()
            .map(|wire| wire.into_lot().map(|lot| (lot.lot_id().to_owned(), lot)))
            .collect::<Result<BTreeMap<_, _>, _>>()?;
        let known_lot_ids = self.known_lot_ids.into_iter().collect::<BTreeSet<_>>();
        let open_records = self
            .open_records
            .into_iter()
            .map(|wire| {
                wire.into_plan()
                    .map(|plan| (plan.transaction().transaction_id().to_owned(), plan))
            })
            .collect::<Result<BTreeMap<_, _>, _>>()?;
        let cover_records = self
            .cover_records
            .into_iter()
            .map(|wire| {
                wire.into_plan()
                    .map(|plan| (plan.transaction().transaction_id().to_owned(), plan))
            })
            .collect::<Result<BTreeMap<_, _>, _>>()?;
        ShortPositionBookV1::from_snapshot_parts(
            self.account_id,
            lots,
            known_lot_ids,
            open_records,
            cover_records,
        )
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct LotWire {
    lot_id: String,
    account_id: String,
    instrument_id: String,
    borrow_id: String,
    quantity_units: i64,
    opened_tick: u64,
    entry_price_raw: i64,
    collateral_minor_units: i64,
    source_fill_id: String,
}

impl LotWire {
    fn from_lot(lot: &ShortPositionLotV1) -> Self {
        Self {
            lot_id: lot.lot_id().to_owned(),
            account_id: lot.account_id().to_owned(),
            instrument_id: lot.instrument_id().to_owned(),
            borrow_id: lot.borrow_id().to_owned(),
            quantity_units: lot.quantity().units(),
            opened_tick: lot.opened_tick(),
            entry_price_raw: lot.entry_price().raw(),
            collateral_minor_units: lot.collateral().minor_units(),
            source_fill_id: lot.source_fill_id().to_owned(),
        }
    }

    fn into_lot(self) -> Result<ShortPositionLotV1, ShortBookError> {
        ShortPositionLotV1::new(
            self.lot_id,
            self.account_id,
            self.instrument_id,
            self.borrow_id,
            Quantity::from_units(self.quantity_units).map_err(snapshot_trade_error)?,
            self.opened_tick,
            Price::from_raw(self.entry_price_raw).map_err(snapshot_trade_error)?,
            Money::from_minor_units(self.collateral_minor_units),
            self.source_fill_id,
        )
        .map_err(ShortBookError::from)
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct OpenRecordWire {
    transaction_json: String,
    lot: LotWire,
    fee_source: OpenFeeSourceWire,
    cash_reservation_release_minor_units: i64,
    restricted_cash_increase_minor_units: i64,
    fee_minor_units: i64,
    short_liability_minor_units: i64,
}

impl OpenRecordWire {
    fn from_plan(plan: &ShortOpenFillPlanV1) -> Result<Self, ShortBookError> {
        Ok(Self {
            transaction_json: encode_transaction_json(plan.transaction()).map_err(|_| {
                error(
                    ShortBookErrorCode::ContractMismatch,
                    "shortBook.open.transaction",
                )
            })?,
            lot: LotWire::from_lot(plan.lot()),
            fee_source: OpenFeeSourceWire::from_source(plan.fee_source()),
            cash_reservation_release_minor_units: plan.cash_reservation_release().minor_units(),
            restricted_cash_increase_minor_units: plan.restricted_cash_increase().minor_units(),
            fee_minor_units: plan.fee().minor_units(),
            short_liability_minor_units: plan.short_liability().minor_units(),
        })
    }

    fn into_plan(self) -> Result<ShortOpenFillPlanV1, ShortBookError> {
        let transaction = decode_transaction_json(&self.transaction_json).map_err(|_| {
            error(
                ShortBookErrorCode::InvalidSnapshot,
                "shortBook.open.transaction",
            )
        })?;
        ShortOpenFillPlanV1::from_snapshot_parts(
            transaction,
            self.lot.into_lot()?,
            Money::from_minor_units(self.restricted_cash_increase_minor_units),
            Money::from_minor_units(self.fee_minor_units),
            Money::from_minor_units(self.short_liability_minor_units),
            self.fee_source.into_source(),
            Money::from_minor_units(self.cash_reservation_release_minor_units),
        )
        .map_err(ShortBookError::from)
    }
}

#[derive(Clone, Copy, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
enum OpenFeeSourceWire {
    CashFree,
    OrderReservation,
}

impl OpenFeeSourceWire {
    const fn from_source(source: ShortOpenFeeSourceV1) -> Self {
        match source {
            ShortOpenFeeSourceV1::CashFree => Self::CashFree,
            ShortOpenFeeSourceV1::OrderReservation => Self::OrderReservation,
        }
    }

    const fn into_source(self) -> ShortOpenFeeSourceV1 {
        match self {
            Self::CashFree => ShortOpenFeeSourceV1::CashFree,
            Self::OrderReservation => ShortOpenFeeSourceV1::OrderReservation,
        }
    }

    const fn persisted_code(self) -> u32 {
        match self {
            Self::CashFree => 1,
            Self::OrderReservation => 2,
        }
    }
}

#[derive(Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
struct CoverRecordWire {
    transaction_json: String,
    source_lot: LotWire,
    remaining_lot: Option<LotWire>,
    realized_pnl_minor_units: i64,
    cash_free_delta_minor_units: i64,
    restricted_cash_release_minor_units: i64,
    fee_minor_units: i64,
    cash_reservation_release_minor_units: i64,
}

impl CoverRecordWire {
    fn from_plan(plan: &ShortCoverFillPlanV1) -> Result<Self, ShortBookError> {
        let source_lot = ShortPositionLotV1::new(
            plan.source_lot_id().to_owned(),
            plan.source_account_id().to_owned(),
            plan.source_instrument_id().to_owned(),
            plan.source_borrow_id().to_owned(),
            plan.source_quantity(),
            plan.source_opened_tick(),
            source_entry_price(plan)?,
            plan.source_collateral(),
            plan.source_fill_id().to_owned(),
        )
        .map_err(ShortBookError::from)?;
        Ok(Self {
            transaction_json: encode_transaction_json(plan.transaction()).map_err(|_| {
                error(
                    ShortBookErrorCode::ContractMismatch,
                    "shortBook.cover.transaction",
                )
            })?,
            source_lot: LotWire::from_lot(&source_lot),
            remaining_lot: plan.remaining_lot().map(LotWire::from_lot),
            realized_pnl_minor_units: plan.realized_pnl().minor_units(),
            cash_free_delta_minor_units: plan.cash_free_delta().minor_units(),
            restricted_cash_release_minor_units: plan.restricted_cash_release().minor_units(),
            fee_minor_units: plan.fee().minor_units(),
            cash_reservation_release_minor_units: plan.cash_reservation_release().minor_units(),
        })
    }

    fn into_plan(self) -> Result<ShortCoverFillPlanV1, ShortBookError> {
        let transaction = decode_transaction_json(&self.transaction_json).map_err(|_| {
            error(
                ShortBookErrorCode::InvalidSnapshot,
                "shortBook.cover.transaction",
            )
        })?;
        ShortCoverFillPlanV1::from_snapshot_parts(
            transaction,
            self.source_lot.into_lot()?,
            self.remaining_lot.map(LotWire::into_lot).transpose()?,
            Money::from_minor_units(self.realized_pnl_minor_units),
            Money::from_minor_units(self.cash_free_delta_minor_units),
            Money::from_minor_units(self.restricted_cash_release_minor_units),
            Money::from_minor_units(self.fee_minor_units),
            Money::from_minor_units(self.cash_reservation_release_minor_units),
        )
        .map_err(ShortBookError::from)
    }
}

fn source_entry_price(plan: &ShortCoverFillPlanV1) -> Result<Price, ShortBookError> {
    let covered_units = plan
        .source_quantity()
        .units()
        .checked_sub(plan.remaining_lot().map_or(0, |lot| lot.quantity().units()))
        .ok_or_else(|| {
            error(
                ShortBookErrorCode::ContractMismatch,
                "shortBook.cover.sourceEntryPrice",
            )
        })?;
    let release_minor = plan.restricted_cash_release().minor_units();
    let remainder = release_minor.checked_rem(covered_units).ok_or_else(|| {
        error(
            ShortBookErrorCode::ContractMismatch,
            "shortBook.cover.sourceEntryPrice",
        )
    })?;
    if covered_units <= 0 || remainder != 0 {
        return Err(error(
            ShortBookErrorCode::ContractMismatch,
            "shortBook.cover.sourceEntryPrice",
        ));
    }
    let price = release_minor.checked_div(covered_units).ok_or_else(|| {
        error(
            ShortBookErrorCode::ContractMismatch,
            "shortBook.cover.sourceEntryPrice",
        )
    })?;
    Price::from_raw(price).map_err(snapshot_trade_error)
}

fn snapshot_trade_error<T>(_error: T) -> ShortBookError {
    error(ShortBookErrorCode::InvalidSnapshot, "shortBook.tradeValue")
}

fn compute_state_hash(
    account_id: &str,
    lots: &[LotWire],
    known_lot_ids: &[String],
    open_records: &[OpenRecordWire],
    cover_records: &[CoverRecordWire],
) -> Result<String, ShortBookError> {
    let mut writer = CanonicalWriter::new(SHORT_BOOK_HASH_DOMAIN).map_err(|_| {
        error(
            ShortBookErrorCode::InvalidSnapshot,
            "shortBook.stateHashDomain",
        )
    })?;
    writer
        .unsigned_int("schemaVersion", crate::SHORT_BOOK_SCHEMA_VERSION)
        .and_then(|()| {
            writer.unsigned_int(
                "canonicalEncodingVersion",
                SHORT_BOOK_CANONICAL_ENCODING_VERSION,
            )
        })
        .and_then(|()| writer.text("accountId"))
        .and_then(|()| writer.text(account_id))
        .map_err(|_| error(ShortBookErrorCode::InvalidSnapshot, "shortBook.stateHash"))?;
    write_count(&mut writer, "lots", lots.len())?;
    for lot in lots {
        write_lot(&mut writer, lot)?;
    }
    write_count(&mut writer, "knownLotIds", known_lot_ids.len())?;
    for lot_id in known_lot_ids {
        writer
            .text(lot_id)
            .map_err(|_| error(ShortBookErrorCode::InvalidSnapshot, "shortBook.knownLotIds"))?;
    }
    write_count(&mut writer, "openRecords", open_records.len())?;
    for record in open_records {
        writer
            .text(&record.transaction_json)
            .and_then(|()| {
                writer.signed_long(
                    "restrictedCashIncrease",
                    record.restricted_cash_increase_minor_units,
                )
            })
            .and_then(|()| writer.signed_long("fee", record.fee_minor_units))
            .and_then(|()| {
                writer.signed_long(
                    "cashReservationRelease",
                    record.cash_reservation_release_minor_units,
                )
            })
            .and_then(|()| writer.signed_long("shortLiability", record.short_liability_minor_units))
            .and_then(|()| writer.unsigned_int("feeSource", record.fee_source.persisted_code()))
            .and_then(|()| {
                writer.signed_long(
                    "cashReservationRelease",
                    record.cash_reservation_release_minor_units,
                )
            })
            .map_err(|_| {
                error(
                    ShortBookErrorCode::InvalidSnapshot,
                    "shortBook.open.stateHash",
                )
            })?;
        write_lot(&mut writer, &record.lot)?;
    }
    write_count(&mut writer, "coverRecords", cover_records.len())?;
    for record in cover_records {
        writer
            .text(&record.transaction_json)
            .and_then(|()| writer.signed_long("realizedPnl", record.realized_pnl_minor_units))
            .and_then(|()| writer.signed_long("cashFreeDelta", record.cash_free_delta_minor_units))
            .and_then(|()| {
                writer.signed_long(
                    "restrictedCashRelease",
                    record.restricted_cash_release_minor_units,
                )
            })
            .and_then(|()| writer.signed_long("fee", record.fee_minor_units))
            .map_err(|_| {
                error(
                    ShortBookErrorCode::InvalidSnapshot,
                    "shortBook.cover.stateHash",
                )
            })?;
        write_lot(&mut writer, &record.source_lot)?;
        match &record.remaining_lot {
            Some(lot) => {
                writer.unsigned_int("remainingLotPresent", 1).map_err(|_| {
                    error(
                        ShortBookErrorCode::InvalidSnapshot,
                        "shortBook.cover.remainingLot",
                    )
                })?;
                write_lot(&mut writer, lot)?;
            }
            None => {
                writer.unsigned_int("remainingLotPresent", 0).map_err(|_| {
                    error(
                        ShortBookErrorCode::InvalidSnapshot,
                        "shortBook.cover.remainingLot",
                    )
                })?;
            }
        }
    }
    Ok(writer.finish_hex())
}

fn write_count(
    writer: &mut CanonicalWriter,
    tag: &str,
    count: usize,
) -> Result<(), ShortBookError> {
    let value = i64::try_from(count)
        .map_err(|_| error(ShortBookErrorCode::InvalidSnapshot, "shortBook.count"))?;
    writer
        .signed_long(tag, value)
        .map_err(|_| error(ShortBookErrorCode::InvalidSnapshot, "shortBook.count"))
}

fn write_lot(writer: &mut CanonicalWriter, lot: &LotWire) -> Result<(), ShortBookError> {
    writer
        .text(&lot.lot_id)
        .and_then(|()| writer.text(&lot.account_id))
        .and_then(|()| writer.text(&lot.instrument_id))
        .and_then(|()| writer.text(&lot.borrow_id))
        .and_then(|()| writer.signed_long("quantity", lot.quantity_units))
        .and_then(|()| writer.signed_long("openedTick", signed_u64(lot.opened_tick)?))
        .and_then(|()| writer.signed_long("entryPriceRaw", lot.entry_price_raw))
        .and_then(|()| writer.signed_long("collateral", lot.collateral_minor_units))
        .and_then(|()| writer.text(&lot.source_fill_id))
        .map_err(|_| error(ShortBookErrorCode::InvalidSnapshot, "shortBook.lot"))?;
    Ok(())
}

fn signed_u64(value: u64) -> Result<i64, sxb_canonical::CanonicalError> {
    i64::try_from(value).map_err(|_| sxb_canonical::CanonicalError::LengthOverflow)
}
