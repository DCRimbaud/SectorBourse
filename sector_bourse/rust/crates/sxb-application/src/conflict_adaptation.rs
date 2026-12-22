//! 冲突背景风险、战争适应、疲劳和实体损伤 surprise 的确定性状态机。
//!
//! 职责：按日聚合公开战争/损伤/恢复信号，去重实体损伤来源并递推适应与疲劳。
//! 边界：只消费显式策略、状态和信号事实，不读取游戏 API、报价、账户或持久化状态。

use crate::participant_contract_hashes::{conflict_policy_hash, ConflictPolicyHashFieldsV1};
use sha2::{Digest, Sha256};
use std::collections::BTreeSet;
use sxb_types::{
    RATE_BPS_MAX_MINOR_UNITS, RATE_BPS_RATIO_DENOMINATOR, RATE_BPS_RAW_PER_BPS,
    RATE_PPM_UNIT_DENOMINATOR,
};

/// 冲突适应状态机输入或计算不合法。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ConflictAdaptationErrorV1 {
    /// 日期、策略身份、状态版本或信号字段不合法。
    InvalidInput,
    /// 受检整数运算溢出。
    Overflow,
    /// 已消费损伤来源达到版本化策略声明的上限。
    CapacityExhausted,
}

impl ConflictAdaptationErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput => "SXB-CONFLICT-INPUT",
            Self::Overflow => "SXB-CONFLICT-OVERFLOW",
            Self::CapacityExhausted => "SXB-CONFLICT-CAPACITY",
        }
    }
}

/// 当前版本化默认冲突适应策略的完整投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ConflictAdaptationPolicyProjectionV1 {
    /// 固定 schema 版本。
    pub schema_version: u32,
    /// 固定规范编码版本。
    pub canonical_encoding_version: u32,
    /// 策略版本。
    pub policy_version: i64,
    /// 稳定模型版本。
    pub model_version: String,
    /// 背景风险权重。
    pub background_risk_weight_bps: i64,
    /// 实体损伤权重。
    pub material_damage_weight_bps: i64,
    /// 战争适应增量。
    pub adaptation_gain_ppm: i64,
    /// 无战争日适应衰减。
    pub adaptation_decay_ppm: i64,
    /// 战争疲劳增量。
    pub fatigue_gain_ppm: i64,
    /// 无战争日疲劳衰减。
    pub fatigue_decay_ppm: i64,
    /// 预期战争风险上限。
    pub maximum_expected_war_risk_bps: i64,
    /// 版本化策略允许的已消费损伤来源数量。
    pub maximum_applied_damage_sources: i64,
    /// 规范策略哈希。
    pub policy_hash: String,
}

impl ConflictAdaptationPolicyProjectionV1 {
    /// 返回供状态机计算使用的原始策略事实。
    #[must_use]
    pub fn fact(&self) -> ConflictAdaptationPolicyFactV1 {
        ConflictAdaptationPolicyFactV1 {
            policy_hash: self.policy_hash.clone(),
            background_risk_weight_bps: self.background_risk_weight_bps,
            material_damage_weight_bps: self.material_damage_weight_bps,
            adaptation_gain_ppm: self.adaptation_gain_ppm,
            adaptation_decay_ppm: self.adaptation_decay_ppm,
            fatigue_gain_ppm: self.fatigue_gain_ppm,
            fatigue_decay_ppm: self.fatigue_decay_ppm,
            maximum_expected_war_risk_bps: self.maximum_expected_war_risk_bps,
            maximum_applied_damage_sources: self.maximum_applied_damage_sources,
        }
    }
}

/// 冲突适应版本化策略的原始字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ConflictAdaptationPolicyFactV1 {
    /// 策略哈希。
    pub policy_hash: String,
    /// 背景风险权重。
    pub background_risk_weight_bps: i64,
    /// 实体损伤权重。
    pub material_damage_weight_bps: i64,
    /// 战争适应增量。
    pub adaptation_gain_ppm: i64,
    /// 无战争日适应衰减。
    pub adaptation_decay_ppm: i64,
    /// 战争疲劳增量。
    pub fatigue_gain_ppm: i64,
    /// 无战争日疲劳衰减。
    pub fatigue_decay_ppm: i64,
    /// 预期战争风险上限。
    pub maximum_expected_war_risk_bps: i64,
    /// 版本化策略允许的已消费损伤来源数量。
    pub maximum_applied_damage_sources: i64,
}

