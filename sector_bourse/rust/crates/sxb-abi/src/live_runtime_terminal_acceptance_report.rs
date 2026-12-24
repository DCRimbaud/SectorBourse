//! 终端完整验收报告的无状态 ABI。
//!
//! 职责：严格解析检查与时间文本，调用 `sxb-application` 归一/统计并生成报告 JSON。
//! 边界：不读取文件、日志、游戏 API、活体句柄或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    normalize_acceptance_check, project_acceptance_report, AcceptanceCheckInputV1,
    AcceptanceCheckStatusV1, AcceptanceCheckV1, AcceptanceReportProjectionV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CheckRequest {
    category: String,
    name: String,
    status: StatusRequest,
    evidence: Option<String>,
}

#[derive(Deserialize)]
enum StatusRequest {
    #[serde(rename = "PASS")]
    Pass,
    #[serde(rename = "FAIL")]
    Fail,
    #[serde(rename = "INFO")]
    Info,
    #[serde(rename = "MANUAL")]
    Manual,
}

impl From<StatusRequest> for AcceptanceCheckStatusV1 {
    fn from(value: StatusRequest) -> Self {
        match value {
            StatusRequest::Pass => Self::Pass,
            StatusRequest::Fail => Self::Fail,
            StatusRequest::Info => Self::Info,
            StatusRequest::Manual => Self::Manual,
        }
    }
}

