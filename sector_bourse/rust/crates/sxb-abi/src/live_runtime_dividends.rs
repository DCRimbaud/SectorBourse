//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_dividends.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   在 live handle 上承载 NPC 分红 runtime 的安装、公告、记录日冻结、服务日推进、
//!   支付批次读取、账本原子结算、终止支付和规范快照读取。分红领域状态由 sxb-corporate
//!   持有，账本与 runtime 联合提交由 sxb-application 持有；本模块只做协议与 sequence 栅栏。
//!
//! 边界与不变量：
//!   支付命令不接受调用方提交的 claim 金额，只接受 claimId 并从当前支付批次取 remainingAmount。
//!   generation/sequence 必须匹配；读取不推进 sequence；支付时账本与分红候选由 handle 的
//!   统一 committed state 一次发布，失败命令不能留下任一域半状态。
//!
//! 已知风险：
//!   分红 runtime 目前仍由 handle 单独承载，尚未进入 HISTORY 六域 owner part；正式保存必须
//!   在上层完成 runtime 快照与账本提交的同代保存栅栏。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use super::{
    attach_observation, commit_committed_candidate, fence, fence_generation, guarded,
    parse_request, run_handle, HandleEntry, LiveFailure, LiveHandleResponse, Observation,
    SharedDividendRuntime, MAX_ACTIVE_DIVIDEND_RUNTIME_BYTES,
};
use serde::Deserialize;
use serde_json::{json, Value};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, Weak};
use sxb_application::LiveCashStockRuntimeV1;
use sxb_corporate::{
    decode_dividend_runtime_snapshot, encode_dividend_runtime_snapshot, DividendActionV1,
    DividendClaimV1, DividendPaymentItemV1, DividendPaymentReceiptV1, DividendPaymentStatusV1,
    DividendPositionSnapshotV1, DividendRuntimeOutcomeV1, DividendRuntimeOwnerV1,
};
use sxb_types::Money;

const MAX_DIVIDEND_RUNTIME_JSON_CHARACTERS: usize = 64 * 1024 * 1024;
static DIVIDEND_RUNTIMES: OnceLock<
    Mutex<std::collections::BTreeMap<String, Weak<SharedDividendRuntime>>>,
> = OnceLock::new();

