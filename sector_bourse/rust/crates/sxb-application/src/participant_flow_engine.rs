//! 参与者策略模型的单 tick 确定性流投影。
//!
//! 职责：从策略、状态、开盘参与度与可选事件计算零售/机构/势力流量、参与度、压力、关注度、
//! 流动性压力和覆盖身份。边界：只消费显式整数事实，不读取游戏、账户、订单或持久化状态。

use crate::participant_channel_signals;
use sxb_types::{RATE_PPM_MAX, RATE_PPM_UNIT_DENOMINATOR};

const NEUTRAL_EXPOSURE_PPM: i64 = 500_000;
const FLOW_TARGET_DIVISOR: i64 = 20;
const EVENT_PRESSURE_DIVISOR: i64 = 100;
const COVERAGE_HASH_PREFIX_CHARACTERS: usize = 12;

/// 参与者 tick 投影的输入或算术结果不合法。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ParticipantFlowProjectionErrorV1 {
    /// 输入标识、策略哈希或数量不满足内部不变量。
    InvalidInput,
    /// 受检整数运算或定点结果溢出。
    Overflow,
}

impl ParticipantFlowProjectionErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput => "SXB-PARTICIPANT-FLOW-INPUT",
            Self::Overflow => "SXB-PARTICIPANT-FLOW-OVERFLOW",
        }
    }
}

/// 开盘输入中参与流计算所需的字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantFlowOpenFactV1 {
    /// 开市输入哈希，用于派生 coverage id。
    pub input_hash: String,
    /// 标的身份，用于确定性噪声。
    pub instrument_id: String,
    /// 游戏日，用于确定性噪声。
    pub day_id: i64,
    /// 零售基础参与度。
    pub retail_participation_ppm: i64,
    /// 机构基础参与度。
    pub institution_participation_ppm: i64,
    /// 势力基础参与度。
    pub faction_participation_ppm: i64,
}

/// 当前参与者状态中参与流计算所需的字段。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ParticipantFlowStateFactV1 {
    /// 零售注意力。
    pub retail_attention_ppm: i64,
    /// 零售情绪。
    pub retail_sentiment_ppm: i64,
    /// 机构估值缺口。
    pub institution_valuation_gap_ppm: i64,
    /// 机构目标敞口。
    pub institution_target_exposure_ppm: i64,
    /// 机构再平衡速率。
    pub institution_rebalance_rate_ppm: i64,
    /// 势力预算数量。
    pub faction_budget_units: i64,
    /// 势力战略目标。
    pub faction_strategic_target_ppm: i64,
    /// 势力战略压力。
    pub faction_strategic_pressure_bps: i64,
}

/// 参与者流政策中参与计算所需的字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantFlowPolicyFactV1 {
    /// 策略哈希，用于确定性噪声。
    pub policy_hash: String,
    /// 零售情绪权重。
    pub retail_sentiment_weight_ppm: i64,
    /// 机构再平衡权重。
    pub institution_rebalance_weight_ppm: i64,
    /// 势力激活权重。
    pub faction_activation_weight_ppm: i64,
    /// 零售压力权重。
    pub retail_pressure_weight_bps: i64,
    /// 机构压力权重。
    pub institution_pressure_weight_bps: i64,
    /// 势力压力权重。
    pub faction_pressure_weight_bps: i64,
    /// 压力绝对值上限。
    pub pressure_cap_bps: i64,
    /// 基础流动性压力。
    pub base_liquidity_stress_ppm: i64,
    /// 零售流动性压力权重。
    pub retail_stress_weight_ppm: i64,
    /// 机构流动性压力权重。
    pub institution_stress_weight_ppm: i64,
    /// 势力流动性压力权重。
    pub faction_stress_weight_ppm: i64,
    /// 流动性压力上限。
    pub stress_cap_ppm: i64,
    /// 机构再平衡速率上限。
    pub institution_rebalance_rate_cap_ppm: i64,
    /// 势力预算上限。
    pub faction_budget_cap_units: i64,
}

