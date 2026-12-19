//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_funds.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   在 live handle 上承载基金 runtime owner 的安装、服务推进、NAV 发布、申赎、结算意图、
//!   终止、只读视图和规范快照读取。基金领域状态机由 sxb-funds 持有，本模块只做协议、
//!   generation/sequence 栅栏、容量控制和 ABI 投影。
//!
//! 边界与不变量：
//!   只接受 FundRuntimeOwner，不再维护裸 FundBook 双路径。业务命令只使用 owner 内服务时钟；
//!   基金候选通过 handle 的统一 committed state 发布，失败命令不得留下基金或核心状态半更新，
//!   读取命令不推进 sequence。结算只返回 intent，不能直接改账本。
//!
//! 失败语义：
//!   runtime 缺失、服务时钟缺失、canonical 哈希损坏、未知字段或超限时 fail closed。
//!
//! 已知风险：
//!   NAV 认证仍由上层适配器负责；外部账本成功后必须由上层调用 `MARK_SETTLED`。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use super::{
    attach_observation, commit_committed_candidate, fence, fence_generation, guarded,
    parse_request, run_handle, HandleEntry, LiveFailure, LiveHandleResponse, Observation,
    SharedFundRuntime, MAX_ACTIVE_FUND_RUNTIME_BYTES,
};
use serde::Deserialize;
use serde_json::{json, Value};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, Weak};
use sxb_funds::{
    decode_fund_runtime_snapshot, encode_fund_runtime_snapshot, FundCalendarPolicyV1,
    FundDefinitionV1, FundFeePolicyV1, FundMutationOutcomeV1, FundNavSourceV1, FundOrderRequestV1,
    FundOrderV1, FundQuotaPolicyV1, FundRuntimeOwnerV1, FundServiceAdvanceV1,
};
use sxb_types::{Money, Price, Quantity};

const MAX_FUND_RUNTIME_JSON_CHARACTERS: usize = 64 * 1024 * 1024;
static FUND_RUNTIMES: OnceLock<Mutex<std::collections::BTreeMap<String, Weak<SharedFundRuntime>>>> =
    OnceLock::new();

/// 安装或执行一条基金 runtime 命令。
pub(crate) fn fund_command(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedFundCommandRequest =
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

            if request.kind == "INSTALL_RUNTIME_SNAPSHOT" {
                let source = request.runtime_json.ok_or_else(|| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with("INSTALL_RUNTIME_SNAPSHOT requires runtimeJson")
                })?;
                let runtime = decode_fund_runtime_snapshot(&source).map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
                require_initialized_runtime(&runtime, &before)?;
                return publish_fund_runtime(
                    handle_id,
                    entry,
                    before,
                    runtime,
                    expected_sequence,
                    "FUND_RUNTIME_INSTALLED",
                    json!({
                        "currentTick": null,
                        "serviceDay": null
                    }),
                );
            }

            if request.kind == "INITIALIZE_STAGE5_RUNTIME" {
                let runtime = initialize_stage5_runtime(&request, &before)?;
                let service = runtime_service_view(&runtime)?;
                return publish_fund_runtime(
                    handle_id,
                    entry,
                    before,
                    runtime,
                    expected_sequence,
                    "FUND_RUNTIME_INITIALIZED",
                    service,
                );
            }

            let mut candidate = entry
                .committed
                .fund_runtime
                .as_ref()
                .map(|shared| shared.owner.clone())
                .ok_or_else(|| {
                    LiveFailure::with_observation("SXB-LIVE-FUND-RUNTIME-REQUIRED", before.clone())
                        .diagnostic_with("fund runtime must be initialized or installed first")
                })?;
            let result = apply_command(&mut candidate, &request, &before)?;
            publish_fund_runtime(
                handle_id,
                entry,
                before,
                candidate,
                expected_sequence,
                "FUND_COMMAND_APPLIED",
                result,
            )
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

