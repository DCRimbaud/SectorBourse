//! 参与者行为内核的只读轨迹导出示例。
//!
//! 职责：反复调用 Rust 权威日初规划和流投影，导出情绪、仓位偏置、资金压力和由生产
//! 参考价映射得到的观察日开价格，供 MATLAB 绘图和训练评估。边界：示例只构造确定性公开
//! 事件，不读取游戏、账户或存档；价格映射调用与生产相同的
//! `apply_participant_flow_pressure`，不在 MATLAB 重实现内核。

use std::env;
use std::error::Error;
use std::fs::File;
use std::io::{BufWriter, Write};
use sxb_application::{
    apply_market_reference_move, apply_participant_flow_pressure, default_participant_flow_policy,
    market_session_range_v1, market_wave_move_bps_v1, prepare_participant_market_day_plan,
    project_participant_flow, ParticipantFlowEventFactV1, ParticipantFlowOpenFactV1,
    ParticipantFlowPolicyFactV1, ParticipantFlowProjectionFactV1, ParticipantFlowStateFactV1,
    ParticipantMarketDayPlanFactV1, ParticipantMarketDayPlanProjectionV1,
    ParticipantMarketEventFactV1, ParticipantPreviousFlowStateFactV1,
    ParticipantPreviousMarketContextFactV1,
};
use sxb_types::{Price, RateBps, RATE_BPS_RAW_PER_BPS};

const GENERATION: &str = "0000000001";
const INSTRUMENT: &str = "equity:behavior";
const SYNTHETIC_ACTIVITY: i64 = 1_000_000;
const DAYS: i64 = 80;

