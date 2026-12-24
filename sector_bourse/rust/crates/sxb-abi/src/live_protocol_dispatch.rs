//! 生产 typed FlatBuffers 操作分派。
//!
//! 本模块只读取生成的操作 union，不解释 JSON 或字符串键业务树。

use sxb_protocol::generated::sxb::protocol as wire;
use sxb_protocol::{
    OperationRequestHighT, OperationRequestLowT, OperationResultHighT, OperationResultLowT,
};

use crate::live_runtime_handle::{typed_error_contract, Observation};
use crate::live_runtime_operation_context::{
    current_response_view, enter, operation_context_view_to_wire, OperationIdentity,
};

#[path = "live_protocol_typed_arms.rs"]
mod typed_arms;

pub(crate) struct TypedSuccess {
    pub(crate) status: wire::LiveStatus,
    pub(crate) diagnostic_code: Option<String>,
    pub(crate) diagnostic: Option<String>,
    pub(crate) handle_id: Option<u64>,
    pub(crate) observation: Option<wire::ObservationV1T>,
    pub(crate) result: OperationResultLowT,
    pub(crate) high_result: OperationResultHighT,
}

pub(crate) struct LiveDispatchFailure {
    pub(crate) code: &'static str,
    pub(crate) detail: Option<String>,
    pub(crate) handle_id: Option<u64>,
    pub(crate) observation: Option<Box<Observation>>,
}

impl LiveDispatchFailure {
    pub(crate) fn request(detail: impl Into<String>) -> Self {
        Self {
            code: "SXB-LIVE-REQUEST",
            detail: Some(detail.into()),
            handle_id: None,
            observation: None,
        }
    }

    pub(crate) fn from_live_failure(
        handle_id: u64,
        failure: crate::live_runtime_handle::LiveFailure,
    ) -> Self {
        let (code, detail, mut observation) = failure.into_parts();
        if observation.is_none() && handle_id != 0 {
            observation = super::run_handle(handle_id, |entry| entry.observation()).ok();
        }
        Self {
            code,
            detail,
            handle_id: (handle_id != 0).then_some(handle_id),
            observation: observation.map(Box::new),
        }
    }
}

pub(crate) fn wire_observation(observation: &Observation) -> wire::ObservationV1T {
    let mut output = wire::ObservationV1T::default();
    output.sequence = observation.sequence;
    output.generation = Some(observation.generation.clone());
    output.day_id = observation.day_id;
    output.tick = observation.tick;
    output.ledger_tick = observation.ledger_tick;
    output.state_hash = Some(observation.state_hash.clone());
    output
}

pub(crate) fn status_from_name(name: &str) -> Result<wire::LiveStatus, String> {
    wire::LiveStatus::ENUM_VALUES
        .iter()
        .copied()
        .find(|candidate| candidate.variant_name() == Some(name))
        .ok_or_else(|| format!("unknown live status {name}"))
}

fn severity(name: &str) -> wire::ErrorSeverity {
    match name {
        "ERROR" => wire::ErrorSeverity::ERROR,
        "CRITICAL" => wire::ErrorSeverity::CRITICAL,
        _ => wire::ErrorSeverity::UNSPECIFIED,
    }
}

fn recoverability(name: &str) -> wire::ErrorRecoverability {
    match name {
        "RECOVERABLE" => wire::ErrorRecoverability::RECOVERABLE,
        "RECOVERY_REQUIRED" => wire::ErrorRecoverability::RECOVERY_REQUIRED,
        "FATAL" => wire::ErrorRecoverability::FATAL,
        _ => wire::ErrorRecoverability::UNSPECIFIED,
    }
}

fn response_context(code: &str) -> Option<Box<wire::OperationContextV1T>> {
    current_response_view(code).map(|view| Box::new(operation_context_view_to_wire(&view)))
}

