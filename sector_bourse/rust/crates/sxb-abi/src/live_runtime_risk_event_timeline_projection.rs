//! 风险事件时间线投影的只读 ABI。
//!
//! 职责：严格解析风险结果、市场状态、订单事件和有界窗口，调用 `sxb-application` 单源投影。
//! 边界：不读取 live handle、订单仓库、账本、游戏 API 或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    project_risk_event_timeline, RiskEventMarketInputV1, RiskEventOrderEventInputV1,
    RiskEventRiskResultInputV1, RiskEventTimelineErrorV1, RiskEventTimelineEventV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct TimelineRequest {
    maximum_events: i32,
    risk_result: Option<RiskResultRequest>,
    markets: Vec<MarketRequest>,
    order_events: Vec<OrderEventRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RiskResultRequest {
    available: bool,
    reason_code: Option<String>,
    as_of_tick: Option<i64>,
    status: Option<String>,
    margin_equity_minor_units: Option<i64>,
    risk_buffer_minor_units: Option<i64>,
    requires_liquidation: Option<bool>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarketRequest {
    instrument_id: String,
    instrument_status: String,
    availability: String,
    tick: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OrderEventRequest {
    tick: i64,
    sequence: i64,
    to_status: String,
    reason_code: Option<String>,
    order_id: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct TimelineResult {
    schema_version: u32,
    status: &'static str,
    events: Vec<EventResult>,
    diagnostic_code: Option<&'static str>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct EventResult {
    tick: i64,
    sequence: i64,
    kind: &'static str,
    severity: &'static str,
    code: String,
    detail: String,
}

impl TimelineResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            events: Vec::new(),
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_typed(request: TimelineRequest) -> TimelineResult {
    let serialize = |value: TimelineResult| value;
    let risk_result = match request.risk_result {
        None => None,
        Some(risk) => match risk_result_input(risk) {
            Ok(risk) => Some(risk),
            Err(error) => return serialize(TimelineResult::invalid(error.diagnostic_code())),
        },
    };
    let markets = request
        .markets
        .into_iter()
        .map(|market| RiskEventMarketInputV1 {
            instrument_id: market.instrument_id,
            instrument_status: market.instrument_status,
            availability: market.availability,
            tick: market.tick,
        })
        .collect::<Vec<_>>();
    let order_events = request
        .order_events
        .into_iter()
        .map(|event| RiskEventOrderEventInputV1 {
            tick: event.tick,
            sequence: event.sequence,
            to_status: event.to_status,
            reason_code: event.reason_code,
            order_id: event.order_id,
        })
        .collect::<Vec<_>>();
    match project_risk_event_timeline(
        risk_result.as_ref(),
        &markets,
        &order_events,
        request.maximum_events,
    ) {
        Ok(events) => serialize(TimelineResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            events: events.into_iter().map(event_result).collect(),
            diagnostic_code: None,
        }),
        Err(error) => serialize(TimelineResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(TimelineResult::invalid("SXB-RISK-TIMELINE-CAPACITY"));
    }
    let request: TimelineRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(TimelineResult::invalid("SXB-RISK-TIMELINE-REQUEST")),
    };
    let risk_result = match request.risk_result {
        None => None,
        Some(risk) => match risk_result_input(risk) {
            Ok(risk) => Some(risk),
            Err(error) => return serialize(TimelineResult::invalid(error.diagnostic_code())),
        },
    };
    let markets = request
        .markets
        .into_iter()
        .map(|market| RiskEventMarketInputV1 {
            instrument_id: market.instrument_id,
            instrument_status: market.instrument_status,
            availability: market.availability,
            tick: market.tick,
        })
        .collect::<Vec<_>>();
    let order_events = request
        .order_events
        .into_iter()
        .map(|event| RiskEventOrderEventInputV1 {
            tick: event.tick,
            sequence: event.sequence,
            to_status: event.to_status,
            reason_code: event.reason_code,
            order_id: event.order_id,
        })
        .collect::<Vec<_>>();
    match project_risk_event_timeline(
        risk_result.as_ref(),
        &markets,
        &order_events,
        request.maximum_events,
    ) {
        Ok(events) => serialize(TimelineResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            events: events.into_iter().map(event_result).collect(),
            diagnostic_code: None,
        }),
        Err(error) => serialize(TimelineResult::invalid(error.diagnostic_code())),
    }
}

fn risk_result_input(
    risk: RiskResultRequest,
) -> Result<RiskEventRiskResultInputV1, RiskEventTimelineErrorV1> {
    if risk.available {
        if risk.reason_code.is_some() {
            return Err(RiskEventTimelineErrorV1::InvalidRiskResult);
        }
        let as_of_tick = risk
            .as_of_tick
            .ok_or(RiskEventTimelineErrorV1::InvalidRiskResult)?;
        let status = risk
            .status
            .ok_or(RiskEventTimelineErrorV1::InvalidRiskResult)?;
        let margin_equity_minor_units = risk
            .margin_equity_minor_units
            .ok_or(RiskEventTimelineErrorV1::InvalidRiskResult)?;
        let risk_buffer_minor_units = risk
            .risk_buffer_minor_units
            .ok_or(RiskEventTimelineErrorV1::InvalidRiskResult)?;
        let requires_liquidation = risk
            .requires_liquidation
            .ok_or(RiskEventTimelineErrorV1::InvalidRiskResult)?;
        Ok(RiskEventRiskResultInputV1::Available {
            as_of_tick,
            status,
            margin_equity_minor_units,
            risk_buffer_minor_units,
            requires_liquidation,
        })
    } else {
        if risk.as_of_tick.is_some()
            || risk.status.is_some()
            || risk.margin_equity_minor_units.is_some()
            || risk.risk_buffer_minor_units.is_some()
            || risk.requires_liquidation.is_some()
        {
            return Err(RiskEventTimelineErrorV1::InvalidRiskResult);
        }
        Ok(RiskEventRiskResultInputV1::Unavailable {
            reason_code: risk.reason_code,
        })
    }
}

fn event_result(event: RiskEventTimelineEventV1) -> EventResult {
    EventResult {
        tick: event.tick,
        sequence: event.sequence,
        kind: event.kind.as_str(),
        severity: event.severity.as_str(),
        code: event.code,
        detail: event.detail,
    }
}

#[cfg(test)]
fn serialize(result: TimelineResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"events\":[],\"diagnosticCode\":\"SXB-RISK-TIMELINE-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_risk_event_timeline_projection.rs
#[path = "wire_generated/live_runtime_risk_event_timeline_projection.rs"]
mod _sxb_wire_generated_live_runtime_risk_event_timeline_projection;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_risk_event_timeline_projection::*;
// @sxb-wire-bindings-end live_runtime_risk_event_timeline_projection.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_and_windows_mixed_timeline_events() {
        let result = parse(&project_json(
            r#"{"maximumEvents":2,"riskResult":{"available":false,"reasonCode":"MISSING_MARK","asOfTick":null,"status":null,"marginEquityMinorUnits":null,"riskBufferMinorUnits":null,"requiresLiquidation":null},"markets":[{"instrumentId":"equity:a","instrumentStatus":"SUSPENDED","availability":"HALTED","tick":1}],"orderEvents":[{"tick":9,"sequence":1,"toStatus":"PARTIALLY_FILLED","reasonCode":null,"orderId":"order-a"},{"tick":10,"sequence":2,"toStatus":"PARTIALLY_FILLED","reasonCode":null,"orderId":"order-a"}]}"#,
        ));
        assert_eq!(result["status"], "PROJECTED");
        assert_eq!(result["events"].as_array().expect("events").len(), 2);
        assert_eq!(result["events"][0]["tick"], 10);
        assert_eq!(result["events"][0]["kind"], "ORDER");
        assert_eq!(result["events"][1]["tick"], 9);
    }

    #[test]
    fn contradictory_risk_result_and_extra_fields_fail_closed() {
        let contradiction = parse(&project_json(
            r#"{"maximumEvents":20,"riskResult":{"available":false,"reasonCode":null,"asOfTick":1,"status":null,"marginEquityMinorUnits":null,"riskBufferMinorUnits":null,"requiresLiquidation":null},"markets":[],"orderEvents":[]}"#,
        ));
        assert_eq!(
            contradiction["diagnosticCode"],
            "SXB-RISK-TIMELINE-RISK-RESULT"
        );
        let extra = parse(&project_json(
            r#"{"maximumEvents":20,"riskResult":null,"markets":[],"orderEvents":[],"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-RISK-TIMELINE-REQUEST");
    }
}
