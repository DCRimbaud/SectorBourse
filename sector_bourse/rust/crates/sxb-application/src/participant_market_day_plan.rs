//! 参与者市场开盘前的日初状态转移与稳定身份规划（participant-flow-v3）。
//!
//! 职责：按有限记忆衰减上一日情绪、关注度、机构估值缺口与冲突压力；合并当前公开
//! 事件；在注意力高时允许情绪正反馈，再由机构估值缺口生成多日目标敞口，最后推进
//! 状态版本并派生开盘/tick 稳定身份。
//! 边界：只消费显式整数与哈希事实，不读取游戏、市场报价、账户、订单或持久化状态。
//! 兼容：v3 不增加持久结构字段，旧档 v2 状态仍按原字段读取；升级后只在下一市场日
//! 以当前字段重新计算 v3 状态，不伪造旧日历史，也不改动已有快照哈希。

use sha2::{Digest, Sha256};
use sxb_types::{RATE_BPS_MAX_MINOR_UNITS, RATE_PPM_MAX, RATE_PPM_UNIT_DENOMINATOR};

const NEUTRAL_EXPOSURE_PPM: i64 = 500_000;
const BASE_REBALANCE_RATE_PPM: i64 = 100_000;
const BASE_FACTION_TARGET_PPM: i64 = 500_000;
const OPEN_RETAIL_PARTICIPATION_PPM: i64 = 300_000;
const OPEN_INSTITUTION_PARTICIPATION_PPM: i64 = 400_000;
const OPEN_FACTION_PARTICIPATION_PPM: i64 = 100_000;
const SHARE_BUDGET_DIVISOR: i64 = 100;
const SENTIMENT_PRESSURE_DIVISOR: i64 = 100;
const VALUATION_PRESSURE_DIVISOR: i64 = 200;
const EXPOSURE_PRESSURE_DIVISOR: i64 = 400;
const REBALANCE_ATTENTION_DIVISOR: i64 = 10;
const FACTION_TARGET_ACTIVATION_DIVISOR: i64 = 2;
/// 零售关注度每个缺失市场日保留 3/4，形成数日而非当日的消息记忆。
const ATTENTION_RETENTION_NUMERATOR: i64 = 3;
/// 零售关注度保留率分母。
const ATTENTION_RETENTION_DENOMINATOR: i64 = 4;
/// 机构估值缺口每个市场日保留 7/8，表达有限套利下的缓慢再定价。
const VALUATION_RETENTION_NUMERATOR: i64 = 7;
/// 机构估值缺口保留率分母。
const VALUATION_RETENTION_DENOMINATOR: i64 = 8;
/// 势力战略压力每个市场日保留 7/8，避免事件结束后瞬间消失。
const FACTION_RETENTION_NUMERATOR: i64 = 7;
/// 势力战略压力保留率分母。
const FACTION_RETENTION_DENOMINATOR: i64 = 8;
/// 强情绪对关注度的附加显著度除数；情绪越高，越多人继续关注。
const SENTIMENT_SALIENCE_DIVISOR: i64 = 8;
/// 注意力放大已有情绪的定点分母；上限由后续夹紧保证无溢出、无无限反馈。
const SENTIMENT_HERDING_DIVISOR: i64 = 4_000_000;
/// 估值缺口到机构目标敞口的缩放除数，保持估值与仓位同向且可解释。
const TARGET_EXPOSURE_GAP_DIVISOR: i64 = 2;
/// 状态衰减最多迭代市场日数；超过该值在定点精度下已收敛至稳定边界。
const MAX_DECAY_STEPS: i64 = 512;

/// 参与者日初规划输入或算术结果不合法。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ParticipantMarketDayPlanErrorV1 {
    /// 日期、标识、哈希、策略版本或比率越界。
    InvalidInput,
    /// 受检整数运算溢出。
    Overflow,
}

impl ParticipantMarketDayPlanErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput => "SXB-PARTICIPANT-DAY-INPUT",
            Self::Overflow => "SXB-PARTICIPANT-DAY-OVERFLOW",
        }
    }
}