/// 执行一条分红 runtime 命令。
pub(crate) fn dividend_command(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedDividendCommandRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence_generation(entry, &request.expected_generation, &before)?;
            let expected_sequence = request.expected_sequence;
            if expected_sequence != entry.sequence
                && expected_sequence.checked_add(1) != Some(entry.sequence)
            {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-HANDLE-SEQUENCE",
                    before,
                ));
            }

            if request.kind == "INSTALL_SNAPSHOT" {
                let source = request.runtime_json.ok_or_else(|| {
                    LiveFailure::with_observation("SXB-LIVE-DIVIDEND", before.clone())
                        .diagnostic_with("INSTALL_SNAPSHOT requires runtimeJson")
                })?;
                let runtime = decode_dividend_runtime_snapshot(&source).map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-DIVIDEND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
                require_initialized_runtime(&runtime, &before)?;
                return publish_dividend_runtime(
                    handle_id,
                    entry,
                    before,
                    runtime,
                    expected_sequence,
                    DividendPublishPayload {
                        status: "DIVIDEND_RUNTIME_INSTALLED",
                        result: json!({}),
                        runtime_override: None,
                    },
                );
            }

            if request.kind == "INITIALIZE_RUNTIME" {
                let mut runtime = DividendRuntimeOwnerV1::new(required(
                    request.runtime_id.clone(),
                    "runtimeId",
                    &before,
                )?)
                .map_err(|error| dividend_failure(error, &before))?;
                if let Some(service_day) = request.service_day {
                    runtime
                        .advance_to(service_day)
                        .map_err(|error| dividend_failure(error, &before))?;
                }
                return publish_dividend_runtime(
                    handle_id,
                    entry,
                    before,
                    runtime,
                    expected_sequence,
                    DividendPublishPayload {
                        status: "DIVIDEND_RUNTIME_INITIALIZED",
                        result: json!({}),
                        runtime_override: None,
                    },
                );
            }

            let mut candidate = entry
                .committed
                .dividend_runtime
                .as_ref()
                .map(|shared| shared.owner.clone())
                .ok_or_else(|| {
                    LiveFailure::with_observation(
                        "SXB-LIVE-DIVIDEND-RUNTIME-REQUIRED",
                        before.clone(),
                    )
                    .diagnostic_with("dividend runtime must be initialized first")
                })?;
            let result = apply_command(&mut candidate, &request, &before)?;
            if request.kind == "SETTLE_PAYMENT" {
                let claim_id = required(request.claim_id.clone(), "claimId", &before)?;
                if let Some(receipt) = candidate.payment_receipt(&claim_id) {
                    if receipt.status() == DividendPaymentStatusV1::Paid {
                        let transaction_id = receipt.ledger_transaction_id().ok_or_else(|| {
                            invalid_request(
                                "paid dividend receipt has no ledger transaction",
                                &before,
                            )
                        })?;
                        let claim = candidate.registry().claim(&claim_id).ok_or_else(|| {
                            invalid_request("paid dividend claim is missing", &before)
                        })?;
                        if entry
                            .committed
                            .runtime
                            .ledger()
                            .find_committed_transaction(claim.account_id(), transaction_id)
                            .is_none()
                        {
                            return Err(invalid_request(
                                "paid dividend receipt ledger transaction is missing",
                                &before,
                            ));
                        }
                        return Ok(LiveHandleResponse::success(
                            "DIVIDEND_PAYMENT_SETTLED",
                            handle_id,
                            before,
                            Some(json!({
                                "ledgerStatus": "REPLAYED",
                                "claimId": claim_id,
                                "paymentAmountMinorUnits": receipt.payment_amount().minor_units(),
                            })),
                            None,
                        ));
                    }
                }
                let item = find_payment_item(&candidate, &request, &before)?;
                let account_id = item.account_id().to_owned();
                let mut runtime_candidate = entry.committed.runtime.clone();
                let ledger_result = runtime_candidate
                    .settle_dividend_payment(&mut candidate, &item)
                    .map_err(|error| {
                        LiveFailure::with_observation(
                            "SXB-LIVE-DIVIDEND-SETTLEMENT",
                            before.clone(),
                        )
                        .diagnostic_with(format!("{account_id}: {error}"))
                    })?;
                return publish_dividend_runtime(
                    handle_id,
                    entry,
                    before,
                    candidate,
                    expected_sequence,
                    DividendPublishPayload {
                        status: "DIVIDEND_PAYMENT_SETTLED",
                        result: json!({
                            "ledgerStatus": match ledger_result {
                                sxb_ledger::CommitResult::Committed => "COMMITTED",
                                sxb_ledger::CommitResult::Replayed => "REPLAYED",
                            },
                            "claimId": item.claim_id(),
                            "paymentAmountMinorUnits": item.remaining_amount().minor_units(),
                        }),
                        runtime_override: Some(runtime_candidate),
                    },
                );
            }
            publish_dividend_runtime(
                handle_id,
                entry,
                before,
                candidate,
                expected_sequence,
                DividendPublishPayload {
                    status: "DIVIDEND_COMMAND_APPLIED",
                    result,
                    runtime_override: None,
                },
            )
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

