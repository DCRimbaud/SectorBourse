//! 公开事件事实写入 live handle 的 ABI 端口。
//!
//! 职责：严格解码宿主公开事件，委托 Rust 领域存储幂等合并或按日读取，并把状态变化作为
//! committed candidate 原子发布。
//! 边界：不持有游戏对象、不解析本地化文本；诊断专用事件不写入持久状态。
//! 失败语义：请求、字段或快照失败都保持原 handle 状态，只有状态哈希成功重算后才递增 sequence。

use std::sync::Arc;

use serde::Deserialize;
use serde_json::{json, Value};
use sxb_application::pending_public_events::{
    PublicEventFactV1, PublicEventRecordOutcomeV1, PublicEventStoreErrorV1, PublicEventStoreV1,
    PublicPriceUpdateFactV1, PublicPriceUpdateStateV1,
};

use super::{
    attach_observation, commit_committed_candidate, guarded, parse_request, run_handle,
    HandleEntry, LiveFailure, LiveHandleResponse,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RecordPublicEventRequest {
    schema_version: u32,
    game_day: i64,
    signal_eligible: bool,
    event_type: String,
    event_id: String,
    stage: String,
    market_id: String,
    faction_id: String,
    related_commodity_ids: Vec<String>,
    price_updates: Vec<PriceUpdateRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PriceUpdateRequest {
    market_id: String,
    commodity_id: String,
    state: String,
    supply_price_raw: Option<i64>,
    demand_price_raw: Option<i64>,
    demand_raw: Option<i64>,
    available_raw: Option<i64>,
    timestamp: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ReadPublicEventsRequest {
    schema_version: u32,
    current_day: i64,
}

pub(crate) fn record_public_event(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            record_public_event_inner(handle_id, entry, source)
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

pub(crate) fn read_pending_public_events(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            read_pending_public_events_inner(handle_id, entry, source)
        }) {
            Ok(response) => response,
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn record_public_event_inner(
    handle_id: u64,
    entry: &mut HandleEntry,
    source: &str,
) -> Result<LiveHandleResponse, LiveFailure> {
    let before = entry.observation()?;
    let request: RecordPublicEventRequest =
        parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
    if request.schema_version != SCHEMA_VERSION {
        return Err(LiveFailure::with_observation("SXB-LIVE-REQUEST", before)
            .diagnostic_with("public event schemaVersion must be 1"));
    }
    let fact = build_fact(request).map_err(|error| {
        attach_observation(public_event_failure("public event input", error), &before)
    })?;
    let mut store = current_store(entry).map_err(|error| {
        attach_observation(public_event_failure("public event restore", error), &before)
    })?;
    let source_hash = fact.source_hash().to_owned();
    let outcome = store.record_fact(fact).map_err(|error| {
        attach_observation(public_event_failure("public event record", error), &before)
    })?;
    let outcome_name = outcome_name(outcome);
    let event_count = u32::try_from(store.len()).map_err(|_| {
        LiveFailure::with_observation("SXB-LIVE-OVERFLOW", before.clone())
            .diagnostic_with("public event count exceeds canonical range")
    })?;
    let store_hash = store.state_hash().to_owned();
    let result = json!({
        "schemaVersion": SCHEMA_VERSION,
        "outcome": outcome_name,
        "sourceHash": source_hash,
        "eventCount": event_count,
        "publicEventsStateHash": store_hash,
    });
    if matches!(
        outcome,
        PublicEventRecordOutcomeV1::Added | PublicEventRecordOutcomeV1::UpdatedFirstObservedDay
    ) {
        let mut candidate = entry.committed.clone();
        candidate.public_events = Some(Arc::new(store));
        return commit_committed_candidate(
            handle_id,
            entry,
            candidate,
            before,
            "PUBLIC_EVENT_RECORDED",
            result,
            None,
        );
    }
    Ok(LiveHandleResponse::success(
        "PUBLIC_EVENT_OBSERVED",
        handle_id,
        before,
        Some(result),
        None,
    ))
}

fn read_pending_public_events_inner(
    handle_id: u64,
    entry: &mut HandleEntry,
    source: &str,
) -> Result<LiveHandleResponse, LiveFailure> {
    let before = entry.observation()?;
    let request: ReadPublicEventsRequest =
        parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
    if request.schema_version != SCHEMA_VERSION {
        return Err(LiveFailure::with_observation("SXB-LIVE-REQUEST", before)
            .diagnostic_with("public event read schemaVersion must be 1"));
    }
    let empty_store = PublicEventStoreV1::empty().map_err(|error| {
        attach_observation(
            public_event_failure("public event empty store", error),
            &before,
        )
    })?;
    let store = entry
        .committed
        .public_events
        .as_deref()
        .unwrap_or(&empty_store);
    let events = store
        .observations_for_signal(request.current_day)
        .map_err(|error| {
            attach_observation(
                public_event_failure("public event signal window", error),
                &before,
            )
        })?;
    let event_count = u32::try_from(store.len()).map_err(|_| {
        LiveFailure::with_observation("SXB-LIVE-OVERFLOW", before.clone())
            .diagnostic_with("public event count exceeds canonical range")
    })?;
    let result = json!({
        "schemaVersion": SCHEMA_VERSION,
        "currentDay": request.current_day,
        "events": events.iter().map(event_view).collect::<Vec<_>>(),
        "eventCount": event_count,
        "publicEventsStateHash": store.state_hash(),
    });
    Ok(LiveHandleResponse::success(
        "PUBLIC_EVENTS_READ",
        handle_id,
        before,
        Some(result),
        None,
    ))
}

fn build_fact(
    request: RecordPublicEventRequest,
) -> Result<PublicEventFactV1, PublicEventStoreErrorV1> {
    let mut price_updates = Vec::with_capacity(request.price_updates.len());
    for update in request.price_updates {
        let state = PublicPriceUpdateStateV1::parse(&update.state)?;
        price_updates.push(PublicPriceUpdateFactV1::new(
            &update.market_id,
            &update.commodity_id,
            state,
            update.supply_price_raw,
            update.demand_price_raw,
            update.demand_raw,
            update.available_raw,
            update.timestamp,
        )?);
    }
    PublicEventFactV1::new(
        request.game_day,
        request.signal_eligible,
        &request.event_type,
        &request.event_id,
        &request.stage,
        &request.market_id,
        &request.faction_id,
        &request.related_commodity_ids,
        price_updates,
    )
}

fn current_store(entry: &HandleEntry) -> Result<PublicEventStoreV1, PublicEventStoreErrorV1> {
    match entry.committed.public_events.as_deref() {
        Some(store) => Ok(store.clone()),
        None => PublicEventStoreV1::empty(),
    }
}

fn event_view(fact: &PublicEventFactV1) -> Value {
    json!({
        "sourceHash": fact.source_hash(),
        "gameDay": fact.game_day(),
        "signalEligible": fact.signal_eligible(),
        "eventType": fact.event_type(),
        "eventId": fact.event_id(),
        "stage": fact.stage(),
        "marketId": fact.market_id(),
        "factionId": fact.faction_id(),
        "relatedCommodityIds": fact.related_commodity_ids(),
        "priceUpdates": fact
            .price_updates()
            .iter()
            .map(|update| {
                json!({
                    "sourceHash": update.source_hash(),
                    "marketId": update.market_id(),
                    "commodityId": update.commodity_id(),
                    "state": update.state().as_str(),
                    "supplyPriceRaw": update.supply_price_raw(),
                    "demandPriceRaw": update.demand_price_raw(),
                    "demandRaw": update.demand_raw(),
                    "availableRaw": update.available_raw(),
                    "timestamp": update.timestamp(),
                })
            })
            .collect::<Vec<_>>(),
    })
}

fn outcome_name(outcome: PublicEventRecordOutcomeV1) -> &'static str {
    match outcome {
        PublicEventRecordOutcomeV1::IgnoredDiagnostic => "IGNORED_DIAGNOSTIC",
        PublicEventRecordOutcomeV1::Added => "ADDED",
        PublicEventRecordOutcomeV1::UpdatedFirstObservedDay => "UPDATED_FIRST_OBSERVED_DAY",
        PublicEventRecordOutcomeV1::Duplicate => "DUPLICATE",
    }
}

fn public_event_failure(context: &str, error: PublicEventStoreErrorV1) -> LiveFailure {
    LiveFailure::diagnostic(
        "SXB-LIVE-PUBLIC-EVENT",
        format!("{context}: {}", error.detail()),
    )
}

#[cfg(test)]
mod tests {
    use serde_json::{json, Value};

    use super::{read_pending_public_events, record_public_event};
    use crate::live_runtime_handle::{
        advance_market_request, close, export_committed_snapshot, initialize_test_fixture,
        market_day_open_facts_json, restore_committed_snapshot, LIVE_RUNTIME_TEST_LOCK,
    };

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn handle_id(response: &Value) -> Result<u64, Box<dyn std::error::Error>> {
        response["handleId"]
            .as_u64()
            .ok_or_else(|| "handleId is missing".into())
    }

    fn event_request(day: i64, eligible: bool, event_id: &str) -> String {
        json!({
            "schemaVersion": 1,
            "gameDay": day,
            "signalEligible": eligible,
            "eventType": "listener.player_market_transaction",
            "eventId": event_id,
            "stage": "signal_attention",
            "marketId": "market-a",
            "factionId": "hegemony",
            "relatedCommodityIds": ["food"],
            "priceUpdates": []
        })
        .to_string()
    }

    fn read_request(current_day: i64) -> String {
        json!({
            "schemaVersion": 1,
            "currentDay": current_day
        })
        .to_string()
    }

    #[test]
    fn record_is_idempotent_updates_first_day_and_read_keeps_sequence(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let initialized = response(&initialize_test_fixture())?;
        let handle = handle_id(&initialized)?;
        let initial_state_hash = initialized["stateHash"].clone();

        let diagnostic = response(&record_public_event(
            handle,
            &event_request(12, false, "diagnostic"),
        ))?;
        assert_eq!(
            diagnostic["status"], "PUBLIC_EVENT_OBSERVED",
            "{diagnostic}"
        );
        assert_eq!(diagnostic["sequence"], 0);
        assert_eq!(diagnostic["stateHash"], initial_state_hash);
        assert_eq!(diagnostic["result"]["outcome"], "IGNORED_DIAGNOSTIC");
        assert_eq!(diagnostic["result"]["eventCount"], 0);

        let added = response(&record_public_event(
            handle,
            &event_request(12, true, "event-a"),
        ))?;
        assert_eq!(added["status"], "PUBLIC_EVENT_RECORDED", "{added}");
        assert_eq!(added["sequence"], 1);
        assert_eq!(added["result"]["outcome"], "ADDED");
        assert_eq!(added["result"]["eventCount"], 1);
        assert_eq!(
            added["result"]["sourceHash"],
            "29062315c6bc266cf7ad5e4c75b8f5be13ed4be81c67f248ff2a5a437ff8e4e6"
        );

        let duplicate = response(&record_public_event(
            handle,
            &event_request(12, true, "event-a"),
        ))?;
        assert_eq!(duplicate["status"], "PUBLIC_EVENT_OBSERVED", "{duplicate}");
        assert_eq!(duplicate["sequence"], 1);
        assert_eq!(duplicate["stateHash"], added["stateHash"]);
        assert_eq!(duplicate["result"]["outcome"], "DUPLICATE");

        let moved_earlier = response(&record_public_event(
            handle,
            &event_request(11, true, "event-a"),
        ))?;
        assert_eq!(
            moved_earlier["status"], "PUBLIC_EVENT_RECORDED",
            "{moved_earlier}"
        );
        assert_eq!(moved_earlier["sequence"], 2);
        assert_eq!(
            moved_earlier["result"]["outcome"],
            "UPDATED_FIRST_OBSERVED_DAY"
        );
        assert_eq!(moved_earlier["result"]["eventCount"], 1);

        let read = response(&read_pending_public_events(handle, &read_request(12)))?;
        assert_eq!(read["status"], "PUBLIC_EVENTS_READ", "{read}");
        assert_eq!(read["sequence"], 2);
        assert_eq!(read["stateHash"], moved_earlier["stateHash"]);
        assert_eq!(read["result"]["currentDay"], 12);
        assert_eq!(read["result"]["eventCount"], 1);
        assert_eq!(read["result"]["events"].as_array().map(Vec::len), Some(1));
        assert_eq!(read["result"]["events"][0]["gameDay"], 11);
        assert_eq!(read["result"]["events"][0]["signalEligible"], true);

        let expired = response(&read_pending_public_events(handle, &read_request(13)))?;
        assert_eq!(expired["status"], "PUBLIC_EVENTS_READ", "{expired}");
        assert_eq!(expired["sequence"], 2);
        assert_eq!(expired["result"]["eventCount"], 1);
        assert_eq!(
            expired["result"]["events"].as_array().map(Vec::len),
            Some(0)
        );
        assert_eq!(response(&close(handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn committed_snapshot_round_trip_preserves_public_events(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let initialized = response(&initialize_test_fixture())?;
        let handle = handle_id(&initialized)?;
        let recorded = response(&record_public_event(
            handle,
            &event_request(4, true, "event-snapshot"),
        ))?;
        assert_eq!(recorded["status"], "PUBLIC_EVENT_RECORDED", "{recorded}");

        let exported = response(&export_committed_snapshot(handle))?;
        assert_eq!(exported["status"], "COMMITTED_SNAPSHOT", "{exported}");
        let snapshot = exported["result"]["singleKeySnapshot"]
            .as_str()
            .ok_or("singleKeySnapshot is missing")?;
        let restored = response(&restore_committed_snapshot(snapshot))?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(restored["sequence"], recorded["sequence"]);
        assert_eq!(restored["stateHash"], recorded["stateHash"]);
        let restored_handle = handle_id(&restored)?;

        let read = response(&read_pending_public_events(
            restored_handle,
            &read_request(4),
        ))?;
        assert_eq!(read["status"], "PUBLIC_EVENTS_READ", "{read}");
        assert_eq!(read["stateHash"], recorded["stateHash"]);
        assert_eq!(read["result"]["events"].as_array().map(Vec::len), Some(1));
        assert_eq!(read["result"]["events"][0]["eventId"], "event-snapshot");

        assert_eq!(response(&close(handle))?["status"], "CLOSED");
        assert_eq!(response(&close(restored_handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn market_advance_prunes_facts_older_than_the_previous_day(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let initialized = response(&initialize_test_fixture())?;
        let handle = handle_id(&initialized)?;
        for (sequence, day) in [(1_u64, 0_i64), (2_u64, 1_i64)] {
            let recorded = response(&record_public_event(
                handle,
                &event_request(day, true, &format!("event-{day}")),
            ))?;
            assert_eq!(recorded["status"], "PUBLIC_EVENT_RECORDED", "{recorded}");
            assert_eq!(recorded["sequence"], sequence);
        }
        let facts = market_day_open_facts_json(handle, 2)
            .map_err(|error| format!("day open facts: {error}"))?;
        let advanced = response(&advance_market_request(
            handle,
            2,
            "public-event-prune",
            2,
            0,
            facts,
        ))?;
        assert_eq!(advanced["status"], "APPLIED", "{advanced}");
        assert_eq!(advanced["sequence"], 3);

        let read = response(&read_pending_public_events(handle, &read_request(2)))?;
        assert_eq!(read["status"], "PUBLIC_EVENTS_READ", "{read}");
        assert_eq!(read["sequence"], 3);
        assert_eq!(read["result"]["eventCount"], 1);
        assert_eq!(read["result"]["events"].as_array().map(Vec::len), Some(1));
        assert_eq!(read["result"]["events"][0]["eventId"], "event-1");
        assert_eq!(response(&close(handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn invalid_event_keeps_committed_state_and_sequence_unchanged(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let initialized = response(&initialize_test_fixture())?;
        let handle = handle_id(&initialized)?;
        let before = initialized.clone();
        let invalid = json!({
            "schemaVersion": 1,
            "gameDay": -1,
            "signalEligible": true,
            "eventType": "listener.player_market_transaction",
            "eventId": "invalid",
            "stage": "signal_attention",
            "marketId": "market-a",
            "factionId": "hegemony",
            "relatedCommodityIds": [],
            "priceUpdates": []
        })
        .to_string();
        let failed = response(&record_public_event(handle, &invalid))?;
        assert_eq!(failed["status"], "ERROR", "{failed}");
        assert_eq!(failed["sequence"], before["sequence"]);
        assert_eq!(failed["stateHash"], before["stateHash"]);
        assert_eq!(response(&close(handle))?["status"], "CLOSED");
        Ok(())
    }
}
