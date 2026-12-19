//! 不可变账本分录和平衡交易值。
//! 边界：构造时校验单边记账、数量、可选字段和审计栅栏，不修改账本 owner。
//! 风险：字段顺序、符号方向和可选引用必须与账本哈希及规范 JSON 保持一致。

use crate::contracts::{
    AccountCode, LedgerError, LedgerErrorCode, LedgerStatus, LedgerTransactionKind,
};
use crate::text::{optional_identifier, optional_sha256, require_identifier};
use std::collections::BTreeMap;
use sxb_types::Money;

/// 不可变一个-sided 账本分录。
#[derive(Clone, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub struct LedgerPosting {
    account_code: AccountCode,
    debit: Money,
    credit: Money,
    instrument_id: Option<String>,
    quantity: Option<i64>,
    termination_batch_identity_hash: Option<String>,
    settlement_cashflow_version: Option<u32>,
    memo_key: Option<String>,
}

impl LedgerPosting {
    /// 创建一个已校验借方分录不包含可选元数据。
    pub fn debit_posting(account_code: AccountCode, amount: Money) -> Result<Self, LedgerError> {
        Self::new(
            account_code,
            amount,
            Money::zero(),
            None,
            None,
            None,
            None,
            None,
        )
    }

    /// 创建一个已校验信用点分录不包含可选元数据。
    pub fn credit_posting(account_code: AccountCode, amount: Money) -> Result<Self, LedgerError> {
        Self::new(
            account_code,
            Money::zero(),
            amount,
            None,
            None,
            None,
            None,
            None,
        )
    }

    /// 创建完整地已校验分录。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        account_code: AccountCode,
        debit: Money,
        credit: Money,
        instrument_id: Option<String>,
        quantity: Option<i64>,
        termination_batch_identity_hash: Option<String>,
        settlement_cashflow_version: Option<u32>,
        memo_key: Option<String>,
    ) -> Result<Self, LedgerError> {
        if account_code.is_control_account() {
            return Err(LedgerError::new(
                LedgerErrorCode::CashControlPostingForbidden,
                Some("CASH_CONTROL cannot be posted directly".to_owned()),
            ));
        }
        if debit.is_negative()
            || credit.is_negative()
            || (debit.minor_units() > 0) == (credit.minor_units() > 0)
        {
            return Err(LedgerError::new(
                LedgerErrorCode::InvalidPosting,
                Some("exactly one posting side must be strictly positive".to_owned()),
            ));
        }
        let instrument_id = optional_identifier(instrument_id, "instrumentId", 128)?;
        if quantity.is_some_and(|value| value <= 0)
            || (quantity.is_some() && instrument_id.is_none())
        {
            return Err(LedgerError::new(
                LedgerErrorCode::InvalidPosting,
                Some("quantity must be positive and require instrumentId".to_owned()),
            ));
        }
        let termination_batch_identity_hash = optional_sha256(
            termination_batch_identity_hash,
            "terminationBatchIdentityHash",
        )?;
        validate_settlement_version(settlement_cashflow_version)?;
        if termination_batch_identity_hash.is_some() != settlement_cashflow_version.is_some() {
            return Err(LedgerError::new(
                LedgerErrorCode::InvalidAuditFence,
                Some("termination hash and settlement version must be paired".to_owned()),
            ));
        }
        let memo_key = optional_identifier(memo_key, "memoKey", 128)?;
        Ok(Self {
            account_code,
            debit,
            credit,
            instrument_id,
            quantity,
            termination_batch_identity_hash,
            settlement_cashflow_version,
            memo_key,
        })
    }

    /// 返回 affected 账户。
    #[must_use]
    pub const fn account_code(&self) -> AccountCode {
        self.account_code
    }

    /// 返回借方金额。
    #[must_use]
    pub const fn debit_amount(&self) -> Money {
        self.debit
    }

    /// 返回信用点金额。
    #[must_use]
    pub const fn credit_amount(&self) -> Money {
        self.credit
    }

    /// 返回可选标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> Option<&str> {
        self.instrument_id.as_deref()
    }

    /// 返回可选的整单位数量。
    #[must_use]
    pub const fn quantity(&self) -> Option<i64> {
        self.quantity
    }

    /// 返回可选终止身份哈希。
    #[must_use]
    pub fn termination_batch_identity_hash(&self) -> Option<&str> {
        self.termination_batch_identity_hash.as_deref()
    }

    /// 返回可选结算现金流版本。
    #[must_use]
    pub const fn settlement_cashflow_version(&self) -> Option<u32> {
        self.settlement_cashflow_version
    }

    /// 返回可选 memo 键。
    #[must_use]
    pub fn memo_key(&self) -> Option<&str> {
        self.memo_key.as_deref()
    }

    /// 按公司目录股票身份和终止批次映射重建分录，并保持金额、数量与备注不变。
    ///
    /// 股票主键与非空终止批次身份必须由调用方提供精确目标；缺失映射拒绝返回半成品。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
        termination_batch_identity_hashes: &BTreeMap<String, String>,
    ) -> Result<Self, LedgerError> {
        let instrument_id = match self.instrument_id.as_deref() {
            Some(value) if value.starts_with("equity:") || value.starts_with("eq.") => {
                Some(require_mapping(instrument_ids, value, "instrumentId")?)
            }
            Some(value) => Some(value.to_owned()),
            None => None,
        };
        let termination_batch_identity_hash = match self.termination_batch_identity_hash.as_deref()
        {
            Some(value) => Some(require_mapping(
                termination_batch_identity_hashes,
                value,
                "terminationBatchIdentityHash",
            )?),
            None => None,
        };
        Self::new(
            self.account_code,
            self.debit,
            self.credit,
            instrument_id,
            self.quantity,
            termination_batch_identity_hash,
            self.settlement_cashflow_version,
            self.memo_key.clone(),
        )
    }
}

