//! 股票空头开仓预览与提交 ABI。
//!
//! 预览只读；提交创建带借券、风险容量和费用缓冲的 `OPEN_SHORT` 委托，返回完整订单结果并在
//! 同一 handle sequence 上发布。订单实际成交仍由后续市场 tick 的 Rust authority 推进。
//! 输入 createdMoment 和撤单 tick 使用当前日 local tick，进入 runtime 前转换为全局 tick。
//!
//! 最近修改：2026-12-11

use super::attach_observation;
#[cfg(test)]
use super::{commit_candidate, full_order_result_json, guarded, parse_request, LiveHandleResponse};
use super::{fence, run_handle, FencedSubmissionRequest, LiveFailure};
use crate::live_protocol_result_models::OrderCommandResultModel;
use serde::Serialize;
use sxb_orders::OrderCommandStatus;

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ShortPreviewView {
    order_id: String,
    account_id: String,
    instrument_id: String,
    generation_id: String,
    day_id: u64,
    tick: u64,
    order_type: &'static str,
    requested_quantity_units: i64,
    limit_price_raw: Option<i64>,
    reference_price_raw: i64,
    expected_fill_price_raw: i64,
    limit_satisfied: bool,
    gross_proceeds_minor_units: i64,
    estimated_order_fee_minor_units: i64,
    borrow_pool_id: Option<String>,
    borrow_pool_state_hash: Option<String>,
    borrow_daily_fee_rate_bps: Option<i64>,
    estimated_daily_borrow_fee_minor_units: i64,
    available_borrow_units: i64,
    cash_free_minor_units: i64,
    estimated_initial_margin_minor_units: i64,
    estimated_maintenance_margin_minor_units: i64,
    risk_policy_id: String,
    risk_policy_hash: String,
    risk_status: Option<&'static str>,
    risk_reason_code: Option<&'static str>,
    can_open: bool,
    reason_code: Option<&'static str>,
}

#[cfg(test)]
pub(crate) fn preview_open_short(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: FencedSubmissionRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &observation,
            )?;
            let command = request
                .command
                .into_command(entry.committed.market.view())
                .map_err(|failure| attach_observation(failure, &observation))?;
            let preview = entry
                .committed
                .runtime
                .preview_open_short(&command, entry.committed.market.view())
                .map_err(|error| super::runtime_failure(error, Some(observation.clone())))?;
            let view = ShortPreviewView {
                order_id: preview.order_id().to_owned(),
                account_id: preview.account_id().to_owned(),
                instrument_id: preview.instrument_id().to_owned(),
                generation_id: preview.generation_id().to_string(),
                day_id: preview.day_id(),
                tick: observation.tick,
                order_type: preview.order_type().persisted_name(),
                requested_quantity_units: preview.requested_quantity().units(),
                limit_price_raw: preview.limit_price().map(|value| value.raw()),
                reference_price_raw: preview.reference_price().raw(),
                expected_fill_price_raw: preview.expected_fill_price().raw(),
                limit_satisfied: preview.limit_satisfied(),
                gross_proceeds_minor_units: preview.gross_proceeds().minor_units(),
                estimated_order_fee_minor_units: preview.estimated_order_fee().minor_units(),
                borrow_pool_id: preview.borrow_pool_id().map(str::to_owned),
                borrow_pool_state_hash: preview.borrow_pool_state_hash().map(str::to_owned),
                borrow_daily_fee_rate_bps: preview.borrow_daily_fee_rate_bps(),
                estimated_daily_borrow_fee_minor_units: preview
                    .estimated_daily_borrow_fee()
                    .minor_units(),
                available_borrow_units: preview.available_borrow_units(),
                cash_free_minor_units: preview.cash_free().minor_units(),
                estimated_initial_margin_minor_units: preview
                    .estimated_initial_margin()
                    .minor_units(),
                estimated_maintenance_margin_minor_units: preview
                    .estimated_maintenance_margin()
                    .minor_units(),
                risk_policy_id: preview.risk_policy_id().to_owned(),
                risk_policy_hash: preview.risk_policy_hash().to_owned(),
                risk_status: preview.risk_status(),
                risk_reason_code: preview.risk_reason_code(),
                can_open: preview.can_open(),
                reason_code: preview.reason_code(),
            };
            let result = serde_json::to_value(&view).map_err(|error| {
                let mut failure =
                    LiveFailure::with_observation("SXB-LIVE-SHORT-SERIALIZE", observation.clone());
                failure.diagnostic = Some(error.to_string());
                failure
            })?;
            Ok(("SHORT_PREVIEWED", observation, result))
        }) {
            Ok((status, observation, result)) => {
                LiveHandleResponse::success(status, handle_id, observation, Some(result), None)
            }
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

pub(super) fn preview_open_short_live_typed(
    handle_id: u64,
    request: FencedSubmissionRequest,
) -> Result<(super::Observation, &'static str, ShortPreviewView), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let command = request
            .command
            .into_command(entry.committed.market.view())
            .map_err(|failure| attach_observation(failure, &observation))?;
        super::ensure_account_can_trade(
            &entry.committed.runtime,
            &observation,
            command.account_id(),
            true,
        )?;
        let preview = entry
            .committed
            .runtime
            .preview_open_short(&command, entry.committed.market.view())
            .map_err(|error| super::runtime_failure(error, Some(observation.clone())))?;
        let view = ShortPreviewView {
            order_id: preview.order_id().to_owned(),
            account_id: preview.account_id().to_owned(),
            instrument_id: preview.instrument_id().to_owned(),
            generation_id: preview.generation_id().to_string(),
            day_id: preview.day_id(),
            tick: observation.tick,
            order_type: preview.order_type().persisted_name(),
            requested_quantity_units: preview.requested_quantity().units(),
            limit_price_raw: preview.limit_price().map(|value| value.raw()),
            reference_price_raw: preview.reference_price().raw(),
            expected_fill_price_raw: preview.expected_fill_price().raw(),
            limit_satisfied: preview.limit_satisfied(),
            gross_proceeds_minor_units: preview.gross_proceeds().minor_units(),
            estimated_order_fee_minor_units: preview.estimated_order_fee().minor_units(),
            borrow_pool_id: preview.borrow_pool_id().map(str::to_owned),
            borrow_pool_state_hash: preview.borrow_pool_state_hash().map(str::to_owned),
            borrow_daily_fee_rate_bps: preview.borrow_daily_fee_rate_bps(),
            estimated_daily_borrow_fee_minor_units: preview
                .estimated_daily_borrow_fee()
                .minor_units(),
            available_borrow_units: preview.available_borrow_units(),
            cash_free_minor_units: preview.cash_free().minor_units(),
            estimated_initial_margin_minor_units: preview.estimated_initial_margin().minor_units(),
            estimated_maintenance_margin_minor_units: preview
                .estimated_maintenance_margin()
                .minor_units(),
            risk_policy_id: preview.risk_policy_id().to_owned(),
            risk_policy_hash: preview.risk_policy_hash().to_owned(),
            risk_status: preview.risk_status(),
            risk_reason_code: preview.risk_reason_code(),
            can_open: preview.can_open(),
            reason_code: preview.reason_code(),
        };
        Ok((observation, "SHORT_PREVIEWED", view))
    })
}

