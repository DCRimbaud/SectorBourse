//! 已提交终止执行批次对应的复式账本现金流和规范哈希。
//!
//! 值绑定批次、账户、标的、队列、计划、报价、金额和精确借贷分录，要求来源身份一致、分录平衡、
//! 现金与证券账户方向正确，并可由规范字段重新推导状态哈希。
//!
//! 本模块只保存不可变现金流，不提交账本、不修改队列、不发布批次，也不访问 StateStore。现金流
//! 必须与唯一批次形成闭合边，悬空、重复或复用引用由 termination-store 快照拒绝。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

use sxb_canonical::CanonicalWriter;
use sxb_ledger::{
    AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_types::{Money, Price, Quantity};

use super::termination_identity::{
    termination_batch_identity_hash as compute_batch_identity, TerminationBatchIdentityPartsV1,
};
use super::{
    SettlementError, TerminationExecutionPlanRefV1, TerminationExecutionPlanStatusV1,
    TerminationLiquidityQuoteStatusV1, TerminationLiquidityQuoteV1, TerminationPriceRecordV1,
    TerminationPriceStatusV1,
};

/// 结算现金流消耗的已认证报价投影状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminationCashflowQuoteStatusV1 {
    /// 报价可能授权结算批次直到其证据栅栏过期。
    Certified,
    /// 报价存在，但尚不能授权结算。
    Deferred,
    /// 报价证据或执行 generation 已不再当前。
    Stale,
}

/// 结算现金流消耗的窄已认证报价投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationCashflowQuoteRefV1 {
    quote_id: String,
    quote_hash: String,
    plan_id: String,
    plan_hash: String,
    account_id: String,
    instrument_id: String,
    termination_event_id: String,
    termination_price_record_id: String,
    record_series_id: String,
    record_version: u32,
    record_hash: String,
    game_day: u64,
    collection_end_game_day: u64,
    sample_window_hash: String,
    record_state_generation: u64,
    settlement_game_day: u64,
    state_generation: u64,
    market_evidence_hash: String,
    status: TerminationCashflowQuoteStatusV1,
}

impl TerminationCashflowQuoteRefV1 {
    /// 创建一个结算-现金流报价投影。
    ///
    /// # 错误
    ///
    /// 出错时返回错误用于无效身份, 哈希, 或 versions。
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn new(
        quote_id: String,
        quote_hash: String,
        plan_id: String,
        plan_hash: String,
        account_id: String,
        instrument_id: String,
        termination_event_id: String,
        termination_price_record_id: String,
        record_series_id: String,
        record_version: u32,
        record_hash: String,
        game_day: u64,
        collection_end_game_day: u64,
        sample_window_hash: String,
        record_state_generation: u64,
        settlement_game_day: u64,
        state_generation: u64,
        market_evidence_hash: String,
        status: TerminationCashflowQuoteStatusV1,
    ) -> Result<Self, SettlementError> {
        if record_version == 0
            || record_version > i32::MAX as u32
            || game_day > i64::MAX as u64
            || collection_end_game_day > i64::MAX as u64
            || record_state_generation > i64::MAX as u64
            || settlement_game_day > i64::MAX as u64
            || state_generation > i64::MAX as u64
        {
            return Err(SettlementError::new(
                "cashflow quote versions or days exceed Java-compatible ranges",
            ));
        }
        Ok(Self {
            quote_id: require_identifier(quote_id, "quote_id", 160)?,
            quote_hash: require_hash(quote_hash, "quote_hash")?,
            plan_id: require_identifier(plan_id, "plan_id", 160)?,
            plan_hash: require_hash(plan_hash, "plan_hash")?,
            account_id: require_identifier(account_id, "account_id", 64)?,
            instrument_id: require_identifier(instrument_id, "instrument_id", 128)?,
            termination_event_id: require_identifier(
                termination_event_id,
                "termination_event_id",
                160,
            )?,
            termination_price_record_id: require_identifier(
                termination_price_record_id,
                "termination_price_record_id",
                160,
            )?,
            record_series_id: require_identifier(record_series_id, "record_series_id", 160)?,
            record_version,
            record_hash: require_hash(record_hash, "record_hash")?,
            game_day,
            collection_end_game_day,
            sample_window_hash: require_hash(sample_window_hash, "sample_window_hash")?,
            record_state_generation,
            settlement_game_day,
            state_generation,
            market_evidence_hash: require_hash(market_evidence_hash, "market_evidence_hash")?,
            status,
        })
    }

    /// 从已认证流动性报价构造现金流消耗的窄化报价投影。
    pub fn from_quote(quote: &TerminationLiquidityQuoteV1) -> Result<Self, SettlementError> {
        let status = match quote.status() {
            TerminationLiquidityQuoteStatusV1::Certified => {
                TerminationCashflowQuoteStatusV1::Certified
            }
            TerminationLiquidityQuoteStatusV1::Deferred => {
                TerminationCashflowQuoteStatusV1::Deferred
            }
            TerminationLiquidityQuoteStatusV1::Stale => TerminationCashflowQuoteStatusV1::Stale,
        };
        Self::new(
            quote.quote_id().to_owned(),
            quote.quote_hash().to_owned(),
            quote.plan_id().to_owned(),
            quote.plan_hash().to_owned(),
            quote.account_id().to_owned(),
            quote.instrument_id().to_owned(),
            quote.termination_event_id().to_owned(),
            quote.termination_price_record_id().to_owned(),
            quote.record_series_id().to_owned(),
            quote.record_version(),
            quote.record_hash().to_owned(),
            quote.game_day(),
            quote.collection_end_game_day(),
            quote.sample_window_hash().to_owned(),
            quote.record_state_generation(),
            quote.settlement_game_day(),
            quote.state_generation(),
            quote.market_evidence_hash().to_owned(),
            status,
        )
    }

    pub(crate) fn quote_id(&self) -> &str {
        &self.quote_id
    }

    pub(crate) fn quote_hash(&self) -> &str {
        &self.quote_hash
    }

    pub(crate) fn plan_id(&self) -> &str {
        &self.plan_id
    }

    pub(crate) fn plan_hash(&self) -> &str {
        &self.plan_hash
    }

    pub(crate) fn account_id(&self) -> &str {
        &self.account_id
    }

    pub(crate) fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    pub(crate) fn termination_event_id(&self) -> &str {
        &self.termination_event_id
    }

    pub(crate) fn termination_price_record_id(&self) -> &str {
        &self.termination_price_record_id
    }

    pub(crate) fn record_series_id(&self) -> &str {
        &self.record_series_id
    }

