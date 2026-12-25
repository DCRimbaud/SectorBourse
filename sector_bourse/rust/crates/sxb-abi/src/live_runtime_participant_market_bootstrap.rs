//! 参与者市场日初 bootstrap 的无状态 ABI137。
//!
//! 职责：严格解析完整 bootstrap 请求，调用 `sxb-application` 单入口编排并返回闭合投影。
//! 边界：只接受 handle 0；不读取 live handle、游戏 API、账户、订单或持久化状态。
//! 失败语义：缺失、未知、重复、错误类型或显式空值违反协议时统一返回稳定诊断，不返回部分结果。

use crate::live_runtime_participant_market::ContextView;
use serde::{Deserialize, Deserializer, Serialize};
use sxb_application::{
    bootstrap_participant_market_day, ParticipantConflictStateSnapshotV1,
    ParticipantMarketBootstrapErrorV1, ParticipantMarketBootstrapFactV1,
    ParticipantMarketBootstrapPreviousContextFactV1, ParticipantPublicSignalBatchFactV1,
    ParticipantPublicSignalFactV1, PublicMarketSignalKindV1,
};
use sxb_application::{
    ConflictAdaptationStateFactV1, ParticipantFlowPolicyProjectionV1,
    ParticipantMarketDayPlanProjectionV1, PublicMarketSignalEventV1,
};

const SCHEMA_VERSION: u32 = 1;
const REQUEST_DIAGNOSTIC: &str = "SXB-PARTICIPANT-BOOTSTRAP-REQUEST";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-PARTICIPANT-BOOTSTRAP-CAPACITY";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-PARTICIPANT-BOOTSTRAP-SERIALIZE";
const PREVIOUS_CONTEXT_DIAGNOSTIC: &str = "SXB-PARTICIPANT-BOOTSTRAP-PREVIOUS-CONTEXT";
const CONTEXT_DIAGNOSTIC: &str = "SXB-PARTICIPANT-BOOTSTRAP-CONTEXT";

#[derive(Clone, Copy, Debug)]
struct PresentNullable<T>(Option<T>);