/// 读取分红 runtime canonical snapshot。
pub(crate) fn read_dividend_snapshot(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedDividendReadRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let Some(shared) = entry.committed.dividend_runtime.as_ref() else {
                return Ok(LiveHandleResponse::success(
                    "NO_DIVIDEND_RUNTIME",
                    handle_id,
                    before,
                    None,
                    None,
                ));
            };
            let runtime_json = encode_dividend_runtime_snapshot(&shared.owner)
                .map_err(|error| dividend_failure(error, &before))?;
            require_payload_size(&runtime_json, &before)?;
            Ok(LiveHandleResponse::success(
                "DIVIDEND_RUNTIME_SNAPSHOT",
                handle_id,
                before,
                Some(json!({
                    "runtimeJson": runtime_json,
                    "runtimeStateHash": shared.owner.state_hash(),
                    "serviceDay": shared.owner.service_day(),
                    "runtimeSchemaVersion": sxb_corporate::DIVIDEND_RUNTIME_SCHEMA_VERSION,
                })),
                None,
            ))
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

/// 读取公告、claim、支付回执和当前支付批次。
pub(crate) fn read_dividend_view(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedDividendViewRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let Some(shared) = entry.committed.dividend_runtime.as_ref() else {
                return Ok(LiveHandleResponse::success(
                    "NO_DIVIDEND_RUNTIME",
                    handle_id,
                    before,
                    None,
                    None,
                ));
            };
            let owner = &shared.owner;
            let actions = owner
                .registry()
                .actions()
                .values()
                .map(action_view)
                .collect::<Vec<_>>();
            let claims = owner
                .registry()
                .claims()
                .values()
                .map(claim_view)
                .collect::<Vec<_>>();
            let receipts = owner
                .payment_receipts()
                .values()
                .map(receipt_view)
                .collect::<Vec<_>>();
            let mut payment_items = Vec::new();
            for action in owner.registry().actions().values() {
                if let Ok(batch) = owner.prepare_payment_batch(action.action_id()) {
                    for item in batch.items() {
                        payment_items.push(payment_item_view(item));
                    }
                }
            }
            Ok(LiveHandleResponse::success(
                "DIVIDEND_VIEW",
                handle_id,
                before,
                Some(json!({
                    "runtimeStateHash": owner.state_hash(),
                    "serviceDay": owner.service_day(),
                    "actions": actions,
                    "claims": claims,
                    "paymentReceipts": receipts,
                    "paymentItems": payment_items,
                    "activeScenario": request.active_scenario,
                })),
                None,
            ))
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn apply_command(
    runtime: &mut DividendRuntimeOwnerV1,
    request: &FencedDividendCommandRequest,
    before: &Observation,
) -> Result<Value, LiveFailure> {
    match request.kind.as_str() {
        "REGISTER_ACTION" => {
            let action = DividendActionV1::new(
                required(request.action_id.clone(), "actionId", before)?,
                required(request.company_id.clone(), "companyId", before)?,
                required(request.instrument_id.clone(), "instrumentId", before)?,
                required_u64(request.announce_day, "announceDay", before)?,
                required_u64(request.record_day, "recordDay", before)?,
                required_u64(request.ex_day, "exDay", before)?,
                required_u64(request.pay_day, "payDay", before)?,
                Money::from_minor_units(required_i64(
                    request.amount_per_share_minor_units,
                    "amountPerShareMinorUnits",
                    before,
                )?),
            )
            .map_err(|error| dividend_failure(error, before))?;
            let result = runtime
                .register_action(action)
                .map_err(|error| dividend_failure(error, before))?;
            Ok(json!({
                "actionId": result.action().action_id(),
                "status": result.action().status().persisted_name(),
                "outcome": outcome_name(result.outcome()),
            }))
        }
        "CANCEL_ACTION" => {
            let service_day = runtime.service_day().ok_or_else(|| {
                LiveFailure::with_observation("SXB-LIVE-DIVIDEND-RUNTIME-REQUIRED", before.clone())
            })?;
            let result = runtime
                .cancel_action(
                    &required(request.action_id.clone(), "actionId", before)?,
                    service_day,
                )
                .map_err(|error| dividend_failure(error, before))?;
            Ok(json!({
                "actionId": result.action().action_id(),
                "status": result.action().status().persisted_name(),
                "outcome": outcome_name(result.outcome()),
            }))
        }
        "ADVANCE_TO" => {
            let result = runtime
                .advance_to(required_u64(request.service_day, "serviceDay", before)?)
                .map_err(|error| dividend_failure(error, before))?;
            Ok(json!({
                "previousDay": result.previous_day(),
                "currentDay": result.current_day(),
                "newlyPayableActionIds": result.newly_payable_action_ids(),
            }))
        }
        "FREEZE_RECORD_DAY" => {
            let positions = request
                .positions
                .clone()
                .ok_or_else(|| invalid_request("positions are required", before))?;
            let result = runtime
                .freeze_record_day(
                    &required(request.action_id.clone(), "actionId", before)?,
                    required_u64(request.record_day, "recordDay", before)?,
                    &positions,
                )
                .map_err(|error| dividend_failure(error, before))?;
            Ok(json!({
                "receiptHash": result.receipt().receipt_hash(),
                "claimIds": result.receipt().claim_ids(),
                "outcome": outcome_name(result.outcome()),
                "claimCount": result.claims().len(),
            }))
        }
        "PREPARE_PAYMENT_BATCH" => {
            let batch = runtime
                .prepare_payment_batch(&required(request.action_id.clone(), "actionId", before)?)
                .map_err(|error| dividend_failure(error, before))?;
            Ok(json!({
                "batchId": batch.batch_id(),
                "batchHash": batch.batch_hash(),
                "actionId": batch.action_id(),
                "items": batch.items().iter().map(payment_item_view).collect::<Vec<_>>(),
            }))
        }
        "MARK_ACTION_PAID" => {
            let service_day = runtime.service_day().ok_or_else(|| {
                LiveFailure::with_observation("SXB-LIVE-DIVIDEND-RUNTIME-REQUIRED", before.clone())
            })?;
            let result = runtime
                .mark_action_paid(
                    &required(request.action_id.clone(), "actionId", before)?,
                    service_day,
                )
                .map_err(|error| dividend_failure(error, before))?;
            Ok(json!({
                "actionId": result.action().action_id(),
                "status": result.action().status().persisted_name(),
                "outcome": outcome_name(result.outcome()),
            }))
        }
        "SETTLE_PAYMENT" => {
            // 本命令只通过校验并返回空响应；实际结算由同一个 handle 在命令返回后执行。
            Ok(json!({}))
        }
        _ => Err(invalid_request("unknown dividend command", before)),
    }
}

fn find_payment_item(
    runtime: &DividendRuntimeOwnerV1,
    request: &FencedDividendCommandRequest,
    before: &Observation,
) -> Result<DividendPaymentItemV1, LiveFailure> {
    let claim_id = required(request.claim_id.clone(), "claimId", before)?;
    let claim = runtime.registry().claim(&claim_id).ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-DIVIDEND", before.clone())
            .diagnostic_with("claimId is not registered")
    })?;
    let batch = runtime
        .prepare_payment_batch(claim.action_id())
        .map_err(|error| dividend_failure(error, before))?;
    batch
        .items()
        .iter()
        .find(|item| item.claim_id() == claim_id)
        .cloned()
        .ok_or_else(|| {
            LiveFailure::with_observation("SXB-LIVE-DIVIDEND", before.clone())
                .diagnostic_with("claim is not in the current payment batch")
        })
}

