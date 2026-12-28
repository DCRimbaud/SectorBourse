//! ABI148 会话市场视图批量投影。
//!
//! 职责：在同一已提交 handle 内一次性完成市场广度、市场筛选/排序、行业聚合与排名、
//! 公司筛选及筛选摘要，并把可展示的数值与语义色返回给 Java。
//! 边界：只读取 committed runtime、market、company_day 与请求中的本地化显示名；
//! 不执行写入，不读取游戏 API，也不把排序、聚合或涨跌公式留给 Java。

use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet};
use sxb_application::{
    company_catalog_candidates, company_catalog_public_group_key,
    market_period_reference_price_raw, parse_market_performance_period,
    project_market_return_presentation, CompanyCandidateCatalogEntryV1, CompanyCandidateIdentityV1,
    CompanyCatalogOriginV1, CompanyIdentityAggregationKindV1, MarketPerformancePeriodV1,
    MarketPeriodPriceSampleV1, MarketReturnPresentationV1,
};
use sxb_corporate::{
    CompanyAggregationKindV1, CompanyCatalogEntryV1, CompanyCatalogV1, CompanyIdentityV1,
    InstrumentLifecycle,
};
use sxb_market::InstrumentStatus;

use super::{fence, run_handle, LiveFailure, Observation};

