//! 生产公开市场信号组合的无状态 ABI139。
//!
//! 职责：严格解析经济快照、公司投影、管理事件与已持久化事件原始事实，校验事件及价格更新的规范
//! 身份和来源哈希，再委托 `sxb-application` 完成来源覆盖、稳定选择与公开信号批次计算。
//! 边界：只接受 handle 0，不读取 live handle、游戏 API、文件或持久化状态；不复制公开信号公式。
//! 失败语义：未知、重复、缺失字段、非规范排序、非法数量/身份/哈希或领域错误全部 fail-closed，
//! 不返回半批次；`persistedEvents` 为显式 `null` 时仅跳过该来源并返回显式降级状态。

use serde::Deserialize;
use sxb_application::pending_public_events::{
    PublicEventFactV1, PublicPriceUpdateFactV1,
    PublicPriceUpdateStateV1 as StoredPriceUpdateStateV1,
};
use sxb_application::{
    assemble_production_public_market_signals, ProductionPublicMarketSignalSourcesRequestV1,
    ProductionPublicSignalSourceCoverageV1, PublicMarketEventInputV1,
    PublicMarketPriceUpdateInputV1, PublicMarketSignalSourcesErrorV1, PublicPriceUpdateStateV1,
};

#[cfg(test)]
use super::live_runtime_handle::public_market_signal_sources::serialize_invalid;
use super::live_runtime_handle::public_market_signal_sources::{
    batch_response, deserialize_present_nullable, into_application_classification,
    into_application_company, into_application_market, invalid_response, require_present,
    ClassificationRequest, CompanyRequest, MarketRequest, PresentNullable, Response,
};

#[cfg(test)]
const REQUEST_DIAGNOSTIC: &str = "SXB-PUBLIC-SIGNAL-SOURCE-REQUEST";
const EVENT_DIAGNOSTIC: &str = "SXB-PUBLIC-SIGNAL-SOURCE-EVENT";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-PUBLIC-SIGNAL-SOURCE-CAPACITY";
const PERSISTED_UNAVAILABLE_DIAGNOSTIC: &str =
    "SXB-PUBLIC-SIGNAL-SOURCE-PERSISTED-EVENTS-UNAVAILABLE";

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Request {
    current_day: i64,
    markets: Vec<Option<MarketRequest>>,
    classifications: Vec<Option<ClassificationRequest>>,
    companies: Vec<CompanyRequest>,
    managed_events: Vec<EventRequest>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    persisted_events: Option<PresentNullable<Vec<EventRequest>>>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EventRequest {
    event_type: String,
    event_id: String,
    stage: String,
    market_id: String,
    faction_id: String,
    source_hash: String,
    related_commodity_ids: Vec<String>,
    price_updates: Vec<PriceUpdateRequest>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PriceUpdateRequest {
    source_hash: String,
    market_id: String,
    commodity_id: String,
    state: String,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    supply_price_raw: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    demand_price_raw: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    demand_raw: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    available_raw: Option<PresentNullable<i64>>,
    timestamp: i64,
}

/// 执行一次 ABI139 无状态生产公开信号组合并返回严格 JSON。
fn assemble_typed(request: Request) -> Response {
    match assemble_request(request) {
        Ok(response) => response,
        Err(diagnostic) => invalid_response(diagnostic),
    }
}

#[cfg(test)]
pub(crate) fn assemble_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize_invalid(CAPACITY_DIAGNOSTIC);
    }
    let request: Request = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize_invalid(REQUEST_DIAGNOSTIC),
    };
    serde_json::to_string(&assemble_typed(request))
        .unwrap_or_else(|_| serialize_invalid("SXB-PUBLIC-SIGNAL-SOURCE-SERIALIZE"))
}