/// 当前 tick 可选事件中参与流计算所需的字段。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ParticipantFlowEventFactV1 {
    /// 注意力增量。
    pub attention_delta_ppm: i64,
    /// 压力增量。
    pub pressure_delta_bps: i64,
    /// 势力激活比例。
    pub faction_activation_ppm: i64,
}

/// 单 tick 参与者流投影的完整显式事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantFlowProjectionFactV1 {
    /// 开市输入事实。
    pub open: ParticipantFlowOpenFactV1,
    /// 当前状态事实。
    pub state: ParticipantFlowStateFactV1,
    /// 策略事实。
    pub policy: ParticipantFlowPolicyFactV1,
    /// 可选精确 tick 事件。
    pub event: Option<ParticipantFlowEventFactV1>,
    /// 当前 tick。
    pub tick: i64,
    /// 当日合成活动数量。
    pub synthetic_activity_units: i64,
}

/// 由 Rust 计算并供 Java 重建 DTO 的单 tick 参与流指标。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantFlowMetricsV1 {
    /// 零售流。
    pub retail_flow_ppm: i64,
    /// 机构流。
    pub institution_flow_ppm: i64,
    /// 势力流。
    pub faction_flow_ppm: i64,
    /// 零售参与度。
    pub retail_participation_ppm: i64,
    /// 机构参与度。
    pub institution_participation_ppm: i64,
    /// 势力参与度。
    pub faction_participation_ppm: i64,
    /// 流压力。
    pub flow_pressure_bps: i64,
    /// 注意力。
    pub attention_ppm: i64,
    /// 流动性压力。
    pub liquidity_stress_ppm: i64,
    /// 覆盖身份。
    pub coverage_id: String,
    /// 已应用事件数。
    pub event_input_count: i64,
}

/// 计算一个确定性参与者 tick 投影。
pub fn project_participant_flow(
    fact: &ParticipantFlowProjectionFactV1,
) -> Result<ParticipantFlowMetricsV1, ParticipantFlowProjectionErrorV1> {
    if fact.tick < 0
        || fact.state.institution_rebalance_rate_ppm < 0
        || fact.open.input_hash.len() < COVERAGE_HASH_PREFIX_CHARACTERS
        || !fact
            .open
            .input_hash
            .is_char_boundary(COVERAGE_HASH_PREFIX_CHARACTERS)
    {
        return Err(ParticipantFlowProjectionErrorV1::InvalidInput);
    }
    let noise = participant_channel_signals(
        &fact.policy.policy_hash,
        &fact.open.instrument_id,
        fact.open.day_id,
        fact.tick,
    );
    let retail_flow = retail_flow(fact, noise.retail_noise_ppm)?;
    let institution_flow = institution_flow(fact, noise.institution_noise_ppm)?;
    let faction_flow = faction_flow(fact)?;
    let pressure = flow_pressure(fact, retail_flow, institution_flow, faction_flow)?;
    let attention = attention(fact, noise.attention_noise_ppm)?;
    let stress = liquidity_stress(fact, retail_flow, institution_flow, faction_flow)?;
    let retail_participation = participation(fact.open.retail_participation_ppm, retail_flow)?;
    let institution_participation =
        participation(fact.open.institution_participation_ppm, institution_flow)?;
    let faction_participation = participation(fact.open.faction_participation_ppm, faction_flow)?;
    let coverage_id = format!(
        "coverage-{}-{}",
        &fact.open.input_hash[..COVERAGE_HASH_PREFIX_CHARACTERS],
        fact.tick
    );
    Ok(ParticipantFlowMetricsV1 {
        retail_flow_ppm: retail_flow,
        institution_flow_ppm: institution_flow,
        faction_flow_ppm: faction_flow,
        retail_participation_ppm: retail_participation,
        institution_participation_ppm: institution_participation,
        faction_participation_ppm: faction_participation,
        flow_pressure_bps: pressure,
        attention_ppm: attention,
        liquidity_stress_ppm: stress,
        coverage_id,
        event_input_count: i64::from(fact.event.is_some()),
    })
}