    pub(crate) const fn record_version(&self) -> u32 {
        self.record_version
    }

    pub(crate) fn record_hash(&self) -> &str {
        &self.record_hash
    }

    pub(crate) const fn game_day(&self) -> u64 {
        self.game_day
    }

    pub(crate) const fn collection_end_game_day(&self) -> u64 {
        self.collection_end_game_day
    }

    pub(crate) fn sample_window_hash(&self) -> &str {
        &self.sample_window_hash
    }

    pub(crate) const fn record_state_generation(&self) -> u64 {
        self.record_state_generation
    }

    pub(crate) const fn settlement_game_day(&self) -> u64 {
        self.settlement_game_day
    }

    pub(crate) const fn state_generation(&self) -> u64 {
        self.state_generation
    }

    pub(crate) fn market_evidence_hash(&self) -> &str {
        &self.market_evidence_hash
    }

    pub(crate) const fn status(&self) -> TerminationCashflowQuoteStatusV1 {
        self.status
    }
}

/// 终止结算现金流的稳定状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SettlementCashflowStatusV1 {
    /// 现金流与账本交易都已且仅已提交一次。
    Committed,
}

/// 不可变 NPC 多头-股票现金-仅结算现金流。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminationSettlementCashflowV1 {
    cashflow_schema_version: u32,
    identity_schema_version: u32,
    cashflow_id: String,
    idempotency_key: String,
    termination_batch_identity_hash: String,
    plan_id: String,
    plan_hash: String,
    quote_id: String,
    quote_hash: String,
    account_id: String,
    batch_sequence: u32,
    cashflow_version: u32,
    termination_price_record_id: String,
    record_series_id: String,
    record_version: u32,
    record_hash: String,
    game_day: u64,
    collection_end_game_day: u64,
    sample_window_hash: String,
    record_state_generation: u64,
    settlement_game_day: u64,
    state_generation: u64,
    instrument_id: String,
    settled_quantity: Quantity,
    reference_price: Price,
    gross_notional: Money,
    explicit_haircut: Money,
    gross_cashflow: Money,
    carrying_amount: Money,
    termination_fee: Money,
    net_cashflow: Money,
    cash_increase: Money,
    cash_decrease: Money,
    debt_increase: Money,
    realized_pnl: Money,
    before_position_version: u64,
    before_position_hash: String,
    after_position_version: u64,
    after_position_hash: String,
    ledger_transaction_id: String,
    ledger_transaction: LedgerTransaction,
    postings_hash: String,
    cashflow_payload_hash: String,
    status: SettlementCashflowStatusV1,
}

