//! Rust committed host snapshot、公司投影与可分页价格历史读取。
//!
//! 本模块在单一 owner 线程内从同一 `LiveCommittedStateV1` 构造市场、价格历史、账户、
//! 订单、风险、公司生命周期、停产基线和新闻投影。所有跨域闭合、哈希复核、排序、去重与
//! 窗口裁剪均在 Rust 完成；Java 只接收已关闭的只读字段。

use super::account_snapshot::AccountSnapshotResult;
use super::order_snapshot::OrderSnapshotResult;
use super::risk::RiskReadResult;
#[cfg(test)]
use super::{attach_observation, guarded, parse_request, LiveHandleResponse};
use super::{fence, host_view, run_handle, LiveFailure, Observation};
use crate::live_runtime_company_lifecycle_wire::CompanyLifecycleStateWireV1;
use crate::live_runtime_participant_market::ContextView;
use serde::{Deserialize, Serialize};
use std::collections::BTreeMap;
use sxb_application::pending_public_events::PublicEventStoreV1;
use sxb_application::{
    ApplicationError, CompanyNewsArchiveEntryV1, CompanyNewsArchiveSnapshotV1,
    LiveMarketIntradaySampleV1, LiveMarketPriceHistoryV1, LiveMarketPriceSampleV1,
    LiveMarketStateV1, LiveMarketViewV1, MAX_PRICE_HISTORY_READ_SAMPLES,
};
use sxb_corporate::{
    CompanyAggregationKindV1, CompanyCatalogOriginV1, CompanyIdentityV1, CompanyLifecycleBlockerV1,
    CompanyLifecycleEventV1, CompanyLifecycleReasonCodeV1, CompanyLifecycleStateV1,
    CompanyMarketObservationV1, CompanyMarketOwnership, CompanyMarketVisibility, HistoryMaturity,
    IndustryDisruptionFacilityEvidenceV1, IndustryDisruptionLedgerSnapshotV1, InstrumentLifecycle,
    MarketExistence, ObservationQuality, OwnershipReview,
};
use sxb_market::{
    FillStagedCommitMarketStateV1, ImpactState, InstrumentAvailability, InstrumentStatus,
    LiquidityDayState, LiquiditySnapshot,
};

