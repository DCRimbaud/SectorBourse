//! committed host view 的 ABI115 实现。
//!
//! 职责：在单个 handle owner 调用内，从同一 committed observation 返回市场报价、日/tick、
//! 账户、订单、风险和可选 side domain 状态。
//!
//! 边界：严格区分 `AVAILABLE/EMPTY/STALE/UNAVAILABLE/UNBOUND`；未绑定 side domain 不以空成功
//! 代替。读取不推进 sequence，不访问 Java runtime、游戏 API 或文件。
//!
//! 最近修改：2026-12-21

use super::account_snapshot::{AccountSnapshotResult as AccountViewResult, LifecycleMarketRequest};
use super::attach_observation;
use super::order_snapshot::OrderSnapshotResult as OrderViewResult;
use super::risk::RiskReadResult;
use super::{fence, run_handle, HandleEntry, LiveFailure, Observation};
#[cfg(test)]
use super::{guarded, parse_request, LiveHandleResponse};
use serde::{Deserialize, Serialize};
use sxb_corporate::{encode_dividend_runtime_snapshot_binary, InstrumentLifecycle};
use sxb_funds::encode_fund_runtime_snapshot_binary;
use sxb_market::LiquiditySnapshot;
use sxb_products::{encode_commodity_quotes_binary, encode_product_catalog_binary};
use sxb_settlement::{
    encode_termination_event_snapshot_binary, encode_termination_store_snapshot_binary,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct HostViewRequest {
    schema_version: u32,
    account_id: String,
    #[serde(default)]
    expected_generation: Option<String>,
    #[serde(default)]
    expected_sequence: Option<u64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostObservationView {
    sequence: u64,
    generation: String,
    day_id: u64,
    tick: u64,
    ledger_tick: u64,
    state_hash: String,
    runtime_state_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostViewResultModel {
    pub(super) schema_version: u32,
    pub(super) observation: HostObservationView,
    pub(super) market: HostObservationMarketView,
    pub(super) account: AccountViewResult,
    pub(super) orders: OrderViewResult,
    pub(super) risk: HostObservationRiskView,
    pub(super) side_domains: HostObservationSideDomainsView,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostObservationMarketView {
    pub(super) primary_instrument_id: Option<String>,
    pub(super) day_id: u64,
    pub(super) tick: u64,
    pub(super) ledger_tick: u64,
    pub(super) quotes: Vec<HostQuoteView>,
    pub(super) tick_consumed: std::collections::BTreeMap<String, u64>,
    pub(super) day_consumed: std::collections::BTreeMap<String, u64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostObservationRiskView {
    pub(super) available: bool,
    pub(super) view: RiskReadResult,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostObservationSideDomainsView {
    pub(super) product_catalog: SideDomainView,
    pub(super) product_quotes: SideDomainView,
    pub(super) fund_runtime: SideDomainView,
    pub(super) dividend_runtime: SideDomainView,
    pub(super) campaign_start_configuration: SideDomainView,
    pub(super) company_lifecycle: SideDomainView,
    pub(super) company_day: SideDomainView,
    pub(super) industry_disruption: SideDomainView,
    pub(super) termination_events: SideDomainView,
    pub(super) termination_store: SideDomainView,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostQuoteView {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    tick: u64,
    day_id: u64,
    generation_id: String,
    clean_mark_raw: i64,
    bid_raw: i64,
    ask_raw: i64,
    spread_bps: i64,
    effective_spread_bps: i64,
    lot_size_units: i64,
    base_volume_at_open_units: i64,
    tick_budget_units: i64,
    daily_player_budget_units: i64,
    daily_player_consumed_units: i64,
    permanent_impact: i64,
    temporary_impact_cap_bps: i64,
    permanent_impact_cap_bps: i64,
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    impact_state_version: u64,
    impact_state_hash: String,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    market_base_snapshot_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    participant_liquidity_input_id: String,
    participant_liquidity_input_hash: String,
    state_version: u64,
    snapshot_hash: String,
}

impl From<&LiquiditySnapshot> for HostQuoteView {
    fn from(value: &LiquiditySnapshot) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            instrument_id: value.instrument_id().to_owned(),
            tick: value.tick(),
            day_id: value.day_id(),
            generation_id: value.generation_id().to_owned(),
            clean_mark_raw: value.clean_mark().raw(),
            bid_raw: value.bid().raw(),
            ask_raw: value.ask().raw(),
            spread_bps: value.spread_bps().minor_units(),
            effective_spread_bps: value.effective_spread_bps().minor_units(),
            lot_size_units: value.lot_size_units().units(),
            base_volume_at_open_units: value.base_volume_at_open().units(),
            tick_budget_units: value.tick_budget().units(),
            daily_player_budget_units: value.daily_player_budget().units(),
            daily_player_consumed_units: value.daily_player_consumed().units(),
            permanent_impact: value.permanent_impact().minor_units(),
            temporary_impact_cap_bps: value.temporary_impact_cap_bps().minor_units(),
            permanent_impact_cap_bps: value.permanent_impact_cap_bps().minor_units(),
            inventory_pressure_bps: value.inventory_pressure_bps().minor_units(),
            inventory_pressure_cap_bps: value.inventory_pressure_cap_bps().minor_units(),
            impact_state_version: value.impact_state_version(),
            impact_state_hash: value.impact_state_hash().to_owned(),
            liquidity_policy_version: value.liquidity_policy_version(),
            liquidity_policy_hash: value.liquidity_policy_hash().to_owned(),
            market_base_snapshot_hash: value.market_base_snapshot_hash().to_owned(),
            participant_open_input_id: value.participant_open_input_id().to_owned(),
            participant_open_input_hash: value.participant_open_input_hash().to_owned(),
            participant_liquidity_input_id: value.participant_liquidity_input_id().to_owned(),
            participant_liquidity_input_hash: value.participant_liquidity_input_hash().to_owned(),
            state_version: value.state_version(),
            snapshot_hash: value.snapshot_hash().to_owned(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct SideDomainView {
    pub(super) status: &'static str,
    pub(super) state_hash: Option<String>,
    pub(super) snapshot_binary: Option<Vec<u8>>,
    pub(super) item_count: Option<usize>,
    pub(super) reason_code: Option<&'static str>,
}

impl SideDomainView {
    fn unbound(reason_code: &'static str) -> Self {
        Self {
            status: "UNBOUND",
            state_hash: None,
            snapshot_binary: None,
            item_count: None,
            reason_code: Some(reason_code),
        }
    }

    fn unavailable(
        state_hash: Option<String>,
        reason_code: &'static str,
        item_count: Option<usize>,
    ) -> Self {
        Self {
            status: "UNAVAILABLE",
            state_hash,
            snapshot_binary: None,
            item_count,
            reason_code: Some(reason_code),
        }
    }

    fn bound(
        status: &'static str,
        state_hash: String,
        snapshot_binary: Vec<u8>,
        item_count: usize,
        reason_code: Option<&'static str>,
    ) -> Self {
        Self {
            status,
            state_hash: Some(state_hash),
            snapshot_binary: Some(snapshot_binary),
            item_count: Some(item_count),
            reason_code,
        }
    }
}

#[cfg(test)]
pub(super) fn committed_host_view(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: HostViewRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            if request.schema_version != SCHEMA_VERSION {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-HOST-VIEW-REQUEST",
                    observation,
                )
                .diagnostic_with("schemaVersion must be 1"));
            }
            if request.expected_generation.is_some() != request.expected_sequence.is_some() {
                return Err(
                    LiveFailure::with_observation("SXB-LIVE-HOST-VIEW-FENCE", observation)
                        .diagnostic_with("expectedGeneration and expectedSequence must be paired"),
                );
            }
            if let (Some(generation), Some(sequence)) = (
                request.expected_generation.as_deref(),
                request.expected_sequence,
            ) {
                fence(entry, generation, sequence, &observation)?;
            }
            if !entry
                .committed
                .runtime
                .account_ids()
                .contains(&request.account_id)
            {
                return Err(LiveFailure::with_observation(
                    "SXB-LIVE-ACCOUNT-UNKNOWN",
                    observation,
                ));
            }
            let result = build_result(entry, &request, &observation)?;
            let value = serde_json::to_value(result).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-SERIALIZE", observation.clone())
                    .diagnostic_with(error.to_string())
            })?;
            Ok((observation, value))
        }) {
            Ok((observation, result)) => LiveHandleResponse::success(
                "COMMITTED_HOST_VIEW",
                handle_id,
                observation,
                Some(result),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

fn op_115_read_committed_host_view_live_typed(
    handle_id: u64,
    request: HostViewRequest,
) -> Result<(Observation, &'static str, HostViewResultModel), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        if request.schema_version != SCHEMA_VERSION {
            return Err(
                LiveFailure::with_observation("SXB-LIVE-HOST-VIEW-REQUEST", observation)
                    .diagnostic_with("schemaVersion must be 1"),
            );
        }
        if request.expected_generation.is_some() != request.expected_sequence.is_some() {
            return Err(
                LiveFailure::with_observation("SXB-LIVE-HOST-VIEW-FENCE", observation)
                    .diagnostic_with("expectedGeneration and expectedSequence must be paired"),
            );
        }
        if let (Some(generation), Some(sequence)) = (
            request.expected_generation.as_deref(),
            request.expected_sequence,
        ) {
            fence(entry, generation, sequence, &observation)?;
        }
        if !entry
            .committed
            .runtime
            .account_ids()
            .contains(&request.account_id)
        {
            return Err(LiveFailure::with_observation(
                "SXB-LIVE-ACCOUNT-UNKNOWN",
                observation,
            ));
        }
        let result = build_result(entry, &request, &observation)?;
        Ok((observation, "COMMITTED_HOST_VIEW", result))
    })
}

fn build_result(
    entry: &HandleEntry,
    request: &HostViewRequest,
    observation: &Observation,
) -> Result<HostViewResultModel, LiveFailure> {
    let runtime = &entry.committed.runtime;
    let market = entry.committed.market.view();
    let runtime_snapshot = runtime
        .capture_snapshot()
        .map_err(|error| runtime_failure(error, observation))?;
    let committed_hash = entry
        .committed
        .state_hash_for_runtime_hash(runtime_snapshot.state_hash())
        .map_err(|failure| attach_observation(failure, observation))?;
    if committed_hash != observation.state_hash {
        return Err(LiveFailure::with_observation(
            "SXB-LIVE-HOST-VIEW-OBSERVATION",
            observation.clone(),
        )
        .diagnostic_with("committed state hash does not match observation"));
    }
    let mut quotes = Vec::with_capacity(market.instrument_count());
    for (_, quote) in market.quotes() {
        let recomputed = quote
            .recompute_hash()
            .map_err(|error| market_failure(error, observation))?;
        if recomputed != quote.snapshot_hash() {
            return Err(
                LiveFailure::with_observation("SXB-LIVE-MARKET", observation.clone())
                    .diagnostic_with("market quote hash does not re-derive"),
            );
        }
        quotes.push(HostQuoteView::from(quote));
    }
    let CompanyDomainViews {
        company_lifecycle,
        company_day,
        industry_disruption,
        lifecycle_markets,
    } = company_domain_views(entry, market, observation)?;
    let account = super::account_snapshot::committed_account_result(
        runtime,
        market,
        &request.account_id,
        lifecycle_markets,
        observation,
    )?;
    let orders = super::order_snapshot::committed_order_result(
        runtime,
        market,
        &request.account_id,
        observation,
    )?;
    let (risk_available, risk) =
        super::risk::committed_risk_result(runtime, market, &request.account_id, observation)?;
    let product_catalog = product_catalog_view(entry);
    let product_quotes = product_quotes_view(entry, market);
    let fund_runtime = fund_runtime_view(entry, market);
    let dividend_runtime = dividend_runtime_view(entry, market);
    let campaign_start_configuration = match entry.committed.campaign_start_configuration.as_ref() {
        Some(configuration) => match configuration.encode_binary() {
            Ok(snapshot_binary) => SideDomainView::bound(
                "AVAILABLE",
                configuration.state_hash().to_owned(),
                snapshot_binary,
                1,
                None,
            ),
            Err(_) => SideDomainView::unavailable(
                Some(configuration.state_hash().to_owned()),
                "SIDE_DOMAIN_SNAPSHOT_UNAVAILABLE",
                Some(1),
            ),
        },
        None => SideDomainView::unbound("OPTIONAL_SIDE_DOMAIN_NOT_BOUND"),
    };
    let termination_events = termination_events_view(entry);
    let termination_store = termination_store_view(entry);
    let tick_consumed = market
        .quotes()
        .map(|(instrument_id, _)| {
            market
                .tick_consumed(instrument_id)
                .map(|value| (instrument_id.to_owned(), value))
                .map_err(|error| runtime_failure(error, observation))
        })
        .collect::<Result<std::collections::BTreeMap<_, _>, _>>()?;
    let day_consumed = market
        .quotes()
        .map(|(instrument_id, _)| {
            market
                .day_consumed(instrument_id)
                .map(|value| (instrument_id.to_owned(), value))
                .map_err(|error| runtime_failure(error, observation))
        })
        .collect::<Result<std::collections::BTreeMap<_, _>, _>>()?;
    Ok(HostViewResultModel {
        schema_version: SCHEMA_VERSION,
        observation: HostObservationView {
            sequence: observation.sequence,
            generation: observation.generation.clone(),
            day_id: observation.day_id,
            tick: observation.tick,
            ledger_tick: observation.ledger_tick,
            state_hash: observation.state_hash.clone(),
            runtime_state_hash: runtime_snapshot.state_hash().to_owned(),
        },
        market: HostObservationMarketView {
            primary_instrument_id: entry.committed.primary_instrument_id.clone(),
            day_id: observation.day_id,
            tick: observation.tick,
            ledger_tick: observation.ledger_tick,
            quotes,
            tick_consumed,
            day_consumed,
        },
        account,
        orders,
        risk: HostObservationRiskView {
            available: risk_available,
            view: risk,
        },
        side_domains: HostObservationSideDomainsView {
            product_catalog,
            product_quotes,
            fund_runtime,
            dividend_runtime,
            campaign_start_configuration,
            company_lifecycle,
            company_day,
            industry_disruption,
            termination_events,
            termination_store,
        },
    })
}

pub(super) struct CompanyDomainViews {
    pub(super) company_lifecycle: SideDomainView,
    pub(super) company_day: SideDomainView,
    pub(super) industry_disruption: SideDomainView,
    pub(super) lifecycle_markets: Vec<LifecycleMarketRequest>,
}

/// 公司侧域在单个已提交观察点的只读可用性状态，不携带或编码历史快照正文。
pub(super) struct CompanyDomainStatuses {
    pub(super) company_lifecycle: &'static str,
    pub(super) company_day: &'static str,
    pub(super) industry_disruption: &'static str,
    pub(super) lifecycle_markets: Vec<LifecycleMarketRequest>,
}

pub(super) fn company_domain_statuses(
    entry: &HandleEntry,
    market: sxb_application::LiveMarketViewV1<'_>,
    observation: &Observation,
) -> CompanyDomainStatuses {
    let Some(shared) = entry.committed.company_day.as_deref() else {
        return CompanyDomainStatuses {
            company_lifecycle: "UNBOUND",
            company_day: "UNBOUND",
            industry_disruption: "UNBOUND",
            lifecycle_markets: Vec::new(),
        };
    };
    let lifecycle = shared.domain.lifecycle();
    let shutdown_baseline = shared.domain.shutdown_baseline();
    let required_company_day = if market.clock().is_closed() {
        observation.day_id
    } else {
        observation.day_id.saturating_sub(1)
    };
    let lifecycle_status = if lifecycle.has_no_history() {
        "EMPTY"
    } else if company_lifecycle_engine_is_stale(lifecycle, required_company_day) {
        "STALE"
    } else {
        "AVAILABLE"
    };
    let company_day_status = if lifecycle.has_no_history() && shutdown_baseline.is_empty() {
        "EMPTY"
    } else if company_lifecycle_engine_is_stale(lifecycle, required_company_day)
        || shutdown_baseline_is_stale(shutdown_baseline, required_company_day)
    {
        "STALE"
    } else {
        "AVAILABLE"
    };
    let baseline_status = if shutdown_baseline.is_empty() {
        "EMPTY"
    } else if shutdown_baseline_is_stale(shutdown_baseline, required_company_day) {
        "STALE"
    } else {
        "AVAILABLE"
    };
    let mut lifecycle_markets = Vec::new();
    for state in lifecycle.state_values() {
        let instrument_id = company_instrument_id(state.identity().company_id());
        if !market.contains_instrument(&instrument_id) {
            continue;
        }
        let instrument_lifecycle = state.instrument_lifecycle();
        lifecycle_markets.push(LifecycleMarketRequest {
            instrument_id,
            market_status: instrument_lifecycle_name(instrument_lifecycle).to_owned(),
            market_availability: if state.listed()
                && instrument_lifecycle == InstrumentLifecycle::Active
            {
                "TRADABLE".to_owned()
            } else {
                "HALTED".to_owned()
            },
            company_present: true,
            company_lifecycle: Some(instrument_lifecycle_name(instrument_lifecycle).to_owned()),
            company_listed: Some(state.listed()),
        });
    }
    CompanyDomainStatuses {
        company_lifecycle: lifecycle_status,
        company_day: company_day_status,
        industry_disruption: baseline_status,
        lifecycle_markets,
    }
}

pub(super) fn company_domain_views(
    entry: &HandleEntry,
    market: sxb_application::LiveMarketViewV1<'_>,
    observation: &Observation,
) -> Result<CompanyDomainViews, LiveFailure> {
    let Some(shared) = entry.committed.company_day.as_deref() else {
        return Ok(CompanyDomainViews {
            company_lifecycle: SideDomainView::unbound("OPTIONAL_SIDE_DOMAIN_NOT_BOUND"),
            company_day: SideDomainView::unbound("OPTIONAL_SIDE_DOMAIN_NOT_BOUND"),
            industry_disruption: SideDomainView::unbound("OPTIONAL_SIDE_DOMAIN_NOT_BOUND"),
            lifecycle_markets: Vec::new(),
        });
    };
    let day_snapshot = shared.snapshot().map_err(|error| {
        LiveFailure::diagnostic(
            "SXB-LIVE-COMPANY-DAY",
            format!("company day snapshot: {error}"),
        )
    })?;
    let lifecycle = day_snapshot.lifecycle();
    let shutdown_baseline = day_snapshot.shutdown_baseline();
    let lifecycle_item_count = lifecycle.states().len();
    // 公司日只在市场日关闭时结算；开放中的新一日允许最近有效观察停留在上一关闭日。
    let required_company_day = if market.clock().is_closed() {
        observation.day_id
    } else {
        observation.day_id.saturating_sub(1)
    };
    let lifecycle_status = if lifecycle.states().is_empty()
        && lifecycle.events().is_empty()
        && lifecycle.batches().is_empty()
    {
        "EMPTY"
    } else if company_lifecycle_is_stale(lifecycle, required_company_day) {
        "STALE"
    } else {
        "AVAILABLE"
    };
    let lifecycle_reason = (lifecycle_status == "STALE").then_some("SIDE_DOMAIN_OBSERVATION_STALE");
    let company_day_status = if lifecycle_item_count == 0
        && lifecycle.events().is_empty()
        && lifecycle.batches().is_empty()
        && shutdown_baseline.is_empty()
    {
        "EMPTY"
    } else if company_lifecycle_is_stale(lifecycle, required_company_day)
        || shutdown_baseline_is_stale(shutdown_baseline, required_company_day)
    {
        "STALE"
    } else {
        "AVAILABLE"
    };
    let company_day_reason =
        (company_day_status == "STALE").then_some("SIDE_DOMAIN_OBSERVATION_STALE");
    let baseline_status = if shutdown_baseline.is_empty() {
        "EMPTY"
    } else if shutdown_baseline_is_stale(shutdown_baseline, required_company_day) {
        "STALE"
    } else {
        "AVAILABLE"
    };
    let baseline_reason = (baseline_status == "STALE").then_some("SIDE_DOMAIN_OBSERVATION_STALE");
    let mut lifecycle_markets = Vec::new();
    for state in lifecycle.states() {
        let instrument_id = company_instrument_id(state.identity().company_id());
        if !market.contains_instrument(&instrument_id) {
            continue;
        }
        let lifecycle = state.instrument_lifecycle();
        lifecycle_markets.push(LifecycleMarketRequest {
            instrument_id,
            market_status: instrument_lifecycle_name(lifecycle).to_owned(),
            market_availability: if state.listed() && lifecycle == InstrumentLifecycle::Active {
                "TRADABLE".to_owned()
            } else {
                "HALTED".to_owned()
            },
            company_present: true,
            company_lifecycle: Some(instrument_lifecycle_name(lifecycle).to_owned()),
            company_listed: Some(state.listed()),
        });
    }
    let company_lifecycle = match shared.encoded_lifecycle_bytes() {
        Ok(encoded) => SideDomainView::bound(
            lifecycle_status,
            lifecycle.state_hash().to_owned(),
            encoded.to_vec(),
            lifecycle_item_count,
            lifecycle_reason,
        ),
        Err(_) => SideDomainView::unavailable(
            Some(lifecycle.state_hash().to_owned()),
            "SIDE_DOMAIN_SNAPSHOT_UNAVAILABLE",
            Some(lifecycle_item_count),
        ),
    };
    let company_day = match shared.encoded_day_bytes() {
        Ok(encoded) => SideDomainView::bound(
            company_day_status,
            day_snapshot.state_hash().to_owned(),
            encoded.to_vec(),
            lifecycle_item_count.saturating_add(shutdown_baseline.facilities().len()),
            company_day_reason,
        ),
        Err(_) => SideDomainView::unavailable(
            Some(day_snapshot.state_hash().to_owned()),
            "SIDE_DOMAIN_SNAPSHOT_UNAVAILABLE",
            Some(lifecycle_item_count.saturating_add(shutdown_baseline.facilities().len())),
        ),
    };
    let industry_disruption = match shared.encoded_industry_disruption_bytes() {
        Ok(encoded) => SideDomainView::bound(
            baseline_status,
            shutdown_baseline.state_hash().to_owned(),
            encoded.to_vec(),
            shutdown_baseline.facilities().len(),
            baseline_reason,
        ),
        Err(_) => SideDomainView::unavailable(
            Some(shutdown_baseline.state_hash().to_owned()),
            "SIDE_DOMAIN_SNAPSHOT_UNAVAILABLE",
            Some(shutdown_baseline.facilities().len()),
        ),
    };
    Ok(CompanyDomainViews {
        company_lifecycle,
        company_day,
        industry_disruption,
        lifecycle_markets,
    })
}

fn shutdown_baseline_is_stale(
    snapshot: &sxb_corporate::IndustryDisruptionLedgerSnapshotV1,
    required_day: u64,
) -> bool {
    let Ok(required_day) = i64::try_from(required_day) else {
        return true;
    };
    !snapshot.is_empty() && snapshot.last_game_day() < required_day
}

fn company_lifecycle_is_stale(
    snapshot: &sxb_corporate::CompanyLifecycleSnapshotV1,
    required_day: u64,
) -> bool {
    let Ok(required_day) = i64::try_from(required_day) else {
        return true;
    };
    let mut saw_observation = false;
    let mut latest = i64::MIN;
    for state in snapshot.states() {
        let last = state.last_valid_observation_game_day();
        if last >= 0 {
            saw_observation = true;
            latest = latest.max(last);
        }
    }
    saw_observation && latest < required_day
}

fn company_lifecycle_engine_is_stale(
    lifecycle: &sxb_corporate::CompanyLifecycleEngineV1,
    required_day: u64,
) -> bool {
    let Ok(required_day) = i64::try_from(required_day) else {
        return true;
    };
    let mut saw_observation = false;
    let mut latest = i64::MIN;
    for state in lifecycle.state_values() {
        let last = state.last_valid_observation_game_day();
        if last >= 0 {
            saw_observation = true;
            latest = latest.max(last);
        }
    }
    saw_observation && latest < required_day
}

fn product_catalog_view(entry: &HandleEntry) -> SideDomainView {
    let Some(shared) = entry.committed.product_catalog.as_deref() else {
        return SideDomainView::unbound("OPTIONAL_SIDE_DOMAIN_NOT_BOUND");
    };
    let encoded = match encode_product_catalog_binary(shared.snapshot.catalog()) {
        Ok(encoded) => encoded,
        Err(_) => {
            return SideDomainView::unavailable(
                Some(shared.snapshot.state_hash().to_owned()),
                "SIDE_DOMAIN_SNAPSHOT_UNAVAILABLE",
                None,
            );
        }
    };
    let item_count = shared
        .snapshot
        .catalog()
        .registry()
        .records()
        .len()
        .saturating_add(shared.snapshot.catalog().indices().len());
    SideDomainView::bound(
        if item_count == 0 {
            "EMPTY"
        } else {
            "AVAILABLE"
        },
        shared.snapshot.state_hash().to_owned(),
        encoded,
        item_count,
        None,
    )
}

fn product_quotes_view(
    entry: &HandleEntry,
    market: sxb_application::LiveMarketViewV1<'_>,
) -> SideDomainView {
    let Some(shared) = entry.committed.product_quotes.as_deref() else {
        return SideDomainView::unbound("OPTIONAL_SIDE_DOMAIN_NOT_BOUND");
    };
    let encoded = match encode_commodity_quotes_binary(&shared.snapshot) {
        Ok(encoded) => encoded,
        Err(_) => {
            return SideDomainView::unavailable(
                Some(shared.snapshot.registry().state_hash().to_owned()),
                "SIDE_DOMAIN_SNAPSHOT_UNAVAILABLE",
                None,
            );
        }
    };
    let item_count = shared.snapshot.registry().series().len();
    if item_count == 0 {
        return SideDomainView::bound(
            "EMPTY",
            shared.snapshot.registry().state_hash().to_owned(),
            encoded,
            0,
            None,
        );
    }
    let latest_day = shared
        .snapshot
        .registry()
        .series()
        .values()
        .map(|series| series.latest().game_day())
        .max();
    let stale = latest_day.is_some_and(|day| day < market.day_id());
    SideDomainView::bound(
        if stale { "STALE" } else { "AVAILABLE" },
        shared.snapshot.registry().state_hash().to_owned(),
        encoded,
        item_count,
        stale.then_some("SIDE_DOMAIN_OBSERVATION_STALE"),
    )
}

fn fund_runtime_view(
    entry: &HandleEntry,
    market: sxb_application::LiveMarketViewV1<'_>,
) -> SideDomainView {
    let Some(shared) = entry.committed.fund_runtime.as_deref() else {
        return SideDomainView::unbound("OPTIONAL_SIDE_DOMAIN_NOT_BOUND");
    };
    let encoded = match encode_fund_runtime_snapshot_binary(&shared.owner) {
        Ok(encoded) => encoded,
        Err(_) => {
            return SideDomainView::unavailable(
                Some(shared.owner.state_hash().to_owned()),
                "SIDE_DOMAIN_SNAPSHOT_UNAVAILABLE",
                None,
            );
        }
    };
    let item_count = shared
        .owner
        .book()
        .definitions()
        .len()
        .saturating_add(shared.owner.book().orders().len());
    let stale = shared
        .owner
        .service_day()
        .is_some_and(|day| day < market.day_id())
        || shared.owner.service_tick().is_some_and(|tick| {
            tick < 0 || u64::try_from(tick).is_ok_and(|tick| tick < market.ledger_tick())
        });
    let status = if item_count == 0 {
        "EMPTY"
    } else if stale {
        "STALE"
    } else {
        "AVAILABLE"
    };
    SideDomainView::bound(
        status,
        shared.owner.state_hash().to_owned(),
        encoded,
        item_count,
        (status == "STALE").then_some("SIDE_DOMAIN_OBSERVATION_STALE"),
    )
}

fn dividend_runtime_view(
    entry: &HandleEntry,
    market: sxb_application::LiveMarketViewV1<'_>,
) -> SideDomainView {
    let Some(shared) = entry.committed.dividend_runtime.as_deref() else {
        return SideDomainView::unbound("OPTIONAL_SIDE_DOMAIN_NOT_BOUND");
    };
    let encoded = match encode_dividend_runtime_snapshot_binary(&shared.owner) {
        Ok(encoded) => encoded,
        Err(_) => {
            return SideDomainView::unavailable(
                Some(shared.owner.state_hash().to_owned()),
                "SIDE_DOMAIN_SNAPSHOT_UNAVAILABLE",
                None,
            );
        }
    };
    let item_count = shared
        .owner
        .registry()
        .actions()
        .len()
        .saturating_add(shared.owner.registry().claims().len())
        .saturating_add(shared.owner.payment_receipts().len())
        .saturating_add(shared.owner.domain_claims().len());
    let stale = shared
        .owner
        .service_day()
        .is_some_and(|day| day < market.day_id());
    let status = if item_count == 0 {
        "EMPTY"
    } else if stale {
        "STALE"
    } else {
        "AVAILABLE"
    };
    SideDomainView::bound(
        status,
        shared.owner.state_hash().to_owned(),
        encoded,
        item_count,
        (status == "STALE").then_some("SIDE_DOMAIN_OBSERVATION_STALE"),
    )
}

fn termination_events_view(entry: &HandleEntry) -> SideDomainView {
    let Some(shared) = entry.committed.termination_events.as_deref() else {
        return SideDomainView::unbound("OPTIONAL_SIDE_DOMAIN_NOT_BOUND");
    };
    let encoded = match encode_termination_event_snapshot_binary(&shared.snapshot) {
        Ok(encoded) => encoded,
        Err(_) => {
            return SideDomainView::unavailable(
                Some(shared.snapshot.state_hash().to_owned()),
                "SIDE_DOMAIN_SNAPSHOT_UNAVAILABLE",
                Some(shared.snapshot.events().len()),
            );
        }
    };
    let item_count = shared.snapshot.events().len();
    SideDomainView::bound(
        if item_count == 0 {
            "EMPTY"
        } else {
            "AVAILABLE"
        },
        shared.snapshot.state_hash().to_owned(),
        encoded,
        item_count,
        None,
    )
}

fn termination_store_view(entry: &HandleEntry) -> SideDomainView {
    let Some(shared) = entry.committed.termination_store.as_deref() else {
        return SideDomainView::unbound("OPTIONAL_SIDE_DOMAIN_NOT_BOUND");
    };
    let snapshot = shared.workflow.store_snapshot();
    let encoded = match encode_termination_store_snapshot_binary(snapshot) {
        Ok(encoded) => encoded,
        Err(_) => {
            return SideDomainView::unavailable(
                Some(snapshot.state_hash().to_owned()),
                "SIDE_DOMAIN_SNAPSHOT_UNAVAILABLE",
                None,
            );
        }
    };
    let item_count = snapshot
        .price_records()
        .len()
        .saturating_add(snapshot.plans().len())
        .saturating_add(snapshot.settlement_entries().len())
        .saturating_add(snapshot.queues().len())
        .saturating_add(snapshot.batches().len())
        .saturating_add(snapshot.cashflows().len())
        .saturating_add(snapshot.quotes().len());
    SideDomainView::bound(
        if item_count == 0 {
            "EMPTY"
        } else {
            "AVAILABLE"
        },
        snapshot.state_hash().to_owned(),
        encoded,
        item_count,
        None,
    )
}

pub(super) fn company_instrument_id(company_id: &str) -> String {
    let end = company_id.len().min(61);
    format!("eq.{}", &company_id[..end])
}

const fn instrument_lifecycle_name(value: InstrumentLifecycle) -> &'static str {
    match value {
        InstrumentLifecycle::Active => "ACTIVE",
        InstrumentLifecycle::Suspended => "SUSPENDED",
        InstrumentLifecycle::DelistPending => "DELIST_PENDING",
        InstrumentLifecycle::Settled => "SETTLED",
    }
}

fn runtime_failure(
    error: sxb_application::LiveRuntimeError,
    observation: &Observation,
) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-HOST-VIEW-RUNTIME", observation.clone())
        .diagnostic_with(error.to_string())
}

fn market_failure(error: sxb_market::MarketError, observation: &Observation) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-MARKET", observation.clone())
        .diagnostic_with(error.to_string())
}

