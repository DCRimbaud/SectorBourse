//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/margin_short_dividend_oracle.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   独立重算保证金、空头、借券、强平、分红任务和钱包副作用守恒，对照生产 live runtime 与
//!   `WalletEffectSpineV1` 的候选状态检查跨 owner 闭包、幂等及逐命令转换。
//!
//! 边界与不变量：
//!   oracle 只读提交前/后状态，不调用状态机的转换函数或 runtime 校验入口；账本借贷、现金/预占、
//!   多头批次、空头担保、借券池供给、合同费用、保证金容量、风险方程和月度分红金额均在本模块
//!   独立重算，钱包动作日志由独立状态机重放后与生产 spine 观测逐字段比较；自动月报域 claim
//!   与生产钱包短事务 trace/status 也独立核对，避免重复宿主写入和事实漂移。
//!
//! 失败语义：
//!   任一身份重复、金额/供给/预占不闭合、风险方程偏差、分红重复应用、钱包动作状态漂移或命令
//!   改变不应改变的区域时返回稳定 `OracleViolation`，外层事务必须丢弃候选状态。
//!
//! 线程与生命周期：
//!   无状态纯计算对象；所有数据来自显式状态引用，不读取文件、系统时间、随机源或游戏对象。
//!
//! 已知风险：
//!   `sxb-risk` 风险快照由生产投影提供，oracle 独立核对输入余额、逐持仓名义、保证金分项及
//!   全部聚合方程，但不复制风险策略阈值分类实现；错误分类仍需共享 `sxb-risk` 契约测试覆盖。
//!
//! 最近修改：2026-12-23 05:51:37 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::collections::{BTreeMap, BTreeSet};

use crate::margin_short_dividend::{
    DividendJobRecordV1, DividendJobSpecV1, FinancingCommandV1, FinancingDomainState,
    WalletEffectJobObservationV1, WalletShortTraceActionV1,
};
use crate::oracle::{IndependentOracle, OracleContext, OracleViolation};
use crate::wallet_effect::{
    WalletEffectCommitModeV1, WalletEffectCrashRecordV1, WalletEffectFaultPointV1,
    WalletEffectSimulationCommandV1,
};
use sxb_application::{
    LiveCashStockSnapshotV1, LiveMarketStateV1, WalletEffectCallbackOutcomeV1,
    WalletEffectCallbackV1, WalletEffectDirectionV1, WalletEffectKindV1, WalletEffectStateV1,
    WalletShortTransactionStatusKindV1, WALLET_EFFECT_POSTING_DOMAIN_V1,
};
use sxb_ledger::{AccountCode, LedgerStatus, LedgerTransaction, LedgerTransactionKind};
use sxb_orders::{OrderSide, OrderStatus, OrderType, ReservationKind, ReservationState};
use sxb_risk::{
    StockBorrowContractStatusV1, StockRiskPolicyV1, StockRiskResultV1, StockRiskSnapshotV1,
};
use sxb_types::{MarginLeverageV1, Money, Price};

const EXPECTED_DIVIDEND_YIELD_PPM: i64 = 1_000;
const EXPECTED_MONTHLY_DIVIDEND_POLICY: &str = "monthly-dividend-value-yield-v1";
const RATE_PPM_DENOMINATOR: i128 = 1_000_000;

/// 保证金、空头与分红独立守恒 oracle。
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct MarginShortDividendOracle;

impl MarginShortDividendOracle {
    /// 创建无状态 oracle。
    #[must_use]
    pub const fn new() -> Self {
        Self
    }

    /// 独立校验一份已提交融资/空头/分红状态的完整闭包。
    pub fn verify_committed_state(
        &self,
        state: &FinancingDomainState,
    ) -> Result<(), OracleViolation> {
        verify_state(state, true)
    }
}

impl IndependentOracle<FinancingDomainState, FinancingCommandV1> for MarginShortDividendOracle {
    fn verify_invariants(
        &self,
        context: &OracleContext,
        state: &FinancingDomainState,
    ) -> Result<(), OracleViolation> {
        if context.state_hash != state.domain_state_hash() {
            return Err(oracle_error(
                "financing_state_hash_mismatch",
                "oracle context hash differs from financing domain hash",
            ));
        }
        verify_state(state, false)
    }

    fn verify_transition(
        &self,
        context: &OracleContext,
        before: &FinancingDomainState,
        command: &FinancingCommandV1,
        after: &FinancingDomainState,
    ) -> Result<(), OracleViolation> {
        if context.step == 0 {
            return Err(oracle_error(
                "financing_step_invalid",
                "committed command step must be nonzero",
            ));
        }
        if context.state_hash != after.domain_state_hash() {
            return Err(oracle_error(
                "financing_candidate_hash_mismatch",
                "oracle context hash differs from candidate financing hash",
            ));
        }
        verify_transition_specific(before, command, after)
    }
}

struct LedgerAudit<'a> {
    transactions: BTreeMap<String, &'a LedgerTransaction>,
    balances: BTreeMap<(String, AccountCode), i128>,
    long_quantities: BTreeMap<(String, String), i128>,
    long_carrying: BTreeMap<(String, String), i128>,
    borrow_accruals_by_account: BTreeMap<String, i128>,
}

impl LedgerAudit<'_> {
    fn balance(&self, account_id: &str, code: AccountCode) -> i128 {
        self.balances
            .get(&(account_id.to_owned(), code))
            .copied()
            .unwrap_or(0)
    }

    fn credit_balance(&self, account_id: &str, code: AccountCode) -> Result<i128, OracleViolation> {
        self.balance(account_id, code)
            .checked_neg()
            .ok_or_else(|| oracle_error("financing_arithmetic_overflow", "credit balance overflow"))
    }
}

fn verify_state(
    state: &FinancingDomainState,
    verify_wallet_replay: bool,
) -> Result<(), OracleViolation> {
    let snapshot = state.snapshot();
    let market = state.market();
    let live_snapshot = state.runtime().capture_snapshot().map_err(|error| {
        oracle_error(
            "financing_runtime_snapshot_failed",
            format!("live runtime snapshot capture failed: {error}"),
        )
    })?;
    if &live_snapshot != snapshot {
        return Err(oracle_error(
            "financing_runtime_snapshot_mismatch",
            "cached financing snapshot differs from live runtime owner",
        ));
    }
    verify_snapshot_shape(snapshot, market)?;
    let ledger = audit_ledger(snapshot)?;
    verify_long_positions(snapshot, market, &ledger)?;
    let short_quantities = verify_borrow_and_short_closure(snapshot, market, &ledger)?;
    verify_orders_margin_and_submissions(snapshot, market, &ledger, &short_quantities)?;
    verify_fills_and_receipts(snapshot, market, &ledger)?;
    verify_liquidation_plans(snapshot, market)?;
    verify_risk(state, snapshot, market, &ledger)?;
    verify_dividend_jobs(state, verify_wallet_replay)?;
    verify_automatic_monthly_report_claims(state)?;
    verify_wallet_short_owner(state)
}

fn verify_snapshot_shape(
    snapshot: &LiveCashStockSnapshotV1,
    market: &LiveMarketStateV1,
) -> Result<(), OracleViolation> {
    if !is_sha256_hex(snapshot.state_hash()) || !is_sha256_hex(market.state_hash()) {
        return Err(oracle_error(
            "financing_snapshot_hash_invalid",
            "live runtime and market state hashes must be lower-case SHA-256",
        ));
    }
    market
        .validate()
        .map_err(|error| oracle_error("financing_market_owner_invalid", error.to_string()))?;
    if snapshot.account_ids().len() != 2 || market.clock().lanes().markets().len() != 2 {
        return Err(oracle_error(
            "financing_snapshot_shape_mismatch",
            "financing slice must keep two accounts and two instruments",
        ));
    }
    if market.clock().generation_id() != snapshot.generation_id() {
        return Err(oracle_error(
            "financing_market_generation_mismatch",
            "financing market generation differs from runtime snapshot",
        ));
    }
    for account_id in snapshot.account_ids() {
        if !crate::domain::DOMAIN_ACCOUNT_IDS.contains(&account_id.as_str()) {
            return Err(oracle_error(
                "financing_unknown_account",
                format!("account {account_id} is outside the financing registry"),
            ));
        }
    }
    for instrument_id in market.clock().lanes().markets().keys() {
        if !crate::domain::DOMAIN_INSTRUMENT_IDS.contains(&instrument_id.as_str()) {
            return Err(oracle_error(
                "financing_unknown_instrument",
                format!("instrument {instrument_id} is outside the financing registry"),
            ));
        }
    }
    if snapshot.margin_capacity().generation_id() != snapshot.generation_id() {
        return Err(oracle_error(
            "margin_capacity_generation_mismatch",
            "margin capacity registry generation differs from snapshot",
        ));
    }
    Ok(())
}

fn audit_ledger<'a>(
    snapshot: &'a LiveCashStockSnapshotV1,
) -> Result<LedgerAudit<'a>, OracleViolation> {
    let mut transactions = BTreeMap::new();
    let mut transaction_ids = BTreeSet::new();
    let mut idempotency_keys = BTreeSet::new();
    let mut balances = BTreeMap::<(String, AccountCode), i128>::new();
    let mut long_quantities = BTreeMap::<(String, String), i128>::new();
    let mut long_carrying = BTreeMap::<(String, String), i128>::new();
    let mut borrow_accruals_by_account = BTreeMap::<String, i128>::new();

    for (bucket_account, account_transactions) in snapshot.ledger().transactions_by_account() {
        if !snapshot.account_ids().contains(bucket_account) {
            return Err(oracle_error(
                "ledger_unknown_account",
                format!("ledger bucket {bucket_account} is outside the account registry"),
            ));
        }
        for transaction in account_transactions {
            if transaction.account_id() != bucket_account {
                return Err(oracle_error(
                    "ledger_account_bucket_mismatch",
                    format!(
                        "transaction {} is stored under {}",
                        transaction.transaction_id(),
                        bucket_account
                    ),
                ));
            }
            if transaction.status() != LedgerStatus::Committed {
                return Err(oracle_error(
                    "ledger_noncommitted_transaction",
                    format!(
                        "transaction {} is not committed",
                        transaction.transaction_id()
                    ),
                ));
            }
            if !transaction_ids.insert(transaction.transaction_id().to_owned()) {
                return Err(oracle_error(
                    "ledger_duplicate_transaction_id",
                    format!("duplicate transaction {}", transaction.transaction_id()),
                ));
            }
            if !idempotency_keys.insert(transaction.idempotency_key().to_owned()) {
                return Err(oracle_error(
                    "ledger_duplicate_idempotency_key",
                    format!(
                        "duplicate idempotency key {}",
                        transaction.idempotency_key()
                    ),
                ));
            }
            if transactions
                .insert(transaction.transaction_id().to_owned(), transaction)
                .is_some()
            {
                return Err(oracle_error(
                    "ledger_duplicate_transaction_id",
                    "transaction index insertion found a duplicate",
                ));
            }

            let mut debit_total = 0_i128;
            let mut credit_total = 0_i128;
            for posting in transaction.postings() {
                let debit = i128::from(posting.debit_amount().minor_units());
                let credit = i128::from(posting.credit_amount().minor_units());
                if debit < 0 || credit < 0 || (debit == 0) == (credit == 0) {
                    return Err(oracle_error(
                        "ledger_invalid_posting_side",
                        format!(
                            "transaction {} contains an invalid posting side",
                            transaction.transaction_id()
                        ),
                    ));
                }
                debit_total = debit_total.checked_add(debit).ok_or_else(|| {
                    oracle_error("ledger_arithmetic_overflow", "debit total overflow")
                })?;
                credit_total = credit_total.checked_add(credit).ok_or_else(|| {
                    oracle_error("ledger_arithmetic_overflow", "credit total overflow")
                })?;
                let net = debit.checked_sub(credit).ok_or_else(|| {
                    oracle_error("ledger_arithmetic_overflow", "posting net overflow")
                })?;
                let balance = balances
                    .entry((bucket_account.clone(), posting.account_code()))
                    .or_insert(0);
                *balance = balance.checked_add(net).ok_or_else(|| {
                    oracle_error("ledger_arithmetic_overflow", "account balance overflow")
                })?;

                if posting.account_code() == AccountCode::LongPosition {
                    let instrument_id = posting.instrument_id().ok_or_else(|| {
                        oracle_error(
                            "ledger_position_missing_instrument",
                            "long-position posting must carry an instrument",
                        )
                    })?;
                    let quantity = i128::from(posting.quantity().ok_or_else(|| {
                        oracle_error(
                            "ledger_position_missing_quantity",
                            "long-position posting must carry a quantity",
                        )
                    })?);
                    if quantity <= 0 {
                        return Err(oracle_error(
                            "ledger_position_invalid_quantity",
                            "long-position posting quantity must be positive",
                        ));
                    }
                    let signed_quantity = if debit > 0 {
                        quantity
                    } else {
                        quantity.checked_neg().ok_or_else(|| {
                            oracle_error(
                                "ledger_arithmetic_overflow",
                                "long-position quantity negation overflow",
                            )
                        })?
                    };
                    let key = (bucket_account.clone(), instrument_id.to_owned());
                    let quantity_total = long_quantities.entry(key.clone()).or_insert(0);
                    *quantity_total =
                        quantity_total.checked_add(signed_quantity).ok_or_else(|| {
                            oracle_error(
                                "ledger_arithmetic_overflow",
                                "long-position quantity overflow",
                            )
                        })?;
                    let carrying_total = long_carrying.entry(key).or_insert(0);
                    *carrying_total = carrying_total.checked_add(net).ok_or_else(|| {
                        oracle_error(
                            "ledger_arithmetic_overflow",
                            "long-position carrying overflow",
                        )
                    })?;
                }

                if transaction.kind() == LedgerTransactionKind::BorrowFeeAccrual
                    && posting.account_code() == AccountCode::BorrowFeePayable
                {
                    let accrual = borrow_accruals_by_account
                        .entry(bucket_account.clone())
                        .or_insert(0);
                    *accrual = accrual.checked_add(credit).ok_or_else(|| {
                        oracle_error(
                            "borrow_fee_arithmetic_overflow",
                            "borrow accrual total overflow",
                        )
                    })?;
                }
            }
            if debit_total != credit_total {
                return Err(oracle_error(
                    "ledger_unbalanced_transaction",
                    format!(
                        "transaction {} is not balanced",
                        transaction.transaction_id()
                    ),
                ));
            }
        }
    }

    for account_id in snapshot.account_ids() {
        for code in [
            AccountCode::CashFree,
            AccountCode::CashReservedOrder,
            AccountCode::CashRestrictedShort,
            AccountCode::CashSettlementHoldback,
            AccountCode::CashPayableReserve,
        ] {
            let balance = balances
                .get(&(account_id.clone(), code))
                .copied()
                .unwrap_or(0);
            if balance < 0 {
                return Err(oracle_error(
                    "ledger_negative_cash_subaccount",
                    format!(
                        "account {account_id} cash subaccount {} is negative",
                        code.persisted_name()
                    ),
                ));
            }
        }
        for code in [
            AccountCode::MarginLoan,
            AccountCode::Debt,
            AccountCode::ShortPosition,
            AccountCode::BorrowFeePayable,
            AccountCode::DividendPayable,
            AccountCode::AuditPayable,
            AccountCode::ForcedRefundPayable,
            AccountCode::ExternalLossPayable,
            AccountCode::InterestPayable,
            AccountCode::FinancingFeePayable,
            AccountCode::SettlementPayable,
            AccountCode::FeePayable,
            AccountCode::FundRedemptionPayable,
        ] {
            let net = balances
                .get(&(account_id.clone(), code))
                .copied()
                .unwrap_or(0);
            if net > 0 {
                return Err(oracle_error(
                    "ledger_liability_debit_balance",
                    format!(
                        "account {account_id} liability {} has a net debit balance",
                        code.persisted_name()
                    ),
                ));
            }
        }
    }

    Ok(LedgerAudit {
        transactions,
        balances,
        long_quantities,
        long_carrying,
        borrow_accruals_by_account,
    })
}

fn verify_long_positions(
    snapshot: &LiveCashStockSnapshotV1,
    market: &LiveMarketStateV1,
    ledger: &LedgerAudit<'_>,
) -> Result<(), OracleViolation> {
    let mut lot_ids = BTreeSet::new();
    let mut expected_quantities = BTreeMap::<(String, String), i128>::new();
    let mut expected_carrying = BTreeMap::<(String, String), i128>::new();
    for account in snapshot.positions().accounts().values() {
        if !snapshot.account_ids().contains(account.account_id()) {
            return Err(oracle_error(
                "position_unknown_account",
                format!(
                    "position account {} is outside registry",
                    account.account_id()
                ),
            ));
        }
        for lot in account.lots() {
            if !lot_ids.insert(lot.lot_id().to_owned()) {
                return Err(oracle_error(
                    "position_duplicate_lot",
                    format!("duplicate long lot {}", lot.lot_id()),
                ));
            }
            if !market.view().contains_instrument(lot.instrument_id()) {
                return Err(oracle_error(
                    "position_unknown_instrument",
                    format!("position lot references {}", lot.instrument_id()),
                ));
            }
            if lot.cost_per_unit().minor_units() < 0 {
                return Err(oracle_error(
                    "position_negative_cost",
                    format!("position lot {} has negative cost", lot.lot_id()),
                ));
            }
            let quantity = i128::from(lot.signed_quantity());
            let carrying = i128::from(lot.cost_per_unit().minor_units())
                .checked_mul(quantity)
                .ok_or_else(|| {
                    oracle_error("position_arithmetic_overflow", "long lot carrying overflow")
                })?;
            let key = (
                account.account_id().to_owned(),
                lot.instrument_id().to_owned(),
            );
            let total_quantity = expected_quantities.entry(key.clone()).or_insert(0);
            *total_quantity = total_quantity.checked_add(quantity).ok_or_else(|| {
                oracle_error("position_arithmetic_overflow", "long lot quantity overflow")
            })?;
            let total_carrying = expected_carrying.entry(key).or_insert(0);
            *total_carrying = total_carrying.checked_add(carrying).ok_or_else(|| {
                oracle_error("position_arithmetic_overflow", "long lot carrying overflow")
            })?;
        }
    }
    if !maps_equal_ignoring_zero(&ledger.long_quantities, &expected_quantities) {
        return Err(oracle_error(
            "position_ledger_quantity_mismatch",
            "ledger long-position quantities differ from committed long lots",
        ));
    }
    if !maps_equal_ignoring_zero(&ledger.long_carrying, &expected_carrying) {
        return Err(oracle_error(
            "position_ledger_carrying_mismatch",
            "ledger long-position carrying amounts differ from committed long lots",
        ));
    }
    Ok(())
}