fn deserialize_present_nullable<'de, D, T>(
    deserializer: D,
) -> Result<Option<PresentNullable<T>>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<T>::deserialize(deserializer).map(|value| Some(PresentNullable(value)))
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BootstrapRequest {
    generation_id: String,
    instrument_id: String,
    day_id: i64,
    seed: i64,
    shares_outstanding_units: i64,
    synthetic_activity_units: i64,
    instrument_spec_hash: String,
    market_open_base_hash: String,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    previous_day_summary_hash: Option<PresentNullable<String>>,
    previous_liquidity_snapshot_hash: String,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    signal_batch: Option<PresentNullable<SignalBatchRequest>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    previous_context: Option<PresentNullable<PreviousContextRequest>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    previous_context_payload: Option<PresentNullable<String>>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SignalBatchRequest {
    instrument_id: String,
    batch_hash: String,
    signals: Vec<SignalRequest>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SignalRequest {
    kind: String,
    source_id: String,
    source_day: i64,
    market_id: String,
    faction_id: String,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    related_commodity_id: Option<PresentNullable<String>>,
    attention_delta_ppm: i64,
    pressure_delta_bps: i64,
    faction_activation_ppm: i64,
    liquidity_reduction_ppm: i64,
    source_weight_ppm: i64,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    capacity_loss_ppm: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    output_loss_ppm: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    route_disruption_ppm: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    market_access_loss_ppm: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    expected_damage_bps: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    war_intensity_ppm: Option<PresentNullable<i64>>,
    expires_after_days: i32,
    source_hash: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PreviousContextRequest {
    open_instrument_id: String,
    open_day_id: i64,
    generation_id: String,
    instrument_state_version: i64,
    context_hash: String,
    flow_state: PreviousFlowStateRequest,
    conflict_state: ConflictStateRequest,
    source_signals: Vec<SignalRequest>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PreviousFlowStateRequest {
    state_version: i64,
    retail_attention_ppm: i64,
    retail_sentiment_ppm: i64,
    institution_valuation_gap_ppm: i64,
    faction_strategic_pressure_bps: i64,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConflictStateRequest {
    instrument_id: String,
    day_id: i64,
    state_version: i64,
    policy_hash: String,
    war_intensity_ppm: i64,
    expected_war_risk_bps: i64,
    war_adaptation_ppm: i64,
    war_fatigue_ppm: i64,
    material_damage_surprise_bps: i64,
    applied_damage_source_hashes: Vec<String>,
    state_hash: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct BootstrapResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    result: Option<BootstrapResultView>,
}

impl BootstrapResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            result: None,
        }
    }

    fn calculated(result: BootstrapResultView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            diagnostic_code: None,
            result: Some(result),
        }
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct BootstrapResultView {
    kind: &'static str,
    flow_policy: FlowPolicyView,
    plan: DayPlanView,
    event: Option<EventView>,
    flow_metrics: FlowMetricsView,
    conflict_state: ConflictStateView,
    source_signals: Vec<SignalView>,
    state_hash: String,
    open_input_hash: String,
    event_input_hash: Option<String>,
    coverage_hash: String,
    observation_hash: String,
    liquidity_input_hash: String,
    conflict_state_hash: String,
    context_hash: String,
    context_payload: String,
    context: ContextView,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct FlowPolicyView {
    schema_version: u32,
    canonical_encoding_version: u32,
    participant_policy_version: i64,
    model_version: String,
    retail_sentiment_weight_ppm: i64,
    institution_rebalance_weight_ppm: i64,
    faction_activation_weight_ppm: i64,
    retail_pressure_weight_bps: i64,
    institution_pressure_weight_bps: i64,
    faction_pressure_weight_bps: i64,
    pressure_cap_bps: i64,
    base_liquidity_stress_ppm: i64,
    retail_stress_weight_ppm: i64,
    institution_stress_weight_ppm: i64,
    faction_stress_weight_ppm: i64,
    stress_cap_ppm: i64,
    institution_rebalance_rate_cap_ppm: i64,
    faction_budget_cap_units: i64,
    external_flow_influence_ppm: i64,
    policy_hash: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct DayPlanView {
    state_version: i64,
    retail_attention_ppm: i64,
    retail_sentiment_ppm: i64,
    institution_valuation_gap_ppm: i64,
    institution_target_exposure_ppm: i64,
    institution_rebalance_rate_ppm: i64,
    faction_budget_units: i64,
    faction_strategic_target_ppm: i64,
    faction_strategic_pressure_bps: i64,
    external_savings_rate_ppm: i64,
    external_withdrawal_rate_ppm: i64,
    instrument_state_version: i64,
    prior_summary_hash: Option<String>,
    open_input_id: String,
    tick_input_id: String,
    open_retail_activity_delta_ppm: i64,
    open_institution_activity_delta_ppm: i64,
    open_faction_activity_delta_ppm: i64,
    open_retail_participation_ppm: i64,
    open_institution_participation_ppm: i64,
    open_faction_participation_ppm: i64,
    open_external_flow_pressure_bps: i64,
    open_attention_ppm: i64,
    open_liquidity_stress_ppm: i64,
    open_borrow_supply_hint_units: i64,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct EventView {
    event_id: String,
    instrument_id: String,
    day_id: i64,
    tick: i64,
    attention_delta_ppm: i64,
    pressure_delta_bps: i64,
    faction_activation_ppm: i64,
    liquidity_reduction_ppm: i64,
    input_hash: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct FlowMetricsView {
    retail_flow_ppm: i64,
    institution_flow_ppm: i64,
    faction_flow_ppm: i64,
    retail_participation_ppm: i64,
    institution_participation_ppm: i64,
    faction_participation_ppm: i64,
    flow_pressure_bps: i64,
    attention_ppm: i64,
    liquidity_stress_ppm: i64,
    coverage_id: String,
    event_input_count: i64,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ConflictStateView {
    instrument_id: String,
    day_id: i64,
    state_version: i64,
    policy_hash: String,
    war_intensity_ppm: i64,
    expected_war_risk_bps: i64,
    war_adaptation_ppm: i64,
    war_fatigue_ppm: i64,
    material_damage_surprise_bps: i64,
    applied_damage_source_hashes: Vec<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct SignalView {
    kind: String,
    source_id: String,
    source_day: i64,
    market_id: String,
    faction_id: String,
    related_commodity_id: Option<String>,
    attention_delta_ppm: i64,
    pressure_delta_bps: i64,
    faction_activation_ppm: i64,
    liquidity_reduction_ppm: i64,
    source_weight_ppm: i64,
    capacity_loss_ppm: Option<i64>,
    output_loss_ppm: Option<i64>,
    route_disruption_ppm: Option<i64>,
    market_access_loss_ppm: Option<i64>,
    expected_damage_bps: Option<i64>,
    war_intensity_ppm: Option<i64>,
    expires_after_days: i32,
    source_hash: String,
}

fn bootstrap_typed(request: BootstrapRequest) -> BootstrapResponse {
    let serialize = |value: BootstrapResponse| value;
    let fact = match into_fact(request) {
        Ok(fact) => fact,
        Err(diagnostic) => return serialize(BootstrapResponse::invalid(diagnostic)),
    };
    match bootstrap_participant_market_day(&fact) {
        Ok(projection) => match result_view(projection) {
            Ok(result) => serialize(BootstrapResponse::calculated(result)),
            Err(diagnostic) => serialize(BootstrapResponse::invalid(diagnostic)),
        },
        Err(error) => serialize(BootstrapResponse::invalid(error_diagnostic(error))),
    }
}

#[cfg(test)]
pub(crate) fn bootstrap_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(BootstrapResponse::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: BootstrapRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(BootstrapResponse::invalid(REQUEST_DIAGNOSTIC)),
    };
    let fact = match into_fact(request) {
        Ok(fact) => fact,
        Err(diagnostic) => return serialize(BootstrapResponse::invalid(diagnostic)),
    };
    match bootstrap_participant_market_day(&fact) {
        Ok(projection) => match result_view(projection) {
            Ok(result) => serialize(BootstrapResponse::calculated(result)),
            Err(diagnostic) => serialize(BootstrapResponse::invalid(diagnostic)),
        },
        Err(error) => serialize(BootstrapResponse::invalid(error_diagnostic(error))),
    }
}

fn into_fact(request: BootstrapRequest) -> Result<ParticipantMarketBootstrapFactV1, &'static str> {
    let previous_day_summary_hash = optional_present(request.previous_day_summary_hash)?;
    let signal_batch = optional_present(request.signal_batch)?
        .map(into_batch)
        .transpose()?;
    let detailed_context = maybe_present(request.previous_context);
    let encoded_context = maybe_present(request.previous_context_payload);
    let previous_context = match (detailed_context, encoded_context) {
        (Some(_), Some(_)) => return Err(REQUEST_DIAGNOSTIC),
        (Some(context), None) => Some(into_previous_context(context)?),
        (None, Some(payload)) => Some(payload_previous_context(&payload)?),
        (None, None) => None,
    };
    Ok(ParticipantMarketBootstrapFactV1 {
        generation_id: request.generation_id,
        instrument_id: request.instrument_id,
        day_id: request.day_id,
        seed: request.seed,
        shares_outstanding_units: request.shares_outstanding_units,
        synthetic_activity_units: request.synthetic_activity_units,
        instrument_spec_hash: request.instrument_spec_hash,
        market_open_base_hash: request.market_open_base_hash,
        previous_day_summary_hash,
        previous_liquidity_snapshot_hash: request.previous_liquidity_snapshot_hash,
        signal_batch,
        previous_context,
    })
}

fn payload_previous_context(
    payload: &str,
) -> Result<ParticipantMarketBootstrapPreviousContextFactV1, &'static str> {
    let context = sxb_market::decode_participant_market_context_v1(payload)
        .map_err(|_| PREVIOUS_CONTEXT_DIAGNOSTIC)?;
    let open = context.open_input();
    let state = context.flow_state();
    let conflict = context.conflict_state();
    let source_signals = context
        .source_signals()
        .iter()
        .map(|signal| {
            let kind =
                sxb_application::PublicMarketSignalKindV1::from_name(signal.kind.persisted_name())
                    .ok_or(PREVIOUS_CONTEXT_DIAGNOSTIC)?;
            Ok(ParticipantPublicSignalFactV1 {
                kind,
                source_id: signal.source_id.clone(),
                source_day: i64::try_from(signal.source_day)
                    .map_err(|_| PREVIOUS_CONTEXT_DIAGNOSTIC)?,
                market_id: signal.market_id.clone(),
                faction_id: signal.faction_id.clone(),
                related_commodity_id: signal.related_commodity_id.clone(),
                attention_delta_ppm: signal.attention_delta_ppm,
                pressure_delta_bps: signal.pressure_delta_bps,
                faction_activation_ppm: signal.faction_activation_ppm,
                liquidity_reduction_ppm: signal.liquidity_reduction_ppm,
                source_weight_ppm: signal.source_weight_ppm,
                capacity_loss_ppm: signal.capacity_loss_ppm,
                output_loss_ppm: signal.output_loss_ppm,
                route_disruption_ppm: signal.route_disruption_ppm,
                market_access_loss_ppm: signal.market_access_loss_ppm,
                expected_damage_bps: signal.expected_damage_bps,
                war_intensity_ppm: signal.war_intensity_ppm,
                expires_after_days: signal.expires_after_days,
                source_hash: signal.source_hash.clone(),
            })
        })
        .collect::<Result<Vec<_>, &'static str>>()?;
    Ok(ParticipantMarketBootstrapPreviousContextFactV1 {
        open_instrument_id: open.instrument_id.clone(),
        open_day_id: i64::try_from(open.day_id).map_err(|_| PREVIOUS_CONTEXT_DIAGNOSTIC)?,
        generation_id: open.generation_id.clone(),
        instrument_state_version: i64::try_from(open.instrument_state_version)
            .map_err(|_| PREVIOUS_CONTEXT_DIAGNOSTIC)?,
        context_hash: context.context_hash().to_owned(),
        flow_state: sxb_application::ParticipantPreviousFlowStateFactV1 {
            state_version: i64::try_from(state.state_version)
                .map_err(|_| PREVIOUS_CONTEXT_DIAGNOSTIC)?,
            retail_attention_ppm: state.retail_attention_ppm,
            retail_sentiment_ppm: state.retail_sentiment_ppm,
            institution_valuation_gap_ppm: state.institution_valuation_gap_ppm,
            faction_strategic_pressure_bps: state.faction_strategic_pressure_bps,
        },
        conflict_state: ParticipantConflictStateSnapshotV1 {
            fact: ConflictAdaptationStateFactV1 {
                instrument_id: conflict.instrument_id.clone(),
                day_id: i64::try_from(conflict.day_id).map_err(|_| PREVIOUS_CONTEXT_DIAGNOSTIC)?,
                state_version: i64::try_from(conflict.state_version)
                    .map_err(|_| PREVIOUS_CONTEXT_DIAGNOSTIC)?,
                policy_hash: conflict.policy_hash.clone(),
                war_intensity_ppm: conflict.war_intensity_ppm,
                expected_war_risk_bps: conflict.expected_war_risk_bps,
                war_adaptation_ppm: conflict.war_adaptation_ppm,
                war_fatigue_ppm: conflict.war_fatigue_ppm,
                material_damage_surprise_bps: conflict.material_damage_surprise_bps,
                applied_damage_source_hashes: conflict.applied_damage_source_hashes.clone(),
            },
            state_hash: conflict.state_hash.clone(),
        },
        source_signals,
    })
}

fn into_batch(
    batch: SignalBatchRequest,
) -> Result<ParticipantPublicSignalBatchFactV1, &'static str> {
    let signals = batch
        .signals
        .into_iter()
        .map(into_signal)
        .collect::<Result<Vec<_>, _>>()?;
    Ok(ParticipantPublicSignalBatchFactV1 {
        instrument_id: batch.instrument_id,
        batch_hash: batch.batch_hash,
        signals,
    })
}

fn into_previous_context(
    context: PreviousContextRequest,
) -> Result<ParticipantMarketBootstrapPreviousContextFactV1, &'static str> {
    let source_signals = context
        .source_signals
        .into_iter()
        .map(into_signal)
        .collect::<Result<Vec<_>, _>>()?;
    Ok(ParticipantMarketBootstrapPreviousContextFactV1 {
        open_instrument_id: context.open_instrument_id,
        open_day_id: context.open_day_id,
        generation_id: context.generation_id,
        instrument_state_version: context.instrument_state_version,
        context_hash: context.context_hash,
        flow_state: sxb_application::ParticipantPreviousFlowStateFactV1 {
            state_version: context.flow_state.state_version,
            retail_attention_ppm: context.flow_state.retail_attention_ppm,
            retail_sentiment_ppm: context.flow_state.retail_sentiment_ppm,
            institution_valuation_gap_ppm: context.flow_state.institution_valuation_gap_ppm,
            faction_strategic_pressure_bps: context.flow_state.faction_strategic_pressure_bps,
        },
        conflict_state: ParticipantConflictStateSnapshotV1 {
            fact: ConflictAdaptationStateFactV1 {
                instrument_id: context.conflict_state.instrument_id,
                day_id: context.conflict_state.day_id,
                state_version: context.conflict_state.state_version,
                policy_hash: context.conflict_state.policy_hash,
                war_intensity_ppm: context.conflict_state.war_intensity_ppm,
                expected_war_risk_bps: context.conflict_state.expected_war_risk_bps,
                war_adaptation_ppm: context.conflict_state.war_adaptation_ppm,
                war_fatigue_ppm: context.conflict_state.war_fatigue_ppm,
                material_damage_surprise_bps: context.conflict_state.material_damage_surprise_bps,
                applied_damage_source_hashes: context.conflict_state.applied_damage_source_hashes,
            },
            state_hash: context.conflict_state.state_hash,
        },
        source_signals,
    })
}

fn into_signal(signal: SignalRequest) -> Result<ParticipantPublicSignalFactV1, &'static str> {
    let kind = PublicMarketSignalKindV1::from_name(&signal.kind).ok_or(REQUEST_DIAGNOSTIC)?;
    Ok(ParticipantPublicSignalFactV1 {
        kind,
        source_id: signal.source_id,
        source_day: signal.source_day,
        market_id: signal.market_id,
        faction_id: signal.faction_id,
        related_commodity_id: optional_present(signal.related_commodity_id)?,
        attention_delta_ppm: signal.attention_delta_ppm,
        pressure_delta_bps: signal.pressure_delta_bps,
        faction_activation_ppm: signal.faction_activation_ppm,
        liquidity_reduction_ppm: signal.liquidity_reduction_ppm,
        source_weight_ppm: signal.source_weight_ppm,
        capacity_loss_ppm: optional_present(signal.capacity_loss_ppm)?,
        output_loss_ppm: optional_present(signal.output_loss_ppm)?,
        route_disruption_ppm: optional_present(signal.route_disruption_ppm)?,
        market_access_loss_ppm: optional_present(signal.market_access_loss_ppm)?,
        expected_damage_bps: optional_present(signal.expected_damage_bps)?,
        war_intensity_ppm: optional_present(signal.war_intensity_ppm)?,
        expires_after_days: signal.expires_after_days,
        source_hash: signal.source_hash,
    })
}

fn optional_present<T>(value: Option<PresentNullable<T>>) -> Result<Option<T>, &'static str> {
    value.map(|present| present.0).ok_or(REQUEST_DIAGNOSTIC)
}

fn maybe_present<T>(value: Option<PresentNullable<T>>) -> Option<T> {
    value.and_then(|present| present.0)
}

fn error_diagnostic(error: ParticipantMarketBootstrapErrorV1) -> &'static str {
    error.diagnostic_code()
}

fn result_view(
    projection: sxb_application::ParticipantMarketBootstrapProjectionV1,
) -> Result<BootstrapResultView, &'static str> {
    let context_payload = projection
        .participant_context
        .canonical_payload()
        .to_owned();
    let context = ContextView::from_domain(&projection.participant_context)
        .map_err(|_| CONTEXT_DIAGNOSTIC)?;
    Ok(BootstrapResultView {
        kind: "PARTICIPANT_MARKET_BOOTSTRAP",
        flow_policy: policy_view(projection.flow_policy),
        plan: plan_view(projection.plan),
        event: match (&projection.event, projection.event_input_hash.as_deref()) {
            (Some(value), Some(input_hash)) => {
                Some(event_view(value.clone(), input_hash.to_owned()))
            }
            (None, None) => None,
            _ => return Err(CONTEXT_DIAGNOSTIC),
        },
        flow_metrics: metrics_view(projection.flow_metrics),
        conflict_state: conflict_view(projection.conflict_state),
        source_signals: projection
            .source_signals
            .into_iter()
            .map(signal_view)
            .collect(),
        state_hash: projection.state_hash,
        open_input_hash: projection.open_input_hash,
        event_input_hash: projection.event_input_hash,
        coverage_hash: projection.coverage_hash,
        observation_hash: projection.observation_hash,
        liquidity_input_hash: projection.liquidity_input_hash,
        conflict_state_hash: projection.conflict_state_hash,
        context_hash: projection.context_hash,
        context_payload,
        context,
    })
}

