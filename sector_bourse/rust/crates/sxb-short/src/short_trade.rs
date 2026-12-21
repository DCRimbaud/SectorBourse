//! 空头开仓与回补的确定性账本和批次构造。
//!
//! 普通回补先使用自由现金和订单预占；强制回补可显式允许无担保 `DEBT` 补足现金缺口。
//! 债务金额进入同一平衡交易，调用方仍负责合同、批次和账本的事务发布。
//!
//! 最近修改：2026-12-08 05:55:06 +08:00

use std::collections::BTreeMap;
use std::error::Error;
use std::fmt::{Display, Formatter};

use sxb_ledger::{
    AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_risk::{StockBorrowContractStatusV1, StockBorrowContractV1};
use sxb_types::{DomainError, Money, Price, Quantity, RateBps};

/// 空头成交计划构造或校验失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ShortTradeErrorCode {
    /// 标识符为空、过长或包含不可见 ASCII。
    InvalidIdentifier,
    /// tick、数量、金额或费用无效。
    InvalidInput,
    /// 借券合同账户、标的、状态或数量与成交不一致。
    BorrowContractMismatch,
    /// 回补数量超过空头批次剩余数量。
    InsufficientShortQuantity,
    /// `CASH_FREE` 不足以支付回补亏损和费用。
    InsufficientCash,
    /// 受检整数或定点运算溢出。
    Overflow,
    /// 账本交易构造失败。
    Ledger,
    /// 内部金额恒等式没有闭合。
    ContractMismatch,
}

/// 空头开仓手续费在成交时的资金来源。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ShortOpenFeeSourceV1 {
    /// 手续费直接从自由现金扣除。
    CashFree,
    /// 手续费已由订单提交阶段转入 `CASH_RESERVED_ORDER`，成交时释放该预占。
    OrderReservation,
}

/// 空头成交计划的稳定错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ShortTradeError {
    code: ShortTradeErrorCode,
    field: &'static str,
}

impl ShortTradeError {
    const fn new(code: ShortTradeErrorCode, field: &'static str) -> Self {
        Self { code, field }
    }

    const fn overflow(field: &'static str) -> Self {
        Self::new(ShortTradeErrorCode::Overflow, field)
    }

    /// 返回失败类别。
    #[must_use]
    pub const fn code(self) -> ShortTradeErrorCode {
        self.code
    }

    /// 返回失败字段。
    #[must_use]
    pub const fn field(self) -> &'static str {
        self.field
    }
}

impl Display for ShortTradeError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:?} failure at {}", self.code, self.field)
    }
}

impl Error for ShortTradeError {}

impl From<DomainError> for ShortTradeError {
    fn from(failure: DomainError) -> Self {
        match failure {
            DomainError::OutOfRange { field } => {
                Self::new(ShortTradeErrorCode::InvalidInput, field)
            }
            DomainError::Overflow { operation } => {
                Self::new(ShortTradeErrorCode::Overflow, operation)
            }
        }
    }
}

/// 不可变空头持仓批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ShortPositionLotV1 {
    lot_id: String,
    account_id: String,
    instrument_id: String,
    borrow_id: String,
    quantity: Quantity,
    opened_tick: u64,
    entry_price: Price,
    collateral: Money,
    source_fill_id: String,
}

impl ShortPositionLotV1 {
    /// 创建一份与借券合同和开仓成交绑定的空头批次。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        lot_id: String,
        account_id: String,
        instrument_id: String,
        borrow_id: String,
        quantity: Quantity,
        opened_tick: u64,
        entry_price: Price,
        collateral: Money,
        source_fill_id: String,
    ) -> Result<Self, ShortTradeError> {
        if quantity.units() <= 0 || collateral.minor_units() <= 0 {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::InvalidInput,
                "shortPositionLot",
            ));
        }
        let expected = notional(entry_price, quantity)?;
        if expected != collateral {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::ContractMismatch,
                "shortPositionLot.collateral",
            ));
        }
        Ok(Self {
            lot_id: require_identifier(lot_id, "lotId", 128)?,
            account_id: require_identifier(account_id, "accountId", 64)?,
            instrument_id: require_identifier(instrument_id, "instrumentId", 128)?,
            borrow_id: require_identifier(borrow_id, "borrowId", 128)?,
            quantity,
            opened_tick,
            entry_price,
            collateral,
            source_fill_id: require_identifier(source_fill_id, "sourceFillId", 128)?,
        })
    }

    /// 返回批次身份。
    #[must_use]
    pub fn lot_id(&self) -> &str {
        &self.lot_id
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回借券合同身份。
    #[must_use]
    pub fn borrow_id(&self) -> &str {
        &self.borrow_id
    }

    /// 返回剩余空头数量。
    #[must_use]
    pub const fn quantity(&self) -> Quantity {
        self.quantity
    }

    /// 返回开仓 tick。
    #[must_use]
    pub const fn opened_tick(&self) -> u64 {
        self.opened_tick
    }

    /// 返回开仓成交价。
    #[must_use]
    pub const fn entry_price(&self) -> Price {
        self.entry_price
    }

    /// 返回仍受限于空头的现金担保。
    #[must_use]
    pub const fn collateral(&self) -> Money {
        self.collateral
    }

    /// 返回来源开仓成交身份。
    #[must_use]
    pub fn source_fill_id(&self) -> &str {
        &self.source_fill_id
    }

    /// 按公司目录股票主键映射重建空头批次，并保持数量、价格与担保不变。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
    ) -> Result<Self, ShortTradeError> {
        Self::new(
            self.lot_id.clone(),
            self.account_id.clone(),
            map_stock_instrument_id(&self.instrument_id, instrument_ids)?,
            self.borrow_id.clone(),
            self.quantity,
            self.opened_tick,
            self.entry_price,
            self.collateral,
            self.source_fill_id.clone(),
        )
    }
}