// @sxb-wire-bindings-begin live_runtime_host_view.rs
#[path = "wire_generated/live_runtime_host_view.rs"]
mod _sxb_wire_generated_live_runtime_host_view;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_host_view::*;
// @sxb-wire-bindings-end live_runtime_host_view.rs

#[cfg(test)]
mod tests {
    use super::super::super::{
        dispatch_live_runtime_buffer_operation, LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
        LIVE_BUFFER_OPERATION_COMPANY_LIFECYCLE_COMMAND,
        LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT,
        LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
        LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
    };
    use crate::live_runtime_company_lifecycle_wire::CompanyLifecycleSnapshotWireV1;
    use serde_json::{json, Value};
    use std::sync::MutexGuard;
    use sxb_application::{
        resolve_company_settings, resolve_market_runtime_settings, CampaignStartConfigurationV1,
        CompanySettingsInputV1, MarketRuntimeSettingsInputV1,
    };
    use sxb_corporate::{
        encode_company_catalog_binary, encode_company_lifecycle_snapshot_binary, CompanyCatalogV1,
        CompanyLifecycleSnapshotV1,
    };
    use sxb_settlement::{
        encode_termination_event_snapshot_binary, encode_termination_store_snapshot_binary,
        TerminationEventSnapshotV1, TerminationStoreSnapshotV1,
    };

