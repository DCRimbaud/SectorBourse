//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_operation_context.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   严格解析请求对象顶层的 `operationContext` 与可选 `diagnosticSessionHandleId`，校验操作
//!   上下文派生关系，只移除这两个协议字段并把剩余载荷交给既有操作解析器。
//! 边界与不变量：
//!   不读取游戏、handle、报价、账户或持久化；旧无上下文字段保持原请求字节兼容，诊断句柄只
//!   作为可选正整数提取且不进入业务 JSON。
//! 失败语义：
//!   重复、未知、缺失、旧版本、零句柄或尝试身份不匹配时 fail-closed，不发布请求。
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

#[cfg(test)]
use serde::de::{DeserializeSeed, MapAccess, Visitor};
#[cfg(test)]
use serde::{Deserialize, Deserializer};
#[cfg(test)]
use serde_json::value::RawValue;
#[cfg(test)]
use std::borrow::Cow;
use std::cell::RefCell;
#[cfg(test)]
use std::collections::HashSet;
use std::fmt;
use sxb_operation_context::{AttemptId, IncidentId, OperationContextV1, OperationId, Origin};
use sxb_protocol::generated::sxb::protocol as wire;

pub(crate) const OPERATION_CONTEXT_SCHEMA_VERSION: u32 = 1;
pub(crate) const REQUEST_DIAGNOSTIC: &str = "SXB-LIVE-OPERATION-CONTEXT-REQUEST";
pub(crate) const VERSION_DIAGNOSTIC: &str = "SXB-LIVE-OPERATION-CONTEXT-VERSION";
pub(crate) const ATTEMPT_DIAGNOSTIC: &str = "SXB-LIVE-OPERATION-CONTEXT-ATTEMPT";

#[cfg(test)]
const CONTEXT_MARKER: &str = "\"operationContext\"";
#[cfg(test)]
const DIAGNOSTICS_HANDLE_MARKER: &str = "\"diagnosticSessionHandleId\"";
const REQUEST_INCIDENT_CODE: &str = "SXB-LIVE-REQUEST";

thread_local! {
    static ACTIVE_CONTEXTS: RefCell<Vec<OperationIdentity>> = const { RefCell::new(Vec::new()) };
}

/// 已校验的请求身份，不包含由响应结果派生的 incidentId。
#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct OperationIdentity {
    origin: Origin,
    operation_id: OperationId,
    attempt_number: u32,
    attempt_id: AttemptId,
}

impl OperationIdentity {
    pub(crate) fn from_parts(
        origin: Origin,
        operation_id: &str,
        attempt_number: u32,
    ) -> Result<Self, OperationContextRequestError> {
        let operation_id = OperationId::parse(operation_id).map_err(|_| {
            OperationContextRequestError::new(REQUEST_DIAGNOSTIC, "operationId is invalid")
        })?;
        if attempt_number == 0 {
            return Err(OperationContextRequestError::new(
                ATTEMPT_DIAGNOSTIC,
                "attemptNumber must be positive",
            ));
        }
        let incident =
            IncidentId::derive_v1(&operation_id, REQUEST_INCIDENT_CODE).map_err(|_| {
                OperationContextRequestError::new(REQUEST_DIAGNOSTIC, "identity is invalid")
            })?;
        let context =
            OperationContextV1::for_attempt(operation_id.clone(), origin, incident, attempt_number)
                .map_err(|_| {
                    OperationContextRequestError::new(ATTEMPT_DIAGNOSTIC, "attempt is invalid")
                })?;
        Ok(Self {
            origin,
            operation_id,
            attempt_number,
            attempt_id: context.attempt_id().clone(),
        })
    }