fn failure(
    operation: u16,
    code: &'static str,
    detail: Option<String>,
    handle_id: Option<u64>,
    observation: Option<&Observation>,
) -> wire::ResponseEnvelopeV1T {
    let (severity_name, recoverability_name, retryable, player_key, reason, operation_id) =
        typed_error_contract(code);
    let mut response = wire::ResponseEnvelopeV1T::default();
    response.operation = wire::LiveOperation(operation);
    response.status = wire::LiveStatus::ERROR;
    response.diagnostic_code = Some(code.to_owned());
    response.diagnostic = detail;
    if let Some(handle_id) = handle_id {
        response.has_handle_id = true;
        response.handle_id = handle_id;
    }
    if let Some(observation) = observation {
        response.observation = Some(Box::new(wire_observation(observation)));
    }
    let mut contract = wire::ErrorContractV1T::default();
    contract.severity = severity(severity_name);
    contract.recoverability = recoverability(recoverability_name);
    contract.retryable = retryable;
    contract.player_message_key = Some(player_key.to_owned());
    contract.operation_id = Some(operation_id);
    contract.domain_reason_code = reason.map(str::to_owned);
    response.error_contract = Some(Box::new(contract));
    response.operation_context = response_context(code);
    response
}

fn invalid_request(operation: u16, detail: &str) -> wire::ResponseEnvelopeV1T {
    failure(
        operation,
        "SXB-LIVE-REQUEST",
        Some(detail.to_owned()),
        None,
        None,
    )
}

fn validate_operation_union(request: &wire::RequestEnvelopeV1T) -> Result<(), &'static str> {
    if request.schema_version != u32::from(sxb_protocol::SCHEMA_VERSION) {
        return Err("request schemaVersion is unsupported");
    }
    let low_present = !matches!(request.body, OperationRequestLowT::NONE);
    let high_present = !matches!(request.high_body, OperationRequestHighT::NONE);
    if low_present == high_present {
        return Err("request must contain exactly one operation body");
    }
    Ok(())
}

fn dispatch_operation(
    handle_id: u64,
    request: wire::RequestEnvelopeV1T,
) -> wire::ResponseEnvelopeV1T {
    let operation = request.operation.0;
    if let Err(detail) = validate_operation_union(&request) {
        return invalid_request(operation, detail);
    }
    let success = match typed_arms::dispatch_typed_arms(
        handle_id,
        operation,
        request.body,
        request.high_body,
    ) {
        Ok(value) => value,
        Err(failure_parts) => {
            return failure(
                operation,
                failure_parts.code,
                failure_parts.detail,
                failure_parts.handle_id,
                failure_parts.observation.as_deref(),
            );
        }
    };
    let mut response = wire::ResponseEnvelopeV1T::default();
    response.operation = wire::LiveOperation(operation);
    response.status = success.status;
    response.diagnostic_code = success.diagnostic_code;
    response.diagnostic = success.diagnostic;
    if let Some(handle_id) = success.handle_id {
        response.has_handle_id = true;
        response.handle_id = handle_id;
    }
    response.observation = success.observation.map(Box::new);
    response.result = success.result;
    response.high_result = success.high_result;
    response.operation_context =
        response_context(response.diagnostic_code.as_deref().unwrap_or("SUCCESS"));
    response
}

/// 执行单个已解码的 typed 请求 envelope。
pub(crate) fn dispatch(
    handle_id: u64,
    request: wire::RequestEnvelopeV1T,
) -> wire::ResponseEnvelopeV1T {
    let context = request.operation_context.as_deref().cloned();
    let identity = match context.as_ref() {
        Some(context) => match OperationIdentity::from_wire(context) {
            Ok(identity) => Some(identity),
            Err(error) => {
                return failure(
                    request.operation.0,
                    error.diagnostic_code,
                    Some(error.detail.to_owned()),
                    (handle_id != 0).then_some(handle_id),
                    None,
                );
            }
        },
        None => None,
    };
    let _guard = identity.map(enter);
    dispatch_operation(handle_id, request)
}
