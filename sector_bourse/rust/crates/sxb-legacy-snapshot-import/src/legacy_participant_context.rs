//! 旧市场快照中 `SXB-PMC-1:` 参与者上下文的只读位置包装与兼容导出。
//!
//! 完整的参与者上下文值、规范哈希和载荷编解码由 `sxb-market` 的生产模型持有；本模块只保留
//! 旧快照重建输出所需的来源位置包装，不形成第二套字段或哈希实现。

use serde::Serialize;
use sxb_market::ParticipantMarketContextV1;

pub use sxb_market::{
    decode_participant_market_context_v1 as decode_legacy_participant_market_context,
    ConflictAdaptationStateV1 as LegacyConflictAdaptationStateV1,
    ParticipantDataQualityV1 as LegacyParticipantDataQualityV1,
    ParticipantFlowPolicyV1 as LegacyParticipantFlowPolicyV1,
    ParticipantFlowStateV1 as LegacyParticipantFlowStateV1,
    ParticipantMarketContextErrorV1 as LegacyParticipantContextError,
    ParticipantMarketContextV1 as LegacyParticipantMarketContextV1,
    ParticipantMarketOpenInputV1 as LegacyParticipantOpenInputV1,
    ParticipantPublicSignalKindV1 as LegacyPublicMarketSignalKindV1,
    PublicMarketSignalV1 as LegacyPublicMarketSignalV1,
};

/// 旧参与者上下文在快照中的位置类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyParticipantContextScopeV1 {
    /// v1-v4 fill 快照或 v5 留存窗口中的完整市场状态。
    MarketState,
    /// v5 分区封装的原始初始市场状态。
    SealedInitialMarketState,
}

/// 保留旧载荷与所属市场状态位置的只读记录。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct LegacyMarketParticipantContextV1 {
    scope: LegacyParticipantContextScopeV1,
    instrument_id: String,
    market_state_index: usize,
    context: ParticipantMarketContextV1,
}

impl LegacyMarketParticipantContextV1 {
    /// 构造一条位置绑定的只读参与者上下文。
    #[must_use]
    pub fn new(
        scope: LegacyParticipantContextScopeV1,
        instrument_id: String,
        market_state_index: usize,
        context: ParticipantMarketContextV1,
    ) -> Self {
        Self {
            scope,
            instrument_id,
            market_state_index,
            context,
        }
    }

    /// 返回位置类别。
    #[must_use]
    pub const fn scope(&self) -> LegacyParticipantContextScopeV1 {
        self.scope
    }

    /// 返回所属标的。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回所属市场历史下标；原始初始状态固定为 0。
    #[must_use]
    pub const fn market_state_index(&self) -> usize {
        self.market_state_index
    }

    /// 返回生产参与者上下文。
    #[must_use]
    pub const fn context(&self) -> &ParticipantMarketContextV1 {
        &self.context
    }
}

#[cfg(test)]
pub(crate) fn test_fixture_policy_state(
    instrument_id: &str,
    day_id: u64,
    generation_id: &str,
) -> Result<(LegacyParticipantFlowPolicyV1, LegacyParticipantFlowStateV1), String> {
    let mut policy = LegacyParticipantFlowPolicyV1 {
        schema_version: 1,
        canonical_encoding_version: 1,
        participant_policy_version: 2,
        model_version: "participant-flow-v2".to_owned(),
        retail_sentiment_weight_ppm: 500_000,
        institution_rebalance_weight_ppm: 800_000,
        faction_activation_weight_ppm: 700_000,
        retail_pressure_weight_bps: 5_000,
        institution_pressure_weight_bps: 4_000,
        faction_pressure_weight_bps: 3_000,
        pressure_cap_bps: 100_000,
        base_liquidity_stress_ppm: 50_000,
        retail_stress_weight_ppm: 200_000,
        institution_stress_weight_ppm: 250_000,
        faction_stress_weight_ppm: 150_000,
        stress_cap_ppm: 900_000,
        institution_rebalance_rate_cap_ppm: 100_000,
        faction_budget_cap_units: 10_000,
        external_flow_influence_ppm: 100_000,
        policy_hash: String::new(),
    };
    policy.policy_hash = policy.recompute_hash().map_err(|error| error.to_string())?;
    let mut state = LegacyParticipantFlowStateV1 {
        schema_version: 1,
        canonical_encoding_version: 1,
        instrument_id: instrument_id.to_owned(),
        day_id,
        state_version: 7,
        participant_model_version: policy.model_version.clone(),
        source_generation: generation_id.to_owned(),
        retail_attention_ppm: 600_000,
        retail_sentiment_ppm: 400_000,
        institution_valuation_gap_ppm: -200_000,
        institution_target_exposure_ppm: 800_000,
        institution_rebalance_rate_ppm: 0,
        faction_budget_units: 5_000,
        faction_strategic_target_ppm: 750_000,
        faction_strategic_pressure_bps: 25_000,
        external_savings_rate_ppm: 100_000,
        external_withdrawal_rate_ppm: 50_000,
        last_policy_hash: policy.policy_hash.clone(),
        state_hash: String::new(),
    };
    state.state_hash = state.recompute_hash().map_err(|error| error.to_string())?;
    Ok((policy, state))
}