    pub(crate) fn from_wire(
        source: &wire::OperationContextV1T,
    ) -> Result<Self, OperationContextRequestError> {
        if source.schema_version != OPERATION_CONTEXT_SCHEMA_VERSION {
            return Err(OperationContextRequestError::new(
                VERSION_DIAGNOSTIC,
                "operationContext schemaVersion is unsupported",
            ));
        }
        let origin_name = source.origin.variant_name().ok_or_else(|| {
            OperationContextRequestError::new(
                REQUEST_DIAGNOSTIC,
                "operationContext origin is invalid",
            )
        })?;
        let origin = Origin::parse(origin_name).map_err(|_| {
            OperationContextRequestError::new(
                REQUEST_DIAGNOSTIC,
                "operationContext origin is invalid",
            )
        })?;
        let operation_id = source.operation_id.as_deref().ok_or_else(|| {
            OperationContextRequestError::new(
                REQUEST_DIAGNOSTIC,
                "operationContext operationId is missing",
            )
        })?;
        let attempt_id = source.attempt_id.as_deref().ok_or_else(|| {
            OperationContextRequestError::new(
                REQUEST_DIAGNOSTIC,
                "operationContext attemptId is missing",
            )
        })?;
        let attempt_id = AttemptId::parse(attempt_id).map_err(|_| {
            OperationContextRequestError::new(
                REQUEST_DIAGNOSTIC,
                "operationContext attemptId is invalid",
            )
        })?;
        let identity = Self::from_parts(origin, operation_id, source.attempt_number)?;
        if identity.attempt_id != attempt_id {
            return Err(OperationContextRequestError::new(
                ATTEMPT_DIAGNOSTIC,
                "operationContext attemptId does not match operationId and attemptNumber",
            ));
        }
        Ok(identity)
    }

    pub(crate) fn operation_id(&self) -> &OperationId {
        &self.operation_id
    }

    pub(crate) fn response_view(&self, result_code: &str) -> OperationContextView {
        let incident_id = IncidentId::derive_v1(&self.operation_id, result_code)
            .map(|value| value.into_string())
            .unwrap_or_default();
        OperationContextView {
            schema_version: OPERATION_CONTEXT_SCHEMA_VERSION,
            origin: self.origin.as_str(),
            operation_id: self.operation_id.as_str().to_owned(),
            attempt_number: self.attempt_number,
            attempt_id: self.attempt_id.as_str().to_owned(),
            incident_id,
        }
    }
}

pub(crate) fn operation_context_view_to_wire(
    source: &OperationContextView,
) -> wire::OperationContextV1T {
    let mut output = wire::OperationContextV1T::default();
    output.schema_version = source.schema_version;
    output.origin = wire::OperationOrigin::ENUM_VALUES
        .iter()
        .copied()
        .find(|value| value.variant_name() == Some(source.origin))
        .unwrap_or(wire::OperationOrigin::UNSPECIFIED);
    output.operation_id = Some(source.operation_id.clone());
    output.attempt_number = source.attempt_number;
    output.attempt_id = Some(source.attempt_id.clone());
    output.incident_id = Some(source.incident_id.clone());
    output
}

/// 响应与后续边界记录共享的完整上下文视图。
#[derive(Clone, Debug, Eq, PartialEq, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct OperationContextView {
    pub(crate) schema_version: u32,
    pub(crate) origin: &'static str,
    pub(crate) operation_id: String,
    pub(crate) attempt_number: u32,
    pub(crate) attempt_id: String,
    pub(crate) incident_id: String,
}

/// 请求解析结果；`context` 为空表示旧客户端兼容请求，`payload` 保持原请求内容。
#[derive(Debug)]
#[cfg(test)]
pub(crate) struct ExtractedOperationRequest<'a> {
    pub(crate) context: Option<OperationIdentity>,
    pub(crate) diagnostics_handle_id: Option<u64>,
    pub(crate) payload: Cow<'a, str>,
}

/// 请求上下文协议失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct OperationContextRequestError {
    pub(crate) diagnostic_code: &'static str,
    pub(crate) detail: &'static str,
}

impl OperationContextRequestError {
    const fn new(diagnostic_code: &'static str, detail: &'static str) -> Self {
        Self {
            diagnostic_code,
            detail,
        }
    }
}

impl fmt::Display for OperationContextRequestError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str(self.detail)
    }
}

/// 活跃请求上下文守卫；析构时恢复调用前线程状态。
pub(crate) struct ActiveOperationContextGuard {
    entered: bool,
}

