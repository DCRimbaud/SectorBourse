//! 风险/市场/订单事件时间线只读投影。
//!
//! 职责：把同一已提交快照的风险状态、市场可用性和订单生命周期事件筛选、分级、排序并取窗口。
//! 边界：只消费不可变原始字段，不读取游戏 API、不重新计算风险、不修改订单或账本。

/// 时间线事件类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RiskEventKindV1 {
    /// 账户风险状态。
    Risk,
    /// 市场生命周期或可用性。
    Market,
    /// 订单生命周期。
    Order,
}

impl RiskEventKindV1 {
    /// 返回稳定 ABI 枚举名。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Risk => "RISK",
            Self::Market => "MARKET",
            Self::Order => "ORDER",
        }
    }
}

/// 时间线事件严重度。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RiskEventSeverityV1 {
    /// 常规状态。
    Info,
    /// 需要关注。
    Warning,
    /// 停止新增风险或已经不可用。
    Critical,
}

impl RiskEventSeverityV1 {
    /// 返回稳定 ABI 枚举名。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Info => "INFO",
            Self::Warning => "WARNING",
            Self::Critical => "CRITICAL",
        }
    }
}

/// 已提交账户风险结果输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum RiskEventRiskResultInputV1 {
    /// 风险结果不可用，保留稳定原因或 UNKNOWN。
    Unavailable {
        /// 可选稳定原因代码。
        reason_code: Option<String>,
    },
    /// 有效的风险快照。
    Available {
        /// 风险快照对应 tick。
        as_of_tick: i64,
        /// 风险状态枚举名。
        status: String,
        /// 保证金权益最小货币单位。
        margin_equity_minor_units: i64,
        /// 风险缓冲最小货币单位。
        risk_buffer_minor_units: i64,
        /// 是否已要求强平。
        requires_liquidation: bool,
    },
}

/// 单个市场状态输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RiskEventMarketInputV1 {
    /// 标的稳定标识。
    pub instrument_id: String,
    /// 工具生命周期状态枚举名。
    pub instrument_status: String,
    /// 工具交易可用性枚举名。
    pub availability: String,
    /// 市场快照 tick。
    pub tick: i64,
}

/// 单条订单生命周期事件输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RiskEventOrderEventInputV1 {
    /// 事件 tick。
    pub tick: i64,
    /// 同 tick 内事件序号。
    pub sequence: i64,
    /// 目标订单状态枚举名。
    pub to_status: String,
    /// 可选原因代码。
    pub reason_code: Option<String>,
    /// 订单稳定标识。
    pub order_id: String,
}

/// 一条不可变时间线事件。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RiskEventTimelineEventV1 {
    /// 事件 tick。
    pub tick: i64,
    /// 同 tick 内稳定排序序列。
    pub sequence: i64,
    /// 事件类别。
    pub kind: RiskEventKindV1,
    /// UI 严重度。
    pub severity: RiskEventSeverityV1,
    /// 稳定原因或状态代码。
    pub code: String,
    /// 已裁剪、非空的可见明细。
    pub detail: String,
}

/// 风险时间线投影的稳定拒绝原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RiskEventTimelineErrorV1 {
    /// 可见窗口必须为正。
    InvalidWindow,
    /// 输入字段为空或含控制字符。
    InvalidText,
    /// tick 或序列为负数。
    NegativePosition,
    /// 风险状态枚举名未知。
    InvalidRiskStatus,
    /// 订单状态枚举名未知。
    InvalidOrderStatus,
    /// 风险结果可用/不可用字段组合矛盾。
    InvalidRiskResult,
}

impl RiskEventTimelineErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidWindow => "SXB-RISK-TIMELINE-WINDOW",
            Self::InvalidText => "SXB-RISK-TIMELINE-TEXT",
            Self::NegativePosition => "SXB-RISK-TIMELINE-POSITION",
            Self::InvalidRiskStatus => "SXB-RISK-TIMELINE-RISK-STATUS",
            Self::InvalidOrderStatus => "SXB-RISK-TIMELINE-ORDER-STATUS",
            Self::InvalidRiskResult => "SXB-RISK-TIMELINE-RISK-RESULT",
        }
    }
}

/// 投影最多 `maximum_events` 条按 tick/序列倒序的风险时间线事件。
pub fn project_risk_event_timeline(
    risk_result: Option<&RiskEventRiskResultInputV1>,
    markets: &[RiskEventMarketInputV1],
    order_events: &[RiskEventOrderEventInputV1],
    maximum_events: i32,
) -> Result<Vec<RiskEventTimelineEventV1>, RiskEventTimelineErrorV1> {
    if maximum_events <= 0 {
        return Err(RiskEventTimelineErrorV1::InvalidWindow);
    }
    let mut events = Vec::new();
    if let Some(risk_result) = risk_result {
        append_risk_event(&mut events, risk_result)?;
    }
    for market in markets {
        append_market_event(&mut events, market)?;
    }
    for event in order_events {
        append_order_event(&mut events, event)?;
    }
    events.sort_by(|left, right| {
        right
            .tick
            .cmp(&left.tick)
            .then_with(|| right.sequence.cmp(&left.sequence))
            .then_with(|| left.code.cmp(&right.code))
            .then_with(|| left.detail.cmp(&right.detail))
    });
    events.truncate(usize::try_from(maximum_events).unwrap_or(usize::MAX));
    Ok(events)
}