fn verify_borrow_and_short_closure(
    snapshot: &LiveCashStockSnapshotV1,
    market: &LiveMarketStateV1,
    ledger: &LedgerAudit<'_>,
) -> Result<BTreeMap<(String, String), i128>, OracleViolation> {
    let mut contract_index = BTreeMap::new();
    let mut pool_by_instrument = BTreeMap::new();
    let mut accrued_fee_by_account = BTreeMap::<String, i128>::new();
    let mut total_contract_accrued_fee = Money::zero();

    for (pool_id, pool) in snapshot.stock_borrow_pools() {
        if pool.pool_id() != pool_id {
            return Err(oracle_error(
                "borrow_pool_identity_mismatch",
                format!("borrow pool map key {pool_id} differs from pool identity"),
            ));
        }
        if !market.view().contains_instrument(pool.instrument_id()) {
            return Err(oracle_error(
                "borrow_pool_unknown_instrument",
                format!("borrow pool {pool_id} references unknown instrument"),
            ));
        }
        if pool_by_instrument
            .insert(pool.instrument_id().to_owned(), pool_id.clone())
            .is_some()
        {
            return Err(oracle_error(
                "borrow_pool_duplicate_instrument",
                format!("multiple borrow pools cover {}", pool.instrument_id()),
            ));
        }
        let supply = i128::from(pool.total_supply_quantity().units());
        let unencumbered = i128::from(pool.unencumbered_quantity().units());
        let reserved = i128::from(pool.reserved_quantity().units());
        let borrowed = i128::from(pool.borrowed_quantity().units());
        let supply_sum = unencumbered
            .checked_add(reserved)
            .and_then(|value| value.checked_add(borrowed))
            .ok_or_else(|| {
                oracle_error(
                    "borrow_pool_arithmetic_overflow",
                    "borrow supply sum overflow",
                )
            })?;
        if supply != supply_sum {
            return Err(oracle_error(
                "borrow_pool_supply_mismatch",
                format!("borrow pool {pool_id} supply components do not sum to total"),
            ));
        }
        let mut active_reserved = 0_i128;
        for request_id in pool.active_reservation_ids() {
            let quantity = pool
                .active_reservation_quantity(request_id)
                .ok_or_else(|| {
                    oracle_error(
                        "borrow_reservation_missing",
                        format!("active borrow reservation {request_id} has no quantity"),
                    )
                })?;
            active_reserved = active_reserved
                .checked_add(i128::from(quantity.units()))
                .ok_or_else(|| {
                    oracle_error(
                        "borrow_pool_arithmetic_overflow",
                        "active reservation total overflow",
                    )
                })?;
        }
        if active_reserved != reserved {
            return Err(oracle_error(
                "borrow_pool_reserved_mismatch",
                format!("borrow pool {pool_id} reserved total differs from active requests"),
            ));
        }

        let mut borrowed_sum = 0_i128;
        for contract in pool.contracts() {
            if contract_index
                .insert(contract.borrow_id().to_owned(), contract)
                .is_some()
            {
                return Err(oracle_error(
                    "borrow_contract_duplicate",
                    format!("duplicate borrow contract {}", contract.borrow_id()),
                ));
            }
            if !snapshot.account_ids().contains(contract.account_id()) {
                return Err(oracle_error(
                    "borrow_contract_unknown_account",
                    format!(
                        "borrow contract {} references unknown account",
                        contract.borrow_id()
                    ),
                ));
            }
            if contract.instrument_id() != pool.instrument_id()
                || contract.lender_pool_id() != pool_id
            {
                return Err(oracle_error(
                    "borrow_contract_pool_mismatch",
                    format!(
                        "borrow contract {} differs from its pool",
                        contract.borrow_id()
                    ),
                ));
            }
            let original = i128::from(contract.original_quantity().units());
            let remaining = i128::from(contract.remaining_quantity().units());
            if original <= 0 || remaining < 0 || remaining > original {
                return Err(oracle_error(
                    "borrow_contract_quantity_invalid",
                    format!(
                        "borrow contract {} quantity is invalid",
                        contract.borrow_id()
                    ),
                ));
            }
            if contract.daily_fee_rate() != pool.daily_fee_rate() {
                return Err(oracle_error(
                    "borrow_contract_rate_mismatch",
                    format!(
                        "borrow contract {} rate differs from pool",
                        contract.borrow_id()
                    ),
                ));
            }
            borrowed_sum = borrowed_sum.checked_add(remaining).ok_or_else(|| {
                oracle_error(
                    "borrow_pool_arithmetic_overflow",
                    "contract borrowed total overflow",
                )
            })?;
            if contract.total_accrued_fee().minor_units() < 0 {
                return Err(oracle_error(
                    "borrow_contract_negative_fee",
                    format!(
                        "borrow contract {} accrued negative fee",
                        contract.borrow_id()
                    ),
                ));
            }
            if (contract.accrual_count() == 0 && contract.last_accrual_day().is_some())
                || (contract.accrual_count() > 0 && contract.last_accrual_day().is_none())
            {
                return Err(oracle_error(
                    "borrow_contract_accrual_day_mismatch",
                    format!(
                        "borrow contract {} accrual day state is inconsistent",
                        contract.borrow_id()
                    ),
                ));
            }
            let expected_status = if remaining == 0 {
                StockBorrowContractStatusV1::Closed
            } else if contract.buy_in_tick().is_some() {
                StockBorrowContractStatusV1::BuyInRequired
            } else if contract.recall_tick().is_some() {
                StockBorrowContractStatusV1::Recalled
            } else {
                StockBorrowContractStatusV1::Active
            };
            if contract.status() != expected_status {
                return Err(oracle_error(
                    "borrow_contract_status_mismatch",
                    format!(
                        "borrow contract {} status {:?} differs from expected {:?}",
                        contract.borrow_id(),
                        contract.status(),
                        expected_status
                    ),
                ));
            }
            if let (Some(recall), Some(deadline)) =
                (contract.recall_tick(), contract.buy_in_deadline_tick())
            {
                if deadline < recall {
                    return Err(oracle_error(
                        "borrow_contract_deadline_invalid",
                        format!(
                            "borrow contract {} buy-in deadline precedes recall",
                            contract.borrow_id()
                        ),
                    ));
                }
            }
            if contract.buy_in_tick().is_some() && contract.buy_in_evidence_hash().is_none() {
                return Err(oracle_error(
                    "borrow_contract_buy_in_evidence_missing",
                    format!(
                        "borrow contract {} lacks buy-in evidence",
                        contract.borrow_id()
                    ),
                ));
            }
            let fee = i128::from(contract.total_accrued_fee().minor_units());
            let account_fee = accrued_fee_by_account
                .entry(contract.account_id().to_owned())
                .or_insert(0);
            *account_fee = account_fee.checked_add(fee).ok_or_else(|| {
                oracle_error(
                    "borrow_fee_arithmetic_overflow",
                    "account borrow fee total overflow",
                )
            })?;
            total_contract_accrued_fee = total_contract_accrued_fee
                .checked_add(contract.total_accrued_fee())
                .map_err(|_| {
                    oracle_error(
                        "borrow_fee_arithmetic_overflow",
                        "contract borrow fee sum overflow",
                    )
                })?;
        }
        if borrowed_sum != borrowed {
            return Err(oracle_error(
                "borrow_pool_borrowed_mismatch",
                format!("borrow pool {pool_id} borrowed total differs from contracts"),
            ));
        }
    }

    if !maps_equal_account_totals(&accrued_fee_by_account, &ledger.borrow_accruals_by_account) {
        return Err(oracle_error(
            "borrow_fee_ledger_mismatch",
            "ledger borrow fee accruals differ from contract accrued totals",
        ));
    }
    let mut total_ledger_borrow_expense = 0_i128;
    for account_id in snapshot.account_ids() {
        total_ledger_borrow_expense = total_ledger_borrow_expense
            .checked_add(ledger.balance(account_id, AccountCode::BorrowFeeExpense))
            .ok_or_else(|| {
                oracle_error(
                    "borrow_fee_arithmetic_overflow",
                    "borrow fee expense total overflow",
                )
            })?;
    }
    if total_ledger_borrow_expense != i128::from(total_contract_accrued_fee.minor_units()) {
        return Err(oracle_error(
            "borrow_fee_expense_mismatch",
            "BorrowFeeExpense ledger total differs from contract accruals",
        ));
    }

    let mut short_quantities = BTreeMap::<(String, String), i128>::new();
    let mut short_by_borrow = BTreeMap::<String, i128>::new();
    let mut collateral_by_account = BTreeMap::<String, i128>::new();
    let mut global_lot_ids = BTreeSet::new();
    for (account_id, book) in snapshot.short_position_books() {
        if book.account_id() != account_id || !snapshot.account_ids().contains(account_id) {
            return Err(oracle_error(
                "short_book_account_mismatch",
                format!("short book {account_id} differs from account registry"),
            ));
        }
        for lot in book.lots().values() {
            if !global_lot_ids.insert(lot.lot_id().to_owned()) {
                return Err(oracle_error(
                    "short_lot_duplicate",
                    format!("duplicate short lot {}", lot.lot_id()),
                ));
            }
            let contract = contract_index.get(lot.borrow_id()).ok_or_else(|| {
                oracle_error(
                    "short_lot_missing_borrow",
                    format!("short lot {} references missing borrow", lot.lot_id()),
                )
            })?;
            if contract.account_id() != lot.account_id()
                || contract.instrument_id() != lot.instrument_id()
            {
                return Err(oracle_error(
                    "short_lot_borrow_mismatch",
                    format!(
                        "short lot {} differs from its borrow contract",
                        lot.lot_id()
                    ),
                ));
            }
            let quantity = i128::from(lot.quantity().units());
            if quantity <= 0 {
                return Err(oracle_error(
                    "short_lot_quantity_invalid",
                    format!("short lot {} has non-positive quantity", lot.lot_id()),
                ));
            }
            let expected_collateral = i128::from(lot.entry_price().raw())
                .checked_mul(quantity)
                .ok_or_else(|| {
                    oracle_error(
                        "short_lot_arithmetic_overflow",
                        "short lot collateral overflow",
                    )
                })?;
            if expected_collateral != i128::from(lot.collateral().minor_units()) {
                return Err(oracle_error(
                    "short_lot_collateral_mismatch",
                    format!(
                        "short lot {} collateral differs from entry price",
                        lot.lot_id()
                    ),
                ));
            }
            let borrow_total = short_by_borrow
                .entry(lot.borrow_id().to_owned())
                .or_insert(0);
            *borrow_total = borrow_total.checked_add(quantity).ok_or_else(|| {
                oracle_error(
                    "short_lot_arithmetic_overflow",
                    "borrow quantity total overflow",
                )
            })?;
            let instrument_key = (account_id.clone(), lot.instrument_id().to_owned());
            let instrument_total = short_quantities.entry(instrument_key).or_insert(0);
            *instrument_total = instrument_total.checked_add(quantity).ok_or_else(|| {
                oracle_error(
                    "short_lot_arithmetic_overflow",
                    "short instrument total overflow",
                )
            })?;
            let collateral = collateral_by_account.entry(account_id.clone()).or_insert(0);
            *collateral = collateral
                .checked_add(i128::from(lot.collateral().minor_units()))
                .ok_or_else(|| {
                    oracle_error(
                        "short_lot_arithmetic_overflow",
                        "short collateral total overflow",
                    )
                })?;
        }
    }
    for (borrow_id, contract) in &contract_index {
        let lot_quantity = short_by_borrow.get(borrow_id).copied().unwrap_or(0);
        if lot_quantity != i128::from(contract.remaining_quantity().units()) {
            return Err(oracle_error(
                "short_lot_contract_quantity_mismatch",
                format!("borrow contract {borrow_id} differs from committed short lots"),
            ));
        }
    }
    for account_id in snapshot.account_ids() {
        let collateral = collateral_by_account.get(account_id).copied().unwrap_or(0);
        let restricted_cash = ledger.balance(account_id, AccountCode::CashRestrictedShort);
        let short_liability = ledger.credit_balance(account_id, AccountCode::ShortPosition)?;
        if restricted_cash != collateral || short_liability != collateral {
            return Err(oracle_error(
                "short_collateral_ledger_mismatch",
                format!("account {account_id} short collateral differs from ledger"),
            ));
        }
    }

    Ok(short_quantities)
}

fn verify_orders_margin_and_submissions(
    snapshot: &LiveCashStockSnapshotV1,
    market: &LiveMarketStateV1,
    ledger: &LedgerAudit<'_>,
    short_quantities: &BTreeMap<(String, String), i128>,
) -> Result<(), OracleViolation> {
    let mut reservation_index = BTreeMap::new();
    let mut held_cash_by_account = BTreeMap::<String, i128>::new();
    for reservation in snapshot.orders().reservations() {
        if !snapshot.account_ids().contains(reservation.account_id()) {
            return Err(oracle_error(
                "reservation_unknown_account",
                format!(
                    "reservation {} references unknown account",
                    reservation.reservation_id()
                ),
            ));
        }
        if !market
            .view()
            .contains_instrument(reservation.instrument_id())
        {
            return Err(oracle_error(
                "reservation_unknown_instrument",
                format!(
                    "reservation {} references unknown instrument",
                    reservation.reservation_id()
                ),
            ));
        }
        if reservation_index
            .insert(reservation.reservation_id().to_owned(), reservation)
            .is_some()
        {
            return Err(oracle_error(
                "reservation_duplicate_identity",
                format!("duplicate reservation {}", reservation.reservation_id()),
            ));
        }
        if reservation.state() != ReservationState::Held {
            continue;
        }
        match reservation.kind() {
            ReservationKind::OpenCashBuy
            | ReservationKind::OpenMarginLong
            | ReservationKind::OpenShort
            | ReservationKind::CloseShort => {
                let total = reservation
                    .total_cash_reservation()
                    .map_err(|error| oracle_error("reservation_cash_invalid", error.to_string()))?;
                let entry = held_cash_by_account
                    .entry(reservation.account_id().to_owned())
                    .or_insert(0);
                *entry = entry
                    .checked_add(i128::from(total.minor_units()))
                    .ok_or_else(|| {
                        oracle_error("reservation_arithmetic_overflow", "held cash overflow")
                    })?;
            }
            ReservationKind::CloseLong => {}
        }
    }

    for account_id in snapshot.account_ids() {
        let expected_cash = held_cash_by_account.get(account_id).copied().unwrap_or(0);
        let actual_cash = ledger.balance(account_id, AccountCode::CashReservedOrder);
        if actual_cash != expected_cash {
            return Err(oracle_error(
                "cash_reservation_closure_mismatch",
                format!(
                    "account {account_id} reserved ledger {actual_cash} differs from held reservations {expected_cash}"
                ),
            ));
        }
    }

    let mut order_index = BTreeMap::new();
    let mut order_idempotency = BTreeSet::new();
    let mut active_counts = BTreeMap::<String, u64>::new();
    for order in snapshot.orders().orders() {
        if !snapshot.account_ids().contains(order.account_id()) {
            return Err(oracle_error(
                "order_unknown_account",
                format!("order {} references unknown account", order.order_id()),
            ));
        }
        if !market.view().contains_instrument(order.instrument_id()) {
            return Err(oracle_error(
                "order_unknown_instrument",
                format!("order {} references unknown instrument", order.order_id()),
            ));
        }
        if order.generation_id() != snapshot.generation_id() {
            return Err(oracle_error(
                "order_generation_mismatch",
                format!(
                    "order {} generation differs from snapshot",
                    order.order_id()
                ),
            ));
        }
        if order.remaining_quantity().units() > order.requested_quantity().units() {
            return Err(oracle_error(
                "order_quantity_invalid",
                format!("order {} remaining exceeds requested", order.order_id()),
            ));
        }
        if !order_idempotency.insert((
            order.account_id().to_owned(),
            order.idempotency_key().to_owned(),
        )) {
            return Err(oracle_error(
                "order_duplicate_idempotency_key",
                format!(
                    "duplicate order idempotency key {}",
                    order.idempotency_key()
                ),
            ));
        }
        if order_index
            .insert(
                (order.account_id().to_owned(), order.order_id().to_owned()),
                order,
            )
            .is_some()
        {
            return Err(oracle_error(
                "order_duplicate_identity",
                format!("duplicate order {}", order.order_id()),
            ));
        }
        if !order.status().is_terminal() {
            let count = active_counts
                .entry(order.account_id().to_owned())
                .or_insert(0);
            *count = count.checked_add(1).ok_or_else(|| {
                oracle_error("order_arithmetic_overflow", "active order count overflow")
            })?;
        }
        match order.reservation_id() {
            Some(reservation_id) => {
                let reservation = reservation_index.get(reservation_id).ok_or_else(|| {
                    oracle_error(
                        "order_missing_reservation",
                        format!("order {} references missing reservation", order.order_id()),
                    )
                })?;
                if reservation.account_id() != order.account_id()
                    || reservation.order_id() != order.order_id()
                    || reservation.instrument_id() != order.instrument_id()
                    || reservation.generation_id() != snapshot.generation_id()
                {
                    return Err(oracle_error(
                        "order_reservation_identity_mismatch",
                        format!("order {} reservation identity differs", order.order_id()),
                    ));
                }
                let expected_state = match order.status() {
                    OrderStatus::Completed => ReservationState::Consumed,
                    OrderStatus::Cancelled
                    | OrderStatus::PartiallyFilledCancelled
                    | OrderStatus::Expired => ReservationState::Released,
                    OrderStatus::PendingTrigger
                    | OrderStatus::Active
                    | OrderStatus::PartiallyFilled
                    | OrderStatus::PendingProtection
                    | OrderStatus::Suspended => ReservationState::Held,
                    OrderStatus::Rejected => {
                        return Err(oracle_error(
                            "order_rejected_has_reservation",
                            "rejected order must not retain a reservation",
                        ));
                    }
                };
                if reservation.state() != expected_state {
                    return Err(oracle_error(
                        "order_reservation_state_mismatch",
                        format!(
                            "order {} status {:?} requires reservation {:?}",
                            order.order_id(),
                            order.status(),
                            expected_state
                        ),
                    ));
                }
                verify_order_reservation_extensions(
                    snapshot,
                    order,
                    reservation,
                    short_quantities,
                )?;
            }
            None => {
                if !order.status().is_terminal() || order.status() == OrderStatus::Completed {
                    return Err(oracle_error(
                        "order_missing_required_reservation",
                        format!("order {} requires a reservation", order.order_id()),
                    ));
                }
            }
        }
    }

    for reservation in snapshot.orders().reservations() {
        let order = order_index
            .get(&(
                reservation.account_id().to_owned(),
                reservation.order_id().to_owned(),
            ))
            .ok_or_else(|| {
                oracle_error(
                    "reservation_missing_order",
                    format!("reservation {} has no order", reservation.reservation_id()),
                )
            })?;
        if order.reservation_id() != Some(reservation.reservation_id()) {
            return Err(oracle_error(
                "reservation_order_reference_mismatch",
                format!(
                    "reservation {} is not referenced by its order",
                    reservation.reservation_id()
                ),
            ));
        }
    }

    for (account_id, count) in active_counts {
        if count > snapshot.max_active_orders() {
            return Err(oracle_error(
                "order_active_limit_exceeded",
                format!("account {account_id} exceeds max active orders"),
            ));
        }
    }

    verify_margin_capacity_closure(snapshot, &order_index, &reservation_index)?;
    verify_submission_evidence(snapshot, &order_index)
}

