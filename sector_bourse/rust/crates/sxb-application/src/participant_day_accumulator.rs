//! 参与者策略模型的收盘日累积规则。
//!
//! 职责：按有序 tick 观察汇总注意力、机构/势力流量和事件压力，并生成下一游戏日状态。
//! 边界：只消费显式整数事实，不读取市场、账户、订单、持久化或游戏 API。

use sxb_types::{RATE_BPS_MAX_MINOR_UNITS, RATE_PPM_MAX, RATE_PPM_UNIT_DENOMINATOR};

const FLOW_TARGET_DIVISOR: i64 = 20;

/// 日累积输入、算术或聚合结果不合法。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ParticipantDayAccumulationErrorV1 {
    /// 一个完整交易日必须至少包含一个条目。
    EmptyEntries,
    /// 受检整数运算溢出。
    Overflow,
}

impl ParticipantDayAccumulationErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::EmptyEntries => "SXB-PARTICIPANT-DAY-EMPTY",
            Self::Overflow => "SXB-PARTICIPANT-DAY-OVERFLOW",
        }
    }
}

/// 一个有序 tick 观察参与日累积的字段。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ParticipantDayAccumulationEntryFactV1 {
    /// tick 注意力 ppm。
    pub attention_ppm: i64,
    /// tick 机构流 ppm。
    pub institution_flow_ppm: i64,
    /// tick 势力流 ppm。
    pub faction_flow_ppm: i64,
    /// 可选事件压力增量，单位 bps 原始单位。
    pub event_pressure_delta_bps: Option<i64>,
}

/// 策略中参与日累积的稳定字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantDayAccumulationPolicyFactV1 {
    /// 参与者模型版本。
    pub participant_model_version: String,
    /// 外部资金流影响系数，单位 ppm。
    pub external_flow_influence_ppm: i64,
    /// 机构再平衡速率上限，单位 ppm。
    pub institution_rebalance_rate_cap_ppm: i64,
    /// 势力预算上限，单位数量。
    pub faction_budget_cap_units: i64,
    /// 策略哈希。
    pub policy_hash: String,
}

/// 开盘参与者在日累积中保留或读取的状态字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantDayAccumulationOpeningStateFactV1 {
    /// 标的身份。
    pub instrument_id: String,
    /// 开盘游戏日。
    pub day_id: i64,
    /// 状态版本。
    pub state_version: i64,
    /// 来源 generation。
    pub source_generation: String,
    /// 开盘零售情绪，单位 ppm。
    pub retail_sentiment_ppm: i64,
    /// 机构估值缺口，单位 ppm。
    pub institution_valuation_gap_ppm: i64,
    /// 机构目标敞口，单位 ppm。
    pub institution_target_exposure_ppm: i64,
    /// 机构再平衡速率，单位 ppm。
    pub institution_rebalance_rate_ppm: i64,
    /// 势力预算，单位数量。
    pub faction_budget_units: i64,
    /// 势力战略目标，单位 ppm。
    pub faction_strategic_target_ppm: i64,
    /// 势力战略压力，单位 bps 原始单位。
    pub faction_strategic_pressure_bps: i64,
    /// 外部储蓄率，单位 ppm。
    pub external_savings_rate_ppm: i64,
    /// 外部提取率，单位 ppm。
    pub external_withdrawal_rate_ppm: i64,
}

