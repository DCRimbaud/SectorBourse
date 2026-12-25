//! 参与者市场日初 bootstrap 的单入口编排。
//!
//! 职责：校验公开信号批次与前日上下文，选择当日信号，解释事件，读取默认策略，规划日初状态与开盘输入，
//! 计算单 tick 流投影与冲突状态，并生成闭合上下文及全部规范哈希。
//! 边界：只消费显式不可变事实，不读取游戏 API、市场报价、账户、订单或持久化状态。
//! 失败语义：任一输入身份、顺序、范围、哈希或子算法失败都返回稳定诊断且不发布部分结果。

use crate::conflict_adaptation::{
    advance_conflict_adaptation, default_conflict_adaptation_policy,
    initialize_conflict_adaptation, ConflictAdaptationErrorV1, ConflictAdaptationProjectionV1,
    ConflictAdaptationStateFactV1, ConflictPublicSignalFactV1,
};
use crate::participant_contract_hashes::{
    conflict_state_hash as compute_conflict_state_hash, participant_coverage_hash,
    participant_event_hash, participant_flow_state_hash, participant_market_context_hash,
    participant_observation_hash, public_signal_batch_hash, public_signal_hash,
    ConflictStateHashFieldsV1, CoverageHashFieldsV1, EventInputHashFieldsV1, FlowStateHashFieldsV1,
    ObservationHashFieldsV1, PublicSignalHashFieldsV1,
};
use crate::participant_flow_engine::{
    project_participant_flow, ParticipantFlowEventFactV1, ParticipantFlowMetricsV1,
    ParticipantFlowOpenFactV1, ParticipantFlowPolicyFactV1, ParticipantFlowProjectionErrorV1,
    ParticipantFlowProjectionFactV1, ParticipantFlowStateFactV1,
};
use crate::participant_flow_policy::{
    default_participant_flow_policy, ParticipantFlowPolicyErrorV1,
    ParticipantFlowPolicyProjectionV1,
};
use crate::participant_market_day_plan::{
    prepare_participant_market_day_plan, ParticipantMarketDayPlanErrorV1,
    ParticipantMarketDayPlanFactV1, ParticipantMarketDayPlanProjectionV1,
    ParticipantMarketEventFactV1, ParticipantPreviousFlowStateFactV1,
    ParticipantPreviousMarketContextFactV1,
};
use crate::participant_signal_selection::{
    select_participant_market_signals, ParticipantSignalPayloadFactV1,
    ParticipantSignalSelectionErrorV1, ParticipantSignalSelectionFactV1,
};
use crate::public_market_signal_interpreter::{
    interpret_public_market_signal, PublicMarketSignalBatchInputV1, PublicMarketSignalEventV1,
    PublicMarketSignalInputV1, PublicMarketSignalInterpreterErrorV1,
};
use crate::public_market_signal_sources::PublicMarketSignalKindV1;
use std::collections::{BTreeMap, BTreeSet};
use sxb_market::{
    ConflictAdaptationStateV1, DataQuality as MarketDataQuality, ParticipantFlowPolicyV1,
    ParticipantFlowStateV1, ParticipantLiquidityInput as MarketParticipantLiquidityInput,
    ParticipantMarketContextV1, ParticipantMarketOpenInputV1,
    ParticipantOpenInput as MarketParticipantOpenInput, ParticipantPublicSignalKindV1,
    PublicMarketSignalV1,
};
use sxb_types::{
    Quantity, RateBps, RatePpm, RATE_BPS_MAX_MINOR_UNITS, RATE_BPS_MIN_MINOR_UNITS, RATE_PPM_MAX,
    RATE_PPM_MIN, RATE_PPM_UNIT_DENOMINATOR,
};

const MAX_SIGNAL_EXPIRY_DAYS: i64 = 30;
const COVERED_CLASSES: [&str; 3] = ["RETAIL", "INSTITUTION", "FACTION_FUND"];
const MARKET_CONDITION_SOURCE_PREFIX: &str = "sxb.condition.";
const MARKET_CONDITION_RECOVERY_SUFFIX: &str = ".recovery";
const RECOVERY_SIGNAL_EXPIRES_AFTER_DAYS: i32 = 5;

/// 单个公开市场信号的完整不可变事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantPublicSignalFactV1 {
    /// 信号类别。
    pub kind: PublicMarketSignalKindV1,
    /// 稳定来源身份。
    pub source_id: String,
    /// 来源首次可观察游戏日。
    pub source_day: i64,
    /// 影响市场。
    pub market_id: String,
    /// 市场所属势力。
    pub faction_id: String,
    /// 可选相关商品。
    pub related_commodity_id: Option<String>,
    /// 注意力增量 ppm。
    pub attention_delta_ppm: i64,
    /// 方向压力增量原始单位。
    pub pressure_delta_bps: i64,
    /// 派系激活比例。
    pub faction_activation_ppm: i64,
    /// 流动性削减比例。
    pub liquidity_reduction_ppm: i64,
    /// 来源贡献权重。
    pub source_weight_ppm: i64,
    /// 可选产能损失。
    pub capacity_loss_ppm: Option<i64>,
    /// 可选产出损失。
    pub output_loss_ppm: Option<i64>,
    /// 可选航线中断。
    pub route_disruption_ppm: Option<i64>,
    /// 可选市场准入损失。
    pub market_access_loss_ppm: Option<i64>,
    /// 可选预期直接损伤。
    pub expected_damage_bps: Option<i64>,
    /// 可选战争强度。
    pub war_intensity_ppm: Option<i64>,
    /// 有效天数。
    pub expires_after_days: i32,
    /// 规范来源哈希。
    pub source_hash: String,
}

/// 同一标的的公开信号批次事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantPublicSignalBatchFactV1 {
    /// 共同标的身份。
    pub instrument_id: String,
    /// 规范批次哈希。
    pub batch_hash: String,
    /// 按来源哈希升序排列的非空信号列表。
    pub signals: Vec<ParticipantPublicSignalFactV1>,
}

/// 前日冲突适应状态及其规范哈希。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantConflictStateSnapshotV1 {
    /// 冲突适应状态原始事实。
    pub fact: ConflictAdaptationStateFactV1,
    /// 规范状态哈希。
    pub state_hash: String,
}

/// 前日市场参与者上下文中编排所需的不可变字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantMarketBootstrapPreviousContextFactV1 {
    /// 前日开盘输入中的标的身份。
    pub open_instrument_id: String,
    /// 前日游戏日。
    pub open_day_id: i64,
    /// 前日开盘输入中的生成号。
    pub generation_id: String,
    /// 前日标的参与状态版本。
    pub instrument_state_version: i64,
    /// 前日上下文哈希。
    pub context_hash: String,
    /// 前日流状态中参与日初递推的字段。
    pub flow_state: ParticipantPreviousFlowStateFactV1,
    /// 前日冲突适应状态。
    pub conflict_state: ParticipantConflictStateSnapshotV1,
    /// 前日保留的公开信号来源。
    pub source_signals: Vec<ParticipantPublicSignalFactV1>,
}

/// 参与者市场日初 bootstrap 的完整请求事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantMarketBootstrapFactV1 {
    /// 十位数字生成号。
    pub generation_id: String,
    /// 当前标的身份。
    pub instrument_id: String,
    /// 当前游戏日。
    pub day_id: i64,
    /// 确定性种子。
    pub seed: i64,
    /// 公司总股本或合成基础数量。
    pub shares_outstanding_units: i64,
    /// 当日基础活动数量。
    pub synthetic_activity_units: i64,
    /// 公司或工具证据哈希。
    pub instrument_spec_hash: String,
    /// 市场开盘基准哈希。
    pub market_open_base_hash: String,
    /// 可选前日摘要哈希。
    pub previous_day_summary_hash: Option<String>,
    /// 上一真实快照或创世哨兵。
    pub previous_liquidity_snapshot_hash: String,
    /// 可选当前公开信号批次。
    pub signal_batch: Option<ParticipantPublicSignalBatchFactV1>,
    /// 可选前日参与者上下文。
    pub previous_context: Option<ParticipantMarketBootstrapPreviousContextFactV1>,
}

/// 参与者市场日初 bootstrap 的完整闭合投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantMarketBootstrapProjectionV1 {
    /// 当前默认参与者流策略。
    pub flow_policy: ParticipantFlowPolicyProjectionV1,
    /// 日初状态与开盘计划。
    pub plan: ParticipantMarketDayPlanProjectionV1,
    /// 当前公开信号解释出的事件。
    pub event: Option<PublicMarketSignalEventV1>,
    /// 单 tick 参与者流指标。
    pub flow_metrics: ParticipantFlowMetricsV1,
    /// 当前冲突适应状态。
    pub conflict_state: ConflictAdaptationProjectionV1,
    /// 当前上下文保留的公开信号来源。
    pub source_signals: Vec<ParticipantPublicSignalFactV1>,
    /// 新流状态规范哈希。
    pub state_hash: String,
    /// 新开盘输入规范哈希。
    pub open_input_hash: String,
    /// 当日事件输入规范哈希；无事件时为空。
    pub event_input_hash: Option<String>,
    /// 单 tick 覆盖规范哈希。
    pub coverage_hash: String,
    /// 单 tick 观测规范哈希。
    pub observation_hash: String,
    /// 单 tick 流动性输入规范哈希。
    pub liquidity_input_hash: String,
    /// 新冲突状态规范哈希。
    pub conflict_state_hash: String,
    /// 新市场上下文规范哈希。
    pub context_hash: String,
    /// 新市场上下文完整不可变值及规范载荷。
    pub participant_context: ParticipantMarketContextV1,
}

