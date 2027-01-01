//! ABI117 单一市场会话推进入口。
//!
//! 在同一个 committed 候选中完成逐 tick 成交与冲击、跨日闭市和开盘、公司日观察、基金与
//! 分红服务时钟派生；生产请求只接收原始 OBSERVED/FROZEN lane 观察，完整 facts 解析仅作为测试兼容 oracle。

use super::attach_observation;
use super::company_day::ShutdownFacilityRequest;
use super::company_lifecycle::{CompanyLifecyclePolicyRequest, CompanyObservationBatchRequest};
use super::{
    commit_committed_candidate_typed, fence, fence_generation, run_handle, runtime_failure,
    share_company_day_domain, LiveCommittedStateV1, LiveFailure, Observation,
};
#[cfg(test)]
use super::{guarded, parse_request, LiveHandleResponse};
use serde::{Deserialize, Deserializer, Serialize};
#[cfg(test)]
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use std::sync::Arc;
#[cfg(test)]
use sxb_application::advance_live_market_session;
use sxb_application::{
    effective_pressure_delta_bps, market_advance_request_hash,
    pending_public_events::PublicEventStoreV1, LiveCompanyDayObservationV1,
    LiveMarketAdvanceCompanyDayV1, LiveMarketAdvanceDividendServiceV1,
    LiveMarketAdvanceFundServiceV1, LiveMarketAdvanceOpenDayV1, LiveMarketAdvancePlanV1,
    LiveMarketAdvancePositionV1, LiveMarketAdvanceResultV1, LiveMarketAdvanceTickV1,
    LiveMarketSideDomainStateV1, LiveRuntimeError, LiveRuntimeErrorCode,
};
use sxb_canonical::{
    decode_binary_snapshot, BinarySnapshotKind, BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
};
use sxb_corporate::{
    decode_company_catalog_binary, encode_dividend_runtime_snapshot_binary, CompanyDayDomainV1,
    ShutdownBaselineObservationV1,
};
use sxb_funds::encode_fund_runtime_snapshot_binary;
use sxb_market::{
    DataQuality, MarketClockTargetV1, MarketDayOpenFrozenLaneV1, MarketDayOpenLaneObservationV1,
    MarketDayOpenLiquidityPolicyV1, MarketDayOpenObservationV1, MarketDayOpenObservedLaneV1,
    MarketDayOpenParticipantLiquidityV1, MarketDayOpenParticipantObservationV1,
    MarketDayOpenParticipantOpenV1, MarketDayOpenTickPolicyV1,
};
#[cfg(test)]
use sxb_market::{
    FillStagedCommitMarketStateV1, InstrumentAvailability, InstrumentStatus, MarketDayOpenFactsV1,
    MarketDayOpenLaneFactsV1, MarketDayOpenLaneInputV1,
};
use sxb_types::{Price, Quantity, RateBps, RatePpm};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct AdvanceMarketSessionRequest {
    schema_version: u32,
    #[serde(default)]
    request_id: Option<String>,
    expected_generation: String,
    expected_sequence: u64,
    target: MarketTargetDto,
    day_open_facts: Vec<DayOpenEntryDto>,
    #[serde(default)]
    company_day_observations: Vec<CompanyDayObservationDto>,
}