fn retail_flow(
    fact: &ParticipantFlowProjectionFactV1,
    noise: i64,
) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    let sentiment_component = mul_div_half_away(
        fact.state.retail_sentiment_ppm,
        fact.state.retail_attention_ppm,
        RATE_PPM_UNIT_DENOMINATOR,
    )?;
    let weighted = mul_div_half_away(
        sentiment_component,
        fact.policy.retail_sentiment_weight_ppm,
        RATE_PPM_UNIT_DENOMINATOR,
    )?;
    Ok(clamp_signed(checked_add(weighted, noise)?, RATE_PPM_MAX))
}

fn institution_flow(
    fact: &ParticipantFlowProjectionFactV1,
    noise: i64,
) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    let target_gap = checked_add(
        checked_sub(
            fact.state.institution_target_exposure_ppm,
            NEUTRAL_EXPOSURE_PPM,
        )?,
        checked_div(
            fact.state.institution_valuation_gap_ppm,
            RATE_PPM_UNIT_DENOMINATOR.saturating_div(250_000),
        )?,
    )?;
    let capped_gap = clamp_signed(target_gap, RATE_PPM_UNIT_DENOMINATOR);
    let rate = fact
        .state
        .institution_rebalance_rate_ppm
        .min(fact.policy.institution_rebalance_rate_cap_ppm);
    let rebalanced = mul_div_half_away(capped_gap, rate, RATE_PPM_UNIT_DENOMINATOR)?;
    let weighted = mul_div_half_away(
        rebalanced,
        fact.policy.institution_rebalance_weight_ppm,
        RATE_PPM_UNIT_DENOMINATOR,
    )?;
    Ok(clamp_signed(
        checked_add(weighted, checked_div(noise, 4)?)?,
        RATE_PPM_MAX,
    ))
}

fn faction_flow(
    fact: &ParticipantFlowProjectionFactV1,
) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    let Some(event) = fact.event else {
        return Ok(0);
    };
    let target = checked_sub(
        fact.state.faction_strategic_target_ppm,
        NEUTRAL_EXPOSURE_PPM,
    )?;
    let pressure_component = checked_div(
        fact.state.faction_strategic_pressure_bps,
        EVENT_PRESSURE_DIVISOR,
    )?;
    let requested = clamp_signed(
        checked_add(target, pressure_component)?,
        RATE_PPM_UNIT_DENOMINATOR,
    );
    let active = mul_div_half_away(
        requested,
        event.faction_activation_ppm,
        RATE_PPM_UNIT_DENOMINATOR,
    )?;
    let weighted = mul_div_half_away(
        active,
        fact.policy.faction_activation_weight_ppm,
        RATE_PPM_UNIT_DENOMINATOR,
    )?;
    let faction_budget = fact
        .state
        .faction_budget_units
        .min(fact.policy.faction_budget_cap_units);
    let budget_rate_ppm = if fact.synthetic_activity_units == 0 {
        0
    } else if fact.synthetic_activity_units < 0 {
        return Err(ParticipantFlowProjectionErrorV1::InvalidInput);
    } else {
        mul_div_floor(
            faction_budget,
            RATE_PPM_UNIT_DENOMINATOR,
            fact.synthetic_activity_units,
        )?
        .min(RATE_PPM_UNIT_DENOMINATOR)
    };
    mul_div_half_away(weighted, budget_rate_ppm, RATE_PPM_UNIT_DENOMINATOR)
}

