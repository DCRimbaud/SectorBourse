//! 多 lane 市场集合推进、闭市与次日开盘的无状态 ABI111。
//!
//! 职责：严格重建全部市场状态，调用 `sxb-market` 单源集合状态机并返回每个 lane 的闭合派生标量。
//! 边界：不读取 live handle、游戏 API、存档或其他可写状态；整组转换失败时不返回部分状态。
//! 失败语义：未知字段、哈希不一致、时钟分歧、日界未满足、开盘包不匹配或版本溢出均返回稳定诊断。
//! 最近修改：2026-12-19。

use crate::live_runtime_market_lane_transition::MarketStateRequest;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use sxb_market::{
    advance_all_snapshots_to_next_tick_v1, apply_next_day_open_v1,
    close_all_snapshots_to_day_end_v1, FillStagedCommitMarketStateV1, MarketDayOpenBundleV1,
};

const SCHEMA_VERSION: u32 = 1;
#[cfg(test)]
const REQUEST_DIAGNOSTIC: &str = "SXB-MARKET-LANE-SET-REQUEST";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-MARKET-LANE-SET-CAPACITY";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-MARKET-LANE-SET-SERIALIZE";

type Diagnostic = &'static str;
type ApiResult<T> = Result<T, Diagnostic>;

#[derive(Deserialize, Serialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum RequestJson {
    AdvanceAllTick {
        markets: BTreeMap<String, MarketStateRequest>,
    },
    CloseAllDay {
        markets: BTreeMap<String, MarketStateRequest>,
    },
    ApplyNextDayOpen {
        markets: BTreeMap<String, MarketStateRequest>,
        day_id: u64,
        bundle_markets: BTreeMap<String, MarketStateRequest>,
    },
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LaneResult {
    instrument_id: String,
    snapshot_tick: u64,
    day_tick_cursor: u64,
    snapshot_state_version: u64,
    day_state_version: u64,
    tick_budget_units: i64,
    clean_mark_raw: i64,
    bid_raw: i64,
    ask_raw: i64,
    executable_price_raw: i64,
    snapshot_hash: String,
    liquidity_day_state_hash: String,
    impact_state_hash: String,
}

impl LaneResult {
    fn from_domain(state: &FillStagedCommitMarketStateV1) -> Self {
        let snapshot = state.snapshot();
        let day_state = state.day_state();
        Self {
            instrument_id: snapshot.instrument_id().to_owned(),
            snapshot_tick: snapshot.tick(),
            day_tick_cursor: day_state.tick_cursor(),
            snapshot_state_version: snapshot.state_version(),
            day_state_version: day_state.state_version(),
            tick_budget_units: snapshot.tick_budget().units(),
            clean_mark_raw: snapshot.clean_mark().raw(),
            bid_raw: snapshot.bid().raw(),
            ask_raw: snapshot.ask().raw(),
            executable_price_raw: state.executable_price().raw(),
            snapshot_hash: snapshot.snapshot_hash().to_owned(),
            liquidity_day_state_hash: day_state.liquidity_day_state_hash().to_owned(),
            impact_state_hash: state.impact_state().impact_state_hash().to_owned(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    states: Option<Vec<LaneResult>>,
    bundle_hash: Option<String>,
    diagnostic_code: Option<Diagnostic>,
}

impl Response {
    fn invalid(diagnostic_code: Diagnostic) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            states: None,
            bundle_hash: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }

    fn no_transition() -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "NO_TRANSITION",
            states: None,
            bundle_hash: None,
            diagnostic_code: None,
        }
    }

    fn transitioned(
        states: &BTreeMap<String, FillStagedCommitMarketStateV1>,
        bundle_hash: Option<&str>,
    ) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "TRANSITIONED",
            states: Some(states.values().map(LaneResult::from_domain).collect()),
            bundle_hash: bundle_hash.map(str::to_owned),
            diagnostic_code: None,
        }
    }
}