fn verify_order_reservation_extensions(
    snapshot: &LiveCashStockSnapshotV1,
    order: &sxb_orders::OrderV2,
    reservation: &sxb_orders::ReservationV1,
    short_quantities: &BTreeMap<(String, String), i128>,
) -> Result<(), OracleViolation> {
    match reservation.kind() {
        ReservationKind::CloseLong if reservation.state() == ReservationState::Held => {
            let available = snapshot
                .positions()
                .accounts()
                .get(reservation.account_id())
                .map_or(0_i128, |account| {
                    account
                        .lots()
                        .iter()
                        .filter(|lot| lot.instrument_id() == reservation.instrument_id())
                        .fold(0_i128, |total, lot| {
                            total.saturating_add(i128::from(lot.signed_quantity()))
                        })
                });
            if i128::from(reservation.reserved_quantity().units()) > available {
                return Err(oracle_error(
                    "close_long_reservation_exceeds_position",
                    format!(
                        "order {} reserves more long units than held",
                        order.order_id()
                    ),
                ));
            }
        }
        ReservationKind::CloseShort if reservation.state() == ReservationState::Held => {
            let key = (
                reservation.account_id().to_owned(),
                reservation.instrument_id().to_owned(),
            );
            let available = short_quantities.get(&key).copied().unwrap_or(0);
            if i128::from(reservation.reserved_quantity().units()) > available {
                return Err(oracle_error(
                    "close_short_reservation_exceeds_position",
                    format!(
                        "order {} reserves more short units than held",
                        order.order_id()
                    ),
                ));
            }
        }
        ReservationKind::OpenMarginLong | ReservationKind::OpenShort
            if reservation.state() == ReservationState::Held =>
        {
            let entry = snapshot
                .margin_capacity()
                .journal(reservation.account_id())
                .and_then(|journal| journal.entry(reservation.reservation_id()))
                .ok_or_else(|| {
                    oracle_error(
                        "margin_entry_missing_for_order",
                        format!(
                            "active margin order {} lacks capacity entry",
                            order.order_id()
                        ),
                    )
                })?;
            if !entry.is_held()
                || entry.order_id() != order.order_id()
                || entry.instrument_id() != order.instrument_id()
                || entry.amount() != reservation.margin_capacity_amount()
            {
                return Err(oracle_error(
                    "margin_entry_order_mismatch",
                    format!(
                        "active margin order {} capacity entry differs",
                        order.order_id()
                    ),
                ));
            }
            if reservation.kind() == ReservationKind::OpenShort {
                let pool = snapshot
                    .stock_borrow_pools()
                    .values()
                    .find(|pool| pool.instrument_id() == order.instrument_id())
                    .ok_or_else(|| {
                        oracle_error(
                            "short_order_missing_borrow_pool",
                            format!("short order {} has no borrow pool", order.order_id()),
                        )
                    })?;
                if !pool.has_active_reservation(reservation.reservation_id())
                    || pool.active_reservation_quantity(reservation.reservation_id())
                        != Some(reservation.reserved_quantity())
                {
                    return Err(oracle_error(
                        "short_order_borrow_reservation_mismatch",
                        format!(
                            "short order {} borrow reservation differs",
                            order.order_id()
                        ),
                    ));
                }
            }
        }
        ReservationKind::OpenMarginLong | ReservationKind::OpenShort
            if reservation.state() != ReservationState::Held =>
        {
            let entry = snapshot
                .margin_capacity()
                .journal(reservation.account_id())
                .and_then(|journal| journal.entry(reservation.reservation_id()))
                .ok_or_else(|| {
                    oracle_error(
                        "margin_terminal_entry_missing",
                        format!(
                            "terminal margin order {} lacks capacity entry",
                            order.order_id()
                        ),
                    )
                })?;
            if entry.is_held() {
                return Err(oracle_error(
                    "margin_terminal_entry_still_held",
                    format!(
                        "terminal margin order {} still holds capacity",
                        order.order_id()
                    ),
                ));
            }
            if reservation.kind() == ReservationKind::OpenShort {
                let pool = snapshot
                    .stock_borrow_pools()
                    .values()
                    .find(|pool| pool.instrument_id() == order.instrument_id())
                    .ok_or_else(|| {
                        oracle_error(
                            "short_terminal_missing_borrow_pool",
                            format!("short order {} has no borrow pool", order.order_id()),
                        )
                    })?;
                if pool.has_active_reservation(reservation.reservation_id()) {
                    return Err(oracle_error(
                        "short_terminal_borrow_still_active",
                        format!(
                            "terminal short order {} still holds borrow",
                            order.order_id()
                        ),
                    ));
                }
                if matches!(
                    order.status(),
                    OrderStatus::Cancelled | OrderStatus::Expired
                ) && !pool.has_released_request(reservation.reservation_id())
                {
                    return Err(oracle_error(
                        "short_terminal_borrow_release_missing",
                        format!(
                            "cancelled/expired short order {} lacks borrow release",
                            order.order_id()
                        ),
                    ));
                }
            }
        }
        _ => {}
    }
    Ok(())
}

fn verify_margin_capacity_closure(
    snapshot: &LiveCashStockSnapshotV1,
    order_index: &BTreeMap<(String, String), &sxb_orders::OrderV2>,
    reservation_index: &BTreeMap<String, &sxb_orders::ReservationV1>,
) -> Result<(), OracleViolation> {
    let expected_policy = StockRiskPolicyV1::current_retail_default().map_err(|error| {
        oracle_error(
            "risk_policy_invalid",
            format!("default risk policy failed: {error}"),
        )
    })?;
    for (account_id, journal) in snapshot.margin_capacity().journals() {
        if !snapshot.account_ids().contains(account_id)
            || journal.account_id() != account_id
            || journal.generation_id() != snapshot.generation_id()
            || journal.risk_policy_id() != expected_policy.policy_id()
            || journal.risk_policy_hash() != expected_policy.policy_hash()
        {
            return Err(oracle_error(
                "margin_journal_binding_mismatch",
                format!("margin journal {account_id} differs from runtime binding"),
            ));
        }
        let mut computed_total = 0_i128;
        let mut reservation_ids = BTreeSet::new();
        let mut command_ids = BTreeSet::new();
        for entry in journal.entries() {
            if !reservation_ids.insert(entry.reservation_id().to_owned())
                || !command_ids.insert(entry.reserve_command_id().to_owned())
            {
                return Err(oracle_error(
                    "margin_duplicate_identity",
                    format!(
                        "margin entry {} duplicates an identity",
                        entry.reservation_id()
                    ),
                ));
            }
            if let Some(settle_command) = entry.settle_command_id() {
                if !command_ids.insert(settle_command.to_owned()) {
                    return Err(oracle_error(
                        "margin_duplicate_settle_command",
                        format!("duplicate settle command {settle_command}"),
                    ));
                }
            }
            if entry.released_amount().minor_units() < 0
                || entry.consumed_amount().minor_units() < 0
                || entry.released_amount() > entry.amount()
                || entry.consumed_amount() > entry.amount()
            {
                return Err(oracle_error(
                    "margin_entry_amount_invalid",
                    format!(
                        "margin entry {} amount split is invalid",
                        entry.reservation_id()
                    ),
                ));
            }
            if entry.is_held() {
                let effective = entry
                    .amount()
                    .checked_sub(entry.released_amount())
                    .map_err(|_| {
                        oracle_error(
                            "margin_entry_arithmetic_overflow",
                            "effective held capacity overflow",
                        )
                    })?;
                computed_total = computed_total
                    .checked_add(i128::from(effective.minor_units()))
                    .ok_or_else(|| {
                        oracle_error("margin_entry_arithmetic_overflow", "margin total overflow")
                    })?;
                let order = order_index
                    .get(&(account_id.clone(), entry.order_id().to_owned()))
                    .ok_or_else(|| {
                        oracle_error(
                            "margin_held_entry_missing_order",
                            format!("margin entry {} lacks order", entry.reservation_id()),
                        )
                    })?;
                let reservation =
                    reservation_index
                        .get(entry.reservation_id())
                        .ok_or_else(|| {
                            oracle_error(
                                "margin_held_entry_missing_reservation",
                                format!(
                                    "margin entry {} lacks reservation",
                                    entry.reservation_id()
                                ),
                            )
                        })?;
                if reservation.state() != ReservationState::Held
                    || !reservation.kind().is_margin_open()
                    || order.status().is_terminal()
                {
                    return Err(oracle_error(
                        "margin_held_entry_not_active",
                        format!("margin entry {} is not active", entry.reservation_id()),
                    ));
                }
            }
        }
        if computed_total != i128::from(journal.total_held().minor_units())
            || journal.total_held() != snapshot.margin_capacity().total_held(account_id)
        {
            return Err(oracle_error(
                "margin_total_held_mismatch",
                format!("margin total held differs for account {account_id}"),
            ));
        }
    }
    Ok(())
}

fn verify_submission_evidence(
    snapshot: &LiveCashStockSnapshotV1,
    order_index: &BTreeMap<(String, String), &sxb_orders::OrderV2>,
) -> Result<(), OracleViolation> {
    let mut submission_keys = BTreeSet::new();
    for evidence in snapshot.orders().submissions() {
        if !snapshot.account_ids().contains(evidence.account_id()) {
            return Err(oracle_error(
                "submission_unknown_account",
                "submission evidence references unknown account",
            ));
        }
        if !submission_keys.insert((
            evidence.account_id().to_owned(),
            evidence.command().idempotency_key().to_owned(),
        )) {
            return Err(oracle_error(
                "submission_duplicate_evidence",
                format!(
                    "duplicate submission evidence {}",
                    evidence.command().idempotency_key()
                ),
            ));
        }
        let order = order_index
            .get(&(
                evidence.account_id().to_owned(),
                evidence.order_id().to_owned(),
            ))
            .ok_or_else(|| {
                oracle_error(
                    "submission_missing_order",
                    format!(
                        "submission {} references missing order {}",
                        evidence.command().idempotency_key(),
                        evidence.order_id()
                    ),
                )
            })?;
        let command = evidence.command();
        if order.idempotency_key() != command.idempotency_key()
            || order.account_id() != command.account_id()
            || order.instrument_id() != command.instrument_id()
            || order.order_type() != command.order_type()
            || order.side() != command.side()
            || order.requested_quantity() != command.requested_quantity()
            || order.limit_price() != command.limit_price()
            || order.time_in_force() != command.time_in_force()
        {
            return Err(oracle_error(
                "submission_order_mismatch",
                format!(
                    "submission evidence differs from order {}",
                    order.order_id()
                ),
            ));
        }
    }
    Ok(())
}

fn verify_fills_and_receipts(
    snapshot: &LiveCashStockSnapshotV1,
    market: &LiveMarketStateV1,
    ledger: &LedgerAudit<'_>,
) -> Result<(), OracleViolation> {
    let mut fill_ids = BTreeSet::new();
    let mut fill_idempotency = BTreeSet::new();
    let mut orders = BTreeMap::new();
    for order in snapshot.orders().orders() {
        orders.insert(
            (order.account_id().to_owned(), order.order_id().to_owned()),
            order,
        );
    }
    for fill in snapshot.orders().fills() {
        let fill_id = fill.command().fill_id();
        if !fill_ids.insert(fill_id.to_owned()) {
            return Err(oracle_error(
                "fill_duplicate_identity",
                format!("duplicate fill {fill_id}"),
            ));
        }
        if !fill_idempotency.insert(fill.command().transaction_idempotency_key().to_owned()) {
            return Err(oracle_error(
                "fill_duplicate_idempotency_key",
                format!(
                    "duplicate fill transaction key {}",
                    fill.command().transaction_idempotency_key()
                ),
            ));
        }
        if fill.command().account_id() != fill.transaction().account_id()
            || fill.command().generation_id() != snapshot.generation_id()
        {
            return Err(oracle_error(
                "fill_account_or_generation_mismatch",
                format!("fill {fill_id} account/generation differs"),
            ));
        }
        let order = orders
            .get(&(
                fill.command().account_id().to_owned(),
                fill.command().order_id().to_owned(),
            ))
            .ok_or_else(|| {
                oracle_error(
                    "fill_missing_order",
                    format!("fill {fill_id} references missing order"),
                )
            })?;
        let transaction = fill.transaction();
        if transaction.transaction_id() != fill.command().transaction_id()
            || transaction.idempotency_key() != fill.command().transaction_idempotency_key()
            || transaction.kind() != LedgerTransactionKind::TradeSettlement
            || transaction.source_event_id() != Some(fill_id)
        {
            return Err(oracle_error(
                "fill_transaction_identity_mismatch",
                format!("fill {fill_id} transaction identity is inconsistent"),
            ));
        }
        let committed = ledger
            .transactions
            .get(transaction.transaction_id())
            .ok_or_else(|| {
                oracle_error(
                    "fill_transaction_missing_from_ledger",
                    format!("fill {fill_id} transaction is absent from ledger"),
                )
            })?;
        if *committed != transaction {
            return Err(oracle_error(
                "fill_transaction_payload_mismatch",
                format!("fill {fill_id} transaction differs from ledger"),
            ));
        }
        let fill_price = fill.command().proposal().fill_price();
        if fill_price.raw() <= 0 {
            return Err(oracle_error(
                "fill_price_invalid",
                format!("fill {fill_id} price must be positive"),
            ));
        }
        if order.order_type() == OrderType::Limit {
            let limit_price = order.limit_price().ok_or_else(|| {
                oracle_error(
                    "fill_limit_missing",
                    format!("limit fill {fill_id} order lacks limit"),
                )
            })?;
            let satisfied = match order.side() {
                OrderSide::Buy => fill_price <= limit_price,
                OrderSide::Sell => fill_price >= limit_price,
            };
            if !satisfied {
                return Err(oracle_error(
                    "fill_price_violates_limit",
                    format!("fill {fill_id} price violates order limit"),
                ));
            }
        }
    }

    let mut ledger_fill_ids = BTreeSet::new();
    for transaction in ledger.transactions.values() {
        if transaction.kind() != LedgerTransactionKind::TradeSettlement {
            continue;
        }
        let fill_id = transaction.source_event_id().ok_or_else(|| {
            oracle_error(
                "fill_ledger_missing_fill_id",
                format!(
                    "trade settlement {} has no fill source event",
                    transaction.transaction_id()
                ),
            )
        })?;
        if fill_id.starts_with("buy-in-fill-") {
            continue;
        }
        if !ledger_fill_ids.insert(fill_id.to_owned()) {
            return Err(oracle_error(
                "fill_duplicate_ledger_settlement",
                format!("duplicate trade settlement for fill {fill_id}"),
            ));
        }
    }
    if fill_ids != ledger_fill_ids {
        return Err(oracle_error(
            "fill_ledger_closure_mismatch",
            "fill evidence identities differ from ledger trade settlements",
        ));
    }

    for fill in snapshot.orders().fills() {
        let fill_tick = fill.command().proposal().tick();
        if !market.receipts().values().any(|receipt| {
            let (_, _, from_ledger) = receipt.from_position();
            let (_, _, to_ledger) = receipt.to_position();
            from_ledger <= fill_tick && fill_tick < to_ledger
        }) {
            return Err(oracle_error(
                "fill_market_receipt_closure_mismatch",
                format!(
                    "committed fill {} at ledger tick {fill_tick} is not covered by a market advance receipt",
                    fill.command().fill_id()
                ),
            ));
        }
    }
    if snapshot
        .orders()
        .orders()
        .iter()
        .any(|order| order.status() == OrderStatus::Expired)
        && market.receipts().is_empty()
    {
        return Err(oracle_error(
            "expired_order_missing_market_receipt",
            "expired order evidence exists without a committed market advance receipt",
        ));
    }
    Ok(())
}

fn verify_liquidation_plans(
    snapshot: &LiveCashStockSnapshotV1,
    market: &LiveMarketStateV1,
) -> Result<(), OracleViolation> {
    let expected_policy = StockRiskPolicyV1::current_retail_default().map_err(|error| {
        oracle_error(
            "risk_policy_invalid",
            format!("default risk policy failed: {error}"),
        )
    })?;
    let current_tick = i64::try_from(market.ledger_tick())
        .map_err(|_| oracle_error("liquidation_tick_overflow", "snapshot tick exceeds i64"))?;
    let mut plan_ids = BTreeSet::new();
    for (account_id, plan) in snapshot.liquidation_plans() {
        if plan.account_id() != account_id
            || !snapshot.account_ids().contains(account_id)
            || plan.risk_policy_id() != expected_policy.policy_id()
            || plan.last_risk_evidence().state_generation() != snapshot.generation_id()
            || plan.last_risk_evidence().as_of_tick() > current_tick
            || !plan_ids.insert(plan.plan_id().to_owned())
        {
            return Err(oracle_error(
                "liquidation_plan_binding_mismatch",
                format!("liquidation plan {account_id} differs from runtime binding"),
            ));
        }
        if let Some(batch) = plan.pending_batch() {
            if batch.account_id() != account_id
                || !market.view().contains_instrument(batch.instrument_id())
                || batch.quantity().units() <= 0
                || batch.tick() > current_tick
                || batch.state_generation() != snapshot.generation_id()
            {
                return Err(oracle_error(
                    "liquidation_pending_batch_invalid",
                    format!("liquidation plan {account_id} pending batch is invalid"),
                ));
            }
        }
    }
    Ok(())
}

