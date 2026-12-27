//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_dividends.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   在 live handle 上承载 NPC 分红 runtime 的安装、公告、记录日冻结、服务日推进、
//!   月度模拟股息域领取、支付批次读取、账本原子结算、终止支付和规范快照读取。分红领域状态
//!   由 sxb-corporate 持有，账本与 runtime 联合提交由 sxb-application 持有；本模块只做协议、
//!   严格投影和 sequence 栅栏。
//!
//! 边界与不变量：
//!   支付命令不接受调用方提交的 claim 金额，只接受 claimId 并从当前支付批次取 remainingAmount。
//!   generation/sequence 必须匹配；读取不推进 sequence；支付时账本与分红候选由 handle 的
//!   统一 committed state 一次发布，失败命令不能留下任一域半状态。
//!
//! 已知风险：
//!   真实 Campaign 月结与 Rust 现金账本分属两个宿主提交域，唯一入账域由本模块的持久化 claim
//!   保证；跨进程崩溃和原版月报结算时序仍需在可丢弃存档中批量验收。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

use super::attach_observation;
#[cfg(test)]
use super::{commit_committed_candidate, guarded, parse_request, LiveHandleResponse};
use super::{
    commit_committed_candidate_typed, fence, fence_generation, run_handle, HandleEntry,
    LiveFailure, Observation, SharedDividendRuntime, MAX_ACTIVE_DIVIDEND_RUNTIME_BYTES,
};
use serde::{Deserialize, Serialize};
#[cfg(test)]
use serde_json::{json, Value};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, Weak};
use sxb_application::{
    default_monthly_dividend_income_projection, model_monthly_income_minor_units,
    project_monthly_dividend_income, project_monthly_operating_dividend_income,
    LiveCashStockRuntimeV1, MonthlyDividendCompanyInputV1, MonthlyDividendMarkInputV1,
    MonthlyDividendPositionInputV1,
};
use sxb_corporate::{
    decode_dividend_runtime_snapshot_binary, encode_dividend_runtime_snapshot_binary,
    resolve_monthly_report_period, DividendActionV1, DividendClaimV1,
    DividendMonthlyReportClaimLineV1, DividendPaymentItemV1, DividendPaymentReceiptV1,
    DividendPaymentStatusV1, DividendPositionSnapshotV1, DividendRuntimeOutcomeV1,
    DividendRuntimeOwnerV1,
};
use sxb_types::Money;

const MAX_DIVIDEND_RUNTIME_JSON_CHARACTERS: usize = 64 * 1024 * 1024;
static DIVIDEND_RUNTIMES: OnceLock<
    Mutex<std::collections::BTreeMap<String, Weak<SharedDividendRuntime>>>,
> = OnceLock::new();

/// 执行一条分红 runtime 命令。
#[cfg(test)]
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
                let source = request.runtime_snapshot.ok_or_else(|| {
                    LiveFailure::with_observation("SXB-LIVE-DIVIDEND", before.clone())
                        .diagnostic_with("INSTALL_SNAPSHOT requires runtimeSnapshot")
                })?;
                let runtime =
                    decode_dividend_runtime_snapshot_binary(&source).map_err(|error| {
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
                        result: DividendCommandResult {
                            kind: request.kind.clone(),
                            ..DividendCommandResult::default()
                        },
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
                        result: DividendCommandResult {
                            kind: request.kind.clone(),
                            ..DividendCommandResult::default()
                        },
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
            let company_inputs = if matches!(
                request.kind.as_str(),
                "CLAIM_MONTHLY_REPORT_INCOME" | "PREVIEW_MONTHLY_REPORT_INCOME"
            ) {
                monthly_dividend_company_inputs(entry)?
            } else {
                Vec::new()
            };
            let mut result = apply_command(&mut candidate, &request, &before, &company_inputs)?;
            if request.kind == "PREVIEW_MONTHLY_REPORT_INCOME" {
                let output = serde_json::to_value(result)
                    .map_err(|error| dividend_failure(error.to_string(), &before))?;
                return Ok(LiveHandleResponse::success(
                    "UNCHANGED",
                    handle_id,
                    before,
                    Some(output),
                    None,
                ));
            }
            let runtime_override = if request.kind == "CLAIM_MONTHLY_REPORT_INCOME" {
                apply_monthly_report_debt_offset(
                    &entry.committed.runtime,
                    entry.committed.market.view(),
                    &request,
                    &before,
                    &mut result,
                )?
            } else {
                None
            };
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
                        let result = DividendCommandResult {
                            kind: request.kind.clone(),
                            ledger_status: Some("REPLAYED".to_owned()),
                            claim_id: Some(claim_id),
                            payment_amount_minor_units: Some(
                                receipt.payment_amount().minor_units(),
                            ),
                            ..DividendCommandResult::default()
                        };
                        let output = serde_json::to_value(result)
                            .map_err(|error| dividend_failure(error, &before))?;
                        return Ok(LiveHandleResponse::success(
                            "DIVIDEND_PAYMENT_SETTLED",
                            handle_id,
                            before,
                            Some(output),
                            None,
                        ));
                    }
                }
                let item = find_payment_item(&candidate, &request, &before)?;
                let account_id = item.account_id().to_owned();
                let mut runtime_candidate = entry.committed.runtime.clone();
                let ledger_result = runtime_candidate
                    .settle_dividend_payment(&mut candidate, &item, entry.committed.market.view())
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
                        result: DividendCommandResult {
                            kind: request.kind.clone(),
                            ledger_status: Some(
                                match ledger_result {
                                    sxb_ledger::CommitResult::Committed => "COMMITTED",
                                    sxb_ledger::CommitResult::Replayed => "REPLAYED",
                                }
                                .to_owned(),
                            ),
                            claim_id: Some(item.claim_id().to_owned()),
                            payment_amount_minor_units: Some(item.remaining_amount().minor_units()),
                            ..DividendCommandResult::default()
                        },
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
                    runtime_override,
                },
            )
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn dividend_command_live_typed(
    handle_id: u64,
    request: FencedDividendCommandRequest,
) -> Result<(Observation, &'static str, DividendCommandResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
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
            let source = request.runtime_snapshot.clone().ok_or_else(|| {
                LiveFailure::with_observation("SXB-LIVE-DIVIDEND", before.clone())
                    .diagnostic_with("INSTALL_SNAPSHOT requires runtimeSnapshot")
            })?;
            let runtime = decode_dividend_runtime_snapshot_binary(&source).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-DIVIDEND", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
            require_initialized_runtime(&runtime, &before)?;
            return publish_dividend_runtime_typed(
                entry,
                before,
                runtime,
                expected_sequence,
                "DIVIDEND_RUNTIME_INSTALLED",
                DividendPublishPayload {
                    status: "DIVIDEND_RUNTIME_INSTALLED",
                    result: DividendCommandResult {
                        kind: request.kind.clone(),
                        ..DividendCommandResult::default()
                    },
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
            return publish_dividend_runtime_typed(
                entry,
                before,
                runtime,
                expected_sequence,
                "DIVIDEND_RUNTIME_INITIALIZED",
                DividendPublishPayload {
                    status: "DIVIDEND_RUNTIME_INITIALIZED",
                    result: DividendCommandResult {
                        kind: request.kind.clone(),
                        ..DividendCommandResult::default()
                    },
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
                LiveFailure::with_observation("SXB-LIVE-DIVIDEND-RUNTIME-REQUIRED", before.clone())
                    .diagnostic_with("dividend runtime must be initialized first")
            })?;
        let company_inputs = if matches!(
            request.kind.as_str(),
            "CLAIM_MONTHLY_REPORT_INCOME" | "PREVIEW_MONTHLY_REPORT_INCOME"
        ) {
            monthly_dividend_company_inputs(entry)?
        } else {
            Vec::new()
        };
        let mut result = apply_command(&mut candidate, &request, &before, &company_inputs)?;
        if request.kind == "PREVIEW_MONTHLY_REPORT_INCOME" {
            return Ok((before, "UNCHANGED", result));
        }
        let runtime_override = if request.kind == "CLAIM_MONTHLY_REPORT_INCOME" {
            apply_monthly_report_debt_offset(
                &entry.committed.runtime,
                entry.committed.market.view(),
                &request,
                &before,
                &mut result,
            )?
        } else {
            None
        };
        if request.kind == "SETTLE_PAYMENT" {
            let claim_id = required(request.claim_id.clone(), "claimId", &before)?;
            if let Some(receipt) = candidate.payment_receipt(&claim_id) {
                if receipt.status() == DividendPaymentStatusV1::Paid {
                    let transaction_id = receipt.ledger_transaction_id().ok_or_else(|| {
                        invalid_request("paid dividend receipt has no ledger transaction", &before)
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
                    return Ok((
                        before,
                        "DIVIDEND_PAYMENT_SETTLED",
                        DividendCommandResult {
                            kind: request.kind.clone(),
                            ledger_status: Some("REPLAYED".to_owned()),
                            claim_id: Some(claim_id),
                            payment_amount_minor_units: Some(
                                receipt.payment_amount().minor_units(),
                            ),
                            ..DividendCommandResult::default()
                        },
                    ));
                }
            }
            let item = find_payment_item(&candidate, &request, &before)?;
            let account_id = item.account_id().to_owned();
            let mut runtime_candidate = entry.committed.runtime.clone();
            let ledger_result = runtime_candidate
                .settle_dividend_payment(&mut candidate, &item, entry.committed.market.view())
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-DIVIDEND-SETTLEMENT", before.clone())
                        .diagnostic_with(format!("{account_id}: {error}"))
                })?;
            return publish_dividend_runtime_typed(
                entry,
                before,
                candidate,
                expected_sequence,
                "DIVIDEND_PAYMENT_SETTLED",
                DividendPublishPayload {
                    status: "DIVIDEND_PAYMENT_SETTLED",
                    result: DividendCommandResult {
                        kind: request.kind.clone(),
                        ledger_status: Some(
                            match ledger_result {
                                sxb_ledger::CommitResult::Committed => "COMMITTED",
                                sxb_ledger::CommitResult::Replayed => "REPLAYED",
                            }
                            .to_owned(),
                        ),
                        claim_id: Some(item.claim_id().to_owned()),
                        payment_amount_minor_units: Some(item.remaining_amount().minor_units()),
                        ..DividendCommandResult::default()
                    },
                    runtime_override: Some(runtime_candidate),
                },
            );
        }
        publish_dividend_runtime_typed(
            entry,
            before,
            candidate,
            expected_sequence,
            "DIVIDEND_COMMAND_APPLIED",
            DividendPublishPayload {
                status: "DIVIDEND_COMMAND_APPLIED",
                result,
                runtime_override,
            },
        )
    })
}