    fn test_guard() -> MutexGuard<'static, ()> {
        super::super::LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn dispatch(
        handle_id: u64,
        operation: i32,
        request: &str,
    ) -> Result<Value, Box<dyn std::error::Error>> {
        let source = dispatch_live_runtime_buffer_operation(handle_id, operation, request)
            .map_err(|status| format!("dispatch failed with status {status}"))?;
        response(&source)
    }

    fn handle_id(value: &Value) -> Result<u64, Box<dyn std::error::Error>> {
        value["handleId"]
            .as_u64()
            .ok_or_else(|| "handleId is missing".into())
    }

    fn bootstrap_request(with_side_domains: bool) -> Value {
        let participant_open = json!({
            "inputId": "participant-open-bootstrap",
            "configHash": "c".repeat(64),
            "participantPolicyVersion": 1,
            "instrumentStateVersion": 1,
            "participantStateHash": "d".repeat(64),
            "previousDaySummaryHash": null,
            "retailActivityDeltaPpm": 0,
            "institutionActivityDeltaPpm": 0,
            "factionActivityDeltaPpm": 0,
            "retailParticipationPpm": 250000,
            "institutionParticipationPpm": 250000,
            "factionParticipationPpm": 250000,
            "externalFlowPressureBpsMinorUnits": 0,
            "attentionPpm": 0,
            "liquidityStressPpm": 0,
            "borrowSupplyHintUnits": 0,
            "dataQuality": "VALID"
        });
        let participant_liquidity = json!({
            "inputId": "participant-liquidity-bootstrap",
            "retailFlowPpm": 0,
            "institutionFlowPpm": 0,
            "factionFlowPpm": 0,
            "retailParticipationPpm": 250000,
            "institutionParticipationPpm": 250000,
            "factionParticipationPpm": 250000,
            "flowPressureBpsMinorUnits": 0
        });
        let participant = json!({
            "expectedWarRiskBpsMinorUnits": 0,
            "previousLiquiditySnapshotHash": "0".repeat(64),
            "open": participant_open,
            "liquidity": participant_liquidity
        });
        let first_day_lane = json!({
            "kind": "OBSERVED",
            "instrumentId": "equity:aaa",
            "externalReferencePriceRaw": 10000,
            "sharesOutstandingUnits": 1000000,
            "liquidityPolicy": {
                "dailyLiquidityRatePpm": 10000,
                "totalSpreadRatePpm": 10000,
                "maximumDailyVolumeUnits": 1000000000
            },
            "tickAllocationPolicyVersion": 1,
            "tickShareFactorPpm": 1000000,
            "companyEvidenceHash": "a".repeat(64),
            "valuationEvidenceHash": "b".repeat(64),
            "participant": participant
        });
        let mut value = json!({
            "schemaVersion": 1,
            "runtimeId": "runtime-host-view",
            "generation": "0000000001",
            "dayId": 1,
            "tick": 0,
            "ticksPerDay": 1,
            "maxActiveOrders": 64,
            "primaryInstrumentId": "equity:aaa",
            "reservationPolicy": {
                "policyId": "runtime-reservation-v1",
                "priceBufferBps": 0,
                "impactBufferBps": 0,
                "feeRateBps": 0,
                "minimumFeeMinorUnits": 0
            },
            "impactPolicy": {
                "pressureRetentionPpm": 1000000,
                "pressurePerTurnoverBps": 20,
                "playerPressureCapBps": 100,
                "regimePressureTargetBps": 0,
                "mathAlgorithmVersion": "market-math-liquidity-v2"
            },
            "marketConfiguration": {
                "multiInstrumentEnabled": true,
                "maximumInstrumentCount": 4,
                "synchronizedClockRequired": true,
                "dynamicInstrumentRegistrationEnabled": false
            },
            "markets": [{
                "instrumentId": "equity:aaa",
                "instrumentKind": "STOCK",
                "code": "AAA",
                "lotSizeUnits": 1,
                "tickSizeRaw": 1,
                "marginPolicyId": "margin-default-v1",
                "liquidityPolicyId": "liquidity-default-v1",
                "displayNameKey": "sxb.company.equity.aaa",
                "status": "ACTIVE",
                "terminationPolicyId": null,
                "frozenFallbackReferencePriceRaw": null,
                "volatilityState": "NORMAL",
                "eventTags": [],
                "instrumentAvailability": "TRADABLE"
            }],
            "firstDayObservation": {
                "dayId": 1,
                "lanes": [first_day_lane]
            },
            "accounts": [{
                "accountId": "acct-player",
                "cashMinorUnits": 100000000,
                "positions": []
            }]
        });
        if with_side_domains {
            value["sideDomains"] = json!({
                "companyCatalogSnapshot": encode_company_catalog_binary(&CompanyCatalogV1::empty())
                    .expect("company catalog"),
                "companyLifecycleSnapshot": encode_company_lifecycle_snapshot_binary(
                    &CompanyLifecycleSnapshotV1::empty().expect("company lifecycle")
                ).expect("company lifecycle encoding"),
                "terminationEventsSnapshot": encode_termination_event_snapshot_binary(
                    &TerminationEventSnapshotV1::empty().expect("termination events")
                ).expect("termination event encoding"),
                "terminationStoreSnapshot": encode_termination_store_snapshot_binary(
                    &TerminationStoreSnapshotV1::empty().expect("termination store")
                ).expect("termination store encoding")
            });
        }
        value
    }

