//! 股票借券池读取、召回、强制买券和日费计提 ABI。
//!
//! 读取从已验证 live runtime 投影池容量和合同视图，支持按标的和账户过滤且不推进 sequence。
//! 召回、强制买券和日费计提均使用 generation/sequence fence；强制买券必须由调用方提供到期证据，
//! 日费计提返回合同、标记价、费率、本日费用和累计应付票据。
//!
//! 最近修改：2026-12-08 05:40:28 +08:00

#[cfg(test)]
use super::{attach_observation, guarded, parse_request, LiveHandleResponse};
use super::{fence, run_handle, LiveFailure, Observation};
use serde::{Deserialize, Serialize};
use sxb_application::LiveCashStockRuntimeV1;
use sxb_risk::{
    StockBorrowAccrualStatusV1, StockBorrowContractV1, StockBorrowPoolSnapshotV1,
    StockBorrowPoolV1, StockBorrowRecallStatusV1,
};

const MAX_VISIBLE_BORROW_POOLS: usize = 1_024;
const MAX_VISIBLE_BORROW_CONTRACTS: usize = 4_096;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BorrowPoolReadRequest {
    expected_generation: String,
    expected_sequence: u64,
    instrument_id: Option<String>,
    account_id: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct BorrowPoolReadResult {
    pools: Vec<StockBorrowPoolView>,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct StockBorrowPoolView {
    pool_id: String,
    instrument_id: String,
    daily_fee_rate_bps: i64,
    total_supply_units: i64,
    unencumbered_quantity_units: i64,
    reserved_quantity_units: i64,
    borrowed_quantity_units: i64,
    reservation_count: i64,
    released_request_count: i64,
    committed_request_count: i64,
    visible_contract_count: i64,
    release_record_count: i64,
    pool_state_hash: String,
    contracts: Vec<StockBorrowContractView>,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct StockBorrowContractView {
    borrow_id: String,
    account_id: String,
    instrument_id: String,
    lender_pool_id: String,
    original_quantity_units: i64,
    remaining_quantity_units: i64,
    daily_fee_rate_bps: i64,
    opened_tick: i64,
    recall_eligible_tick: i64,
    status: &'static str,
    recall_tick: Option<i64>,
    buy_in_deadline_tick: Option<i64>,
    buy_in_tick: Option<i64>,
    buy_in_evidence_hash: Option<String>,
    total_accrued_fee_minor_units: i64,
    last_accrual_day: Option<i64>,
    last_close_tick: Option<i64>,
    accrual_count: i64,
    close_record_count: i64,
}

#[derive(Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct BorrowRiskView {
    pools: Vec<StockBorrowPoolView>,
    contracts: Vec<StockBorrowContractView>,
    recalled_contract_count: i64,
    buy_in_required_contract_count: i64,
    borrow_data_unavailable: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BorrowRecallRequest {
    expected_generation: String,
    expected_sequence: u64,
    account_id: String,
    borrow_id: String,
    recall_tick: i64,
    buy_in_window_ticks: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BuyInRequest {
    expected_generation: String,
    expected_sequence: u64,
    account_id: String,
    borrow_id: String,
    evidence_hash: String,
    execution_tick: u64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct AccrueBorrowFeeRequest {
    expected_generation: String,
    expected_sequence: u64,
    account_id: String,
    borrow_id: String,
    game_day: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RecallResultView {
    recall_tick: i64,
    buy_in_deadline_tick: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct BuyInResultView {
    transaction_id: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AccrueBorrowFeeResultView {
    account_id: String,
    borrow_id: String,
    game_day: i64,
    quantity_units: i64,
    risk_mark_raw: i64,
    daily_fee_rate_bps: i64,
    fee_minor_units: i64,
    total_accrued_fee_minor_units: i64,
}

fn read_borrow_pools_live_typed(
    handle_id: u64,
    request: BorrowPoolReadRequest,
) -> Result<(Observation, &'static str, BorrowPoolReadResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let result = build_result(&entry.committed.runtime, request, &observation)?;
        Ok((observation, "BORROW_POOLS", result))
    })
}

fn recall_borrow_live_typed(
    handle_id: u64,
    request: BorrowRecallRequest,
) -> Result<(Observation, &'static str, RecallResultView), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let mut candidate = entry.committed.runtime.clone();
        let result = candidate
            .recall_borrow(
                &request.account_id,
                &request.borrow_id,
                request.recall_tick,
                request.buy_in_window_ticks,
                entry.committed.market.view(),
            )
            .map_err(|error| super::runtime_failure(error, Some(before.clone())))?;
        let view = RecallResultView {
            recall_tick: result.recall_tick(),
            buy_in_deadline_tick: result.buy_in_deadline_tick(),
        };
        match result.status() {
            StockBorrowRecallStatusV1::Applied => {
                super::commit_candidate_typed(handle_id, entry, candidate, before, "APPLIED", view)
            }
            StockBorrowRecallStatusV1::Replayed => Ok((before, "REPLAYED", view)),
        }
    })
}

fn execute_buy_in_live_typed(
    handle_id: u64,
    request: BuyInRequest,
) -> Result<(Observation, &'static str, BuyInResultView), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let mut candidate = entry.committed.runtime.clone();
        let transaction_id = candidate
            .execute_buy_in(
                &request.account_id,
                &request.borrow_id,
                request.evidence_hash,
                request.execution_tick,
                entry.committed.market.view(),
            )
            .map_err(|error| super::runtime_failure(error, Some(before.clone())))?;
        super::commit_candidate_typed(
            handle_id,
            entry,
            candidate,
            before,
            "APPLIED",
            BuyInResultView { transaction_id },
        )
    })
}

fn accrue_borrow_fee_live_typed(
    handle_id: u64,
    request: AccrueBorrowFeeRequest,
) -> Result<(Observation, &'static str, AccrueBorrowFeeResultView), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &before,
        )?;
        let mut candidate = entry.committed.runtime.clone();
        let result = candidate
            .accrue_borrow_fee(
                &request.account_id,
                &request.borrow_id,
                request.game_day,
                entry.committed.market.view(),
            )
            .map_err(|error| super::runtime_failure(error, Some(before.clone())))?;
        let view = AccrueBorrowFeeResultView {
            account_id: result.accrual().account_id().to_owned(),
            borrow_id: result.accrual().borrow_id().to_owned(),
            game_day: borrow_long(result.accrual().game_day(), "gameDay", &before)?,
            quantity_units: result.accrual().quantity().units(),
            risk_mark_raw: result.accrual().risk_mark().raw(),
            daily_fee_rate_bps: result.accrual().daily_fee_rate().minor_units(),
            fee_minor_units: result.accrual().fee().minor_units(),
            total_accrued_fee_minor_units: result.total_accrued_fee().minor_units(),
        };
        match result.status() {
            StockBorrowAccrualStatusV1::Applied => {
                super::commit_candidate_typed(handle_id, entry, candidate, before, "APPLIED", view)
            }
            StockBorrowAccrualStatusV1::Replayed => Ok((before, "REPLAYED", view)),
        }
    })
}