/// 读取分红 runtime canonical snapshot。
#[cfg(test)]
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
            let runtime_snapshot = encode_dividend_runtime_snapshot_binary(&shared.owner)
                .map_err(|error| dividend_failure(error, &before))?;
            require_payload_size(&runtime_snapshot, &before)?;
            Ok(LiveHandleResponse::success(
                "DIVIDEND_RUNTIME_SNAPSHOT",
                handle_id,
                before,
                Some(json!({
                    "runtimeSnapshot": runtime_snapshot,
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

fn read_dividend_snapshot_live_typed(
    handle_id: u64,
    request: FencedDividendReadRequest,
) -> Result<(Observation, &'static str, DividendSnapshotReadResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let Some(shared) = entry.committed.dividend_runtime.as_ref() else {
            return Ok((
                before,
                "NO_DIVIDEND_RUNTIME",
                DividendSnapshotReadResult {
                    runtime_snapshot: Vec::new(),
                    runtime_state_hash: String::new(),
                    service_day: None,
                    runtime_schema_version: 0,
                },
            ));
        };
        let runtime_snapshot = encode_dividend_runtime_snapshot_binary(&shared.owner)
            .map_err(|error| dividend_failure(error, &before))?;
        require_payload_size(&runtime_snapshot, &before)?;
        Ok((
            before,
            "DIVIDEND_RUNTIME_SNAPSHOT",
            DividendSnapshotReadResult {
                runtime_snapshot,
                runtime_state_hash: shared.owner.state_hash().to_owned(),
                service_day: shared.owner.service_day(),
                runtime_schema_version: sxb_corporate::DIVIDEND_RUNTIME_SCHEMA_VERSION,
            },
        ))
    })
}

/// 读取公告、claim、支付回执和当前支付批次。
#[cfg(test)]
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

fn read_dividend_view_live_typed(
    handle_id: u64,
    request: FencedDividendViewRequest,
) -> Result<(Observation, &'static str, DividendViewReadResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let Some(shared) = entry.committed.dividend_runtime.as_ref() else {
            return Ok((
                before,
                "NO_DIVIDEND_RUNTIME",
                DividendViewReadResult {
                    runtime_state_hash: String::new(),
                    service_day: 0,
                    actions: Vec::new(),
                    claims: Vec::new(),
                    payment_receipts: Vec::new(),
                    payment_items: Vec::new(),
                    active_scenario: None,
                },
            ));
        };
        let owner = &shared.owner;
        let actions = owner
            .registry()
            .actions()
            .values()
            .map(action_view)
            .collect();
        let claims = owner.registry().claims().values().map(claim_view).collect();
        let payment_receipts = owner
            .payment_receipts()
            .values()
            .map(receipt_view)
            .collect();
        let mut payment_items = Vec::new();
        for action in owner.registry().actions().values() {
            if let Ok(batch) = owner.prepare_payment_batch(action.action_id()) {
                for item in batch.items() {
                    payment_items.push(payment_item_view_typed(item));
                }
            }
        }
        Ok((
            before,
            "DIVIDEND_VIEW",
            DividendViewReadResult {
                runtime_state_hash: owner.state_hash().to_owned(),
                service_day: owner.service_day().unwrap_or_default(),
                actions,
                claims,
                payment_receipts,
                payment_items,
                active_scenario: request.active_scenario,
            },
        ))
    })
}

