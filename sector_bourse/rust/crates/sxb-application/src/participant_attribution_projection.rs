//! 参与者市场归因只读投影。
//!
//! 职责：从已提交的参与者上下文原始字段筛选当前有效公开来源，按加权压力绝对值、
//! 来源日和来源哈希稳定排序，并生成有界可见窗口。边界：不读取账户、订单、账本、
//! 市场报价、存档或游戏对象，也不发布任何可写状态。

use crate::source_pressure::effective_pressure_delta_bps as shared_source_pressure;

const RATE_PPM_ABS_LIMIT: i64 = 100_000_000;
const RATE_BPS_ABS_LIMIT: i64 = 100_000_000;
const UNIT_INTERVAL_MAX_PPM: i64 = 1_000_000;
const QUANTITY_MAX_UNITS: i64 = 1_000_000_000_000;
const ECONOMIC_DAYS_MAX: i64 = 30;

/// 归因视图最多展示的公开来源数量；完整活动来源总数仍由计数器保留。
pub const MAX_VISIBLE_SOURCES: usize = 32;

const KNOWN_SIGNAL_KINDS: [&str; 18] = [
    "MARKET_STRESS",
    "MARKET_RECOVERY",
    "INDUSTRY_DISRUPTION",
    "INDUSTRY_ONLINE",
    "INDUSTRY_UPGRADED",
    "INDUSTRY_OFFLINE",
    "COMMODITY_DEFICIT",
    "COMMODITY_EXCESS",
    "CAMPAIGN_EVENT",
    "FACTION_HOSTILITY",
    "COLONY_ESTABLISHED",
    "COLONY_LOST",
    "MARKET_UPGRADED",
    "MARKET_DOWNGRADED",
    "STATION_ADDED",
    "STATION_REMOVED",
    "GATEWAY_OPENED",
    "TERRAFORMING_COMPLETED",
];

/// 参与者归因投影输入校验或算术失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ParticipantAttributionErrorV1 {
    /// 输入字段不满足对应契约范围。
    InvalidInput(&'static str),
    /// 来源计数或加权压力超出可表示范围。
    ArithmeticOverflow(&'static str),
}

impl ParticipantAttributionErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput(_) => "SXB-ATTRIBUTION-INVALID-INPUT",
            Self::ArithmeticOverflow(_) => "SXB-ATTRIBUTION-OVERFLOW",
        }
    }
}

/// 一个公开来源信号的归因原始字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantAttributionSignalV1 {
    /// 公开信号类别，必须是已知枚举名。
    pub kind: String,
    /// 来源首次可观察的非负游戏日。
    pub source_day: i64,
    /// 影响市场的稳定标识。
    pub market_id: String,
    /// 可选相关商品稳定标识。
    pub related_commodity_id: Option<String>,
    /// 未按来源权重缩放的原始有符号压力，单位为基点原始单位。
    pub pressure_delta_bps: i64,
    /// 来源对注意力增量的原始 ppm。
    pub attention_delta_ppm: i64,
    /// 来源贡献权重，单位为 ppm，不是概率或置信度。
    pub source_weight_ppm: i64,
    /// 来源有效天数，允许范围为 0 至 30。
    pub expires_after_days: i64,
    /// 仅用于并列排序的规范来源哈希，不进入 UI 输出。
    pub source_hash: String,
}