/// 读取 canonical 基金 runtime 快照。
pub(crate) fn read_fund_snapshot(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedFundReadRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let Some(shared) = entry.committed.fund_runtime.as_ref() else {
                return Ok(LiveHandleResponse::success(
                    "NO_FUND_RUNTIME",
                    handle_id,
                    before,
                    None,
                    None,
                ));
            };
            let runtime_json = encode_fund_runtime_snapshot(&shared.owner).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
            require_fund_payload_size(&runtime_json, &before)?;
            Ok(LiveHandleResponse::success(
                "FUND_RUNTIME_SNAPSHOT",
                handle_id,
                before,
                Some(json!({
                    "runtimeJson": runtime_json,
                    "runtimeStateHash": shared.owner.state_hash(),
                    "bookStateHash": shared.owner.book().state_hash(),
                    "runtimeSchemaVersion": shared.owner.schema_version(),
                    "serviceTick": shared.owner.service_tick(),
                    "serviceDay": shared.owner.service_day(),
                })),
                None,
            ))
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

/// 读取基金定义、订单、服务时钟、NAV 游标和终止状态的只读视图。
pub(crate) fn read_fund_view(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedFundViewRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let Some(shared) = entry.committed.fund_runtime.as_ref() else {
                return Ok(LiveHandleResponse::success(
                    "NO_FUND_RUNTIME",
                    handle_id,
                    before,
                    None,
                    None,
                ));
            };
            let owner = &shared.owner;
            let book = owner.book();
            let definitions = book
                .definitions()
                .values()
                .map(definition_view)
                .collect::<Result<Vec<_>, _>>()
                .map_err(|failure| attach_observation(failure, &before))?;
            let orders = book
                .orders()
                .values()
                .filter(|order| {
                    request
                        .order_id
                        .as_deref()
                        .is_none_or(|id| id == order.order_id())
                })
                .map(order_view)
                .collect::<Result<Vec<_>, _>>()
                .map_err(|failure| attach_observation(failure, &before))?;
            let runtime = book
                .definitions()
                .keys()
                .filter_map(|fund_id| {
                    book.runtime(fund_id).map(|value| {
                        json!({
                            "fundId": fund_id,
                            "status": value.status().persisted_name(),
                            "terminationId": value.termination_id(),
                            "terminationStartedTick": value.termination_started_tick(),
                            "terminationCompletedTick": value.termination_completed_tick(),
                            "finalNavSnapshotId": value.final_nav_snapshot_id(),
                            "finalNavRaw": value.final_nav().map(Price::raw),
                        })
                    })
                })
                .collect::<Vec<_>>();
            let nav_cursors = owner
                .nav_cursors()
                .values()
                .map(|cursor| {
                    json!({
                        "fundId": cursor.fund_id(),
                        "lastCutoffTick": cursor.last_cutoff_tick(),
                        "lastPublishedTick": cursor.last_published_tick(),
                        "lastSnapshotId": cursor.last_snapshot_id(),
                        "lastSnapshotHash": cursor.last_snapshot_hash(),
                        "cursorHash": cursor.cursor_hash(),
                    })
                })
                .collect::<Vec<_>>();
            Ok(LiveHandleResponse::success(
                "FUND_VIEW",
                handle_id,
                before,
                Some(json!({
                    "bookStateHash": book.state_hash(),
                    "runtimeStateHash": owner.state_hash(),
                    "runtimeSchemaVersion": owner.schema_version(),
                    "serviceTick": owner.service_tick(),
                    "serviceDay": owner.service_day(),
                    "navCursors": nav_cursors,
                    "definitions": definitions,
                    "orders": orders,
                    "runtime": runtime,
                })),
                None,
            ))
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn initialize_stage5_runtime(
    request: &FencedFundCommandRequest,
    before: &Observation,
) -> Result<FundRuntimeOwnerV1, LiveFailure> {
    let calendar = FundCalendarPolicyV1::stage5_default().map_err(fund_failure)?;
    let fee = FundFeePolicyV1::new(100, 0, 0).map_err(fund_failure)?;
    let quota = FundQuotaPolicyV1::new(
        Money::from_whole_credits(1_000_000).map_err(fund_failure)?,
        1_000_000,
    )
    .map_err(fund_failure)?;
    let composite = FundDefinitionV1::stage5_composite_index(
        request
            .index_id
            .clone()
            .unwrap_or_else(|| "sxb-composite".to_owned()),
        fee,
        calendar,
        quota,
    )
    .map_err(fund_failure)?;
    let money_market = FundDefinitionV1::stage5_money_market(
        request
            .money_market_policy_id
            .clone()
            .unwrap_or_else(|| "money-market-v1".to_owned()),
        fee,
        calendar,
        quota,
    )
    .map_err(fund_failure)?;
    let service_tick = required_i64(request.service_tick, "serviceTick", before)?;
    let service_day = required_u64(request.service_day, "serviceDay", before)?;
    let mut runtime = FundRuntimeOwnerV1::new(
        required(request.runtime_id.clone(), "runtimeId", before)?,
        composite,
        money_market,
    )
    .map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
            .diagnostic_with(error.to_string())
    })?;
    runtime
        .advance_to(service_tick, service_day)
        .map_err(|error| {
            LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                .diagnostic_with(error.to_string())
        })?;
    Ok(runtime)
}