fn require_initialized_runtime(
    runtime: &DividendRuntimeOwnerV1,
    before: &Observation,
) -> Result<(), LiveFailure> {
    if runtime.service_day().is_none() {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-DIVIDEND-RUNTIME-REQUIRED",
            before.clone(),
        )
        .diagnostic_with("dividend runtime must contain a service day"));
    }
    Ok(())
}

fn action_view(value: &DividendActionV1) -> Value {
    json!({
        "actionId": value.action_id(),
        "companyId": value.company_id(),
        "instrumentId": value.instrument_id(),
        "announceDay": value.announce_day(),
        "recordDay": value.record_day(),
        "exDay": value.ex_day(),
        "payDay": value.pay_day(),
        "amountPerShareMinorUnits": value.amount_per_share().minor_units(),
        "status": value.status().persisted_name(),
        "actionHash": value.action_hash(),
    })
}

fn claim_view(value: &DividendClaimV1) -> Value {
    json!({
        "claimId": value.claim_id(),
        "actionId": value.action_id(),
        "accountId": value.account_id(),
        "instrumentId": value.instrument_id(),
        "quantityUnits": value.quantity_units(),
        "direction": value.direction().persisted_name(),
        "amountMinorUnits": value.amount().minor_units(),
        "recordDay": value.record_day(),
        "claimHash": value.claim_hash(),
    })
}

fn receipt_view(value: &DividendPaymentReceiptV1) -> Value {
    json!({
        "claimId": value.claim_id(),
        "actionId": value.action_id(),
        "ledgerTransactionId": value.ledger_transaction_id(),
        "status": value.status().persisted_name(),
        "previousCumulativePaidMinorUnits": value.previous_cumulative_paid_amount().minor_units(),
        "paymentAmountMinorUnits": value.payment_amount().minor_units(),
        "cumulativePaidMinorUnits": value.cumulative_paid_amount().minor_units(),
        "remainingAmountMinorUnits": value.remaining_amount().minor_units(),
        "observedDay": value.observed_day(),
        "receiptHash": value.receipt_hash(),
    })
}

fn payment_item_view(value: &DividendPaymentItemV1) -> Value {
    json!({
        "claimId": value.claim_id(),
        "actionId": value.action_id(),
        "accountId": value.account_id(),
        "instrumentId": value.instrument_id(),
        "direction": value.direction().persisted_name(),
        "claimAmountMinorUnits": value.claim_amount().minor_units(),
        "cumulativePaidMinorUnits": value.cumulative_paid_amount().minor_units(),
        "remainingAmountMinorUnits": value.remaining_amount().minor_units(),
        "ledgerSource": value.ledger_source(),
        "claimHash": value.claim_hash(),
    })
}