fn evaluate_typed(request: RequestJson) -> Response {
    let serialize = |value: Response| value;
    match evaluate(request) {
        Ok(response) => serialize(response),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

#[cfg(test)]
pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: RequestJson = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(REQUEST_DIAGNOSTIC)),
    };
    match evaluate(request) {
        Ok(response) => serialize(response),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

fn evaluate(request: RequestJson) -> ApiResult<Response> {
    match request {
        RequestJson::AdvanceAllTick { markets } => {
            let current = decode_markets(markets)?;
            let transitioned = advance_all_snapshots_to_next_tick_v1(&current)
                .map_err(|error| error.diagnostic_code())?;
            Ok(match transitioned {
                Some(next) => Response::transitioned(&next, None),
                None => Response::no_transition(),
            })
        }
        RequestJson::CloseAllDay { markets } => {
            let current = decode_markets(markets)?;
            let transitioned = close_all_snapshots_to_day_end_v1(&current)
                .map_err(|error| error.diagnostic_code())?;
            Ok(match transitioned {
                Some(closed) => Response::transitioned(&closed, None),
                None => Response::no_transition(),
            })
        }
        RequestJson::ApplyNextDayOpen {
            markets,
            day_id,
            bundle_markets,
        } => {
            let current = decode_markets(markets)?;
            let bundle = MarketDayOpenBundleV1::new(day_id, decode_markets(bundle_markets)?)
                .map_err(|error| error.diagnostic_code())?;
            let opened = apply_next_day_open_v1(&current, &bundle)
                .map_err(|error| error.diagnostic_code())?;
            Ok(Response::transitioned(&opened, Some(bundle.bundle_hash())))
        }
    }
}

fn decode_markets(
    raw: BTreeMap<String, MarketStateRequest>,
) -> ApiResult<BTreeMap<String, FillStagedCommitMarketStateV1>> {
    let mut decoded = BTreeMap::new();
    for (instrument_id, request) in raw {
        decoded.insert(instrument_id, request.into_domain()?);
    }
    Ok(decoded)
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"states\":null,\"bundleHash\":null,\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\"}}"
        )
    })
}

// @sxb-wire-bindings-begin live_runtime_market_lane_set_transition.rs
#[path = "wire_generated/live_runtime_market_lane_set_transition.rs"]
mod _sxb_wire_generated_live_runtime_market_lane_set_transition;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_market_lane_set_transition::*;
// @sxb-wire-bindings-end live_runtime_market_lane_set_transition.rs

#[cfg(test)]
mod tests {
    use super::{evaluate_json, RequestJson};
    use crate::live_runtime_market_lane_transition::MarketStateRequest;
    use serde_json::{json, Value};
    use std::collections::BTreeMap;
    use sxb_market::{
        FillStagedCommitMarketStateV1, ImpactState, InstrumentAvailability, InstrumentStatus,
        LiquidityDayState, LiquiditySnapshot, MarketDayOpenBundleV1,
    };
    use sxb_types::{Price, Quantity, RateBps, RatePpm};