fn require_initialized_runtime(
    runtime: &FundRuntimeOwnerV1,
    before: &Observation,
) -> Result<(), LiveFailure> {
    if runtime.service_tick().is_none() || runtime.service_day().is_none() {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-FUND-RUNTIME-REQUIRED",
            before.clone(),
        )
        .diagnostic_with("fund runtime snapshot must contain its service clock"));
    }
    Ok(())
}

fn apply_command(
    runtime: &mut FundRuntimeOwnerV1,
    request: &FencedFundCommandRequest,
    before: &Observation,
) -> Result<Value, LiveFailure> {
    match request.kind.as_str() {
        "ADVANCE_SERVICE_CLOCK" => {
            let service_tick = required_i64(request.service_tick, "serviceTick", before)?;
            let service_day = required_u64(request.service_day, "serviceDay", before)?;
            let result = runtime
                .advance_to(service_tick, service_day)
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            Ok(service_advance_view(&result))
        }
        "PUBLISH_NAV" => {
            let fund_id = required(request.fund_id.clone(), "fundId", before)?;
            let nav = Price::from_raw(required_i64(request.nav_raw, "navRaw", before)?)
                .map_err(fund_failure)?;
            let source = nav_source(request, before)?;
            let result = runtime
                .publish_nav(
                    &fund_id,
                    required_i64(request.cutoff_tick, "cutoffTick", before)?,
                    required_i64(request.published_tick, "publishedTick", before)?,
                    nav,
                    source,
                    required(request.source_version.clone(), "sourceVersion", before)?,
                )
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            Ok(json!({
                "fundId": fund_id,
                "navSnapshotId": result.value().snapshot_id(),
                "navRaw": nav.raw(),
                "mutationOutcome": mutation_outcome_name(result.outcome()),
            }))
        }
        "SUBMIT_ORDER" => {
            guard_optional_command_tick(request.submitted_tick, runtime, before, "submittedTick")?;
            let request_value = if request.units.is_some() {
                FundOrderRequestV1::Redeem {
                    units: Quantity::from_units(required_i64(request.units, "units", before)?)
                        .map_err(fund_failure)?,
                }
            } else {
                FundOrderRequestV1::Subscribe {
                    amount: Money::from_minor_units(required_i64(
                        request.amount_minor_units,
                        "amountMinorUnits",
                        before,
                    )?),
                }
            };
            let result = runtime
                .submit_order(
                    required(request.account_id.clone(), "accountId", before)?,
                    &required(request.fund_id.clone(), "fundId", before)?,
                    required(request.client_request_id.clone(), "clientRequestId", before)?,
                    request_value,
                )
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            Ok(json!({
                "order": order_view(result.order())?,
                "mutationOutcome": mutation_outcome_name(result.outcome()),
            }))
        }
        "CANCEL_ORDER" => {
            guard_optional_command_tick(request.current_tick, runtime, before, "currentTick")?;
            let result = runtime
                .cancel_order(
                    &required(request.order_id.clone(), "orderId", before)?,
                    required(request.reason_code.clone(), "reasonCode", before)?,
                )
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            Ok(json!({
                "order": order_view(result.order())?,
                "mutationOutcome": mutation_outcome_name(result.outcome()),
            }))
        }
        "CONFIRM_WINDOW" => {
            guard_optional_command_tick(request.current_tick, runtime, before, "currentTick")?;
            let service_tick = runtime.service_tick().ok_or_else(|| {
                LiveFailure::with_observation("SXB-LIVE-FUND-RUNTIME-REQUIRED", before.clone())
            })?;
            if request
                .cutoff_tick
                .is_some_and(|cutoff_tick| cutoff_tick > service_tick)
            {
                return Err(
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with("cutoffTick cannot be later than the service clock"),
                );
            }
            if let Some(fund_id) = request.fund_id.as_deref() {
                if runtime.book().definition(fund_id).is_none() {
                    return Err(
                        LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                            .diagnostic_with("CONFIRM_WINDOW references an unknown fundId"),
                    );
                }
            }
            let service_day = runtime.service_day().ok_or_else(|| {
                LiveFailure::with_observation("SXB-LIVE-FUND-RUNTIME-REQUIRED", before.clone())
            })?;
            let result = runtime
                .advance_to(service_tick, service_day)
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            Ok(service_advance_view(&result))
        }
        "PREPARE_SETTLEMENT" => {
            guard_optional_command_tick(request.current_tick, runtime, before, "currentTick")?;
            let result = runtime
                .prepare_settlement(&required(request.order_id.clone(), "orderId", before)?)
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            Ok(json!({
                "intentId": result.intent_id(),
                "intentHash": result.intent().intent_hash(),
                "orderId": result.intent().order_id(),
                "accountId": result.intent().account_id(),
                "fundId": result.intent().fund_id(),
                "navSnapshotId": result.intent().nav_snapshot_id(),
                "cashDeltaMinorUnits": result.intent().cash_delta().map_err(fund_failure)?.minor_units(),
                "unitDelta": result.intent().unit_delta().map_err(fund_failure)?,
                "mutationOutcome": mutation_outcome_name(result.outcome()),
            }))
        }
        "MARK_SETTLED" => {
            guard_optional_command_tick(request.current_tick, runtime, before, "currentTick")?;
            let result = runtime
                .acknowledge_settlement(
                    &required(request.order_id.clone(), "orderId", before)?,
                    required(
                        request.ledger_transaction_id.clone(),
                        "ledgerTransactionId",
                        before,
                    )?,
                )
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            Ok(json!({
                "order": order_view(result.order())?,
                "mutationOutcome": mutation_outcome_name(result.outcome()),
            }))
        }
        "BEGIN_TERMINATION" => {
            guard_optional_command_tick(request.current_tick, runtime, before, "currentTick")?;
            let fund_id = required(request.fund_id.clone(), "fundId", before)?;
            let result = runtime
                .begin_termination(
                    &fund_id,
                    required(request.termination_id.clone(), "terminationId", before)?,
                )
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            Ok(json!({
                "fundId": fund_id,
                "status": result.runtime().status().persisted_name(),
                "mutationOutcome": mutation_outcome_name(result.outcome()),
            }))
        }
        "COMPLETE_TERMINATION" => {
            guard_optional_command_tick(request.current_tick, runtime, before, "currentTick")?;
            let result = runtime
                .complete_termination(
                    &required(request.fund_id.clone(), "fundId", before)?,
                    &required(request.termination_id.clone(), "terminationId", before)?,
                    &required(
                        request.final_nav_snapshot_id.clone(),
                        "finalNavSnapshotId",
                        before,
                    )?,
                )
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            Ok(json!({
                "terminationId": result.record().record_id(),
                "fundId": result.record().fund_id(),
                "finalNavSnapshotId": result.record().final_nav_snapshot_id(),
                "mutationOutcome": mutation_outcome_name(result.outcome()),
            }))
        }
        "INSTALL_RUNTIME_SNAPSHOT" | "INITIALIZE_STAGE5_RUNTIME" => Err(
            LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                .diagnostic_with("fund installation command was not dispatched by the installer"),
        ),
        _ => Err(
            LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                .diagnostic_with("unknown fund command"),
        ),
    }
}

