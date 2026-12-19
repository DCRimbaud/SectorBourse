//! 股权估值的无状态 ABI105。
//!
//! 职责：严格解析完整估值输入，重建显式 bootstrap 冷启动生命周期并调用
//! `sxb-application` 单源估值服务；同时按既有 V1 编码计算 bootstrap 估值证据哈希。
//! 边界：不读取 live handle、游戏 API、存档或其他可写业务状态；缺失可选证据保持不可用。
//! 失败语义：未知字段、缺失必填字段、非法枚举或契约失败返回稳定诊断，不执行 Java 回退。
//! 已知风险：证据哈希字段顺序与字符串编码必须保持 V1 兼容，任何变化都会改变保存证据。
//! 最近修改：2026-12-19 22:55:00 +08:00。

use serde::{Deserialize, Deserializer, Serialize};
use sxb_application::{
    compute_bootstrap_disruption_evidence_hash_v1, compute_bootstrap_valuation_evidence_hash_v1,
    EquityValuationBookValuePolicyV1, EquityValuationCandidateV1,
    EquityValuationConfidencePolicyV1, EquityValuationEarningsPolicyV1, EquityValuationErrorV1,
    EquityValuationInputV1, EquityValuationLifecycleGateV1, EquityValuationLifecycleV1,
    EquityValuationMetricV1, EquityValuationPolicyV1, EquityValuationProjectionV1,
    EquityValuationRelativePolicyV1, EquityValuationRevenuePolicyV1, EquityValuationServiceV1,
    FairValueRangeV1, RelativeValuationInputV1,
};
use sxb_corporate::{
    company_market_fingerprint_set_hash, company_ownership_evidence_hash, CompanyCatalogOriginV1,
    CompanyIdentityV1, CompanyLifecyclePolicyV1, CompanyLifecycleStateV1,
    CompanyMarketObservationV1, CompanyMarketOwnership, CompanyMarketVisibility, HistoryMaturity,
    InstrumentLifecycle, MarketExistence, ObservationQuality, OwnershipReview,
};
use sxb_market::{InstrumentKind, InstrumentStatus};
use sxb_types::{Price, RatePpm};

const SCHEMA_VERSION: u32 = 1;
const INPUT_DIAGNOSTIC: &str = "SXB-EQUITY-VALUATION-INPUT";
const REQUEST_DIAGNOSTIC: &str = "SXB-EQUITY-VALUATION-REQUEST";
const CAPACITY_DIAGNOSTIC: &str = "SXB-EQUITY-VALUATION-CAPACITY";
const LIFECYCLE_DIAGNOSTIC: &str = "SXB-EQUITY-VALUATION-LIFECYCLE";
const SERIALIZE_DIAGNOSTIC: &str = "SXB-EQUITY-VALUATION-SERIALIZE";

type Diagnostic = &'static str;
type ApiResult<T> = Result<T, Diagnostic>;

#[derive(Clone, Debug, Eq, PartialEq)]
struct Nullable<T>(Option<T>);

impl<'de, T> Deserialize<'de> for Nullable<T>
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