struct DividendPublishPayload {
    status: &'static str,
    result: Value,
    runtime_override: Option<LiveCashStockRuntimeV1>,
}

fn publish_dividend_runtime(
    handle_id: u64,
    entry: &mut HandleEntry,
    before: Observation,
    runtime: DividendRuntimeOwnerV1,
    expected_sequence: u64,
    payload: DividendPublishPayload,
) -> Result<LiveHandleResponse, LiveFailure> {
    let DividendPublishPayload {
        status,
        mut result,
        runtime_override,
    } = payload;
    let encoded = encode_dividend_runtime_snapshot(&runtime)
        .map_err(|error| dividend_failure(error, &before))?;
    require_payload_size(&encoded, &before)?;
    if let Some(object) = result.as_object_mut() {
        object.insert("runtimeStateHash".to_owned(), json!(runtime.state_hash()));
        object.insert("serviceDay".to_owned(), json!(runtime.service_day()));
    }
    let shared = if let Some(existing) = entry
        .committed
        .dividend_runtime
        .as_ref()
        .filter(|existing| existing.owner == runtime)
    {
        existing.clone()
    } else {
        share_dividend_runtime(
            runtime,
            encoded.len(),
            entry.committed.dividend_runtime.as_ref(),
        )
        .map_err(|failure| attach_observation(failure, &before))?
    };
    let mut candidate = entry.committed.clone();
    candidate.dividend_runtime = Some(shared);
    if let Some(runtime_override) = runtime_override {
        candidate.runtime = runtime_override;
    }
    if candidate.state_hash()? == before.state_hash {
        return Ok(LiveHandleResponse::success(
            "UNCHANGED",
            handle_id,
            before,
            Some(result),
            None,
        ));
    }
    if expected_sequence != entry.sequence {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-HANDLE-SEQUENCE",
            before,
        ));
    }
    commit_committed_candidate(handle_id, entry, candidate, before, status, result, None)
}

pub(super) fn share_dividend_runtime(
    owner: DividendRuntimeOwnerV1,
    canonical_bytes: usize,
    replaced: Option<&Arc<SharedDividendRuntime>>,
) -> Result<Arc<SharedDividendRuntime>, LiveFailure> {
    let state_hash = owner.state_hash().to_owned();
    let mut runtimes = lock_dividend_runtimes();
    runtimes.retain(|_, value| value.strong_count() > 0);
    if let Some(existing) = runtimes.get(&state_hash).and_then(Weak::upgrade) {
        if existing.owner == owner {
            return Ok(existing);
        }
        return Err(LiveFailure::new("SXB-LIVE-DIVIDEND-HASH"));
    }
    let mut active_bytes = 0usize;
    for value in runtimes.values().filter_map(Weak::upgrade) {
        active_bytes = active_bytes
            .checked_add(value.canonical_bytes)
            .ok_or_else(|| LiveFailure::new("SXB-LIVE-DIVIDEND-CAPACITY"))?;
    }
    let replaced_bytes = replaced
        .filter(|value| Arc::strong_count(value) == 1)
        .map_or(0, |value| value.canonical_bytes);
    let next_bytes = active_bytes
        .checked_sub(replaced_bytes)
        .and_then(|value| value.checked_add(canonical_bytes))
        .ok_or_else(|| LiveFailure::new("SXB-LIVE-DIVIDEND-CAPACITY"))?;
    if next_bytes > MAX_ACTIVE_DIVIDEND_RUNTIME_BYTES {
        return Err(LiveFailure::new("SXB-LIVE-DIVIDEND-CAPACITY"));
    }
    let shared = Arc::new(SharedDividendRuntime {
        owner,
        canonical_bytes,
    });
    runtimes.insert(state_hash, Arc::downgrade(&shared));
    Ok(shared)
}

fn lock_dividend_runtimes(
) -> MutexGuard<'static, std::collections::BTreeMap<String, Weak<SharedDividendRuntime>>> {
    match dividend_runtimes().lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    }
}