fn guard_optional_command_tick(
    requested_tick: Option<i64>,
    runtime: &FundRuntimeOwnerV1,
    before: &Observation,
    field: &'static str,
) -> Result<(), LiveFailure> {
    if let Some(requested_tick) = requested_tick {
        if runtime.service_tick() != Some(requested_tick) {
            return Err(
                LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                    .diagnostic_with(format!("{field} must equal the fund runtime service clock")),
            );
        }
    }
    Ok(())
}

fn nav_source(
    request: &FencedFundCommandRequest,
    before: &Observation,
) -> Result<FundNavSourceV1, LiveFailure> {
    let source_kind = required(request.source_kind.clone(), "sourceKind", before)?;
    match source_kind.as_str() {
        "COMPOSITE_INDEX_CLOSE" => Ok(FundNavSourceV1::CompositeIndexClose {
            index_id: required(request.source_index_id.clone(), "sourceIndexId", before)?,
            certified_snapshot_id: required(
                request.certified_snapshot_id.clone(),
                "certifiedSnapshotId",
                before,
            )?,
        }),
        "MONEY_MARKET_VALUATION" => Ok(FundNavSourceV1::MoneyMarketValuation {
            policy_id: required(request.source_policy_id.clone(), "sourcePolicyId", before)?,
            valuation_id: required(request.valuation_id.clone(), "valuationId", before)?,
        }),
        "TERMINATION_MEDIAN" => Ok(FundNavSourceV1::TerminationMedian {
            termination_id: required(
                request.source_termination_id.clone(),
                "sourceTerminationId",
                before,
            )?,
            record_series_id: required(request.record_series_id.clone(), "recordSeriesId", before)?,
            record_version: u32::try_from(required_i64(
                request.record_version,
                "recordVersion",
                before,
            )?)
            .map_err(|_| {
                LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                    .diagnostic_with("recordVersion exceeds u32")
            })?,
        }),
        _ => Err(
            LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                .diagnostic_with("unsupported NAV source"),
        ),
    }
}

