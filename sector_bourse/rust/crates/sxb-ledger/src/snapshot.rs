//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-ledger/src/snapshot.rs
//! Crate：sxb-ledger
//!
//! 职责：
//!   保存不可变全账户已提交账本快照，并按冻结规范计算运行时快照状态哈希。
//!
//! 边界与不变量：
//!   只保存值并计算哈希，不执行 I/O，也不重建索引或负现金检查。
//!
//! 已知风险：
//!   账户按 ID 排序，但每账户交易顺序由调用方提供且被状态哈希绑定。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use crate::text::require_identifier;
use crate::{LedgerError, LedgerErrorCode, LedgerPosting, LedgerTransaction};
use std::collections::BTreeMap;
use sxb_canonical::{CanonicalError, CanonicalWriter};

const HASH_DOMAIN: &str = "SECTOR_BOURSE_RUNTIME_LEDGER_SNAPSHOT_V1";

/// 不可变的全账户已提交账本快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LedgerSnapshot {
    transactions_by_account: BTreeMap<String, Vec<LedgerTransaction>>,
    state_hash: String,
}

impl LedgerSnapshot {
    /// 创建已校验快照，并保留每个账户提供时的交易顺序。
    pub fn new(
        transactions_by_account: BTreeMap<String, Vec<LedgerTransaction>>,
    ) -> Result<Self, LedgerError> {
        let mut copied = BTreeMap::new();
        for (account_id, transactions) in transactions_by_account {
            let account_id = require_identifier(account_id, "accountId", 64)?;
            for transaction in &transactions {
                if transaction.account_id() != account_id {
                    return Err(snapshot_error(
                        "ledger transaction account does not match its bucket",
                    ));
                }
            }
            copied.insert(account_id, transactions);
        }
        let state_hash = compute_hash(&copied)?;
        Ok(Self {
            transactions_by_account: copied,
            state_hash,
        })
    }

    /// 按规范账户 ID 顺序返回账户交易。
    #[must_use]
    pub fn transactions_by_account(&self) -> &BTreeMap<String, Vec<LedgerTransaction>> {
        &self.transactions_by_account
    }

    /// 返回规范小写 SHA-256 状态哈希。
    #[must_use]
    pub fn state_hash(&self) -> &str {
        &self.state_hash
    }

    /// 按股票 instrument 与终止批次映射重建整份账本快照，并重算规范状态哈希。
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

    /// 按股票、终止批次和可恢复分红派生身份映射重建整份账本快照。
    pub fn rekey_company_catalog_with_dividend_identities(
        &self,
        instrument_ids: &BTreeMap<String, String>,
        termination_batch_identity_hashes: &BTreeMap<String, String>,
        dividend_claim_ids: &BTreeMap<String, String>,
        dividend_payment_item_identities: &BTreeMap<String, String>,
    ) -> Result<Self, LedgerError> {
        let mut mapped = BTreeMap::new();
        for (account_id, transactions) in &self.transactions_by_account {
            let mut values = Vec::with_capacity(transactions.len());
            for transaction in transactions {
                values.push(transaction.rekey_company_catalog_with_dividend_identities(
                    instrument_ids,
                    termination_batch_identity_hashes,
                    dividend_claim_ids,
                    dividend_payment_item_identities,
                )?);
            }
            mapped.insert(account_id.clone(), values);
        }
        Self::new(mapped)
    }
}

fn compute_hash(
    transactions_by_account: &BTreeMap<String, Vec<LedgerTransaction>>,
) -> Result<String, LedgerError> {
    compute_hash_from_iter(
        transactions_by_account.len(),
        transactions_by_account
            .iter()
            .map(|(account_id, transactions)| (account_id, transactions.iter())),
    )
}