/// 不可变 balanced 账本交易。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LedgerTransaction {
    transaction_id: String,
    account_id: String,
    idempotency_key: String,
    tick: u64,
    kind: LedgerTransactionKind,
    status: LedgerStatus,
    source_event_id: Option<String>,
    source_business_key: Option<String>,
    termination_batch_identity_hash: Option<String>,
    settlement_cashflow_version: Option<u32>,
    postings: Vec<LedgerPosting>,
}

impl LedgerTransaction {
    /// 创建 canonically 已排序 balanced 交易。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        transaction_id: String,
        account_id: String,
        idempotency_key: String,
        tick: u64,
        kind: LedgerTransactionKind,
        status: LedgerStatus,
        source_event_id: Option<String>,
        source_business_key: Option<String>,
        termination_batch_identity_hash: Option<String>,
        settlement_cashflow_version: Option<u32>,
        mut postings: Vec<LedgerPosting>,
    ) -> Result<Self, LedgerError> {
        let transaction_id = require_identifier(transaction_id, "transactionId", 128)?;
        let account_id = require_identifier(account_id, "accountId", 64)?;
        let idempotency_key = require_identifier(idempotency_key, "idempotencyKey", 256)?;
        let source_event_id = optional_identifier(source_event_id, "sourceEventId", 128)?;
        let source_business_key =
            optional_identifier(source_business_key, "sourceBusinessKey", 256)?;
        let termination_batch_identity_hash = optional_sha256(
            termination_batch_identity_hash,
            "terminationBatchIdentityHash",
        )?;
        validate_settlement_version(settlement_cashflow_version)?;
        if tick > i64::MAX as u64 {
            return Err(LedgerError::new(
                LedgerErrorCode::InvalidPosting,
                Some("tick exceeds signed 64-bit range".to_owned()),
            ));
        }
        if postings.len() < 2 {
            return Err(LedgerError::new(
                LedgerErrorCode::InvalidPosting,
                Some("at least two postings are required".to_owned()),
            ));
        }
        postings.sort();
        if postings.windows(2).any(|pair| pair[0] == pair[1]) {
            return Err(LedgerError::new(
                LedgerErrorCode::DuplicatePosting,
                Some("duplicate ledger posting".to_owned()),
            ));
        }
        validate_balance(&postings)?;
        validate_termination_fence(
            kind,
            source_business_key.as_deref(),
            termination_batch_identity_hash.as_deref(),
            settlement_cashflow_version,
            &postings,
        )?;
        Ok(Self {
            transaction_id,
            account_id,
            idempotency_key,
            tick,
            kind,
            status,
            source_event_id,
            source_business_key,
            termination_batch_identity_hash,
            settlement_cashflow_version,
            postings,
        })
    }

    /// 返回稳定交易身份。
    #[must_use]
    pub fn transaction_id(&self) -> &str {
        &self.transaction_id
    }

    /// 返回所属账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回稳定命令幂等键。
    #[must_use]
    pub fn idempotency_key(&self) -> &str {
        &self.idempotency_key
    }

    /// 返回非负 simulation tick。
    #[must_use]
    pub const fn tick(&self) -> u64 {
        self.tick
    }

    /// 返回持久化生命周期状态。
    #[must_use]
    pub const fn status(&self) -> LedgerStatus {
        self.status
    }

    /// 返回业务交易种类。
    #[must_use]
    pub const fn kind(&self) -> LedgerTransactionKind {
        self.kind
    }

    /// 返回 canonically 已排序 postings。
    #[must_use]
    pub fn postings(&self) -> &[LedgerPosting] {
        &self.postings
    }

    /// 返回可选 upstream 事件身份。
    #[must_use]
    pub fn source_event_id(&self) -> Option<&str> {
        self.source_event_id.as_deref()
    }

    /// 返回可选稳定业务来源身份。
    #[must_use]
    pub fn source_business_key(&self) -> Option<&str> {
        self.source_business_key.as_deref()
    }

    /// 返回可选终止身份哈希。
    #[must_use]
    pub fn termination_batch_identity_hash(&self) -> Option<&str> {
        self.termination_batch_identity_hash.as_deref()
    }

    /// 返回可选结算现金流版本。
    #[must_use]
    pub const fn settlement_cashflow_version(&self) -> Option<u32> {
        self.settlement_cashflow_version
    }

    /// 按公司目录股票身份和终止批次映射重建交易及其规范派生身份。
    ///
    /// 终止批次哈希变化时，必须同步更新 transaction/event/business 身份；其余业务
    /// 金额、顺序和幂等键保持不变。
    pub fn rekey_company_catalog(
        &self,
        instrument_ids: &BTreeMap<String, String>,
        termination_batch_identity_hashes: &BTreeMap<String, String>,
    ) -> Result<Self, LedgerError> {
        let empty = BTreeMap::new();
        self.rekey_company_catalog_with_dividend_identities(
            instrument_ids,
            termination_batch_identity_hashes,
            &empty,
            &empty,
        )
    }

    /// 按公司目录股票、终止批次和可恢复分红派生身份映射重建交易。
    ///
    /// 缺失于映射表中的旧分红票据按历史 provenance 原样保留；映射表中的当前
    /// claim/支付项则同步更新交易号、幂等键、来源事件和业务键。
    pub fn rekey_company_catalog_with_dividend_identities(
        &self,
        instrument_ids: &BTreeMap<String, String>,
        termination_batch_identity_hashes: &BTreeMap<String, String>,
        dividend_claim_ids: &BTreeMap<String, String>,
        dividend_payment_item_identities: &BTreeMap<String, String>,
    ) -> Result<Self, LedgerError> {
        let mapped_termination_hash = match self.termination_batch_identity_hash.as_deref() {
            Some(value) => Some(require_mapping(
                termination_batch_identity_hashes,
                value,
                "terminationBatchIdentityHash",
            )?),
            None => None,
        };
        let legacy_termination_hash = self.termination_batch_identity_hash.as_deref();
        let termination_changed = mapped_termination_hash.as_deref() != legacy_termination_hash;
        let mut transaction_id = self.transaction_id.clone();
        let mut idempotency_key = self.idempotency_key.clone();
        let mut source_event_id = self.source_event_id.clone();
        let mut source_business_key = self.source_business_key.clone();
        if termination_changed {
            if let (Some(legacy), Some(mapped)) =
                (legacy_termination_hash, mapped_termination_hash.as_deref())
            {
                if transaction_id == format!("term-tx-{legacy}") {
                    transaction_id = format!("term-tx-{mapped}");
                }
                if source_event_id.as_deref() == Some(&format!("term-receipt-{legacy}")) {
                    source_event_id = Some(format!("term-receipt-{mapped}"));
                }
            }
        }
        if termination_changed
            && mapped_termination_hash.is_some()
            && self.settlement_cashflow_version.is_some()
        {
            let hash = mapped_termination_hash.as_deref().unwrap_or_default();
            let version = self.settlement_cashflow_version.unwrap_or_default();
            source_business_key =
                Some(format!("sector_bourse.termination-batch/{hash}/v{version}"));
        }
        if matches!(
            self.kind,
            LedgerTransactionKind::DividendAccrual | LedgerTransactionKind::DividendPayment
        ) {
            rekey_available_dividend_ticket(
                self.kind,
                dividend_claim_ids,
                dividend_payment_item_identities,
                &mut transaction_id,
                &mut idempotency_key,
                &mut source_event_id,
                &mut source_business_key,
            )?;
        }
        let mut postings = Vec::with_capacity(self.postings.len());
        for posting in &self.postings {
            postings.push(
                posting.rekey_company_catalog(instrument_ids, termination_batch_identity_hashes)?,
            );
        }
        Self::new(
            transaction_id,
            self.account_id.clone(),
            idempotency_key,
            self.tick,
            self.kind,
            self.status,
            source_event_id,
            source_business_key,
            mapped_termination_hash,
            self.settlement_cashflow_version,
            postings,
        )
    }
}