fn service_advance_view(result: &FundServiceAdvanceV1) -> Value {
    json!({
        "previousTick": result.previous_tick(),
        "currentTick": result.current_tick(),
        "serviceDay": result.service_day(),
        "waitingNav": result.waiting_nav(),
        "queued": result.queued(),
        "confirmed": result.confirmed(),
        "pendingSettlement": result.pending_settlement(),
        "settled": result.settled(),
        "cancelled": result.cancelled(),
        "rejected": result.rejected(),
        "newlyConfirmed": result.newly_confirmed(),
        "newlyPendingSettlement": result.newly_pending_settlement(),
    })
}

fn runtime_service_view(runtime: &FundRuntimeOwnerV1) -> Result<Value, LiveFailure> {
    let service_tick = runtime.service_tick().ok_or_else(|| {
        LiveFailure::diagnostic("SXB-LIVE-FUND-RUNTIME-REQUIRED", "serviceTick is missing")
    })?;
    let service_day = runtime.service_day().ok_or_else(|| {
        LiveFailure::diagnostic("SXB-LIVE-FUND-RUNTIME-REQUIRED", "serviceDay is missing")
    })?;
    Ok(json!({
        "previousTick": null,
        "currentTick": service_tick,
        "serviceDay": service_day,
        "waitingNav": [],
        "queued": [],
        "confirmed": [],
        "pendingSettlement": [],
        "settled": [],
        "cancelled": [],
        "rejected": [],
        "newlyConfirmed": [],
        "newlyPendingSettlement": [],
    }))
}

fn definition_view(definition: &FundDefinitionV1) -> Result<Value, LiveFailure> {
    serde_json::to_value(definition)
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-FUND", error.to_string()))
}

fn order_view(order: &FundOrderV1) -> Result<Value, LiveFailure> {
    serde_json::to_value(order)
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-FUND", error.to_string()))
}

fn required(
    value: Option<String>,
    label: &'static str,
    before: &Observation,
) -> Result<String, LiveFailure> {
    value.ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
            .diagnostic_with(format!("{label} is required"))
    })
}

fn required_i64(
    value: Option<i64>,
    label: &'static str,
    before: &Observation,
) -> Result<i64, LiveFailure> {
    value.ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
            .diagnostic_with(format!("{label} is required"))
    })
}

fn required_u64(
    value: Option<u64>,
    label: &'static str,
    before: &Observation,
) -> Result<u64, LiveFailure> {
    value.ok_or_else(|| {
        LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
            .diagnostic_with(format!("{label} is required"))
    })
}

fn fund_failure(error: impl std::fmt::Display) -> LiveFailure {
    LiveFailure::diagnostic("SXB-LIVE-FUND", error.to_string())
}

fn mutation_outcome_name(outcome: FundMutationOutcomeV1) -> &'static str {
    match outcome {
        FundMutationOutcomeV1::Applied => "APPLIED",
        FundMutationOutcomeV1::Replayed => "REPLAYED",
    }
}

fn require_fund_payload_size(source: &str, before: &Observation) -> Result<(), LiveFailure> {
    if source.len() > MAX_FUND_RUNTIME_JSON_CHARACTERS {
        return Err(
            LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                .diagnostic_with("fund runtime exceeds 64 MiB"),
        );
    }
    Ok(())
}

fn publish_fund_runtime(
    handle_id: u64,
    entry: &mut HandleEntry,
    before: Observation,
    runtime: FundRuntimeOwnerV1,
    expected_sequence: u64,
    status: &'static str,
    mut result: Value,
) -> Result<LiveHandleResponse, LiveFailure> {
    let encoded = encode_fund_runtime_snapshot(&runtime).map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
            .diagnostic_with(error.to_string())
    })?;
    require_fund_payload_size(&encoded, &before)?;
    add_runtime_fields(&runtime, &mut result);
    let same = entry
        .committed
        .fund_runtime
        .as_ref()
        .is_some_and(|existing| existing.owner == runtime);
    if same {
        if expected_sequence != entry.sequence
            && expected_sequence.checked_add(1) != Some(entry.sequence)
        {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-HANDLE-SEQUENCE",
                before,
            ));
        }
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
    let shared = share_fund_runtime(
        runtime,
        encoded.len(),
        entry.committed.fund_runtime.as_ref(),
    )
    .map_err(|failure| attach_observation(failure, &before))?;
    let mut candidate = entry.committed.clone();
    candidate.fund_runtime = Some(shared);
    commit_committed_candidate(handle_id, entry, candidate, before, status, result, None)
}