fn assemble_request(request: Request) -> Result<Response, &'static str> {
    let Request {
        current_day,
        markets,
        classifications,
        companies,
        managed_events,
        persisted_events,
    } = request;
    if current_day < 0 {
        return Err(PublicMarketSignalSourcesErrorV1::InvalidCurrentDay.diagnostic_code());
    }
    let markets = markets
        .into_iter()
        .map(|market| market.map(into_application_market).transpose())
        .collect::<Result<Vec<_>, _>>()?;
    let classifications = classifications
        .into_iter()
        .map(|classification| classification.map(into_application_classification))
        .collect();
    let companies = companies
        .into_iter()
        .map(into_application_company)
        .collect::<Result<Vec<_>, _>>()?;
    let managed_events = managed_events
        .into_iter()
        .map(|event| into_public_event(current_day, event))
        .collect::<Result<Vec<_>, _>>()?;
    let persisted_events = match require_present(persisted_events)? {
        Some(events) => Some(
            events
                .into_iter()
                .map(|event| into_public_event(current_day, event))
                .collect::<Result<Vec<_>, _>>()?,
        ),
        None => None,
    };
    let projection =
        assemble_production_public_market_signals(&ProductionPublicMarketSignalSourcesRequestV1 {
            current_day,
            markets,
            classifications,
            companies,
            managed_events,
            persisted_events,
        })
        .map_err(|error| error.diagnostic_code())?;
    let (status, diagnostic_code) = match projection.source_coverage {
        ProductionPublicSignalSourceCoverageV1::Complete => ("ADAPTED", None),
        ProductionPublicSignalSourceCoverageV1::ManagedAndEconomyOnly => {
            ("ADAPTED_DEGRADED", Some(PERSISTED_UNAVAILABLE_DIAGNOSTIC))
        }
    };
    Ok(batch_response(status, diagnostic_code, &projection.batches))
}

fn into_public_event(
    current_day: i64,
    request: EventRequest,
) -> Result<PublicMarketEventInputV1, &'static str> {
    let EventRequest {
        event_type,
        event_id,
        stage,
        market_id,
        faction_id,
        source_hash,
        related_commodity_ids,
        price_updates,
    } = request;
    let mut price_facts = Vec::with_capacity(price_updates.len());
    for update in price_updates {
        let state = StoredPriceUpdateStateV1::parse(&update.state).map_err(|_| EVENT_DIAGNOSTIC)?;
        let supply_price_raw = require_present(update.supply_price_raw)?;
        let demand_price_raw = require_present(update.demand_price_raw)?;
        let demand_raw = require_present(update.demand_raw)?;
        let available_raw = require_present(update.available_raw)?;
        let fact = PublicPriceUpdateFactV1::new(
            &update.market_id,
            &update.commodity_id,
            state,
            supply_price_raw,
            demand_price_raw,
            demand_raw,
            available_raw,
            update.timestamp,
        )
        .map_err(|_| EVENT_DIAGNOSTIC)?;
        if update.market_id != fact.market_id()
            || update.commodity_id != fact.commodity_id()
            || update.state != fact.state().as_str()
            || update.source_hash != fact.source_hash()
        {
            return Err(EVENT_DIAGNOSTIC);
        }
        price_facts.push(fact);
    }
    if price_facts.windows(2).any(|pair| {
        (
            pair[0].commodity_id(),
            pair[0].timestamp(),
            pair[0].source_hash(),
        ) > (
            pair[1].commodity_id(),
            pair[1].timestamp(),
            pair[1].source_hash(),
        )
    }) {
        return Err(EVENT_DIAGNOSTIC);
    }
    let fact = PublicEventFactV1::new(
        current_day,
        true,
        &event_type,
        &event_id,
        &stage,
        &market_id,
        &faction_id,
        &related_commodity_ids,
        price_facts,
    )
    .map_err(|_| EVENT_DIAGNOSTIC)?;
    if fact.event_type() != event_type
        || fact.event_id() != event_id
        || fact.stage() != stage
        || fact.market_id() != market_id
        || fact.faction_id() != faction_id
        || fact.related_commodity_ids() != related_commodity_ids.as_slice()
        || fact.source_hash() != source_hash
    {
        return Err(EVENT_DIAGNOSTIC);
    }
    let price_updates = fact
        .price_updates()
        .iter()
        .map(|update| PublicMarketPriceUpdateInputV1 {
            commodity_id: update.commodity_id().to_owned(),
            state: match update.state() {
                StoredPriceUpdateStateV1::Cheap => PublicPriceUpdateStateV1::Cheap,
                StoredPriceUpdateStateV1::Expensive => PublicPriceUpdateStateV1::Expensive,
                StoredPriceUpdateStateV1::Normal => PublicPriceUpdateStateV1::Normal,
                StoredPriceUpdateStateV1::Unknown => PublicPriceUpdateStateV1::Unknown,
            },
        })
        .collect();
    Ok(PublicMarketEventInputV1 {
        event_type: fact.event_type().to_owned(),
        event_id: fact.event_id().to_owned(),
        source_hash: fact.source_hash().to_owned(),
        market_id: fact.market_id().to_owned(),
        faction_id: fact.faction_id().to_owned(),
        related_commodity_ids: fact.related_commodity_ids().to_vec(),
        price_updates,
    })
}