impl Drop for ActiveOperationContextGuard {
    fn drop(&mut self) {
        if self.entered {
            ACTIVE_CONTEXTS.with(|contexts| {
                contexts.borrow_mut().pop();
            });
        }
    }
}

pub(crate) fn enter(context: OperationIdentity) -> ActiveOperationContextGuard {
    ACTIVE_CONTEXTS.with(|contexts| contexts.borrow_mut().push(context));
    ActiveOperationContextGuard { entered: true }
}

pub(crate) fn current_identity() -> Option<OperationIdentity> {
    ACTIVE_CONTEXTS.with(|contexts| contexts.borrow().last().cloned())
}

pub(crate) fn current_operation_id() -> Option<String> {
    current_identity().map(|context| context.operation_id().as_str().to_owned())
}

pub(crate) fn current_response_view(result_code: &str) -> Option<OperationContextView> {
    current_identity().map(|context| context.response_view(result_code))
}

/// 解析并从顶层对象移除 `operationContext`，其余字段按原始 JSON 值保留。
#[cfg(test)]
pub(crate) fn extract_request<'a>(
    source: &'a str,
) -> Result<ExtractedOperationRequest<'a>, OperationContextRequestError> {
    if !source.trim_start().starts_with('{')
        || (!source.contains(CONTEXT_MARKER) && !source.contains(DIAGNOSTICS_HANDLE_MARKER))
    {
        return Ok(ExtractedOperationRequest {
            context: None,
            diagnostics_handle_id: None,
            payload: Cow::Borrowed(source),
        });
    }
    let members = parse_top_level_object(source).map_err(|_| {
        OperationContextRequestError::new(REQUEST_DIAGNOSTIC, "invalid request JSON")
    })?;
    if members.duplicate {
        return Err(OperationContextRequestError::new(
            REQUEST_DIAGNOSTIC,
            "duplicate top-level request field",
        ));
    }
    let diagnostics_handle_id = members
        .diagnostics_handle_id
        .map(|raw| {
            let value: u64 = serde_json::from_str(raw.get()).map_err(|_| {
                OperationContextRequestError::new(
                    REQUEST_DIAGNOSTIC,
                    "diagnosticSessionHandleId is invalid",
                )
            })?;
            if value == 0 {
                return Err(OperationContextRequestError::new(
                    REQUEST_DIAGNOSTIC,
                    "diagnosticSessionHandleId must be positive",
                ));
            }
            Ok(value)
        })
        .transpose()?;
    let Some(raw_context) = members.context else {
        return Ok(ExtractedOperationRequest {
            context: None,
            diagnostics_handle_id,
            payload: if diagnostics_handle_id.is_some() {
                Cow::Owned(reconstruct_payload(&members.retained))
            } else {
                Cow::Borrowed(source)
            },
        });
    };
    let wire: WireOperationContextV1 = serde_json::from_str(raw_context.get()).map_err(|_| {
        OperationContextRequestError::new(REQUEST_DIAGNOSTIC, "operationContext shape is invalid")
    })?;
    let identity = validate(wire)?;
    let payload = Cow::Owned(reconstruct_payload(&members.retained));
    Ok(ExtractedOperationRequest {
        context: Some(identity),
        diagnostics_handle_id,
        payload,
    })
}

#[cfg(test)]
#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct WireOperationContextV1 {
    schema_version: u32,
    origin: String,
    operation_id: String,
    attempt_number: u32,
    attempt_id: String,
}

