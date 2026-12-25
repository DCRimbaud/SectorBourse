//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_public_market_signal_sources.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   提供无状态 ABI131 入口，严格解析经济快照、公司投影与公开事件的 camelCase 请求，
//!   调用 `sxb-application` 生成公开市场信号批次，并返回闭合但无业务计算的协议视图。
//!
//! 边界与不变量：
//!   不读取或修改 live handle、游戏 API、文件或持久化。所有可空字段必须显式出现，接受 null，
//!   但缺失字段、重复字段、未知字段、非法枚举与类型错误全部拒绝。批次与信号排序、去重、权重、
//!   压力、有效期、来源 ID 和规范哈希均只来自应用层结果。
//!
//! 失败语义：
//!   任何协议或领域失败返回 `INVALID_INPUT` 与稳定诊断码且不返回半批次；序列化失败返回稳定诊断。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

use serde::{Deserialize, Deserializer, Serialize};
use sxb_application::{
    adapt_public_market_signal_sources, EconomySectorRoleV1, PublicMarketClassificationInputV1,
    PublicMarketCommodityInputV1, PublicMarketCompanyInputV1, PublicMarketCompanySourceInputV1,
    PublicMarketConditionInputV1, PublicMarketEventInputV1, PublicMarketIndustryInputV1,
    PublicMarketObservationInputV1, PublicMarketPriceUpdateInputV1,
    PublicMarketSignalBatchOutputV1, PublicMarketSignalOutputV1,
    PublicMarketSignalSourcesRequestV1, PublicPriceUpdateStateV1,
};

const SCHEMA_VERSION: u32 = 1;
const REQUEST_DIAGNOSTIC: &str = "SXB-PUBLIC-SIGNAL-SOURCE-REQUEST";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-PUBLIC-SIGNAL-SOURCE-CAPACITY";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-PUBLIC-SIGNAL-SOURCE-SERIALIZE";

/// 区分“显式 null”与“字段缺失”的请求包装值。
#[derive(Clone, Copy, Debug)]
pub(crate) struct PresentNullable<T>(pub(crate) Option<T>);