impl TerminationSettlementCashflowV1 {
    /// 创建一个完整地关闭现金-仅 NPC 多头-股票结算现金流。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        cashflow_id: String,
        idempotency_key: String,
        termination_batch_identity_hash: String,
        plan: &TerminationExecutionPlanRefV1,
        record: &TerminationPriceRecordV1,
        quote: &TerminationCashflowQuoteRefV1,
        account_id: String,
        batch_sequence: u32,
        cashflow_version: u32,
        settlement_game_day: u64,
        state_generation: u64,
        settled_quantity: Quantity,
        reference_price: Price,
        gross_notional: Money,
        explicit_haircut: Money,
        gross_cashflow: Money,
        carrying_amount: Money,
        termination_fee: Money,
        cash_decrease: Money,
        debt_increase: Money,
        before_position_version: u64,
        before_position_hash: String,
        after_position_version: u64,
        after_position_hash: String,
        ledger_transaction: LedgerTransaction,
    ) -> Result<Self, SettlementError> {
        if record.status() != TerminationPriceStatusV1::Certified
            || plan.status() != TerminationExecutionPlanStatusV1::Issued
            || plan.termination_price_record_id() != record.record_id()
            || plan.record_hash() != record.record_hash()
            || plan.termination_event_id() != record.termination_event_id()
            || plan.instrument_id() != record.instrument_id()
            || plan.game_day() != record.game_day()
            || quote.plan_id() != plan.plan_id()
            || quote.plan_hash() != plan.plan_hash()
            || quote.account_id() != account_id
            || quote.instrument_id() != plan.instrument_id()
            || quote.termination_event_id() != record.termination_event_id()
            || quote.termination_price_record_id() != record.record_id()
            || quote.record_series_id() != record.record_series_id()
            || quote.record_version() != record.record_version()
            || quote.record_hash() != record.record_hash()
            || quote.game_day() != record.game_day()
            || quote.collection_end_game_day() != record.collection_end_game_day()
            || quote.sample_window_hash() != record.sample_window_hash()
            || quote.record_state_generation() != record.state_generation()
            || quote.settlement_game_day() != settlement_game_day
            || quote.state_generation() != state_generation
            || quote.status() != TerminationCashflowQuoteStatusV1::Certified
        {
            return Err(SettlementError::new(
                "cashflow plan, record, or certified quote does not close",
            ));
        }
        if record.certified_median() != Some(reference_price) {
            return Err(SettlementError::new(
                "cashflow price is not the certified reference",
            ));
        }
        let expected_batch_identity = compute_batch_identity(&TerminationBatchIdentityPartsV1 {
            plan_id: plan.plan_id(),
            plan_hash: plan.plan_hash(),
            account_id: &account_id,
            batch_sequence,
            record_id: record.record_id(),
            record_series_id: record.record_series_id(),
            record_version: record.record_version(),
            record_hash: record.record_hash(),
            game_day: record.game_day(),
            collection_end_game_day: record.collection_end_game_day(),
            sample_window_hash: record.sample_window_hash(),
            record_state_generation: record.state_generation(),
            state_generation,
            market_evidence_hash: quote.market_evidence_hash(),
        })?;
        if expected_batch_identity != termination_batch_identity_hash {
            return Err(SettlementError::new(
                "cashflow termination-batch identity hash mismatch",
            ));
        }
        let expected_after_position_version = before_position_version
            .checked_add(1)
            .filter(|value| *value <= i64::MAX as u64)
            .ok_or_else(|| SettlementError::new("cashflow position version overflow"))?;
        if batch_sequence == 0
            || batch_sequence > i32::MAX as u32
            || cashflow_version == 0
            || cashflow_version > i32::MAX as u32
            || settlement_game_day > i64::MAX as u64
            || state_generation > i64::MAX as u64
            || after_position_version != expected_after_position_version
            || settled_quantity.units() <= 0
            || gross_notional.minor_units() <= 0
            || gross_cashflow.minor_units() <= 0
            || explicit_haircut.minor_units() < 0
            || carrying_amount.minor_units() < 0
            || termination_fee.minor_units() < 0
            || cash_decrease.minor_units() < 0
            || debt_increase.minor_units() < 0
        {
            return Err(SettlementError::new(
                "cashflow amount, version, or position fence is invalid",
            ));
        }
        let expected_notional = settled_quantity
            .units()
            .checked_mul(reference_price.raw())
            .ok_or_else(|| SettlementError::new("cashflow notional overflow"))?;
        if expected_notional != gross_notional.minor_units()
            || gross_notional
                .checked_sub(explicit_haircut)
                .map_err(|_| SettlementError::new("cashflow gross overflow"))?
                != gross_cashflow
        {
            return Err(SettlementError::new(
                "cashflow gross notional does not close",
            ));
        }
        let net_cashflow = gross_cashflow
            .checked_sub(termination_fee)
            .map_err(|_| SettlementError::new("cashflow net overflow"))?;
        let cash_increase = if net_cashflow.minor_units() > 0 {
            net_cashflow
        } else {
            Money::zero()
        };
        let obligation = if net_cashflow.minor_units() < 0 {
            Money::from_minor_units(
                net_cashflow
                    .minor_units()
                    .checked_neg()
                    .ok_or_else(|| SettlementError::new("cashflow obligation overflow"))?,
            )
        } else {
            Money::zero()
        };
        if cash_decrease
            .checked_add(debt_increase)
            .map_err(|_| SettlementError::new("cashflow waterfall overflow"))?
            != obligation
            || (cash_increase.minor_units() > 0
                && (cash_decrease.minor_units() != 0 || debt_increase.minor_units() != 0))
        {
            return Err(SettlementError::new(
                "cashflow cash waterfall does not conserve",
            ));
        }
        let realized_pnl = gross_cashflow
            .checked_sub(carrying_amount)
            .map_err(|_| SettlementError::new("cashflow PnL overflow"))?;
        validate_ledger_fence(
            &ledger_transaction,
            &account_id,
            &termination_batch_identity_hash,
            cashflow_version,
        )?;
        validate_postings(
            &ledger_transaction,
            &instrument_id_from_plan(plan),
            &termination_batch_identity_hash,
            cashflow_version,
            termination_fee,
            carrying_amount,
            settled_quantity,
            cash_increase,
            cash_decrease,
            debt_increase,
            realized_pnl,
        )?;
        let postings_hash = postings_hash_v1(ledger_transaction.postings())?;
        let mut cashflow = Self {
            cashflow_schema_version: 1,
            identity_schema_version: 1,
            cashflow_id: require_identifier(cashflow_id, "cashflow_id", 160)?,
            idempotency_key: require_identifier(idempotency_key, "idempotency_key", 256)?,
            termination_batch_identity_hash: require_hash(
                termination_batch_identity_hash,
                "termination_batch_identity_hash",
            )?,
            plan_id: plan.plan_id().to_owned(),
            plan_hash: plan.plan_hash().to_owned(),
            quote_id: quote.quote_id().to_owned(),
            quote_hash: quote.quote_hash().to_owned(),
            account_id: require_identifier(account_id, "account_id", 64)?,
            batch_sequence,
            cashflow_version,
            termination_price_record_id: record.record_id().to_owned(),
            record_series_id: record.record_series_id().to_owned(),
            record_version: record.record_version(),
            record_hash: record.record_hash().to_owned(),
            game_day: record.game_day(),
            collection_end_game_day: record.collection_end_game_day(),
            sample_window_hash: record.sample_window_hash().to_owned(),
            record_state_generation: record.state_generation(),
            settlement_game_day,
            state_generation,
            instrument_id: plan.instrument_id().to_owned(),
            settled_quantity,
            reference_price,
            gross_notional,
            explicit_haircut,
            gross_cashflow,
            carrying_amount,
            termination_fee,
            net_cashflow,
            cash_increase,
            cash_decrease,
            debt_increase,
            realized_pnl,
            before_position_version,
            before_position_hash: require_hash(before_position_hash, "before_position_hash")?,
            after_position_version,
            after_position_hash: require_hash(after_position_hash, "after_position_hash")?,
            ledger_transaction_id: ledger_transaction.transaction_id().to_owned(),
            ledger_transaction,
            postings_hash,
            cashflow_payload_hash: String::new(),
            status: SettlementCashflowStatusV1::Committed,
        };
        cashflow.cashflow_payload_hash = cashflow.compute_payload_hash()?;
        Ok(cashflow)
    }

    /// 返回现金流 schema 版本。
    #[must_use]
    pub const fn cashflow_schema_version(&self) -> u32 {
        self.cashflow_schema_version
    }

    /// 返回终止身份 schema 版本。
    #[must_use]
    pub const fn identity_schema_version(&self) -> u32 {
        self.identity_schema_version
    }

    /// 返回规范现金流载荷哈希。
    #[must_use]
    pub fn cashflow_payload_hash(&self) -> &str {
        &self.cashflow_payload_hash
    }

    /// 重新计算现金流载荷的规范哈希。
    pub fn recompute_payload_hash(&self) -> Result<String, SettlementError> {
        self.compute_payload_hash()
    }

    /// 从已持久化字段重新计算现金流载荷哈希。
    #[allow(clippy::too_many_arguments)]
    pub fn recompute_payload_hash_from_fields(
        cashflow_schema_version: u32,
        identity_schema_version: u32,
        cashflow_id: String,
        idempotency_key: String,
        termination_batch_identity_hash: String,
        plan_id: String,
        plan_hash: String,
        quote_id: String,
        quote_hash: String,
        account_id: String,
        batch_sequence: u32,
        cashflow_version: u32,
        termination_price_record_id: String,
        record_series_id: String,
        record_version: u32,
        record_hash: String,
        game_day: u64,
        collection_end_game_day: u64,
        sample_window_hash: String,
        record_state_generation: u64,
        settlement_game_day: u64,
        state_generation: u64,
        instrument_id: String,
        settled_quantity_units: i64,
        reference_price_raw: i64,
        gross_notional_minor_units: i64,
        explicit_haircut_minor_units: i64,
        gross_cashflow_minor_units: i64,
        carrying_amount_minor_units: i64,
        termination_fee_minor_units: i64,
        net_cashflow_minor_units: i64,
        cash_increase_minor_units: i64,
        cash_decrease_minor_units: i64,
        debt_increase_minor_units: i64,
        realized_pnl_minor_units: i64,
        before_position_version: u64,
        before_position_hash: String,
        after_position_version: u64,
        after_position_hash: String,
        ledger_transaction_id: String,
        postings_hash: String,
    ) -> Result<String, SettlementError> {
        if cashflow_schema_version != 1
            || identity_schema_version != 1
            || batch_sequence == 0
            || cashflow_version == 0
            || record_version == 0
            || settled_quantity_units <= 0
        {
            return Err(SettlementError::new(
                "cashflow hash versions or quantities are invalid",
            ));
        }
        let cashflow_id = require_identifier(cashflow_id, "cashflow_id", 160)?;
        let idempotency_key = require_identifier(idempotency_key, "idempotency_key", 256)?;
        let termination_batch_identity_hash = require_hash(
            termination_batch_identity_hash,
            "termination_batch_identity_hash",
        )?;
        let plan_id = require_identifier(plan_id, "plan_id", 160)?;
        let plan_hash = require_hash(plan_hash, "plan_hash")?;
        let quote_id = require_identifier(quote_id, "quote_id", 160)?;
        let quote_hash = require_hash(quote_hash, "quote_hash")?;
        let account_id = require_identifier(account_id, "account_id", 64)?;
        let termination_price_record_id = require_identifier(
            termination_price_record_id,
            "termination_price_record_id",
            160,
        )?;
        let record_series_id = require_identifier(record_series_id, "record_series_id", 160)?;
        let record_hash = require_hash(record_hash, "record_hash")?;
        let sample_window_hash = require_hash(sample_window_hash, "sample_window_hash")?;
        let instrument_id = require_identifier(instrument_id, "instrument_id", 128)?;
        let before_position_hash = require_hash(before_position_hash, "before_position_hash")?;
        let after_position_hash = require_hash(after_position_hash, "after_position_hash")?;
        let ledger_transaction_id =
            require_identifier(ledger_transaction_id, "ledger_transaction_id", 128)?;
        let postings_hash = require_hash(postings_hash, "postings_hash")?;
        CashflowHashParts {
            cashflow_schema_version,
            identity_schema_version,
            cashflow_id: &cashflow_id,
            idempotency_key: &idempotency_key,
            termination_batch_identity_hash: &termination_batch_identity_hash,
            plan_id: &plan_id,
            plan_hash: &plan_hash,
            quote_id: &quote_id,
            quote_hash: &quote_hash,
            account_id: &account_id,
            batch_sequence,
            cashflow_version,
            termination_price_record_id: &termination_price_record_id,
            record_series_id: &record_series_id,
            record_version,
            record_hash: &record_hash,
            game_day,
            collection_end_game_day,
            sample_window_hash: &sample_window_hash,
            record_state_generation,
            settlement_game_day,
            state_generation,
            instrument_id: &instrument_id,
            settled_quantity_units,
            reference_price_raw,
            gross_notional_minor_units,
            explicit_haircut_minor_units,
            gross_cashflow_minor_units,
            carrying_amount_minor_units,
            termination_fee_minor_units,
            net_cashflow_minor_units,
            cash_increase_minor_units,
            cash_decrease_minor_units,
            debt_increase_minor_units,
            realized_pnl_minor_units,
            before_position_version,
            before_position_hash: &before_position_hash,
            after_position_version,
            after_position_hash: &after_position_hash,
            ledger_transaction_id: &ledger_transaction_id,
            postings_hash: &postings_hash,
        }
        .hash()
    }

    /// 返回规范 posting-set 哈希。
    #[must_use]
    pub fn postings_hash(&self) -> &str {
        &self.postings_hash
    }

    /// 返回精确已提交账本交易。
    #[must_use]
    pub fn ledger_transaction(&self) -> &LedgerTransaction {
        &self.ledger_transaction
    }

    /// 返回稳定现金流身份。
    #[must_use]
    pub fn cashflow_id(&self) -> &str {
        &self.cashflow_id
    }

    /// 返回现金流幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回终止批次规范身份哈希。
    #[must_use]
    pub fn termination_batch_identity_hash(&self) -> &str {
        &self.termination_batch_identity_hash
    }

    /// 返回执行计划身份。
    #[must_use]
    pub fn plan_id(&self) -> &str {
        &self.plan_id
    }

    /// 返回执行计划哈希。
    #[must_use]
    pub fn plan_hash(&self) -> &str {
        &self.plan_hash
    }

    /// 返回流动性报价身份。
    #[must_use]
    pub fn quote_id(&self) -> &str {
        &self.quote_id
    }

    /// 返回流动性报价哈希。
    #[must_use]
    pub fn quote_hash(&self) -> &str {
        &self.quote_hash
    }

    /// 返回账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回队列内批次序列。
    #[must_use]
    pub const fn batch_sequence(&self) -> u32 {
        self.batch_sequence
    }

    /// 返回现金流版本。
    #[must_use]
    pub const fn cashflow_version(&self) -> u32 {
        self.cashflow_version
    }

    /// 返回价格记录身份。
    #[must_use]
    pub fn termination_price_record_id(&self) -> &str {
        &self.termination_price_record_id
    }

    /// 返回价格记录系列身份。
    #[must_use]
    pub fn record_series_id(&self) -> &str {
        &self.record_series_id
    }

    /// 返回价格记录版本。
    #[must_use]
    pub const fn record_version(&self) -> u32 {
        self.record_version
    }

    /// 返回价格记录哈希。
    #[must_use]
    pub fn record_hash(&self) -> &str {
        &self.record_hash
    }

    /// 返回结算游戏日。
    #[must_use]
    pub const fn settlement_game_day(&self) -> u64 {
        self.settlement_game_day
    }

    /// 返回执行状态代次。
    #[must_use]
    pub const fn state_generation(&self) -> u64 {
        self.state_generation
    }

    /// 返回本批次结算数量。
    #[must_use]
    pub const fn settled_quantity(&self) -> Quantity {
        self.settled_quantity
    }

    /// 返回已认证参考价。
    #[must_use]
    pub const fn reference_price(&self) -> Price {
        self.reference_price
    }

    /// 返回折价前批次名义金额。
    #[must_use]
    pub const fn gross_notional(&self) -> Money {
        self.gross_notional
    }

    /// 返回显式终止折价金额。
    #[must_use]
    pub const fn explicit_haircut(&self) -> Money {
        self.explicit_haircut
    }

    /// 返回折价后的毛现金流。
    #[must_use]
    pub const fn gross_cashflow(&self) -> Money {
        self.gross_cashflow
    }

    /// 返回已结算持仓成本。
    #[must_use]
    pub const fn carrying_amount(&self) -> Money {
        self.carrying_amount
    }

    /// 返回终止费用。
    #[must_use]
    pub const fn termination_fee(&self) -> Money {
        self.termination_fee
    }

    /// 返回费用后的有符号净现金流。
    #[must_use]
    pub const fn net_cashflow(&self) -> Money {
        self.net_cashflow
    }

    /// 返回自由现金增加额。
    #[must_use]
    pub const fn cash_increase(&self) -> Money {
        self.cash_increase
    }

    /// 返回自由现金减少额。
    #[must_use]
    pub const fn cash_decrease(&self) -> Money {
        self.cash_decrease
    }

    /// 返回债务增加额。
    #[must_use]
    pub const fn debt_increase(&self) -> Money {
        self.debt_increase
    }

    /// 返回相对持仓成本的已实现盈亏。
    #[must_use]
    pub const fn realized_pnl(&self) -> Money {
        self.realized_pnl
    }

    /// 返回结算前持仓版本。
    #[must_use]
    pub const fn before_position_version(&self) -> u64 {
        self.before_position_version
    }

    /// 返回结算前持仓载荷哈希。
    #[must_use]
    pub fn before_position_hash(&self) -> &str {
        &self.before_position_hash
    }

    /// 返回结算后持仓版本。
    #[must_use]
    pub const fn after_position_version(&self) -> u64 {
        self.after_position_version
    }

    /// 返回结算后持仓载荷哈希。
    #[must_use]
    pub fn after_position_hash(&self) -> &str {
        &self.after_position_hash
    }

    fn compute_payload_hash(&self) -> Result<String, SettlementError> {
        CashflowHashParts {
            cashflow_schema_version: self.cashflow_schema_version,
            identity_schema_version: self.identity_schema_version,
            cashflow_id: &self.cashflow_id,
            idempotency_key: &self.idempotency_key,
            termination_batch_identity_hash: &self.termination_batch_identity_hash,
            plan_id: &self.plan_id,
            plan_hash: &self.plan_hash,
            quote_id: &self.quote_id,
            quote_hash: &self.quote_hash,
            account_id: &self.account_id,
            batch_sequence: self.batch_sequence,
            cashflow_version: self.cashflow_version,
            termination_price_record_id: &self.termination_price_record_id,
            record_series_id: &self.record_series_id,
            record_version: self.record_version,
            record_hash: &self.record_hash,
            game_day: self.game_day,
            collection_end_game_day: self.collection_end_game_day,
            sample_window_hash: &self.sample_window_hash,
            record_state_generation: self.record_state_generation,
            settlement_game_day: self.settlement_game_day,
            state_generation: self.state_generation,
            instrument_id: &self.instrument_id,
            settled_quantity_units: self.settled_quantity.units(),
            reference_price_raw: self.reference_price.raw(),
            gross_notional_minor_units: self.gross_notional.minor_units(),
            explicit_haircut_minor_units: self.explicit_haircut.minor_units(),
            gross_cashflow_minor_units: self.gross_cashflow.minor_units(),
            carrying_amount_minor_units: self.carrying_amount.minor_units(),
            termination_fee_minor_units: self.termination_fee.minor_units(),
            net_cashflow_minor_units: self.net_cashflow.minor_units(),
            cash_increase_minor_units: self.cash_increase.minor_units(),
            cash_decrease_minor_units: self.cash_decrease.minor_units(),
            debt_increase_minor_units: self.debt_increase.minor_units(),
            realized_pnl_minor_units: self.realized_pnl.minor_units(),
            before_position_version: self.before_position_version,
            before_position_hash: &self.before_position_hash,
            after_position_version: self.after_position_version,
            after_position_hash: &self.after_position_hash,
            ledger_transaction_id: &self.ledger_transaction_id,
            postings_hash: &self.postings_hash,
        }
        .hash()
    }
}