/// 返回当前默认冲突适应策略及其规范哈希。
pub fn default_conflict_adaptation_policy(
) -> Result<ConflictAdaptationPolicyProjectionV1, ConflictAdaptationErrorV1> {
    let mut policy = ConflictAdaptationPolicyProjectionV1 {
        schema_version: 1,
        canonical_encoding_version: 1,
        policy_version: 1,
        model_version: "conflict-adaptation-v1".to_owned(),
        background_risk_weight_bps: 25_000_000,
        material_damage_weight_bps: 100_000_000,
        adaptation_gain_ppm: 10_000,
        adaptation_decay_ppm: 20_000,
        fatigue_gain_ppm: 5_000,
        fatigue_decay_ppm: 10_000,
        maximum_expected_war_risk_bps: 30_000_000,
        maximum_applied_damage_sources: 64,
        policy_hash: String::new(),
    };
    let maximum_sources = u32::try_from(policy.maximum_applied_damage_sources)
        .map_err(|_| ConflictAdaptationErrorV1::InvalidInput)?;
    policy.policy_hash = conflict_policy_hash(&ConflictPolicyHashFieldsV1 {
        policy_version: policy.policy_version,
        model_version: &policy.model_version,
        background_risk_weight_bps: policy.background_risk_weight_bps,
        material_damage_weight_bps: policy.material_damage_weight_bps,
        adaptation_gain_ppm: policy.adaptation_gain_ppm,
        adaptation_decay_ppm: policy.adaptation_decay_ppm,
        fatigue_gain_ppm: policy.fatigue_gain_ppm,
        fatigue_decay_ppm: policy.fatigue_decay_ppm,
        maximum_expected_war_risk_bps: policy.maximum_expected_war_risk_bps,
        maximum_applied_damage_sources: maximum_sources,
    })
    .map_err(|_| ConflictAdaptationErrorV1::InvalidInput)?;
    Ok(policy)
}

/// 上一天冲突适应状态的原始字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ConflictAdaptationStateFactV1 {
    /// 标的身份。
    pub instrument_id: String,
    /// 游戏日。
    pub day_id: i64,
    /// 状态版本。
    pub state_version: i64,
    /// 绑定策略哈希。
    pub policy_hash: String,
    /// 当前战争强度。
    pub war_intensity_ppm: i64,
    /// 当前预期战争风险。
    pub expected_war_risk_bps: i64,
    /// 当前战争适应。
    pub war_adaptation_ppm: i64,
    /// 当前战争疲劳。
    pub war_fatigue_ppm: i64,
    /// 当前实体损伤 surprise。
    pub material_damage_surprise_bps: i64,
    /// 已消费损伤来源哈希。
    pub applied_damage_source_hashes: Vec<String>,
}

/// 公开市场信号中冲突模型所需的原始字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ConflictPublicSignalFactV1 {
    /// 是否 `MARKET_RECOVERY`。
    pub recovery: bool,
    /// 稳定来源身份。
    pub source_id: String,
    /// 来源日。
    pub source_day: i64,
    /// 有效天数。
    pub expires_after_days: i64,
    /// 压力增量，单位 bps 原始单位。
    pub pressure_delta_bps: i64,
    /// 来源权重。
    pub source_weight_ppm: i64,
    /// 产能损失。
    pub capacity_loss_ppm: Option<i64>,
    /// 产出损失。
    pub output_loss_ppm: Option<i64>,
    /// 航线中断。
    pub route_disruption_ppm: Option<i64>,
    /// 市场准入损失。
    pub market_access_loss_ppm: Option<i64>,
    /// 预期直接损伤。
    pub expected_damage_bps: Option<i64>,
    /// 可选战争强度。
    pub war_intensity_ppm: Option<i64>,
}

/// 冲突模型输出的下一日状态。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ConflictAdaptationProjectionV1 {
    /// 标的身份。
    pub instrument_id: String,
    /// 新游戏日。
    pub day_id: i64,
    /// 新状态版本。
    pub state_version: i64,
    /// 策略哈希。
    pub policy_hash: String,
    /// 当日战争强度。
    pub war_intensity_ppm: i64,
    /// 预期战争风险。
    pub expected_war_risk_bps: i64,
    /// 更新后的适应。
    pub war_adaptation_ppm: i64,
    /// 更新后的疲劳。
    pub war_fatigue_ppm: i64,
    /// 新消费的加权实体损伤。
    pub material_damage_surprise_bps: i64,
    /// 已消费来源哈希，唯一且升序。
    pub applied_damage_source_hashes: Vec<String>,
}