fn rekey_available_dividend_ticket(
    kind: LedgerTransactionKind,
    claim_ids: &BTreeMap<String, String>,
    payment_item_identities: &BTreeMap<String, String>,
    transaction_id: &mut String,
    idempotency_key: &mut String,
    source_event_id: &mut Option<String>,
    source_business_key: &mut Option<String>,
) -> Result<(), LedgerError> {
    let Some(legacy_event) = source_event_id.as_deref() else {
        return Ok(());
    };
    if let Some(target) = payment_item_identities.get(legacy_event) {
        if kind != LedgerTransactionKind::DividendPayment {
            return Err(LedgerError::new(
                LedgerErrorCode::InvalidPosting,
                Some(
                    "payment-item identity is attached to a non-payment dividend ticket".to_owned(),
                ),
            ));
        }
        rekey_derived_value(
            transaction_id,
            &format!("dividend-payment-item-{legacy_event}"),
            &format!("dividend-payment-item-{target}"),
            "dividend ledger transactionId",
        )?;
        rekey_derived_value(
            idempotency_key,
            &format!("dividend-payment-item/{legacy_event}"),
            &format!("dividend-payment-item/{target}"),
            "dividend ledger idempotencyKey",
        )?;
        let mut business_key = source_business_key.clone().unwrap_or_default();
        rekey_derived_value(
            &mut business_key,
            &format!("sector_bourse.dividend-payment-item/{legacy_event}"),
            &format!("sector_bourse.dividend-payment-item/{target}"),
            "dividend ledger sourceBusinessKey",
        )?;
        *source_business_key = Some(business_key);
        *source_event_id = Some(target.clone());
        return Ok(());
    }
    let Some(target) = claim_ids.get(legacy_event) else {
        // 旧分次支付项在最新回执和账本中都没有完整前像；保留旧票据身份，不伪造历史。
        return Ok(());
    };
    let (legacy_transaction, legacy_key, legacy_business, transaction_prefix, key_prefix) =
        match kind {
            LedgerTransactionKind::DividendAccrual => (
                format!("dividend-accrual-{legacy_event}"),
                format!("dividend-accrual/{legacy_event}"),
                format!("sector_bourse.dividend-accrual/{legacy_event}"),
                "dividend-accrual-",
                "dividend-accrual/",
            ),
            LedgerTransactionKind::DividendPayment => (
                format!("dividend-payment-{legacy_event}"),
                format!("dividend-payment/{legacy_event}"),
                format!("sector_bourse.dividend-payment/{legacy_event}"),
                "dividend-payment-",
                "dividend-payment/",
            ),
            _ => unreachable!("dividend rekey is limited to dividend transaction kinds"),
        };
    rekey_derived_value(
        transaction_id,
        &legacy_transaction,
        &format!("{transaction_prefix}{target}"),
        "dividend ledger transactionId",
    )?;
    rekey_derived_value(
        idempotency_key,
        &legacy_key,
        &format!("{key_prefix}{target}"),
        "dividend ledger idempotencyKey",
    )?;
    let mut business_key = source_business_key.clone().unwrap_or_default();
    let target_business = match kind {
        LedgerTransactionKind::DividendAccrual => {
            format!("sector_bourse.dividend-accrual/{target}")
        }
        LedgerTransactionKind::DividendPayment => {
            format!("sector_bourse.dividend-payment/{target}")
        }
        _ => unreachable!("dividend rekey is limited to dividend transaction kinds"),
    };
    rekey_derived_value(
        &mut business_key,
        &legacy_business,
        &target_business,
        "dividend ledger sourceBusinessKey",
    )?;
    *source_business_key = Some(business_key);
    *source_event_id = Some(target.clone());
    Ok(())
}