fn flow_pressure(
    fact: &ParticipantFlowProjectionFactV1,
    retail_flow: i64,
    institution_flow: i64,
    faction_flow: i64,
) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    let mut value = checked_add(
        weighted_pressure(fact.policy.retail_pressure_weight_bps, retail_flow)?,
        checked_add(
            weighted_pressure(
                fact.policy.institution_pressure_weight_bps,
                institution_flow,
            )?,
            weighted_pressure(fact.policy.faction_pressure_weight_bps, faction_flow)?,
        )?,
    )?;
    if let Some(event) = fact.event {
        value = checked_add(value, event.pressure_delta_bps)?;
    }
    Ok(clamp_signed(value, fact.policy.pressure_cap_bps))
}

fn weighted_pressure(
    weight_bps: i64,
    flow_ppm: i64,
) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    mul_div_half_away(flow_ppm, weight_bps, RATE_PPM_UNIT_DENOMINATOR)
}

fn attention(
    fact: &ParticipantFlowProjectionFactV1,
    noise: i64,
) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    let mut value = checked_add(
        fact.state.retail_attention_ppm,
        checked_div(noise, EVENT_PRESSURE_DIVISOR)?,
    )?;
    if let Some(event) = fact.event {
        value = checked_add(value, event.attention_delta_ppm)?;
    }
    Ok(clamp_unit(value))
}

fn liquidity_stress(
    fact: &ParticipantFlowProjectionFactV1,
    retail_flow: i64,
    institution_flow: i64,
    faction_flow: i64,
) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    let mut value = checked_add(
        fact.policy.base_liquidity_stress_ppm,
        checked_add(
            weighted_stress(fact.policy.retail_stress_weight_ppm, retail_flow)?,
            checked_add(
                weighted_stress(fact.policy.institution_stress_weight_ppm, institution_flow)?,
                weighted_stress(fact.policy.faction_stress_weight_ppm, faction_flow)?,
            )?,
        )?,
    )?;
    if let Some(event) = fact.event {
        let event_pressure_ppm = checked_abs(mul_div_floor(
            event.pressure_delta_bps,
            1,
            EVENT_PRESSURE_DIVISOR,
        )?)?;
        value = checked_add(value, event_pressure_ppm)?;
    }
    Ok(value.min(fact.policy.stress_cap_ppm))
}

fn weighted_stress(
    weight_ppm: i64,
    flow_ppm: i64,
) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    mul_div_half_away(
        checked_abs(flow_ppm)?,
        weight_ppm,
        RATE_PPM_UNIT_DENOMINATOR,
    )
}

fn participation(base: i64, flow: i64) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    let adjusted = checked_add(base, checked_div(flow, FLOW_TARGET_DIVISOR)?)?;
    Ok(clamp_unit(adjusted))
}

fn clamp_unit(value: i64) -> i64 {
    value.clamp(0, RATE_PPM_UNIT_DENOMINATOR)
}

fn clamp_signed(value: i64, cap: i64) -> i64 {
    value.clamp(cap.saturating_neg(), cap)
}

fn checked_add(left: i64, right: i64) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    left.checked_add(right)
        .ok_or(ParticipantFlowProjectionErrorV1::Overflow)
}

fn checked_sub(left: i64, right: i64) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    left.checked_sub(right)
        .ok_or(ParticipantFlowProjectionErrorV1::Overflow)
}

fn checked_div(left: i64, right: i64) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    left.checked_div(right)
        .ok_or(ParticipantFlowProjectionErrorV1::Overflow)
}

fn checked_abs(value: i64) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    value
        .checked_abs()
        .ok_or(ParticipantFlowProjectionErrorV1::Overflow)
}