    fn view_request(sequence: u64) -> String {
        json!({
            "schemaVersion": 1,
            "accountId": "acct-player",
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence
        })
        .to_string()
    }

    fn initial_side_domains_request() -> Value {
        let mut request = bootstrap_request(false);
        request["sideDomains"] = json!({
            "companyDayInitialization": {
                "catalogSnapshot": encode_company_catalog_binary(&CompanyCatalogV1::empty())
                    .expect("company catalog"),
                "batch": {
                    "scanId": "initial-scan-1",
                    "idempotencyKey": "initial-batch-1",
                    "captureSequence": 0,
                    "gameDay": 1,
                    "scanStatus": "COMPLETE",
                    "adapterEnabled": true,
                    "baselineReady": true,
                    "environmentGeneration": 1,
                    "sourceObservationHash": "b".repeat(64),
                    "observations": [{
                        "marketId": "market-a",
                        "marketInstanceId": "instance-a",
                        "marketFingerprintHash": "a".repeat(64),
                        "ownerFactionId": "hegemony",
                        "ownership": "NPC",
                        "visibility": "VISIBLE",
                        "normalizedSector": "heavy_industry",
                        "sectorClassified": true,
                        "coveragePpm": 800000,
                        "economicFlowProxy": 1000,
                        "assetProxy": 2000,
                        "readable": true,
                        "activeEconomy": true,
                        "marketGeneration": 1,
                        "replacementEvidence": false
                    }],
                    "deletionEvidenceMarketIds": []
                },
                "policy": {
                    "schemaVersion": 1,
                    "canonicalEncodingVersion": 1,
                    "policyVersion": "bootstrap-company-day-v1",
                    "companyListingMinCompleteScans": 2,
                    "companyListingMinEconomicFlowProxy": 100,
                    "companyListingMinAssetProxy": 200,
                    "companyListingMinSectorCoveragePpm": 500000,
                    "independentMarketSplitEnabled": true,
                    "independentMarketSplitMinMarketCount": 1,
                    "independentMarketSplitMinCoveragePpm": 600000,
                    "independentMarketSplitMinEconomicFlowProxy": 200,
                    "independentMarketSplitMinAssetProxy": 300,
                    "tombstoneConsecutiveCompleteMissingScans": 2,
                    "ownershipResolutionStableScans": 2,
                    "rebirthConsecutiveCompleteScans": 2,
                    "partialHistoryMinValidScans": 1,
                    "matureHistoryMinValidScans": 2,
                    "staleAfterGameDays": 3,
                    "suspensionCoverageThresholdPpm": 400000,
                    "delistReviewCoverageThresholdPpm": 250000,
                    "delistReviewConsecutiveCompleteScans": 2
                },
                "gameDay": 1,
                "shutdownEvidence": [{
                    "facilityId": "market-a:industry-a",
                    "monthlyIncomeMinorUnits": 30000,
                    "remainingDisruptedDaysMilli": 60000,
                    "permanentDamageMinorUnits": null,
                    "restartCostMinorUnits": null,
                    "functional": false,
                    "disrupted": true
                }]
            },
            "terminationEventsSnapshot": encode_termination_event_snapshot_binary(
                &TerminationEventSnapshotV1::empty().expect("termination events")
            ).expect("termination event encoding"),
            "terminationStoreSnapshot": encode_termination_store_snapshot_binary(
                &TerminationStoreSnapshotV1::empty().expect("termination store")
            ).expect("termination store encoding"),
            "productCatalogInitialization": {
                "policy": {
                    "policyId": "commodity-listing-v1",
                    "minimumHistoryGameDays": 1,
                    "minimumActiveTradeDays": 1,
                    "minimumProductionMarkets": 1,
                    "minimumDemandMarkets": 1,
                    "minimumEconomicScale": 1
                },
                "venue": {
                    "venueId": "sector-bourse",
                    "jurisdictionId": "core",
                    "prohibitedCommodities": []
                },
                "observations": [{
                    "key": {"sourceModId": "vanilla", "commodityId": "ore"},
                    "asOfGameDay": 1,
                    "productionMarketCount": 1,
                    "demandMarketCount": 1,
                    "economicScale": 100,
                    "hasEconomicSample": true,
                    "positiveReferencePrice": true,
                    "stableIdentity": true,
                    "nonEconomic": false,
                    "meta": false,
                    "personnel": false,
                    "storyOnlyMarket": false
                }],
                "sourceMissingCommodityKeys": [],
                "sourceMissingAsOfGameDay": null,
                "indices": [{
                    "indexId": "sxb-composite",
                    "displayNameKey": "index.composite",
                    "kind": "COMPOSITE",
                    "components": [{
                        "instrumentId": "equity:aaa",
                        "weightPpm": 1000000
                    }]
                }]
            },
            "productQuotesInitialization": {
                "observations": [{
                    "marketId": "market-a",
                    "key": {"sourceModId": "vanilla", "commodityId": "ore"},
                    "gameDay": 1,
                    "tick": 0,
                    "supplyPriceRaw": 12000,
                    "demandPriceRaw": 10000,
                    "supplyUnits": 5,
                    "demandUnits": 7
                }]
            },
            "fundRuntimeInitialization": {
                "runtimeId": "runtime-fund-bootstrap",
                "indexId": "sxb-composite",
                "moneyMarketPolicyId": "money-market-v1"
            },
            "dividendRuntimeInitialization": {
                "runtimeId": "runtime-dividend-bootstrap"
            }
        });
        request
    }