fn verify_risk(
    state: &FinancingDomainState,
    snapshot: &LiveCashStockSnapshotV1,
    market: &LiveMarketStateV1,
    ledger: &LedgerAudit<'_>,
) -> Result<(), OracleViolation> {
    let expected_policy = StockRiskPolicyV1::current_retail_default().map_err(|error| {
        oracle_error(
            "risk_policy_invalid",
            format!("default risk policy failed: {error}"),
        )
    })?;
    let tick = i64::try_from(market.ledger_tick())
        .map_err(|_| oracle_error("risk_tick_overflow", "snapshot tick exceeds i64"))?;
    for account_id in snapshot.account_ids() {
        let reserved_capacity = snapshot.margin_capacity().total_held(account_id);
        let cost_basis_equity = state
            .runtime()
            .stock_risk_cost_basis_equity(account_id)
            .map_err(|error| {
                oracle_error(
                    "risk_cost_basis_error",
                    format!("cost-basis equity for {account_id} failed: {error}"),
                )
            })?;
        let result = state
            .runtime()
            .stock_risk_result(account_id, market.view())
            .map_err(|error| {
                oracle_error(
                    "risk_projection_error",
                    format!("risk projection for {account_id} failed: {error}"),
                )
            })?;
        let StockRiskResultV1::Available(risk) = result else {
            continue;
        };
        verify_risk_snapshot(
            account_id,
            risk.as_ref(),
            ledger,
            reserved_capacity,
            cost_basis_equity,
            &expected_policy,
            tick,
        )?;
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn verify_risk_snapshot(
    account_id: &str,
    risk: &StockRiskSnapshotV1,
    ledger: &LedgerAudit<'_>,
    reserved_capacity: Money,
    cost_basis_equity: Money,
    expected_policy: &StockRiskPolicyV1,
    tick: i64,
) -> Result<(), OracleViolation> {
    if risk.account_id() != account_id
        || risk.policy() != expected_policy
        || risk.as_of_tick() != tick
    {
        return Err(oracle_error(
            "risk_snapshot_binding_mismatch",
            format!("risk snapshot binding differs for account {account_id}"),
        ));
    }
    let cash_free = money_from_i128(
        ledger.balance(account_id, AccountCode::CashFree),
        "cash free",
    )?;
    let cash_reserved_order = money_from_i128(
        ledger.balance(account_id, AccountCode::CashReservedOrder),
        "cash reserved order",
    )?;
    let cash_restricted_short = money_from_i128(
        ledger.balance(account_id, AccountCode::CashRestrictedShort),
        "cash restricted short",
    )?;
    let cash_settlement_holdback = money_from_i128(
        ledger.balance(account_id, AccountCode::CashSettlementHoldback),
        "cash settlement holdback",
    )?;
    let cash_payable_reserve = money_from_i128(
        ledger.balance(account_id, AccountCode::CashPayableReserve),
        "cash payable reserve",
    )?;
    let loan = money_from_i128(
        ledger.credit_balance(account_id, AccountCode::MarginLoan)?,
        "margin loan",
    )?;
    let debt = money_from_i128(
        ledger.credit_balance(account_id, AccountCode::Debt)?,
        "debt",
    )?;
    let mut payable = Money::zero();
    for code in [
        AccountCode::DividendPayable,
        AccountCode::AuditPayable,
        AccountCode::ForcedRefundPayable,
        AccountCode::ExternalLossPayable,
        AccountCode::InterestPayable,
        AccountCode::BorrowFeePayable,
        AccountCode::FinancingFeePayable,
        AccountCode::SettlementPayable,
        AccountCode::FeePayable,
        AccountCode::FundRedemptionPayable,
    ] {
        let amount = money_from_i128(ledger.credit_balance(account_id, code)?, "payable balance")?;
        payable = payable
            .checked_add(amount)
            .map_err(|_| oracle_error("risk_arithmetic_overflow", "risk payable total overflow"))?;
    }
    if risk.cash_free() != cash_free
        || risk.cash_reserved_order() != cash_reserved_order
        || risk.cash_restricted_short() != cash_restricted_short
        || risk.cash_settlement_holdback() != cash_settlement_holdback
        || risk.cash_payable_reserve() != cash_payable_reserve
        || risk.loan() != loan
        || risk.debt() != debt
        || risk.payable() != payable
        || risk.reserved_margin_capacity() != reserved_capacity
    {
        return Err(oracle_error(
            "risk_ledger_binding_mismatch",
            format!("risk input balances differ for account {account_id}"),
        ));
    }
    let cash = cash_free
        .checked_add(cash_reserved_order)
        .and_then(|value| value.checked_add(cash_restricted_short))
        .and_then(|value| value.checked_add(cash_settlement_holdback))
        .and_then(|value| value.checked_add(cash_payable_reserve))
        .map_err(|_| oracle_error("risk_arithmetic_overflow", "risk cash total overflow"))?;
    if risk.cash() != cash {
        return Err(oracle_error(
            "risk_cash_equation_mismatch",
            "risk cash total differs from five cash buckets",
        ));
    }

    let mut long_value = Money::zero();
    let mut short_value = Money::zero();
    let mut initial_margin = Money::zero();
    let mut maintenance_margin = Money::zero();
    let mut warning_margin = Money::zero();
    let mut liquidation_margin = Money::zero();
    for position in risk.positions() {
        let exit_price = position.mark().risk_exit_price().ok_or_else(|| {
            oracle_error(
                "risk_position_missing_mark",
                format!(
                    "risk position {} has no exit mark",
                    position.instrument_id()
                ),
            )
        })?;
        let absolute_units = i128::from(position.signed_units())
            .checked_abs()
            .ok_or_else(|| {
                oracle_error(
                    "risk_arithmetic_overflow",
                    "risk position absolute quantity overflow",
                )
            })?;
        let expected_notional = absolute_units
            .checked_mul(i128::from(exit_price.raw()))
            .ok_or_else(|| {
                oracle_error(
                    "risk_arithmetic_overflow",
                    "risk position notional overflow",
                )
            })?;
        if expected_notional != i128::from(position.risk_notional().minor_units()) {
            return Err(oracle_error(
                "risk_position_notional_mismatch",
                format!(
                    "risk position {} notional differs from mark times quantity",
                    position.instrument_id()
                ),
            ));
        }
        if position.liquidation_margin() > position.maintenance_margin()
            || position.maintenance_margin() > position.warning_margin()
            || position.warning_margin() > position.initial_margin()
        {
            return Err(oracle_error(
                "risk_margin_threshold_order_mismatch",
                format!(
                    "risk position {} margin thresholds are out of order",
                    position.instrument_id()
                ),
            ));
        }
        if position.signed_units() > 0 {
            long_value = long_value
                .checked_add(position.risk_notional())
                .map_err(|_| {
                    oracle_error("risk_arithmetic_overflow", "long risk value overflow")
                })?;
        } else {
            short_value = short_value
                .checked_add(position.risk_notional())
                .map_err(|_| {
                    oracle_error("risk_arithmetic_overflow", "short risk value overflow")
                })?;
        }
        initial_margin = initial_margin
            .checked_add(position.initial_margin())
            .map_err(|_| oracle_error("risk_arithmetic_overflow", "initial margin overflow"))?;
        maintenance_margin = maintenance_margin
            .checked_add(position.maintenance_margin())
            .map_err(|_| oracle_error("risk_arithmetic_overflow", "maintenance margin overflow"))?;
        warning_margin = warning_margin
            .checked_add(position.warning_margin())
            .map_err(|_| oracle_error("risk_arithmetic_overflow", "warning margin overflow"))?;
        liquidation_margin = liquidation_margin
            .checked_add(position.liquidation_margin())
            .map_err(|_| oracle_error("risk_arithmetic_overflow", "liquidation margin overflow"))?;
    }
    let gross = long_value
        .checked_add(short_value)
        .map_err(|_| oracle_error("risk_arithmetic_overflow", "gross exposure overflow"))?;
    let net = long_value
        .checked_sub(short_value)
        .map_err(|_| oracle_error("risk_arithmetic_overflow", "net exposure overflow"))?;
    let equity = cash
        .checked_add(long_value)
        .and_then(|value| value.checked_sub(short_value))
        .and_then(|value| value.checked_sub(loan))
        .and_then(|value| value.checked_sub(debt))
        .and_then(|value| value.checked_sub(payable))
        .map_err(|_| oracle_error("risk_arithmetic_overflow", "margin equity overflow"))?;
    let risk_buffer = equity
        .checked_sub(maintenance_margin)
        .map_err(|_| oracle_error("risk_arithmetic_overflow", "risk buffer overflow"))?;
    let market_available = equity
        .checked_sub(initial_margin)
        .and_then(|value| value.checked_sub(reserved_capacity))
        .and_then(|value| value.checked_sub(cash_reserved_order))
        .map_err(|_| oracle_error("risk_arithmetic_overflow", "available margin overflow"))?;
    // 生产风险计算规则：浮盈不能扩张新开仓购买力，但浮亏和已为负的可用保证金仍按原值报告。
    // 因此仅在市值口径可用保证金为正时扣除未实现浮盈并夹到零，与 StockRiskCalculator 同口径。
    let available = if market_available.minor_units() <= 0 {
        market_available
    } else {
        let unrealized_gain = if cost_basis_equity < equity {
            equity
                .checked_sub(cost_basis_equity)
                .map_err(|_| oracle_error("risk_arithmetic_overflow", "unrealized gain overflow"))?
        } else {
            Money::zero()
        };
        let adjusted = market_available.checked_sub(unrealized_gain).map_err(|_| {
            oracle_error("risk_arithmetic_overflow", "cost-basis available overflow")
        })?;
        Money::from_minor_units(adjusted.minor_units().max(0))
    };
    if risk.long_risk_value() != long_value
        || risk.short_risk_value() != short_value
        || risk.gross_exposure() != gross
        || risk.net_exposure() != net
        || risk.margin_equity() != equity
        || risk.initial_margin() != initial_margin
        || risk.maintenance_margin() != maintenance_margin
        || risk.warning_margin() != warning_margin
        || risk.liquidation_margin() != liquidation_margin
        || risk.risk_buffer() != risk_buffer
        || risk.available_margin() != available
    {
        return Err(oracle_error(
            "risk_equation_mismatch",
            format!("risk aggregate equations differ for account {account_id}"),
        ));
    }
    if risk.can_open_risk()
        != (matches!(
            risk.status(),
            sxb_risk::StockRiskStatusV1::NoExposure | sxb_risk::StockRiskStatusV1::Healthy
        ) && available.minor_units() >= 0)
    {
        return Err(oracle_error(
            "risk_open_flag_mismatch",
            "risk can_open_risk disagrees with status and available margin",
        ));
    }
    Ok(())
}

fn verify_dividend_jobs(
    state: &FinancingDomainState,
    verify_wallet_replay: bool,
) -> Result<(), OracleViolation> {
    let mut max_job_id = 0_u64;
    let mut business_keys = BTreeSet::new();
    let mut operation_ids = BTreeSet::new();
    let mut idempotency_tokens = BTreeSet::new();
    let mut request_fingerprints = BTreeSet::new();
    for (job_id, job) in state.jobs() {
        if *job_id == 0 || *job_id <= max_job_id {
            return Err(oracle_error(
                "dividend_job_id_invalid",
                "dividend job IDs must be strictly increasing and positive",
            ));
        }
        max_job_id = *job_id;
        verify_dividend_job_spec(state, job)?;
        let candidate = job.candidate();
        if candidate.posting_domain() != WALLET_EFFECT_POSTING_DOMAIN_V1
            || candidate.kind() != WalletEffectKindV1::MonthlyReportDividend
            || candidate.account_id() != job.spec().account_id()
            || candidate.amount() != job.spec().amount()
            || candidate.direction() != job.spec().direction()
            || candidate.attempt_number() != job.spec().attempt_number()
        {
            return Err(oracle_error(
                "dividend_candidate_spec_mismatch",
                format!("dividend job {job_id} candidate differs from its frozen spec"),
            ));
        }
        if !business_keys.insert(candidate.business_key().to_owned())
            || !operation_ids.insert(candidate.operation_id().to_owned())
            || !idempotency_tokens.insert(candidate.idempotency_token().to_owned())
            || !request_fingerprints.insert(candidate.request_fingerprint().to_owned())
        {
            return Err(oracle_error(
                "dividend_candidate_duplicate_identity",
                format!("dividend job {job_id} duplicates an existing wallet identity"),
            ));
        }
        if verify_wallet_replay {
            verify_wallet_job_observation(state, *job_id, job)?;
        }
    }
    let expected_next_job_id = if max_job_id == 0 {
        1
    } else {
        max_job_id.checked_add(1).ok_or_else(|| {
            oracle_error(
                "dividend_next_job_id_overflow",
                "next dividend job ID overflowed",
            )
        })?
    };
    if state.next_job_id() != expected_next_job_id {
        return Err(oracle_error(
            "dividend_next_job_id_invalid",
            "next dividend job ID must immediately follow existing jobs",
        ));
    }
    verify_fault_directives(
        state.dividend_fault_template(),
        "shared dividend fault template",
    )?;
    for job in state.jobs().values() {
        verify_fault_directives(job.faults(), "dividend job fault plan")?;
    }
    Ok(())
}

fn verify_wallet_job_observation(
    state: &FinancingDomainState,
    job_id: u64,
    job: &DividendJobRecordV1,
) -> Result<(), OracleViolation> {
    let observed = state.wallet_job_observation(job_id).map_err(|error| {
        oracle_error(
            "dividend_wallet_replay_failed",
            format!("dividend job {job_id} replay failed: {error}"),
        )
    })?;
    let expected = replay_independent_wallet(job).map_err(|detail| {
        oracle_error(
            "dividend_wallet_independent_replay_failed",
            format!("dividend job {job_id} independent replay failed: {detail}"),
        )
    })?;
    if observed != expected {
        return Err(oracle_error(
            "dividend_wallet_observation_mismatch",
            format!(
                "dividend job {job_id} production wallet observation differs from independent replay: observed={observed:?}, expected={expected:?}"
            ),
        ));
    }
    if observed.external_wallet_effect_count > 1
        || observed.external_compensation_count > 1
        || observed.capacity_commit_attempt_count > 1
        || observed.capacity_commit_success_count > 1
    {
        return Err(oracle_error(
            "dividend_wallet_action_repeated",
            format!("dividend job {job_id} applied an external action more than once"),
        ));
    }
    if observed.capacity_committed
        && (observed.state != WalletEffectStateV1::Confirmed
            || observed.confirmed_callback_count == 0)
    {
        return Err(oracle_error(
            "dividend_wallet_commit_without_confirmation",
            format!("dividend job {job_id} committed without confirmation"),
        ));
    }
    Ok(())
}

fn verify_automatic_monthly_report_claims(
    state: &FinancingDomainState,
) -> Result<(), OracleViolation> {
    let mut expected = BTreeSet::new();
    for job in state.jobs().values() {
        let period = parse_dividend_period_key(job.spec().period_key())?;
        let key = (
            job.spec().account_id().to_owned(),
            job.spec().instrument_id().to_owned(),
            period,
        );
        if !expected.insert(key) {
            return Err(oracle_error(
                "monthly_report_claim_duplicate",
                "multiple dividend jobs map to one monthly report domain claim",
            ));
        }
        let claim = state
            .automatic_monthly_reports()
            .monthly_claim(job.spec().account_id(), job.spec().instrument_id(), period)
            .ok_or_else(|| {
                oracle_error(
                    "monthly_report_claim_missing",
                    "dividend job lacks its monthly report domain claim",
                )
            })?;
        let expected_reporting_day = job.spec().reporting_day();
        let resolved_period = expected_reporting_day
            .checked_div(30)
            .and_then(|value| value.checked_sub(1))
            .ok_or_else(|| {
                oracle_error(
                    "monthly_report_day_invalid",
                    "monthly report reporting day does not resolve a closed period",
                )
            })?;
        let expected_payable = job.spec().direction() == WalletEffectDirectionV1::DebitWallet;
        if claim.account_id() != job.spec().account_id()
            || claim.instrument_id() != job.spec().instrument_id()
            || claim.period() != period
            || resolved_period != period
            || claim.record_day() != expected_reporting_day
            || claim.pay_day() != expected_reporting_day
            || claim.signed_units() != job.spec().signed_units()
            || claim.clean_mark_raw() != job.spec().clean_mark_raw()
            || claim.amount_minor_units() != job.spec().amount().minor_units()
            || claim.payable() != expected_payable
            || claim.policy_version() != job.spec().policy_version()
            || !is_sha256_hex(claim.payload_hash())
        {
            return Err(oracle_error(
                "monthly_report_claim_mismatch",
                "monthly report domain claim differs from independent job terms",
            ));
        }
    }
    if state.automatic_monthly_reports().claim_count() != expected.len() {
        return Err(oracle_error(
            "monthly_report_claim_set_mismatch",
            "monthly report domain claim count differs from committed jobs",
        ));
    }
    Ok(())
}

fn parse_dividend_period_key(period_key: &str) -> Result<u64, OracleViolation> {
    let suffix = period_key.strip_prefix("dividend-period-").ok_or_else(|| {
        oracle_error(
            "dividend_period_key_invalid",
            "dividend job period key lacks the frozen prefix",
        )
    })?;
    if suffix.len() != 16
        || !suffix
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(oracle_error(
            "dividend_period_key_invalid",
            "dividend job period key is not 16 lower-case hexadecimal digits",
        ));
    }
    let period = u64::from_str_radix(suffix, 16).map_err(|_| {
        oracle_error(
            "dividend_period_key_invalid",
            "dividend job period key does not parse",
        )
    })?;
    if format!("{period:016x}") != suffix {
        return Err(oracle_error(
            "dividend_period_key_invalid",
            "dividend job period key is not canonical",
        ));
    }
    Ok(period)
}

fn verify_wallet_short_owner(state: &FinancingDomainState) -> Result<(), OracleViolation> {
    let trace = state.wallet_short_trace();
    let status = state.wallet_short_status();
    let Some(trace) = trace else {
        if status.is_some() {
            return Err(oracle_error(
                "wallet_short_untraced_state",
                "wallet short owner has state without a recovery trace",
            ));
        }
        return Ok(());
    };
    if trace.actions.len() != state.wallet_short_trace_len() {
        return Err(oracle_error(
            "wallet_short_trace_length_mismatch",
            "wallet short trace length differs from state projection",
        ));
    }
    let Some(first) = trace.actions.first() else {
        return Err(oracle_error(
            "wallet_short_trace_empty",
            "wallet short trace exists without a prepare action",
        ));
    };
    let WalletShortTraceActionV1::Prepare {
        request,
        base_fence,
        ..
    } = first
    else {
        return Err(oracle_error(
            "wallet_short_trace_order_invalid",
            "wallet short trace does not begin with prepare",
        ));
    };
    let mut expected = ExpectedWalletShortTraceV1::Pending;
    let mut compensation_requests = 0_usize;
    for (index, action) in trace.actions.iter().enumerate() {
        match action {
            WalletShortTraceActionV1::Prepare { .. } => {
                if index != 0 {
                    return Err(oracle_error(
                        "wallet_short_duplicate_prepare",
                        "wallet short trace contains more than one prepare",
                    ));
                }
            }
            WalletShortTraceActionV1::CompleteEffect { callback, .. } => {
                expected = apply_expected_wallet_short_effect(&expected, callback)?;
            }
            WalletShortTraceActionV1::RequestCompensation => {
                let ExpectedWalletShortTraceV1::Recovery {
                    host_confirmed: true,
                    compensation_requested: false,
                    compensation_applied: false,
                    completed_seen: false,
                } = expected
                else {
                    return Err(oracle_error(
                        "wallet_short_compensation_unexpected",
                        "wallet short compensation request is outside the allowed transition",
                    ));
                };
                compensation_requests = compensation_requests.checked_add(1).ok_or_else(|| {
                    oracle_error(
                        "wallet_short_compensation_count_overflow",
                        "wallet short compensation count overflow",
                    )
                })?;
                expected = ExpectedWalletShortTraceV1::Recovery {
                    host_confirmed: true,
                    compensation_requested: true,
                    compensation_applied: false,
                    completed_seen: false,
                };
            }
            WalletShortTraceActionV1::CompleteCompensation { callback, .. } => {
                let ExpectedWalletShortTraceV1::Recovery {
                    host_confirmed: true,
                    compensation_requested: true,
                    compensation_applied: false,
                    completed_seen: false,
                } = expected
                else {
                    return Err(oracle_error(
                        "wallet_short_compensation_completion_unexpected",
                        "wallet short compensation completion is outside the allowed transition",
                    ));
                };
                expected = ExpectedWalletShortTraceV1::Recovery {
                    host_confirmed: true,
                    compensation_requested: true,
                    compensation_applied: callback.outcome()
                        == WalletEffectCallbackOutcomeV1::Compensated,
                    completed_seen: true,
                };
            }
        }
    }
    let Some(status) = status else {
        return Err(oracle_error(
            "wallet_short_status_missing",
            "wallet short trace exists while production owner reports no status",
        ));
    };
    if status.request_id() != request.request_id()
        || status.account_id() != request.account_id()
        || status.mode() != request.mode()
        || status.requested_amount() != request.requested_amount()
        || status.operation_id().is_empty()
        || status.attempt_id().is_empty()
        || status.idempotency_token().is_empty()
        || status.request_fingerprint().is_empty()
        || base_fence.generation().is_empty()
    {
        return Err(oracle_error(
            "wallet_short_identity_mismatch",
            "wallet short status identity differs from its frozen prepare trace",
        ));
    }
    let compensation_requested = compensation_requests == 1;
    if compensation_requests > 1 || trace.last_compensation.is_some() != compensation_requested {
        return Err(oracle_error(
            "wallet_short_compensation_identity_mismatch",
            "wallet short compensation identity does not match its single request",
        ));
    }
    match expected {
        ExpectedWalletShortTraceV1::Pending => {
            if status.kind() != WalletShortTransactionStatusKindV1::HostEffectPending
                || status.compensation_allowed()
                || status.compensation_applied()
            {
                return Err(oracle_error(
                    "wallet_short_pending_status_mismatch",
                    "wallet short pending trace differs from production status",
                ));
            }
        }
        ExpectedWalletShortTraceV1::Recovery {
            host_confirmed,
            compensation_requested,
            compensation_applied,
            ..
        } => {
            if status.kind() != WalletShortTransactionStatusKindV1::RecoveryRequired
                || status.compensation_allowed() != (host_confirmed && !compensation_requested)
                || status.compensation_applied() != compensation_applied
            {
                return Err(oracle_error(
                    "wallet_short_recovery_status_mismatch",
                    "wallet short recovery trace differs from production status",
                ));
            }
        }
    }
    Ok(())
}

#[derive(Clone, Copy)]
enum ExpectedWalletShortTraceV1 {
    Pending,
    Recovery {
        host_confirmed: bool,
        compensation_requested: bool,
        compensation_applied: bool,
        completed_seen: bool,
    },
}

fn apply_expected_wallet_short_effect(
    expected: &ExpectedWalletShortTraceV1,
    callback: &WalletEffectCallbackV1,
) -> Result<ExpectedWalletShortTraceV1, OracleViolation> {
    match expected {
        ExpectedWalletShortTraceV1::Pending => match callback.outcome() {
            WalletEffectCallbackOutcomeV1::Confirmed => Ok(ExpectedWalletShortTraceV1::Recovery {
                host_confirmed: true,
                compensation_requested: false,
                compensation_applied: false,
                completed_seen: false,
            }),
            WalletEffectCallbackOutcomeV1::Unknown => Ok(ExpectedWalletShortTraceV1::Recovery {
                host_confirmed: false,
                compensation_requested: false,
                compensation_applied: false,
                completed_seen: false,
            }),
            WalletEffectCallbackOutcomeV1::Failed | WalletEffectCallbackOutcomeV1::Compensated => {
                Err(oracle_error(
                    "wallet_short_terminal_effect_traced",
                    "terminal non-recovery callback cannot remain in the recovery trace",
                ))
            }
        },
        ExpectedWalletShortTraceV1::Recovery {
            host_confirmed: false,
            compensation_requested: false,
            compensation_applied: false,
            completed_seen: false,
        } if callback.outcome() == WalletEffectCallbackOutcomeV1::Confirmed => {
            Ok(ExpectedWalletShortTraceV1::Recovery {
                host_confirmed: true,
                compensation_requested: false,
                compensation_applied: false,
                completed_seen: false,
            })
        }
        ExpectedWalletShortTraceV1::Recovery { .. } => Err(oracle_error(
            "wallet_short_duplicate_effect_traced",
            "callback that cannot change recovery state was recorded in trace",
        )),
    }
}

fn verify_dividend_job_spec(
    state: &FinancingDomainState,
    job: &DividendJobRecordV1,
) -> Result<(), OracleViolation> {
    let spec = job.spec();
    if spec.yield_ppm() != EXPECTED_DIVIDEND_YIELD_PPM
        || spec.policy_version() != EXPECTED_MONTHLY_DIVIDEND_POLICY
        || spec.attempt_number() == 0
        || spec.reporting_day() < 30
        || !is_dividend_period_key(spec.period_key())
        || !state.snapshot().account_ids().contains(spec.account_id())
        || !state
            .market()
            .view()
            .contains_instrument(spec.instrument_id())
    {
        return Err(oracle_error(
            "dividend_spec_binding_invalid",
            "dividend job spec has invalid policy, identity, or format",
        ));
    }
    let expected_amount = independent_dividend_amount(spec.signed_units(), spec.clean_mark_raw())
        .map_err(|detail| oracle_error("dividend_amount_invalid", detail))?;
    let expected_direction = if spec.signed_units() < 0 {
        WalletEffectDirectionV1::DebitWallet
    } else {
        WalletEffectDirectionV1::CreditWallet
    };
    if expected_amount != spec.amount().minor_units() || expected_direction != spec.direction() {
        return Err(oracle_error(
            "dividend_spec_amount_mismatch",
            "dividend job amount or direction differs from independent recomputation",
        ));
    }
    Ok(())
}

fn replay_independent_wallet(
    job: &DividendJobRecordV1,
) -> Result<WalletEffectJobObservationV1, String> {
    let mut expected = WalletEffectJobObservationV1 {
        state: WalletEffectStateV1::Pending,
        candidate_present: true,
        capacity_commit_attempted: false,
        capacity_committed: false,
        compensation_requested: false,
        external_wallet_effect_count: 0,
        external_compensation_count: 0,
        capacity_commit_attempt_count: 0,
        capacity_commit_success_count: 0,
        confirmed_callback_count: 0,
        failed_callback_count: 0,
        unknown_result_count: 0,
        compensated_callback_count: 0,
        contradictory_callback_count: 0,
        recovery_entry_count: 0,
        duplicate_callback_count: 0,
        duplicate_delivery_count: 0,
        reordered_delivery_count: 0,
        crash: None,
    };
    let mut crash: Option<(u64, WalletEffectFaultPointV1)> = None;
    let mut compensation_evidence_seen = false;
    for (index, action) in job.actions().iter().enumerate() {
        let step = u64::try_from(index)
            .ok()
            .and_then(|value| value.checked_add(1))
            .ok_or_else(|| "wallet action step overflow".to_owned())?;
        if matches!(action, WalletEffectSimulationCommandV1::RecoverFromCrash) {
            if crash.take().is_none() {
                return Err("recovery action logged without a crash".to_owned());
            }
            if matches!(
                expected.state,
                WalletEffectStateV1::Requested | WalletEffectStateV1::CompensationRequested
            ) {
                expected.state = WalletEffectStateV1::RecoveryRequired;
                increment_u32(
                    &mut expected.unknown_result_count,
                    "unknown result counter overflow",
                )?;
                increment_u32(
                    &mut expected.recovery_entry_count,
                    "recovery entry counter overflow",
                )?;
            }
            continue;
        }
        if crash.is_some() {
            return Err("non-recovery wallet action logged while crashed".to_owned());
        }
        if let Some(point) = before_crash_point(action) {
            if fault_scheduled(job, step, point) {
                crash = Some((step, point));
                continue;
            }
        }
        let previous_state = expected.state;
        match action {
            WalletEffectSimulationCommandV1::RequestHostEffect => {
                if expected.state == WalletEffectStateV1::Pending {
                    expected.state = WalletEffectStateV1::Requested;
                    increment_u32(
                        &mut expected.external_wallet_effect_count,
                        "host effect counter overflow",
                    )?;
                }
            }
            WalletEffectSimulationCommandV1::DeliverCallbacks { outcomes } => {
                let reordered =
                    fault_scheduled(job, step, WalletEffectFaultPointV1::CallbackOutOfOrder);
                let duplicate =
                    fault_scheduled(job, step, WalletEffectFaultPointV1::CallbackDuplicate);
                let mut delivered = outcomes.clone();
                if reordered {
                    delivered.reverse();
                }
                if duplicate {
                    let first = delivered
                        .first()
                        .copied()
                        .ok_or_else(|| "empty callback batch in wallet log".to_owned())?;
                    delivered.insert(1, first);
                }
                for (delivery_index, outcome) in delivered.into_iter().enumerate() {
                    if reordered {
                        increment_u32(
                            &mut expected.reordered_delivery_count,
                            "reordered delivery counter overflow",
                        )?;
                    }
                    if duplicate && delivery_index == 1 {
                        increment_u32(
                            &mut expected.duplicate_delivery_count,
                            "duplicate delivery counter overflow",
                        )?;
                    }
                    apply_callback(&mut expected, outcome, &mut compensation_evidence_seen)?;
                }
            }
            WalletEffectSimulationCommandV1::CommitCapacity(mode) => {
                if expected.state == WalletEffectStateV1::Confirmed
                    && !expected.capacity_committed
                    && expected.candidate_present
                {
                    expected.candidate_present = false;
                    expected.capacity_commit_attempted = true;
                    increment_u32(
                        &mut expected.capacity_commit_attempt_count,
                        "commit attempt counter overflow",
                    )?;
                    match mode {
                        WalletEffectCommitModeV1::Success => {
                            expected.capacity_committed = true;
                            increment_u32(
                                &mut expected.capacity_commit_success_count,
                                "commit success counter overflow",
                            )?;
                        }
                        WalletEffectCommitModeV1::Failure | WalletEffectCommitModeV1::Panic => {
                            expected.capacity_committed = false;
                            expected.state = WalletEffectStateV1::RecoveryRequired;
                        }
                    }
                }
            }
            WalletEffectSimulationCommandV1::RequestCompensation => {
                if !expected.capacity_committed
                    && !expected.compensation_requested
                    && matches!(
                        expected.state,
                        WalletEffectStateV1::Confirmed | WalletEffectStateV1::RecoveryRequired
                    )
                {
                    expected.compensation_requested = true;
                    expected.state = WalletEffectStateV1::CompensationRequested;
                    increment_u32(
                        &mut expected.external_compensation_count,
                        "compensation request counter overflow",
                    )?;
                }
            }
            WalletEffectSimulationCommandV1::MarkResultUnknown => match expected.state {
                WalletEffectStateV1::Requested
                | WalletEffectStateV1::Confirmed
                | WalletEffectStateV1::Failed
                | WalletEffectStateV1::CompensationRequested => {
                    expected.state = WalletEffectStateV1::RecoveryRequired;
                    increment_u32(
                        &mut expected.unknown_result_count,
                        "unknown marker counter overflow",
                    )?;
                }
                WalletEffectStateV1::Compensated => {
                    increment_u32(
                        &mut expected.contradictory_callback_count,
                        "contradictory callback counter overflow",
                    )?;
                }
                WalletEffectStateV1::Pending | WalletEffectStateV1::RecoveryRequired => {}
            },
            WalletEffectSimulationCommandV1::RecoverFromCrash => {}
        }
        if previous_state != WalletEffectStateV1::RecoveryRequired
            && expected.state == WalletEffectStateV1::RecoveryRequired
        {
            increment_u32(
                &mut expected.recovery_entry_count,
                "recovery entry counter overflow",
            )?;
        }
        if let Some(point) = after_crash_point(action) {
            if fault_scheduled(job, step, point) {
                crash = Some((step, point));
            }
        }
    }
    expected.crash = crash.map(|(step, point)| WalletEffectCrashRecordV1 {
        step,
        clock_now: 0,
        point,
    });
    Ok(expected)
}

fn apply_callback(
    expected: &mut WalletEffectJobObservationV1,
    outcome: WalletEffectCallbackOutcomeV1,
    compensation_evidence_seen: &mut bool,
) -> Result<(), String> {
    let before_capacity_attempted = expected.capacity_commit_attempted;
    let disposition = match expected.state {
        WalletEffectStateV1::Pending => CallbackDisposition::Rejected,
        WalletEffectStateV1::Requested => {
            expected.state = match outcome {
                WalletEffectCallbackOutcomeV1::Confirmed => WalletEffectStateV1::Confirmed,
                WalletEffectCallbackOutcomeV1::Failed => WalletEffectStateV1::Failed,
                WalletEffectCallbackOutcomeV1::Unknown => WalletEffectStateV1::RecoveryRequired,
                WalletEffectCallbackOutcomeV1::Compensated => {
                    *compensation_evidence_seen = true;
                    WalletEffectStateV1::RecoveryRequired
                }
            };
            CallbackDisposition::Applied
        }
        WalletEffectStateV1::Confirmed => match outcome {
            WalletEffectCallbackOutcomeV1::Confirmed => CallbackDisposition::DuplicateIgnored,
            WalletEffectCallbackOutcomeV1::Failed | WalletEffectCallbackOutcomeV1::Unknown => {
                expected.state = WalletEffectStateV1::RecoveryRequired;
                CallbackDisposition::Applied
            }
            WalletEffectCallbackOutcomeV1::Compensated if expected.capacity_committed => {
                expected.state = WalletEffectStateV1::RecoveryRequired;
                CallbackDisposition::Applied
            }
            WalletEffectCallbackOutcomeV1::Compensated => {
                *compensation_evidence_seen = true;
                expected.state = WalletEffectStateV1::RecoveryRequired;
                CallbackDisposition::Applied
            }
        },
        WalletEffectStateV1::Failed => match outcome {
            WalletEffectCallbackOutcomeV1::Failed => CallbackDisposition::DuplicateIgnored,
            WalletEffectCallbackOutcomeV1::Confirmed
            | WalletEffectCallbackOutcomeV1::Unknown
            | WalletEffectCallbackOutcomeV1::Compensated => {
                if outcome == WalletEffectCallbackOutcomeV1::Compensated {
                    *compensation_evidence_seen = true;
                }
                expected.state = WalletEffectStateV1::RecoveryRequired;
                CallbackDisposition::Applied
            }
        },
        WalletEffectStateV1::Compensated => {
            if outcome == WalletEffectCallbackOutcomeV1::Compensated {
                CallbackDisposition::DuplicateIgnored
            } else {
                increment_u32(
                    &mut expected.contradictory_callback_count,
                    "contradictory callback counter overflow",
                )?;
                CallbackDisposition::Rejected
            }
        }
        WalletEffectStateV1::CompensationRequested => {
            expected.state = if outcome == WalletEffectCallbackOutcomeV1::Compensated {
                expected.candidate_present = false;
                WalletEffectStateV1::Compensated
            } else {
                WalletEffectStateV1::RecoveryRequired
            };
            CallbackDisposition::Applied
        }
        WalletEffectStateV1::RecoveryRequired => {
            if before_capacity_attempted && outcome != WalletEffectCallbackOutcomeV1::Compensated {
                CallbackDisposition::DuplicateIgnored
            } else if before_capacity_attempted
                || expected.compensation_requested
                || *compensation_evidence_seen
            {
                if outcome == WalletEffectCallbackOutcomeV1::Compensated {
                    if expected.compensation_requested {
                        *compensation_evidence_seen = true;
                        expected.candidate_present = false;
                        expected.state = WalletEffectStateV1::Compensated;
                        CallbackDisposition::Applied
                    } else {
                        increment_u32(
                            &mut expected.contradictory_callback_count,
                            "contradictory callback counter overflow",
                        )?;
                        CallbackDisposition::Rejected
                    }
                } else {
                    CallbackDisposition::DuplicateIgnored
                }
            } else {
                match outcome {
                    WalletEffectCallbackOutcomeV1::Confirmed => {
                        expected.state = WalletEffectStateV1::Confirmed;
                        CallbackDisposition::Applied
                    }
                    WalletEffectCallbackOutcomeV1::Failed => {
                        expected.state = WalletEffectStateV1::Failed;
                        CallbackDisposition::Applied
                    }
                    WalletEffectCallbackOutcomeV1::Compensated => {
                        *compensation_evidence_seen = true;
                        expected.state = WalletEffectStateV1::RecoveryRequired;
                        CallbackDisposition::Applied
                    }
                    WalletEffectCallbackOutcomeV1::Unknown => CallbackDisposition::DuplicateIgnored,
                }
            }
        }
    };
    match disposition {
        CallbackDisposition::Applied => match outcome {
            WalletEffectCallbackOutcomeV1::Confirmed => increment_u32(
                &mut expected.confirmed_callback_count,
                "confirmed callback counter overflow",
            )?,
            WalletEffectCallbackOutcomeV1::Failed => increment_u32(
                &mut expected.failed_callback_count,
                "failed callback counter overflow",
            )?,
            WalletEffectCallbackOutcomeV1::Unknown => increment_u32(
                &mut expected.unknown_result_count,
                "unknown callback counter overflow",
            )?,
            WalletEffectCallbackOutcomeV1::Compensated => increment_u32(
                &mut expected.compensated_callback_count,
                "compensated callback counter overflow",
            )?,
        },
        CallbackDisposition::DuplicateIgnored => increment_u32(
            &mut expected.duplicate_callback_count,
            "duplicate callback counter overflow",
        )?,
        CallbackDisposition::Rejected => {}
    }
    Ok(())
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum CallbackDisposition {
    Applied,
    DuplicateIgnored,
    Rejected,
}

fn before_crash_point(
    action: &WalletEffectSimulationCommandV1,
) -> Option<WalletEffectFaultPointV1> {
    match action {
        WalletEffectSimulationCommandV1::RequestHostEffect => {
            Some(WalletEffectFaultPointV1::BeforeHostEffect)
        }
        WalletEffectSimulationCommandV1::DeliverCallbacks { .. } => {
            Some(WalletEffectFaultPointV1::BeforeCallbacks)
        }
        WalletEffectSimulationCommandV1::CommitCapacity(_) => {
            Some(WalletEffectFaultPointV1::BeforeCapacityCommit)
        }
        WalletEffectSimulationCommandV1::RequestCompensation => {
            Some(WalletEffectFaultPointV1::BeforeCompensation)
        }
        WalletEffectSimulationCommandV1::MarkResultUnknown => {
            Some(WalletEffectFaultPointV1::BeforeUnknownResult)
        }
        WalletEffectSimulationCommandV1::RecoverFromCrash => None,
    }
}

fn after_crash_point(action: &WalletEffectSimulationCommandV1) -> Option<WalletEffectFaultPointV1> {
    match action {
        WalletEffectSimulationCommandV1::RequestHostEffect => {
            Some(WalletEffectFaultPointV1::AfterHostEffect)
        }
        WalletEffectSimulationCommandV1::DeliverCallbacks { .. } => {
            Some(WalletEffectFaultPointV1::AfterCallbacks)
        }
        WalletEffectSimulationCommandV1::CommitCapacity(_) => {
            Some(WalletEffectFaultPointV1::AfterCapacityCommit)
        }
        WalletEffectSimulationCommandV1::RequestCompensation => {
            Some(WalletEffectFaultPointV1::AfterCompensation)
        }
        WalletEffectSimulationCommandV1::MarkResultUnknown => {
            Some(WalletEffectFaultPointV1::AfterUnknownResult)
        }
        WalletEffectSimulationCommandV1::RecoverFromCrash => None,
    }
}

fn fault_scheduled(job: &DividendJobRecordV1, step: u64, point: WalletEffectFaultPointV1) -> bool {
    job.faults()
        .iter()
        .any(|directive| directive.step == step && directive.point == point)
}

fn verify_fault_directives(
    directives: &[crate::margin_short_dividend::DividendWalletFaultDirectiveV1],
    label: &str,
) -> Result<(), OracleViolation> {
    let mut seen = BTreeSet::new();
    for directive in directives {
        if directive.step == 0 || !seen.insert((directive.step, directive.point)) {
            return Err(oracle_error(
                "dividend_fault_directive_invalid",
                format!("{label} contains a zero or duplicate directive"),
            ));
        }
    }
    Ok(())
}

fn verify_transition_specific(
    before: &FinancingDomainState,
    command: &FinancingCommandV1,
    after: &FinancingDomainState,
) -> Result<(), OracleViolation> {
    if !matches!(
        command,
        FinancingCommandV1::RefreshQuotes { .. }
            | FinancingCommandV1::AdvanceTick { .. }
            | FinancingCommandV1::AdvanceDays { .. }
    ) && before.market() != after.market()
    {
        return Err(oracle_error(
            "financing_non_market_command_mutated_market",
            "non-market financing command changed the unique market owner",
        ));
    }
    match command {
        FinancingCommandV1::RefreshQuotes { clean_marks, .. } => {
            if before.snapshot() != after.snapshot()
                || before.market().ledger_tick() != after.market().ledger_tick()
                || before.market().clock().position() != after.market().clock().position()
                || before.market().clock().is_closed() != after.market().clock().is_closed()
                || before.market().impact_policy() != after.market().impact_policy()
                || before.market().receipts() != after.market().receipts()
                || before.market().official_close_history()
                    != after.market().official_close_history()
                || !jobs_and_identity_unchanged(before, after)
            {
                return Err(oracle_error(
                    "refresh_quotes_unexpected_mutation",
                    "quote refresh changed non-market state",
                ));
            }
            let changed = clean_marks.iter().enumerate().any(|(index, mark)| {
                before
                    .market()
                    .view()
                    .quote(crate::domain::DOMAIN_INSTRUMENT_IDS[index])
                    .is_some_and(|quote| quote.clean_mark().raw() != *mark)
            });
            if !changed && before.market() != after.market() {
                return Err(oracle_error(
                    "refresh_market_noop_mismatch",
                    "unchanged quote refresh altered the market owner",
                ));
            }
            for (index, instrument_id) in crate::domain::DOMAIN_INSTRUMENT_IDS
                .iter()
                .copied()
                .enumerate()
            {
                let before_lane = before
                    .market()
                    .clock()
                    .lanes()
                    .current_market_state(instrument_id)
                    .ok_or_else(|| {
                        oracle_error("refresh_prior_lane_missing", "prior market lane is missing")
                    })?;
                let after_lane = after
                    .market()
                    .clock()
                    .lanes()
                    .current_market_state(instrument_id)
                    .ok_or_else(|| {
                        oracle_error("refresh_quote_missing", "refreshed quote is missing")
                    })?;
                let mark = clean_marks.get(index).copied().ok_or_else(|| {
                    oracle_error("refresh_quote_missing_mark", "command mark slot is missing")
                })?;
                let mark_changed = before_lane.snapshot().clean_mark().raw() != mark;
                let expected_day_state = if mark_changed {
                    let next_version = before_lane
                        .day_state()
                        .state_version()
                        .checked_add(1)
                        .ok_or_else(|| {
                            oracle_error(
                                "refresh_day_state_overflow",
                                "market day-state version overflow",
                            )
                        })?;
                    before_lane
                        .day_state()
                        .with_progress(
                            before_lane.day_state().daily_player_consumed(),
                            before_lane.day_state().tick_consumed().to_vec(),
                            before_lane.day_state().tick_cursor(),
                            before_lane.day_state().last_committed_fill_seq(),
                            next_version,
                        )
                        .map_err(|error| {
                            oracle_error(
                                "refresh_day_state_projection",
                                format!("failed to project refreshed day state: {error}"),
                            )
                        })?
                } else {
                    before_lane.day_state().clone()
                };
                let expected_snapshot_version = if mark_changed {
                    before_lane
                        .snapshot()
                        .state_version()
                        .checked_add(1)
                        .ok_or_else(|| {
                            oracle_error(
                                "refresh_snapshot_version_overflow",
                                "market snapshot version overflow",
                            )
                        })?
                } else {
                    before_lane.snapshot().state_version()
                };
                if after_lane.day_state() != &expected_day_state
                    || before_lane.impact_state() != after_lane.impact_state()
                    || before_lane.instrument_status() != after_lane.instrument_status()
                    || before_lane.availability() != after_lane.availability()
                    || after_lane.snapshot().state_version() != expected_snapshot_version
                {
                    return Err(oracle_error(
                        "refresh_lane_state_mutated",
                        "quote refresh changed lane budget, impact, status, availability, or versions",
                    ));
                }
                let quote = after_lane.snapshot();
                if quote.clean_mark().raw() != mark
                    || quote.day_id() != after.market().clock().day_id()
                    || quote.tick() != after.market().view().local_tick()
                {
                    return Err(oracle_error(
                        "refresh_quote_fields_mismatch",
                        "committed quote differs from refresh command or market clock",
                    ));
                }
            }
        }
        FinancingCommandV1::AdvanceTick { sequence } => {
            verify_advance_tick_transition(before, after, *sequence)?;
        }
        FinancingCommandV1::AdvanceDays { days, .. } => {
            let ticks_per_day = u64::from(before.market().view().ticks_per_day());
            let tick_delta = u64::from(*days).checked_mul(ticks_per_day).ok_or_else(|| {
                oracle_error("advance_days_overflow", "expected tick delta overflow")
            })?;
            let expected_tick = before
                .market()
                .ledger_tick()
                .checked_add(tick_delta)
                .ok_or_else(|| {
                    oracle_error("advance_days_overflow", "expected final tick overflow")
                })?;
            let expected_day = before
                .market()
                .clock()
                .day_id()
                .checked_add(u64::from(*days))
                .ok_or_else(|| {
                    oracle_error("advance_days_overflow", "expected final day overflow")
                })?;
            let expected_receipts = before
                .market()
                .receipts()
                .len()
                .checked_add(usize::try_from(tick_delta).map_err(|_| {
                    oracle_error("advance_days_receipt_overflow", "tick delta exceeds usize")
                })?)
                .ok_or_else(|| {
                    oracle_error("advance_days_receipt_overflow", "receipt count overflow")
                })?;
            if after.market().ledger_tick() != expected_tick
                || after.market().clock().day_id() != expected_day
                || after.market().view().local_tick() != before.market().view().local_tick()
                || after.market().clock().is_closed()
                || after.market().receipts().len() != expected_receipts
                || !jobs_and_identity_unchanged(before, after)
                || !history_is_contained(before, after)
            {
                return Err(oracle_error(
                    "advance_days_transition_mismatch",
                    "advance-days changed forbidden state or final clock",
                ));
            }
            let before_fills = fill_id_set(before.snapshot());
            let after_fills = fill_id_set(after.snapshot());
            if !after_fills.is_superset(&before_fills) {
                return Err(oracle_error(
                    "advance_days_removed_fill_evidence",
                    "advance-days batch removed committed fill evidence",
                ));
            }
            for fill_id in after_fills.difference(&before_fills) {
                let fill = after
                    .snapshot()
                    .orders()
                    .fills()
                    .iter()
                    .find(|candidate| candidate.command().fill_id() == *fill_id)
                    .ok_or_else(|| {
                        oracle_error(
                            "advance_days_fill_missing",
                            format!("batch fill {fill_id} lacks evidence"),
                        )
                    })?;
                let fill_tick = fill.command().proposal().tick();
                if fill_tick < before.market().ledger_tick()
                    || fill_tick >= after.market().ledger_tick()
                {
                    return Err(oracle_error(
                        "advance_days_fill_tick_mismatch",
                        format!("batch fill {fill_id} tick is outside the batch interval"),
                    ));
                }
            }
        }
        FinancingCommandV1::SubmitMarginLong {
            sequence,
            account_index,
            instrument_index,
            limit_price_raw,
            quantity_units,
            leverage_half_units,
        } => verify_submission_transition(
            before,
            after,
            *sequence,
            *account_index,
            *instrument_index,
            OrderSide::Buy,
            *limit_price_raw,
            *quantity_units,
            Some(*leverage_half_units),
            ReservationKind::OpenMarginLong,
        )?,
        FinancingCommandV1::SubmitOpenShort {
            sequence,
            account_index,
            instrument_index,
            limit_price_raw,
            quantity_units,
        } => verify_submission_transition(
            before,
            after,
            *sequence,
            *account_index,
            *instrument_index,
            OrderSide::Sell,
            *limit_price_raw,
            *quantity_units,
            None,
            ReservationKind::OpenShort,
        )?,
        FinancingCommandV1::SubmitCloseShort {
            sequence,
            account_index,
            instrument_index,
            limit_price_raw,
            quantity_units,
        } => verify_submission_transition(
            before,
            after,
            *sequence,
            *account_index,
            *instrument_index,
            OrderSide::Buy,
            *limit_price_raw,
            *quantity_units,
            None,
            ReservationKind::CloseShort,
        )?,
        FinancingCommandV1::CancelOrder { .. } => {
            if !jobs_and_identity_unchanged(before, after) || !history_is_contained(before, after) {
                return Err(oracle_error(
                    "cancel_order_transition_mismatch",
                    "cancel order changed jobs or removed historical evidence",
                ));
            }
        }
        FinancingCommandV1::AccrueBorrowFee {
            account_index,
            instrument_index,
            borrow_ordinal,
            ..
        } => verify_borrow_fee_transition(
            before,
            after,
            account_id_oracle(*account_index)?,
            instrument_id_oracle(*instrument_index)?,
            *borrow_ordinal,
        )?,
        FinancingCommandV1::RecallBorrow {
            account_index,
            instrument_index,
            borrow_ordinal,
            buy_in_window_ticks,
            ..
        } => verify_recall_transition(
            before,
            after,
            account_id_oracle(*account_index)?,
            instrument_id_oracle(*instrument_index)?,
            *borrow_ordinal,
            *buy_in_window_ticks,
        )?,
        FinancingCommandV1::ExecuteBuyIn {
            account_index,
            instrument_index,
            borrow_ordinal,
            ..
        } => verify_buy_in_transition(
            before,
            after,
            account_id_oracle(*account_index)?,
            instrument_id_oracle(*instrument_index)?,
            *borrow_ordinal,
        )?,
        FinancingCommandV1::QueueDividends {
            account_index,
            period_index,
            attempt_number,
            ..
        } => {
            let reporting_day = period_index
                .checked_add(1)
                .and_then(|value| value.checked_mul(30))
                .ok_or_else(|| {
                    oracle_error("monthly_report_day_overflow", "monthly report day overflow")
                })?;
            verify_queue_dividends_transition(
                before,
                after,
                account_id_oracle(*account_index)?,
                *period_index,
                reporting_day,
                *attempt_number,
            )?;
        }
        FinancingCommandV1::WalletRequestHostEffect { job_id, .. } => verify_wallet_transition(
            before,
            after,
            *job_id,
            WalletEffectSimulationCommandV1::RequestHostEffect,
        )?,
        FinancingCommandV1::WalletDeliverCallbacks {
            job_id, outcomes, ..
        } => verify_wallet_transition(
            before,
            after,
            *job_id,
            WalletEffectSimulationCommandV1::DeliverCallbacks {
                outcomes: outcomes.clone(),
            },
        )?,
        FinancingCommandV1::WalletCommitCapacity { job_id, mode, .. } => verify_wallet_transition(
            before,
            after,
            *job_id,
            WalletEffectSimulationCommandV1::CommitCapacity(*mode),
        )?,
        FinancingCommandV1::WalletRequestCompensation { job_id, .. } => verify_wallet_transition(
            before,
            after,
            *job_id,
            WalletEffectSimulationCommandV1::RequestCompensation,
        )?,
        FinancingCommandV1::WalletMarkResultUnknown { job_id, .. } => verify_wallet_transition(
            before,
            after,
            *job_id,
            WalletEffectSimulationCommandV1::MarkResultUnknown,
        )?,
        FinancingCommandV1::WalletRecoverCrash { job_id, .. } => verify_wallet_transition(
            before,
            after,
            *job_id,
            WalletEffectSimulationCommandV1::RecoverFromCrash,
        )?,
        FinancingCommandV1::QueueMonthlyReport {
            account_index,
            reporting_day,
            month_boundary_observed,
            attempt_number,
            ..
        } => {
            if !month_boundary_observed || *reporting_day < 30 {
                return Err(oracle_error(
                    "monthly_report_boundary_invalid",
                    "successful monthly report claim must use a valid close boundary",
                ));
            }
            let period = reporting_day
                .checked_div(30)
                .and_then(|value| value.checked_sub(1))
                .ok_or_else(|| {
                    oracle_error(
                        "monthly_report_period_underflow",
                        "monthly report period underflow",
                    )
                })?;
            verify_queue_dividends_transition(
                before,
                after,
                account_id_oracle(*account_index)?,
                period,
                *reporting_day,
                *attempt_number,
            )?;
        }
        FinancingCommandV1::WalletShortPrepare { .. }
        | FinancingCommandV1::WalletShortCompleteEffect { .. }
        | FinancingCommandV1::WalletShortRequestCompensation { .. }
        | FinancingCommandV1::WalletShortCompleteCompensation { .. } => {
            verify_wallet_short_transition(before, command, after)?;
        }
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn verify_submission_transition(
    before: &FinancingDomainState,
    after: &FinancingDomainState,
    sequence: u64,
    account_index: u8,
    instrument_index: u8,
    side: OrderSide,
    limit_price_raw: i64,
    quantity_units: i64,
    leverage_half_units: Option<u8>,
    expected_kind: ReservationKind,
) -> Result<(), OracleViolation> {
    if before.market() != after.market() || !jobs_and_identity_unchanged(before, after) {
        return Err(oracle_error(
            "order_submission_clock_or_jobs_changed",
            "order submission changed clock or dividend state",
        ));
    }
    let account_id = account_id_oracle(account_index)?;
    let instrument_id = instrument_id_oracle(instrument_index)?;
    let key = match expected_kind {
        ReservationKind::OpenMarginLong => format!("fin-margin-{sequence}"),
        ReservationKind::OpenShort => format!("fin-short-{sequence}"),
        ReservationKind::CloseShort => format!("fin-cover-{sequence}"),
        _ => {
            return Err(oracle_error(
                "order_submission_unexpected_reservation",
                "oracle received unsupported submission reservation kind",
            ));
        }
    };
    let before_evidence = before
        .snapshot()
        .orders()
        .submissions()
        .iter()
        .find(|evidence| {
            evidence.account_id() == account_id && evidence.command().idempotency_key() == key
        });
    if before_evidence.is_some() {
        if before.snapshot() != after.snapshot() {
            return Err(oracle_error(
                "order_replay_mutated_state",
                "idempotent order replay changed live snapshot",
            ));
        }
        return Ok(());
    }
    let before_count = before.snapshot().orders().submissions().len();
    let after_count = after.snapshot().orders().submissions().len();
    if after_count == before_count {
        if before.snapshot() != after.snapshot() {
            return Err(oracle_error(
                "rejected_order_mutated_state",
                "rejected order submission changed live snapshot",
            ));
        }
        return Ok(());
    }
    if after_count != before_count.saturating_add(1) {
        return Err(oracle_error(
            "order_submission_evidence_count_mismatch",
            "accepted submission must add exactly one evidence record",
        ));
    }
    let evidence = after
        .snapshot()
        .orders()
        .submissions()
        .iter()
        .find(|evidence| {
            evidence.account_id() == account_id && evidence.command().idempotency_key() == key
        })
        .ok_or_else(|| {
            oracle_error(
                "order_submission_evidence_missing",
                "accepted submission lacks evidence",
            )
        })?;
    let order = after
        .snapshot()
        .orders()
        .orders()
        .iter()
        .find(|order| order.account_id() == account_id && order.order_id() == evidence.order_id())
        .ok_or_else(|| {
            oracle_error(
                "order_submission_order_missing",
                "accepted submission lacks order",
            )
        })?;
    if order.instrument_id() != instrument_id
        || order.side() != side
        || order.order_type() != OrderType::Limit
        || order.limit_price().map(Price::raw) != Some(limit_price_raw)
        || order.requested_quantity().units() != quantity_units
        || order.remaining_quantity().units() != quantity_units
        || order.status() != OrderStatus::Active
    {
        return Err(oracle_error(
            "order_submission_fields_mismatch",
            "accepted order fields differ from command",
        ));
    }
    let reservation_id = order.reservation_id().ok_or_else(|| {
        oracle_error(
            "order_submission_reservation_missing",
            "accepted order lacks reservation",
        )
    })?;
    let reservation = after
        .snapshot()
        .orders()
        .reservations()
        .iter()
        .find(|reservation| reservation.reservation_id() == reservation_id)
        .ok_or_else(|| {
            oracle_error(
                "order_submission_reservation_missing",
                "accepted order reservation is missing",
            )
        })?;
    if reservation.kind() != expected_kind || reservation.state() != ReservationState::Held {
        return Err(oracle_error(
            "order_submission_reservation_mismatch",
            "accepted order reservation kind/state differs",
        ));
    }
    if let Some(half_units) = leverage_half_units {
        let expected_leverage =
            MarginLeverageV1::from_half_units(i64::from(half_units)).map_err(|error| {
                oracle_error(
                    "margin_leverage_invalid",
                    format!("margin leverage invalid: {error}"),
                )
            })?;
        if reservation.margin_leverage() != expected_leverage {
            return Err(oracle_error(
                "margin_order_leverage_mismatch",
                "margin order reservation leverage differs from submission command",
            ));
        }
    }
    Ok(())
}

fn verify_borrow_fee_transition(
    before: &FinancingDomainState,
    after: &FinancingDomainState,
    account_id: &str,
    instrument_id: &str,
    borrow_ordinal: u32,
) -> Result<(), OracleViolation> {
    if before.market() != after.market()
        || !jobs_and_identity_unchanged(before, after)
        || before.snapshot().orders() != after.snapshot().orders()
        || before.snapshot().positions() != after.snapshot().positions()
        || before.snapshot().short_position_books() != after.snapshot().short_position_books()
    {
        return Err(oracle_error(
            "borrow_fee_unexpected_mutation",
            "borrow fee command changed forbidden state",
        ));
    }
    let borrow_id =
        resolve_borrow_id_oracle(before.snapshot(), account_id, instrument_id, borrow_ordinal)?;
    let before_contract = find_contract(before.snapshot(), &borrow_id)?;
    let after_contract = find_contract(after.snapshot(), &borrow_id)?;
    verify_only_borrow_contract_can_change(before.snapshot(), after.snapshot(), &borrow_id, true)?;
    let before_count = before_contract.accrual_count();
    let after_count = after_contract.accrual_count();
    if after_count == before_count {
        if before.snapshot() != after.snapshot() {
            return Err(oracle_error(
                "borrow_fee_replay_mutated_state",
                "replayed borrow fee changed state",
            ));
        }
        return Ok(());
    }
    if after_count != before_count.saturating_add(1) {
        return Err(oracle_error(
            "borrow_fee_accrual_count_mismatch",
            "borrow fee command must apply exactly one daily accrual",
        ));
    }
    if after_contract.last_accrual_day() != Some(before.market().clock().day_id()) {
        return Err(oracle_error(
            "borrow_fee_day_mismatch",
            "new borrow fee accrual is not fenced to current runtime day",
        ));
    }
    Ok(())
}

fn verify_recall_transition(
    before: &FinancingDomainState,
    after: &FinancingDomainState,
    account_id: &str,
    instrument_id: &str,
    borrow_ordinal: u32,
    buy_in_window_ticks: i64,
) -> Result<(), OracleViolation> {
    if before.market() != after.market()
        || !jobs_and_identity_unchanged(before, after)
        || before.snapshot().ledger() != after.snapshot().ledger()
        || before.snapshot().positions() != after.snapshot().positions()
        || before.snapshot().orders() != after.snapshot().orders()
        || before.snapshot().margin_capacity() != after.snapshot().margin_capacity()
        || before.snapshot().short_position_books() != after.snapshot().short_position_books()
        || before.snapshot().liquidation_plans() != after.snapshot().liquidation_plans()
    {
        return Err(oracle_error(
            "borrow_recall_unexpected_mutation",
            "borrow recall changed forbidden owner or clock",
        ));
    }
    let borrow_id =
        resolve_borrow_id_oracle(before.snapshot(), account_id, instrument_id, borrow_ordinal)?;
    let before_contract = find_contract(before.snapshot(), &borrow_id)?;
    let after_contract = find_contract(after.snapshot(), &borrow_id)?;
    verify_only_borrow_contract_can_change(before.snapshot(), after.snapshot(), &borrow_id, true)?;
    if after_contract == before_contract {
        if before.snapshot() != after.snapshot() {
            return Err(oracle_error(
                "borrow_recall_replay_mutated_state",
                "replayed borrow recall changed state",
            ));
        }
        return Ok(());
    }
    let expected_tick = i64::try_from(before.market().ledger_tick())
        .map_err(|_| oracle_error("borrow_recall_tick_overflow", "runtime tick exceeds i64"))?;
    let expected_deadline = expected_tick
        .checked_add(buy_in_window_ticks)
        .ok_or_else(|| oracle_error("borrow_recall_overflow", "recall deadline overflow"))?;
    if after_contract.recall_tick() != Some(expected_tick)
        || after_contract.buy_in_deadline_tick() != Some(expected_deadline)
        || after_contract.status() != StockBorrowContractStatusV1::Recalled
    {
        return Err(oracle_error(
            "borrow_recall_fields_mismatch",
            "borrow recall did not freeze current tick and requested window",
        ));
    }
    Ok(())
}

fn verify_only_borrow_contract_can_change(
    before: &LiveCashStockSnapshotV1,
    after: &LiveCashStockSnapshotV1,
    target_borrow_id: &str,
    supply_unchanged: bool,
) -> Result<(), OracleViolation> {
    if before.stock_borrow_pools().len() != after.stock_borrow_pools().len() {
        return Err(oracle_error(
            "borrow_pool_set_changed",
            "borrow command changed pool set",
        ));
    }
    for (pool_id, before_pool) in before.stock_borrow_pools() {
        let after_pool = after.stock_borrow_pools().get(pool_id).ok_or_else(|| {
            oracle_error(
                "borrow_pool_removed",
                format!("borrow pool {pool_id} was removed"),
            )
        })?;
        if supply_unchanged
            && (before_pool.unencumbered_quantity() != after_pool.unencumbered_quantity()
                || before_pool.reserved_quantity() != after_pool.reserved_quantity()
                || before_pool.borrowed_quantity() != after_pool.borrowed_quantity()
                || before_pool.contract_count() != after_pool.contract_count())
        {
            return Err(oracle_error(
                "borrow_pool_quantity_changed",
                format!("borrow command changed pool {pool_id} supply quantities"),
            ));
        }
        for contract in before_pool.contracts() {
            if contract.borrow_id() == target_borrow_id {
                continue;
            }
            let after_contract = after_pool.contract(contract.borrow_id()).ok_or_else(|| {
                oracle_error(
                    "borrow_contract_removed",
                    format!("borrow contract {} was removed", contract.borrow_id()),
                )
            })?;
            if contract != after_contract {
                return Err(oracle_error(
                    "borrow_unrelated_contract_changed",
                    format!("unrelated borrow contract {} changed", contract.borrow_id()),
                ));
            }
        }
    }
    Ok(())
}

fn verify_buy_in_transition(
    before: &FinancingDomainState,
    after: &FinancingDomainState,
    account_id: &str,
    instrument_id: &str,
    borrow_ordinal: u32,
) -> Result<(), OracleViolation> {
    if before.market() != after.market() || !jobs_and_identity_unchanged(before, after) {
        return Err(oracle_error(
            "buy_in_unexpected_mutation",
            "buy-in changed clock or dividend state",
        ));
    }
    let borrow_id =
        resolve_borrow_id_oracle(before.snapshot(), account_id, instrument_id, borrow_ordinal)?;
    let before_contract = find_contract(before.snapshot(), &borrow_id)?;
    let after_contract = find_contract(after.snapshot(), &borrow_id)?;
    if after_contract == before_contract {
        if before.snapshot() != after.snapshot() {
            return Err(oracle_error(
                "buy_in_replay_mutated_state",
                "replayed buy-in changed live state",
            ));
        }
        return Ok(());
    }
    if after_contract.remaining_quantity().units() > before_contract.remaining_quantity().units()
        || after_contract.status() != StockBorrowContractStatusV1::Closed
    {
        return Err(oracle_error(
            "buy_in_contract_not_closed",
            "buy-in did not close the recalled borrow contract",
        ));
    }
    let before_transactions = before.snapshot().ledger().transactions_by_account();
    let after_transactions = after.snapshot().ledger().transactions_by_account();
    let before_count = before_transactions
        .values()
        .fold(0_usize, |total, items| total.saturating_add(items.len()));
    let after_count = after_transactions
        .values()
        .fold(0_usize, |total, items| total.saturating_add(items.len()));
    if after_count != before_count.saturating_add(1)
        || !after_transactions
            .get(account_id)
            .is_some_and(|transactions| {
                transactions.iter().any(|transaction| {
                    transaction.kind() == LedgerTransactionKind::TradeSettlement
                        && transaction
                            .source_event_id()
                            .is_some_and(|fill_id| fill_id.starts_with("buy-in-fill-"))
                })
            })
    {
        return Err(oracle_error(
            "buy_in_transaction_missing",
            "buy-in did not publish one forced buy-in settlement transaction",
        ));
    }
    Ok(())
}

fn verify_queue_dividends_transition(
    before: &FinancingDomainState,
    after: &FinancingDomainState,
    account_id: &str,
    period_index: u64,
    reporting_day: u64,
    attempt_number: u32,
) -> Result<(), OracleViolation> {
    if before.snapshot() != after.snapshot()
        || before.market() != after.market()
        || before.wallet_short_status() != after.wallet_short_status()
        || before.wallet_short_trace() != after.wallet_short_trace()
    {
        return Err(oracle_error(
            "dividend_queue_changed_runtime",
            "queue-dividends changed live runtime, market, or wallet-short state",
        ));
    }
    if before.jobs() == after.jobs() && before.next_job_id() == after.next_job_id() {
        return Ok(());
    }
    let expected_period = format!("dividend-period-{period_index:016x}");
    let mut missing_expected = independent_monthly_dividend_lines(
        before.snapshot(),
        before.market(),
        account_id,
        &expected_period,
        reporting_day,
        attempt_number,
    )?;
    for existing in before.jobs().values() {
        if let Some(expected) = missing_expected.get(existing.spec().instrument_id()) {
            if existing.spec() == expected {
                missing_expected.remove(existing.spec().instrument_id());
            }
        }
    }
    let mut new_job_ids = Vec::new();
    for (job_id, job) in after.jobs() {
        match before.jobs().get(job_id) {
            Some(previous) if previous == job => {}
            Some(_) => {
                return Err(oracle_error(
                    "dividend_existing_job_mutated",
                    "queue-dividends changed an existing job",
                ));
            }
            None => new_job_ids.push(*job_id),
        }
    }
    if new_job_ids.len() != missing_expected.len() {
        return Err(oracle_error(
            "dividend_new_job_count_mismatch",
            "queue-dividends added a different number of jobs than independent projection",
        ));
    }
    let mut new_instruments = BTreeSet::new();
    for job_id in &new_job_ids {
        let job = after.jobs().get(job_id).ok_or_else(|| {
            oracle_error("dividend_new_job_missing", "new dividend job disappeared")
        })?;
        let expected = missing_expected
            .get(job.spec().instrument_id())
            .ok_or_else(|| {
                oracle_error(
                    "dividend_unexpected_instrument",
                    "new dividend job instrument is outside independent projection",
                )
            })?;
        if !new_instruments.insert(job.spec().instrument_id().to_owned())
            || job.spec() != expected
            || !job.actions().is_empty()
            || job.faults() != before.dividend_fault_template()
        {
            return Err(oracle_error(
                "dividend_new_job_fields_mismatch",
                "new dividend job differs from independent projection or fault template",
            ));
        }
        verify_wallet_job_observation(after, *job_id, job)?;
    }
    let new_job_count = u64::try_from(new_job_ids.len())
        .map_err(|_| oracle_error("dividend_job_count_overflow", "job count exceeds u64"))?;
    let expected_next = before
        .next_job_id()
        .checked_add(new_job_count)
        .ok_or_else(|| oracle_error("dividend_job_id_overflow", "next dividend job ID overflow"))?;
    if after.next_job_id() != expected_next {
        return Err(oracle_error(
            "dividend_next_job_id_mismatch",
            "queue-dividends did not advance next job ID exactly once per new job",
        ));
    }
    Ok(())
}

fn verify_wallet_transition(
    before: &FinancingDomainState,
    after: &FinancingDomainState,
    job_id: u64,
    expected_action: WalletEffectSimulationCommandV1,
) -> Result<(), OracleViolation> {
    if before.snapshot() != after.snapshot()
        || before.next_job_id() != after.next_job_id()
        || before.dividend_fault_template() != after.dividend_fault_template()
    {
        return Err(oracle_error(
            "wallet_action_changed_runtime",
            "wallet action changed live runtime or dividend registry",
        ));
    }
    let before_job = before
        .job(job_id)
        .ok_or_else(|| oracle_error("wallet_job_missing", "target dividend job does not exist"))?;
    let after_job = after.job(job_id).ok_or_else(|| {
        oracle_error(
            "wallet_job_disappeared",
            "wallet action removed target dividend job",
        )
    })?;
    let expected_len = before_job.actions().len().checked_add(1).ok_or_else(|| {
        oracle_error(
            "wallet_action_count_overflow",
            "wallet action count overflow",
        )
    })?;
    if after_job.actions().len() != expected_len
        || after_job.actions().last() != Some(&expected_action)
        || after_job.spec() != before_job.spec()
        || after_job.candidate() != before_job.candidate()
        || after_job.faults() != before_job.faults()
    {
        return Err(oracle_error(
            "wallet_action_log_mismatch",
            "wallet action did not append exactly the requested action",
        ));
    }
    for (other_id, other_before) in before.jobs() {
        if *other_id == job_id {
            continue;
        }
        if after.jobs().get(other_id) != Some(other_before) {
            return Err(oracle_error(
                "wallet_action_changed_other_job",
                "wallet action changed an unrelated dividend job",
            ));
        }
    }
    verify_wallet_job_observation(after, job_id, after_job)?;
    Ok(())
}

fn verify_wallet_short_transition(
    before: &FinancingDomainState,
    command: &FinancingCommandV1,
    after: &FinancingDomainState,
) -> Result<(), OracleViolation> {
    if before.market() != after.market() {
        return Err(oracle_error(
            "wallet_short_changed_other_owner",
            "wallet short transaction changed market state",
        ));
    }
    let before_trace_len = before.wallet_short_trace_len();
    let after_trace_len = after.wallet_short_trace_len();
    let grew = after_trace_len == before_trace_len.saturating_add(1);
    let unchanged_trace = after_trace_len == before_trace_len;
    if !dividend_identity_unchanged(before, after) {
        return Err(oracle_error(
            "wallet_short_changed_dividend_state",
            "wallet short transaction changed jobs, monthly report claims, or fault policy",
        ));
    }
    match command {
        FinancingCommandV1::WalletShortPrepare {
            request_id,
            account_index,
            mode,
            requested_minor_units,
            observed_wallet_balance_minor_units,
            ..
        } => {
            if before.snapshot() != after.snapshot() {
                return Err(oracle_error(
                    "wallet_short_prepare_mutated_ledger",
                    "wallet short prepare changed committed ledger or positions",
                ));
            }
            let pending_transition = before.wallet_short_status().is_none()
                && after.wallet_short_status().is_some_and(|status| {
                    status.kind() == WalletShortTransactionStatusKindV1::HostEffectPending
                });
            if pending_transition {
                if !grew {
                    return Err(oracle_error(
                        "wallet_short_prepare_trace_missing",
                        "new wallet short plan lacks one prepare trace action",
                    ));
                }
                let action = after
                    .wallet_short_trace()
                    .and_then(|trace| trace.actions.last())
                    .ok_or_else(|| {
                        oracle_error(
                            "wallet_short_prepare_trace_missing",
                            "new wallet short plan trace disappeared",
                        )
                    })?;
                let WalletShortTraceActionV1::Prepare {
                    request,
                    base_fence,
                    ..
                } = action
                else {
                    return Err(oracle_error(
                        "wallet_short_prepare_action_mismatch",
                        "wallet short plan did not record a prepare action",
                    ));
                };
                if request.request_id() != request_id
                    || request.account_id() != account_id_oracle(*account_index)?
                    || request.mode() != *mode
                    || request.requested_amount().minor_units() != *requested_minor_units
                    || request.observed_wallet_balance().minor_units()
                        != *observed_wallet_balance_minor_units
                    || base_fence.day_id() != before.market().clock().day_id()
                    || base_fence.ledger_tick() != before.market().ledger_tick()
                {
                    return Err(oracle_error(
                        "wallet_short_prepare_action_mismatch",
                        "wallet short prepare trace differs from command",
                    ));
                }
            } else if before.wallet_short_status() != after.wallet_short_status()
                || before.wallet_short_trace() != after.wallet_short_trace()
            {
                return Err(oracle_error(
                    "wallet_short_prepare_unexpected_mutation",
                    "non-planning wallet short prepare changed owner state",
                ));
            }
        }
        FinancingCommandV1::WalletShortCompleteEffect {
            callback,
            commit_mode,
            ..
        } => {
            let committed = before.wallet_short_status().is_some_and(|status| {
                status.kind() == WalletShortTransactionStatusKindV1::HostEffectPending
            }) && after.wallet_short_status().is_none()
                && *commit_mode
                    == crate::margin_short_dividend::WalletShortCommitModeV1::RuntimeCommit
                && callback.outcome() == WalletEffectCallbackOutcomeV1::Confirmed;
            if committed {
                if after.wallet_short_trace().is_some()
                    || before.snapshot() == after.snapshot()
                    || !ledger_only_snapshot_change(before.snapshot(), after.snapshot())
                {
                    return Err(oracle_error(
                        "wallet_short_commit_closure_mismatch",
                        "confirmed wallet short commit did not change only the committed ledger",
                    ));
                }
            } else if before.snapshot() != after.snapshot() {
                return Err(oracle_error(
                    "wallet_short_noncommit_changed_ledger",
                    "wallet short non-commit completion changed committed ledger",
                ));
            }
            let terminal_without_side_effect = after.wallet_short_status().is_none();
            if terminal_without_side_effect {
                if !before.snapshot().eq(after.snapshot()) && !committed
                    || after.wallet_short_trace().is_some()
                {
                    return Err(oracle_error(
                        "wallet_short_terminal_trace_mismatch",
                        "terminal wallet short transaction retained a recovery trace or unexpected state",
                    ));
                }
            } else if !grew && !unchanged_trace {
                return Err(oracle_error(
                    "wallet_short_completion_trace_mismatch",
                    "wallet short completion trace grew by more than one action",
                ));
            }
        }
        FinancingCommandV1::WalletShortRequestCompensation { .. } => {
            if before.snapshot() != after.snapshot() {
                return Err(oracle_error(
                    "wallet_short_compensation_changed_ledger",
                    "wallet short compensation request changed committed ledger",
                ));
            }
            if grew {
                let action = after
                    .wallet_short_trace()
                    .and_then(|trace| trace.actions.last())
                    .ok_or_else(|| {
                        oracle_error(
                            "wallet_short_compensation_trace_missing",
                            "wallet short compensation dispatch trace is missing",
                        )
                    })?;
                if !matches!(action, WalletShortTraceActionV1::RequestCompensation)
                    || after
                        .wallet_short_trace()
                        .and_then(|trace| trace.last_compensation.as_ref())
                        .is_none()
                {
                    return Err(oracle_error(
                        "wallet_short_compensation_trace_mismatch",
                        "wallet short compensation dispatch lacks its stable identity",
                    ));
                }
            } else if before.wallet_short_trace() != after.wallet_short_trace()
                || before.wallet_short_status() != after.wallet_short_status()
            {
                return Err(oracle_error(
                    "wallet_short_compensation_unexpected_mutation",
                    "non-dispatch compensation request changed wallet short state",
                ));
            }
        }
        FinancingCommandV1::WalletShortCompleteCompensation { .. } => {
            if before.snapshot() != after.snapshot() {
                return Err(oracle_error(
                    "wallet_short_compensation_completion_changed_ledger",
                    "wallet short compensation completion changed committed ledger",
                ));
            }
            if !grew
                && (before.wallet_short_trace() != after.wallet_short_trace()
                    || before.wallet_short_status() != after.wallet_short_status())
            {
                return Err(oracle_error(
                    "wallet_short_compensation_completion_mismatch",
                    "wallet short compensation completion changed state without one trace action",
                ));
            }
        }
        _ => {}
    }
    Ok(())
}

fn ledger_only_snapshot_change(
    before: &LiveCashStockSnapshotV1,
    after: &LiveCashStockSnapshotV1,
) -> bool {
    before.generation_id() == after.generation_id()
        && before.account_ids() == after.account_ids()
        && before.positions() == after.positions()
        && before.orders() == after.orders()
        && before.margin_capacity() == after.margin_capacity()
        && before.stock_borrow_pools() == after.stock_borrow_pools()
        && before.short_position_books() == after.short_position_books()
        && before.risk_confirmation_states() == after.risk_confirmation_states()
        && before.circuit_breaker_states() == after.circuit_breaker_states()
        && before.liquidation_plans() == after.liquidation_plans()
        && before.commodity_contract_policy() == after.commodity_contract_policy()
        && before.commodity_margin_policy() == after.commodity_margin_policy()
        && before.commodity_contract_book() == after.commodity_contract_book()
        && before.termination_receipt_count() == after.termination_receipt_count()
}

fn independent_monthly_dividend_lines(
    snapshot: &LiveCashStockSnapshotV1,
    market: &LiveMarketStateV1,
    account_id: &str,
    period_key: &str,
    reporting_day: u64,
    attempt_number: u32,
) -> Result<BTreeMap<String, DividendJobSpecV1>, OracleViolation> {
    let mut positions = BTreeMap::<String, i128>::new();
    if let Some(account) = snapshot.positions().accounts().get(account_id) {
        for lot in account.lots() {
            let entry = positions.entry(lot.instrument_id().to_owned()).or_insert(0);
            *entry = entry
                .checked_add(i128::from(lot.signed_quantity()))
                .ok_or_else(|| {
                    oracle_error("dividend_position_overflow", "long position overflow")
                })?;
        }
    }
    if let Some(book) = snapshot.short_position_books().get(account_id) {
        for lot in book.lots().values() {
            let entry = positions.entry(lot.instrument_id().to_owned()).or_insert(0);
            *entry = entry
                .checked_sub(i128::from(lot.quantity().units()))
                .ok_or_else(|| {
                    oracle_error("dividend_position_overflow", "short position overflow")
                })?;
        }
    }
    positions.retain(|_, units| *units != 0);
    let mut lines = BTreeMap::new();
    for (instrument_id, signed_units) in positions {
        let signed_units = i64::try_from(signed_units).map_err(|_| {
            oracle_error(
                "dividend_position_overflow",
                "net dividend position exceeds i64",
            )
        })?;
        let quote = market.view().quote(&instrument_id).ok_or_else(|| {
            oracle_error(
                "dividend_mark_missing",
                format!("dividend mark {instrument_id} is missing"),
            )
        })?;
        let mark = quote.clean_mark().raw();
        let amount = independent_dividend_amount(signed_units, mark)
            .map_err(|detail| oracle_error("dividend_amount_invalid", detail))?;
        if amount == 0 {
            continue;
        }
        let direction = if signed_units < 0 {
            WalletEffectDirectionV1::DebitWallet
        } else {
            WalletEffectDirectionV1::CreditWallet
        };
        lines.insert(
            instrument_id.clone(),
            DividendJobSpecV1 {
                period_key: period_key.to_owned(),
                reporting_day,
                account_id: account_id.to_owned(),
                instrument_id,
                signed_units,
                clean_mark_raw: mark,
                direction,
                amount: Money::from_minor_units(amount),
                attempt_number,
                policy_version: EXPECTED_MONTHLY_DIVIDEND_POLICY.to_owned(),
                yield_ppm: EXPECTED_DIVIDEND_YIELD_PPM,
            },
        );
    }
    Ok(lines)
}

fn independent_dividend_amount(signed_units: i64, mark_raw: i64) -> Result<i64, String> {
    if signed_units == 0 || mark_raw <= 0 {
        return Err("dividend position and mark must be nonzero and positive".to_owned());
    }
    let absolute_units = i128::from(signed_units)
        .checked_abs()
        .ok_or_else(|| "dividend absolute units overflow".to_owned())?;
    let amount = absolute_units
        .checked_mul(i128::from(mark_raw))
        .and_then(|value| value.checked_mul(i128::from(EXPECTED_DIVIDEND_YIELD_PPM)))
        .and_then(|value| value.checked_div(RATE_PPM_DENOMINATOR))
        .ok_or_else(|| "dividend arithmetic overflow".to_owned())?;
    i64::try_from(amount).map_err(|_| "dividend amount exceeds i64".to_owned())
}

fn resolve_borrow_id_oracle(
    snapshot: &LiveCashStockSnapshotV1,
    account_id: &str,
    instrument_id: &str,
    ordinal: u32,
) -> Result<String, OracleViolation> {
    let mut ids = BTreeSet::new();
    for pool in snapshot.stock_borrow_pools().values() {
        for contract in pool.contracts() {
            if contract.account_id() == account_id && contract.instrument_id() == instrument_id {
                ids.insert(contract.borrow_id().to_owned());
            }
        }
    }
    let index = usize::try_from(ordinal)
        .map_err(|_| oracle_error("borrow_ordinal_overflow", "borrow ordinal exceeds usize"))?;
    ids.into_iter().nth(index).ok_or_else(|| {
        oracle_error(
            "borrow_ordinal_missing",
            "borrow ordinal is outside active contracts",
        )
    })
}

fn find_contract<'a>(
    snapshot: &'a LiveCashStockSnapshotV1,
    borrow_id: &str,
) -> Result<&'a sxb_risk::StockBorrowContractV1, OracleViolation> {
    for pool in snapshot.stock_borrow_pools().values() {
        if let Some(contract) = pool.contract(borrow_id) {
            return Ok(contract);
        }
    }
    Err(oracle_error(
        "borrow_contract_missing",
        format!("borrow contract {borrow_id} is missing"),
    ))
}

fn account_id_oracle(index: u8) -> Result<&'static str, OracleViolation> {
    crate::domain::DOMAIN_ACCOUNT_IDS
        .get(usize::from(index))
        .copied()
        .ok_or_else(|| oracle_error("account_index_invalid", "account index is out of range"))
}

fn instrument_id_oracle(index: u8) -> Result<&'static str, OracleViolation> {
    crate::domain::DOMAIN_INSTRUMENT_IDS
        .get(usize::from(index))
        .copied()
        .ok_or_else(|| {
            oracle_error(
                "instrument_index_invalid",
                "instrument index is out of range",
            )
        })
}