const SCHEMA_VERSION: u32 = 1;
const MAX_RECENT_CLEAN_MARKS: usize = 120;
const RISK_POLICY_ID: &str = "stock-risk-retail-2x-v1";

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct HostRuntimeSnapshotRequest {
    pub(super) schema_version: u32,
    pub(super) account_id: String,
    pub(super) risk_policy_id: String,
    pub(super) expected_generation: String,
    pub(super) expected_sequence: u64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct HostRuntimePriceHistoryRequest {
    pub(super) schema_version: u32,
    pub(super) expected_generation: String,
    pub(super) expected_sequence: u64,
    pub(super) instrument_id: String,
    pub(super) maximum_samples: u32,
    #[serde(default)]
    pub(super) before_day_id: Option<u64>,
    #[serde(default)]
    pub(super) before_tick: Option<u64>,
    #[serde(default)]
    pub(super) include_intraday: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ReadCompanyObservationContextRequest {
    pub(super) expected_generation: String,
    pub(super) expected_sequence: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ReadCompanyObservationContextResult {
    pub(super) states: Vec<CompanyLifecycleStateWireV1>,
    pub(super) industry_disruption: Option<HostIndustryDisruptionLedgerView>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ReadMarketDayOpenCarryRequest {
    pub(super) expected_generation: String,
    pub(super) expected_sequence: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct MarketDayOpenCarryView {
    pub(super) instrument_id: String,
    pub(super) snapshot_hash: String,
    pub(super) participant_context: Option<ContextView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ReadMarketDayOpenCarryResult {
    pub(super) lanes: Vec<MarketDayOpenCarryView>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct ReadCompanyNewsArchiveRequest {
    pub(super) expected_generation: String,
    pub(super) expected_sequence: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct CompanyNewsArchiveView {
    pub(super) bound: bool,
    pub(super) news_entries: Vec<HostCompanyNewsEntryView>,
    pub(super) news_state_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct ReadCompanyNewsArchiveResult {
    pub(super) archive: CompanyNewsArchiveView,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostRuntimeSnapshotResult {
    pub(super) schema_version: u32,
    pub(super) revision_key: String,
    pub(super) campaign_start_configuration_snapshot: Option<Vec<u8>>,
    pub(super) market: HostMarketSnapshotView,
    pub(super) previous_clean_marks: BTreeMap<String, i64>,
    pub(super) recent_clean_marks: BTreeMap<String, Vec<i64>>,
    pub(super) account: AccountSnapshotResult,
    pub(super) orders: OrderSnapshotResult,
    pub(super) risk: HostRiskEnvelope,
    pub(super) account_summary: HostAccountSummary,
    pub(super) companies: HostCompaniesView,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostMarketSnapshotView {
    pub(super) state_hash: String,
    pub(super) primary_instrument_id: String,
    pub(super) lanes: Vec<HostMarketLaneView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostRiskEnvelope {
    pub(super) available: bool,
    pub(super) view: RiskReadResult,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostAccountSummary {
    pub(super) position_value_minor_units: i64,
    pub(super) available_to_withdraw_minor_units: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostCompaniesView {
    pub(super) bound: bool,
    pub(super) states: Vec<HostCompanyLifecycleStateView>,
    pub(super) news_entries: Vec<HostCompanyNewsEntryView>,
    pub(super) industry_disruption: Option<HostIndustryDisruptionLedgerView>,
    pub(super) news_state_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostRuntimePriceHistoryResult {
    pub(super) schema_version: u32,
    pub(super) instrument_id: String,
    pub(super) samples: Vec<HostPriceSampleView>,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostPriceSampleView {
    pub(super) day_id: u64,
    pub(super) tick: u64,
    pub(super) price_raw: i64,
    pub(super) market_activity_volume_units: u64,
    pub(super) session_high_raw: Option<i64>,
    pub(super) session_low_raw: Option<i64>,
    pub(super) session_open_raw: Option<i64>,
}

impl From<LiveMarketPriceSampleV1> for HostPriceSampleView {
    fn from(value: LiveMarketPriceSampleV1) -> Self {
        Self {
            day_id: value.day_id(),
            tick: value.tick(),
            price_raw: value.price_raw(),
            market_activity_volume_units: value.market_activity_volume_units(),
            session_high_raw: value.session_high_raw(),
            session_low_raw: value.session_low_raw(),
            session_open_raw: value.session_open_raw(),
        }
    }
}

impl From<LiveMarketIntradaySampleV1> for HostPriceSampleView {
    fn from(value: LiveMarketIntradaySampleV1) -> Self {
        Self {
            day_id: value.day_id(),
            tick: value.tick(),
            price_raw: value.price_raw(),
            market_activity_volume_units: 0,
            session_high_raw: None,
            session_low_raw: None,
            session_open_raw: None,
        }
    }
}

fn price_history_samples(
    market_state: &LiveMarketStateV1,
    instrument_id: &str,
    before: Option<(u64, u64)>,
    maximum: usize,
    include_intraday: bool,
) -> Result<Vec<HostPriceSampleView>, ApplicationError> {
    if include_intraday {
        return market_state
            .intraday_history()
            .read_samples_before(instrument_id, before, maximum)
            .map(|samples| samples.into_iter().map(HostPriceSampleView::from).collect());
    }
    market_state
        .price_history()
        .read_samples_before(instrument_id, before, maximum)
        .map(|samples| samples.into_iter().map(HostPriceSampleView::from).collect())
}

pub(super) fn previous_clean_marks(
    history: &LiveMarketPriceHistoryV1,
    market: LiveMarketViewV1<'_>,
) -> BTreeMap<String, i64> {
    let mut result = BTreeMap::new();
    for (instrument_id, _) in market.quotes() {
        let values = history
            .read_samples_before(instrument_id, None, 2)
            .unwrap_or_default();
        if let Some(previous) = values.iter().rev().nth(1) {
            result.insert(instrument_id.to_owned(), previous.price_raw());
        }
    }
    result
}

pub(super) fn recent_clean_marks(
    history: &LiveMarketPriceHistoryV1,
    market: LiveMarketViewV1<'_>,
) -> BTreeMap<String, Vec<i64>> {
    let mut result = BTreeMap::new();
    for (instrument_id, _) in market.quotes() {
        let values = history
            .read_samples_before(instrument_id, None, MAX_RECENT_CLEAN_MARKS)
            .unwrap_or_default();
        result.insert(
            instrument_id.to_owned(),
            values.iter().map(|sample| sample.price_raw()).collect(),
        );
    }
    result
}

#[cfg(test)]
pub(super) fn read_host_runtime_snapshot(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: HostRuntimeSnapshotRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            if request.schema_version != SCHEMA_VERSION {
                return Err(request_failure(&observation, "schemaVersion must be 1"));
            }
            if request.account_id.is_empty() || request.risk_policy_id.is_empty() {
                return Err(request_failure(
                    &observation,
                    "accountId and riskPolicyId must be non-empty",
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
                return Err(failure(
                    "SXB-LIVE-ACCOUNT-UNKNOWN",
                    &observation,
                    "accountId is absent from the committed runtime",
                ));
            }

            let result = build_snapshot_result(entry, &request, &observation)?;
            let value = serde_json::to_value(result).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-SERIALIZE", observation.clone())
                    .diagnostic_with(error.to_string())
            })?;
            Ok((observation, value))
        }) {
            Ok((observation, result)) => LiveHandleResponse::success(
                "HOST_RUNTIME_SNAPSHOT",
                handle_id,
                observation,
                Some(result),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

pub(crate) fn op_122_read_host_runtime_snapshot_live_typed(
    handle_id: u64,
    request: HostRuntimeSnapshotRequest,
) -> Result<(Observation, &'static str, HostRuntimeSnapshotResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        if request.schema_version != SCHEMA_VERSION {
            return Err(request_failure(&observation, "schemaVersion must be 1"));
        }
        if request.account_id.is_empty() || request.risk_policy_id.is_empty() {
            return Err(request_failure(
                &observation,
                "accountId and riskPolicyId must be non-empty",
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
            return Err(failure(
                "SXB-LIVE-ACCOUNT-UNKNOWN",
                &observation,
                "accountId is absent from the committed runtime",
            ));
        }
        let result = build_snapshot_result(entry, &request, &observation)?;
        Ok((observation, "HOST_RUNTIME_SNAPSHOT", result))
    })
}

/// ABI159：仅返回公司日观察所需的生命周期状态和停产账本，不构造账户、订单、风险、新闻或行情快照。
pub(crate) fn op_159_read_company_observation_context_live_typed(
    handle_id: u64,
    request: ReadCompanyObservationContextRequest,
) -> Result<
    (
        Observation,
        &'static str,
        ReadCompanyObservationContextResult,
    ),
    LiveFailure,
> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let committed = &entry.committed;
        let market = committed.market.view();
        committed.market.validate_for_read().map_err(|error| {
            failure(
                "SXB-LIVE-MARKET",
                &observation,
                format!("committed market validates failed: {error}"),
            )
        })?;
        validate_observation_state_hash(entry, &observation)?;
        validate_market_fence(market, &observation)?;
        let domains = host_view::company_domain_statuses(entry, market, &observation);
        validate_side_domain_closure(committed, &domains, &observation)?;
        let (states, industry_disruption) = match committed.company_day.as_deref() {
            Some(shared) => {
                let lifecycle = shared.domain.lifecycle();
                let states = lifecycle
                    .state_values()
                    .map(CompanyLifecycleStateWireV1::from)
                    .collect();
                let shutdown_baseline = shared.domain.shutdown_baseline();
                let industry_disruption = if shutdown_baseline.is_empty() {
                    None
                } else {
                    Some(HostIndustryDisruptionLedgerView::from_domain(
                        shutdown_baseline,
                    ))
                };
                (states, industry_disruption)
            }
            None => (Vec::new(), None),
        };
        Ok((
            observation,
            "AVAILABLE",
            ReadCompanyObservationContextResult {
                states,
                industry_disruption,
            },
        ))
    })
}

/// ABI160：仅返回下一日原始开盘观察所需的 lane 快照身份与参与者上下文。
pub(crate) fn op_160_read_market_day_open_carry_live_typed(
    handle_id: u64,
    request: ReadMarketDayOpenCarryRequest,
) -> Result<(Observation, &'static str, ReadMarketDayOpenCarryResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let committed = &entry.committed;
        let market = committed.market.view();
        committed.market.validate_for_read().map_err(|error| {
            failure(
                "SXB-LIVE-MARKET",
                &observation,
                format!("committed market validates failed: {error}"),
            )
        })?;
        validate_observation_state_hash(entry, &observation)?;
        validate_market_fence(market, &observation)?;
        let mut lanes = Vec::new();
        for (instrument_id, lane) in market.clock().lanes().markets() {
            let participant_context = lane
                .participant_context()
                .map(ContextView::from_domain)
                .transpose()
                .map_err(|error| {
                    failure(
                        "SXB-LIVE-HOST-SNAPSHOT",
                        &observation,
                        format!("participant context is invalid: {error}"),
                    )
                })?;
            lanes.push(MarketDayOpenCarryView {
                instrument_id: instrument_id.clone(),
                snapshot_hash: lane.snapshot().snapshot_hash().to_owned(),
                participant_context,
            });
        }
        Ok((
            observation,
            "AVAILABLE",
            ReadMarketDayOpenCarryResult { lanes },
        ))
    })
}

/// ABI161：按需读取公司历史新闻档案，避免每次完整宿主快照都重建新闻排序与哈希。
pub(crate) fn op_161_read_company_news_archive_live_typed(
    handle_id: u64,
    request: ReadCompanyNewsArchiveRequest,
) -> Result<(Observation, &'static str, ReadCompanyNewsArchiveResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let committed = &entry.committed;
        let market = committed.market.view();
        committed.market.validate_for_read().map_err(|error| {
            failure(
                "SXB-LIVE-MARKET",
                &observation,
                format!("committed market validates failed: {error}"),
            )
        })?;
        validate_observation_state_hash(entry, &observation)?;
        validate_market_fence(market, &observation)?;
        let domains = host_view::company_domain_statuses(entry, market, &observation);
        validate_side_domain_closure(committed, &domains, &observation)?;
        let archive = match committed.company_day.as_deref() {
            Some(shared) => {
                let (news_entries, news_state_hash) = company_news_entries(
                    shared.domain.lifecycle().event_values(),
                    committed.public_events.as_deref(),
                    market.clock().day_id(),
                    &observation,
                )?;
                CompanyNewsArchiveView {
                    bound: true,
                    news_entries,
                    news_state_hash,
                }
            }
            None => CompanyNewsArchiveView {
                bound: false,
                news_entries: Vec::new(),
                news_state_hash: String::new(),
            },
        };
        Ok((
            observation,
            "AVAILABLE",
            ReadCompanyNewsArchiveResult { archive },
        ))
    })
}

#[cfg(test)]
pub(super) fn read_host_runtime_price_history(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let observation = entry.observation()?;
            let request: HostRuntimePriceHistoryRequest = parse_request(source)
                .map_err(|failure| attach_observation(failure, &observation))?;
            if request.schema_version != SCHEMA_VERSION {
                return Err(request_failure(&observation, "schemaVersion must be 1"));
            }
            fence(
                entry,
                &request.expected_generation,
                request.expected_sequence,
                &observation,
            )?;
            let maximum = usize::try_from(request.maximum_samples)
                .ok()
                .filter(|value| *value > 0 && *value <= MAX_PRICE_HISTORY_READ_SAMPLES)
                .ok_or_else(|| {
                    request_failure(&observation, "maximumSamples 超出单次分页读取范围")
                })?;
            let before = match (request.before_day_id, request.before_tick) {
                (None, None) => None,
                (Some(day_id), Some(tick)) => Some((day_id, tick)),
                _ => {
                    return Err(request_failure(
                        &observation,
                        "beforeDayId 与 beforeTick 必须成对提供",
                    ));
                }
            };
            let market_state = &entry.committed.market;
            let market = market_state.view();
            if !market.contains_instrument(&request.instrument_id) {
                return Err(request_failure(
                    &observation,
                    "instrumentId is absent from the committed market owner",
                ));
            }
            let samples = price_history_samples(
                market_state,
                &request.instrument_id,
                before,
                maximum,
                request.include_intraday,
            )
            .map_err(|error| request_failure(&observation, &error.to_string()))?;
            let result = serde_json::to_value(HostRuntimePriceHistoryResult {
                schema_version: SCHEMA_VERSION,
                instrument_id: request.instrument_id,
                samples,
            })
            .map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-SERIALIZE", observation.clone())
                    .diagnostic_with(error.to_string())
            })?;
            Ok((observation, result))
        }) {
            Ok((observation, result)) => LiveHandleResponse::success(
                "HOST_RUNTIME_PRICE_HISTORY",
                handle_id,
                observation,
                Some(result),
                None,
            ),
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

pub(crate) fn op_124_read_host_runtime_price_history_live_typed(
    handle_id: u64,
    request: HostRuntimePriceHistoryRequest,
) -> Result<(Observation, &'static str, HostRuntimePriceHistoryResult), LiveFailure> {
    run_handle(handle_id, |entry| {
        let observation = entry.observation()?;
        if request.schema_version != SCHEMA_VERSION {
            return Err(request_failure(&observation, "schemaVersion must be 1"));
        }
        fence(
            entry,
            &request.expected_generation,
            request.expected_sequence,
            &observation,
        )?;
        let maximum = usize::try_from(request.maximum_samples)
            .ok()
            .filter(|value| *value > 0 && *value <= MAX_PRICE_HISTORY_READ_SAMPLES)
            .ok_or_else(|| request_failure(&observation, "maximumSamples 超出单次分页读取范围"))?;
        let before = match (request.before_day_id, request.before_tick) {
            (None, None) => None,
            (Some(day_id), Some(tick)) => Some((day_id, tick)),
            _ => {
                return Err(request_failure(
                    &observation,
                    "beforeDayId 与 beforeTick 必须成对提供",
                ));
            }
        };
        let market_state = &entry.committed.market;
        let market = market_state.view();
        if !market.contains_instrument(&request.instrument_id) {
            return Err(request_failure(
                &observation,
                "instrumentId is absent from the committed market owner",
            ));
        }
        let samples = price_history_samples(
            market_state,
            &request.instrument_id,
            before,
            maximum,
            request.include_intraday,
        )
        .map_err(|error| request_failure(&observation, &error.to_string()))?;
        Ok((
            observation,
            "HOST_RUNTIME_PRICE_HISTORY",
            HostRuntimePriceHistoryResult {
                schema_version: SCHEMA_VERSION,
                instrument_id: request.instrument_id,
                samples,
            },
        ))
    })
}

fn build_snapshot_result(
    entry: &super::HandleEntry,
    request: &HostRuntimeSnapshotRequest,
    observation: &Observation,
) -> Result<HostRuntimeSnapshotResult, LiveFailure> {
    let committed = &entry.committed;
    let runtime = &committed.runtime;
    let market = committed.market.view();
    committed.market.validate_for_read().map_err(|error| {
        failure(
            "SXB-LIVE-MARKET",
            observation,
            format!("committed market validates failed: {error}"),
        )
    })?;
    validate_observation_state_hash(entry, observation)?;
    validate_market_fence(market, observation)?;

    let primary_instrument_id = committed
        .primary_instrument_id
        .as_deref()
        .ok_or_else(|| snapshot_failure(observation, "primaryInstrumentId is missing"))?;
    if !market.contains_instrument(primary_instrument_id) {
        return Err(snapshot_failure(
            observation,
            "primaryInstrumentId is absent from the committed market owner",
        ));
    }

    let domains = host_view::company_domain_statuses(entry, market, observation);
    validate_side_domain_closure(committed, &domains, observation)?;
    let companies = company_projection(committed, &domains, observation)?;
    let lifecycle_markets = domains.lifecycle_markets;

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
    if request.risk_policy_id != RISK_POLICY_ID {
        return Err(failure(
            "SXB-LIVE-RISK-POLICY",
            observation,
            "risk policy is not the committed retail policy",
        ));
    }
    let account_summary = account_summary(
        runtime,
        market,
        &request.account_id,
        risk_available,
        risk.available_margin_minor_units(),
        observation,
    )?;

    let lanes = market
        .clock()
        .lanes()
        .markets()
        .iter()
        .map(|(instrument_id, lane)| HostMarketLaneView::from_lane(instrument_id, lane))
        .collect::<Result<Vec<_>, _>>()?;
    let previous_clean_marks = previous_clean_marks(committed.market.price_history(), market);
    let recent_clean_marks = recent_clean_marks(committed.market.price_history(), market);
    let revision_key = format!(
        "{}:{}:{}:{}:{}:{}:{}",
        observation.generation,
        observation.sequence,
        observation.day_id,
        observation.tick,
        observation.ledger_tick,
        observation.state_hash,
        committed.market.state_hash()
    );

    let campaign_start_configuration_snapshot = committed
        .campaign_start_configuration
        .as_ref()
        .map(|configuration| configuration.encode_binary())
        .transpose()
        .map_err(|error| {
            failure(
                "SXB-LIVE-CANONICAL",
                observation,
                format!("campaign start configuration encoding: {error}"),
            )
        })?;
    Ok(HostRuntimeSnapshotResult {
        schema_version: SCHEMA_VERSION,
        revision_key,
        campaign_start_configuration_snapshot,
        market: HostMarketSnapshotView {
            state_hash: committed.market.state_hash().to_owned(),
            primary_instrument_id: primary_instrument_id.to_owned(),
            lanes,
        },
        previous_clean_marks,
        recent_clean_marks,
        account,
        orders,
        risk: HostRiskEnvelope {
            available: risk_available,
            view: risk,
        },
        account_summary,
        companies,
    })
}

fn validate_observation_state_hash(
    entry: &super::HandleEntry,
    observation: &Observation,
) -> Result<(), LiveFailure> {
    // HandleEntry 的 state_hash 只由已提交的完整状态哈希函数更新；读取时复用该值，
    // 避免每次 OBS 查询都重新深拷贝并哈希整个账户/订单/账本运行时。
    if entry.state_hash != observation.state_hash {
        return Err(snapshot_failure(
            observation,
            "committed state hash differs from the observation",
        ));
    }
    Ok(())
}

fn validate_market_fence(
    market: LiveMarketViewV1<'_>,
    observation: &Observation,
) -> Result<(), LiveFailure> {
    let lanes = market.clock().lanes().markets();
    if lanes.is_empty() {
        return Err(snapshot_failure(observation, "market owner has no lanes"));
    }
    let tick_index = usize::try_from(observation.tick).map_err(|_| {
        failure(
            "SXB-LIVE-OVERFLOW",
            observation,
            "observation tick exceeds the addressable lane index",
        )
    })?;
    for (instrument_id, lane) in lanes {
        let snapshot = lane.snapshot();
        if snapshot.generation_id() != observation.generation
            || snapshot.day_id() != observation.day_id
            || snapshot.tick() != observation.tick
        {
            return Err(snapshot_failure(
                observation,
                format!("market lane {instrument_id} differs from the observation fence"),
            ));
        }
        let expected_tick = lane
            .day_state()
            .tick_consumed()
            .get(tick_index)
            .ok_or_else(|| snapshot_failure(observation, "tick consumed index is missing"))?;
        let expected_day = lane.day_state().daily_player_consumed();
        let actual_tick = market.tick_consumed(instrument_id).map_err(|error| {
            failure(
                "SXB-LIVE-MARKET",
                observation,
                format!("tick consumed read failed: {error}"),
            )
        })?;
        let actual_day = market.day_consumed(instrument_id).map_err(|error| {
            failure(
                "SXB-LIVE-MARKET",
                observation,
                format!("day consumed read failed: {error}"),
            )
        })?;
        if u64::try_from(expected_tick.units()).ok() != Some(actual_tick)
            || u64::try_from(expected_day.units()).ok() != Some(actual_day)
        {
            return Err(snapshot_failure(
                observation,
                format!("market lane {instrument_id} consumption differs from its snapshot"),
            ));
        }
    }
    Ok(())
}

fn validate_side_domain_closure(
    committed: &super::LiveCommittedStateV1,
    domains: &host_view::CompanyDomainStatuses,
    observation: &Observation,
) -> Result<(), LiveFailure> {
    let bound = committed.company_day.is_some();
    let company_bound = domains.company_lifecycle != "UNBOUND";
    if company_bound != bound
        || domains.company_day != domains.company_lifecycle
        || domains.industry_disruption != domains.company_lifecycle
    {
        return Err(snapshot_failure(
            observation,
            "company side domains are not bound or unbound together",
        ));
    }
    if bound && !matches!(domains.company_lifecycle, "AVAILABLE" | "EMPTY") {
        return Err(snapshot_failure(
            observation,
            "company side domains are stale or unavailable",
        ));
    }
    if committed.termination_events.is_some() != committed.termination_store.is_some()
        || (!bound && committed.termination_events.is_some())
    {
        return Err(snapshot_failure(
            observation,
            "termination domains are not paired with company day",
        ));
    }
    let product_bound = committed.product_catalog.is_some();
    // 分红运行时独立于可选产品状态；只有产品报价与基金运行时要求产品目录/报价闭合。
    if committed.product_quotes.is_some() && !product_bound
        || committed.fund_runtime.is_some()
            && (!product_bound || committed.product_quotes.is_none())
    {
        return Err(snapshot_failure(
            observation,
            "fund side domain does not close over product state",
        ));
    }
    Ok(())
}

fn account_summary(
    runtime: &sxb_application::LiveCashStockRuntimeV1,
    market: LiveMarketViewV1<'_>,
    account_id: &str,
    risk_available: bool,
    risk_available_margin_minor_units: Option<i64>,
    observation: &Observation,
) -> Result<HostAccountSummary, LiveFailure> {
    let mut position_value = 0_i64;
    for lot in runtime.positions().lots(account_id) {
        let mark = market
            .quote(lot.instrument_id())
            .ok_or_else(|| snapshot_failure(observation, "position clean mark is missing"))?
            .clean_mark()
            .raw();
        let quantity = i64::try_from(lot.signed_quantity()).map_err(|_| {
            failure(
                "SXB-LIVE-OVERFLOW",
                observation,
                "position quantity exceeds signed long",
            )
        })?;
        let market_value = mark.checked_mul(quantity).ok_or_else(|| {
            failure(
                "SXB-LIVE-OVERFLOW",
                observation,
                "position market value overflows signed long",
            )
        })?;
        if market_value < 0 {
            return Err(snapshot_failure(
                observation,
                "cash position market value is negative",
            ));
        }
        position_value = position_value.checked_add(market_value).ok_or_else(|| {
            failure(
                "SXB-LIVE-OVERFLOW",
                observation,
                "account position value overflows signed long",
            )
        })?;
    }
    let withdrawable = if risk_available {
        let available = risk_available_margin_minor_units
            .ok_or_else(|| snapshot_failure(observation, "risk snapshot is incomplete"))?;
        if available <= 0 {
            0
        } else {
            let cash_free = runtime.cash_buckets(account_id).map_err(|error| {
                failure(
                    "SXB-LIVE-ACCOUNT-LEDGER",
                    observation,
                    format!("cash buckets failed: {error}"),
                )
            })?[0]
                .minor_units();
            if cash_free < 0 {
                return Err(snapshot_failure(
                    observation,
                    "cash free balance is negative",
                ));
            }
            cash_free.min(available)
        }
    } else {
        0
    };
    Ok(HostAccountSummary {
        position_value_minor_units: position_value,
        available_to_withdraw_minor_units: withdrawable,
    })
}

fn company_projection(
    committed: &super::LiveCommittedStateV1,
    domains: &host_view::CompanyDomainStatuses,
    observation: &Observation,
) -> Result<HostCompaniesView, LiveFailure> {
    let Some(shared) = committed.company_day.as_deref() else {
        return Ok(HostCompaniesView {
            bound: false,
            states: Vec::new(),
            news_entries: Vec::new(),
            industry_disruption: None,
            news_state_hash: String::new(),
        });
    };
    if !matches!(domains.company_lifecycle, "AVAILABLE" | "EMPTY") {
        return Err(snapshot_failure(
            observation,
            "company lifecycle domain is not readable",
        ));
    }
    let lifecycle = shared.domain.lifecycle();
    let states = lifecycle
        .state_values()
        .map(|state| {
            HostCompanyLifecycleStateView::from_domain(
                super::host_view::company_instrument_id(state.identity().company_id()),
                state,
            )
        })
        .collect::<Vec<_>>();
    let shutdown_baseline = shared.domain.shutdown_baseline();
    let industry_disruption = if shutdown_baseline.is_empty() {
        None
    } else {
        Some(HostIndustryDisruptionLedgerView::from_domain(
            shutdown_baseline,
        ))
    };
    Ok(HostCompaniesView {
        bound: true,
        states,
        news_entries: Vec::new(),
        industry_disruption,
        news_state_hash: String::new(),
    })
}

fn company_news_entries<'a>(
    events: impl Iterator<Item = &'a CompanyLifecycleEventV1>,
    historical_public_signals: Option<&PublicEventStoreV1>,
    current_game_day: u64,
    observation: &Observation,
) -> Result<(Vec<HostCompanyNewsEntryView>, String), LiveFailure> {
    // 公司页只展示当前游戏日往前 720 天的新闻。公开信号档案在写入存储时已裁剪一次，
    // 这里再对两类来源统一过滤，既覆盖仍保存在生命周期事件日志里的旧公告，也防止
    // 从旧快照恢复后把已过期公开信号重新投影到界面。底层账本仍保留完整审计事实。
    let retention_floor = current_game_day.saturating_sub(COMPANY_NEWS_RETENTION_DAYS);
    let mut entries = Vec::new();
    for event in events {
        // 日常观察每天都会产生 OBSERVATION_UPDATED；历史成熟度、策略哈希和已结算市场
        // 忽略也只是内部维护状态，不应伪装成“公司公告”。只有真实生命周期迁移才进入新闻。
        if !is_company_news_lifecycle_event(event) {
            continue;
        }
        if !company_news_day_is_retained(event.game_day(), retention_floor) {
            continue;
        }
        let game_day = i64::try_from(event.game_day()).map_err(|_| {
            snapshot_failure(
                observation,
                "company lifecycle event day exceeds signed range",
            )
        })?;
        entries.push(
            CompanyNewsArchiveEntryV1::new(
                event.company_id().to_owned(),
                None,
                game_day,
                0,
                "LIFECYCLE_EVENT",
                event.event_id().to_owned(),
                event.event_hash().to_owned(),
                None,
                None,
                Some(event.reason_code().persisted_name().to_owned()),
            )
            .map_err(|error| {
                snapshot_failure(
                    observation,
                    format!("company news archive entry is invalid: {error}"),
                )
            })?,
        );
    }
    if let Some(store) = historical_public_signals {
        // 公开信号档案独立保存跨月事实；生命周期事件仍按原路径实时从公司日域投影，
        // 两条来源合并后再统一排序、去重和计算 newsStateHash。
        for entry in store.historical_company_news_entries() {
            let Ok(game_day) = u64::try_from(entry.game_day()) else {
                return Err(snapshot_failure(
                    observation,
                    "historical company news day is negative",
                ));
            };
            if company_news_day_is_retained(game_day, retention_floor) {
                entries.push(entry);
            }
        }
    }
    let snapshot = CompanyNewsArchiveSnapshotV1::new(entries).map_err(|error| {
        snapshot_failure(
            observation,
            format!("company news archive projection is invalid: {error}"),
        )
    })?;
    let entries = snapshot
        .entries()
        .iter()
        .map(|entry| {
            let game_day = u64::try_from(entry.game_day()).map_err(|_| {
                snapshot_failure(
                    observation,
                    "company news archive day exceeds unsigned range",
                )
            })?;
            let tick = u64::try_from(entry.tick()).map_err(|_| {
                snapshot_failure(
                    observation,
                    "company news archive tick exceeds unsigned range",
                )
            })?;
            Ok(HostCompanyNewsEntryView {
                entry_id: entry.entry_id().to_owned(),
                company_id: entry.company_id().to_owned(),
                market_id: entry.market_id().map(str::to_owned),
                game_day,
                tick,
                kind: entry.kind().as_str().to_owned(),
                source_id: entry.source_id().to_owned(),
                source_hash: entry.source_hash().to_owned(),
                signal_kind: entry.signal_kind().map(str::to_owned),
                effective_pressure_delta_bps: entry.effective_pressure_delta_bps(),
                lifecycle_reason: entry.lifecycle_reason().map(str::to_owned),
            })
        })
        .collect::<Result<Vec<_>, LiveFailure>>()?;
    Ok((entries, snapshot.state_hash().to_owned()))
}

const COMPANY_NEWS_RETENTION_DAYS: u64 = 720;

fn company_news_day_is_retained(game_day: u64, retention_floor: u64) -> bool {
    game_day >= retention_floor
}

fn is_company_news_lifecycle_event(event: &CompanyLifecycleEventV1) -> bool {
    let before = event.before_state();
    let after = event.after_state();
    match event.reason_code() {
        CompanyLifecycleReasonCodeV1::ObservationUpdated
        | CompanyLifecycleReasonCodeV1::PolicyChanged
        | CompanyLifecycleReasonCodeV1::HistoryAdvanced
        | CompanyLifecycleReasonCodeV1::SettledMarketIgnored
        | CompanyLifecycleReasonCodeV1::IdempotencyConflict
        | CompanyLifecycleReasonCodeV1::InvalidObservation => false,
        CompanyLifecycleReasonCodeV1::CompanyRegistered => before.is_none(),
        CompanyLifecycleReasonCodeV1::MarketTombstoneConfirmed
        | CompanyLifecycleReasonCodeV1::MarketRebirthCandidate
        | CompanyLifecycleReasonCodeV1::MarketReplaced
        | CompanyLifecycleReasonCodeV1::MarketMissingCandidate => {
            before.is_none_or(|previous| previous.market_existence() != after.market_existence())
        }
        CompanyLifecycleReasonCodeV1::OwnershipReviewStarted
        | CompanyLifecycleReasonCodeV1::OwnershipReviewResolved => {
            before.is_none_or(|previous| previous.ownership_review() != after.ownership_review())
        }
        CompanyLifecycleReasonCodeV1::QualityDegraded => before
            .is_none_or(|previous| previous.observation_quality() != after.observation_quality()),
        CompanyLifecycleReasonCodeV1::MarketRebirthConfirmed => before.is_none_or(|previous| {
            previous.identity().generation() != after.identity().generation()
                || previous.market_existence() != after.market_existence()
        }),
        CompanyLifecycleReasonCodeV1::CompanyListed => {
            before.is_none_or(|previous| !previous.listed() && after.listed())
        }
        CompanyLifecycleReasonCodeV1::InstrumentSuspended
        | CompanyLifecycleReasonCodeV1::DelistReviewStarted
        | CompanyLifecycleReasonCodeV1::InstrumentSettled => before
            .is_none_or(|previous| previous.instrument_lifecycle() != after.instrument_lifecycle()),
        CompanyLifecycleReasonCodeV1::EnvironmentReset => true,
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostMarketLaneView {
    instrument_id: String,
    instrument_status: &'static str,
    availability: &'static str,
    executable_price_raw: i64,
    snapshot: HostLiquiditySnapshotView,
    day_state: HostLiquidityDayStateView,
    impact_state: HostImpactStateView,
    #[serde(skip_serializing_if = "Option::is_none")]
    participant_context: Option<ContextView>,
}

impl HostMarketLaneView {
    fn from_lane(
        instrument_id: &str,
        lane: &FillStagedCommitMarketStateV1,
    ) -> Result<Self, LiveFailure> {
        let participant_context = lane
            .participant_context()
            .map(ContextView::from_domain)
            .transpose()
            .map_err(|error| {
                LiveFailure::diagnostic("SXB-LIVE-HOST-SNAPSHOT", error.to_string())
            })?;
        Ok(Self {
            instrument_id: instrument_id.to_owned(),
            instrument_status: instrument_status_name(lane.instrument_status()),
            availability: availability_name(lane.availability()),
            executable_price_raw: lane.executable_price().raw(),
            snapshot: HostLiquiditySnapshotView::from(lane.snapshot()),
            day_state: HostLiquidityDayStateView::from(lane.day_state()),
            impact_state: HostImpactStateView::from(lane.impact_state()),
            participant_context,
        })
    }
}

const fn instrument_status_name(value: InstrumentStatus) -> &'static str {
    match value {
        InstrumentStatus::Active => "ACTIVE",
        InstrumentStatus::Suspended => "SUSPENDED",
        InstrumentStatus::DelistPending => "DELIST_PENDING",
        InstrumentStatus::TerminationPending => "TERMINATION_PENDING",
        InstrumentStatus::Settled => "SETTLED",
        InstrumentStatus::LegacyPriceContract => "LEGACY_PRICE_CONTRACT",
    }
}

const fn availability_name(value: InstrumentAvailability) -> &'static str {
    match value {
        InstrumentAvailability::Tradable => "TRADABLE",
        InstrumentAvailability::RiskReductionOnly => "RISK_REDUCTION_ONLY",
        InstrumentAvailability::Halted => "HALTED",
        InstrumentAvailability::Closed => "CLOSED",
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct HostLiquiditySnapshotView {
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

impl From<&LiquiditySnapshot> for HostLiquiditySnapshotView {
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
struct HostLiquidityDayStateView {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    day_id: u64,
    generation_id: String,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    base_volume_at_open_units: i64,
    ticks_per_day: u32,
    tick_allocation_policy_version: u64,
    tick_allocation_policy_hash: String,
    tick_cumulative_budget_units: Vec<i64>,
    tick_budget_units: Vec<i64>,
    tick_allocation_curve_hash: String,
    effective_player_participation_ppm: i64,
    daily_player_budget_units: i64,
    daily_player_consumed_units: i64,
    tick_consumed_units: Vec<i64>,
    tick_cursor: u64,
    last_committed_fill_seq: u64,
    state_version: u64,
    liquidity_day_state_hash: String,
}

impl From<&LiquidityDayState> for HostLiquidityDayStateView {
    fn from(value: &LiquidityDayState) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            instrument_id: value.instrument_id().to_owned(),
            day_id: value.day_id(),
            generation_id: value.generation_id().to_owned(),
            liquidity_policy_version: value.liquidity_policy_version(),
            liquidity_policy_hash: value.liquidity_policy_hash().to_owned(),
            participant_open_input_id: value.participant_open_input_id().to_owned(),
            participant_open_input_hash: value.participant_open_input_hash().to_owned(),
            base_volume_at_open_units: value.base_volume_at_open().units(),
            ticks_per_day: value.ticks_per_day(),
            tick_allocation_policy_version: value.tick_allocation_policy_version(),
            tick_allocation_policy_hash: value.tick_allocation_policy_hash().to_owned(),
            tick_cumulative_budget_units: quantity_units(value.tick_cumulative_budget()),
            tick_budget_units: quantity_units(value.tick_budget()),
            tick_allocation_curve_hash: value.tick_allocation_curve_hash().to_owned(),
            effective_player_participation_ppm: value.effective_player_participation_ppm().ppm(),
            daily_player_budget_units: value.daily_player_budget().units(),
            daily_player_consumed_units: value.daily_player_consumed().units(),
            tick_consumed_units: quantity_units(value.tick_consumed()),
            tick_cursor: value.tick_cursor(),
            last_committed_fill_seq: value.last_committed_fill_seq(),
            state_version: value.state_version(),
            liquidity_day_state_hash: value.liquidity_day_state_hash().to_owned(),
        }
    }
}

fn quantity_units(values: &[sxb_types::Quantity]) -> Vec<i64> {
    values.iter().map(|value| value.units()).collect()
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct HostImpactStateView {
    schema_version: u32,
    canonical_encoding_version: u32,
    instrument_id: String,
    permanent_impact: i64,
    permanent_impact_cap_bps: i64,
    inventory_pressure_bps: i64,
    inventory_pressure_cap_bps: i64,
    last_pressure_input_hash: Option<String>,
    last_pressure_fill_id: Option<String>,
    last_decay_tick: u64,
    last_fill_seq: u64,
    math_algorithm_version: String,
    state_version: u64,
    impact_state_hash: String,
}

impl From<&ImpactState> for HostImpactStateView {
    fn from(value: &ImpactState) -> Self {
        Self {
            schema_version: value.schema_version(),
            canonical_encoding_version: value.canonical_encoding_version(),
            instrument_id: value.instrument_id().to_owned(),
            permanent_impact: value.permanent_impact().minor_units(),
            permanent_impact_cap_bps: value.permanent_impact_cap_bps().minor_units(),
            inventory_pressure_bps: value.inventory_pressure_bps().minor_units(),
            inventory_pressure_cap_bps: value.inventory_pressure_cap_bps().minor_units(),
            last_pressure_input_hash: value.last_pressure_input_hash().map(str::to_owned),
            last_pressure_fill_id: value.last_pressure_fill_id().map(str::to_owned),
            last_decay_tick: value.last_decay_tick(),
            last_fill_seq: value.last_fill_seq(),
            math_algorithm_version: value.math_algorithm_version().to_owned(),
            state_version: value.state_version(),
            impact_state_hash: value.impact_state_hash().to_owned(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostCompanyLifecycleStateView {
    instrument_id: String,
    identity: HostCompanyIdentityView,
    market_existence: MarketExistence,
    observation_quality: ObservationQuality,
    history_maturity: HistoryMaturity,
    ownership_review: OwnershipReview,
    instrument_lifecycle: InstrumentLifecycle,
    listed: bool,
    lifecycle_version: u64,
    valid_observation_windows: u32,
    consecutive_complete_present_scans: u32,
    consecutive_complete_missing_scans: u32,
    consecutive_rebirth_scans: u32,
    consecutive_ownership_stable_scans: u32,
    consecutive_below_delist_scans: u32,
    last_valid_observation_game_day: i64,
    last_source_observation_hash: Option<String>,
    market_fingerprint_set_hash: String,
    ownership_evidence_hash: String,
    coverage_ppm: i64,
    economic_flow_proxy: u64,
    asset_proxy: u64,
    mobile_economic_flow_proxy: u64,
    mobile_asset_proxy: u64,
    covered_market_ids: Vec<String>,
    market_observations: Vec<HostCompanyMarketObservationView>,
    missing_market_ids: Vec<String>,
    blockers: Vec<CompanyLifecycleBlockerV1>,
    policy_hash: String,
    state_hash: String,
}

impl HostCompanyLifecycleStateView {
    fn from_domain(instrument_id: String, value: &CompanyLifecycleStateV1) -> Self {
        Self {
            instrument_id,
            identity: HostCompanyIdentityView::from_domain(value.identity()),
            market_existence: value.market_existence(),
            observation_quality: value.observation_quality(),
            history_maturity: value.history_maturity(),
            ownership_review: value.ownership_review(),
            instrument_lifecycle: value.instrument_lifecycle(),
            listed: value.listed(),
            lifecycle_version: value.lifecycle_version(),
            valid_observation_windows: value.valid_observation_windows(),
            consecutive_complete_present_scans: value.consecutive_complete_present_scans(),
            consecutive_complete_missing_scans: value.consecutive_complete_missing_scans(),
            consecutive_rebirth_scans: value.consecutive_rebirth_scans(),
            consecutive_ownership_stable_scans: value.consecutive_ownership_stable_scans(),
            consecutive_below_delist_scans: value.consecutive_below_delist_scans(),
            last_valid_observation_game_day: value.last_valid_observation_game_day(),
            last_source_observation_hash: value.last_source_observation_hash().map(str::to_owned),
            market_fingerprint_set_hash: value.market_fingerprint_set_hash().to_owned(),
            ownership_evidence_hash: value.ownership_evidence_hash().to_owned(),
            coverage_ppm: value.coverage().ppm(),
            economic_flow_proxy: value.economic_flow_proxy(),
            asset_proxy: value.asset_proxy(),
            mobile_economic_flow_proxy: value.mobile_economic_flow_proxy(),
            mobile_asset_proxy: value.mobile_asset_proxy(),
            covered_market_ids: value.covered_market_ids().to_vec(),
            market_observations: value
                .market_observations()
                .iter()
                .map(HostCompanyMarketObservationView::from_domain)
                .collect(),
            missing_market_ids: value.missing_market_ids().to_vec(),
            blockers: value.blockers().to_vec(),
            policy_hash: value.policy_hash().to_owned(),
            state_hash: value.state_hash().to_owned(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct HostCompanyIdentityView {
    company_id: String,
    aggregation_kind: CompanyAggregationKindV1,
    faction_id: String,
    normalized_sector: String,
    independent_market_id: Option<String>,
    generation: u64,
    display_name_key: String,
    catalog_origin: Option<HostCompanyCatalogOriginView>,
}

impl HostCompanyIdentityView {
    fn from_domain(value: &CompanyIdentityV1) -> Self {
        Self {
            company_id: value.company_id().to_owned(),
            aggregation_kind: value.aggregation_kind(),
            faction_id: value.faction_id().to_owned(),
            normalized_sector: value.normalized_sector().to_owned(),
            independent_market_id: value.independent_market_id().map(str::to_owned),
            generation: value.generation(),
            display_name_key: value.display_name_key().to_owned(),
            catalog_origin: value
                .catalog_origin()
                .map(HostCompanyCatalogOriginView::from_domain),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct HostCompanyCatalogOriginView {
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    profile_id: String,
}

impl HostCompanyCatalogOriginView {
    fn from_domain(value: &CompanyCatalogOriginV1) -> Self {
        Self {
            source_mod_id: value.source_mod_id().to_owned(),
            faction_id: value.faction_id().to_owned(),
            category_id: value.category_id().to_owned(),
            profile_id: value.profile_id().to_owned(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct HostCompanyMarketObservationView {
    market_id: String,
    market_instance_id: String,
    market_fingerprint_hash: String,
    owner_faction_id: Option<String>,
    ownership: CompanyMarketOwnership,
    visibility: CompanyMarketVisibility,
    normalized_sector: String,
    sector_classified: bool,
    coverage_ppm: i64,
    economic_flow_proxy: u64,
    asset_proxy: u64,
    readable: bool,
    active_economy: bool,
    market_generation: u64,
    replacement_evidence: bool,
    eligible_for_default_npc_aggregation: bool,
}

impl HostCompanyMarketObservationView {
    fn from_domain(value: &CompanyMarketObservationV1) -> Self {
        Self {
            market_id: value.market_id().to_owned(),
            market_instance_id: value.market_instance_id().to_owned(),
            market_fingerprint_hash: value.market_fingerprint_hash().to_owned(),
            owner_faction_id: value.owner_faction_id().map(str::to_owned),
            ownership: value.ownership(),
            visibility: value.visibility(),
            normalized_sector: value.normalized_sector().to_owned(),
            sector_classified: value.sector_classified(),
            coverage_ppm: value.coverage().ppm(),
            economic_flow_proxy: value.economic_flow_proxy(),
            asset_proxy: value.asset_proxy(),
            readable: value.readable(),
            active_economy: value.active_economy(),
            market_generation: value.market_generation(),
            replacement_evidence: value.replacement_evidence(),
            eligible_for_default_npc_aggregation: value.eligible_for_default_npc_aggregation(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostCompanyNewsEntryView {
    entry_id: String,
    company_id: String,
    market_id: Option<String>,
    game_day: u64,
    tick: u64,
    kind: String,
    source_id: String,
    source_hash: String,
    signal_kind: Option<String>,
    effective_pressure_delta_bps: Option<i64>,
    lifecycle_reason: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct HostIndustryDisruptionLedgerView {
    last_game_day: i64,
    observation_hash: String,
    facilities: Vec<HostIndustryDisruptionFacilityView>,
    state_hash: String,
}

impl HostIndustryDisruptionLedgerView {
    fn from_domain(value: &IndustryDisruptionLedgerSnapshotV1) -> Self {
        Self {
            last_game_day: value.last_game_day(),
            observation_hash: value.observation_hash().to_owned(),
            facilities: value
                .facilities()
                .iter()
                .map(HostIndustryDisruptionFacilityView::from_domain)
                .collect(),
            state_hash: value.state_hash().to_owned(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct HostIndustryDisruptionFacilityView {
    facility_id: String,
    monthly_income_minor_units: Option<i64>,
    remaining_disrupted_days_milli: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    functional: bool,
    disrupted: bool,
}

impl HostIndustryDisruptionFacilityView {
    fn from_domain(value: &IndustryDisruptionFacilityEvidenceV1) -> Self {
        Self {
            facility_id: value.facility_id().to_owned(),
            monthly_income_minor_units: value.monthly_income_minor_units(),
            remaining_disrupted_days_milli: value.remaining_disrupted_days_milli(),
            permanent_damage_minor_units: value.permanent_damage_minor_units(),
            restart_cost_minor_units: value.restart_cost_minor_units(),
            functional: value.functional(),
            disrupted: value.disrupted(),
        }
    }
}

fn request_failure(observation: &Observation, message: &str) -> LiveFailure {
    failure("SXB-LIVE-REQUEST", observation, message)
}

fn snapshot_failure(observation: &Observation, message: impl Into<String>) -> LiveFailure {
    failure("SXB-LIVE-SNAPSHOT", observation, message)
}

fn failure(
    code: &'static str,
    observation: &Observation,
    message: impl Into<String>,
) -> LiveFailure {
    LiveFailure::with_observation(code, observation.clone()).diagnostic_with(message)
}

// @sxb-wire-bindings-begin live_runtime_host_snapshot.rs
#[path = "wire_generated/live_runtime_host_snapshot.rs"]
mod _sxb_wire_generated_live_runtime_host_snapshot;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_host_snapshot::*;
// @sxb-wire-bindings-end live_runtime_host_snapshot.rs

#[cfg(test)]
mod tests {
    use super::super::*;
    use crate::{
        dispatch_live_runtime_buffer_operation,
        LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY,
        LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_SNAPSHOT,
    };
    use serde_json::{json, Value};
    use std::error::Error;

    fn dispatch(handle: u64, operation: i32, request: &str) -> Result<Value, Box<dyn Error>> {
        let encoded = dispatch_live_runtime_buffer_operation(handle, operation, request)
            .map_err(|status| format!("dispatch failed with status {status}"))?;
        Ok(serde_json::from_str(&encoded)?)
    }

    fn initialized_handle() -> Result<(u64, u64), Box<dyn Error>> {
        let response: Value = serde_json::from_str(&super::super::initialize_test_fixture())?;
        let handle = response["handleId"]
            .as_u64()
            .ok_or_else(|| format!("initialized handle is missing: {response}"))?;
        let sequence = response["sequence"]
            .as_u64()
            .ok_or("initialized sequence is missing")?;
        Ok((handle, sequence))
    }

    #[test]
    fn host_snapshot_and_price_history_are_fenced_and_preserve_sequence(
    ) -> Result<(), Box<dyn Error>> {
        let _guard = LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let (handle, sequence) = initialized_handle()?;
        let snapshot_request = json!({
            "schemaVersion": 1,
            "accountId": "acct-alpha",
            "riskPolicyId": "stock-risk-retail-2x-v1",
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence
        });
        let snapshot = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_SNAPSHOT,
            &snapshot_request.to_string(),
        )?;
        assert_eq!(snapshot["status"], "HOST_RUNTIME_SNAPSHOT", "{snapshot}");
        assert_eq!(snapshot["sequence"], sequence);
        let recent = snapshot["result"]["recentCleanMarks"]["equity:aaa"]
            .as_array()
            .ok_or("recent clean marks are missing")?;
        assert_eq!(recent.len(), 1);
        assert!(snapshot["result"]["previousCleanMarks"]
            .as_object()
            .is_some_and(|values| !values.contains_key("equity:aaa")));
        assert!(snapshot["result"]["market"]["lanes"]
            .as_array()
            .is_some_and(|lanes| lanes.len() == 2));
        assert!(snapshot["result"]["companies"]["bound"] == false);

        let history_request = json!({
            "schemaVersion": 1,
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "instrumentId": "equity:aaa",
            "maximumSamples": 10
        });
        let history = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY,
            &history_request.to_string(),
        )?;
        assert_eq!(history["status"], "HOST_RUNTIME_PRICE_HISTORY", "{history}");
        assert_eq!(history["sequence"], sequence);
        let samples = history["result"]["samples"]
            .as_array()
            .ok_or("price history samples are missing")?;
        assert_eq!(samples.len(), 1);
        assert_eq!(samples[0]["dayId"], 1);
        assert_eq!(samples[0]["tick"], 0);
        assert_eq!(samples[0]["priceRaw"], recent[0]);
        assert!(samples[0]["marketActivityVolumeUnits"]
            .as_u64()
            .is_some_and(|value| value > 0));

        let mut before_first = history_request.clone();
        before_first["beforeDayId"] = json!(1);
        before_first["beforeTick"] = json!(0);
        let older = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY,
            &before_first.to_string(),
        )?;
        assert_eq!(older["status"], "HOST_RUNTIME_PRICE_HISTORY", "{older}");
        assert_eq!(older["result"]["samples"].as_array().map(Vec::len), Some(0));

        let mut intraday_request = history_request.clone();
        intraday_request["includeIntraday"] = json!(true);
        let intraday = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY,
            &intraday_request.to_string(),
        )?;
        assert_eq!(
            intraday["status"], "HOST_RUNTIME_PRICE_HISTORY",
            "{intraday}"
        );
        let intraday_samples = intraday["result"]["samples"]
            .as_array()
            .ok_or("intraday samples are missing")?;
        assert_eq!(intraday_samples.len(), 1);
        assert_eq!(intraday_samples[0]["dayId"], 1);
        assert_eq!(intraday_samples[0]["tick"], 0);
        assert_eq!(intraday_samples[0]["priceRaw"], recent[0]);
        assert_eq!(intraday_samples[0]["marketActivityVolumeUnits"], 0);

        let mut too_large = history_request.clone();
        too_large["maximumSamples"] = json!(5_001);
        let rejected = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY,
            &too_large.to_string(),
        )?;
        assert_eq!(rejected["status"], "ERROR", "{rejected}");
        assert_eq!(rejected["diagnosticCode"], "SXB-LIVE-REQUEST");

        let mut unpaired = history_request;
        unpaired["beforeDayId"] = json!(1);
        let rejected = dispatch(
            handle,
            LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_PRICE_HISTORY,
            &unpaired.to_string(),
        )?;
        assert_eq!(rejected["status"], "ERROR", "{rejected}");
        assert_eq!(rejected["diagnosticCode"], "SXB-LIVE-REQUEST");

        Ok(())
    }

    #[test]
    fn company_observation_context_is_lightweight_and_fenced() -> Result<(), Box<dyn Error>> {
        let _guard = LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let (handle, sequence) = initialized_handle()?;
        let (observation, status, result) =
            super::op_159_read_company_observation_context_live_typed(
                handle,
                super::ReadCompanyObservationContextRequest {
                    expected_generation: "0000000001".to_owned(),
                    expected_sequence: sequence,
                },
            )
            .map_err(|_| "company observation context failed")?;
        assert_eq!(status, "AVAILABLE");
        assert_eq!(observation.sequence, sequence);
        assert!(result.states.is_empty());
        assert!(result.industry_disruption.is_none());
        let rejected = super::op_159_read_company_observation_context_live_typed(
            handle,
            super::ReadCompanyObservationContextRequest {
                expected_generation: "0000000001".to_owned(),
                expected_sequence: sequence.saturating_add(1),
            },
        );
        assert!(rejected.is_err());
        Ok(())
    }

    #[test]
    fn market_day_open_carry_is_lightweight_and_fenced() -> Result<(), Box<dyn Error>> {
        let _guard = LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let (handle, sequence) = initialized_handle()?;
        let (observation, status, result) = super::op_160_read_market_day_open_carry_live_typed(
            handle,
            super::ReadMarketDayOpenCarryRequest {
                expected_generation: "0000000001".to_owned(),
                expected_sequence: sequence,
            },
        )
        .map_err(|_| "market day-open carry failed")?;
        assert_eq!(status, "AVAILABLE");
        assert_eq!(observation.sequence, sequence);
        assert_eq!(result.lanes.len(), 2);
        assert!(result
            .lanes
            .iter()
            .all(|lane| lane.snapshot_hash.len() == 64));
        let rejected = super::op_160_read_market_day_open_carry_live_typed(
            handle,
            super::ReadMarketDayOpenCarryRequest {
                expected_generation: "0000000001".to_owned(),
                expected_sequence: sequence.saturating_add(1),
            },
        );
        assert!(rejected.is_err());
        Ok(())
    }

    #[test]
    fn company_news_archive_is_on_demand_and_fenced() -> Result<(), Box<dyn Error>> {
        let _guard = LIVE_RUNTIME_TEST_LOCK
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner());
        let (handle, sequence) = initialized_handle()?;
        let (observation, status, result) = super::op_161_read_company_news_archive_live_typed(
            handle,
            super::ReadCompanyNewsArchiveRequest {
                expected_generation: "0000000001".to_owned(),
                expected_sequence: sequence,
            },
        )
        .map_err(|_| "company news archive read failed")?;
        assert_eq!(status, "AVAILABLE");
        assert_eq!(observation.sequence, sequence);
        assert!(!result.archive.bound);
        assert!(result.archive.news_entries.is_empty());
        assert!(result.archive.news_state_hash.is_empty());
        let rejected = super::op_161_read_company_news_archive_live_typed(
            handle,
            super::ReadCompanyNewsArchiveRequest {
                expected_generation: "0000000001".to_owned(),
                expected_sequence: sequence.saturating_add(1),
            },
        );
        assert!(rejected.is_err());
        Ok(())
    }

    #[test]
    fn company_news_retention_keeps_exact_two_year_boundary() {
        let current_day = 1_000_u64;
        let floor = current_day.saturating_sub(720);
        assert!(super::company_news_day_is_retained(280, floor));
        assert!(!super::company_news_day_is_retained(279, floor));
        assert!(super::company_news_day_is_retained(0, 0));
    }
}