fn append_risk_event(
    events: &mut Vec<RiskEventTimelineEventV1>,
    input: &RiskEventRiskResultInputV1,
) -> Result<(), RiskEventTimelineErrorV1> {
    match input {
        RiskEventRiskResultInputV1::Unavailable { reason_code } => {
            let detail = reason_code
                .as_deref()
                .map(require_text)
                .transpose()?
                .unwrap_or("UNKNOWN");
            events.push(RiskEventTimelineEventV1 {
                tick: 0,
                sequence: 0,
                kind: RiskEventKindV1::Risk,
                severity: RiskEventSeverityV1::Critical,
                code: "RISK_UNAVAILABLE".to_owned(),
                detail: detail.to_owned(),
            });
        }
        RiskEventRiskResultInputV1::Available {
            as_of_tick,
            status,
            margin_equity_minor_units,
            risk_buffer_minor_units,
            requires_liquidation,
        } => {
            if *as_of_tick < 0 {
                return Err(RiskEventTimelineErrorV1::NegativePosition);
            }
            let status = require_text(status)?;
            let severity = risk_severity(status)?;
            let mut detail = format!(
                "marginEquity={} buffer={}",
                margin_equity_minor_units, risk_buffer_minor_units
            );
            if *requires_liquidation {
                detail.push_str(" liquidation=required");
            }
            events.push(RiskEventTimelineEventV1 {
                tick: *as_of_tick,
                sequence: 0,
                kind: RiskEventKindV1::Risk,
                severity,
                code: status.to_owned(),
                detail,
            });
        }
    }
    Ok(())
}

fn append_market_event(
    events: &mut Vec<RiskEventTimelineEventV1>,
    input: &RiskEventMarketInputV1,
) -> Result<(), RiskEventTimelineErrorV1> {
    if input.tick < 0 {
        return Err(RiskEventTimelineErrorV1::NegativePosition);
    }
    let instrument_id = require_text(&input.instrument_id)?;
    let status = require_text(&input.instrument_status)?;
    let availability = require_text(&input.availability)?;
    if status == "ACTIVE" && availability == "TRADABLE" {
        return Ok(());
    }
    events.push(RiskEventTimelineEventV1 {
        tick: input.tick,
        sequence: 0,
        kind: RiskEventKindV1::Market,
        severity: if availability == "TRADABLE" {
            RiskEventSeverityV1::Warning
        } else {
            RiskEventSeverityV1::Critical
        },
        code: format!("{status}_{availability}"),
        detail: instrument_id.to_owned(),
    });
    Ok(())
}

fn append_order_event(
    events: &mut Vec<RiskEventTimelineEventV1>,
    input: &RiskEventOrderEventInputV1,
) -> Result<(), RiskEventTimelineErrorV1> {
    if input.tick < 0 || input.sequence < 0 {
        return Err(RiskEventTimelineErrorV1::NegativePosition);
    }
    let status = require_text(&input.to_status)?;
    let severity = order_severity(status)?;
    let order_id = require_text(&input.order_id)?;
    let code = match input.reason_code.as_deref() {
        Some(reason) => require_text(reason)?.to_owned(),
        None => status.to_owned(),
    };
    events.push(RiskEventTimelineEventV1 {
        tick: input.tick,
        sequence: input.sequence,
        kind: RiskEventKindV1::Order,
        severity,
        code,
        detail: order_id.to_owned(),
    });
    Ok(())
}

fn risk_severity(status: &str) -> Result<RiskEventSeverityV1, RiskEventTimelineErrorV1> {
    match status {
        "LIQUIDATION_REQUIRED" => Ok(RiskEventSeverityV1::Critical),
        "MARGIN_CALL" | "WARNING" => Ok(RiskEventSeverityV1::Warning),
        "HEALTHY" | "NO_EXPOSURE" => Ok(RiskEventSeverityV1::Info),
        _ => Err(RiskEventTimelineErrorV1::InvalidRiskStatus),
    }
}

