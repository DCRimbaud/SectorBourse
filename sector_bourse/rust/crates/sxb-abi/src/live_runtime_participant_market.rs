//! 参与者市场上下文的生成式只读 wire 投影。
//!
//! 职责：把已由 Rust 单一权威校验的 `ParticipantMarketContextV1` 展开为生成式 FlatBuffers 表，
//! 同时保留子哈希、上下文哈希和规范 `SXB-PMC-1:` 载荷，供 Java 严格重建只读 DTO。
//! 边界：只做领域值到 wire 字段的无损投影；不重新解释业务、不改变持久化二进制格式。
//! 失败语义：子哈希、身份关系、排序或规范载荷前缀任一不一致都拒绝编码。

use serde::Serialize;
use sxb_market::{
    ConflictAdaptationStateV1, ParticipantFlowPolicyV1, ParticipantFlowStateV1,
    ParticipantMarketContextV1, ParticipantMarketOpenInputV1, PublicMarketSignalV1,
};

/// Rust 规范载荷的唯一文本前缀；只用于校验，不在此处重新编码二进制。
const CANONICAL_PAYLOAD_PREFIX: &str = "SXB-PMC-1:";

/// 参与者上下文的开盘输入投影。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ContextOpenInputView {
    pub(crate) schema_version: u32,
    pub(crate) input_id: String,
    pub(crate) instrument_id: String,
    pub(crate) instrument_spec_hash: String,
    pub(crate) day_id: u64,
    pub(crate) generation_id: String,
    pub(crate) seed: i64,
    pub(crate) config_hash: String,
    pub(crate) participant_policy_version: u64,
    pub(crate) instrument_state_version: u64,
    pub(crate) participant_state_hash: String,
    pub(crate) previous_day_summary_hash: Option<String>,
    pub(crate) market_open_base_snapshot_hash: String,
    pub(crate) canonical_encoding_version: u32,
    pub(crate) retail_activity_delta_ppm: i64,
    pub(crate) institution_activity_delta_ppm: i64,
    pub(crate) faction_activity_delta_ppm: i64,
    pub(crate) retail_participation_ppm: i64,
    pub(crate) institution_participation_ppm: i64,
    pub(crate) faction_participation_ppm: i64,
    pub(crate) external_flow_pressure_bps: i64,
    pub(crate) attention_ppm: i64,
    pub(crate) liquidity_stress_ppm: i64,
    pub(crate) borrow_supply_hint_units: i64,
    pub(crate) data_quality: String,
    pub(crate) input_hash: String,
}

/// 参与者流状态投影。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ContextFlowStateView {
    pub(crate) schema_version: u32,
    pub(crate) canonical_encoding_version: u32,
    pub(crate) instrument_id: String,
    pub(crate) day_id: u64,
    pub(crate) state_version: u64,
    pub(crate) participant_model_version: String,
    pub(crate) source_generation: String,
    pub(crate) retail_attention_ppm: i64,
    pub(crate) retail_sentiment_ppm: i64,
    pub(crate) institution_valuation_gap_ppm: i64,
    pub(crate) institution_target_exposure_ppm: i64,
    pub(crate) institution_rebalance_rate_ppm: i64,
    pub(crate) faction_budget_units: i64,
    pub(crate) faction_strategic_target_ppm: i64,
    pub(crate) faction_strategic_pressure_bps: i64,
    pub(crate) external_savings_rate_ppm: i64,
    pub(crate) external_withdrawal_rate_ppm: i64,
    pub(crate) last_policy_hash: String,
    pub(crate) state_hash: String,
}

/// 参与者流策略投影。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ContextFlowPolicyView {
    pub(crate) schema_version: u32,
    pub(crate) canonical_encoding_version: u32,
    pub(crate) participant_policy_version: u64,
    pub(crate) model_version: String,
    pub(crate) retail_sentiment_weight_ppm: i64,
    pub(crate) institution_rebalance_weight_ppm: i64,
    pub(crate) faction_activation_weight_ppm: i64,
    pub(crate) retail_pressure_weight_bps: i64,
    pub(crate) institution_pressure_weight_bps: i64,
    pub(crate) faction_pressure_weight_bps: i64,
    pub(crate) pressure_cap_bps: i64,
    pub(crate) base_liquidity_stress_ppm: i64,
    pub(crate) retail_stress_weight_ppm: i64,
    pub(crate) institution_stress_weight_ppm: i64,
    pub(crate) faction_stress_weight_ppm: i64,
    pub(crate) stress_cap_ppm: i64,
    pub(crate) institution_rebalance_rate_cap_ppm: i64,
    pub(crate) faction_budget_cap_units: i64,
    pub(crate) external_flow_influence_ppm: i64,
    pub(crate) policy_hash: String,
}