fn apply_command(
    runtime: &mut DividendRuntimeOwnerV1,
    request: &FencedDividendCommandRequest,
    before: &Observation,
    company_inputs: &[MonthlyDividendCompanyInputV1],
) -> Result<DividendCommandResult, LiveFailure> {
    let mut output = DividendCommandResult {
        kind: request.kind.clone(),
        ..DividendCommandResult::default()
    };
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
            output.action_id = Some(result.action().action_id().to_owned());
            output.status = Some(result.action().status().persisted_name().to_owned());
            output.outcome = Some(outcome_name(result.outcome()).to_owned());
            Ok(output)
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
            output.action_id = Some(result.action().action_id().to_owned());
            output.status = Some(result.action().status().persisted_name().to_owned());
            output.outcome = Some(outcome_name(result.outcome()).to_owned());
            Ok(output)
        }
        "ADVANCE_TO" => {
            let result = runtime
                .advance_to(required_u64(request.service_day, "serviceDay", before)?)
                .map_err(|error| dividend_failure(error, before))?;
            output.previous_day = result.previous_day();
            output.current_day = Some(result.current_day());
            output.newly_payable_action_ids = result.newly_payable_action_ids().to_vec();
            Ok(output)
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
            output.receipt_hash = Some(result.receipt().receipt_hash().to_owned());
            output.claim_ids = result.receipt().claim_ids().to_vec();
            output.outcome = Some(outcome_name(result.outcome()).to_owned());
            output.claim_count = Some(
                u64::try_from(result.claims().len())
                    .map_err(|_| invalid_request("dividend claim count exceeds u64", before))?,
            );
            Ok(output)
        }
        "PREPARE_PAYMENT_BATCH" => {
            let batch = runtime
                .prepare_payment_batch(&required(request.action_id.clone(), "actionId", before)?)
                .map_err(|error| dividend_failure(error, before))?;
            output.batch_id = Some(batch.batch_id().to_owned());
            output.batch_hash = Some(batch.batch_hash().to_owned());
            output.action_id = Some(batch.action_id().to_owned());
            output.items = batch.items().iter().map(payment_item_view_typed).collect();
            Ok(output)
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
            output.action_id = Some(result.action().action_id().to_owned());
            output.status = Some(result.action().status().persisted_name().to_owned());
            output.outcome = Some(outcome_name(result.outcome()).to_owned());
            Ok(output)
        }
        "SETTLE_PAYMENT" => {
            // 本命令只通过校验并返回空响应；实际结算由同一个 handle 在命令返回后执行。
            Ok(output)
        }
        "CLAIM_MONTHLY_REPORT_INCOME" => {
            apply_monthly_report_claim(runtime, request, before, company_inputs, false)
        }
        "PREVIEW_MONTHLY_REPORT_INCOME" => {
            apply_monthly_report_claim(runtime, request, before, company_inputs, true)
        }
        _ => Err(invalid_request("unknown dividend command", before)),
    }
}

fn apply_monthly_report_claim(
    runtime: &mut DividendRuntimeOwnerV1,
    request: &FencedDividendCommandRequest,
    before: &Observation,
    company_inputs: &[MonthlyDividendCompanyInputV1],
    preview_only: bool,
) -> Result<DividendCommandResult, LiveFailure> {
    let reporting_day = required_u64(request.game_day, "gameDay", before)?;
    let month_boundary_observed = request
        .month_boundary_observed
        .ok_or_else(|| invalid_request("monthBoundaryObserved is required", before))?;
    let account_id = required(request.account_id.clone(), "accountId", before)?;
    let encoded_positions = request
        .signed_units
        .as_ref()
        .ok_or_else(|| invalid_request("signedUnits are required", before))?;
    let encoded_marks = request
        .clean_marks
        .as_ref()
        .ok_or_else(|| invalid_request("cleanMarks are required", before))?;
    let positions = encoded_positions
        .iter()
        .map(|position| MonthlyDividendPositionInputV1 {
            instrument_id: position.instrument_id.clone(),
            signed_units: position.signed_units,
        })
        .collect::<Vec<_>>();
    let marks = encoded_marks
        .iter()
        .map(|mark| MonthlyDividendMarkInputV1 {
            instrument_id: mark.instrument_id.clone(),
            price_raw: mark.price_raw,
        })
        .collect::<Vec<_>>();
    let projection = match (request.monthly_yield_ppm, company_inputs.is_empty()) {
        (None, false) => {
            project_monthly_operating_dividend_income(&positions, &marks, company_inputs)
        }
        (Some(yield_ppm), _) => project_monthly_dividend_income(&positions, &marks, yield_ppm),
        (None, true) => default_monthly_dividend_income_projection(&positions, &marks),
    }
    .map_err(|error| dividend_failure(error.diagnostic_code(), before))?;
    let resolution = resolve_monthly_report_period(reporting_day, month_boundary_observed)
        .map_err(|error| dividend_failure(error, before))?;
    let lines = projection
        .lines
        .iter()
        .map(|line| {
            DividendMonthlyReportClaimLineV1::new(
                line.instrument_id.clone(),
                line.signed_units,
                line.clean_mark_raw,
                line.amount_minor_units,
                line.payable,
            )
            .map_err(|error| dividend_failure(error, before))
        })
        .collect::<Result<Vec<_>, _>>()?;
    let (outcome, write_report) = if preview_only {
        ("DEFERRED", false)
    } else if resolution.closes_month() {
        let result = runtime
            .claim_monthly_report_period(
                &account_id,
                reporting_day,
                month_boundary_observed,
                &projection.policy_version,
                &lines,
            )
            .map_err(|error| dividend_failure(error, before))?;
        (
            outcome_name(result.outcome()),
            result.outcome() == DividendRuntimeOutcomeV1::Applied
                || result.outcome() == DividendRuntimeOutcomeV1::Replayed,
        )
    } else {
        ("DEFERRED", false)
    };
    Ok(DividendCommandResult {
        kind: request.kind.clone(),
        // 月报预览不会发布新 runtime，但宿主仍要求结果携带当前 runtime 身份哈希；
        // 这里直接取同一次调用所用的 owner，避免预览响应缺少字段被 Java 端拒绝。
        runtime_state_hash: runtime.state_hash().to_owned(),
        service_day: runtime.service_day(),
        reporting_day: Some(reporting_day),
        period: Some(resolution.period()),
        write_report: Some(write_report),
        outcome: Some(outcome.to_owned()),
        policy_version: Some(projection.policy_version),
        monthly_yield_ppm: Some(projection.monthly_yield_ppm),
        lines: projection
            .lines
            .iter()
            .map(|line| MonthlyDividendReportLineView {
                instrument_id: line.instrument_id.clone(),
                signed_units: line.signed_units,
                clean_mark_raw: line.clean_mark_raw,
                amount_minor_units: line.amount_minor_units,
                payable: line.payable,
            })
            .collect(),
        total_income_minor_units: Some(projection.total_income_minor_units),
        total_upkeep_minor_units: Some(projection.total_upkeep_minor_units),
        net_minor_units: Some(projection.net_minor_units),
        ..DividendCommandResult::default()
    })
}

