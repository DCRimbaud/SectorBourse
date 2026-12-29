//! 参与者情绪记忆、资金压力与基本面收敛的跨模块回归。
//!
//! 本测试只调用生产公开函数，验证 v3 状态不会在事件后立刻清零，情绪反馈可随重复事件
//! 累积，并确认离线仿真使用的价格映射与基本面锚收敛路径可重复。

use sxb_application::{
    apply_market_reference_move, apply_participant_flow_pressure,
    prepare_participant_market_day_plan, ParticipantMarketDayPlanFactV1,
    ParticipantMarketDayPlanProjectionV1, ParticipantMarketEventFactV1,
    ParticipantPreviousFlowStateFactV1, ParticipantPreviousMarketContextFactV1,
};
use sxb_types::{Price, RateBps};

const GENERATION: &str = "0000000001";
const INSTRUMENT: &str = "equity:behavior-test";

#[test]
fn sentiment_persists_and_repeated_events_build_herding() -> Result<(), String> {
    let first = plan(None, Some(event(2_000_000)), 0).map_err(debug)?;
    assert_eq!(first.retail_sentiment_ppm, 20_000);
    assert_eq!(first.retail_attention_ppm, 100_000);
    assert_eq!(first.institution_target_exposure_ppm, 505_000);

    let previous_after_first = previous(0, &first);
    let second = plan(Some(previous_after_first), None, 1).map_err(debug)?;
    assert!(second.retail_sentiment_ppm > 0);
    assert!(second.retail_sentiment_ppm < first.retail_sentiment_ppm);
    assert!(second.retail_attention_ppm > 0);
    assert!(second.retail_attention_ppm < first.retail_attention_ppm);

    let mut euphoric = first.clone();
    for day in 1..3 {
        let next = plan(
            Some(previous(day - 1, &euphoric)),
            Some(event(2_000_000)),
            day,
        )
        .map_err(debug)?;
        euphoric = next;
    }
    assert!(euphoric.retail_sentiment_ppm > second.retail_sentiment_ppm);
    assert!(euphoric.retail_attention_ppm > second.retail_attention_ppm);
    assert!(euphoric.retail_sentiment_ppm <= 100_000_000);
    Ok(())
}

#[test]
fn flow_pressure_and_fundamental_anchor_are_bounded_and_deterministic() -> Result<(), String> {
    let start = Price::from_raw(1_000_000).map_err(debug)?;
    let pressure = RateBps::from_minor_units(500_000).map_err(debug)?;
    let moved =
        apply_participant_flow_pressure(start, pressure, RateBps::default()).map_err(debug)?;
    assert_eq!(moved.raw(), 1_005_000);
    assert_eq!(
        moved,
        apply_participant_flow_pressure(start, pressure, RateBps::default()).map_err(debug)?
    );

    let elevated = Price::from_raw(1_100_000).map_err(debug)?;
    let anchor = Price::from_raw(1_000_000).map_err(debug)?;
    let converged = apply_market_reference_move(elevated, anchor, 0).map_err(debug)?;
    assert_eq!(converged.raw(), 1_096_500);
    let below = Price::from_raw(900_000).map_err(debug)?;
    let rebound = apply_market_reference_move(below, anchor, 0).map_err(debug)?;
    assert!(rebound.raw() > below.raw());
    assert!(rebound.raw() < anchor.raw());

    // 原始波形/库存位移先受单日 ±5% 共同护栏约束，再向基本面锚收敛。
    let capped_up = apply_market_reference_move(start, anchor, 100_000_000).map_err(debug)?;
    let capped_down = apply_market_reference_move(start, anchor, -100_000_000).map_err(debug)?;
    assert_eq!(capped_up.raw(), 1_048_250);
    assert_eq!(capped_down.raw(), 953_750);
    Ok(())
}

fn event(pressure_bps: i64) -> ParticipantMarketEventFactV1 {
    ParticipantMarketEventFactV1 {
        attention_delta_ppm: 100_000,
        pressure_delta_bps: pressure_bps,
        faction_activation_ppm: 0,
        liquidity_reduction_ppm: 0,
    }
}

fn plan(
    previous: Option<ParticipantPreviousMarketContextFactV1>,
    event: Option<ParticipantMarketEventFactV1>,
    day_id: i64,
) -> Result<ParticipantMarketDayPlanProjectionV1, sxb_application::ParticipantMarketDayPlanErrorV1>
{
    prepare_participant_market_day_plan(&ParticipantMarketDayPlanFactV1 {
        generation_id: GENERATION.to_owned(),
        instrument_id: INSTRUMENT.to_owned(),
        day_id,
        shares_outstanding_units: 10_000_000,
        previous_day_summary_hash: None,
        previous_context: previous,
        event,
    })
}

fn previous(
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

fn debug(error: impl std::fmt::Debug) -> String {
    format!("{error:?}")
}
