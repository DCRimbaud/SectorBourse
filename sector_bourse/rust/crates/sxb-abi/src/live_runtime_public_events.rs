//! 公开事件事实写入 live handle 的 ABI 端口。
//!
//! 职责：严格解码宿主公开事件，委托 Rust 领域存储幂等合并或按日读取，并把状态变化作为
//! committed candidate 原子发布。
//! 边界：不持有游戏对象、不解析本地化文本；诊断专用事件不写入持久状态。
//! 失败语义：请求、字段或快照失败都保持原 handle 状态，只有状态哈希成功重算后才递增 sequence。

use std::sync::Arc;

use serde::{Deserialize, Serialize};
#[cfg(test)]
use serde_json::{json, Value};
use sxb_application::pending_public_events::{
    PublicEventFactV1, PublicEventRecordOutcomeV1, PublicEventStoreErrorV1, PublicEventStoreV1,
    PublicPriceUpdateFactV1, PublicPriceUpdateStateV1,
};

use super::attach_observation;
#[cfg(test)]
use super::{commit_committed_candidate, guarded, parse_request, LiveHandleResponse};
use super::{commit_committed_candidate_typed, run_handle, HandleEntry, LiveFailure, Observation};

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

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct PublicEventRecordResult {
    pub(super) schema_version: u32,
    pub(super) outcome: String,
    pub(super) source_hash: String,
    pub(super) event_count: u32,
    pub(super) public_events_state_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct PublicPriceUpdateFactView {
    pub(super) source_hash: String,
    pub(super) market_id: String,
    pub(super) commodity_id: String,
    pub(super) state: String,
    pub(super) supply_price_raw: Option<i64>,
    pub(super) demand_price_raw: Option<i64>,
    pub(super) demand_raw: Option<i64>,
    pub(super) available_raw: Option<i64>,
    pub(super) timestamp: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct PublicEventFactView {
    pub(super) source_hash: String,
    pub(super) game_day: i64,
    pub(super) signal_eligible: bool,
    pub(super) event_type: String,
    pub(super) event_id: String,
    pub(super) stage: String,
    pub(super) market_id: String,
    pub(super) faction_id: String,
    pub(super) related_commodity_ids: Vec<String>,
    pub(super) price_updates: Vec<PublicPriceUpdateFactView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct PublicEventsReadResult {
    pub(super) schema_version: u32,
    pub(super) current_day: i64,
    pub(super) events: Vec<PublicEventFactView>,
    pub(super) event_count: u32,
    pub(super) public_events_state_hash: String,
}

#[cfg(test)]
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

#[cfg(test)]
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

fn op_132_record_public_event_live_typed(
    handle_id: u64,
    request: RecordPublicEventRequest,
) -> Result<(Observation, &'static str, PublicEventRecordResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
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
        let event_count = u32::try_from(store.len()).map_err(|_| {
            LiveFailure::with_observation("SXB-LIVE-OVERFLOW", before.clone())
                .diagnostic_with("public event count exceeds canonical range")
        })?;
        let result = PublicEventRecordResult {
            schema_version: SCHEMA_VERSION,
            outcome: outcome_name(outcome).to_owned(),
            source_hash,
            event_count,
            public_events_state_hash: store.state_hash().to_owned(),
        };
        if matches!(
            outcome,
            PublicEventRecordOutcomeV1::Added | PublicEventRecordOutcomeV1::UpdatedFirstObservedDay
        ) {
            let mut candidate = entry.committed.clone();
            candidate.public_events = Some(Arc::new(store));
            return commit_committed_candidate_typed(
                entry,
                candidate,
                before,
                "PUBLIC_EVENT_RECORDED",
                result,
            );
        }
        Ok((before, "PUBLIC_EVENT_OBSERVED", result))
    })
}

fn op_133_read_pending_public_events_live_typed(
    handle_id: u64,
    request: ReadPublicEventsRequest,
) -> Result<(Observation, &'static str, PublicEventsReadResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let before = entry.observation()?;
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
        let result = PublicEventsReadResult {
            schema_version: SCHEMA_VERSION,
            current_day: request.current_day,
            events: events.iter().map(event_model).collect(),
            event_count,
            public_events_state_hash: store.state_hash().to_owned(),
        };
        Ok((before, "PUBLIC_EVENTS_READ", result))
    })
}