#[cfg(test)]
pub(crate) fn submit_open_short(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: FencedSubmissionRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let command = request
                .command
                .into_command(entry.committed.market.view())
                .map_err(|failure| attach_observation(failure, &before))?;
            let mut candidate = entry.committed.runtime.clone();
            let result = candidate
                .submit_open_short(&command, entry.committed.market.view())
                .map_err(|error| super::runtime_failure(error, Some(before.clone())))?;
            match result.status() {
                OrderCommandStatus::Accepted => {
                    let result_json = full_order_result_json(
                        &candidate,
                        &result,
                        &before,
                        entry.committed.market.clock().ticks_per_day(),
                    )?;
                    commit_candidate(
                        handle_id,
                        entry,
                        candidate,
                        before,
                        "APPLIED",
                        result_json,
                        None,
                    )
                }
                OrderCommandStatus::Replayed | OrderCommandStatus::Rejected => {
                    if result.status() == OrderCommandStatus::Rejected {
                        Ok(LiveHandleResponse::rejected(
                            handle_id,
                            before,
                            super::rejected_order_result_json(&result),
                        ))
                    } else {
                        let result_json = full_order_result_json(
                            &entry.committed.runtime,
                            &result,
                            &before,
                            entry.committed.market.clock().ticks_per_day(),
                        )?;
                        Ok(LiveHandleResponse::success(
                            "REPLAYED",
                            handle_id,
                            before,
                            Some(result_json),
                            None,
                        ))
                    }
                }
                _ => Err(LiveFailure::with_observation("SXB-LIVE-INTERNAL", before)),
            }
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

pub(crate) fn submit_open_short_live_typed(
    handle_id: u64,
    request: FencedSubmissionRequest,
) -> Result<(super::Observation, &'static str, OrderCommandResultModel), LiveFailure> {
    super::run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        super::fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let command = request
            .command
            .into_command(entry.committed.market.view())
            .map_err(|failure| super::attach_observation(failure, &before))?;
        super::ensure_account_can_trade(
            &entry.committed.runtime,
            &before,
            command.account_id(),
            true,
        )?;
        let mut candidate = entry.committed.runtime.clone();
        let result = candidate
            .submit_open_short(&command, entry.committed.market.view())
            .map_err(|error| super::runtime_failure(error, Some(before.clone())))?;
        let ticks_per_day = entry.committed.market.clock().ticks_per_day();
        match result.status() {
            OrderCommandStatus::Accepted => {
                let model =
                    super::full_order_result_model(&candidate, &result, &before, ticks_per_day)?;
                super::commit_candidate_typed(handle_id, entry, candidate, before, "APPLIED", model)
            }
            OrderCommandStatus::Replayed => Ok((
                before.clone(),
                "REPLAYED",
                super::full_order_result_model(
                    &entry.committed.runtime,
                    &result,
                    &before,
                    ticks_per_day,
                )?,
            )),
            OrderCommandStatus::Rejected => Ok((
                before,
                "REJECTED",
                super::rejected_order_result_model(&result),
            )),
            _ => Err(LiveFailure::with_observation("SXB-LIVE-INTERNAL", before)),
        }
    })
}