fn dividend_runtimes(
) -> &'static Mutex<std::collections::BTreeMap<String, Weak<SharedDividendRuntime>>> {
    DIVIDEND_RUNTIMES.get_or_init(|| Mutex::new(std::collections::BTreeMap::new()))
}

fn required(
    value: Option<String>,
    label: &'static str,
    before: &Observation,
) -> Result<String, LiveFailure> {
    value.ok_or_else(|| invalid_request(format!("{label} is required"), before))
}

fn required_i64(
    value: Option<i64>,
    label: &'static str,
    before: &Observation,
) -> Result<i64, LiveFailure> {
    value.ok_or_else(|| invalid_request(format!("{label} is required"), before))
}

fn required_u64(
    value: Option<u64>,
    label: &'static str,
    before: &Observation,
) -> Result<u64, LiveFailure> {
    value.ok_or_else(|| invalid_request(format!("{label} is required"), before))
}

fn dividend_failure(error: impl std::fmt::Display, before: &Observation) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-DIVIDEND", before.clone())
        .diagnostic_with(error.to_string())
}

fn invalid_request(message: impl Into<String>, before: &Observation) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-DIVIDEND", before.clone()).diagnostic_with(message)
}

fn require_payload_size(source: &str, before: &Observation) -> Result<(), LiveFailure> {
    if source.len() > MAX_DIVIDEND_RUNTIME_JSON_CHARACTERS {
        return Err(invalid_request("dividend runtime exceeds 64 MiB", before));
    }
    Ok(())
}