/// 上一日参与者流状态中参与日初递推的字段。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ParticipantPreviousFlowStateFactV1 {
    /// 上一状态版本。
    pub state_version: i64,
    /// 上一日零售注意力。
    pub retail_attention_ppm: i64,
    /// 上一日零售情绪。
    pub retail_sentiment_ppm: i64,
    /// 上一日机构估值缺口。
    pub institution_valuation_gap_ppm: i64,
    /// 上一日势力战略压力。
    pub faction_strategic_pressure_bps: i64,
}

/// 上一市场日参与者上下文中参与日初递推的字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantPreviousMarketContextFactV1 {
    /// 上一市场日。
    pub open_day_id: i64,
    /// 上一市场日工具状态版本。
    pub instrument_state_version: i64,
    /// 上一上下文哈希。
    pub context_hash: String,
    /// 上一参与者流状态。
    pub state: ParticipantPreviousFlowStateFactV1,
}

/// 当前日已解释公开事件增量。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ParticipantMarketEventFactV1 {
    /// 注意力增量。
    pub attention_delta_ppm: i64,
    /// 压力增量。
    pub pressure_delta_bps: i64,
    /// 势力资金激活比例。
    pub faction_activation_ppm: i64,
    /// 流动性压力增量。
    pub liquidity_reduction_ppm: i64,
}

/// 参与者日初规划完整输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantMarketDayPlanFactV1 {
    /// 十位数字源生成号。
    pub generation_id: String,
    /// 规范工具标识。
    pub instrument_id: String,
    /// 当前市场日。
    pub day_id: i64,
    /// 公司总股本或合成基础数量。
    pub shares_outstanding_units: i64,
    /// 调用方显式提供的前一日摘要哈希。
    pub previous_day_summary_hash: Option<String>,
    /// 可选上一市场日参与者上下文。
    pub previous_context: Option<ParticipantPreviousMarketContextFactV1>,
    /// 可选当日事件增量。
    pub event: Option<ParticipantMarketEventFactV1>,
}

/// 日初规划输出；Java 只按这些原始字段重建共享 DTO。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantMarketDayPlanProjectionV1 {
    /// 新参与者状态版本。
    pub state_version: i64,
    /// 新零售注意力。
    pub retail_attention_ppm: i64,
    /// 新零售情绪。
    pub retail_sentiment_ppm: i64,
    /// 新机构估值缺口。
    pub institution_valuation_gap_ppm: i64,
    /// 新机构目标敞口。
    pub institution_target_exposure_ppm: i64,
    /// 新机构再平衡速率。
    pub institution_rebalance_rate_ppm: i64,
    /// 新势力策略活动预算。
    pub faction_budget_units: i64,
    /// 新势力战略目标。
    pub faction_strategic_target_ppm: i64,
    /// 新势力战略压力。
    pub faction_strategic_pressure_bps: i64,
    /// 新外部储蓄率。
    pub external_savings_rate_ppm: i64,
    /// 新外部提现率。
    pub external_withdrawal_rate_ppm: i64,
    /// 新工具状态版本。
    pub instrument_state_version: i64,
    /// 开盘输入最终使用的可选前日摘要哈希。
    pub prior_summary_hash: Option<String>,
    /// 稳定开盘输入 ID。
    pub open_input_id: String,
    /// 稳定 tick 输入 ID。
    pub tick_input_id: String,
    /// 开盘零售活动增量。
    pub open_retail_activity_delta_ppm: i64,
    /// 开盘机构活动增量。
    pub open_institution_activity_delta_ppm: i64,
    /// 开盘势力活动增量。
    pub open_faction_activity_delta_ppm: i64,
    /// 开盘零售参与度。
    pub open_retail_participation_ppm: i64,
    /// 开盘机构参与度。
    pub open_institution_participation_ppm: i64,
    /// 开盘势力参与度。
    pub open_faction_participation_ppm: i64,
    /// 开盘外部资金流压力。
    pub open_external_flow_pressure_bps: i64,
    /// 开盘注意力。
    pub open_attention_ppm: i64,
    /// 开盘流动性压力。
    pub open_liquidity_stress_ppm: i64,
    /// 开盘借券供给提示数量。
    pub open_borrow_supply_hint_units: i64,
}