/// 从指定日期的公开信号建立首个冲突适应状态。
pub fn initialize_conflict_adaptation(
    policy: &ConflictAdaptationPolicyFactV1,
    instrument_id: &str,
    day_id: i64,
    signals: &[ConflictPublicSignalFactV1],
) -> Result<ConflictAdaptationProjectionV1, ConflictAdaptationErrorV1> {
    if day_id < 0 || !valid_instrument_id(instrument_id) || !valid_policy(policy) {
        return Err(ConflictAdaptationErrorV1::InvalidInput);
    }
    let mut war_intensity = 0_i64;
    let mut damage_bps = 0_i64;
    let mut recovery_bps = 0_i64;
    let mut applied = BTreeSet::new();
    let maximum_sources = usize::try_from(policy.maximum_applied_damage_sources)
        .map_err(|_| ConflictAdaptationErrorV1::InvalidInput)?;
    for signal in signals {
        validate_signal(signal)?;
        if !active_on(signal, day_id)? {
            continue;
        }
        if let Some(war) = signal.war_intensity_ppm {
            war_intensity = war_intensity.max(war);
        }
        let damage = material_damage_bps(signal)?;
        if damage > 0 {
            if applied.len() >= maximum_sources {
                return Err(ConflictAdaptationErrorV1::CapacityExhausted);
            }
            applied.insert(source_key(&signal.source_id));
            damage_bps = checked_add(damage_bps, damage)?;
        }
        if signal.recovery {
            recovery_bps = checked_add(
                recovery_bps,
                checked_abs(signal.pressure_delta_bps)?.min(RATE_BPS_MAX_MINOR_UNITS),
            )?;
        }
    }
    let adaptation = if war_intensity > 0 {
        policy.adaptation_gain_ppm
    } else {
        0
    };
    let fatigue = if war_intensity > 0 {
        policy.fatigue_gain_ppm
    } else {
        0
    };
    let weighted_damage = mul_div_half_away(
        damage_bps.min(RATE_BPS_MAX_MINOR_UNITS),
        policy.material_damage_weight_bps,
        RATE_BPS_MAX_MINOR_UNITS,
    )?;
    let expected_risk = risk_after(
        policy,
        war_intensity,
        adaptation,
        fatigue,
        weighted_damage,
        recovery_bps,
    )?;
    Ok(ConflictAdaptationProjectionV1 {
        instrument_id: instrument_id.to_owned(),
        day_id,
        state_version: 1,
        policy_hash: policy.policy_hash.clone(),
        war_intensity_ppm: war_intensity,
        expected_war_risk_bps: expected_risk,
        war_adaptation_ppm: adaptation,
        war_fatigue_ppm: fatigue,
        material_damage_surprise_bps: weighted_damage,
        applied_damage_source_hashes: applied.into_iter().collect(),
    })
}

/// 将已有状态和目标日的公开信号推进到下一冲突适应状态。
pub fn advance_conflict_adaptation(
    previous: &ConflictAdaptationStateFactV1,
    policy: &ConflictAdaptationPolicyFactV1,
    day_id: i64,
    signals: &[ConflictPublicSignalFactV1],
) -> Result<ConflictAdaptationProjectionV1, ConflictAdaptationErrorV1> {
    if day_id < 0
        || day_id <= previous.day_id
        || !valid_policy(policy)
        || !previous.policy_hash.eq(&policy.policy_hash)
        || !valid_state(previous, policy)
    {
        return Err(ConflictAdaptationErrorV1::InvalidInput);
    }
    let gap_days = day_id
        .checked_sub(previous.day_id)
        .ok_or(ConflictAdaptationErrorV1::Overflow)?;
    let gap_start = previous
        .day_id
        .checked_add(1)
        .ok_or(ConflictAdaptationErrorV1::Overflow)?;
    let maximum_sources = usize::try_from(policy.maximum_applied_damage_sources)
        .map_err(|_| ConflictAdaptationErrorV1::InvalidInput)?;
    let mut applied: BTreeSet<String> = previous
        .applied_damage_source_hashes
        .iter()
        .cloned()
        .collect();
    let mut war_intensity = 0_i64;
    let mut recovery_bps = 0_i64;
    let mut new_damage_bps = 0_i64;
    for signal in signals {
        validate_signal(signal)?;
        if !active_on(signal, day_id)? {
            continue;
        }
        if let Some(war) = signal.war_intensity_ppm {
            war_intensity = war_intensity.max(war);
        }
        let key = source_key(&signal.source_id);
        if applied.contains(&key) {
            continue;
        }
        let damage = material_damage_bps(signal)?;
        if damage > 0 {
            if applied.len() >= maximum_sources {
                return Err(ConflictAdaptationErrorV1::CapacityExhausted);
            }
            applied.insert(key);
            new_damage_bps = checked_add(new_damage_bps, damage)?;
        }
        if signal.recovery {
            recovery_bps = checked_add(
                recovery_bps,
                checked_abs(signal.pressure_delta_bps)?.min(RATE_BPS_MAX_MINOR_UNITS),
            )?;
        }
    }
    if applied.len() > maximum_sources {
        return Err(ConflictAdaptationErrorV1::CapacityExhausted);
    }
    let intervals = war_intervals(signals, gap_start, day_id)?;
    let (adaptation, fatigue) = advance_rates(previous, policy, &intervals, day_id)?;
    let weighted_new_damage = mul_div_half_away(
        new_damage_bps.min(RATE_BPS_MAX_MINOR_UNITS),
        policy.material_damage_weight_bps,
        RATE_BPS_MAX_MINOR_UNITS,
    )?;
    let expected_risk = risk_after(
        policy,
        war_intensity,
        adaptation,
        fatigue,
        weighted_new_damage,
        recovery_bps,
    )?;
    Ok(ConflictAdaptationProjectionV1 {
        instrument_id: previous.instrument_id.clone(),
        day_id,
        state_version: checked_add(previous.state_version, gap_days)?,
        policy_hash: policy.policy_hash.clone(),
        war_intensity_ppm: war_intensity,
        expected_war_risk_bps: expected_risk,
        war_adaptation_ppm: adaptation,
        war_fatigue_ppm: fatigue,
        material_damage_surprise_bps: weighted_new_damage,
        applied_damage_source_hashes: applied.into_iter().collect(),
    })
}