fn outcome_name(outcome: DividendRuntimeOutcomeV1) -> &'static str {
    match outcome {
        DividendRuntimeOutcomeV1::Applied => "APPLIED",
        DividendRuntimeOutcomeV1::Replayed => "REPLAYED",
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedDividendCommandRequest {
    expected_generation: String,
    expected_sequence: u64,
    kind: String,
    runtime_json: Option<String>,
    runtime_id: Option<String>,
    service_day: Option<u64>,
    action_id: Option<String>,
    company_id: Option<String>,
    instrument_id: Option<String>,
    announce_day: Option<u64>,
    record_day: Option<u64>,
    ex_day: Option<u64>,
    pay_day: Option<u64>,
    amount_per_share_minor_units: Option<i64>,
    positions: Option<DividendPositionSnapshotV1>,
    claim_id: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedDividendReadRequest {
    expected_generation: String,
    expected_sequence: u64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedDividendViewRequest {
    expected_generation: String,
    expected_sequence: u64,
    active_scenario: Option<String>,
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dispatch_live_runtime_buffer_operation;
    use serde_json::{json, Value};

    const CONFIG: &str =
        include_str!("../../../fixtures/live-runtime/live-cash-stock-config-v1.json");

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn handle(value: &Value) -> Result<u64, Box<dyn std::error::Error>> {
        value["handleId"]
            .as_u64()
            .ok_or_else(|| "handleId is missing".into())
    }

    fn command(
        generation: &str,
        sequence: u64,
        body: Value,
    ) -> Result<String, Box<dyn std::error::Error>> {
        let mut value = body;
        value["expectedGeneration"] = json!(generation);
        value["expectedSequence"] = json!(sequence);
        Ok(serde_json::to_string(&value)?)
    }

    #[test]
    fn dividend_runtime_register_freeze_pay_and_snapshot_round_trip(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize(CONFIG))?;
        let handle_id = handle(&initialized)?;
        let pure_runtime_state_hash = initialized["stateHash"]
            .as_str()
            .ok_or("initial stateHash is missing")?
            .to_owned();
        let generation = "0000000001";
        let init = command(
            generation,
            0,
            json!({
                "kind": "INITIALIZE_RUNTIME",
                "runtimeId": "dividend-abi-runtime",
                "serviceDay": 0
            }),
        )?;
        let initialized_dividend = response(
            &dispatch_live_runtime_buffer_operation(handle_id, 42, &init)
                .map_err(|status| format!("dividend command dispatch failed: {status}"))?,
        )?;
        assert_eq!(
            initialized_dividend["status"],
            "DIVIDEND_RUNTIME_INITIALIZED"
        );
        let initialized_dividend_hash = initialized_dividend["stateHash"]
            .as_str()
            .ok_or("initialized dividend stateHash is missing")?
            .to_owned();
        assert_ne!(initialized_dividend_hash, pure_runtime_state_hash);
        let register = command(
            generation,
            1,
            json!({
                "kind": "REGISTER_ACTION",
                "actionId": "dividend-abi-action",
                "companyId": "company-abi",
                "instrumentId": "equity:aaa",
                "announceDay": 0,
                "recordDay": 0,
                "exDay": 1,
                "payDay": 1,
                "amountPerShareMinorUnits": 1
            }),
        )?;
        let registered = response(
            &dispatch_live_runtime_buffer_operation(handle_id, 42, &register)
                .map_err(|status| format!("dividend command dispatch failed: {status}"))?,
        )?;
        assert_eq!(registered["status"], "DIVIDEND_COMMAND_APPLIED");
        let freeze = command(
            generation,
            2,
            json!({
                "kind": "FREEZE_RECORD_DAY",
                "actionId": "dividend-abi-action",
                "recordDay": 0,
                "positions": {"equity:aaa": {"acct-alpha": 100}}
            }),
        )?;
        let frozen = response(
            &dispatch_live_runtime_buffer_operation(handle_id, 42, &freeze)
                .map_err(|status| format!("dividend command dispatch failed: {status}"))?,
        )?;
        assert_eq!(frozen["status"], "DIVIDEND_COMMAND_APPLIED");
        assert_eq!(
            frozen["result"]["claimIds"].as_array().map(Vec::len),
            Some(1)
        );
        let advance = command(generation, 3, json!({"kind":"ADVANCE_TO","serviceDay":1}))?;
        let advanced = response(
            &dispatch_live_runtime_buffer_operation(handle_id, 42, &advance)
                .map_err(|status| format!("dividend command dispatch failed: {status}"))?,
        )?;
        let before_settlement_hash = advanced["stateHash"]
            .as_str()
            .ok_or("advanced stateHash is missing")?
            .to_owned();
        assert_ne!(before_settlement_hash, initialized_dividend_hash);
        let view = json!({
            "expectedGeneration": generation,
            "expectedSequence": 4
        })
        .to_string();
        let view_response = response(
            &dispatch_live_runtime_buffer_operation(handle_id, 44, &view)
                .map_err(|status| format!("dividend command dispatch failed: {status}"))?,
        )?;
        let claim_id = view_response["result"]["paymentItems"][0]["claimId"]
            .as_str()
            .ok_or("payment item claimId is missing")?
            .to_owned();
        let settle = command(
            generation,
            4,
            json!({"kind":"SETTLE_PAYMENT","claimId":claim_id}),
        )?;
        let settled = response(
            &dispatch_live_runtime_buffer_operation(handle_id, 42, &settle)
                .map_err(|status| format!("dividend command dispatch failed: {status}"))?,
        )?;
        assert_eq!(settled["status"], "DIVIDEND_PAYMENT_SETTLED");
        assert_ne!(settled["stateHash"], before_settlement_hash);
        assert_eq!(
            settled["result"]["paymentAmountMinorUnits"].as_i64(),
            Some(100)
        );
        let replay = command(
            generation,
            4,
            json!({"kind":"SETTLE_PAYMENT","claimId":settled["result"]["claimId"]}),
        )?;
        let replayed = response(
            &dispatch_live_runtime_buffer_operation(handle_id, 42, &replay)
                .map_err(|status| format!("dividend command dispatch failed: {status}"))?,
        )?;
        assert_eq!(replayed["status"], "DIVIDEND_PAYMENT_SETTLED");
        assert_eq!(replayed["result"]["ledgerStatus"], "REPLAYED");
        assert_eq!(replayed["stateHash"], settled["stateHash"]);
        let snapshot_request = json!({
            "expectedGeneration": generation,
            "expectedSequence": 5
        })
        .to_string();
        let snapshot = response(
            &dispatch_live_runtime_buffer_operation(handle_id, 43, &snapshot_request)
                .map_err(|status| format!("dividend command dispatch failed: {status}"))?,
        )?;
        assert_eq!(snapshot["status"], "DIVIDEND_RUNTIME_SNAPSHOT");
        assert_eq!(snapshot["stateHash"], settled["stateHash"]);
        let runtime_json = snapshot["result"]["runtimeJson"]
            .as_str()
            .ok_or("dividend runtimeJson is missing")?;
        let decoded = decode_dividend_runtime_snapshot(runtime_json)?;
        assert_eq!(decoded.service_day(), Some(1));
        Ok(())
    }
}