struct CashflowHashParts<'a> {
    cashflow_schema_version: u32,
    identity_schema_version: u32,
    cashflow_id: &'a str,
    idempotency_key: &'a str,
    termination_batch_identity_hash: &'a str,
    plan_id: &'a str,
    plan_hash: &'a str,
    quote_id: &'a str,
    quote_hash: &'a str,
    account_id: &'a str,
    batch_sequence: u32,
    cashflow_version: u32,
    termination_price_record_id: &'a str,
    record_series_id: &'a str,
    record_version: u32,
    record_hash: &'a str,
    game_day: u64,
    collection_end_game_day: u64,
    sample_window_hash: &'a str,
    record_state_generation: u64,
    settlement_game_day: u64,
    state_generation: u64,
    instrument_id: &'a str,
    settled_quantity_units: i64,
    reference_price_raw: i64,
    gross_notional_minor_units: i64,
    explicit_haircut_minor_units: i64,
    gross_cashflow_minor_units: i64,
    carrying_amount_minor_units: i64,
    termination_fee_minor_units: i64,
    net_cashflow_minor_units: i64,
    cash_increase_minor_units: i64,
    cash_decrease_minor_units: i64,
    debt_increase_minor_units: i64,
    realized_pnl_minor_units: i64,
    before_position_version: u64,
    before_position_hash: &'a str,
    after_position_version: u64,
    after_position_hash: &'a str,
    ledger_transaction_id: &'a str,
    postings_hash: &'a str,
}