fn risk_after(
    policy: &ConflictAdaptationPolicyFactV1,
    war_intensity: i64,
    adaptation: i64,
    fatigue: i64,
    weighted_damage: i64,
    recovery_bps: i64,
) -> Result<i64, ConflictAdaptationErrorV1> {
    let remaining_adaptation = RATE_PPM_UNIT_DENOMINATOR
        .checked_sub(adaptation)
        .and_then(|value| value.checked_sub(fatigue))
        .ok_or(ConflictAdaptationErrorV1::Overflow)?
        .max(0);
    let adapted_war = mul_div_trunc(
        war_intensity,
        remaining_adaptation,
        RATE_PPM_UNIT_DENOMINATOR,
    )?;
    let adapted_war_bps =
        mul_div_trunc(adapted_war, RATE_BPS_RAW_PER_BPS, RATE_PPM_UNIT_DENOMINATOR)?
            .min(RATE_BPS_MAX_MINOR_UNITS);
    let background_risk = mul_div_half_away(
        adapted_war_bps,
        policy.background_risk_weight_bps,
        RATE_BPS_RATIO_DENOMINATOR,
    )?;
    let combined = checked_sub(checked_add(background_risk, weighted_damage)?, recovery_bps)?;
    Ok(combined.clamp(0, policy.maximum_expected_war_risk_bps))
}

fn advance_rates(
    previous: &ConflictAdaptationStateFactV1,
    policy: &ConflictAdaptationPolicyFactV1,
    intervals: &[(i64, i64)],
    target_day: i64,
) -> Result<(i64, i64), ConflictAdaptationErrorV1> {
    let mut adaptation = previous.war_adaptation_ppm;
    let mut fatigue = previous.war_fatigue_ppm;
    let mut cursor = previous
        .day_id
        .checked_add(1)
        .ok_or(ConflictAdaptationErrorV1::Overflow)?;
    let mut covered_through = previous.day_id;
    for &(start, end) in intervals {
        let inactive_days = start
            .checked_sub(cursor)
            .ok_or(ConflictAdaptationErrorV1::Overflow)?
            .max(0);
        adaptation = repeated_move(
            adaptation,
            policy.adaptation_decay_ppm.saturating_neg(),
            inactive_days,
        )?;
        fatigue = repeated_move(
            fatigue,
            policy.fatigue_decay_ppm.saturating_neg(),
            inactive_days,
        )?;
        let active_days = checked_add(
            end.checked_sub(start)
                .ok_or(ConflictAdaptationErrorV1::Overflow)?,
            1,
        )?;
        adaptation = repeated_move(adaptation, policy.adaptation_gain_ppm, active_days)?;
        fatigue = repeated_move(fatigue, policy.fatigue_gain_ppm, active_days)?;
        cursor = if end == i64::MAX {
            i64::MAX
        } else {
            end.checked_add(1)
                .ok_or(ConflictAdaptationErrorV1::Overflow)?
        };
        covered_through = end;
    }
    let trailing_days = target_day
        .checked_sub(covered_through)
        .ok_or(ConflictAdaptationErrorV1::Overflow)?
        .max(0);
    adaptation = repeated_move(
        adaptation,
        policy.adaptation_decay_ppm.saturating_neg(),
        trailing_days,
    )?;
    fatigue = repeated_move(
        fatigue,
        policy.fatigue_decay_ppm.saturating_neg(),
        trailing_days,
    )?;
    Ok((adaptation, fatigue))
}