/// bootstrap 编排的稳定错误类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ParticipantMarketBootstrapErrorV1 {
    /// 请求事实字段不合法。
    Request,
    /// 公开信号批次结构或顺序不合法。
    SignalBatch,
    /// 批次标的与请求标的不同。
    SignalInstrument,
    /// 股本或合成活动数量不是正数或无法编码。
    Quantities,
    /// 前日上下文与当前请求不匹配。
    PreviousContext,
    /// 公开信号选择失败。
    SignalSelection(ParticipantSignalSelectionErrorV1),
    /// 选择的信号索引越界。
    SelectionIndex,
    /// 公开信号解释失败。
    SignalInterpreter(PublicMarketSignalInterpreterErrorV1),
    /// 市场日初规划失败。
    DayPlan(ParticipantMarketDayPlanErrorV1),
    /// 流程策略解析失败。
    FlowPolicy(ParticipantFlowPolicyErrorV1),
    /// 开盘输入构造或校验失败。
    OpenInput,
    /// 流请求构造或校验失败。
    FlowRequest,
    /// 参与者流计算失败。
    FlowProjection(ParticipantFlowProjectionErrorV1),
    /// 流动性输入构造或校验失败。
    LiquidityInput,
    /// 冲突适应计算失败。
    Conflict(ConflictAdaptationErrorV1),
    /// 上下文关系校验失败。
    Context,
    /// 规范哈希验证或计算失败。
    Hash,
}

impl ParticipantMarketBootstrapErrorV1 {
    /// 返回跨 ABI 的稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::Request => "SXB-PARTICIPANT-BOOTSTRAP-REQUEST",
            Self::SignalBatch => "SXB-PARTICIPANT-BOOTSTRAP-SIGNAL-BATCH",
            Self::SignalInstrument => "SXB-PARTICIPANT-BOOTSTRAP-SIGNAL-INSTRUMENT",
            Self::Quantities => "SXB-PARTICIPANT-BOOTSTRAP-QUANTITIES",
            Self::PreviousContext => "SXB-PARTICIPANT-BOOTSTRAP-PREVIOUS-CONTEXT",
            Self::SignalSelection(error) => error.diagnostic_code(),
            Self::SelectionIndex => "SXB-PARTICIPANT-BOOTSTRAP-SELECTION",
            Self::SignalInterpreter(error) => error.diagnostic_code(),
            Self::DayPlan(error) => error.diagnostic_code(),
            Self::FlowPolicy(error) => error.diagnostic_code(),
            Self::OpenInput => "SXB-PARTICIPANT-BOOTSTRAP-OPEN-INPUT",
            Self::FlowRequest => "SXB-PARTICIPANT-BOOTSTRAP-FLOW-REQUEST",
            Self::FlowProjection(error) => error.diagnostic_code(),
            Self::LiquidityInput => "SXB-PARTICIPANT-BOOTSTRAP-LIQUIDITY-INPUT",
            Self::Conflict(error) => error.diagnostic_code(),
            Self::Context => "SXB-PARTICIPANT-BOOTSTRAP-CONTEXT",
            Self::Hash => "SXB-PARTICIPANT-BOOTSTRAP-HASH",
        }
    }
}

/// 执行一次完整的参与者市场日初 bootstrap 编排。
pub fn bootstrap_participant_market_day(
    request: &ParticipantMarketBootstrapFactV1,
) -> Result<ParticipantMarketBootstrapProjectionV1, ParticipantMarketBootstrapErrorV1> {
    if let Some(batch) = &request.signal_batch {
        if batch.instrument_id != request.instrument_id {
            return Err(ParticipantMarketBootstrapErrorV1::SignalInstrument);
        }
    }
    if request.shares_outstanding_units <= 0 || request.synthetic_activity_units <= 0 {
        return Err(ParticipantMarketBootstrapErrorV1::Quantities);
    }
    if let Some(previous) = &request.previous_context {
        if previous.open_instrument_id != request.instrument_id
            || request.day_id <= previous.open_day_id
            || previous.generation_id != request.generation_id
        {
            return Err(ParticipantMarketBootstrapErrorV1::PreviousContext);
        }
    }
    validate_nested_inputs(request)?;
    let effective_batch = merge_participant_source_signals(request)?;

    let policy =
        default_participant_flow_policy().map_err(ParticipantMarketBootstrapErrorV1::FlowPolicy)?;
    let source_signals = effective_batch
        .as_ref()
        .map_or(&[][..], |batch| batch.signals.as_slice());
    let previous_signals = request
        .previous_context
        .as_ref()
        .map_or(&[][..], |context| context.source_signals.as_slice());
    let previous_selection = previous_signals
        .iter()
        .map(ParticipantPublicSignalFactV1::selection_fact)
        .collect::<Vec<_>>();
    let source_selection = source_signals
        .iter()
        .map(ParticipantPublicSignalFactV1::selection_fact)
        .collect::<Vec<_>>();
    let selected_indices =
        select_participant_market_signals(request.day_id, &previous_selection, &source_selection)
            .map_err(ParticipantMarketBootstrapErrorV1::SignalSelection)?;
    let mut current_signals = Vec::with_capacity(selected_indices.len());
    for index in selected_indices {
        let signal = source_signals
            .get(index)
            .ok_or(ParticipantMarketBootstrapErrorV1::SelectionIndex)?;
        current_signals.push(signal.clone());
    }

    let event = if current_signals.is_empty() {
        None
    } else {
        let source_hashes = current_signals
            .iter()
            .map(|signal| signal.source_hash.as_str())
            .collect::<Vec<_>>();
        let batch_hash = public_signal_batch_hash(&request.instrument_id, &source_hashes)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)?;
        let batch = PublicMarketSignalBatchInputV1 {
            instrument_id: request.instrument_id.clone(),
            batch_hash,
            signals: current_signals
                .iter()
                .map(ParticipantPublicSignalFactV1::interpreter_input)
                .collect(),
        };
        interpret_public_market_signal(&request.instrument_id, request.day_id, 0, &batch)
            .map_err(ParticipantMarketBootstrapErrorV1::SignalInterpreter)?
    };

    let day_plan_fact = ParticipantMarketDayPlanFactV1 {
        generation_id: request.generation_id.clone(),
        instrument_id: request.instrument_id.clone(),
        day_id: request.day_id,
        shares_outstanding_units: request.shares_outstanding_units,
        previous_day_summary_hash: request.previous_day_summary_hash.clone(),
        previous_context: request
            .previous_context
            .as_ref()
            .map(ParticipantMarketBootstrapPreviousContextFactV1::day_plan_fact),
        event: event.as_ref().map(day_plan_event_fact),
    };
    let plan = prepare_participant_market_day_plan(&day_plan_fact)
        .map_err(ParticipantMarketBootstrapErrorV1::DayPlan)?;

    let state_hash = participant_flow_state_hash(&FlowStateHashFieldsV1 {
        instrument_id: &request.instrument_id,
        day_id: request.day_id,
        state_version: plan.state_version,
        participant_model_version: &policy.model_version,
        source_generation: &request.generation_id,
        retail_attention_ppm: plan.retail_attention_ppm,
        retail_sentiment_ppm: plan.retail_sentiment_ppm,
        institution_valuation_gap_ppm: plan.institution_valuation_gap_ppm,
        institution_target_exposure_ppm: plan.institution_target_exposure_ppm,
        institution_rebalance_rate_ppm: plan.institution_rebalance_rate_ppm,
        faction_budget_units: plan.faction_budget_units,
        faction_strategic_target_ppm: plan.faction_strategic_target_ppm,
        faction_strategic_pressure_bps: plan.faction_strategic_pressure_bps,
        external_savings_rate_ppm: plan.external_savings_rate_ppm,
        external_withdrawal_rate_ppm: plan.external_withdrawal_rate_ppm,
        last_policy_hash: &policy.policy_hash,
    })
    .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)?;

    let open_input = build_market_open_input(request, &policy, &plan, &state_hash)?;
    let open_input_hash = open_input.input_hash().to_owned();
    validate_flow_request(request)?;
    let demand = synthetic_activity_quantity(request.synthetic_activity_units)?;
    let flow_fact = ParticipantFlowProjectionFactV1 {
        open: ParticipantFlowOpenFactV1 {
            input_hash: open_input_hash.clone(),
            instrument_id: request.instrument_id.clone(),
            day_id: request.day_id,
            retail_participation_ppm: plan.open_retail_participation_ppm,
            institution_participation_ppm: plan.open_institution_participation_ppm,
            faction_participation_ppm: plan.open_faction_participation_ppm,
        },
        state: ParticipantFlowStateFactV1 {
            retail_attention_ppm: plan.retail_attention_ppm,
            retail_sentiment_ppm: plan.retail_sentiment_ppm,
            institution_valuation_gap_ppm: plan.institution_valuation_gap_ppm,
            institution_target_exposure_ppm: plan.institution_target_exposure_ppm,
            institution_rebalance_rate_ppm: plan.institution_rebalance_rate_ppm,
            faction_budget_units: plan.faction_budget_units,
            faction_strategic_target_ppm: plan.faction_strategic_target_ppm,
            faction_strategic_pressure_bps: plan.faction_strategic_pressure_bps,
        },
        policy: flow_policy_fact(&policy),
        event: event.as_ref().map(flow_event_fact),
        tick: 0,
        synthetic_activity_units: demand.units(),
    };
    let flow_metrics = project_participant_flow(&flow_fact)
        .map_err(ParticipantMarketBootstrapErrorV1::FlowProjection)?;

    let event_input_hash = event.as_ref().map(event_hash).transpose()?;
    let coverage_hash = participant_coverage_hash(&CoverageHashFieldsV1 {
        coverage_id: &flow_metrics.coverage_id,
        instrument_id: &request.instrument_id,
        day_id: request.day_id,
        tick: 0,
        generation_id: &request.generation_id,
        covered_classes: &COVERED_CLASSES,
        event_input_count: u32::try_from(flow_metrics.event_input_count)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)?,
        data_quality: MarketDataQuality::Valid.persisted_name(),
    })
    .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)?;
    let observation_hash = participant_observation_hash(&ObservationHashFieldsV1 {
        instrument_id: &request.instrument_id,
        day_id: request.day_id,
        tick: 0,
        generation_id: &request.generation_id,
        retail_flow_ppm: flow_metrics.retail_flow_ppm,
        institution_flow_ppm: flow_metrics.institution_flow_ppm,
        faction_flow_ppm: flow_metrics.faction_flow_ppm,
        retail_participation_ppm: flow_metrics.retail_participation_ppm,
        institution_participation_ppm: flow_metrics.institution_participation_ppm,
        faction_participation_ppm: flow_metrics.faction_participation_ppm,
        borrow_supply_hint_units: plan.open_borrow_supply_hint_units,
        flow_pressure_bps: flow_metrics.flow_pressure_bps,
        attention_ppm: flow_metrics.attention_ppm,
        liquidity_stress_ppm: flow_metrics.liquidity_stress_ppm,
        data_quality: MarketDataQuality::Valid.persisted_name(),
        coverage_hash: &coverage_hash,
    })
    .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)?;
    let liquidity_input = build_market_liquidity_input(
        request,
        &policy,
        &plan,
        &state_hash,
        &open_input_hash,
        &flow_metrics,
    )?;
    let liquidity_input_hash = liquidity_input.input_hash().to_owned();

    let conflict_policy = default_conflict_adaptation_policy()
        .map_err(ParticipantMarketBootstrapErrorV1::Conflict)?;
    let conflict_policy_fact = conflict_policy.fact();
    let conflict_signals = source_signals
        .iter()
        .map(ParticipantPublicSignalFactV1::conflict_fact)
        .collect::<Vec<_>>();
    let conflict_state = if let Some(previous) = &request.previous_context {
        advance_conflict_adaptation(
            &previous.conflict_state.fact,
            &conflict_policy_fact,
            request.day_id,
            &conflict_signals,
        )
    } else {
        initialize_conflict_adaptation(
            &conflict_policy_fact,
            &request.instrument_id,
            request.day_id,
            &conflict_signals,
        )
    }
    .map_err(ParticipantMarketBootstrapErrorV1::Conflict)?;
    let conflict_state_hash = compute_conflict_state_hash(&ConflictStateHashFieldsV1 {
        instrument_id: &conflict_state.instrument_id,
        day_id: conflict_state.day_id,
        state_version: conflict_state.state_version,
        policy_hash: &conflict_state.policy_hash,
        war_intensity_ppm: conflict_state.war_intensity_ppm,
        expected_war_risk_bps: conflict_state.expected_war_risk_bps,
        war_adaptation_ppm: conflict_state.war_adaptation_ppm,
        war_fatigue_ppm: conflict_state.war_fatigue_ppm,
        material_damage_surprise_bps: conflict_state.material_damage_surprise_bps,
        applied_damage_source_hashes: &conflict_state.applied_damage_source_hashes,
    })
    .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)?;

    validate_context_relations(request, &plan, &conflict_state, &state_hash)?;
    let source_hashes = source_signals
        .iter()
        .map(|signal| signal.source_hash.clone())
        .collect::<Vec<_>>();
    let context_hash = participant_market_context_hash(
        &open_input_hash,
        &state_hash,
        &policy.policy_hash,
        &conflict_state_hash,
        &source_hashes,
    )
    .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)?;
    let participant_context = build_participant_market_context(
        &open_input,
        &policy,
        &plan,
        &state_hash,
        &conflict_state,
        source_signals,
    )?;
    if participant_context.context_hash() != context_hash {
        return Err(ParticipantMarketBootstrapErrorV1::Hash);
    }

    Ok(ParticipantMarketBootstrapProjectionV1 {
        flow_policy: policy,
        plan,
        event,
        flow_metrics,
        conflict_state,
        source_signals: source_signals.to_vec(),
        state_hash,
        open_input_hash,
        event_input_hash,
        coverage_hash,
        observation_hash,
        liquidity_input_hash,
        conflict_state_hash,
        context_hash,
        participant_context,
    })
}

