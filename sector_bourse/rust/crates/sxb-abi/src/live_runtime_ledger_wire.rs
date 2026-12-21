//! 职责：把 Rust 权威 `LedgerTransaction` 与 `LedgerPosting` 投影为 ABI 使用的 camelCase typed JSON 对象。
//! 边界与不变量：只做字段映射，不新增业务校验、哈希或规范交易 JSON；金额字段为 minor units，数量字段为 units，可选字段显式输出 null。
//! 失败语义：受控字段树无法转为 JSON 时返回错误，调用方必须整体失败且不得发布半响应。

use serde::Serialize;
use serde_json::Value;
use sxb_ledger::{LedgerPosting, LedgerTransaction};

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LedgerTransactionWireV1<'a> {
    transaction_id: &'a str,
    account_id: &'a str,
    idempotency_key: &'a str,
    tick: u64,
    kind: &'static str,
    status: &'static str,
    source_event_id: Option<&'a str>,
    source_business_key: Option<&'a str>,
    termination_batch_identity_hash: Option<&'a str>,
    settlement_cashflow_version: Option<u32>,
    postings: Vec<LedgerPostingWireV1<'a>>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LedgerPostingWireV1<'a> {
    account_code: &'static str,
    debit_minor_units: i64,
    credit_minor_units: i64,
    instrument_id: Option<&'a str>,
    quantity_units: Option<i64>,
    termination_batch_identity_hash: Option<&'a str>,
    settlement_cashflow_version: Option<u32>,
    memo_key: Option<&'a str>,
}

impl<'a> From<&'a LedgerTransaction> for LedgerTransactionWireV1<'a> {
    fn from(value: &'a LedgerTransaction) -> Self {
        Self {
            transaction_id: value.transaction_id(),
            account_id: value.account_id(),
            idempotency_key: value.idempotency_key(),
            tick: value.tick(),
            kind: value.kind().persisted_name(),
            status: value.status().persisted_name(),
            source_event_id: value.source_event_id(),
            source_business_key: value.source_business_key(),
            termination_batch_identity_hash: value.termination_batch_identity_hash(),
            settlement_cashflow_version: value.settlement_cashflow_version(),
            postings: value
                .postings()
                .iter()
                .map(LedgerPostingWireV1::from)
                .collect(),
        }
    }
}

impl<'a> From<&'a LedgerPosting> for LedgerPostingWireV1<'a> {
    fn from(value: &'a LedgerPosting) -> Self {
        Self {
            account_code: value.account_code().persisted_name(),
            debit_minor_units: value.debit_amount().minor_units(),
            credit_minor_units: value.credit_amount().minor_units(),
            instrument_id: value.instrument_id(),
            quantity_units: value.quantity(),
            termination_batch_identity_hash: value.termination_batch_identity_hash(),
            settlement_cashflow_version: value.settlement_cashflow_version(),
            memo_key: value.memo_key(),
        }
    }
}

pub(crate) fn to_json_value(transaction: &LedgerTransaction) -> Result<Value, serde_json::Error> {
    serde_json::to_value(LedgerTransactionWireV1::from(transaction))
}

#[cfg(test)]
mod tests {
    use super::to_json_value;
    use serde_json::json;
    use sxb_ledger::{
        AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
    };
    use sxb_types::Money;

    /// 校验 camelCase 字段名、minor units/units 单位以及可选字段显式 null 的稳定形状。
    #[test]
    fn exposes_validated_transaction_and_postings_as_typed_camel_case_wire(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let transaction = LedgerTransaction::new(
            "tx-1".to_owned(),
            "account-a".to_owned(),
            "idem-1".to_owned(),
            7,
            LedgerTransactionKind::Deposit,
            LedgerStatus::Committed,
            Some("event-1".to_owned()),
            Some("source-1".to_owned()),
            None,
            None,
            vec![
                LedgerPosting::new(
                    AccountCode::ExternalFleet,
                    Money::zero(),
                    Money::from_minor_units(10),
                    Some("equity:test".to_owned()),
                    Some(2),
                    None,
                    None,
                    Some("memo-1".to_owned()),
                )?,
                LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(10))?,
            ],
        )?;

        assert_eq!(
            to_json_value(&transaction)?,
            json!({
                "transactionId": "tx-1",
                "accountId": "account-a",
                "idempotencyKey": "idem-1",
                "tick": 7,
                "kind": "DEPOSIT",
                "status": "COMMITTED",
                "sourceEventId": "event-1",
                "sourceBusinessKey": "source-1",
                "terminationBatchIdentityHash": null,
                "settlementCashflowVersion": null,
                "postings": [
                    {
                        "accountCode": "EXTERNAL_FLEET",
                        "debitMinorUnits": 0,
                        "creditMinorUnits": 10,
                        "instrumentId": "equity:test",
                        "quantityUnits": 2,
                        "terminationBatchIdentityHash": null,
                        "settlementCashflowVersion": null,
                        "memoKey": "memo-1",
                    },
                    {
                        "accountCode": "CASH_FREE",
                        "debitMinorUnits": 10,
                        "creditMinorUnits": 0,
                        "instrumentId": null,
                        "quantityUnits": null,
                        "terminationBatchIdentityHash": null,
                        "settlementCashflowVersion": null,
                        "memoKey": null,
                    },
                ],
            })
        );
        Ok(())
    }
}