impl CashflowHashParts<'_> {
    fn hash(&self) -> Result<String, SettlementError> {
        let mut writer = writer("sector_bourse.termination-cashflow-payload/v1")?;
        for value in [
            self.cashflow_schema_version.to_string(),
            self.identity_schema_version.to_string(),
            self.cashflow_id.to_owned(),
            self.idempotency_key.to_owned(),
            self.termination_batch_identity_hash.to_owned(),
            self.plan_id.to_owned(),
            self.plan_hash.to_owned(),
            self.quote_id.to_owned(),
            self.quote_hash.to_owned(),
            self.account_id.to_owned(),
            self.batch_sequence.to_string(),
            self.cashflow_version.to_string(),
            self.termination_price_record_id.to_owned(),
            self.record_series_id.to_owned(),
            self.record_version.to_string(),
            self.record_hash.to_owned(),
            self.game_day.to_string(),
            self.collection_end_game_day.to_string(),
            self.sample_window_hash.to_owned(),
            self.record_state_generation.to_string(),
            self.settlement_game_day.to_string(),
            self.state_generation.to_string(),
            self.instrument_id.to_owned(),
            self.settled_quantity_units.to_string(),
            self.reference_price_raw.to_string(),
            self.gross_notional_minor_units.to_string(),
            self.explicit_haircut_minor_units.to_string(),
            self.gross_cashflow_minor_units.to_string(),
            self.carrying_amount_minor_units.to_string(),
            self.termination_fee_minor_units.to_string(),
            self.net_cashflow_minor_units.to_string(),
            self.cash_increase_minor_units.to_string(),
            self.cash_decrease_minor_units.to_string(),
            self.debt_increase_minor_units.to_string(),
            self.realized_pnl_minor_units.to_string(),
            self.before_position_version.to_string(),
            self.before_position_hash.to_owned(),
            self.after_position_version.to_string(),
            self.after_position_hash.to_owned(),
            self.ledger_transaction_id.to_owned(),
            self.postings_hash.to_owned(),
        ] {
            text(&mut writer, &value)?;
        }
        text(&mut writer, "COMMITTED")?;
        Ok(writer.finish_hex())
    }
}