/// 空头开仓输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ShortOpenFillInputV1 {
    transaction_id: String,
    idempotency_key: String,
    account_id: String,
    instrument_id: String,
    borrow_id: String,
    fill_id: String,
    lot_id: String,
    tick: u64,
    quantity: Quantity,
    fill_price: Price,
    fee: Money,
    available_cash_free: Money,
    fee_source: ShortOpenFeeSourceV1,
    cash_reservation_release: Money,
}

impl ShortOpenFillInputV1 {
    /// 创建已校验开空成交输入。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        transaction_id: String,
        idempotency_key: String,
        account_id: String,
        instrument_id: String,
        borrow_id: String,
        fill_id: String,
        lot_id: String,
        tick: u64,
        quantity: Quantity,
        fill_price: Price,
        fee: Money,
        available_cash_free: Money,
    ) -> Result<Self, ShortTradeError> {
        if quantity.units() <= 0 || fee.is_negative() || available_cash_free.is_negative() {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::InvalidInput,
                "shortOpenFill",
            ));
        }
        Ok(Self {
            transaction_id: require_identifier(transaction_id, "transactionId", 128)?,
            idempotency_key: require_identifier(idempotency_key, "idempotencyKey", 256)?,
            account_id: require_identifier(account_id, "accountId", 64)?,
            instrument_id: require_identifier(instrument_id, "instrumentId", 128)?,
            borrow_id: require_identifier(borrow_id, "borrowId", 128)?,
            fill_id: require_identifier(fill_id, "fillId", 128)?,
            lot_id: require_identifier(lot_id, "lotId", 128)?,
            tick,
            quantity,
            fill_price,
            fee,
            available_cash_free,
            fee_source: ShortOpenFeeSourceV1::CashFree,
            cash_reservation_release: Money::zero(),
        })
    }

    /// 标记整笔订单现金预占由成交释放，其中手续费计入费用、其余回到自由现金。
    #[must_use]
    pub const fn with_order_reservation(mut self, total_reservation: Money) -> Self {
        self.fee_source = ShortOpenFeeSourceV1::OrderReservation;
        self.cash_reservation_release = total_reservation;
        self
    }

    const fn with_fee_source(
        mut self,
        source: ShortOpenFeeSourceV1,
        cash_reservation_release: Money,
    ) -> Self {
        self.fee_source = source;
        self.cash_reservation_release = cash_reservation_release;
        self
    }
}

/// 空头开仓的账本交易和批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ShortOpenFillPlanV1 {
    transaction: LedgerTransaction,
    lot: ShortPositionLotV1,
    restricted_cash_increase: Money,
    fee: Money,
    short_liability: Money,
    fee_source: ShortOpenFeeSourceV1,
    cash_reservation_release: Money,
}