/// 参与者归因投影所需的完整原始上下文。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantAttributionInputV1 {
    /// 规范化标的标识。
    pub instrument_id: String,
    /// 当前市场游戏日。
    pub game_day: i64,
    /// 散户活动增量，单位 ppm。
    pub retail_flow_ppm: i64,
    /// 机构活动增量，单位 ppm。
    pub institution_flow_ppm: i64,
    /// 势力活动增量，单位 ppm。
    pub faction_flow_ppm: i64,
    /// 散户参与度，单位 ppm。
    pub retail_participation_ppm: i64,
    /// 机构参与度，单位 ppm。
    pub institution_participation_ppm: i64,
    /// 势力参与度，单位 ppm。
    pub faction_participation_ppm: i64,
    /// 外部资金流压力，单位为基点原始单位。
    pub external_flow_pressure_bps: i64,
    /// 关注度，单位 ppm。
    pub attention_ppm: i64,
    /// 流动性压力，单位 ppm。
    pub liquidity_stress_ppm: i64,
    /// 借券供给提示，单位为整单位数量。
    pub borrow_supply_hint_units: i64,
    /// 散户情绪，单位 ppm。
    pub retail_sentiment_ppm: i64,
    /// 机构估值缺口，单位 ppm。
    pub institution_valuation_gap_ppm: i64,
    /// 机构目标敞口，单位 ppm。
    pub institution_target_exposure_ppm: i64,
    /// 势力战略压力，单位为基点原始单位。
    pub faction_strategic_pressure_bps: i64,
    /// 战争强度，单位 ppm。
    pub war_intensity_ppm: i64,
    /// 预期战争风险，单位为基点原始单位。
    pub expected_war_risk_bps: i64,
    /// 战争适应度，单位 ppm。
    pub war_adaptation_ppm: i64,
    /// 战争疲劳度，单位 ppm。
    pub war_fatigue_ppm: i64,
    /// 实体损伤 surprise，单位为基点原始单位。
    pub material_damage_surprise_bps: i64,
    /// 上下文中尚未投影的公开来源信号。
    pub source_signals: Vec<ParticipantAttributionSignalV1>,
}

/// 一个有界可见的公开来源归因投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantAttributionSourceV1 {
    /// 公开信号类别名。
    pub kind: String,
    /// 来源首次可观察游戏日。
    pub source_day: i64,
    /// 影响市场的稳定标识。
    pub market_id: String,
    /// 可选相关商品稳定标识。
    pub related_commodity_id: Option<String>,
    /// 未加权原始有符号压力，单位为基点原始单位。
    pub pressure_delta_bps: i64,
    /// 按来源权重缩放并半远离零舍入后的有符号压力。
    pub effective_pressure_delta_bps: i64,
    /// 原始注意力增量，单位 ppm。
    pub attention_delta_ppm: i64,
    /// 来源贡献权重，单位 ppm。
    pub source_weight_ppm: i64,
    /// 来源有效天数。
    pub expires_after_days: i64,
}

/// 玩家可读的参与者市场归因只读投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantAttributionProjectionV1 {
    /// 规范化标的标识。
    pub instrument_id: String,
    /// 当前市场游戏日。
    pub game_day: i64,
    /// 散户活动增量，单位 ppm。
    pub retail_flow_ppm: i64,
    /// 机构活动增量，单位 ppm。
    pub institution_flow_ppm: i64,
    /// 势力活动增量，单位 ppm。
    pub faction_flow_ppm: i64,
    /// 散户参与度，单位 ppm。
    pub retail_participation_ppm: i64,
    /// 机构参与度，单位 ppm。
    pub institution_participation_ppm: i64,
    /// 势力参与度，单位 ppm。
    pub faction_participation_ppm: i64,
    /// 外部资金流压力，单位为基点原始单位。
    pub external_flow_pressure_bps: i64,
    /// 关注度，单位 ppm。
    pub attention_ppm: i64,
    /// 流动性压力，单位 ppm。
    pub liquidity_stress_ppm: i64,
    /// 借券供给提示，单位为整单位数量。
    pub borrow_supply_hint_units: i64,
    /// 散户情绪，单位 ppm。
    pub retail_sentiment_ppm: i64,
    /// 机构估值缺口，单位 ppm。
    pub institution_valuation_gap_ppm: i64,
    /// 机构目标敞口，单位 ppm。
    pub institution_target_exposure_ppm: i64,
    /// 势力战略压力，单位为基点原始单位。
    pub faction_strategic_pressure_bps: i64,
    /// 战争强度，单位 ppm。
    pub war_intensity_ppm: i64,
    /// 预期战争风险，单位为基点原始单位。
    pub expected_war_risk_bps: i64,
    /// 战争适应度，单位 ppm。
    pub war_adaptation_ppm: i64,
    /// 战争疲劳度，单位 ppm。
    pub war_fatigue_ppm: i64,
    /// 实体损伤 surprise，单位为基点原始单位。
    pub material_damage_surprise_bps: i64,
    /// 全部活动来源数量，不受可见窗口截断影响。
    pub active_source_count: i64,
    /// 按展示优先级排序后的前 `MAX_VISIBLE_SOURCES` 条活动来源。
    pub sources: Vec<ParticipantAttributionSourceV1>,
}