#[cfg(test)]
fn validate(
    wire: WireOperationContextV1,
) -> Result<OperationIdentity, OperationContextRequestError> {
    if wire.schema_version != OPERATION_CONTEXT_SCHEMA_VERSION {
        return Err(OperationContextRequestError::new(
            VERSION_DIAGNOSTIC,
            "operationContext schemaVersion is unsupported",
        ));
    }
    if wire.attempt_number == 0 {
        return Err(OperationContextRequestError::new(
            ATTEMPT_DIAGNOSTIC,
            "operationContext attemptNumber must be positive",
        ));
    }
    let origin = Origin::parse(&wire.origin).map_err(|_| {
        OperationContextRequestError::new(REQUEST_DIAGNOSTIC, "operationContext origin is invalid")
    })?;
    let attempt_id = AttemptId::parse(&wire.attempt_id).map_err(|_| {
        OperationContextRequestError::new(
            REQUEST_DIAGNOSTIC,
            "operationContext attemptId is invalid",
        )
    })?;
    let identity = OperationIdentity::from_parts(origin, &wire.operation_id, wire.attempt_number)?;
    if identity.attempt_id != attempt_id {
        return Err(OperationContextRequestError::new(
            ATTEMPT_DIAGNOSTIC,
            "operationContext attemptId does not match operationId and attemptNumber",
        ));
    }
    Ok(identity)
}

#[cfg(test)]
struct ParsedMembers {
    retained: Vec<(String, Box<RawValue>)>,
    context: Option<Box<RawValue>>,
    diagnostics_handle_id: Option<Box<RawValue>>,
    duplicate: bool,
}

#[cfg(test)]
fn parse_top_level_object(source: &str) -> Result<ParsedMembers, serde_json::Error> {
    let mut deserializer = serde_json::Deserializer::from_str(source);
    let parsed = TopLevelSeed.deserialize(&mut deserializer)?;
    deserializer.end()?;
    Ok(parsed)
}

#[cfg(test)]
struct TopLevelSeed;

#[cfg(test)]
impl<'de> DeserializeSeed<'de> for TopLevelSeed {
    type Value = ParsedMembers;

    fn deserialize<D>(self, deserializer: D) -> Result<Self::Value, D::Error>
    where
        D: Deserializer<'de>,
    {
        deserializer.deserialize_map(TopLevelVisitor)
    }
}

#[cfg(test)]
struct TopLevelVisitor;

#[cfg(test)]
impl<'de> Visitor<'de> for TopLevelVisitor {
    type Value = ParsedMembers;

    fn expecting(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str("a JSON request object")
    }

    fn visit_map<A>(self, mut map: A) -> Result<Self::Value, A::Error>
    where
        A: MapAccess<'de>,
    {
        let mut seen = HashSet::new();
        let mut duplicate = false;
        let mut retained = Vec::new();
        let mut context = None;
        let mut diagnostics_handle_id = None;
        while let Some(key) = map.next_key::<String>()? {
            let value = map.next_value::<Box<RawValue>>()?;
            if !seen.insert(key.clone()) {
                duplicate = true;
            }
            if key == "operationContext" {
                if context.is_some() {
                    duplicate = true;
                } else {
                    context = Some(value);
                }
            } else if key == "diagnosticSessionHandleId" {
                if diagnostics_handle_id.is_some() {
                    duplicate = true;
                } else {
                    diagnostics_handle_id = Some(value);
                }
            } else {
                retained.push((key, value));
            }
        }
        Ok(ParsedMembers {
            retained,
            context,
            diagnostics_handle_id,
            duplicate,
        })
    }
}

#[cfg(test)]
fn reconstruct_payload(members: &[(String, Box<RawValue>)]) -> String {
    if members.is_empty() {
        return "{}".to_owned();
    }
    let mut output = String::from("{");
    for (index, (key, value)) in members.iter().enumerate() {
        if index > 0 {
            output.push(',');
        }
        if let Ok(encoded_key) = serde_json::to_string(key) {
            output.push_str(&encoded_key);
        }
        output.push(':');
        output.push_str(value.get());
    }
    output.push('}');
    output
}

// @sxb-wire-bindings-begin live_runtime_operation_context.rs
#[path = "wire_generated/live_runtime_operation_context.rs"]
mod _sxb_wire_generated_live_runtime_operation_context;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_operation_context::*;
// @sxb-wire-bindings-end live_runtime_operation_context.rs

#[cfg(test)]
mod tests {
    use super::*;
    use sxb_operation_context::OperationContextV1;

    fn identity(attempt: u32) -> OperationIdentity {
        let operation =
            OperationId::derive_v1(Origin::UiClick, "campaign-7/order-submit/42").unwrap();
        let attempt_id = AttemptId::derive_v1(&operation, attempt).unwrap();
        OperationIdentity {
            origin: Origin::UiClick,
            operation_id: operation,
            attempt_number: attempt,
            attempt_id,
        }
    }