pub(crate) fn deserialize_present_nullable<'de, D, T>(
    deserializer: D,
) -> Result<Option<PresentNullable<T>>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<T>::deserialize(deserializer).map(|value| Some(PresentNullable(value)))
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Request {
    current_day: i64,
    markets: Vec<Option<MarketRequest>>,
    classifications: Vec<Option<ClassificationRequest>>,
    companies: Vec<CompanyRequest>,
    events: Vec<EventRequest>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct MarketRequest {
    market_id: String,
    faction_id: String,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    stability_milli: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    net_income_minor_units: Option<PresentNullable<i64>>,
    industries: Vec<Option<IndustryRequest>>,
    commodities: Vec<CommodityRequest>,
    conditions: Vec<ConditionRequest>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct IndustryRequest {
    id: String,
    functional: bool,
    disrupted: bool,
    building: bool,
    upgrading: bool,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    disrupted_days_milli: Option<PresentNullable<i64>>,
    supply_commodity_ids: Vec<String>,
    demand_commodity_ids: Vec<String>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct CommodityRequest {
    id: String,
    source_mod_id: String,
    deficit_units: i32,
    excess_units: i32,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct ConditionRequest {
    condition_id: String,
    instance_id: String,
    source_hash: String,
    related_commodity_ids: Vec<String>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct ClassificationRequest {
    classification_hash: String,
    market_id: String,
    industry_id: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct CompanyRequest {
    company_id: String,
    faction_id: String,
    instrument_id: String,
    role: String,
    income_known_sum_minor_units: i64,
    income_source_count: i32,
    income_present_source_count: i32,
    sources: Vec<CompanySourceRequest>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct CompanySourceRequest {
    market_id: String,
    classification_hash: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EventRequest {
    event_type: String,
    event_id: String,
    source_hash: String,
    market_id: String,
    faction_id: String,
    related_commodity_ids: Vec<String>,
    price_updates: Vec<PriceUpdateRequest>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PriceUpdateRequest {
    commodity_id: String,
    state: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Response {
    pub(super) schema_version: u32,
    pub(super) status: &'static str,
    pub(super) diagnostic_code: Option<&'static str>,
    pub(super) batches: Option<Vec<BatchView>>,
}

impl Response {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            batches: None,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct BatchView {
    pub(super) instrument_id: String,
    pub(super) batch_hash: String,
    pub(super) signals: Vec<SignalView>,
}

impl BatchView {
    fn from_batch(batch: &PublicMarketSignalBatchOutputV1) -> Self {
        Self {
            instrument_id: batch.instrument_id.clone(),
            batch_hash: batch.batch_hash.clone(),
            signals: batch.signals.iter().map(SignalView::from_signal).collect(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct SignalView {
    schema_version: u32,
    canonical_encoding_version: u32,
    kind: &'static str,
    source_id: String,
    source_day: i64,
    market_id: String,
    faction_id: String,
    related_commodity_id: Option<String>,
    attention_delta_ppm: i64,
    pressure_delta_bps: i64,
    faction_activation_ppm: i64,
    liquidity_reduction_ppm: i64,
    source_weight_ppm: i64,
    capacity_loss_ppm: Option<i64>,
    output_loss_ppm: Option<i64>,
    route_disruption_ppm: Option<i64>,
    market_access_loss_ppm: Option<i64>,
    expected_damage_bps: Option<i64>,
    war_intensity_ppm: Option<i64>,
    expires_after_days: i32,
    source_hash: String,
    effective_pressure_delta_bps: i64,
}

impl SignalView {
    fn from_signal(signal: &PublicMarketSignalOutputV1) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            canonical_encoding_version: SCHEMA_VERSION,
            kind: signal.kind.as_str(),
            source_id: signal.source_id.clone(),
            source_day: signal.source_day,
            market_id: signal.market_id.clone(),
            faction_id: signal.faction_id.clone(),
            related_commodity_id: signal.related_commodity_id.clone(),
            attention_delta_ppm: signal.attention_delta_ppm,
            pressure_delta_bps: signal.pressure_delta_bps,
            faction_activation_ppm: signal.faction_activation_ppm,
            liquidity_reduction_ppm: signal.liquidity_reduction_ppm,
            source_weight_ppm: signal.source_weight_ppm,
            capacity_loss_ppm: None,
            output_loss_ppm: None,
            route_disruption_ppm: None,
            market_access_loss_ppm: None,
            expected_damage_bps: None,
            war_intensity_ppm: None,
            expires_after_days: signal.expires_after_days,
            source_hash: signal.source_hash.clone(),
            effective_pressure_delta_bps: signal.effective_pressure_delta_bps,
        }
    }
}

/// 执行一次无状态公开市场信号来源投影并返回严格 JSON。
fn adapt_typed(request: Request) -> Response {
    let serialize = |value: Response| value;
    let request = match into_application_request(request) {
        Ok(request) => request,
        Err(diagnostic) => return serialize(Response::invalid(diagnostic)),
    };
    let batches = match adapt_public_market_signal_sources(&request) {
        Ok(batches) => batches,
        Err(error) => return serialize(Response::invalid(error.diagnostic_code())),
    };
    serialize(Response {
        schema_version: SCHEMA_VERSION,
        status: "ADAPTED",
        diagnostic_code: None,
        batches: Some(batches.iter().map(BatchView::from_batch).collect()),
    })
}

#[cfg(test)]
pub(crate) fn adapt_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: Request = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(REQUEST_DIAGNOSTIC)),
    };
    let request = match into_application_request(request) {
        Ok(request) => request,
        Err(diagnostic) => return serialize(Response::invalid(diagnostic)),
    };
    let batches = match adapt_public_market_signal_sources(&request) {
        Ok(batches) => batches,
        Err(error) => return serialize(Response::invalid(error.diagnostic_code())),
    };
    serialize(Response {
        schema_version: SCHEMA_VERSION,
        status: "ADAPTED",
        diagnostic_code: None,
        batches: Some(batches.iter().map(BatchView::from_batch).collect()),
    })
}

fn into_application_request(
    request: Request,
) -> Result<PublicMarketSignalSourcesRequestV1, &'static str> {
    let markets = request
        .markets
        .into_iter()
        .map(|market| market.map(into_application_market).transpose())
        .collect::<Result<Vec<_>, _>>()?;
    let classifications = request
        .classifications
        .into_iter()
        .map(|classification| classification.map(into_application_classification))
        .collect();
    let companies = request
        .companies
        .into_iter()
        .map(into_application_company)
        .collect::<Result<Vec<_>, _>>()?;
    let events = request
        .events
        .into_iter()
        .map(into_application_event)
        .collect::<Result<Vec<_>, _>>()?;
    Ok(PublicMarketSignalSourcesRequestV1 {
        current_day: request.current_day,
        markets,
        classifications,
        companies,
        events,
    })
}

pub(crate) fn into_application_market(
    market: MarketRequest,
) -> Result<PublicMarketObservationInputV1, &'static str> {
    let industries = market
        .industries
        .into_iter()
        .map(|industry| industry.map(into_application_industry).transpose())
        .collect::<Result<Vec<_>, _>>()?;
    let commodities = market
        .commodities
        .into_iter()
        .map(|commodity| PublicMarketCommodityInputV1 {
            id: commodity.id,
            source_mod_id: commodity.source_mod_id,
            deficit_units: commodity.deficit_units,
            excess_units: commodity.excess_units,
        })
        .collect();
    let conditions = market
        .conditions
        .into_iter()
        .map(|condition| PublicMarketConditionInputV1 {
            condition_id: condition.condition_id,
            instance_id: condition.instance_id,
            source_hash: condition.source_hash,
            related_commodity_ids: condition.related_commodity_ids,
        })
        .collect();
    Ok(PublicMarketObservationInputV1 {
        market_id: market.market_id,
        faction_id: market.faction_id,
        stability_milli: require_present(market.stability_milli)?,
        net_income_minor_units: require_present(market.net_income_minor_units)?,
        industries,
        commodities,
        conditions,
    })
}

pub(crate) fn into_application_industry(
    industry: IndustryRequest,
) -> Result<PublicMarketIndustryInputV1, &'static str> {
    Ok(PublicMarketIndustryInputV1 {
        id: industry.id,
        functional: industry.functional,
        disrupted: industry.disrupted,
        building: industry.building,
        upgrading: industry.upgrading,
        disrupted_days_milli: require_present(industry.disrupted_days_milli)?,
        supply_commodity_ids: industry.supply_commodity_ids,
        demand_commodity_ids: industry.demand_commodity_ids,
    })
}

pub(crate) fn into_application_classification(
    classification: ClassificationRequest,
) -> PublicMarketClassificationInputV1 {
    PublicMarketClassificationInputV1 {
        classification_hash: classification.classification_hash,
        market_id: classification.market_id,
        industry_id: classification.industry_id,
    }
}

pub(crate) fn into_application_company(
    company: CompanyRequest,
) -> Result<PublicMarketCompanyInputV1, &'static str> {
    let role = EconomySectorRoleV1::from_name(&company.role).ok_or(REQUEST_DIAGNOSTIC)?;
    let sources = company
        .sources
        .into_iter()
        .map(|source| PublicMarketCompanySourceInputV1 {
            market_id: source.market_id,
            classification_hash: source.classification_hash,
        })
        .collect();
    Ok(PublicMarketCompanyInputV1 {
        company_id: company.company_id,
        faction_id: company.faction_id,
        instrument_id: company.instrument_id,
        role,
        income_known_sum_minor_units: company.income_known_sum_minor_units,
        income_source_count: company.income_source_count,
        income_present_source_count: company.income_present_source_count,
        sources,
    })
}

pub(crate) fn require_present<T>(
    value: Option<PresentNullable<T>>,
) -> Result<Option<T>, &'static str> {
    value.map(|present| present.0).ok_or(REQUEST_DIAGNOSTIC)
}

fn into_application_event(event: EventRequest) -> Result<PublicMarketEventInputV1, &'static str> {
    let price_updates = event
        .price_updates
        .into_iter()
        .map(|update| {
            let state = match update.state.as_str() {
                "CHEAP" => PublicPriceUpdateStateV1::Cheap,
                "EXPENSIVE" => PublicPriceUpdateStateV1::Expensive,
                "NORMAL" => PublicPriceUpdateStateV1::Normal,
                "UNKNOWN" => PublicPriceUpdateStateV1::Unknown,
                _ => return Err(REQUEST_DIAGNOSTIC),
            };
            Ok(PublicMarketPriceUpdateInputV1 {
                commodity_id: update.commodity_id,
                state,
            })
        })
        .collect::<Result<Vec<_>, _>>()?;
    Ok(PublicMarketEventInputV1 {
        event_type: event.event_type,
        event_id: event.event_id,
        source_hash: event.source_hash,
        market_id: event.market_id,
        faction_id: event.faction_id,
        related_commodity_ids: event.related_commodity_ids,
        price_updates,
    })
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\",\"batches\":null}}"
        )
    })
}

#[cfg(test)]
pub(crate) fn serialize_invalid(diagnostic_code: &'static str) -> String {
    serialize(Response::invalid(diagnostic_code))
}

pub(crate) fn invalid_response(diagnostic_code: &'static str) -> Response {
    Response::invalid(diagnostic_code)
}

pub(crate) fn batch_response(
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    batches: &[PublicMarketSignalBatchOutputV1],
) -> Response {
    Response {
        schema_version: SCHEMA_VERSION,
        status,
        diagnostic_code,
        batches: Some(batches.iter().map(BatchView::from_batch).collect()),
    }
}

// @sxb-wire-bindings-begin live_runtime_public_market_signal_sources.rs
#[path = "wire_generated/live_runtime_public_market_signal_sources.rs"]
mod _sxb_wire_generated_live_runtime_public_market_signal_sources;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_public_market_signal_sources::*;
// @sxb-wire-bindings-end live_runtime_public_market_signal_sources.rs

#[cfg(test)]
mod tests {
    use super::adapt_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).unwrap_or(Value::Null)
    }

    fn empty_request() -> String {
        r#"{"currentDay":0,"markets":[],"classifications":[],"companies":[],"events":[]}"#
            .to_owned()
    }

    fn minimal_market_request() -> &'static str {
        r#"{"currentDay":10,"markets":[{"marketId":"market-a","factionId":"hegemony","stabilityMilli":null,"netIncomeMinorUnits":null,"industries":[null,{"id":"heavy-industry","functional":true,"disrupted":false,"building":false,"upgrading":false,"disruptedDaysMilli":null,"supplyCommodityIds":["ore"],"demandCommodityIds":[]}],"commodities":[{"id":"ore","sourceModId":"mod-a","deficitUnits":2,"excessUnits":0}],"conditions":[]}],"classifications":[{"classificationHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","marketId":"market-a","industryId":"heavy-industry"}],"companies":[{"companyId":"company-a","factionId":"hegemony","instrumentId":"equity:a","role":"MANUFACTURING","incomeKnownSumMinorUnits":1,"incomeSourceCount":1,"incomePresentSourceCount":1,"sources":[{"marketId":"market-a","classificationHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}]}],"events":[]}"#
    }

    #[test]
    fn empty_request_returns_closed_empty_batches() {
        let response = parse(&adapt_json(&empty_request()));
        assert_eq!(response["schemaVersion"], 1);
        assert_eq!(response["status"], "ADAPTED");
        assert!(response["diagnosticCode"].is_null());
        assert_eq!(response["batches"].as_array().map(Vec::len), Some(0));
    }

    #[test]
    fn minimal_request_returns_one_closed_commodity_batch() {
        let response = parse(&adapt_json(minimal_market_request()));
        assert_eq!(response["status"], "ADAPTED");
        let batch = &response["batches"][0];
        assert_eq!(batch["instrumentId"], "equity:a");
        assert_eq!(batch["batchHash"].as_str().map(str::len), Some(64));
        let signal = &batch["signals"][0];
        assert_eq!(signal["schemaVersion"], 1);
        assert_eq!(signal["canonicalEncodingVersion"], 1);
        assert_eq!(signal["kind"], "COMMODITY_DEFICIT");
        assert_eq!(signal["relatedCommodityId"], "mod-a:ore");
        assert_eq!(signal["attentionDeltaPpm"], 180_000);
        assert_eq!(signal["pressureDeltaBps"], 25_000);
        assert_eq!(signal["liquidityReductionPpm"], 80_000);
        assert_eq!(signal["sourceWeightPpm"], 780_000);
        assert_eq!(signal["expiresAfterDays"], 2);
        assert_eq!(
            signal["sourceId"],
            "sxb.27779765889c78b6e5ac8c7e58291d7d776c60506540801f25c85d3d2aa33c50"
        );
        assert_eq!(
            signal["sourceHash"],
            "6e58aa112343bd99385ef1aae19837f36269449780a7b512462ba3db18a3e4bb"
        );
        assert!(signal["capacityLossPpm"].is_null());
        assert!(signal["outputLossPpm"].is_null());
        assert!(signal["routeDisruptionPpm"].is_null());
        assert!(signal["marketAccessLossPpm"].is_null());
        assert!(signal["expectedDamageBps"].is_null());
        assert!(signal["warIntensityPpm"].is_null());
        assert_eq!(signal["sourceHash"].as_str().map(str::len), Some(64));
    }

    #[test]
    fn duplicate_unknown_and_missing_fields_fail_closed() {
        let duplicate =
            empty_request().replace(r#""currentDay":0"#, r#""currentDay":0,"currentDay":1"#);
        let duplicate_response = parse(&adapt_json(&duplicate));
        assert_eq!(duplicate_response["status"], "INVALID_INPUT");
        assert_eq!(
            duplicate_response["diagnosticCode"],
            "SXB-PUBLIC-SIGNAL-SOURCE-REQUEST"
        );
        assert!(duplicate_response["batches"].is_null());

        let unknown = empty_request().replace('}', r#","extra":true}"#);
        let unknown_response = parse(&adapt_json(&unknown));
        assert_eq!(
            unknown_response["diagnosticCode"],
            "SXB-PUBLIC-SIGNAL-SOURCE-REQUEST"
        );

        let missing_nullable = minimal_market_request().replace(r#""stabilityMilli":null,"#, "");
        let missing_response = parse(&adapt_json(&missing_nullable));
        assert_eq!(
            missing_response["diagnosticCode"],
            "SXB-PUBLIC-SIGNAL-SOURCE-REQUEST"
        );

        let nested_duplicate = minimal_market_request().replace(
            r#""marketId":"market-a""#,
            r#""marketId":"market-a","marketId":"market-b""#,
        );
        let nested_response = parse(&adapt_json(&nested_duplicate));
        assert_eq!(
            nested_response["diagnosticCode"],
            "SXB-PUBLIC-SIGNAL-SOURCE-REQUEST"
        );
    }

    #[test]
    fn invalid_enum_negative_day_and_bad_shape_fail_closed() {
        let bad_role =
            minimal_market_request().replace(r#""role":"MANUFACTURING""#, r#""role":"OTHER""#);
        assert_eq!(
            parse(&adapt_json(&bad_role))["diagnosticCode"],
            "SXB-PUBLIC-SIGNAL-SOURCE-REQUEST"
        );
        let bad_price_state = minimal_market_request().replace(
            r#""events":[]"#,
            r#""events":[{"eventType":"x","eventId":"e","sourceHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","marketId":"market-a","factionId":"hegemony","relatedCommodityIds":["ore"],"priceUpdates":[{"commodityId":"ore","state":"BROKEN"}]}]"#,
        );
        assert_eq!(
            parse(&adapt_json(&bad_price_state))["diagnosticCode"],
            "SXB-PUBLIC-SIGNAL-SOURCE-REQUEST"
        );
        let invalid_income = minimal_market_request().replace(
            r#""incomePresentSourceCount":1"#,
            r#""incomePresentSourceCount":2"#,
        );
        let invalid_income_response = parse(&adapt_json(&invalid_income));
        assert_eq!(invalid_income_response["status"], "INVALID_INPUT");
        assert_eq!(
            invalid_income_response["diagnosticCode"],
            "SXB-PUBLIC-SIGNAL-SOURCE-INCOME"
        );

        let negative_day =
            minimal_market_request().replace(r#""currentDay":10"#, r#""currentDay":-1"#);
        let response = parse(&adapt_json(&negative_day));
        assert_eq!(response["status"], "INVALID_INPUT");
        assert_eq!(response["diagnosticCode"], "SXB-PUBLIC-SIGNAL-SOURCE-DAY");

        let missing = parse(&adapt_json("{"));
        assert_eq!(
            missing["diagnosticCode"],
            "SXB-PUBLIC-SIGNAL-SOURCE-REQUEST"
        );
    }
}