/// 从原始参与者上下文生成确定性归因投影。
pub fn participant_attribution_projection(
    input: &ParticipantAttributionInputV1,
) -> Result<ParticipantAttributionProjectionV1, ParticipantAttributionErrorV1> {
    validate_input(input)?;

    let mut active = Vec::new();
    for signal in &input.source_signals {
        validate_signal(signal)?;
        if signal_active_on(signal, input.game_day) {
            let effective_pressure_delta_bps = effective_pressure_delta_bps(signal)?;
            active.push(ActiveSource {
                source_hash: signal.source_hash.as_str(),
                view: ParticipantAttributionSourceV1 {
                    kind: signal.kind.clone(),
                    source_day: signal.source_day,
                    market_id: signal.market_id.clone(),
                    related_commodity_id: signal.related_commodity_id.clone(),
                    pressure_delta_bps: signal.pressure_delta_bps,
                    effective_pressure_delta_bps,
                    attention_delta_ppm: signal.attention_delta_ppm,
                    source_weight_ppm: signal.source_weight_ppm,
                    expires_after_days: signal.expires_after_days,
                },
            });
        }
    }

    active.sort_by(|left, right| {
        right
            .view
            .effective_pressure_delta_bps
            .unsigned_abs()
            .cmp(&left.view.effective_pressure_delta_bps.unsigned_abs())
            .then_with(|| right.view.source_day.cmp(&left.view.source_day))
            .then_with(|| left.source_hash.cmp(right.source_hash))
    });

    let active_source_count = i64::try_from(active.len())
        .map_err(|_| ParticipantAttributionErrorV1::ArithmeticOverflow("activeSourceCount"))?;
    let sources = active
        .into_iter()
        .take(MAX_VISIBLE_SOURCES)
        .map(|source| source.view)
        .collect();

    Ok(ParticipantAttributionProjectionV1 {
        instrument_id: input.instrument_id.clone(),
        game_day: input.game_day,
        retail_flow_ppm: input.retail_flow_ppm,
        institution_flow_ppm: input.institution_flow_ppm,
        faction_flow_ppm: input.faction_flow_ppm,
        retail_participation_ppm: input.retail_participation_ppm,
        institution_participation_ppm: input.institution_participation_ppm,
        faction_participation_ppm: input.faction_participation_ppm,
        external_flow_pressure_bps: input.external_flow_pressure_bps,
        attention_ppm: input.attention_ppm,
        liquidity_stress_ppm: input.liquidity_stress_ppm,
        borrow_supply_hint_units: input.borrow_supply_hint_units,
        retail_sentiment_ppm: input.retail_sentiment_ppm,
        institution_valuation_gap_ppm: input.institution_valuation_gap_ppm,
        institution_target_exposure_ppm: input.institution_target_exposure_ppm,
        faction_strategic_pressure_bps: input.faction_strategic_pressure_bps,
        war_intensity_ppm: input.war_intensity_ppm,
        expected_war_risk_bps: input.expected_war_risk_bps,
        war_adaptation_ppm: input.war_adaptation_ppm,
        war_fatigue_ppm: input.war_fatigue_ppm,
        material_damage_surprise_bps: input.material_damage_surprise_bps,
        active_source_count,
        sources,
    })
}

struct ActiveSource<'a> {
    view: ParticipantAttributionSourceV1,
    source_hash: &'a str,
}

