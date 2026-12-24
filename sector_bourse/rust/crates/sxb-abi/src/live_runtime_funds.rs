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

use super::attach_observation;
#[cfg(test)]
use super::{commit_committed_candidate, guarded, parse_request, LiveHandleResponse};
use super::{
    commit_committed_candidate_typed, fence, fence_generation, run_handle, HandleEntry,
    LiveFailure, Observation, SharedFundRuntime, MAX_ACTIVE_FUND_RUNTIME_BYTES,
};
use serde::{Deserialize, Serialize};
#[cfg(test)]
use serde_json::{json, Value};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, Weak};
use sxb_funds::{
    decode_fund_runtime_snapshot_binary, encode_fund_runtime_snapshot_binary, FundCalendarPolicyV1,
    FundDefinitionV1, FundFeePolicyV1, FundMutationOutcomeV1, FundNavSourceV1, FundOrderRequestV1,
    FundOrderV1, FundQuotaPolicyV1, FundRuntimeOwnerV1, FundServiceAdvanceV1, FundUnderlyingV1,
};
use sxb_types::{Money, Price, Quantity};

const MAX_FUND_RUNTIME_JSON_CHARACTERS: usize = 64 * 1024 * 1024;
static FUND_RUNTIMES: OnceLock<Mutex<std::collections::BTreeMap<String, Weak<SharedFundRuntime>>>> =
    OnceLock::new();

