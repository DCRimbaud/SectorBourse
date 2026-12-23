//! 分红 UI 状态投影的只读 ABI。
//!
//! 职责：严格解析可选 UI 视图、公告、claim、回执和支付项，调用 `sxb-application` 单源投影。
//! 边界：不读取 runtime、不结算支付、不修改任何状态或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    project_dividend_ui, DividendUiActionInputV1, DividendUiClaimInputV1,
    DividendUiPaymentItemInputV1, DividendUiProjectionInputV1, DividendUiProjectionV1,
    DividendUiReceiptInputV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DividendUiRequest {
    view: Option<ViewRequest>,
    selected_action_id: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ViewRequest {
    service_day: i64,
    actions: Vec<ActionRequest>,
    claims: Vec<ClaimRequest>,
    receipts: Vec<ReceiptRequest>,
    payment_items: Vec<PaymentItemRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ActionRequest {
    action_id: String,
    pay_day: i64,
    status: String,
    quote_available: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ClaimRequest {
    claim_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ReceiptRequest {
    claim_id: String,
    status: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PaymentItemRequest {
    claim_id: String,
    action_id: String,
    remaining_amount_minor_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProjectionResult {
    schema_version: u32,
    status: &'static str,
    state: Option<&'static str>,
    action_ids: Vec<String>,
    claim_ids: Vec<String>,
    receipt_ids: Vec<String>,
    payments: Vec<PaymentResult>,
    diagnostic_code: Option<&'static str>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PaymentResult {
    claim_id: String,
    action_id: String,
    can_pay: bool,
    reason_code: String,
}

impl ProjectionResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            state: None,
            action_ids: Vec::new(),
            claim_ids: Vec::new(),
            receipt_ids: Vec::new(),
            payments: Vec::new(),
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_typed(request: DividendUiRequest) -> ProjectionResult {
    let serialize = |value: ProjectionResult| value;
    let view = request.view.map(view_input);
    match project_dividend_ui(view.as_ref(), request.selected_action_id.as_deref()) {
        Ok(projection) => serialize(project_result(projection)),
        Err(error) => serialize(ProjectionResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(ProjectionResult::invalid("SXB-DIVIDEND-UI-CAPACITY"));
    }
    let request: DividendUiRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(ProjectionResult::invalid("SXB-DIVIDEND-UI-REQUEST")),
    };
    let view = request.view.map(view_input);
    match project_dividend_ui(view.as_ref(), request.selected_action_id.as_deref()) {
        Ok(projection) => serialize(project_result(projection)),
        Err(error) => serialize(ProjectionResult::invalid(error.diagnostic_code())),
    }
}

fn view_input(request: ViewRequest) -> DividendUiProjectionInputV1 {
    DividendUiProjectionInputV1 {
        service_day: request.service_day,
        actions: request
            .actions
            .into_iter()
            .map(|action| DividendUiActionInputV1 {
                action_id: action.action_id,
                pay_day: action.pay_day,
                status: action.status,
                quote_available: action.quote_available,
            })
            .collect(),
        claims: request
            .claims
            .into_iter()
            .map(|claim| DividendUiClaimInputV1 {
                claim_id: claim.claim_id,
            })
            .collect(),
        receipts: request
            .receipts
            .into_iter()
            .map(|receipt| DividendUiReceiptInputV1 {
                claim_id: receipt.claim_id,
                status: receipt.status,
            })
            .collect(),
        payment_items: request
            .payment_items
            .into_iter()
            .map(|item| DividendUiPaymentItemInputV1 {
                claim_id: item.claim_id,
                action_id: item.action_id,
                remaining_amount_minor_units: item.remaining_amount_minor_units,
            })
            .collect(),
    }
}

fn project_result(projection: DividendUiProjectionV1) -> ProjectionResult {
    ProjectionResult {
        schema_version: SCHEMA_VERSION,
        status: "PROJECTED",
        state: Some(projection.state.as_str()),
        action_ids: projection.action_ids,
        claim_ids: projection.claim_ids,
        receipt_ids: projection.receipt_ids,
        payments: projection
            .payments
            .into_iter()
            .map(|payment| PaymentResult {
                claim_id: payment.claim_id,
                action_id: payment.action_id,
                can_pay: payment.can_pay,
                reason_code: payment.reason_code,
            })
            .collect(),
        diagnostic_code: None,
    }
}

#[cfg(test)]
fn serialize(result: ProjectionResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"state\":null,\"actionIds\":[],\"claimIds\":[],\"receiptIds\":[],\"payments\":[],\"diagnosticCode\":\"SXB-DIVIDEND-UI-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_dividend_ui_projection.rs
#[path = "wire_generated/live_runtime_dividend_ui_projection.rs"]
mod _sxb_wire_generated_live_runtime_dividend_ui_projection;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_dividend_ui_projection::*;
// @sxb-wire-bindings-end live_runtime_dividend_ui_projection.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_no_runtime_and_ready_payment() {
        let no_runtime = parse(&project_json(r#"{"view":null,"selectedActionId":null}"#));
        assert_eq!(no_runtime["state"], "NO_RUNTIME");
        let ready = parse(&project_json(
            r#"{"view":{"serviceDay":5,"actions":[{"actionId":"a","payDay":5,"status":"PAYABLE","quoteAvailable":true}],"claims":[{"claimId":"c"}],"receipts":[],"paymentItems":[{"claimId":"c","actionId":"a","remainingAmountMinorUnits":5}]},"selectedActionId":"a"}"#,
        ));
        assert_eq!(ready["state"], "READY");
        assert_eq!(ready["payments"][0]["canPay"], true);
        assert_eq!(ready["payments"][0]["reasonCode"], "READY_TO_PAY");
    }

    #[test]
    fn rejects_extra_fields_and_unknown_status() {
        let extra = parse(&project_json(
            r#"{"view":null,"selectedActionId":null,"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-DIVIDEND-UI-REQUEST");
        let invalid = parse(&project_json(
            r#"{"view":{"serviceDay":1,"actions":[{"actionId":"a","payDay":1,"status":"OTHER","quoteAvailable":true}],"claims":[],"receipts":[],"paymentItems":[]},"selectedActionId":null}"#,
        ));
        assert_eq!(invalid["diagnosticCode"], "SXB-DIVIDEND-UI-STATUS");
    }
}