impl From<CheckRequest> for AcceptanceCheckInputV1 {
    fn from(value: CheckRequest) -> Self {
        Self {
            category: value.category,
            name: value.name,
            status: value.status.into(),
            evidence: value.evidence,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct NormalizeResult {
    schema_version: u32,
    status: &'static str,
    check: Option<CheckResult>,
    diagnostic_code: Option<&'static str>,
}

impl NormalizeResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            check: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CheckResult {
    category: String,
    name: String,
    status: &'static str,
    evidence: String,
    compact_text: String,
}

impl From<AcceptanceCheckV1> for CheckResult {
    fn from(value: AcceptanceCheckV1) -> Self {
        Self {
            category: value.category,
            name: value.name,
            status: value.status.as_str(),
            evidence: value.evidence,
            compact_text: value.compact_text,
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ReportRequest {
    session_id: String,
    started_at: String,
    completed_at: String,
    checks: Vec<CheckRequest>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ReportResult {
    schema_version: u32,
    status: &'static str,
    summary: Option<String>,
    pass_count: Option<u64>,
    fail_count: Option<u64>,
    info_count: Option<u64>,
    manual_count: Option<u64>,
    has_automated_failure: Option<bool>,
    report: Option<ReportDocument>,
    diagnostic_code: Option<&'static str>,
}

impl ReportResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            summary: None,
            pass_count: None,
            fail_count: None,
            info_count: None,
            manual_count: None,
            has_automated_failure: None,
            report: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ReportDocument {
    schema_version: u32,
    session_id: String,
    started_at: String,
    completed_at: String,
    summary: String,
    checks: Vec<ReportCheckDocument>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ReportCheckDocument {
    category: String,
    name: String,
    status: &'static str,
    evidence: String,
}

fn normalize_check_typed(request: CheckRequest) -> NormalizeResult {
    let serialize_normalize = |value: NormalizeResult| value;
    match normalize_acceptance_check(&request.into()) {
        Ok(check) => serialize_normalize(NormalizeResult {
            schema_version: SCHEMA_VERSION,
            status: "NORMALIZED",
            check: Some(check.into()),
            diagnostic_code: None,
        }),
        Err(error) => serialize_normalize(NormalizeResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn normalize_check_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize_normalize(NormalizeResult::invalid("SXB-ACCEPTANCE-CAPACITY"));
    }
    let request: CheckRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize_normalize(NormalizeResult::invalid("SXB-ACCEPTANCE-REQUEST")),
    };
    match normalize_acceptance_check(&request.into()) {
        Ok(check) => serialize_normalize(NormalizeResult {
            schema_version: SCHEMA_VERSION,
            status: "NORMALIZED",
            check: Some(check.into()),
            diagnostic_code: None,
        }),
        Err(error) => serialize_normalize(NormalizeResult::invalid(error.diagnostic_code())),
    }
}

fn project_report_typed(request: ReportRequest) -> ReportResult {
    let serialize_report = |value: ReportResult| value;
    let checks = request
        .checks
        .into_iter()
        .map(AcceptanceCheckInputV1::from)
        .collect::<Vec<_>>();
    let projection = match project_acceptance_report(
        &request.session_id,
        &request.started_at,
        &request.completed_at,
        &checks,
    ) {
        Ok(projection) => projection,
        Err(error) => return serialize_report(ReportResult::invalid(error.diagnostic_code())),
    };
    serialize_report(ReportResult {
        schema_version: SCHEMA_VERSION,
        status: "PROJECTED",
        summary: Some(projection.summary.clone()),
        pass_count: Some(projection.pass_count as u64),
        fail_count: Some(projection.fail_count as u64),
        info_count: Some(projection.info_count as u64),
        manual_count: Some(projection.manual_count as u64),
        has_automated_failure: Some(projection.has_automated_failure),
        report: Some(report_document(&projection)),
        diagnostic_code: None,
    })
}

#[cfg(test)]
pub(crate) fn project_report_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize_report(ReportResult::invalid("SXB-ACCEPTANCE-CAPACITY"));
    }
    let request: ReportRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize_report(ReportResult::invalid("SXB-ACCEPTANCE-REQUEST")),
    };
    let checks = request
        .checks
        .into_iter()
        .map(AcceptanceCheckInputV1::from)
        .collect::<Vec<_>>();
    let projection = match project_acceptance_report(
        &request.session_id,
        &request.started_at,
        &request.completed_at,
        &checks,
    ) {
        Ok(projection) => projection,
        Err(error) => return serialize_report(ReportResult::invalid(error.diagnostic_code())),
    };
    serialize_report(ReportResult {
        schema_version: SCHEMA_VERSION,
        status: "PROJECTED",
        summary: Some(projection.summary.clone()),
        pass_count: Some(projection.pass_count as u64),
        fail_count: Some(projection.fail_count as u64),
        info_count: Some(projection.info_count as u64),
        manual_count: Some(projection.manual_count as u64),
        has_automated_failure: Some(projection.has_automated_failure),
        report: Some(report_document(&projection)),
        diagnostic_code: None,
    })
}

fn report_document(projection: &AcceptanceReportProjectionV1) -> ReportDocument {
    ReportDocument {
        schema_version: SCHEMA_VERSION,
        session_id: projection.session_id.clone(),
        started_at: projection.started_at.clone(),
        completed_at: projection.completed_at.clone(),
        summary: projection.summary.clone(),
        checks: projection
            .checks
            .iter()
            .map(|check| ReportCheckDocument {
                category: check.category.clone(),
                name: check.name.clone(),
                status: check.status.as_str(),
                evidence: check.evidence.clone(),
            })
            .collect(),
    }
}

#[cfg(test)]
fn serialize_normalize(result: NormalizeResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"check\":null,\"diagnosticCode\":\"SXB-ACCEPTANCE-SERIALIZE\"}".to_owned()
    })
}

#[cfg(test)]
fn serialize_report(result: ReportResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"summary\":null,\"passCount\":null,\"failCount\":null,\"infoCount\":null,\"manualCount\":null,\"hasAutomatedFailure\":null,\"report\":null,\"diagnosticCode\":\"SXB-ACCEPTANCE-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_terminal_acceptance_report.rs
#[path = "wire_generated/live_runtime_terminal_acceptance_report.rs"]
mod _sxb_wire_generated_live_runtime_terminal_acceptance_report;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_terminal_acceptance_report::*;
// @sxb-wire-bindings-end live_runtime_terminal_acceptance_report.rs

#[cfg(test)]
mod tests {
    use super::{normalize_check_json, project_report_json};
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn normalizes_check_and_bounds_evidence() {
        let evidence = format!("line1\n{}", "x".repeat(400));
        let request = format!(
            "{{\"category\":\" runtime \",\"name\":\" authority \",\"status\":\"FAIL\",\"evidence\":{}}}",
            serde_json::to_string(&evidence).expect("evidence JSON")
        );
        let result = parse(&normalize_check_json(&request));
        assert_eq!(result["status"], "NORMALIZED");
        assert_eq!(result["check"]["category"], "runtime");
        assert_eq!(result["check"]["name"], "authority");
        assert_eq!(result["check"]["status"], "FAIL");
        assert_eq!(
            result["check"]["evidence"]
                .as_str()
                .expect("evidence")
                .encode_utf16()
                .count(),
            320
        );
        assert!(result["check"]["compactText"]
            .as_str()
            .expect("compact")
            .starts_with("[FAIL] runtime/authority "));
    }

    #[test]
    fn projects_counts_summary_and_report_json() {
        let result = parse(&project_report_json(
            r#"{"sessionId":"session-a","startedAt":"2026-12-19T00:00:00Z","completedAt":"2026-12-19T00:01:00Z","checks":[{"category":"runtime","name":"one","status":"PASS","evidence":"ok"},{"category":"runtime","name":"two","status":"FAIL","evidence":"bad"},{"category":"manual","name":"three","status":"MANUAL","evidence":null}]}"#,
        ));
        assert_eq!(result["status"], "PROJECTED");
        assert_eq!(
            result["summary"],
            "FULL ACCEPTANCE AUTO FAIL | pass=1 fail=1 info=0 manual=1"
        );
        assert_eq!(result["hasAutomatedFailure"], true);
        let report = &result["report"];
        assert_eq!(report["schemaVersion"], 1);
        assert_eq!(report["sessionId"], "session-a");
        assert_eq!(report["checks"].as_array().expect("checks").len(), 3);
        assert_eq!(report["checks"][2]["evidence"], "");
    }

    #[test]
    fn invalid_status_identity_and_time_fail_closed() {
        let invalid = parse(&normalize_check_json(
            r#"{"category":"runtime","name":"x","status":"UNKNOWN","evidence":null}"#,
        ));
        assert_eq!(invalid["diagnosticCode"], "SXB-ACCEPTANCE-REQUEST");
        let missing = parse(&project_report_json(
            r#"{"sessionId":"session","startedAt":"","completedAt":"t1","checks":[]}"#,
        ));
        assert_eq!(missing["diagnosticCode"], "SXB-ACCEPTANCE-TIME");
        assert!(missing["report"].is_null());
    }
}