#[cfg(test)]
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

#[cfg(test)]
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

#[cfg(test)]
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

fn event_model(fact: &PublicEventFactV1) -> PublicEventFactView {
    PublicEventFactView {
        source_hash: fact.source_hash().to_owned(),
        game_day: fact.game_day(),
        signal_eligible: fact.signal_eligible(),
        event_type: fact.event_type().to_owned(),
        event_id: fact.event_id().to_owned(),
        stage: fact.stage().to_owned(),
        market_id: fact.market_id().to_owned(),
        faction_id: fact.faction_id().to_owned(),
        related_commodity_ids: fact.related_commodity_ids().to_vec(),
        price_updates: fact
            .price_updates()
            .iter()
            .map(|update| PublicPriceUpdateFactView {
                source_hash: update.source_hash().to_owned(),
                market_id: update.market_id().to_owned(),
                commodity_id: update.commodity_id().to_owned(),
                state: update.state().as_str().to_owned(),
                supply_price_raw: update.supply_price_raw(),
                demand_price_raw: update.demand_price_raw(),
                demand_raw: update.demand_raw(),
                available_raw: update.available_raw(),
                timestamp: update.timestamp(),
            })
            .collect(),
    }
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

// @sxb-wire-bindings-begin live_runtime_public_events.rs
#[path = "wire_generated/live_runtime_public_events.rs"]
mod _sxb_wire_generated_live_runtime_public_events;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_public_events::*;
// @sxb-wire-bindings-end live_runtime_public_events.rs

#[cfg(test)]
mod tests {
    use std::collections::BTreeSet;
    use std::fmt::Write as _;
    use std::time::Instant;

    use serde_json::{json, Value};
    use sxb_canonical::{
        decode_binary_snapshot, encode_binary_snapshot, BinarySnapshotKind,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    };
    use sxb_snapshot_vnext::{decode_single_key_snapshot_text, encode_single_key_snapshot_string};

    use super::{read_pending_public_events, record_public_event, PublicEventStoreV1};
    use crate::live_runtime_handle::committed_snapshot::CommittedSnapshotBinaryDocument;
    use crate::live_runtime_handle::{
        advance_market_request, close, export_committed_snapshot, initialize_test_fixture,
        market_day_open_facts_json, restore_committed_snapshot, LIVE_RUNTIME_TEST_LOCK,
    };

    const LONG_RUN_DAYS: i64 = 1_000;
    const DAILY_EVENTS: usize = 10;
    const RESTORE_INTERVAL: i64 = 100;
    const ADVANCE_INTERVAL: i64 = 10;
    const LONG_RUN_SEED: u64 = 0x0a11_ce5e_ed00_2026;
    const EXPECTED_FINAL_PUBLIC_EVENTS_HASH: &str =
        "73e510c82c25711797ffddde34b10185e3c158d509ab6e61bbb82c1e6a72b056";
    // 市场状态 V5 将全历史日内轨迹摘要纳入 committed state hash；该值由 1,000 日固定种子重放冻结。
    const EXPECTED_FINAL_COMMITTED_HASH: &str =
        "f076a5cd2d06718d8dd32d2ed5707dc080ac6739324ebe15f14c7ddff712c677";

    #[derive(Clone, Copy)]
    struct AbiLongRunRng {
        state: u64,
    }

    impl AbiLongRunRng {
        const fn new(seed: u64) -> Self {
            Self { state: seed }
        }

        fn next_u64(&mut self) -> u64 {
            self.state = self.state.wrapping_add(0x9e37_79b9_7f4a_7c15);
            let mut value = self.state;
            value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
            value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
            value ^ (value >> 31)
        }

        fn bounded(&mut self, upper: usize) -> usize {
            let modulus = u64::try_from(upper).unwrap_or(u64::MAX).max(1);
            let remainder = self.next_u64().checked_rem(modulus).unwrap_or_default();
            usize::try_from(remainder).unwrap_or(0)
        }
    }

    struct SnapshotPublicEvents {
        section_len: usize,
        event_count: usize,
        source_hashes: Vec<String>,
        state_hash: String,
        game_days: Vec<i64>,
        price_update_count: usize,
    }

    fn long_run_event_request(
        payload_day: i64,
        observed_day: i64,
        slot: usize,
        signal_eligible: bool,
    ) -> Result<String, Box<dyn std::error::Error>> {
        let day_seed = u64::try_from(payload_day)?;
        let slot_seed = u64::try_from(slot)?;
        let mut rng = AbiLongRunRng::new(
            LONG_RUN_SEED
                ^ day_seed.wrapping_mul(0x517c_c1b7_2722_0a95)
                ^ slot_seed.wrapping_mul(0x9e37_79b9_7f4a_7c15),
        );
        let event_types = [
            "market.transaction",
            "facility.status",
            "convoy.arrival",
            "price.signal",
        ];
        let event_type = event_types
            .get(slot.checked_rem(event_types.len()).unwrap_or_default())
            .copied()
            .unwrap_or(event_types[0]);
        let event_id = format!(
            "abi-event-{payload_day:04}-{slot:02}-{:02x}",
            rng.bounded(256)
        );
        let stage = if slot.checked_rem(2).unwrap_or_default() == 0 {
            "signal-attention"
        } else {
            "capital-cycle"
        };
        let market_id = format!("market-{:02}", rng.bounded(16));
        let faction_id = format!("faction-{:02}", rng.bounded(16));
        let commodity_base = rng.bounded(62);
        let related = [
            format!("commodity-{:02}", commodity_base.saturating_add(2)),
            format!("commodity-{:02}", commodity_base),
            format!("commodity-{:02}", commodity_base.saturating_add(1)),
        ];
        let update_count = match slot.checked_rem(4).unwrap_or_default() {
            0 => 2,
            1 | 2 => 1,
            _ => 0,
        };
        let mut price_updates = String::new();
        for update_index in 0..update_count {
            let state = match slot
                .saturating_add(update_index)
                .checked_rem(4)
                .unwrap_or_default()
            {
                0 => "CHEAP",
                1 => "EXPENSIVE",
                2 => "NORMAL",
                _ => "UNKNOWN",
            };
            let mut next_value =
                || 100_i64.saturating_add(i64::try_from(rng.bounded(900)).unwrap_or_default());
            let (supply_price_raw, demand_price_raw, demand_raw, available_raw) = match slot
                .saturating_add(update_index)
                .checked_rem(5)
                .unwrap_or_default()
            {
                0 => (
                    Some(next_value()),
                    Some(next_value()),
                    Some(next_value()),
                    Some(next_value()),
                ),
                1 => (Some(next_value()), None, Some(next_value()), None),
                2 => (None, Some(next_value()), None, Some(next_value())),
                3 => (Some(next_value()), Some(next_value()), None, None),
                _ => (None, None, Some(next_value()), Some(next_value())),
            };
            let option_text = |value: Option<i64>| {
                value.map_or_else(|| "null".to_owned(), |number| number.to_string())
            };
            let timestamp = 1_000_000_i64
                .checked_add(payload_day.saturating_mul(100))
                .and_then(|base| {
                    base.checked_add(
                        i64::try_from(slot.saturating_mul(10).saturating_add(update_index)).ok()?,
                    )
                })
                .ok_or("ABI long-run timestamp overflow")?;
            if update_index > 0 {
                price_updates.push(',');
            }
            write!(
                &mut price_updates,
                concat!(
                    "{{\"marketId\":\"market-{:02}\",\"commodityId\":\"commodity-{:02}\",",
                    "\"state\":\"{}\",\"supplyPriceRaw\":{},\"demandPriceRaw\":{},",
                    "\"demandRaw\":{},\"availableRaw\":{},\"timestamp\":{}}}"
                ),
                rng.bounded(16),
                rng.bounded(64),
                state,
                option_text(supply_price_raw),
                option_text(demand_price_raw),
                option_text(demand_raw),
                option_text(available_raw),
                timestamp
            )?;
        }
        Ok(format!(
            concat!(
                "{{\"schemaVersion\":1,\"gameDay\":{},\"signalEligible\":{},",
                "\"eventType\":\"{}\",\"eventId\":\"{}\",\"stage\":\"{}\",",
                "\"marketId\":\"{}\",\"factionId\":\"{}\",",
                "\"relatedCommodityIds\":[\"{}\",\"{}\",\"{}\"],",
                "\"priceUpdates\":[{}]}}"
            ),
            observed_day,
            signal_eligible,
            event_type,
            event_id,
            stage,
            market_id,
            faction_id,
            related[0],
            related[1],
            related[2],
            price_updates
        ))
    }

    fn inspect_public_events_snapshot(
        snapshot: &str,
        current_day: i64,
    ) -> Result<SnapshotPublicEvents, Box<dyn std::error::Error>> {
        let decoded = decode_single_key_snapshot_text(snapshot)?;
        let document: CommittedSnapshotBinaryDocument = decode_binary_snapshot(
            BinarySnapshotKind::CommittedState,
            decoded.state(),
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        let public_events_bytes = document
            .public_events_snapshot
            .as_deref()
            .ok_or("committed snapshot publicEvents section is missing")?;
        let store = PublicEventStoreV1::decode_binary(public_events_bytes)?;
        let events = store.observations_for_signal(current_day)?;
        let state_hash = store.state_hash().to_owned();
        let mut source_hashes = Vec::with_capacity(events.len());
        let mut game_days = Vec::with_capacity(events.len());
        let mut price_update_count = 0_usize;
        let mut unique_hashes = BTreeSet::new();
        for event in &events {
            let source_hash = event.source_hash();
            assert!(
                unique_hashes.insert(source_hash),
                "public event snapshot contains a duplicate sourceHash"
            );
            assert!(event.signal_eligible());
            source_hashes.push(source_hash.to_owned());
            game_days.push(event.game_day());
            price_update_count = price_update_count
                .checked_add(event.price_updates().len())
                .ok_or("public event price update count overflow")?;
        }
        Ok(SnapshotPublicEvents {
            section_len: public_events_bytes.len(),
            event_count: events.len(),
            source_hashes,
            state_hash,
            game_days,
            price_update_count,
        })
    }

    fn tamper_public_events_state_hash(
        snapshot: &str,
        build_id: &str,
    ) -> Result<String, Box<dyn std::error::Error>> {
        let decoded = decode_single_key_snapshot_text(snapshot)?;
        let mut document: CommittedSnapshotBinaryDocument = decode_binary_snapshot(
            BinarySnapshotKind::CommittedState,
            decoded.state(),
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        let public_events = document
            .public_events_snapshot
            .as_mut()
            .ok_or("publicEvents snapshot is missing")?;
        let last = public_events
            .last_mut()
            .ok_or("publicEvents snapshot is empty")?;
        *last ^= 0x01;
        let tampered_state = encode_binary_snapshot(
            BinarySnapshotKind::CommittedState,
            &document,
            BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
        )?;
        Ok(encode_single_key_snapshot_string(
            build_id,
            &tampered_state,
        )?)
    }

    fn commit_public_event_window_advance(handle_id: u64, current_day: i64) -> String {
        // 长稳夹具只滚动公开事件 committed 子域，避免把千日行情模拟混入本测试；
        // 仍通过生产提交函数更新 sequence、状态哈希和幂等快照边界。
        super::super::guarded(Some(handle_id), || {
            match super::super::run_handle(handle_id, |entry| {
                let before = entry.observation()?;
                let mut store = entry
                    .committed
                    .public_events
                    .as_deref()
                    .cloned()
                    .ok_or_else(|| {
                        super::super::LiveFailure::with_observation(
                            "SXB-LIVE-PUBLIC-EVENT",
                            before.clone(),
                        )
                        .diagnostic_with("long-run public event store is missing")
                    })?;
                let removed = store.advance_to_day(current_day).map_err(|error| {
                    super::super::LiveFailure::with_observation(
                        "SXB-LIVE-PUBLIC-EVENT",
                        before.clone(),
                    )
                    .diagnostic_with(error.to_string())
                })?;
                let event_count = store.len();
                let mut candidate = entry.committed.clone();
                candidate.public_events = Some(std::sync::Arc::new(store));
                super::super::commit_committed_candidate(
                    handle_id,
                    entry,
                    candidate,
                    before,
                    "PUBLIC_EVENT_WINDOW_ADVANCED",
                    json!({
                        "currentDay": current_day,
                        "removedCount": removed,
                        "eventCount": event_count
                    }),
                    None,
                )
            }) {
                Ok(response) => response,
                Err(failure) => super::super::LiveHandleResponse::failure(Some(handle_id), failure),
            }
        })
    }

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

    #[test]
    fn thousand_day_public_event_lifecycle_restores_and_bounds_committed_state(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let started = Instant::now();
        let _guard = LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let initialized = response(&initialize_test_fixture())?;
        let mut handle = handle_id(&initialized)?;
        let mut expected_sequence = 0_u64;
        let mut restore_rounds = 0_usize;
        let mut checkpoint_section_sizes = Vec::new();
        let mut final_committed_state_hash = initialized["stateHash"].clone();
        let mut final_public_events_state_hash = String::new();
        let mut final_window_count = 0_usize;
        let mut total_new_events = 0_usize;
        let mut total_updated_events = 0_usize;
        let mut total_committed_records = 0_usize;
        let mut diagnostic_calls = 0_usize;
        let mut duplicate_calls = 0_usize;
        let mut advances_applied = 0_usize;
        let mut last_advanced_day = 1_i64;

        for day in 1..=LONG_RUN_DAYS {
            let checkpoint_day = day.checked_rem(RESTORE_INTERVAL).unwrap_or_default() == 0;
            let normal_request = long_run_event_request(day, day, 0, true)?;
            let normal = response(&record_public_event(handle, &normal_request))?;
            expected_sequence = expected_sequence.saturating_add(1);
            assert_eq!(normal["status"], "PUBLIC_EVENT_RECORDED", "{normal}");
            assert_eq!(normal["sequence"], expected_sequence);
            assert_eq!(normal["result"]["outcome"], "ADDED");
            total_new_events = total_new_events.saturating_add(1);
            total_committed_records = total_committed_records.saturating_add(1);

            if checkpoint_day {
                for slot in 1..DAILY_EVENTS - 1 {
                    let request = long_run_event_request(day, day, slot, true)?;
                    let recorded = response(&record_public_event(handle, &request))?;
                    expected_sequence = expected_sequence.saturating_add(1);
                    assert_eq!(recorded["status"], "PUBLIC_EVENT_RECORDED", "{recorded}");
                    assert_eq!(recorded["sequence"], expected_sequence);
                    assert_eq!(recorded["result"]["outcome"], "ADDED");
                    total_new_events = total_new_events.saturating_add(1);
                    total_committed_records = total_committed_records.saturating_add(1);
                }

                let future_request = long_run_event_request(day, day.saturating_add(1), 9, true)?;
                let future = response(&record_public_event(handle, &future_request))?;
                expected_sequence = expected_sequence.saturating_add(1);
                assert_eq!(future["status"], "PUBLIC_EVENT_RECORDED", "{future}");
                assert_eq!(future["sequence"], expected_sequence);
                assert_eq!(future["result"]["outcome"], "ADDED");
                total_new_events = total_new_events.saturating_add(1);
                total_committed_records = total_committed_records.saturating_add(1);

                let earlier_request = long_run_event_request(day, day, 9, true)?;
                let earlier = response(&record_public_event(handle, &earlier_request))?;
                expected_sequence = expected_sequence.saturating_add(1);
                assert_eq!(earlier["status"], "PUBLIC_EVENT_RECORDED", "{earlier}");
                assert_eq!(earlier["sequence"], expected_sequence);
                assert_eq!(earlier["result"]["outcome"], "UPDATED_FIRST_OBSERVED_DAY");
                total_updated_events = total_updated_events.saturating_add(1);
                total_committed_records = total_committed_records.saturating_add(1);

                let diagnostic_request = long_run_event_request(day, day, 10, false)?;
                let diagnostic = response(&record_public_event(handle, &diagnostic_request))?;
                assert_eq!(
                    diagnostic["status"], "PUBLIC_EVENT_OBSERVED",
                    "{diagnostic}"
                );
                assert_eq!(diagnostic["sequence"], expected_sequence);
                assert_eq!(diagnostic["result"]["outcome"], "IGNORED_DIAGNOSTIC");
                diagnostic_calls = diagnostic_calls.saturating_add(1);

                let duplicate = response(&record_public_event(handle, &normal_request))?;
                assert_eq!(duplicate["status"], "PUBLIC_EVENT_OBSERVED", "{duplicate}");
                assert_eq!(duplicate["sequence"], expected_sequence);
                assert_eq!(duplicate["result"]["outcome"], "DUPLICATE");
                duplicate_calls = duplicate_calls.saturating_add(1);
            }

            if day.checked_rem(ADVANCE_INTERVAL).unwrap_or_default() == 0 {
                let advanced = response(&commit_public_event_window_advance(handle, day))?;
                expected_sequence = expected_sequence.saturating_add(1);
                assert_eq!(
                    advanced["status"], "PUBLIC_EVENT_WINDOW_ADVANCED",
                    "{advanced}"
                );
                assert_eq!(advanced["sequence"], expected_sequence);
                assert_eq!(advanced["result"]["currentDay"], day);
                assert_eq!(
                    advanced["result"]["eventCount"],
                    if checkpoint_day { 11 } else { 2 }
                );
                advances_applied = advances_applied.saturating_add(1);
                last_advanced_day = day;
            }

            if day.checked_rem(300).unwrap_or_default() == 0 {
                let before = response(&read_pending_public_events(handle, &read_request(day)))?;
                let invalid_event = response(&record_public_event(
                    handle,
                    &long_run_event_request(day, -1, 0, true)?,
                ))?;
                assert_eq!(invalid_event["status"], "ERROR", "{invalid_event}");
                assert_eq!(invalid_event["sequence"], before["sequence"]);
                assert_eq!(invalid_event["stateHash"], before["stateHash"]);
                let invalid_day = response(&read_pending_public_events(handle, &read_request(-1)))?;
                assert_eq!(invalid_day["status"], "ERROR", "{invalid_day}");
                assert_eq!(invalid_day["sequence"], before["sequence"]);
                assert_eq!(invalid_day["stateHash"], before["stateHash"]);
                let after = response(&read_pending_public_events(handle, &read_request(day)))?;
                assert_eq!(after["result"], before["result"]);
                assert_eq!(after["stateHash"], before["stateHash"]);
            }

            if day.checked_rem(RESTORE_INTERVAL).unwrap_or_default() == 0 {
                let read = response(&read_pending_public_events(handle, &read_request(day)))?;
                assert_eq!(read["status"], "PUBLIC_EVENTS_READ", "{read}");
                assert_eq!(read["sequence"], expected_sequence);
                let read_events = read["result"]["events"]
                    .as_array()
                    .ok_or("read events are missing")?;
                let read_event_count = read["result"]["eventCount"]
                    .as_u64()
                    .ok_or("read eventCount is missing")?;
                assert_eq!(read_event_count, 11);
                assert_eq!(read_events.len(), 11);
                let mut read_hashes = BTreeSet::new();
                for event in read_events {
                    assert_eq!(event["signalEligible"], true);
                    let event_day = event["gameDay"]
                        .as_i64()
                        .ok_or("read event gameDay is missing")?;
                    assert!(event_day >= day.saturating_sub(1) && event_day <= day);
                    read_hashes.insert(
                        event["sourceHash"]
                            .as_str()
                            .ok_or("read event sourceHash is missing")?
                            .to_owned(),
                    );
                }

                let exported = response(&export_committed_snapshot(handle))?;
                assert_eq!(exported["status"], "COMMITTED_SNAPSHOT", "{exported}");
                assert_eq!(exported["sequence"], expected_sequence);
                let snapshot = exported["result"]["singleKeySnapshot"]
                    .as_str()
                    .ok_or("singleKeySnapshot is missing")?;
                let build_id = exported["result"]["buildId"]
                    .as_str()
                    .ok_or("buildId is missing")?;
                let metrics = inspect_public_events_snapshot(snapshot, day)?;
                assert_eq!(metrics.event_count, 11);
                assert_eq!(metrics.state_hash, read["result"]["publicEventsStateHash"]);
                assert_eq!(
                    metrics
                        .source_hashes
                        .iter()
                        .cloned()
                        .collect::<BTreeSet<_>>(),
                    read_hashes
                );
                assert!(metrics.price_update_count > 0);
                assert!(metrics
                    .game_days
                    .iter()
                    .all(|event_day| { *event_day >= day.saturating_sub(1) && *event_day <= day }));
                if day >= 200 {
                    checkpoint_section_sizes.push(metrics.section_len);
                }

                let truncated = snapshot
                    .get(..snapshot.len().saturating_sub(4))
                    .ok_or("truncated snapshot bound is invalid")?;
                let failed = response(&restore_committed_snapshot(truncated))?;
                assert_eq!(failed["status"], "ERROR", "{failed}");
                assert!(failed["handleId"].is_null());

                if day.checked_rem(300).unwrap_or_default() == 0 {
                    let tampered = tamper_public_events_state_hash(snapshot, build_id)?;
                    let failed = response(&restore_committed_snapshot(&tampered))?;
                    assert_eq!(failed["status"], "ERROR", "{failed}");
                    assert!(failed["handleId"].is_null());
                }

                let restored = response(&restore_committed_snapshot(snapshot))?;
                assert_eq!(restored["status"], "RESTORED", "{restored}");
                assert_eq!(restored["sequence"], expected_sequence);
                assert_eq!(restored["stateHash"], exported["stateHash"]);
                let restored_handle = handle_id(&restored)?;
                let reexport = response(&export_committed_snapshot(restored_handle))?;
                assert_eq!(
                    reexport["result"]["singleKeySnapshot"].as_str(),
                    Some(snapshot)
                );
                let restored_read = response(&read_pending_public_events(
                    restored_handle,
                    &read_request(day),
                ))?;
                assert_eq!(restored_read["result"], read["result"]);
                assert_eq!(response(&close(handle))?["status"], "CLOSED");
                handle = restored_handle;
                restore_rounds = restore_rounds.saturating_add(1);
                final_committed_state_hash = exported["stateHash"].clone();
                final_public_events_state_hash = metrics.state_hash;
                final_window_count = read_events.len();
            }
        }

        assert_eq!(total_new_events, 1_090);
        assert_eq!(total_updated_events, 10);
        assert_eq!(total_committed_records, 1_100);
        assert_eq!(diagnostic_calls, 10);
        assert_eq!(duplicate_calls, 10);
        assert_eq!(advances_applied, 100);
        assert_eq!(last_advanced_day, LONG_RUN_DAYS);
        assert_eq!(expected_sequence, 1_200);
        assert_eq!(restore_rounds, 10);
        assert_eq!(final_window_count, 11);
        assert_eq!(
            final_public_events_state_hash,
            EXPECTED_FINAL_PUBLIC_EVENTS_HASH
        );
        assert_eq!(
            final_committed_state_hash.as_str(),
            Some(EXPECTED_FINAL_COMMITTED_HASH)
        );
        assert_eq!(checkpoint_section_sizes.len(), 9);
        let min_section = checkpoint_section_sizes.iter().copied().min().unwrap_or(0);
        let max_section = checkpoint_section_sizes.iter().copied().max().unwrap_or(0);
        assert_eq!(min_section, 5_098);
        assert_eq!(max_section, 5_098);
        assert_eq!(
            max_section.saturating_sub(min_section),
            0,
            "fixed-width binary publicEvents snapshot must not grow with decimal game-day width"
        );
        assert_eq!(response(&close(handle))?["status"], "CLOSED");
        println!(
            "ABI public-event lifecycle: days={} committed_records={} advances={} restores={} final_sequence={} final_window={} public_events_section_bytes={}..{} final_public_events_hash={} final_committed_hash={} elapsed_ms={}",
            LONG_RUN_DAYS,
            total_committed_records,
            advances_applied,
            restore_rounds,
            expected_sequence,
            final_window_count,
            min_section,
            max_section,
            final_public_events_state_hash,
            final_committed_state_hash.as_str().unwrap_or_default(),
            started.elapsed().as_millis()
        );
        Ok(())
    }
}