impl ShortOpenFillPlanV1 {
    /// 从已持久化部件重建开仓计划，并重新验证账本、批次和成交证据的闭包。
    ///
    /// 该入口只供严格快照解码使用。调用方不能绕过借券合同、成交金额和账本交易校验，也不能用
    /// 重建结果替换已提交账本。
    pub(crate) fn from_snapshot_parts(
        transaction: LedgerTransaction,
        lot: ShortPositionLotV1,
        restricted_cash_increase: Money,
        fee: Money,
        short_liability: Money,
        fee_source: ShortOpenFeeSourceV1,
        cash_reservation_release: Money,
    ) -> Result<Self, ShortTradeError> {
        let opened_tick = i64::try_from(lot.opened_tick)
            .map_err(|_| ShortTradeError::overflow("shortOpenSnapshot.openedTick"))?;
        let borrow = StockBorrowContractV1::new(
            lot.borrow_id.clone(),
            lot.account_id.clone(),
            lot.instrument_id.clone(),
            "snapshot-lender".to_owned(),
            lot.quantity,
            RateBps::from_minor_units(0)
                .map_err(|_| ShortTradeError::new(ShortTradeErrorCode::InvalidInput, "feeRate"))?,
            opened_tick,
            opened_tick,
        )
        .map_err(|_| {
            ShortTradeError::new(
                ShortTradeErrorCode::BorrowContractMismatch,
                "shortOpenSnapshot.borrow",
            )
        })?;
        let fill_id = transaction.source_event_id().ok_or_else(|| {
            ShortTradeError::new(
                ShortTradeErrorCode::BorrowContractMismatch,
                "shortOpenSnapshot.sourceEventId",
            )
        })?;
        let available_cash = if fee.minor_units() > 0 {
            fee
        } else {
            Money::zero()
        };
        let input = ShortOpenFillInputV1::new(
            transaction.transaction_id().to_owned(),
            transaction.idempotency_key().to_owned(),
            lot.account_id.clone(),
            lot.instrument_id.clone(),
            lot.borrow_id.clone(),
            fill_id.to_owned(),
            lot.lot_id.clone(),
            transaction.tick(),
            lot.quantity,
            lot.entry_price,
            fee,
            available_cash,
        )?
        .with_fee_source(fee_source, cash_reservation_release);
        let expected = Self::create(input, &borrow)?;
        let plan = Self {
            transaction,
            lot,
            restricted_cash_increase,
            fee,
            short_liability,
            fee_source,
            cash_reservation_release,
        };
        if expected != plan {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::ContractMismatch,
                "shortOpenSnapshot",
            ));
        }
        Ok(plan)
    }

    /// 从有效借券合同和成交输入构造开空计划。
    pub fn create(
        input: ShortOpenFillInputV1,
        borrow: &StockBorrowContractV1,
    ) -> Result<Self, ShortTradeError> {
        if borrow.account_id() != input.account_id
            || borrow.instrument_id() != input.instrument_id
            || borrow.borrow_id() != input.borrow_id
        {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::BorrowContractMismatch,
                "borrow.identity",
            ));
        }
        if borrow.status() != StockBorrowContractStatusV1::Active
            || borrow.remaining_quantity() != input.quantity
        {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::BorrowContractMismatch,
                "borrow.quantityOrStatus",
            ));
        }
        if input.tick
            < u64::try_from(borrow.opened_tick())
                .map_err(|_| ShortTradeError::overflow("shortOpen.borrowOpenedTick"))?
        {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::BorrowContractMismatch,
                "shortOpenFill.tick",
            ));
        }
        let gross = notional(input.fill_price, input.quantity)?;
        match input.fee_source {
            ShortOpenFeeSourceV1::CashFree => {
                if input.available_cash_free.minor_units() < input.fee.minor_units() {
                    return Err(ShortTradeError::new(
                        ShortTradeErrorCode::InsufficientCash,
                        "shortOpenFill.availableCashFree",
                    ));
                }
                if input.cash_reservation_release.minor_units() != 0 {
                    return Err(ShortTradeError::new(
                        ShortTradeErrorCode::InvalidInput,
                        "shortOpenFill.cashReservationRelease",
                    ));
                }
            }
            ShortOpenFeeSourceV1::OrderReservation => {
                let reservation_shortfall = if input.fee > input.cash_reservation_release {
                    input
                        .fee
                        .checked_sub(input.cash_reservation_release)
                        .map_err(|_| ShortTradeError::overflow("shortOpenFill.feeShortfall"))?
                } else {
                    Money::zero()
                };
                if reservation_shortfall > input.available_cash_free {
                    return Err(ShortTradeError::new(
                        ShortTradeErrorCode::InsufficientCash,
                        "shortOpenFill.availableCashFree",
                    ));
                }
            }
        }
        let restricted_cash_increase = gross;
        let quantity = input.quantity.units();
        let mut postings = Vec::with_capacity(3);
        postings.push(map_ledger(LedgerPosting::debit_posting(
            AccountCode::CashRestrictedShort,
            restricted_cash_increase,
        ))?);
        if input.fee.minor_units() > 0 {
            postings.push(map_ledger(LedgerPosting::debit_posting(
                AccountCode::FeeExpense,
                input.fee,
            ))?);
        }
        match input.fee_source {
            ShortOpenFeeSourceV1::CashFree => {
                if input.fee.minor_units() > 0 {
                    postings.push(map_ledger(LedgerPosting::credit_posting(
                        AccountCode::CashFree,
                        input.fee,
                    ))?);
                }
            }
            ShortOpenFeeSourceV1::OrderReservation => {
                if input.cash_reservation_release.minor_units() > 0 {
                    postings.push(map_ledger(LedgerPosting::credit_posting(
                        AccountCode::CashReservedOrder,
                        input.cash_reservation_release,
                    ))?);
                }
                if input.fee > input.cash_reservation_release {
                    let reservation_shortfall = input
                        .fee
                        .checked_sub(input.cash_reservation_release)
                        .map_err(|_| ShortTradeError::overflow("shortOpenFill.feeShortfall"))?;
                    postings.push(map_ledger(LedgerPosting::credit_posting(
                        AccountCode::CashFree,
                        reservation_shortfall,
                    ))?);
                } else {
                    let unused_buffer = input
                        .cash_reservation_release
                        .checked_sub(input.fee)
                        .map_err(|_| {
                            ShortTradeError::overflow("shortOpenFill.unusedReservation")
                        })?;
                    if unused_buffer.minor_units() > 0 {
                        postings.push(map_ledger(LedgerPosting::debit_posting(
                            AccountCode::CashFree,
                            unused_buffer,
                        ))?);
                    }
                }
            }
        }
        postings.push(map_ledger(LedgerPosting::new(
            AccountCode::ShortPosition,
            Money::zero(),
            gross,
            Some(input.instrument_id.clone()),
            Some(quantity),
            None,
            None,
            Some("trade.short.open".to_owned()),
        ))?);
        let transaction = map_ledger(LedgerTransaction::new(
            input.transaction_id.clone(),
            input.account_id.clone(),
            input.idempotency_key.clone(),
            input.tick,
            LedgerTransactionKind::TradeSettlement,
            LedgerStatus::Committed,
            Some(input.fill_id.clone()),
            Some(format!("sector_bourse.short-open/{}", input.fill_id)),
            None,
            None,
            postings,
        ))?;
        let lot = ShortPositionLotV1::new(
            input.lot_id,
            input.account_id,
            input.instrument_id,
            input.borrow_id,
            input.quantity,
            input.tick,
            input.fill_price,
            gross,
            input.fill_id,
        )?;
        Ok(Self {
            transaction,
            lot,
            restricted_cash_increase,
            fee: input.fee,
            short_liability: gross,
            fee_source: input.fee_source,
            cash_reservation_release: input.cash_reservation_release,
        })
    }

    /// 返回开空账本交易。
    #[must_use]
    pub const fn transaction(&self) -> &LedgerTransaction {
        &self.transaction
    }

    /// 返回新空头批次。
    #[must_use]
    pub const fn lot(&self) -> &ShortPositionLotV1 {
        &self.lot
    }

    /// 返回受限空头现金增加额。
    #[must_use]
    pub const fn restricted_cash_increase(&self) -> Money {
        self.restricted_cash_increase
    }

    /// 返回成交费用。
    #[must_use]
    pub const fn fee(&self) -> Money {
        self.fee
    }

    /// 返回空头负债名义。
    #[must_use]
    pub const fn short_liability(&self) -> Money {
        self.short_liability
    }

    /// 返回成交手续费的资金来源。
    #[must_use]
    pub const fn fee_source(&self) -> ShortOpenFeeSourceV1 {
        self.fee_source
    }

    /// 返回成交时释放的整笔订单现金预占。
    #[must_use]
    pub const fn cash_reservation_release(&self) -> Money {
        self.cash_reservation_release
    }

    /// 按公司目录映射重建开仓计划的账本交易与批次，并重新验证开仓闭包。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
        termination_batch_identity_hashes: &BTreeMap<String, String>,
    ) -> Result<Self, ShortTradeError> {
        let transaction = map_ledger(
            self.transaction
                .rekey_company_catalog(instrument_ids, termination_batch_identity_hashes),
        )?;
        let lot = self.lot.rekey_company_catalog(instrument_ids)?;
        Self::from_snapshot_parts(
            transaction,
            lot,
            self.restricted_cash_increase,
            self.fee,
            self.short_liability,
            self.fee_source,
            self.cash_reservation_release,
        )
    }
}