#[cfg(test)]
pub(crate) fn read_borrow_pools(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: BorrowPoolReadRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &observation,
            )?;
            let result = build_result(&entry.committed.runtime, request, &observation)?;
            let value = serde_json::to_value(&result).map_err(|error| {
                let mut failure =
                    LiveFailure::with_observation("SXB-LIVE-BORROW-SERIALIZE", observation.clone());
                failure.diagnostic = Some(error.to_string());
                failure
            })?;
            Ok(("BORROW_POOLS", observation, value))
        }) {
            Ok((status, observation, result)) => {
                LiveHandleResponse::success(status, handle_id, observation, Some(result), None)
            }
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn recall_borrow(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: BorrowRecallRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let mut candidate = entry.committed.runtime.clone();
            let result = candidate
                .recall_borrow(
                    &request.account_id,
                    &request.borrow_id,
                    request.recall_tick,
                    request.buy_in_window_ticks,
                    entry.committed.market.view(),
                )
                .map_err(|error| super::runtime_failure(error, Some(before.clone())))?;
            let result_json = serde_json::to_value(RecallResultView {
                recall_tick: result.recall_tick(),
                buy_in_deadline_tick: result.buy_in_deadline_tick(),
            })
            .map_err(|error| {
                LiveFailure::diagnostic("SXB-LIVE-BORROW-SERIALIZE", error.to_string())
            })?;
            match result.status() {
                StockBorrowRecallStatusV1::Applied => super::commit_candidate(
                    handle_id,
                    entry,
                    candidate,
                    before,
                    "APPLIED",
                    result_json,
                    None,
                ),
                StockBorrowRecallStatusV1::Replayed => Ok(LiveHandleResponse::success(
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

#[cfg(test)]
pub(crate) fn execute_buy_in(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: BuyInRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let mut candidate = entry.committed.runtime.clone();
            let transaction_id = candidate
                .execute_buy_in(
                    &request.account_id,
                    &request.borrow_id,
                    request.evidence_hash,
                    request.execution_tick,
                    entry.committed.market.view(),
                )
                .map_err(|error| super::runtime_failure(error, Some(before.clone())))?;
            let result =
                serde_json::to_value(BuyInResultView { transaction_id }).map_err(|error| {
                    LiveFailure::diagnostic("SXB-LIVE-BORROW-SERIALIZE", error.to_string())
                })?;
            super::commit_candidate(handle_id, entry, candidate, before, "APPLIED", result, None)
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

#[cfg(test)]
pub(crate) fn accrue_borrow_fee(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: AccrueBorrowFeeRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &before,
            )?;
            let mut candidate = entry.committed.runtime.clone();
            let result = candidate
                .accrue_borrow_fee(
                    &request.account_id,
                    &request.borrow_id,
                    request.game_day,
                    entry.committed.market.view(),
                )
                .map_err(|error| super::runtime_failure(error, Some(before.clone())))?;
            let result_json = serde_json::to_value(AccrueBorrowFeeResultView {
                account_id: result.accrual().account_id().to_owned(),
                borrow_id: result.accrual().borrow_id().to_owned(),
                game_day: borrow_long(result.accrual().game_day(), "gameDay", &before)?,
                quantity_units: result.accrual().quantity().units(),
                risk_mark_raw: result.accrual().risk_mark().raw(),
                daily_fee_rate_bps: result.accrual().daily_fee_rate().minor_units(),
                fee_minor_units: result.accrual().fee().minor_units(),
                total_accrued_fee_minor_units: result.total_accrued_fee().minor_units(),
            })
            .map_err(|error| {
                LiveFailure::diagnostic("SXB-LIVE-BORROW-SERIALIZE", error.to_string())
            })?;
            match result.status() {
                StockBorrowAccrualStatusV1::Applied => super::commit_candidate(
                    handle_id,
                    entry,
                    candidate,
                    before,
                    "APPLIED",
                    result_json,
                    None,
                ),
                StockBorrowAccrualStatusV1::Replayed => Ok(LiveHandleResponse::success(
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

fn build_result(
    runtime: &LiveCashStockRuntimeV1,
    request: BorrowPoolReadRequest,
    observation: &Observation,
) -> Result<BorrowPoolReadResult, LiveFailure> {
    let instrument_id =
        optional_identifier(request.instrument_id, "instrumentId", 128, observation)?;
    let account_id = optional_identifier(request.account_id, "accountId", 64, observation)?;
    if account_id
        .as_ref()
        .is_some_and(|account| !runtime.account_ids().contains(account))
    {
        return Err(borrow_failure(
            "SXB-LIVE-BORROW-ACCOUNT",
            observation,
            "borrow account is not registered",
        ));
    }
    let pools = visible_pool_views(
        runtime,
        instrument_id.as_deref(),
        account_id.as_deref(),
        observation,
    )?;
    Ok(BorrowPoolReadResult { pools })
}

pub(super) fn borrow_risk_view(
    runtime: &LiveCashStockRuntimeV1,
    account_id: &str,
    instrument_id: Option<&str>,
    observation: &Observation,
) -> Result<BorrowRiskView, LiveFailure> {
    if !runtime.account_ids().contains(account_id) {
        return Err(borrow_failure(
            "SXB-LIVE-BORROW-ACCOUNT",
            observation,
            "borrow account is not registered",
        ));
    }
    let instrument_id = optional_identifier(
        instrument_id.map(str::to_owned),
        "instrumentId",
        128,
        observation,
    )?;
    let pools = match instrument_id.as_deref() {
        Some(instrument) => {
            visible_pool_views(runtime, Some(instrument), Some(account_id), observation)?
        }
        None => Vec::new(),
    };
    let mut contracts = pools
        .iter()
        .flat_map(|pool| pool.contracts.iter().cloned())
        .collect::<Vec<_>>();
    contracts.sort_by(|left, right| {
        contract_status_rank(left.status)
            .cmp(&contract_status_rank(right.status))
            .then_with(|| {
                left.buy_in_deadline_tick
                    .unwrap_or(i64::MAX)
                    .cmp(&right.buy_in_deadline_tick.unwrap_or(i64::MAX))
            })
            .then_with(|| left.borrow_id.cmp(&right.borrow_id))
    });
    let recalled_contract_count = contracts
        .iter()
        .filter(|contract| contract.status == "RECALLED")
        .count();
    let buy_in_required_contract_count = contracts
        .iter()
        .filter(|contract| contract.status == "BUY_IN_REQUIRED")
        .count();
    Ok(BorrowRiskView {
        pools,
        contracts,
        recalled_contract_count: count(recalled_contract_count, observation)?,
        buy_in_required_contract_count: count(buy_in_required_contract_count, observation)?,
        borrow_data_unavailable: false,
    })
}

fn visible_pool_views(
    runtime: &LiveCashStockRuntimeV1,
    instrument_id: Option<&str>,
    account_id: Option<&str>,
    observation: &Observation,
) -> Result<Vec<StockBorrowPoolView>, LiveFailure> {
    let mut pools = Vec::new();
    let mut visible_contracts = 0usize;
    for pool in runtime.stock_borrow_pools().values() {
        if instrument_id.is_some_and(|requested| requested != pool.instrument_id()) {
            continue;
        }
        let view = pool_view(pool, account_id, observation)?;
        visible_contracts = visible_contracts
            .checked_add(view.contracts.len())
            .ok_or_else(|| {
                borrow_failure(
                    "SXB-LIVE-BORROW-CAPACITY",
                    observation,
                    "visible borrow contract count overflow",
                )
            })?;
        pools.push(view);
        if pools.len() > MAX_VISIBLE_BORROW_POOLS
            || visible_contracts > MAX_VISIBLE_BORROW_CONTRACTS
        {
            return Err(borrow_failure(
                "SXB-LIVE-BORROW-CAPACITY",
                observation,
                "borrow read exceeds the visible result limit",
            ));
        }
    }
    Ok(pools)
}

fn contract_status_rank(status: &str) -> u8 {
    match status {
        "BUY_IN_REQUIRED" => 0,
        "RECALLED" => 1,
        "ACTIVE" => 2,
        "CLOSED" => 3,
        _ => 4,
    }
}

fn pool_view(
    pool: &StockBorrowPoolV1,
    account_id: Option<&str>,
    observation: &Observation,
) -> Result<StockBorrowPoolView, LiveFailure> {
    let contracts = pool
        .contracts()
        .filter(|contract| account_id.is_none_or(|requested| contract.account_id() == requested))
        .map(|contract| contract_view(contract, observation))
        .collect::<Result<Vec<_>, _>>()?;
    let snapshot = StockBorrowPoolSnapshotV1::new(pool.clone()).map_err(|error| {
        borrow_failure("SXB-LIVE-BORROW-SNAPSHOT", observation, error.to_string())
    })?;
    Ok(StockBorrowPoolView {
        pool_id: pool.pool_id().to_owned(),
        instrument_id: pool.instrument_id().to_owned(),
        daily_fee_rate_bps: pool.daily_fee_rate().minor_units(),
        total_supply_units: pool.total_supply_quantity().units(),
        unencumbered_quantity_units: pool.unencumbered_quantity().units(),
        reserved_quantity_units: pool.reserved_quantity().units(),
        borrowed_quantity_units: pool.borrowed_quantity().units(),
        reservation_count: count(pool.reservation_count(), observation)?,
        released_request_count: count(pool.released_request_count(), observation)?,
        committed_request_count: count(pool.committed_request_count(), observation)?,
        visible_contract_count: count(contracts.len(), observation)?,
        release_record_count: count(pool.release_record_count(), observation)?,
        pool_state_hash: snapshot.state_hash().to_owned(),
        contracts,
    })
}

fn contract_view(
    contract: &StockBorrowContractV1,
    observation: &Observation,
) -> Result<StockBorrowContractView, LiveFailure> {
    Ok(StockBorrowContractView {
        borrow_id: contract.borrow_id().to_owned(),
        account_id: contract.account_id().to_owned(),
        instrument_id: contract.instrument_id().to_owned(),
        lender_pool_id: contract.lender_pool_id().to_owned(),
        original_quantity_units: contract.original_quantity().units(),
        remaining_quantity_units: contract.remaining_quantity().units(),
        daily_fee_rate_bps: contract.daily_fee_rate().minor_units(),
        opened_tick: contract.opened_tick(),
        recall_eligible_tick: contract.recall_eligible_tick(),
        status: contract.status().persisted_name(),
        recall_tick: contract.recall_tick(),
        buy_in_deadline_tick: contract.buy_in_deadline_tick(),
        buy_in_tick: contract.buy_in_tick(),
        buy_in_evidence_hash: contract.buy_in_evidence_hash().map(str::to_owned),
        total_accrued_fee_minor_units: contract.total_accrued_fee().minor_units(),
        last_accrual_day: optional_u64(contract.last_accrual_day(), "lastAccrualDay", observation)?,
        last_close_tick: contract.last_close_tick(),
        accrual_count: count(contract.accrual_count(), observation)?,
        close_record_count: count(contract.close_record_count(), observation)?,
    })
}

fn optional_identifier(
    value: Option<String>,
    label: &str,
    maximum: usize,
    observation: &Observation,
) -> Result<Option<String>, LiveFailure> {
    let Some(value) = value else {
        return Ok(None);
    };
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(borrow_failure(
            "SXB-LIVE-BORROW-FILTER",
            observation,
            format!("{label} is not a visible identifier"),
        ));
    }
    Ok(Some(value))
}

fn count(value: usize, observation: &Observation) -> Result<i64, LiveFailure> {
    i64::try_from(value).map_err(|_| {
        borrow_failure(
            "SXB-LIVE-BORROW-OVERFLOW",
            observation,
            "borrow count exceeds Java long",
        )
    })
}

fn optional_u64(
    value: Option<u64>,
    label: &str,
    observation: &Observation,
) -> Result<Option<i64>, LiveFailure> {
    value
        .map(|number| {
            i64::try_from(number).map_err(|_| {
                borrow_failure(
                    "SXB-LIVE-BORROW-OVERFLOW",
                    observation,
                    format!("{label} exceeds Java long"),
                )
            })
        })
        .transpose()
}

fn borrow_long(value: u64, label: &str, observation: &Observation) -> Result<i64, LiveFailure> {
    i64::try_from(value).map_err(|_| {
        borrow_failure(
            "SXB-LIVE-BORROW-OVERFLOW",
            observation,
            format!("{label} exceeds Java long"),
        )
    })
}

fn borrow_failure(
    code: &'static str,
    observation: &Observation,
    diagnostic: impl Into<String>,
) -> LiveFailure {
    let mut failure = LiveFailure::diagnostic(code, diagnostic);
    failure.observation = Some(observation.clone());
    failure
}

// @sxb-wire-bindings-begin live_runtime_borrow.rs
#[path = "wire_generated/live_runtime_borrow.rs"]
mod _sxb_wire_generated_live_runtime_borrow;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_borrow::*;
// @sxb-wire-bindings-end live_runtime_borrow.rs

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

    fn request(sequence: u64, instrument_id: &str, account_id: &str) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "instrumentId": instrument_id,
            "accountId": account_id
        })
        .to_string()
    }

    #[test]
    fn read_borrow_pools_is_read_only_and_filters_account() -> Result<(), Box<dyn std::error::Error>>
    {
        let _guard = test_guard();
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let before = response(&super::super::snapshot(handle_id))?;
        let first = response(&super::read_borrow_pools(
            handle_id,
            &request(0, "equity:aaa", "acct-alpha"),
        ))?;
        let second = response(&super::read_borrow_pools(
            handle_id,
            &request(0, "equity:aaa", "acct-alpha"),
        ))?;
        assert_eq!(first, second);
        assert_eq!(first["status"], "BORROW_POOLS");
        assert_eq!(first["sequence"], 0);
        let pools = first["result"]["pools"]
            .as_array()
            .ok_or("borrow pools are missing")?;
        assert_eq!(pools.len(), 1);
        assert_eq!(pools[0]["instrumentId"], "equity:aaa");
        assert_eq!(pools[0]["totalSupplyUnits"], 100);
        assert_eq!(pools[0]["unencumberedQuantityUnits"], 100);
        assert_eq!(pools[0]["visibleContractCount"], 0);
        assert!(pools[0]["contracts"].as_array().is_some_and(Vec::is_empty));
        assert_eq!(
            pools[0]["poolStateHash"]
                .as_str()
                .ok_or("pool state hash is missing")?
                .len(),
            64
        );
        let after = response(&super::super::snapshot(handle_id))?;
        assert_eq!(before["sequence"], after["sequence"]);
        assert_eq!(before["stateHash"], after["stateHash"]);
        let _ = super::super::close(handle_id);
        Ok(())
    }

    #[test]
    fn borrow_pool_opcode_and_bad_filters_fail_closed() -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let dispatched = response(
            &dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_READ_BORROW_POOLS,
                &request(0, "equity:aaa", "acct-alpha"),
            )
            .map_err(|status| format!("borrow opcode returned status {status}"))?,
        )?;
        assert_eq!(dispatched["status"], "BORROW_POOLS");
        assert_eq!(
            dispatched["result"]["pools"][0]["instrumentId"],
            "equity:aaa"
        );

        let unknown_account = response(&super::read_borrow_pools(
            handle_id,
            &request(0, "equity:aaa", "missing-account"),
        ))?;
        assert_eq!(unknown_account["status"], "ERROR");
        assert_eq!(unknown_account["diagnosticCode"], "SXB-LIVE-BORROW-ACCOUNT");
        let wrong_sequence = response(&super::read_borrow_pools(
            handle_id,
            &request(9, "equity:aaa", "acct-alpha"),
        ))?;
        assert_eq!(wrong_sequence["diagnosticCode"], "SXB-LIVE-HANDLE-SEQUENCE");

        let missing_contract = response(
            &dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_ACCRUE_BORROW_FEE,
                &json!({
                    "expectedGeneration": "0000000001",
                    "expectedSequence": 0,
                    "accountId": "acct-alpha",
                    "borrowId": "missing-borrow",
                    "gameDay": 1
                })
                .to_string(),
            )
            .map_err(|status| format!("borrow-fee opcode returned status {status}"))?,
        )?;
        assert_eq!(missing_contract["status"], "ERROR");
        assert_eq!(missing_contract["diagnosticCode"], "SXB-LIVE-COMMAND");
        let _ = super::super::close(handle_id);
        Ok(())
    }
}