fn apply_monthly_report_debt_offset(
    committed_runtime: &LiveCashStockRuntimeV1,
    market: sxb_application::LiveMarketViewV1<'_>,
    request: &FencedDividendCommandRequest,
    before: &Observation,
    result: &mut DividendCommandResult,
) -> Result<Option<LiveCashStockRuntimeV1>, LiveFailure> {
    if result.write_report != Some(true) {
        return Ok(None);
    }
    let outcome = result.outcome.as_deref().unwrap_or("DEFERRED");
    if !matches!(outcome, "APPLIED" | "REPLAYED") {
        return Ok(None);
    }
    let account_id = request
        .account_id
        .as_deref()
        .ok_or_else(|| invalid_request("accountId is required", before))?;
    let period = result
        .period
        .ok_or_else(|| invalid_request("period is required", before))?;
    if !committed_runtime.account_ids().contains(account_id) {
        return Ok(None);
    }
    let mut candidate = committed_runtime.clone();
    let offset = if outcome == "APPLIED" {
        let available = Money::from_minor_units(result.net_minor_units.unwrap_or(0).max(0));
        candidate
            .apply_monthly_dividend_to_outstanding_debt(account_id, period, available, market)
            .map_err(|error| dividend_failure(error, before))?
    } else {
        candidate
            .monthly_dividend_debt_offset(account_id, period)
            .map_err(|error| dividend_failure(error, before))?
    };
    if offset.minor_units() <= 0 {
        return Ok(None);
    }
    let total_income = result
        .total_income_minor_units
        .ok_or_else(|| invalid_request("totalIncomeMinorUnits is required", before))?;
    let net = result
        .net_minor_units
        .ok_or_else(|| invalid_request("netMinorUnits is required", before))?;
    if offset.minor_units() > total_income || offset.minor_units() > net.max(0) {
        return Err(dividend_failure(
            "monthly dividend debt offset exceeds report income",
            before,
        ));
    }
    let mut remaining = offset.minor_units();
    for line in &mut result.lines {
        if remaining <= 0 {
            break;
        }
        if line.payable || line.amount_minor_units <= 0 {
            continue;
        }
        let applied = line.amount_minor_units.min(remaining);
        line.amount_minor_units = line
            .amount_minor_units
            .checked_sub(applied)
            .ok_or_else(|| invalid_request("dividend line underflow", before))?;
        remaining = remaining
            .checked_sub(applied)
            .ok_or_else(|| invalid_request("dividend offset underflow", before))?;
    }
    if remaining != 0 {
        return Err(dividend_failure(
            "monthly dividend debt offset cannot be allocated to income lines",
            before,
        ));
    }
    result.lines.retain(|line| line.amount_minor_units > 0);
    result.total_income_minor_units = Some(
        total_income
            .checked_sub(offset.minor_units())
            .ok_or_else(|| invalid_request("dividend total income underflow", before))?,
    );
    result.net_minor_units = Some(
        net.checked_sub(offset.minor_units())
            .ok_or_else(|| invalid_request("dividend net underflow", before))?,
    );
    Ok(Some(candidate))
}

fn monthly_dividend_company_inputs(
    entry: &HandleEntry,
) -> Result<Vec<MonthlyDividendCompanyInputV1>, LiveFailure> {
    let Some(company_day) = entry.committed.company_day.as_ref() else {
        return Ok(Vec::new());
    };
    let Some(configuration) = entry.committed.campaign_start_configuration.as_ref() else {
        return Ok(Vec::new());
    };
    let shares_outstanding_units = configuration.bootstrap_shares_outstanding_units();
    if shares_outstanding_units <= 0 {
        return Ok(Vec::new());
    }
    let lifecycle = company_day.domain.lifecycle();
    let market = entry.committed.market.view();
    let mut inputs = Vec::new();
    for state in lifecycle.state_values() {
        let instrument_id = super::host_view::company_instrument_id(state.identity().company_id());
        let raw_income = i64::try_from(state.economic_flow_proxy()).map_err(|_| {
            LiveFailure::diagnostic(
                "SXB-LIVE-DIVIDEND-COMPANY",
                "company economic flow proxy exceeds i64",
            )
        })?;
        let monthly_operating_income_minor_units = if state.listed() && raw_income > 0 {
            match market.quote(&instrument_id) {
                Some(quote) => model_monthly_income_minor_units(
                    quote.clean_mark().raw(),
                    shares_outstanding_units,
                )
                .ok_or_else(|| {
                    LiveFailure::diagnostic(
                        "SXB-LIVE-DIVIDEND-COMPANY",
                        "company market-cap monthly income model overflowed",
                    )
                })?,
                None => raw_income,
            }
        } else {
            0
        };
        inputs.push(MonthlyDividendCompanyInputV1 {
            instrument_id,
            monthly_operating_income_minor_units,
            shares_outstanding_units,
        });
    }
    Ok(inputs)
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

fn action_view(value: &DividendActionV1) -> DividendActionView {
    DividendActionView {
        action_id: value.action_id().to_owned(),
        company_id: value.company_id().to_owned(),
        instrument_id: value.instrument_id().to_owned(),
        announce_day: value.announce_day(),
        record_day: value.record_day(),
        ex_day: value.ex_day(),
        pay_day: value.pay_day(),
        amount_per_share_minor_units: value.amount_per_share().minor_units(),
        status: value.status().persisted_name().to_owned(),
        action_hash: value.action_hash().to_owned(),
    }
}

fn claim_view(value: &DividendClaimV1) -> DividendClaimView {
    DividendClaimView {
        claim_id: value.claim_id().to_owned(),
        action_id: value.action_id().to_owned(),
        account_id: value.account_id().to_owned(),
        instrument_id: value.instrument_id().to_owned(),
        quantity_units: u64::try_from(value.quantity_units()).unwrap_or_default(),
        direction: value.direction().persisted_name().to_owned(),
        amount_minor_units: value.amount().minor_units(),
        record_day: value.record_day(),
        claim_hash: value.claim_hash().to_owned(),
    }
}

fn receipt_view(value: &DividendPaymentReceiptV1) -> DividendPaymentReceiptView {
    DividendPaymentReceiptView {
        claim_id: value.claim_id().to_owned(),
        action_id: value.action_id().to_owned(),
        ledger_transaction_id: value.ledger_transaction_id().map(str::to_owned),
        status: value.status().persisted_name().to_owned(),
        previous_cumulative_paid_minor_units: value.previous_cumulative_paid_amount().minor_units(),
        payment_amount_minor_units: value.payment_amount().minor_units(),
        cumulative_paid_minor_units: value.cumulative_paid_amount().minor_units(),
        remaining_amount_minor_units: value.remaining_amount().minor_units(),
        observed_day: value.observed_day(),
        receipt_hash: value.receipt_hash().to_owned(),
    }
}

#[cfg(test)]
fn payment_item_view(value: &DividendPaymentItemV1) -> Value {
    serde_json::to_value(payment_item_view_typed(value)).unwrap_or_else(|_| Value::Null)
}

fn payment_item_view_typed(value: &DividendPaymentItemV1) -> DividendPaymentItemView {
    DividendPaymentItemView {
        claim_id: value.claim_id().to_owned(),
        action_id: value.action_id().to_owned(),
        account_id: value.account_id().to_owned(),
        instrument_id: value.instrument_id().to_owned(),
        direction: value.direction().persisted_name().to_owned(),
        claim_amount_minor_units: value.claim_amount().minor_units(),
        cumulative_paid_minor_units: value.cumulative_paid_amount().minor_units(),
        remaining_amount_minor_units: value.remaining_amount().minor_units(),
        ledger_source: value.ledger_source().to_owned(),
        claim_hash: value.claim_hash().to_owned(),
    }
}

struct DividendPublishPayload {
    #[allow(dead_code)]
    status: &'static str,
    result: DividendCommandResult,
    runtime_override: Option<LiveCashStockRuntimeV1>,
}

#[cfg(test)]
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
    let encoded = encode_dividend_runtime_snapshot_binary(&runtime)
        .map_err(|error| dividend_failure(error, &before))?;
    require_payload_size(&encoded, &before)?;
    add_dividend_runtime_fields(&runtime, &mut result);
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
        let output =
            serde_json::to_value(&result).map_err(|error| dividend_failure(error, &before))?;
        return Ok(LiveHandleResponse::success(
            "UNCHANGED",
            handle_id,
            before,
            Some(output),
            None,
        ));
    }
    if expected_sequence != entry.sequence {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-HANDLE-SEQUENCE",
            before,
        ));
    }
    let output = serde_json::to_value(&result).map_err(|error| dividend_failure(error, &before))?;
    commit_committed_candidate(handle_id, entry, candidate, before, status, output, None)
}

