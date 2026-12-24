//! 债务偿还 ABI。
//!
//! 请求使用 generation/sequence fence 和调用方稳定幂等键；Rust 只允许用自由现金偿还
//! `DEBT`。首次应用推进 sequence，精确重放返回原结果且不再次扣款。
//!
//! 最近修改：2026-12-08 06:08:23 +08:00

#[cfg(test)]
use super::{attach_observation, guarded, parse_request, LiveHandleResponse};
use super::{fence, run_handle, LiveFailure, Observation};
use serde::{Deserialize, Serialize};
use sxb_application::DebtRepaymentStatusV1;
use sxb_types::Money;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DebtRepaymentRequest {
    expected_generation: String,
    expected_sequence: u64,
    account_id: String,
    amount_minor_units: i64,
    idempotency_key: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DebtRepaymentResultView {
    transaction_id: String,
    amount_minor_units: i64,
    outstanding_debt_minor_units: i64,
    cash_free_minor_units: i64,
}

fn repay_debt_live_typed(
    handle_id: u64,
    request: DebtRepaymentRequest,
) -> Result<(Observation, &'static str, DebtRepaymentResultView), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        if request.amount_minor_units <= 0 {
            return Err(debt_failure(
                "SXB-LIVE-DEBT-AMOUNT",
                &before,
                "amountMinorUnits must be positive",
            ));
        }
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let mut candidate = entry.committed.runtime.clone();
        let result = candidate
            .repay_debt(
                &request.account_id,
                Money::from_minor_units(request.amount_minor_units),
                &request.idempotency_key,
                entry.committed.market.view(),
            )
            .map_err(|error| super::runtime_failure(error, Some(before.clone())))?;
        let view = DebtRepaymentResultView {
            transaction_id: result.transaction_id().to_owned(),
            amount_minor_units: result.amount().minor_units(),
            outstanding_debt_minor_units: result.outstanding_debt().minor_units(),
            cash_free_minor_units: result.cash_free().minor_units(),
        };
        match result.status() {
            DebtRepaymentStatusV1::Applied => {
                super::commit_candidate_typed(handle_id, entry, candidate, before, "APPLIED", view)
            }
            DebtRepaymentStatusV1::Replayed => Ok((before, "REPLAYED", view)),
        }
    })
}

#[cfg(test)]
pub(crate) fn repay_debt(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: DebtRepaymentRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            if request.amount_minor_units <= 0 {
                return Err(debt_failure(
                    "SXB-LIVE-DEBT-AMOUNT",
                    &before,
                    "amountMinorUnits must be positive",
                ));
            }
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let mut candidate = entry.committed.runtime.clone();
            let result = candidate
                .repay_debt(
                    &request.account_id,
                    Money::from_minor_units(request.amount_minor_units),
                    &request.idempotency_key,
                    entry.committed.market.view(),
                )
                .map_err(|error| super::runtime_failure(error, Some(before.clone())))?;
            let result_json = serde_json::to_value(DebtRepaymentResultView {
                transaction_id: result.transaction_id().to_owned(),
                amount_minor_units: result.amount().minor_units(),
                outstanding_debt_minor_units: result.outstanding_debt().minor_units(),
                cash_free_minor_units: result.cash_free().minor_units(),
            })
            .map_err(|error| {
                LiveFailure::diagnostic("SXB-LIVE-DEBT-SERIALIZE", error.to_string())
            })?;
            match result.status() {
                DebtRepaymentStatusV1::Applied => super::commit_candidate(
                    handle_id,
                    entry,
                    candidate,
                    before,
                    "APPLIED",
                    result_json,
                    None,
                ),
                DebtRepaymentStatusV1::Replayed => Ok(LiveHandleResponse::success(
                    "REPLAYED",
                    handle_id,
                    before,
                    Some(result_json),
                    None,
                )),
            }
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn debt_failure(
    code: &'static str,
    observation: &Observation,
    diagnostic: impl Into<String>,
) -> LiveFailure {
    let mut failure = LiveFailure::diagnostic(code, diagnostic);
    failure.observation = Some(observation.clone());
    failure
}

// @sxb-wire-bindings-begin live_runtime_debt.rs
#[path = "wire_generated/live_runtime_debt.rs"]
mod _sxb_wire_generated_live_runtime_debt;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_debt::*;
// @sxb-wire-bindings-end live_runtime_debt.rs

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

    #[test]
    fn debt_repayment_rejects_non_positive_amount() -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = initialized["handleId"]
            .as_u64()
            .ok_or("handleId is missing")?;
        let result = response(
            &dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_REPAY_DEBT,
                &json!({
                    "expectedGeneration": "0000000001",
                    "expectedSequence": 0,
                    "accountId": "acct-alpha",
                    "amountMinorUnits": 0,
                    "idempotencyKey": "debt-zero"
                })
                .to_string(),
            )
            .map_err(|status| format!("debt opcode returned status {status}"))?,
        )?;
        assert_eq!(result["status"], "ERROR");
        assert_eq!(result["diagnosticCode"], "SXB-LIVE-DEBT-AMOUNT");
        let _ = super::super::close(handle_id);
        Ok(())
    }
}