fn merge_participant_source_signals(
    request: &ParticipantMarketBootstrapFactV1,
) -> Result<Option<ParticipantPublicSignalBatchFactV1>, ParticipantMarketBootstrapErrorV1> {
    if request.day_id < 0 {
        return Err(ParticipantMarketBootstrapErrorV1::Request);
    }
    let mut previous_by_source = BTreeMap::new();
    if let Some(previous_context) = &request.previous_context {
        for signal in &previous_context.source_signals {
            if active_on_day(signal, request.day_id)? {
                previous_by_source.insert(signal.source_id.clone(), signal.clone());
            }
        }
    }
    let mut current_by_source = BTreeMap::new();
    if let Some(batch) = &request.signal_batch {
        for signal in &batch.signals {
            if active_on_day(signal, request.day_id)? {
                current_by_source.insert(signal.source_id.clone(), signal.clone());
            }
        }
    }
    let mut current_condition_sources = BTreeSet::new();
    for source_id in current_by_source.keys() {
        if is_market_condition_source(source_id) && !is_market_condition_recovery(source_id) {
            current_condition_sources.insert(source_id.clone());
        }
    }
    let mut merged = BTreeMap::new();
    for (source_id, signal) in &previous_by_source {
        if is_market_condition_source(source_id) {
            if is_market_condition_recovery(source_id) {
                if !current_condition_sources.contains(base_market_condition_source(source_id)) {
                    merged.insert(source_id.clone(), signal.clone());
                }
            } else if current_condition_sources.contains(source_id) {
                merged.insert(source_id.clone(), signal.clone());
            }
        } else {
            merged.insert(source_id.clone(), signal.clone());
        }
    }
    for (source_id, signal) in current_by_source {
        merged.insert(source_id, signal);
    }
    for (source_id, previous) in &previous_by_source {
        if is_market_condition_source(source_id)
            && !is_market_condition_recovery(source_id)
            && !current_condition_sources.contains(source_id)
        {
            let recovery_source = recovery_source_id(source_id);
            if let std::collections::btree_map::Entry::Vacant(entry) = merged.entry(recovery_source)
            {
                entry.insert(recovery_signal(previous, request.day_id)?);
            }
        }
    }
    if merged.is_empty() {
        return Ok(None);
    }
    let mut signals = merged.into_values().collect::<Vec<_>>();
    signals.sort_by(|left, right| left.source_hash.cmp(&right.source_hash));
    if signals
        .windows(2)
        .any(|pair| pair[0].source_hash == pair[1].source_hash)
    {
        return Err(ParticipantMarketBootstrapErrorV1::SignalBatch);
    }
    let source_hashes = signals
        .iter()
        .map(|signal| signal.source_hash.as_str())
        .collect::<Vec<_>>();
    let batch_hash = public_signal_batch_hash(&request.instrument_id, &source_hashes)
        .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)?;
    Ok(Some(ParticipantPublicSignalBatchFactV1 {
        instrument_id: request.instrument_id.clone(),
        batch_hash,
        signals,
    }))
}

fn active_on_day(
    signal: &ParticipantPublicSignalFactV1,
    day_id: i64,
) -> Result<bool, ParticipantMarketBootstrapErrorV1> {
    if day_id < 0 || signal.source_day < 0 || signal.expires_after_days < 0 {
        return Err(ParticipantMarketBootstrapErrorV1::SignalBatch);
    }
    if day_id < signal.source_day {
        return Ok(false);
    }
    let elapsed = day_id
        .checked_sub(signal.source_day)
        .ok_or(ParticipantMarketBootstrapErrorV1::SignalBatch)?;
    Ok(elapsed <= i64::from(signal.expires_after_days))
}

fn is_market_condition_source(source_id: &str) -> bool {
    source_id.starts_with(MARKET_CONDITION_SOURCE_PREFIX)
}

fn is_market_condition_recovery(source_id: &str) -> bool {
    source_id.ends_with(MARKET_CONDITION_RECOVERY_SUFFIX)
}

fn base_market_condition_source(source_id: &str) -> &str {
    source_id
        .strip_suffix(MARKET_CONDITION_RECOVERY_SUFFIX)
        .unwrap_or(source_id)
}

fn recovery_source_id(source_id: &str) -> String {
    format!("{source_id}{MARKET_CONDITION_RECOVERY_SUFFIX}")
}

fn recovery_signal(
    previous: &ParticipantPublicSignalFactV1,
    day_id: i64,
) -> Result<ParticipantPublicSignalFactV1, ParticipantMarketBootstrapErrorV1> {
    let source_id = recovery_source_id(&previous.source_id);
    if !valid_stable_id(&source_id) {
        return Err(ParticipantMarketBootstrapErrorV1::SignalBatch);
    }
    let pressure_delta_bps = previous
        .pressure_delta_bps
        .checked_neg()
        .ok_or(ParticipantMarketBootstrapErrorV1::SignalBatch)?
        .clamp(-RATE_BPS_MAX_MINOR_UNITS, RATE_BPS_MAX_MINOR_UNITS);
    let mut signal = ParticipantPublicSignalFactV1 {
        kind: PublicMarketSignalKindV1::MarketRecovery,
        source_id,
        source_day: day_id,
        market_id: previous.market_id.clone(),
        faction_id: previous.faction_id.clone(),
        related_commodity_id: previous.related_commodity_id.clone(),
        attention_delta_ppm: previous.attention_delta_ppm,
        pressure_delta_bps,
        faction_activation_ppm: 0,
        liquidity_reduction_ppm: 0,
        source_weight_ppm: previous.source_weight_ppm,
        capacity_loss_ppm: None,
        output_loss_ppm: None,
        route_disruption_ppm: None,
        market_access_loss_ppm: None,
        expected_damage_bps: None,
        war_intensity_ppm: None,
        expires_after_days: RECOVERY_SIGNAL_EXPIRES_AFTER_DAYS,
        source_hash: String::new(),
    };
    signal.source_hash = public_signal_hash(&signal_hash_fields(&signal))
        .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)?;
    Ok(signal)
}