/// 计算一个市场日的参与者流状态与开盘原始投影。
///
/// 递推只读取调用方给出的前日快照、日期间隔和当日公开事件：关注度与情绪先按
/// 有限记忆衰减，再加入事件、注意力显著度和有界羊群反馈；机构估值缺口慢衰减并
/// 派生目标敞口与再平衡速率；势力压力合并事件后夹紧在规范 `RateBps` 内。所有
/// 加法、乘除和取绝对值都使用受检运算或足够宽的中间值，结果按公开值域夹紧，
/// 任一非法输入、倒退日期或溢出都整批拒绝，不返回部分状态。函数不读取时钟、
/// 游戏对象或持久化，也不改写前日上下文；调用方负责把返回值连同版本号和哈希
/// 一起提交到下一日上下文。
pub fn prepare_participant_market_day_plan(
    fact: &ParticipantMarketDayPlanFactV1,
) -> Result<ParticipantMarketDayPlanProjectionV1, ParticipantMarketDayPlanErrorV1> {
    let metric = MetricFact::validate(fact)?;
    let (previous_attention, previous_sentiment, previous_valuation_gap, previous_faction_pressure) =
        match &fact.previous_context {
            Some(context) => (
                decay_by_ratio(
                    context.state.retail_attention_ppm,
                    metric.gap_days,
                    ATTENTION_RETENTION_NUMERATOR,
                    ATTENTION_RETENTION_DENOMINATOR,
                )?,
                decay_by_ratio(
                    context.state.retail_sentiment_ppm,
                    metric.gap_days,
                    ATTENTION_RETENTION_NUMERATOR,
                    ATTENTION_RETENTION_DENOMINATOR,
                )?,
                decay_by_ratio(
                    context.state.institution_valuation_gap_ppm,
                    metric.gap_days,
                    VALUATION_RETENTION_NUMERATOR,
                    VALUATION_RETENTION_DENOMINATOR,
                )?,
                decay_by_ratio(
                    context.state.faction_strategic_pressure_bps,
                    metric.gap_days,
                    FACTION_RETENTION_NUMERATOR,
                    FACTION_RETENTION_DENOMINATOR,
                )?,
            ),
            None => (0, 0, 0, 0),
        };
    let state_version = match &fact.previous_context {
        Some(context) => checked_add(context.state.state_version, metric.gap_days)?,
        None => 1,
    };
    let instrument_state_version = match &fact.previous_context {
        Some(context) => checked_add(context.instrument_state_version, metric.gap_days)?,
        None => 1,
    };
    let (attention, pressure, activation, liquidity_stress) = match fact.event {
        Some(event) => (
            event.attention_delta_ppm,
            event.pressure_delta_bps,
            event.faction_activation_ppm,
            event.liquidity_reduction_ppm,
        ),
        None => (0, 0, 0, 0),
    };
    // 注意力与情绪采用有限记忆：没有新消息时逐步衰减，但不会一天清零。强关注会
    // 放大既有情绪，形成现实市场常见的羊群反馈；所有反馈项都有界并在下一步夹紧。
    let sentiment_salience =
        checked_div(checked_abs(previous_sentiment)?, SENTIMENT_SALIENCE_DIVISOR)?;
    let retail_attention = clamp_unit(checked_add(
        checked_add(previous_attention, attention)?,
        sentiment_salience,
    )?);
    let sentiment_herding = mul_div_floor(
        previous_sentiment,
        previous_attention,
        SENTIMENT_HERDING_DIVISOR,
    )?;
    let retail_sentiment = clamp_signed_ppm(checked_add(
        checked_add(previous_sentiment, sentiment_herding)?,
        checked_div(pressure, SENTIMENT_PRESSURE_DIVISOR)?,
    )?);
    let valuation_gap = clamp_signed_ppm(checked_add(
        previous_valuation_gap,
        checked_div(pressure, VALUATION_PRESSURE_DIVISOR)?,
    )?);
    // 机构目标敞口由持续估值缺口派生，而不是只跟随当天新闻；估值缺口每次衰减
    // 7/8，使机构多日分批再平衡，体现真实资金的反应不足与有限套利。
    let target_exposure = clamp_unit(checked_add(
        NEUTRAL_EXPOSURE_PPM,
        checked_div(valuation_gap, TARGET_EXPOSURE_GAP_DIVISOR)?,
    )?);
    let rebalance_rate = clamp_unit(checked_add(
        BASE_REBALANCE_RATE_PPM,
        checked_div(attention, REBALANCE_ATTENTION_DIVISOR)?,
    )?);
    let faction_budget_units =
        checked_div(fact.shares_outstanding_units, SHARE_BUDGET_DIVISOR)?.max(1);
    let faction_target = clamp_unit(checked_add(
        BASE_FACTION_TARGET_PPM,
        checked_div(activation, FACTION_TARGET_ACTIVATION_DIVISOR)?,
    )?);
    let faction_pressure = checked_add(previous_faction_pressure, pressure)?
        .clamp(-RATE_BPS_MAX_MINOR_UNITS, RATE_BPS_MAX_MINOR_UNITS);
    let external_savings = clamp_unit(checked_div(pressure.max(0), EXPOSURE_PRESSURE_DIVISOR)?);
    let withdrawal_magnitude = pressure
        .min(0)
        .checked_neg()
        .ok_or(ParticipantMarketDayPlanErrorV1::Overflow)?;
    let external_withdrawal = clamp_unit(checked_div(
        withdrawal_magnitude,
        EXPOSURE_PRESSURE_DIVISOR,
    )?);
    let prior_summary_hash = fact.previous_day_summary_hash.clone().or_else(|| {
        fact.previous_context
            .as_ref()
            .map(|context| context.context_hash.clone())
    });
    let day_text = fact.day_id.to_string();
    let open_input_id = stable_id(
        "participant-open",
        &[&fact.generation_id, &fact.instrument_id, day_text.as_str()],
    );
    let tick_input_id = stable_id(
        "participant-tick",
        &[
            &fact.generation_id,
            &fact.instrument_id,
            day_text.as_str(),
            "0",
        ],
    );
    Ok(ParticipantMarketDayPlanProjectionV1 {
        state_version,
        retail_attention_ppm: retail_attention,
        retail_sentiment_ppm: retail_sentiment,
        institution_valuation_gap_ppm: valuation_gap,
        institution_target_exposure_ppm: target_exposure,
        institution_rebalance_rate_ppm: rebalance_rate,
        faction_budget_units,
        faction_strategic_target_ppm: faction_target,
        faction_strategic_pressure_bps: faction_pressure,
        external_savings_rate_ppm: external_savings,
        external_withdrawal_rate_ppm: external_withdrawal,
        instrument_state_version,
        prior_summary_hash,
        open_input_id,
        tick_input_id,
        open_retail_activity_delta_ppm: clamp_signed_ppm(attention),
        open_institution_activity_delta_ppm: clamp_signed_ppm(checked_div(
            pressure,
            SENTIMENT_PRESSURE_DIVISOR,
        )?),
        open_faction_activity_delta_ppm: clamp_signed_ppm(activation),
        open_retail_participation_ppm: OPEN_RETAIL_PARTICIPATION_PPM,
        open_institution_participation_ppm: OPEN_INSTITUTION_PARTICIPATION_PPM,
        open_faction_participation_ppm: OPEN_FACTION_PARTICIPATION_PPM,
        open_external_flow_pressure_bps: pressure,
        open_attention_ppm: clamp_unit(attention),
        open_liquidity_stress_ppm: clamp_unit(liquidity_stress),
        open_borrow_supply_hint_units: faction_budget_units,
    })
}

