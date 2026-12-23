//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_diagnostic_report.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   提供无状态 ABI140 的玩家诊断协议，严格解析命令解析、用法、持久化摘要报告和紧凑失败
//!   诊断请求，并把纯规则计算交给 `sxb-application`。
//!
//! 边界与不变量：
//!   不访问 live handle、游戏 API、文件、异常消息或存档。请求和响应只承载值型字段；响应
//!   固定携带全部字段，任一状态、命令枚举、持久化事件或失败类型链不合法时均不返回部分结果。
//!
//! 失败语义：
//!   未知/重复/缺失字段、错误类型、越界版本、未知枚举、空类型链和越界循环起点返回稳定
//!   `INVALID_INPUT` 诊断；语法不支持的命令文本返回 `REJECTED` 和精确错误消息。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

use serde::{Deserialize, Deserializer, Serialize};
use sxb_application::{
    render_compact_failure_diagnostic, render_diagnostic_report, CompactFailureDiagnosticTextV1,
    DiagnosticCommandParseErrorV1, DiagnosticCommandV1, DiagnosticPersistenceStatusV1,
    DiagnosticSaveEventV1, FailureTypeChainV1,
};

const SCHEMA_VERSION: u32 = 1;
const REQUEST_DIAGNOSTIC: &str = "SXB-DIAGNOSTIC-REQUEST";
const VERSION_DIAGNOSTIC: &str = "SXB-DIAGNOSTIC-VERSION";
const COMMAND_DIAGNOSTIC: &str = "SXB-DIAGNOSTIC-COMMAND";
const PERSISTENCE_EVENT_DIAGNOSTIC: &str = "SXB-DIAGNOSTIC-PERSISTENCE-EVENT";
const FAILURE_DIAGNOSTIC: &str = "SXB-DIAGNOSTIC-FAILURE";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-DIAGNOSTIC-SERIALIZE";

#[derive(Deserialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum Request {
    ParseCommand {
        schema_version: u32,
        command_line: String,
    },
    CommandUsage {
        schema_version: u32,
    },
    RenderReport {
        schema_version: u32,
        command: String,
        #[serde(default)]
        persistence: RequiredNullable<PersistenceRequest>,
    },
    FormatFailure {
        schema_version: u32,
        #[serde(default)]
        code: RequiredNullable<String>,
        #[serde(default)]
        context: RequiredNullable<String>,
        #[serde(default)]
        failure: RequiredNullable<FailureChainRequest>,
    },
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PersistenceRequest {
    bound: bool,
    write_allowed: bool,
    save_event: String,
    #[serde(default)]
    diagnostic_code: RequiredNullable<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FailureChainRequest {
    types: Vec<String>,
    #[serde(default)]
    cycle_start: RequiredNullable<usize>,
}

#[derive(Default)]
enum RequiredNullable<T> {
    #[default]
    Missing,
    Present(Option<T>),
}

impl<T> RequiredNullable<T> {
    fn into_value(self) -> Option<Option<T>> {
        match self {
            Self::Missing => None,
            Self::Present(value) => Some(value),
        }
    }
}

impl<'de, T: Deserialize<'de>> Deserialize<'de> for RequiredNullable<T> {
    fn deserialize<D: Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        Option::<T>::deserialize(deserializer).map(Self::Present)
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    command: Option<&'static str>,
    text: Option<String>,
    fingerprint: Option<String>,
    diagnostic_code: Option<&'static str>,
    error_message: Option<String>,
}

impl Response {
    fn resolved_command(command: DiagnosticCommandV1) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "RESOLVED",
            command: Some(command.wire_name()),
            text: None,
            fingerprint: None,
            diagnostic_code: None,
            error_message: None,
        }
    }

    fn resolved_text(text: String) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "RESOLVED",
            command: None,
            text: Some(text),
            fingerprint: None,
            diagnostic_code: None,
            error_message: None,
        }
    }

    fn resolved_failure(result: CompactFailureDiagnosticTextV1) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "RESOLVED",
            command: None,
            text: Some(result.text),
            fingerprint: Some(result.fingerprint),
            diagnostic_code: None,
            error_message: None,
        }
    }

    fn rejected(error: DiagnosticCommandParseErrorV1, command_line: &str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "REJECTED",
            command: None,
            text: None,
            fingerprint: None,
            diagnostic_code: Some(error.diagnostic_code()),
            error_message: Some(error.message(command_line)),
        }
    }

    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            command: None,
            text: None,
            fingerprint: None,
            diagnostic_code: Some(diagnostic_code),
            error_message: None,
        }
    }
}