fn validate_input(
    input: &ParticipantAttributionInputV1,
) -> Result<(), ParticipantAttributionErrorV1> {
    if !is_instrument_id(&input.instrument_id) {
        return Err(ParticipantAttributionErrorV1::InvalidInput("instrumentId"));
    }
    if input.game_day < 0 {
        return Err(ParticipantAttributionErrorV1::InvalidInput("gameDay"));
    }
    for (value, field) in [
        (input.retail_flow_ppm, "retailFlowPpm"),
        (input.institution_flow_ppm, "institutionFlowPpm"),
        (input.faction_flow_ppm, "factionFlowPpm"),
        (input.retail_sentiment_ppm, "retailSentimentPpm"),
        (
            input.institution_valuation_gap_ppm,
            "institutionValuationGapPpm",
        ),
    ] {
        require_general_ppm(value, field)?;
    }
    for (value, field) in [
        (input.retail_participation_ppm, "retailParticipationPpm"),
        (
            input.institution_participation_ppm,
            "institutionParticipationPpm",
        ),
        (input.faction_participation_ppm, "factionParticipationPpm"),
        (input.attention_ppm, "attentionPpm"),
        (input.liquidity_stress_ppm, "liquidityStressPpm"),
        (
            input.institution_target_exposure_ppm,
            "institutionTargetExposurePpm",
        ),
        (input.war_intensity_ppm, "warIntensityPpm"),
        (input.war_adaptation_ppm, "warAdaptationPpm"),
        (input.war_fatigue_ppm, "warFatiguePpm"),
    ] {
        require_unit_interval_ppm(value, field)?;
    }
    for (value, field) in [
        (input.external_flow_pressure_bps, "externalFlowPressureBps"),
        (
            input.faction_strategic_pressure_bps,
            "factionStrategicPressureBps",
        ),
    ] {
        require_general_bps(value, field)?;
    }
    for (value, field) in [
        (input.expected_war_risk_bps, "expectedWarRiskBps"),
        (
            input.material_damage_surprise_bps,
            "materialDamageSurpriseBps",
        ),
    ] {
        if !(0..=RATE_BPS_ABS_LIMIT).contains(&value) {
            return Err(ParticipantAttributionErrorV1::InvalidInput(field));
        }
    }
    if !(0..=QUANTITY_MAX_UNITS).contains(&input.borrow_supply_hint_units) {
        return Err(ParticipantAttributionErrorV1::InvalidInput(
            "borrowSupplyHintUnits",
        ));
    }
    Ok(())
}

fn validate_signal(
    signal: &ParticipantAttributionSignalV1,
) -> Result<(), ParticipantAttributionErrorV1> {
    if !KNOWN_SIGNAL_KINDS.contains(&signal.kind.as_str()) {
        return Err(ParticipantAttributionErrorV1::InvalidInput("kind"));
    }
    if signal.source_day < 0 {
        return Err(ParticipantAttributionErrorV1::InvalidInput("sourceDay"));
    }
    if !is_stable_id(&signal.market_id) {
        return Err(ParticipantAttributionErrorV1::InvalidInput("marketId"));
    }
    if let Some(related) = signal.related_commodity_id.as_deref() {
        if !is_stable_id(related) {
            return Err(ParticipantAttributionErrorV1::InvalidInput(
                "relatedCommodityId",
            ));
        }
    }
    require_general_bps(signal.pressure_delta_bps, "pressureDeltaBps")?;
    require_general_ppm(signal.attention_delta_ppm, "attentionDeltaPpm")?;
    require_unit_interval_ppm(signal.source_weight_ppm, "sourceWeightPpm")?;
    if !(0..=ECONOMIC_DAYS_MAX).contains(&signal.expires_after_days) {
        return Err(ParticipantAttributionErrorV1::InvalidInput(
            "expiresAfterDays",
        ));
    }
    if !is_hash_ref(&signal.source_hash) {
        return Err(ParticipantAttributionErrorV1::InvalidInput("sourceHash"));
    }
    Ok(())
}