#[derive(Clone, Copy)]
struct MetricFact {
    gap_days: i64,
}

impl MetricFact {
    fn validate(
        fact: &ParticipantMarketDayPlanFactV1,
    ) -> Result<Self, ParticipantMarketDayPlanErrorV1> {
        if !valid_generation_id(&fact.generation_id)
            || !valid_instrument_id(&fact.instrument_id)
            || fact.day_id < 0
            || fact.shares_outstanding_units <= 0
            || fact
                .previous_day_summary_hash
                .as_deref()
                .is_some_and(|hash| !is_hash_ref(hash))
            || fact.event.is_some_and(|event| !valid_event(event))
        {
            return Err(ParticipantMarketDayPlanErrorV1::InvalidInput);
        }
        let gap_days = match &fact.previous_context {
            Some(context) => {
                if !valid_previous_context(context) || fact.day_id <= context.open_day_id {
                    return Err(ParticipantMarketDayPlanErrorV1::InvalidInput);
                }
                fact.day_id
                    .checked_sub(context.open_day_id)
                    .ok_or(ParticipantMarketDayPlanErrorV1::Overflow)?
            }
            None => 1,
        };
        Ok(Self { gap_days })
    }
}

fn valid_previous_context(context: &ParticipantPreviousMarketContextFactV1) -> bool {
    context.open_day_id >= 0
        && context.instrument_state_version >= 0
        && is_hash_ref(&context.context_hash)
        && context.state.state_version >= 0
        && (0..=RATE_PPM_UNIT_DENOMINATOR).contains(&context.state.retail_attention_ppm)
        && (-RATE_PPM_MAX..=RATE_PPM_MAX).contains(&context.state.retail_sentiment_ppm)
        && (-RATE_PPM_MAX..=RATE_PPM_MAX).contains(&context.state.institution_valuation_gap_ppm)
        && (-RATE_BPS_MAX_MINOR_UNITS..=RATE_BPS_MAX_MINOR_UNITS)
            .contains(&context.state.faction_strategic_pressure_bps)
}