fn policy_view(value: ParticipantFlowPolicyProjectionV1) -> FlowPolicyView {
    FlowPolicyView {
        schema_version: value.schema_version,
        canonical_encoding_version: value.canonical_encoding_version,
        participant_policy_version: value.participant_policy_version,
        model_version: value.model_version,
        retail_sentiment_weight_ppm: value.retail_sentiment_weight_ppm,
        institution_rebalance_weight_ppm: value.institution_rebalance_weight_ppm,
        faction_activation_weight_ppm: value.faction_activation_weight_ppm,
        retail_pressure_weight_bps: value.retail_pressure_weight_bps,
        institution_pressure_weight_bps: value.institution_pressure_weight_bps,
        faction_pressure_weight_bps: value.faction_pressure_weight_bps,
        pressure_cap_bps: value.pressure_cap_bps,
        base_liquidity_stress_ppm: value.base_liquidity_stress_ppm,
        retail_stress_weight_ppm: value.retail_stress_weight_ppm,
        institution_stress_weight_ppm: value.institution_stress_weight_ppm,
        faction_stress_weight_ppm: value.faction_stress_weight_ppm,
        stress_cap_ppm: value.stress_cap_ppm,
        institution_rebalance_rate_cap_ppm: value.institution_rebalance_rate_cap_ppm,
        faction_budget_cap_units: value.faction_budget_cap_units,
        external_flow_influence_ppm: value.external_flow_influence_ppm,
        policy_hash: value.policy_hash,
    }
}