// @sxb-wire-bindings-begin live_runtime_short.rs
#[path = "wire_generated/live_runtime_short.rs"]
mod _sxb_wire_generated_live_runtime_short;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_short::*;
// @sxb-wire-bindings-end live_runtime_short.rs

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

    fn handle(value: &Value) -> Result<u64, Box<dyn std::error::Error>> {
        value["handleId"]
            .as_u64()
            .ok_or_else(|| "handleId is missing".into())
    }

    fn request(sequence: u64, account_id: &str, instrument_id: &str, quantity: i64) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "command": {
                "accountId": account_id,
                "instrumentId": instrument_id,
                "orderType": "MARKET",
                "side": "SELL",
                "requestedQuantityUnits": quantity,
                "limitPriceRaw": null,
                "triggerPriceRaw": null,
                "protectionBps": null,
                "timeInForce": "GTC",
                "idempotencyKey": "short-preview-request",
                "createdMoment": 0,
                "globalSequenceNo": 0
            }
        })
        .to_string()
    }

    #[test]
    fn short_preview_opcode_reports_economics_and_does_not_mutate(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let before = response(&super::super::snapshot(handle_id))?;
        let preview = response(
            &dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_PREVIEW_OPEN_SHORT,
                &request(0, "acct-alpha", "equity:aaa", 10),
            )
            .map_err(|status| format!("short preview opcode returned status {status}"))?,
        )?;
        assert_eq!(preview["status"], "SHORT_PREVIEWED");
        assert_eq!(preview["result"]["canOpen"], true);
        assert_eq!(preview["result"]["availableBorrowUnits"], 100);
        assert_eq!(preview["result"]["expectedFillPriceRaw"], 99_000);
        assert_eq!(preview["sequence"], 0);
        let after = response(&super::super::snapshot(handle_id))?;
        assert_eq!(before["stateHash"], after["stateHash"]);
        let too_large = response(
            &dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_PREVIEW_OPEN_SHORT,
                &request(0, "acct-alpha", "equity:aaa", 101),
            )
            .map_err(|status| format!("short preview opcode returned status {status}"))?,
        )?;
        assert_eq!(too_large["result"]["canOpen"], false);
        assert_eq!(too_large["result"]["reasonCode"], "INSUFFICIENT_BORROW");
        let _ = super::super::close(handle_id);
        Ok(())
    }

    #[test]
    fn short_submit_opcode_returns_typed_order_and_replays(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let submitted = response(
            &dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_SUBMIT_OPEN_SHORT,
                &request(0, "acct-alpha", "equity:aaa", 10),
            )
            .map_err(|status| format!("short submit opcode returned status {status}"))?,
        )?;
        assert_eq!(submitted["status"], "APPLIED");
        assert_eq!(submitted["sequence"], 1);
        assert_eq!(submitted["result"]["order"]["side"], "SELL");
        assert_eq!(submitted["result"]["reservation"]["kind"], "OPEN_SHORT");
        assert_eq!(submitted["result"]["reservation"]["state"], "HELD");
        let replayed = response(
            &dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_SUBMIT_OPEN_SHORT,
                &request(1, "acct-alpha", "equity:aaa", 10),
            )
            .map_err(|status| format!("short replay opcode returned status {status}"))?,
        )?;
        assert_eq!(replayed["status"], "REPLAYED");
        assert_eq!(replayed["sequence"], 1);
        let _ = super::super::close(handle_id);
        Ok(())
    }
}