    const HASH_A: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    const HASH_B: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
    const HASH_C: &str = "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc";
    const HASH_D: &str = "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd";
    const HASH_F: &str = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    fn state(
        instrument_id: &str,
        day_id: u64,
        tick: u64,
        tick_cursor: u64,
    ) -> FillStagedCommitMarketStateV1 {
        let impact = ImpactState::new(
            1,
            1,
            instrument_id.to_owned(),
            RateBps::from_minor_units(0).expect("rate"),
            RateBps::from_minor_units(800 * 10_000).expect("rate"),
            RateBps::from_minor_units(0).expect("rate"),
            RateBps::from_minor_units(800 * 10_000).expect("rate"),
            None,
            None,
            0,
            0,
            "fixedpoint-v1".to_owned(),
            1,
        )
        .expect("impact");
        let budgets = vec![Quantity::from_units(100).expect("quantity"); 4];
        let cumulative = vec![
            Quantity::from_units(100).expect("quantity"),
            Quantity::from_units(200).expect("quantity"),
            Quantity::from_units(300).expect("quantity"),
            Quantity::from_units(400).expect("quantity"),
        ];
        let day = LiquidityDayState::new(
            1,
            1,
            instrument_id.to_owned(),
            day_id,
            "0000000001".to_owned(),
            1,
            HASH_A.to_owned(),
            "participant-open".to_owned(),
            HASH_B.to_owned(),
            Quantity::from_units(400).expect("quantity"),
            4,
            1,
            HASH_C.to_owned(),
            cumulative,
            budgets,
            HASH_D.to_owned(),
            RatePpm::from_unit_interval(1_000_000).expect("ppm"),
            Quantity::from_units(400).expect("quantity"),
            Quantity::from_units(0).expect("quantity"),
            vec![Quantity::from_units(0).expect("quantity"); 4],
            tick_cursor,
            0,
            1,
        )
        .expect("day");
        let tick_budget = day.tick_budget()[usize::try_from(tick).expect("index")];
        let snapshot = LiquiditySnapshot::new(
            1,
            1,
            instrument_id.to_owned(),
            tick,
            day_id,
            "0000000001".to_owned(),
            Price::from_raw(100_000).expect("price"),
            Price::from_raw(99_500).expect("price"),
            Price::from_raw(100_500).expect("price"),
            RateBps::from_minor_units(100 * 10_000).expect("rate"),
            RateBps::from_minor_units(100 * 10_000).expect("rate"),
            Quantity::from_units(1).expect("quantity"),
            Quantity::from_units(400).expect("quantity"),
            tick_budget,
            Quantity::from_units(400).expect("quantity"),
            Quantity::from_units(0).expect("quantity"),
            RateBps::from_minor_units(0).expect("rate"),
            RateBps::from_minor_units(800 * 10_000).expect("rate"),
            RateBps::from_minor_units(800 * 10_000).expect("rate"),
            RateBps::from_minor_units(0).expect("rate"),
            RateBps::from_minor_units(800 * 10_000).expect("rate"),
            1,
            impact.impact_state_hash().to_owned(),
            1,
            HASH_A.to_owned(),
            HASH_F.to_owned(),
            "participant-open".to_owned(),
            HASH_B.to_owned(),
            "participant-liquidity".to_owned(),
            HASH_C.to_owned(),
            1,
        )
        .expect("snapshot");
        FillStagedCommitMarketStateV1::with_execution(
            snapshot,
            day,
            impact,
            InstrumentStatus::Active,
            InstrumentAvailability::Tradable,
            Price::from_raw(100_500).expect("price"),
        )
        .expect("state")
    }

    fn market_requests(
        markets: &BTreeMap<String, FillStagedCommitMarketStateV1>,
    ) -> BTreeMap<String, MarketStateRequest> {
        markets
            .iter()
            .map(|(instrument_id, state)| {
                (
                    instrument_id.clone(),
                    MarketStateRequest::from_domain(state),
                )
            })
            .collect()
    }

    fn request(request: &RequestJson) -> String {
        serde_json::to_string(request).expect("request")
    }

    fn two_lanes(
        day_id: u64,
        tick: u64,
        cursor: u64,
    ) -> BTreeMap<String, FillStagedCommitMarketStateV1> {
        BTreeMap::from([
            (
                "equity:a".to_owned(),
                state("equity:a", day_id, tick, cursor),
            ),
            (
                "equity:b".to_owned(),
                state("equity:b", day_id, tick, cursor),
            ),
        ])
    }

