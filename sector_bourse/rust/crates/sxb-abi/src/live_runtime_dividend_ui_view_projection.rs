//! 原始分红视图到 UI 视图的只读 ABI。
//!
//! 职责：严格解析账户、报价标的集合与原始分红视图，调用 `sxb-application` 单源过滤/排序。
//! 边界：不读取 runtime、不执行支付，也不修改公告、claim、回执或支付项。

use serde::{Deserialize, Serialize};
use sxb_application::{
    project_dividend_ui_view, DividendUiSourceActionV1, DividendUiSourceClaimV1,
    DividendUiSourcePaymentItemV1, DividendUiSourceReceiptV1, DividendUiSourceViewV1,
    DividendUiViewProjectionV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ViewRequest {
    account_id: String,
    quoted_instrument_ids: Vec<String>,
    source: SourceRequest,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SourceRequest {
    authority_sequence: i64,
    service_day: i64,
    active_scenario: Option<String>,
    actions: Vec<ActionRequest>,
    claims: Vec<ClaimRequest>,
    receipts: Vec<ReceiptRequest>,
    payment_items: Vec<PaymentItemRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ActionRequest {
    action_id: String,
    company_id: String,
    instrument_id: String,
    announce_day: i64,
    record_day: i64,
    ex_day: i64,
    pay_day: i64,
    amount_per_share_minor_units: i64,
    status: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ClaimRequest {
    claim_id: String,
    action_id: String,
    account_id: String,
    instrument_id: String,
    quantity_units: i64,
    direction: String,
    amount_minor_units: i64,
    record_day: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ReceiptRequest {
    claim_id: String,
    action_id: String,
    status: String,
    previous_cumulative_paid_minor_units: i64,
    payment_amount_minor_units: i64,
    cumulative_paid_minor_units: i64,
    remaining_amount_minor_units: i64,
    observed_day: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PaymentItemRequest {
    claim_id: String,
    action_id: String,
    account_id: String,
    instrument_id: String,
    direction: String,
    claim_amount_minor_units: i64,
    cumulative_paid_minor_units: i64,
    remaining_amount_minor_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ViewResult {
    schema_version: u32,
    status: &'static str,
    authority_sequence: Option<i64>,
    service_day: Option<i64>,
    active_scenario: Option<String>,
    actions: Vec<ActionResult>,
    claims: Vec<ClaimResult>,
    receipts: Vec<ReceiptResult>,
    payment_items: Vec<PaymentItemResult>,
    diagnostic_code: Option<&'static str>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ActionResult {
    action_id: String,
    company_id: String,
    instrument_id: String,
    announce_day: i64,
    record_day: i64,
    ex_day: i64,
    pay_day: i64,
    amount_per_share_minor_units: i64,
    status: String,
    quote_available: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ClaimResult {
    claim_id: String,
    action_id: String,
    account_id: String,
    instrument_id: String,
    quantity_units: i64,
    direction: String,
    amount_minor_units: i64,
    record_day: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ReceiptResult {
    claim_id: String,
    action_id: String,
    status: String,
    previous_cumulative_paid_minor_units: i64,
    payment_amount_minor_units: i64,
    cumulative_paid_minor_units: i64,
    remaining_amount_minor_units: i64,
    observed_day: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PaymentItemResult {
    claim_id: String,
    action_id: String,
    account_id: String,
    instrument_id: String,
    direction: String,
    claim_amount_minor_units: i64,
    cumulative_paid_minor_units: i64,
    remaining_amount_minor_units: i64,
}

impl ViewResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            authority_sequence: None,
            service_day: None,
            active_scenario: None,
            actions: Vec::new(),
            claims: Vec::new(),
            receipts: Vec::new(),
            payment_items: Vec::new(),
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_typed(request: ViewRequest) -> ViewResult {
    let serialize = |value: ViewResult| value;
    let source = source_input(request.source);
    match project_dividend_ui_view(&request.account_id, &request.quoted_instrument_ids, &source) {
        Ok(projection) => serialize(project_result(projection)),
        Err(error) => serialize(ViewResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(ViewResult::invalid("SXB-DIVIDEND-VIEW-CAPACITY"));
    }
    let request: ViewRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(ViewResult::invalid("SXB-DIVIDEND-VIEW-REQUEST")),
    };
    let source = source_input(request.source);
    match project_dividend_ui_view(&request.account_id, &request.quoted_instrument_ids, &source) {
        Ok(projection) => serialize(project_result(projection)),
        Err(error) => serialize(ViewResult::invalid(error.diagnostic_code())),
    }
}

fn source_input(source: SourceRequest) -> DividendUiSourceViewV1 {
    DividendUiSourceViewV1 {
        authority_sequence: source.authority_sequence,
        service_day: source.service_day,
        active_scenario: source.active_scenario,
        actions: source
            .actions
            .into_iter()
            .map(|action| DividendUiSourceActionV1 {
                action_id: action.action_id,
                company_id: action.company_id,
                instrument_id: action.instrument_id,
                announce_day: action.announce_day,
                record_day: action.record_day,
                ex_day: action.ex_day,
                pay_day: action.pay_day,
                amount_per_share_minor_units: action.amount_per_share_minor_units,
                status: action.status,
            })
            .collect(),
        claims: source
            .claims
            .into_iter()
            .map(|claim| DividendUiSourceClaimV1 {
                claim_id: claim.claim_id,
                action_id: claim.action_id,
                account_id: claim.account_id,
                instrument_id: claim.instrument_id,
                quantity_units: claim.quantity_units,
                direction: claim.direction,
                amount_minor_units: claim.amount_minor_units,
                record_day: claim.record_day,
            })
            .collect(),
        receipts: source
            .receipts
            .into_iter()
            .map(|receipt| DividendUiSourceReceiptV1 {
                claim_id: receipt.claim_id,
                action_id: receipt.action_id,
                status: receipt.status,
                previous_cumulative_paid_minor_units: receipt.previous_cumulative_paid_minor_units,
                payment_amount_minor_units: receipt.payment_amount_minor_units,
                cumulative_paid_minor_units: receipt.cumulative_paid_minor_units,
                remaining_amount_minor_units: receipt.remaining_amount_minor_units,
                observed_day: receipt.observed_day,
            })
            .collect(),
        payment_items: source
            .payment_items
            .into_iter()
            .map(|item| DividendUiSourcePaymentItemV1 {
                claim_id: item.claim_id,
                action_id: item.action_id,
                account_id: item.account_id,
                instrument_id: item.instrument_id,
                direction: item.direction,
                claim_amount_minor_units: item.claim_amount_minor_units,
                cumulative_paid_minor_units: item.cumulative_paid_minor_units,
                remaining_amount_minor_units: item.remaining_amount_minor_units,
            })
            .collect(),
    }
}

fn project_result(projection: DividendUiViewProjectionV1) -> ViewResult {
    ViewResult {
        schema_version: SCHEMA_VERSION,
        status: "PROJECTED",
        authority_sequence: Some(projection.authority_sequence),
        service_day: Some(projection.service_day),
        active_scenario: projection.active_scenario,
        actions: projection
            .actions
            .into_iter()
            .map(|action| ActionResult {
                action_id: action.action_id,
                company_id: action.company_id,
                instrument_id: action.instrument_id,
                announce_day: action.announce_day,
                record_day: action.record_day,
                ex_day: action.ex_day,
                pay_day: action.pay_day,
                amount_per_share_minor_units: action.amount_per_share_minor_units,
                status: action.status,
                quote_available: action.quote_available,
            })
            .collect(),
        claims: projection
            .claims
            .into_iter()
            .map(|claim| ClaimResult {
                claim_id: claim.claim_id,
                action_id: claim.action_id,
                account_id: claim.account_id,
                instrument_id: claim.instrument_id,
                quantity_units: claim.quantity_units,
                direction: claim.direction,
                amount_minor_units: claim.amount_minor_units,
                record_day: claim.record_day,
            })
            .collect(),
        receipts: projection
            .receipts
            .into_iter()
            .map(|receipt| ReceiptResult {
                claim_id: receipt.claim_id,
                action_id: receipt.action_id,
                status: receipt.status,
                previous_cumulative_paid_minor_units: receipt.previous_cumulative_paid_minor_units,
                payment_amount_minor_units: receipt.payment_amount_minor_units,
                cumulative_paid_minor_units: receipt.cumulative_paid_minor_units,
                remaining_amount_minor_units: receipt.remaining_amount_minor_units,
                observed_day: receipt.observed_day,
            })
            .collect(),
        payment_items: projection
            .payment_items
            .into_iter()
            .map(|item| PaymentItemResult {
                claim_id: item.claim_id,
                action_id: item.action_id,
                account_id: item.account_id,
                instrument_id: item.instrument_id,
                direction: item.direction,
                claim_amount_minor_units: item.claim_amount_minor_units,
                cumulative_paid_minor_units: item.cumulative_paid_minor_units,
                remaining_amount_minor_units: item.remaining_amount_minor_units,
            })
            .collect(),
        diagnostic_code: None,
    }
}

#[cfg(test)]
fn serialize(result: ViewResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"authoritySequence\":null,\"serviceDay\":null,\"activeScenario\":null,\"actions\":[],\"claims\":[],\"receipts\":[],\"paymentItems\":[],\"diagnosticCode\":\"SXB-DIVIDEND-VIEW-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_dividend_ui_view_projection.rs
#[path = "wire_generated/live_runtime_dividend_ui_view_projection.rs"]
mod _sxb_wire_generated_live_runtime_dividend_ui_view_projection;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_dividend_ui_view_projection::*;
// @sxb-wire-bindings-end live_runtime_dividend_ui_view_projection.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn filters_account_and_marks_quote_visibility() {
        let result = parse(&project_json(
            r#"{"accountId":"account-a","quotedInstrumentIds":["equity:a"],"source":{"authoritySequence":9,"serviceDay":5,"activeScenario":"scenario-a","actions":[{"actionId":"a","companyId":"company-a","instrumentId":"equity:a","announceDay":0,"recordDay":1,"exDay":2,"payDay":5,"amountPerShareMinorUnits":100,"status":"PAYABLE"}],"claims":[{"claimId":"claim-a","actionId":"a","accountId":"account-a","instrumentId":"equity:a","quantityUnits":2,"direction":"RECEIVABLE","amountMinorUnits":200,"recordDay":1}],"receipts":[],"paymentItems":[{"claimId":"claim-a","actionId":"a","accountId":"account-a","instrumentId":"equity:a","direction":"RECEIVABLE","claimAmountMinorUnits":200,"cumulativePaidMinorUnits":0,"remainingAmountMinorUnits":200}]}}"#,
        ));
        assert_eq!(result["status"], "PROJECTED");
        assert_eq!(result["actions"][0]["quoteAvailable"], true);
        assert_eq!(result["claims"].as_array().expect("claims").len(), 1);
    }

    #[test]
    fn rejects_extra_fields_and_invalid_action_order() {
        let extra = parse(&project_json(
            r#"{"accountId":"account-a","quotedInstrumentIds":[],"source":{"authoritySequence":1,"serviceDay":1,"activeScenario":null,"actions":[],"claims":[],"receipts":[],"paymentItems":[]},"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-DIVIDEND-VIEW-REQUEST");
        let invalid = parse(&project_json(
            r#"{"accountId":"account-a","quotedInstrumentIds":[],"source":{"authoritySequence":1,"serviceDay":1,"activeScenario":null,"actions":[{"actionId":"a","companyId":"company-a","instrumentId":"equity:a","announceDay":2,"recordDay":1,"exDay":2,"payDay":5,"amountPerShareMinorUnits":100,"status":"PAYABLE"}],"claims":[],"receipts":[],"paymentItems":[]}}"#,
        ));
        assert_eq!(invalid["diagnosticCode"], "SXB-DIVIDEND-VIEW-ACTION");
    }
}
