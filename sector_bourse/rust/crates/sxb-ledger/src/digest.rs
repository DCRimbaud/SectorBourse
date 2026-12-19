//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-ledger/src/digest.rs
//! Crate：sxb-ledger
//!
//! 职责：
//!   按冻结的账户分区字节序列和哈希规则生成确定性摘要，并返回规范交易排序索引。
//!
//! 边界与不变量：
//!   函数是纯确定性计算，不执行 I/O，也不依赖平台字节序；排序键依次为账户、tick、交易身份。
//!
//! 已知风险：
//!   领域标签、字段顺序、可选值哨兵和整数宽度变化会使既有存档失配。
//!
//! 最近修改：2026-12-20 04:10:00 +08:00
//! SXB-RUST-FILE-HEADER:END
use crate::model::LedgerTransaction;
use crate::{LedgerError, LedgerErrorCode};
use sha2::{Digest, Sha256};
use std::cmp::Ordering;

const DOMAIN: &str = "sector_bourse.ledger.account-snapshot";
const ENCODING_VERSION: i32 = 2;

/// 单个账户分区的规范排序结果和摘要。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct LedgerDigestV1 {
    ordered_transaction_indices: Vec<usize>,
    ledger_hash: String,
    input_strictly_ordered: bool,
}

impl LedgerDigestV1 {
    /// 返回按规范顺序排列的原始输入索引。
    #[must_use]
    pub fn ordered_transaction_indices(&self) -> &[usize] {
        &self.ordered_transaction_indices
    }

    /// 返回小写 SHA-256 账户分区摘要。
    #[must_use]
    pub fn ledger_hash(&self) -> &str {
        &self.ledger_hash
    }

    /// 返回原始输入是否已按规范键严格递增。
    #[must_use]
    pub const fn input_strictly_ordered(&self) -> bool {
        self.input_strictly_ordered
    }
}

/// 对单个账户交易执行规范排序并计算冻结格式的 SHA-256 摘要。
pub fn digest_ledger_snapshot(
    account_id: &str,
    transactions: &[LedgerTransaction],
) -> Result<LedgerDigestV1, LedgerError> {
    if transactions
        .iter()
        .any(|transaction| transaction.account_id() != account_id)
    {
        return Err(LedgerError::new(
            LedgerErrorCode::InvalidPosting,
            Some("ledger digest transaction account does not match account_id".to_owned()),
        ));
    }
    if i32::try_from(transactions.len()).is_err() {
        return Err(LedgerError::new(
            LedgerErrorCode::InvalidPosting,
            Some("ledger digest transaction count exceeds signed 32-bit range".to_owned()),
        ));
    }

    let references: Vec<&LedgerTransaction> = transactions.iter().collect();
    let input_strictly_ordered = references
        .windows(2)
        .all(|pair| transaction_order(pair[0], pair[1]) == Ordering::Less);
    let mut ordered_transaction_indices: Vec<usize> = (0..references.len()).collect();
    ordered_transaction_indices
        .sort_by(|left, right| transaction_order(references[*left], references[*right]));
    let ordered: Vec<&LedgerTransaction> = ordered_transaction_indices
        .iter()
        .map(|index| references[*index])
        .collect();
    Ok(LedgerDigestV1 {
        ordered_transaction_indices,
        ledger_hash: hash_ordered(account_id, &ordered),
        input_strictly_ordered,
    })
}

pub(crate) fn ledger_hash(account_id: &str, transactions: &mut Vec<&LedgerTransaction>) -> String {
    transactions.sort_by(|left, right| transaction_order(left, right));
    hash_ordered(account_id, transactions)
}

fn hash_ordered(account_id: &str, transactions: &[&LedgerTransaction]) -> String {
    let mut digest = Sha256::new();
    write_string(&mut digest, Some(DOMAIN));
    write_int(&mut digest, ENCODING_VERSION);
    write_string(&mut digest, Some(account_id));
    write_int(
        &mut digest,
        i32::try_from(transactions.len()).unwrap_or(i32::MAX),
    );
    for transaction in transactions {
        write_string(&mut digest, Some(transaction.account_id()));
        write_string(&mut digest, Some(transaction.transaction_id()));
        write_string(&mut digest, Some(transaction.idempotency_key()));
        write_long(
            &mut digest,
            i64::try_from(transaction.tick()).unwrap_or(i64::MAX),
        );
        write_string(&mut digest, Some(transaction.kind().persisted_name()));
        write_string(&mut digest, Some(transaction.status().persisted_name()));
        write_string(&mut digest, transaction.source_event_id());
        write_string(&mut digest, transaction.source_business_key());
        write_string(&mut digest, transaction.termination_batch_identity_hash());
        write_int(
            &mut digest,
            transaction
                .settlement_cashflow_version()
                .and_then(|value| i32::try_from(value).ok())
                .unwrap_or(0),
        );
        write_int(
            &mut digest,
            i32::try_from(transaction.postings().len()).unwrap_or(i32::MAX),
        );
        for posting in transaction.postings() {
            write_string(&mut digest, Some(posting.account_code().persisted_name()));
            write_long(&mut digest, posting.debit_amount().minor_units());
            write_long(&mut digest, posting.credit_amount().minor_units());
            write_string(&mut digest, posting.instrument_id());
            write_long(&mut digest, posting.quantity().unwrap_or(0));
            write_string(&mut digest, posting.termination_batch_identity_hash());
            write_int(
                &mut digest,
                posting
                    .settlement_cashflow_version()
                    .and_then(|value| i32::try_from(value).ok())
                    .unwrap_or(0),
            );
            write_string(&mut digest, posting.memo_key());
        }
    }
    let bytes = digest.finalize();
    let mut output = String::with_capacity(64);
    for byte in bytes {
        output.push(char::from_digit(u32::from(byte >> 4), 16).unwrap_or('0'));
        output.push(char::from_digit(u32::from(byte & 0x0f), 16).unwrap_or('0'));
    }
    output
}