    #[test]
    fn host_bootstrap_and_committed_view_share_one_observation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let bootstrapped = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &bootstrap_request(false).to_string(),
        )?;
        assert_eq!(bootstrapped["status"], "BOOTSTRAPPED", "{bootstrapped}");
        assert_eq!(bootstrapped["sequence"], 0);
        assert_eq!(bootstrapped["generation"], "0000000001");
        assert_eq!(bootstrapped["dayId"], 1);
        assert_eq!(bootstrapped["tick"], 0);
        let handle = handle_id(&bootstrapped)?;
        let view = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &view_request(0),
        )?;
        assert_eq!(view["status"], "COMMITTED_HOST_VIEW", "{view}");
        assert_eq!(view["sequence"], bootstrapped["sequence"]);
        assert_eq!(view["generation"], bootstrapped["generation"]);
        assert_eq!(view["dayId"], bootstrapped["dayId"]);
        assert_eq!(view["tick"], bootstrapped["tick"]);
        assert_eq!(view["ledgerTick"], bootstrapped["ledgerTick"]);
        assert_eq!(view["stateHash"], bootstrapped["stateHash"]);
        let result = &view["result"];
        assert_eq!(
            result["observation"]["stateHash"],
            bootstrapped["stateHash"]
        );
        assert_eq!(result["market"]["primaryInstrumentId"], "equity:aaa");
        assert_eq!(result["market"]["quotes"].as_array().map(Vec::len), Some(1));
        assert_eq!(
            result["market"]["quotes"][0]["snapshotHash"]
                .as_str()
                .map(str::len),
            Some(64)
        );
        assert_eq!(result["account"]["accountId"], "acct-player");
        assert_eq!(result["orders"]["accountId"], "acct-player");
        assert_eq!(
            result["risk"]["view"]["riskPolicyId"],
            "stock-risk-retail-2x-v1"
        );
        assert_eq!(
            result["sideDomains"]["companyLifecycle"]["status"],
            "UNBOUND"
        );
        assert_eq!(
            result["sideDomains"]["industryDisruption"]["status"],
            "UNBOUND"
        );
        assert_eq!(
            result["sideDomains"]["terminationStore"]["status"],
            "UNBOUND"
        );
        assert!(result["sideDomains"]["companyLifecycle"]["snapshotBinary"].is_null());
        assert_eq!(response(&super::super::close(handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn bound_empty_side_domains_are_empty_and_unbound_domains_stay_explicit(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let bootstrapped = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &bootstrap_request(true).to_string(),
        )?;
        let handle = handle_id(&bootstrapped)?;
        let view = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &view_request(0),
        )?;
        let sides = &view["result"]["sideDomains"];
        assert_eq!(sides["companyLifecycle"]["status"], "EMPTY");
        assert_eq!(sides["companyDay"]["status"], "EMPTY");
        assert_eq!(sides["terminationEvents"]["status"], "EMPTY");
        assert_eq!(sides["terminationStore"]["status"], "EMPTY");
        assert!(sides["companyLifecycle"]["snapshotBinary"].is_array());
        assert!(sides["companyDay"]["snapshotBinary"].is_array());
        assert_eq!(sides["productCatalog"]["status"], "UNBOUND");
        assert_eq!(sides["productQuotes"]["status"], "UNBOUND");
        assert_eq!(sides["fundRuntime"]["status"], "UNBOUND");
        assert_eq!(sides["dividendRuntime"]["status"], "UNBOUND");
        assert_eq!(sides["industryDisruption"]["status"], "EMPTY");
        assert!(sides["industryDisruption"]["snapshotBinary"].is_array());
        assert!(sides["productCatalog"]["stateHash"].is_null());
        assert_eq!(response(&super::super::close(handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn host_failures_do_not_publish_or_advance_existing_handle(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let mut unknown = bootstrap_request(false);
        unknown["unexpected"] = json!(true);
        let rejected_bootstrap = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &unknown.to_string(),
        )?;
        assert_eq!(rejected_bootstrap["status"], "ERROR");
        assert!(rejected_bootstrap["handleId"].is_null());
        assert_eq!(
            rejected_bootstrap["diagnosticCode"],
            "SXB-HOST-BOOTSTRAP-REQUEST"
        );

        let mut unpaired = bootstrap_request(false);
        unpaired["sideDomains"] = json!({
            "terminationEventsSnapshot": encode_termination_event_snapshot_binary(
                &TerminationEventSnapshotV1::empty()?
            )?
        });
        let rejected_side = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &unpaired.to_string(),
        )?;
        assert_eq!(rejected_side["status"], "ERROR");
        assert!(rejected_side["handleId"].is_null());
        assert_eq!(
            rejected_side["diagnosticCode"],
            "SXB-HOST-BOOTSTRAP-SIDE-CLOSURE"
        );

        let mut derived_static = bootstrap_request(false);
        derived_static["markets"][0]["referencePriceRaw"] = json!(10000);
        let rejected_static = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &derived_static.to_string(),
        )?;
        assert_eq!(rejected_static["status"], "ERROR");
        assert!(rejected_static["handleId"].is_null());
        assert_eq!(
            rejected_static["diagnosticCode"],
            "SXB-HOST-BOOTSTRAP-REQUEST"
        );

        let mut derived_lane = bootstrap_request(false);
        derived_lane["firstDayObservation"]["lanes"][0]["tickBudgetUnits"] = json!([1]);
        let rejected_lane = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &derived_lane.to_string(),
        )?;
        assert_eq!(rejected_lane["status"], "ERROR");
        assert!(rejected_lane["handleId"].is_null());
        assert_eq!(
            rejected_lane["diagnosticCode"],
            "SXB-HOST-BOOTSTRAP-REQUEST"
        );

        let bootstrapped = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &bootstrap_request(false).to_string(),
        )?;
        let handle = handle_id(&bootstrapped)?;
        let unknown_view = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &json!({
                "schemaVersion": 1,
                "accountId": "acct-player",
                "unexpected": true
            })
            .to_string(),
        )?;
        assert_eq!(unknown_view["status"], "ERROR");
        assert_eq!(unknown_view["diagnosticCode"], "SXB-LIVE-REQUEST");
        let empty_lifecycle = CompanyLifecycleSnapshotV1::empty()?;
        let failed_install = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_COMPANY_LIFECYCLE_COMMAND,
            &json!({
                "expectedGeneration": "0000000001",
                "expectedSequence": 0,
                "kind": "INSTALL_SNAPSHOT",
                "snapshot": CompanyLifecycleSnapshotWireV1::from(&empty_lifecycle)
            })
            .to_string(),
        )?;
        assert_eq!(failed_install["status"], "ERROR");
        assert_eq!(failed_install["sequence"], 0);
        let view = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &view_request(0),
        )?;
        assert_eq!(view["status"], "COMMITTED_HOST_VIEW");
        assert_eq!(view["sequence"], 0);
        assert_eq!(view["stateHash"], bootstrapped["stateHash"]);
        assert_eq!(response(&super::super::close(handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn committed_view_fences_generation_and_sequence_and_advances_only_on_commit(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let bootstrapped = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &bootstrap_request(false).to_string(),
        )?;
        let handle = handle_id(&bootstrapped)?;
        let stale_read = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &view_request(1),
        )?;
        assert_eq!(stale_read["status"], "ERROR");
        assert_eq!(stale_read["diagnosticCode"], "SXB-LIVE-HANDLE-SEQUENCE");
        assert_eq!(stale_read["sequence"], 0);
        assert_eq!(stale_read["stateHash"], bootstrapped["stateHash"]);

        let empty_lifecycle = CompanyLifecycleSnapshotV1::empty()?;
        let installed = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_COMPANY_LIFECYCLE_COMMAND,
            &json!({
                "expectedGeneration": "0000000001",
                "expectedSequence": 0,
                "kind": "INSTALL_SNAPSHOT",
                "snapshot": CompanyLifecycleSnapshotWireV1::from(&empty_lifecycle),
                "catalogSnapshot": encode_company_catalog_binary(&CompanyCatalogV1::empty())?
            })
            .to_string(),
        )?;
        assert_eq!(installed["status"], "COMPANY_LIFECYCLE_RESULT");
        assert_eq!(installed["sequence"], 1);
        assert_ne!(installed["stateHash"], bootstrapped["stateHash"]);

        let old_fence = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &view_request(0),
        )?;
        assert_eq!(old_fence["diagnosticCode"], "SXB-LIVE-HANDLE-SEQUENCE");
        assert_eq!(old_fence["sequence"], 1);
        let current = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &view_request(1),
        )?;
        assert_eq!(current["status"], "COMMITTED_HOST_VIEW");
        assert_eq!(current["sequence"], 1);
        assert_eq!(current["stateHash"], installed["stateHash"]);
        assert_eq!(
            current["result"]["sideDomains"]["companyLifecycle"]["status"],
            "EMPTY"
        );
        assert_eq!(response(&super::super::close(handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn host_bootstrap_snapshot_restores_same_view_and_rejects_hash_tamper(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let bootstrapped = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &bootstrap_request(true).to_string(),
        )?;
        let handle = handle_id(&bootstrapped)?;
        let exported = dispatch(handle, LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT, "")?;
        let snapshot_text = exported["result"]["singleKeySnapshot"]
            .as_str()
            .ok_or("singleKeySnapshot is missing")?;
        let restored = dispatch(
            0,
            LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            snapshot_text,
        )?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(restored["stateHash"], bootstrapped["stateHash"]);
        let restored_handle = handle_id(&restored)?;
        let view = dispatch(
            restored_handle,
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &view_request(0),
        )?;
        assert_eq!(view["status"], "COMMITTED_HOST_VIEW");
        assert_eq!(view["stateHash"], bootstrapped["stateHash"]);
        assert_eq!(
            view["result"]["sideDomains"]["terminationStore"]["status"],
            "EMPTY"
        );

        let decoded_snapshot = sxb_snapshot_vnext::decode_single_key_snapshot_text(snapshot_text)?;
        let committed_hash = exported["result"]["committedStateHash"]
            .as_str()
            .ok_or("committed hash missing")?;
        let hash_offset = decoded_snapshot
            .state()
            .windows(committed_hash.len())
            .position(|window| window == committed_hash.as_bytes())
            .ok_or("committed hash is missing from snapshot state")?;
        let mut tampered_state = decoded_snapshot.state().to_vec();
        tampered_state[hash_offset] = if tampered_state[hash_offset] == b'0' {
            b'1'
        } else {
            b'0'
        };
        let build_id = exported["result"]["buildId"]
            .as_str()
            .ok_or("snapshot buildId is missing")?;
        let tampered =
            sxb_snapshot_vnext::encode_single_key_snapshot_string(build_id, &tampered_state)?;
        let rejected = dispatch(
            0,
            LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            &tampered,
        )?;
        assert_eq!(rejected["status"], "ERROR");
        assert!(rejected["handleId"].is_null());
        assert_eq!(rejected["diagnosticCode"], "SXB-LIVE-CANONICAL");

        assert_eq!(
            response(&super::super::close(restored_handle))?["status"],
            "CLOSED"
        );
        assert_eq!(response(&super::super::close(handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn host_bootstrap_initial_side_domains_publish_and_round_trip_single_key_snapshot(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let request = initial_side_domains_request();
        let bootstrapped = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &request.to_string(),
        )?;
        assert_eq!(bootstrapped["status"], "BOOTSTRAPPED", "{bootstrapped}");
        assert_eq!(bootstrapped["sequence"], 0);
        let handle = handle_id(&bootstrapped)?;

        let view = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &view_request(0),
        )?;
        assert_eq!(view["status"], "COMMITTED_HOST_VIEW", "{view}");
        let sides = &view["result"]["sideDomains"];
        assert_eq!(sides["companyLifecycle"]["status"], "AVAILABLE");
        assert_eq!(sides["companyDay"]["status"], "AVAILABLE");
        assert_eq!(sides["industryDisruption"]["status"], "AVAILABLE");
        assert_eq!(sides["productCatalog"]["status"], "AVAILABLE");
        assert_eq!(sides["productQuotes"]["status"], "AVAILABLE");
        assert_eq!(sides["fundRuntime"]["status"], "AVAILABLE");
        assert_eq!(sides["dividendRuntime"]["status"], "EMPTY");
        assert_eq!(sides["terminationEvents"]["status"], "EMPTY");
        assert_eq!(sides["terminationStore"]["status"], "EMPTY");
        for domain in [
            "companyDay",
            "productCatalog",
            "productQuotes",
            "fundRuntime",
            "dividendRuntime",
            "terminationEvents",
            "terminationStore",
        ] {
            assert!(
                sides[domain]["snapshotBinary"].is_array(),
                "{domain} snapshotBinary missing: {sides}"
            );
        }

        let exported = dispatch(handle, LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT, "")?;
        assert_eq!(exported["status"], "COMMITTED_SNAPSHOT", "{exported}");
        assert_eq!(exported["stateHash"], bootstrapped["stateHash"]);
        let snapshot_text = exported["result"]["singleKeySnapshot"]
            .as_str()
            .ok_or("singleKeySnapshot is missing")?;
        let restored = dispatch(
            0,
            LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            snapshot_text,
        )?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(restored["stateHash"], bootstrapped["stateHash"]);
        assert_eq!(restored["sequence"], 0);
        let restored_handle = handle_id(&restored)?;
        let restored_view = dispatch(
            restored_handle,
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &view_request(0),
        )?;
        assert_eq!(restored_view["status"], "COMMITTED_HOST_VIEW");
        assert_eq!(
            restored_view["result"]["sideDomains"],
            view["result"]["sideDomains"]
        );
        assert_eq!(
            response(&super::super::close(restored_handle))?["status"],
            "CLOSED"
        );
        assert_eq!(response(&super::super::close(handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn campaign_start_configuration_round_trips_committed_snapshot_and_view(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let mut request = initial_side_domains_request();
        let market_policy = resolve_market_runtime_settings(&MarketRuntimeSettingsInputV1 {
            multi_instrument_enabled: Some(true),
            maximum_instrument_count: Some(4),
            ticks_per_day: Some(1),
            board_lot_size: Some(1),
            ..MarketRuntimeSettingsInputV1::default()
        })
        .policy;
        let company_policy = resolve_company_settings(&CompanySettingsInputV1 {
            bootstrap_shares_outstanding_units: Some(1_000_000),
            bootstrap_fallback_price_credits: Some(1.0),
            ..CompanySettingsInputV1::default()
        })
        .map_err(|error| format!("company settings failed: {error}"))?;
        let configuration =
            CampaignStartConfigurationV1::from_resolved_settings(&market_policy, &company_policy)?;
        let expected_hash = configuration.configuration_hash().to_owned();
        request["campaignStartConfigurationSnapshot"] = json!(configuration.encode_binary()?);
        let bootstrapped = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &request.to_string(),
        )?;
        assert_eq!(bootstrapped["status"], "BOOTSTRAPPED", "{bootstrapped}");
        let handle = handle_id(&bootstrapped)?;
        let view = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &view_request(0),
        )?;
        let frozen = &view["result"]["sideDomains"]["campaignStartConfiguration"];
        assert_eq!(frozen["status"], "AVAILABLE", "{view}");
        assert_eq!(frozen["itemCount"], 1);
        assert_eq!(
            frozen["stateHash"].as_str().map(str::len),
            Some(64),
            "{view}"
        );
        let frozen_snapshot: Vec<u8> = serde_json::from_value(frozen["snapshotBinary"].clone())?;
        let frozen_configuration = CampaignStartConfigurationV1::decode_binary(&frozen_snapshot)?;
        assert_eq!(frozen_configuration.configuration_hash(), expected_hash);

        let exported = dispatch(handle, LIVE_BUFFER_OPERATION_EXPORT_COMMITTED_SNAPSHOT, "")?;
        assert_eq!(exported["status"], "COMMITTED_SNAPSHOT", "{exported}");
        assert_eq!(exported["stateHash"], bootstrapped["stateHash"]);
        let snapshot_text = exported["result"]["singleKeySnapshot"]
            .as_str()
            .ok_or("singleKeySnapshot is missing")?;
        let restored = dispatch(
            0,
            LIVE_BUFFER_OPERATION_RESTORE_COMMITTED_SNAPSHOT,
            snapshot_text,
        )?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(restored["stateHash"], bootstrapped["stateHash"]);
        let restored_handle = handle_id(&restored)?;
        let restored_view = dispatch(
            restored_handle,
            LIVE_BUFFER_OPERATION_READ_COMMITTED_HOST_VIEW,
            &view_request(0),
        )?;
        assert_eq!(
            restored_view["result"]["sideDomains"]["campaignStartConfiguration"],
            *frozen
        );
        let snapshot = response(&super::super::snapshot(handle))?;
        assert!(
            snapshot["result"]["campaignStartConfigurationSnapshot"].is_array(),
            "{snapshot}"
        );

        request["ticksPerDay"] = json!(2);
        let rejected = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &request.to_string(),
        )?;
        assert_eq!(rejected["status"], "ERROR", "{rejected}");
        assert_eq!(rejected["diagnosticCode"], "SXB-HOST-BOOTSTRAP-REQUEST");

        assert_eq!(
            response(&super::super::close(restored_handle))?["status"],
            "CLOSED"
        );
        assert_eq!(response(&super::super::close(handle))?["status"], "CLOSED");
        Ok(())
    }

    #[test]
    fn failed_initial_side_domain_bootstrap_never_publishes_handle(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let _guard = test_guard();
        let mut missing_catalog = initial_side_domains_request();
        missing_catalog["sideDomains"]
            .as_object_mut()
            .ok_or("sideDomains object missing")?
            .remove("productCatalogInitialization");

        let mut stale_company = initial_side_domains_request();
        stale_company["sideDomains"]["companyDayInitialization"]["gameDay"] = json!(0);

        let mut mixed_domain = initial_side_domains_request();
        mixed_domain["sideDomains"]["fundRuntimeJson"] = json!("{}");

        let mut injected_clock = initial_side_domains_request();
        injected_clock["sideDomains"]["fundRuntimeInitialization"]["serviceDay"] = json!(99);

        let mut missing_field = initial_side_domains_request();
        missing_field["sideDomains"]["fundRuntimeInitialization"]
            .as_object_mut()
            .ok_or("fund initialization object missing")?
            .remove("runtimeId");

        for (label, request) in [
            ("missing catalog", missing_catalog),
            ("stale company", stale_company),
            ("mixed domain", mixed_domain),
            ("injected clock", injected_clock),
            ("missing required field", missing_field),
        ] {
            let failed = dispatch(
                0,
                LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
                &request.to_string(),
            )?;
            assert_eq!(failed["status"], "ERROR", "{label}: {failed}");
            assert!(failed["handleId"].is_null(), "{label}: {failed}");
            assert!(
                failed["diagnosticCode"]
                    .as_str()
                    .is_some_and(|code| code.starts_with("SXB-HOST-BOOTSTRAP-")),
                "{label}: {failed}"
            );
        }

        let duplicate_field = initial_side_domains_request().to_string().replacen(
            "\"gameDay\":1",
            "\"gameDay\":1,\"gameDay\":1",
            1,
        );
        let failed = dispatch(
            0,
            LIVE_BUFFER_OPERATION_BOOTSTRAP_HOST_RUNTIME,
            &duplicate_field,
        )?;
        assert_eq!(failed["status"], "ERROR", "{failed}");
        assert!(failed["handleId"].is_null(), "{failed}");
        assert_eq!(
            failed["diagnosticCode"], "SXB-HOST-BOOTSTRAP-REQUEST",
            "{failed}"
        );
        Ok(())
    }
}