fn plan_view(value: ParticipantMarketDayPlanProjectionV1) -> DayPlanView {
    DayPlanView {
        state_version: value.state_version,
        retail_attention_ppm: value.retail_attention_ppm,
        retail_sentiment_ppm: value.retail_sentiment_ppm,
        institution_valuation_gap_ppm: value.institution_valuation_gap_ppm,
        institution_target_exposure_ppm: value.institution_target_exposure_ppm,
        institution_rebalance_rate_ppm: value.institution_rebalance_rate_ppm,
        faction_budget_units: value.faction_budget_units,
        faction_strategic_target_ppm: value.faction_strategic_target_ppm,
        faction_strategic_pressure_bps: value.faction_strategic_pressure_bps,
        external_savings_rate_ppm: value.external_savings_rate_ppm,
        external_withdrawal_rate_ppm: value.external_withdrawal_rate_ppm,
        instrument_state_version: value.instrument_state_version,
        prior_summary_hash: value.prior_summary_hash,
        open_input_id: value.open_input_id,
        tick_input_id: value.tick_input_id,
        open_retail_activity_delta_ppm: value.open_retail_activity_delta_ppm,
        open_institution_activity_delta_ppm: value.open_institution_activity_delta_ppm,
        open_faction_activity_delta_ppm: value.open_faction_activity_delta_ppm,
        open_retail_participation_ppm: value.open_retail_participation_ppm,
        open_institution_participation_ppm: value.open_institution_participation_ppm,
        open_faction_participation_ppm: value.open_faction_participation_ppm,
        open_external_flow_pressure_bps: value.open_external_flow_pressure_bps,
        open_attention_ppm: value.open_attention_ppm,
        open_liquidity_stress_ppm: value.open_liquidity_stress_ppm,
        open_borrow_supply_hint_units: value.open_borrow_supply_hint_units,
    }
}

