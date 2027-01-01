//! 公司条件资讯行与公开资讯流的只读 ABI。
//!
//! 职责：严格解析市场观察、公开信号和历史档案，调用 `sxb-application` 单源投影。
//! 边界：不读取游戏 API、live handle、账户、订单、信号生产器或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    project_company_condition_news_rows, project_company_news_feed,
    project_company_news_feed_for_company, CompanyConditionNewsRowV1, CompanyNewsArchiveInputV1,
    CompanyNewsCommodityInputV1, CompanyNewsConditionInputV1, CompanyNewsFeedRowV1,
    CompanyNewsMarketInputV1, CompanyNewsProjectionErrorV1, CompanyNewsSignalInputV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConditionRowsRequest {
    markets: Vec<MarketRequest>,
    signals: Vec<SignalRequest>,
    game_day: i64,
    filter_by_game_day: bool,
    limit: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FeedRequest {
    markets: Vec<MarketRequest>,
    signals: Vec<SignalRequest>,
    game_day: i64,
    company_id: Option<String>,
    archive_entries: Vec<ArchiveRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarketRequest {
    market_id: String,
    name: String,
    conditions: Vec<ConditionRequest>,
    commodities: Vec<CommodityRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConditionRequest {
    condition_id: String,
    instance_id: String,
    display_name: String,
    related_commodity_ids: Vec<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityRequest {
    id: String,
    display_name: String,
    source_mod_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct SignalRequest {
    source_id: String,
    source_hash: String,
    market_id: String,
    source_day: i64,
    expires_after_days: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ArchiveRequest {
    entry_id: String,
    source_id: String,
    company_id: String,
    game_day: i64,
    kind: String,
    source_hash: String,
    signal_kind: Option<String>,
    market_id: Option<String>,
    lifecycle_reason: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ConditionRowsResult {
    schema_version: u32,
    status: &'static str,
    rows: Vec<ConditionRowResult>,
    diagnostic_code: Option<&'static str>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ConditionRowResult {
    event_text: String,
    market_name: String,
    signal_source_hash: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FeedResult {
    schema_version: u32,
    status: &'static str,
    rows: Vec<FeedRowResult>,
    diagnostic_code: Option<&'static str>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FeedRowResult {
    kind: &'static str,
    day: i64,
    event_text: String,
    market_name: String,
    signal_source_hash: Option<String>,
    archive_entry_id: Option<String>,
}

impl ConditionRowsResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            rows: Vec::new(),
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

impl FeedResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            rows: Vec::new(),
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_condition_rows_typed(request: ConditionRowsRequest) -> ConditionRowsResult {
    let serialize_conditions = |value: ConditionRowsResult| value;
    let Ok(limit) = usize::try_from(request.limit.max(0)) else {
        return serialize_conditions(ConditionRowsResult::invalid(
            CompanyNewsProjectionErrorV1::InvalidLimit.diagnostic_code(),
        ));
    };
    let markets = market_inputs(request.markets);
    let signals = signal_inputs(request.signals);
    match project_company_condition_news_rows(
        &markets,
        &signals,
        request.game_day,
        request.filter_by_game_day,
        limit,
    ) {
        Ok(rows) => serialize_conditions(ConditionRowsResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            rows: rows.into_iter().map(condition_row_result).collect(),
            diagnostic_code: None,
        }),
        Err(error) => serialize_conditions(ConditionRowsResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn project_condition_rows_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize_conditions(ConditionRowsResult::invalid(
            "SXB-COMPANY-CONDITIONS-CAPACITY",
        ));
    }
    let request: ConditionRowsRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize_conditions(ConditionRowsResult::invalid(
                "SXB-COMPANY-CONDITIONS-REQUEST",
            ));
        }
    };
    let Ok(limit) = usize::try_from(request.limit.max(0)) else {
        return serialize_conditions(ConditionRowsResult::invalid(
            CompanyNewsProjectionErrorV1::InvalidLimit.diagnostic_code(),
        ));
    };
    let markets = market_inputs(request.markets);
    let signals = signal_inputs(request.signals);
    match project_company_condition_news_rows(
        &markets,
        &signals,
        request.game_day,
        request.filter_by_game_day,
        limit,
    ) {
        Ok(rows) => serialize_conditions(ConditionRowsResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            rows: rows.into_iter().map(condition_row_result).collect(),
            diagnostic_code: None,
        }),
        Err(error) => serialize_conditions(ConditionRowsResult::invalid(error.diagnostic_code())),
    }
}

fn project_feed_typed(request: FeedRequest) -> FeedResult {
    let serialize_feed = |value: FeedResult| value;
    let company_id = match validate_company_scope(
        request.company_id.as_deref(),
        !request.archive_entries.is_empty(),
    ) {
        Ok(company_id) => company_id,
        Err(error) => return serialize_feed(FeedResult::invalid(error.diagnostic_code())),
    };
    let markets = market_inputs(request.markets);
    let signals = signal_inputs(request.signals);
    let archive = archive_inputs(request.archive_entries);
    let projected = match company_id {
        Some(company_id) => project_company_news_feed_for_company(
            &markets,
            &signals,
            request.game_day,
            company_id,
            &archive,
        ),
        None => project_company_news_feed(&markets, &signals, request.game_day, None),
    };
    match projected {
        Ok(rows) => serialize_feed(FeedResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            rows: rows.into_iter().map(feed_row_result).collect(),
            diagnostic_code: None,
        }),
        Err(error) => serialize_feed(FeedResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn project_feed_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize_feed(FeedResult::invalid("SXB-COMPANY-NEWS-CAPACITY"));
    }
    let request: FeedRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize_feed(FeedResult::invalid("SXB-COMPANY-NEWS-REQUEST")),
    };
    let company_id = match validate_company_scope(
        request.company_id.as_deref(),
        !request.archive_entries.is_empty(),
    ) {
        Ok(company_id) => company_id,
        Err(error) => return serialize_feed(FeedResult::invalid(error.diagnostic_code())),
    };
    let markets = market_inputs(request.markets);
    let signals = signal_inputs(request.signals);
    let archive = archive_inputs(request.archive_entries);
    let projected = match company_id {
        Some(company_id) => project_company_news_feed_for_company(
            &markets,
            &signals,
            request.game_day,
            company_id,
            &archive,
        ),
        None => project_company_news_feed(&markets, &signals, request.game_day, None),
    };
    match projected {
        Ok(rows) => serialize_feed(FeedResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            rows: rows.into_iter().map(feed_row_result).collect(),
            diagnostic_code: None,
        }),
        Err(error) => serialize_feed(FeedResult::invalid(error.diagnostic_code())),
    }
}

fn market_inputs(requests: Vec<MarketRequest>) -> Vec<CompanyNewsMarketInputV1> {
    requests
        .into_iter()
        .map(|market| CompanyNewsMarketInputV1 {
            market_id: market.market_id,
            name: market.name,
            conditions: market
                .conditions
                .into_iter()
                .map(|condition| CompanyNewsConditionInputV1 {
                    condition_id: condition.condition_id,
                    instance_id: condition.instance_id,
                    display_name: condition.display_name,
                    related_commodity_ids: condition.related_commodity_ids,
                })
                .collect(),
            commodities: market
                .commodities
                .into_iter()
                .map(|commodity| CompanyNewsCommodityInputV1 {
                    id: commodity.id,
                    display_name: commodity.display_name,
                    source_mod_id: commodity.source_mod_id,
                })
                .collect(),
        })
        .collect()
}

fn validate_company_scope(
    company_id: Option<&str>,
    has_archive_entries: bool,
) -> Result<Option<&str>, CompanyNewsProjectionErrorV1> {
    match company_id {
        Some(value) if value.trim().is_empty() => Err(CompanyNewsProjectionErrorV1::InvalidInput),
        Some(value) => Ok(Some(value)),
        None if has_archive_entries => Err(CompanyNewsProjectionErrorV1::InvalidInput),
        None => Ok(None),
    }
}

fn signal_inputs(requests: Vec<SignalRequest>) -> Vec<CompanyNewsSignalInputV1> {
    requests
        .into_iter()
        .map(|signal| CompanyNewsSignalInputV1 {
            source_id: signal.source_id,
            source_hash: signal.source_hash,
            market_id: signal.market_id,
            source_day: signal.source_day,
            expires_after_days: signal.expires_after_days,
        })
        .collect()
}

fn archive_inputs(requests: Vec<ArchiveRequest>) -> Vec<CompanyNewsArchiveInputV1> {
    requests
        .into_iter()
        .map(|entry| CompanyNewsArchiveInputV1 {
            entry_id: entry.entry_id,
            source_id: entry.source_id,
            company_id: entry.company_id,
            game_day: entry.game_day,
            kind: entry.kind,
            source_hash: entry.source_hash,
            signal_kind: entry.signal_kind,
            market_id: entry.market_id,
            lifecycle_reason: entry.lifecycle_reason,
        })
        .collect()
}

fn condition_row_result(row: CompanyConditionNewsRowV1) -> ConditionRowResult {
    ConditionRowResult {
        event_text: row.event_text,
        market_name: row.market_name,
        signal_source_hash: row.signal_source_hash,
    }
}

fn feed_row_result(row: CompanyNewsFeedRowV1) -> FeedRowResult {
    FeedRowResult {
        kind: row.kind.as_str(),
        day: row.day,
        event_text: row.event_text,
        market_name: row.market_name,
        signal_source_hash: row.signal_source_hash,
        archive_entry_id: row.archive_entry_id,
    }
}

#[cfg(test)]
fn serialize_conditions(result: ConditionRowsResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"rows\":[],\"diagnosticCode\":\"SXB-COMPANY-CONDITIONS-SERIALIZE\"}".to_owned()
    })
}

#[cfg(test)]
fn serialize_feed(result: FeedResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"rows\":[],\"diagnosticCode\":\"SXB-COMPANY-NEWS-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_company_news_projection.rs
#[path = "wire_generated/live_runtime_company_news_projection.rs"]
mod _sxb_wire_generated_live_runtime_company_news_projection;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_company_news_projection::*;
// @sxb-wire-bindings-end live_runtime_company_news_projection.rs

#[cfg(test)]
mod tests {
    use super::{project_condition_rows_json, project_feed_json};
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_condition_rows_from_market_observations() {
        let result = parse(&project_condition_rows_json(
            r#"{"markets":[{"marketId":"market-a","name":"Market A","conditions":[{"conditionId":"food","instanceId":"instance-food","displayName":"Food shortage","relatedCommodityIds":["food"]}],"commodities":[{"id":"food","displayName":"Food","sourceModId":"vanilla"}]}],"signals":[],"gameDay":40,"filterByGameDay":false,"limit":4}"#,
        ));
        assert_eq!(result["status"], "PROJECTED");
        assert_eq!(result["rows"][0]["eventText"], "Food shortage [Food]");
        assert_eq!(result["rows"][0]["marketName"], "Market A");
    }

    #[test]
    fn projects_ordered_feed_and_rejects_extra_fields() {
        let result = parse(&project_feed_json(
            r#"{"markets":[{"marketId":"market-a","name":"Market A","conditions":[{"conditionId":"food","instanceId":"instance-food","displayName":"Food shortage","relatedCommodityIds":[]}],"commodities":[]}],"signals":[],"gameDay":40,"companyId":null,"archiveEntries":[]}"#,
        ));
        assert_eq!(result["status"], "PROJECTED");
        assert_eq!(result["rows"][0]["kind"], "CURRENT_CONDITION");

        let extra = parse(&project_feed_json(
            r#"{"markets":[],"signals":[],"gameDay":40,"companyId":null,"archiveEntries":[],"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-COMPANY-NEWS-REQUEST");
    }
}
