//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_ledger_snapshot_digest.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   严格解析 ABI112 的账户与 canonical 交易 JSON 数组，调用 `sxb-ledger` 的规范排序和
//!   SHA-256 编码，返回原始索引排序、严格顺序标志与账户分区摘要。
//!
//! 边界与不变量：
//!   只处理值型 JSON，不访问 live handle、运行时、存档或游戏 API；所有交易必须属于声明账户。
//!   每个交易文本必须逐字节符合 canonical JSON，未知、缺失、重复或非法字段均拒绝，不返回部分结果。
//!
//! 已知风险：
//!   ABI112 是生产排序与摘要的唯一入口；端口缺失、响应畸变或协议版本漂移时必须失败关闭。
//!
//! 最近修改：2026-12-20 04:10:00 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use sxb_ledger::{decode_transaction_json, digest_ledger_snapshot};

const SCHEMA_VERSION: u32 = 1;
const REQUEST_DIAGNOSTIC: &str = "SXB-LEDGER-DIGEST-REQUEST";
const TRANSACTION_DIAGNOSTIC: &str = "SXB-LEDGER-DIGEST-TRANSACTION";
const CAPACITY_DIAGNOSTIC: &str = "SXB-LEDGER-DIGEST-CAPACITY";
const SERIALIZE_DIAGNOSTIC: &str = "SXB-LEDGER-DIGEST-SERIALIZE";

type Diagnostic = &'static str;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Request {
    schema_version: u32,
    account_id: String,
    transactions_json: Vec<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    account_id: Option<String>,
    ledger_hash: Option<String>,
    ordered_transaction_indices: Option<Vec<usize>>,
    input_strictly_ordered: Option<bool>,
    diagnostic_code: Option<Diagnostic>,
}

impl Response {
    fn invalid(diagnostic_code: Diagnostic) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            account_id: None,
            ledger_hash: None,
            ordered_transaction_indices: None,
            input_strictly_ordered: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: Request = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(REQUEST_DIAGNOSTIC)),
    };
    if request.schema_version != SCHEMA_VERSION {
        return serialize(Response::invalid(REQUEST_DIAGNOSTIC));
    }
    match evaluate(&request) {
        Ok(response) => serialize(response),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

fn evaluate(request: &Request) -> Result<Response, Diagnostic> {
    let mut transactions = Vec::with_capacity(request.transactions_json.len());
    for source in &request.transactions_json {
        transactions.push(decode_transaction_json(source).map_err(|_| TRANSACTION_DIAGNOSTIC)?);
    }
    let digest = digest_ledger_snapshot(&request.account_id, &transactions)
        .map_err(|_| TRANSACTION_DIAGNOSTIC)?;
    Ok(Response {
        schema_version: SCHEMA_VERSION,
        status: "DIGESTED",
        account_id: Some(request.account_id.clone()),
        ledger_hash: Some(digest.ledger_hash().to_owned()),
        ordered_transaction_indices: Some(digest.ordered_transaction_indices().to_vec()),
        input_strictly_ordered: Some(digest.input_strictly_ordered()),
        diagnostic_code: None,
    })
}

fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        serde_json::to_string(&Response::invalid(SERIALIZE_DIAGNOSTIC)).unwrap_or_else(|_| {
            "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"accountId\":null,\"ledgerHash\":null,\"orderedTransactionIndices\":null,\"inputStrictlyOrdered\":null,\"diagnosticCode\":\"SXB-LEDGER-DIGEST-SERIALIZE\"}".to_owned()
        })
    })
}

#[cfg(test)]
mod tests {
    use super::evaluate_json;
    use serde_json::{json, Value};
    use sxb_ledger::{
        decode_snapshot, digest_ledger_snapshot, encode_transaction_json, AccountCode,
        LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
    };
    use sxb_types::Money;

    fn opening(
        account_id: &str,
        transaction_id: &str,
        tick: u64,
    ) -> Result<LedgerTransaction, sxb_ledger::LedgerError> {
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

    fn request(account_id: &str, transactions: &[LedgerTransaction]) -> Value {
        let encoded: Vec<String> = transactions
            .iter()
            .map(|transaction| encode_transaction_json(transaction).expect("canonical transaction"))
            .collect();
        json!({
            "schemaVersion": 1,
            "accountId": account_id,
            "transactionsJson": encoded,
        })
    }

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("response JSON")
    }

