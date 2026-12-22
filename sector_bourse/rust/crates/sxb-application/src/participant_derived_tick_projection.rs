//! 从已提交参与者上下文派生单个模型 tick 的只读投影。
//!
//! 职责：筛选活动公开来源，构造公开信号批次并解释事件，派生 tick 输入身份，复用参与者流引擎计算
//! 单 tick 指标，并返回覆盖、观测和流动性输入的规范哈希及来源计数。
//! 边界：只消费不可变上下文与市场字段；不读取 live handle、游戏 API、账户、订单或持久化状态，
//! 也不把派生结果写回市场。
//! 失败语义：身份关系不闭合时返回 `None`；非法哈希、数量、信号批次、解释、流计算或规范哈希失败
//! 返回稳定错误，不返回部分投影。

use crate::participant_contract_hashes::{
    participant_coverage_hash, participant_observation_hash, public_signal_batch_hash,
    CoverageHashFieldsV1, ObservationHashFieldsV1,
};
use crate::participant_flow_engine::{
    project_participant_flow, ParticipantFlowEventFactV1, ParticipantFlowMetricsV1,
    ParticipantFlowOpenFactV1, ParticipantFlowPolicyFactV1, ParticipantFlowProjectionErrorV1,
    ParticipantFlowProjectionFactV1, ParticipantFlowStateFactV1,
};
use crate::public_market_signal_interpreter::{
    interpret_public_market_signal, PublicMarketSignalBatchInputV1, PublicMarketSignalInputV1,
    PublicMarketSignalInterpreterErrorV1,
};
use sxb_market::{
    DataQuality, ParticipantDataQualityV1, ParticipantFlowPolicyV1, ParticipantFlowStateV1,
    ParticipantLiquidityInput, ParticipantMarketContextV1, ParticipantMarketOpenInputV1,
    PublicMarketSignalV1, MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use sxb_types::{Quantity, RateBps, RatePpm};

const GENESIS_HASH: &str = "0000000000000000000000000000000000000000000000000000000000000000";
const MAX_SIGNAL_EXPIRY_DAYS: i32 = 30;
const CONTEXT_HASH_PREFIX_LENGTH: usize = 24;
const COVERED_CLASSES: [&str; 3] = ["RETAIL", "INSTITUTION", "FACTION_FUND"];

/// 由已解码参与者上下文转换得到的派生 tick 事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantDerivedTickContextFactV1 {
    open: ParticipantMarketOpenInputV1,
    state: ParticipantFlowStateV1,
    policy: ParticipantFlowPolicyV1,
    source_signals: Vec<PublicMarketSignalV1>,
    context_hash: String,
}

impl ParticipantDerivedTickContextFactV1 {
    /// 从单一 Rust 市场上下文投影建立派生事实。
    #[must_use]
    pub fn from_market_context(context: &ParticipantMarketContextV1) -> Self {
        Self {
            open: context.open_input().clone(),
            state: context.flow_state().clone(),
            policy: context.flow_policy().clone(),
            source_signals: context.source_signals().to_vec(),
            context_hash: context.context_hash().to_owned(),
        }
    }
}

/// 一次模型时点投影的闭合结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantDerivedTickProjectionV1 {
    /// 由上下文哈希和 tick 派生的稳定输入身份。
    pub tick_input_id: String,
    /// 本次消费到的活动公开来源数量。
    pub active_source_count: u32,
    /// 是否存在并应用了公开信号事件。
    pub event_applied: bool,
    /// 单 tick 参与者流指标。
    pub flow_metrics: ParticipantFlowMetricsV1,
    /// 覆盖记录规范哈希。
    pub coverage_hash: String,
    /// 单 tick 观测规范哈希。
    pub observation_hash: String,
    /// 下一流动性输入规范哈希。
    pub liquidity_input_hash: String,
}

/// 派生投影的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ParticipantDerivedTickProjectionErrorV1 {
    /// tick 为负数。
    InvalidTick,
    /// 市场基准快照哈希非法或为创世值。
    InvalidMarketBaseSnapshotHash,
    /// 前一流动性快照哈希非法。
    InvalidPreviousLiquiditySnapshotHash,
    /// 上下文哈希非法或为创世值。
    InvalidContextHash,
    /// 合成活动数量越界。
    InvalidSyntheticActivity,
    /// 公开信号字段越界。
    InvalidSignal,
    /// 活动公开来源哈希重复。
    DuplicateSourceSignal,
    /// 公开信号解释失败。
    SignalInterpreter(PublicMarketSignalInterpreterErrorV1),
    /// 参与者流计算失败。
    FlowProjection(ParticipantFlowProjectionErrorV1),
    /// 流动性输入构造失败。
    LiquidityInput,
    /// 覆盖或观测规范哈希计算失败。
    Hash,
    /// 整数转换或运算溢出。
    Overflow,
}