fn valid_event(event: ParticipantMarketEventFactV1) -> bool {
    (-RATE_PPM_MAX..=RATE_PPM_MAX).contains(&event.attention_delta_ppm)
        && (-RATE_BPS_MAX_MINOR_UNITS..=RATE_BPS_MAX_MINOR_UNITS)
            .contains(&event.pressure_delta_bps)
        && (0..=RATE_PPM_UNIT_DENOMINATOR).contains(&event.faction_activation_ppm)
        && (0..=RATE_PPM_UNIT_DENOMINATOR).contains(&event.liquidity_reduction_ppm)
}

fn decay_by_ratio(
    value: i64,
    days: i64,
    numerator: i64,
    denominator: i64,
) -> Result<i64, ParticipantMarketDayPlanErrorV1> {
    // 使用 i128 中间值逐日按固定分数衰减，全程有界且对负值保持同一方向。
    let mut result = i128::from(value);
    for _ in 0..days.clamp(0, MAX_DECAY_STEPS) {
        if result == 0 {
            break;
        }
        result = result
            .checked_mul(i128::from(numerator))
            .ok_or(ParticipantMarketDayPlanErrorV1::Overflow)?
            .checked_div(i128::from(denominator))
            .ok_or(ParticipantMarketDayPlanErrorV1::Overflow)?;
    }
    i64::try_from(result).map_err(|_| ParticipantMarketDayPlanErrorV1::Overflow)
}

fn clamp_unit(value: i64) -> i64 {
    value.clamp(0, RATE_PPM_UNIT_DENOMINATOR)
}

fn clamp_signed_ppm(value: i64) -> i64 {
    value.clamp(-RATE_PPM_MAX, RATE_PPM_MAX)
}

fn stable_id(prefix: &str, parts: &[&str]) -> String {
    let mut digest = Sha256::new();
    digest.update(prefix.as_bytes());
    for part in parts {
        digest.update(b"|");
        digest.update(part.as_bytes());
    }
    let bytes = digest.finalize();
    format!("{prefix}-{}", lower_hex(&bytes[..12]))
}

fn lower_hex(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(bytes.len().saturating_mul(2));
    for byte in bytes {
        output.push(char::from(HEX[usize::from(byte >> 4)]));
        output.push(char::from(HEX[usize::from(byte & 0x0f)]));
    }
    output
}

fn valid_generation_id(value: &str) -> bool {
    value.len() == 10 && value.bytes().all(|byte| byte.is_ascii_digit())
}

fn valid_instrument_id(value: &str) -> bool {
    let bytes = value.as_bytes();
    let Some(first) = bytes.first() else {
        return false;
    };
    bytes.len() <= 64
        && first.is_ascii_lowercase()
        && bytes[1..].iter().all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(*byte, b'_' | b'.' | b':' | b'-')
        })
}