/// 空头回补输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ShortCoverFillInputV1 {
    transaction_id: String,
    idempotency_key: String,
    fill_id: String,
    tick: u64,
    quantity: Quantity,
    fill_price: Price,
    fee: Money,
    available_cash_free: Money,
    cash_reservation_release: Money,
    loan_financing: Money,
    debt_financing: Money,
}

impl ShortCoverFillInputV1 {
    /// 创建已校验回补输入。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        transaction_id: String,
        idempotency_key: String,
        fill_id: String,
        tick: u64,
        quantity: Quantity,
        fill_price: Price,
        fee: Money,
        available_cash_free: Money,
    ) -> Result<Self, ShortTradeError> {
        if quantity.units() <= 0 || fee.is_negative() || available_cash_free.is_negative() {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::InvalidInput,
                "shortCoverFill",
            ));
        }
        Ok(Self {
            transaction_id: require_identifier(transaction_id, "transactionId", 128)?,
            idempotency_key: require_identifier(idempotency_key, "idempotencyKey", 256)?,
            fill_id: require_identifier(fill_id, "fillId", 128)?,
            tick,
            quantity,
            fill_price,
            fee,
            available_cash_free,
            cash_reservation_release: Money::zero(),
            loan_financing: Money::zero(),
            debt_financing: Money::zero(),
        })
    }

    /// 标记回补订单已持有现金预占，成交时先释放整笔预占再应用回补盈亏。
    #[must_use]
    pub const fn with_order_reservation(mut self, total_reservation: Money) -> Self {
        self.cash_reservation_release = total_reservation;
        self
    }

    /// 允许现金不足时优先使用认证融资容量。
    #[must_use]
    pub const fn with_loan_financing(mut self, maximum_loan: Money) -> Self {
        self.loan_financing = maximum_loan;
        self
    }

    /// 允许强制回补在现金和订单预占不足时使用无担保债务补足缺口。
    #[must_use]
    pub const fn with_debt_financing(mut self, maximum_debt: Money) -> Self {
        self.debt_financing = maximum_debt;
        self
    }
}