fn event_view(value: PublicMarketSignalEventV1, input_hash: String) -> EventView {
    EventView {
        event_id: value.event_id,
        instrument_id: value.instrument_id,
        day_id: value.day_id,
        tick: value.tick,
        attention_delta_ppm: value.attention_delta_ppm,
        pressure_delta_bps: value.pressure_delta_bps,
        faction_activation_ppm: value.faction_activation_ppm,
        liquidity_reduction_ppm: value.liquidity_reduction_ppm,
        input_hash,
    }
}

fn metrics_view(value: sxb_application::ParticipantFlowMetricsV1) -> FlowMetricsView {
    FlowMetricsView {
        retail_flow_ppm: value.retail_flow_ppm,
        institution_flow_ppm: value.institution_flow_ppm,
        faction_flow_ppm: value.faction_flow_ppm,
        retail_participation_ppm: value.retail_participation_ppm,
        institution_participation_ppm: value.institution_participation_ppm,
        faction_participation_ppm: value.faction_participation_ppm,
        flow_pressure_bps: value.flow_pressure_bps,
        attention_ppm: value.attention_ppm,
        liquidity_stress_ppm: value.liquidity_stress_ppm,
        coverage_id: value.coverage_id,
        event_input_count: value.event_input_count,
    }
}

fn conflict_view(value: sxb_application::ConflictAdaptationProjectionV1) -> ConflictStateView {
    ConflictStateView {
        instrument_id: value.instrument_id,
        day_id: value.day_id,
        state_version: value.state_version,
        policy_hash: value.policy_hash,
        war_intensity_ppm: value.war_intensity_ppm,
        expected_war_risk_bps: value.expected_war_risk_bps,
        war_adaptation_ppm: value.war_adaptation_ppm,
        war_fatigue_ppm: value.war_fatigue_ppm,
        material_damage_surprise_bps: value.material_damage_surprise_bps,
        applied_damage_source_hashes: value.applied_damage_source_hashes,
    }
}

fn signal_view(value: ParticipantPublicSignalFactV1) -> SignalView {
    SignalView {
        kind: value.kind.as_str().to_owned(),
        source_id: value.source_id,
        source_day: value.source_day,
        market_id: value.market_id,
        faction_id: value.faction_id,
        related_commodity_id: value.related_commodity_id,
        attention_delta_ppm: value.attention_delta_ppm,
        pressure_delta_bps: value.pressure_delta_bps,
        faction_activation_ppm: value.faction_activation_ppm,
        liquidity_reduction_ppm: value.liquidity_reduction_ppm,
        source_weight_ppm: value.source_weight_ppm,
        capacity_loss_ppm: value.capacity_loss_ppm,
        output_loss_ppm: value.output_loss_ppm,
        route_disruption_ppm: value.route_disruption_ppm,
        market_access_loss_ppm: value.market_access_loss_ppm,
        expected_damage_bps: value.expected_damage_bps,
        war_intensity_ppm: value.war_intensity_ppm,
        expires_after_days: value.expires_after_days,
        source_hash: value.source_hash,
    }
}

