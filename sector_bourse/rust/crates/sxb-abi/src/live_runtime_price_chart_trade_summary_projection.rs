//! K 线交易悬浮卡 FIFO 摘要的无状态 ABI。
//!
//! 职责：严格解析逐笔成交请求并调用 `sxb-application` 单源投影。
//! 边界：不读取 live handle、账户、订单仓库、游戏 API 或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    price_chart_trade_summaries, PriceChartTradeEffectV1, PriceChartTradeInputV1,
    PriceChartTradeSideV1, PriceChartTradeSummaryV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProjectionRequest {
    instrument_id: String,
    inputs: Vec<InputRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct InputRequest {
    fill_id: String,
    instrument_id: String,
    side: SideRequest,
    game_day: i64,
    transaction_tick: i64,
    quantity_units: i64,
    fill_price_raw: i64,
    realized_pnl_minor_units: Option<i64>,
    effect: EffectRequest,
}

#[derive(Deserialize)]
enum SideRequest {
    #[serde(rename = "BUY")]
    Buy,
    #[serde(rename = "SELL")]
    Sell,
}

#[derive(Deserialize)]
enum EffectRequest {
    #[serde(rename = "OPEN_LONG")]
    OpenLong,
    #[serde(rename = "CLOSE_LONG")]
    CloseLong,
    #[serde(rename = "OPEN_SHORT")]
    OpenShort,
    #[serde(rename = "CLOSE_SHORT")]
    CloseShort,
    #[serde(rename = "UNKNOWN")]
    Unknown,
}

impl From<SideRequest> for PriceChartTradeSideV1 {
    fn from(value: SideRequest) -> Self {
        match value {
            SideRequest::Buy => Self::Buy,
            SideRequest::Sell => Self::Sell,
        }
    }
}

impl From<EffectRequest> for PriceChartTradeEffectV1 {
    fn from(value: EffectRequest) -> Self {
        match value {
            EffectRequest::OpenLong => Self::OpenLong,
            EffectRequest::CloseLong => Self::CloseLong,
            EffectRequest::OpenShort => Self::OpenShort,
            EffectRequest::CloseShort => Self::CloseShort,
            EffectRequest::Unknown => Self::Unknown,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProjectionResult {
    schema_version: u32,
    status: &'static str,
    summaries: Vec<SummaryResult>,
    diagnostic_code: Option<&'static str>,
}

impl ProjectionResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            summaries: Vec::new(),
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SummaryResult {
    instrument_id: String,
    close_fill_id: String,
    first_open_fill_id: String,
    short_position: bool,
    quantity_units: i64,
    open_price_raw: i64,
    close_price_raw: i64,
    open_day_id: i64,
    open_tick: i64,
    close_day_id: i64,
    close_tick: i64,
    realized_pnl_minor_units: i64,
    cost_minor_units: Option<i64>,
}

impl From<PriceChartTradeSummaryV1> for SummaryResult {
    fn from(value: PriceChartTradeSummaryV1) -> Self {
        Self {
            instrument_id: value.instrument_id,
            close_fill_id: value.close_fill_id,
            first_open_fill_id: value.first_open_fill_id,
            short_position: value.short_position,
            quantity_units: value.quantity_units,
            open_price_raw: value.open_price_raw,
            close_price_raw: value.close_price_raw,
            open_day_id: value.open_day_id,
            open_tick: value.open_tick,
            close_day_id: value.close_day_id,
            close_tick: value.close_tick,
            realized_pnl_minor_units: value.realized_pnl_minor_units,
            cost_minor_units: value.cost_minor_units,
        }
    }
}

fn project_typed(request: ProjectionRequest) -> ProjectionResult {
    let serialize = |value: ProjectionResult| value;
    let inputs = request
        .inputs
        .into_iter()
        .map(|input| PriceChartTradeInputV1 {
            fill_id: input.fill_id,
            instrument_id: input.instrument_id,
            side: input.side.into(),
            game_day: input.game_day,
            transaction_tick: input.transaction_tick,
            quantity_units: input.quantity_units,
            fill_price_raw: input.fill_price_raw,
            realized_pnl_minor_units: input.realized_pnl_minor_units,
            effect: input.effect.into(),
        })
        .collect::<Vec<_>>();
    match price_chart_trade_summaries(&request.instrument_id, &inputs) {
        Ok(summaries) => serialize(ProjectionResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            summaries: summaries.into_iter().map(SummaryResult::from).collect(),
            diagnostic_code: None,
        }),
        Err(error) => serialize(ProjectionResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(ProjectionResult::invalid("SXB-TRADE-SUMMARY-CAPACITY"));
    }
    let request: ProjectionRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(ProjectionResult::invalid("SXB-TRADE-SUMMARY-REQUEST")),
    };
    let inputs = request
        .inputs
        .into_iter()
        .map(|input| PriceChartTradeInputV1 {
            fill_id: input.fill_id,
            instrument_id: input.instrument_id,
            side: input.side.into(),
            game_day: input.game_day,
            transaction_tick: input.transaction_tick,
            quantity_units: input.quantity_units,
            fill_price_raw: input.fill_price_raw,
            realized_pnl_minor_units: input.realized_pnl_minor_units,
            effect: input.effect.into(),
        })
        .collect::<Vec<_>>();
    match price_chart_trade_summaries(&request.instrument_id, &inputs) {
        Ok(summaries) => serialize(ProjectionResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            summaries: summaries.into_iter().map(SummaryResult::from).collect(),
            diagnostic_code: None,
        }),
        Err(error) => serialize(ProjectionResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
fn serialize(result: ProjectionResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"summaries\":[],\"diagnosticCode\":\"SXB-TRADE-SUMMARY-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_price_chart_trade_summary_projection.rs
#[path = "wire_generated/live_runtime_price_chart_trade_summary_projection.rs"]
mod _sxb_wire_generated_live_runtime_price_chart_trade_summary_projection;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_price_chart_trade_summary_projection::*;
// @sxb-wire-bindings-end live_runtime_price_chart_trade_summary_projection.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_fifo_long_pair_and_cost() {
        let result = parse(&project_json(
            r#"{"instrumentId":"equity","inputs":[{"fillId":"open-1","instrumentId":"equity","side":"BUY","gameDay":10,"transactionTick":0,"quantityUnits":100,"fillPriceRaw":10000,"realizedPnlMinorUnits":0,"effect":"OPEN_LONG"},{"fillId":"open-2","instrumentId":"equity","side":"BUY","gameDay":11,"transactionTick":0,"quantityUnits":100,"fillPriceRaw":11000,"realizedPnlMinorUnits":0,"effect":"OPEN_LONG"},{"fillId":"close-1","instrumentId":"equity","side":"SELL","gameDay":12,"transactionTick":0,"quantityUnits":150,"fillPriceRaw":15000,"realizedPnlMinorUnits":400000,"effect":"CLOSE_LONG"}]}"#,
        ));
        assert_eq!(result["status"], "PROJECTED");
        assert_eq!(result["summaries"].as_array().expect("summaries").len(), 1);
        let summary = &result["summaries"][0];
        assert_eq!(summary["closeFillId"], "close-1");
        assert_eq!(summary["firstOpenFillId"], "open-1");
        assert_eq!(summary["quantityUnits"], 150);
        assert_eq!(summary["openPriceRaw"], 10_333);
        assert_eq!(summary["costMinorUnits"], 1_549_950);
        assert_eq!(summary["shortPosition"], false);
    }

    #[test]
    fn skips_missing_pnl_and_unmatched_close_without_consuming_lots() {
        let result = parse(&project_json(
            r#"{"instrumentId":"equity","inputs":[{"fillId":"open","instrumentId":"equity","side":"BUY","gameDay":10,"transactionTick":0,"quantityUnits":100,"fillPriceRaw":10000,"realizedPnlMinorUnits":0,"effect":"OPEN_LONG"},{"fillId":"close-missing-pnl","instrumentId":"equity","side":"SELL","gameDay":11,"transactionTick":0,"quantityUnits":50,"fillPriceRaw":12000,"realizedPnlMinorUnits":null,"effect":"CLOSE_LONG"},{"fillId":"close-too-large","instrumentId":"equity","side":"SELL","gameDay":12,"transactionTick":0,"quantityUnits":120,"fillPriceRaw":12000,"realizedPnlMinorUnits":10000,"effect":"CLOSE_LONG"},{"fillId":"close-valid","instrumentId":"equity","side":"SELL","gameDay":13,"transactionTick":0,"quantityUnits":100,"fillPriceRaw":13000,"realizedPnlMinorUnits":30000,"effect":"CLOSE_LONG"}]}"#,
        ));
        let summaries = result["summaries"].as_array().expect("summaries");
        assert_eq!(summaries.len(), 1);
        assert_eq!(summaries[0]["closeFillId"], "close-valid");
        assert_eq!(summaries[0]["openPriceRaw"], 10_000);
        assert_eq!(summaries[0]["realizedPnlMinorUnits"], 30_000);
    }

    #[test]
    fn maps_short_position_and_overflowed_cost() {
        let result = parse(&project_json(
            r#"{"instrumentId":"equity","inputs":[{"fillId":"open","instrumentId":"equity","side":"SELL","gameDay":20,"transactionTick":5,"quantityUnits":9223372036854775807,"fillPriceRaw":9223372036854775807,"realizedPnlMinorUnits":0,"effect":"OPEN_SHORT"},{"fillId":"close","instrumentId":"equity","side":"BUY","gameDay":21,"transactionTick":7,"quantityUnits":9223372036854775807,"fillPriceRaw":1,"realizedPnlMinorUnits":-9223372036854775808,"effect":"CLOSE_SHORT"}]}"#,
        ));
        let summary = &result["summaries"][0];
        assert_eq!(summary["shortPosition"], true);
        assert_eq!(summary["openPriceRaw"], i64::MAX);
        assert!(summary["costMinorUnits"].is_null());
        assert_eq!(summary["realizedPnlMinorUnits"], i64::MIN);
    }

    #[test]
    fn invalid_enums_fields_and_extra_keys_fail_closed() {
        let invalid_side = parse(&project_json(
            r#"{"instrumentId":"equity","inputs":[{"fillId":"f","instrumentId":"equity","side":"HOLD","gameDay":0,"transactionTick":0,"quantityUnits":1,"fillPriceRaw":1,"realizedPnlMinorUnits":null,"effect":"OPEN_LONG"}]}"#,
        ));
        assert_eq!(invalid_side["diagnosticCode"], "SXB-TRADE-SUMMARY-REQUEST");
        let invalid_quantity = parse(&project_json(
            r#"{"instrumentId":"equity","inputs":[{"fillId":"f","instrumentId":"equity","side":"BUY","gameDay":0,"transactionTick":0,"quantityUnits":0,"fillPriceRaw":1,"realizedPnlMinorUnits":null,"effect":"OPEN_LONG"}]}"#,
        ));
        assert_eq!(
            invalid_quantity["diagnosticCode"],
            "SXB-TRADE-SUMMARY-QUANTITY"
        );
        let extra = parse(&project_json(
            r#"{"instrumentId":"equity","inputs":[],"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-TRADE-SUMMARY-REQUEST");
        assert!(extra["summaries"].as_array().expect("summaries").is_empty());
    }
}