    #[test]
    fn abi112_matches_frozen_sha256_vector() -> Result<(), Box<dyn std::error::Error>> {
        let properties = include_str!("../../../fixtures/ledger/opening-balance-v1.properties");
        let value = |key: &str| {
            properties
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
        let response = parse(&evaluate_json(
            &request(account_id, transactions).to_string(),
        ));
        assert_eq!(response["schemaVersion"], 1);
        assert_eq!(response["status"], "DIGESTED");
        assert_eq!(response["accountId"], account_id);
        assert_eq!(response["ledgerHash"], value("expectedLedgerHash")?);
        assert_eq!(response["orderedTransactionIndices"], json!([0]));
        assert_eq!(response["inputStrictlyOrdered"], true);
        assert!(response["diagnosticCode"].is_null());
        Ok(())
    }

    #[test]
    fn abi112_sorts_same_tick_transactions_and_preserves_hash(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let alpha = opening("account-player", "tx-alpha", 7)?;
        let beta = opening("account-player", "tx-beta", 7)?;
        let gamma = opening("account-player", "tx-gamma", 7)?;
        let unsorted = vec![gamma, alpha, beta];
        let unsorted_request = request("account-player", &unsorted).to_string();
        let response = parse(&evaluate_json(&unsorted_request));
        assert_eq!(response["status"], "DIGESTED");
        assert_eq!(response["orderedTransactionIndices"], json!([1, 2, 0]));
        assert_eq!(response["inputStrictlyOrdered"], false);
        assert_eq!(
            response["ledgerHash"],
            digest_ledger_snapshot("account-player", &unsorted)?.ledger_hash()
        );

        let indices = response["orderedTransactionIndices"]
            .as_array()
            .ok_or("ordered indices are missing")?;
        let ordered: Vec<LedgerTransaction> = indices
            .iter()
            .map(|value| {
                value
                    .as_u64()
                    .and_then(|index| usize::try_from(index).ok())
                    .and_then(|index| unsorted.get(index).cloned())
                    .ok_or("invalid ordered index")
            })
            .collect::<Result<_, _>>()?;
        let ordered_response = parse(&evaluate_json(
            &request("account-player", &ordered).to_string(),
        ));
        assert_eq!(
            ordered_response["orderedTransactionIndices"],
            json!([0, 1, 2])
        );
        assert_eq!(ordered_response["inputStrictlyOrdered"], true);
        assert_eq!(ordered_response["ledgerHash"], response["ledgerHash"]);
        Ok(())
    }

    #[test]
    fn abi112_marks_duplicate_keys_and_rejects_invalid_requests(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let transaction = opening("account-player", "tx-alpha", 7)?;
        let duplicate_response = parse(&evaluate_json(
            &request(
                "account-player",
                &[transaction.clone(), transaction.clone()],
            )
            .to_string(),
        ));
        assert_eq!(duplicate_response["status"], "DIGESTED");
        assert_eq!(
            duplicate_response["orderedTransactionIndices"],
            json!([0, 1])
        );
        assert_eq!(duplicate_response["inputStrictlyOrdered"], false);

        let mut unknown = request("account-player", &[transaction.clone()]);
        unknown["unexpected"] = json!(true);
        let rejected = parse(&evaluate_json(&unknown.to_string()));
        assert_eq!(rejected["status"], "INVALID_INPUT");
        assert_eq!(rejected["diagnosticCode"], "SXB-LEDGER-DIGEST-REQUEST");
        assert!(rejected["ledgerHash"].is_null());

        let duplicate_key = request("account-player", &[transaction.clone()])
            .to_string()
            .replacen(
                "\"schemaVersion\":1",
                "\"schemaVersion\":1,\"schemaVersion\":1",
                1,
            );
        let rejected = parse(&evaluate_json(&duplicate_key));
        assert_eq!(rejected["diagnosticCode"], "SXB-LEDGER-DIGEST-REQUEST");

        let mut missing = request("account-player", &[transaction.clone()]);
        missing
            .as_object_mut()
            .ok_or("request is not an object")?
            .remove("accountId");
        let rejected = parse(&evaluate_json(&missing.to_string()));
        assert_eq!(rejected["diagnosticCode"], "SXB-LEDGER-DIGEST-REQUEST");

        let mut wrong_schema = request("account-player", &[transaction.clone()]);
        wrong_schema["schemaVersion"] = json!(2);
        let rejected = parse(&evaluate_json(&wrong_schema.to_string()));
        assert_eq!(rejected["diagnosticCode"], "SXB-LEDGER-DIGEST-REQUEST");

        let noncanonical_transaction =
            encode_transaction_json(&transaction)?.replacen('{', "{ ", 1);
        let noncanonical = json!({
            "schemaVersion": 1,
            "accountId": "account-player",
            "transactionsJson": [noncanonical_transaction],
        });
        let rejected = parse(&evaluate_json(&noncanonical.to_string()));
        assert_eq!(rejected["diagnosticCode"], "SXB-LEDGER-DIGEST-TRANSACTION");

        let mut transaction_value: Value =
            serde_json::from_str(&encode_transaction_json(&transaction)?)?;
        transaction_value["unexpected"] = json!(true);
        let unknown_transaction = json!({
            "schemaVersion": 1,
            "accountId": "account-player",
            "transactionsJson": [transaction_value.to_string()],
        });
        let rejected = parse(&evaluate_json(&unknown_transaction.to_string()));
        assert_eq!(rejected["diagnosticCode"], "SXB-LEDGER-DIGEST-TRANSACTION");

        let mismatch = request("account-other", &[transaction]);
        let rejected = parse(&evaluate_json(&mismatch.to_string()));
        assert_eq!(rejected["diagnosticCode"], "SXB-LEDGER-DIGEST-TRANSACTION");
        assert!(rejected["orderedTransactionIndices"].is_null());
        Ok(())
    }

    #[test]
    fn abi112_dispatches_only_for_stateless_handle() -> Result<(), Box<dyn std::error::Error>> {
        let transaction = opening("account-player", "tx-alpha", 7)?;
        let source = request("account-player", &[transaction]).to_string();
        let response = crate::dispatch_live_runtime_buffer_operation(
            0,
            crate::LIVE_BUFFER_OPERATION_DIGEST_LEDGER_SNAPSHOT,
            &source,
        )
        .map_err(|status| format!("ABI112 dispatch failed with status {status}"))?;
        assert_eq!(parse(&response)["status"], "DIGESTED");
        assert!(crate::dispatch_live_runtime_buffer_operation(
            1,
            crate::LIVE_BUFFER_OPERATION_DIGEST_LEDGER_SNAPSHOT,
            &source,
        )
        .is_err());
        Ok(())
    }
}