fn require_general_ppm(
    value: i64,
    field: &'static str,
) -> Result<(), ParticipantAttributionErrorV1> {
    if !(-RATE_PPM_ABS_LIMIT..=RATE_PPM_ABS_LIMIT).contains(&value) {
        return Err(ParticipantAttributionErrorV1::InvalidInput(field));
    }
    Ok(())
}

fn require_unit_interval_ppm(
    value: i64,
    field: &'static str,
) -> Result<(), ParticipantAttributionErrorV1> {
    if !(0..=UNIT_INTERVAL_MAX_PPM).contains(&value) {
        return Err(ParticipantAttributionErrorV1::InvalidInput(field));
    }
    Ok(())
}

fn require_general_bps(
    value: i64,
    field: &'static str,
) -> Result<(), ParticipantAttributionErrorV1> {
    if !(-RATE_BPS_ABS_LIMIT..=RATE_BPS_ABS_LIMIT).contains(&value) {
        return Err(ParticipantAttributionErrorV1::InvalidInput(field));
    }
    Ok(())
}

fn signal_active_on(signal: &ParticipantAttributionSignalV1, game_day: i64) -> bool {
    if game_day < signal.source_day {
        return false;
    }
    game_day
        .checked_sub(signal.source_day)
        .is_some_and(|elapsed| elapsed <= signal.expires_after_days)
}

fn effective_pressure_delta_bps(
    signal: &ParticipantAttributionSignalV1,
) -> Result<i64, ParticipantAttributionErrorV1> {
    shared_source_pressure(signal.pressure_delta_bps, signal.source_weight_ppm).ok_or(
        ParticipantAttributionErrorV1::ArithmeticOverflow("effectivePressureDeltaBps"),
    )
}

fn is_lower_identifier(value: &str) -> bool {
    let mut bytes = value.bytes();
    let Some(first) = bytes.next() else {
        return false;
    };
    first.is_ascii_lowercase()
        && bytes.all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(byte, b'_' | b'.' | b':' | b'-')
        })
}

fn is_stable_id(value: &str) -> bool {
    is_lower_identifier(value) && value.len() <= 96
}

fn is_instrument_id(value: &str) -> bool {
    is_lower_identifier(value) && value.len() <= 64
}