/// 冲突适应状态投影。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ContextConflictStateView {
    pub(crate) schema_version: u32,
    pub(crate) canonical_encoding_version: u32,
    pub(crate) instrument_id: String,
    pub(crate) day_id: u64,
    pub(crate) state_version: u64,
    pub(crate) policy_hash: String,
    pub(crate) war_intensity_ppm: i64,
    pub(crate) expected_war_risk_bps: i64,
    pub(crate) war_adaptation_ppm: i64,
    pub(crate) war_fatigue_ppm: i64,
    pub(crate) material_damage_surprise_bps: i64,
    pub(crate) applied_damage_source_hashes: Vec<String>,
    pub(crate) state_hash: String,
}

/// 公开市场信号投影。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ContextSignalView {
    pub(crate) schema_version: u32,
    pub(crate) canonical_encoding_version: u32,
    pub(crate) kind: String,
    pub(crate) source_id: String,
    pub(crate) source_day: u64,
    pub(crate) market_id: String,
    pub(crate) faction_id: String,
    pub(crate) related_commodity_id: Option<String>,
    pub(crate) attention_delta_ppm: i64,
    pub(crate) pressure_delta_bps: i64,
    pub(crate) faction_activation_ppm: i64,
    pub(crate) liquidity_reduction_ppm: i64,
    pub(crate) source_weight_ppm: i64,
    pub(crate) capacity_loss_ppm: Option<i64>,
    pub(crate) output_loss_ppm: Option<i64>,
    pub(crate) route_disruption_ppm: Option<i64>,
    pub(crate) market_access_loss_ppm: Option<i64>,
    pub(crate) expected_damage_bps: Option<i64>,
    pub(crate) war_intensity_ppm: Option<i64>,
    pub(crate) expires_after_days: i32,
    pub(crate) source_hash: String,
    pub(crate) effective_pressure_delta_bps: i64,
}

/// 完整参与者上下文投影；规范载荷字符串仅用于现有派生 tick 与状态哈希链路。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ContextView {
    pub(crate) open_input: ContextOpenInputView,
    pub(crate) flow_state: ContextFlowStateView,
    pub(crate) flow_policy: ContextFlowPolicyView,
    pub(crate) conflict_state: ContextConflictStateView,
    pub(crate) source_signals: Vec<ContextSignalView>,
    pub(crate) context_hash: String,
    pub(crate) canonical_payload: String,
}

impl ContextView {
    /// 校验领域上下文并展开为完整 wire 投影。
    pub(crate) fn from_domain(context: &ParticipantMarketContextV1) -> Result<Self, String> {
        validate_context(context)?;
        Ok(Self {
            open_input: open_input_view(context.open_input()),
            flow_state: flow_state_view(context.flow_state()),
            flow_policy: flow_policy_view(context.flow_policy()),
            conflict_state: conflict_state_view(context.conflict_state()),
            source_signals: context
                .source_signals()
                .iter()
                .map(signal_view)
                .collect::<Result<Vec<_>, _>>()?,
            context_hash: context.context_hash().to_owned(),
            canonical_payload: context.canonical_payload().to_owned(),
        })
    }
}

fn validate_context(context: &ParticipantMarketContextV1) -> Result<(), String> {
    let open = context.open_input();
    let state = context.flow_state();
    let policy = context.flow_policy();
    let conflict = context.conflict_state();
    let signals = context.source_signals();

    if open.recompute_hash().map_err(|error| error.to_string())? != open.input_hash {
        return Err("participant open input hash is inconsistent".to_owned());
    }
    if state.recompute_hash().map_err(|error| error.to_string())? != state.state_hash {
        return Err("participant flow state hash is inconsistent".to_owned());
    }
    if policy.recompute_hash().map_err(|error| error.to_string())? != policy.policy_hash {
        return Err("participant flow policy hash is inconsistent".to_owned());
    }
    if conflict
        .recompute_hash()
        .map_err(|error| error.to_string())?
        != conflict.state_hash
    {
        return Err("participant conflict state hash is inconsistent".to_owned());
    }
    for signal in signals {
        if signal.recompute_hash().map_err(|error| error.to_string())? != signal.source_hash {
            return Err("participant source signal hash is inconsistent".to_owned());
        }
    }
    if signals.windows(2).any(|pair| {
        pair.first().map(|value| value.source_hash.as_str())
            >= pair.get(1).map(|value| value.source_hash.as_str())
    }) {
        return Err("participant source signals are not strictly sorted and unique".to_owned());
    }
    if open.instrument_id != state.instrument_id
        || open.instrument_id != conflict.instrument_id
        || open.day_id != state.day_id
        || open.day_id != conflict.day_id
        || open.generation_id != state.source_generation
        || open.participant_state_hash != state.state_hash
        || open.participant_policy_version != policy.participant_policy_version
        || state.participant_model_version != policy.model_version
        || state.last_policy_hash != policy.policy_hash
    {
        return Err("participant context identities or hashes disagree".to_owned());
    }
    if !context
        .canonical_payload()
        .starts_with(CANONICAL_PAYLOAD_PREFIX)
    {
        return Err("participant canonical payload prefix is unsupported".to_owned());
    }
    Ok(())
}

