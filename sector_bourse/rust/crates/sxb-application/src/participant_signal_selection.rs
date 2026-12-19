//! 参与者当日公开信号筛选。
//!
//! 职责：按 sourceId 建立前日载荷索引，仅选择 sourceDay 等于目标日且载荷变化或首次出现的来源。
//! 边界：只消费已冻结公开信号事实，不聚合增量、不解释事件、不读取游戏 API 或持久化状态。

use std::collections::BTreeMap;
use sxb_types::{
    RATE_BPS_MAX_MINOR_UNITS, RATE_BPS_MIN_MINOR_UNITS, RATE_PPM_MAX, RATE_PPM_MIN,
    RATE_PPM_UNIT_DENOMINATOR,
};

const SIGNAL_EXPIRY_DAYS_LIMIT: i64 = 30;

/// 参与者当日信号筛选输入不合法。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ParticipantSignalSelectionErrorV1 {
    /// 目标日、身份、枚举、日期或数值范围不合法。
    InvalidInput,
}

impl ParticipantSignalSelectionErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput => "SXB-PARTICIPANT-SIGNAL-SELECT-INPUT",
        }
    }
}

/// 公开信号中决定“载荷是否变化”的全部字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantSignalPayloadFactV1 {
    /// 公开信号类别持久化名称。
    pub kind: String,
    /// 影响市场。
    pub market_id: String,
    /// 市场所属势力。
    pub faction_id: String,
    /// 可选相关商品。
    pub related_commodity_id: Option<String>,
    /// 注意力增量。
    pub attention_delta_ppm: i64,
    /// 方向压力增量。
    pub pressure_delta_bps: i64,
    /// 派系资金激活比例。
    pub faction_activation_ppm: i64,
    /// 流动性削减比例。
    pub liquidity_reduction_ppm: i64,
    /// 来源贡献权重。
    pub source_weight_ppm: i64,
    /// 有效天数。
    pub expires_after_days: i64,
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
}

/// 单个公开信号的选择输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantSignalSelectionFactV1 {
    /// 稳定来源身份。
    pub source_id: String,
    /// 来源首次可观察日。
    pub source_day: i64,
    /// 用于比较的规范载荷。
    pub payload: ParticipantSignalPayloadFactV1,
}

/// 从源批次中选择目标日需要重新解释的索引，保持源批次顺序。
pub fn select_participant_market_signals(
    day_id: i64,
    previous_signals: &[ParticipantSignalSelectionFactV1],
    source_signals: &[ParticipantSignalSelectionFactV1],
) -> Result<Vec<usize>, ParticipantSignalSelectionErrorV1> {
    if day_id < 0
        || previous_signals.iter().any(|signal| !valid_signal(signal))
        || source_signals.iter().any(|signal| !valid_signal(signal))
    {
        return Err(ParticipantSignalSelectionErrorV1::InvalidInput);
    }
    let mut previous_by_source = BTreeMap::new();
    for previous in previous_signals {
        previous_by_source.insert(previous.source_id.as_str(), previous);
    }
    let mut selected = Vec::new();
    for (index, signal) in source_signals.iter().enumerate() {
        if signal.source_day != day_id {
            continue;
        }
        let changed = previous_by_source
            .get(signal.source_id.as_str())
            .is_none_or(|previous| previous.payload != signal.payload);
        if changed {
            selected.push(index);
        }
    }
    Ok(selected)
}