// @sxb-wire-bindings-begin live_runtime_production_public_signal_assembly.rs
#[path = "wire_generated/live_runtime_production_public_signal_assembly.rs"]
mod _sxb_wire_generated_live_runtime_production_public_signal_assembly;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_production_public_signal_assembly::*;
// @sxb-wire-bindings-end live_runtime_production_public_signal_assembly.rs

#[cfg(test)]
mod tests {
    use super::{assemble_json, CAPACITY_DIAGNOSTIC, PERSISTED_UNAVAILABLE_DIAGNOSTIC};
    use serde_json::{json, Value};
    use sxb_application::pending_public_events::{
        PublicEventFactV1, PublicPriceUpdateFactV1, PublicPriceUpdateStateV1,
    };

    const EVENT_HASH: &str = "29062315c6bc266cf7ad5e4c75b8f5be13ed4be81c67f248ff2a5a437ff8e4e6";

    const EVENT_JSON: &str = concat!(
        r#"{"eventType":"listener.player_market_transaction","eventId":"event-a","#,
        r#""stage":"signal_attention","marketId":"market-a","factionId":"hegemony","#,
        r#""sourceHash":"29062315c6bc266cf7ad5e4c75b8f5be13ed4be81c67f248ff2a5a437ff8e4e6","#,
        r#""relatedCommodityIds":["food"],"priceUpdates":[]}"#
    );