fn repeated_move(
    current: i64,
    daily_delta: i64,
    days: i64,
) -> Result<i64, ConflictAdaptationErrorV1> {
    if days <= 0 || daily_delta == 0 {
        return Ok(current);
    }
    if daily_delta > 0 {
        let remaining = checked_sub(RATE_PPM_UNIT_DENOMINATOR, current)?;
        if remaining <= 0 {
            return Ok(RATE_PPM_UNIT_DENOMINATOR);
        }
        let maximum_days = checked_div(remaining, daily_delta)?;
        if days > maximum_days {
            return Ok(RATE_PPM_UNIT_DENOMINATOR);
        }
        return checked_add(current, checked_mul(daily_delta, days)?);
    }
    let magnitude = daily_delta
        .checked_neg()
        .ok_or(ConflictAdaptationErrorV1::Overflow)?;
    let maximum_days = checked_div(current, magnitude)?;
    if days > maximum_days {
        return Ok(0);
    }
    checked_sub(current, checked_mul(magnitude, days)?)
}

fn war_intervals(
    signals: &[ConflictPublicSignalFactV1],
    gap_start: i64,
    target_day: i64,
) -> Result<Vec<(i64, i64)>, ConflictAdaptationErrorV1> {
    let mut intervals = Vec::new();
    for signal in signals {
        let Some(war_intensity) = signal.war_intensity_ppm else {
            continue;
        };
        if war_intensity <= 0 {
            continue;
        }
        let start = gap_start.max(signal.source_day);
        let end = signal_end_day(signal);
        if end < start || start > target_day {
            continue;
        }
        intervals.push((start, end.min(target_day)));
    }
    intervals.sort_unstable();
    let mut merged: Vec<(i64, i64)> = Vec::new();
    for (start, end) in intervals {
        if let Some(last) = merged.last_mut() {
            let adjacent = last.1 == i64::MAX
                || start
                    <= last
                        .1
                        .checked_add(1)
                        .ok_or(ConflictAdaptationErrorV1::Overflow)?;
            if adjacent {
                last.1 = last.1.max(end);
                continue;
            }
        }
        merged.push((start, end));
    }
    Ok(merged)
}

fn signal_end_day(signal: &ConflictPublicSignalFactV1) -> i64 {
    signal
        .source_day
        .checked_add(signal.expires_after_days)
        .unwrap_or(i64::MAX)
}

fn active_on(
    signal: &ConflictPublicSignalFactV1,
    game_day: i64,
) -> Result<bool, ConflictAdaptationErrorV1> {
    if game_day < 0 || signal.source_day < 0 || signal.expires_after_days < 0 {
        return Err(ConflictAdaptationErrorV1::InvalidInput);
    }
    if game_day < signal.source_day {
        return Ok(false);
    }
    Ok(game_day
        .checked_sub(signal.source_day)
        .ok_or(ConflictAdaptationErrorV1::Overflow)?
        <= signal.expires_after_days)
}

fn material_damage_bps(
    signal: &ConflictPublicSignalFactV1,
) -> Result<i64, ConflictAdaptationErrorV1> {
    let mut loss = 0_i64;
    for ppm in [
        signal.capacity_loss_ppm,
        signal.output_loss_ppm,
        signal.route_disruption_ppm,
        signal.market_access_loss_ppm,
    ]
    .into_iter()
    .flatten()
    {
        loss = checked_add(loss, scaled_loss(Some(ppm))?)?;
    }
    if let Some(expected) = signal.expected_damage_bps {
        loss = checked_add(loss, expected)?;
    }
    mul_div_half_away(
        loss.min(RATE_BPS_MAX_MINOR_UNITS),
        signal.source_weight_ppm,
        RATE_PPM_UNIT_DENOMINATOR,
    )
}

fn scaled_loss(value: Option<i64>) -> Result<i64, ConflictAdaptationErrorV1> {
    let Some(ppm) = value else {
        return Ok(0);
    };
    Ok(
        mul_div_trunc(ppm, RATE_BPS_RAW_PER_BPS, RATE_PPM_UNIT_DENOMINATOR)?
            .min(RATE_BPS_MAX_MINOR_UNITS),
    )
}

