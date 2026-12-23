//! ABI125 钱包 owner 线程短事务。
//!
//! `PREPARE` 只冻结 Rust 计划与身份，不推进 sequence；`COMPLETE_EFFECT` 只在显式
//! `CONFIRMED` 回调并成功准备候选时以 `APPLIED` 原子推进 sequence。显式失败、未知
//! 结果、补偿请求、补偿完成和状态读取都保持 observation 不变；未知或最终提交拒绝
//! 保留 fail-closed 恢复锁，且最多允许一次显式反向补偿。

use super::attach_observation;
use super::{fence, fence_generation, run_handle, LiveCommittedStateV1, LiveFailure, Observation};
#[cfg(test)]
use super::{guarded, parse_request, LiveHandleResponse};
use serde::{Deserialize, Serialize};
#[cfg(test)]
use serde_json::value::RawValue;
use sxb_application::{
    WalletEffectCallbackOutcomeV1, WalletEffectCallbackV1, WalletShortTransactionCommitErrorV1,
    WalletShortTransactionCompensationOutcomeV1, WalletShortTransactionCompleteOutcomeV1,
    WalletShortTransactionFenceV1, WalletShortTransactionModeV1, WalletShortTransactionPlanViewV1,
    WalletShortTransactionPreparationV1, WalletShortTransactionRequestV1,
    WalletShortTransactionResultV1, WalletShortTransactionStatusV1,
};
use sxb_ledger::CommitResult;
use sxb_types::Money;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
#[cfg(test)]
enum WalletAbiAction {
    Prepare,
    CompleteEffect,
    RequestCompensation,
    CompleteCompensation,
    Status,
}