    fn wire(context: &OperationIdentity) -> String {
        format!(
            "{{\"schemaVersion\":1,\"origin\":\"{}\",\"operationId\":\"{}\",\"attemptNumber\":{},\"attemptId\":\"{}\"}}",
            context.origin.as_str(),
            context.operation_id.as_str(),
            context.attempt_number,
            context.attempt_id.as_str()
        )
    }

    #[test]
    fn strips_valid_context_and_preserves_payload_bytes() {
        let context = identity(2);
        let source = format!(
            "{{\"accountId\":\"acct-a\",\"operationContext\":{},\"nested\":{{\"x\":1}}}}",
            wire(&context)
        );
        let parsed = extract_request(&source).unwrap();
        assert_eq!(Some(context), parsed.context);
        assert_eq!(
            "{\"accountId\":\"acct-a\",\"nested\":{\"x\":1}}",
            parsed.payload.as_ref()
        );
        let guard = enter(parsed.context.unwrap());
        let view = current_response_view("SXB-LIVE-REQUEST").unwrap();
        assert_eq!(2, view.attempt_number);
        assert_eq!(
            "sxb-op-v1-3cef4a10f15dbbd1f32c87bc740833d501271c8222a4048ad813d21ce3c6365d",
            view.operation_id
        );
        drop(guard);
        assert!(current_identity().is_none());
    }

    #[test]
    fn legacy_and_context_free_nested_objects_keep_original_request() {
        let source = "{\"operationContext\":null,\"x\":1}";
        assert_eq!(
            REQUEST_DIAGNOSTIC,
            extract_request(source).unwrap_err().diagnostic_code
        );
        let nested = "{\"payload\":{\"operationContext\":null},\"x\":1}";
        let parsed = extract_request(nested).unwrap();
        assert!(parsed.context.is_none());
        assert_eq!(nested, parsed.payload.as_ref());
        let legacy = "{\"x\":1}";
        assert_eq!(legacy, extract_request(legacy).unwrap().payload.as_ref());
    }

    #[test]
    fn rejects_duplicate_unknown_old_version_and_bad_attempt() {
        let context = identity(1);
        let duplicate = format!(
            "{{\"x\":1,\"operationContext\":{},\"operationContext\":{}}}",
            wire(&context),
            wire(&context)
        );
        assert_eq!(
            REQUEST_DIAGNOSTIC,
            extract_request(&duplicate).unwrap_err().diagnostic_code
        );
        let unknown = format!(
            "{{\"x\":1,\"operationContext\":{{\"schemaVersion\":1,\"origin\":\"UI_CLICK\",\"operationId\":\"{}\",\"attemptNumber\":1,\"attemptId\":\"{}\",\"extra\":true}}}}",
            context.operation_id.as_str(),
            context.attempt_id.as_str()
        );
        assert_eq!(
            REQUEST_DIAGNOSTIC,
            extract_request(&unknown).unwrap_err().diagnostic_code
        );
        let old_version = format!(
            "{{\"operationContext\":{}}}",
            wire(&context).replace("\"schemaVersion\":1", "\"schemaVersion\":2")
        );
        assert_eq!(
            VERSION_DIAGNOSTIC,
            extract_request(&old_version).unwrap_err().diagnostic_code
        );
        let wrong_attempt = format!(
            "{{\"x\":1,\"operationContext\":{}}}",
            wire(&identity(2)).replace(
                identity(2).attempt_id.as_str(),
                identity(1).attempt_id.as_str()
            )
        );
        assert_eq!(
            ATTEMPT_DIAGNOSTIC,
            extract_request(&wrong_attempt).unwrap_err().diagnostic_code
        );
    }