fn jobs_and_identity_unchanged(
    before: &FinancingDomainState,
    after: &FinancingDomainState,
) -> bool {
    dividend_identity_unchanged(before, after)
        && before.wallet_short_status() == after.wallet_short_status()
        && before.wallet_short_trace() == after.wallet_short_trace()
}

fn dividend_identity_unchanged(
    before: &FinancingDomainState,
    after: &FinancingDomainState,
) -> bool {
    before.jobs() == after.jobs()
        && before.next_job_id() == after.next_job_id()
        && before.dividend_fault_template() == after.dividend_fault_template()
        && before.automatic_monthly_reports() == after.automatic_monthly_reports()
}

fn verify_advance_tick_transition(
    before: &FinancingDomainState,
    after: &FinancingDomainState,
    sequence: u64,
) -> Result<(), OracleViolation> {
    let request_id = format!("fin-tick-{sequence}");
    if before.market().receipt(&request_id).is_some() {
        if before.snapshot() != after.snapshot() || before.market() != after.market() {
            return Err(oracle_error(
                "advance_tick_replay_mutated_state",
                "replayed financing tick request changed committed state",
            ));
        }
        return Ok(());
    }
    let receipt = after.market().receipt(&request_id).ok_or_else(|| {
        oracle_error(
            "advance_tick_receipt_missing",
            "fresh financing tick did not publish its market advance receipt",
        )
    })?;
    if receipt.from_position() != market_position(before.market()) {
        return Err(oracle_error(
            "advance_tick_receipt_fence_mismatch",
            "financing tick receipt does not start at the prior market clock",
        ));
    }
    let before_local = before.market().view().local_tick();
    let next_local = before_local
        .checked_add(1)
        .ok_or_else(|| oracle_error("advance_tick_overflow", "local tick overflow"))?;
    let ticks_per_day = u64::from(before.market().view().ticks_per_day());
    let (expected_day, expected_local, expected_ledger) = if next_local < ticks_per_day {
        (
            before.market().clock().day_id(),
            next_local,
            before
                .market()
                .ledger_tick()
                .checked_add(1)
                .ok_or_else(|| oracle_error("advance_tick_overflow", "ledger tick overflow"))?,
        )
    } else {
        (
            before
                .market()
                .clock()
                .day_id()
                .checked_add(1)
                .ok_or_else(|| oracle_error("advance_tick_overflow", "market day overflow"))?,
            0_u64,
            before
                .market()
                .ledger_tick()
                .checked_add(1)
                .ok_or_else(|| oracle_error("advance_tick_overflow", "ledger tick overflow"))?,
        )
    };
    if after.market().clock().day_id() != expected_day
        || after.market().view().local_tick() != expected_local
        || after.market().ledger_tick() != expected_ledger
        || after.market().clock().is_closed()
        || receipt.to_position() != market_position(after.market())
        || !jobs_and_identity_unchanged(before, after)
        || !history_is_contained(before, after)
    {
        return Err(oracle_error(
            "advance_tick_transition_mismatch",
            "financing tick advanced an unexpected market clock or removed history",
        ));
    }
    for fill_id in fill_id_set(after.snapshot()).difference(&fill_id_set(before.snapshot())) {
        let fill = after
            .snapshot()
            .orders()
            .fills()
            .iter()
            .find(|candidate| candidate.command().fill_id() == *fill_id)
            .ok_or_else(|| {
                oracle_error(
                    "advance_tick_fill_missing",
                    format!("new fill {fill_id} lacks financing evidence"),
                )
            })?;
        if fill.command().proposal().tick() != before.market().ledger_tick() {
            return Err(oracle_error(
                "advance_tick_fill_fence_mismatch",
                format!("new fill {fill_id} tick differs from the executed ledger tick"),
            ));
        }
    }
    for order in after.snapshot().orders().orders() {
        if order.status() != OrderStatus::Expired {
            continue;
        }
        let prior = before
            .snapshot()
            .orders()
            .orders()
            .iter()
            .find(|candidate| {
                candidate.account_id() == order.account_id()
                    && candidate.order_id() == order.order_id()
            });
        if prior.is_some_and(|candidate| !candidate.status().is_terminal()) {
            continue;
        }
        if prior.is_none_or(|candidate| candidate.status() != OrderStatus::Expired) {
            return Err(oracle_error(
                "advance_tick_expiry_mismatch",
                format!(
                    "expired order {} was not active before the market tick",
                    order.order_id()
                ),
            ));
        }
    }
    Ok(())
}