fn add_runtime_fields(runtime: &FundRuntimeOwnerV1, result: &mut Value) {
    if let Some(object) = result.as_object_mut() {
        object.insert(
            "bookStateHash".to_owned(),
            json!(runtime.book().state_hash()),
        );
        object.insert("runtimeStateHash".to_owned(), json!(runtime.state_hash()));
        object.insert(
            "runtimeSchemaVersion".to_owned(),
            json!(runtime.schema_version()),
        );
        object.insert("serviceTick".to_owned(), json!(runtime.service_tick()));
        object.insert("serviceDay".to_owned(), json!(runtime.service_day()));
    }
}

pub(super) fn share_fund_runtime(
    runtime: FundRuntimeOwnerV1,
    canonical_bytes: usize,
    replaced: Option<&Arc<SharedFundRuntime>>,
) -> Result<Arc<SharedFundRuntime>, LiveFailure> {
    let state_hash = runtime.state_hash().to_owned();
    let mut runtimes = lock_fund_runtimes();
    runtimes.retain(|_, value| value.strong_count() > 0);
    if let Some(existing) = runtimes.get(&state_hash).and_then(Weak::upgrade) {
        if existing.owner == runtime {
            return Ok(existing);
        }
        return Err(LiveFailure::new("SXB-LIVE-FUND-HASH"));
    }
    let mut active_bytes = 0usize;
    for value in runtimes.values().filter_map(Weak::upgrade) {
        active_bytes = active_bytes
            .checked_add(value.canonical_bytes)
            .ok_or_else(|| LiveFailure::new("SXB-LIVE-FUND-CAPACITY"))?;
    }
    let replaced_bytes = replaced
        .filter(|value| Arc::strong_count(value) == 1)
        .map_or(0, |value| value.canonical_bytes);
    let next_bytes = active_bytes
        .checked_sub(replaced_bytes)
        .and_then(|value| value.checked_add(canonical_bytes))
        .ok_or_else(|| LiveFailure::new("SXB-LIVE-FUND-CAPACITY"))?;
    if next_bytes > MAX_ACTIVE_FUND_RUNTIME_BYTES {
        return Err(LiveFailure::new("SXB-LIVE-FUND-CAPACITY"));
    }
    let shared = Arc::new(SharedFundRuntime {
        owner: runtime,
        canonical_bytes,
    });
    runtimes.insert(state_hash, Arc::downgrade(&shared));
    Ok(shared)
}

fn lock_fund_runtimes(
) -> MutexGuard<'static, std::collections::BTreeMap<String, Weak<SharedFundRuntime>>> {
    match fund_runtimes().lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    }
}