fn build_participant_market_context(
    open_input: &MarketParticipantOpenInput,
    policy: &ParticipantFlowPolicyProjectionV1,
    plan: &ParticipantMarketDayPlanProjectionV1,
    state_hash: &str,
    conflict_state: &ConflictAdaptationProjectionV1,
    source_signals: &[ParticipantPublicSignalFactV1],
) -> Result<ParticipantMarketContextV1, ParticipantMarketBootstrapErrorV1> {
    let open_input = ParticipantMarketOpenInputV1::from_current(open_input)
        .map_err(|_| ParticipantMarketBootstrapErrorV1::Context)?;
    let flow_policy = ParticipantFlowPolicyV1 {
        schema_version: policy.schema_version,
        canonical_encoding_version: policy.canonical_encoding_version,
        participant_policy_version: u64::try_from(policy.participant_policy_version)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::Context)?,
        model_version: policy.model_version.clone(),
        retail_sentiment_weight_ppm: policy.retail_sentiment_weight_ppm,
        institution_rebalance_weight_ppm: policy.institution_rebalance_weight_ppm,
        faction_activation_weight_ppm: policy.faction_activation_weight_ppm,
        retail_pressure_weight_bps: policy.retail_pressure_weight_bps,
        institution_pressure_weight_bps: policy.institution_pressure_weight_bps,
        faction_pressure_weight_bps: policy.faction_pressure_weight_bps,
        pressure_cap_bps: policy.pressure_cap_bps,
        base_liquidity_stress_ppm: policy.base_liquidity_stress_ppm,
        retail_stress_weight_ppm: policy.retail_stress_weight_ppm,
        institution_stress_weight_ppm: policy.institution_stress_weight_ppm,
        faction_stress_weight_ppm: policy.faction_stress_weight_ppm,
        stress_cap_ppm: policy.stress_cap_ppm,
        institution_rebalance_rate_cap_ppm: policy.institution_rebalance_rate_cap_ppm,
        faction_budget_cap_units: policy.faction_budget_cap_units,
        external_flow_influence_ppm: policy.external_flow_influence_ppm,
        policy_hash: policy.policy_hash.clone(),
    };
    let flow_state = ParticipantFlowStateV1 {
        schema_version: 1,
        canonical_encoding_version: 1,
        instrument_id: open_input.instrument_id.clone(),
        day_id: open_input.day_id,
        state_version: u64::try_from(plan.state_version)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::Context)?,
        participant_model_version: policy.model_version.clone(),
        source_generation: open_input.generation_id.clone(),
        retail_attention_ppm: plan.retail_attention_ppm,
        retail_sentiment_ppm: plan.retail_sentiment_ppm,
        institution_valuation_gap_ppm: plan.institution_valuation_gap_ppm,
        institution_target_exposure_ppm: plan.institution_target_exposure_ppm,
        institution_rebalance_rate_ppm: plan.institution_rebalance_rate_ppm,
        faction_budget_units: plan.faction_budget_units,
        faction_strategic_target_ppm: plan.faction_strategic_target_ppm,
        faction_strategic_pressure_bps: plan.faction_strategic_pressure_bps,
        external_savings_rate_ppm: plan.external_savings_rate_ppm,
        external_withdrawal_rate_ppm: plan.external_withdrawal_rate_ppm,
        last_policy_hash: policy.policy_hash.clone(),
        state_hash: state_hash.to_owned(),
    };
    let conflict_state = ConflictAdaptationStateV1 {
        schema_version: 1,
        canonical_encoding_version: 1,
        instrument_id: conflict_state.instrument_id.clone(),
        day_id: u64::try_from(conflict_state.day_id)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::Context)?,
        state_version: u64::try_from(conflict_state.state_version)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::Context)?,
        policy_hash: conflict_state.policy_hash.clone(),
        war_intensity_ppm: conflict_state.war_intensity_ppm,
        expected_war_risk_bps: conflict_state.expected_war_risk_bps,
        war_adaptation_ppm: conflict_state.war_adaptation_ppm,
        war_fatigue_ppm: conflict_state.war_fatigue_ppm,
        material_damage_surprise_bps: conflict_state.material_damage_surprise_bps,
        applied_damage_source_hashes: conflict_state.applied_damage_source_hashes.clone(),
        state_hash: String::new(),
    };
    let source_signals = source_signals
        .iter()
        .map(|signal| {
            let kind = ParticipantPublicSignalKindV1::from_persisted_name(signal.kind.as_str())
                .ok_or(ParticipantMarketBootstrapErrorV1::Context)?;
            let source_day = u64::try_from(signal.source_day)
                .map_err(|_| ParticipantMarketBootstrapErrorV1::Context)?;
            Ok(PublicMarketSignalV1 {
                schema_version: 1,
                canonical_encoding_version: 1,
                kind,
                source_id: signal.source_id.clone(),
                source_day,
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
                source_hash: String::new(),
            })
        })
        .collect::<Result<Vec<_>, ParticipantMarketBootstrapErrorV1>>()?;
    ParticipantMarketContextV1::from_parts(
        open_input,
        flow_state,
        flow_policy,
        conflict_state,
        source_signals,
    )
    .map_err(|_| ParticipantMarketBootstrapErrorV1::Context)
}

fn validate_nested_inputs(
    request: &ParticipantMarketBootstrapFactV1,
) -> Result<(), ParticipantMarketBootstrapErrorV1> {
    if let Some(batch) = &request.signal_batch {
        if !valid_instrument_id(&batch.instrument_id) || batch.signals.is_empty() {
            return Err(ParticipantMarketBootstrapErrorV1::SignalBatch);
        }
        let source_hashes = validate_signal_sequence(
            &batch.signals,
            ParticipantMarketBootstrapErrorV1::SignalBatch,
        )?;
        let references = source_hashes.iter().map(String::as_str).collect::<Vec<_>>();
        let computed = public_signal_batch_hash(&batch.instrument_id, &references)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)?;
        if computed != batch.batch_hash {
            return Err(ParticipantMarketBootstrapErrorV1::Hash);
        }
    }
    if let Some(previous) = &request.previous_context {
        if !valid_instrument_id(&previous.open_instrument_id)
            || !valid_generation_id(&previous.generation_id)
            || !valid_hash_ref(&previous.context_hash)
            || previous.open_day_id < 0
            || previous.instrument_state_version < 0
            || previous.conflict_state.fact.instrument_id != previous.open_instrument_id
            || previous.conflict_state.fact.day_id != previous.open_day_id
        {
            return Err(ParticipantMarketBootstrapErrorV1::PreviousContext);
        }
        validate_signal_sequence(
            &previous.source_signals,
            ParticipantMarketBootstrapErrorV1::PreviousContext,
        )?;
        validate_conflict_state_hash(&previous.conflict_state)?;
    }
    Ok(())
}

fn validate_signal_sequence(
    signals: &[ParticipantPublicSignalFactV1],
    invalid_error: ParticipantMarketBootstrapErrorV1,
) -> Result<Vec<String>, ParticipantMarketBootstrapErrorV1> {
    let mut hashes = Vec::with_capacity(signals.len());
    let mut previous: Option<&str> = None;
    for signal in signals {
        validate_public_signal(signal, invalid_error)?;
        if previous.is_some_and(|value| value >= signal.source_hash.as_str()) {
            return Err(invalid_error);
        }
        previous = Some(signal.source_hash.as_str());
        hashes.push(signal.source_hash.clone());
    }
    Ok(hashes)
}