#[derive(Serialize)]
struct MarketAdvanceHashInput<'a> {
    schema_version: u32,
    request_id: Option<&'a str>,
    target: &'a MarketTargetDto,
    day_open_facts: &'a [DayOpenEntryDto],
    company_day_observations: &'a [CompanyDayObservationDto],
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarketTargetDto {
    day_id: u64,
    local_tick: u32,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RawDayOpenObservationDto {
    day_id: u64,
    lanes: Vec<RawDayOpenLaneDto>,
}

#[derive(Deserialize, Serialize)]
#[serde(
    tag = "kind",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum RawDayOpenLaneDto {
    Observed {
        instrument_id: String,
        external_reference_price_raw: i64,
        shares_outstanding_units: i64,
        liquidity_policy: LiquidityPolicyDto,
        tick_allocation_policy_version: u64,
        tick_share_factor_ppm: i64,
        company_evidence_hash: String,
        valuation_evidence_hash: String,
        participant: Box<ParticipantObservationDto>,
    },
    Frozen {
        instrument_id: String,
        shares_outstanding_units: i64,
        liquidity_policy: LiquidityPolicyDto,
        tick_allocation_policy_version: u64,
        tick_share_factor_ppm: i64,
    },
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LiquidityPolicyDto {
    daily_liquidity_rate_ppm: i64,
    total_spread_rate_ppm: i64,
    maximum_daily_volume_units: i64,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ParticipantObservationDto {
    expected_war_risk_bps_minor_units: i64,
    previous_liquidity_snapshot_hash: String,
    open: ParticipantOpenObservationDto,
    liquidity: ParticipantLiquidityObservationDto,
    #[serde(default)]
    context_payload: Option<String>,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ParticipantOpenObservationDto {
    input_id: String,
    config_hash: String,
    participant_policy_version: u64,
    instrument_state_version: u64,
    participant_state_hash: String,
    previous_day_summary_hash: RequiredNullable<String>,
    retail_activity_delta_ppm: i64,
    institution_activity_delta_ppm: i64,
    faction_activity_delta_ppm: i64,
    retail_participation_ppm: i64,
    institution_participation_ppm: i64,
    faction_participation_ppm: i64,
    external_flow_pressure_bps_minor_units: i64,
    attention_ppm: i64,
    liquidity_stress_ppm: i64,
    borrow_supply_hint_units: i64,
    data_quality: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ParticipantLiquidityObservationDto {
    input_id: String,
    retail_flow_ppm: i64,
    institution_flow_ppm: i64,
    faction_flow_ppm: i64,
    retail_participation_ppm: i64,
    institution_participation_ppm: i64,
    faction_participation_ppm: i64,
    flow_pressure_bps_minor_units: i64,
}

#[derive(Serialize)]
#[serde(transparent)]
struct RequiredNullable<T>(Option<T>);

impl<'de, T> Deserialize<'de> for RequiredNullable<T>
where
    T: Deserialize<'de>,
{
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        Option::<T>::deserialize(deserializer).map(Self)
    }
}

#[cfg(not(test))]
type DayOpenEntryDto = RawDayOpenObservationDto;

#[cfg(test)]
#[derive(Deserialize, Serialize)]
#[serde(untagged)]
enum DayOpenEntryDto {
    Raw(RawDayOpenObservationDto),
    Legacy(LegacyDayOpenFactsDto),
}

#[cfg(test)]
#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LegacyDayOpenFactsDto {
    day_id: u64,
    lanes: Vec<LegacyDayOpenLaneDto>,
}

#[cfg(test)]
#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LegacyDayOpenLaneDto {
    instrument_id: String,
    reference_price_raw: i64,
    spread_bps: i64,
    effective_spread_bps: i64,
    base_volume_at_open_units: i64,
    tick_budget_units: Vec<i64>,
    liquidity_policy_version: u64,
    liquidity_policy_hash: String,
    tick_allocation_policy_version: u64,
    tick_allocation_policy_hash: String,
    tick_allocation_curve_hash: String,
    participant_open_input_id: String,
    participant_open_input_hash: String,
    participant_liquidity_input_id: String,
    participant_liquidity_input_hash: String,
    market_base_snapshot_hash: String,
    instrument_status: String,
    instrument_availability: String,
}

#[derive(Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyDayObservationDto {
    game_day: u64,
    #[serde(default)]
    catalog_snapshot: Option<Vec<u8>>,
    batch: CompanyObservationBatchRequest,
    policy: CompanyLifecyclePolicyRequest,
    #[serde(default)]
    shutdown_evidence: Option<Vec<ShutdownFacilityRequest>>,
    #[serde(default)]
    mobile_operating_observations: Vec<super::company_day::MobileOperatingObservationRequest>,
    #[serde(default)]
    quarterly_financial_observations: Vec<super::company_day::QuarterlyFinancialObservationRequest>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct AdvanceMarketPosition {
    pub(super) day_id: u64,
    pub(super) local_tick: u32,
    pub(super) ledger_tick: u64,
    pub(super) closed: bool,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct AdvanceMarketTick {
    pub(super) day_id: u64,
    pub(super) local_tick: u32,
    pub(super) ledger_tick: u64,
    pub(super) fill_ids: Vec<String>,
    pub(super) expired_order_ids: Vec<String>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct AdvanceMarketOpenDay {
    pub(super) day_id: u64,
    pub(super) facts_hash: String,
    pub(super) bundle_hash: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct AdvanceMarketCompanyDay {
    pub(super) game_day: u64,
    pub(super) status: String,
    pub(super) reason_code: Option<String>,
    pub(super) lifecycle_status: Option<String>,
    pub(super) lifecycle_reason_code: Option<String>,
    pub(super) shutdown_baseline: String,
    pub(super) state_hash: String,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct AdvanceMarketFundService {
    pub(super) before_tick: Option<i64>,
    pub(super) before_day: Option<u64>,
    pub(super) after_tick: Option<i64>,
    pub(super) after_day: Option<u64>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct AdvanceMarketDividendService {
    pub(super) before_day: Option<u64>,
    pub(super) after_day: Option<u64>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct AdvanceMarketSessionResult {
    pub(super) status: String,
    pub(super) request_id: String,
    pub(super) from: AdvanceMarketPosition,
    pub(super) to: AdvanceMarketPosition,
    pub(super) ticks: Vec<AdvanceMarketTick>,
    pub(super) closed_days: Vec<u64>,
    pub(super) opened_days: Vec<AdvanceMarketOpenDay>,
    pub(super) company_days: Vec<AdvanceMarketCompanyDay>,
    pub(super) fund_service: AdvanceMarketFundService,
    pub(super) dividend_service: AdvanceMarketDividendService,
    pub(super) reason_code: Option<String>,
    pub(super) diagnostic_code: Option<String>,
    pub(super) diagnostic: Option<String>,
}

impl From<LiveMarketAdvanceResultV1> for AdvanceMarketSessionResult {
    fn from(value: LiveMarketAdvanceResultV1) -> Self {
        Self {
            status: value.status,
            request_id: value.request_id,
            from: AdvanceMarketPosition::from(value.from),
            to: AdvanceMarketPosition::from(value.to),
            ticks: value
                .ticks
                .into_iter()
                .map(AdvanceMarketTick::from)
                .collect(),
            closed_days: value.closed_days,
            opened_days: value
                .opened_days
                .into_iter()
                .map(AdvanceMarketOpenDay::from)
                .collect(),
            company_days: value
                .company_days
                .into_iter()
                .map(AdvanceMarketCompanyDay::from)
                .collect(),
            fund_service: AdvanceMarketFundService::from(value.fund_service),
            dividend_service: AdvanceMarketDividendService::from(value.dividend_service),
            reason_code: value.reason_code,
            diagnostic_code: value.diagnostic_code,
            diagnostic: value.diagnostic,
        }
    }
}

impl From<LiveMarketAdvancePositionV1> for AdvanceMarketPosition {
    fn from(value: LiveMarketAdvancePositionV1) -> Self {
        Self {
            day_id: value.day_id,
            local_tick: value.local_tick,
            ledger_tick: value.ledger_tick,
            closed: value.closed,
        }
    }
}

impl From<LiveMarketAdvanceTickV1> for AdvanceMarketTick {
    fn from(value: LiveMarketAdvanceTickV1) -> Self {
        Self {
            day_id: value.day_id,
            local_tick: value.local_tick,
            ledger_tick: value.ledger_tick,
            fill_ids: value.fill_ids,
            expired_order_ids: value.expired_order_ids,
        }
    }
}

impl From<LiveMarketAdvanceOpenDayV1> for AdvanceMarketOpenDay {
    fn from(value: LiveMarketAdvanceOpenDayV1) -> Self {
        Self {
            day_id: value.day_id,
            facts_hash: value.facts_hash,
            bundle_hash: value.bundle_hash,
        }
    }
}

impl From<LiveMarketAdvanceCompanyDayV1> for AdvanceMarketCompanyDay {
    fn from(value: LiveMarketAdvanceCompanyDayV1) -> Self {
        Self {
            game_day: value.game_day,
            status: value.status,
            reason_code: value.reason_code,
            lifecycle_status: value.lifecycle_status,
            lifecycle_reason_code: value.lifecycle_reason_code,
            shutdown_baseline: value.shutdown_baseline,
            state_hash: value.state_hash,
        }
    }
}

impl From<LiveMarketAdvanceFundServiceV1> for AdvanceMarketFundService {
    fn from(value: LiveMarketAdvanceFundServiceV1) -> Self {
        Self {
            before_tick: value.before_tick,
            before_day: value.before_day,
            after_tick: value.after_tick,
            after_day: value.after_day,
        }
    }
}

impl From<LiveMarketAdvanceDividendServiceV1> for AdvanceMarketDividendService {
    fn from(value: LiveMarketAdvanceDividendServiceV1) -> Self {
        Self {
            before_day: value.before_day,
            after_day: value.after_day,
        }
    }
}

struct AdvanceMarketSessionOutcome {
    observation: Observation,
    status: &'static str,
    result: AdvanceMarketSessionResult,
    diagnostic_code: Option<String>,
    diagnostic: Option<String>,
}

/// 执行一次原子 committed 市场会话推进。
#[cfg(test)]
pub(crate) fn advance_market_session(handle_id: u64, source: &str) -> String {
    guarded(Some(handle_id), || {
        match run_handle(handle_id, |entry| {
            let before = entry.observation()?;
            let request: AdvanceMarketSessionRequest =
                parse_request(source).map_err(|failure| attach_observation(failure, &before))?;
            advance_market_session_entry(entry, request)
        }) {
            Ok(outcome) => match serde_json::to_value(&outcome.result) {
                Ok(value) if outcome.status == "REJECTED" => {
                    LiveHandleResponse::rejected(handle_id, outcome.observation, value)
                }
                Ok(value) => LiveHandleResponse::success(
                    outcome.status,
                    handle_id,
                    outcome.observation,
                    Some(value),
                    None,
                ),
                Err(error) => LiveHandleResponse::failure(
                    Some(handle_id),
                    LiveFailure::with_observation(
                        "SXB-LIVE-MARKET-ADVANCE-RESULT",
                        outcome.observation,
                    )
                    .diagnostic_with(error.to_string()),
                ),
            },
            Err(failure) => LiveHandleResponse::failure(Some(handle_id), failure),
        }
    })
}

pub(crate) fn op_117_advance_market_session_wire_typed(
    handle_id: u64,
    request: &sxb_protocol::generated::sxb::protocol::SxbOp117AdvanceMarketSessionRequestV1T,
) -> Result<
    super::live_protocol_dispatch::TypedSuccess,
    super::live_protocol_dispatch::LiveDispatchFailure,
> {
    let request = decode_op_117_request(request)
        .map_err(super::live_protocol_dispatch::LiveDispatchFailure::request)?;
    let outcome = run_handle(handle_id, |entry| {
        advance_market_session_entry(entry, request)
    })
    .map_err(|failure| {
        super::live_protocol_dispatch::LiveDispatchFailure::from_live_failure(handle_id, failure)
    })?;
    let result = encode_op_117_result(outcome.result)
        .map_err(super::live_protocol_dispatch::LiveDispatchFailure::request)?;
    let status = super::live_protocol_dispatch::status_from_name(outcome.status)
        .map_err(super::live_protocol_dispatch::LiveDispatchFailure::request)?;
    Ok(super::live_protocol_dispatch::TypedSuccess {
        status,
        diagnostic_code: outcome.diagnostic_code,
        diagnostic: outcome.diagnostic,
        handle_id: Some(handle_id),
        observation: Some(super::live_protocol_dispatch::wire_observation(
            &outcome.observation,
        )),
        result: sxb_protocol::OperationResultLowT::NONE,
        high_result: sxb_protocol::OperationResultHighT::SxbOp117AdvanceMarketSessionResultV1(
            Box::new(result),
        ),
    })
}

fn advance_market_session_entry(
    entry: &mut super::HandleEntry,
    request: AdvanceMarketSessionRequest,
) -> Result<AdvanceMarketSessionOutcome, LiveFailure> {
    let before = entry.observation()?;
    if request.schema_version != SCHEMA_VERSION {
        return Err(LiveFailure::with_observation("SXB-LIVE-REQUEST", before)
            .diagnostic_with("market advance schemaVersion must be 1"));
    }
    fence_generation(entry, &request.expected_generation, &before)?;
    let request_hash = market_advance_request_hash(&MarketAdvanceHashInput {
        schema_version: request.schema_version,
        request_id: request.request_id.as_deref(),
        target: &request.target,
        day_open_facts: &request.day_open_facts,
        company_day_observations: &request.company_day_observations,
    })
    .map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-MARKET-ADVANCE-REQUEST", before.clone())
            .diagnostic_with(error.to_string())
    })?;
    let request_id = match request.request_id.as_deref() {
        Some("") => {
            return Err(LiveFailure::with_observation("SXB-LIVE-REQUEST", before)
                .diagnostic_with("market advance requestId must not be empty"));
        }
        Some(value) => value.to_owned(),
        None => format!("sxb-market-{request_hash}"),
    };
    if let Some(existing) = entry.committed.market.receipt(&request_id) {
        if existing.request_hash() != request_hash {
            return Ok(rejected_market_outcome(
                before,
                &request_id,
                "IDEMPOTENCY_CONFLICT",
                "SXB-LIVE-MARKET-ADVANCE-IDEMPOTENCY",
                "market advance requestId was reused with another payload",
            ));
        }
        let result = result_with_status_typed(existing.result_snapshot(), "REPLAYED", &before)?;
        return Ok(success_market_outcome(before, "REPLAYED", result));
    }
    fence(
        entry,
        &request.expected_generation,
        request.expected_sequence,
        &before,
    )?;

    let clock = entry.committed.market.clock();
    let target = MarketClockTargetV1::new(request.target.day_id, request.target.local_tick)
        .map_err(|error| {
            LiveFailure::with_observation("SXB-LIVE-MARKET-ADVANCE-REQUEST", before.clone())
                .diagnostic_with(error.to_string())
        })?;
    let day_open_inputs = decode_day_open_inputs(
        &request.day_open_facts,
        &request.expected_generation,
        clock.ticks_per_day(),
        clock.lanes().markets().len(),
        &before,
    )?;
    // 公司新闻必须保留跨月公开信号，但市场推进只携带当日参与者上下文。这里在消费
    // 原始日开观察前抽取稳定信号候选，待公司日域提交后再映射到公司身份并写入档案。
    let historical_news_signals = match &day_open_inputs {
        DecodedDayOpenInputsV1::Raw(observations) => {
            collect_historical_news_signal_candidates(observations, &before)?
        }
        #[cfg(test)]
        DecodedDayOpenInputsV1::Legacy(_) => Vec::new(),
    };
    let company_day_observations = request
        .company_day_observations
        .iter()
        .map(|value| decode_company_observation(value, &before))
        .collect::<Result<Vec<_>, _>>()?;
    let side_domains = LiveMarketSideDomainStateV1 {
        fund_runtime: entry
            .committed
            .fund_runtime
            .as_deref()
            .map(|value| value.owner.clone()),
        dividend_runtime: entry
            .committed
            .dividend_runtime
            .as_deref()
            .map(|value| value.owner.clone()),
        company_day: entry
            .committed
            .company_day
            .as_deref()
            .map(|value| value.domain.clone()),
    };
    let outcome_result = match day_open_inputs {
        DecodedDayOpenInputsV1::Raw(observations) => LiveMarketAdvancePlanV1::execute_raw_day_open(
            entry.committed.runtime.clone(),
            (*entry.committed.market).clone(),
            side_domains,
            request_id.clone(),
            request_hash,
            target,
            observations,
            company_day_observations,
        ),
        #[cfg(test)]
        DecodedDayOpenInputsV1::Legacy(day_open_facts) => {
            let plan = LiveMarketAdvancePlanV1 {
                request_id: request_id.clone(),
                request_hash,
                target,
                day_open_facts,
                company_day_observations,
            };
            advance_live_market_session(
                entry.committed.runtime.clone(),
                (*entry.committed.market).clone(),
                side_domains,
                plan,
            )
        }
    };
    let outcome = match outcome_result {
        Ok(value) => value,
        Err(error) => {
            if is_rejected_domain_error(error.code()) {
                return Ok(rejected_domain_market_outcome(before, &request_id, error));
            }
            return Err(runtime_failure(error, Some(before)));
        }
    };
    if outcome.replayed {
        let result = result_with_status_typed(&outcome.result_snapshot, "REPLAYED", &before)?;
        return Ok(success_market_outcome(before, "REPLAYED", result));
    }

    let fund_runtime = match outcome.side_domains.fund_runtime {
        Some(owner) => {
            let encoded = encode_fund_runtime_snapshot_binary(&owner).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-FUND", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
            Some(
                super::funds::share_fund_runtime(
                    owner,
                    encoded.len(),
                    entry.committed.fund_runtime.as_ref(),
                )
                .map_err(|failure| attach_observation(failure, &before))?,
            )
        }
        None => None,
    };
    let dividend_runtime = match outcome.side_domains.dividend_runtime {
        Some(owner) => {
            let encoded = encode_dividend_runtime_snapshot_binary(&owner).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-DIVIDEND", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
            Some(
                super::dividends::share_dividend_runtime(
                    owner,
                    encoded.len(),
                    entry.committed.dividend_runtime.as_ref(),
                )
                .map_err(|failure| attach_observation(failure, &before))?,
            )
        }
        None => None,
    };
    let public_events = record_historical_company_news(
        entry.committed.public_events.as_deref(),
        outcome.side_domains.company_day.as_ref(),
        &historical_news_signals,
        &before,
    )?;
    let company_day = outcome
        .side_domains
        .company_day
        .map(share_company_day_domain)
        .transpose()
        .map_err(|failure| attach_observation(failure, &before))?;
    let public_events = match public_events.as_ref() {
        Some(store) => {
            let day_id = i64::try_from(outcome.market.clock().day_id()).map_err(|_| {
                LiveFailure::with_observation("SXB-LIVE-OVERFLOW", before.clone())
                    .diagnostic_with("market day exceeds public event day range")
            })?;
            let mut pruned = store.clone();
            pruned.advance_to_day(day_id).map_err(|error| {
                LiveFailure::with_observation("SXB-LIVE-PUBLIC-EVENT", before.clone())
                    .diagnostic_with(error.to_string())
            })?;
            Some(Arc::new(pruned))
        }
        None => None,
    };
    let committed = LiveCommittedStateV1 {
        runtime: outcome.runtime,
        market: Arc::new(outcome.market),
        primary_instrument_id: entry.committed.primary_instrument_id.clone(),
        bootstrap_hash: entry.committed.bootstrap_hash.clone(),
        product_catalog: entry.committed.product_catalog.clone(),
        product_quotes: entry.committed.product_quotes.clone(),
        fund_runtime,
        dividend_runtime,
        company_day,
        campaign_start_configuration: entry.committed.campaign_start_configuration.clone(),
        termination_events: entry.committed.termination_events.clone(),
        termination_store: entry.committed.termination_store.clone(),
        public_events,
    };
    let result = result_with_status_typed(&outcome.result_snapshot, "APPLIED", &before)?;
    let (observation, status, result) =
        commit_committed_candidate_typed(entry, committed, before, "APPLIED", result)?;
    Ok(success_market_outcome(observation, status, result))
}

enum DecodedDayOpenInputsV1 {
    Raw(Vec<MarketDayOpenObservationV1>),
    #[cfg(test)]
    Legacy(BTreeMap<u64, MarketDayOpenFactsV1>),
}

#[derive(Clone, Debug)]
struct HistoricalNewsSignalCandidate {
    instrument_id: String,
    game_day: i64,
    market_id: String,
    related_commodity_id: Option<String>,
    signal_kind: String,
    source_id: String,
    source_hash: String,
    effective_pressure_delta_bps: i64,
}

fn collect_historical_news_signal_candidates(
    observations: &[MarketDayOpenObservationV1],
    before: &Observation,
) -> Result<Vec<HistoricalNewsSignalCandidate>, LiveFailure> {
    let mut result = Vec::new();
    let mut seen = BTreeSet::new();
    for observation in observations {
        for (instrument_id, lane) in observation.lanes() {
            let MarketDayOpenLaneObservationV1::Observed(observed) = lane else {
                continue;
            };
            let Some(context) = observed.participant.participant_context.as_ref() else {
                continue;
            };
            for signal in context.source_signals() {
                // 当前条件由 ABI78 单独投影，且每天可能因刷新而生成新哈希；只有可恢复的
                // 公开事件信号才进入长期新闻档案，避免把每日行情状态当成新事件。
                if signal.source_id.starts_with("sxb.condition.")
                    && !signal.source_id.ends_with(".recovery")
                {
                    continue;
                }
                let game_day = i64::try_from(signal.source_day).map_err(|_| {
                    LiveFailure::with_observation("SXB-LIVE-PUBLIC-EVENT", before.clone())
                        .diagnostic_with("historical company news signal day exceeds signed range")
                })?;
                if game_day < 0 {
                    return Err(LiveFailure::with_observation(
                        "SXB-LIVE-PUBLIC-EVENT",
                        before.clone(),
                    )
                    .diagnostic_with("historical company news signal day is negative"));
                }
                let Some(effective_pressure_delta_bps) = effective_pressure_delta_bps(
                    signal.pressure_delta_bps,
                    signal.source_weight_ppm,
                ) else {
                    return Err(LiveFailure::with_observation(
                        "SXB-LIVE-PUBLIC-EVENT",
                        before.clone(),
                    )
                    .diagnostic_with("historical company news signal pressure overflow"));
                };
                let key = (instrument_id.clone(), signal.source_hash.clone());
                if !seen.insert(key) {
                    continue;
                }
                result.push(HistoricalNewsSignalCandidate {
                    instrument_id: instrument_id.clone(),
                    game_day,
                    market_id: signal.market_id.clone(),
                    related_commodity_id: signal.related_commodity_id.clone(),
                    signal_kind: signal.kind.persisted_name().to_owned(),
                    source_id: signal.source_id.clone(),
                    source_hash: signal.source_hash.clone(),
                    effective_pressure_delta_bps,
                });
            }
        }
    }
    Ok(result)
}

fn record_historical_company_news(
    existing: Option<&PublicEventStoreV1>,
    company_day: Option<&CompanyDayDomainV1>,
    candidates: &[HistoricalNewsSignalCandidate],
    before: &Observation,
) -> Result<Option<PublicEventStoreV1>, LiveFailure> {
    if candidates.is_empty() {
        return Ok(existing.cloned());
    }
    let Some(company_day) = company_day else {
        return Ok(existing.cloned());
    };
    let companies = company_day
        .lifecycle()
        .state_values()
        .map(|state| {
            (
                super::host_view::company_instrument_id(state.identity().company_id()),
                state.identity().company_id().to_owned(),
            )
        })
        .collect::<BTreeMap<_, _>>();
    let mut store = match existing {
        Some(store) => store.clone(),
        None => PublicEventStoreV1::empty().map_err(|failure| {
            LiveFailure::with_observation("SXB-LIVE-PUBLIC-EVENT", before.clone())
                .diagnostic_with(format!("historical company news store: {failure}"))
        })?,
    };
    let mut changed = false;
    for candidate in candidates {
        let Some(company_id) = companies.get(&candidate.instrument_id) else {
            continue;
        };
        let added = store
            .record_historical_company_news_signal(
                company_id,
                &candidate.market_id,
                candidate.related_commodity_id.as_deref(),
                candidate.game_day,
                &candidate.signal_kind,
                &candidate.source_id,
                &candidate.source_hash,
                candidate.effective_pressure_delta_bps,
            )
            .map_err(|failure| {
                LiveFailure::with_observation("SXB-LIVE-PUBLIC-EVENT", before.clone())
                    .diagnostic_with(format!("historical company news record: {failure}"))
            })?;
        changed |= added;
    }
    if existing.is_none() && !changed {
        return Ok(None);
    }
    Ok(Some(store))
}

#[cfg(not(test))]
fn decode_day_open_inputs(
    values: &[RawDayOpenObservationDto],
    _generation_id: &str,
    _ticks_per_day: u32,
    _lane_count: usize,
    before: &Observation,
) -> Result<DecodedDayOpenInputsV1, LiveFailure> {
    decode_raw_day_open_observations(values.iter(), before).map(DecodedDayOpenInputsV1::Raw)
}

#[cfg(test)]
fn decode_day_open_inputs(
    values: &[DayOpenEntryDto],
    generation_id: &str,
    ticks_per_day: u32,
    lane_count: usize,
    before: &Observation,
) -> Result<DecodedDayOpenInputsV1, LiveFailure> {
    let mut raw = Vec::new();
    let mut legacy = Vec::new();
    for value in values {
        match value {
            DayOpenEntryDto::Raw(value) => raw.push(value),
            DayOpenEntryDto::Legacy(value) => legacy.push(value),
        }
    }
    if !raw.is_empty() && !legacy.is_empty() {
        return Err(request_failure(
            before,
            "raw and legacy day-open entries cannot be mixed in one request",
        ));
    }
    if !legacy.is_empty() {
        return decode_legacy_day_open_facts(
            &legacy,
            generation_id,
            ticks_per_day,
            lane_count,
            before,
        )
        .map(DecodedDayOpenInputsV1::Legacy);
    }
    decode_raw_day_open_observations(raw, before).map(DecodedDayOpenInputsV1::Raw)
}

fn decode_raw_day_open_observations<'a, I>(
    values: I,
    before: &Observation,
) -> Result<Vec<MarketDayOpenObservationV1>, LiveFailure>
where
    I: IntoIterator<Item = &'a RawDayOpenObservationDto>,
{
    let mut observations = Vec::new();
    let mut previous_day = None;
    for value in values {
        if let Some(previous) = previous_day {
            if value.day_id <= previous {
                return Err(request_failure(
                    before,
                    "raw day-open observations must be strictly ordered by dayId",
                ));
            }
        }
        previous_day = Some(value.day_id);
        let mut lanes = BTreeMap::new();
        let mut previous_instrument: Option<String> = None;
        for lane in &value.lanes {
            let (instrument_id, decoded) = decode_raw_day_open_lane(lane, before)?;
            if let Some(previous) = previous_instrument.as_deref() {
                if instrument_id.as_str() <= previous {
                    return Err(request_failure(
                        before,
                        "raw day-open lanes must be strictly ordered by instrumentId",
                    ));
                }
            }
            previous_instrument = Some(instrument_id.clone());
            if lanes.insert(instrument_id, decoded).is_some() {
                return Err(request_failure(
                    before,
                    "duplicate raw day-open instrumentId",
                ));
            }
        }
        let observation = MarketDayOpenObservationV1::new(value.day_id, lanes)
            .map_err(|error| request_failure(before, error.to_string()))?;
        observations.push(observation);
    }
    Ok(observations)
}

fn decode_raw_day_open_lane(
    lane: &RawDayOpenLaneDto,
    before: &Observation,
) -> Result<(String, MarketDayOpenLaneObservationV1), LiveFailure> {
    match lane {
        RawDayOpenLaneDto::Observed {
            instrument_id,
            external_reference_price_raw,
            shares_outstanding_units,
            liquidity_policy,
            tick_allocation_policy_version,
            tick_share_factor_ppm,
            company_evidence_hash,
            valuation_evidence_hash,
            participant,
        } => {
            let decoded =
                MarketDayOpenLaneObservationV1::Observed(Box::new(MarketDayOpenObservedLaneV1 {
                    instrument_id: instrument_id.clone(),
                    external_reference_price: Price::from_raw(*external_reference_price_raw)
                        .map_err(|error| request_failure(before, error.to_string()))?,
                    shares_outstanding_units: *shares_outstanding_units,
                    liquidity_policy: decode_day_open_liquidity_policy(liquidity_policy, before)?,
                    tick_policy: decode_day_open_tick_policy(
                        *tick_allocation_policy_version,
                        *tick_share_factor_ppm,
                        before,
                    )?,
                    company_evidence_hash: company_evidence_hash.clone(),
                    valuation_evidence_hash: valuation_evidence_hash.clone(),
                    participant: decode_participant_observation(participant, before)?,
                }));
            Ok((instrument_id.clone(), decoded))
        }
        RawDayOpenLaneDto::Frozen {
            instrument_id,
            shares_outstanding_units,
            liquidity_policy,
            tick_allocation_policy_version,
            tick_share_factor_ppm,
        } => {
            let decoded = MarketDayOpenLaneObservationV1::Frozen(MarketDayOpenFrozenLaneV1 {
                instrument_id: instrument_id.clone(),
                shares_outstanding_units: *shares_outstanding_units,
                liquidity_policy: decode_day_open_liquidity_policy(liquidity_policy, before)?,
                tick_policy: decode_day_open_tick_policy(
                    *tick_allocation_policy_version,
                    *tick_share_factor_ppm,
                    before,
                )?,
            });
            Ok((instrument_id.clone(), decoded))
        }
    }
}

fn decode_day_open_liquidity_policy(
    policy: &LiquidityPolicyDto,
    before: &Observation,
) -> Result<MarketDayOpenLiquidityPolicyV1, LiveFailure> {
    MarketDayOpenLiquidityPolicyV1::new(
        RatePpm::from_unit_interval(policy.daily_liquidity_rate_ppm)
            .map_err(|error| request_failure(before, error.to_string()))?,
        RatePpm::from_unit_interval(policy.total_spread_rate_ppm)
            .map_err(|error| request_failure(before, error.to_string()))?,
        policy.maximum_daily_volume_units,
    )
    .map_err(|error| request_failure(before, error.to_string()))
}

fn decode_day_open_tick_policy(
    policy_version: u64,
    tick_share_factor_ppm: i64,
    before: &Observation,
) -> Result<MarketDayOpenTickPolicyV1, LiveFailure> {
    MarketDayOpenTickPolicyV1::new(
        policy_version,
        RatePpm::from_unit_interval(tick_share_factor_ppm)
            .map_err(|error| request_failure(before, error.to_string()))?,
    )
    .map_err(|error| request_failure(before, error.to_string()))
}

fn decode_participant_observation(
    participant: &ParticipantObservationDto,
    before: &Observation,
) -> Result<MarketDayOpenParticipantObservationV1, LiveFailure> {
    let open = &participant.open;
    let data_quality = DataQuality::from_persisted_name(&open.data_quality)
        .ok_or_else(|| request_failure(before, "unknown participant dataQuality"))?;
    let open = MarketDayOpenParticipantOpenV1 {
        input_id: open.input_id.clone(),
        config_hash: open.config_hash.clone(),
        participant_policy_version: open.participant_policy_version,
        instrument_state_version: open.instrument_state_version,
        participant_state_hash: open.participant_state_hash.clone(),
        previous_day_summary_hash: open.previous_day_summary_hash.0.clone(),
        retail_activity_delta_ppm: RatePpm::from_ppm(open.retail_activity_delta_ppm)
            .map_err(|error| request_failure(before, error.to_string()))?,
        institution_activity_delta_ppm: RatePpm::from_ppm(open.institution_activity_delta_ppm)
            .map_err(|error| request_failure(before, error.to_string()))?,
        faction_activity_delta_ppm: RatePpm::from_ppm(open.faction_activity_delta_ppm)
            .map_err(|error| request_failure(before, error.to_string()))?,
        retail_participation_ppm: RatePpm::from_unit_interval(open.retail_participation_ppm)
            .map_err(|error| request_failure(before, error.to_string()))?,
        institution_participation_ppm: RatePpm::from_unit_interval(
            open.institution_participation_ppm,
        )
        .map_err(|error| request_failure(before, error.to_string()))?,
        faction_participation_ppm: RatePpm::from_unit_interval(open.faction_participation_ppm)
            .map_err(|error| request_failure(before, error.to_string()))?,
        external_flow_pressure_bps: RateBps::from_minor_units(
            open.external_flow_pressure_bps_minor_units,
        )
        .map_err(|error| request_failure(before, error.to_string()))?,
        attention_ppm: RatePpm::from_unit_interval(open.attention_ppm)
            .map_err(|error| request_failure(before, error.to_string()))?,
        liquidity_stress_ppm: RatePpm::from_unit_interval(open.liquidity_stress_ppm)
            .map_err(|error| request_failure(before, error.to_string()))?,
        borrow_supply_hint_units: Quantity::from_units(open.borrow_supply_hint_units)
            .map_err(|error| request_failure(before, error.to_string()))?,
        data_quality,
    };
    let liquidity = &participant.liquidity;
    let participant_context = participant
        .context_payload
        .as_deref()
        .map(sxb_market::decode_participant_market_context_v1)
        .transpose()
        .map_err(|error| {
            request_failure(
                before,
                format!("participant context payload is invalid: {error}"),
            )
        })?;
    Ok(MarketDayOpenParticipantObservationV1 {
        expected_war_risk_bps: RateBps::from_minor_units(
            participant.expected_war_risk_bps_minor_units,
        )
        .map_err(|error| request_failure(before, error.to_string()))?,
        previous_liquidity_snapshot_hash: participant.previous_liquidity_snapshot_hash.clone(),
        open,
        liquidity: MarketDayOpenParticipantLiquidityV1 {
            input_id: liquidity.input_id.clone(),
            retail_flow_ppm: RatePpm::from_ppm(liquidity.retail_flow_ppm)
                .map_err(|error| request_failure(before, error.to_string()))?,
            institution_flow_ppm: RatePpm::from_ppm(liquidity.institution_flow_ppm)
                .map_err(|error| request_failure(before, error.to_string()))?,
            faction_flow_ppm: RatePpm::from_ppm(liquidity.faction_flow_ppm)
                .map_err(|error| request_failure(before, error.to_string()))?,
            retail_participation_ppm: RatePpm::from_unit_interval(
                liquidity.retail_participation_ppm,
            )
            .map_err(|error| request_failure(before, error.to_string()))?,
            institution_participation_ppm: RatePpm::from_unit_interval(
                liquidity.institution_participation_ppm,
            )
            .map_err(|error| request_failure(before, error.to_string()))?,
            faction_participation_ppm: RatePpm::from_unit_interval(
                liquidity.faction_participation_ppm,
            )
            .map_err(|error| request_failure(before, error.to_string()))?,
            flow_pressure_bps: RateBps::from_minor_units(liquidity.flow_pressure_bps_minor_units)
                .map_err(|error| request_failure(before, error.to_string()))?,
        },
        participant_context,
    })
}

#[cfg(test)]
fn decode_legacy_day_open_facts(
    values: &[&LegacyDayOpenFactsDto],
    generation_id: &str,
    ticks_per_day: u32,
    lane_count: usize,
    before: &Observation,
) -> Result<BTreeMap<u64, MarketDayOpenFactsV1>, LiveFailure> {
    let mut result = BTreeMap::new();
    for value in values {
        if result.contains_key(&value.day_id) {
            return Err(request_failure(
                before,
                format!("duplicate day-open facts for day {}", value.day_id),
            ));
        }
        let mut lanes = BTreeMap::new();
        for lane in &value.lanes {
            let instrument_id = lane.instrument_id.clone();
            if lanes.contains_key(&instrument_id) {
                return Err(request_failure(
                    before,
                    format!("duplicate day-open lane {instrument_id}"),
                ));
            }
            let status = InstrumentStatus::from_persisted_name(&lane.instrument_status)
                .ok_or_else(|| request_failure(before, "unknown instrumentStatus"))?;
            let availability =
                InstrumentAvailability::from_persisted_name(&lane.instrument_availability)
                    .ok_or_else(|| request_failure(before, "unknown instrumentAvailability"))?;
            let tick_budgets = lane
                .tick_budget_units
                .iter()
                .map(|value| {
                    Quantity::from_units(*value)
                        .map_err(|error| request_failure(before, error.to_string()))
                })
                .collect::<Result<Vec<_>, _>>()?;
            let input = MarketDayOpenLaneInputV1 {
                instrument_id: instrument_id.clone(),
                reference_price: Price::from_raw(lane.reference_price_raw)
                    .map_err(|error| request_failure(before, error.to_string()))?,
                spread_bps: RateBps::from_minor_units(lane.spread_bps)
                    .map_err(|error| request_failure(before, error.to_string()))?,
                effective_spread_bps: RateBps::from_minor_units(lane.effective_spread_bps)
                    .map_err(|error| request_failure(before, error.to_string()))?,
                base_volume_at_open: Quantity::from_units(lane.base_volume_at_open_units)
                    .map_err(|error| request_failure(before, error.to_string()))?,
                tick_budgets,
                liquidity_policy_version: lane.liquidity_policy_version,
                liquidity_policy_hash: lane.liquidity_policy_hash.clone(),
                tick_allocation_policy_version: lane.tick_allocation_policy_version,
                tick_allocation_policy_hash: lane.tick_allocation_policy_hash.clone(),
                tick_allocation_curve_hash: lane.tick_allocation_curve_hash.clone(),
                participant_open_input_id: lane.participant_open_input_id.clone(),
                participant_open_input_hash: lane.participant_open_input_hash.clone(),
                participant_liquidity_input_id: lane.participant_liquidity_input_id.clone(),
                participant_liquidity_input_hash: lane.participant_liquidity_input_hash.clone(),
                market_base_snapshot_hash: lane.market_base_snapshot_hash.clone(),
                instrument_status: status,
                instrument_availability: availability,
                participant_context: None,
            };
            let facts = MarketDayOpenLaneFactsV1::new(input)
                .map_err(|error| request_failure(before, error.to_string()))?;
            lanes.insert(instrument_id, facts);
        }
        if lanes.len() != lane_count || ticks_per_day == 0 {
            return Err(request_failure(
                before,
                "day-open lane set does not match the committed market",
            ));
        }
        let facts =
            MarketDayOpenFactsV1::new(value.day_id, generation_id.to_owned(), ticks_per_day, lanes)
                .map_err(|error| request_failure(before, error.to_string()))?;
        result.insert(value.day_id, facts);
    }
    Ok(result)
}

fn decode_company_observation(
    value: &CompanyDayObservationDto,
    before: &Observation,
) -> Result<LiveCompanyDayObservationV1, LiveFailure> {
    let catalog = value
        .catalog_snapshot
        .as_deref()
        .map(decode_company_catalog_binary)
        .transpose()
        .map_err(|error| request_failure(before, error.to_string()))?;
    let batch = value.batch.to_domain(before)?;
    let policy = value.policy.to_domain(before)?;
    let shutdown_baseline = match value.shutdown_evidence.as_ref() {
        Some(items) => ShutdownBaselineObservationV1::Complete(
            items
                .iter()
                .map(|item| item.to_domain(before))
                .collect::<Result<Vec<_>, _>>()?,
        ),
        None => ShutdownBaselineObservationV1::NotObserved,
    };
    let mobile_operating_observations = value
        .mobile_operating_observations
        .iter()
        .map(|item| item.to_domain(before))
        .collect::<Result<Vec<_>, _>>()?;
    let quarterly_financial_observations = value
        .quarterly_financial_observations
        .iter()
        .map(|item| item.to_domain(before))
        .collect::<Result<Vec<_>, _>>()?;
    Ok(LiveCompanyDayObservationV1 {
        game_day: value.game_day,
        batch,
        policy,
        shutdown_baseline,
        catalog,
        mobile_operating_observations,
        quarterly_financial_observations,
    })
}

fn request_failure(before: &Observation, diagnostic: impl Into<String>) -> LiveFailure {
    LiveFailure::with_observation("SXB-LIVE-MARKET-ADVANCE-REQUEST", before.clone())
        .diagnostic_with(diagnostic)
}

fn result_with_status_typed(
    source: &[u8],
    status: &'static str,
    before: &Observation,
) -> Result<AdvanceMarketSessionResult, LiveFailure> {
    let mut result: LiveMarketAdvanceResultV1 = decode_binary_snapshot(
        BinarySnapshotKind::MarketAdvanceResult,
        source,
        BINARY_SNAPSHOT_MAX_PAYLOAD_BYTES,
    )
    .map_err(|error| {
        LiveFailure::with_observation("SXB-LIVE-MARKET-ADVANCE-RESULT", before.clone())
            .diagnostic_with(error.to_string())
    })?;
    result.status = status.to_owned();
    Ok(result.into())
}

fn success_market_outcome(
    observation: Observation,
    status: &'static str,
    result: AdvanceMarketSessionResult,
) -> AdvanceMarketSessionOutcome {
    AdvanceMarketSessionOutcome {
        observation,
        status,
        result,
        diagnostic_code: None,
        diagnostic: None,
    }
}

fn is_rejected_domain_error(code: LiveRuntimeErrorCode) -> bool {
    matches!(
        code,
        LiveRuntimeErrorCode::IdempotencyConflict
            | LiveRuntimeErrorCode::InvalidCommand
            | LiveRuntimeErrorCode::InvalidConfig
            | LiveRuntimeErrorCode::InvalidMarketState
            | LiveRuntimeErrorCode::UnknownInstrument
            | LiveRuntimeErrorCode::RiskUnavailable
            | LiveRuntimeErrorCode::CircuitBreakerBlocked
    )
}

fn rejected_domain_market_outcome(
    before: Observation,
    request_id: &str,
    error: LiveRuntimeError,
) -> AdvanceMarketSessionOutcome {
    let (reason_code, diagnostic_code) = match error.code() {
        LiveRuntimeErrorCode::IdempotencyConflict => (
            "IDEMPOTENCY_CONFLICT",
            "SXB-LIVE-MARKET-ADVANCE-IDEMPOTENCY",
        ),
        LiveRuntimeErrorCode::InvalidCommand => (
            "MARKET_ADVANCE_REJECTED",
            "SXB-LIVE-MARKET-ADVANCE-REJECTED",
        ),
        LiveRuntimeErrorCode::InvalidConfig => (
            "SIDE_DOMAIN_REJECTED",
            "SXB-LIVE-MARKET-ADVANCE-SIDE-DOMAIN",
        ),
        LiveRuntimeErrorCode::InvalidMarketState => {
            ("MARKET_STATE_REJECTED", "SXB-LIVE-MARKET-ADVANCE-STATE")
        }
        _ => ("DOMAIN_REJECTED", "SXB-LIVE-MARKET-ADVANCE-DOMAIN"),
    };
    rejected_market_outcome(
        before,
        request_id,
        reason_code,
        diagnostic_code,
        error
            .diagnostic()
            .unwrap_or("market advance rejected by committed state"),
    )
}

fn rejected_market_outcome(
    before: Observation,
    request_id: &str,
    reason_code: &'static str,
    diagnostic_code: &'static str,
    diagnostic: impl Into<String>,
) -> AdvanceMarketSessionOutcome {
    let diagnostic = diagnostic.into();
    let result = AdvanceMarketSessionResult {
        status: "REJECTED".to_owned(),
        request_id: request_id.to_owned(),
        from: AdvanceMarketPosition {
            day_id: 0,
            local_tick: 0,
            ledger_tick: 0,
            closed: false,
        },
        to: AdvanceMarketPosition {
            day_id: 0,
            local_tick: 0,
            ledger_tick: 0,
            closed: false,
        },
        ticks: Vec::new(),
        closed_days: Vec::new(),
        opened_days: Vec::new(),
        company_days: Vec::new(),
        fund_service: AdvanceMarketFundService {
            before_tick: None,
            before_day: None,
            after_tick: None,
            after_day: None,
        },
        dividend_service: AdvanceMarketDividendService {
            before_day: None,
            after_day: None,
        },
        reason_code: Some(reason_code.to_owned()),
        diagnostic_code: Some(diagnostic_code.to_owned()),
        diagnostic: Some(diagnostic.clone()),
    };
    AdvanceMarketSessionOutcome {
        observation: before,
        status: "REJECTED",
        result,
        diagnostic_code: Some(diagnostic_code.to_owned()),
        diagnostic: Some(diagnostic),
    }
}

// @sxb-wire-bindings-begin live_runtime_market_advance.rs
#[path = "wire_generated/live_runtime_market_advance.rs"]
mod _sxb_wire_generated_live_runtime_market_advance;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_market_advance::*;
// @sxb-wire-bindings-end live_runtime_market_advance.rs

#[cfg(test)]
mod tests {
    use super::*;
    use crate::dispatch_live_runtime_buffer_operation;

    fn response(source: &str) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(source)?)
    }

    fn handle(value: &Value) -> Result<u64, Box<dyn std::error::Error>> {
        value["handleId"]
            .as_u64()
            .ok_or_else(|| "handleId is missing".into())
    }

    fn submit_buy(handle_id: u64, sequence: u64) -> Result<Value, Box<dyn std::error::Error>> {
        submit_buy_units(handle_id, sequence, 1, "market-advance-buy")
    }

    fn submit_buy_units(
        handle_id: u64,
        sequence: u64,
        units: i64,
        idempotency_key: &str,
    ) -> Result<Value, Box<dyn std::error::Error>> {
        let request = json!({
            "expectedGeneration": "0000000001",
            "expectedSequence": sequence,
            "command": {
                "accountId": "acct-alpha",
                "instrumentId": "equity:aaa",
                "orderType": "MARKET",
                "side": "BUY",
                "requestedQuantityUnits": units,
                "limitPriceRaw": null,
                "triggerPriceRaw": null,
                "protectionBps": null,
                "timeInForce": "GTC",
                "idempotencyKey": idempotency_key,
                "createdMoment": 0,
                "globalSequenceNo": 0
            }
        });
        response(&super::super::submit(handle_id, &request.to_string()))
    }

    fn day_open_facts(
        handle_id: u64,
        day_id: u64,
    ) -> Result<Vec<Value>, Box<dyn std::error::Error>> {
        let lanes = super::super::run_handle(handle_id, |entry| {
            let clock = entry.committed.market.clock();
            let mut lanes = Vec::new();
            for (instrument_id, lane) in clock.lanes().markets() {
                let snapshot = lane.snapshot();
                let day_state = lane.day_state();
                lanes.push(json!({
                    "instrumentId": instrument_id,
                    "referencePriceRaw": snapshot.clean_mark().raw(),
                    "spreadBps": snapshot.spread_bps().minor_units(),
                    "effectiveSpreadBps": snapshot.effective_spread_bps().minor_units(),
                    "baseVolumeAtOpenUnits": snapshot.base_volume_at_open().units(),
                    "tickBudgetUnits": day_state.tick_budget().iter().map(|value| value.units()).collect::<Vec<_>>(),
                    "liquidityPolicyVersion": snapshot.liquidity_policy_version(),
                    "liquidityPolicyHash": snapshot.liquidity_policy_hash(),
                    "tickAllocationPolicyVersion": day_state.tick_allocation_policy_version(),
                    "tickAllocationPolicyHash": day_state.tick_allocation_policy_hash(),
                    "tickAllocationCurveHash": day_state.tick_allocation_curve_hash(),
                    "participantOpenInputId": snapshot.participant_open_input_id(),
                    "participantOpenInputHash": snapshot.participant_open_input_hash(),
                    "participantLiquidityInputId": snapshot.participant_liquidity_input_id(),
                    "participantLiquidityInputHash": snapshot.participant_liquidity_input_hash(),
                    "marketBaseSnapshotHash": snapshot.market_base_snapshot_hash(),
                    "instrumentStatus": lane.instrument_status().persisted_name(),
                    "instrumentAvailability": lane.availability().persisted_name()
                }));
            }
            Ok(lanes)
        })
        .map_err(|failure| format!("{:?}: {:?}", failure.code, failure.diagnostic))?;
        Ok(vec![json!({"dayId": day_id, "lanes": lanes})])
    }

    fn dispatch_advance(
        handle_id: u64,
        request: &Value,
    ) -> Result<Value, Box<dyn std::error::Error>> {
        response(
            &dispatch_live_runtime_buffer_operation(
                handle_id,
                crate::LIVE_BUFFER_OPERATION_ADVANCE_MARKET_SESSION,
                &request.to_string(),
            )
            .map_err(|status| format!("dispatch status {status}"))?,
        )
    }

    fn raw_observed_lane(
        instrument_id: &str,
        reference_price_raw: i64,
        day_id: u64,
        lane_index: usize,
        tick_share_factor_ppm: i64,
        config_hash: &str,
    ) -> Value {
        json!({
            "kind": "OBSERVED",
            "instrumentId": instrument_id,
            "externalReferencePriceRaw": reference_price_raw,
            "sharesOutstandingUnits": 100_000,
            "liquidityPolicy": {
                "dailyLiquidityRatePpm": 10_000,
                "totalSpreadRatePpm": 20_000,
                "maximumDailyVolumeUnits": 1_000
            },
            "tickAllocationPolicyVersion": 1,
            "tickShareFactorPpm": tick_share_factor_ppm,
            "companyEvidenceHash": "a".repeat(64),
            "valuationEvidenceHash": "b".repeat(64),
            "participant": {
                "expectedWarRiskBpsMinorUnits": 0,
                "previousLiquiditySnapshotHash": "0".repeat(64),
                "open": {
                    "inputId": format!("participant-open-day{day_id}-{lane_index}"),
                    "configHash": config_hash,
                    "participantPolicyVersion": 1,
                    "instrumentStateVersion": 1,
                    "participantStateHash": "d".repeat(64),
                    "previousDaySummaryHash": null,
                    "retailActivityDeltaPpm": 0,
                    "institutionActivityDeltaPpm": 0,
                    "factionActivityDeltaPpm": 0,
                    "retailParticipationPpm": 0,
                    "institutionParticipationPpm": 0,
                    "factionParticipationPpm": 0,
                    "externalFlowPressureBpsMinorUnits": 0,
                    "attentionPpm": 0,
                    "liquidityStressPpm": 0,
                    "borrowSupplyHintUnits": 0,
                    "dataQuality": "VALID"
                },
                "liquidity": {
                    "inputId": format!("participant-liquidity-day{day_id}-{lane_index}"),
                    "retailFlowPpm": 0,
                    "institutionFlowPpm": 0,
                    "factionFlowPpm": 0,
                    "retailParticipationPpm": 0,
                    "institutionParticipationPpm": 0,
                    "factionParticipationPpm": 0,
                    "flowPressureBpsMinorUnits": 0
                }
            }
        })
    }

    fn raw_frozen_lane(instrument_id: &str, tick_share_factor_ppm: i64) -> Value {
        json!({
            "kind": "FROZEN",
            "instrumentId": instrument_id,
            "sharesOutstandingUnits": 100_000,
            "liquidityPolicy": {
                "dailyLiquidityRatePpm": 10_000,
                "totalSpreadRatePpm": 10_000,
                "maximumDailyVolumeUnits": 1_000_000_000_i64
            },
            "tickAllocationPolicyVersion": 1,
            "tickShareFactorPpm": tick_share_factor_ppm
        })
    }

    fn with_valid_participant_context(
        mut lane: Value,
        day_id: u64,
    ) -> Result<(Value, String), Box<dyn std::error::Error>> {
        let instrument_id = lane["instrumentId"]
            .as_str()
            .ok_or("observed lane instrumentId missing")?
            .to_owned();
        let input_id = lane["participant"]["open"]["inputId"]
            .as_str()
            .ok_or("observed lane inputId missing")?
            .to_owned();
        let config_hash = lane["participant"]["open"]["configHash"]
            .as_str()
            .ok_or("observed lane configHash missing")?
            .to_owned();
        let company_hash = lane["companyEvidenceHash"]
            .as_str()
            .ok_or("observed lane companyEvidenceHash missing")?
            .to_owned();
        let valuation_hash = lane["valuationEvidenceHash"]
            .as_str()
            .ok_or("observed lane valuationEvidenceHash missing")?
            .to_owned();
        let instrument_state_version = u64::try_from(
            lane["participant"]["open"]["instrumentStateVersion"]
                .as_i64()
                .ok_or("observed lane instrumentStateVersion missing")?,
        )?;
        let policy_source = sxb_application::default_participant_flow_policy()
            .map_err(|error| error.diagnostic_code().to_owned())?;
        let mut policy = sxb_market::ParticipantFlowPolicyV1 {
            schema_version: policy_source.schema_version,
            canonical_encoding_version: policy_source.canonical_encoding_version,
            participant_policy_version: u64::try_from(policy_source.participant_policy_version)?,
            model_version: policy_source.model_version,
            retail_sentiment_weight_ppm: policy_source.retail_sentiment_weight_ppm,
            institution_rebalance_weight_ppm: policy_source.institution_rebalance_weight_ppm,
            faction_activation_weight_ppm: policy_source.faction_activation_weight_ppm,
            retail_pressure_weight_bps: policy_source.retail_pressure_weight_bps,
            institution_pressure_weight_bps: policy_source.institution_pressure_weight_bps,
            faction_pressure_weight_bps: policy_source.faction_pressure_weight_bps,
            pressure_cap_bps: policy_source.pressure_cap_bps,
            base_liquidity_stress_ppm: policy_source.base_liquidity_stress_ppm,
            retail_stress_weight_ppm: policy_source.retail_stress_weight_ppm,
            institution_stress_weight_ppm: policy_source.institution_stress_weight_ppm,
            faction_stress_weight_ppm: policy_source.faction_stress_weight_ppm,
            stress_cap_ppm: policy_source.stress_cap_ppm,
            institution_rebalance_rate_cap_ppm: policy_source.institution_rebalance_rate_cap_ppm,
            faction_budget_cap_units: policy_source.faction_budget_cap_units,
            external_flow_influence_ppm: policy_source.external_flow_influence_ppm,
            policy_hash: String::new(),
        };
        policy.policy_hash = policy.recompute_hash()?.to_owned();
        let mut flow_state = sxb_market::ParticipantFlowStateV1 {
            schema_version: 1,
            canonical_encoding_version: 1,
            instrument_id: instrument_id.clone(),
            day_id,
            state_version: 1,
            participant_model_version: policy.model_version.clone(),
            source_generation: "0000000001".to_owned(),
            retail_attention_ppm: 0,
            retail_sentiment_ppm: 0,
            institution_valuation_gap_ppm: 0,
            institution_target_exposure_ppm: 500_000,
            institution_rebalance_rate_ppm: 100_000,
            faction_budget_units: 100_000,
            faction_strategic_target_ppm: 500_000,
            faction_strategic_pressure_bps: 0,
            external_savings_rate_ppm: 0,
            external_withdrawal_rate_ppm: 0,
            last_policy_hash: policy.policy_hash.clone(),
            state_hash: String::new(),
        };
        flow_state.state_hash = flow_state.recompute_hash()?.to_owned();
        let seed = i64::from_ne_bytes(
            u64::from_str_radix(
                valuation_hash
                    .get(..16)
                    .ok_or("valuationEvidenceHash prefix missing")?,
                16,
            )?
            .to_ne_bytes(),
        );
        let open = sxb_market::ParticipantOpenInput::new(
            1,
            input_id,
            instrument_id.clone(),
            company_hash,
            day_id,
            "0000000001".to_owned(),
            seed,
            config_hash,
            policy.participant_policy_version,
            instrument_state_version,
            flow_state.state_hash.clone(),
            None,
            valuation_hash,
            1,
            RatePpm::from_ppm(0)?,
            RatePpm::from_ppm(0)?,
            RatePpm::from_ppm(0)?,
            RatePpm::from_unit_interval(0)?,
            RatePpm::from_unit_interval(0)?,
            RatePpm::from_unit_interval(0)?,
            RateBps::from_minor_units(0)?,
            RatePpm::from_unit_interval(0)?,
            RatePpm::from_unit_interval(0)?,
            Quantity::from_units(0)?,
            sxb_market::DataQuality::Valid,
        )?;
        let open_snapshot = sxb_market::ParticipantMarketOpenInputV1::from_current(&open)?;
        let conflict = sxb_market::ConflictAdaptationStateV1 {
            schema_version: 1,
            canonical_encoding_version: 1,
            instrument_id,
            day_id,
            state_version: 1,
            policy_hash: policy.policy_hash.clone(),
            war_intensity_ppm: 0,
            expected_war_risk_bps: 0,
            war_adaptation_ppm: 0,
            war_fatigue_ppm: 0,
            material_damage_surprise_bps: 0,
            applied_damage_source_hashes: Vec::new(),
            state_hash: String::new(),
        };
        let context = sxb_market::ParticipantMarketContextV1::from_parts(
            open_snapshot,
            flow_state,
            policy.clone(),
            conflict,
            Vec::new(),
        )?;
        lane["participant"]["open"]["participantPolicyVersion"] =
            json!(policy.participant_policy_version);
        lane["participant"]["open"]["participantStateHash"] =
            json!(context.flow_state().state_hash.clone());
        lane["participant"]["contextPayload"] = json!(context.canonical_payload());
        Ok((lane, context.context_hash().to_owned()))
    }

    fn raw_day_observation(
        handle_id: u64,
        day_id: u64,
        tick_share_factor_ppm: i64,
        config_hash: &str,
        frozen_index: Option<usize>,
    ) -> Result<Value, Box<dyn std::error::Error>> {
        let config_hash = if config_hash.len() == 64 {
            config_hash.to_owned()
        } else {
            config_hash.repeat(64)
        };
        let lanes = super::super::run_handle(handle_id, |entry| {
            let clock = entry.committed.market.clock();
            let mut lanes = Vec::new();
            for (index, (instrument_id, lane)) in clock.lanes().markets().iter().enumerate() {
                if frozen_index == Some(index) {
                    lanes.push(raw_frozen_lane(instrument_id, tick_share_factor_ppm));
                } else {
                    lanes.push(raw_observed_lane(
                        instrument_id,
                        lane.snapshot().clean_mark().raw(),
                        day_id,
                        index,
                        tick_share_factor_ppm,
                        &config_hash,
                    ));
                }
            }
            Ok(lanes)
        })
        .map_err(|failure| format!("{:?}: {:?}", failure.code, failure.diagnostic))?;
        Ok(json!({"dayId": day_id, "lanes": lanes}))
    }

    fn raw_advance_request(
        request_id: &str,
        expected_sequence: u64,
        target_day: u64,
        target_tick: u32,
        observations: Vec<Value>,
    ) -> Value {
        json!({
            "schemaVersion": 1,
            "requestId": request_id,
            "expectedGeneration": "0000000001",
            "expectedSequence": expected_sequence,
            "target": {"dayId": target_day, "localTick": target_tick},
            "dayOpenFacts": observations,
            "companyDayObservations": []
        })
    }

    // 测试断言需要同时保留报价、分配、工具状态与可用性四份证据，避免引入仅服务测试的聚合类型。
    #[allow(clippy::type_complexity)]
    fn inspect_lane(
        handle_id: u64,
        instrument_id: &str,
    ) -> Result<
        (
            sxb_market::LiquiditySnapshot,
            Vec<Quantity>,
            InstrumentStatus,
            InstrumentAvailability,
        ),
        Box<dyn std::error::Error>,
    > {
        super::super::run_handle(handle_id, |entry| {
            let lane = entry
                .committed
                .market
                .clock()
                .lanes()
                .current_market_state(instrument_id)
                .ok_or_else(|| LiveFailure::diagnostic("SXB-TEST-LANE", "lane missing"))?;
            Ok((
                lane.snapshot().clone(),
                lane.day_state().tick_budget().to_vec(),
                lane.instrument_status(),
                lane.availability(),
            ))
        })
        .map_err(|failure| format!("{:?}: {:?}", failure.code, failure.diagnostic).into())
    }

    fn single_lane_bootstrap_request(day_id: u64, observed_lane: Value) -> Value {
        json!({
            "schemaVersion": 1,
            "runtimeId": "runtime-live-single-lane",
            "generation": "0000000001",
            "dayId": day_id,
            "tick": 0,
            "ticksPerDay": 2,
            "maxActiveOrders": 16,
            "primaryInstrumentId": "equity:aaa",
            "reservationPolicy": {
                "policyId": "cash-standard",
                "priceBufferBps": 0,
                "impactBufferBps": 0,
                "feeRateBps": 0,
                "minimumFeeMinorUnits": 0
            },
            "impactPolicy": {
                "pressureRetentionPpm": 1_000_000,
                "pressurePerTurnoverBps": 20,
                "playerPressureCapBps": 100,
                "regimePressureTargetBps": 0,
                "mathAlgorithmVersion": "market-math-liquidity-v2"
            },
            "marketConfiguration": {
                "multiInstrumentEnabled": false,
                "maximumInstrumentCount": 1,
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
                "dayId": day_id,
                "lanes": [observed_lane]
            },
            "accounts": [{
                "accountId": "acct-alpha",
                "cashMinorUnits": 20_000_000,
                "positions": []
            }]
        })
    }

    fn single_lane_handle_with(
        day_id: u64,
        observed_lane: Value,
    ) -> Result<u64, Box<dyn std::error::Error>> {
        let request = single_lane_bootstrap_request(day_id, observed_lane);
        let initialized = response(&super::super::bootstrap_host_runtime(&request.to_string()))?;
        handle(&initialized)
    }

    fn single_lane_handle() -> Result<u64, Box<dyn std::error::Error>> {
        let config_hash = "c".repeat(64);
        single_lane_handle_with(
            1,
            raw_observed_lane("equity:aaa", 100_000, 1, 0, 1_000_000, &config_hash),
        )
    }

    #[test]
    fn market_advance_commits_fill_once_and_replays_or_rejects_same_request_id(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let submitted = submit_buy(handle_id, 0)?;
        assert_eq!(submitted["status"], "APPLIED");

        let request = json!({
            "schemaVersion": 1,
            "requestId": "market-advance-tick-0",
            "expectedGeneration": "0000000001",
            "expectedSequence": 1,
            "target": {"dayId": 1, "localTick": 1},
            "dayOpenFacts": [],
            "companyDayObservations": []
        });
        let applied = dispatch_advance(handle_id, &request)?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        assert_eq!(applied["sequence"], 2);
        assert_eq!(applied["dayId"], 1);
        assert_eq!(applied["tick"], 1);
        assert_eq!(applied["ledgerTick"], 1);
        assert_eq!(applied["result"]["status"], "APPLIED");
        assert_eq!(
            applied["result"]["ticks"][0]["fillIds"]
                .as_array()
                .map(Vec::len),
            Some(1)
        );
        let first_hash = applied["stateHash"].clone();

        let lost_response_retry = dispatch_advance(handle_id, &request)?;
        assert_eq!(
            lost_response_retry["status"], "REPLAYED",
            "{lost_response_retry}"
        );
        assert_eq!(lost_response_retry["sequence"], 2);
        assert_eq!(lost_response_retry["stateHash"], first_hash);

        let mut replay = request.clone();
        replay["expectedSequence"] = json!(2);
        let replayed = dispatch_advance(handle_id, &replay)?;
        assert_eq!(replayed["status"], "REPLAYED", "{replayed}");
        assert_eq!(replayed["sequence"], 2);
        assert_eq!(replayed["stateHash"], first_hash);
        assert_eq!(replayed["result"]["status"], "REPLAYED");

        let mut conflict = replay;
        conflict["target"]["localTick"] = json!(0);
        let rejected = dispatch_advance(handle_id, &conflict)?;
        assert_eq!(rejected["status"], "REJECTED", "{rejected}");
        assert_eq!(rejected["result"]["reasonCode"], "IDEMPOTENCY_CONFLICT");
        assert_eq!(rejected["sequence"], 2);
        assert_eq!(rejected["stateHash"], first_hash);

        let no_op = json!({
            "schemaVersion": 1,
            "requestId": "market-advance-same-position",
            "expectedGeneration": "0000000001",
            "expectedSequence": 2,
            "target": {"dayId": 1, "localTick": 1},
            "dayOpenFacts": []
        });
        let same_position = dispatch_advance(handle_id, &no_op)?;
        assert_eq!(same_position["status"], "REPLAYED", "{same_position}");
        assert_eq!(same_position["sequence"], 2);
        assert_eq!(same_position["stateHash"], first_hash);

        let snapshot = response(&super::super::snapshot(handle_id))?;
        let restore_request = super::super::committed_restore_request_from_snapshot(&snapshot)
            .map_err(|error| format!("restore request: {error}"))?;
        let mut missing_hash: Value = serde_json::from_str(&restore_request)?;
        if let Some(object) = missing_hash.as_object_mut() {
            object.remove("committedStateHash");
        }
        let rejected_restore = response(&super::super::restore(&missing_hash.to_string()))?;
        assert_eq!(rejected_restore["status"], "ERROR", "{rejected_restore}");
        assert_eq!(
            rejected_restore["diagnosticCode"], "SXB-LIVE-CANONICAL",
            "{rejected_restore}"
        );
        let restored = response(&super::super::restore(&restore_request))?;
        assert_eq!(restored["status"], "RESTORED", "{restored}");
        assert_eq!(restored["stateHash"], first_hash);
        let restored_handle = handle(&restored)?;
        let mut restored_replay = request;
        restored_replay["expectedSequence"] = json!(0);
        let restored_replay = dispatch_advance(restored_handle, &restored_replay)?;
        assert_eq!(restored_replay["status"], "REPLAYED", "{restored_replay}");
        assert_eq!(restored_replay["sequence"], 0);
        assert_eq!(restored_replay["stateHash"], first_hash);
        response(&super::super::close(restored_handle))?;
        Ok(())
    }

    #[test]
    fn market_advance_derives_request_id_when_omitted_and_replays_same_payload(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let submitted = submit_buy(handle_id, 0)?;
        assert_eq!(submitted["status"], "APPLIED");
        let request = json!({
            "schemaVersion": 1,
            "expectedGeneration": "0000000001",
            "expectedSequence": submitted["sequence"],
            "target": {"dayId": 1, "localTick": 1},
            "dayOpenFacts": [],
            "companyDayObservations": []
        });

        let applied = dispatch_advance(handle_id, &request)?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        let committed_sequence = applied["sequence"].clone();
        let replayed = dispatch_advance(handle_id, &request)?;
        assert_eq!(replayed["status"], "REPLAYED", "{replayed}");
        assert_eq!(replayed["sequence"], committed_sequence);
        assert_eq!(replayed["stateHash"], applied["stateHash"]);
        response(&super::super::close(handle_id))?;
        Ok(())
    }

    #[test]
    fn market_advance_catches_up_across_day_with_raw_open_facts(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let facts = day_open_facts(handle_id, 2)?;
        let request = json!({
            "schemaVersion": 1,
            "requestId": "market-advance-to-day-2",
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "target": {"dayId": 2, "localTick": 0},
            "dayOpenFacts": facts
        });
        let applied = dispatch_advance(handle_id, &request)?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        assert_eq!(applied["sequence"], 1);
        assert_eq!(applied["dayId"], 2);
        assert_eq!(applied["tick"], 0);
        assert_eq!(applied["ledgerTick"], 2);
        assert_eq!(applied["result"]["closedDays"], json!([1]));
        assert_eq!(applied["result"]["openedDays"][0]["dayId"], 2);
        let history = response(&super::super::read_official_close_history(
            handle_id,
            &json!({
                "expectedGeneration": "0000000001",
                "expectedSequence": 1,
                "instrumentId": "equity:aaa",
                "throughGameDay": 1,
                "targetWindowDays": 100
            })
            .to_string(),
        ))?;
        assert_eq!(history["status"], "OFFICIAL_CLOSE_HISTORY", "{history}");
        assert_eq!(history["result"]["targetWindowDays"], 100);
        assert_eq!(history["result"]["availableCount"], 1);
        Ok(())
    }

    #[test]
    fn market_advance_closes_company_days_inside_the_same_transaction(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let mut facts = day_open_facts(handle_id, 2)?;
        facts.extend(day_open_facts(handle_id, 3)?);
        let catalog = sxb_corporate::encode_company_catalog_binary(
            &sxb_corporate::CompanyCatalogV1::empty(),
        )?;
        let policy = json!({
            "schemaVersion": 1,
            "canonicalEncodingVersion": 1,
            "policyVersion": "abi117-company-day-v1",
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
        });
        let observation = |day: u64| {
            json!({
                "gameDay": day,
                "catalogSnapshot": catalog,
                "batch": {
                    "scanId": format!("scan-{day}"),
                    "idempotencyKey": format!("batch-{day}"),
                    "captureSequence": day,
                    "gameDay": day,
                    "scanStatus": "COMPLETE",
                    "adapterEnabled": true,
                    "baselineReady": true,
                    "environmentGeneration": 1,
                    "sourceObservationHash": "b".repeat(64),
                    "observations": [],
                    "deletionEvidenceMarketIds": []
                },
                "policy": policy
            })
        };
        let request = json!({
            "schemaVersion": 1,
            "requestId": "market-company-multi-day",
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "target": {"dayId": 3, "localTick": 0},
            "dayOpenFacts": facts,
            "companyDayObservations": [observation(1), observation(2)]
        });
        let applied = dispatch_advance(handle_id, &request)?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        assert_eq!(
            applied["result"]["companyDays"].as_array().map(Vec::len),
            Some(2)
        );
        assert_eq!(applied["result"]["closedDays"], json!([1, 2]));
        let snapshot = response(&super::super::snapshot(handle_id))?;
        assert!(snapshot["result"]["companyDayJson"].is_string());
        assert!(snapshot["result"]["companyCatalogJson"].is_string());
        Ok(())
    }

    #[test]
    fn abi138_company_day_observations_drive_two_day_abi117_wire(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let mut facts = day_open_facts(handle_id, 2)?;
        facts.extend(day_open_facts(handle_id, 3)?);
        let mut observation_request = json!({
            "operation": "ASSEMBLE_COMPANY_DAY_OBSERVATION",
            "gameDay": 1,
            "observation": {
                "visibleMarketCount": 1,
                "failedMarketCount": 0,
                "failedIndustryCount": 0,
                "failedCommodityCount": 0,
                "markets": [{
                    "marketId": "market-a",
                    "factionId": "Hegemony",
                    "playerOwned": false,
                    "industryIncomeMinorUnits": 100,
                    "grossIncomeMinorUnits": null,
                    "netIncomeMinorUnits": null,
                    "exportIncomeMinorUnits": null,
                    "industryUpkeepMinorUnits": null,
                    "industries": [{
                        "id": "heavyindustry",
                        "displayName": "Heavy Industry",
                        "industry": true,
                        "structure": false,
                        "other": false,
                        "functional": true,
                        "disrupted": false,
                        "building": false,
                        "upgrading": false,
                        "incomeMinorUnits": null,
                        "upkeepMinorUnits": null,
                        "disruptedDaysMilli": null,
                        "tags": [],
                        "supplyCommodityIds": [],
                        "demandCommodityIds": [],
                        "permanentDamageMinorUnits": null,
                        "restartCostMinorUnits": null
                    }],
                    "commodities": []
                }]
            },
            "classification": {
                "classificationHash":
                    "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "results": [{
                    "classificationHash":
                        "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                    "status": "CLASSIFIED",
                    "role": "MANUFACTURING",
                    "aggregationKey": {
                        "kind": "FACTION_SECTOR",
                        "factionId": "Hegemony",
                        "normalizedFactionId": "hegemony",
                        "aggregationIdentity": "heavy_industry",
                        "keyHash":
                            "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
                    },
                    "observation": {
                        "marketId": "market-a",
                        "factionId": "Hegemony",
                        "normalizedFactionId": "hegemony",
                        "industryId": "heavyindustry",
                        "normalizedIndustryId": "heavyindustry",
                        "sourceQuantity": null,
                        "kind": "INDUSTRY",
                        "playerOwned": false,
                        "functional": true,
                        "disrupted": false,
                        "building": false,
                        "upgrading": false,
                        "incomeMinorUnits": 100,
                        "upkeepMinorUnits": null,
                        "disruptedDaysMilli": null,
                        "permanentDamageMinorUnits": null,
                        "restartCostMinorUnits": null,
                        "observationHash":
                            "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd"
                    }
                }]
            },
            "companyStates": [{
                "aggregationKind": "INDEPENDENT_MARKET_COMPANY",
                "independentMarketId": "market-a",
                "coveredMarketIds": ["market-a"],
                "missingMarketIds": []
            }],
            "catalog": [],
            "projectionPolicy": {
                "policyVersion": "npc-equity-operating-company-v2",
                "eligibleRoles": [
                    "PRODUCTIVE",
                    "PROCESSING",
                    "MANUFACTURING",
                    "LOGISTICS",
                    "SERVICES",
                    "RESEARCH",
                    "FINANCE"
                ],
                "eligibleKinds": ["INDUSTRY"],
                "allowPlayerOwned": true,
                "allowNonFunctional": false,
                "allowBuilding": false,
                "allowUpgrading": false
            },
            "shutdownLedgerLastGameDay": null
        });
        observation_request["observation"]["markets"] = json!([]);
        let encoded = dispatch_live_runtime_buffer_operation(
            0,
            crate::LIVE_BUFFER_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION,
            &observation_request.to_string(),
        )
        .map_err(|status| format!("ABI138 dispatch failed with status {status}"))?;
        let observation_response: Value = serde_json::from_str(&encoded)?;
        assert_eq!(observation_response["status"], "ASSEMBLED");
        let company_observation = observation_response["companyDayObservation"].clone();
        assert!(company_observation.is_object());

        let mut second_observation_request = observation_request.clone();
        second_observation_request["gameDay"] = json!(2);
        let second_encoded = dispatch_live_runtime_buffer_operation(
            0,
            crate::LIVE_BUFFER_OPERATION_ASSEMBLE_ECONOMY_OBSERVATION,
            &second_observation_request.to_string(),
        )
        .map_err(|status| format!("ABI138 second dispatch failed with status {status}"))?;
        let second_observation_response: Value = serde_json::from_str(&second_encoded)?;
        assert_eq!(second_observation_response["status"], "ASSEMBLED");
        let second_company_observation =
            second_observation_response["companyDayObservation"].clone();
        assert!(second_company_observation.is_object());

        let request = json!({
            "schemaVersion": 1,
            "requestId": "market-company-abi138-wire-two-day",
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "target": {"dayId": 3, "localTick": 0},
            "dayOpenFacts": facts,
            "companyDayObservations": [company_observation, second_company_observation]
        });
        let applied = dispatch_advance(handle_id, &request)?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        assert_eq!(
            applied["result"]["companyDays"].as_array().map(Vec::len),
            Some(2)
        );
        assert_eq!(applied["result"]["closedDays"], json!([1, 2]));
        let host_snapshot_request = json!({
            "schemaVersion": 1,
            "accountId": "acct-alpha",
            "riskPolicyId": "stock-risk-retail-2x-v1",
            "expectedGeneration": "0000000001",
            "expectedSequence": applied["sequence"]
        });
        let host_snapshot_encoded = dispatch_live_runtime_buffer_operation(
            handle_id,
            crate::LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_SNAPSHOT,
            &host_snapshot_request.to_string(),
        )
        .map_err(|status| format!("host snapshot dispatch failed with status {status}"))?;
        let host_snapshot: Value = serde_json::from_str(&host_snapshot_encoded)?;
        assert_eq!(
            host_snapshot["status"], "HOST_RUNTIME_SNAPSHOT",
            "{host_snapshot}"
        );
        assert_eq!(
            host_snapshot["result"]["companies"]["bound"],
            json!(true),
            "{host_snapshot}"
        );
        assert!(
            host_snapshot["result"]["companies"]["states"]
                .as_array()
                .is_some_and(|states| !states.is_empty()),
            "fixture must bind at least one company lifecycle state: {host_snapshot}"
        );
        let snapshot = response(&super::super::snapshot(handle_id))?;
        assert!(snapshot["result"]["companyDayJson"].is_string());
        Ok(())
    }

    #[test]
    fn market_advance_company_rejection_rolls_back_ticks_and_side_domains(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let before = response(&super::super::snapshot(handle_id))?;
        let facts = day_open_facts(handle_id, 2)?;
        let catalog = sxb_corporate::encode_company_catalog_binary(
            &sxb_corporate::CompanyCatalogV1::empty(),
        )?;
        let policy = json!({
            "schemaVersion": 1,
            "canonicalEncodingVersion": 1,
            "policyVersion": "abi117-company-rollback-v1",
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
        });
        let request = json!({
            "schemaVersion": 1,
            "requestId": "market-company-rollback",
            "expectedGeneration": "0000000001",
            "expectedSequence": 0,
            "target": {"dayId": 2, "localTick": 0},
            "dayOpenFacts": facts,
            "companyDayObservations": [{
                "gameDay": 1,
                "catalogSnapshot": catalog,
                "batch": {
                    "scanId": "rollback-scan",
                    "idempotencyKey": "rollback-batch",
                    "captureSequence": 1,
                    "gameDay": 99,
                    "scanStatus": "COMPLETE",
                    "adapterEnabled": true,
                    "baselineReady": true,
                    "environmentGeneration": 1,
                    "sourceObservationHash": "b".repeat(64),
                    "observations": [],
                    "deletionEvidenceMarketIds": []
                },
                "policy": policy
            }]
        });
        let rejected = dispatch_advance(handle_id, &request)?;
        assert_eq!(rejected["status"], "REJECTED", "{rejected}");
        assert_eq!(rejected["sequence"], 0);
        assert_eq!(rejected["stateHash"], before["stateHash"]);
        assert_eq!(rejected["result"]["reasonCode"], "MARKET_ADVANCE_REJECTED");
        let after = response(&super::super::snapshot(handle_id))?;
        assert_eq!(after["stateHash"], before["stateHash"]);
        assert_eq!(after["result"], before["result"]);
        Ok(())
    }

    #[test]
    fn removed_market_ops_and_bad_fences_publish_nothing() -> Result<(), Box<dyn std::error::Error>>
    {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let handle_id = handle(&initialized)?;
        let before = response(&super::super::snapshot(handle_id))?;
        for operation in [5, 6, 53, 55] {
            let output = response(
                &dispatch_live_runtime_buffer_operation(
                    handle_id,
                    operation,
                    r#"{"expectedGeneration":"0000000001","expectedSequence":0}"#,
                )
                .map_err(|status| format!("dispatch status {status}"))?,
            )?;
            assert_eq!(output["status"], "REJECTED", "{output}");
            assert_eq!(output["result"]["reasonCode"], "OPERATION_REMOVED");
            assert_eq!(output["sequence"], 0);
            assert_eq!(output["stateHash"], before["stateHash"]);
        }
        let valid = json!({
            "schemaVersion": 1,
            "requestId": "market-advance-stale",
            "expectedGeneration": "0000000001",
            "expectedSequence": 7,
            "target": {"dayId": 1, "localTick": 1},
            "dayOpenFacts": []
        });
        let output = dispatch_live_runtime_buffer_operation(
            handle_id,
            crate::LIVE_BUFFER_OPERATION_ADVANCE_MARKET_SESSION,
            &valid.to_string(),
        )
        .map_err(|status| format!("dispatch status {status}"))?;
        let output = response(&output)?;
        assert_eq!(output["status"], "ERROR", "{output}");
        assert_eq!(output["diagnosticCode"], "SXB-LIVE-HANDLE-SEQUENCE");
        let after = response(&super::super::snapshot(handle_id))?;
        assert_eq!(after["stateHash"], before["stateHash"]);
        assert_eq!(after["sequence"], before["sequence"]);
        Ok(())
    }

    #[test]
    fn raw_dto_rejects_derived_facts_fields() {
        let mut lane = raw_observed_lane("equity:aaa", 100_000, 2, 0, 1_000_000, "c");
        lane["liquidityPolicyHash"] = json!("c".repeat(64));
        let day = json!({"dayId": 2, "lanes": [lane]});
        assert!(serde_json::from_value::<RawDayOpenObservationDto>(day).is_err());

        let mut lane = raw_observed_lane("equity:aaa", 100_000, 2, 0, 1_000_000, "c");
        lane["tickBudgetUnits"] = json!([500, 500]);
        let day = json!({"dayId": 2, "lanes": [lane]});
        assert!(serde_json::from_value::<RawDayOpenObservationDto>(day).is_err());
    }

    #[test]
    fn raw_day_open_derives_single_and_multi_lane_facts() -> Result<(), Box<dyn std::error::Error>>
    {
        let initialized = response(&super::super::initialize_test_fixture())?;
        let multi = handle(&initialized)?;
        let observations = vec![raw_day_observation(multi, 2, 1_000_000, "c", None)?];
        let request = raw_advance_request("raw-multi-lane", 0, 2, 0, observations);
        let applied = dispatch_advance(multi, &request)?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        for (index, instrument_id) in ["equity:aaa", "equity:bbb"].iter().enumerate() {
            let (snapshot, budgets, status, availability) = inspect_lane(multi, instrument_id)?;
            assert_eq!(status, InstrumentStatus::Active);
            assert_eq!(availability, InstrumentAvailability::Tradable);
            assert_eq!(budgets.len(), 2);
            assert_eq!(
                budgets.iter().map(|value| value.units()).sum::<i64>(),
                1_000
            );
            assert_eq!(
                snapshot.participant_open_input_id(),
                format!("participant-open-day2-{index}")
            );
            assert_eq!(
                snapshot.participant_liquidity_input_id(),
                format!("participant-liquidity-day2-{index}")
            );
            assert_eq!(snapshot.participant_open_input_hash().len(), 64);
            assert_eq!(snapshot.participant_liquidity_input_hash().len(), 64);
            let expected_quote =
                sxb_market::calculate_market_day_open_quote_v1(snapshot.clean_mark().raw(), 200)
                    .map_err(|error| error.diagnostic_code())?;
            assert_eq!(snapshot.bid(), expected_quote.bid());
            assert_eq!(snapshot.ask(), expected_quote.ask());
        }

        let single = single_lane_handle()?;
        let observations = vec![raw_day_observation(single, 2, 1_000_000, "c", None)?];
        let applied = dispatch_advance(
            single,
            &raw_advance_request("raw-single-lane", 0, 2, 0, observations),
        )?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        let (snapshot, budgets, status, availability) = inspect_lane(single, "equity:aaa")?;
        assert_eq!(status, InstrumentStatus::Active);
        assert_eq!(availability, InstrumentAvailability::Tradable);
        assert_eq!(
            budgets.iter().map(|value| value.units()).sum::<i64>(),
            1_000
        );
        assert_eq!(
            snapshot.participant_open_input_id(),
            "participant-open-day2-0"
        );
        Ok(())
    }

    #[test]
    fn raw_day_open_derives_strategy_and_participant_hashes_and_freezes_missing_lanes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let low = handle(&response(&super::super::initialize_test_fixture())?)?;
        let high = handle(&response(&super::super::initialize_test_fixture())?)?;
        let low_request = raw_advance_request(
            "raw-low-factor",
            0,
            2,
            0,
            vec![raw_day_observation(low, 2, 0, "c", None)?],
        );
        let high_request = raw_advance_request(
            "raw-high-factor",
            0,
            2,
            0,
            vec![raw_day_observation(high, 2, 1_000_000, "e", None)?],
        );
        let low_applied = dispatch_advance(low, &low_request)?;
        let high_applied = dispatch_advance(high, &high_request)?;
        assert_eq!(low_applied["status"], "APPLIED", "{low_applied}");
        assert_eq!(high_applied["status"], "APPLIED", "{high_applied}");
        let (low_snapshot, low_budgets, _, _) = inspect_lane(low, "equity:aaa")?;
        let (high_snapshot, high_budgets, _, _) = inspect_lane(high, "equity:aaa")?;
        assert_ne!(low_budgets, high_budgets);
        assert_ne!(
            low_snapshot.participant_open_input_hash(),
            high_snapshot.participant_open_input_hash()
        );
        assert_ne!(low_applied["stateHash"], high_applied["stateHash"]);

        let frozen = handle(&response(&super::super::initialize_test_fixture())?)?;
        let intraday = dispatch_advance(
            frozen,
            &raw_advance_request("raw-frozen-day-end", 0, 1, 2, Vec::new()),
        )?;
        assert_eq!(intraday["status"], "APPLIED", "{intraday}");
        let (before_frozen, _, _, _) = inspect_lane(frozen, "equity:bbb")?;
        let frozen_request = raw_advance_request(
            "raw-frozen-lane",
            1,
            2,
            0,
            vec![raw_day_observation(frozen, 2, 1_000_000, "c", Some(1))?],
        );
        let applied = dispatch_advance(frozen, &frozen_request)?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        let (snapshot, budgets, status, availability) = inspect_lane(frozen, "equity:bbb")?;
        assert_eq!(status, InstrumentStatus::Suspended);
        assert_eq!(availability, InstrumentAvailability::Halted);
        assert_eq!(snapshot.clean_mark(), before_frozen.clean_mark());
        assert_eq!(
            budgets.iter().map(|value| value.units()).sum::<i64>(),
            1_000
        );
        Ok(())
    }

    #[test]
    fn raw_day_open_persists_full_participant_context_through_live_snapshot_codec(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let without_context = handle(&response(&super::super::initialize_test_fixture())?)?;
        let without_context_observation =
            raw_day_observation(without_context, 2, 1_000_000, "c", None)?;
        let without_context_applied = dispatch_advance(
            without_context,
            &raw_advance_request(
                "raw-context-absent",
                0,
                2,
                0,
                vec![without_context_observation],
            ),
        )?;
        assert_eq!(
            without_context_applied["status"], "APPLIED",
            "{without_context_applied}"
        );

        let with_context = handle(&response(&super::super::initialize_test_fixture())?)?;
        let mut observation = raw_day_observation(with_context, 2, 1_000_000, "c", None)?;
        let mut expected_hash = None;
        for lane in observation["lanes"]
            .as_array_mut()
            .ok_or("raw observation lanes are missing")?
        {
            let lane_instrument = lane["instrumentId"].as_str().map(str::to_owned);
            let original = lane.take();
            let (next, context_hash) = with_valid_participant_context(original, 2)?;
            if lane_instrument.as_deref() == Some("equity:aaa") {
                expected_hash = Some(context_hash);
            }
            *lane = next;
        }
        let expected_hash = expected_hash.ok_or("raw observation has no lanes")?;
        let applied = dispatch_advance(
            with_context,
            &raw_advance_request("raw-context-present", 0, 2, 0, vec![observation]),
        )?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        assert_ne!(applied["stateHash"], without_context_applied["stateHash"]);
        let host_snapshot = response(
            &dispatch_live_runtime_buffer_operation(
                with_context,
                crate::LIVE_BUFFER_OPERATION_READ_HOST_RUNTIME_SNAPSHOT,
                &json!({
                    "schemaVersion": 1,
                    "accountId": "acct-alpha",
                    "riskPolicyId": "stock-risk-retail-2x-v1",
                    "expectedGeneration": "0000000001",
                    "expectedSequence": applied["sequence"],
                })
                .to_string(),
            )
            .map_err(|status| format!("dispatch status {status}"))?,
        )?;
        assert_eq!(
            host_snapshot["status"], "HOST_RUNTIME_SNAPSHOT",
            "{host_snapshot}"
        );
        let host_lanes = host_snapshot["result"]["market"]["lanes"]
            .as_array()
            .ok_or("host snapshot lanes are missing")?;
        let host_context = host_lanes
            .iter()
            .find(|lane| lane["instrumentId"] == "equity:aaa")
            .and_then(|lane| lane.get("participantContext"))
            .ok_or("host snapshot participant context is missing")?;
        assert_eq!(host_context["contextHash"], expected_hash.as_str());
        let canonical_payload = host_context["canonicalPayload"]
            .as_str()
            .ok_or("host snapshot participant canonicalPayload is missing")?;
        let host_context = sxb_market::decode_participant_market_context_v1(canonical_payload)?;
        assert_eq!(host_context.context_hash(), expected_hash.as_str());
        assert!(host_context.canonical_payload().starts_with("SXB-PMC-1:"));

        let (first_payload, first_hash, restored_payload, restored_hash) =
            super::super::run_handle(with_context, |entry| {
                let market = &entry.committed.market;
                let state = market
                    .clock()
                    .lanes()
                    .current_market_state("equity:aaa")
                    .ok_or_else(|| {
                        LiveFailure::diagnostic("SXB-TEST-CONTEXT", "lane is missing")
                    })?;
                let context = state.participant_context().ok_or_else(|| {
                    LiveFailure::diagnostic("SXB-TEST-CONTEXT", "context is missing")
                })?;
                let encoded =
                    sxb_application::encode_live_market_state_binary(market).map_err(|error| {
                        LiveFailure::diagnostic("SXB-TEST-CONTEXT", error.to_string())
                    })?;
                let decoded = sxb_application::decode_live_market_state_binary(&encoded).map_err(
                    |error| LiveFailure::diagnostic("SXB-TEST-CONTEXT", error.to_string()),
                )?;
                let decoded_state = decoded
                    .clock()
                    .lanes()
                    .current_market_state("equity:aaa")
                    .ok_or_else(|| {
                        LiveFailure::diagnostic("SXB-TEST-CONTEXT", "restored lane is missing")
                    })?;
                let decoded_context = decoded_state.participant_context().ok_or_else(|| {
                    LiveFailure::diagnostic("SXB-TEST-CONTEXT", "restored context is missing")
                })?;
                Ok((
                    context.canonical_payload().to_owned(),
                    context.context_hash().to_owned(),
                    decoded_context.canonical_payload().to_owned(),
                    decoded_context.context_hash().to_owned(),
                ))
            })
            .map_err(|failure| format!("{:?}: {:?}", failure.code, failure.diagnostic))?;
        assert_eq!(first_hash, expected_hash);
        assert_eq!(first_payload, restored_payload);
        assert_eq!(first_hash, restored_hash);
        Ok(())
    }

    #[test]
    fn raw_day_open_rejects_malformed_or_mismatched_context_payload_without_commit(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let malformed = handle(&response(&super::super::initialize_test_fixture())?)?;
        let before = response(&super::super::snapshot(malformed))?;
        let mut observation = raw_day_observation(malformed, 2, 1_000_000, "c", None)?;
        observation["lanes"][0]["participant"]["contextPayload"] = json!("SXB-PMC-2:AA==");
        let rejected = dispatch_advance(
            malformed,
            &raw_advance_request("raw-context-malformed", 0, 2, 0, vec![observation]),
        )?;
        assert!(
            matches!(rejected["status"].as_str(), Some("ERROR" | "REJECTED")),
            "{rejected}"
        );
        let after = response(&super::super::snapshot(malformed))?;
        assert_eq!(after["stateHash"], before["stateHash"]);

        let mismatched = handle(&response(&super::super::initialize_test_fixture())?)?;
        let before = response(&super::super::snapshot(mismatched))?;
        let mut observation = raw_day_observation(mismatched, 2, 1_000_000, "c", None)?;
        let original = observation["lanes"][0].take();
        let (mut lane, _) = with_valid_participant_context(original, 2)?;
        lane["participant"]["open"]["participantStateHash"] = json!("e".repeat(64));
        observation["lanes"][0] = lane;
        let rejected = dispatch_advance(
            mismatched,
            &raw_advance_request("raw-context-mismatched", 0, 2, 0, vec![observation]),
        )?;
        assert!(
            matches!(rejected["status"].as_str(), Some("ERROR" | "REJECTED")),
            "{rejected}"
        );
        let after = response(&super::super::snapshot(mismatched))?;
        assert_eq!(after["stateHash"], before["stateHash"]);
        Ok(())
    }

    #[test]
    fn raw_day_open_rejects_missing_extra_or_unsorted_observations_atomically(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let handle_id = handle(&response(&super::super::initialize_test_fixture())?)?;
        let before = response(&super::super::snapshot(handle_id))?;
        let day2 = raw_day_observation(handle_id, 2, 1_000_000, "c", None)?;
        let day3 = raw_day_observation(handle_id, 3, 1_000_000, "c", None)?;

        let mut hash_tampered = day2.clone();
        hash_tampered["lanes"][0]["liquidityPolicyHash"] = json!("f".repeat(64));
        let rejected_hash = dispatch_advance(
            handle_id,
            &raw_advance_request("raw-hash-field", 0, 2, 0, vec![hash_tampered]),
        )?;
        assert_eq!(rejected_hash["status"], "ERROR", "{rejected_hash}");
        assert_eq!(rejected_hash["diagnosticCode"], "SXB-LIVE-REQUEST");
        assert_eq!(rejected_hash["stateHash"], before["stateHash"]);

        let same_position_extra = dispatch_advance(
            handle_id,
            &raw_advance_request("raw-same-position-extra", 0, 1, 0, vec![day2.clone()]),
        )?;
        assert_eq!(
            same_position_extra["status"], "REJECTED",
            "{same_position_extra}"
        );
        assert_eq!(same_position_extra["sequence"], 0);
        assert_eq!(same_position_extra["stateHash"], before["stateHash"]);

        let unsorted_days = dispatch_advance(
            handle_id,
            &raw_advance_request(
                "raw-days-unsorted",
                0,
                3,
                0,
                vec![day3.clone(), day2.clone()],
            ),
        )?;
        assert_eq!(unsorted_days["status"], "ERROR", "{unsorted_days}");
        assert_eq!(
            unsorted_days["diagnosticCode"],
            "SXB-LIVE-MARKET-ADVANCE-REQUEST"
        );

        let mut unsorted_lanes = day2.clone();
        unsorted_lanes["lanes"]
            .as_array_mut()
            .ok_or("lanes must be an array")?
            .reverse();
        let result = dispatch_advance(
            handle_id,
            &raw_advance_request("raw-lanes-unsorted", 0, 2, 0, vec![unsorted_lanes]),
        )?;
        assert_eq!(result["status"], "ERROR", "{result}");

        let missing = dispatch_advance(
            handle_id,
            &raw_advance_request("raw-day-missing", 0, 3, 0, vec![day2.clone()]),
        )?;
        assert_eq!(missing["status"], "REJECTED", "{missing}");
        assert_eq!(missing["sequence"], 0);
        assert_eq!(missing["stateHash"], before["stateHash"]);

        let extra = dispatch_advance(
            handle_id,
            &raw_advance_request("raw-day-extra", 0, 2, 0, vec![day2, day3]),
        )?;
        assert_eq!(extra["status"], "REJECTED", "{extra}");
        assert_eq!(extra["sequence"], 0);
        assert_eq!(extra["stateHash"], before["stateHash"]);
        let after = response(&super::super::snapshot(handle_id))?;
        assert_eq!(after["stateHash"], before["stateHash"]);
        assert_eq!(after["result"], before["result"]);
        Ok(())
    }

    #[test]
    fn raw_day_open_uses_post_fill_candidate_state_and_rolls_back_multi_day_failure(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let no_trade = handle(&response(&super::super::initialize_test_fixture())?)?;
        let no_trade_observations = vec![raw_day_observation(no_trade, 2, 1_000_000, "c", None)?];
        let applied = dispatch_advance(
            no_trade,
            &raw_advance_request("raw-no-trade", 0, 2, 0, no_trade_observations),
        )?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        let (no_trade_snapshot, _, _, _) = inspect_lane(no_trade, "equity:aaa")?;

        let traded = handle(&response(&super::super::initialize_test_fixture())?)?;
        let submitted = submit_buy_units(traded, 0, 150, "raw-post-fill-buy")?;
        assert_eq!(submitted["status"], "APPLIED", "{submitted}");
        let traded_observations = vec![raw_day_observation(traded, 2, 1_000_000, "c", None)?];
        let applied = dispatch_advance(
            traded,
            &raw_advance_request("raw-after-fill", 1, 2, 0, traded_observations),
        )?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        let (traded_snapshot, _, _, _) = inspect_lane(traded, "equity:aaa")?;
        assert_ne!(traded_snapshot.clean_mark(), no_trade_snapshot.clean_mark());

        let multi_day = handle(&response(&super::super::initialize_test_fixture())?)?;
        let applied = dispatch_advance(
            multi_day,
            &raw_advance_request(
                "raw-multi-day",
                0,
                3,
                0,
                vec![
                    raw_day_observation(multi_day, 2, 1_000_000, "c", None)?,
                    raw_day_observation(multi_day, 3, 1_000_000, "c", None)?,
                ],
            ),
        )?;
        assert_eq!(applied["status"], "APPLIED", "{applied}");
        assert_eq!(applied["result"]["closedDays"], json!([1, 2]));
        assert_eq!(applied["dayId"], 3);

        let rollback = handle(&response(&super::super::initialize_test_fixture())?)?;
        let before = response(&super::super::snapshot(rollback))?;
        let day2 = raw_day_observation(rollback, 2, 1_000_000, "c", None)?;
        let mut day3 = raw_day_observation(rollback, 3, 1_000_000, "c", None)?;
        day3["lanes"][0]["companyEvidenceHash"] = json!("0".repeat(64));
        let rejected = dispatch_advance(
            rollback,
            &raw_advance_request("raw-late-rollback", 0, 3, 0, vec![day2, day3]),
        )?;
        assert_eq!(rejected["status"], "REJECTED", "{rejected}");
        assert_eq!(rejected["sequence"], 0);
        assert_eq!(rejected["stateHash"], before["stateHash"]);
        let after = response(&super::super::snapshot(rollback))?;
        assert_eq!(after["stateHash"], before["stateHash"]);
        assert_eq!(after["result"], before["result"]);
        Ok(())
    }

    #[test]
    fn raw_bootstrap_then_abi117_multiday_matches_fresh_raw_derivation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let handle_id = single_lane_handle()?;
        let lane_state =
            |handle_id: u64| -> Result<FillStagedCommitMarketStateV1, Box<dyn std::error::Error>> {
                super::super::run_handle(handle_id, |entry| {
                    entry
                        .committed
                        .market
                        .clock()
                        .lanes()
                        .current_market_state("equity:aaa")
                        .cloned()
                        .ok_or_else(|| LiveFailure::diagnostic("SXB-TEST-LANE", "lane missing"))
                })
                .map_err(|failure| format!("{:?}: {:?}", failure.code, failure.diagnostic).into())
            };
        let mut expected_sequence = 0_u64;
        for day in 2_u64..=3 {
            let closed = dispatch_advance(
                handle_id,
                &raw_advance_request(
                    &format!("close-before-day-{day}"),
                    expected_sequence,
                    day - 1,
                    2,
                    Vec::new(),
                ),
            )?;
            assert_eq!(closed["status"], "APPLIED", "{closed}");
            expected_sequence = closed["sequence"]
                .as_u64()
                .ok_or("closed sequence is missing")?;

            let observation = raw_day_observation(handle_id, day, 1_000_000, "c", None)?;
            let opened = dispatch_advance(
                handle_id,
                &raw_advance_request(
                    &format!("open-day-{day}"),
                    expected_sequence,
                    day,
                    0,
                    vec![observation.clone()],
                ),
            )?;
            assert_eq!(opened["status"], "APPLIED", "{opened}");
            expected_sequence = opened["sequence"]
                .as_u64()
                .ok_or("opened sequence is missing")?;

            let fresh_handle = single_lane_handle_with(day, observation["lanes"][0].clone())?;
            let advanced_lane = lane_state(handle_id)?;
            let fresh_lane = lane_state(fresh_handle)?;
            let advanced_clock_hash = super::super::run_handle(handle_id, |entry| {
                Ok(entry.committed.market.clock().state_hash().to_owned())
            })
            .map_err(|failure| format!("{:?}", failure.code))?;
            let fresh_clock_hash = super::super::run_handle(fresh_handle, |entry| {
                Ok(entry.committed.market.clock().state_hash().to_owned())
            })
            .map_err(|failure| format!("{:?}", failure.code))?;
            if day == 2 {
                assert_eq!(advanced_lane, fresh_lane);
                assert_eq!(advanced_clock_hash, fresh_clock_hash);
            } else {
                assert_eq!(
                    advanced_lane.snapshot().tick(),
                    fresh_lane.snapshot().tick()
                );
                assert_ne!(
                    advanced_lane.snapshot().clean_mark(),
                    fresh_lane.snapshot().clean_mark()
                );
                assert_ne!(advanced_clock_hash, fresh_clock_hash);
            }
            let _ = super::super::close(fresh_handle);
        }
        Ok(())
    }
}