#[cfg(test)]
fn serialize(response: BootstrapResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\",\"result\":null}}"
        )
    })
}

// @sxb-wire-bindings-begin live_runtime_participant_market_bootstrap.rs
#[path = "wire_generated/live_runtime_participant_market_bootstrap.rs"]
mod _sxb_wire_generated_live_runtime_participant_market_bootstrap;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_participant_market_bootstrap::*;
// @sxb-wire-bindings-end live_runtime_participant_market_bootstrap.rs

#[cfg(test)]
mod tests {
    use super::bootstrap_json;
    use serde_json::Value;

    fn parse(value: &str) -> Value {
        serde_json::from_str(value).expect("JSON")
    }

    fn initial_request(extra: &str) -> String {
        format!(
            "{{\"generationId\":\"0000000001\",\"instrumentId\":\"equity:a\",\
             \"dayId\":10,\"seed\":42,\"sharesOutstandingUnits\":10000000,\
             \"syntheticActivityUnits\":1000000,\
             \"instrumentSpecHash\":\"{}\",\"marketOpenBaseHash\":\"{}\",\
             \"previousDaySummaryHash\":null,\
             \"previousLiquiditySnapshotHash\":\"{}\",\
             \"signalBatch\":null,\"previousContext\":null{extra}}}",
            "a".repeat(64),
            "b".repeat(64),
            "0".repeat(64)
        )
    }

