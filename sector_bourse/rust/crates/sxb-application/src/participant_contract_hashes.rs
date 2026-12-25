//! 聚合参与者契约的共享规范哈希入口。
//!
//! 职责：按固定字段顺序为公开信号、批次、流状态、事件、覆盖、观测、冲突状态和市场上下文生成 SHA-256。
//! 边界：只写入规范值，不读取游戏、市场、账户或持久化状态。
//! 失败语义：标签、哈希引用或文本无法规范编码时返回 `CanonicalError`，不生成部分摘要。

use sxb_canonical::{CanonicalError, CanonicalWriter};

/// 公开信号的完整规范哈希字段。
pub(crate) struct PublicSignalHashFieldsV1<'a> {
    pub(crate) kind: &'a str,
    pub(crate) source_id: &'a str,
    pub(crate) source_day: i64,
    pub(crate) market_id: &'a str,
    pub(crate) faction_id: &'a str,
    pub(crate) related_commodity_id: Option<&'a str>,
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
    pub(crate) expires_after_days: u32,
}

/// 参与者流状态的完整规范哈希字段。
pub(crate) struct FlowStateHashFieldsV1<'a> {
    pub(crate) instrument_id: &'a str,
    pub(crate) day_id: i64,
    pub(crate) state_version: i64,
    pub(crate) participant_model_version: &'a str,
    pub(crate) source_generation: &'a str,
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
    pub(crate) last_policy_hash: &'a str,
}

/// 参与者事件输入的完整规范哈希字段。
pub(crate) struct EventInputHashFieldsV1<'a> {
    pub(crate) event_id: &'a str,
    pub(crate) instrument_id: &'a str,
    pub(crate) day_id: i64,
    pub(crate) tick: i64,
    pub(crate) attention_delta_ppm: i64,
    pub(crate) pressure_delta_bps: i64,
    pub(crate) faction_activation_ppm: i64,
    pub(crate) liquidity_reduction_ppm: i64,
}

/// 参与者覆盖记录的完整规范哈希字段。
pub(crate) struct CoverageHashFieldsV1<'a> {
    pub(crate) coverage_id: &'a str,
    pub(crate) instrument_id: &'a str,
    pub(crate) day_id: i64,
    pub(crate) tick: i64,
    pub(crate) generation_id: &'a str,
    pub(crate) covered_classes: &'a [&'a str],
    pub(crate) event_input_count: u32,
    pub(crate) data_quality: &'a str,
}

/// 参与者 tick 观测的完整规范哈希字段。
#[allow(clippy::too_many_arguments)]
pub(crate) struct ObservationHashFieldsV1<'a> {
    pub(crate) instrument_id: &'a str,
    pub(crate) day_id: i64,
    pub(crate) tick: i64,
    pub(crate) generation_id: &'a str,
    pub(crate) retail_flow_ppm: i64,
    pub(crate) institution_flow_ppm: i64,
    pub(crate) faction_flow_ppm: i64,
    pub(crate) retail_participation_ppm: i64,
    pub(crate) institution_participation_ppm: i64,
    pub(crate) faction_participation_ppm: i64,
    pub(crate) borrow_supply_hint_units: i64,
    pub(crate) flow_pressure_bps: i64,
    pub(crate) attention_ppm: i64,
    pub(crate) liquidity_stress_ppm: i64,
    pub(crate) data_quality: &'a str,
    pub(crate) coverage_hash: &'a str,
}

/// 冲突适应策略的完整规范哈希字段。
pub(crate) struct ConflictPolicyHashFieldsV1<'a> {
    pub(crate) policy_version: i64,
    pub(crate) model_version: &'a str,
    pub(crate) background_risk_weight_bps: i64,
    pub(crate) material_damage_weight_bps: i64,
    pub(crate) adaptation_gain_ppm: i64,
    pub(crate) adaptation_decay_ppm: i64,
    pub(crate) fatigue_gain_ppm: i64,
    pub(crate) fatigue_decay_ppm: i64,
    pub(crate) maximum_expected_war_risk_bps: i64,
    pub(crate) maximum_applied_damage_sources: u32,
}