/// 完成日累积后的下一游戏日参与者状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantDayAccumulatedStateV1 {
    /// 标的身份。
    pub instrument_id: String,
    /// 下一游戏日。
    pub day_id: i64,
    /// 下一状态版本。
    pub state_version: i64,
    /// 参与者模型版本。
    pub participant_model_version: String,
    /// 来源 generation。
    pub source_generation: String,
    /// 平均零售注意力，单位 ppm。
    pub retail_attention_ppm: i64,
    /// 更新后的零售情绪，单位 ppm。
    pub retail_sentiment_ppm: i64,
    /// 保留的机构估值缺口，单位 ppm。
    pub institution_valuation_gap_ppm: i64,
    /// 更新后的机构目标敞口，单位 ppm。
    pub institution_target_exposure_ppm: i64,
    /// 保留的机构再平衡速率，单位 ppm。
    pub institution_rebalance_rate_ppm: i64,
    /// 保留的势力预算。
    pub faction_budget_units: i64,
    /// 更新后的势力战略目标，单位 ppm。
    pub faction_strategic_target_ppm: i64,
    /// 更新后的势力战略压力，单位 bps 原始单位。
    pub faction_strategic_pressure_bps: i64,
    /// 保留的外部储蓄率，单位 ppm。
    pub external_savings_rate_ppm: i64,
    /// 保留的外部提取率，单位 ppm。
    pub external_withdrawal_rate_ppm: i64,
    /// 策略哈希。
    pub policy_hash: String,
}

/// 将完整交易日的条目聚合为下一游戏日策略状态。
pub fn accumulate_participant_day(
    opening: &ParticipantDayAccumulationOpeningStateFactV1,
    policy: &ParticipantDayAccumulationPolicyFactV1,
    entries: &[ParticipantDayAccumulationEntryFactV1],
) -> Result<ParticipantDayAccumulatedStateV1, ParticipantDayAccumulationErrorV1> {
    if entries.is_empty() {
        return Err(ParticipantDayAccumulationErrorV1::EmptyEntries);
    }
    let mut attention_total = 0_i64;
    let mut institution_flow_total = 0_i64;
    let mut faction_flow_total = 0_i64;
    let mut event_pressure_total = 0_i64;
    for entry in entries {
        attention_total = checked_add(attention_total, entry.attention_ppm)?;
        institution_flow_total = checked_add(institution_flow_total, entry.institution_flow_ppm)?;
        faction_flow_total = checked_add(faction_flow_total, entry.faction_flow_ppm)?;
        if let Some(pressure) = entry.event_pressure_delta_bps {
            event_pressure_total = checked_add(event_pressure_total, pressure)?;
        }
    }
    let count =
        i64::try_from(entries.len()).map_err(|_| ParticipantDayAccumulationErrorV1::Overflow)?;
    let average_attention = checked_div(attention_total, count)?;
    let average_institution_flow = checked_div(institution_flow_total, count)?;
    let average_faction_flow = checked_div(faction_flow_total, count)?;
    let average_event_pressure = checked_div(event_pressure_total, count)?;
    let external_delta = opening
        .external_savings_rate_ppm
        .checked_sub(opening.external_withdrawal_rate_ppm)
        .ok_or(ParticipantDayAccumulationErrorV1::Overflow)?;
    let scaled_external_delta = mul_div_half_away(
        external_delta,
        policy.external_flow_influence_ppm,
        RATE_PPM_UNIT_DENOMINATOR,
    )?;
    let sentiment = clamp_signed(
        checked_add(opening.retail_sentiment_ppm, scaled_external_delta)?,
        RATE_PPM_MAX,
    );
    let institution_increment = checked_div(average_institution_flow, FLOW_TARGET_DIVISOR)?;
    let target = clamp_unit(checked_add(
        opening.institution_target_exposure_ppm,
        institution_increment,
    )?);
    let faction_increment = checked_div(average_faction_flow, FLOW_TARGET_DIVISOR)?;
    let strategic_target = clamp_unit(checked_add(
        opening.faction_strategic_target_ppm,
        faction_increment,
    )?);
    let strategic_pressure = clamp_signed(
        checked_add(
            opening.faction_strategic_pressure_bps,
            average_event_pressure,
        )?,
        RATE_BPS_MAX_MINOR_UNITS,
    );
    let rebalance_rate = opening
        .institution_rebalance_rate_ppm
        .min(policy.institution_rebalance_rate_cap_ppm);
    let faction_budget = opening
        .faction_budget_units
        .min(policy.faction_budget_cap_units);
    Ok(ParticipantDayAccumulatedStateV1 {
        instrument_id: opening.instrument_id.clone(),
        day_id: checked_add(opening.day_id, 1)?,
        state_version: checked_add(opening.state_version, 1)?,
        participant_model_version: policy.participant_model_version.clone(),
        source_generation: opening.source_generation.clone(),
        retail_attention_ppm: average_attention.clamp(0, RATE_PPM_UNIT_DENOMINATOR),
        retail_sentiment_ppm: sentiment,
        institution_valuation_gap_ppm: opening.institution_valuation_gap_ppm,
        institution_target_exposure_ppm: target,
        institution_rebalance_rate_ppm: rebalance_rate,
        faction_budget_units: faction_budget,
        faction_strategic_target_ppm: strategic_target,
        faction_strategic_pressure_bps: strategic_pressure,
        external_savings_rate_ppm: opening.external_savings_rate_ppm,
        external_withdrawal_rate_ppm: opening.external_withdrawal_rate_ppm,
        policy_hash: policy.policy_hash.clone(),
    })
}