    const PRICED_EVENT_JSON: &str = concat!(
        r#"{"eventType":"listener.player_battle_finished","eventId":"event-battle","#,
        r#""stage":"signal_attention","marketId":"","factionId":"pirates","#,
        r#""sourceHash":"7d065760f276c51403d07cb178f67b950c046f7c913412144c4c93f15ecc7f68","#,
        r#""relatedCommodityIds":[],"priceUpdates":[{"sourceHash":"#,
        r#""0c7f09eabaf57cba771a9f51257545259365e5988080dac5d3bf39a8900c428c","#,
        r#""marketId":"market-a","commodityId":"food","state":"EXPENSIVE","#,
        r#""supplyPriceRaw":100,"demandPriceRaw":null,"demandRaw":50,"#,
        r#""availableRaw":10,"timestamp":44}]}"#
    );

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).unwrap_or(Value::Null)
    }

    fn request_json(managed_events: &str, persisted_events: &str) -> String {
        format!(
            concat!(
                r#"{{"currentDay":10,"markets":[{{"marketId":"market-a","factionId":"hegemony","#,
                r#""stabilityMilli":8000,"netIncomeMinorUnits":1000,"industries":["#,
                r#"{{"id":"heavy-industry","functional":true,"disrupted":false,"building":false,"#,
                r#""upgrading":false,"disruptedDaysMilli":0,"supplyCommodityIds":["food"],"#,
                r#""demandCommodityIds":[]}}],"commodities":[{{"id":"food","sourceModId":"vanilla","#,
                r#""deficitUnits":0,"excessUnits":0}}],"conditions":[]}}],"#,
                r#""classifications":[{{"classificationHash":"#,
                r#""aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","#,
                r#""marketId":"market-a","industryId":"heavy-industry"}}],"#,
                r#""companies":[{{"companyId":"company-a","factionId":"hegemony","#,
                r#""instrumentId":"equity:a","role":"MANUFACTURING","incomeKnownSumMinorUnits":100,"#,
                r#""incomeSourceCount":1,"incomePresentSourceCount":1,"sources":["#,
                r#"{{"marketId":"market-a","#,
                r#""classificationHash":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa""#,
                r#"}}]}}],"managedEvents":{},"persistedEvents":{}}}"#
            ),
            managed_events, persisted_events
        )
    }

    fn valid_request() -> String {
        request_json(&format!("[{}]", EVENT_JSON), "[]")
    }

    fn diagnostic(response: &Value) -> Option<&str> {
        response.get("diagnosticCode").and_then(Value::as_str)
    }

    fn serialize(value: &Value) -> String {
        serde_json::to_string(value).unwrap_or_default()
    }

    fn valid_request_value() -> Value {
        parse(&valid_request())
    }

    fn event_json_with_price_updates(event_hash: &str, updates: &str) -> String {
        format!(
            concat!(
                r#"{{"eventType":"industry_online","eventId":"event-sorted","#,
                r#""stage":"signal_attention","marketId":"market-a","factionId":"hegemony","#,
                r#""sourceHash":"{}","relatedCommodityIds":[],"priceUpdates":[{}]}}"#
            ),
            event_hash, updates
        )
    }

    fn price_update_json(source_hash: &str, commodity_id: &str, timestamp: i64) -> String {
        format!(
            concat!(
                r#"{{"sourceHash":"{}","marketId":"market-a","commodityId":"{}","#,
                r#""state":"NORMAL","supplyPriceRaw":null,"demandPriceRaw":null,"#,
                r#""demandRaw":null,"availableRaw":null,"timestamp":{}}}"#
            ),
            source_hash, commodity_id, timestamp
        )
    }

    #[test]
    fn complete_and_degraded_requests_match_frozen_batch_output() {
        let complete = parse(&assemble_json(&valid_request()));
        assert_eq!(complete["status"], "ADAPTED");
        assert!(complete["diagnosticCode"].is_null());
        assert_eq!(complete["batches"].as_array().map(Vec::len), Some(1));
        assert_eq!(complete["batches"][0]["instrumentId"], "equity:a");
        assert_eq!(
            complete["batches"][0]["batchHash"],
            "29c11ecefd526d0a3e6778cc4a774d3b393b762e824c798db0848cd5f960ea34"
        );
        let signal = &complete["batches"][0]["signals"][0];
        assert_eq!(signal["kind"], "CAMPAIGN_EVENT");
        assert_eq!(signal["relatedCommodityId"], "vanilla:food");
        assert_eq!(signal["attentionDeltaPpm"], 180_000);
        assert_eq!(signal["pressureDeltaBps"], 0);
        assert_eq!(signal["sourceWeightPpm"], 720_000);
        assert_eq!(signal["expiresAfterDays"], 4);
        assert_eq!(
            signal["sourceId"],
            "sxb.5b12992e74fdcbbfc1bde603f023e729880ee5ab1fab3fd3a128e1040e2230c3"
        );
        assert_eq!(
            signal["sourceHash"],
            "79ba5e6b2086a560f7f3a986a2a0a8eb43e4bed42643c73be145cf88b06adacd"
        );

        let persisted_only = parse(&assemble_json(&request_json(
            "[]",
            &format!("[{}]", EVENT_JSON),
        )));
        assert_eq!(persisted_only["status"], "ADAPTED");
        assert_eq!(persisted_only["batches"], complete["batches"]);

        let degraded = parse(&assemble_json(&request_json(
            &format!("[{}]", EVENT_JSON),
            "null",
        )));
        assert_eq!(degraded["status"], "ADAPTED_DEGRADED");
        assert_eq!(degraded["diagnosticCode"], PERSISTED_UNAVAILABLE_DIAGNOSTIC);
        assert_eq!(degraded["batches"], complete["batches"]);
    }

    #[test]
    fn empty_sources_keep_closed_empty_batches() {
        let complete = assemble_json(
            r#"{"currentDay":0,"markets":[],"classifications":[],"companies":[],"managedEvents":[],"persistedEvents":[]}"#,
        );
        let complete = parse(&complete);
        assert_eq!(complete["status"], "ADAPTED");
        assert_eq!(complete["batches"], json!([]));

        let degraded = assemble_json(
            r#"{"currentDay":0,"markets":[],"classifications":[],"companies":[],"managedEvents":[],"persistedEvents":null}"#,
        );
        let degraded = parse(&degraded);
        assert_eq!(degraded["status"], "ADAPTED_DEGRADED");
        assert_eq!(degraded["diagnosticCode"], PERSISTED_UNAVAILABLE_DIAGNOSTIC);
        assert_eq!(degraded["batches"], json!([]));
    }

    #[test]
    fn rejects_unknown_duplicate_and_missing_fields() {
        let mut unknown = valid_request_value();
        unknown["extra"] = json!(true);
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&unknown)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-REQUEST")
        );

        let mut nested_unknown = valid_request_value();
        nested_unknown["markets"][0]["extra"] = json!(true);
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&nested_unknown)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-REQUEST")
        );

        let duplicate = valid_request().replacen(
            r#""currentDay":10"#,
            r#""currentDay":10,"currentDay":11"#,
            1,
        );
        assert_eq!(
            diagnostic(&parse(&assemble_json(&duplicate))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-REQUEST")
        );
        let duplicate_event = valid_request().replacen(
            r#""eventId":"event-a""#,
            r#""eventId":"event-a","eventId":"event-b""#,
            1,
        );
        assert_eq!(
            diagnostic(&parse(&assemble_json(&duplicate_event))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-REQUEST")
        );

        for field in ["currentDay", "persistedEvents"] {
            let mut missing = valid_request_value();
            if let Some(object) = missing.as_object_mut() {
                object.remove(field);
            }
            assert_eq!(
                diagnostic(&parse(&assemble_json(&serialize(&missing)))),
                Some("SXB-PUBLIC-SIGNAL-SOURCE-REQUEST"),
                "{field}"
            );
        }

        let mut missing_nullable = valid_request_value();
        if let Some(market) = missing_nullable
            .get_mut("markets")
            .and_then(Value::as_array_mut)
            .and_then(|markets| markets.first_mut())
            .and_then(Value::as_object_mut)
        {
            market.remove("stabilityMilli");
        }
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&missing_nullable)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-REQUEST")
        );

        let mut missing_event_field = valid_request_value();
        if let Some(event) = missing_event_field
            .get_mut("managedEvents")
            .and_then(Value::as_array_mut)
            .and_then(|events| events.first_mut())
            .and_then(Value::as_object_mut)
        {
            event.remove("stage");
        }
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&missing_event_field)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-REQUEST")
        );
    }

    #[test]
    fn rejects_invalid_quantities_identities_and_hashes() {
        let mut negative_day = valid_request_value();
        negative_day["currentDay"] = json!(-1);
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&negative_day)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-DAY")
        );

        let mut invalid_instrument = valid_request_value();
        invalid_instrument["companies"][0]["instrumentId"] = json!("Equity:A");
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&invalid_instrument)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-INSTRUMENT")
        );

        let mut invalid_income_count = valid_request_value();
        invalid_income_count["companies"][0]["incomePresentSourceCount"] = json!(2);
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&invalid_income_count)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-INCOME")
        );

        let mut bad_event_hash = valid_request_value();
        bad_event_hash["managedEvents"][0]["sourceHash"] = json!("0".repeat(64));
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&bad_event_hash)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-EVENT")
        );

        let mut bad_event_identity = valid_request_value();
        bad_event_identity["managedEvents"][0]["eventId"] = json!("event-b");
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&bad_event_identity)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-EVENT")
        );

        let mut bad_price_hash = parse(&request_json(&format!("[{}]", PRICED_EVENT_JSON), "[]"));
        bad_price_hash["managedEvents"][0]["priceUpdates"][0]["sourceHash"] = json!("0".repeat(64));
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&bad_price_hash)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-EVENT")
        );

        let mut bad_state = parse(&request_json(&format!("[{}]", PRICED_EVENT_JSON), "[]"));
        bad_state["managedEvents"][0]["priceUpdates"][0]["state"] = json!("BROKEN");
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&bad_state)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-EVENT")
        );

        let mut negative_price = parse(&request_json(&format!("[{}]", PRICED_EVENT_JSON), "[]"));
        negative_price["managedEvents"][0]["priceUpdates"][0]["supplyPriceRaw"] = json!(-1);
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&negative_price)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-EVENT")
        );

        let mut missing_price_nullable =
            parse(&request_json(&format!("[{}]", PRICED_EVENT_JSON), "[]"));
        if let Some(update) = missing_price_nullable
            .get_mut("managedEvents")
            .and_then(Value::as_array_mut)
            .and_then(|events| events.first_mut())
            .and_then(|event| event.get_mut("priceUpdates"))
            .and_then(Value::as_array_mut)
            .and_then(|updates| updates.first_mut())
            .and_then(Value::as_object_mut)
        {
            update.remove("demandPriceRaw");
        }
        assert_eq!(
            diagnostic(&parse(&assemble_json(&serialize(&missing_price_nullable)))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-REQUEST")
        );
    }

    #[test]
    fn rejects_noncanonical_event_and_price_update_ordering(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let related_fact = PublicEventFactV1::new(
            10,
            true,
            "industry_online",
            "event-related",
            "signal_attention",
            "market-a",
            "hegemony",
            &["alpha".to_owned(), "beta".to_owned()],
            Vec::new(),
        )?;
        let unsorted_related_event = format!(
            concat!(
                r#"{{"eventType":"industry_online","eventId":"event-related","#,
                r#""stage":"signal_attention","marketId":"market-a","factionId":"hegemony","#,
                r#""sourceHash":"{}","relatedCommodityIds":["beta","alpha"],"#,
                r#""priceUpdates":[]}}"#
            ),
            related_fact.source_hash()
        );
        let unsorted_related = request_json(&format!("[{}]", unsorted_related_event), "[]");
        assert_eq!(
            diagnostic(&parse(&assemble_json(&unsorted_related))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-EVENT")
        );

        let food_update = PublicPriceUpdateFactV1::new(
            "market-a",
            "food",
            PublicPriceUpdateStateV1::Normal,
            None,
            None,
            None,
            None,
            44,
        )?;
        let ore_update = PublicPriceUpdateFactV1::new(
            "market-a",
            "ore",
            PublicPriceUpdateStateV1::Normal,
            None,
            None,
            None,
            None,
            45,
        )?;
        let price_fact = PublicEventFactV1::new(
            10,
            true,
            "industry_online",
            "event-sorted",
            "signal_attention",
            "market-a",
            "hegemony",
            &[],
            vec![food_update.clone(), ore_update.clone()],
        )?;
        let reversed_updates = event_json_with_price_updates(
            price_fact.source_hash(),
            &format!(
                "{},{}",
                price_update_json(ore_update.source_hash(), "ore", 45),
                price_update_json(food_update.source_hash(), "food", 44)
            ),
        );
        assert_eq!(
            diagnostic(&parse(&assemble_json(&request_json(
                &format!("[{}]", reversed_updates),
                "[]"
            )))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-EVENT")
        );
        Ok(())
    }

    #[test]
    fn corrupted_generated_wire_fails_closed() {
        let mut corrupted = valid_request();
        let position = corrupted
            .find(EVENT_HASH)
            .unwrap_or(corrupted.len().saturating_sub(1));
        let replacement = if corrupted.as_bytes().get(position) == Some(&b'0') {
            '1'
        } else {
            '0'
        };
        corrupted.replace_range(
            position..position.saturating_add(1),
            &replacement.to_string(),
        );
        assert_eq!(
            diagnostic(&parse(&assemble_json(&corrupted))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-EVENT")
        );

        let truncated = valid_request()
            .get(..valid_request().len().saturating_sub(1))
            .unwrap_or_default()
            .to_owned();
        assert_eq!(
            diagnostic(&parse(&assemble_json(&truncated))),
            Some("SXB-PUBLIC-SIGNAL-SOURCE-REQUEST")
        );
        assert_eq!(CAPACITY_DIAGNOSTIC, "SXB-PUBLIC-SIGNAL-SOURCE-CAPACITY");
    }
}