fn resolve_typed(request: Request) -> Response {
    let serialize = |value: Response| value;
    serialize(resolve_request(request))
}

#[cfg(test)]
pub(crate) fn resolve_json(source: &str) -> String {
    let request: Request = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(REQUEST_DIAGNOSTIC)),
    };
    serialize(resolve_request(request))
}

fn resolve_request(request: Request) -> Response {
    match request {
        Request::ParseCommand {
            schema_version,
            command_line,
        } => {
            if schema_version != SCHEMA_VERSION {
                return Response::invalid(VERSION_DIAGNOSTIC);
            }
            match DiagnosticCommandV1::parse(&command_line) {
                Ok(command) => Response::resolved_command(command),
                Err(error) => Response::rejected(error, &command_line),
            }
        }
        Request::CommandUsage { schema_version } => {
            if schema_version != SCHEMA_VERSION {
                return Response::invalid(VERSION_DIAGNOSTIC);
            }
            Response::resolved_text(DiagnosticCommandV1::usage().to_owned())
        }
        Request::RenderReport {
            schema_version,
            command,
            persistence,
        } => {
            if schema_version != SCHEMA_VERSION {
                return Response::invalid(VERSION_DIAGNOSTIC);
            }
            let Some(command) = DiagnosticCommandV1::from_wire_name(&command) else {
                return Response::invalid(COMMAND_DIAGNOSTIC);
            };
            let Some(persistence) = persistence.into_value() else {
                return Response::invalid(REQUEST_DIAGNOSTIC);
            };
            match persistence {
                None => Response::resolved_text(render_diagnostic_report(command, None)),
                Some(value) => {
                    let Some(save_event) = DiagnosticSaveEventV1::from_wire_name(&value.save_event)
                    else {
                        return Response::invalid(PERSISTENCE_EVENT_DIAGNOSTIC);
                    };
                    let Some(diagnostic_code) = value.diagnostic_code.into_value() else {
                        return Response::invalid(REQUEST_DIAGNOSTIC);
                    };
                    let status = DiagnosticPersistenceStatusV1 {
                        bound: value.bound,
                        write_allowed: value.write_allowed,
                        save_event,
                        diagnostic_code: diagnostic_code.as_deref(),
                    };
                    Response::resolved_text(render_diagnostic_report(command, Some(&status)))
                }
            }
        }
        Request::FormatFailure {
            schema_version,
            code,
            context,
            failure,
        } => {
            if schema_version != SCHEMA_VERSION {
                return Response::invalid(VERSION_DIAGNOSTIC);
            }
            let Some(code) = code.into_value() else {
                return Response::invalid(REQUEST_DIAGNOSTIC);
            };
            let Some(context) = context.into_value() else {
                return Response::invalid(REQUEST_DIAGNOSTIC);
            };
            let Some(failure) = failure.into_value() else {
                return Response::invalid(REQUEST_DIAGNOSTIC);
            };
            let result = match failure {
                None => {
                    render_compact_failure_diagnostic(code.as_deref(), context.as_deref(), None)
                }
                Some(chain) => {
                    let Some(cycle_start) = chain.cycle_start.into_value() else {
                        return Response::invalid(REQUEST_DIAGNOSTIC);
                    };
                    let input = FailureTypeChainV1 {
                        types: &chain.types,
                        cycle_start,
                    };
                    render_compact_failure_diagnostic(
                        code.as_deref(),
                        context.as_deref(),
                        Some(&input),
                    )
                }
            };
            match result {
                Ok(result) => Response::resolved_failure(result),
                Err(_) => Response::invalid(FAILURE_DIAGNOSTIC),
            }
        }
    }
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    match serde_json::to_string(&response) {
        Ok(output) => output,
        Err(_) => format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"command\":null,\"text\":null,\"fingerprint\":null,\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\",\"errorMessage\":null}}"
        ),
    }
}