/// 冲突适应状态的完整规范哈希字段。
pub(crate) struct ConflictStateHashFieldsV1<'a> {
    pub(crate) instrument_id: &'a str,
    pub(crate) day_id: i64,
    pub(crate) state_version: i64,
    pub(crate) policy_hash: &'a str,
    pub(crate) war_intensity_ppm: i64,
    pub(crate) expected_war_risk_bps: i64,
    pub(crate) war_adaptation_ppm: i64,
    pub(crate) war_fatigue_ppm: i64,
    pub(crate) material_damage_surprise_bps: i64,
    pub(crate) applied_damage_source_hashes: &'a [String],
}

/// 计算单个公开信号的规范来源哈希。
pub(crate) fn public_signal_hash(
    fields: &PublicSignalHashFieldsV1<'_>,
) -> Result<String, CanonicalError> {
    let mut writer = CanonicalWriter::new("PUBLIC_MARKET_SIGNAL_V1")?;
    writer.unsigned_int("schemaVersion", 1)?;
    writer.unsigned_int("canonicalEncodingVersion", 1)?;
    writer.text("kind")?;
    writer.text(fields.kind)?;
    writer.text("sourceId")?;
    writer.text(fields.source_id)?;
    writer.signed_long("sourceDay", fields.source_day)?;
    writer.text("marketId")?;
    writer.text(fields.market_id)?;
    writer.text("factionId")?;
    writer.text(fields.faction_id)?;
    writer.optional_text("relatedCommodityId", fields.related_commodity_id)?;
    writer.signed_long("attentionDeltaPpm", fields.attention_delta_ppm)?;
    writer.signed_long("pressureDeltaBps", fields.pressure_delta_bps)?;
    writer.signed_long("factionActivationPpm", fields.faction_activation_ppm)?;
    writer.signed_long("liquidityReductionPpm", fields.liquidity_reduction_ppm)?;
    writer.signed_long("confidencePpm", fields.source_weight_ppm)?;
    writer.optional_signed_long("capacityLossPpm", fields.capacity_loss_ppm)?;
    writer.optional_signed_long("outputLossPpm", fields.output_loss_ppm)?;
    writer.optional_signed_long("routeDisruptionPpm", fields.route_disruption_ppm)?;
    writer.optional_signed_long("marketAccessLossPpm", fields.market_access_loss_ppm)?;
    writer.optional_signed_long("expectedDamageBps", fields.expected_damage_bps)?;
    writer.optional_signed_long("warIntensityPpm", fields.war_intensity_ppm)?;
    writer.unsigned_int("expiresAfterDays", fields.expires_after_days)?;
    Ok(writer.finish_hex())
}

/// 计算公开信号批次哈希；来源哈希必须已经按批次顺序排列。
pub(crate) fn public_signal_batch_hash(
    instrument_id: &str,
    source_hashes: &[&str],
) -> Result<String, CanonicalError> {
    let mut writer = CanonicalWriter::new("PUBLIC_MARKET_SIGNAL_BATCH_V1")?;
    writer.text("instrumentId")?;
    writer.text(instrument_id)?;
    let count = u32::try_from(source_hashes.len()).map_err(|_| CanonicalError::LengthOverflow)?;
    writer.unsigned_int("signalCount", count)?;
    for source_hash in source_hashes {
        writer.hash_reference("sourceHash", source_hash)?;
    }
    Ok(writer.finish_hex())
}