fn fund_runtimes() -> &'static Mutex<std::collections::BTreeMap<String, Weak<SharedFundRuntime>>> {
    FUND_RUNTIMES.get_or_init(|| Mutex::new(std::collections::BTreeMap::new()))
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedFundCommandRequest {
    expected_generation: String,
    expected_sequence: u64,
    kind: String,
    runtime_json: Option<String>,
    runtime_id: Option<String>,
    index_id: Option<String>,
    money_market_policy_id: Option<String>,
    service_tick: Option<i64>,
    service_day: Option<u64>,
    fund_id: Option<String>,
    cutoff_tick: Option<i64>,
    published_tick: Option<i64>,
    nav_raw: Option<i64>,
    source_kind: Option<String>,
    source_index_id: Option<String>,
    certified_snapshot_id: Option<String>,
    source_policy_id: Option<String>,
    valuation_id: Option<String>,
    source_termination_id: Option<String>,
    record_series_id: Option<String>,
    record_version: Option<i64>,
    source_version: Option<String>,
    account_id: Option<String>,
    client_request_id: Option<String>,
    amount_minor_units: Option<i64>,
    units: Option<i64>,
    submitted_tick: Option<i64>,
    order_id: Option<String>,
    reason_code: Option<String>,
    current_tick: Option<i64>,
    ledger_transaction_id: Option<String>,
    termination_id: Option<String>,
    final_nav_snapshot_id: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedFundReadRequest {
    expected_generation: String,
    expected_sequence: u64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FencedFundViewRequest {
    expected_generation: String,
    expected_sequence: u64,
    order_id: Option<String>,
}

#[cfg(test)]
mod tests {
    use super::{fund_command, read_fund_snapshot, read_fund_view};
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

    fn generation_text(value: &Value) -> Result<&str, Box<dyn std::error::Error>> {
        value["generation"]
            .as_str()
            .ok_or_else(|| "generation is missing".into())
    }

    #[test]
    fn runtime_install_read_advance_nav_and_settlement_intent_round_trip(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize(CONFIG))?;
        let handle_id = handle(&initialized)?;
        let generation = generation_text(&initialized)?;
        let created = response(&fund_command(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 0,
                "kind": "INITIALIZE_STAGE5_RUNTIME",
                "runtimeId": "fund-runtime-abi-test",
                "serviceTick": 1,
                "serviceDay": 0,
                "indexId": "sxb-composite",
                "moneyMarketPolicyId": "money-market-v1"
            })
            .to_string(),
        ))?;
        assert_eq!(created["status"], "FUND_RUNTIME_INITIALIZED");
        assert_eq!(created["sequence"], 1);
        assert_eq!(created["result"]["runtimeSchemaVersion"], 1);
        assert_eq!(created["result"]["serviceTick"], 1);

        let submit_body = json!({
            "expectedGeneration": generation,
            "expectedSequence": 1,
            "kind": "SUBMIT_ORDER",
            "accountId": "account-runtime-abi",
            "fundId": "fund-composite-index-v1",
            "clientRequestId": "runtime-abi-request-1",
            "amountMinorUnits": 1000000,
            "submittedTick": 1
        });
        let submitted = response(&fund_command(handle_id, &submit_body.to_string()))?;
        assert_eq!(submitted["status"], "FUND_COMMAND_APPLIED");
        assert_eq!(submitted["sequence"], 2);
        let replayed = response(&fund_command(handle_id, &submit_body.to_string()))?;
        assert_eq!(replayed["status"], "UNCHANGED");
        assert_eq!(replayed["sequence"], 2);

        let advanced = response(&fund_command(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 2,
                "kind": "ADVANCE_SERVICE_CLOCK",
                "serviceTick": 12,
                "serviceDay": 6
            })
            .to_string(),
        ))?;
        assert_eq!(advanced["status"], "FUND_COMMAND_APPLIED");
        assert_eq!(advanced["sequence"], 3);
        assert_eq!(advanced["result"]["currentTick"], 12);
        assert_eq!(
            advanced["result"]["waitingNav"].as_array().map(Vec::len),
            Some(1)
        );

        let nav = response(&fund_command(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 3,
                "kind": "PUBLISH_NAV",
                "fundId": "fund-composite-index-v1",
                "cutoffTick": 10,
                "publishedTick": 11,
                "navRaw": 10000,
                "sourceKind": "COMPOSITE_INDEX_CLOSE",
                "sourceIndexId": "sxb-composite",
                "certifiedSnapshotId": "certified-close-1",
                "sourceVersion": "fund-abi-test-v1"
            })
            .to_string(),
        ))?;
        assert_eq!(nav["status"], "FUND_COMMAND_APPLIED");
        assert_eq!(nav["sequence"], 4);
        assert!(nav["result"]["navSnapshotId"].as_str().is_some());

        let confirmed = response(&fund_command(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 4,
                "kind": "CONFIRM_WINDOW",
                "fundId": "fund-composite-index-v1",
                "cutoffTick": 10
            })
            .to_string(),
        ))?;
        assert_eq!(confirmed["status"], "FUND_COMMAND_APPLIED");
        assert_eq!(confirmed["sequence"], 5);
        let order_id = confirmed["result"]["newlyConfirmed"][0]
            .as_str()
            .ok_or("newly confirmed order is missing")?
            .to_owned();

        let settlement_due = response(&fund_command(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 5,
                "kind": "ADVANCE_SERVICE_CLOCK",
                "serviceTick": 14,
                "serviceDay": 7
            })
            .to_string(),
        ))?;
        assert_eq!(settlement_due["status"], "FUND_COMMAND_APPLIED");
        assert_eq!(settlement_due["sequence"], 6);
        assert_eq!(
            settlement_due["result"]["newlyPendingSettlement"]
                .as_array()
                .map(Vec::len),
            Some(1)
        );

        let intent = response(&fund_command(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 6,
                "kind": "PREPARE_SETTLEMENT",
                "orderId": order_id
            })
            .to_string(),
        ))?;
        assert_eq!(intent["status"], "UNCHANGED");
        assert_eq!(intent["sequence"], 6);
        assert!(intent["result"]["intentId"].as_str().is_some());
        assert!(intent["result"]["cashDeltaMinorUnits"].as_i64().is_some());

        let view = response(&read_fund_view(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 6,
                "orderId": null
            })
            .to_string(),
        ))?;
        assert_eq!(view["status"], "FUND_VIEW");
        assert_eq!(view["result"]["serviceTick"], 14);
        assert_eq!(view["result"]["serviceDay"], 7);
        assert_eq!(
            view["result"]["navCursors"].as_array().map(Vec::len),
            Some(1)
        );
        assert_eq!(
            view["result"]["definitions"].as_array().map(Vec::len),
            Some(2)
        );

        let snapshot = response(&read_fund_snapshot(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 6
            })
            .to_string(),
        ))?;
        assert_eq!(snapshot["status"], "FUND_RUNTIME_SNAPSHOT");
        assert_eq!(snapshot["result"]["serviceTick"], 14);
        assert_eq!(snapshot["result"]["serviceDay"], 7);
        let runtime_json = snapshot["result"]["runtimeJson"]
            .as_str()
            .ok_or("runtimeJson is missing")?
            .to_owned();
        assert_eq!(
            response(&super::super::close(handle_id))?["status"],
            "CLOSED"
        );

        let restored_host = response(&super::super::initialize(CONFIG))?;
        let restored_handle = handle(&restored_host)?;
        let restored_generation = generation_text(&restored_host)?;
        let installed = response(&fund_command(
            restored_handle,
            &json!({
                "expectedGeneration": restored_generation,
                "expectedSequence": 0,
                "kind": "INSTALL_RUNTIME_SNAPSHOT",
                "runtimeJson": runtime_json
            })
            .to_string(),
        ))?;
        assert_eq!(installed["status"], "FUND_RUNTIME_INSTALLED");
        assert_eq!(installed["sequence"], 1);
        let restored_snapshot = response(&read_fund_snapshot(
            restored_handle,
            &json!({
                "expectedGeneration": restored_generation,
                "expectedSequence": 1
            })
            .to_string(),
        ))?;
        assert_eq!(
            restored_snapshot["result"]["runtimeJson"],
            snapshot["result"]["runtimeJson"]
        );
        assert_eq!(
            response(&fund_command(
                restored_handle,
                &json!({
                    "expectedGeneration": restored_generation,
                    "expectedSequence": 2,
                    "kind": "ADVANCE_SERVICE_CLOCK",
                    "serviceTick": 13,
                    "serviceDay": 6
                })
                .to_string(),
            ))?["diagnosticCode"],
            "SXB-LIVE-HANDLE-SEQUENCE"
        );
        assert_eq!(
            response(&super::super::close(restored_handle))?["status"],
            "CLOSED"
        );
        Ok(())
    }

    #[test]
    fn fund_business_command_requires_runtime() -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize(CONFIG))?;
        let handle_id = handle(&initialized)?;
        let generation = generation_text(&initialized)?;
        let rejected = response(&fund_command(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 0,
                "kind": "ADVANCE_SERVICE_CLOCK",
                "serviceTick": 1,
                "serviceDay": 0
            })
            .to_string(),
        ))?;
        assert_eq!(rejected["diagnosticCode"], "SXB-LIVE-FUND-RUNTIME-REQUIRED");
        assert_eq!(rejected["sequence"], 0);
        assert_eq!(
            response(&super::super::close(handle_id))?["status"],
            "CLOSED"
        );
        Ok(())
    }

    #[test]
    fn tampered_runtime_snapshot_is_not_installed() -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize(CONFIG))?;
        let handle_id = handle(&initialized)?;
        let generation = generation_text(&initialized)?;
        response(&fund_command(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 0,
                "kind": "INITIALIZE_STAGE5_RUNTIME",
                "runtimeId": "fund-runtime-tamper-source",
                "serviceTick": 1,
                "serviceDay": 0
            })
            .to_string(),
        ))?;
        let snapshot = response(&read_fund_snapshot(
            handle_id,
            &json!({
                "expectedGeneration": generation,
                "expectedSequence": 1
            })
            .to_string(),
        ))?;
        let runtime_json = snapshot["result"]["runtimeJson"]
            .as_str()
            .ok_or("runtimeJson is missing")?;
        let tampered = runtime_json.replacen("\"serviceTick\":1", "\"serviceTick\":2", 1);
        assert_ne!(runtime_json, tampered);
        assert_eq!(
            response(&super::super::close(handle_id))?["status"],
            "CLOSED"
        );

        let target = response(&super::super::initialize(CONFIG))?;
        let target_handle = handle(&target)?;
        let target_generation = generation_text(&target)?;
        let rejected = response(&fund_command(
            target_handle,
            &json!({
                "expectedGeneration": target_generation,
                "expectedSequence": 0,
                "kind": "INSTALL_RUNTIME_SNAPSHOT",
                "runtimeJson": tampered
            })
            .to_string(),
        ))?;
        assert_eq!(rejected["diagnosticCode"], "SXB-LIVE-FUND");
        assert_eq!(rejected["sequence"], 0);
        assert_eq!(
            response(&super::super::close(target_handle))?["status"],
            "CLOSED"
        );
        Ok(())
    }
}