fn source_key(source_id: &str) -> String {
    if is_hash_ref(source_id) {
        return source_id.to_owned();
    }
    let mut digest = Sha256::new();
    digest.update(b"SXB_CONFLICT_SOURCE_V1|");
    digest.update(source_id.as_bytes());
    lower_hex(&digest.finalize())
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

fn valid_policy(policy: &ConflictAdaptationPolicyFactV1) -> bool {
    is_hash_ref(&policy.policy_hash)
        && (0..=RATE_BPS_MAX_MINOR_UNITS).contains(&policy.background_risk_weight_bps)
        && (0..=RATE_BPS_MAX_MINOR_UNITS).contains(&policy.material_damage_weight_bps)
        && (0..=RATE_PPM_UNIT_DENOMINATOR).contains(&policy.adaptation_gain_ppm)
        && (0..=RATE_PPM_UNIT_DENOMINATOR).contains(&policy.adaptation_decay_ppm)
        && (0..=RATE_PPM_UNIT_DENOMINATOR).contains(&policy.fatigue_gain_ppm)
        && (0..=RATE_PPM_UNIT_DENOMINATOR).contains(&policy.fatigue_decay_ppm)
        && (0..=RATE_BPS_MAX_MINOR_UNITS).contains(&policy.maximum_expected_war_risk_bps)
        && (1..=64).contains(&policy.maximum_applied_damage_sources)
}

fn valid_state(
    previous: &ConflictAdaptationStateFactV1,
    policy: &ConflictAdaptationPolicyFactV1,
) -> bool {
    if !valid_instrument_id(&previous.instrument_id)
        || previous.day_id < 0
        || previous.state_version < 0
        || !is_hash_ref(&previous.policy_hash)
        || !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&previous.war_intensity_ppm)
        || !(0..=RATE_BPS_MAX_MINOR_UNITS).contains(&previous.expected_war_risk_bps)
        || !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&previous.war_adaptation_ppm)
        || !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&previous.war_fatigue_ppm)
        || !(0..=RATE_BPS_MAX_MINOR_UNITS).contains(&previous.material_damage_surprise_bps)
    {
        return false;
    }
    let Ok(maximum_sources) = usize::try_from(policy.maximum_applied_damage_sources) else {
        return false;
    };
    if previous.applied_damage_source_hashes.len() > maximum_sources {
        return false;
    }
    previous
        .applied_damage_source_hashes
        .iter()
        .try_fold(None::<&str>, |previous_hash, value| {
            if !is_hash_ref(value) || previous_hash.is_some_and(|last| last >= value.as_str()) {
                return Err(());
            }
            Ok(Some(value.as_str()))
        })
        .is_ok()
}