fn validate_public_signal(
    signal: &ParticipantPublicSignalFactV1,
    invalid_error: ParticipantMarketBootstrapErrorV1,
) -> Result<(), ParticipantMarketBootstrapErrorV1> {
    if !valid_stable_id(&signal.source_id)
        || !valid_stable_id(&signal.market_id)
        || !valid_stable_id(&signal.faction_id)
        || signal
            .related_commodity_id
            .as_deref()
            .is_some_and(|value| !valid_stable_id(value))
        || signal.source_day < 0
        || !(0..=MAX_SIGNAL_EXPIRY_DAYS).contains(&i64::from(signal.expires_after_days))
        || !(RATE_PPM_MIN..=RATE_PPM_MAX).contains(&signal.attention_delta_ppm)
        || !(RATE_BPS_MIN_MINOR_UNITS..=RATE_BPS_MAX_MINOR_UNITS)
            .contains(&signal.pressure_delta_bps)
        || !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&signal.faction_activation_ppm)
        || !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&signal.liquidity_reduction_ppm)
        || !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&signal.source_weight_ppm)
        || !optional_in(signal.capacity_loss_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
        || !optional_in(signal.output_loss_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
        || !optional_in(signal.route_disruption_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
        || !optional_in(signal.market_access_loss_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
        || !optional_in(signal.expected_damage_bps, 0, RATE_BPS_MAX_MINOR_UNITS)
        || !optional_in(signal.war_intensity_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
    {
        return Err(invalid_error);
    }
    let computed = public_signal_hash(&signal_hash_fields(signal))
        .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)?;
    if computed != signal.source_hash {
        return Err(ParticipantMarketBootstrapErrorV1::Hash);
    }
    Ok(())
}

fn signal_hash_fields(signal: &ParticipantPublicSignalFactV1) -> PublicSignalHashFieldsV1<'_> {
    PublicSignalHashFieldsV1 {
        kind: signal.kind.as_str(),
        source_id: &signal.source_id,
        source_day: signal.source_day,
        market_id: &signal.market_id,
        faction_id: &signal.faction_id,
        related_commodity_id: signal.related_commodity_id.as_deref(),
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
        expires_after_days: u32::try_from(signal.expires_after_days).unwrap_or(0),
    }
}

fn validate_conflict_state_hash(
    state: &ParticipantConflictStateSnapshotV1,
) -> Result<(), ParticipantMarketBootstrapErrorV1> {
    let computed = compute_conflict_state_hash(&ConflictStateHashFieldsV1 {
        instrument_id: &state.fact.instrument_id,
        day_id: state.fact.day_id,
        state_version: state.fact.state_version,
        policy_hash: &state.fact.policy_hash,
        war_intensity_ppm: state.fact.war_intensity_ppm,
        expected_war_risk_bps: state.fact.expected_war_risk_bps,
        war_adaptation_ppm: state.fact.war_adaptation_ppm,
        war_fatigue_ppm: state.fact.war_fatigue_ppm,
        material_damage_surprise_bps: state.fact.material_damage_surprise_bps,
        applied_damage_source_hashes: &state.fact.applied_damage_source_hashes,
    })
    .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)?;
    if !valid_hash_ref(&state.state_hash) || computed != state.state_hash {
        return Err(ParticipantMarketBootstrapErrorV1::PreviousContext);
    }
    Ok(())
}

fn build_market_open_input(
    request: &ParticipantMarketBootstrapFactV1,
    policy: &ParticipantFlowPolicyProjectionV1,
    plan: &ParticipantMarketDayPlanProjectionV1,
    state_hash: &str,
) -> Result<MarketParticipantOpenInput, ParticipantMarketBootstrapErrorV1> {
    let day_id =
        u64::try_from(request.day_id).map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?;
    let policy_version = u64::try_from(policy.participant_policy_version)
        .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?;
    let instrument_state_version = u64::try_from(plan.instrument_state_version)
        .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?;
    MarketParticipantOpenInput::new(
        1,
        plan.open_input_id.clone(),
        request.instrument_id.clone(),
        request.instrument_spec_hash.clone(),
        day_id,
        request.generation_id.clone(),
        request.seed,
        policy.policy_hash.clone(),
        policy_version,
        instrument_state_version,
        state_hash.to_owned(),
        plan.prior_summary_hash.clone(),
        request.market_open_base_hash.clone(),
        1,
        RatePpm::from_ppm(plan.open_retail_activity_delta_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?,
        RatePpm::from_ppm(plan.open_institution_activity_delta_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?,
        RatePpm::from_ppm(plan.open_faction_activity_delta_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?,
        RatePpm::from_unit_interval(plan.open_retail_participation_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?,
        RatePpm::from_unit_interval(plan.open_institution_participation_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?,
        RatePpm::from_unit_interval(plan.open_faction_participation_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?,
        RateBps::from_minor_units(plan.open_external_flow_pressure_bps)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?,
        RatePpm::from_unit_interval(plan.open_attention_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?,
        RatePpm::from_unit_interval(plan.open_liquidity_stress_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?,
        Quantity::from_units(plan.open_borrow_supply_hint_units)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)?,
        MarketDataQuality::Valid,
    )
    .map_err(|_| ParticipantMarketBootstrapErrorV1::OpenInput)
}

fn validate_flow_request(
    request: &ParticipantMarketBootstrapFactV1,
) -> Result<(), ParticipantMarketBootstrapErrorV1> {
    if !valid_hash_ref(&request.previous_liquidity_snapshot_hash)
        || !valid_hash_ref(&request.market_open_base_hash)
        || is_genesis_hash(&request.market_open_base_hash)
    {
        return Err(ParticipantMarketBootstrapErrorV1::FlowRequest);
    }
    Ok(())
}

fn synthetic_activity_quantity(units: i64) -> Result<Quantity, ParticipantMarketBootstrapErrorV1> {
    Quantity::from_units(units).map_err(|_| ParticipantMarketBootstrapErrorV1::FlowRequest)
}

#[allow(clippy::too_many_arguments)]
fn build_market_liquidity_input(
    request: &ParticipantMarketBootstrapFactV1,
    policy: &ParticipantFlowPolicyProjectionV1,
    plan: &ParticipantMarketDayPlanProjectionV1,
    state_hash: &str,
    open_input_hash: &str,
    metrics: &ParticipantFlowMetricsV1,
) -> Result<MarketParticipantLiquidityInput, ParticipantMarketBootstrapErrorV1> {
    let day_id = u64::try_from(request.day_id)
        .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?;
    let policy_version = u64::try_from(policy.participant_policy_version)
        .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?;
    let instrument_state_version = u64::try_from(plan.instrument_state_version)
        .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?;
    MarketParticipantLiquidityInput::new(
        1,
        plan.tick_input_id.clone(),
        plan.open_input_id.clone(),
        open_input_hash.to_owned(),
        request.instrument_id.clone(),
        day_id,
        0,
        request.generation_id.clone(),
        request.seed,
        policy.policy_hash.clone(),
        policy_version,
        instrument_state_version,
        state_hash.to_owned(),
        request.market_open_base_hash.clone(),
        request.previous_liquidity_snapshot_hash.clone(),
        request.market_open_base_hash.clone(),
        1,
        RatePpm::from_ppm(metrics.retail_flow_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?,
        RatePpm::from_ppm(metrics.institution_flow_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?,
        RatePpm::from_ppm(metrics.faction_flow_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?,
        RatePpm::from_unit_interval(metrics.retail_participation_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?,
        RatePpm::from_unit_interval(metrics.institution_participation_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?,
        RatePpm::from_unit_interval(metrics.faction_participation_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?,
        Quantity::from_units(plan.open_borrow_supply_hint_units)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?,
        RateBps::from_minor_units(metrics.flow_pressure_bps)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?,
        RatePpm::from_unit_interval(metrics.attention_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?,
        RatePpm::from_unit_interval(metrics.liquidity_stress_ppm)
            .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)?,
        MarketDataQuality::Valid,
    )
    .map_err(|_| ParticipantMarketBootstrapErrorV1::LiquidityInput)
}

fn event_hash(
    event: &PublicMarketSignalEventV1,
) -> Result<String, ParticipantMarketBootstrapErrorV1> {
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
    .map_err(|_| ParticipantMarketBootstrapErrorV1::Hash)
}

fn validate_context_relations(
    request: &ParticipantMarketBootstrapFactV1,
    plan: &ParticipantMarketDayPlanProjectionV1,
    conflict: &ConflictAdaptationProjectionV1,
    state_hash: &str,
) -> Result<(), ParticipantMarketBootstrapErrorV1> {
    if conflict.instrument_id != request.instrument_id
        || conflict.day_id != request.day_id
        || plan.state_version <= 0
        || plan.instrument_state_version <= 0
        || state_hash.len() != 64
    {
        return Err(ParticipantMarketBootstrapErrorV1::Context);
    }
    Ok(())
}

fn flow_policy_fact(policy: &ParticipantFlowPolicyProjectionV1) -> ParticipantFlowPolicyFactV1 {
    ParticipantFlowPolicyFactV1 {
        policy_hash: policy.policy_hash.clone(),
        retail_sentiment_weight_ppm: policy.retail_sentiment_weight_ppm,
        institution_rebalance_weight_ppm: policy.institution_rebalance_weight_ppm,
        faction_activation_weight_ppm: policy.faction_activation_weight_ppm,
        retail_pressure_weight_bps: policy.retail_pressure_weight_bps,
        institution_pressure_weight_bps: policy.institution_pressure_weight_bps,
        faction_pressure_weight_bps: policy.faction_pressure_weight_bps,
        pressure_cap_bps: policy.pressure_cap_bps,
        base_liquidity_stress_ppm: policy.base_liquidity_stress_ppm,
        retail_stress_weight_ppm: policy.retail_stress_weight_ppm,
        institution_stress_weight_ppm: policy.institution_stress_weight_ppm,
        faction_stress_weight_ppm: policy.faction_stress_weight_ppm,
        stress_cap_ppm: policy.stress_cap_ppm,
        institution_rebalance_rate_cap_ppm: policy.institution_rebalance_rate_cap_ppm,
        faction_budget_cap_units: policy.faction_budget_cap_units,
    }
}

fn flow_event_fact(event: &PublicMarketSignalEventV1) -> ParticipantFlowEventFactV1 {
    ParticipantFlowEventFactV1 {
        attention_delta_ppm: event.attention_delta_ppm,
        pressure_delta_bps: event.pressure_delta_bps,
        faction_activation_ppm: event.faction_activation_ppm,
    }
}

fn day_plan_event_fact(event: &PublicMarketSignalEventV1) -> ParticipantMarketEventFactV1 {
    ParticipantMarketEventFactV1 {
        attention_delta_ppm: event.attention_delta_ppm,
        pressure_delta_bps: event.pressure_delta_bps,
        faction_activation_ppm: event.faction_activation_ppm,
        liquidity_reduction_ppm: event.liquidity_reduction_ppm,
    }
}

impl ParticipantMarketBootstrapPreviousContextFactV1 {
    fn day_plan_fact(&self) -> ParticipantPreviousMarketContextFactV1 {
        ParticipantPreviousMarketContextFactV1 {
            open_day_id: self.open_day_id,
            instrument_state_version: self.instrument_state_version,
            context_hash: self.context_hash.clone(),
            state: self.flow_state,
        }
    }
}

impl ParticipantPublicSignalFactV1 {
    fn selection_fact(&self) -> ParticipantSignalSelectionFactV1 {
        ParticipantSignalSelectionFactV1 {
            source_id: self.source_id.clone(),
            source_day: self.source_day,
            payload: ParticipantSignalPayloadFactV1 {
                kind: self.kind.as_str().to_owned(),
                market_id: self.market_id.clone(),
                faction_id: self.faction_id.clone(),
                related_commodity_id: self.related_commodity_id.clone(),
                attention_delta_ppm: self.attention_delta_ppm,
                pressure_delta_bps: self.pressure_delta_bps,
                faction_activation_ppm: self.faction_activation_ppm,
                liquidity_reduction_ppm: self.liquidity_reduction_ppm,
                source_weight_ppm: self.source_weight_ppm,
                expires_after_days: i64::from(self.expires_after_days),
                capacity_loss_ppm: self.capacity_loss_ppm,
                output_loss_ppm: self.output_loss_ppm,
                route_disruption_ppm: self.route_disruption_ppm,
                market_access_loss_ppm: self.market_access_loss_ppm,
                expected_damage_bps: self.expected_damage_bps,
                war_intensity_ppm: self.war_intensity_ppm,
            },
        }
    }

    fn interpreter_input(&self) -> PublicMarketSignalInputV1 {
        PublicMarketSignalInputV1 {
            source_day: self.source_day,
            expires_after_days: i64::from(self.expires_after_days),
            attention_delta_ppm: self.attention_delta_ppm,
            pressure_delta_bps: self.pressure_delta_bps,
            faction_activation_ppm: self.faction_activation_ppm,
            liquidity_reduction_ppm: self.liquidity_reduction_ppm,
            source_weight_ppm: self.source_weight_ppm,
        }
    }

    fn conflict_fact(&self) -> ConflictPublicSignalFactV1 {
        ConflictPublicSignalFactV1 {
            recovery: self.kind == PublicMarketSignalKindV1::MarketRecovery,
            source_id: self.source_id.clone(),
            source_day: self.source_day,
            expires_after_days: i64::from(self.expires_after_days),
            pressure_delta_bps: self.pressure_delta_bps,
            source_weight_ppm: self.source_weight_ppm,
            capacity_loss_ppm: self.capacity_loss_ppm,
            output_loss_ppm: self.output_loss_ppm,
            route_disruption_ppm: self.route_disruption_ppm,
            market_access_loss_ppm: self.market_access_loss_ppm,
            expected_damage_bps: self.expected_damage_bps,
            war_intensity_ppm: self.war_intensity_ppm,
        }
    }
}

fn optional_in(value: Option<i64>, minimum: i64, maximum: i64) -> bool {
    value.is_none_or(|item| (minimum..=maximum).contains(&item))
}

fn valid_instrument_id(value: &str) -> bool {
    valid_identifier(value, 64)
}

fn valid_stable_id(value: &str) -> bool {
    valid_identifier(value, 96)
}

fn valid_identifier(value: &str, maximum_length: usize) -> bool {
    let bytes = value.as_bytes();
    let Some(first) = bytes.first() else {
        return false;
    };
    bytes.len() <= maximum_length
        && first.is_ascii_lowercase()
        && bytes[1..].iter().all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(*byte, b'_' | b'.' | b':' | b'-')
        })
}

fn valid_generation_id(value: &str) -> bool {
    value.len() == 10 && value.bytes().all(|byte| byte.is_ascii_digit())
}

fn valid_hash_ref(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn is_genesis_hash(value: &str) -> bool {
    value == "0000000000000000000000000000000000000000000000000000000000000000"
}

#[cfg(test)]
mod tests {
    use super::{
        bootstrap_participant_market_day, ParticipantMarketBootstrapErrorV1,
        ParticipantMarketBootstrapFactV1, ParticipantMarketBootstrapPreviousContextFactV1,
        ParticipantMarketBootstrapProjectionV1, ParticipantPublicSignalBatchFactV1,
        ParticipantPublicSignalFactV1,
    };
    use crate::participant_contract_hashes::{
        conflict_state_hash, public_signal_batch_hash, public_signal_hash,
        ConflictStateHashFieldsV1, PublicSignalHashFieldsV1,
    };
    use crate::participant_flow_policy::default_participant_flow_policy;
    use crate::public_market_signal_sources::PublicMarketSignalKindV1;

    const GENESIS: &str = "0000000000000000000000000000000000000000000000000000000000000000";

    fn signal(source_id: &str, source_day: i64, pressure: i64) -> ParticipantPublicSignalFactV1 {
        let mut value = ParticipantPublicSignalFactV1 {
            kind: PublicMarketSignalKindV1::CommodityDeficit,
            source_id: source_id.to_owned(),
            source_day,
            market_id: "market-a".to_owned(),
            faction_id: "faction-a".to_owned(),
            related_commodity_id: Some("commodity-a".to_owned()),
            attention_delta_ppm: 30_000,
            pressure_delta_bps: pressure,
            faction_activation_ppm: 250_000,
            liquidity_reduction_ppm: 50_000,
            source_weight_ppm: 800_000,
            capacity_loss_ppm: None,
            output_loss_ppm: None,
            route_disruption_ppm: None,
            market_access_loss_ppm: None,
            expected_damage_bps: None,
            war_intensity_ppm: None,
            expires_after_days: 3,
            source_hash: String::new(),
        };
        value.source_hash = public_signal_hash(&PublicSignalHashFieldsV1 {
            kind: value.kind.as_str(),
            source_id: &value.source_id,
            source_day: value.source_day,
            market_id: &value.market_id,
            faction_id: &value.faction_id,
            related_commodity_id: value.related_commodity_id.as_deref(),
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
            expires_after_days: u32::try_from(value.expires_after_days).unwrap_or(0),
        })
        .expect("signal hash");
        value
    }

    fn batch(signals: Vec<ParticipantPublicSignalFactV1>) -> ParticipantPublicSignalBatchFactV1 {
        let mut sorted = signals;
        sorted.sort_by(|left, right| left.source_hash.cmp(&right.source_hash));
        let hashes = sorted
            .iter()
            .map(|value| value.source_hash.as_str())
            .collect::<Vec<_>>();
        let batch_hash = public_signal_batch_hash("equity:a", &hashes).expect("batch hash");
        ParticipantPublicSignalBatchFactV1 {
            instrument_id: "equity:a".to_owned(),
            batch_hash,
            signals: sorted,
        }
    }

    fn request(
        batch: Option<ParticipantPublicSignalBatchFactV1>,
    ) -> ParticipantMarketBootstrapFactV1 {
        ParticipantMarketBootstrapFactV1 {
            generation_id: "0000000001".to_owned(),
            instrument_id: "equity:a".to_owned(),
            day_id: 10,
            seed: 42,
            shares_outstanding_units: 10_000_000,
            synthetic_activity_units: 1_000_000,
            instrument_spec_hash: "a".repeat(64),
            market_open_base_hash: "b".repeat(64),
            previous_day_summary_hash: None,
            previous_liquidity_snapshot_hash: GENESIS.to_owned(),
            signal_batch: batch,
            previous_context: None,
        }
    }

    fn previous(
        result: &ParticipantMarketBootstrapProjectionV1,
    ) -> ParticipantMarketBootstrapPreviousContextFactV1 {
        ParticipantMarketBootstrapPreviousContextFactV1 {
            open_instrument_id: "equity:a".to_owned(),
            open_day_id: result.conflict_state.day_id,
            generation_id: "0000000001".to_owned(),
            instrument_state_version: result.plan.instrument_state_version,
            context_hash: result.context_hash.clone(),
            flow_state: crate::participant_market_day_plan::ParticipantPreviousFlowStateFactV1 {
                state_version: result.plan.state_version,
                retail_attention_ppm: result.plan.retail_attention_ppm,
                retail_sentiment_ppm: result.plan.retail_sentiment_ppm,
                institution_valuation_gap_ppm: result.plan.institution_valuation_gap_ppm,
                faction_strategic_pressure_bps: result.plan.faction_strategic_pressure_bps,
            },
            conflict_state: super::ParticipantConflictStateSnapshotV1 {
                fact: crate::conflict_adaptation::ConflictAdaptationStateFactV1 {
                    instrument_id: result.conflict_state.instrument_id.clone(),
                    day_id: result.conflict_state.day_id,
                    state_version: result.conflict_state.state_version,
                    policy_hash: result.conflict_state.policy_hash.clone(),
                    war_intensity_ppm: result.conflict_state.war_intensity_ppm,
                    expected_war_risk_bps: result.conflict_state.expected_war_risk_bps,
                    war_adaptation_ppm: result.conflict_state.war_adaptation_ppm,
                    war_fatigue_ppm: result.conflict_state.war_fatigue_ppm,
                    material_damage_surprise_bps: result
                        .conflict_state
                        .material_damage_surprise_bps,
                    applied_damage_source_hashes: result
                        .conflict_state
                        .applied_damage_source_hashes
                        .clone(),
                },
                state_hash: result.conflict_state_hash.clone(),
            },
            source_signals: result.source_signals.clone(),
        }
    }

    fn reseal(mut value: ParticipantPublicSignalFactV1) -> ParticipantPublicSignalFactV1 {
        value.source_hash = public_signal_hash(&PublicSignalHashFieldsV1 {
            kind: value.kind.as_str(),
            source_id: &value.source_id,
            source_day: value.source_day,
            market_id: &value.market_id,
            faction_id: &value.faction_id,
            related_commodity_id: value.related_commodity_id.as_deref(),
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
            expires_after_days: u32::try_from(value.expires_after_days).unwrap_or(0),
        })
        .expect("signal hash");
        value
    }

    #[test]
    fn first_day_without_signals_produces_closed_hashes_and_context() {
        let result = bootstrap_participant_market_day(&request(None)).expect("initial result");
        assert_eq!(1, result.plan.state_version);
        assert_eq!(1, result.plan.instrument_state_version);
        assert!(result.event.is_none());
        assert!(result.source_signals.is_empty());
        assert_eq!(
            "b8547b83906da64025e16550df22a1b4cb6e1916e3fc9f79cc960d37b084b2ec",
            result.state_hash
        );
        assert_eq!(
            "c180c7e2b28778592af4d93e9f1722ca89ae91125fc502684c46ad016adf38aa",
            result.open_input_hash
        );
        assert_eq!(
            "54089ad27fc34df85355af13f761324863d1add65c36eec592d45ea45af6db3a",
            result.coverage_hash
        );
        assert_eq!(
            "d70bb35d8cf9a13cfda9428cb82b256e2fedcfae7bf27c2e0cd4163c7ac9cd0a",
            result.observation_hash
        );
        assert_eq!(
            "ded2168e963fe66b02ea80f205a326c915451da3c8955e60b9a57144cfc93681",
            result.liquidity_input_hash
        );
        assert_eq!(
            "d345549b1388f89872afed0ce587793218492f0fb3cd0ac89d92cfa6db8db6c4",
            result.conflict_state_hash
        );
        assert_eq!(
            "76493ca33ab2074a9768fb77f391737202bdfe3252e90b972d6820f9b414f809",
            result.context_hash
        );
        assert_eq!(-184, result.flow_metrics.flow_pressure_bps);
        assert_eq!(
            default_participant_flow_policy()
                .expect("policy")
                .policy_hash,
            result.flow_policy.policy_hash
        );
    }

    #[test]
    fn active_signal_selects_interprets_and_repeats_deterministically() {
        let batch = batch(vec![signal("event-a", 10, -1_000_000)]);
        let first =
            bootstrap_participant_market_day(&request(Some(batch.clone()))).expect("first result");
        let second =
            bootstrap_participant_market_day(&request(Some(batch))).expect("second result");
        assert_eq!(first, second);
        assert!(first.event.is_some());
        assert_eq!(1, first.source_signals.len());
        assert_eq!(
            "50a2adec2082a68ab53619789be95e473f1e0495480dec5375214b031567195d",
            first.source_signals[0].source_hash
        );
        assert_eq!(
            "public-a76c384ffa6d9d9a58d12d827d0fd73f",
            first.event.as_ref().expect("event").event_id
        );
        assert_eq!(
            "9173e27f57f7717313afa8c3edb9c18a8a929bea20d30907488b51156f7ae444",
            first.state_hash
        );
        assert_eq!(
            "34a936c5688db869caf85d571a6ca09bf0d27ab67bbe060af1c51e82aaebbff1",
            first.open_input_hash
        );
        assert_eq!(
            Some("c32535d4a96dd91c43021cdfa1931c507b8c39de944d74eac94535786e93aa08".to_owned()),
            first.event_input_hash
        );
        assert_eq!(
            "8fda42380ec948ae79bfef7b41fb89e8e24b8c675332db7299f34281131629cc",
            first.coverage_hash
        );
        assert_eq!(
            "9e7d0877b209fe01b4255d4271185d7386edddc8164e3d812aefed5a53e0c9f3",
            first.observation_hash
        );
        assert_eq!(
            "c7c0cd8b6558200393d44b9512f59a39cfd9df54592e37bee5edddbfb898352b",
            first.liquidity_input_hash
        );
        assert_eq!(
            "b9872f8a92a2b3948456c6b81408389590bfed63e1ee6b0c1ae194227c261b2b",
            first.context_hash
        );
    }

    #[test]
    fn previous_context_advances_and_preserves_source_retention() {
        let first = bootstrap_participant_market_day(&request(Some(batch(vec![signal(
            "event-a", 10, -1_000_000,
        )]))))
        .expect("first");
        let previous = previous(&first);
        let mut next_request = request(Some(batch(vec![signal("event-a", 11, -1_000_000)])));
        next_request.day_id = 11;
        next_request.previous_day_summary_hash = Some(first.context_hash.clone());
        next_request.previous_liquidity_snapshot_hash = first.liquidity_input_hash.clone();
        next_request.previous_context = Some(previous);
        let next = bootstrap_participant_market_day(&next_request).expect("next day");
        assert_eq!(2, next.plan.state_version);
        assert_eq!(2, next.plan.instrument_state_version);
        assert!(next.event.is_none());
        assert_eq!(1, next.source_signals.len());
    }

    #[test]
    fn changed_payload_reinterprets_while_unchanged_source_is_not_reapplied() {
        let first = bootstrap_participant_market_day(&request(Some(batch(vec![signal(
            "event-a", 10, -1_000_000,
        )]))))
        .expect("first");
        let mut changed = request(Some(batch(vec![signal("event-a", 11, -2_000_000)])));
        changed.day_id = 11;
        changed.previous_context = Some(previous(&first));
        let interpreted = bootstrap_participant_market_day(&changed).expect("changed");
        assert_eq!(
            -1_600_000,
            interpreted.event.expect("event").pressure_delta_bps
        );

        let mut unchanged = request(Some(batch(vec![signal("event-a", 11, -1_000_000)])));
        unchanged.day_id = 11;
        unchanged.previous_context = Some(previous(&first));
        let skipped = bootstrap_participant_market_day(&unchanged).expect("unchanged");
        assert!(skipped.event.is_none());
    }

    #[test]
    fn multi_day_gap_decays_conflict_state_without_new_signals() {
        let mut war_signal = signal("war-a", 10, -1_000_000);
        war_signal.war_intensity_ppm = Some(800_000);
        let war_signal = reseal(war_signal);
        let first =
            bootstrap_participant_market_day(&request(Some(batch(vec![war_signal])))).expect("war");
        assert!(first.conflict_state.war_adaptation_ppm > 0);
        let mut later = request(None);
        later.day_id = 20;
        later.previous_day_summary_hash = Some(first.context_hash.clone());
        later.previous_liquidity_snapshot_hash = first.liquidity_input_hash.clone();
        later.previous_context = Some(previous(&first));
        let then = bootstrap_participant_market_day(&later).expect("later");
        assert_eq!(11, then.plan.state_version);
        assert_eq!(11, then.plan.instrument_state_version);
        assert_eq!(0, then.conflict_state.war_intensity_ppm);
        assert_eq!(0, then.conflict_state.war_adaptation_ppm);
        assert_eq!(0, then.conflict_state.war_fatigue_ppm);
        assert!(then.source_signals.is_empty());
    }

    #[test]
    fn invalid_quantities_context_and_signal_hash_fail_closed() {
        let mut invalid = request(None);
        invalid.synthetic_activity_units = 0;
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::Quantities),
            bootstrap_participant_market_day(&invalid)
        );

        let tampered = ParticipantPublicSignalFactV1 {
            source_hash: "0".repeat(64),
            ..signal("event-a", 10, -1_000_000)
        };
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::Hash),
            bootstrap_participant_market_day(&request(Some(batch(vec![tampered]))))
        );
    }

    #[test]
    fn validation_order_matches_batch_quantities_and_previous_context_contract() {
        let mut mismatch = request(Some(batch(vec![signal("event-a", 10, -1_000_000)])));
        mismatch.instrument_id = "equity:b".to_owned();
        mismatch.shares_outstanding_units = 0;
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::SignalInstrument),
            bootstrap_participant_market_day(&mismatch)
        );

        let first = bootstrap_participant_market_day(&request(None)).expect("initial context");
        let mut invalid_before_previous = request(None);
        invalid_before_previous.synthetic_activity_units = 0;
        let mut earlier = previous(&first);
        earlier.open_instrument_id = "equity:b".to_owned();
        invalid_before_previous.previous_context = Some(earlier);
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::Quantities),
            bootstrap_participant_market_day(&invalid_before_previous)
        );

        let mut backwards = request(None);
        backwards.day_id = 10;
        let mut context = previous(&first);
        context.open_instrument_id = "equity:b".to_owned();
        backwards.previous_context = Some(context);
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::PreviousContext),
            bootstrap_participant_market_day(&backwards)
        );
    }

    #[test]
    fn invalid_batch_order_empty_batch_and_wrong_hash_fail_closed() {
        let mut reversed = batch(vec![
            signal("event-a", 10, -1_000_000),
            signal("event-b", 10, -2_000_000),
        ]);
        reversed.signals.reverse();
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::SignalBatch),
            bootstrap_participant_market_day(&request(Some(reversed)))
        );

        let mut empty = batch(vec![signal("event-a", 10, -1_000_000)]);
        empty.signals.clear();
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::SignalBatch),
            bootstrap_participant_market_day(&request(Some(empty)))
        );

        let mut wrong_hash = batch(vec![signal("event-a", 10, -1_000_000)]);
        wrong_hash.batch_hash = "0".repeat(64);
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::Hash),
            bootstrap_participant_market_day(&request(Some(wrong_hash)))
        );

        let duplicate = signal("event-a", 10, -1_000_000);
        let mut duplicate_batch = ParticipantPublicSignalBatchFactV1 {
            instrument_id: "equity:a".to_owned(),
            batch_hash: String::new(),
            signals: vec![duplicate.clone(), duplicate],
        };
        let duplicate_hashes = duplicate_batch
            .signals
            .iter()
            .map(|value| value.source_hash.as_str())
            .collect::<Vec<_>>();
        duplicate_batch.batch_hash =
            public_signal_batch_hash("equity:a", &duplicate_hashes).expect("duplicate batch hash");
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::SignalBatch),
            bootstrap_participant_market_day(&request(Some(duplicate_batch)))
        );

        let mut invalid_range = signal("event-a", 10, -1_000_000);
        invalid_range.attention_delta_ppm = 100_000_001;
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::SignalBatch),
            bootstrap_participant_market_day(&request(Some(batch(vec![invalid_range]))))
        );
        let mut invalid_expiry = signal("event-a", 10, -1_000_000);
        invalid_expiry.expires_after_days = 31;
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::SignalBatch),
            bootstrap_participant_market_day(&request(Some(batch(vec![invalid_expiry]))))
        );
    }

    #[test]
    fn previous_context_source_order_identity_and_conflict_hash_fail_closed() {
        let first = bootstrap_participant_market_day(&request(Some(batch(vec![
            signal("event-a", 10, -1_000_000),
            signal("event-b", 10, -2_000_000),
        ]))))
        .expect("initial context");

        let mut same_day = request(None);
        same_day.day_id = 10;
        same_day.previous_context = Some(previous(&first));
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::PreviousContext),
            bootstrap_participant_market_day(&same_day)
        );

        let mut wrong_generation = request(None);
        wrong_generation.day_id = 11;
        let mut generation_context = previous(&first);
        generation_context.generation_id = "0000000002".to_owned();
        wrong_generation.previous_context = Some(generation_context);
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::PreviousContext),
            bootstrap_participant_market_day(&wrong_generation)
        );

        let mut unordered = request(None);
        unordered.day_id = 11;
        let mut reversed = previous(&first);
        reversed.source_signals.reverse();
        unordered.previous_context = Some(reversed);
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::PreviousContext),
            bootstrap_participant_market_day(&unordered)
        );

        let mut duplicate_sources = request(None);
        duplicate_sources.day_id = 11;
        let mut duplicated = previous(&first);
        let duplicate_signal = duplicated.source_signals[0].clone();
        duplicated.source_signals.push(duplicate_signal);
        duplicate_sources.previous_context = Some(duplicated);
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::PreviousContext),
            bootstrap_participant_market_day(&duplicate_sources)
        );

        let mut malformed_context_hash = request(None);
        malformed_context_hash.day_id = 11;
        let mut malformed_hash = previous(&first);
        malformed_hash.context_hash = "z".repeat(64);
        malformed_context_hash.previous_context = Some(malformed_hash);
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::PreviousContext),
            bootstrap_participant_market_day(&malformed_context_hash)
        );

        let mut wrong_conflict_identity = request(None);
        wrong_conflict_identity.day_id = 11;
        let mut conflict_identity = previous(&first);
        conflict_identity.conflict_state.fact.day_id = 9;
        wrong_conflict_identity.previous_context = Some(conflict_identity);
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::PreviousContext),
            bootstrap_participant_market_day(&wrong_conflict_identity)
        );

        let mut tampered_conflict_hash = request(None);
        tampered_conflict_hash.day_id = 11;
        let mut conflict_hash = previous(&first);
        conflict_hash.conflict_state.state_hash = "f".repeat(64);
        tampered_conflict_hash.previous_context = Some(conflict_hash);
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::PreviousContext),
            bootstrap_participant_market_day(&tampered_conflict_hash)
        );
    }

    #[test]
    fn opposing_and_repeated_conflict_sources_preserve_aggregation_semantics() {
        let mut negative = signal("event-a", 10, -1_000_000);
        negative.expected_damage_bps = Some(15_000_000);
        negative.war_intensity_ppm = Some(800_000);
        let negative = reseal(negative);
        let mut positive = signal("event-b", 10, 500_000);
        positive.kind = PublicMarketSignalKindV1::MarketRecovery;
        let positive = reseal(positive);
        let first = bootstrap_participant_market_day(&request(Some(batch(vec![
            negative.clone(),
            positive.clone(),
        ]))))
        .expect("conflicting sources");
        assert_eq!(
            -400_000,
            first.event.as_ref().expect("event").pressure_delta_bps
        );
        assert_eq!(1, first.conflict_state.applied_damage_source_hashes.len());
        assert!(first.conflict_state.war_intensity_ppm > 0);

        let mut repeated = negative.clone();
        repeated.source_day = 11;
        let repeated = reseal(repeated);
        let mut refreshed_positive = positive.clone();
        refreshed_positive.source_day = 11;
        let refreshed_positive = reseal(refreshed_positive);
        let mut next = request(Some(batch(vec![repeated, refreshed_positive])));
        next.day_id = 11;
        next.previous_context = Some(previous(&first));
        let second = bootstrap_participant_market_day(&next).expect("next conflicting day");
        assert_eq!(2, second.source_signals.len());
        assert!(second
            .source_signals
            .iter()
            .all(|signal| signal.source_day == 11));
        assert_eq!(1, second.conflict_state.applied_damage_source_hashes.len());
    }

    #[test]
    fn merge_retains_previous_signal_while_current_api_returns_empty() {
        let mut previous_signal = signal("source-old", 10, -1_000_000);
        previous_signal.expires_after_days = 5;
        let previous_signal = reseal(previous_signal);
        let first = bootstrap_participant_market_day(&request(Some(batch(vec![previous_signal]))))
            .expect("first");
        for (day, expected_len) in [(11, 1), (15, 1), (16, 0)] {
            let mut next = request(None);
            next.day_id = day;
            next.previous_context = Some(previous(&first));
            let result = bootstrap_participant_market_day(&next).expect("next day");
            assert_eq!(expected_len, result.source_signals.len(), "day {day}");
        }
    }

    #[test]
    fn merge_refreshes_same_stable_source_with_current_day_payload() {
        let mut old_signal = signal("source-stable", 10, -1_000_000);
        old_signal.expires_after_days = 5;
        let old_signal = reseal(old_signal);
        let first = bootstrap_participant_market_day(&request(Some(batch(vec![old_signal]))))
            .expect("first");
        let mut refreshed = signal("source-stable", 11, -3_000_000);
        refreshed.expires_after_days = 3;
        let refreshed = reseal(refreshed);
        let mut next = request(Some(batch(vec![refreshed])));
        next.day_id = 11;
        next.previous_context = Some(previous(&first));
        let second = bootstrap_participant_market_day(&next).expect("second");
        assert_eq!(1, second.source_signals.len());
        assert_eq!(11, second.source_signals[0].source_day);
        assert_eq!(-3_000_000, second.source_signals[0].pressure_delta_bps);
        assert!(second.event.is_some());
    }

    #[test]
    fn merge_emits_one_recovery_signal_for_disappeared_condition_and_drops_it_on_return() {
        let mut condition = signal("sxb.condition.source-a", 10, -1_000_000);
        condition.kind = PublicMarketSignalKindV1::MarketStress;
        condition.expires_after_days = 5;
        let condition = reseal(condition);
        let first =
            bootstrap_participant_market_day(&request(Some(batch(vec![condition.clone()]))))
                .expect("condition");

        let mut next = request(None);
        next.day_id = 11;
        next.previous_context = Some(previous(&first));
        let recovered = bootstrap_participant_market_day(&next).expect("recovered");
        assert_eq!(1, recovered.source_signals.len());
        assert_eq!(
            PublicMarketSignalKindV1::MarketRecovery,
            recovered.source_signals[0].kind
        );
        assert!(recovered.source_signals[0].source_id.ends_with(".recovery"));
        assert!(recovered.source_signals[0].source_id.len() <= 96);
        assert_eq!(1_000_000, recovered.source_signals[0].pressure_delta_bps);
        assert_eq!(11, recovered.source_signals[0].source_day);

        let mut same_recovery = request(None);
        same_recovery.day_id = 12;
        same_recovery.previous_context = Some(previous(&recovered));
        let still = bootstrap_participant_market_day(&same_recovery).expect("still recovered");
        assert_eq!(1, still.source_signals.len());
        assert_eq!(
            recovered.source_signals[0].source_id,
            still.source_signals[0].source_id
        );
        assert_eq!(11, still.source_signals[0].source_day);

        let mut reappeared = condition;
        reappeared.source_day = 12;
        let reappeared = reseal(reappeared);
        let mut returned = request(Some(batch(vec![reappeared])));
        returned.day_id = 12;
        returned.previous_context = Some(previous(&recovered));
        let restored = bootstrap_participant_market_day(&returned).expect("restored");
        assert_eq!(1, restored.source_signals.len());
        assert_eq!(
            "sxb.condition.source-a",
            restored.source_signals[0].source_id
        );
        assert!(!restored.source_signals[0].source_id.ends_with(".recovery"));
    }

    #[test]
    fn day_plan_and_conflict_overflow_preserve_error_categories() {
        let first = bootstrap_participant_market_day(&request(None)).expect("initial context");
        let mut day_overflow = request(None);
        day_overflow.day_id = 11;
        let mut flow_overflow = previous(&first);
        flow_overflow.flow_state.state_version = i64::MAX;
        day_overflow.previous_context = Some(flow_overflow);
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::DayPlan(
                crate::participant_market_day_plan::ParticipantMarketDayPlanErrorV1::Overflow
            )),
            bootstrap_participant_market_day(&day_overflow)
        );

        let mut conflict_overflow = request(None);
        conflict_overflow.day_id = 11;
        let mut conflict_context = previous(&first);
        conflict_context.conflict_state.fact.state_version = i64::MAX;
        conflict_context.conflict_state.state_hash =
            conflict_state_hash(&ConflictStateHashFieldsV1 {
                instrument_id: &conflict_context.conflict_state.fact.instrument_id,
                day_id: conflict_context.conflict_state.fact.day_id,
                state_version: conflict_context.conflict_state.fact.state_version,
                policy_hash: &conflict_context.conflict_state.fact.policy_hash,
                war_intensity_ppm: conflict_context.conflict_state.fact.war_intensity_ppm,
                expected_war_risk_bps: conflict_context.conflict_state.fact.expected_war_risk_bps,
                war_adaptation_ppm: conflict_context.conflict_state.fact.war_adaptation_ppm,
                war_fatigue_ppm: conflict_context.conflict_state.fact.war_fatigue_ppm,
                material_damage_surprise_bps: conflict_context
                    .conflict_state
                    .fact
                    .material_damage_surprise_bps,
                applied_damage_source_hashes: &conflict_context
                    .conflict_state
                    .fact
                    .applied_damage_source_hashes,
            })
            .expect("conflict hash");
        conflict_overflow.previous_context = Some(conflict_context);
        assert_eq!(
            Err(ParticipantMarketBootstrapErrorV1::Conflict(
                crate::conflict_adaptation::ConflictAdaptationErrorV1::Overflow
            )),
            bootstrap_participant_market_day(&conflict_overflow)
        );
    }
}