#[derive(Deserialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum ValuationRequestJson {
    Evaluate {
        policy: Nullable<EquityValuationPolicyRequest>,
        input: Box<EquityValuationInputRequest>,
    },
    HashBootstrapEvidence {
        projection_hash: String,
        lifecycle_state_hash: String,
        input_hash: String,
        candidate_status: String,
        candidate_quality: String,
        candidate_hash: String,
        reference_price_raw: i64,
        market_cap_credits: Nullable<i64>,
        bootstrap_policy_hash: String,
        fundamental_price_available: bool,
        repricing: RepricingRequest,
        disruption: Nullable<DisruptionRequest>,
    },
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EquityValuationPolicyRequest {
    policy_version: String,
    earnings: Nullable<EarningsPolicyRequest>,
    revenue: Nullable<RevenuePolicyRequest>,
    book_value: Nullable<BookValuePolicyRequest>,
    relative: RelativePolicyRequest,
    lifecycle: LifecycleGateRequest,
    confidence: ConfidencePolicyRequest,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EarningsPolicyRequest {
    base_multiple_ppm: i64,
    minimum_multiple_ppm: i64,
    maximum_multiple_ppm: i64,
    range_half_width_ppm: i64,
    weight_ppm: i64,
    annualization_months: i32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RevenuePolicyRequest {
    base_multiple_ppm: i64,
    range_half_width_ppm: i64,
    weight_ppm: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BookValuePolicyRequest {
    base_multiple_ppm: i64,
    range_half_width_ppm: i64,
    weight_ppm: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RelativePolicyRequest {
    sector_weight_ppm: i64,
    index_weight_ppm: i64,
    minimum_sector_samples: i32,
    minimum_index_samples: i32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LifecycleGateRequest {
    require_listed: bool,
    require_active_instrument: bool,
    require_present_market: bool,
    require_valid_observation: bool,
    require_mature_history: bool,
    reject_ownership_review: bool,
    require_no_blockers: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ConfidencePolicyRequest {
    base_confidence_ppm: i64,
    degraded_data_penalty_ppm: i64,
    lifecycle_penalty_ppm: i64,
    disruption_penalty_ppm: i64,
    minimum_quote_confidence_ppm: i64,
    high_quality_threshold_ppm: i64,
    medium_quality_threshold_ppm: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EquityValuationInputRequest {
    projection: ProjectionRequest,
    observations: Vec<ObservationRequest>,
    lifecycle_policy: CompanyLifecyclePolicyRequest,
    listing_game_day: i64,
    shares_outstanding_units: i64,
    total_assets_minor_units: Nullable<i64>,
    total_liabilities_minor_units: Nullable<i64>,
    relative_context: Nullable<RelativeContextRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProjectionRequest {
    company: CompanyRequest,
    projection_hash: String,
    instrument: InstrumentRequest,
    income: MetricRequest,
    upkeep: MetricRequest,
    disruption: MetricRequest,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyRequest {
    company_id: String,
    aggregation_kind: String,
    faction_id: String,
    normalized_sector: String,
    independent_market_id: Nullable<String>,
    generation: i64,
    display_name_key: String,
    catalog_origin: Nullable<CatalogOriginRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CatalogOriginRequest {
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    profile_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct InstrumentRequest {
    instrument_id: String,
    kind: String,
    status: String,
    tick_size_raw: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MetricRequest {
    known_sum_minor_units: i64,
    source_count: i32,
    present_source_count: i32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ObservationRequest {
    market_id: String,
    market_instance_id: String,
    market_fingerprint_hash: String,
    owner_faction_id: Nullable<String>,
    ownership: String,
    visibility: String,
    normalized_sector: String,
    sector_classified: bool,
    coverage_ppm: i64,
    economic_flow_proxy: i64,
    asset_proxy: i64,
    readable: bool,
    active_economy: bool,
    market_generation: i64,
    replacement_evidence: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyLifecyclePolicyRequest {
    schema_version: i64,
    canonical_encoding_version: i64,
    policy_version: String,
    company_listing_min_complete_scans: i64,
    company_listing_min_economic_flow_proxy: i64,
    company_listing_min_asset_proxy: i64,
    company_listing_min_sector_coverage_ppm: i64,
    independent_market_split_enabled: bool,
    independent_market_split_min_market_count: i64,
    independent_market_split_min_coverage_ppm: i64,
    independent_market_split_min_economic_flow_proxy: i64,
    independent_market_split_min_asset_proxy: i64,
    tombstone_consecutive_complete_missing_scans: i64,
    ownership_resolution_stable_scans: i64,
    rebirth_consecutive_complete_scans: i64,
    partial_history_min_valid_scans: i64,
    mature_history_min_valid_scans: i64,
    stale_after_game_days: i64,
    suspension_coverage_threshold_ppm: i64,
    delist_review_coverage_threshold_ppm: i64,
    delist_review_consecutive_complete_scans: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RelativeContextRequest {
    sector_trailing_pe_ppm: Nullable<i64>,
    sector_sample_count: i32,
    index_trailing_pe_ppm: Nullable<i64>,
    index_sample_count: i32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RepricingRequest {
    applied: bool,
    policy_version: Nullable<String>,
    deduction_credits: Nullable<i64>,
    floored_at_minimum: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DisruptionRequest {
    policy_version: String,
    facilities: Vec<DisruptionFacilityRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DisruptionFacilityRequest {
    facility_id: String,
    monthly_income_minor_units: Nullable<i64>,
    effective_remaining_disrupted_days_milli: Nullable<i64>,
    current_remaining_lost_income_minor_units: Nullable<i64>,
    sixty_day_income_loss_minor_units: Nullable<i64>,
    one_hundred_twenty_day_income_loss_minor_units: Nullable<i64>,
    permanent_damage_minor_units: Nullable<i64>,
    restart_cost_minor_units: Nullable<i64>,
    reasons: Vec<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct EvaluateResponse {
    schema_version: u32,
    status: &'static str,
    candidate: Option<CandidateView>,
    diagnostic_code: Option<Diagnostic>,
}

impl EvaluateResponse {
    fn invalid(diagnostic_code: Diagnostic) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            candidate: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CandidateView {
    schema_version: u32,
    canonical_encoding_version: u32,
    company_id: String,
    generation: i64,
    instrument_id: String,
    input_hash: String,
    projection_hash: String,
    lifecycle_state_hash: String,
    policy_hash: String,
    status: &'static str,
    quality: &'static str,
    confidence_ppm: i64,
    fair_value_range: Option<RangeView>,
    mark_price_raw: Option<i64>,
    components: Vec<ComponentView>,
    reason_codes: Vec<&'static str>,
    candidate_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RangeView {
    low_raw: i64,
    base_raw: i64,
    high_raw: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ComponentView {
    kind: &'static str,
    configured_weight_ppm: i64,
    normalized_weight_ppm: i64,
    applied_multiple_ppm: i64,
    value_range: RangeView,
    component_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct EvidenceHashResponse {
    schema_version: u32,
    status: &'static str,
    valuation_evidence_hash: Option<String>,
    diagnostic_code: Option<Diagnostic>,
}

impl EvidenceHashResponse {
    fn invalid(diagnostic_code: Diagnostic) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            valuation_evidence_hash: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize_evaluate(EvaluateResponse::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: ValuationRequestJson = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize_evaluate(EvaluateResponse::invalid(REQUEST_DIAGNOSTIC)),
    };
    match request {
        ValuationRequestJson::Evaluate { policy, input } => match evaluate(policy.0, *input) {
            Ok(candidate) => serialize_evaluate(EvaluateResponse {
                schema_version: SCHEMA_VERSION,
                status: "EVALUATED",
                candidate: Some(candidate),
                diagnostic_code: None,
            }),
            Err(diagnostic) => serialize_evaluate(EvaluateResponse::invalid(diagnostic)),
        },
        ValuationRequestJson::HashBootstrapEvidence {
            projection_hash,
            lifecycle_state_hash,
            input_hash,
            candidate_status,
            candidate_quality,
            candidate_hash,
            reference_price_raw,
            market_cap_credits,
            bootstrap_policy_hash,
            fundamental_price_available,
            repricing,
            disruption,
        } => match hash_bootstrap_evidence(
            &projection_hash,
            &lifecycle_state_hash,
            &input_hash,
            &candidate_status,
            &candidate_quality,
            &candidate_hash,
            reference_price_raw,
            market_cap_credits.0,
            &bootstrap_policy_hash,
            fundamental_price_available,
            &repricing,
            disruption.0.as_ref(),
        ) {
            Ok(valuation_evidence_hash) => serialize_evidence(EvidenceHashResponse {
                schema_version: SCHEMA_VERSION,
                status: "HASHED",
                valuation_evidence_hash: Some(valuation_evidence_hash),
                diagnostic_code: None,
            }),
            Err(diagnostic) => serialize_evidence(EvidenceHashResponse::invalid(diagnostic)),
        },
    }
}

fn evaluate(
    policy_request: Option<EquityValuationPolicyRequest>,
    input_request: EquityValuationInputRequest,
) -> ApiResult<CandidateView> {
    let policy = match policy_request {
        Some(request) => build_policy(request)?,
        None => EquityValuationPolicyV1::default_policy().map_err(map_equity_error)?,
    };
    let EquityValuationInputRequest {
        projection,
        observations,
        lifecycle_policy,
        listing_game_day,
        shares_outstanding_units,
        total_assets_minor_units,
        total_liabilities_minor_units,
        relative_context,
    } = input_request;
    if listing_game_day < 0 {
        return Err(INPUT_DIAGNOSTIC);
    }

    let identity = build_identity(&projection.company)?;
    let projection_income_known = projection.income.known_sum_minor_units;
    let projection_upkeep_known = projection.upkeep.known_sum_minor_units;
    let valuation_projection = EquityValuationProjectionV1::new(
        identity.company_id().to_owned(),
        identity.generation(),
        projection.projection_hash.clone(),
        projection.instrument.instrument_id.clone(),
        parse_instrument_kind(&projection.instrument.kind)?,
        parse_instrument_status(&projection.instrument.status)?,
        Price::from_raw(projection.instrument.tick_size_raw).map_err(|_| INPUT_DIAGNOSTIC)?,
        build_metric(projection.income)?,
        build_metric(projection.upkeep)?,
        build_metric(projection.disruption)?,
    )
    .map_err(map_equity_error)?;

    let observations = observations
        .into_iter()
        .map(build_observation)
        .collect::<ApiResult<Vec<_>>>()?;
    let lifecycle = build_bootstrap_lifecycle(
        identity,
        &projection.projection_hash,
        &observations,
        lifecycle_policy,
        listing_game_day,
        projection_income_known,
        projection_upkeep_known,
    )?;
    let valuation_lifecycle =
        EquityValuationLifecycleV1::try_from(&lifecycle).map_err(map_equity_error)?;
    let relative = relative_context
        .0
        .as_ref()
        .map(build_relative_context)
        .transpose()?;
    let input = EquityValuationInputV1::new(
        valuation_projection,
        valuation_lifecycle,
        shares_outstanding_units,
        total_assets_minor_units.0,
        total_liabilities_minor_units.0,
        relative,
    )
    .map_err(map_equity_error)?;
    let candidate = EquityValuationServiceV1::new(policy)
        .evaluate(&input)
        .map_err(map_equity_error)?;
    candidate_view(&candidate)
}

fn build_policy(request: EquityValuationPolicyRequest) -> ApiResult<EquityValuationPolicyV1> {
    let earnings = request.earnings.0.map(build_earnings_policy).transpose()?;
    let revenue = request.revenue.0.map(build_revenue_policy).transpose()?;
    let book_value = request
        .book_value
        .0
        .map(build_book_value_policy)
        .transpose()?;
    let relative = EquityValuationRelativePolicyV1::new(
        unit_rate(request.relative.sector_weight_ppm)?,
        unit_rate(request.relative.index_weight_ppm)?,
        request.relative.minimum_sector_samples,
        request.relative.minimum_index_samples,
    )
    .map_err(map_equity_error)?;
    let lifecycle = EquityValuationLifecycleGateV1::new(
        request.lifecycle.require_listed,
        request.lifecycle.require_active_instrument,
        request.lifecycle.require_present_market,
        request.lifecycle.require_valid_observation,
        request.lifecycle.require_mature_history,
        request.lifecycle.reject_ownership_review,
        request.lifecycle.require_no_blockers,
    );
    let confidence = EquityValuationConfidencePolicyV1::new(
        unit_rate(request.confidence.base_confidence_ppm)?,
        unit_rate(request.confidence.degraded_data_penalty_ppm)?,
        unit_rate(request.confidence.lifecycle_penalty_ppm)?,
        unit_rate(request.confidence.disruption_penalty_ppm)?,
        unit_rate(request.confidence.minimum_quote_confidence_ppm)?,
        unit_rate(request.confidence.high_quality_threshold_ppm)?,
        unit_rate(request.confidence.medium_quality_threshold_ppm)?,
    )
    .map_err(map_equity_error)?;
    EquityValuationPolicyV1::new(
        request.policy_version,
        earnings,
        revenue,
        book_value,
        relative,
        lifecycle,
        confidence,
    )
    .map_err(map_equity_error)
}

fn build_earnings_policy(
    request: EarningsPolicyRequest,
) -> ApiResult<EquityValuationEarningsPolicyV1> {
    EquityValuationEarningsPolicyV1::new(
        rate(request.base_multiple_ppm)?,
        rate(request.minimum_multiple_ppm)?,
        rate(request.maximum_multiple_ppm)?,
        unit_rate(request.range_half_width_ppm)?,
        unit_rate(request.weight_ppm)?,
        request.annualization_months,
    )
    .map_err(map_equity_error)
}

fn build_revenue_policy(
    request: RevenuePolicyRequest,
) -> ApiResult<EquityValuationRevenuePolicyV1> {
    EquityValuationRevenuePolicyV1::new(
        rate(request.base_multiple_ppm)?,
        unit_rate(request.range_half_width_ppm)?,
        unit_rate(request.weight_ppm)?,
    )
    .map_err(map_equity_error)
}

fn build_book_value_policy(
    request: BookValuePolicyRequest,
) -> ApiResult<EquityValuationBookValuePolicyV1> {
    EquityValuationBookValuePolicyV1::new(
        rate(request.base_multiple_ppm)?,
        unit_rate(request.range_half_width_ppm)?,
        unit_rate(request.weight_ppm)?,
    )
    .map_err(map_equity_error)
}

fn build_identity(request: &CompanyRequest) -> ApiResult<CompanyIdentityV1> {
    let aggregation_kind = parse_aggregation_kind(&request.aggregation_kind)?;
    let generation = u64::try_from(request.generation).map_err(|_| INPUT_DIAGNOSTIC)?;
    let identity = match (aggregation_kind, request.catalog_origin.0.as_ref()) {
        (sxb_corporate::CompanyAggregationKindV1::CatalogPortableCompany, Some(origin)) => {
            let origin = CompanyCatalogOriginV1::new(
                origin.source_mod_id.clone(),
                origin.faction_id.clone(),
                origin.category_id.clone(),
                origin.profile_id.clone(),
            )
            .map_err(|_| LIFECYCLE_DIAGNOSTIC)?;
            CompanyIdentityV1::from_catalog(
                origin,
                request.normalized_sector.clone(),
                generation,
                request.display_name_key.clone(),
            )
            .map_err(|_| LIFECYCLE_DIAGNOSTIC)?
        }
        (sxb_corporate::CompanyAggregationKindV1::CatalogPortableCompany, None) => {
            return Err(LIFECYCLE_DIAGNOSTIC)
        }
        (_, Some(_)) => return Err(LIFECYCLE_DIAGNOSTIC),
        (_, None) => CompanyIdentityV1::new(
            aggregation_kind,
            request.faction_id.clone(),
            request.normalized_sector.clone(),
            request.independent_market_id.0.clone(),
            generation,
            request.display_name_key.clone(),
        )
        .map_err(|_| LIFECYCLE_DIAGNOSTIC)?,
    };
    if identity.company_id() != request.company_id
        || identity.aggregation_kind() != aggregation_kind
        || identity.faction_id() != request.faction_id
        || identity.normalized_sector() != request.normalized_sector
        || identity.independent_market_id() != request.independent_market_id.0.as_deref()
        || identity.generation() != generation
        || identity.display_name_key() != request.display_name_key
    {
        return Err(LIFECYCLE_DIAGNOSTIC);
    }
    Ok(identity)
}

fn build_metric(request: MetricRequest) -> ApiResult<EquityValuationMetricV1> {
    EquityValuationMetricV1::new(
        request.known_sum_minor_units,
        request.source_count,
        request.present_source_count,
    )
    .map_err(map_equity_error)
}

fn build_observation(request: ObservationRequest) -> ApiResult<CompanyMarketObservationV1> {
    let economic_flow_proxy =
        u64::try_from(request.economic_flow_proxy).map_err(|_| LIFECYCLE_DIAGNOSTIC)?;
    let asset_proxy = u64::try_from(request.asset_proxy).map_err(|_| LIFECYCLE_DIAGNOSTIC)?;
    let market_generation =
        u64::try_from(request.market_generation).map_err(|_| LIFECYCLE_DIAGNOSTIC)?;
    CompanyMarketObservationV1::new(
        request.market_id,
        request.market_instance_id,
        request.market_fingerprint_hash,
        request.owner_faction_id.0,
        parse_ownership(&request.ownership)?,
        parse_visibility(&request.visibility)?,
        request.normalized_sector,
        request.sector_classified,
        RatePpm::from_unit_interval(request.coverage_ppm).map_err(|_| LIFECYCLE_DIAGNOSTIC)?,
        economic_flow_proxy,
        asset_proxy,
        request.readable,
        request.active_economy,
        market_generation,
        request.replacement_evidence,
    )
    .map_err(|_| LIFECYCLE_DIAGNOSTIC)
}

fn build_bootstrap_lifecycle(
    identity: CompanyIdentityV1,
    projection_hash: &str,
    observations: &[CompanyMarketObservationV1],
    policy: CompanyLifecyclePolicyRequest,
    listing_game_day: i64,
    income_known_sum_minor_units: i64,
    upkeep_known_sum_minor_units: i64,
) -> ApiResult<CompanyLifecycleStateV1> {
    let policy = build_lifecycle_policy(policy)?;
    let economic_flow_proxy =
        u64::try_from(income_known_sum_minor_units.max(0)).map_err(|_| LIFECYCLE_DIAGNOSTIC)?;
    let asset_proxy = u64::try_from(
        upkeep_known_sum_minor_units
            .max(0)
            .checked_mul(12)
            .unwrap_or(i64::MAX),
    )
    .map_err(|_| LIFECYCLE_DIAGNOSTIC)?;
    let covered_market_ids = observations
        .iter()
        .map(|observation| observation.market_id().to_owned())
        .collect::<Vec<_>>();
    let market_fingerprint_set_hash =
        company_market_fingerprint_set_hash(observations).map_err(|_| LIFECYCLE_DIAGNOSTIC)?;
    let ownership_evidence_hash =
        company_ownership_evidence_hash(observations).map_err(|_| LIFECYCLE_DIAGNOSTIC)?;
    CompanyLifecycleStateV1::new(
        identity,
        MarketExistence::Present,
        ObservationQuality::Valid,
        HistoryMaturity::ColdStart,
        OwnershipReview::None,
        InstrumentLifecycle::Active,
        true,
        1,
        1,
        1,
        0,
        0,
        1,
        0,
        listing_game_day,
        Some(projection_hash.to_owned()),
        market_fingerprint_set_hash,
        ownership_evidence_hash,
        RatePpm::from_unit_interval(1_000_000).map_err(|_| LIFECYCLE_DIAGNOSTIC)?,
        economic_flow_proxy,
        asset_proxy,
        covered_market_ids,
        observations.to_vec(),
        Vec::new(),
        Vec::new(),
        policy.policy_hash().to_owned(),
    )
    .map_err(|_| LIFECYCLE_DIAGNOSTIC)
}

fn build_lifecycle_policy(
    request: CompanyLifecyclePolicyRequest,
) -> ApiResult<CompanyLifecyclePolicyV1> {
    CompanyLifecyclePolicyV1::new(
        nonnegative_u32(request.schema_version)?,
        nonnegative_u32(request.canonical_encoding_version)?,
        request.policy_version,
        nonnegative_u32(request.company_listing_min_complete_scans)?,
        nonnegative_u64(request.company_listing_min_economic_flow_proxy)?,
        nonnegative_u64(request.company_listing_min_asset_proxy)?,
        RatePpm::from_unit_interval(request.company_listing_min_sector_coverage_ppm)
            .map_err(|_| LIFECYCLE_DIAGNOSTIC)?,
        request.independent_market_split_enabled,
        nonnegative_u32(request.independent_market_split_min_market_count)?,
        RatePpm::from_unit_interval(request.independent_market_split_min_coverage_ppm)
            .map_err(|_| LIFECYCLE_DIAGNOSTIC)?,
        nonnegative_u64(request.independent_market_split_min_economic_flow_proxy)?,
        nonnegative_u64(request.independent_market_split_min_asset_proxy)?,
        nonnegative_u32(request.tombstone_consecutive_complete_missing_scans)?,
        nonnegative_u32(request.ownership_resolution_stable_scans)?,
        nonnegative_u32(request.rebirth_consecutive_complete_scans)?,
        nonnegative_u32(request.partial_history_min_valid_scans)?,
        nonnegative_u32(request.mature_history_min_valid_scans)?,
        nonnegative_u32(request.stale_after_game_days)?,
        RatePpm::from_unit_interval(request.suspension_coverage_threshold_ppm)
            .map_err(|_| LIFECYCLE_DIAGNOSTIC)?,
        RatePpm::from_unit_interval(request.delist_review_coverage_threshold_ppm)
            .map_err(|_| LIFECYCLE_DIAGNOSTIC)?,
        nonnegative_u32(request.delist_review_consecutive_complete_scans)?,
    )
    .map_err(|_| LIFECYCLE_DIAGNOSTIC)
}

fn build_relative_context(request: &RelativeContextRequest) -> ApiResult<RelativeValuationInputV1> {
    let sector_trailing_pe = request.sector_trailing_pe_ppm.0.map(rate).transpose()?;
    let index_trailing_pe = request.index_trailing_pe_ppm.0.map(rate).transpose()?;
    RelativeValuationInputV1::new(
        sector_trailing_pe,
        request.sector_sample_count,
        index_trailing_pe,
        request.index_sample_count,
    )
    .map_err(map_equity_error)
}

fn candidate_view(candidate: &EquityValuationCandidateV1) -> ApiResult<CandidateView> {
    let generation = i64::try_from(candidate.generation()).map_err(|_| INPUT_DIAGNOSTIC)?;
    Ok(CandidateView {
        schema_version: candidate.schema_version(),
        canonical_encoding_version: candidate.canonical_encoding_version(),
        company_id: candidate.company_id().to_owned(),
        generation,
        instrument_id: candidate.instrument_id().to_owned(),
        input_hash: candidate.input_hash().to_owned(),
        projection_hash: candidate.projection_hash().to_owned(),
        lifecycle_state_hash: candidate.lifecycle_state_hash().to_owned(),
        policy_hash: candidate.policy_hash().to_owned(),
        status: candidate.status().persisted_name(),
        quality: candidate.quality().persisted_name(),
        confidence_ppm: candidate.confidence().ppm(),
        fair_value_range: candidate.fair_value_range().map(range_view),
        mark_price_raw: candidate.mark_price().map(Price::raw),
        components: candidate
            .components()
            .iter()
            .map(|component| ComponentView {
                kind: component.kind().persisted_name(),
                configured_weight_ppm: component.configured_weight().ppm(),
                normalized_weight_ppm: component.normalized_weight().ppm(),
                applied_multiple_ppm: component.applied_multiple().ppm(),
                value_range: range_view(component.value_range()),
                component_hash: component.component_hash().to_owned(),
            })
            .collect(),
        reason_codes: candidate
            .reason_codes()
            .iter()
            .map(|reason| reason.persisted_name())
            .collect(),
        candidate_hash: candidate.candidate_hash().to_owned(),
    })
}

fn range_view(range: FairValueRangeV1) -> RangeView {
    RangeView {
        low_raw: range.low().raw(),
        base_raw: range.base().raw(),
        high_raw: range.high().raw(),
    }
}

#[allow(clippy::too_many_arguments)]
fn hash_bootstrap_evidence(
    projection_hash: &str,
    lifecycle_state_hash: &str,
    input_hash: &str,
    candidate_status: &str,
    candidate_quality: &str,
    candidate_hash: &str,
    reference_price_raw: i64,
    market_cap_credits: Option<i64>,
    bootstrap_policy_hash: &str,
    fundamental_price_available: bool,
    repricing: &RepricingRequest,
    disruption: Option<&DisruptionRequest>,
) -> ApiResult<String> {
    require_sha256(projection_hash)?;
    require_sha256(lifecycle_state_hash)?;
    require_sha256(input_hash)?;
    require_sha256(candidate_hash)?;
    require_sha256(bootstrap_policy_hash)?;
    if Price::from_raw(reference_price_raw).is_err()
        || market_cap_credits.is_some_and(|value| value <= 0)
        || (fundamental_price_available && market_cap_credits.is_none())
    {
        return Err(INPUT_DIAGNOSTIC);
    }
    match candidate_status {
        "QUOTE_CANDIDATE" | "MARK_ONLY" | "INSUFFICIENT_DATA" => {}
        _ => return Err(INPUT_DIAGNOSTIC),
    }
    match candidate_quality {
        "HIGH" | "MEDIUM" | "LOW" | "INSUFFICIENT" => {}
        _ => return Err(INPUT_DIAGNOSTIC),
    }
    if repricing.applied {
        let policy_version = repricing
            .policy_version
            .0
            .as_deref()
            .filter(|value| !value.trim().is_empty())
            .ok_or(INPUT_DIAGNOSTIC)?;
        let deduction = repricing
            .deduction_credits
            .0
            .filter(|value| *value > 0)
            .ok_or(INPUT_DIAGNOSTIC)?;
        let disruption = disruption.ok_or(INPUT_DIAGNOSTIC)?;
        let disruption_hash = disruption_evidence_hash(disruption)?;
        let fields = vec![
            projection_hash.to_owned(),
            lifecycle_state_hash.to_owned(),
            input_hash.to_owned(),
            candidate_status.to_owned(),
            candidate_quality.to_owned(),
            reference_price_raw.to_string(),
            market_cap_credits.unwrap_or(0).to_string(),
            bootstrap_policy_hash.to_owned(),
            fundamental_price_available.to_string(),
            policy_version.to_owned(),
            deduction.to_string(),
            repricing.floored_at_minimum.to_string(),
            disruption_hash,
        ];
        return compute_bootstrap_valuation_evidence_hash_v1(&fields).map_err(map_equity_error);
    }
    if repricing.policy_version.0.is_some() || repricing.deduction_credits.0.is_some() {
        return Err(INPUT_DIAGNOSTIC);
    }
    let fields = vec![
        projection_hash.to_owned(),
        lifecycle_state_hash.to_owned(),
        input_hash.to_owned(),
        candidate_status.to_owned(),
        candidate_quality.to_owned(),
        reference_price_raw.to_string(),
        market_cap_credits.unwrap_or(0).to_string(),
        bootstrap_policy_hash.to_owned(),
        fundamental_price_available.to_string(),
    ];
    compute_bootstrap_valuation_evidence_hash_v1(&fields).map_err(map_equity_error)
}

fn disruption_evidence_hash(disruption: &DisruptionRequest) -> ApiResult<String> {
    if disruption.policy_version.trim().is_empty() {
        return Err(INPUT_DIAGNOSTIC);
    }
    let mut fields = Vec::with_capacity(
        disruption
            .facilities
            .len()
            .saturating_mul(9)
            .saturating_add(2),
    );
    fields.push(disruption.policy_version.clone());
    fields.push(disruption.facilities.len().to_string());
    for facility in &disruption.facilities {
        if facility.facility_id.trim().is_empty()
            || [
                facility.monthly_income_minor_units.0,
                facility.effective_remaining_disrupted_days_milli.0,
                facility.current_remaining_lost_income_minor_units.0,
                facility.sixty_day_income_loss_minor_units.0,
                facility.one_hundred_twenty_day_income_loss_minor_units.0,
                facility.permanent_damage_minor_units.0,
                facility.restart_cost_minor_units.0,
            ]
            .into_iter()
            .flatten()
            .any(|value| value < 0)
        {
            return Err(INPUT_DIAGNOSTIC);
        }
        fields.push(facility.facility_id.clone());
        fields.push(optional_long_text(facility.monthly_income_minor_units.0));
        fields.push(optional_long_text(
            facility.effective_remaining_disrupted_days_milli.0,
        ));
        fields.push(optional_long_text(
            facility.current_remaining_lost_income_minor_units.0,
        ));
        fields.push(optional_long_text(
            facility.sixty_day_income_loss_minor_units.0,
        ));
        fields.push(optional_long_text(
            facility.one_hundred_twenty_day_income_loss_minor_units.0,
        ));
        fields.push(optional_long_text(facility.permanent_damage_minor_units.0));
        fields.push(optional_long_text(facility.restart_cost_minor_units.0));
        fields.push(facility.reasons.len().to_string());
    }
    compute_bootstrap_disruption_evidence_hash_v1(&fields).map_err(map_equity_error)
}

fn optional_long_text(value: Option<i64>) -> String {
    value.map_or_else(|| "none".to_owned(), |number| number.to_string())
}

fn parse_instrument_kind(value: &str) -> ApiResult<InstrumentKind> {
    match value {
        "STOCK" => Ok(InstrumentKind::Stock),
        "INDEX" => Ok(InstrumentKind::Index),
        _ => Err(INPUT_DIAGNOSTIC),
    }
}

fn parse_instrument_status(value: &str) -> ApiResult<InstrumentStatus> {
    InstrumentStatus::from_persisted_name(value).ok_or(INPUT_DIAGNOSTIC)
}

fn parse_aggregation_kind(value: &str) -> ApiResult<sxb_corporate::CompanyAggregationKindV1> {
    match value {
        "FACTION_SECTOR_CONSORTIUM" => {
            Ok(sxb_corporate::CompanyAggregationKindV1::FactionSectorConsortium)
        }
        "INDEPENDENT_MARKET_COMPANY" => {
            Ok(sxb_corporate::CompanyAggregationKindV1::IndependentMarketCompany)
        }
        "CATALOG_PORTABLE_COMPANY" => {
            Ok(sxb_corporate::CompanyAggregationKindV1::CatalogPortableCompany)
        }
        _ => Err(LIFECYCLE_DIAGNOSTIC),
    }
}

fn parse_ownership(value: &str) -> ApiResult<CompanyMarketOwnership> {
    match value {
        "NPC" => Ok(CompanyMarketOwnership::Npc),
        "PLAYER" => Ok(CompanyMarketOwnership::Player),
        "UNKNOWN" => Ok(CompanyMarketOwnership::Unknown),
        _ => Err(LIFECYCLE_DIAGNOSTIC),
    }
}

fn parse_visibility(value: &str) -> ApiResult<CompanyMarketVisibility> {
    match value {
        "VISIBLE" => Ok(CompanyMarketVisibility::Visible),
        "HIDDEN" => Ok(CompanyMarketVisibility::Hidden),
        "TEMPORARY" => Ok(CompanyMarketVisibility::Temporary),
        "STORY" => Ok(CompanyMarketVisibility::Story),
        _ => Err(LIFECYCLE_DIAGNOSTIC),
    }
}

fn rate(ppm: i64) -> ApiResult<RatePpm> {
    RatePpm::from_ppm(ppm).map_err(|_| INPUT_DIAGNOSTIC)
}

fn unit_rate(ppm: i64) -> ApiResult<RatePpm> {
    RatePpm::from_unit_interval(ppm).map_err(|_| INPUT_DIAGNOSTIC)
}

fn nonnegative_u32(value: i64) -> ApiResult<u32> {
    u32::try_from(value).map_err(|_| LIFECYCLE_DIAGNOSTIC)
}

fn nonnegative_u64(value: i64) -> ApiResult<u64> {
    u64::try_from(value).map_err(|_| LIFECYCLE_DIAGNOSTIC)
}

fn require_sha256(value: &str) -> ApiResult<()> {
    if value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        Ok(())
    } else {
        Err(INPUT_DIAGNOSTIC)
    }
}

fn map_equity_error(error: EquityValuationErrorV1) -> Diagnostic {
    error.diagnostic_code()
}

fn serialize_evaluate(response: EvaluateResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"candidate\":null,\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\"}}"
        )
    })
}

fn serialize_evidence(response: EvidenceHashResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"valuationEvidenceHash\":null,\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\"}}"
        )
    })
}

#[cfg(test)]
mod tests {
    use super::evaluate_json;
    use serde_json::Value;
    use sxb_application::{ValuationCandidateStatusV1, ValuationQualityV1};

    const FUNDAMENTAL_EVAL: &str = r#"{"operation":"EVALUATE","policy":null,"input":{"projection":{"company":{"companyId":"5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410f7f","aggregationKind":"FACTION_SECTOR_CONSORTIUM","factionId":"hegemony","normalizedSector":"manufacturing","independentMarketId":null,"generation":0,"displayNameKey":"sxb.company.equity.c582e87b11ef28961cda0c815","catalogOrigin":null},"projectionHash":"1ce8f7b7b3d036a53f56e8675d87cf6a66bac6c24115c2026d3f6473f97b08f6","instrument":{"instrumentId":"eq.5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410","kind":"STOCK","status":"ACTIVE","tickSizeRaw":100},"income":{"knownSumMinorUnits":3600000000,"sourceCount":1,"presentSourceCount":1},"upkeep":{"knownSumMinorUnits":1200000000,"sourceCount":1,"presentSourceCount":1},"disruption":{"knownSumMinorUnits":0,"sourceCount":1,"presentSourceCount":1}},"observations":[{"marketId":"market-a","marketInstanceId":"eqm-80b0f07d55fdc4f1b27d3ac0","marketFingerprintHash":"80b0f07d55fdc4f1b27d3ac02c62cd7aedec3ef98492eab5f18e6a2c22182444","ownerFactionId":"hegemony","ownership":"NPC","visibility":"VISIBLE","normalizedSector":"manufacturing","sectorClassified":true,"coveragePpm":1000000,"economicFlowProxy":3600000000,"assetProxy":3600000000,"readable":true,"activeEconomy":true,"marketGeneration":1,"replacementEvidence":false}],"lifecyclePolicy":{"schemaVersion":1,"canonicalEncodingVersion":1,"policyVersion":"equity-bootstrap-v1","companyListingMinCompleteScans":1,"companyListingMinEconomicFlowProxy":0,"companyListingMinAssetProxy":0,"companyListingMinSectorCoveragePpm":1000000,"independentMarketSplitEnabled":false,"independentMarketSplitMinMarketCount":2,"independentMarketSplitMinCoveragePpm":1000000,"independentMarketSplitMinEconomicFlowProxy":0,"independentMarketSplitMinAssetProxy":0,"tombstoneConsecutiveCompleteMissingScans":2,"ownershipResolutionStableScans":1,"rebirthConsecutiveCompleteScans":2,"partialHistoryMinValidScans":1,"matureHistoryMinValidScans":2,"staleAfterGameDays":365,"suspensionCoverageThresholdPpm":500000,"delistReviewCoverageThresholdPpm":200000,"delistReviewConsecutiveCompleteScans":2},"listingGameDay":12,"sharesOutstandingUnits":10000000,"totalAssetsMinorUnits":null,"totalLiabilitiesMinorUnits":null,"relativeContext":null}}"#;
    const FUNDAMENTAL_HASH: &str = r#"{"operation":"HASH_BOOTSTRAP_EVIDENCE","projectionHash":"1ce8f7b7b3d036a53f56e8675d87cf6a66bac6c24115c2026d3f6473f97b08f6","lifecycleStateHash":"535e691ac645669b00b89d01cff0f7ce424e428f3bc9bd5ab4912f0deb55509b","inputHash":"a072803ed892d391c7ae9db026b2184714c91a0ad22489f79c7ca641b3fd9db1","candidateStatus":"MARK_ONLY","candidateQuality":"MEDIUM","candidateHash":"92c37f019816b6c6076c8a590f2bb86320411d1a3594a340ea8548890d8255a9","referencePriceRaw":18287500,"marketCapCredits":18287513504,"bootstrapPolicyHash":"3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1","fundamentalPriceAvailable":true,"repricing":{"applied":false,"policyVersion":null,"deductionCredits":null,"flooredAtMinimum":false},"disruption":{"policyVersion":"industry-disruption-cashflow-v1","facilities":[{"facilityId":"market-a:heavy-industry","monthlyIncomeMinorUnits":3600000000,"effectiveRemainingDisruptedDaysMilli":0,"currentRemainingLostIncomeMinorUnits":0,"sixtyDayIncomeLossMinorUnits":7200000000,"oneHundredTwentyDayIncomeLossMinorUnits":14400000000,"permanentDamageMinorUnits":null,"restartCostMinorUnits":null,"reasons":["PERMANENT_DAMAGE_MISSING","RESTART_COST_MISSING"]}]}}"#;
    const REPRICING_EVAL: &str = r#"{"operation":"EVALUATE","policy":null,"input":{"projection":{"company":{"companyId":"5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410f7f","aggregationKind":"FACTION_SECTOR_CONSORTIUM","factionId":"hegemony","normalizedSector":"manufacturing","independentMarketId":null,"generation":0,"displayNameKey":"sxb.company.equity.c582e87b11ef28961cda0c815","catalogOrigin":null},"projectionHash":"2af3a1fda3bd5060e391bceb4838890bc3a15d56439f95d64bc73a8f5c271b24","instrument":{"instrumentId":"eq.5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410","kind":"STOCK","status":"ACTIVE","tickSizeRaw":100},"income":{"knownSumMinorUnits":3600000000,"sourceCount":1,"presentSourceCount":1},"upkeep":{"knownSumMinorUnits":1200000000,"sourceCount":1,"presentSourceCount":1},"disruption":{"knownSumMinorUnits":60000,"sourceCount":1,"presentSourceCount":1}},"observations":[{"marketId":"market-a","marketInstanceId":"eqm-0bc3e5b728f08e723e88fe40","marketFingerprintHash":"0bc3e5b728f08e723e88fe4002a8b76a82563a34dc6084c3a488df2125d77f96","ownerFactionId":"hegemony","ownership":"NPC","visibility":"VISIBLE","normalizedSector":"manufacturing","sectorClassified":true,"coveragePpm":1000000,"economicFlowProxy":3600000000,"assetProxy":3600000000,"readable":true,"activeEconomy":false,"marketGeneration":1,"replacementEvidence":false}],"lifecyclePolicy":{"schemaVersion":1,"canonicalEncodingVersion":1,"policyVersion":"equity-bootstrap-v1","companyListingMinCompleteScans":1,"companyListingMinEconomicFlowProxy":0,"companyListingMinAssetProxy":0,"companyListingMinSectorCoveragePpm":1000000,"independentMarketSplitEnabled":false,"independentMarketSplitMinMarketCount":2,"independentMarketSplitMinCoveragePpm":1000000,"independentMarketSplitMinEconomicFlowProxy":0,"independentMarketSplitMinAssetProxy":0,"tombstoneConsecutiveCompleteMissingScans":2,"ownershipResolutionStableScans":1,"rebirthConsecutiveCompleteScans":2,"partialHistoryMinValidScans":1,"matureHistoryMinValidScans":2,"staleAfterGameDays":365,"suspensionCoverageThresholdPpm":500000,"delistReviewCoverageThresholdPpm":200000,"delistReviewConsecutiveCompleteScans":2},"listingGameDay":12,"sharesOutstandingUnits":10000000,"totalAssetsMinorUnits":null,"totalLiabilitiesMinorUnits":null,"relativeContext":null}}"#;
    const REPRICING_HASH: &str = r#"{"operation":"HASH_BOOTSTRAP_EVIDENCE","projectionHash":"2af3a1fda3bd5060e391bceb4838890bc3a15d56439f95d64bc73a8f5c271b24","lifecycleStateHash":"524fc263f77db60f6fa288927ed2e3b20ba220123c65d384c7c4c18033d2d009","inputHash":"d304f7271c4a1920c9674bce610b546c8815a3fe671fcbc1a4ed43a9801fcb0f","candidateStatus":"MARK_ONLY","candidateQuality":"MEDIUM","candidateHash":"ba294b7128c1dc7ac3c42a365eac94217650d7d84ecbfb79c04525c6be6dd45a","referencePriceRaw":18136800,"marketCapCredits":18287513504,"bootstrapPolicyHash":"3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1","fundamentalPriceAvailable":true,"repricing":{"applied":true,"policyVersion":"industry-disruption-repricing-v1","deductionCredits":150720000,"flooredAtMinimum":false},"disruption":{"policyVersion":"industry-disruption-cashflow-v1","facilities":[{"facilityId":"market-a:heavy-industry","monthlyIncomeMinorUnits":3600000000,"effectiveRemainingDisruptedDaysMilli":60000,"currentRemainingLostIncomeMinorUnits":7200000000,"sixtyDayIncomeLossMinorUnits":7200000000,"oneHundredTwentyDayIncomeLossMinorUnits":14400000000,"permanentDamageMinorUnits":1000000000000,"restartCostMinorUnits":500000000000,"reasons":[]}]}}"#;
    const MISSING_EVAL: &str = r#"{"operation":"EVALUATE","policy":null,"input":{"projection":{"company":{"companyId":"5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410f7f","aggregationKind":"FACTION_SECTOR_CONSORTIUM","factionId":"hegemony","normalizedSector":"manufacturing","independentMarketId":null,"generation":0,"displayNameKey":"sxb.company.equity.c582e87b11ef28961cda0c815","catalogOrigin":null},"projectionHash":"072793b9eb4b24d463d12bd4de0418bd5b8a7b62738239e4333bdc333dc00733","instrument":{"instrumentId":"eq.5d392c257f43da8bb5e33ea758595de28fa3d3b93839e5e9a057364437410","kind":"STOCK","status":"ACTIVE","tickSizeRaw":100},"income":{"knownSumMinorUnits":0,"sourceCount":1,"presentSourceCount":0},"upkeep":{"knownSumMinorUnits":0,"sourceCount":1,"presentSourceCount":0},"disruption":{"knownSumMinorUnits":0,"sourceCount":1,"presentSourceCount":0}},"observations":[{"marketId":"market-a","marketInstanceId":"eqm-82dec9677abd12af8b029437","marketFingerprintHash":"82dec9677abd12af8b029437ed497103e35ac0240047c76eb7d2610921d19d6e","ownerFactionId":"hegemony","ownership":"NPC","visibility":"VISIBLE","normalizedSector":"manufacturing","sectorClassified":true,"coveragePpm":1000000,"economicFlowProxy":0,"assetProxy":0,"readable":true,"activeEconomy":true,"marketGeneration":1,"replacementEvidence":false}],"lifecyclePolicy":{"schemaVersion":1,"canonicalEncodingVersion":1,"policyVersion":"equity-bootstrap-v1","companyListingMinCompleteScans":1,"companyListingMinEconomicFlowProxy":0,"companyListingMinAssetProxy":0,"companyListingMinSectorCoveragePpm":1000000,"independentMarketSplitEnabled":false,"independentMarketSplitMinMarketCount":2,"independentMarketSplitMinCoveragePpm":1000000,"independentMarketSplitMinEconomicFlowProxy":0,"independentMarketSplitMinAssetProxy":0,"tombstoneConsecutiveCompleteMissingScans":2,"ownershipResolutionStableScans":1,"rebirthConsecutiveCompleteScans":2,"partialHistoryMinValidScans":1,"matureHistoryMinValidScans":2,"staleAfterGameDays":365,"suspensionCoverageThresholdPpm":500000,"delistReviewCoverageThresholdPpm":200000,"delistReviewConsecutiveCompleteScans":2},"listingGameDay":12,"sharesOutstandingUnits":10000000,"totalAssetsMinorUnits":null,"totalLiabilitiesMinorUnits":null,"relativeContext":null}}"#;
    const MISSING_HASH: &str = r#"{"operation":"HASH_BOOTSTRAP_EVIDENCE","projectionHash":"072793b9eb4b24d463d12bd4de0418bd5b8a7b62738239e4333bdc333dc00733","lifecycleStateHash":"c7c5cbe27f08e30be6df77dff67931199f66cd656773f1be2cd49ac221487089","inputHash":"ef91f735e3e0b6b5ba2831609c6f404268157968f060d308744747a10da72936","candidateStatus":"INSUFFICIENT_DATA","candidateQuality":"INSUFFICIENT","candidateHash":"b07f76e978a5cef25551b80b5a5482bb1e759a70730861baa9fbef5747535b32","referencePriceRaw":10000,"marketCapCredits":null,"bootstrapPolicyHash":"3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1","fundamentalPriceAvailable":false,"repricing":{"applied":false,"policyVersion":null,"deductionCredits":null,"flooredAtMinimum":false},"disruption":{"policyVersion":"industry-disruption-cashflow-v1","facilities":[{"facilityId":"market-a:heavy-industry","monthlyIncomeMinorUnits":null,"effectiveRemainingDisruptedDaysMilli":0,"currentRemainingLostIncomeMinorUnits":null,"sixtyDayIncomeLossMinorUnits":null,"oneHundredTwentyDayIncomeLossMinorUnits":null,"permanentDamageMinorUnits":null,"restartCostMinorUnits":null,"reasons":["INCOME_MISSING","PERMANENT_DAMAGE_MISSING","RESTART_COST_MISSING"]}]}}"#;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).unwrap_or(Value::Null)
    }

    #[test]
    fn matches_pre_deletion_lifecycle_input_and_candidate_vectors() {
        let fundamental = parse(&evaluate_json(FUNDAMENTAL_EVAL));
        assert_eq!(fundamental["status"], "EVALUATED");
        assert_eq!(
            fundamental["candidate"]["lifecycleStateHash"],
            "535e691ac645669b00b89d01cff0f7ce424e428f3bc9bd5ab4912f0deb55509b"
        );
        assert_eq!(
            fundamental["candidate"]["inputHash"],
            "a072803ed892d391c7ae9db026b2184714c91a0ad22489f79c7ca641b3fd9db1"
        );
        assert_eq!(
            fundamental["candidate"]["candidateHash"],
            "92c37f019816b6c6076c8a590f2bb86320411d1a3594a340ea8548890d8255a9"
        );
        assert_eq!(fundamental["candidate"]["status"], "MARK_ONLY");
        assert_eq!(fundamental["candidate"]["quality"], "MEDIUM");

        let repricing = parse(&evaluate_json(REPRICING_EVAL));
        assert_eq!(
            repricing["candidate"]["lifecycleStateHash"],
            "524fc263f77db60f6fa288927ed2e3b20ba220123c65d384c7c4c18033d2d009"
        );
        assert_eq!(
            repricing["candidate"]["inputHash"],
            "d304f7271c4a1920c9674bce610b546c8815a3fe671fcbc1a4ed43a9801fcb0f"
        );
        assert_eq!(
            repricing["candidate"]["candidateHash"],
            "ba294b7128c1dc7ac3c42a365eac94217650d7d84ecbfb79c04525c6be6dd45a"
        );

        let missing = parse(&evaluate_json(MISSING_EVAL));
        assert_eq!(
            missing["candidate"]["lifecycleStateHash"],
            "c7c5cbe27f08e30be6df77dff67931199f66cd656773f1be2cd49ac221487089"
        );
        assert_eq!(
            missing["candidate"]["inputHash"],
            "ef91f735e3e0b6b5ba2831609c6f404268157968f060d308744747a10da72936"
        );
        assert_eq!(
            missing["candidate"]["candidateHash"],
            "b07f76e978a5cef25551b80b5a5482bb1e759a70730861baa9fbef5747535b32"
        );
        assert!(missing["candidate"]["markPriceRaw"].is_null());
        assert!(missing["candidate"]["fairValueRange"].is_null());
        assert_eq!(
            missing["candidate"]["components"].as_array().map(Vec::len),
            Some(0)
        );
    }

    #[test]
    fn preserves_legacy_v1_bootstrap_evidence_hashes() {
        let fundamental = parse(&evaluate_json(FUNDAMENTAL_HASH));
        assert_eq!(fundamental["status"], "HASHED");
        assert_eq!(
            fundamental["valuationEvidenceHash"],
            "06c5b6818187d0c997c763d4a7d222c740a3351a39befe1f239d1ffb7800b0eb"
        );

        let repricing = parse(&evaluate_json(REPRICING_HASH));
        assert_eq!(
            repricing["valuationEvidenceHash"],
            "bf362e2f3b3eb3694bd65825c8a031b32f7d781327580f29283de8cc31a36c4f"
        );

        let missing = parse(&evaluate_json(MISSING_HASH));
        assert_eq!(
            missing["valuationEvidenceHash"],
            "cb76683d1159c7c47a364b51815968f0a7e400607232cb815ca7c7fa020b734f"
        );
    }

    #[test]
    fn rejects_unknown_fields_and_invalid_requests() {
        let unknown = parse(&evaluate_json(
            r#"{"operation":"EVALUATE","policy":null,"input":{"projection":{},"observations":[],"lifecyclePolicy":{}},"extra":true}"#,
        ));
        assert_eq!(unknown["status"], "INVALID_INPUT");
        assert_eq!(unknown["diagnosticCode"], "SXB-EQUITY-VALUATION-REQUEST");
        assert!(unknown["candidate"].is_null());

        let invalid_hash = parse(&evaluate_json(
            r#"{"operation":"HASH_BOOTSTRAP_EVIDENCE","projectionHash":"bad","lifecycleStateHash":"bad","inputHash":"bad","candidateStatus":"MARK_ONLY","candidateQuality":"MEDIUM","candidateHash":"bad","referencePriceRaw":1,"marketCapCredits":null,"bootstrapPolicyHash":"bad","fundamentalPriceAvailable":false,"repricing":{"applied":false,"policyVersion":null,"deductionCredits":null,"flooredAtMinimum":false},"disruption":null}"#,
        ));
        assert_eq!(invalid_hash["diagnosticCode"], "SXB-EQUITY-VALUATION-INPUT");
        assert!(invalid_hash["valuationEvidenceHash"].is_null());
    }

    #[test]
    fn candidate_enums_remain_stable_strings() {
        assert_eq!(
            ValuationCandidateStatusV1::MarkOnly.persisted_name(),
            "MARK_ONLY"
        );
        assert_eq!(ValuationQualityV1::Medium.persisted_name(), "MEDIUM");
    }
}