fn mul_div_half_away(
    left: i64,
    right: i64,
    denominator: i64,
) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    if denominator <= 0 {
        return Err(ParticipantFlowProjectionErrorV1::Overflow);
    }
    let product = i128::from(left)
        .checked_mul(i128::from(right))
        .ok_or(ParticipantFlowProjectionErrorV1::Overflow)?;
    let negative = product < 0;
    let magnitude = product.unsigned_abs();
    let denominator =
        u128::try_from(denominator).map_err(|_| ParticipantFlowProjectionErrorV1::Overflow)?;
    let quotient = magnitude
        .checked_div(denominator)
        .ok_or(ParticipantFlowProjectionErrorV1::Overflow)?;
    let remainder = magnitude
        .checked_rem(denominator)
        .ok_or(ParticipantFlowProjectionErrorV1::Overflow)?;
    let doubled_remainder = remainder
        .checked_mul(2)
        .ok_or(ParticipantFlowProjectionErrorV1::Overflow)?;
    let rounded = if doubled_remainder >= denominator {
        quotient
            .checked_add(1)
            .ok_or(ParticipantFlowProjectionErrorV1::Overflow)?
    } else {
        quotient
    };
    let signed = i128::try_from(rounded).map_err(|_| ParticipantFlowProjectionErrorV1::Overflow)?;
    let signed = if negative {
        signed
            .checked_neg()
            .ok_or(ParticipantFlowProjectionErrorV1::Overflow)?
    } else {
        signed
    };
    i64::try_from(signed).map_err(|_| ParticipantFlowProjectionErrorV1::Overflow)
}

fn mul_div_floor(
    left: i64,
    right: i64,
    denominator: i64,
) -> Result<i64, ParticipantFlowProjectionErrorV1> {
    if denominator <= 0 {
        return Err(ParticipantFlowProjectionErrorV1::Overflow);
    }
    let product = i128::from(left)
        .checked_mul(i128::from(right))
        .ok_or(ParticipantFlowProjectionErrorV1::Overflow)?;
    let denominator_i128 = i128::from(denominator);
    let quotient = product
        .checked_div(denominator_i128)
        .ok_or(ParticipantFlowProjectionErrorV1::Overflow)?;
    let remainder = product
        .checked_rem(denominator_i128)
        .ok_or(ParticipantFlowProjectionErrorV1::Overflow)?;
    let floor = if product < 0 && remainder != 0 {
        quotient
            .checked_sub(1)
            .ok_or(ParticipantFlowProjectionErrorV1::Overflow)?
    } else {
        quotient
    };
    i64::try_from(floor).map_err(|_| ParticipantFlowProjectionErrorV1::Overflow)
}

#[cfg(test)]
mod tests {
    use super::{
        project_participant_flow, ParticipantFlowEventFactV1, ParticipantFlowOpenFactV1,
        ParticipantFlowPolicyFactV1, ParticipantFlowProjectionFactV1, ParticipantFlowStateFactV1,
    };

    #[test]
    fn matches_java_baseline_tick_vector() {
        let result = project_participant_flow(&fact(None)).expect("projection");
        assert_metrics(&result, 0);
        assert_eq!("coverage-5e321f033676-2", result.coverage_id);
        assert_eq!(0, result.event_input_count);
    }

    #[test]
    fn matches_java_active_event_tick_vector() {
        let result = project_participant_flow(&fact(Some(event()))).expect("projection");
        assert_metrics(&result, 876);
        assert_eq!(100_043, result.faction_participation_ppm);
        assert_eq!(10_996, result.flow_pressure_bps);
        assert_eq!(650_629, result.attention_ppm);
        assert_eq!(92_083, result.liquidity_stress_ppm);
        assert_eq!(1, result.event_input_count);
    }

    #[test]
    fn negative_tick_or_short_hash_fails_closed() {
        let mut value = fact(None);
        value.tick = -1;
        assert!(project_participant_flow(&value).is_err());
        let mut value = fact(None);
        value.open.input_hash = "short".to_owned();
        assert!(project_participant_flow(&value).is_err());
    }