fn market_position(market: &LiveMarketStateV1) -> (u64, u32, u64) {
    let clock = market.clock();
    let local_tick = if clock.is_closed() {
        clock.ticks_per_day()
    } else {
        clock.local_tick()
    };
    (clock.day_id(), local_tick, market.ledger_tick())
}

fn fill_id_set(snapshot: &LiveCashStockSnapshotV1) -> BTreeSet<&str> {
    snapshot
        .orders()
        .fills()
        .iter()
        .map(|fill| fill.command().fill_id())
        .collect()
}

fn history_is_contained(before: &FinancingDomainState, after: &FinancingDomainState) -> bool {
    if before
        .market()
        .receipts()
        .values()
        .any(|receipt| after.market().receipt(receipt.request_id()) != Some(receipt))
    {
        return false;
    }
    let before = before.snapshot();
    let after = after.snapshot();
    if before.orders().orders().len() > after.orders().orders().len()
        || before.orders().fills().len() > after.orders().fills().len()
        || before.orders().submissions().len() > after.orders().submissions().len()
        || before.orders().reservations().len() > after.orders().reservations().len()
    {
        return false;
    }
    let before_transaction_count = before
        .ledger()
        .transactions_by_account()
        .values()
        .fold(0_usize, |total, items| total.saturating_add(items.len()));
    let after_transaction_count = after
        .ledger()
        .transactions_by_account()
        .values()
        .fold(0_usize, |total, items| total.saturating_add(items.len()));
    if before_transaction_count > after_transaction_count {
        return false;
    }
    let after_order_ids = after
        .orders()
        .orders()
        .iter()
        .map(|order| (order.account_id(), order.order_id()))
        .collect::<BTreeSet<_>>();
    if before
        .orders()
        .orders()
        .iter()
        .any(|order| !after_order_ids.contains(&(order.account_id(), order.order_id())))
    {
        return false;
    }
    let after_fill_ids = after
        .orders()
        .fills()
        .iter()
        .map(|fill| fill.command().fill_id())
        .collect::<BTreeSet<_>>();
    if !before
        .orders()
        .fills()
        .iter()
        .all(|fill| after_fill_ids.contains(fill.command().fill_id()))
    {
        return false;
    }
    let after_transactions = after
        .ledger()
        .transactions_by_account()
        .values()
        .flat_map(|transactions| transactions.iter())
        .map(|transaction| transaction.transaction_id())
        .collect::<BTreeSet<_>>();
    before
        .ledger()
        .transactions_by_account()
        .values()
        .flat_map(|transactions| transactions.iter())
        .all(|transaction| after_transactions.contains(transaction.transaction_id()))
}