/// 空头回补的账本交易和剩余批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ShortCoverFillPlanV1 {
    transaction: LedgerTransaction,
    source_lot_id: String,
    source_quantity: Quantity,
    source_collateral: Money,
    source_account_id: String,
    source_instrument_id: String,
    source_borrow_id: String,
    source_opened_tick: u64,
    source_fill_id: String,
    remaining_lot: Option<ShortPositionLotV1>,
    realized_pnl: Money,
    cash_free_delta: Money,
    restricted_cash_release: Money,
    fee: Money,
    cash_reservation_release: Money,
    loan_financed: Money,
    debt_financed: Money,
}

impl ShortCoverFillPlanV1 {
    /// 从已持久化部件重建回补计划，并重新验证批次、受限现金和回补交易。
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn from_snapshot_parts(
        transaction: LedgerTransaction,
        source_lot: ShortPositionLotV1,
        remaining_lot: Option<ShortPositionLotV1>,
        realized_pnl: Money,
        cash_free_delta: Money,
        restricted_cash_release: Money,
        fee: Money,
        cash_reservation_release: Money,
    ) -> Result<Self, ShortTradeError> {
        let covered_units = source_lot
            .quantity
            .units()
            .checked_sub(remaining_lot.as_ref().map_or(0, |lot| lot.quantity.units()))
            .ok_or_else(|| ShortTradeError::overflow("shortCoverSnapshot.quantity"))?;
        if covered_units <= 0 {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::InvalidInput,
                "shortCoverSnapshot.quantity",
            ));
        }
        let cover_quantity = Quantity::from_units(covered_units)?;
        let cover_notional = restricted_cash_release
            .checked_sub(realized_pnl)
            .map_err(|_| ShortTradeError::overflow("shortCoverSnapshot.coverNotional"))?;
        let cover_minor = cover_notional.minor_units();
        let remainder = cover_minor
            .checked_rem(covered_units)
            .ok_or_else(|| ShortTradeError::overflow("shortCoverSnapshot.remainder"))?;
        if cover_minor <= 0 || remainder != 0 {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::ContractMismatch,
                "shortCoverSnapshot.fillPrice",
            ));
        }
        let fill_price = Price::from_raw(
            cover_minor
                .checked_div(covered_units)
                .ok_or_else(|| ShortTradeError::overflow("shortCoverSnapshot.fillPrice"))?,
        )?;
        let fill_id = transaction.source_event_id().ok_or_else(|| {
            ShortTradeError::new(
                ShortTradeErrorCode::BorrowContractMismatch,
                "shortCoverSnapshot.sourceEventId",
            )
        })?;
        let mut cash_free_net = 0i64;
        let mut loan_financed = 0i64;
        let mut debt_financed = 0i64;
        for posting in transaction.postings() {
            let net = posting
                .debit_amount()
                .minor_units()
                .checked_sub(posting.credit_amount().minor_units())
                .ok_or_else(|| ShortTradeError::overflow("shortCoverSnapshot.cashFree"))?;
            if posting.account_code() == AccountCode::CashFree {
                cash_free_net = cash_free_net
                    .checked_add(net)
                    .ok_or_else(|| ShortTradeError::overflow("shortCoverSnapshot.cashFree"))?;
            }
            if posting.account_code() == AccountCode::Debt {
                debt_financed = debt_financed
                    .checked_sub(net)
                    .ok_or_else(|| ShortTradeError::overflow("shortCoverSnapshot.debt"))?;
            }
            if posting.account_code() == AccountCode::MarginLoan {
                loan_financed = loan_financed
                    .checked_sub(net)
                    .ok_or_else(|| ShortTradeError::overflow("shortCoverSnapshot.loan"))?;
            }
        }
        if loan_financed < 0 {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::ContractMismatch,
                "shortCoverSnapshot.loan",
            ));
        }
        if debt_financed < 0 {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::ContractMismatch,
                "shortCoverSnapshot.debt",
            ));
        }
        let available_cash = if cash_free_net < 0 {
            Money::from_minor_units(
                cash_free_net
                    .checked_neg()
                    .ok_or_else(|| ShortTradeError::overflow("shortCoverSnapshot.cashRequired"))?,
            )
        } else {
            Money::zero()
        };
        let input = ShortCoverFillInputV1::new(
            transaction.transaction_id().to_owned(),
            transaction.idempotency_key().to_owned(),
            fill_id.to_owned(),
            transaction.tick(),
            cover_quantity,
            fill_price,
            fee,
            available_cash,
        )?
        .with_order_reservation(cash_reservation_release)
        .with_loan_financing(Money::from_minor_units(loan_financed))
        .with_debt_financing(Money::from_minor_units(debt_financed));
        let expected = Self::create(input, &source_lot)?;
        let plan = Self {
            transaction,
            source_lot_id: source_lot.lot_id.clone(),
            source_quantity: source_lot.quantity,
            source_collateral: source_lot.collateral,
            source_account_id: source_lot.account_id.clone(),
            source_instrument_id: source_lot.instrument_id.clone(),
            source_borrow_id: source_lot.borrow_id.clone(),
            source_opened_tick: source_lot.opened_tick,
            source_fill_id: source_lot.source_fill_id.clone(),
            remaining_lot,
            realized_pnl,
            cash_free_delta,
            restricted_cash_release,
            fee,
            cash_reservation_release,
            loan_financed: Money::from_minor_units(loan_financed),
            debt_financed: Money::from_minor_units(debt_financed),
        };
        if expected != plan {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::ContractMismatch,
                "shortCoverSnapshot",
            ));
        }
        Ok(plan)
    }

    /// 从空头批次和回补输入构造平空计划。
    pub fn create(
        input: ShortCoverFillInputV1,
        lot: &ShortPositionLotV1,
    ) -> Result<Self, ShortTradeError> {
        if input.quantity.units() > lot.quantity.units() {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::InsufficientShortQuantity,
                "shortCoverFill.quantity",
            ));
        }
        if input.tick < lot.opened_tick {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::InvalidInput,
                "shortCoverFill.tick",
            ));
        }
        let restricted_cash_release = notional(lot.entry_price, input.quantity)?;
        let cover_notional = notional(input.fill_price, input.quantity)?;
        let realized_pnl = restricted_cash_release
            .checked_sub(cover_notional)
            .map_err(|_| ShortTradeError::overflow("shortCover.realizedPnl"))?;
        let cash_free_delta = realized_pnl
            .checked_sub(input.fee)
            .map_err(|_| ShortTradeError::overflow("shortCover.cashFreeDelta"))?;
        if input.debt_financing.is_negative() {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::InvalidInput,
                "shortCoverFill.debtFinancing",
            ));
        }
        if input.loan_financing.is_negative() {
            return Err(ShortTradeError::new(
                ShortTradeErrorCode::InvalidInput,
                "shortCoverFill.loanFinancing",
            ));
        }
        let effective_cash_free_delta = cash_free_delta
            .checked_add(input.cash_reservation_release)
            .map_err(|_| ShortTradeError::overflow("shortCover.effectiveCashFreeDelta"))?;
        let mut loan_financed = Money::zero();
        let mut debt_financed = Money::zero();
        if effective_cash_free_delta.is_negative() {
            let required = effective_cash_free_delta
                .minor_units()
                .checked_neg()
                .ok_or_else(|| ShortTradeError::overflow("shortCover.cashRequired"))?;
            let available = input
                .available_cash_free
                .checked_add(input.cash_reservation_release)
                .map_err(|_| ShortTradeError::overflow("shortCover.availableCash"))?;
            if available.minor_units() < required {
                let shortage = required
                    .checked_sub(available.minor_units())
                    .ok_or_else(|| ShortTradeError::overflow("shortCover.debtFinancing"))?;
                if shortage > input.debt_financing.minor_units() {
                    return Err(ShortTradeError::new(
                        ShortTradeErrorCode::InsufficientCash,
                        "shortCoverFill.availableCashFree",
                    ));
                }
                let loan_units = shortage.min(input.loan_financing.minor_units());
                loan_financed = Money::from_minor_units(loan_units);
                debt_financed = Money::from_minor_units(
                    shortage
                        .checked_sub(loan_units)
                        .ok_or_else(|| ShortTradeError::overflow("shortCover.debtFinancing"))?,
                );
            }
        }
        let quantity = input.quantity.units();
        let mut postings = Vec::with_capacity(6);
        postings.push(map_ledger(LedgerPosting::new(
            AccountCode::ShortPosition,
            restricted_cash_release,
            Money::zero(),
            Some(lot.instrument_id.clone()),
            Some(quantity),
            None,
            None,
            Some("trade.short.cover".to_owned()),
        ))?);
        postings.push(map_ledger(LedgerPosting::credit_posting(
            AccountCode::CashRestrictedShort,
            restricted_cash_release,
        ))?);
        if realized_pnl.minor_units() > 0 {
            postings.push(map_ledger(LedgerPosting::credit_posting(
                AccountCode::RealizedPnl,
                realized_pnl,
            ))?);
        } else if realized_pnl.minor_units() < 0 {
            postings.push(map_ledger(LedgerPosting::debit_posting(
                AccountCode::RealizedPnl,
                Money::from_minor_units(
                    realized_pnl
                        .minor_units()
                        .checked_neg()
                        .ok_or_else(|| ShortTradeError::overflow("shortCover.loss"))?,
                ),
            ))?);
        }
        if input.fee.minor_units() > 0 {
            postings.push(map_ledger(LedgerPosting::debit_posting(
                AccountCode::FeeExpense,
                input.fee,
            ))?);
        }
        if input.cash_reservation_release.minor_units() > 0 {
            postings.push(map_ledger(LedgerPosting::credit_posting(
                AccountCode::CashReservedOrder,
                input.cash_reservation_release,
            ))?);
        }
        if effective_cash_free_delta.minor_units() > 0 {
            postings.push(map_ledger(LedgerPosting::debit_posting(
                AccountCode::CashFree,
                effective_cash_free_delta,
            ))?);
        } else if effective_cash_free_delta.minor_units() < 0 {
            let required = effective_cash_free_delta
                .minor_units()
                .checked_neg()
                .ok_or_else(|| ShortTradeError::overflow("shortCover.cashDecrease"))?;
            let cash_free_debit =
                if loan_financed.minor_units() > 0 || debt_financed.minor_units() > 0 {
                    input.available_cash_free.minor_units()
                } else {
                    required
                };
            if cash_free_debit > 0 {
                postings.push(map_ledger(LedgerPosting::credit_posting(
                    AccountCode::CashFree,
                    Money::from_minor_units(cash_free_debit),
                ))?);
            }
            if loan_financed.minor_units() > 0 {
                postings.push(map_ledger(LedgerPosting::credit_posting(
                    AccountCode::MarginLoan,
                    loan_financed,
                ))?);
            }
            if debt_financed.minor_units() > 0 {
                postings.push(map_ledger(LedgerPosting::credit_posting(
                    AccountCode::Debt,
                    debt_financed,
                ))?);
            }
        }
        let transaction = map_ledger(LedgerTransaction::new(
            input.transaction_id,
            lot.account_id.clone(),
            input.idempotency_key,
            input.tick,
            LedgerTransactionKind::TradeSettlement,
            LedgerStatus::Committed,
            Some(input.fill_id.clone()),
            Some(format!("sector_bourse.short-cover/{}", input.fill_id)),
            None,
            None,
            postings,
        ))?;
        let remaining_units = lot
            .quantity
            .units()
            .checked_sub(input.quantity.units())
            .ok_or_else(|| ShortTradeError::overflow("shortCover.remainingQuantity"))?;
        let remaining_lot = if remaining_units == 0 {
            None
        } else {
            let remaining_collateral = lot
                .collateral
                .checked_sub(restricted_cash_release)
                .map_err(|_| ShortTradeError::overflow("shortCover.remainingCollateral"))?;
            Some(ShortPositionLotV1::new(
                lot.lot_id.clone(),
                lot.account_id.clone(),
                lot.instrument_id.clone(),
                lot.borrow_id.clone(),
                Quantity::from_units(remaining_units)?,
                lot.opened_tick,
                lot.entry_price,
                remaining_collateral,
                lot.source_fill_id.clone(),
            )?)
        };
        Ok(Self {
            transaction,
            source_lot_id: lot.lot_id.clone(),
            source_quantity: lot.quantity,
            source_collateral: lot.collateral,
            source_account_id: lot.account_id.clone(),
            source_instrument_id: lot.instrument_id.clone(),
            source_borrow_id: lot.borrow_id.clone(),
            source_opened_tick: lot.opened_tick,
            source_fill_id: lot.source_fill_id.clone(),
            remaining_lot,
            realized_pnl,
            cash_free_delta,
            restricted_cash_release,
            fee: input.fee,
            cash_reservation_release: input.cash_reservation_release,
            loan_financed,
            debt_financed,
        })
    }

    /// 返回回补账本交易。
    #[must_use]
    pub const fn transaction(&self) -> &LedgerTransaction {
        &self.transaction
    }

    /// 返回被回补的空头批次身份。
    #[must_use]
    pub fn source_lot_id(&self) -> &str {
        &self.source_lot_id
    }

    /// 返回回补前空头数量。
    #[must_use]
    pub const fn source_quantity(&self) -> Quantity {
        self.source_quantity
    }

    /// 返回回补前受限现金担保。
    #[must_use]
    pub const fn source_collateral(&self) -> Money {
        self.source_collateral
    }

    /// 返回账户身份。
    #[must_use]
    pub fn source_account_id(&self) -> &str {
        &self.source_account_id
    }

    /// 返回标的身份。
    #[must_use]
    pub fn source_instrument_id(&self) -> &str {
        &self.source_instrument_id
    }

    /// 返回借券合同身份。
    #[must_use]
    pub fn source_borrow_id(&self) -> &str {
        &self.source_borrow_id
    }

    /// 返回原空头批次开仓 tick。
    #[must_use]
    pub const fn source_opened_tick(&self) -> u64 {
        self.source_opened_tick
    }

    /// 返回原空头批次来源成交身份。
    #[must_use]
    pub fn source_fill_id(&self) -> &str {
        &self.source_fill_id
    }

    /// 返回部分回补后的剩余批次。
    #[must_use]
    pub const fn remaining_lot(&self) -> Option<&ShortPositionLotV1> {
        self.remaining_lot.as_ref()
    }

    /// 返回已实现盈亏。
    #[must_use]
    pub const fn realized_pnl(&self) -> Money {
        self.realized_pnl
    }

    /// 返回 `CASH_FREE` 的有符号变化，正数为增加。
    #[must_use]
    pub const fn cash_free_delta(&self) -> Money {
        self.cash_free_delta
    }

    /// 返回释放的受限空头现金。
    #[must_use]
    pub const fn restricted_cash_release(&self) -> Money {
        self.restricted_cash_release
    }

    /// 返回回补费用。
    #[must_use]
    pub const fn fee(&self) -> Money {
        self.fee
    }

    /// 返回回补成交时释放的整笔订单现金预占。
    #[must_use]
    pub const fn cash_reservation_release(&self) -> Money {
        self.cash_reservation_release
    }

    /// 返回本次回补通过认证融资补足的金额。
    #[must_use]
    pub const fn loan_financed(&self) -> Money {
        self.loan_financed
    }

    /// 返回本次回补通过无担保债务补足的金额。
    #[must_use]
    pub const fn debt_financed(&self) -> Money {
        self.debt_financed
    }

    /// 按公司目录映射重建回补计划的账本交易、来源标的和剩余批次。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
        termination_batch_identity_hashes: &BTreeMap<String, String>,
    ) -> Result<Self, ShortTradeError> {
        let transaction = map_ledger(
            self.transaction
                .rekey_company_catalog(instrument_ids, termination_batch_identity_hashes),
        )?;
        let source_instrument_id =
            map_stock_instrument_id(&self.source_instrument_id, instrument_ids)?;
        let remaining_lot = self
            .remaining_lot
            .as_ref()
            .map(|lot| lot.rekey_company_catalog(instrument_ids))
            .transpose()?;
        Ok(Self {
            transaction,
            source_lot_id: self.source_lot_id.clone(),
            source_quantity: self.source_quantity,
            source_collateral: self.source_collateral,
            source_account_id: self.source_account_id.clone(),
            source_instrument_id,
            source_borrow_id: self.source_borrow_id.clone(),
            source_opened_tick: self.source_opened_tick,
            source_fill_id: self.source_fill_id.clone(),
            remaining_lot,
            realized_pnl: self.realized_pnl,
            cash_free_delta: self.cash_free_delta,
            restricted_cash_release: self.restricted_cash_release,
            fee: self.fee,
            cash_reservation_release: self.cash_reservation_release,
            loan_financed: self.loan_financed,
            debt_financed: self.debt_financed,
        })
    }
}