impl ParticipantDerivedTickProjectionErrorV1 {
    /// 返回跨 ABI 的稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidTick => "SXB-PARTICIPANT-DERIVED-TICK",
            Self::InvalidMarketBaseSnapshotHash => "SXB-PARTICIPANT-DERIVED-MARKET-HASH",
            Self::InvalidPreviousLiquiditySnapshotHash => "SXB-PARTICIPANT-DERIVED-SNAPSHOT-HASH",
            Self::InvalidContextHash => "SXB-PARTICIPANT-DERIVED-CONTEXT-HASH",
            Self::InvalidSyntheticActivity => "SXB-PARTICIPANT-DERIVED-ACTIVITY",
            Self::InvalidSignal => "SXB-PARTICIPANT-DERIVED-SIGNAL",
            Self::DuplicateSourceSignal => "SXB-PARTICIPANT-DERIVED-SIGNAL-BATCH",
            Self::SignalInterpreter(error) => error.diagnostic_code(),
            Self::FlowProjection(error) => error.diagnostic_code(),
            Self::LiquidityInput => "SXB-PARTICIPANT-DERIVED-LIQUIDITY",
            Self::Hash => "SXB-PARTICIPANT-DERIVED-HASH",
            Self::Overflow => "SXB-PARTICIPANT-DERIVED-OVERFLOW",
        }
    }
}