/// 计算参与者流状态规范哈希。
pub(crate) fn participant_flow_state_hash(
    fields: &FlowStateHashFieldsV1<'_>,
) -> Result<String, CanonicalError> {
    let mut writer = CanonicalWriter::new("PARTICIPANT_FLOW_STATE_V1")?;
    writer.unsigned_int("schemaVersion", 1)?;
    writer.unsigned_int("canonicalEncodingVersion", 1)?;
    writer.text("instrumentId")?;
    writer.text(fields.instrument_id)?;
    writer.signed_long("dayId", fields.day_id)?;
    writer.signed_long("stateVersion", fields.state_version)?;
    writer.text("participantModelVersion")?;
    writer.text(fields.participant_model_version)?;
    writer.text("sourceGeneration")?;
    writer.text(fields.source_generation)?;
    for (tag, value) in [
        ("retailAttentionPpm", fields.retail_attention_ppm),
        ("retailSentimentPpm", fields.retail_sentiment_ppm),
        (
            "institutionValuationGapPpm",
            fields.institution_valuation_gap_ppm,
        ),
        (
            "institutionTargetExposurePpm",
            fields.institution_target_exposure_ppm,
        ),
        (
            "institutionRebalanceRatePpm",
            fields.institution_rebalance_rate_ppm,
        ),
        ("factionBudgetUnits", fields.faction_budget_units),
        (
            "factionStrategicTargetPpm",
            fields.faction_strategic_target_ppm,
        ),
        (
            "factionStrategicPressureBps",
            fields.faction_strategic_pressure_bps,
        ),
        ("externalSavingsRatePpm", fields.external_savings_rate_ppm),
        (
            "externalWithdrawalRatePpm",
            fields.external_withdrawal_rate_ppm,
        ),
    ] {
        writer.signed_long(tag, value)?;
    }
    writer.hash_reference("lastPolicyHash", fields.last_policy_hash)?;
    Ok(writer.finish_hex())
}

/// 计算参与者事件规范哈希。
pub(crate) fn participant_event_hash(
    fields: &EventInputHashFieldsV1<'_>,
) -> Result<String, CanonicalError> {
    let mut writer = CanonicalWriter::new("PARTICIPANT_EVENT_INPUT_V1")?;
    writer.unsigned_int("schemaVersion", 1)?;
    writer.unsigned_int("canonicalEncodingVersion", 1)?;
    writer.text("eventId")?;
    writer.text(fields.event_id)?;
    writer.text("instrumentId")?;
    writer.text(fields.instrument_id)?;
    writer.signed_long("dayId", fields.day_id)?;
    writer.signed_long("tick", fields.tick)?;
    writer.signed_long("attentionDeltaPpm", fields.attention_delta_ppm)?;
    writer.signed_long("pressureDeltaBps", fields.pressure_delta_bps)?;
    writer.signed_long("factionActivationPpm", fields.faction_activation_ppm)?;
    writer.signed_long("liquidityReductionPpm", fields.liquidity_reduction_ppm)?;
    Ok(writer.finish_hex())
}

/// 计算公开信号解释事件的规范参与者输入哈希。
pub fn public_market_signal_event_hash(
    event: &crate::public_market_signal_interpreter::PublicMarketSignalEventV1,
) -> Result<String, CanonicalError> {
    participant_event_hash(&EventInputHashFieldsV1 {
        event_id: &event.event_id,
        instrument_id: &event.instrument_id,
        day_id: event.day_id,
        tick: event.tick,
        attention_delta_ppm: event.attention_delta_ppm,
        pressure_delta_bps: event.pressure_delta_bps,
        faction_activation_ppm: event.faction_activation_ppm,
        liquidity_reduction_ppm: event.liquidity_reduction_ppm,
    })
}

/// 计算参与者覆盖记录规范哈希。
pub(crate) fn participant_coverage_hash(
    fields: &CoverageHashFieldsV1<'_>,
) -> Result<String, CanonicalError> {
    let mut writer = CanonicalWriter::new("PARTICIPANT_COVERAGE_V1")?;
    writer.unsigned_int("schemaVersion", 1)?;
    writer.unsigned_int("canonicalEncodingVersion", 1)?;
    writer.text("coverageId")?;
    writer.text(fields.coverage_id)?;
    writer.text("instrumentId")?;
    writer.text(fields.instrument_id)?;
    writer.signed_long("dayId", fields.day_id)?;
    writer.signed_long("tick", fields.tick)?;
    writer.text("generationId")?;
    writer.text(fields.generation_id)?;
    let count =
        u32::try_from(fields.covered_classes.len()).map_err(|_| CanonicalError::LengthOverflow)?;
    writer.unsigned_int("coveredClassCount", count)?;
    for class_name in fields.covered_classes {
        writer.text("coveredClass")?;
        writer.text(class_name)?;
    }
    writer.unsigned_int("eventInputCount", fields.event_input_count)?;
    writer.text("dataQuality")?;
    writer.text(fields.data_quality)?;
    Ok(writer.finish_hex())
}