    #[test]
    fn rejects_every_missing_duplicate_and_wrongly_typed_context_shape() {
        let context = identity(1);
        let valid = wire(&context);
        let operation_id = context.operation_id.as_str();
        let cases = [
            (
                "null",
                "{\"operationContext\":null}".to_owned(),
                REQUEST_DIAGNOSTIC,
            ),
            (
                "array",
                format!("{{\"operationContext\":[{valid}]}}"),
                REQUEST_DIAGNOSTIC,
            ),
            (
                "missing attempt",
                format!(
                    "{{\"operationContext\":{{\"schemaVersion\":1,\"origin\":\"UI_CLICK\",\"operationId\":\"{operation_id}\",\"attemptNumber\":1}}}}"
                ),
                REQUEST_DIAGNOSTIC,
            ),
            (
                "duplicate inner field",
                format!(
                    "{{\"operationContext\":{{\"schemaVersion\":1,\"schemaVersion\":1,\"origin\":\"UI_CLICK\",\"operationId\":\"{operation_id}\",\"attemptNumber\":1,\"attemptId\":\"{}\"}}}}",
                    context.attempt_id.as_str()
                ),
                REQUEST_DIAGNOSTIC,
            ),
            (
                "duplicate top-level field",
                format!("{{\"x\":1,\"x\":2,\"operationContext\":{valid}}}"),
                REQUEST_DIAGNOSTIC,
            ),
            (
                "lowercase origin",
                format!(
                    "{{\"x\":1,\"operationContext\":{}}}",
                    valid.replace("\"UI_CLICK\"", "\"ui_click\"")
                ),
                REQUEST_DIAGNOSTIC,
            ),
            (
                "zero attempt",
                format!(
                    "{{\"x\":1,\"operationContext\":{}}}",
                    valid.replace("\"attemptNumber\":1", "\"attemptNumber\":0")
                ),
                ATTEMPT_DIAGNOSTIC,
            ),
            (
                "malformed attempt id",
                format!(
                    "{{\"x\":1,\"operationContext\":{}}}",
                    valid.replace(context.attempt_id.as_str(), "sxb-attempt-v1-bad")
                ),
                ATTEMPT_DIAGNOSTIC,
            ),
        ];
        for (label, source, diagnostic) in cases {
            assert_eq!(
                diagnostic,
                extract_request(&source).unwrap_err().diagnostic_code,
                "{label}"
            );
        }
    }

    #[test]
    fn operation_context_reuses_library_golden_derivation() {
        let context = identity(2);
        assert_eq!(
            "sxb-op-v1-3cef4a10f15dbbd1f32c87bc740833d501271c8222a4048ad813d21ce3c6365d",
            context.operation_id.as_str()
        );
        assert_eq!(
            "sxb-attempt-v1-2d24374ca158112ec01d87eb6777a884bec731de6d227167217b2e52030e3251",
            context.attempt_id.as_str()
        );
        let incident = IncidentId::derive_v1(&context.operation_id, "SXB-LIVE-REQUEST").unwrap();
        let full = OperationContextV1::for_attempt(
            context.operation_id.clone(),
            context.origin,
            incident,
            2,
        )
        .unwrap();
        assert_eq!(
            "d99b4ed6f4d52c36af82ec0024a22e291401f0d994b3446def95215d09119e50",
            full.canonical_digest_hex().unwrap()
        );
    }

    #[test]
    fn concurrent_thread_contexts_are_isolated() {
        let first = identity(1);
        let second = OperationIdentity {
            operation_id: OperationId::derive_v1(Origin::Tick, "tick/1").unwrap(),
            attempt_id: AttemptId::derive_v1(
                &OperationId::derive_v1(Origin::Tick, "tick/1").unwrap(),
                1,
            )
            .unwrap(),
            origin: Origin::Tick,
            attempt_number: 1,
        };
        let expected_first = first.operation_id().as_str().to_owned();
        let expected_second = second.operation_id().as_str().to_owned();
        let worker_first = std::thread::spawn(move || {
            let _guard = enter(first);
            current_operation_id().unwrap()
        });
        let worker_second = std::thread::spawn(move || {
            let _guard = enter(second);
            current_operation_id().unwrap()
        });
        assert_eq!(expected_first, worker_first.join().unwrap());
        assert_eq!(expected_second, worker_second.join().unwrap());
    }
}
