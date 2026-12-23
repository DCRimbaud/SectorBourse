//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_risk.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   从 live runtime 的账本、持仓和已提交报价生成固定零售策略的股票风险与熔断证据只读响应。
//!
//! 边界与不变量：
//!   必须复核 policy、generation、sequence、账户、mark 和逐标的熔断证据；不可用时不得伪造正常状态，
//!   读取不得改变运行时。
//!
//! 已知风险：
//!   当前只支持现金股票和固定 stock-risk-retail-2x-v1；不执行强平或写操作。响应必须同时绑定
//!   policyId 和 policyHash，任一漂移都不得由 Java 接受。
//!
//! 最近修改：2026-12-09
//! SXB-RUST-FILE-HEADER:END
#[cfg(test)]
use super::{attach_observation, guarded, parse_request, LiveHandleResponse};
use super::{fence, run_handle, LiveFailure, Observation};
use serde::{Deserialize, Serialize};
use sxb_application::{
    LiveCashStockRuntimeV1, LiveMarketViewV1, LiveRuntimeError, LiveRuntimeErrorCode,
};
use sxb_orders::ReservationKind;
use sxb_risk::{CircuitBreakerStateV1, StockRiskPolicyV1, StockRiskResultV1};
use sxb_types::Price;

const FIXED_RISK_POLICY_ID: &str = "stock-risk-retail-2x-v1";
const CIRCUIT_BREAKER_POLICY_ID: &str = "circuit-breaker-retail-v1";

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RiskReadRequest {
    expected_generation: String,
    expected_sequence: u64,
    account_id: String,
    risk_policy_id: String,
    #[serde(default)]
    include_risk_account_projection: bool,
    #[serde(default)]
    borrow_instrument_id: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct RiskReadResult {
    evaluation_status: &'static str,
    risk_status: Option<&'static str>,
    reason_code: Option<&'static str>,
    risk_policy_id: String,
    risk_policy_hash: String,
    snapshot: Option<RiskSnapshotView>,
    #[serde(skip_serializing_if = "Option::is_none")]
    risk_account_projection: Option<RiskAccountProjectionView>,
    circuit_breakers: Vec<RiskCircuitBreakerView>,
}

impl RiskReadResult {
    pub(super) fn available_margin_minor_units(&self) -> Option<i64> {
        self.snapshot
            .as_ref()
            .map(|snapshot| snapshot.available_margin_minor_units)
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RiskAccountProjectionView {
    risk_position_order: Vec<String>,
    borrow: super::borrow::BorrowRiskView,
    active_risk_order_count: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RiskCircuitBreakerView {
    instrument_id: String,
    evaluation_day: u64,
    evaluation_tick: i64,
    state_schema_version: u32,
    policy_id: &'static str,
    policy_schema_version: u32,
    abnormal_tick_move_bps_raw: i64,
    volatility_multiple: u32,
    volatility_lookback_ticks: u16,
    pause_ticks: i64,
    daily_limit_move_bps_raw: i64,
    multi_day_limit_move_bps_raw: i64,
    cooldown_days: i64,
    last_tick: Option<i64>,
    last_day: Option<u64>,
    last_accepted_tick: Option<i64>,
    last_accepted_risk_price_raw: Option<i64>,
    last_accepted_bid_raw: Option<i64>,
    last_accepted_ask_raw: Option<i64>,
    last_observed_price_raw: Option<i64>,
    current_day_reference_price_raw: Option<i64>,
    recent_move_sample_count: usize,
    recent_normal_volatility_bps_raw: i64,
    latest_recent_move_bps_raw: Option<i64>,
    paused_until_tick: Option<i64>,
    daily_limit_day: Option<u64>,
    cooldown_until_day: Option<u64>,
    currently_paused: bool,
    currently_daily_limited: bool,
    currently_in_cooldown: bool,
    current_mode: &'static str,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RiskSnapshotView {
    cash_minor_units: i64,
    cash_free_minor_units: i64,
    cash_reserved_order_minor_units: i64,
    cash_restricted_short_minor_units: i64,
    cash_settlement_holdback_minor_units: i64,
    cash_payable_reserve_minor_units: i64,
    loan_minor_units: i64,
    debt_minor_units: i64,
    payable_minor_units: i64,
    long_risk_value_minor_units: i64,
    short_risk_value_minor_units: i64,
    gross_exposure_minor_units: i64,
    net_exposure_minor_units: i64,
    margin_equity_minor_units: i64,
    initial_margin_minor_units: i64,
    maintenance_margin_minor_units: i64,
    warning_margin_minor_units: i64,
    liquidation_margin_minor_units: i64,
    explicit_margin_amounts: bool,
    reserved_margin_capacity_minor_units: i64,
    available_margin_minor_units: i64,
    risk_buffer_minor_units: i64,
    margin_ratio_ppm: Option<i64>,
    can_open_risk: bool,
    requires_liquidation: bool,
    positions: Vec<RiskPositionView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RiskPositionView {
    instrument_id: String,
    signed_units: i64,
    is_long: bool,
    risk_notional_minor_units: i64,
    initial_margin_minor_units: i64,
    maintenance_margin_minor_units: i64,
    warning_margin_minor_units: i64,
    liquidation_margin_minor_units: i64,
    mark_price_raw: Option<i64>,
    mark_tick: Option<i64>,
    mark_evidence_hash: Option<String>,
}

fn read_risk_live_typed(
    handle_id: u64,
    request: RiskReadRequest,
) -> Result<(Observation, &'static str, RiskReadResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let result = build_risk_result(
            &entry.committed.runtime,
            entry.committed.market.view(),
            request,
            &observation,
        )?;
        let status = if result.snapshot.is_some() {
            "RISK_AVAILABLE"
        } else {
            "RISK_UNAVAILABLE"
        };
        Ok((observation, status, result))
    })
}

#[cfg(test)]
pub(super) fn read_risk(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: RiskReadRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &observation,
            )?;
            let result = build_risk_result(
                &entry.committed.runtime,
                entry.committed.market.view(),
                request,
                &observation,
            )?;
            let status = if result.snapshot.is_some() {
                "RISK_AVAILABLE"
            } else {
                "RISK_UNAVAILABLE"
            };
            let value = serde_json::to_value(&result).map_err(|error| {
                let mut failure =
                    LiveFailure::with_observation("SXB-LIVE-RISK-SERIALIZE", observation.clone());
                failure.diagnostic = Some(error.to_string());
                failure
            })?;
            Ok((status, observation, value))
        }) {
            Ok((status, observation, result)) => {
                LiveHandleResponse::success(status, handle_id, observation, Some(result), None)
            }
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn build_risk_result(
    runtime: &LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    request: RiskReadRequest,
    observation: &Observation,
) -> Result<RiskReadResult, LiveFailure> {
    if request.risk_policy_id != FIXED_RISK_POLICY_ID {
        return Err(risk_failure(
            "SXB-LIVE-RISK-POLICY",
            observation,
            "unsupported riskPolicyId",
        ));
    }
    if !runtime.account_ids().contains(&request.account_id) {
        return Err(risk_failure(
            "SXB-LIVE-RISK-ACCOUNT",
            observation,
            "risk account is unavailable",
        ));
    }
    let policy = StockRiskPolicyV1::current_retail_default()
        .map_err(|error| risk_failure("SXB-LIVE-RISK-POLICY", observation, error.to_string()))?;
    if policy.policy_id() != request.risk_policy_id {
        return Err(risk_failure(
            "SXB-LIVE-RISK-POLICY",
            observation,
            "fixed risk policy id mismatch",
        ));
    }
    let policy_hash = policy.policy_hash().to_owned();
    let result = runtime
        .stock_risk_result(&request.account_id, market)
        .map_err(|error| map_runtime_risk_failure(error, observation))?;
    let risk_account_projection = if request.include_risk_account_projection {
        Some(build_risk_account_projection(
            runtime,
            &request.account_id,
            market,
            request.borrow_instrument_id.as_deref(),
            &result,
            observation,
        )?)
    } else {
        None
    };
    let mut result = risk_read_result_with_ticks(
        result,
        request.risk_policy_id.clone(),
        policy_hash,
        u64::from(market.ticks_per_day()),
    );
    result.risk_account_projection = risk_account_projection;
    result.circuit_breakers = circuit_breaker_views(runtime, market, observation)?;
    Ok(result)
}

pub(super) fn committed_risk_result(
    runtime: &LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    account_id: &str,
    observation: &Observation,
) -> Result<(bool, RiskReadResult), LiveFailure> {
    let request = RiskReadRequest {
        expected_generation: observation.generation.clone(),
        expected_sequence: observation.sequence,
        account_id: account_id.to_owned(),
        risk_policy_id: FIXED_RISK_POLICY_ID.to_owned(),
        include_risk_account_projection: true,
        borrow_instrument_id: None,
    };
    let result = build_risk_result(runtime, market, request, observation)?;
    let available = result.snapshot.is_some();
    Ok((available, result))
}

fn build_risk_account_projection(
    runtime: &LiveCashStockRuntimeV1,
    account_id: &str,
    _market: LiveMarketViewV1<'_>,
    borrow_instrument_id: Option<&str>,
    risk_result: &StockRiskResultV1,
    observation: &Observation,
) -> Result<RiskAccountProjectionView, LiveFailure> {
    let mut positions = risk_result
        .snapshot()
        .map(|snapshot| snapshot.positions().iter().collect::<Vec<_>>())
        .unwrap_or_default();
    positions.sort_by(|left, right| {
        right
            .maintenance_margin()
            .minor_units()
            .cmp(&left.maintenance_margin().minor_units())
            .then_with(|| {
                right
                    .initial_margin()
                    .minor_units()
                    .cmp(&left.initial_margin().minor_units())
            })
            .then_with(|| {
                right
                    .risk_notional()
                    .minor_units()
                    .cmp(&left.risk_notional().minor_units())
            })
            .then_with(|| left.instrument_id().cmp(right.instrument_id()))
    });
    let active_risk_order_count = active_risk_order_count(runtime, account_id, observation)?;
    Ok(RiskAccountProjectionView {
        risk_position_order: positions
            .into_iter()
            .map(|position| position.instrument_id().to_owned())
            .collect(),
        borrow: super::borrow::borrow_risk_view(
            runtime,
            account_id,
            borrow_instrument_id,
            observation,
        )?,
        active_risk_order_count,
    })
}

fn active_risk_order_count(
    runtime: &LiveCashStockRuntimeV1,
    account_id: &str,
    observation: &Observation,
) -> Result<i64, LiveFailure> {
    let count = runtime
        .orders()
        .snapshot()
        .orders()
        .iter()
        .filter(|order| order.account_id() == account_id && !order.status().is_terminal())
        .filter(|order| {
            order
                .reservation_id()
                .and_then(|reservation_id| runtime.orders().reservation(reservation_id))
                .is_some_and(|reservation| is_risk_reservation(reservation.kind()))
        })
        .count();
    i64::try_from(count).map_err(|_| {
        risk_failure(
            "SXB-LIVE-RISK-OVERFLOW",
            observation,
            "active risk order count exceeds Java long",
        )
    })
}

fn is_risk_reservation(kind: ReservationKind) -> bool {
    matches!(
        kind,
        ReservationKind::OpenMarginLong
            | ReservationKind::OpenShort
            | ReservationKind::CloseShort
            | ReservationKind::CloseLong
    )
}

#[cfg(test)]
fn risk_read_result(
    result: StockRiskResultV1,
    risk_policy_id: String,
    risk_policy_hash: String,
) -> RiskReadResult {
    risk_read_result_with_ticks(result, risk_policy_id, risk_policy_hash, u64::MAX)
}

fn risk_read_result_with_ticks(
    result: StockRiskResultV1,
    risk_policy_id: String,
    risk_policy_hash: String,
    ticks_per_day: u64,
) -> RiskReadResult {
    match result {
        StockRiskResultV1::Available(snapshot) => RiskReadResult {
            evaluation_status: "AVAILABLE",
            risk_status: Some(snapshot.status().as_str()),
            reason_code: None,
            risk_policy_id,
            risk_policy_hash,
            snapshot: Some(RiskSnapshotView {
                cash_minor_units: snapshot.cash().minor_units(),
                cash_free_minor_units: snapshot.cash_free().minor_units(),
                cash_reserved_order_minor_units: snapshot.cash_reserved_order().minor_units(),
                cash_restricted_short_minor_units: snapshot.cash_restricted_short().minor_units(),
                cash_settlement_holdback_minor_units: snapshot
                    .cash_settlement_holdback()
                    .minor_units(),
                cash_payable_reserve_minor_units: snapshot.cash_payable_reserve().minor_units(),
                loan_minor_units: snapshot.loan().minor_units(),
                debt_minor_units: snapshot.debt().minor_units(),
                payable_minor_units: snapshot.payable().minor_units(),
                long_risk_value_minor_units: snapshot.long_risk_value().minor_units(),
                short_risk_value_minor_units: snapshot.short_risk_value().minor_units(),
                gross_exposure_minor_units: snapshot.gross_exposure().minor_units(),
                net_exposure_minor_units: snapshot.net_exposure().minor_units(),
                margin_equity_minor_units: snapshot.margin_equity().minor_units(),
                initial_margin_minor_units: snapshot.initial_margin().minor_units(),
                maintenance_margin_minor_units: snapshot.maintenance_margin().minor_units(),
                warning_margin_minor_units: snapshot.warning_margin().minor_units(),
                liquidation_margin_minor_units: snapshot.liquidation_margin().minor_units(),
                explicit_margin_amounts: snapshot.explicit_margin_amounts(),
                reserved_margin_capacity_minor_units: snapshot
                    .reserved_margin_capacity()
                    .minor_units(),
                available_margin_minor_units: snapshot.available_margin().minor_units(),
                risk_buffer_minor_units: snapshot.risk_buffer().minor_units(),
                margin_ratio_ppm: snapshot.margin_ratio_ppm(),
                can_open_risk: snapshot.can_open_risk(),
                requires_liquidation: snapshot.requires_liquidation(),
                positions: snapshot
                    .positions()
                    .iter()
                    .map(|position| RiskPositionView {
                        instrument_id: position.instrument_id().to_owned(),
                        signed_units: position.signed_units(),
                        is_long: position.is_long(),
                        risk_notional_minor_units: position.risk_notional().minor_units(),
                        initial_margin_minor_units: position.initial_margin().minor_units(),
                        maintenance_margin_minor_units: position.maintenance_margin().minor_units(),
                        warning_margin_minor_units: position.warning_margin().minor_units(),
                        liquidation_margin_minor_units: position.liquidation_margin().minor_units(),
                        mark_price_raw: position.mark().risk_exit_price().map(Price::raw),
                        mark_tick: localize_tick(position.mark().tick(), ticks_per_day),
                        mark_evidence_hash: position.mark().evidence_hash().map(str::to_owned),
                    })
                    .collect(),
            }),
            risk_account_projection: None,
            circuit_breakers: Vec::new(),
        },
        StockRiskResultV1::Unavailable(reason) => RiskReadResult {
            evaluation_status: "UNAVAILABLE",
            risk_status: None,
            reason_code: Some(reason.as_str()),
            risk_policy_id,
            risk_policy_hash,
            snapshot: None,
            risk_account_projection: None,
            circuit_breakers: Vec::new(),
        },
    }
}

fn circuit_breaker_views(
    runtime: &LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    observation: &Observation,
) -> Result<Vec<RiskCircuitBreakerView>, LiveFailure> {
    if runtime.circuit_breaker_states().len() != market.instrument_count() {
        return Err(risk_failure(
            "SXB-LIVE-RISK-BREAKER",
            observation,
            "circuit breaker state count differs from quotes",
        ));
    }
    let current_tick = i64::try_from(observation.tick).map_err(|_| {
        risk_failure(
            "SXB-LIVE-RISK-OVERFLOW",
            observation,
            "runtime tick exceeds Java long",
        )
    })?;
    let current_global_tick = i64::try_from(market.ledger_tick()).map_err(|_| {
        risk_failure(
            "SXB-LIVE-RISK-OVERFLOW",
            observation,
            "global runtime tick exceeds Java long",
        )
    })?;
    let ticks_per_day = u64::from(market.ticks_per_day());
    let mut views = Vec::with_capacity(market.instrument_count());
    for (instrument_id, _) in market.quotes() {
        let state = runtime
            .circuit_breaker_states()
            .get(instrument_id)
            .ok_or_else(|| {
                risk_failure(
                    "SXB-LIVE-RISK-BREAKER",
                    observation,
                    format!("circuit breaker state is missing for {instrument_id}"),
                )
            })?;
        if !circuit_breaker_state_is_consistent(
            state,
            instrument_id,
            observation.day_id,
            current_global_tick,
        ) {
            return Err(risk_failure(
                "SXB-LIVE-RISK-BREAKER",
                observation,
                format!("circuit breaker state is inconsistent for {instrument_id}"),
            ));
        }
        views.push(circuit_breaker_view(
            state,
            observation.day_id,
            current_tick,
            current_global_tick,
            ticks_per_day,
        )?);
    }
    Ok(views)
}

fn circuit_breaker_view(
    state: &CircuitBreakerStateV1,
    current_day: u64,
    current_tick: i64,
    current_global_tick: i64,
    ticks_per_day: u64,
) -> Result<RiskCircuitBreakerView, LiveFailure> {
    let policy = state.policy();
    let currently_paused = state
        .paused_until_tick()
        .is_some_and(|until| current_global_tick < until);
    let currently_daily_limited = state.daily_limit_day() == Some(current_day);
    let currently_in_cooldown = state
        .cooldown_until_day()
        .is_some_and(|until| current_day < until);
    let current_mode = if currently_in_cooldown {
        "MULTI_DAY_COOLDOWN"
    } else if currently_paused {
        "PAUSED"
    } else if currently_daily_limited {
        "DAILY_LIMIT_ONLY"
    } else {
        "NORMAL"
    };
    let normal_volatility = state
        .current_normal_volatility_bps()
        .map_err(|error| LiveFailure::diagnostic("SXB-LIVE-RISK-BREAKER", error.to_string()))?;
    Ok(RiskCircuitBreakerView {
        instrument_id: state.instrument_id().to_owned(),
        evaluation_day: current_day,
        evaluation_tick: current_tick,
        state_schema_version: state.schema_version(),
        policy_id: CIRCUIT_BREAKER_POLICY_ID,
        policy_schema_version: policy.schema_version(),
        abnormal_tick_move_bps_raw: policy.abnormal_tick_move_bps().minor_units(),
        volatility_multiple: policy.volatility_multiple(),
        volatility_lookback_ticks: policy.volatility_lookback_ticks(),
        pause_ticks: policy.pause_ticks(),
        daily_limit_move_bps_raw: policy.daily_limit_move_bps().minor_units(),
        multi_day_limit_move_bps_raw: policy.multi_day_limit_move_bps().minor_units(),
        cooldown_days: policy.cooldown_days(),
        last_tick: localize_tick(state.last_tick(), ticks_per_day),
        last_day: state.last_day(),
        last_accepted_tick: localize_tick(state.last_accepted_tick(), ticks_per_day),
        last_accepted_risk_price_raw: state.last_accepted_risk_price().map(Price::raw),
        last_accepted_bid_raw: state.last_accepted_bid().map(Price::raw),
        last_accepted_ask_raw: state.last_accepted_ask().map(Price::raw),
        last_observed_price_raw: state.last_observed_price().map(Price::raw),
        current_day_reference_price_raw: state.current_day_reference_price().map(Price::raw),
        recent_move_sample_count: state.recent_absolute_moves_bps().len(),
        recent_normal_volatility_bps_raw: normal_volatility.minor_units(),
        latest_recent_move_bps_raw: state.recent_absolute_moves_bps().last().copied(),
        paused_until_tick: localize_tick(state.paused_until_tick(), ticks_per_day),
        daily_limit_day: state.daily_limit_day(),
        cooldown_until_day: state.cooldown_until_day(),
        currently_paused,
        currently_daily_limited,
        currently_in_cooldown,
        current_mode,
    })
}

fn localize_tick(value: Option<i64>, ticks_per_day: u64) -> Option<i64> {
    let divisor = i64::try_from(ticks_per_day).ok()?;
    value.map(|tick| tick.rem_euclid(divisor))
}

fn circuit_breaker_state_is_consistent(
    state: &CircuitBreakerStateV1,
    expected_instrument_id: &str,
    current_day: u64,
    current_tick: i64,
) -> bool {
    state.instrument_id() == expected_instrument_id
        && !state.last_tick().is_some_and(|tick| tick > current_tick)
        && !state.last_day().is_some_and(|day| day > current_day)
}

fn map_runtime_risk_failure(error: LiveRuntimeError, observation: &Observation) -> LiveFailure {
    let code = match error.code() {
        LiveRuntimeErrorCode::Overflow => "SXB-LIVE-RISK-OVERFLOW",
        LiveRuntimeErrorCode::GenerationMismatch | LiveRuntimeErrorCode::InvalidMarketState => {
            "SXB-LIVE-RISK-MARK"
        }
        LiveRuntimeErrorCode::InvalidConfig => "SXB-LIVE-RISK-POLICY",
        LiveRuntimeErrorCode::SnapshotMismatch => "SXB-LIVE-RISK-INTERNAL",
        _ => "SXB-LIVE-RISK-INPUT",
    };
    risk_failure(code, observation, error.to_string())
}

fn risk_failure(
    code: &'static str,
    observation: &Observation,
    diagnostic: impl Into<String>,
) -> LiveFailure {
    let mut failure = LiveFailure::with_observation(code, observation.clone());
    failure.diagnostic = Some(diagnostic.into());
    failure
}

// @sxb-wire-bindings-begin live_runtime_risk.rs
#[path = "wire_generated/live_runtime_risk.rs"]
mod _sxb_wire_generated_live_runtime_risk;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_risk::*;
// @sxb-wire-bindings-end live_runtime_risk.rs

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dispatch_live_runtime_buffer_operation;
    use serde_json::{json, Value};
    use std::sync::{Mutex, MutexGuard};
    use sxb_risk::{
        CircuitBreakerPolicyV1, StockRiskCalculator, StockRiskInputV1, StockRiskMarkV1,
        StockRiskPositionV1, StockRiskReasonCodeV1, StockRiskStatusV1,
    };
    use sxb_types::{Money, Price, MAX_PRICE_RAW, MAX_QUANTITY_UNITS, PRICE_SCALE};

    const REQUEST: &str = include_str!("../../../fixtures/abi/live-risk-read-v1.json");
    const FIXED_RISK_POLICY_HASH: &str =
        "3d1e92f5e496039760a8d26bb31419151ba595e4ae1dc076c23dc205b2c09b7e";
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

    fn risk_request(sequence: u64, account_id: &str, policy_id: &str) -> String {
        json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "accountId": account_id,
            "riskPolicyId": policy_id
        })
        .to_string()
    }

    fn direct_input(loan_minor_units: i64) -> Result<StockRiskInputV1, Box<dyn std::error::Error>> {
        direct_input_with_position(
            loan_minor_units,
            StockRiskPositionV1::new(
                "eq.test".to_owned(),
                1_000,
                StockRiskMarkV1::available(
                    Price::from_raw(100_i64.checked_mul(PRICE_SCALE).ok_or("price overflow")?)?,
                    10,
                    "a".repeat(64),
                )?,
            )?,
        )
    }

    fn direct_input_with_position(
        loan_minor_units: i64,
        position: StockRiskPositionV1,
    ) -> Result<StockRiskInputV1, Box<dyn std::error::Error>> {
        Ok(StockRiskInputV1::new(
            "account".to_owned(),
            StockRiskPolicyV1::current_retail_default()?,
            10,
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::from_minor_units(loan_minor_units),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            vec![position],
        )?)
    }

    fn direct_status(
        loan_minor_units: i64,
    ) -> Result<Option<&'static str>, Box<dyn std::error::Error>> {
        let input = direct_input(loan_minor_units)?;
        Ok(risk_read_result(
            StockRiskCalculator.evaluate(&input),
            FIXED_RISK_POLICY_ID.to_owned(),
            FIXED_RISK_POLICY_HASH.to_owned(),
        )
        .risk_status)
    }

    #[test]
    fn risk_status_mapping_covers_warning_margin_call_and_liquidation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        assert_eq!(
            direct_status(649_999_000)?,
            Some(StockRiskStatusV1::Healthy.as_str())
        );
        assert_eq!(
            direct_status(650_000_000)?,
            Some(StockRiskStatusV1::Warning.as_str())
        );
        assert_eq!(
            direct_status(700_000_000)?,
            Some(StockRiskStatusV1::MarginCall.as_str())
        );
        assert_eq!(
            direct_status(770_000_000)?,
            Some(StockRiskStatusV1::LiquidationRequired.as_str())
        );
        Ok(())
    }

    #[test]
    fn missing_mark_and_overflow_map_to_stable_unavailable_reasons(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let missing = direct_input_with_position(
            0,
            StockRiskPositionV1::new("eq.test".to_owned(), 1, StockRiskMarkV1::missing())?,
        )?;
        let result = risk_read_result(
            StockRiskCalculator.evaluate(&missing),
            FIXED_RISK_POLICY_ID.to_owned(),
            FIXED_RISK_POLICY_HASH.to_owned(),
        );
        assert_eq!(result.evaluation_status, "UNAVAILABLE");
        assert_eq!(result.risk_policy_hash, FIXED_RISK_POLICY_HASH);
        assert_eq!(
            result.reason_code,
            Some(StockRiskReasonCodeV1::MissingMark.as_str())
        );

        let stale = direct_input_with_position(
            0,
            StockRiskPositionV1::new(
                "eq.test".to_owned(),
                1,
                StockRiskMarkV1::available(Price::from_raw(1)?, 0, "a".repeat(64))?,
            )?,
        )?;
        let stale = risk_read_result(
            StockRiskCalculator.evaluate(&stale),
            FIXED_RISK_POLICY_ID.to_owned(),
            FIXED_RISK_POLICY_HASH.to_owned(),
        );
        assert_eq!(
            stale.reason_code,
            Some(StockRiskReasonCodeV1::StaleMark.as_str())
        );

        let oversized = direct_input_with_position(
            0,
            StockRiskPositionV1::new(
                "eq.test".to_owned(),
                MAX_QUANTITY_UNITS,
                StockRiskMarkV1::available(Price::from_raw(MAX_PRICE_RAW)?, 10, "a".repeat(64))?,
            )?,
        )?;
        let result = risk_read_result(
            StockRiskCalculator.evaluate(&oversized),
            FIXED_RISK_POLICY_ID.to_owned(),
            FIXED_RISK_POLICY_HASH.to_owned(),
        );
        assert_eq!(
            result.reason_code,
            Some(StockRiskReasonCodeV1::Overflow.as_str())
        );
        Ok(())
    }

    #[test]
    fn read_risk_is_available_idempotent_and_read_only() -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let before = response(&super::super::snapshot(handle_id))?;
        let first = response(&super::read_risk(handle_id, REQUEST))?;
        let second = response(&super::read_risk(handle_id, REQUEST))?;
        assert_eq!(first, second);
        assert_eq!(first["status"], "RISK_AVAILABLE");
        assert_eq!(first["sequence"], 0);
        assert_eq!(first["generation"], "0000000001");
        assert_eq!(first["result"]["evaluationStatus"], "AVAILABLE");
        assert_eq!(first["result"]["riskStatus"], "HEALTHY");
        assert!(first["result"].get("riskAccountProjection").is_none());
        assert_eq!(first["result"]["riskPolicyId"], FIXED_RISK_POLICY_ID);
        assert_eq!(first["result"]["riskPolicyHash"], FIXED_RISK_POLICY_HASH);
        assert_eq!(
            first["result"]["snapshot"]["reservedMarginCapacityMinorUnits"],
            0
        );
        let breakers = first["result"]["circuitBreakers"]
            .as_array()
            .ok_or("circuit breaker evidence is missing")?;
        assert_eq!(breakers.len(), 2);
        assert_eq!(breakers[0]["instrumentId"], "equity:aaa");
        assert_eq!(breakers[1]["instrumentId"], "equity:bbb");
        for breaker in breakers {
            assert_eq!(breaker["evaluationDay"], 1);
            assert_eq!(breaker["evaluationTick"], 0);
            assert_eq!(breaker["policyId"], CIRCUIT_BREAKER_POLICY_ID);
            assert_eq!(breaker["policySchemaVersion"], 1);
            assert_eq!(breaker["abnormalTickMoveBpsRaw"], 6_000_000);
            assert_eq!(breaker["dailyLimitMoveBpsRaw"], 12_000_000);
            assert_eq!(breaker["multiDayLimitMoveBpsRaw"], 25_000_000);
            assert_eq!(breaker["currentMode"], "NORMAL");
            assert_eq!(breaker["currentlyPaused"], false);
            assert_eq!(breaker["currentlyDailyLimited"], false);
            assert_eq!(breaker["currentlyInCooldown"], false);
            assert!(breaker.get("evidenceHash").is_none());
        }
        assert!(first["stateHash"].as_str().is_some());
        assert!(first["result"]["snapshot"]["positions"]
            .as_array()
            .is_some_and(|positions| !positions.is_empty()));
        let positions = first["result"]["snapshot"]["positions"]
            .as_array()
            .ok_or("risk positions are missing")?;
        for position in positions {
            let expected_bid = match position["instrumentId"].as_str() {
                Some("equity:aaa") => 99_000,
                Some("equity:bbb") => 199_000,
                _ => return Err("unexpected risk instrument".into()),
            };
            assert_eq!(position["markPriceRaw"], expected_bid);
            assert!(position["warningMarginMinorUnits"].is_i64());
            assert!(position["liquidationMarginMinorUnits"].is_i64());
        }
        let after = response(&super::super::snapshot(handle_id))?;
        assert_eq!(before["sequence"], after["sequence"]);
        assert_eq!(before["stateHash"], after["stateHash"]);
        assert_eq!(
            response(&super::super::close(handle_id))?["status"],
            "CLOSED"
        );
        Ok(())
    }

    #[test]
    fn read_risk_projects_account_order_and_borrow_summary(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "accountId": "acct-alpha",
            "riskPolicyId": FIXED_RISK_POLICY_ID,
            "includeRiskAccountProjection": true,
            "borrowInstrumentId": "equity:aaa"
        })
        .to_string();
        let projected = response(&super::read_risk(handle_id, &request))?;
        assert_eq!(projected["status"], "RISK_AVAILABLE");
        let projection = projected["result"]["riskAccountProjection"]
            .as_object()
            .ok_or("risk account projection is missing")?;
        let position_order = projection["riskPositionOrder"]
            .as_array()
            .ok_or("risk position order is missing")?;
        assert_eq!(position_order.len(), 2);
        assert!(position_order.contains(&json!("equity:aaa")));
        assert!(position_order.contains(&json!("equity:bbb")));
        let borrow = projection["borrow"]
            .as_object()
            .ok_or("borrow risk projection is missing")?;
        let pools = borrow["pools"]
            .as_array()
            .ok_or("borrow risk pools are missing")?;
        assert_eq!(pools.len(), 1);
        assert_eq!(pools[0]["instrumentId"], "equity:aaa");
        assert!(borrow["contracts"].as_array().is_some_and(Vec::is_empty));
        assert_eq!(borrow["recalledContractCount"], 0);
        assert_eq!(borrow["buyInRequiredContractCount"], 0);
        assert_eq!(borrow["borrowDataUnavailable"], false);
        assert_eq!(projection["activeRiskOrderCount"], 0);
        assert_eq!(projected["sequence"], 0);
        assert_eq!(
            response(&super::super::close(handle_id))?["status"],
            "CLOSED"
        );
        Ok(())
    }

    #[test]
    fn circuit_breaker_view_reports_pause_daily_limit_and_cooldown(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = CircuitBreakerPolicyV1::current_default()?;

        let mut normal = CircuitBreakerStateV1::new("equity:paused".to_owned(), policy)?;
        normal.observe_market_price(0, 1, Price::from_raw(100_000)?)?;
        let normal_view = circuit_breaker_view(&normal, 1, 0, 0, 10)
            .map_err(|failure| failure.code.to_owned())?;
        assert_eq!(normal_view.current_mode, "NORMAL");

        let mut paused = CircuitBreakerStateV1::new("equity:paused".to_owned(), policy)?;
        paused.observe_market_price(0, 1, Price::from_raw(100_000)?)?;
        paused.observe_market_price(1, 1, Price::from_raw(107_000)?)?;
        let paused_view = circuit_breaker_view(&paused, 1, 1, 1, 10)
            .map_err(|failure| failure.code.to_owned())?;
        assert_eq!(paused_view.current_mode, "PAUSED");
        assert!(paused_view.currently_paused);
        assert_eq!(paused_view.paused_until_tick, Some(4));

        let mut daily = CircuitBreakerStateV1::new("equity:daily".to_owned(), policy)?;
        for (tick, price) in [
            (0, 100_000),
            (1, 103_000),
            (2, 106_000),
            (3, 110_000),
            (4, 113_000),
        ] {
            daily.observe_market_price(tick, 1, Price::from_raw(price)?)?;
        }
        let daily_view =
            circuit_breaker_view(&daily, 1, 4, 4, 10).map_err(|failure| failure.code.to_owned())?;
        assert_eq!(daily_view.current_mode, "DAILY_LIMIT_ONLY");
        assert!(daily_view.currently_daily_limited);
        assert_eq!(daily_view.daily_limit_day, Some(1));

        let mut cooldown = CircuitBreakerStateV1::new("equity:cooldown".to_owned(), policy)?;
        for (tick, day, price) in [
            (0, 1, 100_000),
            (1, 1, 110_000),
            (2, 2, 119_000),
            (3, 3, 128_000),
            (4, 4, 127_000),
        ] {
            cooldown.observe_market_price(tick, day, Price::from_raw(price)?)?;
        }
        let cooldown_view = circuit_breaker_view(&cooldown, 4, 4, 4, 10)
            .map_err(|failure| failure.code.to_owned())?;
        assert_eq!(cooldown_view.current_mode, "MULTI_DAY_COOLDOWN");
        assert!(cooldown_view.currently_in_cooldown);
        assert_eq!(cooldown_view.cooldown_until_day, Some(7));
        Ok(())
    }

    #[test]
    fn inconsistent_circuit_breaker_state_is_rejected() -> Result<(), Box<dyn std::error::Error>> {
        let policy = CircuitBreakerPolicyV1::current_default()?;
        let mut state = CircuitBreakerStateV1::new("equity:expected".to_owned(), policy)?;
        state.observe_market_price(10, 2, Price::from_raw(100_000)?)?;
        assert!(!circuit_breaker_state_is_consistent(
            &state,
            "equity:other",
            2,
            10,
        ));
        assert!(!circuit_breaker_state_is_consistent(
            &state,
            "equity:expected",
            1,
            10,
        ));
        assert!(!circuit_breaker_state_is_consistent(
            &state,
            "equity:expected",
            2,
            9,
        ));
        assert!(circuit_breaker_state_is_consistent(
            &state,
            "equity:expected",
            2,
            10,
        ));
        Ok(())
    }

    #[test]
    fn read_risk_opcode_dispatches_and_no_position_is_no_exposure(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let request = risk_request(0, "acct-beta", FIXED_RISK_POLICY_ID);
        let response = response(
            &dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_READ_RISK,
                &request,
            )
            .map_err(|status| format!("risk opcode returned status {status}"))?,
        )?;
        assert_eq!(response["status"], "RISK_AVAILABLE");
        assert_eq!(
            response["result"]["riskStatus"],
            StockRiskStatusV1::NoExposure.as_str()
        );
        assert!(response["result"]["snapshot"]["marginRatioPpm"].is_null());
        assert_eq!(
            response["result"]["snapshot"]["warningMarginMinorUnits"],
            serde_json::json!(0)
        );
        assert_eq!(
            response["result"]["snapshot"]["liquidationMarginMinorUnits"],
            serde_json::json!(0)
        );
        assert_eq!(
            response["result"]["snapshot"]["explicitMarginAmounts"],
            serde_json::json!(false)
        );
        let _ = super::super::close(handle_id);
        Ok(())
    }

    #[test]
    fn bad_fences_account_policy_and_tamper_do_not_mutate_runtime(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let before = response(&super::super::snapshot(handle_id))?;

        let wrong_generation = json!({
            "expectedGeneration": "0000000002",
            "expectedSequence": 0,
            "accountId": "acct-alpha",
            "riskPolicyId": FIXED_RISK_POLICY_ID
        })
        .to_string();
        assert_eq!(
            response(&super::read_risk(handle_id, &wrong_generation))?["diagnosticCode"],
            "SXB-LIVE-HANDLE-GENERATION"
        );
        let wrong_sequence = risk_request(99, "acct-alpha", FIXED_RISK_POLICY_ID);
        assert_eq!(
            response(&super::read_risk(handle_id, &wrong_sequence))?["diagnosticCode"],
            "SXB-LIVE-HANDLE-SEQUENCE"
        );
        let unknown_account = risk_request(0, "missing-account", FIXED_RISK_POLICY_ID);
        assert_eq!(
            response(&super::read_risk(handle_id, &unknown_account))?["diagnosticCode"],
            "SXB-LIVE-RISK-ACCOUNT"
        );
        let unknown_policy = risk_request(0, "acct-alpha", "unknown-risk-policy");
        assert_eq!(
            response(&super::read_risk(handle_id, &unknown_policy))?["diagnosticCode"],
            "SXB-LIVE-RISK-POLICY"
        );
        let tampered =
            risk_request(0, "acct-alpha", FIXED_RISK_POLICY_ID).replacen('{', "{\"unknown\":1,", 1);
        assert_eq!(
            response(&super::read_risk(handle_id, &tampered))?["diagnosticCode"],
            "SXB-LIVE-REQUEST"
        );
        let after = response(&super::super::snapshot(handle_id))?;
        assert_eq!(before["sequence"], after["sequence"]);
        assert_eq!(before["stateHash"], after["stateHash"]);
        let _ = super::super::close(handle_id);
        Ok(())
    }

    #[test]
    fn removed_quotes_cannot_fall_back_to_external_prices() -> Result<(), Box<dyn std::error::Error>>
    {
        let _guard = test_guard();
        let position =
            StockRiskPositionV1::new("equity:missing".to_owned(), 1, StockRiskMarkV1::missing())?;
        let input = StockRiskInputV1::new(
            "account".to_owned(),
            StockRiskPolicyV1::current_retail_default()?,
            0,
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            vec![position],
        )?;
        let result = risk_read_result(
            StockRiskCalculator.evaluate(&input),
            FIXED_RISK_POLICY_ID.to_owned(),
            FIXED_RISK_POLICY_HASH.to_owned(),
        );
        assert_eq!(
            result.reason_code,
            Some(StockRiskReasonCodeV1::MissingMark.as_str())
        );
        Ok(())
    }

    #[test]
    fn duplicate_quote_field_or_unknown_request_field_is_rejected(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        for request in [
            REQUEST.replacen(
                "\"accountId\":\"acct-alpha\"",
                "\"accountId\":\"acct-alpha\",\"accountId\":\"acct-beta\"",
                1,
            ),
            REQUEST.replacen('{', "{\"forgedInput\":1,", 1),
        ] {
            assert_eq!(
                response(&super::read_risk(handle_id, &request))?["diagnosticCode"],
                "SXB-LIVE-REQUEST"
            );
        }
        let _ = super::super::close(handle_id);
        Ok(())
    }

    #[test]
    fn live_request_fixture_remains_canonical_and_fenced() {
        let value: Value = serde_json::from_str(REQUEST).unwrap_or(Value::Null);
        assert_eq!(value["expectedGeneration"], "0000000001");
        assert_eq!(value["expectedSequence"], 0);
        assert_eq!(value["riskPolicyId"], FIXED_RISK_POLICY_ID);
    }
}