const SCHEMA_VERSION: u32 = 1;
const STATUS_PROJECTED: &str = "PROJECTED";
const TONE_POSITIVE: &str = "POSITIVE";
const TONE_NEGATIVE: &str = "NEGATIVE";
const TONE_TEXT: &str = "TEXT";
const TONE_MUTED: &str = "MUTED";
const RETURN_AVAILABLE: &str = "AVAILABLE";
const RETURN_PENDING: &str = "INSUFFICIENT_HISTORY";
const RETURN_FAILED: &str = "HISTORY_UNAVAILABLE";

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct InstrumentMetadata {
    pub(super) instrument_id: String,
    pub(super) display_name: String,
    pub(super) sector_id: String,
    pub(super) sector_display_name: String,
    pub(super) faction_id: String,
    pub(super) faction_display_name: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct CatalogMetadata {
    pub(super) company_id: String,
    pub(super) display_name: String,
    pub(super) faction_display_name: String,
    pub(super) category_display_name: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ProjectionRequest {
    pub(super) schema_version: u32,
    pub(super) expected_generation: String,
    pub(super) expected_sequence: u64,
    pub(super) account_id: String,
    pub(super) asset_filter: String,
    pub(super) market_sort: String,
    pub(super) group_by_faction: bool,
    pub(super) market_performance_period: String,
    pub(super) market_sector_filter: Option<String>,
    pub(super) watchlist_instrument_ids: Vec<String>,
    pub(super) selected_instrument_id: Option<String>,
    pub(super) company_search_query: String,
    pub(super) company_faction_filter_id: Option<String>,
    pub(super) company_industry_filter_id: Option<String>,
    pub(super) company_status_filter: Option<String>,
    pub(super) visible_faction_ids: Vec<String>,
    pub(super) shares_outstanding_units: Option<i64>,
    pub(super) instrument_metadata: Vec<InstrumentMetadata>,
    pub(super) catalog_metadata: Vec<CatalogMetadata>,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FilterSummaryPart {
    pub(super) kind: String,
    pub(super) value: String,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct MarketReturnView {
    pub(super) instrument_id: String,
    pub(super) status: String,
    pub(super) display_price_raw: i64,
    pub(super) reference_price_raw: Option<i64>,
    pub(super) change_ppm: Option<i64>,
    pub(super) tone: String,
    pub(super) session_status: String,
    pub(super) session_reference_price_raw: Option<i64>,
    pub(super) session_change_ppm: Option<i64>,
    pub(super) session_tone: String,
    pub(super) previous_clean_mark_raw: Option<i64>,
    pub(super) market_cap_minor_units: Option<i64>,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ScreenerRow {
    pub(super) instrument_id: String,
    pub(super) instrument_status: String,
    pub(super) held: bool,
    pub(super) active_order: bool,
    pub(super) has_company: bool,
    pub(super) return_status: String,
    pub(super) change_ppm: Option<i64>,
    pub(super) market_cap_minor_units: Option<i64>,
    pub(super) tone: String,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct SectorAggregateView {
    pub(super) sector_id: String,
    pub(super) name: String,
    pub(super) has_change: bool,
    pub(super) average_ppm: i64,
    pub(super) intensity: f32,
    pub(super) tone: String,
    pub(super) advancing: u32,
    pub(super) declining: u32,
    pub(super) unchanged: u32,
    pub(super) pending: u32,
    pub(super) failed: u32,
    pub(super) has_leader: bool,
    pub(super) leader_instrument_id: String,
    pub(super) leader_change_ppm: i64,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct SectorBreadthRow {
    pub(super) name: String,
    pub(super) has_change: bool,
    pub(super) average_ratio: f64,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct BreadthView {
    pub(super) advancing: u32,
    pub(super) declining: u32,
    pub(super) unchanged: u32,
    pub(super) pending: u32,
    pub(super) failed: u32,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ProjectionResult {
    pub(super) schema_version: u32,
    pub(super) status: &'static str,
    pub(super) diagnostic_code: Option<&'static str>,
    pub(super) sorted_market_ids: Vec<String>,
    pub(super) held_instrument_ids: Vec<String>,
    pub(super) active_order_instrument_ids: Vec<String>,
    pub(super) catalog_backed_instrument_ids: Vec<String>,
    pub(super) economic_coverage_instrument_ids: Vec<String>,
    pub(super) company_instrument_ids: Vec<String>,
    pub(super) company_selection_keys: Vec<String>,
    pub(super) company_catalog_candidate_ids: Vec<String>,
    pub(super) company_faction_filter_ids: Vec<String>,
    pub(super) company_industry_filter_ids: Vec<String>,
    pub(super) company_filters_active: bool,
    pub(super) company_filter_summary_parts: Vec<FilterSummaryPart>,
    pub(super) screener_filtered_ids: Vec<String>,
    pub(super) screener_rows: Vec<ScreenerRow>,
    pub(super) sector_aggregates: Vec<SectorAggregateView>,
    pub(super) sector_breadth_rows: Vec<SectorBreadthRow>,
    pub(super) market_returns: Vec<MarketReturnView>,
    pub(super) market_breadth: BreadthView,
    pub(super) screener_breadth: BreadthView,
    pub(super) has_best_period_performer: bool,
    pub(super) best_period_instrument_id: String,
    pub(super) has_worst_period_performer: bool,
    pub(super) worst_period_instrument_id: String,
}

#[derive(Clone)]
struct CompanyInfo {
    company_id: String,
    faction_id: String,
    normalized_sector: String,
    lifecycle: InstrumentLifecycle,
    identity: CompanyIdentityV1,
}

#[derive(Clone)]
struct ReturnFact {
    status: &'static str,
    display_price_raw: i64,
    reference_price_raw: Option<i64>,
    change_ppm: Option<i64>,
    tone: &'static str,
}

#[derive(Clone)]
struct MarketFact {
    instrument_id: String,
    instrument_status: InstrumentStatus,
    display_price_raw: i64,
    participant_covered: bool,
    previous_clean_mark_raw: Option<i64>,
    period: ReturnFact,
    session: ReturnFact,
    market_cap_minor_units: Option<i64>,
}

impl MarketFact {
    #[allow(clippy::arithmetic_side_effects)]
    fn period_score(&self) -> f64 {
        match (self.period.status, self.period.reference_price_raw) {
            (RETURN_AVAILABLE, Some(reference)) if reference > 0 => {
                let delta = i128::from(self.display_price_raw)
                    .checked_sub(i128::from(reference))
                    .unwrap_or(0);
                delta as f64 / reference as f64
            }
            _ => f64::NEG_INFINITY,
        }
    }
}

#[derive(Clone)]
struct SectorAccumulator {
    sector_id: String,
    name: String,
    delta_sum: f64,
    previous_sum: f64,
    has_change: bool,
    advancing: u32,
    declining: u32,
    unchanged: u32,
    pending: u32,
    failed: u32,
    leader_instrument_id: String,
    leader_change_ppm: Option<i64>,
}

impl SectorAccumulator {
    fn new(sector_id: String, name: String) -> Self {
        Self {
            sector_id,
            name,
            delta_sum: 0.0,
            previous_sum: 0.0,
            has_change: false,
            advancing: 0,
            declining: 0,
            unchanged: 0,
            pending: 0,
            failed: 0,
            leader_instrument_id: String::new(),
            leader_change_ppm: None,
        }
    }

    #[allow(clippy::arithmetic_side_effects)]
    fn add(&mut self, instrument_id: &str, summary: Option<&ReturnFact>) {
        let Some(summary) = summary else {
            self.failed = self.failed.saturating_add(1);
            return;
        };
        if summary.status == RETURN_AVAILABLE {
            let Some(change_ppm) = summary.change_ppm else {
                self.failed = self.failed.saturating_add(1);
                return;
            };
            if change_ppm > 0 {
                self.advancing = self.advancing.saturating_add(1);
            } else if change_ppm < 0 {
                self.declining = self.declining.saturating_add(1);
            } else {
                self.unchanged = self.unchanged.saturating_add(1);
            }
            if let Some(reference) = summary.reference_price_raw.filter(|value| *value > 0) {
                let delta = i128::from(summary.display_price_raw)
                    .checked_sub(i128::from(reference))
                    .unwrap_or(0);
                self.delta_sum += delta as f64;
                self.previous_sum += reference as f64;
                self.has_change = true;
                if self
                    .leader_change_ppm
                    .is_none_or(|current| change_ppm > current)
                {
                    self.leader_instrument_id = instrument_id.to_owned();
                    self.leader_change_ppm = Some(change_ppm);
                }
            }
        } else if summary.status == RETURN_PENDING {
            self.pending = self.pending.saturating_add(1);
        } else {
            self.failed = self.failed.saturating_add(1);
        }
    }

    fn has_change(&self) -> bool {
        self.has_change && self.previous_sum > 0.0
    }

    fn average_ppm(&self) -> i64 {
        if self.has_change() {
            rounded_ppm(self.delta_sum, self.previous_sum)
        } else {
            0
        }
    }
}

#[derive(Clone)]
struct BreadthAccumulator {
    name: String,
    delta_sum: f64,
    previous_sum: f64,
    has_change: bool,
}

impl BreadthAccumulator {
    fn add(&mut self, delta_raw: i64, previous_raw: i64) {
        self.delta_sum += delta_raw as f64;
        self.previous_sum += previous_raw as f64;
        self.has_change = true;
    }
}

pub(crate) fn op_148_project_session_market_view_live_typed(
    handle_id: u64,
    request: ProjectionRequest,
) -> Result<(Observation, &'static str, ProjectionResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        if request.schema_version != SCHEMA_VERSION {
            return Err(request_failure(&observation, "schemaVersion must be 1"));
        }
        if request.account_id.trim().is_empty()
            || request.expected_generation.trim().is_empty()
            || request.asset_filter.trim().is_empty()
            || request.market_sort.trim().is_empty()
            || request.market_performance_period.trim().is_empty()
        {
            return Err(request_failure(
                &observation,
                "required session market request fields are empty",
            ));
        }
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        if !entry
            .committed
            .runtime
            .account_ids()
            .contains(&request.account_id)
        {
            return Err(request_failure(
                &observation,
                "accountId is absent from the committed runtime",
            ));
        }
        let result = project(entry, &request, &observation)?;
        Ok((observation, STATUS_PROJECTED, result))
    })
}

fn project(
    entry: &super::HandleEntry,
    request: &ProjectionRequest,
    observation: &Observation,
) -> Result<ProjectionResult, LiveFailure> {
    let period = parse_market_performance_period(&request.market_performance_period)
        .ok_or_else(|| request_failure(observation, "marketPerformancePeriod is unknown"))?;
    let asset_filter = parse_asset_filter(&request.asset_filter)
        .ok_or_else(|| request_failure(observation, "assetFilter is unknown"))?;
    let market_sort = parse_market_sort(&request.market_sort)
        .ok_or_else(|| request_failure(observation, "marketSort is unknown"))?;
    if request
        .shares_outstanding_units
        .is_some_and(|value| value <= 0)
    {
        return Err(request_failure(
            observation,
            "sharesOutstandingUnits must be positive when present",
        ));
    }
    let company_status_filter = request
        .company_status_filter
        .as_deref()
        .map(parse_lifecycle)
        .transpose()
        .map_err(|message| request_failure(observation, message))?;
    let metadata = build_metadata_map(&request.instrument_metadata, observation)?;
    let catalog_metadata = build_catalog_metadata_map(&request.catalog_metadata, observation)?;

    let committed = &entry.committed;
    let company_infos = collect_company_infos(committed)?;
    let empty_catalog = CompanyCatalogV1::empty();
    let catalog = committed
        .company_day
        .as_deref()
        .map(|shared| shared.domain.lifecycle().catalog())
        .unwrap_or(&empty_catalog);
    let eligibility_entries = catalog
        .entries()
        .iter()
        .map(|entry| sxb_application::CompanyCatalogEligibilityEntryV1 {
            faction_id: entry.faction_id().to_owned(),
            category_id: entry.category_id().to_owned(),
            company_id: entry.company_id().to_owned(),
        })
        .collect::<Vec<_>>();
    let group_keys = collect_public_group_keys(&company_infos, &eligibility_entries, observation)?;

    let market_view = committed.market.view();
    let lanes = market_view.clock().lanes().markets();
    let history = committed.market.price_history();
    let mut market_ids = lanes.keys().cloned().collect::<Vec<_>>();
    market_ids.sort();
    let mut market_facts = BTreeMap::new();
    for instrument_id in &market_ids {
        let lane = lanes
            .get(instrument_id)
            .ok_or_else(|| request_failure(observation, "market lane disappeared"))?;
        let snapshot = lane.snapshot();
        let display_price_raw = snapshot.clean_mark().raw();
        let day_id = snapshot.day_id();
        let period_fact = period_return(history, instrument_id, day_id, display_price_raw, period);
        let session_fact = session_return(history, instrument_id, day_id, display_price_raw);
        let previous_clean_mark_raw = previous_clean_mark(history, instrument_id);
        let market_cap_minor_units = if company_infos.contains_key(instrument_id) {
            request.shares_outstanding_units.and_then(|shares| {
                i128::from(display_price_raw)
                    .checked_mul(i128::from(shares))
                    .and_then(|value| i64::try_from(value).ok())
            })
        } else {
            None
        };
        market_facts.insert(
            instrument_id.clone(),
            MarketFact {
                instrument_id: instrument_id.clone(),
                instrument_status: lane.instrument_status(),
                display_price_raw,
                participant_covered: lane.participant_context().is_some(),
                previous_clean_mark_raw,
                period: period_fact,
                session: session_fact,
                market_cap_minor_units,
            },
        );
    }

    let mut held = BTreeSet::new();
    for lot in committed.runtime.positions().lots(&request.account_id) {
        if lot.signed_quantity() > 0 {
            held.insert(lot.instrument_id().to_owned());
        }
    }
    let mut active_orders = BTreeSet::new();
    for order in committed.runtime.orders().snapshot().orders() {
        if !order.status().is_terminal() {
            active_orders.insert(order.instrument_id().to_owned());
        }
    }
    let watchlist = request
        .watchlist_instrument_ids
        .iter()
        .cloned()
        .collect::<BTreeSet<_>>();

    // 行情列表只保留有目录主体且当前可交易/被持有/有活动订单的标的；
    // 停牌或无覆盖公司仍保留在公司研究页，不能因此丢失公司身份。
    let mut sorted_market_ids = Vec::new();
    match asset_filter {
        AssetFilter::Watchlist => {
            for instrument_id in &market_ids {
                let fact = market_facts
                    .get(instrument_id)
                    .ok_or_else(|| request_failure(observation, "market fact missing"))?;
                if watchlist.contains(instrument_id)
                    && (held.contains(instrument_id)
                        || active_orders.contains(instrument_id)
                        || fact.participant_covered)
                    && (group_keys.contains_key(instrument_id) || held.contains(instrument_id))
                {
                    sorted_market_ids.push(instrument_id.clone());
                }
            }
        }
        AssetFilter::Stocks => {
            for instrument_id in &market_ids {
                let fact = market_facts
                    .get(instrument_id)
                    .ok_or_else(|| request_failure(observation, "market fact missing"))?;
                let stock_held = held.contains(instrument_id);
                if (group_keys.contains_key(instrument_id) || stock_held)
                    && (stock_held
                        || active_orders.contains(instrument_id)
                        || fact.participant_covered)
                {
                    sorted_market_ids.push(instrument_id.clone());
                }
            }
        }
        AssetFilter::Futures => {}
        AssetFilter::Positions => {
            for instrument_id in &market_ids {
                if held.contains(instrument_id) {
                    sorted_market_ids.push(instrument_id.clone());
                }
            }
        }
    }
    if matches!(asset_filter, AssetFilter::Stocks | AssetFilter::Watchlist)
        && !catalog.entries().is_empty()
    {
        collapse_catalog_duplicates(
            &mut sorted_market_ids,
            &company_infos,
            &group_keys,
            &held,
            &active_orders,
            request.selected_instrument_id.as_deref(),
        );
    }
    sort_market_ids(
        &mut sorted_market_ids,
        &market_facts,
        &company_infos,
        request.group_by_faction,
        market_sort,
    );

    let screener_filtered_ids = sorted_market_ids
        .iter()
        .filter(|instrument_id| {
            request
                .market_sector_filter
                .as_deref()
                .is_none_or(|sector| {
                    instrument_sector_key(instrument_id, &company_infos, &metadata) == sector
                })
        })
        .cloned()
        .collect::<Vec<_>>();
    let sector_aggregates =
        build_sector_aggregates(&sorted_market_ids, &market_facts, &company_infos, &metadata)?;
    let sector_breadth_rows =
        build_sector_breadth_rows(&market_ids, &market_facts, &company_infos, &metadata);
    let market_returns = build_market_returns(&market_ids, &market_facts);
    let screener_rows = build_screener_rows(
        &screener_filtered_ids,
        &market_facts,
        &company_infos,
        &held,
        &active_orders,
    );
    let market_breadth = build_market_breadth(&sorted_market_ids, &market_facts);
    let screener_breadth = build_market_breadth(&screener_filtered_ids, &market_facts);
    let (best_period_instrument_id, worst_period_instrument_id) =
        best_and_worst_period_performers(&sorted_market_ids, &market_facts);

    let company_instrument_ids = build_company_instrument_ids(
        &market_ids,
        &company_infos,
        &group_keys,
        &held,
        &metadata,
        request,
        company_status_filter,
    );
    let unfiltered_catalog_candidate_ids = build_company_catalog_candidates(
        catalog,
        &company_infos,
        &catalog_metadata,
        request,
        None,
        observation,
        true,
    )?;
    let company_catalog_candidate_ids = build_company_catalog_candidates(
        catalog,
        &company_infos,
        &catalog_metadata,
        request,
        company_status_filter,
        observation,
        false,
    )?;
    let company_faction_filter_ids = build_company_faction_filter_ids(
        &company_infos,
        &unfiltered_catalog_candidate_ids,
        &metadata,
        &catalog_metadata,
        catalog,
    );
    let company_industry_filter_ids = build_company_industry_filter_ids(&company_infos, &metadata);
    let company_filter_summary_parts = build_filter_summary_parts(request);
    let company_filters_active = !request.company_search_query.trim().is_empty()
        || request.company_faction_filter_id.is_some()
        || request.company_industry_filter_id.is_some()
        || company_status_filter.is_some();
    let mut company_selection_keys = company_instrument_ids
        .iter()
        .map(|instrument_id| format!("instrument:{instrument_id}"))
        .collect::<Vec<_>>();
    company_selection_keys.extend(
        company_catalog_candidate_ids
            .iter()
            .map(|company_id| format!("catalog:{company_id}")),
    );

    Ok(ProjectionResult {
        schema_version: SCHEMA_VERSION,
        status: STATUS_PROJECTED,
        diagnostic_code: None,
        sorted_market_ids,
        held_instrument_ids: held.iter().cloned().collect(),
        active_order_instrument_ids: active_orders.iter().cloned().collect(),
        catalog_backed_instrument_ids: group_keys.keys().cloned().collect(),
        economic_coverage_instrument_ids: market_facts
            .values()
            .filter(|value| value.participant_covered)
            .map(|value| value.instrument_id.clone())
            .collect(),
        company_instrument_ids,
        company_selection_keys,
        company_catalog_candidate_ids,
        company_faction_filter_ids,
        company_industry_filter_ids,
        company_filters_active,
        company_filter_summary_parts,
        screener_filtered_ids,
        screener_rows,
        sector_aggregates,
        sector_breadth_rows,
        market_returns,
        market_breadth,
        screener_breadth,
        has_best_period_performer: best_period_instrument_id.is_some(),
        best_period_instrument_id: best_period_instrument_id.unwrap_or_default(),
        has_worst_period_performer: worst_period_instrument_id.is_some(),
        worst_period_instrument_id: worst_period_instrument_id.unwrap_or_default(),
    })
}

#[derive(Clone, Copy)]
enum AssetFilter {
    Watchlist,
    Stocks,
    Futures,
    Positions,
}

#[derive(Clone, Copy)]
enum MarketSort {
    Change,
    MarketCap,
}

fn parse_asset_filter(value: &str) -> Option<AssetFilter> {
    match value {
        "WATCHLIST" => Some(AssetFilter::Watchlist),
        "STOCKS" => Some(AssetFilter::Stocks),
        "FUTURES" => Some(AssetFilter::Futures),
        "POSITIONS" => Some(AssetFilter::Positions),
        _ => None,
    }
}

fn parse_market_sort(value: &str) -> Option<MarketSort> {
    match value {
        "CHANGE" => Some(MarketSort::Change),
        "MARKET_CAP" => Some(MarketSort::MarketCap),
        _ => None,
    }
}

fn parse_lifecycle(value: &str) -> Result<InstrumentLifecycle, &'static str> {
    match value {
        "ACTIVE" => Ok(InstrumentLifecycle::Active),
        "SUSPENDED" => Ok(InstrumentLifecycle::Suspended),
        "DELIST_PENDING" => Ok(InstrumentLifecycle::DelistPending),
        "SETTLED" => Ok(InstrumentLifecycle::Settled),
        _ => Err("companyStatusFilter is unknown"),
    }
}

fn build_metadata_map(
    values: &[InstrumentMetadata],
    observation: &Observation,
) -> Result<BTreeMap<String, InstrumentMetadata>, LiveFailure> {
    let mut result = BTreeMap::new();
    for value in values {
        if value.instrument_id.trim().is_empty() {
            return Err(request_failure(
                observation,
                "instrument metadata id is empty",
            ));
        }
        if result
            .insert(value.instrument_id.clone(), value.clone())
            .is_some()
        {
            return Err(request_failure(
                observation,
                "duplicate instrument metadata",
            ));
        }
    }
    Ok(result)
}

fn build_catalog_metadata_map(
    values: &[CatalogMetadata],
    observation: &Observation,
) -> Result<BTreeMap<String, CatalogMetadata>, LiveFailure> {
    let mut result = BTreeMap::new();
    for value in values {
        if value.company_id.trim().is_empty() {
            return Err(request_failure(observation, "catalog metadata id is empty"));
        }
        if result
            .insert(value.company_id.clone(), value.clone())
            .is_some()
        {
            return Err(request_failure(observation, "duplicate catalog metadata"));
        }
    }
    Ok(result)
}

fn collect_company_infos(
    committed: &super::LiveCommittedStateV1,
) -> Result<BTreeMap<String, CompanyInfo>, LiveFailure> {
    let Some(shared) = committed.company_day.as_deref() else {
        return Ok(BTreeMap::new());
    };
    let mut result = BTreeMap::new();
    for state in shared.domain.lifecycle().state_values() {
        let instrument_id = super::host_view::company_instrument_id(state.identity().company_id());
        if !committed.market.view().contains_instrument(&instrument_id) {
            continue;
        }
        result.insert(
            instrument_id,
            CompanyInfo {
                company_id: state.identity().company_id().to_owned(),
                faction_id: state.identity().faction_id().to_owned(),
                normalized_sector: state.identity().normalized_sector().to_owned(),
                lifecycle: state.instrument_lifecycle(),
                identity: state.identity().clone(),
            },
        );
    }
    Ok(result)
}

fn collect_public_group_keys(
    companies: &BTreeMap<String, CompanyInfo>,
    catalog: &[sxb_application::CompanyCatalogEligibilityEntryV1],
    observation: &Observation,
) -> Result<BTreeMap<String, String>, LiveFailure> {
    // 只有目录条目覆盖的势力/行业才获得公开主体键；目录外势力的市场不会冒充可交易股票。
    let mut result = BTreeMap::new();
    for (instrument_id, company) in companies {
        let identity = sxb_application::CompanyCatalogEligibilityIdentityV1 {
            company_id: company.company_id.clone(),
            faction_id: company.faction_id.clone(),
            normalized_sector: company.normalized_sector.clone(),
        };
        let key = company_catalog_public_group_key(catalog, &identity)
            .map_err(|error| request_failure(observation, error.diagnostic_code()))?;
        if let Some(key) = key {
            result.insert(instrument_id.clone(), key);
        }
    }
    Ok(result)
}

fn period_return(
    history: &sxb_application::LiveMarketPriceHistoryV1,
    instrument_id: &str,
    day_id: u64,
    display_price_raw: i64,
    period: MarketPerformancePeriodV1,
) -> ReturnFact {
    let Ok(current_day) = i64::try_from(day_id) else {
        return unavailable_return(display_price_raw);
    };
    let limit = usize::try_from(period.history_sample_limit()).unwrap_or(usize::MAX);
    let Ok(all_samples) = history.read_samples_before(instrument_id, None, limit) else {
        return unavailable_return(display_price_raw);
    };
    let mut samples = Vec::with_capacity(all_samples.len());
    for sample in &all_samples {
        let Ok(day) = i64::try_from(sample.day_id()) else {
            return unavailable_return(display_price_raw);
        };
        let Ok(tick) = i64::try_from(sample.tick()) else {
            return unavailable_return(display_price_raw);
        };
        let Ok(value) = MarketPeriodPriceSampleV1::new(day, tick, sample.price_raw()) else {
            return unavailable_return(display_price_raw);
        };
        samples.push(value);
    }
    let reference =
        market_period_reference_price_raw(&samples, current_day, period.lookback_days())
            .ok()
            .flatten()
            .filter(|value| *value > 0);
    match reference {
        Some(reference) => presentation_return(display_price_raw, Some(reference)),
        None => insufficient_return(display_price_raw),
    }
}

fn session_return(
    history: &sxb_application::LiveMarketPriceHistoryV1,
    instrument_id: &str,
    day_id: u64,
    display_price_raw: i64,
) -> ReturnFact {
    let mut earliest_tick = u64::MAX;
    let mut open_price = None;
    let Ok(all_samples) = history.read_samples_before(instrument_id, None, 5_000) else {
        return insufficient_return(display_price_raw);
    };
    for sample in &all_samples {
        if sample.day_id() == day_id && sample.tick() < earliest_tick {
            earliest_tick = sample.tick();
            open_price = Some(sample.price_raw());
        }
    }
    match open_price {
        Some(value) if earliest_tick == 0 && value > 0 => {
            presentation_return(display_price_raw, Some(value))
        }
        _ => insufficient_return(display_price_raw),
    }
}

fn previous_clean_mark(
    history: &sxb_application::LiveMarketPriceHistoryV1,
    instrument_id: &str,
) -> Option<i64> {
    let samples = history.read_samples_before(instrument_id, None, 2).ok()?;
    samples
        .len()
        .checked_sub(2)
        .map(|index| samples[index].price_raw())
}

fn presentation_return(display_price_raw: i64, reference_price_raw: Option<i64>) -> ReturnFact {
    let Some(reference_price_raw) = reference_price_raw else {
        return insufficient_return(display_price_raw);
    };
    match project_market_return_presentation(
        display_price_raw,
        Some(reference_price_raw),
        RETURN_AVAILABLE,
    ) {
        Ok(value) => return_fact(value),
        Err(_) => unavailable_return(display_price_raw),
    }
}

fn return_fact(value: MarketReturnPresentationV1) -> ReturnFact {
    let status = value.status().as_str();
    ReturnFact {
        status,
        display_price_raw: value.display_price_raw(),
        reference_price_raw: value.reference_price_raw(),
        change_ppm: value.change_ppm(),
        tone: tone_for(status, value.change_ppm()),
    }
}

fn insufficient_return(display_price_raw: i64) -> ReturnFact {
    ReturnFact {
        status: RETURN_PENDING,
        display_price_raw,
        reference_price_raw: None,
        change_ppm: None,
        tone: TONE_MUTED,
    }
}

fn unavailable_return(display_price_raw: i64) -> ReturnFact {
    ReturnFact {
        status: RETURN_FAILED,
        display_price_raw,
        reference_price_raw: None,
        change_ppm: None,
        tone: TONE_MUTED,
    }
}

fn tone_for(status: &str, change_ppm: Option<i64>) -> &'static str {
    if status != RETURN_AVAILABLE {
        return TONE_MUTED;
    }
    match change_ppm {
        Some(value) if value > 0 => TONE_POSITIVE,
        Some(value) if value < 0 => TONE_NEGATIVE,
        Some(_) => TONE_TEXT,
        None => TONE_MUTED,
    }
}

fn collapse_catalog_duplicates(
    instrument_ids: &mut Vec<String>,
    companies: &BTreeMap<String, CompanyInfo>,
    group_keys: &BTreeMap<String, String>,
    held: &BTreeSet<String>,
    active_orders: &BTreeSet<String>,
    selected: Option<&str>,
) {
    // 同一目录主体若有历史遗留的多个工具，只折叠没有任何账务或选择证据的重复项；
    // 持仓、活动订单和当前选择必须全部保留，避免用户无法管理旧仓位或跳转。
    let mut groups: BTreeMap<String, Vec<String>> = BTreeMap::new();
    for instrument_id in instrument_ids.iter() {
        if let Some(key) = group_keys.get(instrument_id) {
            groups
                .entry(key.clone())
                .or_default()
                .push(instrument_id.clone());
        }
    }
    let mut retained = BTreeSet::new();
    for group in groups.values().filter(|group| group.len() > 1) {
        let required = group
            .iter()
            .filter(|instrument_id| {
                selected == Some(instrument_id.as_str())
                    || held.contains(*instrument_id)
                    || active_orders.contains(*instrument_id)
            })
            .cloned()
            .collect::<Vec<_>>();
        if required.is_empty() {
            if let Some(first) = group.first() {
                retained.insert(first.clone());
            }
        } else {
            retained.extend(required);
        }
    }
    instrument_ids.retain(|instrument_id| {
        if !companies.contains_key(instrument_id) {
            return false;
        }
        let Some(key) = group_keys.get(instrument_id) else {
            return true;
        };
        groups
            .get(key)
            .is_none_or(|group| group.len() <= 1 || retained.contains(instrument_id))
    });
}

fn sort_market_ids(
    instrument_ids: &mut [String],
    facts: &BTreeMap<String, MarketFact>,
    companies: &BTreeMap<String, CompanyInfo>,
    group_by_faction: bool,
    market_sort: MarketSort,
) {
    instrument_ids.sort_by(|left, right| {
        if group_by_faction {
            let left_faction = companies
                .get(left)
                .map(|value| value.faction_id.to_lowercase())
                .unwrap_or_default();
            let right_faction = companies
                .get(right)
                .map(|value| value.faction_id.to_lowercase())
                .unwrap_or_default();
            let order = left_faction.cmp(&right_faction);
            if order != std::cmp::Ordering::Equal {
                return order;
            }
        }
        let order = match market_sort {
            MarketSort::MarketCap => facts
                .get(right)
                .and_then(|value| value.market_cap_minor_units)
                .unwrap_or(0)
                .cmp(
                    &facts
                        .get(left)
                        .and_then(|value| value.market_cap_minor_units)
                        .unwrap_or(0),
                ),
            MarketSort::Change => facts
                .get(right)
                .map(MarketFact::period_score)
                .unwrap_or(f64::NEG_INFINITY)
                .partial_cmp(
                    &facts
                        .get(left)
                        .map(MarketFact::period_score)
                        .unwrap_or(f64::NEG_INFINITY),
                )
                .unwrap_or(std::cmp::Ordering::Equal),
        };
        order.then_with(|| left.cmp(right))
    });
}

fn instrument_sector_key(
    instrument_id: &str,
    companies: &BTreeMap<String, CompanyInfo>,
    metadata: &BTreeMap<String, InstrumentMetadata>,
) -> String {
    companies
        .get(instrument_id)
        .map(|value| value.normalized_sector.clone())
        .or_else(|| {
            metadata
                .get(instrument_id)
                .map(|value| value.sector_id.clone())
                .filter(|value| !value.trim().is_empty())
        })
        .unwrap_or_else(|| "SXB".to_owned())
}

fn instrument_sector_name(
    instrument_id: &str,
    companies: &BTreeMap<String, CompanyInfo>,
    metadata: &BTreeMap<String, InstrumentMetadata>,
) -> String {
    let key = instrument_sector_key(instrument_id, companies, metadata);
    metadata
        .get(instrument_id)
        .map(|value| value.sector_display_name.clone())
        .filter(|value| !value.trim().is_empty())
        .unwrap_or(key)
}

fn instrument_display_name(
    instrument_id: &str,
    metadata: &BTreeMap<String, InstrumentMetadata>,
) -> String {
    metadata
        .get(instrument_id)
        .map(|value| value.display_name.clone())
        .filter(|value| !value.trim().is_empty())
        .unwrap_or_else(|| instrument_id.to_owned())
}

fn build_sector_aggregates(
    instrument_ids: &[String],
    facts: &BTreeMap<String, MarketFact>,
    companies: &BTreeMap<String, CompanyInfo>,
    metadata: &BTreeMap<String, InstrumentMetadata>,
) -> Result<Vec<SectorAggregateView>, LiveFailure> {
    let mut sectors: BTreeMap<String, SectorAccumulator> = BTreeMap::new();
    for instrument_id in instrument_ids {
        let sector_id = instrument_sector_key(instrument_id, companies, metadata);
        let name = metadata
            .get(instrument_id)
            .map(|value| value.sector_display_name.clone())
            .filter(|value| !value.trim().is_empty())
            .unwrap_or_else(|| {
                if sector_id.eq_ignore_ascii_case("SXB") {
                    "SXB".to_owned()
                } else {
                    sector_id.clone()
                }
            });
        let entry = sectors
            .entry(sector_id.clone())
            .or_insert_with(|| SectorAccumulator::new(sector_id.clone(), name));
        let summary = facts.get(instrument_id).map(|value| &value.period);
        if facts.contains_key(instrument_id) {
            entry.add(instrument_id, summary);
        } else {
            entry.add(instrument_id, None);
        }
    }
    let mut result = sectors
        .into_values()
        .map(|value| {
            let has_change = value.has_change();
            let average_ppm = value.average_ppm();
            let intensity = if has_change {
                ((average_ppm.abs() as f64) / 60_000.0).clamp(0.0, 1.0) as f32
            } else {
                0.0
            };
            SectorAggregateView {
                sector_id: value.sector_id,
                name: value.name,
                has_change,
                average_ppm,
                intensity,
                tone: if !has_change {
                    TONE_MUTED.to_owned()
                } else if average_ppm > 0 {
                    TONE_POSITIVE.to_owned()
                } else if average_ppm < 0 {
                    TONE_NEGATIVE.to_owned()
                } else {
                    TONE_TEXT.to_owned()
                },
                advancing: value.advancing,
                declining: value.declining,
                unchanged: value.unchanged,
                pending: value.pending,
                failed: value.failed,
                has_leader: value.leader_change_ppm.is_some(),
                leader_instrument_id: value.leader_instrument_id,
                leader_change_ppm: value.leader_change_ppm.unwrap_or(0),
            }
        })
        .collect::<Vec<_>>();
    result.sort_by(|left, right| {
        right
            .average_ppm
            .abs()
            .cmp(&left.average_ppm.abs())
            .then_with(|| left.name.cmp(&right.name))
    });
    Ok(result)
}

fn build_sector_breadth_rows(
    market_ids: &[String],
    facts: &BTreeMap<String, MarketFact>,
    companies: &BTreeMap<String, CompanyInfo>,
    metadata: &BTreeMap<String, InstrumentMetadata>,
) -> Vec<SectorBreadthRow> {
    let mut rows: BTreeMap<String, BreadthAccumulator> = BTreeMap::new();
    for instrument_id in market_ids {
        let name = instrument_sector_name(instrument_id, companies, metadata);
        let row = rows
            .entry(name.clone())
            .or_insert_with(|| BreadthAccumulator {
                name,
                delta_sum: 0.0,
                previous_sum: 0.0,
                has_change: false,
            });
        let Some(fact) = facts.get(instrument_id) else {
            continue;
        };
        if fact.period.status == RETURN_AVAILABLE {
            if let Some(reference) = fact.period.reference_price_raw.filter(|value| *value > 0) {
                if let Some(delta) = fact.display_price_raw.checked_sub(reference) {
                    row.add(delta, reference);
                }
            }
        } else if let Some(previous) = fact.previous_clean_mark_raw.filter(|value| *value > 0) {
            if let Some(delta) = fact.display_price_raw.checked_sub(previous) {
                row.add(delta, previous);
            }
        }
    }
    rows.into_values()
        .map(|value| SectorBreadthRow {
            name: value.name,
            has_change: value.has_change,
            average_ratio: if value.previous_sum == 0.0 {
                0.0
            } else {
                value.delta_sum / value.previous_sum
            },
        })
        .collect()
}

fn build_market_returns(
    market_ids: &[String],
    facts: &BTreeMap<String, MarketFact>,
) -> Vec<MarketReturnView> {
    market_ids
        .iter()
        .filter_map(|instrument_id| facts.get(instrument_id))
        .map(|fact| MarketReturnView {
            instrument_id: fact.instrument_id.clone(),
            status: fact.period.status.to_owned(),
            display_price_raw: fact.display_price_raw,
            reference_price_raw: fact.period.reference_price_raw,
            change_ppm: fact.period.change_ppm,
            tone: fact.period.tone.to_owned(),
            session_status: fact.session.status.to_owned(),
            session_reference_price_raw: fact.session.reference_price_raw,
            session_change_ppm: fact.session.change_ppm,
            session_tone: fact.session.tone.to_owned(),
            previous_clean_mark_raw: fact.previous_clean_mark_raw,
            market_cap_minor_units: fact.market_cap_minor_units,
        })
        .collect()
}

fn build_market_breadth(
    instrument_ids: &[String],
    facts: &BTreeMap<String, MarketFact>,
) -> BreadthView {
    let mut result = BreadthView::default();
    for instrument_id in instrument_ids {
        let Some(fact) = facts.get(instrument_id) else {
            result.failed = result.failed.saturating_add(1);
            continue;
        };
        match fact.period.status {
            RETURN_AVAILABLE => match fact.period.change_ppm {
                Some(change) if change > 0 => {
                    result.advancing = result.advancing.saturating_add(1);
                }
                Some(change) if change < 0 => {
                    result.declining = result.declining.saturating_add(1);
                }
                Some(_) => {
                    result.unchanged = result.unchanged.saturating_add(1);
                }
                None => {
                    result.failed = result.failed.saturating_add(1);
                }
            },
            RETURN_PENDING => {
                result.pending = result.pending.saturating_add(1);
            }
            RETURN_FAILED => {
                result.failed = result.failed.saturating_add(1);
            }
            _ => {
                result.failed = result.failed.saturating_add(1);
            }
        }
    }
    result
}

fn best_and_worst_period_performers(
    instrument_ids: &[String],
    facts: &BTreeMap<String, MarketFact>,
) -> (Option<String>, Option<String>) {
    let mut best: Option<(i64, String)> = None;
    let mut worst: Option<(i64, String)> = None;
    for instrument_id in instrument_ids {
        let Some(fact) = facts.get(instrument_id) else {
            continue;
        };
        if fact.period.status != RETURN_AVAILABLE {
            continue;
        }
        let Some(change_ppm) = fact.period.change_ppm else {
            continue;
        };
        if best
            .as_ref()
            .is_none_or(|(current, _)| change_ppm > *current)
        {
            best = Some((change_ppm, instrument_id.clone()));
        }
        if worst
            .as_ref()
            .is_none_or(|(current, _)| change_ppm < *current)
        {
            worst = Some((change_ppm, instrument_id.clone()));
        }
    }
    (best.map(|(_, id)| id), worst.map(|(_, id)| id))
}

fn build_screener_rows(
    instrument_ids: &[String],
    facts: &BTreeMap<String, MarketFact>,
    companies: &BTreeMap<String, CompanyInfo>,
    held: &BTreeSet<String>,
    active_orders: &BTreeSet<String>,
) -> Vec<ScreenerRow> {
    instrument_ids
        .iter()
        .filter_map(|instrument_id| facts.get(instrument_id))
        .map(|fact| ScreenerRow {
            instrument_id: fact.instrument_id.clone(),
            instrument_status: fact.instrument_status.persisted_name().to_owned(),
            held: held.contains(&fact.instrument_id),
            active_order: active_orders.contains(&fact.instrument_id),
            has_company: companies.contains_key(&fact.instrument_id),
            return_status: fact.period.status.to_owned(),
            change_ppm: fact.period.change_ppm,
            market_cap_minor_units: fact.market_cap_minor_units,
            tone: fact.period.tone.to_owned(),
        })
        .collect()
}

fn build_company_instrument_ids(
    market_ids: &[String],
    companies: &BTreeMap<String, CompanyInfo>,
    group_keys: &BTreeMap<String, String>,
    held: &BTreeSet<String>,
    metadata: &BTreeMap<String, InstrumentMetadata>,
    request: &ProjectionRequest,
    status_filter: Option<InstrumentLifecycle>,
) -> Vec<String> {
    // 公司研究页比行情列表更宽：目录内公司即使已停牌或暂无经济覆盖也要可检索和点击查看。
    let query = request.company_search_query.trim().to_lowercase();
    let mut result = Vec::new();
    for instrument_id in market_ids {
        let Some(company) = companies.get(instrument_id) else {
            continue;
        };
        if !group_keys.contains_key(instrument_id) && !held.contains(instrument_id) {
            continue;
        }
        if let Some(filter) = request.company_faction_filter_id.as_deref() {
            if !company.faction_id.eq_ignore_ascii_case(filter) {
                continue;
            }
        }
        if let Some(filter) = request.company_industry_filter_id.as_deref() {
            if !company.normalized_sector.eq_ignore_ascii_case(filter) {
                continue;
            }
        }
        if let Some(filter) = status_filter {
            if company.lifecycle != filter {
                continue;
            }
        }
        if !query.is_empty() {
            let name = instrument_display_name(instrument_id, metadata);
            let faction = metadata
                .get(instrument_id)
                .map(|value| value.faction_display_name.clone())
                .unwrap_or_else(|| company.faction_id.clone());
            let sector = metadata
                .get(instrument_id)
                .map(|value| value.sector_display_name.clone())
                .unwrap_or_else(|| company.normalized_sector.clone());
            let haystack = format!("{name} {faction} {sector}").to_lowercase();
            if !haystack.contains(&query) {
                continue;
            }
        }
        result.push(instrument_id.clone());
    }
    result.sort_by(|left, right| {
        instrument_display_name(left, metadata)
            .to_lowercase()
            .cmp(&instrument_display_name(right, metadata).to_lowercase())
            .then_with(|| left.cmp(right))
    });
    result
}

fn build_company_catalog_candidates(
    catalog: &CompanyCatalogV1,
    companies: &BTreeMap<String, CompanyInfo>,
    catalog_metadata: &BTreeMap<String, CatalogMetadata>,
    request: &ProjectionRequest,
    status_filter: Option<InstrumentLifecycle>,
    observation: &Observation,
    unfiltered: bool,
) -> Result<Vec<String>, LiveFailure> {
    if (!unfiltered && status_filter.is_some()) || catalog.entries().is_empty() {
        return Ok(Vec::new());
    }
    let entries = catalog
        .entries()
        .iter()
        .map(catalog_entry_request)
        .collect::<Vec<_>>();
    let identities = companies
        .values()
        .map(company_candidate_identity)
        .collect::<Result<Vec<_>, _>>()
        .map_err(|message| request_failure(observation, message))?;
    let candidate_ids = company_catalog_candidates(&entries, &identities)
        .map_err(|error| request_failure(observation, error.diagnostic_code()))?;
    let visible = request
        .visible_faction_ids
        .iter()
        .map(|value| value.to_lowercase())
        .collect::<BTreeSet<_>>();
    let query = request.company_search_query.trim().to_lowercase();
    let industry_category = request
        .company_industry_filter_id
        .as_deref()
        .map(resolve_company_category);
    let mut result = Vec::new();
    for company_id in candidate_ids {
        let entry = catalog
            .find_by_company_id(&company_id)
            .ok_or_else(|| request_failure(observation, "candidate catalog entry missing"))?;
        if !unfiltered && !visible.contains(&entry.faction_id().to_lowercase()) {
            continue;
        }
        if !unfiltered {
            if let Some(filter) = request.company_faction_filter_id.as_deref() {
                if !entry.faction_id().eq_ignore_ascii_case(filter) {
                    continue;
                }
            }
            if let Some(category) = industry_category.as_deref() {
                if !entry.category_id().eq_ignore_ascii_case(category) {
                    continue;
                }
            }
        }
        let metadata = catalog_metadata.get(&company_id).ok_or_else(|| {
            request_failure(
                observation,
                "catalog metadata is missing for a visible candidate",
            )
        })?;
        if !unfiltered && !query.is_empty() {
            let haystack = format!(
                "{} {} {}",
                metadata.display_name,
                metadata.faction_display_name,
                metadata.category_display_name
            )
            .to_lowercase();
            if !haystack.contains(&query) {
                continue;
            }
        }
        result.push(company_id);
    }
    result.sort_by(|left, right| {
        catalog_metadata
            .get(left)
            .map(|value| value.display_name.to_lowercase())
            .unwrap_or_default()
            .cmp(
                &catalog_metadata
                    .get(right)
                    .map(|value| value.display_name.to_lowercase())
                    .unwrap_or_default(),
            )
            .then_with(|| left.cmp(right))
    });
    Ok(result)
}

fn catalog_entry_request(entry: &CompanyCatalogEntryV1) -> CompanyCandidateCatalogEntryV1 {
    CompanyCandidateCatalogEntryV1 {
        company_id: entry.company_id().to_owned(),
        profile_id: entry.profile_id().to_owned(),
        source_mod_id: entry.source_mod_id().to_owned(),
        faction_id: entry.faction_id().to_owned(),
        category_id: entry.category_id().to_owned(),
        runtime_state: entry.runtime_state().to_owned(),
    }
}

fn company_candidate_identity(
    company: &CompanyInfo,
) -> Result<CompanyCandidateIdentityV1, &'static str> {
    let identity = &company.identity;
    let aggregation_kind = match identity.aggregation_kind() {
        CompanyAggregationKindV1::FactionSectorConsortium => {
            CompanyIdentityAggregationKindV1::FactionSectorConsortium
        }
        CompanyAggregationKindV1::IndependentMarketCompany => {
            CompanyIdentityAggregationKindV1::IndependentMarketCompany
        }
        CompanyAggregationKindV1::CatalogPortableCompany => {
            CompanyIdentityAggregationKindV1::CatalogPortableCompany
        }
    };
    let catalog_origin = identity
        .catalog_origin()
        .map(|origin| CompanyCatalogOriginV1 {
            source_mod_id: origin.source_mod_id().to_owned(),
            faction_id: origin.faction_id().to_owned(),
            category_id: origin.category_id().to_owned(),
            profile_id: origin.profile_id().to_owned(),
        });
    Ok(CompanyCandidateIdentityV1 {
        company_id: company.company_id.clone(),
        aggregation_kind,
        faction_id: company.faction_id.clone(),
        normalized_sector: company.normalized_sector.clone(),
        independent_market_id: identity.independent_market_id().map(str::to_owned),
        catalog_origin,
    })
}

fn resolve_company_category(sector_id: &str) -> String {
    let value = sector_id.trim().to_lowercase();
    if matches!(
        value.as_str(),
        "civil" | "resources" | "industry" | "medical_research" | "frontier"
    ) {
        return value;
    }
    if matches!(
        value.as_str(),
        "agriculture"
            | "aquaculture"
            | "consumer_goods"
            | "commercial_services"
            | "logistics"
            | "population"
    ) {
        return "civil".to_owned();
    }
    if matches!(value.as_str(), "mining" | "refining" | "energy_processing") {
        return "resources".to_owned();
    }
    if matches!(
        value.as_str(),
        "heavy_industry" | "defense" | "planetary_infrastructure"
    ) {
        return "industry".to_owned();
    }
    if matches!(value.as_str(), "life_sciences" | "research_services") {
        return "medical_research".to_owned();
    }
    "frontier".to_owned()
}

fn build_company_faction_filter_ids(
    companies: &BTreeMap<String, CompanyInfo>,
    candidate_ids: &[String],
    metadata: &BTreeMap<String, InstrumentMetadata>,
    catalog_metadata: &BTreeMap<String, CatalogMetadata>,
    catalog: &CompanyCatalogV1,
) -> Vec<String> {
    let mut ids = BTreeSet::new();
    for company in companies.values() {
        ids.insert(company.faction_id.clone());
    }
    for company_id in candidate_ids {
        if let Some(entry) = catalog.find_by_company_id(company_id) {
            ids.insert(entry.faction_id().to_owned());
        }
    }
    let mut result = ids.into_iter().collect::<Vec<_>>();
    result.sort_by(|left, right| {
        let left_name = metadata
            .values()
            .find(|value| value.faction_id.eq_ignore_ascii_case(left))
            .map(|value| value.faction_display_name.clone())
            .or_else(|| {
                catalog
                    .entries()
                    .iter()
                    .find(|entry| entry.faction_id().eq_ignore_ascii_case(left))
                    .and_then(|entry| catalog_metadata.get(entry.company_id()))
                    .map(|value| value.faction_display_name.clone())
            })
            .unwrap_or_else(|| left.clone());
        let right_name = metadata
            .values()
            .find(|value| value.faction_id.eq_ignore_ascii_case(right))
            .map(|value| value.faction_display_name.clone())
            .or_else(|| {
                catalog
                    .entries()
                    .iter()
                    .find(|entry| entry.faction_id().eq_ignore_ascii_case(right))
                    .and_then(|entry| catalog_metadata.get(entry.company_id()))
                    .map(|value| value.faction_display_name.clone())
            })
            .unwrap_or_else(|| right.clone());
        left_name
            .to_lowercase()
            .cmp(&right_name.to_lowercase())
            .then_with(|| left.cmp(right))
    });
    result
}

fn build_company_industry_filter_ids(
    companies: &BTreeMap<String, CompanyInfo>,
    metadata: &BTreeMap<String, InstrumentMetadata>,
) -> Vec<String> {
    let mut ids = companies
        .values()
        .map(|value| value.normalized_sector.clone())
        .collect::<BTreeSet<_>>()
        .into_iter()
        .collect::<Vec<_>>();
    ids.sort_by(|left, right| {
        let left_name = metadata
            .values()
            .find(|value| value.sector_id.eq_ignore_ascii_case(left))
            .map(|value| value.sector_display_name.clone())
            .unwrap_or_else(|| left.clone());
        let right_name = metadata
            .values()
            .find(|value| value.sector_id.eq_ignore_ascii_case(right))
            .map(|value| value.sector_display_name.clone())
            .unwrap_or_else(|| right.clone());
        left_name
            .to_lowercase()
            .cmp(&right_name.to_lowercase())
            .then_with(|| left.cmp(right))
    });
    ids
}

fn build_filter_summary_parts(request: &ProjectionRequest) -> Vec<FilterSummaryPart> {
    let mut result = Vec::new();
    let query = request.company_search_query.trim();
    if !query.is_empty() {
        result.push(FilterSummaryPart {
            kind: "QUERY".to_owned(),
            value: query.to_owned(),
        });
    }
    if let Some(value) = request.company_faction_filter_id.as_deref() {
        result.push(FilterSummaryPart {
            kind: "FACTION".to_owned(),
            value: value.to_owned(),
        });
    }
    if let Some(value) = request.company_industry_filter_id.as_deref() {
        result.push(FilterSummaryPart {
            kind: "INDUSTRY".to_owned(),
            value: value.to_owned(),
        });
    }
    if let Some(value) = request.company_status_filter.as_deref() {
        result.push(FilterSummaryPart {
            kind: "STATUS".to_owned(),
            value: value.to_owned(),
        });
    }
    result
}

#[allow(clippy::arithmetic_side_effects)]
fn rounded_ppm(delta_sum: f64, previous_sum: f64) -> i64 {
    if previous_sum <= 0.0 {
        return 0;
    }
    let value = delta_sum / previous_sum * 1_000_000.0;
    (value + 0.5).floor() as i64
}

fn request_failure(observation: &Observation, message: impl Into<String>) -> LiveFailure {
    failure("SXB-LIVE-REQUEST", observation, message)
}

fn failure(
    code: &'static str,
    observation: &Observation,
    message: impl Into<String>,
) -> LiveFailure {
    LiveFailure::with_observation(code, observation.clone()).diagnostic_with(message)
}

// @sxb-wire-bindings-begin live_runtime_session_market.rs
#[path = "wire_generated/live_runtime_session_market.rs"]
mod _sxb_wire_generated_live_runtime_session_market;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_session_market::*;
// @sxb-wire-bindings-end live_runtime_session_market.rs

#[cfg(test)]
mod tests {
    use super::{
        best_and_worst_period_performers, build_market_breadth, build_sector_aggregates,
        build_sector_breadth_rows, collapse_catalog_duplicates, resolve_company_category,
        rounded_ppm, sort_market_ids, CompanyInfo, MarketFact, MarketSort, ReturnFact,
        SectorAccumulator,
    };
    use std::collections::{BTreeMap, BTreeSet};

    #[test]
    fn category_mapping_matches_company_catalog_contract() {
        assert_eq!(resolve_company_category(" Heavy_Industry "), "industry");
        assert_eq!(resolve_company_category("logistics"), "civil");
        assert_eq!(resolve_company_category("energy_processing"), "resources");
        assert_eq!(resolve_company_category("mod_industry"), "frontier");
    }

    #[test]
    fn sector_ppm_rounding_keeps_java_half_up_semantics() {
        assert_eq!(rounded_ppm(50.0, 10_000.0), 5_000);
        assert_eq!(rounded_ppm(0.5, 1_000_000.0), 1);
        assert_eq!(rounded_ppm(-0.5, 1_000_000.0), 0);
        assert_eq!(rounded_ppm(1.0, 0.0), 0);
    }

    fn company(id: &str, faction: &str, sector: &str) -> CompanyInfo {
        let identity = sxb_corporate::CompanyIdentityV1::new(
            sxb_corporate::CompanyAggregationKindV1::FactionSectorConsortium,
            faction.to_owned(),
            sector.to_owned(),
            None,
            1,
            "sxb.test".to_owned(),
        )
        .expect("company identity");
        CompanyInfo {
            company_id: id.to_owned(),
            faction_id: faction.to_owned(),
            normalized_sector: sector.to_owned(),
            lifecycle: sxb_corporate::InstrumentLifecycle::Active,
            identity,
        }
    }

    fn fact(id: &str, display: i64, reference: Option<i64>, change: Option<i64>) -> MarketFact {
        let status = if reference.is_some() {
            super::RETURN_AVAILABLE
        } else {
            super::RETURN_PENDING
        };
        let return_fact = ReturnFact {
            status,
            display_price_raw: display,
            reference_price_raw: reference,
            change_ppm: change,
            tone: super::tone_for(status, change),
        };
        MarketFact {
            instrument_id: id.to_owned(),
            instrument_status: sxb_market::InstrumentStatus::Active,
            display_price_raw: display,
            participant_covered: true,
            previous_clean_mark_raw: None,
            period: return_fact.clone(),
            session: return_fact,
            market_cap_minor_units: Some(display),
        }
    }

    #[test]
    fn stable_sort_uses_faction_then_change_then_instrument_id() {
        let mut facts = BTreeMap::new();
        facts.insert(
            "eq.b".to_owned(),
            fact("eq.b", 110, Some(100), Some(100_000)),
        );
        facts.insert(
            "eq.a".to_owned(),
            fact("eq.a", 110, Some(100), Some(100_000)),
        );
        facts.insert(
            "eq.c".to_owned(),
            fact("eq.c", 120, Some(100), Some(200_000)),
        );
        let mut companies = BTreeMap::new();
        companies.insert("eq.b".to_owned(), company("b", "FactionB", "industry"));
        companies.insert("eq.a".to_owned(), company("a", "FactionA", "industry"));
        companies.insert("eq.c".to_owned(), company("c", "FactionA", "industry"));
        let mut ids = vec!["eq.b".to_owned(), "eq.c".to_owned(), "eq.a".to_owned()];
        sort_market_ids(&mut ids, &facts, &companies, true, MarketSort::Change);
        assert_eq!(ids, vec!["eq.c", "eq.a", "eq.b"]);
    }

    #[test]
    fn duplicate_catalog_lanes_keep_required_lanes_or_first_stable_lane() {
        let mut companies = BTreeMap::new();
        companies.insert("eq.alpha".to_owned(), company("alpha", "CFU", "industry"));
        companies.insert("eq.beta".to_owned(), company("beta", "CFU", "industry"));
        let mut keys = BTreeMap::new();
        keys.insert(
            "eq.alpha".to_owned(),
            "catalog:cfu|industry|company".to_owned(),
        );
        keys.insert(
            "eq.beta".to_owned(),
            "catalog:cfu|industry|company".to_owned(),
        );
        let mut held = BTreeSet::new();
        let orders = BTreeSet::new();
        let mut ids = vec!["eq.alpha".to_owned(), "eq.beta".to_owned()];
        collapse_catalog_duplicates(&mut ids, &companies, &keys, &held, &orders, None);
        assert_eq!(ids, vec!["eq.alpha"]);

        held.insert("eq.beta".to_owned());
        let mut ids = vec!["eq.alpha".to_owned(), "eq.beta".to_owned()];
        collapse_catalog_duplicates(
            &mut ids,
            &companies,
            &keys,
            &held,
            &orders,
            Some("eq.alpha"),
        );
        assert_eq!(ids, vec!["eq.alpha", "eq.beta"]);
    }

    #[test]
    fn sector_aggregation_and_empty_universe_preserve_boundaries() {
        let empty = match build_sector_aggregates(
            &[],
            &BTreeMap::new(),
            &BTreeMap::new(),
            &BTreeMap::new(),
        ) {
            Ok(value) => value,
            Err(_) => panic!("empty aggregate must project"),
        };
        assert!(empty.is_empty());

        let mut accumulator = SectorAccumulator::new("industry".to_owned(), "Industry".to_owned());
        let summary = ReturnFact {
            status: super::RETURN_AVAILABLE,
            display_price_raw: 110,
            reference_price_raw: Some(100),
            change_ppm: Some(100_000),
            tone: super::TONE_POSITIVE,
        };
        accumulator.add("eq.a", Some(&summary));
        assert!(accumulator.has_change());
        assert_eq!(accumulator.average_ppm(), 100_000);
        assert_eq!(accumulator.advancing, 1);
        assert_eq!(accumulator.leader_instrument_id, "eq.a");
    }

    #[test]
    fn breadth_empty_market_set_is_empty() {
        let rows =
            build_sector_breadth_rows(&[], &BTreeMap::new(), &BTreeMap::new(), &BTreeMap::new());
        assert!(rows.is_empty());
        let breadth = build_market_breadth(&[], &BTreeMap::new());
        assert_eq!(breadth.advancing, 0);
        assert_eq!(breadth.declining, 0);
        assert_eq!(breadth.unchanged, 0);
        assert_eq!(breadth.pending, 0);
        assert_eq!(breadth.failed, 0);
        assert_eq!(
            best_and_worst_period_performers(&[], &BTreeMap::new()),
            (None, None)
        );
    }

    #[test]
    fn breadth_and_period_leaders_preserve_status_and_tie_semantics() {
        let mut facts = BTreeMap::new();
        facts.insert(
            "eq.a".to_owned(),
            fact("eq.a", 110, Some(100), Some(100_000)),
        );
        facts.insert(
            "eq.b".to_owned(),
            fact("eq.b", 110, Some(100), Some(100_000)),
        );
        facts.insert(
            "eq.c".to_owned(),
            fact("eq.c", 90, Some(100), Some(-100_000)),
        );
        facts.insert(
            "eq.d".to_owned(),
            fact("eq.d", 90, Some(100), Some(-100_000)),
        );
        facts.insert("eq.e".to_owned(), fact("eq.e", 100, Some(100), Some(0)));
        facts.insert("eq.pending".to_owned(), fact("eq.pending", 100, None, None));
        let mut failed = fact("eq.failed", 100, Some(100), Some(0));
        failed.period.status = super::RETURN_FAILED;
        failed.period.change_ppm = None;
        facts.insert("eq.failed".to_owned(), failed);
        let ids = vec![
            "eq.a".to_owned(),
            "eq.b".to_owned(),
            "eq.c".to_owned(),
            "eq.d".to_owned(),
            "eq.e".to_owned(),
            "eq.pending".to_owned(),
            "eq.failed".to_owned(),
            "eq.missing".to_owned(),
        ];
        let breadth = build_market_breadth(&ids, &facts);
        assert_eq!(breadth.advancing, 2);
        assert_eq!(breadth.declining, 2);
        assert_eq!(breadth.unchanged, 1);
        assert_eq!(breadth.pending, 1);
        assert_eq!(breadth.failed, 2);
        assert_eq!(
            best_and_worst_period_performers(&ids, &facts),
            (Some("eq.a".to_owned()), Some("eq.c".to_owned()))
        );
    }

    #[test]
    fn abi_148_empty_projection_is_closed_and_fenced() {
        let initialized: serde_json::Value =
            serde_json::from_str(&super::super::initialize_test_fixture()).expect("fixture JSON");
        let handle_id = initialized["handleId"].as_u64().expect("fixture handle");
        let request = super::ProjectionRequest {
            schema_version: 1,
            expected_generation: "0000000001".to_owned(),
            expected_sequence: 0,
            account_id: "acct-alpha".to_owned(),
            asset_filter: "FUTURES".to_owned(),
            market_sort: "CHANGE".to_owned(),
            group_by_faction: false,
            market_performance_period: "WEEK".to_owned(),
            market_sector_filter: None,
            watchlist_instrument_ids: Vec::new(),
            selected_instrument_id: None,
            company_search_query: String::new(),
            company_faction_filter_id: None,
            company_industry_filter_id: None,
            company_status_filter: None,
            visible_faction_ids: Vec::new(),
            shares_outstanding_units: Some(100_000),
            instrument_metadata: Vec::new(),
            catalog_metadata: Vec::new(),
        };
        let (_, status, result) = match super::op_148_project_session_market_view_live_typed(
            handle_id,
            request.clone(),
        ) {
            Ok(value) => value,
            Err(_) => panic!("ABI148 empty projection must succeed"),
        };
        assert_eq!(status, "PROJECTED");
        assert!(result.sorted_market_ids.is_empty());
        assert!(result.sector_aggregates.is_empty());
        assert!(result.screener_rows.is_empty());
        assert!(!result.market_returns.is_empty());
        assert_eq!(result.market_breadth.advancing, 0);
        assert_eq!(result.market_breadth.failed, 0);
        assert_eq!(result.screener_breadth.advancing, 0);
        assert!(!result.has_best_period_performer);
        assert!(result.best_period_instrument_id.is_empty());
        assert!(!result.has_worst_period_performer);
        assert!(result.worst_period_instrument_id.is_empty());

        let fenced = super::ProjectionRequest {
            expected_sequence: 99,
            ..request
        };
        assert!(super::op_148_project_session_market_view_live_typed(handle_id, fenced).is_err());
        let _ = super::super::close(handle_id);
    }

    #[test]
    fn unfiltered_catalog_candidates_do_not_depend_on_visible_factions() {
        let entry = sxb_corporate::CompanyCatalogEntryV1::new(
            "company-a".to_owned(),
            "profile-a".to_owned(),
            "mod-a".to_owned(),
            "FactionA".to_owned(),
            "industry".to_owned(),
            "公司甲".to_owned(),
            "Company A".to_owned(),
            "AAA".to_owned(),
            "test".to_owned(),
            "PUBLIC".to_owned(),
        )
        .expect("catalog entry");
        let catalog = sxb_corporate::CompanyCatalogV1::of(vec![entry]).expect("catalog");
        let mut metadata = BTreeMap::new();
        metadata.insert(
            "company-a".to_owned(),
            super::CatalogMetadata {
                company_id: "company-a".to_owned(),
                display_name: "Company A".to_owned(),
                faction_display_name: "Faction A".to_owned(),
                category_display_name: "Industry".to_owned(),
            },
        );
        let request = super::ProjectionRequest {
            schema_version: 1,
            expected_generation: "0000000001".to_owned(),
            expected_sequence: 0,
            account_id: "acct-alpha".to_owned(),
            asset_filter: "STOCKS".to_owned(),
            market_sort: "CHANGE".to_owned(),
            group_by_faction: false,
            market_performance_period: "WEEK".to_owned(),
            market_sector_filter: None,
            watchlist_instrument_ids: Vec::new(),
            selected_instrument_id: None,
            company_search_query: String::new(),
            company_faction_filter_id: None,
            company_industry_filter_id: None,
            company_status_filter: None,
            visible_faction_ids: Vec::new(),
            shares_outstanding_units: Some(100),
            instrument_metadata: Vec::new(),
            catalog_metadata: Vec::new(),
        };
        let observation = super::Observation {
            sequence: 0,
            generation: "0000000001".to_owned(),
            day_id: 1,
            tick: 0,
            ledger_tick: 0,
            state_hash: "0".repeat(64),
        };
        let unfiltered = match super::build_company_catalog_candidates(
            &catalog,
            &BTreeMap::new(),
            &metadata,
            &request,
            None,
            &observation,
            true,
        ) {
            Ok(value) => value,
            Err(_) => panic!("unfiltered candidates must project"),
        };
        assert_eq!(unfiltered, vec!["company-a"]);
        let filtered = match super::build_company_catalog_candidates(
            &catalog,
            &BTreeMap::new(),
            &metadata,
            &request,
            None,
            &observation,
            false,
        ) {
            Ok(value) => value,
            Err(_) => panic!("filtered candidates must project"),
        };
        assert!(filtered.is_empty());
    }
}