fn notional(price: Price, quantity: Quantity) -> Result<Money, ShortTradeError> {
    let minor_units = price
        .raw()
        .checked_mul(quantity.units())
        .ok_or_else(|| ShortTradeError::overflow("shortTrade.notional"))?;
    Ok(Money::from_minor_units(minor_units))
}

fn map_ledger<T>(result: Result<T, sxb_ledger::LedgerError>) -> Result<T, ShortTradeError> {
    result.map_err(|_| ShortTradeError::new(ShortTradeErrorCode::Ledger, "ledger"))
}

fn map_stock_instrument_id(
    legacy: &str,
    instrument_ids: &BTreeMap<String, String>,
) -> Result<String, ShortTradeError> {
    if !legacy.starts_with("equity:") && !legacy.starts_with("eq.") {
        return Ok(legacy.to_owned());
    }
    instrument_ids.get(legacy).cloned().ok_or_else(|| {
        ShortTradeError::new(
            ShortTradeErrorCode::InvalidIdentifier,
            "shortTrade.instrumentId",
        )
    })
}

fn require_identifier(
    value: String,
    field: &'static str,
    maximum_length: usize,
) -> Result<String, ShortTradeError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(ShortTradeError::new(
            ShortTradeErrorCode::InvalidIdentifier,
            field,
        ));
    }
    Ok(value)
}