pub(crate) fn compute_hash_from_iter<'a, I, T>(
    account_count: usize,
    accounts: I,
) -> Result<String, LedgerError>
where
    I: IntoIterator<Item = (&'a String, T)>,
    T: ExactSizeIterator<Item = &'a LedgerTransaction>,
{
    let mut writer = CanonicalWriter::new(HASH_DOMAIN).map_err(canonical_error)?;
    write_decimal(&mut writer, account_count)?;
    for (account_id, transactions) in accounts {
        writer.text(account_id).map_err(canonical_error)?;
        write_decimal(&mut writer, transactions.len())?;
        for transaction in transactions {
            append_transaction(&mut writer, transaction)?;
        }
    }
    Ok(writer.finish_hex())
}

fn append_transaction(
    writer: &mut CanonicalWriter,
    transaction: &LedgerTransaction,
) -> Result<(), LedgerError> {
    writer
        .text(transaction.transaction_id())
        .map_err(canonical_error)?;
    writer
        .text(transaction.account_id())
        .map_err(canonical_error)?;
    writer
        .text(transaction.idempotency_key())
        .map_err(canonical_error)?;
    write_decimal(writer, transaction.tick())?;
    writer
        .text(transaction.kind().persisted_name())
        .map_err(canonical_error)?;
    writer
        .text(transaction.status().persisted_name())
        .map_err(canonical_error)?;
    write_optional_string(writer, transaction.source_event_id())?;
    write_optional_string(writer, transaction.source_business_key())?;
    write_optional_string(writer, transaction.termination_batch_identity_hash())?;
    write_optional_u32(writer, transaction.settlement_cashflow_version())?;
    write_decimal(writer, transaction.postings().len())?;
    for posting in transaction.postings() {
        append_posting(writer, posting)?;
    }
    Ok(())
}

fn append_posting(
    writer: &mut CanonicalWriter,
    posting: &LedgerPosting,
) -> Result<(), LedgerError> {
    writer
        .text(posting.account_code().persisted_name())
        .map_err(canonical_error)?;
    write_decimal(writer, posting.debit_amount().minor_units())?;
    write_decimal(writer, posting.credit_amount().minor_units())?;
    write_optional_string(writer, posting.instrument_id())?;
    write_optional_i64(writer, posting.quantity())?;
    write_optional_string(writer, posting.termination_batch_identity_hash())?;
    write_optional_u32(writer, posting.settlement_cashflow_version())?;
    write_optional_string(writer, posting.memo_key())?;
    Ok(())
}

fn write_decimal<T: ToString>(writer: &mut CanonicalWriter, value: T) -> Result<(), LedgerError> {
    writer.text(&value.to_string()).map_err(canonical_error)
}

fn write_optional_string(
    writer: &mut CanonicalWriter,
    value: Option<&str>,
) -> Result<(), LedgerError> {
    match value {
        Some(current) => {
            writer.text("1").map_err(canonical_error)?;
            writer.text(current).map_err(canonical_error)
        }
        None => writer.text("0").map_err(canonical_error),
    }
}

fn write_optional_i64(writer: &mut CanonicalWriter, value: Option<i64>) -> Result<(), LedgerError> {
    match value {
        Some(current) => {
            writer.text("1").map_err(canonical_error)?;
            write_decimal(writer, current)
        }
        None => writer.text("0").map_err(canonical_error),
    }
}

fn write_optional_u32(writer: &mut CanonicalWriter, value: Option<u32>) -> Result<(), LedgerError> {
    match value {
        Some(current) => {
            writer.text("1").map_err(canonical_error)?;
            write_decimal(writer, current)
        }
        None => writer.text("0").map_err(canonical_error),
    }
}

fn canonical_error(error: CanonicalError) -> LedgerError {
    LedgerError::new(
        LedgerErrorCode::InvalidPosting,
        Some(format!("ledger snapshot encoding failed: {error}")),
    )
}

fn snapshot_error(diagnostic: &str) -> LedgerError {
    LedgerError::new(LedgerErrorCode::InvalidPosting, Some(diagnostic.to_owned()))
}

#[cfg(test)]
mod tests {
    use super::LedgerSnapshot;
    use crate::{
        AccountCode, InMemoryLedger, LedgerErrorCode, LedgerPosting, LedgerStatus,
        LedgerTransaction, LedgerTransactionKind,
    };
    use sxb_types::Money;

    #[test]
    fn snapshot_hash_matches_shared_java_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let fixture = include_str!("../../../fixtures/ledger/opening-balance-v1.properties");
        let value = |key: &str| {
            fixture
                .lines()
                .find_map(|line| line.strip_prefix(&format!("{key}=")))
                .ok_or_else(|| format!("missing fixture key {key}"))
        };
        let debit = LedgerPosting::debit_posting(
            AccountCode::CashFree,
            Money::from_minor_units(value("cashDebitMinor")?.parse()?),
        )?;
        let credit = LedgerPosting::credit_posting(
            AccountCode::ExternalFleet,
            Money::from_minor_units(value("externalCreditMinor")?.parse()?),
        )?;
        let transaction = LedgerTransaction::new(
            value("transactionId")?.to_owned(),
            value("accountId")?.to_owned(),
            value("idempotencyKey")?.to_owned(),
            value("tick")?.parse()?,
            LedgerTransactionKind::OpeningBalance,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![credit, debit],
        )?;
        let mut ledger = InMemoryLedger::new();
        ledger.commit(transaction)?;
        let snapshot = ledger.capture_snapshot()?;
        assert_eq!(snapshot.state_hash(), value("expectedSnapshotHash")?);
        let restored = InMemoryLedger::restore_snapshot(&snapshot)?;
        assert_eq!(restored.capture_snapshot()?, snapshot);
        Ok(())
    }

    #[test]
    fn snapshot_rejects_account_mismatch() -> Result<(), Box<dyn std::error::Error>> {
        let debit =
            LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(10))?;
        let credit =
            LedgerPosting::credit_posting(AccountCode::ExternalFleet, Money::from_minor_units(10))?;
        let transaction = LedgerTransaction::new(
            "tx-1".to_owned(),
            "account-a".to_owned(),
            "key-1".to_owned(),
            0,
            LedgerTransactionKind::OpeningBalance,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![credit, debit],
        )?;
        let mut accounts = std::collections::BTreeMap::new();
        accounts.insert("account-b".to_owned(), vec![transaction]);
        assert!(matches!(
            LedgerSnapshot::new(accounts),
            Err(error) if error.code() == LedgerErrorCode::InvalidPosting
        ));
        Ok(())
    }

    #[test]
    fn rekey_company_catalog_rewrites_stock_and_termination_identities(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let legacy_instrument = "equity:legacy-company";
        let mapped_instrument = "equity:company.v1.target";
        let legacy_batch = "a".repeat(64);
        let mapped_batch = "b".repeat(64);
        let postings = vec![
            LedgerPosting::new(
                AccountCode::CashFree,
                Money::from_minor_units(100),
                Money::zero(),
                Some(legacy_instrument.to_owned()),
                Some(10),
                Some(legacy_batch.clone()),
                Some(1),
                None,
            )?,
            LedgerPosting::new(
                AccountCode::LongPosition,
                Money::zero(),
                Money::from_minor_units(100),
                Some(legacy_instrument.to_owned()),
                Some(10),
                Some(legacy_batch.clone()),
                Some(1),
                Some("termination-memo".to_owned()),
            )?,
        ];
        let transaction = LedgerTransaction::new(
            format!("term-tx-{legacy_batch}"),
            "account-a".to_owned(),
            "termination-key".to_owned(),
            5,
            LedgerTransactionKind::TerminationSettlement,
            LedgerStatus::Committed,
            Some(format!("term-receipt-{legacy_batch}")),
            Some(format!("sector_bourse.termination-batch/{legacy_batch}/v1")),
            Some(legacy_batch.clone()),
            Some(1),
            postings,
        )?;
        let mut transactions = std::collections::BTreeMap::new();
        transactions.insert("account-a".to_owned(), vec![transaction]);
        let source = LedgerSnapshot::new(transactions)?;
        let instrument_map = std::collections::BTreeMap::from([(
            legacy_instrument.to_owned(),
            mapped_instrument.to_owned(),
        )]);
        let batch_map =
            std::collections::BTreeMap::from([(legacy_batch.clone(), mapped_batch.clone())]);

        let migrated = source.rekey_company_catalog(&instrument_map, &batch_map)?;
        let transaction = &migrated.transactions_by_account()["account-a"][0];
        assert_eq!(
            transaction.transaction_id(),
            format!("term-tx-{mapped_batch}")
        );
        assert_eq!(
            transaction.source_event_id(),
            Some(format!("term-receipt-{mapped_batch}").as_str())
        );
        assert_eq!(
            transaction.source_business_key(),
            Some(format!("sector_bourse.termination-batch/{mapped_batch}/v1").as_str())
        );
        assert_eq!(
            transaction.termination_batch_identity_hash(),
            Some(mapped_batch.as_str())
        );
        for posting in transaction.postings() {
            assert_eq!(posting.instrument_id(), Some(mapped_instrument));
            assert_eq!(
                posting.termination_batch_identity_hash(),
                Some(mapped_batch.as_str())
            );
        }
        assert_eq!(
            source.transactions_by_account()["account-a"][0].transaction_id(),
            format!("term-tx-{legacy_batch}")
        );
        assert_ne!(migrated.state_hash(), source.state_hash());

        let empty = std::collections::BTreeMap::new();
        assert!(source.rekey_company_catalog(&empty, &batch_map).is_err());
        assert!(source
            .rekey_company_catalog(&instrument_map, &empty)
            .is_err());
        Ok(())
    }

    #[test]
    fn rekey_company_catalog_remaps_recoverable_dividend_tickets_and_preserves_history(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let legacy_instrument = "equity:legacy-dividend";
        let target_instrument = "eq.portable.dividend";
        let legacy_claim = "dividend-claim-00000000000000000000000000000000";
        let target_claim = "dividend-claim-11111111111111111111111111111111";
        let legacy_item = "a".repeat(64);
        let target_item = "b".repeat(64);
        let historical_item = "c".repeat(64);
        let accrual_postings = vec![
            LedgerPosting::new(
                AccountCode::DividendReceivable,
                Money::from_minor_units(100),
                Money::zero(),
                Some(legacy_instrument.to_owned()),
                Some(10),
                None,
                None,
                Some("dividend-claim".to_owned()),
            )?,
            LedgerPosting::new(
                AccountCode::DividendIncome,
                Money::zero(),
                Money::from_minor_units(100),
                Some(legacy_instrument.to_owned()),
                Some(10),
                None,
                None,
                Some("dividend-claim".to_owned()),
            )?,
        ];
        let accrual = LedgerTransaction::new(
            format!("dividend-accrual-{legacy_claim}"),
            "account-a".to_owned(),
            format!("dividend-accrual/{legacy_claim}"),
            2,
            LedgerTransactionKind::DividendAccrual,
            LedgerStatus::Committed,
            Some(legacy_claim.to_owned()),
            Some(format!("sector_bourse.dividend-accrual/{legacy_claim}")),
            None,
            None,
            accrual_postings,
        )?;
        let payment_postings = vec![
            LedgerPosting::new(
                AccountCode::DividendPayable,
                Money::from_minor_units(100),
                Money::zero(),
                Some(legacy_instrument.to_owned()),
                None,
                None,
                None,
                Some("dividend-claim".to_owned()),
            )?,
            LedgerPosting::new(
                AccountCode::CashFree,
                Money::zero(),
                Money::from_minor_units(100),
                None,
                None,
                None,
                None,
                None,
            )?,
        ];
        let payment = LedgerTransaction::new(
            format!("dividend-payment-item-{legacy_item}"),
            "account-a".to_owned(),
            format!("dividend-payment-item/{legacy_item}"),
            4,
            LedgerTransactionKind::DividendPayment,
            LedgerStatus::Committed,
            Some(legacy_item.clone()),
            Some(format!("sector_bourse.dividend-payment-item/{legacy_item}")),
            None,
            None,
            payment_postings.clone(),
        )?;
        let historical_payment = LedgerTransaction::new(
            format!("dividend-payment-item-{historical_item}"),
            "account-a".to_owned(),
            format!("dividend-payment-item/{historical_item}"),
            5,
            LedgerTransactionKind::DividendPayment,
            LedgerStatus::Committed,
            Some(historical_item.clone()),
            Some(format!(
                "sector_bourse.dividend-payment-item/{historical_item}"
            )),
            None,
            None,
            payment_postings,
        )?;
        let source = LedgerSnapshot::new(std::collections::BTreeMap::from([(
            "account-a".to_owned(),
            vec![accrual, payment, historical_payment],
        )]))?;
        let instrument_map = std::collections::BTreeMap::from([(
            legacy_instrument.to_owned(),
            target_instrument.to_owned(),
        )]);
        let empty = std::collections::BTreeMap::new();
        let claim_map =
            std::collections::BTreeMap::from([(legacy_claim.to_owned(), target_claim.to_owned())]);
        let item_map =
            std::collections::BTreeMap::from([(legacy_item.clone(), target_item.clone())]);
        let preserved_only = source.rekey_company_catalog(&instrument_map, &empty)?;
        assert_eq!(
            preserved_only.transactions_by_account()["account-a"][0].transaction_id(),
            format!("dividend-accrual-{legacy_claim}")
        );
        let migrated = source.rekey_company_catalog_with_dividend_identities(
            &instrument_map,
            &empty,
            &claim_map,
            &item_map,
        )?;
        let transactions = &migrated.transactions_by_account()["account-a"];

        let accrual = &transactions[0];
        assert_eq!(
            accrual.transaction_id(),
            format!("dividend-accrual-{target_claim}")
        );
        assert_eq!(
            accrual.idempotency_key(),
            format!("dividend-accrual/{target_claim}")
        );
        assert_eq!(accrual.source_event_id(), Some(target_claim));
        assert_eq!(
            accrual.source_business_key(),
            Some(format!("sector_bourse.dividend-accrual/{target_claim}").as_str())
        );
        for posting in accrual.postings() {
            assert_eq!(posting.instrument_id(), Some(target_instrument));
        }

        let payment = &transactions[1];
        assert_eq!(
            payment.transaction_id(),
            format!("dividend-payment-item-{target_item}")
        );
        assert_eq!(
            payment.idempotency_key(),
            format!("dividend-payment-item/{target_item}")
        );
        assert_eq!(payment.source_event_id(), Some(target_item.as_str()));
        assert_eq!(
            payment.source_business_key(),
            Some(format!("sector_bourse.dividend-payment-item/{target_item}").as_str())
        );
        assert!(payment
            .postings()
            .iter()
            .any(|posting| posting.instrument_id() == Some(target_instrument)));
        assert!(payment
            .postings()
            .iter()
            .any(|posting| posting.instrument_id().is_none()));

        let historical = &transactions[2];
        assert_eq!(
            historical.transaction_id(),
            format!("dividend-payment-item-{historical_item}")
        );
        assert_eq!(historical.source_event_id(), Some(historical_item.as_str()));
        assert!(historical
            .postings()
            .iter()
            .any(|posting| posting.instrument_id() == Some(target_instrument)));
        assert_ne!(migrated.state_hash(), source.state_hash());
        Ok(())
    }
}