fn instrument_id_from_plan(plan: &TerminationExecutionPlanRefV1) -> String {
    plan.instrument_id().to_owned()
}

fn validate_ledger_fence(
    ledger: &LedgerTransaction,
    account_id: &str,
    termination_hash: &str,
    cashflow_version: u32,
) -> Result<(), SettlementError> {
    if ledger.account_id() != account_id
        || ledger.kind() != LedgerTransactionKind::TerminationSettlement
        || ledger.status() != LedgerStatus::Committed
        || ledger.termination_batch_identity_hash() != Some(termination_hash)
        || ledger.settlement_cashflow_version() != Some(cashflow_version)
    {
        return Err(SettlementError::new(
            "cashflow ledger transaction does not repeat the fence",
        ));
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn validate_postings(
    ledger: &LedgerTransaction,
    instrument_id: &str,
    termination_hash: &str,
    cashflow_version: u32,
    termination_fee: Money,
    carrying_amount: Money,
    settled_quantity: Quantity,
    cash_increase: Money,
    cash_decrease: Money,
    debt_increase: Money,
    realized_pnl: Money,
) -> Result<(), SettlementError> {
    let mut fee_seen = false;
    let mut position_seen = false;
    let mut cash_seen = false;
    let mut debt_seen = false;
    let mut pnl_seen = false;
    for posting in ledger.postings() {
        if posting.instrument_id() != Some(instrument_id)
            || posting.termination_batch_identity_hash() != Some(termination_hash)
            || posting.settlement_cashflow_version() != Some(cashflow_version)
        {
            return Err(SettlementError::new(
                "cashflow posting evidence does not close",
            ));
        }
        match posting.account_code() {
            AccountCode::FeeExpense => {
                if fee_seen
                    || posting.debit_amount() != termination_fee
                    || posting.credit_amount() != Money::zero()
                    || posting.quantity().is_some()
                {
                    return Err(SettlementError::new("cashflow fee posting does not close"));
                }
                fee_seen = true;
            }
            AccountCode::LongPosition => {
                if position_seen
                    || posting.debit_amount() != Money::zero()
                    || posting.credit_amount() != carrying_amount
                    || posting.quantity() != Some(settled_quantity.units())
                {
                    return Err(SettlementError::new(
                        "cashflow position posting does not close",
                    ));
                }
                position_seen = true;
            }
            AccountCode::CashFree => {
                if cash_seen
                    || posting.debit_amount() != cash_increase
                    || posting.credit_amount() != cash_decrease
                    || posting.quantity().is_some()
                {
                    return Err(SettlementError::new("cashflow cash posting does not close"));
                }
                cash_seen = true;
            }
            AccountCode::Debt => {
                if debt_seen
                    || posting.debit_amount() != Money::zero()
                    || posting.credit_amount() != debt_increase
                    || posting.quantity().is_some()
                {
                    return Err(SettlementError::new("cashflow debt posting does not close"));
                }
                debt_seen = true;
            }
            AccountCode::RealizedPnl => {
                let expected_debit = if realized_pnl.is_negative() {
                    Money::from_minor_units(
                        realized_pnl
                            .minor_units()
                            .checked_neg()
                            .ok_or_else(|| SettlementError::new("realized PnL posting overflow"))?,
                    )
                } else {
                    Money::zero()
                };
                let expected_credit = if realized_pnl.minor_units() > 0 {
                    realized_pnl
                } else {
                    Money::zero()
                };
                if pnl_seen
                    || posting.debit_amount() != expected_debit
                    || posting.credit_amount() != expected_credit
                    || posting.quantity().is_some()
                {
                    return Err(SettlementError::new(
                        "cashflow realized-pnl posting does not close",
                    ));
                }
                pnl_seen = true;
            }
            _ => {
                return Err(SettlementError::new(
                    "cashflow contains an unsupported posting",
                ));
            }
        }
    }
    if fee_seen != (termination_fee.minor_units() > 0)
        || !position_seen
        || cash_seen != (cash_increase.minor_units() > 0 || cash_decrease.minor_units() > 0)
        || debt_seen != (debt_increase.minor_units() > 0)
        || pnl_seen != (realized_pnl.minor_units() != 0)
    {
        return Err(SettlementError::new("cashflow posting set is incomplete"));
    }
    Ok(())
}

/// 计算已校验过账集合的规范哈希。
pub fn postings_hash_v1(postings: &[LedgerPosting]) -> Result<String, SettlementError> {
    let mut writer = writer("TERMINATION_POSTINGS_V1")?;
    text(&mut writer, &postings.len().to_string())?;
    for posting in postings {
        text(&mut writer, posting.account_code().persisted_name())?;
        text(
            &mut writer,
            &posting.debit_amount().minor_units().to_string(),
        )?;
        text(
            &mut writer,
            &posting.credit_amount().minor_units().to_string(),
        )?;
        text(&mut writer, posting.instrument_id().unwrap_or("none"))?;
        text(
            &mut writer,
            &posting
                .quantity()
                .map_or_else(|| "none".to_owned(), |value| value.to_string()),
        )?;
        text(
            &mut writer,
            posting.termination_batch_identity_hash().unwrap_or("none"),
        )?;
        text(
            &mut writer,
            &posting
                .settlement_cashflow_version()
                .map_or_else(|| "none".to_owned(), |value| value.to_string()),
        )?;
        text(&mut writer, posting.memo_key().unwrap_or("none"))?;
    }
    Ok(writer.finish_hex())
}

fn writer(domain: &str) -> Result<CanonicalWriter, SettlementError> {
    CanonicalWriter::new(domain).map_err(|failure| SettlementError::new(failure.to_string()))
}

fn text(writer: &mut CanonicalWriter, value: &str) -> Result<(), SettlementError> {
    writer
        .text(value)
        .map_err(|failure| SettlementError::new(failure.to_string()))
}

fn require_identifier(
    value: String,
    label: &str,
    maximum_length: usize,
) -> Result<String, SettlementError> {
    if value.is_empty()
        || value.len() > maximum_length
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must be visible ASCII without spaces and within length limits"
        )));
    }
    Ok(value)
}

