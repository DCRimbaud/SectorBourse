//! 新战役期初余额 bootstrap 的无状态 ABI。
//!
//! 职责：严格解析钱包观察事实，调用 `sxb-application` 返回 claim、可选交易摘要和组合 journal。
//! 边界：不读取运行时句柄、游戏 API、账户、StateStore、文件或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    prepare_opening_balance_bootstrap, OpeningBalanceBootstrapErrorV1,
    OpeningBalanceBootstrapFactV1, OpeningBalanceBootstrapTransactionV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BootstrapRequest {
    lineage_id: String,
    opening_basis_id: String,
    account_id: String,
    wallet_minor_units: i64,
    source_evidence_hash: String,
    game_day: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct BootstrapResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    result: Option<BootstrapView>,
}

impl BootstrapResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            result: None,
        }
    }

    fn prepared(result: BootstrapView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PREPARED",
            diagnostic_code: None,
            result: Some(result),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct BootstrapView {
    claim_status: &'static str,
    transaction: Option<TransactionView>,
    journal_text: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct TransactionView {
    transaction_id: String,
    account_id: String,
    idempotency_key: String,
    amount_minor_units: i64,
    source_business_key: String,
}

impl From<OpeningBalanceBootstrapTransactionV1> for TransactionView {
    fn from(value: OpeningBalanceBootstrapTransactionV1) -> Self {
        Self {
            transaction_id: value.transaction_id,
            account_id: value.account_id,
            idempotency_key: value.idempotency_key,
            amount_minor_units: value.amount_minor_units,
            source_business_key: value.source_business_key,
        }
    }
}

fn prepare_typed(request: BootstrapRequest) -> BootstrapResponse {
    let serialize = |value: BootstrapResponse| value;
    let fact = OpeningBalanceBootstrapFactV1 {
        lineage_id: request.lineage_id,
        opening_basis_id: request.opening_basis_id,
        account_id: request.account_id,
        wallet_minor_units: request.wallet_minor_units,
        source_evidence_hash: request.source_evidence_hash,
        game_day: request.game_day,
    };
    match prepare_opening_balance_bootstrap(&fact) {
        Ok(result) => serialize(BootstrapResponse::prepared(BootstrapView {
            claim_status: result.status.persisted_name(),
            transaction: result.transaction.map(TransactionView::from),
            journal_text: result.journal_text,
        })),
        Err(error) => serialize(BootstrapResponse::invalid(diagnostic_code(error))),
    }
}

#[cfg(test)]
pub(crate) fn prepare_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(BootstrapResponse::invalid("SXB-OPENING-BALANCE-CAPACITY"));
    }
    let request: BootstrapRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize(BootstrapResponse::invalid("SXB-OPENING-BALANCE-REQUEST"));
        }
    };
    let fact = OpeningBalanceBootstrapFactV1 {
        lineage_id: request.lineage_id,
        opening_basis_id: request.opening_basis_id,
        account_id: request.account_id,
        wallet_minor_units: request.wallet_minor_units,
        source_evidence_hash: request.source_evidence_hash,
        game_day: request.game_day,
    };
    match prepare_opening_balance_bootstrap(&fact) {
        Ok(result) => serialize(BootstrapResponse::prepared(BootstrapView {
            claim_status: result.status.persisted_name(),
            transaction: result.transaction.map(TransactionView::from),
            journal_text: result.journal_text,
        })),
        Err(error) => serialize(BootstrapResponse::invalid(diagnostic_code(error))),
    }
}

fn diagnostic_code(error: OpeningBalanceBootstrapErrorV1) -> &'static str {
    error.diagnostic_code()
}

#[cfg(test)]
fn serialize(response: BootstrapResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-OPENING-BALANCE-SERIALIZE\",\"result\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_opening_balance_bootstrap.rs
#[path = "wire_generated/live_runtime_opening_balance_bootstrap.rs"]
mod _sxb_wire_generated_live_runtime_opening_balance_bootstrap;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_opening_balance_bootstrap::*;
// @sxb-wire-bindings-end live_runtime_opening_balance_bootstrap.rs

#[cfg(test)]
mod tests {
    use super::prepare_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    fn request(opening_basis_id: &str, amount: i64, source_hash: &str) -> String {
        format!(
            "{{\"lineageId\":\"campaign-lineage\",\"openingBasisId\":\"{opening_basis_id}\",\
             \"accountId\":\"player\",\"walletMinorUnits\":{amount},\
             \"sourceEvidenceHash\":\"{source_hash}\",\"gameDay\":100}}"
        )
    }

    #[test]
    fn prepares_java_compatible_positive_wallet_result() {
        let response = parse(&prepare_json(&request(
            "opening-basis-stage1b",
            100_000_000,
            "98493dde7551be2db2be579077b01236ba428d492c3171e6d28e5fdb41f954a0",
        )));
        assert_eq!(response["status"], "PREPARED");
        let result = &response["result"];
        assert_eq!(result["claimStatus"], "POSTED");
        assert_eq!(
            result["transaction"]["transactionId"],
            "opening-fbc86d1f7d7c66918461bbb87a04028a3ba80bef43dc76614213917baf57ad65"
        );
        assert_eq!(result["transaction"]["amountMinorUnits"], 100_000_000);
        assert!(result["journalText"]
            .as_str()
            .is_some_and(|text| text.contains("sector_bourse.journal.v1")));
        assert!(result["journalText"]
            .as_str()
            .is_some_and(|text| text.contains("\"snapshot_hash\":\"12d4088b41171cef")));
    }

    #[test]
    fn zero_wallet_has_no_transaction_and_explicit_status() {
        let response = parse(&prepare_json(&request(
            "opening-basis-zero",
            0,
            "ea069a68d31f0eeec1b5b427fa98bb0c8f1593b71f70adb34f5b9a089aaa4608",
        )));
        assert_eq!(response["result"]["claimStatus"], "POSTED_ZERO");
        assert!(response["result"]["transaction"].is_null());
    }

    #[test]
    fn invalid_input_and_unknown_fields_fail_closed() {
        let invalid = parse(&prepare_json(&request(
            "opening-basis-invalid",
            -1,
            &"a".repeat(64),
        )));
        assert_eq!(invalid["diagnosticCode"], "SXB-OPENING-BALANCE-INPUT");
        assert!(invalid["result"].is_null());
        let unknown = parse(&prepare_json(&format!(
            "{},\"extra\":true}}",
            request("opening-basis", 1, &"a".repeat(64)).trim_end_matches('}')
        )));
        assert_eq!(unknown["diagnosticCode"], "SXB-OPENING-BALANCE-REQUEST");
    }
}