fn is_hash_ref(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

#[cfg(test)]
#[allow(clippy::arithmetic_side_effects, clippy::expect_used)]
mod tests {
    use super::{
        participant_attribution_projection, ParticipantAttributionErrorV1,
        ParticipantAttributionInputV1, ParticipantAttributionSignalV1, MAX_VISIBLE_SOURCES,
    };

    fn input(signals: Vec<ParticipantAttributionSignalV1>) -> ParticipantAttributionInputV1 {
        ParticipantAttributionInputV1 {
            instrument_id: "equity:a".to_owned(),
            game_day: 11,
            retail_flow_ppm: 10_000,
            institution_flow_ppm: 20_000,
            faction_flow_ppm: 30_000,
            retail_participation_ppm: 100_000,
            institution_participation_ppm: 200_000,
            faction_participation_ppm: 300_000,
            external_flow_pressure_bps: 40_000,
            attention_ppm: 500_000,
            liquidity_stress_ppm: 100_000,
            borrow_supply_hint_units: 2,
            retail_sentiment_ppm: 50_000,
            institution_valuation_gap_ppm: -25_000,
            institution_target_exposure_ppm: 400_000,
            faction_strategic_pressure_bps: 30_000,
            war_intensity_ppm: 100_000,
            expected_war_risk_bps: 20_000,
            war_adaptation_ppm: 30_000,
            war_fatigue_ppm: 40_000,
            material_damage_surprise_bps: 10_000,
            source_signals: signals,
        }
    }

    fn signal(
        source_hash: &str,
        market_id: &str,
        source_day: i64,
        pressure_delta_bps: i64,
        source_weight_ppm: i64,
        expires_after_days: i64,
    ) -> ParticipantAttributionSignalV1 {
        ParticipantAttributionSignalV1 {
            kind: "INDUSTRY_DISRUPTION".to_owned(),
            source_day,
            market_id: market_id.to_owned(),
            related_commodity_id: Some("commodity-a".to_owned()),
            pressure_delta_bps,
            attention_delta_ppm: 100_000,
            source_weight_ppm,
            expires_after_days,
            source_hash: source_hash.to_owned(),
        }
    }

    #[test]
    fn projects_committed_fields_and_sorts_by_effective_pressure_day_and_hash() {
        let projection = participant_attribution_projection(&input(vec![
            signal(&"a".repeat(64), "market-a", 10, -1_000_000, 800_000, 5),
            signal(&"b".repeat(64), "market-a", 11, -3_000_000, 800_000, 5),
            signal(&"c".repeat(64), "market-a", 1, -9_000_000, 1_000_000, 1),
        ]))
        .expect("projection");

        assert_eq!(projection.instrument_id, "equity:a");
        assert_eq!(projection.game_day, 11);
        assert_eq!(projection.active_source_count, 2);
        assert_eq!(projection.sources.len(), 2);
        assert_eq!(projection.sources[0].source_day, 11);
        assert_eq!(projection.sources[0].pressure_delta_bps, -3_000_000);
        assert_eq!(
            projection.sources[0].effective_pressure_delta_bps,
            -2_400_000
        );
        assert_eq!(projection.sources[1].source_day, 10);
    }

    #[test]
    fn equal_effective_pressure_uses_day_then_source_hash_and_hides_hash() {
        let projection = participant_attribution_projection(&input(vec![
            signal(&"b".repeat(64), "market-b", 10, -1_000_000, 800_000, 5),
            signal(&"a".repeat(64), "market-a", 10, -1_000_000, 800_000, 5),
            signal(&"c".repeat(64), "market-c", 11, -1_000_000, 800_000, 5),
        ]))
        .expect("projection");
        assert_eq!(projection.sources[0].source_day, 11);
        assert_eq!(projection.sources[1].market_id, "market-a");
        assert_eq!(projection.sources[2].market_id, "market-b");
        assert_eq!(projection.sources.len(), 3);
    }

    #[test]
    fn active_source_count_is_not_truncated_by_visible_window() {
        let signals = (0..(MAX_VISIBLE_SOURCES + 1))
            .map(|index| {
                signal(
                    &format!("{index:064x}"),
                    "market-a",
                    11,
                    -1_000 - i64::try_from(index).expect("index"),
                    1_000_000,
                    5,
                )
            })
            .collect();
        let projection = participant_attribution_projection(&input(signals)).expect("projection");
        assert_eq!(
            projection.active_source_count,
            i64::try_from(MAX_VISIBLE_SOURCES + 1).expect("count")
        );
        assert_eq!(projection.sources.len(), MAX_VISIBLE_SOURCES);
    }

    #[test]
    fn invalid_fields_fail_closed() {
        let mut invalid_day = input(Vec::new());
        invalid_day.game_day = -1;
        assert_eq!(
            participant_attribution_projection(&invalid_day),
            Err(ParticipantAttributionErrorV1::InvalidInput("gameDay"))
        );

        let mut invalid_kind = input(vec![signal(&"a".repeat(64), "market-a", 10, 0, 0, 5)]);
        invalid_kind.source_signals[0].kind = "UNKNOWN".to_owned();
        assert_eq!(
            participant_attribution_projection(&invalid_kind),
            Err(ParticipantAttributionErrorV1::InvalidInput("kind"))
        );

        let invalid_weight = input(vec![signal(
            &"a".repeat(64),
            "market-a",
            10,
            0,
            1_000_001,
            5,
        )]);
        assert_eq!(
            participant_attribution_projection(&invalid_weight),
            Err(ParticipantAttributionErrorV1::InvalidInput(
                "sourceWeightPpm"
            ))
        );
    }
}