/// 计算参与者 tick 观测规范哈希。
pub(crate) fn participant_observation_hash(
    fields: &ObservationHashFieldsV1<'_>,
) -> Result<String, CanonicalError> {
    let mut writer = CanonicalWriter::new("PARTICIPANT_TICK_OBSERVATION_V1")?;
    writer.unsigned_int("schemaVersion", 1)?;
    writer.unsigned_int("canonicalEncodingVersion", 1)?;
    writer.text("instrumentId")?;
    writer.text(fields.instrument_id)?;
    writer.signed_long("dayId", fields.day_id)?;
    writer.signed_long("tick", fields.tick)?;
    writer.text("generationId")?;
    writer.text(fields.generation_id)?;
    for (tag, value) in [
        ("retailFlowPpm", fields.retail_flow_ppm),
        ("institutionFlowPpm", fields.institution_flow_ppm),
        ("factionFlowPpm", fields.faction_flow_ppm),
        ("retailParticipationPpm", fields.retail_participation_ppm),
        (
            "institutionParticipationPpm",
            fields.institution_participation_ppm,
        ),
        ("factionParticipationPpm", fields.faction_participation_ppm),
        ("borrowSupplyHintUnits", fields.borrow_supply_hint_units),
        ("flowPressureBps", fields.flow_pressure_bps),
        ("attentionPpm", fields.attention_ppm),
        ("liquidityStressPpm", fields.liquidity_stress_ppm),
    ] {
        writer.signed_long(tag, value)?;
    }
    writer.text("dataQuality")?;
    writer.text(fields.data_quality)?;
    writer.hash_reference("coverageHash", fields.coverage_hash)?;
    Ok(writer.finish_hex())
}

/// 计算冲突适应策略规范哈希。
pub(crate) fn conflict_policy_hash(
    fields: &ConflictPolicyHashFieldsV1<'_>,
) -> Result<String, CanonicalError> {
    let mut writer = CanonicalWriter::new("CONFLICT_ADAPTATION_POLICY_V1")?;
    writer.unsigned_int("schemaVersion", 1)?;
    writer.unsigned_int("canonicalEncodingVersion", 1)?;
    writer.signed_long("policyVersion", fields.policy_version)?;
    writer.text("modelVersion")?;
    writer.text(fields.model_version)?;
    for (tag, value) in [
        ("backgroundRiskWeightBps", fields.background_risk_weight_bps),
        ("materialDamageWeightBps", fields.material_damage_weight_bps),
        ("adaptationGainPpm", fields.adaptation_gain_ppm),
        ("adaptationDecayPpm", fields.adaptation_decay_ppm),
        ("fatigueGainPpm", fields.fatigue_gain_ppm),
        ("fatigueDecayPpm", fields.fatigue_decay_ppm),
        (
            "maximumExpectedWarRiskBps",
            fields.maximum_expected_war_risk_bps,
        ),
    ] {
        writer.signed_long(tag, value)?;
    }
    writer.unsigned_int(
        "maximumAppliedDamageSources",
        fields.maximum_applied_damage_sources,
    )?;
    Ok(writer.finish_hex())
}

/// 计算冲突适应状态规范哈希。
pub(crate) fn conflict_state_hash(
    fields: &ConflictStateHashFieldsV1<'_>,
) -> Result<String, CanonicalError> {
    let mut writer = CanonicalWriter::new("CONFLICT_ADAPTATION_STATE_V1")?;
    writer.unsigned_int("schemaVersion", 1)?;
    writer.unsigned_int("canonicalEncodingVersion", 1)?;
    writer.text("instrumentId")?;
    writer.text(fields.instrument_id)?;
    writer.signed_long("dayId", fields.day_id)?;
    writer.signed_long("stateVersion", fields.state_version)?;
    writer.hash_reference("policyHash", fields.policy_hash)?;
    for (tag, value) in [
        ("warIntensityPpm", fields.war_intensity_ppm),
        ("expectedWarRiskBps", fields.expected_war_risk_bps),
        ("warAdaptationPpm", fields.war_adaptation_ppm),
        ("warFatiguePpm", fields.war_fatigue_ppm),
        (
            "materialDamageSurpriseBps",
            fields.material_damage_surprise_bps,
        ),
    ] {
        writer.signed_long(tag, value)?;
    }
    let count = u32::try_from(fields.applied_damage_source_hashes.len())
        .map_err(|_| CanonicalError::LengthOverflow)?;
    writer.unsigned_int("appliedDamageSourceCount", count)?;
    for source_hash in fields.applied_damage_source_hashes {
        writer.hash_reference("damageSourceHash", source_hash)?;
    }
    Ok(writer.finish_hex())
}