fn order_severity(status: &str) -> Result<RiskEventSeverityV1, RiskEventTimelineErrorV1> {
    match status {
        "REJECTED" | "CANCELLED" => Ok(RiskEventSeverityV1::Critical),
        "PENDING_PROTECTION" | "PARTIALLY_FILLED" | "PARTIALLY_FILLED_CANCELLED" | "EXPIRED" => {
            Ok(RiskEventSeverityV1::Warning)
        }
        "PENDING_TRIGGER" | "ACTIVE" | "SUSPENDED" | "COMPLETED" => Ok(RiskEventSeverityV1::Info),
        _ => Err(RiskEventTimelineErrorV1::InvalidOrderStatus),
    }
}

fn require_text(value: &str) -> Result<&str, RiskEventTimelineErrorV1> {
    if value.chars().any(char::is_control) {
        return Err(RiskEventTimelineErrorV1::InvalidText);
    }
    let checked = value.trim();
    if checked.is_empty() {
        return Err(RiskEventTimelineErrorV1::InvalidText);
    }
    Ok(checked)
}

#[cfg(test)]
mod tests {
    use super::{
        project_risk_event_timeline, RiskEventKindV1, RiskEventMarketInputV1,
        RiskEventOrderEventInputV1, RiskEventRiskResultInputV1, RiskEventSeverityV1,
        RiskEventTimelineErrorV1,
    };

    #[test]
    fn empty_snapshot_produces_empty_timeline() {
        assert!(project_risk_event_timeline(None, &[], &[], 20)
            .expect("timeline")
            .is_empty());
    }

    #[test]
    fn unavailable_risk_becomes_critical_risk_event() {
        let events = project_risk_event_timeline(
            Some(&RiskEventRiskResultInputV1::Unavailable {
                reason_code: Some("MISSING_MARK".to_owned()),
            }),
            &[],
            &[],
            20,
        )
        .expect("timeline");
        assert_eq!(events.len(), 1);
        assert_eq!(events[0].kind, RiskEventKindV1::Risk);
        assert_eq!(events[0].severity, RiskEventSeverityV1::Critical);
        assert_eq!(events[0].code, "RISK_UNAVAILABLE");
        assert_eq!(events[0].detail, "MISSING_MARK");
    }

    #[test]
    fn orders_are_newest_first_and_window_keeps_newest() {
        let order_events = [
            RiskEventOrderEventInputV1 {
                tick: 9,
                sequence: 1,
                to_status: "PARTIALLY_FILLED".to_owned(),
                reason_code: None,
                order_id: "order-a".to_owned(),
            },
            RiskEventOrderEventInputV1 {
                tick: 10,
                sequence: 2,
                to_status: "PARTIALLY_FILLED".to_owned(),
                reason_code: None,
                order_id: "order-a".to_owned(),
            },
        ];
        let events = project_risk_event_timeline(None, &[], &order_events, 2).expect("timeline");
        assert_eq!(events.len(), 2);
        assert_eq!((events[0].tick, events[0].sequence), (10, 2));
        assert_eq!((events[1].tick, events[1].sequence), (9, 1));
        let newest = project_risk_event_timeline(None, &[], &order_events, 1).expect("newest");
        assert_eq!(newest.len(), 1);
        assert_eq!(newest[0].tick, 10);
    }

    #[test]
    fn market_and_risk_mappings_match_stable_codes() {
        let markets = [
            RiskEventMarketInputV1 {
                instrument_id: "equity:a".to_owned(),
                instrument_status: "ACTIVE".to_owned(),
                availability: "TRADABLE".to_owned(),
                tick: 1,
            },
            RiskEventMarketInputV1 {
                instrument_id: "equity:b".to_owned(),
                instrument_status: "SUSPENDED".to_owned(),
                availability: "HALTED".to_owned(),
                tick: 2,
            },
        ];
        let events = project_risk_event_timeline(
            Some(&RiskEventRiskResultInputV1::Available {
                as_of_tick: 3,
                status: "WARNING".to_owned(),
                margin_equity_minor_units: -5,
                risk_buffer_minor_units: 7,
                requires_liquidation: false,
            }),
            &markets,
            &[],
            20,
        )
        .expect("timeline");
        assert_eq!(events.len(), 2);
        assert_eq!(events[0].code, "WARNING");
        assert_eq!(events[0].severity, RiskEventSeverityV1::Warning);
        assert_eq!(events[0].detail, "marginEquity=-5 buffer=7");
        assert_eq!(events[1].code, "SUSPENDED_HALTED");
    }

    #[test]
    fn invalid_window_and_blank_text_fail_closed() {
        assert_eq!(
            project_risk_event_timeline(None, &[], &[], 0),
            Err(RiskEventTimelineErrorV1::InvalidWindow)
        );
        assert_eq!(
            project_risk_event_timeline(
                None,
                &[RiskEventMarketInputV1 {
                    instrument_id: " ".to_owned(),
                    instrument_status: "ACTIVE".to_owned(),
                    availability: "HALTED".to_owned(),
                    tick: 0,
                }],
                &[],
                1
            ),
            Err(RiskEventTimelineErrorV1::InvalidText)
        );
    }
}