    #[test]
    fn advances_closes_and_opens_a_synchronized_lane_set() {
        let current = two_lanes(7, 0, 0);
        let advanced = parse(&evaluate_json(&request(&RequestJson::AdvanceAllTick {
            markets: market_requests(&current),
        })));
        assert_eq!(advanced["status"], "TRANSITIONED");
        assert_eq!(advanced["bundleHash"], Value::Null);
        let states = advanced["states"].as_array().expect("states");
        assert_eq!(states.len(), 2);
        assert_eq!(states[0]["instrumentId"], "equity:a");
        assert_eq!(states[0]["snapshotTick"], 1);
        assert_eq!(states[0]["dayTickCursor"], 1);
        assert_eq!(states[0]["snapshotHash"].as_str().expect("hash").len(), 64);
        assert_eq!(states[1]["instrumentId"], "equity:b");

        let last_tick = two_lanes(7, 3, 3);
        let no_advance = parse(&evaluate_json(&request(&RequestJson::AdvanceAllTick {
            markets: market_requests(&last_tick),
        })));
        assert_eq!(no_advance["status"], "NO_TRANSITION");
        assert_eq!(no_advance["states"], Value::Null);

        let closed = parse(&evaluate_json(&request(&RequestJson::CloseAllDay {
            markets: market_requests(&last_tick),
        })));
        assert_eq!(closed["status"], "TRANSITIONED");
        assert_eq!(closed["states"][0]["snapshotTick"], 3);
        assert_eq!(closed["states"][0]["dayTickCursor"], 4);

        let already_closed = two_lanes(7, 3, 4);
        let no_close = parse(&evaluate_json(&request(&RequestJson::CloseAllDay {
            markets: market_requests(&already_closed),
        })));
        assert_eq!(no_close["status"], "NO_TRANSITION");

        let bundle_markets = two_lanes(8, 0, 0);
        let expected_bundle =
            MarketDayOpenBundleV1::new(8, bundle_markets.clone()).expect("bundle");
        let opened = parse(&evaluate_json(&request(&RequestJson::ApplyNextDayOpen {
            markets: market_requests(&already_closed),
            day_id: 8,
            bundle_markets: market_requests(&bundle_markets),
        })));
        assert_eq!(opened["status"], "TRANSITIONED");
        assert_eq!(opened["bundleHash"], expected_bundle.bundle_hash());
        assert_eq!(opened["states"][0]["snapshotTick"], 0);
        assert_eq!(opened["states"][0]["dayTickCursor"], 0);
        assert_eq!(opened["states"][1]["instrumentId"], "equity:b");
    }

    #[test]
    fn rejects_unknown_fields_diverged_clocks_and_bad_open_bundles() {
        let current = two_lanes(7, 0, 0);
        let mut request_value: Value =
            serde_json::from_str(&request(&RequestJson::AdvanceAllTick {
                markets: market_requests(&current),
            }))
            .expect("request");
        request_value["extra"] = Value::Bool(true);
        let rejected = parse(&evaluate_json(&request_value.to_string()));
        assert_eq!(rejected["status"], "INVALID_INPUT");
        assert_eq!(rejected["diagnosticCode"], "SXB-MARKET-LANE-SET-REQUEST");

        let mut diverged = two_lanes(7, 0, 0);
        diverged.insert("equity:b".to_owned(), state("equity:b", 6, 0, 0));
        let clock_rejected = parse(&evaluate_json(&request(&RequestJson::AdvanceAllTick {
            markets: market_requests(&diverged),
        })));
        assert_eq!(clock_rejected["status"], "INVALID_INPUT");
        assert_eq!(clock_rejected["diagnosticCode"], "SXB-MARKET-LANE-CLOCK");

        let mut bad_hash: Value = serde_json::from_str(&request(&RequestJson::AdvanceAllTick {
            markets: market_requests(&current),
        }))
        .expect("request");
        bad_hash["markets"]["equity:a"]["snapshot"]["snapshotHash"] =
            Value::String(HASH_D.to_owned());
        let hash_rejected = parse(&evaluate_json(&bad_hash.to_string()));
        assert_eq!(hash_rejected["status"], "INVALID_INPUT");
        assert_eq!(hash_rejected["diagnosticCode"], "SXB-MARKET-LANE-INPUT");

        let wrong_open = parse(&evaluate_json(&request(&RequestJson::ApplyNextDayOpen {
            markets: market_requests(&two_lanes(7, 3, 4)),
            day_id: 9,
            bundle_markets: market_requests(&two_lanes(8, 0, 0)),
        })));
        assert_eq!(wrong_open["status"], "INVALID_INPUT");
        assert_eq!(wrong_open["diagnosticCode"], "SXB-MARKET-LANE-DAY-OPEN");
        assert_eq!(json!(wrong_open["states"]), Value::Null);
    }
}
