//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_company_valuation.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   在 live handle 的 generation/sequence 栅栏内接收公司经营、停产与公开信号原始投影，
//!   返回 Rust 财务投影、估值缺口和公司方向权重。
//!
//! 边界与不变量：
//!   只读请求不得推进 handle；输入字段严格封闭，返回结果必须绑定原 instrumentId 并区分缺口可用/不可用。
//!
//! 已知风险：
//!   请求仍由 WP3 前的手写 JSON 传输；完整公司经营投影与停产投影 owner 迁移仍属于后续 WP1 竖切片。
//!
//! 最近修改：2026-12-18
//! SXB-RUST-FILE-HEADER:END

#[cfg(test)]
use super::{attach_observation, guarded, parse_request, LiveHandleResponse};
use super::{fence, run_handle, LiveFailure};
use serde::{Deserialize, Serialize};
use sxb_application::{
    company_financial_projection, company_financial_quarter_bars, company_signal_balance,
    company_valuation_gap, CompanyFinancialMetricV1, CompanyFinancialProjectionV1,
    CompanyFinancialQuarterBarV1, CompanySignalBalanceErrorV1, CompanySignalBalanceV1,
    CompanySignalInputV1, CompanyValuationDisruptionV1, CompanyValuationGapErrorV1,
    CompanyValuationGapInputV1, CompanyValuationGapOutcomeV1, CompanyValuationMetricV1,
    CompanyValuationSectorRoleV1,
};

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyValuationRequest {
    expected_generation: String,
    expected_sequence: u64,
    instrument_id: String,
    role: String,
    income: ValuationMetricRequest,
    upkeep: ValuationMetricRequest,
    shares_outstanding_units: i64,
    minimum_market_cap_credits: i64,
    maximum_market_cap_credits: i64,
    tick_size_raw: i64,
    current_price_raw: i64,
    disruption: DisruptionRequest,
    game_day: i64,
    signals: Vec<SignalRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ValuationMetricRequest {
    known_sum_minor_units: i64,
    source_count: u32,
    present_source_count: u32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DisruptionRequest {
    fully_complete: bool,
    known_total_exposure_minor_units: Option<i64>,
    known_current_remaining_loss_minor_units: Option<i64>,
    known_one_day_income_loss_minor_units: Option<i64>,
    known_sixty_day_income_loss_minor_units: Option<i64>,
    known_one_hundred_twenty_day_income_loss_minor_units: Option<i64>,
    known_permanent_damage_minor_units: Option<i64>,
    known_restart_cost_minor_units: Option<i64>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SignalRequest {
    source_id: String,
    source_day: i64,
    expires_after_days: u32,
    pressure_delta_bps_raw: i64,
    source_weight_ppm: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyValuationResult {
    instrument_id: String,
    financial: FinancialProjectionView,
    valuation_gap: ValuationGapView,
    signal_balance: SignalBalanceView,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FinancialProjectionView {
    income: FinancialMetricView,
    upkeep: FinancialMetricView,
    operating_result_minor_units: Option<i64>,
    market_cap_minor_units: Option<i64>,
    asset_base_minor_units: Option<i64>,
    shares_outstanding_units: Option<i64>,
    market_cap_scaled: bool,
    scaled_current_remaining_loss_minor_units: Option<i64>,
    scaled_one_day_income_loss_minor_units: Option<i64>,
    scaled_sixty_day_income_loss_minor_units: Option<i64>,
    scaled_one_hundred_twenty_day_income_loss_minor_units: Option<i64>,
    scaled_permanent_damage_minor_units: Option<i64>,
    scaled_restart_cost_minor_units: Option<i64>,
    quarterly_bars: Vec<QuarterFinancialBarView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct QuarterFinancialBarView {
    quarter_index: u64,
    as_of_game_day: u64,
    income_complete_sum_minor_units: i64,
    upkeep_complete_sum_minor_units: i64,
    operating_result_minor_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FinancialMetricView {
    known_sum_minor_units: i64,
    source_count: u32,
    present_source_count: u32,
    complete_sum_minor_units: Option<i64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ValuationGapView {
    available: bool,
    fundamental_reference_price_raw: Option<i64>,
    valuation_gap_ppm: Option<i64>,
    one_day_convergence_move_ppm: Option<i64>,
    unavailable_reason: Option<&'static str>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SignalBalanceView {
    bullish_weight_raw: i64,
    bearish_weight_raw: i64,
    bullish_signal_count: u32,
    bearish_signal_count: u32,
    neutral_signal_count: u32,
    active_signal_count: u32,
    valuation_available: bool,
    valuation_contribution_raw: i64,
}

#[cfg(test)]
pub(super) fn read_company_valuation(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: CompanyValuationRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &observation,
            )?;
            let game_day = u64::try_from(request.game_day).map_err(|_| {
                LiveFailure::with_observation(
                    "SXB-SIGNAL-BALANCE-INVALID-INPUT",
                    observation.clone(),
                )
                .diagnostic_with("gameDay is outside the supported range")
            })?;
            if game_day != observation.day_id {
                return Err(LiveFailure::with_observation(
                    "SXB-SIGNAL-BALANCE-INVALID-INPUT",
                    observation,
                )
                .diagnostic_with("gameDay differs from the committed handle day"));
            }
            let input =
                build_input(&request).map_err(|error| value_failure(error, &observation))?;
            let financial = company_financial_projection(&input);
            let quarterly_bars = quarterly_bars(entry, &request, game_day, financial);
            let gap = company_valuation_gap(&input)
                .map_err(|error| value_failure(error, &observation))?;
            let signals = build_signals(&request.signals)
                .map_err(|error| signal_failure(error, &observation))?;
            let one_day_convergence_move_ppm = match gap {
                CompanyValuationGapOutcomeV1::Available {
                    one_day_convergence_move_ppm,
                    ..
                } => Some(one_day_convergence_move_ppm),
                CompanyValuationGapOutcomeV1::Unavailable { .. } => None,
            };
            let signal_balance =
                company_signal_balance(request.game_day, &signals, one_day_convergence_move_ppm)
                    .map_err(|error| signal_failure(error, &observation))?;
            let result = result_model(
                request.instrument_id,
                financial,
                gap,
                signal_balance,
                quarterly_bars,
            );
            let result = serde_json::to_value(result).map_err(|error| {
                attach_observation(
                    LiveFailure::diagnostic("SXB-LIVE-SERIALIZE", error.to_string()),
                    &observation,
                )
            })?;
            Ok((observation, result))
        }) {
            Ok((observation, result)) => LiveHandleResponse::success(
                "COMPANY_VALUATION",
                handle_id,
                observation,
                Some(result),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn read_company_valuation_live_typed(
    handle_id: u64,
    request: CompanyValuationRequest,
) -> Result<(super::Observation, &'static str, CompanyValuationResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let game_day = u64::try_from(request.game_day).map_err(|_| {
            LiveFailure::with_observation("SXB-SIGNAL-BALANCE-INVALID-INPUT", observation.clone())
                .diagnostic_with("gameDay is outside the supported range")
        })?;
        if game_day != observation.day_id {
            return Err(LiveFailure::with_observation(
                "SXB-SIGNAL-BALANCE-INVALID-INPUT",
                observation,
            )
            .diagnostic_with("gameDay differs from the committed handle day"));
        }
        let input = build_input(&request).map_err(|error| value_failure(error, &observation))?;
        let financial = company_financial_projection(&input);
        let quarterly_bars = quarterly_bars(entry, &request, game_day, financial);
        let gap =
            company_valuation_gap(&input).map_err(|error| value_failure(error, &observation))?;
        let signals =
            build_signals(&request.signals).map_err(|error| signal_failure(error, &observation))?;
        let one_day_convergence_move_ppm = match gap {
            CompanyValuationGapOutcomeV1::Available {
                one_day_convergence_move_ppm,
                ..
            } => Some(one_day_convergence_move_ppm),
            CompanyValuationGapOutcomeV1::Unavailable { .. } => None,
        };
        let signal_balance =
            company_signal_balance(request.game_day, &signals, one_day_convergence_move_ppm)
                .map_err(|error| signal_failure(error, &observation))?;
        let result = result_model(
            request.instrument_id,
            financial,
            gap,
            signal_balance,
            quarterly_bars,
        );
        Ok((observation, "COMPANY_VALUATION", result))
    })
}

fn signal_failure(
    error: CompanySignalBalanceErrorV1,
    observation: &super::Observation,
) -> LiveFailure {
    LiveFailure::with_observation(error.diagnostic_code(), observation.clone())
        .diagnostic_with(format!("{error:?}"))
}

fn value_failure(
    error: CompanyValuationGapErrorV1,
    observation: &super::Observation,
) -> LiveFailure {
    LiveFailure::with_observation(error.diagnostic_code(), observation.clone())
        .diagnostic_with(format!("{error:?}"))
}

fn build_input(
    request: &CompanyValuationRequest,
) -> Result<CompanyValuationGapInputV1, CompanyValuationGapErrorV1> {
    if request.instrument_id.is_empty() {
        return Err(CompanyValuationGapErrorV1::InvalidInput("instrumentId"));
    }
    let role = parse_role(&request.role)?;
    let income = metric(&request.income)?;
    let upkeep = metric(&request.upkeep)?;
    let disruption = CompanyValuationDisruptionV1::new(
        request.disruption.fully_complete,
        request.disruption.known_total_exposure_minor_units,
        request.disruption.known_current_remaining_loss_minor_units,
        request.disruption.known_one_day_income_loss_minor_units,
        request.disruption.known_sixty_day_income_loss_minor_units,
        request
            .disruption
            .known_one_hundred_twenty_day_income_loss_minor_units,
        request.disruption.known_permanent_damage_minor_units,
        request.disruption.known_restart_cost_minor_units,
    )?;
    CompanyValuationGapInputV1::new(
        role,
        income,
        upkeep,
        request.shares_outstanding_units,
        request.minimum_market_cap_credits,
        request.maximum_market_cap_credits,
        request.tick_size_raw,
        request.current_price_raw,
        disruption,
    )
}

fn build_signals(
    signals: &[SignalRequest],
) -> Result<Vec<CompanySignalInputV1>, CompanySignalBalanceErrorV1> {
    let mut result = Vec::with_capacity(signals.len());
    for signal in signals {
        result.push(CompanySignalInputV1::new(
            signal.source_id.clone(),
            signal.source_day,
            signal.expires_after_days,
            signal.pressure_delta_bps_raw,
            signal.source_weight_ppm,
        )?);
    }
    Ok(result)
}

fn metric(
    metric: &ValuationMetricRequest,
) -> Result<CompanyValuationMetricV1, CompanyValuationGapErrorV1> {
    CompanyValuationMetricV1::new(
        metric.known_sum_minor_units,
        metric.source_count,
        metric.present_source_count,
    )
}

fn parse_role(role: &str) -> Result<CompanyValuationSectorRoleV1, CompanyValuationGapErrorV1> {
    match role {
        "PRODUCTIVE" => Ok(CompanyValuationSectorRoleV1::Productive),
        "PROCESSING" => Ok(CompanyValuationSectorRoleV1::Processing),
        "MANUFACTURING" => Ok(CompanyValuationSectorRoleV1::Manufacturing),
        "LOGISTICS" => Ok(CompanyValuationSectorRoleV1::Logistics),
        "SERVICES" => Ok(CompanyValuationSectorRoleV1::Services),
        "DEFENSE" => Ok(CompanyValuationSectorRoleV1::Defense),
        "GOVERNANCE" => Ok(CompanyValuationSectorRoleV1::Governance),
        "SOCIAL" => Ok(CompanyValuationSectorRoleV1::Social),
        "CAPITAL_PROJECT" => Ok(CompanyValuationSectorRoleV1::CapitalProject),
        "RESEARCH" => Ok(CompanyValuationSectorRoleV1::Research),
        "FINANCE" => Ok(CompanyValuationSectorRoleV1::Finance),
        "UNCLASSIFIED" => Ok(CompanyValuationSectorRoleV1::Unclassified),
        _ => Err(CompanyValuationGapErrorV1::InvalidInput("role")),
    }
}

fn result_model(
    instrument_id: String,
    financial: CompanyFinancialProjectionV1,
    outcome: CompanyValuationGapOutcomeV1,
    signal_balance: CompanySignalBalanceV1,
    quarterly_bars: Vec<CompanyFinancialQuarterBarV1>,
) -> CompanyValuationResult {
    let valuation_gap = match outcome {
        CompanyValuationGapOutcomeV1::Available {
            fundamental_reference_price_raw,
            valuation_gap_ppm,
            one_day_convergence_move_ppm,
        } => ValuationGapView {
            available: true,
            fundamental_reference_price_raw: Some(fundamental_reference_price_raw),
            valuation_gap_ppm: Some(valuation_gap_ppm),
            one_day_convergence_move_ppm: Some(one_day_convergence_move_ppm),
            unavailable_reason: None,
        },
        CompanyValuationGapOutcomeV1::Unavailable { reason } => ValuationGapView {
            available: false,
            fundamental_reference_price_raw: None,
            valuation_gap_ppm: None,
            one_day_convergence_move_ppm: None,
            unavailable_reason: Some(reason),
        },
    };
    CompanyValuationResult {
        instrument_id,
        financial: financial_view(financial, quarterly_bars),
        valuation_gap,
        signal_balance: signal_balance_view(signal_balance),
    }
}

fn signal_balance_view(signal_balance: CompanySignalBalanceV1) -> SignalBalanceView {
    SignalBalanceView {
        bullish_weight_raw: signal_balance.bullish_weight_raw(),
        bearish_weight_raw: signal_balance.bearish_weight_raw(),
        bullish_signal_count: signal_balance.bullish_signal_count(),
        bearish_signal_count: signal_balance.bearish_signal_count(),
        neutral_signal_count: signal_balance.neutral_signal_count(),
        active_signal_count: signal_balance.active_signal_count(),
        valuation_available: signal_balance.valuation_available(),
        valuation_contribution_raw: signal_balance.valuation_contribution_raw(),
    }
}

fn financial_view(
    financial: CompanyFinancialProjectionV1,
    quarterly_bars: Vec<CompanyFinancialQuarterBarV1>,
) -> FinancialProjectionView {
    FinancialProjectionView {
        income: metric_view(financial.income()),
        upkeep: metric_view(financial.upkeep()),
        operating_result_minor_units: financial.operating_result_minor_units(),
        market_cap_minor_units: financial.market_cap_minor_units(),
        asset_base_minor_units: financial.asset_base_minor_units(),
        shares_outstanding_units: financial.shares_outstanding_units(),
        market_cap_scaled: financial.market_cap_scaled(),
        scaled_current_remaining_loss_minor_units: financial
            .scaled_current_remaining_loss_minor_units(),
        scaled_one_day_income_loss_minor_units: financial.scaled_one_day_income_loss_minor_units(),
        scaled_sixty_day_income_loss_minor_units: financial
            .scaled_sixty_day_income_loss_minor_units(),
        scaled_one_hundred_twenty_day_income_loss_minor_units: financial
            .scaled_one_hundred_twenty_day_income_loss_minor_units(),
        scaled_permanent_damage_minor_units: financial.scaled_permanent_damage_minor_units(),
        scaled_restart_cost_minor_units: financial.scaled_restart_cost_minor_units(),
        quarterly_bars: quarterly_bars
            .into_iter()
            .map(|bar| QuarterFinancialBarView {
                quarter_index: bar.quarter_index(),
                as_of_game_day: bar.as_of_game_day(),
                income_complete_sum_minor_units: bar.income_complete_sum_minor_units(),
                upkeep_complete_sum_minor_units: bar.upkeep_complete_sum_minor_units(),
                operating_result_minor_units: bar.operating_result_minor_units(),
            })
            .collect(),
    }
}

fn quarterly_bars(
    entry: &super::HandleEntry,
    request: &CompanyValuationRequest,
    game_day: u64,
    financial: CompanyFinancialProjectionV1,
) -> Vec<CompanyFinancialQuarterBarV1> {
    // 只读查询不推进 handle：按 instrumentId 取当前公司日域中的有界历史，再由应用层
    // 复用市值缩放公式拼上当前季度。返回最近八季而不是四季：界面仍只画最近四季，
    // 但半年/年度报告需要前一可比周期才能计算真实的环比/同比变化。
    let history = entry.committed.company_day.as_deref().and_then(|domain| {
        domain
            .domain
            .quarterly_financial_history()
            .for_instrument(&request.instrument_id)
    });
    company_financial_quarter_bars(
        history,
        request.shares_outstanding_units,
        game_day,
        financial,
        8,
    )
}

fn metric_view(metric: CompanyFinancialMetricV1) -> FinancialMetricView {
    FinancialMetricView {
        known_sum_minor_units: metric.known_sum_minor_units(),
        source_count: metric.source_count(),
        present_source_count: metric.present_source_count(),
        complete_sum_minor_units: metric.complete_sum_minor_units(),
    }
}

// @sxb-wire-bindings-begin live_runtime_company_valuation.rs
#[path = "wire_generated/live_runtime_company_valuation.rs"]
mod _sxb_wire_generated_live_runtime_company_valuation;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_company_valuation::*;
// @sxb-wire-bindings-end live_runtime_company_valuation.rs