fn main() -> Result<(), Box<dyn Error>> {
    let output = env::args()
        .nth(1)
        .unwrap_or_else(|| "build/training/participant-behavior.csv".to_owned());
    if let Some(parent) = std::path::Path::new(&output).parent() {
        std::fs::create_dir_all(parent)?;
    }
    let mut writer = BufWriter::new(File::create(&output)?);
    writeln!(
        writer,
        "scenario,day,open_reference_raw,clean_mark_raw,high_raw,low_raw,event_pressure_bps,retail_flow_ppm,institution_flow_ppm,faction_flow_ppm,flow_pressure_bps,retail_attention_ppm,retail_sentiment_ppm,institution_valuation_gap_ppm,institution_target_exposure_ppm,institution_rebalance_rate_ppm,liquidity_stress_ppm"
    )?;
    for scenario in ["baseline", "pulse", "euphoria", "panic", "oscillation"] {
        let mut previous: Option<ParticipantPreviousMarketContextFactV1> = None;
        let mut price = Price::from_raw(1_000_000)?;
        let fundamental = Price::from_raw(1_000_000)?;
        let mut closes = vec![price.raw()];
        let policy = default_participant_flow_policy()
            .map_err(|error| std::io::Error::other(format!("flow policy: {error:?}")))?;
        let policy_fact = flow_policy_fact(&policy);
        for day_id in 0..DAYS {
            let event = scenario_event(scenario, day_id);
            let hash_seed = day_id
                .checked_add(1)
                .ok_or_else(|| std::io::Error::other("day id overflow"))?;
            let plan = prepare_participant_market_day_plan(&ParticipantMarketDayPlanFactV1 {
                generation_id: GENERATION.to_owned(),
                instrument_id: INSTRUMENT.to_owned(),
                day_id,
                shares_outstanding_units: 10_000_000,
                previous_day_summary_hash: None,
                previous_context: previous.clone(),
                event,
            })
            .map_err(|error| std::io::Error::other(format!("day plan: {error:?}")))?;
            let flow = project_participant_flow(&ParticipantFlowProjectionFactV1 {
                open: ParticipantFlowOpenFactV1 {
                    input_hash: format!("{:064x}", hash_seed),
                    instrument_id: INSTRUMENT.to_owned(),
                    day_id,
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
                policy: policy_fact.clone(),
                event: event.map(|value| ParticipantFlowEventFactV1 {
                    attention_delta_ppm: value.attention_delta_ppm,
                    pressure_delta_bps: value.pressure_delta_bps,
                    faction_activation_ppm: value.faction_activation_ppm,
                }),
                tick: 0,
                synthetic_activity_units: SYNTHETIC_ACTIVITY,
            })
            .map_err(|error| std::io::Error::other(format!("flow projection: {error:?}")))?;
            let wave_bps = market_wave_move_bps_v1(INSTRUMENT, GENERATION, day_id, &closes);
            let anchored_reference = apply_market_reference_move(
                price,
                fundamental,
                wave_bps.saturating_mul(RATE_BPS_RAW_PER_BPS),
            )
            .map_err(|error| std::io::Error::other(format!("market reference move: {error:?}")))?;
            let open_reference = anchored_reference;
            let pressure = RateBps::from_minor_units(flow.flow_pressure_bps)?;
            price =
                apply_participant_flow_pressure(anchored_reference, pressure, RateBps::default())
                    .map_err(|error| std::io::Error::other(format!("price pressure: {error:?}")))?;
            let (high_raw, low_raw) = market_session_range_v1(
                INSTRUMENT,
                GENERATION,
                u64::try_from(day_id)?,
                open_reference.raw(),
                price.raw(),
                &closes,
            );
            closes.push(price.raw());
            writeln!(
                writer,
                "{},{},{},{},{},{},{},{},{},{},{},{},{},{},{},{},{}",
                scenario,
                day_id,
                open_reference.raw(),
                price.raw(),
                high_raw,
                low_raw,
                event.map_or(0, |value| value.pressure_delta_bps),
                flow.retail_flow_ppm,
                flow.institution_flow_ppm,
                flow.faction_flow_ppm,
                flow.flow_pressure_bps,
                plan.retail_attention_ppm,
                plan.retail_sentiment_ppm,
                plan.institution_valuation_gap_ppm,
                plan.institution_target_exposure_ppm,
                plan.institution_rebalance_rate_ppm,
                flow.liquidity_stress_ppm,
            )?;
            previous = Some(previous_context(day_id, &plan));
        }
    }
    writer.flush()?;
    println!("PARTICIPANT_BEHAVIOR_TRACE=PASS output={}", output);
    Ok(())
}

fn previous_context(
    day_id: i64,
    plan: &ParticipantMarketDayPlanProjectionV1,
) -> ParticipantPreviousMarketContextFactV1 {
    ParticipantPreviousMarketContextFactV1 {
        open_day_id: day_id,
        instrument_state_version: plan.instrument_state_version,
        context_hash: "a".repeat(64),
        state: ParticipantPreviousFlowStateFactV1 {
            state_version: plan.state_version,
            retail_attention_ppm: plan.retail_attention_ppm,
            retail_sentiment_ppm: plan.retail_sentiment_ppm,
            institution_valuation_gap_ppm: plan.institution_valuation_gap_ppm,
            faction_strategic_pressure_bps: plan.faction_strategic_pressure_bps,
        },
    }
}

fn flow_policy_fact(
    policy: &sxb_application::ParticipantFlowPolicyProjectionV1,
) -> ParticipantFlowPolicyFactV1 {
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

fn scenario_event(scenario: &str, day_id: i64) -> Option<ParticipantMarketEventFactV1> {
    let (active, pressure, attention, activation) = match scenario {
        "pulse" => (day_id == 20, 2_000_000, 80_000, 0),
        "euphoria" => ((18..=24).contains(&day_id), 2_500_000, 120_000, 100_000),
        "panic" => ((18..=21).contains(&day_id), -2_800_000, 150_000, 80_000),
        "oscillation" => {
            let active = day_id % 16 == 4 || day_id % 16 == 12;
            let pressure = if day_id % 16 == 4 {
                1_800_000
            } else {
                -1_800_000
            };
            (active, pressure, 70_000, 50_000)
        }
        _ => (false, 0, 0, 0),
    };
    active.then_some(ParticipantMarketEventFactV1 {
        attention_delta_ppm: attention,
        pressure_delta_bps: pressure,
        faction_activation_ppm: activation,
        liquidity_reduction_ppm: 0,
    })
}