fn validate_signal(signal: &ConflictPublicSignalFactV1) -> Result<(), ConflictAdaptationErrorV1> {
    if !valid_stable_id(&signal.source_id)
        || signal.source_day < 0
        || signal.expires_after_days < 0
        || !(-RATE_BPS_MAX_MINOR_UNITS..=RATE_BPS_MAX_MINOR_UNITS)
            .contains(&signal.pressure_delta_bps)
        || !(0..=RATE_PPM_UNIT_DENOMINATOR).contains(&signal.source_weight_ppm)
        || !optional_in(signal.capacity_loss_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
        || !optional_in(signal.output_loss_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
        || !optional_in(signal.route_disruption_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
        || !optional_in(signal.market_access_loss_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
        || !optional_in(signal.expected_damage_bps, 0, RATE_BPS_MAX_MINOR_UNITS)
        || !optional_in(signal.war_intensity_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
    {
        return Err(ConflictAdaptationErrorV1::InvalidInput);
    }
    Ok(())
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

fn is_hash_ref(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn checked_add(left: i64, right: i64) -> Result<i64, ConflictAdaptationErrorV1> {
    left.checked_add(right)
        .ok_or(ConflictAdaptationErrorV1::Overflow)
}

fn checked_sub(left: i64, right: i64) -> Result<i64, ConflictAdaptationErrorV1> {
    left.checked_sub(right)
        .ok_or(ConflictAdaptationErrorV1::Overflow)
}

fn checked_mul(left: i64, right: i64) -> Result<i64, ConflictAdaptationErrorV1> {
    left.checked_mul(right)
        .ok_or(ConflictAdaptationErrorV1::Overflow)
}

fn checked_div(left: i64, right: i64) -> Result<i64, ConflictAdaptationErrorV1> {
    left.checked_div(right)
        .ok_or(ConflictAdaptationErrorV1::Overflow)
}

fn checked_abs(value: i64) -> Result<i64, ConflictAdaptationErrorV1> {
    value
        .checked_abs()
        .ok_or(ConflictAdaptationErrorV1::Overflow)
}

fn mul_div_trunc(
    left: i64,
    right: i64,
    denominator: i64,
) -> Result<i64, ConflictAdaptationErrorV1> {
    if denominator <= 0 {
        return Err(ConflictAdaptationErrorV1::InvalidInput);
    }
    let product = i128::from(left)
        .checked_mul(i128::from(right))
        .ok_or(ConflictAdaptationErrorV1::Overflow)?;
    let value = product
        .checked_div(i128::from(denominator))
        .ok_or(ConflictAdaptationErrorV1::Overflow)?;
    i64::try_from(value).map_err(|_| ConflictAdaptationErrorV1::Overflow)
}

fn mul_div_half_away(
    left: i64,
    right: i64,
    denominator: i64,
) -> Result<i64, ConflictAdaptationErrorV1> {
    if denominator <= 0 {
        return Err(ConflictAdaptationErrorV1::InvalidInput);
    }
    let product = i128::from(left)
        .checked_mul(i128::from(right))
        .ok_or(ConflictAdaptationErrorV1::Overflow)?;
    let negative = product < 0;
    let magnitude = product.unsigned_abs();
    let denominator =
        u128::try_from(denominator).map_err(|_| ConflictAdaptationErrorV1::Overflow)?;
    let quotient = magnitude
        .checked_div(denominator)
        .ok_or(ConflictAdaptationErrorV1::Overflow)?;
    let remainder = magnitude
        .checked_rem(denominator)
        .ok_or(ConflictAdaptationErrorV1::Overflow)?;
    let rounded = if remainder
        .checked_mul(2)
        .ok_or(ConflictAdaptationErrorV1::Overflow)?
        >= denominator
    {
        quotient
            .checked_add(1)
            .ok_or(ConflictAdaptationErrorV1::Overflow)?
    } else {
        quotient
    };
    let signed = i128::try_from(rounded).map_err(|_| ConflictAdaptationErrorV1::Overflow)?;
    let signed = if negative {
        signed
            .checked_neg()
            .ok_or(ConflictAdaptationErrorV1::Overflow)?
    } else {
        signed
    };
    i64::try_from(signed).map_err(|_| ConflictAdaptationErrorV1::Overflow)
}

#[cfg(test)]
mod tests {
    use super::{
        advance_conflict_adaptation, initialize_conflict_adaptation,
        ConflictAdaptationPolicyFactV1, ConflictAdaptationStateFactV1, ConflictPublicSignalFactV1,
    };

    #[test]
    fn matches_java_damage_dedup_two_day_vector() {
        let policy = policy();
        let initial = state(&policy, 0);
        let day1 = advance_conflict_adaptation(
            &initial,
            &policy,
            1,
            &[damage("damage-a", 1, 5), war("war-a-1", 1, 1)],
        )
        .expect("day1");
        assert_eq!(800_000, day1.war_intensity_ppm);
        assert_eq!(15_015_970, day1.expected_war_risk_bps);
        assert_eq!(10_000, day1.war_adaptation_ppm);
        assert_eq!(5_000, day1.war_fatigue_ppm);
        assert_eq!(15_014_000, day1.material_damage_surprise_bps);
        assert_eq!(
            vec!["8c4e8bea1284ba04c6634a7247b3f4610e490411b1e9d56e71b8006a673e6299"],
            day1.applied_damage_source_hashes
        );

        let day2 = advance_conflict_adaptation(
            &state_from_projection(&policy, &day1),
            &policy,
            2,
            &[damage("damage-a", 1, 5), war("war-a-2", 2, 1)],
        )
        .expect("day2");
        assert_eq!(1_940, day2.expected_war_risk_bps);
        assert_eq!(20_000, day2.war_adaptation_ppm);
        assert_eq!(10_000, day2.war_fatigue_ppm);
        assert_eq!(0, day2.material_damage_surprise_bps);
        assert_eq!(1, day2.applied_damage_source_hashes.len());
    }

    #[test]
    fn matches_java_double_damage_and_recovery_vector() {
        let policy = policy();
        let damaged = advance_conflict_adaptation(
            &state(&policy, 0),
            &policy,
            1,
            &[
                damage("damage-a", 1, 5),
                damage("damage-b", 1, 5),
                war("war-a-1", 1, 1),
            ],
        )
        .expect("damaged");
        assert_eq!(30_000_000, damaged.expected_war_risk_bps);
        assert_eq!(30_028_000, damaged.material_damage_surprise_bps);
        assert_eq!(
            vec![
                "8c4e8bea1284ba04c6634a7247b3f4610e490411b1e9d56e71b8006a673e6299",
                "a790c1ffc77e429fbacce251b8bf71593fd091b192bf5d68cf1d6d3748d8b5d2"
            ],
            damaged.applied_damage_source_hashes
        );
        let recovered = advance_conflict_adaptation(
            &state_from_projection(&policy, &damaged),
            &policy,
            2,
            &[recovery("recovery-a", 2)],
        )
        .expect("recovered");
        assert_eq!(0, recovered.expected_war_risk_bps);
        assert_eq!(0, recovered.war_intensity_ppm);
        assert_eq!(0, recovered.war_adaptation_ppm);
        assert_eq!(0, recovered.war_fatigue_ppm);
        assert_eq!(2, recovered.applied_damage_source_hashes.len());
    }

    #[test]
    fn long_gap_decays_transient_state_and_initialize_uses_active_war() {
        let policy = policy();
        let mut stressed = state(&policy, 0);
        stressed.war_intensity_ppm = 1_000_000;
        stressed.expected_war_risk_bps = 30_000_000;
        stressed.war_adaptation_ppm = 200_000;
        stressed.war_fatigue_ppm = 100_000;
        let recovered =
            advance_conflict_adaptation(&stressed, &policy, 10_000, &[]).expect("decayed");
        assert_eq!(0, recovered.war_adaptation_ppm);
        assert_eq!(0, recovered.war_fatigue_ppm);
        assert_eq!(0, recovered.expected_war_risk_bps);

        let initialized =
            initialize_conflict_adaptation(&policy, "equity:a", 1, &[war("war-init", 1, 1)])
                .expect("initialized");
        assert_eq!(800_000, initialized.war_intensity_ppm);
        assert_eq!(10_000, initialized.war_adaptation_ppm);
        assert_eq!(5_000, initialized.war_fatigue_ppm);
    }

    fn policy() -> ConflictAdaptationPolicyFactV1 {
        ConflictAdaptationPolicyFactV1 {
            policy_hash: "e7a5582e058535a0d44036c630ba52be56e58ae38074b96c362838cd57d64fd2"
                .to_owned(),
            background_risk_weight_bps: 25_000_000,
            material_damage_weight_bps: 100_000_000,
            adaptation_gain_ppm: 10_000,
            adaptation_decay_ppm: 20_000,
            fatigue_gain_ppm: 5_000,
            fatigue_decay_ppm: 10_000,
            maximum_expected_war_risk_bps: 30_000_000,
            maximum_applied_damage_sources: 64,
        }
    }

    fn state(
        policy: &ConflictAdaptationPolicyFactV1,
        day_id: i64,
    ) -> ConflictAdaptationStateFactV1 {
        ConflictAdaptationStateFactV1 {
            instrument_id: "equity:a".to_owned(),
            day_id,
            state_version: day_id,
            policy_hash: policy.policy_hash.clone(),
            war_intensity_ppm: 0,
            expected_war_risk_bps: 0,
            war_adaptation_ppm: 0,
            war_fatigue_ppm: 0,
            material_damage_surprise_bps: 0,
            applied_damage_source_hashes: Vec::new(),
        }
    }

    fn state_from_projection(
        policy: &ConflictAdaptationPolicyFactV1,
        projection: &super::ConflictAdaptationProjectionV1,
    ) -> ConflictAdaptationStateFactV1 {
        ConflictAdaptationStateFactV1 {
            instrument_id: projection.instrument_id.clone(),
            day_id: projection.day_id,
            state_version: projection.state_version,
            policy_hash: policy.policy_hash.clone(),
            war_intensity_ppm: projection.war_intensity_ppm,
            expected_war_risk_bps: projection.expected_war_risk_bps,
            war_adaptation_ppm: projection.war_adaptation_ppm,
            war_fatigue_ppm: projection.war_fatigue_ppm,
            material_damage_surprise_bps: projection.material_damage_surprise_bps,
            applied_damage_source_hashes: projection.applied_damage_source_hashes.clone(),
        }
    }

    fn war(source_id: &str, source_day: i64, expires: i64) -> ConflictPublicSignalFactV1 {
        ConflictPublicSignalFactV1 {
            recovery: false,
            source_id: source_id.to_owned(),
            source_day,
            expires_after_days: expires,
            pressure_delta_bps: 0,
            source_weight_ppm: 250_000,
            capacity_loss_ppm: None,
            output_loss_ppm: None,
            route_disruption_ppm: None,
            market_access_loss_ppm: None,
            expected_damage_bps: None,
            war_intensity_ppm: Some(800_000),
        }
    }

    fn damage(source_id: &str, source_day: i64, expires: i64) -> ConflictPublicSignalFactV1 {
        ConflictPublicSignalFactV1 {
            recovery: false,
            source_id: source_id.to_owned(),
            source_day,
            expires_after_days: expires,
            pressure_delta_bps: -5_000_000,
            source_weight_ppm: 1_000_000,
            capacity_loss_ppm: Some(400_000),
            output_loss_ppm: Some(500_000),
            route_disruption_ppm: Some(300_000),
            market_access_loss_ppm: Some(200_000),
            expected_damage_bps: Some(15_000_000),
            war_intensity_ppm: None,
        }
    }

    fn recovery(source_id: &str, source_day: i64) -> ConflictPublicSignalFactV1 {
        ConflictPublicSignalFactV1 {
            recovery: true,
            source_id: source_id.to_owned(),
            source_day,
            expires_after_days: 0,
            pressure_delta_bps: -20_000_000,
            source_weight_ppm: 800_000,
            capacity_loss_ppm: None,
            output_loss_ppm: None,
            route_disruption_ppm: None,
            market_access_loss_ppm: None,
            expected_damage_bps: None,
            war_intensity_ppm: None,
        }
    }
}
