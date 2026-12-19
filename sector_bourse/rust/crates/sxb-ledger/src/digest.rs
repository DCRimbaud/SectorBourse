//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-ledger/src/digest.rs
//! Crate：sxb-ledger
//!
//! 职责：
//!   按冻结的账户分区字节序列和哈希规则生成确定性摘要。
//!
//! 边界与不变量：
//!   函数是纯确定性计算，不执行 I/O，也不依赖平台字节序。
//!
//! 已知风险：
//!   领域标签、字段顺序、可选值哨兵和整数宽度变化会使既有存档失配。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use crate::model::LedgerTransaction;
use sha2::{Digest, Sha256};
use std::cmp::Ordering;

const DOMAIN: &str = "sector_bourse.ledger.account-snapshot";
const ENCODING_VERSION: i32 = 2;

pub(crate) fn ledger_hash(account_id: &str, transactions: &mut Vec<&LedgerTransaction>) -> String {
    transactions.sort_by(|left, right| transaction_order(left, right));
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