    #[test]
    fn institution_rebalance_rate_is_capped_by_policy() {
        let mut at_cap = fact(None);
        at_cap.state.institution_rebalance_rate_ppm = 100_000;
        let mut over_cap = at_cap.clone();
        over_cap.state.institution_rebalance_rate_ppm = 1_000_000;
        assert_eq!(
            project_participant_flow(&at_cap).expect("at cap"),
            project_participant_flow(&over_cap).expect("over cap")
        );
    }

    #[test]
    fn faction_flow_requires_activation_and_budget() {
        let mut inactive_event = event();
        inactive_event.faction_activation_ppm = 0;
        let inactive =
            project_participant_flow(&fact(Some(inactive_event))).expect("inactive event");
        assert_eq!(0, inactive.faction_flow_ppm);
        let mut no_budget_fact = fact(Some(event()));
        no_budget_fact.state.faction_budget_units = 0;
        let no_budget = project_participant_flow(&no_budget_fact).expect("no budget");
        assert_eq!(0, no_budget.faction_flow_ppm);
        let mut capped_pressure_fact = fact(Some(event()));
        capped_pressure_fact.event = Some(ParticipantFlowEventFactV1 {
            pressure_delta_bps: 100_000_000,
            ..event()
        });
        let capped = project_participant_flow(&capped_pressure_fact).expect("capped pressure");
        assert_eq!(100_000, capped.flow_pressure_bps);
    }

    #[test]
    fn checked_overflow_is_explicit() {
        let mut value = fact(None);
        value.state.institution_target_exposure_ppm = i64::MAX;
        value.state.institution_valuation_gap_ppm = i64::MAX;
        assert_eq!(
            Err(super::ParticipantFlowProjectionErrorV1::Overflow),
            project_participant_flow(&value)
        );
    }

    fn assert_metrics(result: &super::ParticipantFlowMetricsV1, faction_flow: i64) {
        assert_eq!(179_316, result.retail_flow_ppm);
        assert_eq!(23_957, result.institution_flow_ppm);
        assert_eq!(faction_flow, result.faction_flow_ppm);
        assert_eq!(308_965, result.retail_participation_ppm);
        assert_eq!(401_197, result.institution_participation_ppm);
        if faction_flow == 0 {
            assert_eq!(100_000, result.faction_participation_ppm);
            assert_eq!(993, result.flow_pressure_bps);
            assert_eq!(600_629, result.attention_ppm);
            assert_eq!(91_852, result.liquidity_stress_ppm);
        }
    }

    fn fact(event: Option<ParticipantFlowEventFactV1>) -> ParticipantFlowProjectionFactV1 {
        ParticipantFlowProjectionFactV1 {
            open: ParticipantFlowOpenFactV1 {
                input_hash: format!("5e321f033676{}", "0".repeat(52)),
                instrument_id: "stock-001".to_owned(),
                day_id: 0,
                retail_participation_ppm: 300_000,
                institution_participation_ppm: 400_000,
                faction_participation_ppm: 100_000,
            },
            state: ParticipantFlowStateFactV1 {
                retail_attention_ppm: 600_000,
                retail_sentiment_ppm: 400_000,
                institution_valuation_gap_ppm: -200_000,
                institution_target_exposure_ppm: 800_000,
                institution_rebalance_rate_ppm: 0,
                faction_budget_units: 5_000,
                faction_strategic_target_ppm: 750_000,
                faction_strategic_pressure_bps: 25_000,
            },
            policy: ParticipantFlowPolicyFactV1 {
                policy_hash: "02e6479b5a6bb2235adff698a8fd4c096886a41dd5a0673dc64e6a3d417b0ea3"
                    .to_owned(),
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
            },
            event,
            tick: 2,
            synthetic_activity_units: 1_000_000,
        }
    }

    fn event() -> ParticipantFlowEventFactV1 {
        ParticipantFlowEventFactV1 {
            attention_delta_ppm: 50_000,
            pressure_delta_bps: 10_000,
            faction_activation_ppm: 1_000_000,
        }
    }
}