fn rekey_derived_value(
    value: &mut String,
    expected_legacy: &str,
    target_value: &str,
    field: &str,
) -> Result<(), LedgerError> {
    if value != expected_legacy {
        return Err(LedgerError::new(
            LedgerErrorCode::InvalidPosting,
            Some(format!(
                "{field} does not match the deterministic dividend identity"
            )),
        ));
    }
    if target_value.is_empty() {
        return Err(LedgerError::new(
            LedgerErrorCode::InvalidPosting,
            Some(format!("{field} target is empty")),
        ));
    }
    *value = target_value.to_owned();
    Ok(())
}

fn require_mapping(
    mappings: &BTreeMap<String, String>,
    legacy: &str,
    field: &str,
) -> Result<String, LedgerError> {
    mappings.get(legacy).cloned().ok_or_else(|| {
        LedgerError::new(
            LedgerErrorCode::InvalidPosting,
            Some(format!(
                "missing company catalog migration mapping for {field}"
            )),
        )
    })
}

fn validate_balance(postings: &[LedgerPosting]) -> Result<(), LedgerError> {
    let mut debit = Money::zero();
    let mut credit = Money::zero();
    for posting in postings {
        debit = debit
            .checked_add(posting.debit_amount())
            .map_err(|_| LedgerError::new(LedgerErrorCode::AccountingOverflow, None))?;
        credit = credit
            .checked_add(posting.credit_amount())
            .map_err(|_| LedgerError::new(LedgerErrorCode::AccountingOverflow, None))?;
    }
    if debit != credit {
        return Err(LedgerError::new(
            LedgerErrorCode::UnbalancedTransaction,
            Some("debit and credit totals differ".to_owned()),
        ));
    }
    Ok(())
}