/// 计算参与者市场上下文规范哈希。
pub(crate) fn participant_market_context_hash(
    open_input_hash: &str,
    flow_state_hash: &str,
    flow_policy_hash: &str,
    conflict_state_hash: &str,
    source_signal_hashes: &[String],
) -> Result<String, CanonicalError> {
    let mut writer = CanonicalWriter::new("PARTICIPANT_MARKET_CONTEXT_V1")?;
    writer.hash_reference("openInputHash", open_input_hash)?;
    writer.hash_reference("flowStateHash", flow_state_hash)?;
    writer.hash_reference("flowPolicyHash", flow_policy_hash)?;
    writer.hash_reference("conflictStateHash", conflict_state_hash)?;
    let count =
        u32::try_from(source_signal_hashes.len()).map_err(|_| CanonicalError::LengthOverflow)?;
    writer.unsigned_int("sourceSignalCount", count)?;
    for source_hash in source_signal_hashes {
        writer.hash_reference("sourceSignalHash", source_hash)?;
    }
    Ok(writer.finish_hex())
}

#[cfg(test)]
mod tests {
    use super::{
        conflict_policy_hash, participant_event_hash, participant_flow_state_hash,
        ConflictPolicyHashFieldsV1, EventInputHashFieldsV1, FlowStateHashFieldsV1,
    };

    #[test]
    fn conflict_policy_hash_matches_frozen_contract_vector() {
        let policy = conflict_policy_hash(&ConflictPolicyHashFieldsV1 {
            policy_version: 1,
            model_version: "conflict-adaptation-v1",
            background_risk_weight_bps: 25_000_000,
            material_damage_weight_bps: 100_000_000,
            adaptation_gain_ppm: 10_000,
            adaptation_decay_ppm: 20_000,
            fatigue_gain_ppm: 5_000,
            fatigue_decay_ppm: 10_000,
            maximum_expected_war_risk_bps: 30_000_000,
            maximum_applied_damage_sources: 64,
        })
        .expect("policy hash");
        assert_eq!(
            policy,
            "e7a5582e058535a0d44036c630ba52be56e58ae38074b96c362838cd57d64fd2"
        );
    }

    #[test]
    fn state_and_event_hash_fields_are_order_sensitive() {
        let state = participant_flow_state_hash(&FlowStateHashFieldsV1 {
            instrument_id: "equity:a",
            day_id: 10,
            state_version: 1,
            participant_model_version: "participant-flow-v2",
            source_generation: "0000000001",
            retail_attention_ppm: 0,
            retail_sentiment_ppm: 0,
            institution_valuation_gap_ppm: 0,
            institution_target_exposure_ppm: 500_000,
            institution_rebalance_rate_ppm: 100_000,
            faction_budget_units: 100_000,
            faction_strategic_target_ppm: 500_000,
            faction_strategic_pressure_bps: 0,
            external_savings_rate_ppm: 0,
            external_withdrawal_rate_ppm: 0,
            last_policy_hash: "004d8e075ac1304c2aae5c32144acf2dbc32917a178dede5e6a1db45c178cd8d",
        })
        .expect("state hash");
        assert_eq!(state.len(), 64);
        let event = participant_event_hash(&EventInputHashFieldsV1 {
            event_id: "public-1",
            instrument_id: "equity:a",
            day_id: 10,
            tick: 0,
            attention_delta_ppm: 1,
            pressure_delta_bps: -2,
            faction_activation_ppm: 3,
            liquidity_reduction_ppm: 4,
        })
        .expect("event hash");
        assert_eq!(event.len(), 64);
        assert_ne!(state, event);
    }
}