fn is_hash_ref(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn checked_add(left: i64, right: i64) -> Result<i64, ParticipantMarketDayPlanErrorV1> {
    left.checked_add(right)
        .ok_or(ParticipantMarketDayPlanErrorV1::Overflow)
}

fn checked_div(left: i64, right: i64) -> Result<i64, ParticipantMarketDayPlanErrorV1> {
    left.checked_div(right)
        .ok_or(ParticipantMarketDayPlanErrorV1::Overflow)
}

fn checked_abs(value: i64) -> Result<i64, ParticipantMarketDayPlanErrorV1> {
    value
        .checked_abs()
        .ok_or(ParticipantMarketDayPlanErrorV1::Overflow)
}

fn mul_div_floor(
    left: i64,
    right: i64,
    denominator: i64,
) -> Result<i64, ParticipantMarketDayPlanErrorV1> {
    if denominator <= 0 {
        return Err(ParticipantMarketDayPlanErrorV1::InvalidInput);
    }
    let result = i128::from(left)
        .checked_mul(i128::from(right))
        .and_then(|value| value.checked_div(i128::from(denominator)))
        .ok_or(ParticipantMarketDayPlanErrorV1::Overflow)?;
    i64::try_from(result).map_err(|_| ParticipantMarketDayPlanErrorV1::Overflow)
}

#[cfg(test)]
mod tests {
    use super::{
        prepare_participant_market_day_plan, ParticipantMarketDayPlanErrorV1,
        ParticipantMarketDayPlanFactV1, ParticipantMarketEventFactV1,
        ParticipantPreviousFlowStateFactV1, ParticipantPreviousMarketContextFactV1,
    };

    #[test]
    fn matches_java_initial_day_and_stable_ids() {
        let result = prepare_participant_market_day_plan(&fact(None, None)).expect("initial plan");
        assert_eq!(1, result.state_version);
        assert_eq!(0, result.retail_attention_ppm);
        assert_eq!(0, result.retail_sentiment_ppm);
        assert_eq!(0, result.institution_valuation_gap_ppm);
        assert_eq!(500_000, result.institution_target_exposure_ppm);
        assert_eq!(100_000, result.institution_rebalance_rate_ppm);
        assert_eq!(100_000, result.faction_budget_units);
        assert_eq!(500_000, result.faction_strategic_target_ppm);
        assert_eq!(0, result.faction_strategic_pressure_bps);
        assert_eq!(0, result.external_savings_rate_ppm);
        assert_eq!(0, result.external_withdrawal_rate_ppm);
        assert_eq!(1, result.instrument_state_version);
        assert_eq!(
            "participant-open-c1149868a834e38cde49609e",
            result.open_input_id
        );
        assert_eq!(
            "participant-tick-8346da1e3565f7e76bbdc999",
            result.tick_input_id
        );
        assert_eq!(300_000, result.open_retail_participation_ppm);
        assert_eq!(400_000, result.open_institution_participation_ppm);
        assert_eq!(100_000, result.open_faction_participation_ppm);
        assert_eq!(100_000, result.open_borrow_supply_hint_units);
    }

    #[test]
    fn applies_event_and_falls_back_to_previous_context_hash() {
        let previous = previous_context(
            10,
            1,
            ParticipantPreviousFlowStateFactV1 {
                state_version: 1,
                retail_attention_ppm: 0,
                retail_sentiment_ppm: 0,
                institution_valuation_gap_ppm: 0,
                faction_strategic_pressure_bps: 0,
            },
        );
        let event = ParticipantMarketEventFactV1 {
            attention_delta_ppm: 50_000,
            pressure_delta_bps: 10_000,
            faction_activation_ppm: 1_000_000,
            liquidity_reduction_ppm: 250_000,
        };
        let mut input = fact(Some(previous), Some(event));
        input.day_id = 11;
        let result = prepare_participant_market_day_plan(&input).expect("plan");
        assert_eq!(2, result.state_version);
        assert_eq!(50_000, result.retail_attention_ppm);
        assert_eq!(100, result.retail_sentiment_ppm);
        assert_eq!(50, result.institution_valuation_gap_ppm);
        assert_eq!(500_025, result.institution_target_exposure_ppm);
        assert_eq!(105_000, result.institution_rebalance_rate_ppm);
        assert_eq!(1_000_000, result.faction_strategic_target_ppm);
        assert_eq!(10_000, result.faction_strategic_pressure_bps);
        assert_eq!(25, result.external_savings_rate_ppm);
        assert_eq!(0, result.external_withdrawal_rate_ppm);
        assert_eq!(2, result.instrument_state_version);
        assert_eq!(Some("c".repeat(64)), result.prior_summary_hash);
        assert_eq!(1_000_000, result.open_faction_activity_delta_ppm);
        assert_eq!(10_000, result.open_external_flow_pressure_bps);
        assert_eq!(250_000, result.open_liquidity_stress_ppm);
    }

    #[test]
    fn long_gap_decays_previous_transient_values() {
        let previous = previous_context(
            10,
            1,
            ParticipantPreviousFlowStateFactV1 {
                state_version: 1,
                retail_attention_ppm: 50_000,
                retail_sentiment_ppm: 100,
                institution_valuation_gap_ppm: 50,
                faction_strategic_pressure_bps: 10_000,
            },
        );
        let mut input = fact(Some(previous), None);
        input.day_id = 20;
        let result = prepare_participant_market_day_plan(&input).expect("decayed");
        assert_eq!(11, result.state_version);
        assert_eq!(11, result.instrument_state_version);
        assert_eq!(2_814, result.retail_attention_ppm);
        assert_eq!(4, result.retail_sentiment_ppm);
        assert_eq!(11, result.institution_valuation_gap_ppm);
        assert_eq!(2_629, result.faction_strategic_pressure_bps);
    }

    #[test]
    fn high_attention_sustains_sentiment_before_gradual_decay() {
        let previous = previous_context(
            10,
            1,
            ParticipantPreviousFlowStateFactV1 {
                state_version: 1,
                retail_attention_ppm: 700_000,
                retail_sentiment_ppm: 600_000,
                institution_valuation_gap_ppm: 0,
                faction_strategic_pressure_bps: 0,
            },
        );
        let mut input = fact(Some(previous), None);
        input.day_id = 11;
        let result = prepare_participant_market_day_plan(&input).expect("herding day");
        assert_eq!(581_250, result.retail_attention_ppm);
        assert_eq!(509_062, result.retail_sentiment_ppm);
        assert!(result.retail_sentiment_ppm.abs() < 600_000);
        assert!(result.retail_sentiment_ppm > 450_000);
    }

    #[test]
    fn invalid_input_and_version_overflow_fail_closed() {
        let mut invalid = fact(None, None);
        invalid.generation_id = "123".to_owned();
        assert_eq!(
            Err(ParticipantMarketDayPlanErrorV1::InvalidInput),
            prepare_participant_market_day_plan(&invalid)
        );

        let previous = previous_context(
            10,
            1,
            ParticipantPreviousFlowStateFactV1 {
                state_version: i64::MAX,
                retail_attention_ppm: 0,
                retail_sentiment_ppm: 0,
                institution_valuation_gap_ppm: 0,
                faction_strategic_pressure_bps: 0,
            },
        );
        let mut overflow = fact(Some(previous), None);
        overflow.day_id = 11;
        assert_eq!(
            Err(ParticipantMarketDayPlanErrorV1::Overflow),
            prepare_participant_market_day_plan(&overflow)
        );
    }

    fn fact(
        previous_context: Option<ParticipantPreviousMarketContextFactV1>,
        event: Option<ParticipantMarketEventFactV1>,
    ) -> ParticipantMarketDayPlanFactV1 {
        ParticipantMarketDayPlanFactV1 {
            generation_id: "0000000001".to_owned(),
            instrument_id: "equity:a".to_owned(),
            day_id: 10,
            shares_outstanding_units: 10_000_000,
            previous_day_summary_hash: None,
            previous_context,
            event,
        }
    }

    fn previous_context(
        open_day_id: i64,
        instrument_state_version: i64,
        state: ParticipantPreviousFlowStateFactV1,
    ) -> ParticipantPreviousMarketContextFactV1 {
        ParticipantPreviousMarketContextFactV1 {
            open_day_id,
            instrument_state_version,
            context_hash: "c".repeat(64),
            state,
        }
    }
}