#[cfg(test)]
pub(crate) fn test_fixture_context_from_open(
    open: sxb_market::ParticipantOpenInput,
    policy: LegacyParticipantFlowPolicyV1,
    state: LegacyParticipantFlowStateV1,
) -> Result<LegacyParticipantMarketContextV1, String> {
    let open =
        LegacyParticipantOpenInputV1::from_current(&open).map_err(|error| error.to_string())?;
    let conflict = LegacyConflictAdaptationStateV1 {
        schema_version: 1,
        canonical_encoding_version: 1,
        instrument_id: state.instrument_id.clone(),
        day_id: state.day_id,
        state_version: 7,
        policy_hash: policy.policy_hash.clone(),
        war_intensity_ppm: 800_000,
        expected_war_risk_bps: 15_000_000,
        war_adaptation_ppm: 10_000,
        war_fatigue_ppm: 5_000,
        material_damage_surprise_bps: 15_014_000,
        applied_damage_source_hashes: Vec::new(),
        state_hash: String::new(),
    };
    LegacyParticipantMarketContextV1::from_parts(open, state, policy, conflict, Vec::new())
        .map_err(|error| error.to_string())
}

#[cfg(test)]
pub(crate) fn test_fixture_context_with_added_signal(
    context: &LegacyParticipantMarketContextV1,
) -> Result<LegacyParticipantMarketContextV1, String> {
    let mut signals = context.source_signals().to_vec();
    signals.push(make_test_signal("signal-c")?);
    LegacyParticipantMarketContextV1::from_parts(
        context.open_input().clone(),
        context.flow_state().clone(),
        context.flow_policy().clone(),
        context.conflict_state().clone(),
        signals,
    )
    .map_err(|error| error.to_string())
}

#[cfg(test)]
fn make_test_signal(source_id: &str) -> Result<LegacyPublicMarketSignalV1, String> {
    let mut signal = LegacyPublicMarketSignalV1 {
        schema_version: 1,
        canonical_encoding_version: 1,
        kind: LegacyPublicMarketSignalKindV1::CommodityDeficit,
        source_id: source_id.to_owned(),
        source_day: 1,
        market_id: "market-fixture".to_owned(),
        faction_id: "faction-fixture".to_owned(),
        related_commodity_id: Some("commodity-fixture".to_owned()),
        attention_delta_ppm: 10_000,
        pressure_delta_bps: -100_000,
        faction_activation_ppm: 100_000,
        liquidity_reduction_ppm: 20_000,
        source_weight_ppm: 500_000,
        capacity_loss_ppm: Some(300_000),
        output_loss_ppm: Some(400_000),
        route_disruption_ppm: Some(100_000),
        market_access_loss_ppm: None,
        expected_damage_bps: Some(5_000_000),
        war_intensity_ppm: Some(600_000),
        expires_after_days: 2,
        source_hash: String::new(),
    };
    signal.source_hash = signal.recompute_hash().map_err(|error| error.to_string())?;
    Ok(signal)
}