/// 从已提交参与者上下文派生一个只读模型 tick 投影。
///
/// 返回值 `Ok(None)` 表示 open/state 或 state/policy 身份不闭合，旧调用方应显示无模型时点数据。
pub fn project_participant_derived_tick(
    context: &ParticipantDerivedTickContextFactV1,
    market_base_snapshot_hash: &str,
    previous_liquidity_snapshot_hash: &str,
    synthetic_activity_units: i64,
    tick: i64,
) -> Result<Option<ParticipantDerivedTickProjectionV1>, ParticipantDerivedTickProjectionErrorV1> {
    if tick < 0 {
        return Err(ParticipantDerivedTickProjectionErrorV1::InvalidTick);
    }
    if context.open.instrument_id != context.state.instrument_id
        || context.open.day_id != context.state.day_id
        || context.open.generation_id != context.state.source_generation
        || context.policy.model_version != context.state.participant_model_version
        || context.policy.policy_hash != context.state.last_policy_hash
    {
        return Ok(None);
    }
    if !is_lower_sha256(market_base_snapshot_hash) || market_base_snapshot_hash == GENESIS_HASH {
        return Err(ParticipantDerivedTickProjectionErrorV1::InvalidMarketBaseSnapshotHash);
    }
    if !is_lower_sha256(previous_liquidity_snapshot_hash) {
        return Err(ParticipantDerivedTickProjectionErrorV1::InvalidPreviousLiquiditySnapshotHash);
    }
    if !is_lower_sha256(&context.context_hash) || context.context_hash == GENESIS_HASH {
        return Err(ParticipantDerivedTickProjectionErrorV1::InvalidContextHash);
    }
    if context.context_hash.len() < CONTEXT_HASH_PREFIX_LENGTH {
        return Err(ParticipantDerivedTickProjectionErrorV1::InvalidContextHash);
    }
    let synthetic_activity = Quantity::from_units(synthetic_activity_units)
        .map_err(|_| ParticipantDerivedTickProjectionErrorV1::InvalidSyntheticActivity)?;
    let day_id = i64::try_from(context.open.day_id)
        .map_err(|_| ParticipantDerivedTickProjectionErrorV1::Overflow)?;
    let tick_u64 =
        u64::try_from(tick).map_err(|_| ParticipantDerivedTickProjectionErrorV1::Overflow)?;

    let mut active_signals = Vec::new();
    for signal in &context.source_signals {
        if signal_active_on(signal, day_id)? {
            active_signals.push(signal);
        }
    }
    active_signals.sort_by(|left, right| left.source_hash.cmp(&right.source_hash));
    if active_signals
        .windows(2)
        .any(|pair| pair[0].source_hash == pair[1].source_hash)
    {
        return Err(ParticipantDerivedTickProjectionErrorV1::DuplicateSourceSignal);
    }
    let active_source_count = u32::try_from(active_signals.len())
        .map_err(|_| ParticipantDerivedTickProjectionErrorV1::Overflow)?;
    let event = if active_signals.is_empty() {
        None
    } else {
        let source_hashes = active_signals
            .iter()
            .map(|signal| signal.source_hash.as_str())
            .collect::<Vec<_>>();
        let batch_hash = public_signal_batch_hash(&context.open.instrument_id, &source_hashes)
            .map_err(|_| ParticipantDerivedTickProjectionErrorV1::Hash)?;
        let mut signals = Vec::with_capacity(active_signals.len());
        for signal in &active_signals {
            signals.push(PublicMarketSignalInputV1 {
                source_day: i64::try_from(signal.source_day)
                    .map_err(|_| ParticipantDerivedTickProjectionErrorV1::Overflow)?,
                expires_after_days: i64::from(signal.expires_after_days),
                attention_delta_ppm: signal.attention_delta_ppm,
                pressure_delta_bps: signal.pressure_delta_bps,
                faction_activation_ppm: signal.faction_activation_ppm,
                liquidity_reduction_ppm: signal.liquidity_reduction_ppm,
                source_weight_ppm: signal.source_weight_ppm,
            });
        }
        let batch = PublicMarketSignalBatchInputV1 {
            instrument_id: context.open.instrument_id.clone(),
            batch_hash,
            signals,
        };
        interpret_public_market_signal(&context.open.instrument_id, day_id, tick, &batch)
            .map_err(ParticipantDerivedTickProjectionErrorV1::SignalInterpreter)?
    };
    let event_applied = event.is_some();

    let flow_fact = ParticipantFlowProjectionFactV1 {
        open: ParticipantFlowOpenFactV1 {
            input_hash: context.open.input_hash.clone(),
            instrument_id: context.open.instrument_id.clone(),
            day_id,
            retail_participation_ppm: context.open.retail_participation_ppm,
            institution_participation_ppm: context.open.institution_participation_ppm,
            faction_participation_ppm: context.open.faction_participation_ppm,
        },
        state: ParticipantFlowStateFactV1 {
            retail_attention_ppm: context.state.retail_attention_ppm,
            retail_sentiment_ppm: context.state.retail_sentiment_ppm,
            institution_valuation_gap_ppm: context.state.institution_valuation_gap_ppm,
            institution_target_exposure_ppm: context.state.institution_target_exposure_ppm,
            institution_rebalance_rate_ppm: context.state.institution_rebalance_rate_ppm,
            faction_budget_units: context.state.faction_budget_units,
            faction_strategic_target_ppm: context.state.faction_strategic_target_ppm,
            faction_strategic_pressure_bps: context.state.faction_strategic_pressure_bps,
        },
        policy: ParticipantFlowPolicyFactV1 {
            policy_hash: context.policy.policy_hash.clone(),
            retail_sentiment_weight_ppm: context.policy.retail_sentiment_weight_ppm,
            institution_rebalance_weight_ppm: context.policy.institution_rebalance_weight_ppm,
            faction_activation_weight_ppm: context.policy.faction_activation_weight_ppm,
            retail_pressure_weight_bps: context.policy.retail_pressure_weight_bps,
            institution_pressure_weight_bps: context.policy.institution_pressure_weight_bps,
            faction_pressure_weight_bps: context.policy.faction_pressure_weight_bps,
            pressure_cap_bps: context.policy.pressure_cap_bps,
            base_liquidity_stress_ppm: context.policy.base_liquidity_stress_ppm,
            retail_stress_weight_ppm: context.policy.retail_stress_weight_ppm,
            institution_stress_weight_ppm: context.policy.institution_stress_weight_ppm,
            faction_stress_weight_ppm: context.policy.faction_stress_weight_ppm,
            stress_cap_ppm: context.policy.stress_cap_ppm,
            institution_rebalance_rate_cap_ppm: context.policy.institution_rebalance_rate_cap_ppm,
            faction_budget_cap_units: context.policy.faction_budget_cap_units,
        },
        event: event.as_ref().map(|value| ParticipantFlowEventFactV1 {
            attention_delta_ppm: value.attention_delta_ppm,
            pressure_delta_bps: value.pressure_delta_bps,
            faction_activation_ppm: value.faction_activation_ppm,
        }),
        tick,
        synthetic_activity_units: synthetic_activity.units(),
    };
    let flow_metrics = project_participant_flow(&flow_fact)
        .map_err(ParticipantDerivedTickProjectionErrorV1::FlowProjection)?;

    let tick_input_id = format!(
        "derived-{}-{}",
        &context.context_hash[..CONTEXT_HASH_PREFIX_LENGTH],
        tick
    );
    let data_quality_name = context.open.data_quality.persisted_name();
    let event_input_count = u32::try_from(flow_metrics.event_input_count)
        .map_err(|_| ParticipantDerivedTickProjectionErrorV1::Overflow)?;
    let coverage_hash = participant_coverage_hash(&CoverageHashFieldsV1 {
        coverage_id: &flow_metrics.coverage_id,
        instrument_id: &context.open.instrument_id,
        day_id,
        tick,
        generation_id: &context.open.generation_id,
        covered_classes: &COVERED_CLASSES,
        event_input_count,
        data_quality: data_quality_name,
    })
    .map_err(|_| ParticipantDerivedTickProjectionErrorV1::Hash)?;
    let observation_hash = participant_observation_hash(&ObservationHashFieldsV1 {
        instrument_id: &context.open.instrument_id,
        day_id,
        tick,
        generation_id: &context.open.generation_id,
        retail_flow_ppm: flow_metrics.retail_flow_ppm,
        institution_flow_ppm: flow_metrics.institution_flow_ppm,
        faction_flow_ppm: flow_metrics.faction_flow_ppm,
        retail_participation_ppm: flow_metrics.retail_participation_ppm,
        institution_participation_ppm: flow_metrics.institution_participation_ppm,
        faction_participation_ppm: flow_metrics.faction_participation_ppm,
        borrow_supply_hint_units: context.open.borrow_supply_hint_units,
        flow_pressure_bps: flow_metrics.flow_pressure_bps,
        attention_ppm: flow_metrics.attention_ppm,
        liquidity_stress_ppm: flow_metrics.liquidity_stress_ppm,
        data_quality: data_quality_name,
        coverage_hash: &coverage_hash,
    })
    .map_err(|_| ParticipantDerivedTickProjectionErrorV1::Hash)?;

    let liquidity_input = ParticipantLiquidityInput::new(
        MARKET_SCHEMA_VERSION,
        tick_input_id.clone(),
        context.open.input_id.clone(),
        context.open.input_hash.clone(),
        context.open.instrument_id.clone(),
        context.open.day_id,
        tick_u64,
        context.open.generation_id.clone(),
        context.open.seed,
        context.open.config_hash.clone(),
        context.policy.participant_policy_version,
        context.open.instrument_state_version,
        context.state.state_hash.clone(),
        market_base_snapshot_hash.to_owned(),
        previous_liquidity_snapshot_hash.to_owned(),
        context.context_hash.clone(),
        MARKET_CANONICAL_ENCODING_VERSION,
        RatePpm::from_ppm(flow_metrics.retail_flow_ppm)
            .map_err(|_| ParticipantDerivedTickProjectionErrorV1::LiquidityInput)?,
        RatePpm::from_ppm(flow_metrics.institution_flow_ppm)
            .map_err(|_| ParticipantDerivedTickProjectionErrorV1::LiquidityInput)?,
        RatePpm::from_ppm(flow_metrics.faction_flow_ppm)
            .map_err(|_| ParticipantDerivedTickProjectionErrorV1::LiquidityInput)?,
        RatePpm::from_unit_interval(flow_metrics.retail_participation_ppm)
            .map_err(|_| ParticipantDerivedTickProjectionErrorV1::LiquidityInput)?,
        RatePpm::from_unit_interval(flow_metrics.institution_participation_ppm)
            .map_err(|_| ParticipantDerivedTickProjectionErrorV1::LiquidityInput)?,
        RatePpm::from_unit_interval(flow_metrics.faction_participation_ppm)
            .map_err(|_| ParticipantDerivedTickProjectionErrorV1::LiquidityInput)?,
        Quantity::from_units(context.open.borrow_supply_hint_units)
            .map_err(|_| ParticipantDerivedTickProjectionErrorV1::LiquidityInput)?,
        RateBps::from_minor_units(flow_metrics.flow_pressure_bps)
            .map_err(|_| ParticipantDerivedTickProjectionErrorV1::LiquidityInput)?,
        RatePpm::from_unit_interval(flow_metrics.attention_ppm)
            .map_err(|_| ParticipantDerivedTickProjectionErrorV1::LiquidityInput)?,
        RatePpm::from_unit_interval(flow_metrics.liquidity_stress_ppm)
            .map_err(|_| ParticipantDerivedTickProjectionErrorV1::LiquidityInput)?,
        to_data_quality(context.open.data_quality),
    )
    .map_err(|_| ParticipantDerivedTickProjectionErrorV1::LiquidityInput)?;

    Ok(Some(ParticipantDerivedTickProjectionV1 {
        tick_input_id,
        active_source_count,
        event_applied,
        flow_metrics,
        coverage_hash,
        observation_hash,
        liquidity_input_hash: liquidity_input.input_hash().to_owned(),
    }))
}