#[cfg(test)]
impl<'de> Deserialize<'de> for WalletAbiAction {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: serde::Deserializer<'de>,
    {
        let value = String::deserialize(deserializer)?;
        match value.as_str() {
            "PREPARE" => Ok(Self::Prepare),
            "COMPLETE_EFFECT" => Ok(Self::CompleteEffect),
            "REQUEST_COMPENSATION" => Ok(Self::RequestCompensation),
            "COMPLETE_COMPENSATION" => Ok(Self::CompleteCompensation),
            "STATUS" => Ok(Self::Status),
            _ => Err(serde::de::Error::custom(
                "unknown wallet short transaction action",
            )),
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
#[cfg(test)]
struct WalletAbiRequestEnvelope {
    action: WalletAbiAction,
    #[serde(default)]
    request: Option<Box<RawValue>>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum WalletAbiMode {
    Deposit,
    Withdrawal,
    Repayment,
}

impl<'de> Deserialize<'de> for WalletAbiMode {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: serde::Deserializer<'de>,
    {
        let value = String::deserialize(deserializer)?;
        match value.as_str() {
            "DEPOSIT" => Ok(Self::Deposit),
            "WITHDRAWAL" => Ok(Self::Withdrawal),
            "REPAYMENT" => Ok(Self::Repayment),
            _ => Err(serde::de::Error::custom(
                "unknown wallet short transaction mode",
            )),
        }
    }
}

impl From<WalletAbiMode> for WalletShortTransactionModeV1 {
    fn from(value: WalletAbiMode) -> Self {
        match value {
            WalletAbiMode::Deposit => Self::Deposit,
            WalletAbiMode::Withdrawal => Self::Withdrawal,
            WalletAbiMode::Repayment => Self::Repayment,
        }
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum WalletAbiOutcome {
    Confirmed,
    Failed,
    Unknown,
    Compensated,
}

impl<'de> Deserialize<'de> for WalletAbiOutcome {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: serde::Deserializer<'de>,
    {
        let value = String::deserialize(deserializer)?;
        match value.as_str() {
            "CONFIRMED" => Ok(Self::Confirmed),
            "FAILED" => Ok(Self::Failed),
            "UNKNOWN" => Ok(Self::Unknown),
            "COMPENSATED" => Ok(Self::Compensated),
            _ => Err(serde::de::Error::custom("unknown wallet callback outcome")),
        }
    }
}

impl From<WalletAbiOutcome> for WalletEffectCallbackOutcomeV1 {
    fn from(value: WalletAbiOutcome) -> Self {
        match value {
            WalletAbiOutcome::Confirmed => Self::Confirmed,
            WalletAbiOutcome::Failed => Self::Failed,
            WalletAbiOutcome::Unknown => Self::Unknown,
            WalletAbiOutcome::Compensated => Self::Compensated,
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PreparePayload {
    expected_generation: String,
    expected_sequence: u64,
    request_id: String,
    account_id: String,
    mode: WalletAbiMode,
    requested_minor_units: i64,
    observed_wallet_balance_minor_units: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompleteEffectPayload {
    expected_generation: String,
    expected_sequence: u64,
    request_id: String,
    account_id: String,
    mode: WalletAbiMode,
    requested_minor_units: i64,
    observed_wallet_balance_minor_units: i64,
    operation_id: String,
    attempt_id: String,
    idempotency_token: String,
    request_fingerprint: String,
    outcome: WalletAbiOutcome,
    #[serde(default)]
    host_diagnostic_code: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RequestCompensationPayload {
    expected_generation: String,
    operation_id: String,
    attempt_id: String,
    idempotency_token: String,
    request_fingerprint: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompleteCompensationPayload {
    expected_generation: String,
    operation_id: String,
    attempt_id: String,
    idempotency_token: String,
    request_fingerprint: String,
    compensation_id: String,
    compensation_token: String,
    outcome: WalletAbiOutcome,
    #[serde(default)]
    host_diagnostic_code: Option<String>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct WalletShortTransactionRequest {
    pub(super) action: String,
    pub(super) payload: Option<WalletShortTransactionPayload>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct WalletShortTransactionPayload {
    pub(super) expected_generation: Option<String>,
    pub(super) expected_sequence: Option<u64>,
    pub(super) request_id: Option<String>,
    pub(super) account_id: Option<String>,
    pub(super) mode: Option<String>,
    pub(super) requested_minor_units: Option<i64>,
    pub(super) observed_wallet_balance_minor_units: Option<i64>,
    pub(super) operation_id: Option<String>,
    pub(super) attempt_id: Option<String>,
    pub(super) idempotency_token: Option<String>,
    pub(super) request_fingerprint: Option<String>,
    pub(super) outcome: Option<String>,
    pub(super) host_diagnostic_code: Option<String>,
    pub(super) compensation_id: Option<String>,
    pub(super) compensation_token: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct WalletShortTransactionPlanView {
    pub(super) base_generation: String,
    pub(super) base_sequence: u64,
    pub(super) base_day_id: u64,
    pub(super) base_tick: u64,
    pub(super) base_ledger_tick: u64,
    pub(super) base_state_hash: String,
    pub(super) request_id: String,
    pub(super) account_id: String,
    pub(super) mode: String,
    pub(super) requested_amount_minor_units: i64,
    pub(super) planned_transfer_minor_units: i64,
    pub(super) wallet_delta_minor_units: i64,
    pub(super) observed_wallet_balance_minor_units: i64,
    pub(super) expected_wallet_balance_after_minor_units: i64,
    pub(super) mandatory_obligation_minor_units: i64,
    pub(super) debt_repaid_minor_units: i64,
    pub(super) margin_loan_repaid_minor_units: i64,
    pub(super) operation_id: String,
    pub(super) attempt_id: String,
    pub(super) idempotency_token: String,
    pub(super) request_fingerprint: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct WalletShortTransactionResultView {
    pub(super) outcome: String,
    pub(super) request_id: String,
    pub(super) account_id: String,
    pub(super) mode: String,
    pub(super) requested_amount_minor_units: i64,
    pub(super) planned_transfer_minor_units: i64,
    pub(super) wallet_delta_minor_units: i64,
    pub(super) observed_wallet_balance_minor_units: i64,
    pub(super) expected_wallet_balance_after_minor_units: i64,
    pub(super) ledger_applied_amount_minor_units: i64,
    pub(super) mandatory_obligation_minor_units: i64,
    pub(super) debt_repaid_minor_units: i64,
    pub(super) margin_loan_repaid_minor_units: i64,
    pub(super) cash_free_after_minor_units: i64,
    pub(super) debt_after_minor_units: i64,
    pub(super) margin_loan_after_minor_units: i64,
    pub(super) operation_id: Option<String>,
    pub(super) attempt_id: Option<String>,
    pub(super) idempotency_token: Option<String>,
    pub(super) request_fingerprint: Option<String>,
    pub(super) replayed: bool,
    pub(super) recovery_required: bool,
    pub(super) compensation_allowed: bool,
    pub(super) compensation_applied: bool,
    pub(super) diagnostic_code: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct WalletShortTransactionCompensationDispatchView {
    pub(super) account_id: String,
    pub(super) reverse_wallet_delta_minor_units: i64,
    pub(super) operation_id: String,
    pub(super) attempt_id: String,
    pub(super) idempotency_token: String,
    pub(super) request_fingerprint: String,
    pub(super) compensation_id: String,
    pub(super) compensation_token: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct WalletShortTransactionStatusView {
    pub(super) kind: String,
    pub(super) request_id: String,
    pub(super) account_id: String,
    pub(super) mode: String,
    pub(super) requested_amount_minor_units: i64,
    pub(super) planned_transfer_minor_units: i64,
    pub(super) operation_id: String,
    pub(super) attempt_id: String,
    pub(super) idempotency_token: String,
    pub(super) request_fingerprint: String,
    pub(super) diagnostic_code: String,
    pub(super) compensation_allowed: bool,
    pub(super) compensation_applied: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct WalletShortTransactionResult {
    pub(super) phase: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(super) plan: Option<WalletShortTransactionPlanView>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(super) result: Option<WalletShortTransactionResultView>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(super) compensation: Option<WalletShortTransactionCompensationDispatchView>,
    #[serde(skip_serializing_if = "Vec::is_empty")]
    pub(super) statuses: Vec<WalletShortTransactionStatusView>,
}

enum WalletActionRequest {
    Prepare(PreparePayload),
    CompleteEffect(CompleteEffectPayload),
    RequestCompensation(RequestCompensationPayload),
    CompleteCompensation(CompleteCompensationPayload),
    Status,
}

struct PreparedWalletCommitV1 {
    committed: LiveCommittedStateV1,
    observation: Observation,
    result: WalletShortTransactionResultV1,
}

#[cfg(test)]
pub(crate) fn wallet_short_transaction(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let envelope: WalletAbiRequestEnvelope =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            let action = match envelope.action {
                WalletAbiAction::Prepare => {
                    WalletActionRequest::Prepare(parse_payload::<PreparePayload>(
                        envelope.request.as_deref(),
                        "prepare",
                        &before,
                    )?)
                }
                WalletAbiAction::CompleteEffect => {
                    WalletActionRequest::CompleteEffect(parse_payload::<CompleteEffectPayload>(
                        envelope.request.as_deref(),
                        "complete effect",
                        &before,
                    )?)
                }
                WalletAbiAction::RequestCompensation => {
                    WalletActionRequest::RequestCompensation(parse_payload::<
                        RequestCompensationPayload,
                    >(
                        envelope.request.as_deref(),
                        "request compensation",
                        &before,
                    )?)
                }
                WalletAbiAction::CompleteCompensation => {
                    WalletActionRequest::CompleteCompensation(parse_payload::<
                        CompleteCompensationPayload,
                    >(
                        envelope.request.as_deref(),
                        "complete compensation",
                        &before,
                    )?)
                }
                WalletAbiAction::Status => {
                    if envelope.request.is_some() {
                        return Err(wallet_protocol_failure(
                            "SXB-WALLET-REQUEST",
                            "STATUS does not accept a request payload",
                            &before,
                        ));
                    }
                    WalletActionRequest::Status
                }
            };
            wallet_short_transaction_entry(entry, action)
        }) {
            Ok((observation, status, result)) => match serde_json::to_value(&result) {
                Ok(value) => {
                    LiveHandleResponse::success(status, handle_id, observation, Some(value), None)
                }
                Err(error) => LiveHandleResponse::failure(
                    Some(handle_id),
                    LiveFailure::with_observation("SXB-WALLET-SERIALIZE", observation)
                        .diagnostic_with(error.to_string()),
                ),
            },
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

pub(crate) fn op_125_wallet_short_transaction_wire_typed(
    handle_id: u64,
    request: &sxb_protocol::generated::sxb::protocol::SxbOp125WalletShortTransactionRequestV1T,
) -> Result<
    super::live_protocol_dispatch::TypedSuccess,
    super::live_protocol_dispatch::LiveDispatchFailure,
> {
    let request = decode_op_125_request(request)
        .map_err(super::live_protocol_dispatch::LiveDispatchFailure::request)?;
    let (observation, status, result) = run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        let action = parse_wire_action(request, &before)?;
        wallet_short_transaction_entry(entry, action)
    })
    .map_err(|failure| {
        super::live_protocol_dispatch::LiveDispatchFailure::from_live_failure(handle_id, failure)
    })?;
    let result = encode_op_125_result(result)
        .map_err(super::live_protocol_dispatch::LiveDispatchFailure::request)?;
    let status = super::live_protocol_dispatch::status_from_name(status)
        .map_err(super::live_protocol_dispatch::LiveDispatchFailure::request)?;
    Ok(super::live_protocol_dispatch::TypedSuccess {
        status,
        diagnostic_code: None,
        diagnostic: None,
        handle_id: Some(handle_id),
        observation: Some(super::live_protocol_dispatch::wire_observation(
            &observation,
        )),
        result: sxb_protocol::OperationResultLowT::NONE,
        high_result: sxb_protocol::OperationResultHighT::SxbOp125WalletShortTransactionResultV1(
            Box::new(result),
        ),
    })
}

fn wallet_short_transaction_entry(
    entry: &mut super::HandleEntry,
    action: WalletActionRequest,
) -> Result<(Observation, &'static str, WalletShortTransactionResult), LiveFailure> {
    let before = entry.observation()?;
    match action {
        WalletActionRequest::Prepare(payload) => {
            fence(
                entry,
                &payload.expected_generation,
                payload.expected_sequence,
                &before,
            )?;
            let request = wallet_request(
                &payload.request_id,
                &payload.account_id,
                payload.mode,
                payload.requested_minor_units,
                payload.observed_wallet_balance_minor_units,
                &before,
            )?;
            let base_fence = fence_from_observation(&before)?;
            let outcome = entry
                .wallet_short_transactions
                .prepare(
                    &entry.committed.runtime,
                    entry.committed.market.view(),
                    request,
                    base_fence,
                )
                .map_err(|error| wallet_failure(error, &before))?;
            match outcome {
                WalletShortTransactionPreparationV1::Plan(plan) => {
                    Ok((before, "PREVIEWED", plan_model(&plan)))
                }
                WalletShortTransactionPreparationV1::Result(result) => {
                    let status = if result.replayed() {
                        "REPLAYED"
                    } else {
                        "DEFERRED"
                    };
                    Ok((before, status, result_phase(&result)))
                }
            }
        }
        WalletActionRequest::CompleteEffect(payload) => {
            fence_generation(entry, &payload.expected_generation, &before)?;
            let request = wallet_request(
                &payload.request_id,
                &payload.account_id,
                payload.mode,
                payload.requested_minor_units,
                payload.observed_wallet_balance_minor_units,
                &before,
            )?;
            let callback_outcome = match payload.outcome {
                WalletAbiOutcome::Confirmed
                | WalletAbiOutcome::Failed
                | WalletAbiOutcome::Unknown => payload.outcome,
                WalletAbiOutcome::Compensated => {
                    return Err(wallet_protocol_failure(
                        "SXB-WALLET-INVALID-TRANSITION",
                        "compensated is not valid for complete effect",
                        &before,
                    ));
                }
            };
            let callback = WalletEffectCallbackV1::new(
                payload.operation_id,
                payload.attempt_id,
                payload.idempotency_token,
                payload.request_fingerprint,
                callback_outcome.into(),
            )
            .map_err(|error| {
                wallet_protocol_failure("SXB-WALLET-INVALID-CALLBACK", error.diagnostic(), &before)
            })?;
            let current_fence = fence_from_observation(&before)?;
            let committed_before = entry.committed.clone();
            let expected_sequence = payload.expected_sequence;
            let expected_generation = payload.expected_generation;
            let host_diagnostic = payload.host_diagnostic_code.as_deref();
            let outcome = entry
                .wallet_short_transactions
                .complete_effect(
                    &entry.committed.runtime,
                    &request,
                    &current_fence,
                    &callback,
                    host_diagnostic,
                    |effect, candidate| {
                        if candidate.base_fence().generation() != expected_generation
                            || candidate.base_fence().sequence() != expected_sequence
                        {
                            return Err(WalletShortTransactionCommitErrorV1::new(
                                "SXB-WALLET-PLAN-FENCE-MISMATCH",
                                "completion fence differs from the frozen wallet plan",
                            ));
                        }
                        if candidate.base_fence() != &current_fence {
                            return Err(WalletShortTransactionCommitErrorV1::new(
                                "SXB-WALLET-STALE-PLAN",
                                "wallet plan is stale against the current committed observation",
                            ));
                        }
                        let mut candidate_runtime = committed_before.runtime.clone();
                        let ledger_result = candidate_runtime
                            .commit_wallet_short_transactions(
                                candidate.transactions(),
                                committed_before.market.view(),
                            )
                            .map_err(|error| {
                                WalletShortTransactionCommitErrorV1::new(
                                    commit_code(error.code()),
                                    error.diagnostic().unwrap_or("wallet ledger commit failed"),
                                )
                            })?;
                        if ledger_result != CommitResult::Committed {
                            return Err(WalletShortTransactionCommitErrorV1::new(
                                "SXB-WALLET-COMMIT-REPLAY",
                                "fresh wallet candidate was already committed",
                            ));
                        }
                        let result = candidate
                            .applied_result(effect, &candidate_runtime)
                            .map_err(|error| {
                                WalletShortTransactionCommitErrorV1::new(
                                    error.code(),
                                    error.diagnostic(),
                                )
                            })?;
                        let next_sequence = before.sequence.checked_add(1).ok_or_else(|| {
                            WalletShortTransactionCommitErrorV1::new(
                                "SXB-WALLET-SEQUENCE",
                                "live sequence overflow",
                            )
                        })?;
                        if i64::try_from(next_sequence).is_err() {
                            return Err(WalletShortTransactionCommitErrorV1::new(
                                "SXB-WALLET-SEQUENCE",
                                "live sequence exceeds signed Java long range",
                            ));
                        }
                        let runtime_snapshot =
                            candidate_runtime.capture_snapshot().map_err(|error| {
                                WalletShortTransactionCommitErrorV1::new(
                                    "SXB-WALLET-STATE",
                                    error.to_string(),
                                )
                            })?;
                        let mut committed = committed_before.clone();
                        committed.runtime = candidate_runtime;
                        let state_hash = committed
                            .state_hash_for_runtime_hash(runtime_snapshot.state_hash())
                            .map_err(|failure| {
                                WalletShortTransactionCommitErrorV1::new(
                                    "SXB-WALLET-STATE",
                                    failure.code,
                                )
                            })?;
                        let observation = Observation {
                            sequence: next_sequence,
                            generation: runtime_snapshot.generation_id().to_string(),
                            day_id: committed.market.clock().day_id(),
                            tick: u64::from(committed.market.clock().local_tick()),
                            ledger_tick: committed.market.ledger_tick(),
                            state_hash,
                        };
                        Ok(PreparedWalletCommitV1 {
                            committed,
                            observation,
                            result,
                        })
                    },
                )
                .map_err(|error| wallet_failure(error, &before))?;
            match outcome {
                WalletShortTransactionCompleteOutcomeV1::Applied(prepared) => {
                    entry.sequence = prepared.observation.sequence;
                    entry.state_hash = prepared.observation.state_hash.clone();
                    entry.committed = prepared.committed;
                    Ok((
                        prepared.observation,
                        "APPLIED",
                        result_phase(&prepared.result),
                    ))
                }
                WalletShortTransactionCompleteOutcomeV1::Replayed(result) => {
                    Ok((before, "REPLAYED", result_phase(&result)))
                }
                WalletShortTransactionCompleteOutcomeV1::FailedNoSideEffect(result) => {
                    Ok((before, "DEFERRED", result_phase(&result)))
                }
                WalletShortTransactionCompleteOutcomeV1::RecoveryRequired(result) => {
                    Ok((before, "DEFERRED", result_phase(&result)))
                }
            }
        }
        WalletActionRequest::RequestCompensation(payload) => {
            fence_generation(entry, &payload.expected_generation, &before)?;
            let outcome = entry
                .wallet_short_transactions
                .request_compensation(
                    &entry.committed.runtime,
                    &payload.operation_id,
                    &payload.attempt_id,
                    &payload.idempotency_token,
                    &payload.request_fingerprint,
                )
                .map_err(|error| wallet_failure(error, &before))?;
            match outcome {
                WalletShortTransactionCompensationOutcomeV1::Dispatch(dispatch) => {
                    Ok((before, "PREVIEWED", compensation_model(&dispatch)))
                }
                WalletShortTransactionCompensationOutcomeV1::RecoveryRequired(result) => {
                    Ok((before, "DEFERRED", result_phase(&result)))
                }
            }
        }
        WalletActionRequest::CompleteCompensation(payload) => {
            fence_generation(entry, &payload.expected_generation, &before)?;
            if payload.outcome == WalletAbiOutcome::Confirmed {
                return Err(wallet_protocol_failure(
                    "SXB-WALLET-INVALID-TRANSITION",
                    "confirmed is not valid for compensation completion",
                    &before,
                ));
            }
            let callback = WalletEffectCallbackV1::new(
                payload.operation_id.clone(),
                payload.attempt_id.clone(),
                payload.idempotency_token.clone(),
                payload.request_fingerprint.clone(),
                payload.outcome.into(),
            )
            .map_err(|error| {
                wallet_protocol_failure("SXB-WALLET-INVALID-CALLBACK", error.diagnostic(), &before)
            })?;
            let result = entry
                .wallet_short_transactions
                .complete_compensation(
                    &entry.committed.runtime,
                    &payload.operation_id,
                    &payload.attempt_id,
                    &payload.idempotency_token,
                    &payload.request_fingerprint,
                    &payload.compensation_id,
                    &payload.compensation_token,
                    &callback,
                    payload.host_diagnostic_code.as_deref(),
                )
                .map_err(|error| wallet_failure(error, &before))?;
            Ok((before, "DEFERRED", result_phase(&result)))
        }
        WalletActionRequest::Status => {
            let statuses = entry
                .wallet_short_transactions
                .status()
                .map(|status| vec![status_model(&status)])
                .unwrap_or_default();
            Ok((
                before,
                "PREVIEWED",
                WalletShortTransactionResult {
                    phase: "STATUS".to_owned(),
                    plan: None,
                    result: None,
                    compensation: None,
                    statuses,
                },
            ))
        }
    }
}

#[cfg(test)]
fn parse_payload<T: for<'de> Deserialize<'de>>(
    payload: Option<&RawValue>,
    label: &str,
    observation: &Observation,
) -> Result<T, LiveFailure> {
    let Some(payload) = payload else {
        return Err(wallet_protocol_failure(
            "SXB-WALLET-REQUEST",
            &format!("{label} requires a request payload"),
            observation,
        ));
    };
    serde_json::from_str(payload.get()).map_err(|error| {
        wallet_protocol_failure(
            "SXB-WALLET-REQUEST",
            &format!("{label} payload: {error}"),
            observation,
        )
    })
}

fn parse_wire_action(
    request: WalletShortTransactionRequest,
    before: &Observation,
) -> Result<WalletActionRequest, LiveFailure> {
    let WalletShortTransactionRequest { action, payload } = request;
    if action == "STATUS" {
        if payload.is_some() {
            return Err(wallet_protocol_failure(
                "SXB-WALLET-REQUEST",
                "STATUS does not accept a request payload",
                before,
            ));
        }
        return Ok(WalletActionRequest::Status);
    }
    let payload = payload.ok_or_else(|| {
        wallet_protocol_failure(
            "SXB-WALLET-REQUEST",
            &format!("{} requires a request payload", action.to_ascii_lowercase()),
            before,
        )
    })?;
    let WalletShortTransactionPayload {
        expected_generation,
        expected_sequence,
        request_id,
        account_id,
        mode,
        requested_minor_units,
        observed_wallet_balance_minor_units,
        operation_id,
        attempt_id,
        idempotency_token,
        request_fingerprint,
        outcome,
        host_diagnostic_code,
        compensation_id,
        compensation_token,
    } = payload;
    match action.as_str() {
        "PREPARE" => Ok(WalletActionRequest::Prepare(PreparePayload {
            expected_generation: wire_required(expected_generation, "expectedGeneration", before)?,
            expected_sequence: wire_required(expected_sequence, "expectedSequence", before)?,
            request_id: wire_required(request_id, "requestId", before)?,
            account_id: wire_required(account_id, "accountId", before)?,
            mode: wire_mode(wire_required(mode, "mode", before)?, before)?,
            requested_minor_units: wire_required(
                requested_minor_units,
                "requestedMinorUnits",
                before,
            )?,
            observed_wallet_balance_minor_units: wire_required(
                observed_wallet_balance_minor_units,
                "observedWalletBalanceMinorUnits",
                before,
            )?,
        })),
        "COMPLETE_EFFECT" => Ok(WalletActionRequest::CompleteEffect(CompleteEffectPayload {
            expected_generation: wire_required(expected_generation, "expectedGeneration", before)?,
            expected_sequence: wire_required(expected_sequence, "expectedSequence", before)?,
            request_id: wire_required(request_id, "requestId", before)?,
            account_id: wire_required(account_id, "accountId", before)?,
            mode: wire_mode(wire_required(mode, "mode", before)?, before)?,
            requested_minor_units: wire_required(
                requested_minor_units,
                "requestedMinorUnits",
                before,
            )?,
            observed_wallet_balance_minor_units: wire_required(
                observed_wallet_balance_minor_units,
                "observedWalletBalanceMinorUnits",
                before,
            )?,
            operation_id: wire_required(operation_id, "operationId", before)?,
            attempt_id: wire_required(attempt_id, "attemptId", before)?,
            idempotency_token: wire_required(idempotency_token, "idempotencyToken", before)?,
            request_fingerprint: wire_required(request_fingerprint, "requestFingerprint", before)?,
            outcome: wire_outcome(wire_required(outcome, "outcome", before)?, before)?,
            host_diagnostic_code,
        })),
        "REQUEST_COMPENSATION" => Ok(WalletActionRequest::RequestCompensation(
            RequestCompensationPayload {
                expected_generation: wire_required(
                    expected_generation,
                    "expectedGeneration",
                    before,
                )?,
                operation_id: wire_required(operation_id, "operationId", before)?,
                attempt_id: wire_required(attempt_id, "attemptId", before)?,
                idempotency_token: wire_required(idempotency_token, "idempotencyToken", before)?,
                request_fingerprint: wire_required(
                    request_fingerprint,
                    "requestFingerprint",
                    before,
                )?,
            },
        )),
        "COMPLETE_COMPENSATION" => Ok(WalletActionRequest::CompleteCompensation(
            CompleteCompensationPayload {
                expected_generation: wire_required(
                    expected_generation,
                    "expectedGeneration",
                    before,
                )?,
                operation_id: wire_required(operation_id, "operationId", before)?,
                attempt_id: wire_required(attempt_id, "attemptId", before)?,
                idempotency_token: wire_required(idempotency_token, "idempotencyToken", before)?,
                request_fingerprint: wire_required(
                    request_fingerprint,
                    "requestFingerprint",
                    before,
                )?,
                compensation_id: wire_required(compensation_id, "compensationId", before)?,
                compensation_token: wire_required(compensation_token, "compensationToken", before)?,
                outcome: wire_outcome(wire_required(outcome, "outcome", before)?, before)?,
                host_diagnostic_code,
            },
        )),
        _ => Err(wallet_protocol_failure(
            "SXB-WALLET-REQUEST",
            &format!("unknown wallet short transaction action: {action}"),
            before,
        )),
    }
}

fn wire_required<T>(value: Option<T>, field: &str, before: &Observation) -> Result<T, LiveFailure> {
    value.ok_or_else(|| {
        wallet_protocol_failure(
            "SXB-WALLET-REQUEST",
            &format!("wallet request payload field {field} is required"),
            before,
        )
    })
}

fn wire_mode(value: String, before: &Observation) -> Result<WalletAbiMode, LiveFailure> {
    match value.as_str() {
        "DEPOSIT" => Ok(WalletAbiMode::Deposit),
        "WITHDRAWAL" => Ok(WalletAbiMode::Withdrawal),
        "REPAYMENT" => Ok(WalletAbiMode::Repayment),
        _ => Err(wallet_protocol_failure(
            "SXB-WALLET-REQUEST",
            "unknown wallet short transaction mode",
            before,
        )),
    }
}

fn wire_outcome(value: String, before: &Observation) -> Result<WalletAbiOutcome, LiveFailure> {
    match value.as_str() {
        "CONFIRMED" => Ok(WalletAbiOutcome::Confirmed),
        "FAILED" => Ok(WalletAbiOutcome::Failed),
        "UNKNOWN" => Ok(WalletAbiOutcome::Unknown),
        "COMPENSATED" => Ok(WalletAbiOutcome::Compensated),
        _ => Err(wallet_protocol_failure(
            "SXB-WALLET-REQUEST",
            "unknown wallet callback outcome",
            before,
        )),
    }
}

fn wallet_request(
    request_id: &str,
    account_id: &str,
    mode: WalletAbiMode,
    requested_minor_units: i64,
    observed_wallet_balance_minor_units: i64,
    observation: &Observation,
) -> Result<WalletShortTransactionRequestV1, LiveFailure> {
    WalletShortTransactionRequestV1::new(
        request_id.to_owned(),
        account_id.to_owned(),
        mode.into(),
        Money::from_minor_units(requested_minor_units),
        Money::from_minor_units(observed_wallet_balance_minor_units),
    )
    .map_err(|error| wallet_failure(error, observation))
}

fn fence_from_observation(
    observation: &Observation,
) -> Result<WalletShortTransactionFenceV1, LiveFailure> {
    WalletShortTransactionFenceV1::new(
        observation.generation.clone(),
        observation.sequence,
        observation.day_id,
        observation.tick,
        observation.ledger_tick,
        observation.state_hash.clone(),
    )
    .map_err(|error| {
        LiveFailure::diagnostic("SXB-WALLET-INVALID-FENCE", error.diagnostic().to_owned())
    })
}

fn plan_model(plan: &WalletShortTransactionPlanViewV1) -> WalletShortTransactionResult {
    let base = plan.base_fence();
    WalletShortTransactionResult {
        phase: "PLAN".to_owned(),
        plan: Some(WalletShortTransactionPlanView {
            base_generation: base.generation().to_owned(),
            base_sequence: base.sequence(),
            base_day_id: base.day_id(),
            base_tick: base.tick(),
            base_ledger_tick: base.ledger_tick(),
            base_state_hash: base.state_hash().to_owned(),
            request_id: plan.request_id().to_owned(),
            account_id: plan.account_id().to_owned(),
            mode: plan.mode().persisted_name().to_owned(),
            requested_amount_minor_units: plan.requested_amount().minor_units(),
            planned_transfer_minor_units: plan.planned_transfer().minor_units(),
            wallet_delta_minor_units: plan.wallet_delta().minor_units(),
            observed_wallet_balance_minor_units: plan.observed_wallet_balance().minor_units(),
            expected_wallet_balance_after_minor_units: plan
                .expected_wallet_balance_after()
                .minor_units(),
            mandatory_obligation_minor_units: plan.mandatory_obligation().minor_units(),
            debt_repaid_minor_units: plan.debt_repaid().minor_units(),
            margin_loan_repaid_minor_units: plan.margin_loan_repaid().minor_units(),
            operation_id: plan.operation_id().to_owned(),
            attempt_id: plan.attempt_id().to_owned(),
            idempotency_token: plan.idempotency_token().to_owned(),
            request_fingerprint: plan.request_fingerprint().to_owned(),
        }),
        result: None,
        compensation: None,
        statuses: Vec::new(),
    }
}

fn result_phase(result: &WalletShortTransactionResultV1) -> WalletShortTransactionResult {
    WalletShortTransactionResult {
        phase: "RESULT".to_owned(),
        plan: None,
        result: Some(result_model(result)),
        compensation: None,
        statuses: Vec::new(),
    }
}

fn result_model(result: &WalletShortTransactionResultV1) -> WalletShortTransactionResultView {
    WalletShortTransactionResultView {
        outcome: result.outcome().persisted_name().to_owned(),
        request_id: result.request_id().to_owned(),
        account_id: result.account_id().to_owned(),
        mode: result.mode().persisted_name().to_owned(),
        requested_amount_minor_units: result.requested_amount().minor_units(),
        planned_transfer_minor_units: result.planned_transfer().minor_units(),
        wallet_delta_minor_units: result.wallet_delta().minor_units(),
        observed_wallet_balance_minor_units: result.observed_wallet_balance().minor_units(),
        expected_wallet_balance_after_minor_units: result
            .expected_wallet_balance_after()
            .minor_units(),
        ledger_applied_amount_minor_units: result.ledger_applied_amount().minor_units(),
        mandatory_obligation_minor_units: result.mandatory_obligation().minor_units(),
        debt_repaid_minor_units: result.debt_repaid().minor_units(),
        margin_loan_repaid_minor_units: result.margin_loan_repaid().minor_units(),
        cash_free_after_minor_units: result.cash_free_after().minor_units(),
        debt_after_minor_units: result.debt_after().minor_units(),
        margin_loan_after_minor_units: result.margin_loan_after().minor_units(),
        operation_id: result.operation_id().map(str::to_owned),
        attempt_id: result.attempt_id().map(str::to_owned),
        idempotency_token: result.idempotency_token().map(str::to_owned),
        request_fingerprint: result.request_fingerprint().map(str::to_owned),
        replayed: result.replayed(),
        recovery_required: result.recovery_required(),
        compensation_allowed: result.compensation_allowed(),
        compensation_applied: result.compensation_applied(),
        diagnostic_code: result.diagnostic_code().map(str::to_owned),
    }
}

fn compensation_model(
    dispatch: &sxb_application::WalletShortTransactionCompensationV1,
) -> WalletShortTransactionResult {
    WalletShortTransactionResult {
        phase: "COMPENSATION".to_owned(),
        plan: None,
        result: None,
        compensation: Some(WalletShortTransactionCompensationDispatchView {
            account_id: dispatch.account_id().to_owned(),
            reverse_wallet_delta_minor_units: dispatch.reverse_wallet_delta().minor_units(),
            operation_id: dispatch.operation_id().to_owned(),
            attempt_id: dispatch.attempt_id().to_owned(),
            idempotency_token: dispatch.idempotency_token().to_owned(),
            request_fingerprint: dispatch.request_fingerprint().to_owned(),
            compensation_id: dispatch.compensation_id().to_owned(),
            compensation_token: dispatch.compensation_token().to_owned(),
        }),
        statuses: Vec::new(),
    }
}

fn status_model(status: &WalletShortTransactionStatusV1) -> WalletShortTransactionStatusView {
    WalletShortTransactionStatusView {
        kind: status.kind().persisted_name().to_owned(),
        request_id: status.request_id().to_owned(),
        account_id: status.account_id().to_owned(),
        mode: status.mode().persisted_name().to_owned(),
        requested_amount_minor_units: status.requested_amount().minor_units(),
        planned_transfer_minor_units: status.planned_transfer().minor_units(),
        operation_id: status.operation_id().to_owned(),
        attempt_id: status.attempt_id().to_owned(),
        idempotency_token: status.idempotency_token().to_owned(),
        request_fingerprint: status.request_fingerprint().to_owned(),
        diagnostic_code: status.diagnostic_code().to_owned(),
        compensation_allowed: status.compensation_allowed(),
        compensation_applied: status.compensation_applied(),
    }
}

fn wallet_failure(
    error: sxb_application::WalletShortTransactionErrorV1,
    observation: &Observation,
) -> LiveFailure {
    attach_observation(
        LiveFailure::diagnostic(error.code(), error.diagnostic().to_owned()),
        observation,
    )
}

fn wallet_protocol_failure(
    code: &'static str,
    diagnostic: &str,
    observation: &Observation,
) -> LiveFailure {
    attach_observation(
        LiveFailure::diagnostic(code, diagnostic.to_owned()),
        observation,
    )
}

fn commit_code(code: sxb_application::LiveRuntimeErrorCode) -> &'static str {
    match code {
        sxb_application::LiveRuntimeErrorCode::Overflow => "SXB-WALLET-OVERFLOW",
        sxb_application::LiveRuntimeErrorCode::IdempotencyConflict => {
            "SXB-WALLET-IDEMPOTENCY-CONFLICT"
        }
        sxb_application::LiveRuntimeErrorCode::RecoveryRequired => "SXB-WALLET-RECOVERY",
        _ => "SXB-WALLET-LEDGER-REJECTED",
    }
}

// @sxb-wire-bindings-begin live_runtime_wallet_short_transaction.rs
#[path = "wire_generated/live_runtime_wallet_short_transaction.rs"]
mod _sxb_wire_generated_live_runtime_wallet_short_transaction;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_wallet_short_transaction::*;
// @sxb-wire-bindings-end live_runtime_wallet_short_transaction.rs

#[cfg(test)]
mod tests {
    use crate::dispatch_live_runtime_buffer_operation;
    use serde_json::{json, Value};
    use std::sync::{Mutex, MutexGuard};

    static TEST_LOCK: Mutex<()> = Mutex::new(());

    fn test_guard() -> MutexGuard<'static, ()> {
        TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn dispatch(
        handle: u64,
        action: &str,
        request: Option<Value>,
    ) -> Result<Value, Box<dyn std::error::Error>> {
        let envelope = match request {
            Some(value) => json!({"action": action, "request": value}),
            None => json!({"action": action}),
        };
        response(
            &dispatch_live_runtime_buffer_operation(
                handle,
                crate::LIVE_BUFFER_OPERATION_WALLET_SHORT_TRANSACTION,
                &envelope.to_string(),
            )
            .map_err(|status| format!("wallet opcode returned status {status}"))?,
        )
    }

    fn setup() -> Result<(u64, Value), Box<dyn std::error::Error>> {
        let initialized = response(&crate::live_runtime_handle::initialize_test_fixture())?;
        let handle = initialized["handleId"]
            .as_u64()
            .ok_or("handleId is missing")?;
        let snapshot = response(&crate::live_runtime_handle::snapshot(handle))?;
        Ok((handle, snapshot))
    }

    fn prepare_args(
        generation: &str,
        sequence: u64,
        request_id: &str,
        mode: &str,
        requested: i64,
        wallet_balance: i64,
    ) -> Value {
        json!({
            "expectedGeneration": generation,
            "expectedSequence": sequence,
            "requestId": request_id,
            "accountId": "acct-alpha",
            "mode": mode,
            "requestedMinorUnits": requested,
            "observedWalletBalanceMinorUnits": wallet_balance,
        })
    }

    fn complete_args(plan: &Value, outcome: &str, host_diagnostic_code: Option<&str>) -> Value {
        let mut value = json!({
            "expectedGeneration": plan["plan"]["baseGeneration"],
            "expectedSequence": plan["plan"]["baseSequence"],
            "requestId": plan["plan"]["requestId"],
            "accountId": plan["plan"]["accountId"],
            "mode": plan["plan"]["mode"],
            "requestedMinorUnits": plan["plan"]["requestedAmountMinorUnits"],
            "observedWalletBalanceMinorUnits": plan["plan"]["observedWalletBalanceMinorUnits"],
            "operationId": plan["plan"]["operationId"],
            "attemptId": plan["plan"]["attemptId"],
            "idempotencyToken": plan["plan"]["idempotencyToken"],
            "requestFingerprint": plan["plan"]["requestFingerprint"],
            "outcome": outcome,
        });
        if let Some(code) = host_diagnostic_code {
            value["hostDiagnosticCode"] = json!(code);
        }
        value
    }

    #[test]
    fn deposit_prepare_confirm_commits_once_and_replays_without_second_effect(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let (handle, before) = setup()?;
        let generation = before["generation"].as_str().ok_or("generation missing")?;
        let sequence = before["sequence"].as_u64().ok_or("sequence missing")?;
        let prepared = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                sequence,
                "wallet-deposit-1",
                "DEPOSIT",
                50_000,
                30_000,
            )),
        )?;
        assert_eq!(prepared["status"], "PREVIEWED", "{prepared}");
        assert_eq!(prepared["sequence"], sequence);
        assert_eq!(
            prepared["result"]["plan"]["plannedTransferMinorUnits"],
            30_000
        );
        assert_eq!(prepared["result"]["plan"]["walletDeltaMinorUnits"], -30_000);
        assert_eq!(
            prepared["result"]["plan"]["operationId"]
                .as_str()
                .map(str::len),
            Some(77)
        );

        let confirmed = dispatch(
            handle,
            "COMPLETE_EFFECT",
            Some(complete_args(&prepared["result"], "CONFIRMED", None)),
        )?;
        assert_eq!(confirmed["status"], "APPLIED", "{confirmed}");
        assert_eq!(confirmed["sequence"], sequence + 1);
        assert_eq!(
            confirmed["result"]["result"]["outcome"],
            "PARTIALLY_APPLIED"
        );
        assert_eq!(
            confirmed["result"]["result"]["ledgerAppliedAmountMinorUnits"],
            30_000
        );
        assert_eq!(
            confirmed["result"]["result"]["cashFreeAfterMinorUnits"],
            20_030_000
        );

        let replayed = dispatch(
            handle,
            "COMPLETE_EFFECT",
            Some(complete_args(&prepared["result"], "CONFIRMED", None)),
        )?;
        assert_eq!(replayed["status"], "REPLAYED", "{replayed}");
        assert_eq!(replayed["sequence"], sequence + 1);
        assert_eq!(replayed["result"]["result"]["replayed"], true);

        let duplicate_prepare = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                sequence + 1,
                "wallet-deposit-1",
                "DEPOSIT",
                50_000,
                30_000,
            )),
        )?;
        assert_eq!(
            duplicate_prepare["status"], "REPLAYED",
            "{duplicate_prepare}"
        );
        assert_eq!(
            duplicate_prepare["result"]["result"]["ledgerAppliedAmountMinorUnits"],
            30_000
        );
        let _ = crate::live_runtime_handle::close(handle);
        Ok(())
    }

    #[test]
    fn failed_callback_never_changes_ledger_and_allows_explicit_new_attempt(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let (handle, before) = setup()?;
        let generation = before["generation"].as_str().ok_or("generation missing")?;
        let sequence = before["sequence"].as_u64().ok_or("sequence missing")?;
        let prepared = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                sequence,
                "wallet-withdraw-fail-1",
                "WITHDRAWAL",
                1_000,
                0,
            )),
        )?;
        let failed = dispatch(
            handle,
            "COMPLETE_EFFECT",
            Some(complete_args(
                &prepared["result"],
                "FAILED",
                Some("host-rejected-before-mutation"),
            )),
        )?;
        assert_eq!(failed["status"], "DEFERRED");
        assert_eq!(failed["sequence"], sequence);
        assert_eq!(
            failed["result"]["result"]["outcome"],
            "FAILED_NO_SIDE_EFFECT"
        );
        assert_eq!(
            failed["result"]["result"]["ledgerAppliedAmountMinorUnits"],
            0
        );
        let after = response(&crate::live_runtime_handle::snapshot(handle))?;
        assert_eq!(after["result"], before["result"]);
        let _ = crate::live_runtime_handle::close(handle);
        Ok(())
    }

    #[test]
    fn stale_plan_after_host_effect_requires_explicit_single_compensation_and_stays_locked(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let (handle, before) = setup()?;
        let generation = before["generation"].as_str().ok_or("generation missing")?;
        let sequence = before["sequence"].as_u64().ok_or("sequence missing")?;
        let prepared = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                sequence,
                "wallet-withdraw-stale-1",
                "WITHDRAWAL",
                2_000,
                0,
            )),
        )?;
        let advanced = response(&crate::live_runtime_handle::advance_market_request(
            handle,
            sequence,
            "wallet-stale-advance",
            1,
            1,
            Vec::new(),
        ))?;
        assert_eq!(advanced["status"], "APPLIED", "{advanced}");
        let rejected = dispatch(
            handle,
            "COMPLETE_EFFECT",
            Some(complete_args(&prepared["result"], "CONFIRMED", None)),
        )?;
        assert_eq!(rejected["status"], "DEFERRED", "{rejected}");
        assert_eq!(rejected["result"]["result"]["outcome"], "RECOVERY_REQUIRED");
        assert_eq!(rejected["result"]["result"]["compensationAllowed"], true);
        assert_eq!(
            rejected["result"]["result"]["ledgerAppliedAmountMinorUnits"],
            0
        );

        let plan = &prepared["result"]["plan"];
        let compensation = dispatch(
            handle,
            "REQUEST_COMPENSATION",
            Some(json!({
                "expectedGeneration": plan["baseGeneration"],
                "operationId": plan["operationId"],
                "attemptId": plan["attemptId"],
                "idempotencyToken": plan["idempotencyToken"],
                "requestFingerprint": plan["requestFingerprint"],
            })),
        )?;
        assert_eq!(compensation["status"], "PREVIEWED", "{compensation}");
        let dispatch_view = &compensation["result"]["compensation"];
        assert_eq!(dispatch_view["reverseWalletDeltaMinorUnits"], -2_000);
        assert!(dispatch_view["compensationToken"]
            .as_str()
            .is_some_and(|value| value.starts_with("wallet-comp-idem-v1-")));

        let second_request = dispatch(
            handle,
            "REQUEST_COMPENSATION",
            Some(json!({
                "expectedGeneration": plan["baseGeneration"],
                "operationId": plan["operationId"],
                "attemptId": plan["attemptId"],
                "idempotencyToken": plan["idempotencyToken"],
                "requestFingerprint": plan["requestFingerprint"],
            })),
        )?;
        assert_eq!(second_request["status"], "DEFERRED", "{second_request}");
        assert_eq!(
            second_request["result"]["result"]["outcome"],
            "RECOVERY_REQUIRED"
        );
        assert_eq!(
            second_request["result"]["result"]["compensationAllowed"],
            false
        );

        let compensated = dispatch(
            handle,
            "COMPLETE_COMPENSATION",
            Some(json!({
                "expectedGeneration": plan["baseGeneration"],
                "operationId": plan["operationId"],
                "attemptId": plan["attemptId"],
                "idempotencyToken": plan["idempotencyToken"],
                "requestFingerprint": plan["requestFingerprint"],
                "compensationId": dispatch_view["compensationId"],
                "compensationToken": dispatch_view["compensationToken"],
                "outcome": "COMPENSATED",
            })),
        )?;
        assert_eq!(compensated["status"], "DEFERRED", "{compensated}");
        assert_eq!(
            compensated["result"]["result"]["outcome"],
            "RECOVERY_REQUIRED"
        );
        assert_eq!(compensated["result"]["result"]["compensationApplied"], true);
        assert_eq!(
            compensated["result"]["result"]["compensationAllowed"],
            false
        );
        assert_eq!(
            compensated["result"]["result"]["ledgerAppliedAmountMinorUnits"],
            0
        );

        let blocked = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                advanced["sequence"].as_u64().unwrap_or(0),
                "wallet-new-after-recovery",
                "DEPOSIT",
                1_000,
                5_000,
            )),
        )?;
        assert_eq!(blocked["status"], "DEFERRED");
        assert_eq!(blocked["result"]["result"]["outcome"], "RECOVERY_REQUIRED");
        let status = dispatch(handle, "STATUS", None)?;
        assert_eq!(status["result"]["statuses"][0]["kind"], "RECOVERY_REQUIRED");
        assert_eq!(status["result"]["statuses"][0]["compensationApplied"], true);
        let _ = crate::live_runtime_handle::close(handle);
        Ok(())
    }