    fn active_signal() -> &'static str {
        r#"{"kind":"COMMODITY_DEFICIT","sourceId":"event-a","sourceDay":10,"marketId":"market-a","factionId":"faction-a","relatedCommodityId":"commodity-a","attentionDeltaPpm":30000,"pressureDeltaBps":-1000000,"factionActivationPpm":250000,"liquidityReductionPpm":50000,"sourceWeightPpm":800000,"capacityLossPpm":null,"outputLossPpm":null,"routeDisruptionPpm":null,"marketAccessLossPpm":null,"expectedDamageBps":null,"warIntensityPpm":null,"expiresAfterDays":3,"sourceHash":"50a2adec2082a68ab53619789be95e473f1e0495480dec5375214b031567195d"}"#
    }

    fn active_signal_request() -> String {
        let batch = format!(
            "\"signalBatch\":{{\"instrumentId\":\"equity:a\",\
             \"batchHash\":\"ccc728376b518c485461eb2d9fc387b0c7f2a28024f1324492204ebfaaa377f1\",\
             \"signals\":[{}]}}",
            active_signal()
        );
        initial_request("").replace("\"signalBatch\":null", &batch)
    }

    fn conflict_signal_request() -> String {
        let batch = "\"signalBatch\":{\"instrumentId\":\"equity:a\",\
            \"batchHash\":\"f20c9730bb300cb85cce0e1780bea23963fb3c5b0ec6d52c06e6fde904610cf5\",\
            \"signals\":[{\"kind\":\"COMMODITY_DEFICIT\",\"sourceId\":\"event-a\",\
            \"sourceDay\":10,\"marketId\":\"market-a\",\"factionId\":\"faction-a\",\
            \"relatedCommodityId\":\"commodity-a\",\"attentionDeltaPpm\":30000,\
            \"pressureDeltaBps\":-1000000,\"factionActivationPpm\":250000,\
            \"liquidityReductionPpm\":50000,\"sourceWeightPpm\":800000,\
            \"capacityLossPpm\":null,\"outputLossPpm\":null,\"routeDisruptionPpm\":null,\
            \"marketAccessLossPpm\":null,\"expectedDamageBps\":15000000,\
            \"warIntensityPpm\":800000,\"expiresAfterDays\":3,\
            \"sourceHash\":\"ca7f5b42bcb4ca68dd3f360f108921cb7a22b8d2868d11eee37db228d7703333\"}]}";
        initial_request("").replace("\"signalBatch\":null", batch)
    }

    fn previous_context_request() -> String {
        initial_request("")
            .replace("\"dayId\":10", "\"dayId\":11")
            .replace(
                "\"previousDaySummaryHash\":null",
                "\"previousDaySummaryHash\":\"76493ca33ab2074a9768fb77f391737202bdfe3252e90b972d6820f9b414f809\"",
            )
            .replace(
                "\"previousLiquiditySnapshotHash\":\"0000000000000000000000000000000000000000000000000000000000000000\"",
                "\"previousLiquiditySnapshotHash\":\"ded2168e963fe66b02ea80f205a326c915451da3c8955e60b9a57144cfc93681\"",
            )
            .replace(
                "\"previousContext\":null",
                "\"previousContext\":{\"openInstrumentId\":\"equity:a\",\"openDayId\":10,\
                 \"generationId\":\"0000000001\",\"instrumentStateVersion\":1,\
                 \"contextHash\":\"76493ca33ab2074a9768fb77f391737202bdfe3252e90b972d6820f9b414f809\",\
                 \"flowState\":{\"stateVersion\":1,\"retailAttentionPpm\":0,\
                 \"retailSentimentPpm\":0,\"institutionValuationGapPpm\":0,\
                 \"factionStrategicPressureBps\":0},\
                 \"conflictState\":{\"instrumentId\":\"equity:a\",\"dayId\":10,\
                 \"stateVersion\":1,\
                 \"policyHash\":\"e7a5582e058535a0d44036c630ba52be56e58ae38074b96c362838cd57d64fd2\",\
                 \"warIntensityPpm\":0,\"expectedWarRiskBps\":0,\"warAdaptationPpm\":0,\
                 \"warFatiguePpm\":0,\"materialDamageSurpriseBps\":0,\
                 \"appliedDamageSourceHashes\":[],\
                 \"stateHash\":\"d345549b1388f89872afed0ce587793218492f0fb3cd0ac89d92cfa6db8db6c4\"},\
                 \"sourceSignals\":[]}",
            )
    }

    #[test]
    fn first_day_without_signals_returns_closed_projection() {
        let response = parse(&bootstrap_json(&initial_request("")));
        assert_eq!(response["status"], "PROJECTED", "{response}");
        assert_eq!(response["result"]["kind"], "PARTICIPANT_MARKET_BOOTSTRAP");
        assert_eq!(response["result"]["plan"]["stateVersion"], 1);
        assert_eq!(response["result"]["plan"]["instrumentStateVersion"], 1);
        assert!(response["result"]["event"].is_null());
        assert!(response["result"]["sourceSignals"]
            .as_array()
            .is_some_and(Vec::is_empty));
        assert_eq!(
            response["result"]["stateHash"].as_str().map(str::len),
            Some(64)
        );
        assert_eq!(
            response["result"]["contextHash"].as_str().map(str::len),
            Some(64)
        );
        assert_eq!(
            response["result"]["context"]["contextHash"],
            response["result"]["contextHash"]
        );
        assert_eq!(
            response["result"]["context"]["canonicalPayload"],
            response["result"]["contextPayload"]
        );
        assert_eq!(
            response["result"]["context"]["openInput"]["instrumentId"],
            "equity:a"
        );
    }

    #[test]
    fn active_signal_returns_interpreter_event_and_closed_hash_vector() {
        let response = parse(&bootstrap_json(&active_signal_request()));
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(
            response["result"]["event"]["eventId"],
            "public-a76c384ffa6d9d9a58d12d827d0fd73f"
        );
        assert_eq!(response["result"]["event"]["pressureDeltaBps"], -800_000);
        assert_eq!(
            response["result"]["flowMetrics"]["flowPressureBps"],
            -100_000
        );
        assert_eq!(
            response["result"]["stateHash"],
            "9173e27f57f7717313afa8c3edb9c18a8a929bea20d30907488b51156f7ae444"
        );
        assert_eq!(
            response["result"]["contextHash"],
            "b9872f8a92a2b3948456c6b81408389590bfed63e1ee6b0c1ae194227c261b2b"
        );
        assert_eq!(
            response["result"]["sourceSignals"][0]["sourceHash"],
            "50a2adec2082a68ab53619789be95e473f1e0495480dec5375214b031567195d"
        );
    }

    #[test]
    fn conflict_signal_returns_nonzero_state_and_applied_source_hash() {
        let response = parse(&bootstrap_json(&conflict_signal_request()));
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(
            response["result"]["conflictState"]["warIntensityPpm"],
            800_000
        );
        assert!(
            response["result"]["conflictState"]["appliedDamageSourceHashes"]
                .as_array()
                .is_some_and(|values| values.len() == 1)
        );
        assert_eq!(
            response["result"]["conflictState"]["appliedDamageSourceHashes"][0],
            "78d111b713c0a8fb450c69650b96a3e4937de0fbb62701173ec153a6c1ec4e62"
        );
        assert_eq!(
            response["result"]["conflictStateHash"],
            "d8563ba4283da39dd66a63db19b50bb3500d5c2d721852974b616e845cf619ad"
        );
        assert_eq!(
            response["result"]["contextHash"],
            "e70767e0c571547955f7433e5681ea06c7483a2ecc2f8fb2317fbf56a098d5c5"
        );
    }

    #[test]
    fn previous_context_advances_multiple_state_versions_and_context_hash() {
        let request = previous_context_request();
        let response = parse(&bootstrap_json(&request));
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(response["result"]["plan"]["stateVersion"], 2);
        assert_eq!(response["result"]["plan"]["instrumentStateVersion"], 2);
        assert_ne!(
            response["result"]["contextHash"],
            "76493ca33ab2074a9768fb77f391737202bdfe3252e90b972d6820f9b414f809"
        );
    }

    #[test]
    fn previous_context_payload_round_trips_as_the_only_previous_context_wire_value() {
        let initial = parse(&bootstrap_json(&initial_request("")));
        assert_eq!(initial["status"], "PROJECTED");
        let context_hash = initial["result"]["contextHash"]
            .as_str()
            .expect("initial context hash");
        let context_payload = initial["result"]["contextPayload"]
            .as_str()
            .expect("initial context payload");
        assert!(context_payload.starts_with("SXB-PMC-1:"));

        let request = initial_request("")
            .replace("\"dayId\":10", "\"dayId\":11")
            .replace(
                "\"previousDaySummaryHash\":null",
                &format!("\"previousDaySummaryHash\":\"{context_hash}\""),
            )
            .replace(
                "\"previousLiquiditySnapshotHash\":\"0000000000000000000000000000000000000000000000000000000000000000\"",
                "\"previousLiquiditySnapshotHash\":\"ded2168e963fe66b02ea80f205a326c915451da3c8955e60b9a57144cfc93681\"",
            )
            .replace(
                "\"previousContext\":null",
                &format!("\"previousContextPayload\":\"{context_payload}\""),
            );
        let next = parse(&bootstrap_json(&request));
        assert_eq!(next["status"], "PROJECTED", "{next}");
        assert_eq!(next["result"]["plan"]["stateVersion"], 2);
        assert_ne!(next["result"]["contextHash"], context_hash);

        let invalid = request.replacen("SXB-PMC-1:", "SXB-PMC-2:", 1);
        assert_eq!(
            parse(&bootstrap_json(&invalid))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-PREVIOUS-CONTEXT"
        );
    }

    #[test]
    fn previous_context_protocol_fields_relations_and_hashes_fail_closed() {
        let duplicate_flow_field = previous_context_request()
            .replace("\"flowState\":{", "\"flowState\":{\"stateVersion\":1,");
        assert_eq!(
            parse(&bootstrap_json(&duplicate_flow_field))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-REQUEST"
        );

        let missing_open_day = previous_context_request().replace("\"openDayId\":10,", "");
        assert_eq!(
            parse(&bootstrap_json(&missing_open_day))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-REQUEST"
        );

        let unknown_flow_field = previous_context_request().replace(
            "\"factionStrategicPressureBps\":0}",
            "\"factionStrategicPressureBps\":0,\"extra\":true}",
        );
        assert_eq!(
            parse(&bootstrap_json(&unknown_flow_field))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-REQUEST"
        );

        let same_day = previous_context_request().replace("\"openDayId\":10,", "\"openDayId\":11,");
        assert_eq!(
            parse(&bootstrap_json(&same_day))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-PREVIOUS-CONTEXT"
        );

        let tampered_conflict_hash = previous_context_request().replace(
            "d345549b1388f89872afed0ce587793218492f0fb3cd0ac89d92cfa6db8db6c4",
            &"0".repeat(64),
        );
        assert_eq!(
            parse(&bootstrap_json(&tampered_conflict_hash))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-PREVIOUS-CONTEXT"
        );

        let duplicate_source = previous_context_request().replace(
            "\"sourceSignals\":[]",
            &format!(
                "\"sourceSignals\":[{},{}]",
                active_signal(),
                active_signal()
            ),
        );
        assert_eq!(
            parse(&bootstrap_json(&duplicate_source))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-PREVIOUS-CONTEXT"
        );
    }

    #[test]
    fn missing_nullable_unknown_and_wrong_type_fields_fail_closed() {
        let missing = initial_request("").replace("\"signalBatch\":null,", "");
        assert_eq!(
            parse(&bootstrap_json(&missing))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-REQUEST"
        );
        let extra = initial_request(",\"extra\":true");
        assert_eq!(
            parse(&bootstrap_json(&extra))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-REQUEST"
        );
        let wrong_type = initial_request("").replace("\"dayId\":10", "\"dayId\":\"10\"");
        assert_eq!(
            parse(&bootstrap_json(&wrong_type))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-REQUEST"
        );
        let null_required =
            initial_request("").replace("\"instrumentId\":\"equity:a\"", "\"instrumentId\":null");
        assert_eq!(
            parse(&bootstrap_json(&null_required))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-REQUEST"
        );
        let zero_activity = initial_request("").replace(
            "\"syntheticActivityUnits\":1000000",
            "\"syntheticActivityUnits\":0",
        );
        assert_eq!(
            parse(&bootstrap_json(&zero_activity))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-QUANTITIES"
        );
        let duplicate = initial_request("").replacen('{', "{\"generationId\":\"0000000001\",", 1);
        assert_eq!(
            parse(&bootstrap_json(&duplicate))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-REQUEST"
        );
        let tampered_signal = active_signal_request().replace(
            "50a2adec2082a68ab53619789be95e473f1e0495480dec5375214b031567195d",
            "0000000000000000000000000000000000000000000000000000000000000000",
        );
        assert_eq!(
            parse(&bootstrap_json(&tampered_signal))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-HASH"
        );
        let missing_nested_nullable =
            active_signal_request().replace("\"relatedCommodityId\":\"commodity-a\",", "");
        assert_eq!(
            parse(&bootstrap_json(&missing_nested_nullable))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-REQUEST"
        );
        let unknown_signal_kind =
            active_signal_request().replace("COMMODITY_DEFICIT", "NOT_A_SIGNAL");
        assert_eq!(
            parse(&bootstrap_json(&unknown_signal_kind))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-REQUEST"
        );
    }

    #[test]
    fn duplicate_invalid_and_wrong_instrument_signal_batches_fail_closed() {
        let duplicate = active_signal_request().replace(
            &format!("\"signals\":[{}]", active_signal()),
            &format!("\"signals\":[{},{}]", active_signal(), active_signal()),
        );
        assert_eq!(
            parse(&bootstrap_json(&duplicate))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-SIGNAL-BATCH"
        );

        let invalid_range = active_signal_request().replace(
            "\"attentionDeltaPpm\":30000",
            "\"attentionDeltaPpm\":100000001",
        );
        assert_eq!(
            parse(&bootstrap_json(&invalid_range))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-SIGNAL-BATCH"
        );

        let wrong_instrument = active_signal_request().replace(
            "\"instrumentId\":\"equity:a\",\"batchHash\"",
            "\"instrumentId\":\"equity:b\",\"batchHash\"",
        );
        assert_eq!(
            parse(&bootstrap_json(&wrong_instrument))["diagnosticCode"],
            "SXB-PARTICIPANT-BOOTSTRAP-SIGNAL-INSTRUMENT"
        );
    }
}