fn validate_settlement_version(value: Option<u32>) -> Result<(), LedgerError> {
    if value.is_some_and(|version| version == 0 || version > i32::MAX as u32) {
        return Err(LedgerError::new(
            LedgerErrorCode::InvalidAuditFence,
            Some(
                "settlement cashflow version must be a positive signed 32-bit value when present"
                    .to_owned(),
            ),
        ));
    }
    Ok(())
}

fn validate_termination_fence(
    kind: LedgerTransactionKind,
    source_business_key: Option<&str>,
    termination_hash: Option<&str>,
    settlement_version: Option<u32>,
    postings: &[LedgerPosting],
) -> Result<(), LedgerError> {
    let has_hash = termination_hash.is_some();
    if settlement_version == Some(0)
        || has_hash != settlement_version.is_some()
        || (kind == LedgerTransactionKind::TerminationSettlement && !has_hash)
    {
        return Err(LedgerError::new(
            LedgerErrorCode::InvalidAuditFence,
            Some("termination audit fence is incomplete".to_owned()),
        ));
    }
    for posting in postings {
        if posting.termination_batch_identity_hash().is_some() != has_hash
            || posting.termination_batch_identity_hash() != termination_hash
            || posting.settlement_cashflow_version() != settlement_version
        {
            return Err(LedgerError::new(
                LedgerErrorCode::InvalidAuditFence,
                Some("posting audit fence differs from transaction".to_owned()),
            ));
        }
    }
    if let (Some(hash), Some(version)) = (termination_hash, settlement_version) {
        let expected = format!("sector_bourse.termination-batch/{hash}/v{version}");
        if source_business_key != Some(expected.as_str()) {
            return Err(LedgerError::new(
                LedgerErrorCode::InvalidAuditFence,
                Some("termination sourceBusinessKey is not canonical".to_owned()),
            ));
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::{LedgerPosting, LedgerTransaction};
    use crate::{AccountCode, LedgerErrorCode, LedgerStatus, LedgerTransactionKind};
    use sxb_types::Money;

    fn opening() -> Result<LedgerTransaction, crate::LedgerError> {
        let debit =
            LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(10_000));
        let credit = LedgerPosting::credit_posting(
            AccountCode::ExternalFleet,
            Money::from_minor_units(10_000),
        );
        let debit = debit?;
        let credit = credit?;
        LedgerTransaction::new(
            "tx-1".to_owned(),
            "account-player".to_owned(),
            "key-1".to_owned(),
            0,
            LedgerTransactionKind::OpeningBalance,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![credit, debit],
        )
    }

    #[test]
    fn transaction_sorts_postings_and_keeps_balance() -> Result<(), crate::LedgerError> {
        let transaction = opening()?;
        assert_eq!(
            transaction.postings()[0].account_code(),
            AccountCode::ExternalFleet
        );
        assert_eq!(
            transaction.postings()[1].account_code(),
            AccountCode::CashFree
        );
        Ok(())
    }

    #[test]
    fn cash_control_and_double_sided_postings_are_rejected() {
        let control =
            LedgerPosting::debit_posting(AccountCode::CashControl, Money::from_minor_units(1));
        assert!(matches!(
            control,
            Err(error) if error.code() == LedgerErrorCode::CashControlPostingForbidden
        ));
        let both = LedgerPosting::new(
            AccountCode::CashFree,
            Money::from_minor_units(1),
            Money::from_minor_units(1),
            None,
            None,
            None,
            None,
            None,
        );
        assert!(matches!(
            both,
            Err(error) if error.code() == LedgerErrorCode::InvalidPosting
        ));
    }

    #[test]
    fn invalid_settlement_version_options_are_rejected() {
        let hash = "a".repeat(64);
        let zero = LedgerPosting::new(
            AccountCode::CashFree,
            Money::from_minor_units(1),
            Money::zero(),
            None,
            None,
            Some(hash.clone()),
            Some(0),
            None,
        );
        assert!(matches!(
            zero,
            Err(error) if error.code() == LedgerErrorCode::InvalidAuditFence
        ));
        let above_java_range = LedgerPosting::new(
            AccountCode::CashFree,
            Money::from_minor_units(1),
            Money::zero(),
            None,
            None,
            Some(hash),
            Some(u32::MAX),
            None,
        );
        assert!(matches!(
            above_java_range,
            Err(error) if error.code() == LedgerErrorCode::InvalidAuditFence
        ));
    }
}