    #[test]
    fn unknown_host_result_is_fail_closed_without_compensation_or_retry(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let (handle, before) = setup()?;
        let generation = before["generation"].as_str().ok_or("generation missing")?;
        let sequence = before["sequence"].as_u64().ok_or("sequence missing")?;
        let prepared = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                sequence,
                "wallet-deposit-unknown-1",
                "DEPOSIT",
                1_000,
                5_000,
            )),
        )?;
        let unknown = dispatch(
            handle,
            "COMPLETE_EFFECT",
            Some(complete_args(&prepared["result"], "UNKNOWN", None)),
        )?;
        assert_eq!(unknown["status"], "DEFERRED");
        assert_eq!(unknown["result"]["result"]["outcome"], "RECOVERY_REQUIRED");
        assert_eq!(unknown["result"]["result"]["compensationAllowed"], false);
        let plan = &prepared["result"]["plan"];
        let denied = dispatch(
            handle,
            "REQUEST_COMPENSATION",
            Some(json!({
                "expectedGeneration": plan["baseGeneration"],
                "operationId": plan["operationId"],
                "attemptId": plan["attemptId"],
                "idempotencyToken": plan["idempotencyToken"],
                "requestFingerprint": plan["requestFingerprint"],
            })),
        )?;
        assert_eq!(denied["status"], "DEFERRED");
        assert_eq!(denied["result"]["result"]["outcome"], "RECOVERY_REQUIRED");
        assert_eq!(denied["result"]["result"]["compensationApplied"], false);
        let _ = crate::live_runtime_handle::close(handle);
        Ok(())
    }

    #[test]
    fn reloaded_handle_reproduces_same_plan_and_token_for_same_payload(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let (first_handle, first_before) = setup()?;
        let first_generation = first_before["generation"]
            .as_str()
            .ok_or("generation missing")?;
        let first_sequence = first_before["sequence"]
            .as_u64()
            .ok_or("sequence missing")?;
        let first = dispatch(
            first_handle,
            "PREPARE",
            Some(prepare_args(
                first_generation,
                first_sequence,
                "wallet-reload-same-payload",
                "DEPOSIT",
                1_000,
                5_000,
            )),
        )?;
        assert_eq!(first["status"], "PREVIEWED", "{first}");
        let unknown = dispatch(
            first_handle,
            "COMPLETE_EFFECT",
            Some(complete_args(&first["result"], "UNKNOWN", None)),
        )?;
        assert_eq!(unknown["result"]["result"]["outcome"], "RECOVERY_REQUIRED");
        let _ = crate::live_runtime_handle::close(first_handle);

        let (second_handle, second_before) = setup()?;
        let second_generation = second_before["generation"]
            .as_str()
            .ok_or("generation missing")?;
        let second_sequence = second_before["sequence"]
            .as_u64()
            .ok_or("sequence missing")?;
        let second = dispatch(
            second_handle,
            "PREPARE",
            Some(prepare_args(
                second_generation,
                second_sequence,
                "wallet-reload-same-payload",
                "DEPOSIT",
                1_000,
                5_000,
            )),
        )?;
        assert_eq!(second["status"], "PREVIEWED", "{second}");
        assert_eq!(
            second["result"]["plan"]["idempotencyToken"],
            first["result"]["plan"]["idempotencyToken"]
        );
        assert_eq!(
            second["result"]["plan"]["observedWalletBalanceMinorUnits"],
            5_000
        );
        assert_eq!(
            second["result"]["plan"]["expectedWalletBalanceAfterMinorUnits"],
            4_000
        );
        let confirmed = dispatch(
            second_handle,
            "COMPLETE_EFFECT",
            Some(complete_args(&second["result"], "CONFIRMED", None)),
        )?;
        assert_eq!(confirmed["status"], "APPLIED", "{confirmed}");
        assert_eq!(
            confirmed["result"]["result"]["ledgerAppliedAmountMinorUnits"],
            1_000
        );
        let _ = crate::live_runtime_handle::close(second_handle);
        Ok(())
    }

    #[test]
    fn conflicting_reuse_returns_intent_conflict_without_host_action(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let (handle, before) = setup()?;
        let generation = before["generation"].as_str().ok_or("generation missing")?;
        let sequence = before["sequence"].as_u64().ok_or("sequence missing")?;
        let prepared = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                sequence,
                "wallet-intent-conflict",
                "DEPOSIT",
                1_000,
                5_000,
            )),
        )?;
        let conflict = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                sequence,
                "wallet-intent-conflict",
                "DEPOSIT",
                2_000,
                5_000,
            )),
        )?;
        assert_eq!(conflict["status"], "DEFERRED", "{conflict}");
        assert_eq!(conflict["result"]["result"]["outcome"], "INTENT_CONFLICT");
        assert_eq!(
            conflict["result"]["result"]["ledgerAppliedAmountMinorUnits"],
            0
        );
        let confirmed = dispatch(
            handle,
            "COMPLETE_EFFECT",
            Some(complete_args(&prepared["result"], "CONFIRMED", None)),
        )?;
        assert_eq!(confirmed["status"], "APPLIED", "{confirmed}");
        assert_eq!(confirmed["sequence"], sequence + 1);
        let committed_conflict = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                sequence + 1,
                "wallet-intent-conflict",
                "DEPOSIT",
                1_500,
                5_000,
            )),
        )?;
        assert_eq!(
            committed_conflict["result"]["result"]["outcome"], "INTENT_CONFLICT",
            "{committed_conflict}"
        );
        let _ = crate::live_runtime_handle::close(handle);
        Ok(())
    }

    #[test]
    fn mismatched_callback_preserves_pending_lock_and_valid_completion_still_commits(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let (handle, before) = setup()?;
        let generation = before["generation"].as_str().ok_or("generation missing")?;
        let sequence = before["sequence"].as_u64().ok_or("sequence missing")?;
        let prepared = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                sequence,
                "wallet-mismatch-1",
                "DEPOSIT",
                1_000,
                5_000,
            )),
        )?;
        let mut wrong = complete_args(&prepared["result"], "CONFIRMED", None);
        wrong["attemptId"] = json!("wallet-attempt-v1-wrong");
        let rejected = dispatch(handle, "COMPLETE_EFFECT", Some(wrong))?;
        assert_eq!(rejected["status"], "ERROR", "{rejected}");
        assert_eq!(rejected["diagnosticCode"], "SXB-WALLET-CALLBACK-MISMATCH");
        let status = dispatch(handle, "STATUS", None)?;
        assert_eq!(
            status["result"]["statuses"][0]["kind"],
            "HOST_EFFECT_PENDING"
        );

        let completed = dispatch(
            handle,
            "COMPLETE_EFFECT",
            Some(complete_args(&prepared["result"], "CONFIRMED", None)),
        )?;
        assert_eq!(completed["status"], "APPLIED", "{completed}");
        assert_eq!(completed["sequence"], sequence + 1);
        assert_eq!(
            completed["result"]["result"]["ledgerAppliedAmountMinorUnits"],
            1_000
        );
        let _ = crate::live_runtime_handle::close(handle);
        Ok(())
    }

    #[test]
    fn repayment_without_liabilities_returns_nothing_to_repay_without_host_effect(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let (handle, before) = setup()?;
        let generation = before["generation"].as_str().ok_or("generation missing")?;
        let sequence = before["sequence"].as_u64().ok_or("sequence missing")?;
        let prepared = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                sequence,
                "wallet-repay-empty-1",
                "REPAYMENT",
                1_000,
                5_000,
            )),
        )?;
        assert_eq!(prepared["status"], "DEFERRED", "{prepared}");
        assert_eq!(prepared["result"]["result"]["outcome"], "NOTHING_TO_REPAY");
        assert_eq!(prepared["result"]["result"]["plannedTransferMinorUnits"], 0);
        let _ = crate::live_runtime_handle::close(handle);
        Ok(())
    }

    #[test]
    fn bad_fences_account_and_amounts_fail_before_planning(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let (handle, before) = setup()?;
        let generation = before["generation"].as_str().ok_or("generation missing")?;
        let sequence = before["sequence"].as_u64().ok_or("sequence missing")?;
        let wrong_sequence = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                sequence + 1,
                "wallet-bad-fence",
                "DEPOSIT",
                1_000,
                5_000,
            )),
        )?;
        assert_eq!(wrong_sequence["status"], "ERROR");
        assert_eq!(wrong_sequence["diagnosticCode"], "SXB-LIVE-HANDLE-SEQUENCE");
        let mut unknown_account = prepare_args(
            generation,
            sequence,
            "wallet-bad-account",
            "DEPOSIT",
            1_000,
            5_000,
        );
        unknown_account["accountId"] = json!("acct-missing");
        let account = dispatch(handle, "PREPARE", Some(unknown_account))?;
        assert_eq!(account["status"], "ERROR");
        let zero = dispatch(
            handle,
            "PREPARE",
            Some(prepare_args(
                generation,
                sequence,
                "wallet-zero",
                "DEPOSIT",
                0,
                5_000,
            )),
        )?;
        assert_eq!(zero["status"], "ERROR");
        assert_eq!(zero["diagnosticCode"], "SXB-WALLET-INVALID-REQUEST");
        let after = response(&crate::live_runtime_handle::snapshot(handle))?;
        assert_eq!(after["result"], before["result"]);
        let _ = crate::live_runtime_handle::close(handle);
        Ok(())
    }

    #[test]
    fn wallet_operation_rejects_a_non_owner_thread() -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let (handle, _) = setup()?;
        let encoded = std::thread::spawn(move || {
            dispatch_live_runtime_buffer_operation(
                handle,
                crate::LIVE_BUFFER_OPERATION_WALLET_SHORT_TRANSACTION,
                "{\"action\":\"STATUS\"}",
            )
        })
        .join()
        .map_err(|_| "wallet thread test panicked")?
        .map_err(|status| format!("wallet thread opcode returned status {status}"))?;
        let result = response(&encoded)?;
        assert_eq!(result["status"], "ERROR");
        assert_eq!(result["diagnosticCode"], "SXB-LIVE-HANDLE-THREAD");
        let _ = crate::live_runtime_handle::close(handle);
        Ok(())
    }
}