fn signal_active_on(
    signal: &PublicMarketSignalV1,
    game_day: i64,
) -> Result<bool, ParticipantDerivedTickProjectionErrorV1> {
    if !(0..=MAX_SIGNAL_EXPIRY_DAYS).contains(&signal.expires_after_days) {
        return Err(ParticipantDerivedTickProjectionErrorV1::InvalidSignal);
    }
    let source_day = i64::try_from(signal.source_day)
        .map_err(|_| ParticipantDerivedTickProjectionErrorV1::Overflow)?;
    if game_day < source_day {
        return Ok(false);
    }
    let elapsed = game_day
        .checked_sub(source_day)
        .ok_or(ParticipantDerivedTickProjectionErrorV1::Overflow)?;
    Ok(elapsed <= i64::from(signal.expires_after_days))
}

fn is_lower_sha256(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn to_data_quality(value: ParticipantDataQualityV1) -> DataQuality {
    match value {
        ParticipantDataQualityV1::Valid => DataQuality::Valid,
        ParticipantDataQualityV1::Degraded => DataQuality::Degraded,
        ParticipantDataQualityV1::Invalid => DataQuality::Invalid,
    }
}

#[cfg(test)]
mod tests {
    use super::{
        project_participant_derived_tick, ParticipantDerivedTickContextFactV1,
        ParticipantDerivedTickProjectionErrorV1,
    };
    use crate::participant_flow_engine::ParticipantFlowProjectionErrorV1;
    use sxb_market::{
        ParticipantDataQualityV1, ParticipantFlowPolicyV1, ParticipantFlowStateV1,
        ParticipantMarketOpenInputV1, ParticipantPublicSignalKindV1, PublicMarketSignalV1,
    };

    const POLICY_HASH: &str = "004d8e075ac1304c2aae5c32144acf2dbc32917a178dede5e6a1db45c178cd8d";
    const STATE_HASH: &str = "1c98328dada6045f310be1d45770859c3fa1e5c93b69183a14c8ec8b1215dcbb";
    const OPEN_HASH: &str = "61be5f4873d7b5185854d4e8e17f21477cb6221a15ff2253dcc8fe0d3b23ef74";
    const SIGNAL_HASH: &str = "006253c44706067db72476e576e9b1767d6b69b1bb39918c80f7c1e574b678b2";
    const CONTEXT_HASH: &str = "02bc6258c32abd9d53451f5bba59137715d58e5f60f132fb73f49c0abf09f783";
    const MARKET_BASE_HASH: &str =
        "5555555555555555555555555555555555555555555555555555555555555555";
    const PREVIOUS_SNAPSHOT_HASH: &str =
        "6666666666666666666666666666666666666666666666666666666666666666";

    #[test]
    fn fixed_vector_matches_every_frozen_java_field() {
        let context = fixed_context();
        let first = project_participant_derived_tick(
            &context,
            MARKET_BASE_HASH,
            PREVIOUS_SNAPSHOT_HASH,
            1_000_000,
            2,
        )
        .expect("projection")
        .expect("available context");
        let second = project_participant_derived_tick(
            &context,
            MARKET_BASE_HASH,
            PREVIOUS_SNAPSHOT_HASH,
            1_000_000,
            2,
        )
        .expect("repeat projection")
        .expect("available context");

        assert_eq!(first, second);
        assert_eq!(first.tick_input_id, "derived-02bc6258c32abd9d53451f5b-2");
        assert_eq!(first.active_source_count, 1);
        assert!(first.event_applied);
        assert_eq!(first.flow_metrics.retail_flow_ppm, -55_068);
        assert_eq!(first.flow_metrics.institution_flow_ppm, -14_272);
        assert_eq!(first.flow_metrics.faction_flow_ppm, 0);
        assert_eq!(first.flow_metrics.retail_participation_ppm, 297_247);
        assert_eq!(first.flow_metrics.institution_participation_ppm, 399_287);
        assert_eq!(first.flow_metrics.faction_participation_ppm, 100_000);
        assert_eq!(first.flow_metrics.flow_pressure_bps, -100_000);
        assert_eq!(first.flow_metrics.attention_ppm, 160_395);
        assert_eq!(first.flow_metrics.liquidity_stress_ppm, 80_582);
        assert_eq!(first.flow_metrics.coverage_id, "coverage-61be5f4873d7-2");
        assert_eq!(first.flow_metrics.event_input_count, 1);
        assert_eq!(
            first.coverage_hash,
            "01bec2549d753c1ced89b97dd8bd58160bb5e15c0a11adcd2c83aa902e02035e"
        );
        assert_eq!(
            first.observation_hash,
            "f5f7d8a298a38d5e5ab251a31ba0ad4f39c67168f3b098d3eac5b25a70dd17da"
        );
        assert_eq!(
            first.liquidity_input_hash,
            "019ef2cd072e0d4ca876a001e95677511d4444e344acfc5162094726cf723e11"
        );
    }

    #[test]
    fn inactive_sources_project_without_event_and_repeat_deterministically() {
        let mut context = fixed_context();
        for signal in &mut context.source_signals {
            signal.source_day = 100;
        }
        let first = project_participant_derived_tick(
            &context,
            MARKET_BASE_HASH,
            PREVIOUS_SNAPSHOT_HASH,
            1_000_000,
            2,
        )
        .expect("projection")
        .expect("available context");
        let second = project_participant_derived_tick(
            &context,
            MARKET_BASE_HASH,
            PREVIOUS_SNAPSHOT_HASH,
            1_000_000,
            2,
        )
        .expect("repeat projection")
        .expect("available context");

        assert_eq!(first, second);
        assert_eq!(first.active_source_count, 0);
        assert!(!first.event_applied);
        assert_eq!(first.flow_metrics.event_input_count, 0);
        assert_eq!(first.flow_metrics.coverage_id, "coverage-61be5f4873d7-2");
    }

    #[test]
    fn identity_and_policy_mismatches_return_unavailable() {
        let mut open_mismatch = fixed_context();
        open_mismatch.open.instrument_id = "equity:b".to_owned();
        assert_eq!(
            project_participant_derived_tick(
                &open_mismatch,
                MARKET_BASE_HASH,
                PREVIOUS_SNAPSHOT_HASH,
                1_000_000,
                2,
            ),
            Ok(None)
        );

        let mut policy_mismatch = fixed_context();
        policy_mismatch.state.participant_model_version = "other-model".to_owned();
        assert_eq!(
            project_participant_derived_tick(
                &policy_mismatch,
                MARKET_BASE_HASH,
                PREVIOUS_SNAPSHOT_HASH,
                1_000_000,
                2,
            ),
            Ok(None)
        );
    }

    #[test]
    fn malformed_inputs_fail_closed() {
        let context = fixed_context();
        assert_eq!(
            project_participant_derived_tick(&context, "bad", PREVIOUS_SNAPSHOT_HASH, 1_000_000, 2,),
            Err(ParticipantDerivedTickProjectionErrorV1::InvalidMarketBaseSnapshotHash)
        );
        assert_eq!(
            project_participant_derived_tick(
                &context,
                MARKET_BASE_HASH,
                PREVIOUS_SNAPSHOT_HASH,
                1_000_000,
                -1,
            ),
            Err(ParticipantDerivedTickProjectionErrorV1::InvalidTick)
        );
        assert_eq!(
            project_participant_derived_tick(
                &context,
                MARKET_BASE_HASH,
                PREVIOUS_SNAPSHOT_HASH,
                -1,
                2,
            ),
            Err(ParticipantDerivedTickProjectionErrorV1::InvalidSyntheticActivity)
        );

        let mut duplicate = fixed_context();
        let repeated = duplicate.source_signals[0].clone();
        duplicate.source_signals.push(repeated);
        assert_eq!(
            project_participant_derived_tick(
                &duplicate,
                MARKET_BASE_HASH,
                PREVIOUS_SNAPSHOT_HASH,
                1_000_000,
                2,
            ),
            Err(ParticipantDerivedTickProjectionErrorV1::DuplicateSourceSignal)
        );
    }

    #[test]
    fn arithmetic_overflow_stays_explicit() {
        let mut context = fixed_context();
        context.state.institution_target_exposure_ppm = i64::MAX;
        context.state.institution_valuation_gap_ppm = i64::MAX;
        let failure = project_participant_derived_tick(
            &context,
            MARKET_BASE_HASH,
            PREVIOUS_SNAPSHOT_HASH,
            1_000_000,
            2,
        )
        .expect_err("overflow");
        assert_eq!(
            failure,
            ParticipantDerivedTickProjectionErrorV1::FlowProjection(
                ParticipantFlowProjectionErrorV1::Overflow
            )
        );
        assert_eq!(failure.diagnostic_code(), "SXB-PARTICIPANT-FLOW-OVERFLOW");
    }

    fn fixed_context() -> ParticipantDerivedTickContextFactV1 {
        ParticipantDerivedTickContextFactV1 {
            open: ParticipantMarketOpenInputV1 {
                schema_version: 1,
                input_id: "test-open".to_owned(),
                instrument_id: "equity:a".to_owned(),
                instrument_spec_hash: "a".repeat(64),
                day_id: 10,
                generation_id: "0000000001".to_owned(),
                seed: 42,
                config_hash: POLICY_HASH.to_owned(),
                participant_policy_version: 2,
                instrument_state_version: 1,
                participant_state_hash: STATE_HASH.to_owned(),
                previous_day_summary_hash: None,
                market_open_base_snapshot_hash: "b".repeat(64),
                canonical_encoding_version: 1,
                retail_activity_delta_ppm: 0,
                institution_activity_delta_ppm: 0,
                faction_activity_delta_ppm: 0,
                retail_participation_ppm: 300_000,
                institution_participation_ppm: 400_000,
                faction_participation_ppm: 100_000,
                external_flow_pressure_bps: 0,
                attention_ppm: 0,
                liquidity_stress_ppm: 0,
                borrow_supply_hint_units: 100_000,
                data_quality: ParticipantDataQualityV1::Valid,
                input_hash: OPEN_HASH.to_owned(),
            },
            state: ParticipantFlowStateV1 {
                schema_version: 1,
                canonical_encoding_version: 1,
                instrument_id: "equity:a".to_owned(),
                day_id: 10,
                state_version: 1,
                participant_model_version: "participant-flow-v2".to_owned(),
                source_generation: "0000000001".to_owned(),
                retail_attention_ppm: 0,
                retail_sentiment_ppm: -20_000,
                institution_valuation_gap_ppm: 0,
                institution_target_exposure_ppm: 500_000,
                institution_rebalance_rate_ppm: 100_000,
                faction_budget_units: 100_000,
                faction_strategic_target_ppm: 500_000,
                faction_strategic_pressure_bps: 0,
                external_savings_rate_ppm: 0,
                external_withdrawal_rate_ppm: 0,
                last_policy_hash: POLICY_HASH.to_owned(),
                state_hash: STATE_HASH.to_owned(),
            },
            policy: default_policy(),
            source_signals: vec![PublicMarketSignalV1 {
                schema_version: 1,
                canonical_encoding_version: 1,
                kind: ParticipantPublicSignalKindV1::IndustryDisruption,
                source_id: "readable-source".to_owned(),
                source_day: 10,
                market_id: "market-a".to_owned(),
                faction_id: "hegemony".to_owned(),
                related_commodity_id: Some("vanilla:ore".to_owned()),
                attention_delta_ppm: 200_000,
                pressure_delta_bps: -2_000_000,
                faction_activation_ppm: 250_000,
                liquidity_reduction_ppm: 50_000,
                source_weight_ppm: 800_000,
                capacity_loss_ppm: None,
                output_loss_ppm: None,
                route_disruption_ppm: None,
                market_access_loss_ppm: None,
                expected_damage_bps: None,
                war_intensity_ppm: None,
                expires_after_days: 7,
                source_hash: SIGNAL_HASH.to_owned(),
            }],
            context_hash: CONTEXT_HASH.to_owned(),
        }
    }

    fn default_policy() -> ParticipantFlowPolicyV1 {
        ParticipantFlowPolicyV1 {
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
            policy_hash: POLICY_HASH.to_owned(),
        }
    }
}