pub(crate) fn transaction_order(left: &LedgerTransaction, right: &LedgerTransaction) -> Ordering {
    left.account_id()
        .cmp(right.account_id())
        .then_with(|| left.tick().cmp(&right.tick()))
        .then_with(|| left.transaction_id().cmp(right.transaction_id()))
}

fn write_int(digest: &mut Sha256, value: i32) {
    digest.update(value.to_be_bytes());
}

fn write_long(digest: &mut Sha256, value: i64) {
    digest.update(value.to_be_bytes());
}

fn write_string(digest: &mut Sha256, value: Option<&str>) {
    let Some(value) = value else {
        write_int(digest, -1);
        return;
    };
    let length = i32::try_from(value.len()).unwrap_or(i32::MAX);
    write_int(digest, length);
    digest.update(value.as_bytes());
}

#[cfg(test)]
mod tests {
    use super::digest_ledger_snapshot;
    use crate::{
        decode_snapshot, AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction,
        LedgerTransactionKind,
    };
    use sxb_types::Money;

    fn opening(
        account_id: &str,
        transaction_id: &str,
        tick: u64,
    ) -> Result<LedgerTransaction, crate::LedgerError> {
        LedgerTransaction::new(
            transaction_id.to_owned(),
            account_id.to_owned(),
            format!("key-{transaction_id}"),
            tick,
            LedgerTransactionKind::OpeningBalance,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![
                LedgerPosting::credit_posting(
                    AccountCode::ExternalFleet,
                    Money::from_minor_units(10),
                )?,
                LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(10))?,
            ],
        )
    }

    #[test]
    fn digest_matches_frozen_empty_and_opening_vectors() -> Result<(), Box<dyn std::error::Error>> {
        let empty = digest_ledger_snapshot("account-a", &[])?;
        assert_eq!(
            empty.ledger_hash(),
            "e3a0d6bed97f5106284ee3363ccb1dee2d408fdef87edb6155f84fadfda4527c"
        );
        assert!(empty.ordered_transaction_indices().is_empty());
        assert!(empty.input_strictly_ordered());

        let fixture = include_str!("../../../fixtures/ledger/opening-balance-v1.properties");
        let value = |key: &str| {
            fixture
                .lines()
                .find_map(|line| line.strip_prefix(&format!("{key}=")))
                .ok_or_else(|| format!("missing fixture key {key}"))
        };
        let snapshot = decode_snapshot(
            include_str!("../../../fixtures/ledger/opening-balance-snapshot-v1.json")
                .trim_end_matches(['\r', '\n']),
        )?;
        let account_id = value("accountId")?;
        let transactions = snapshot
            .transactions_by_account()
            .get(account_id)
            .ok_or("missing opening transaction")?;
        let digest = digest_ledger_snapshot(account_id, transactions)?;
        assert_eq!(digest.ledger_hash(), value("expectedLedgerHash")?);
        assert_eq!(digest.ordered_transaction_indices(), &[0]);
        assert!(digest.input_strictly_ordered());
        Ok(())
    }

    #[test]
    fn digest_sorts_same_tick_transactions_and_reports_input_order(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let alpha = opening("account-player", "tx-alpha", 7)?;
        let beta = opening("account-player", "tx-beta", 7)?;
        let gamma = opening("account-player", "tx-gamma", 7)?;
        let unsorted = vec![gamma, alpha, beta];

        let digest = digest_ledger_snapshot("account-player", &unsorted)?;
        assert_eq!(digest.ordered_transaction_indices(), &[1, 2, 0]);
        assert!(!digest.input_strictly_ordered());

        let sorted: Vec<LedgerTransaction> = digest
            .ordered_transaction_indices()
            .iter()
            .map(|index| unsorted[*index].clone())
            .collect();
        let sorted_digest = digest_ledger_snapshot("account-player", &sorted)?;
        assert_eq!(sorted_digest.ledger_hash(), digest.ledger_hash());
        assert_eq!(sorted_digest.ordered_transaction_indices(), &[0, 1, 2]);
        assert!(sorted_digest.input_strictly_ordered());
        Ok(())
    }

    #[test]
    fn digest_marks_duplicate_canonical_keys_and_rejects_account_mismatch(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let transaction = opening("account-player", "tx-alpha", 7)?;
        let duplicate = digest_ledger_snapshot(
            "account-player",
            &[transaction.clone(), transaction.clone()],
        )?;
        assert_eq!(duplicate.ordered_transaction_indices(), &[0, 1]);
        assert!(!duplicate.input_strictly_ordered());

        assert!(digest_ledger_snapshot("account-other", &[transaction]).is_err());
        Ok(())
    }
}