/// 安装或执行一条基金 runtime 命令。
#[cfg(test)]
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
                let source = request.runtime_snapshot.ok_or_else(|| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with("INSTALL_RUNTIME_SNAPSHOT requires runtimeSnapshot")
                })?;
                let runtime = decode_fund_runtime_snapshot_binary(&source).map_err(|error| {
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
                    FundCommandResult {
                        kind: request.kind.clone(),
                        ..FundCommandResult::default()
                    },
                );
            }

            if request.kind == "INITIALIZE_STAGE5_RUNTIME" {
                let runtime = initialize_stage5_runtime(&request, &before)?;
                let mut result = FundCommandResult {
                    kind: request.kind.clone(),
                    ..FundCommandResult::default()
                };
                result.current_tick = runtime.service_tick();
                return publish_fund_runtime(
                    handle_id,
                    entry,
                    before,
                    runtime,
                    expected_sequence,
                    "FUND_RUNTIME_INITIALIZED",
                    result,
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

/// 执行一条已解码的基金命令并返回生成结果表。
fn fund_command_live_typed(
    handle_id: u64,
    request: FencedFundCommandRequest,
) -> Result<(Observation, &'static str, FundCommandResult), LiveFailure> {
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
        if request.kind == "INSTALL_RUNTIME_SNAPSHOT" {
            let source = request.runtime_snapshot.clone().ok_or_else(|| {
                LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                    .diagnostic_with("INSTALL_RUNTIME_SNAPSHOT requires runtimeSnapshot")
            })?;
            let runtime = decode_fund_runtime_snapshot_binary(&source).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
            require_initialized_runtime(&runtime, &before)?;
            return publish_fund_runtime_typed(
                entry,
                before,
                runtime,
                expected_sequence,
                "FUND_RUNTIME_INSTALLED",
                FundCommandResult {
                    kind: request.kind.clone(),
                    ..FundCommandResult::default()
                },
            );
        }
        if request.kind == "INITIALIZE_STAGE5_RUNTIME" {
            let runtime = initialize_stage5_runtime(&request, &before)?;
            let mut result = FundCommandResult {
                kind: request.kind.clone(),
                ..FundCommandResult::default()
            };
            result.current_tick = runtime.service_tick();
            return publish_fund_runtime_typed(
                entry,
                before,
                runtime,
                expected_sequence,
                "FUND_RUNTIME_INITIALIZED",
                result,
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
        publish_fund_runtime_typed(
            entry,
            before,
            candidate,
            expected_sequence,
            "FUND_COMMAND_APPLIED",
            result,
        )
    })
}

/// 读取 canonical 基金 runtime 快照。
#[cfg(test)]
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
            let runtime_snapshot =
                encode_fund_runtime_snapshot_binary(&shared.owner).map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            require_fund_payload_size(&runtime_snapshot, &before)?;
            Ok(LiveHandleResponse::success(
                "FUND_RUNTIME_SNAPSHOT",
                handle_id,
                before,
                Some(json!({
                    "runtimeSnapshot": runtime_snapshot,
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

fn read_fund_snapshot_live_typed(
    handle_id: u64,
    request: FencedFundReadRequest,
) -> Result<(Observation, &'static str, FundSnapshotReadResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let Some(shared) = entry.committed.fund_runtime.as_ref() else {
            return Ok((
                before,
                "NO_FUND_RUNTIME",
                FundSnapshotReadResult {
                    runtime_snapshot: Vec::new(),
                    runtime_state_hash: String::new(),
                    book_state_hash: String::new(),
                    runtime_schema_version: 0,
                    service_tick: None,
                    service_day: None,
                },
            ));
        };
        let runtime_snapshot =
            encode_fund_runtime_snapshot_binary(&shared.owner).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
        require_fund_payload_size(&runtime_snapshot, &before)?;
        Ok((
            before,
            "FUND_RUNTIME_SNAPSHOT",
            FundSnapshotReadResult {
                runtime_snapshot,
                runtime_state_hash: shared.owner.state_hash().to_owned(),
                book_state_hash: shared.owner.book().state_hash().to_owned(),
                runtime_schema_version: shared.owner.schema_version(),
                service_tick: shared.owner.service_tick(),
                service_day: shared.owner.service_day(),
            },
        ))
    })
}

/// 读取基金定义、订单、服务时钟、NAV 游标和终止状态的只读视图。
#[cfg(test)]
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

fn read_fund_view_live_typed(
    handle_id: u64,
    request: FencedFundViewRequest,
) -> Result<(Observation, &'static str, FundViewReadResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let Some(shared) = entry.committed.fund_runtime.as_ref() else {
            return Ok((
                before,
                "NO_FUND_RUNTIME",
                FundViewReadResult {
                    book_state_hash: String::new(),
                    runtime_state_hash: String::new(),
                    runtime_schema_version: 0,
                    service_tick: None,
                    service_day: None,
                    nav_cursors: Vec::new(),
                    definitions: Vec::new(),
                    orders: Vec::new(),
                    runtime: Vec::new(),
                },
            ));
        };
        let owner = &shared.owner;
        let book = owner.book();
        let definitions = book
            .definitions()
            .values()
            .map(definition_view_typed)
            .collect();
        let orders = book
            .orders()
            .values()
            .filter(|order| {
                request
                    .order_id
                    .as_deref()
                    .is_none_or(|id| id == order.order_id())
            })
            .map(order_view_typed)
            .collect();
        let runtime = book
            .definitions()
            .keys()
            .filter_map(|fund_id| {
                book.runtime(fund_id)
                    .map(|value| runtime_view_typed(fund_id, value))
            })
            .collect();
        let nav_cursors = owner
            .nav_cursors()
            .values()
            .map(nav_cursor_view_typed)
            .collect();
        Ok((
            before,
            "FUND_VIEW",
            FundViewReadResult {
                book_state_hash: book.state_hash().to_owned(),
                runtime_state_hash: owner.state_hash().to_owned(),
                runtime_schema_version: owner.schema_version(),
                service_tick: owner.service_tick(),
                service_day: owner.service_day(),
                nav_cursors,
                definitions,
                orders,
                runtime,
            },
        ))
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
) -> Result<FundCommandResult, LiveFailure> {
    let mut output = FundCommandResult {
        kind: request.kind.clone(),
        ..FundCommandResult::default()
    };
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
            apply_service_advance(&mut output, &result);
            Ok(output)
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
            output.fund_id = Some(fund_id);
            output.nav_snapshot_id = Some(result.value().snapshot_id().to_owned());
            output.nav_raw = Some(nav.raw());
            output.mutation_outcome = Some(mutation_outcome_name(result.outcome()).to_owned());
            Ok(output)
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
            output.order = Some(order_view_typed(result.order()));
            output.mutation_outcome = Some(mutation_outcome_name(result.outcome()).to_owned());
            Ok(output)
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
            output.order = Some(order_view_typed(result.order()));
            output.mutation_outcome = Some(mutation_outcome_name(result.outcome()).to_owned());
            Ok(output)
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
            apply_service_advance(&mut output, &result);
            Ok(output)
        }
        "PREPARE_SETTLEMENT" => {
            guard_optional_command_tick(request.current_tick, runtime, before, "currentTick")?;
            let result = runtime
                .prepare_settlement(&required(request.order_id.clone(), "orderId", before)?)
                .map_err(|error| {
                    LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                        .diagnostic_with(error.to_string())
                })?;
            output.intent_id = Some(result.intent_id().to_owned());
            output.intent_hash = Some(result.intent().intent_hash().to_owned());
            output.order_id = Some(result.intent().order_id().to_owned());
            output.account_id = Some(result.intent().account_id().to_owned());
            output.fund_id = Some(result.intent().fund_id().to_owned());
            output.nav_snapshot_id = Some(result.intent().nav_snapshot_id().to_owned());
            output.cash_delta_minor_units = Some(
                result
                    .intent()
                    .cash_delta()
                    .map_err(fund_failure)?
                    .minor_units(),
            );
            output.unit_delta = Some(result.intent().unit_delta().map_err(fund_failure)?);
            output.mutation_outcome = Some(mutation_outcome_name(result.outcome()).to_owned());
            Ok(output)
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
            output.order = Some(order_view_typed(result.order()));
            output.mutation_outcome = Some(mutation_outcome_name(result.outcome()).to_owned());
            Ok(output)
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
            output.fund_id = Some(fund_id);
            output.status = Some(result.runtime().status().persisted_name().to_owned());
            output.mutation_outcome = Some(mutation_outcome_name(result.outcome()).to_owned());
            Ok(output)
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
            output.termination_id = Some(result.record().record_id().to_owned());
            output.fund_id = Some(result.record().fund_id().to_owned());
            output.final_nav_snapshot_id = Some(result.record().final_nav_snapshot_id().to_owned());
            output.mutation_outcome = Some(mutation_outcome_name(result.outcome()).to_owned());
            Ok(output)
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

fn apply_service_advance(output: &mut FundCommandResult, result: &FundServiceAdvanceV1) {
    output.previous_tick = result.previous_tick();
    output.current_tick = Some(result.current_tick());
    output.service_day = Some(result.service_day());
    output.waiting_nav = result.waiting_nav().to_vec();
    output.queued = result.queued().to_vec();
    output.confirmed = result.confirmed().to_vec();
    output.pending_settlement = result.pending_settlement().to_vec();
    output.settled = result.settled().to_vec();
    output.cancelled = result.cancelled().to_vec();
    output.rejected = result.rejected().to_vec();
    output.newly_confirmed = result.newly_confirmed().to_vec();
    output.newly_pending_settlement = result.newly_pending_settlement().to_vec();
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

#[cfg(test)]
fn definition_view(definition: &FundDefinitionV1) -> Result<Value, LiveFailure> {
    serde_json::to_value(definition_view_typed(definition))
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-FUND", error.to_string()))
}

#[cfg(test)]
fn order_view(order: &FundOrderV1) -> Result<Value, LiveFailure> {
    serde_json::to_value(order_view_typed(order))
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

fn require_fund_payload_size(source: &[u8], before: &Observation) -> Result<(), LiveFailure> {
    if source.len() > MAX_FUND_RUNTIME_JSON_CHARACTERS {
        return Err(
            LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                .diagnostic_with("fund runtime exceeds 64 MiB"),
        );
    }
    Ok(())
}

#[cfg(test)]
fn publish_fund_runtime(
    handle_id: u64,
    entry: &mut HandleEntry,
    before: Observation,
    runtime: FundRuntimeOwnerV1,
    expected_sequence: u64,
    status: &'static str,
    mut result: FundCommandResult,
) -> Result<LiveHandleResponse, LiveFailure> {
    let encoded = encode_fund_runtime_snapshot_binary(&runtime).map_err(|error| {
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
        let output =
            serde_json::to_value(&result).map_err(|error| fund_failure(error.to_string()))?;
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
    let shared = share_fund_runtime(
        runtime,
        encoded.len(),
        entry.committed.fund_runtime.as_ref(),
    )
    .map_err(|failure| attach_observation(failure, &before))?;
    let mut candidate = entry.committed.clone();
    candidate.fund_runtime = Some(shared);
    let output = serde_json::to_value(&result).map_err(|error| fund_failure(error.to_string()))?;
    commit_committed_candidate(handle_id, entry, candidate, before, status, output, None)
}

fn publish_fund_runtime_typed(
    entry: &mut HandleEntry,
    before: Observation,
    runtime: FundRuntimeOwnerV1,
    expected_sequence: u64,
    status: &'static str,
    mut result: FundCommandResult,
) -> Result<(Observation, &'static str, FundCommandResult), LiveFailure> {
    let encoded = encode_fund_runtime_snapshot_binary(&runtime).map_err(|error| {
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
        return Ok((before, "UNCHANGED", result));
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
    commit_committed_candidate_typed(entry, candidate, before, status, result)
}

fn add_runtime_fields(runtime: &FundRuntimeOwnerV1, result: &mut FundCommandResult) {
    result.book_state_hash = runtime.book().state_hash().to_owned();
    result.runtime_state_hash = runtime.state_hash().to_owned();
    result.runtime_schema_version = runtime.schema_version();
    result.service_tick = runtime.service_tick();
    result.service_day = runtime.service_day();
}

fn definition_view_typed(definition: &FundDefinitionV1) -> FundDefinitionView {
    let (underlying_kind, underlying_reference_id) = match definition.underlying() {
        FundUnderlyingV1::CompositeIndex { index_id } => ("COMPOSITE_INDEX", index_id.as_str()),
        FundUnderlyingV1::MoneyMarket { policy_id } => ("MONEY_MARKET", policy_id.as_str()),
    };
    let fee = definition.fee_policy();
    let calendar = definition.calendar_policy();
    let quota = definition.quota_policy();
    FundDefinitionView {
        schema_version: definition.schema_version(),
        fund_id: definition.fund_id().to_owned(),
        fund_kind: definition.fund_kind().persisted_name().to_owned(),
        underlying: FundUnderlyingView {
            kind: underlying_kind.to_owned(),
            reference_id: underlying_reference_id.to_owned(),
        },
        display_name_key: definition.display_name_key().to_owned(),
        base_currency: definition.base_currency().to_owned(),
        nav_policy_id: definition.nav_policy_id().to_owned(),
        subscription_policy_id: definition.subscription_policy_id().to_owned(),
        redemption_policy_id: definition.redemption_policy_id().to_owned(),
        termination_policy_id: definition.termination_policy_id().to_owned(),
        fee_policy: FundFeePolicyView {
            management_fee_ppm_per_day: fee.management_fee_ppm_per_day(),
            subscription_fee_ppm: fee.subscription_fee_ppm(),
            redemption_fee_ppm: fee.redemption_fee_ppm(),
        },
        calendar_policy: FundCalendarPolicyView {
            ticks_per_day: calendar.ticks_per_day(),
            window_interval_ticks: calendar.window_interval_ticks(),
            submission_cutoff_offset_ticks: calendar.submission_cutoff_offset_ticks(),
            confirmation_delay_ticks: calendar.confirmation_delay_ticks(),
            settlement_delay_ticks: calendar.settlement_delay_ticks(),
        },
        quota_policy: FundQuotaPolicyView {
            daily_subscription_amount_minor_units: quota.daily_subscription_amount().minor_units(),
            daily_redemption_units: quota.daily_redemption_units(),
        },
        definition_hash: definition.definition_hash().to_owned(),
    }
}

fn order_view_typed(order: &FundOrderV1) -> FundOrderView {
    FundOrderView {
        schema_version: 1,
        order_id: order.order_id().to_owned(),
        client_request_id: order.client_request_id().to_owned(),
        account_id: order.account_id().to_owned(),
        fund_id: order.fund_id().to_owned(),
        side: order.side().persisted_name().to_owned(),
        requested_amount_minor_units: order.requested_amount().map(Money::minor_units),
        requested_units: order.requested_units().map(Quantity::units),
        accepted_amount_minor_units: order.accepted_amount().map(Money::minor_units),
        accepted_units: order.accepted_units().map(Quantity::units),
        queued_amount_minor_units: order.queued_amount().map(Money::minor_units),
        queued_units: order.queued_units().map(Quantity::units),
        submitted_tick: order.submitted_tick(),
        submission_sequence: order.submission_sequence(),
        nav_cutoff_tick: order.nav_cutoff_tick(),
        confirmation_tick: order.confirmation_tick(),
        settlement_tick: order.settlement_tick(),
        quota_day: order.quota_day(),
        confirmed_nav_raw: order.confirmed_nav().map(Price::raw),
        nav_snapshot_id: order.nav_snapshot_id().map(str::to_owned),
        confirmation_processed_tick: order.confirmation_processed_tick(),
        confirmed_units: order.confirmed_units().map(Quantity::units),
        gross_cashflow_minor_units: order.gross_cashflow().map(Money::minor_units),
        net_cashflow_minor_units: order.net_cashflow().map(Money::minor_units),
        subscription_fee_minor_units: order.subscription_fee().map(Money::minor_units),
        redemption_fee_minor_units: order.redemption_fee().map(Money::minor_units),
        queue_position: order.queue_position(),
        settlement_prepared_tick: order.settlement_prepared_tick(),
        settled_tick: order.settled_tick(),
        ledger_transaction_id: order.ledger_transaction_id().map(str::to_owned),
        reason_code: order.reason_code().map(str::to_owned),
        status: order.status().persisted_name().to_owned(),
        order_hash: order.order_hash().to_owned(),
    }
}

fn runtime_view_typed(
    fund_id: &str,
    value: &sxb_funds::FundRuntimeStateV1,
) -> FundRuntimeStatusView {
    FundRuntimeStatusView {
        fund_id: fund_id.to_owned(),
        status: value.status().persisted_name().to_owned(),
        termination_id: value.termination_id().map(str::to_owned),
        termination_started_tick: value.termination_started_tick(),
        termination_completed_tick: value.termination_completed_tick(),
        final_nav_snapshot_id: value.final_nav_snapshot_id().map(str::to_owned),
        final_nav_raw: value.final_nav().map(Price::raw),
    }
}

fn nav_cursor_view_typed(cursor: &sxb_funds::FundNavCursorV1) -> FundNavCursorView {
    FundNavCursorView {
        fund_id: cursor.fund_id().to_owned(),
        last_cutoff_tick: cursor.last_cutoff_tick(),
        last_published_tick: cursor.last_published_tick(),
        last_snapshot_id: cursor.last_snapshot_id().to_owned(),
        last_snapshot_hash: cursor.last_snapshot_hash().to_owned(),
        cursor_hash: cursor.cursor_hash().to_owned(),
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
    runtime_snapshot: Option<Vec<u8>>,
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

#[derive(Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FundCommandResult {
    pub(super) kind: String,
    pub(super) mutation_outcome: Option<String>,
    pub(super) book_state_hash: String,
    pub(super) runtime_state_hash: String,
    pub(super) runtime_schema_version: u32,
    pub(super) service_tick: Option<i64>,
    pub(super) service_day: Option<u64>,
    pub(super) previous_tick: Option<i64>,
    pub(super) current_tick: Option<i64>,
    pub(super) waiting_nav: Vec<String>,
    pub(super) queued: Vec<String>,
    pub(super) confirmed: Vec<String>,
    pub(super) pending_settlement: Vec<String>,
    pub(super) settled: Vec<String>,
    pub(super) cancelled: Vec<String>,
    pub(super) rejected: Vec<String>,
    pub(super) newly_confirmed: Vec<String>,
    pub(super) newly_pending_settlement: Vec<String>,
    pub(super) fund_id: Option<String>,
    pub(super) nav_snapshot_id: Option<String>,
    pub(super) nav_raw: Option<i64>,
    pub(super) order: Option<FundOrderView>,
    pub(super) intent_id: Option<String>,
    pub(super) intent_hash: Option<String>,
    pub(super) order_id: Option<String>,
    pub(super) account_id: Option<String>,
    pub(super) cash_delta_minor_units: Option<i64>,
    pub(super) unit_delta: Option<i64>,
    pub(super) status: Option<String>,
    pub(super) termination_id: Option<String>,
    pub(super) final_nav_snapshot_id: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FundSnapshotReadResult {
    pub(super) runtime_snapshot: Vec<u8>,
    pub(super) runtime_state_hash: String,
    pub(super) book_state_hash: String,
    pub(super) runtime_schema_version: u32,
    pub(super) service_tick: Option<i64>,
    pub(super) service_day: Option<u64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FundNavCursorView {
    pub(super) fund_id: String,
    pub(super) last_cutoff_tick: i64,
    pub(super) last_published_tick: i64,
    pub(super) last_snapshot_id: String,
    pub(super) last_snapshot_hash: String,
    pub(super) cursor_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FundRuntimeStatusView {
    pub(super) fund_id: String,
    pub(super) status: String,
    pub(super) termination_id: Option<String>,
    pub(super) termination_started_tick: Option<i64>,
    pub(super) termination_completed_tick: Option<i64>,
    pub(super) final_nav_snapshot_id: Option<String>,
    pub(super) final_nav_raw: Option<i64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FundViewReadResult {
    pub(super) book_state_hash: String,
    pub(super) runtime_state_hash: String,
    pub(super) runtime_schema_version: u32,
    pub(super) service_tick: Option<i64>,
    pub(super) service_day: Option<u64>,
    pub(super) nav_cursors: Vec<FundNavCursorView>,
    pub(super) definitions: Vec<FundDefinitionView>,
    pub(super) orders: Vec<FundOrderView>,
    pub(super) runtime: Vec<FundRuntimeStatusView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FundUnderlyingView {
    pub(super) kind: String,
    pub(super) reference_id: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FundFeePolicyView {
    pub(super) management_fee_ppm_per_day: i64,
    pub(super) subscription_fee_ppm: i64,
    pub(super) redemption_fee_ppm: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FundCalendarPolicyView {
    pub(super) ticks_per_day: i64,
    pub(super) window_interval_ticks: i64,
    pub(super) submission_cutoff_offset_ticks: i64,
    pub(super) confirmation_delay_ticks: i64,
    pub(super) settlement_delay_ticks: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FundQuotaPolicyView {
    pub(super) daily_subscription_amount_minor_units: i64,
    pub(super) daily_redemption_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FundDefinitionView {
    pub(super) schema_version: u32,
    pub(super) fund_id: String,
    pub(super) fund_kind: String,
    pub(super) underlying: FundUnderlyingView,
    pub(super) display_name_key: String,
    pub(super) base_currency: String,
    pub(super) nav_policy_id: String,
    pub(super) subscription_policy_id: String,
    pub(super) redemption_policy_id: String,
    pub(super) termination_policy_id: String,
    pub(super) fee_policy: FundFeePolicyView,
    pub(super) calendar_policy: FundCalendarPolicyView,
    pub(super) quota_policy: FundQuotaPolicyView,
    pub(super) definition_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FundOrderView {
    pub(super) schema_version: u32,
    pub(super) order_id: String,
    pub(super) client_request_id: String,
    pub(super) account_id: String,
    pub(super) fund_id: String,
    pub(super) side: String,
    pub(super) requested_amount_minor_units: Option<i64>,
    pub(super) requested_units: Option<i64>,
    pub(super) accepted_amount_minor_units: Option<i64>,
    pub(super) accepted_units: Option<i64>,
    pub(super) queued_amount_minor_units: Option<i64>,
    pub(super) queued_units: Option<i64>,
    pub(super) submitted_tick: i64,
    pub(super) submission_sequence: u64,
    pub(super) nav_cutoff_tick: i64,
    pub(super) confirmation_tick: i64,
    pub(super) settlement_tick: i64,
    pub(super) quota_day: u64,
    pub(super) confirmed_nav_raw: Option<i64>,
    pub(super) nav_snapshot_id: Option<String>,
    pub(super) confirmation_processed_tick: Option<i64>,
    pub(super) confirmed_units: Option<i64>,
    pub(super) gross_cashflow_minor_units: Option<i64>,
    pub(super) net_cashflow_minor_units: Option<i64>,
    pub(super) subscription_fee_minor_units: Option<i64>,
    pub(super) redemption_fee_minor_units: Option<i64>,
    pub(super) queue_position: Option<u32>,
    pub(super) settlement_prepared_tick: Option<i64>,
    pub(super) settled_tick: Option<i64>,
    pub(super) ledger_transaction_id: Option<String>,
    pub(super) reason_code: Option<String>,
    pub(super) status: String,
    pub(super) order_hash: String,
}

// @sxb-wire-bindings-begin live_runtime_funds.rs
#[path = "wire_generated/live_runtime_funds.rs"]
mod _sxb_wire_generated_live_runtime_funds;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_funds::*;
// @sxb-wire-bindings-end live_runtime_funds.rs

#[cfg(test)]
mod tests {
    use super::{fund_command, read_fund_snapshot, read_fund_view};
    use serde_json::{json, Value};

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
        let initialized = response(&super::super::initialize_test_fixture())?;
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
        let runtime_snapshot: Vec<u8> =
            serde_json::from_value(snapshot["result"]["runtimeSnapshot"].clone())?;
        assert_eq!(
            response(&super::super::close(handle_id))?["status"],
            "CLOSED"
        );

        let restored_host = response(&super::super::initialize_test_fixture())?;
        let restored_handle = handle(&restored_host)?;
        let restored_generation = generation_text(&restored_host)?;
        let installed = response(&fund_command(
            restored_handle,
            &json!({
                "expectedGeneration": restored_generation,
                "expectedSequence": 0,
                "kind": "INSTALL_RUNTIME_SNAPSHOT",
                "runtimeSnapshot": runtime_snapshot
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
            restored_snapshot["result"]["runtimeSnapshot"],
            snapshot["result"]["runtimeSnapshot"]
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
        let initialized = response(&super::super::initialize_test_fixture())?;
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
        let initialized = response(&super::super::initialize_test_fixture())?;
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
        let mut runtime_snapshot: Vec<u8> =
            serde_json::from_value(snapshot["result"]["runtimeSnapshot"].clone())?;
        let tampered_index = runtime_snapshot
            .len()
            .checked_sub(1)
            .ok_or("runtimeSnapshot is empty")?;
        runtime_snapshot[tampered_index] ^= 0x01;
        assert_eq!(
            response(&super::super::close(handle_id))?["status"],
            "CLOSED"
        );

        let target = response(&super::super::initialize_test_fixture())?;
        let target_handle = handle(&target)?;
        let target_generation = generation_text(&target)?;
        let rejected = response(&fund_command(
            target_handle,
            &json!({
                "expectedGeneration": target_generation,
                "expectedSequence": 0,
                "kind": "INSTALL_RUNTIME_SNAPSHOT",
                "runtimeSnapshot": runtime_snapshot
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