fn open_input_view(value: &ParticipantMarketOpenInputV1) -> ContextOpenInputView {
    ContextOpenInputView {
        schema_version: value.schema_version,
        input_id: value.input_id.clone(),
        instrument_id: value.instrument_id.clone(),
        instrument_spec_hash: value.instrument_spec_hash.clone(),
        day_id: value.day_id,
        generation_id: value.generation_id.clone(),
        seed: value.seed,
        config_hash: value.config_hash.clone(),
        participant_policy_version: value.participant_policy_version,
        instrument_state_version: value.instrument_state_version,
        participant_state_hash: value.participant_state_hash.clone(),
        previous_day_summary_hash: value.previous_day_summary_hash.clone(),
        market_open_base_snapshot_hash: value.market_open_base_snapshot_hash.clone(),
        canonical_encoding_version: value.canonical_encoding_version,
        retail_activity_delta_ppm: value.retail_activity_delta_ppm,
        institution_activity_delta_ppm: value.institution_activity_delta_ppm,
        faction_activity_delta_ppm: value.faction_activity_delta_ppm,
        retail_participation_ppm: value.retail_participation_ppm,
        institution_participation_ppm: value.institution_participation_ppm,
        faction_participation_ppm: value.faction_participation_ppm,
        external_flow_pressure_bps: value.external_flow_pressure_bps,
        attention_ppm: value.attention_ppm,
        liquidity_stress_ppm: value.liquidity_stress_ppm,
        borrow_supply_hint_units: value.borrow_supply_hint_units,
        data_quality: value.data_quality.persisted_name().to_owned(),
        input_hash: value.input_hash.clone(),
    }
}

fn flow_state_view(value: &ParticipantFlowStateV1) -> ContextFlowStateView {
    ContextFlowStateView {
        schema_version: value.schema_version,
        canonical_encoding_version: value.canonical_encoding_version,
        instrument_id: value.instrument_id.clone(),
        day_id: value.day_id,
        state_version: value.state_version,
        participant_model_version: value.participant_model_version.clone(),
        source_generation: value.source_generation.clone(),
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
        last_policy_hash: value.last_policy_hash.clone(),
        state_hash: value.state_hash.clone(),
    }
}

fn flow_policy_view(value: &ParticipantFlowPolicyV1) -> ContextFlowPolicyView {
    ContextFlowPolicyView {
        schema_version: value.schema_version,
        canonical_encoding_version: value.canonical_encoding_version,
        participant_policy_version: value.participant_policy_version,
        model_version: value.model_version.clone(),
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
        policy_hash: value.policy_hash.clone(),
    }
}

fn conflict_state_view(value: &ConflictAdaptationStateV1) -> ContextConflictStateView {
    ContextConflictStateView {
        schema_version: value.schema_version,
        canonical_encoding_version: value.canonical_encoding_version,
        instrument_id: value.instrument_id.clone(),
        day_id: value.day_id,
        state_version: value.state_version,
        policy_hash: value.policy_hash.clone(),
        war_intensity_ppm: value.war_intensity_ppm,
        expected_war_risk_bps: value.expected_war_risk_bps,
        war_adaptation_ppm: value.war_adaptation_ppm,
        war_fatigue_ppm: value.war_fatigue_ppm,
        material_damage_surprise_bps: value.material_damage_surprise_bps,
        applied_damage_source_hashes: value.applied_damage_source_hashes.clone(),
        state_hash: value.state_hash.clone(),
    }
}

fn signal_view(value: &PublicMarketSignalV1) -> Result<ContextSignalView, String> {
    let effective_pressure_delta_bps = sxb_application::effective_pressure_delta_bps(
        value.pressure_delta_bps,
        value.source_weight_ppm,
    )
    .ok_or_else(|| "participant signal effective pressure overflow".to_owned())?;
    Ok(ContextSignalView {
        schema_version: value.schema_version,
        canonical_encoding_version: value.canonical_encoding_version,
        kind: value.kind.persisted_name().to_owned(),
        source_id: value.source_id.clone(),
        source_day: value.source_day,
        market_id: value.market_id.clone(),
        faction_id: value.faction_id.clone(),
        related_commodity_id: value.related_commodity_id.clone(),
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
        source_hash: value.source_hash.clone(),
        effective_pressure_delta_bps,
    })
}

// @sxb-wire-bindings-begin live_runtime_participant_market.rs
#[path = "wire_generated/live_runtime_participant_market.rs"]
mod _sxb_wire_generated_live_runtime_participant_market;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_participant_market::*;
// @sxb-wire-bindings-end live_runtime_participant_market.rs