fn require_hash(value: String, label: &str) -> Result<String, SettlementError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(SettlementError::new(format!(
            "{label} must contain 64 lower-case hexadecimal digits"
        )));
    }
    Ok(value)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{decode_termination_execution_plan, decode_termination_price_record};
    use sxb_ledger::{LedgerStatus, LedgerTransactionKind};

    const RECORD_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-price-record-certified-v1.json");
    const PLAN_JSON: &str =
        include_str!("../../../fixtures/settlement/termination-execution-plan-v1.json");
    const BATCH_IDENTITY_HASH: &str =
        "c7b10f0c40bb3e3cebf50777072a6a830b0243313ef732ac87aeacbb4a2ad8f4";
    #[test]
    fn cashflow_hashes_match_java_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let plan =
            decode_termination_execution_plan(PLAN_JSON.trim_end_matches(['\r', '\n']), &record)?;
        let plan_ref = plan.reference()?;
        let quote = quote_ref(&record, &plan_ref)?;
        let ledger = ledger_transaction()?;
        let cashflow = TerminationSettlementCashflowV1::new(
            "cashflow-a".to_owned(),
            "cashflow-key-a".to_owned(),
            BATCH_IDENTITY_HASH.to_owned(),
            &plan_ref,
            &record,
            &quote,
            "account-a".to_owned(),
            1,
            1,
            12,
            2,
            Quantity::from_units(25)?,
            Price::from_raw(100_000)?,
            Money::from_minor_units(2_500_000),
            Money::zero(),
            Money::from_minor_units(2_500_000),
            Money::from_minor_units(2_000_000),
            Money::from_minor_units(10_000),
            Money::zero(),
            Money::zero(),
            1,
            repeat('1'),
            2,
            repeat('2'),
            ledger,
        )?;
        assert_eq!(
            cashflow.postings_hash(),
            "df5e58b0d81d221b81dcc59a4fc4e9285103fd53121a9c032638f34f04428e3a"
        );
        assert_eq!(
            cashflow.cashflow_payload_hash(),
            "bfa72badd9ceeb0e98954d89be09f726d110a41d78d2d2e76a2a8a0db45444bf"
        );
        Ok(())
    }

    #[test]
    fn cashflow_rejects_non_certified_quote_and_uncertified_reference(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let plan =
            decode_termination_execution_plan(PLAN_JSON.trim_end_matches(['\r', '\n']), &record)?;
        let plan_ref = plan.reference()?;
        let ledger = ledger_transaction()?;
        let deferred_quote = quote_ref_with_status(
            &record,
            &plan_ref,
            TerminationCashflowQuoteStatusV1::Deferred,
        )?;
        assert!(TerminationSettlementCashflowV1::new(
            "cashflow-a".to_owned(),
            "cashflow-key-a".to_owned(),
            BATCH_IDENTITY_HASH.to_owned(),
            &plan_ref,
            &record,
            &deferred_quote,
            "account-a".to_owned(),
            1,
            1,
            12,
            2,
            Quantity::from_units(25)?,
            Price::from_raw(100_000)?,
            Money::from_minor_units(2_500_000),
            Money::zero(),
            Money::from_minor_units(2_500_000),
            Money::from_minor_units(2_000_000),
            Money::from_minor_units(10_000),
            Money::zero(),
            Money::zero(),
            1,
            repeat('1'),
            2,
            repeat('2'),
            ledger,
        )
        .is_err());

        let certified_quote = quote_ref(&record, &plan_ref)?;
        let wrong_price = Price::from_raw(99_999)?;
        assert!(TerminationSettlementCashflowV1::new(
            "cashflow-a".to_owned(),
            "cashflow-key-a".to_owned(),
            BATCH_IDENTITY_HASH.to_owned(),
            &plan_ref,
            &record,
            &certified_quote,
            "account-a".to_owned(),
            1,
            1,
            12,
            2,
            Quantity::from_units(25)?,
            wrong_price,
            Money::from_minor_units(2_499_975),
            Money::zero(),
            Money::from_minor_units(2_499_975),
            Money::from_minor_units(2_000_000),
            Money::from_minor_units(10_000),
            Money::zero(),
            Money::zero(),
            1,
            repeat('1'),
            2,
            repeat('2'),
            ledger_transaction()?,
        )
        .is_err());

        assert!(TerminationSettlementCashflowV1::new(
            "cashflow-a".to_owned(),
            "cashflow-key-a".to_owned(),
            BATCH_IDENTITY_HASH.to_owned(),
            &plan_ref,
            &record,
            &certified_quote,
            "account-a".to_owned(),
            1,
            1,
            12,
            2,
            Quantity::from_units(25)?,
            Price::from_raw(100_000)?,
            Money::from_minor_units(2_500_000),
            Money::zero(),
            Money::from_minor_units(2_500_000),
            Money::from_minor_units(2_000_000),
            Money::from_minor_units(10_000),
            Money::zero(),
            Money::zero(),
            i64::MAX as u64,
            repeat('1'),
            i64::MAX as u64,
            repeat('2'),
            ledger_transaction()?,
        )
        .is_err());
        Ok(())
    }

    #[test]
    fn cashflow_rejects_wrong_ledger_kind_or_status_and_java_range_overflow(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_termination_price_record(RECORD_JSON.trim_end_matches(['\r', '\n']))?;
        let plan =
            decode_termination_execution_plan(PLAN_JSON.trim_end_matches(['\r', '\n']), &record)?;
        let plan_ref = plan.reference()?;
        let quote = quote_ref(&record, &plan_ref)?;
        assert!(TerminationCashflowQuoteRefV1::new(
            "quote-a".to_owned(),
            repeat('a'),
            plan_ref.plan_id().to_owned(),
            plan_ref.plan_hash().to_owned(),
            "account-a".to_owned(),
            plan_ref.instrument_id().to_owned(),
            plan_ref.termination_event_id().to_owned(),
            record.record_id().to_owned(),
            record.record_series_id().to_owned(),
            0x8000_0000_u32,
            record.record_hash().to_owned(),
            record.game_day(),
            record.collection_end_game_day(),
            record.sample_window_hash().to_owned(),
            record.state_generation(),
            12,
            2,
            "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee".to_owned(),
            TerminationCashflowQuoteStatusV1::Certified,
        )
        .is_err());
        for (kind, status) in [
            (
                LedgerTransactionKind::TerminationSettlement,
                LedgerStatus::Prepared,
            ),
            (
                LedgerTransactionKind::TradeSettlement,
                LedgerStatus::Committed,
            ),
        ] {
            assert!(TerminationSettlementCashflowV1::new(
                "cashflow-a".to_owned(),
                "cashflow-key-a".to_owned(),
                BATCH_IDENTITY_HASH.to_owned(),
                &plan_ref,
                &record,
                &quote,
                "account-a".to_owned(),
                1,
                1,
                12,
                2,
                Quantity::from_units(25)?,
                Price::from_raw(100_000)?,
                Money::from_minor_units(2_500_000),
                Money::zero(),
                Money::from_minor_units(2_500_000),
                Money::from_minor_units(2_000_000),
                Money::from_minor_units(10_000),
                Money::zero(),
                Money::zero(),
                1,
                repeat('1'),
                2,
                repeat('2'),
                ledger_transaction_with(kind, status)?,
            )
            .is_err());
        }
        assert!(TerminationSettlementCashflowV1::new(
            "cashflow-a".to_owned(),
            "cashflow-key-a".to_owned(),
            BATCH_IDENTITY_HASH.to_owned(),
            &plan_ref,
            &record,
            &quote,
            "account-a".to_owned(),
            0x8000_0000_u32,
            1,
            12,
            2,
            Quantity::from_units(25)?,
            Price::from_raw(100_000)?,
            Money::from_minor_units(2_500_000),
            Money::zero(),
            Money::from_minor_units(2_500_000),
            Money::from_minor_units(2_000_000),
            Money::from_minor_units(10_000),
            Money::zero(),
            Money::zero(),
            1,
            repeat('1'),
            2,
            repeat('2'),
            ledger_transaction()?,
        )
        .is_err());
        assert!(TerminationSettlementCashflowV1::new(
            "cashflow-a".to_owned(),
            "cashflow-key-a".to_owned(),
            BATCH_IDENTITY_HASH.to_owned(),
            &plan_ref,
            &record,
            &quote,
            "account-a".to_owned(),
            1,
            1,
            0x8000_0000_0000_0000_u64,
            2,
            Quantity::from_units(25)?,
            Price::from_raw(100_000)?,
            Money::from_minor_units(2_500_000),
            Money::zero(),
            Money::from_minor_units(2_500_000),
            Money::from_minor_units(2_000_000),
            Money::from_minor_units(10_000),
            Money::zero(),
            Money::zero(),
            1,
            repeat('1'),
            2,
            repeat('2'),
            ledger_transaction()?,
        )
        .is_err());
        Ok(())
    }

    fn quote_ref(
        record: &TerminationPriceRecordV1,
        plan: &TerminationExecutionPlanRefV1,
    ) -> Result<TerminationCashflowQuoteRefV1, SettlementError> {
        quote_ref_with_status(record, plan, TerminationCashflowQuoteStatusV1::Certified)
    }

    fn quote_ref_with_status(
        record: &TerminationPriceRecordV1,
        plan: &TerminationExecutionPlanRefV1,
        status: TerminationCashflowQuoteStatusV1,
    ) -> Result<TerminationCashflowQuoteRefV1, SettlementError> {
        TerminationCashflowQuoteRefV1::new(
            "quote-a".to_owned(),
            "d5097448e47fd80ef73bc62814722764100aaf7e5203577148231c9539902c15".to_owned(),
            plan.plan_id().to_owned(),
            plan.plan_hash().to_owned(),
            "account-a".to_owned(),
            plan.instrument_id().to_owned(),
            plan.termination_event_id().to_owned(),
            record.record_id().to_owned(),
            record.record_series_id().to_owned(),
            record.record_version(),
            record.record_hash().to_owned(),
            record.game_day(),
            record.collection_end_game_day(),
            record.sample_window_hash().to_owned(),
            record.state_generation(),
            12,
            2,
            "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee".to_owned(),
            status,
        )
    }

    fn ledger_transaction() -> Result<LedgerTransaction, Box<dyn std::error::Error>> {
        ledger_transaction_with(
            LedgerTransactionKind::TerminationSettlement,
            LedgerStatus::Committed,
        )
    }

    fn ledger_transaction_with(
        kind: LedgerTransactionKind,
        status: LedgerStatus,
    ) -> Result<LedgerTransaction, Box<dyn std::error::Error>> {
        let postings = vec![
            LedgerPosting::new(
                AccountCode::CashFree,
                Money::from_minor_units(2_490_000),
                Money::zero(),
                Some("equity:a".to_owned()),
                None,
                Some(BATCH_IDENTITY_HASH.to_owned()),
                Some(1),
                None,
            )?,
            LedgerPosting::new(
                AccountCode::FeeExpense,
                Money::from_minor_units(10_000),
                Money::zero(),
                Some("equity:a".to_owned()),
                None,
                Some(BATCH_IDENTITY_HASH.to_owned()),
                Some(1),
                None,
            )?,
            LedgerPosting::new(
                AccountCode::LongPosition,
                Money::zero(),
                Money::from_minor_units(2_000_000),
                Some("equity:a".to_owned()),
                Some(25),
                Some(BATCH_IDENTITY_HASH.to_owned()),
                Some(1),
                None,
            )?,
            LedgerPosting::new(
                AccountCode::RealizedPnl,
                Money::zero(),
                Money::from_minor_units(500_000),
                Some("equity:a".to_owned()),
                None,
                Some(BATCH_IDENTITY_HASH.to_owned()),
                Some(1),
                None,
            )?,
        ];
        Ok(LedgerTransaction::new(
            "ledger-a".to_owned(),
            "account-a".to_owned(),
            "ledger-key-a".to_owned(),
            200,
            kind,
            status,
            Some("termination-event-a".to_owned()),
            Some(format!(
                "sector_bourse.termination-batch/{}/v1",
                BATCH_IDENTITY_HASH
            )),
            Some(BATCH_IDENTITY_HASH.to_owned()),
            Some(1),
            postings,
        )?)
    }

    fn repeat(value: char) -> String {
        std::iter::repeat_n(value, 64).collect()
    }
}