fn checked_add(left: i64, right: i64) -> Result<i64, ParticipantDayAccumulationErrorV1> {
    left.checked_add(right)
        .ok_or(ParticipantDayAccumulationErrorV1::Overflow)
}

fn checked_div(left: i64, right: i64) -> Result<i64, ParticipantDayAccumulationErrorV1> {
    left.checked_div(right)
        .ok_or(ParticipantDayAccumulationErrorV1::Overflow)
}

fn clamp_unit(value: i64) -> i64 {
    value.clamp(0, RATE_PPM_UNIT_DENOMINATOR)
}

fn clamp_signed(value: i64, cap: i64) -> i64 {
    value.clamp(cap.saturating_neg(), cap)
}

fn mul_div_half_away(
    left: i64,
    right: i64,
    denominator: i64,
) -> Result<i64, ParticipantDayAccumulationErrorV1> {
    if denominator <= 0 {
        return Err(ParticipantDayAccumulationErrorV1::Overflow);
    }
    let product = i128::from(left)
        .checked_mul(i128::from(right))
        .ok_or(ParticipantDayAccumulationErrorV1::Overflow)?;
    if product < i128::from(i64::MIN) || product > i128::from(i64::MAX) {
        return Err(ParticipantDayAccumulationErrorV1::Overflow);
    }
    let negative = product < 0;
    let magnitude = product.unsigned_abs();
    let denominator =
        u128::try_from(denominator).map_err(|_| ParticipantDayAccumulationErrorV1::Overflow)?;
    let quotient = magnitude
        .checked_div(denominator)
        .ok_or(ParticipantDayAccumulationErrorV1::Overflow)?;
    let remainder = magnitude
        .checked_rem(denominator)
        .ok_or(ParticipantDayAccumulationErrorV1::Overflow)?;
    let doubled_remainder = remainder
        .checked_mul(2)
        .ok_or(ParticipantDayAccumulationErrorV1::Overflow)?;
    let rounded = if doubled_remainder >= denominator {
        quotient
            .checked_add(1)
            .ok_or(ParticipantDayAccumulationErrorV1::Overflow)?
    } else {
        quotient
    };
    let signed =
        i128::try_from(rounded).map_err(|_| ParticipantDayAccumulationErrorV1::Overflow)?;
    let signed = if negative {
        signed
            .checked_neg()
            .ok_or(ParticipantDayAccumulationErrorV1::Overflow)?
    } else {
        signed
    };
    i64::try_from(signed).map_err(|_| ParticipantDayAccumulationErrorV1::Overflow)
}

#[cfg(test)]
mod tests {
    use super::{
        accumulate_participant_day, ParticipantDayAccumulationEntryFactV1,
        ParticipantDayAccumulationErrorV1, ParticipantDayAccumulationOpeningStateFactV1,
        ParticipantDayAccumulationPolicyFactV1,
    };