fn maps_equal_ignoring_zero(
    left: &BTreeMap<(String, String), i128>,
    right: &BTreeMap<(String, String), i128>,
) -> bool {
    let keys = left
        .keys()
        .chain(right.keys())
        .cloned()
        .collect::<BTreeSet<_>>();
    keys.into_iter()
        .all(|key| left.get(&key).copied().unwrap_or(0) == right.get(&key).copied().unwrap_or(0))
}

fn maps_equal_account_totals(
    left: &BTreeMap<String, i128>,
    right: &BTreeMap<String, i128>,
) -> bool {
    let keys = left
        .keys()
        .chain(right.keys())
        .cloned()
        .collect::<BTreeSet<_>>();
    keys.into_iter()
        .all(|key| left.get(&key).copied().unwrap_or(0) == right.get(&key).copied().unwrap_or(0))
}

fn money_from_i128(value: i128, label: &str) -> Result<Money, OracleViolation> {
    let units = i64::try_from(value).map_err(|_| {
        oracle_error(
            "risk_amount_out_of_range",
            format!("{label} exceeds i64 minor units"),
        )
    })?;
    Ok(Money::from_minor_units(units))
}

fn increment_u32(value: &mut u32, detail: &'static str) -> Result<(), String> {
    *value = value.checked_add(1).ok_or_else(|| detail.to_owned())?;
    Ok(())
}

fn is_dividend_period_key(value: &str) -> bool {
    value
        .strip_prefix("dividend-period-")
        .is_some_and(|suffix| {
            suffix.len() == 16
                && suffix
                    .bytes()
                    .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
        })
}

fn is_sha256_hex(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn oracle_error(code: &'static str, detail: impl Into<String>) -> OracleViolation {
    OracleViolation::new(code, detail)
}