fn valid_signal(signal: &ParticipantSignalSelectionFactV1) -> bool {
    let payload = &signal.payload;
    valid_stable_id(&signal.source_id)
        && signal.source_day >= 0
        && valid_kind(&payload.kind)
        && valid_stable_id(&payload.market_id)
        && valid_stable_id(&payload.faction_id)
        && payload
            .related_commodity_id
            .as_deref()
            .is_none_or(valid_stable_id)
        && (RATE_PPM_MIN..=RATE_PPM_MAX).contains(&payload.attention_delta_ppm)
        && (RATE_BPS_MIN_MINOR_UNITS..=RATE_BPS_MAX_MINOR_UNITS)
            .contains(&payload.pressure_delta_bps)
        && (0..=RATE_PPM_UNIT_DENOMINATOR).contains(&payload.faction_activation_ppm)
        && (0..=RATE_PPM_UNIT_DENOMINATOR).contains(&payload.liquidity_reduction_ppm)
        && (0..=RATE_PPM_UNIT_DENOMINATOR).contains(&payload.source_weight_ppm)
        && (0..=SIGNAL_EXPIRY_DAYS_LIMIT).contains(&payload.expires_after_days)
        && optional_in(payload.capacity_loss_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
        && optional_in(payload.output_loss_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
        && optional_in(payload.route_disruption_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
        && optional_in(payload.market_access_loss_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
        && optional_in(payload.expected_damage_bps, 0, RATE_BPS_MAX_MINOR_UNITS)
        && optional_in(payload.war_intensity_ppm, 0, RATE_PPM_UNIT_DENOMINATOR)
}

fn valid_kind(value: &str) -> bool {
    matches!(
        value,
        "MARKET_STRESS"
            | "MARKET_RECOVERY"
            | "INDUSTRY_DISRUPTION"
            | "INDUSTRY_ONLINE"
            | "INDUSTRY_UPGRADED"
            | "INDUSTRY_OFFLINE"
            | "COMMODITY_DEFICIT"
            | "COMMODITY_EXCESS"
            | "CAMPAIGN_EVENT"
            | "FACTION_HOSTILITY"
            | "COLONY_ESTABLISHED"
            | "COLONY_LOST"
            | "MARKET_UPGRADED"
            | "MARKET_DOWNGRADED"
            | "STATION_ADDED"
            | "STATION_REMOVED"
            | "GATEWAY_OPENED"
            | "TERRAFORMING_COMPLETED"
    )
}

fn valid_stable_id(value: &str) -> bool {
    let bytes = value.as_bytes();
    let Some(first) = bytes.first() else {
        return false;
    };
    bytes.len() <= 96
        && first.is_ascii_lowercase()
        && bytes[1..].iter().all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(*byte, b'_' | b'.' | b':' | b'-')
        })
}

fn optional_in(value: Option<i64>, minimum: i64, maximum: i64) -> bool {
    value.is_none_or(|item| (minimum..=maximum).contains(&item))
}

#[cfg(test)]
mod tests {
    use super::{
        select_participant_market_signals, ParticipantSignalPayloadFactV1,
        ParticipantSignalSelectionErrorV1, ParticipantSignalSelectionFactV1,
    };

    #[test]
    fn selects_only_new_or_changed_day_signals_in_source_order() {
        let previous = signal("event-a", 9, -1_000_000);
        let source = [
            signal("event-a", 10, -1_000_000),
            signal("event-b", 9, -2_000_000),
            signal("event-a", 10, -2_000_000),
        ];
        let selected =
            select_participant_market_signals(10, &[previous], &source).expect("selection");
        assert_eq!(vec![2], selected);
    }

    #[test]
    fn last_previous_source_wins_and_new_source_is_selected() {
        let previous = [
            signal("event-a", 9, -1_000_000),
            signal("event-a", 9, -2_000_000),
            signal("old-only", 8, -1_000_000),
        ];
        let source = [
            signal("event-a", 10, -2_000_000),
            signal("event-b", 10, -3_000_000),
        ];
        let selected =
            select_participant_market_signals(10, &previous, &source).expect("selection");
        assert_eq!(vec![1], selected);
    }

    #[test]
    fn invalid_day_kind_expiry_and_optional_range_fail_closed() {
        let mut source = signal("event-a", 10, -1_000_000);
        source.payload.kind = "UNKNOWN".to_owned();
        assert_eq!(
            Err(ParticipantSignalSelectionErrorV1::InvalidInput),
            select_participant_market_signals(10, &[], &[source])
        );
        let mut source = signal("event-a", 10, -1_000_000);
        source.payload.expires_after_days = 31;
        assert_eq!(
            Err(ParticipantSignalSelectionErrorV1::InvalidInput),
            select_participant_market_signals(10, &[], &[source])
        );
    }

    fn signal(
        source_id: &str,
        source_day: i64,
        pressure_delta_bps: i64,
    ) -> ParticipantSignalSelectionFactV1 {
        ParticipantSignalSelectionFactV1 {
            source_id: source_id.to_owned(),
            source_day,
            payload: ParticipantSignalPayloadFactV1 {
                kind: "COMMODITY_DEFICIT".to_owned(),
                market_id: "market-a".to_owned(),
                faction_id: "faction-a".to_owned(),
                related_commodity_id: Some("commodity-a".to_owned()),
                attention_delta_ppm: 30_000,
                pressure_delta_bps,
                faction_activation_ppm: 250_000,
                liquidity_reduction_ppm: 50_000,
                source_weight_ppm: 800_000,
                expires_after_days: 3,
                capacity_loss_ppm: None,
                output_loss_ppm: None,
                route_disruption_ppm: None,
                market_access_loss_ppm: None,
                expected_damage_bps: None,
                war_intensity_ppm: None,
            },
        }
    }
}