    #[test]
    fn matches_java_cross_language_full_state_vector() {
        let result = accumulate_participant_day(&opening(), &policy(), &entries())
            .expect("accumulated state");
        assert_eq!("stock-001", result.instrument_id);
        assert_eq!(1, result.day_id);
        assert_eq!(1, result.state_version);
        assert_eq!("participant-flow-v1", result.participant_model_version);
        assert_eq!("0000000001", result.source_generation);
        assert_eq!(600_261, result.retail_attention_ppm);
        assert_eq!(475_000, result.retail_sentiment_ppm);
        assert_eq!(-200_000, result.institution_valuation_gap_ppm);
        assert_eq!(801_025, result.institution_target_exposure_ppm);
        assert_eq!(100_000, result.institution_rebalance_rate_ppm);
        assert_eq!(10_000, result.faction_budget_units);
        assert_eq!(750_043, result.faction_strategic_target_ppm);
        assert_eq!(15_000, result.faction_strategic_pressure_bps);
        assert_eq!(200_000, result.external_savings_rate_ppm);
        assert_eq!(50_000, result.external_withdrawal_rate_ppm);
        assert_eq!(
            "fb5fdf4424dcfec7bfab90902f0ef245d4cfac3b85a84dd9663b6c246d670b0a",
            result.policy_hash
        );
    }

    #[test]
    fn empty_day_fails_closed() {
        assert_eq!(
            Err(ParticipantDayAccumulationErrorV1::EmptyEntries),
            accumulate_participant_day(&opening(), &policy(), &[])
        );
    }

    #[test]
    fn checked_overflow_is_explicit() {
        let mut entries = entries();
        entries[0].attention_ppm = i64::MAX;
        entries[1].attention_ppm = 1;
        assert_eq!(
            Err(ParticipantDayAccumulationErrorV1::Overflow),
            accumulate_participant_day(&opening(), &policy(), &entries)
        );
    }

    fn opening() -> ParticipantDayAccumulationOpeningStateFactV1 {
        ParticipantDayAccumulationOpeningStateFactV1 {
            instrument_id: "stock-001".to_owned(),
            day_id: 0,
            state_version: 0,
            source_generation: "0000000001".to_owned(),
            retail_sentiment_ppm: 400_000,
            institution_valuation_gap_ppm: -200_000,
            institution_target_exposure_ppm: 800_000,
            institution_rebalance_rate_ppm: 100_000,
            faction_budget_units: 10_000,
            faction_strategic_target_ppm: 750_000,
            faction_strategic_pressure_bps: 25_000,
            external_savings_rate_ppm: 200_000,
            external_withdrawal_rate_ppm: 50_000,
        }
    }

    fn policy() -> ParticipantDayAccumulationPolicyFactV1 {
        ParticipantDayAccumulationPolicyFactV1 {
            participant_model_version: "participant-flow-v1".to_owned(),
            external_flow_influence_ppm: 500_000,
            institution_rebalance_rate_cap_ppm: 100_000,
            faction_budget_cap_units: 10_000,
            policy_hash: "fb5fdf4424dcfec7bfab90902f0ef245d4cfac3b85a84dd9663b6c246d670b0a"
                .to_owned(),
        }
    }

    fn entries() -> Vec<ParticipantDayAccumulationEntryFactV1> {
        vec![
            ParticipantDayAccumulationEntryFactV1 {
                attention_ppm: 600_891,
                institution_flow_ppm: 6_269,
                faction_flow_ppm: 876,
                event_pressure_delta_bps: Some(10_000),
            },
            ParticipantDayAccumulationEntryFactV1 {
                attention_ppm: 599_631,
                institution_flow_ppm: 34_750,
                faction_flow_ppm: 876,
                event_pressure_delta_bps: Some(-30_000),
            },
        ]
    }
}