// @sxb-wire-bindings-begin live_runtime_diagnostic_report.rs
#[path = "wire_generated/live_runtime_diagnostic_report.rs"]
mod _sxb_wire_generated_live_runtime_diagnostic_report;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_diagnostic_report::*;
// @sxb-wire-bindings-end live_runtime_diagnostic_report.rs

#[cfg(test)]
mod tests {
    use super::{resolve_json, REQUEST_DIAGNOSTIC, VERSION_DIAGNOSTIC};
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("response JSON")
    }

    #[test]
    fn command_parse_and_usage_match_frozen_wire_contract() {
        let parsed = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"PARSE_COMMAND","commandLine":" SXB DUMP "}"#,
        ));
        assert_eq!(parsed["status"], "RESOLVED");
        assert_eq!(parsed["command"], "DUMP");
        assert!(parsed["text"].is_null());
        assert!(parsed["fingerprint"].is_null());

        let rejected = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"PARSE_COMMAND","commandLine":"sxb check extra"}"#,
        ));
        assert_eq!(rejected["status"], "REJECTED");
        assert_eq!(rejected["diagnosticCode"], "SXB-DIAGNOSTIC-COMMAND");
        assert_eq!(
            rejected["errorMessage"],
            "unsupported sxb diagnostic command: sxb check extra"
        );
        assert!(rejected["command"].is_null());

        let usage = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"COMMAND_USAGE"}"#,
        ));
        assert_eq!(usage["status"], "RESOLVED");
        assert_eq!(
            usage["text"],
            "sxb check | sxb dump | sxb recover inspect | sxb recover export | sxb help"
        );
    }

    #[test]
    fn report_rendering_is_delegated_with_all_persistence_states() {
        let active = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"RENDER_REPORT","command":"DUMP","persistence":{"bound":true,"writeAllowed":true,"saveEvent":"NOT_OBSERVED","diagnosticCode":null}}"#,
        ));
        assert_eq!(active["status"], "RESOLVED");
        assert_eq!(
            active["text"],
            concat!(
                "schema_version=1\n",
                "command=dump\n",
                "persistence_status=ACTIVE\n",
                "persistence_bound=true\n",
                "persistence_write_allowed=true\n",
                "persistence_save_event=NOT_OBSERVED\n",
                "persistence_diagnostic=\n"
            )
        );

        let unavailable = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"RENDER_REPORT","command":"CHECK","persistence":null}"#,
        ));
        assert_eq!(unavailable["status"], "RESOLVED");
        assert_eq!(
            unavailable["text"],
            "schema_version=1\ncommand=check\npersistence_status=UNAVAILABLE\n"
        );

        let failed = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"RENDER_REPORT","command":"RECOVER_EXPORT","persistence":{"bound":false,"writeAllowed":false,"saveEvent":"SAVE_FAILED","diagnosticCode":"SXB-SAVE-MAP-ACCESS"}}"#,
        ));
        assert_eq!(
            failed["text"],
            concat!(
                "schema_version=1\n",
                "command=recover-export\n",
                "persistence_status=UNAVAILABLE\n",
                "persistence_bound=false\n",
                "persistence_write_allowed=false\n",
                "persistence_save_event=SAVE_FAILED\n",
                "persistence_diagnostic=SXB-SAVE-MAP-ACCESS\n"
            )
        );
    }

    #[test]
    fn compact_failure_returns_text_and_fingerprint_together() {
        let formatted = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"FORMAT_FAILURE","code":"sxb save runtime","context":"before save","failure":{"types":["java.lang.IllegalStateException","java.lang.SecurityException"],"cycleStart":null}}"#,
        ));
        assert_eq!(formatted["status"], "RESOLVED");
        assert_eq!(
            formatted["text"],
            "SXB1|E=SXB-SAVE-RUNTIME|C=BEFORE-SAVE|X=ISE>SE|D=1"
        );
        assert_eq!(formatted["fingerprint"], "b4e91fd0");
        assert!(formatted["command"].is_null());

        let null_failure = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"FORMAT_FAILURE","code":null,"context":"","failure":null}"#,
        ));
        assert_eq!(null_failure["text"], "SXB1|E=SXB-UNKNOWN|C=na|X=0");
        assert_eq!(null_failure["fingerprint"], "a1b09bef");
    }

    #[test]
    fn malformed_or_noncanonical_requests_fail_closed_without_partial_output() {
        let invalid_json = parse(&resolve_json("{"));
        assert_eq!(invalid_json["status"], "INVALID_INPUT");
        assert_eq!(invalid_json["diagnosticCode"], REQUEST_DIAGNOSTIC);

        let unknown_operation = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"UNKNOWN"}"#,
        ));
        assert_eq!(unknown_operation["status"], "INVALID_INPUT");
        assert_eq!(unknown_operation["diagnosticCode"], REQUEST_DIAGNOSTIC);

        let wrong_version = parse(&resolve_json(
            r#"{"schemaVersion":2,"operation":"COMMAND_USAGE"}"#,
        ));
        assert_eq!(wrong_version["diagnosticCode"], VERSION_DIAGNOSTIC);

        for request in [
            r#"{"operation":"COMMAND_USAGE"}"#,
            r#"{"schemaVersion":"1","operation":"COMMAND_USAGE"}"#,
            r#"{"schemaVersion":1,"operation":"COMMAND_USAGE","extra":true}"#,
            r#"{"schemaVersion":1,"operation":"PARSE_COMMAND"}"#,
            r#"{"schemaVersion":1,"operation":"RENDER_REPORT","command":"DUMP"}"#,
            r#"{"schemaVersion":1,"operation":"FORMAT_FAILURE","context":null,"failure":null}"#,
            r#"{"schemaVersion":1,"operation":"COMMAND_USAGE","operation":"COMMAND_USAGE"}"#,
        ] {
            let response = parse(&resolve_json(request));
            assert_eq!(response["status"], "INVALID_INPUT", "{request}");
            assert_eq!(response["diagnosticCode"], REQUEST_DIAGNOSTIC, "{request}");
            assert!(response["text"].is_null(), "{request}");
        }

        let unknown_command = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"RENDER_REPORT","command":"REPAIR","persistence":null}"#,
        ));
        assert_eq!(unknown_command["diagnosticCode"], "SXB-DIAGNOSTIC-COMMAND");

        let missing_persistence_field = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"RENDER_REPORT","command":"CHECK","persistence":{"bound":true,"writeAllowed":true,"saveEvent":"NOT_OBSERVED"}}"#,
        ));
        assert_eq!(
            missing_persistence_field["diagnosticCode"],
            REQUEST_DIAGNOSTIC
        );

        let unknown_event = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"RENDER_REPORT","command":"CHECK","persistence":{"bound":true,"writeAllowed":true,"saveEvent":"FUTURE","diagnosticCode":null}}"#,
        ));
        assert_eq!(
            unknown_event["diagnosticCode"],
            "SXB-DIAGNOSTIC-PERSISTENCE-EVENT"
        );

        let empty_types = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"FORMAT_FAILURE","code":null,"context":null,"failure":{"types":[],"cycleStart":null}}"#,
        ));
        assert_eq!(empty_types["diagnosticCode"], "SXB-DIAGNOSTIC-FAILURE");
        assert!(empty_types["text"].is_null());

        let invalid_cycle = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"FORMAT_FAILURE","code":null,"context":null,"failure":{"types":["java.lang.RuntimeException"],"cycleStart":1}}"#,
        ));
        assert_eq!(invalid_cycle["diagnosticCode"], "SXB-DIAGNOSTIC-FAILURE");
        assert!(invalid_cycle["fingerprint"].is_null());

        let negative_cycle = parse(&resolve_json(
            r#"{"schemaVersion":1,"operation":"FORMAT_FAILURE","code":null,"context":null,"failure":{"types":["java.lang.RuntimeException"],"cycleStart":-1}}"#,
        ));
        assert_eq!(negative_cycle["diagnosticCode"], REQUEST_DIAGNOSTIC);
    }
}