fn publish_dividend_runtime_typed(
    entry: &mut HandleEntry,
    before: Observation,
    runtime: DividendRuntimeOwnerV1,
    expected_sequence: u64,
    status: &'static str,
    payload: DividendPublishPayload,
) -> Result<(Observation, &'static str, DividendCommandResult), LiveFailure> {
    let DividendPublishPayload {
        status: _,
        mut result,
        runtime_override,
    } = payload;
    let encoded = encode_dividend_runtime_snapshot_binary(&runtime)
        .map_err(|error| dividend_failure(error, &before))?;
    require_payload_size(&encoded, &before)?;
    add_dividend_runtime_fields(&runtime, &mut result);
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
        return Ok((before, "UNCHANGED", result));
    }
    if expected_sequence != entry.sequence {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-HANDLE-SEQUENCE",
            before,
        ));
    }
    commit_committed_candidate_typed(entry, candidate, before, status, result)
}

fn add_dividend_runtime_fields(
    runtime: &DividendRuntimeOwnerV1,
    result: &mut DividendCommandResult,
) {
    result.runtime_state_hash = runtime.state_hash().to_owned();
    result.service_day = runtime.service_day();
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

fn require_payload_size(source: &[u8], before: &Observation) -> Result<(), LiveFailure> {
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
    runtime_snapshot: Option<Vec<u8>>,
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
    account_id: Option<String>,
    game_day: Option<u64>,
    month_boundary_observed: Option<bool>,
    signed_units: Option<Vec<DividendSignedUnitsRequestV1>>,
    clean_marks: Option<Vec<DividendCleanMarkRequestV1>>,
    monthly_yield_ppm: Option<i64>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DividendSignedUnitsRequestV1 {
    instrument_id: String,
    signed_units: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DividendCleanMarkRequestV1 {
    instrument_id: String,
    price_raw: i64,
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

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct DividendPaymentItemView {
    pub(super) claim_id: String,
    pub(super) action_id: String,
    pub(super) account_id: String,
    pub(super) instrument_id: String,
    pub(super) direction: String,
    pub(super) claim_amount_minor_units: i64,
    pub(super) cumulative_paid_minor_units: i64,
    pub(super) remaining_amount_minor_units: i64,
    pub(super) ledger_source: String,
    pub(super) claim_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct MonthlyDividendReportLineView {
    pub(super) instrument_id: String,
    pub(super) signed_units: i64,
    pub(super) clean_mark_raw: i64,
    pub(super) amount_minor_units: i64,
    pub(super) payable: bool,
}

#[derive(Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct DividendCommandResult {
    pub(super) kind: String,
    pub(super) runtime_state_hash: String,
    pub(super) service_day: Option<u64>,
    pub(super) action_id: Option<String>,
    pub(super) status: Option<String>,
    pub(super) outcome: Option<String>,
    pub(super) previous_day: Option<u64>,
    pub(super) current_day: Option<u64>,
    pub(super) newly_payable_action_ids: Vec<String>,
    pub(super) receipt_hash: Option<String>,
    pub(super) claim_ids: Vec<String>,
    pub(super) claim_count: Option<u64>,
    pub(super) batch_id: Option<String>,
    pub(super) batch_hash: Option<String>,
    pub(super) items: Vec<DividendPaymentItemView>,
    pub(super) ledger_status: Option<String>,
    pub(super) claim_id: Option<String>,
    pub(super) payment_amount_minor_units: Option<i64>,
    pub(super) reporting_day: Option<u64>,
    pub(super) period: Option<u64>,
    pub(super) write_report: Option<bool>,
    pub(super) policy_version: Option<String>,
    pub(super) monthly_yield_ppm: Option<i64>,
    pub(super) lines: Vec<MonthlyDividendReportLineView>,
    pub(super) total_income_minor_units: Option<i64>,
    pub(super) total_upkeep_minor_units: Option<i64>,
    pub(super) net_minor_units: Option<i64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct DividendSnapshotReadResult {
    pub(super) runtime_snapshot: Vec<u8>,
    pub(super) runtime_state_hash: String,
    pub(super) service_day: Option<u64>,
    pub(super) runtime_schema_version: u32,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct DividendActionView {
    pub(super) action_id: String,
    pub(super) company_id: String,
    pub(super) instrument_id: String,
    pub(super) announce_day: u64,
    pub(super) record_day: u64,
    pub(super) ex_day: u64,
    pub(super) pay_day: u64,
    pub(super) amount_per_share_minor_units: i64,
    pub(super) status: String,
    pub(super) action_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct DividendClaimView {
    pub(super) claim_id: String,
    pub(super) action_id: String,
    pub(super) account_id: String,
    pub(super) instrument_id: String,
    pub(super) quantity_units: u64,
    pub(super) direction: String,
    pub(super) amount_minor_units: i64,
    pub(super) record_day: u64,
    pub(super) claim_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct DividendPaymentReceiptView {
    pub(super) claim_id: String,
    pub(super) action_id: String,
    pub(super) ledger_transaction_id: Option<String>,
    pub(super) status: String,
    pub(super) previous_cumulative_paid_minor_units: i64,
    pub(super) payment_amount_minor_units: i64,
    pub(super) cumulative_paid_minor_units: i64,
    pub(super) remaining_amount_minor_units: i64,
    pub(super) observed_day: u64,
    pub(super) receipt_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct DividendViewReadResult {
    pub(super) runtime_state_hash: String,
    pub(super) service_day: u64,
    pub(super) actions: Vec<DividendActionView>,
    pub(super) claims: Vec<DividendClaimView>,
    pub(super) payment_receipts: Vec<DividendPaymentReceiptView>,
    pub(super) payment_items: Vec<DividendPaymentItemView>,
    pub(super) active_scenario: Option<String>,
}

// @sxb-wire-bindings-begin live_runtime_dividends.rs
#[path = "wire_generated/live_runtime_dividends.rs"]
mod _sxb_wire_generated_live_runtime_dividends;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_dividends::*;
// @sxb-wire-bindings-end live_runtime_dividends.rs

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dispatch_live_runtime_buffer_operation;
    use serde_json::{json, Value};
    use sxb_ledger::{
        AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
    };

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

    fn dispatch(
        handle_id: u64,
        operation: i32,
        request: &str,
    ) -> Result<Value, Box<dyn std::error::Error>> {
        response(
            &dispatch_live_runtime_buffer_operation(handle_id, operation, request)
                .map_err(|status| format!("operation {operation} failed with {status}"))?,
        )
    }

    #[test]
    fn dividend_runtime_register_freeze_pay_and_snapshot_round_trip(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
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
        let runtime_snapshot: Vec<u8> =
            serde_json::from_value(snapshot["result"]["runtimeSnapshot"].clone())?;
        let decoded = decode_dividend_runtime_snapshot_binary(&runtime_snapshot)?;
        assert_eq!(decoded.service_day(), Some(1));
        Ok(())
    }

    #[test]
    fn monthly_report_domain_claim_is_period_fenced_idempotent_and_restored(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let generation = "0000000001";
        let initialized_dividend = dispatch(
            handle_id,
            42,
            &command(
                generation,
                0,
                json!({
                    "kind": "INITIALIZE_RUNTIME",
                    "runtimeId": "monthly-report-domain-abi",
                    "serviceDay": 0
                }),
            )?,
        )?;
        assert_eq!(
            initialized_dividend["status"],
            "DIVIDEND_RUNTIME_INITIALIZED"
        );
        assert_eq!(initialized_dividend["sequence"], 1);
        let before_claim_hash = initialized_dividend["stateHash"]
            .as_str()
            .ok_or("initialized stateHash is missing")?
            .to_owned();
        let deferred_body = json!({
            "kind": "CLAIM_MONTHLY_REPORT_INCOME",
            "gameDay": 29,
            "monthBoundaryObserved": false,
            "accountId": "player",
            "signedUnits": [{"instrumentId": "equity:aaa", "signedUnits": 10000}],
            "cleanMarks": [{"instrumentId": "equity:aaa", "priceRaw": 10000000}]
        });
        let deferred = dispatch(
            handle_id,
            42,
            &command(generation, 1, deferred_body.clone())?,
        )?;
        assert_eq!(deferred["status"], "UNCHANGED");
        assert_eq!(deferred["sequence"], 1);
        assert_eq!(deferred["stateHash"], before_claim_hash);
        assert_eq!(deferred["result"]["period"], 0);
        assert_eq!(deferred["result"]["writeReport"], false);
        assert_eq!(deferred["result"]["outcome"], "DEFERRED");
        assert_eq!(
            deferred["result"]["lines"][0]["amountMinorUnits"],
            100_000_000
        );

        let mut boundary_body = deferred_body;
        boundary_body["gameDay"] = json!(31);
        boundary_body["monthBoundaryObserved"] = json!(true);
        let applied = dispatch(
            handle_id,
            42,
            &command(generation, 1, boundary_body.clone())?,
        )?;
        assert_eq!(applied["status"], "DIVIDEND_COMMAND_APPLIED");
        assert_eq!(applied["sequence"], 2);
        assert_eq!(applied["result"]["reportingDay"], 31);
        assert_eq!(applied["result"]["period"], 0);
        assert_eq!(applied["result"]["writeReport"], true);
        assert_eq!(applied["result"]["outcome"], "APPLIED");
        let applied_hash = applied["stateHash"]
            .as_str()
            .ok_or("applied stateHash is missing")?
            .to_owned();
        assert_ne!(applied_hash, before_claim_hash);

        let replayed = dispatch(
            handle_id,
            42,
            &command(generation, 2, boundary_body.clone())?,
        )?;
        assert_eq!(replayed["status"], "UNCHANGED");
        assert_eq!(replayed["sequence"], 2);
        assert_eq!(replayed["stateHash"], applied_hash);
        assert_eq!(replayed["result"]["outcome"], "REPLAYED");
        assert_eq!(replayed["result"]["writeReport"], true);

        let mut changed_body = boundary_body;
        changed_body["signedUnits"][0]["signedUnits"] = json!(10001);
        let conflict = dispatch(handle_id, 42, &command(generation, 2, changed_body)?)?;
        assert_eq!(conflict["status"], "ERROR");
        assert_eq!(conflict["diagnosticCode"], "SXB-LIVE-DIVIDEND");
        assert_eq!(conflict["sequence"], 2);
        assert_eq!(conflict["stateHash"], applied_hash);

        let snapshot_request = json!({
            "expectedGeneration": generation,
            "expectedSequence": 2
        })
        .to_string();
        let snapshot = dispatch(handle_id, 43, &snapshot_request)?;
        assert_eq!(snapshot["status"], "DIVIDEND_RUNTIME_SNAPSHOT");
        assert_eq!(snapshot["stateHash"], applied_hash);
        assert_eq!(snapshot["result"]["runtimeSchemaVersion"], 2);
        let runtime_snapshot: Vec<u8> =
            serde_json::from_value(snapshot["result"]["runtimeSnapshot"].clone())?;
        let decoded = decode_dividend_runtime_snapshot_binary(&runtime_snapshot)?;
        assert_eq!(
            decoded
                .domain_claim("player", "equity:aaa", 0)
                .ok_or("monthly report domain claim is missing")?
                .domain(),
            sxb_corporate::DividendIncomeDomainKindV1::MonthlyReport
        );

        let exported = dispatch(
            handle_id,
            crate::LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT,
            "",
        )?;
        let single_key = exported["result"]["singleKeySnapshot"]
            .as_str()
            .ok_or("exported singleKeySnapshot is missing")?;
        let restored = dispatch(
            0,
            crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            single_key,
        )?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(restored["sequence"], 2);
        assert_eq!(restored["stateHash"], applied_hash);
        let restored_handle = handle(&restored)?;
        let restored_snapshot = dispatch(restored_handle, 43, &snapshot_request)?;
        assert_eq!(restored_snapshot["stateHash"], applied_hash);
        let restored_runtime_snapshot: Vec<u8> =
            serde_json::from_value(restored_snapshot["result"]["runtimeSnapshot"].clone())?;
        let restored_runtime = decode_dividend_runtime_snapshot_binary(&restored_runtime_snapshot)?;
        assert_eq!(
            restored_runtime
                .domain_claim("player", "equity:aaa", 0)
                .ok_or("restored monthly domain claim is missing")?
                .domain(),
            sxb_corporate::DividendIncomeDomainKindV1::MonthlyReport
        );
        dispatch(restored_handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?;
        dispatch(handle_id, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?;
        Ok(())
    }

    #[test]
    fn monthly_report_dividend_automatically_offsets_debt_and_replays_same_report_lines(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let generation = "0000000001";
        super::super::run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let mut runtime = entry.committed.runtime.clone();
            let debt = LedgerTransaction::new(
                "seed-monthly-debt".to_owned(),
                "acct-alpha".to_owned(),
                "seed-monthly-debt-key".to_owned(),
                entry.committed.market.ledger_tick(),
                LedgerTransactionKind::DividendPayment,
                LedgerStatus::Committed,
                None,
                None,
                None,
                None,
                vec![
                    LedgerPosting::debit_posting(
                        AccountCode::DividendExpense,
                        sxb_types::Money::from_minor_units(5_000_000),
                    )
                    .map_err(|error| LiveFailure::diagnostic("SXB-TEST-SEED", error.to_string()))?,
                    LedgerPosting::credit_posting(
                        AccountCode::Debt,
                        sxb_types::Money::from_minor_units(5_000_000),
                    )
                    .map_err(|error| LiveFailure::diagnostic("SXB-TEST-SEED", error.to_string()))?,
                ],
            )
            .map_err(|error| LiveFailure::diagnostic("SXB-TEST-SEED", error.to_string()))?;
            runtime
                .commit_dividend_transaction(debt, entry.committed.market.view())
                .map_err(|error| LiveFailure::diagnostic("SXB-TEST-SEED", error.to_string()))?;
            let mut candidate = entry.committed.clone();
            candidate.runtime = runtime;
            super::super::commit_committed_candidate_payload(entry, candidate, before, ())?;
            Ok(())
        })
        .map_err(|failure| format!("seed failed: {}", failure.code))?;

        let initialized_dividend = dispatch(
            handle_id,
            42,
            &command(
                generation,
                1,
                json!({
                    "kind": "INITIALIZE_RUNTIME",
                    "runtimeId": "monthly-report-debt-offset-abi",
                    "serviceDay": 0
                }),
            )?,
        )?;
        assert_eq!(
            initialized_dividend["status"],
            "DIVIDEND_RUNTIME_INITIALIZED"
        );
        let body = json!({
            "kind": "CLAIM_MONTHLY_REPORT_INCOME",
            "gameDay": 31,
            "monthBoundaryObserved": true,
            "accountId": "acct-alpha",
            "signedUnits": [{"instrumentId": "equity:aaa", "signedUnits": 10000}],
            "cleanMarks": [{"instrumentId": "equity:aaa", "priceRaw": 10000000}]
        });
        let applied = dispatch(handle_id, 42, &command(generation, 2, body.clone())?)?;
        assert_eq!(applied["status"], "DIVIDEND_COMMAND_APPLIED");
        assert_eq!(applied["sequence"], 3);
        assert_eq!(applied["result"]["outcome"], "APPLIED");
        assert_eq!(applied["result"]["writeReport"], true);
        assert_eq!(
            applied["result"]["lines"][0]["amountMinorUnits"],
            95_000_000
        );
        assert_eq!(applied["result"]["totalIncomeMinorUnits"], 95_000_000);
        assert_eq!(applied["result"]["netMinorUnits"], 95_000_000);
        let applied_hash = applied["stateHash"]
            .as_str()
            .ok_or("applied stateHash is missing")?
            .to_owned();

        let exported = dispatch(
            handle_id,
            crate::LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT,
            "",
        )?;
        let single_key = exported["result"]["singleKeySnapshot"]
            .as_str()
            .ok_or("exported singleKeySnapshot is missing")?;
        let restored = dispatch(
            0,
            crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            single_key,
        )?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(restored["sequence"], 3);
        assert_eq!(restored["stateHash"], applied_hash);
        let restored_handle = handle(&restored)?;
        let replayed = dispatch(restored_handle, 42, &command(generation, 2, body)?)?;
        assert_eq!(replayed["status"], "UNCHANGED");
        assert_eq!(replayed["sequence"], 3);
        assert_eq!(replayed["stateHash"], applied_hash);
        assert_eq!(replayed["result"]["outcome"], "REPLAYED");
        assert_eq!(
            replayed["result"]["lines"][0]["amountMinorUnits"],
            95_000_000
        );
        assert_eq!(replayed["result"]["totalIncomeMinorUnits"], 95_000_000);
        dispatch(handle_id, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?;
        dispatch(restored_handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?;
        Ok(())
    }

    #[test]
    fn explicit_freeze_and_monthly_report_conflict_atomically_across_restore(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let generation = "0000000001";
        let initialized_dividend = dispatch(
            handle_id,
            42,
            &command(
                generation,
                0,
                json!({
                    "kind": "INITIALIZE_RUNTIME",
                    "runtimeId": "explicit-domain-abi",
                    "serviceDay": 0
                }),
            )?,
        )?;
        assert_eq!(initialized_dividend["sequence"], 1);
        let registered = dispatch(
            handle_id,
            42,
            &command(
                generation,
                1,
                json!({
                    "kind": "REGISTER_ACTION",
                    "actionId": "explicit-domain-a",
                    "companyId": "company-explicit",
                    "instrumentId": "equity:explicit",
                    "announceDay": 0,
                    "recordDay": 0,
                    "exDay": 1,
                    "payDay": 2,
                    "amountPerShareMinorUnits": 5
                }),
            )?,
        )?;
        assert_eq!(registered["sequence"], 2);
        let freeze_body = json!({
            "kind": "FREEZE_RECORD_DAY",
            "actionId": "explicit-domain-a",
            "recordDay": 0,
            "positions": {"equity:explicit": {"player": 100}}
        });
        let frozen = dispatch(handle_id, 42, &command(generation, 2, freeze_body.clone())?)?;
        assert_eq!(frozen["status"], "DIVIDEND_COMMAND_APPLIED");
        assert_eq!(frozen["sequence"], 3);
        let frozen_hash = frozen["stateHash"]
            .as_str()
            .ok_or("frozen stateHash is missing")?
            .to_owned();

        let exported = dispatch(
            handle_id,
            crate::LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT,
            "",
        )?;
        let single_key = exported["result"]["singleKeySnapshot"]
            .as_str()
            .ok_or("exported singleKeySnapshot is missing")?;
        let restored = dispatch(
            0,
            crate::LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            single_key,
        )?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(restored["sequence"], 3);
        assert_eq!(restored["stateHash"], frozen_hash);
        let restored_handle = handle(&restored)?;

        let monthly = json!({
            "kind": "CLAIM_MONTHLY_REPORT_INCOME",
            "gameDay": 30,
            "monthBoundaryObserved": true,
            "accountId": "player",
            "signedUnits": [{"instrumentId": "equity:explicit", "signedUnits": 100}],
            "cleanMarks": [{"instrumentId": "equity:explicit", "priceRaw": 10000000}]
        });
        let conflict = dispatch(restored_handle, 42, &command(generation, 3, monthly)?)?;
        assert_eq!(conflict["status"], "ERROR");
        assert_eq!(conflict["diagnosticCode"], "SXB-LIVE-DIVIDEND");
        assert_eq!(conflict["sequence"], 3);
        assert_eq!(conflict["stateHash"], frozen_hash);

        let snapshot_request = json!({
            "expectedGeneration": generation,
            "expectedSequence": 3
        })
        .to_string();
        let snapshot = dispatch(restored_handle, 43, &snapshot_request)?;
        let runtime_snapshot: Vec<u8> =
            serde_json::from_value(snapshot["result"]["runtimeSnapshot"].clone())?;
        let decoded = decode_dividend_runtime_snapshot_binary(&runtime_snapshot)?;
        assert_eq!(decoded.domain_claims().len(), 1);
        assert_eq!(
            decoded
                .domain_claim("player", "equity:explicit", 0)
                .ok_or("explicit domain claim is missing")?
                .domain(),
            sxb_corporate::DividendIncomeDomainKindV1::ExplicitDividend
        );

        let replayed = dispatch(restored_handle, 42, &command(generation, 3, freeze_body)?)?;
        assert_eq!(replayed["status"], "UNCHANGED");
        assert_eq!(replayed["sequence"], 3);
        assert_eq!(replayed["result"]["outcome"], "REPLAYED");

        let second_registered = dispatch(
            restored_handle,
            42,
            &command(
                generation,
                3,
                json!({
                    "kind": "REGISTER_ACTION",
                    "actionId": "explicit-domain-b",
                    "companyId": "company-explicit",
                    "instrumentId": "equity:explicit",
                    "announceDay": 0,
                    "recordDay": 0,
                    "exDay": 1,
                    "payDay": 2,
                    "amountPerShareMinorUnits": 5
                }),
            )?,
        )?;
        assert_eq!(second_registered["sequence"], 4);
        let second_conflict = dispatch(
            restored_handle,
            42,
            &command(
                generation,
                4,
                json!({
                    "kind": "FREEZE_RECORD_DAY",
                    "actionId": "explicit-domain-b",
                    "recordDay": 0,
                    "positions": {"equity:explicit": {"player": 100}}
                }),
            )?,
        )?;
        assert_eq!(second_conflict["status"], "ERROR");
        assert_eq!(second_conflict["sequence"], 4);
        assert_eq!(second_conflict["diagnosticCode"], "SXB-LIVE-DIVIDEND");
        dispatch(restored_handle, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?;
        dispatch(handle_id, crate::LIVE_BUFFER_OPERATION_CLOSE, "")?;
        Ok(())
    }

    #[test]
    fn monthly_report_operating_income_dividend_uses_company_profit_and_share_ratio(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut runtime = DividendRuntimeOwnerV1::new("operating-income-test".to_owned())?;
        runtime.advance_to(0)?;
        let request: FencedDividendCommandRequest = serde_json::from_value(json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "kind": "CLAIM_MONTHLY_REPORT_INCOME",
            "gameDay": 31,
            "monthBoundaryObserved": true,
            "accountId": "player",
            "signedUnits": [{"instrumentId": "eq.company-a", "signedUnits": 10_000}],
            "cleanMarks": [{"instrumentId": "eq.company-a", "priceRaw": 10_000_000}]
        }))?;
        let before = Observation {
            sequence: 0,
            generation: "0000000001".to_owned(),
            day_id: 1,
            tick: 0,
            ledger_tick: 0,
            state_hash: "before".to_owned(),
        };
        let company_inputs = vec![MonthlyDividendCompanyInputV1 {
            instrument_id: "eq.company-a".to_owned(),
            monthly_operating_income_minor_units: 1_000_000_000,
            shares_outstanding_units: 1_000_000,
        }];
        let applied = super::apply_monthly_report_claim(
            &mut runtime,
            &request,
            &before,
            &company_inputs,
            false,
        )
        .map_err(|failure| {
            std::io::Error::new(
                std::io::ErrorKind::Other,
                format!(
                    "{}: {}",
                    failure.code,
                    failure.diagnostic.unwrap_or_default()
                ),
            )
        })?;
        assert_eq!(
            applied.policy_version.as_deref(),
            Some("monthly-dividend-operating-income-v2")
        );
        assert_eq!(applied.monthly_yield_ppm, Some(300_000));
        assert_eq!(applied.lines.len(), 1);
        assert_eq!(applied.lines[0].amount_minor_units, 3_000_000);
        assert_eq!(applied.write_report, Some(true));
        assert_eq!(applied.outcome.as_deref(), Some("APPLIED"));
        let replayed = super::apply_monthly_report_claim(
            &mut runtime,
            &request,
            &before,
            &company_inputs,
            false,
        )
        .map_err(|failure| {
            std::io::Error::new(
                std::io::ErrorKind::Other,
                format!(
                    "{}: {}",
                    failure.code,
                    failure.diagnostic.unwrap_or_default()
                ),
            )
        })?;
        assert_eq!(replayed.outcome.as_deref(), Some("REPLAYED"));
        assert_eq!(replayed.write_report, Some(true));
        Ok(())
    }

    #[test]
    fn preview_monthly_report_income_returns_projection_without_claiming(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut runtime =
            DividendRuntimeOwnerV1::new("preview-income-test".to_owned()).expect("runtime");
        runtime.advance_to(0).expect("advance runtime");
        let request: FencedDividendCommandRequest = serde_json::from_value(json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "kind": "PREVIEW_MONTHLY_REPORT_INCOME",
            "gameDay": 31,
            "monthBoundaryObserved": false,
            "accountId": "player",
            "signedUnits": [{"instrumentId": "eq.company-a", "signedUnits": 10_000}],
            "cleanMarks": [{"instrumentId": "eq.company-a", "priceRaw": 10_000_000}]
        }))
        .expect("request");
        let before = Observation {
            sequence: 0,
            generation: "0000000001".to_owned(),
            day_id: 1,
            tick: 0,
            ledger_tick: 0,
            state_hash: "before".to_owned(),
        };
        let company_inputs = vec![MonthlyDividendCompanyInputV1 {
            instrument_id: "eq.company-a".to_owned(),
            monthly_operating_income_minor_units: 1_000_000_000,
            shares_outstanding_units: 1_000_000,
        }];
        let state_hash = runtime.state_hash().to_owned();
        let preview = super::apply_monthly_report_claim(
            &mut runtime,
            &request,
            &before,
            &company_inputs,
            true,
        )
        .map_err(|failure| {
            std::io::Error::new(
                std::io::ErrorKind::Other,
                format!(
                    "{}: {}",
                    failure.code,
                    failure.diagnostic.unwrap_or_default()
                ),
            )
        })?;
        assert_eq!(preview.total_income_minor_units, Some(3_000_000));
        assert_eq!(preview.write_report, Some(false));
        assert_eq!(preview.outcome.as_deref(), Some("DEFERRED"));
        assert_eq!(preview.runtime_state_hash, state_hash);
        assert_eq!(preview.service_day, Some(0));
        assert_eq!(runtime.state_hash(), state_hash);
        Ok(())
    }
}
