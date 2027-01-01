//! 公司、经济、股权与持久化域的无状态 ABI155 契约收口投影。
//!
//! 职责：把生成 protocol 的强类型契约候选映射到既有 Rust 公司/经济 owner，返回已校验、
//! 已规范化、已排序并带规范哈希的不可变 DTO；Java 只保留 DTO 字段与协议映射。
//! 边界：不读取 live handle、游戏 API、UI、文件或存档状态，所有业务规则来自
//! `sxb-corporate`、`sxb-application` 与 `sxb-types`。

use serde::de::DeserializeOwned;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sxb_application::{
    canonicalize_economy_aggregation_key_v1, canonicalize_economy_classification_batch_v1,
    canonicalize_economy_commodity_observation_v1, canonicalize_economy_company_projection_policy,
    canonicalize_economy_industry_observation_v1, canonicalize_economy_sector_classification_v1,
    canonicalize_economy_sector_definition_v1, canonicalize_economy_source_mod_ids_v1,
    company_catalog_continuation_enabled, company_catalog_market_set,
    default_economy_company_projection_policy_fact_v1, generate_company_runtime_catalog_v1,
    operating_npc_industry_v1, resolve_company_category_v1, CompanyRuntimeNamingRequestV1,
    EconomyAggregationKindV1, EconomyClassificationStatusV1,
    EconomyCommodityObservationProjectionV1, EconomyCompanyProjectionOperationalEvidenceFactV1,
    EconomyCompanyProjectionPolicyFactV1, EconomyIndustryKindV1,
    EconomyIndustryObservationProjectionV1, EconomySectorClassificationBatchProjectionV1,
    EconomySectorClassificationResultProjectionV1, EconomySectorDefinitionV1, EconomySectorRoleV1,
    FactionCompanyPolicyEntryV1, FactionCompanyPolicyV1, FactionIndustryEvidenceV1,
    FactionNamingObservationV1,
};
use sxb_corporate::{
    derive_company_portable_id_v1, CompanyAggregationKindV1, CompanyCatalogEntryV1,
    CompanyCatalogOriginV1, CompanyCatalogV1, CompanyIdentityV1, CompanyLifecycleBatchRecordV1,
    CompanyLifecycleBlockerV1, CompanyLifecycleEventV1, CompanyLifecyclePolicyV1,
    CompanyLifecycleReasonCodeV1, CompanyLifecycleSnapshotV1, CompanyLifecycleStateV1,
    CompanyMarketObservationV1, CompanyMarketOwnership, CompanyMarketVisibility,
    CompanyObservationBatchV1, CompanyScanStatus, HistoryMaturity,
    IndustryDisruptionFacilityEvidenceV1, IndustryDisruptionLedgerSnapshotV1, InstrumentLifecycle,
    MarketExistence, ObservationQuality, OwnershipReview,
};
use sxb_types::{GenerationId, RatePpm};

const SCHEMA_VERSION: u32 = 1;
const DIAGNOSTIC_SCHEMA: &str = "SXB-COMPANY-ECONOMY-EQUITY-CLOSURE-SCHEMA";
const DIAGNOSTIC_KIND: &str = "SXB-COMPANY-ECONOMY-EQUITY-CLOSURE-KIND";
const DIAGNOSTIC_INPUT: &str = "SXB-COMPANY-ECONOMY-EQUITY-CLOSURE-INPUT";

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct Request {
    schema_version: u32,
    kind: String,
    generation_id: Option<ContractGenerationIdRequest>,
    company_category: Option<ContractCompanyCategoryRequest>,
    company_portable_id: Option<ContractCompanyPortableIdRequest>,
    company_identity: Option<ContractCompanyIdentityRequest>,
    company_catalog: Option<ContractCompanyCatalogRequest>,
    company_catalog_mode: Option<ContractCompanyCatalogModeRequest>,
    company_market_observation: Option<ContractCompanyMarketObservation>,
    company_observation_batch: Option<ContractCompanyObservationBatchRequest>,
    company_lifecycle_policy: Option<ContractCompanyLifecyclePolicy>,
    company_lifecycle_state: Option<ContractCompanyLifecycleState>,
    company_lifecycle_event: Option<ContractCompanyLifecycleEvent>,
    company_lifecycle_batch_record: Option<ContractCompanyLifecycleBatchRecordRequest>,
    company_lifecycle_snapshot: Option<ContractCompanyLifecycleSnapshotRequest>,
    economy_aggregation_key: Option<ContractEconomyAggregationKeyRequest>,
    economy_commodity_observation: Option<ContractEconomyCommodityObservation>,
    economy_industry_observation: Option<ContractEconomyIndustryObservation>,
    economy_operational_evidence: Option<ContractEconomyOperationalEvidence>,
    economy_sector_definition: Option<ContractEconomySectorDefinition>,
    economy_sector_classification: Option<ContractEconomySectorClassification>,
    economy_classification_batch: Option<ContractEconomyClassificationBatch>,
    economy_source_mod_ids: Option<ContractEconomySourceModIdsRequest>,
    industry_disruption_ledger: Option<ContractIndustryDisruptionLedgerRequest>,
    economy_company_projection_policy: Option<ContractEconomyCompanyProjectionPolicyRequest>,
    company_catalog_generation: Option<ContractCompanyCatalogGenerationRequest>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractGenerationIdRequest {
    operation: String,
    #[serde(default)]
    value: String,
    #[serde(default)]
    numeric_value: i64,
    #[serde(default)]
    other_value: String,
}

#[derive(Clone, Debug, Default, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
struct ContractGenerationIdResult {
    value: String,
    numeric_value: i64,
    comparison: i32,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyCategoryRequest {
    sector_id: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyPortableIdRequest {
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    profile_id: String,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyCatalogOrigin {
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    profile_id: String,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyIdentity {
    #[serde(default)]
    company_id: String,
    aggregation_kind: String,
    faction_id: String,
    normalized_sector: String,
    independent_market_id: Option<String>,
    generation: i64,
    #[serde(default)]
    next_generation: i64,
    display_name_key: String,
    catalog_origin: Option<ContractCompanyCatalogOrigin>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyIdentityRequest {
    operation: String,
    identity: ContractCompanyIdentity,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct ContractCompanyCatalogEntry {
    pub(crate) company_id: String,
    pub(crate) profile_id: String,
    pub(crate) source_mod_id: String,
    pub(crate) faction_id: String,
    pub(crate) category_id: String,
    pub(crate) chinese_name: String,
    pub(crate) english_name: String,
    pub(crate) ticker: String,
    pub(crate) catalog_source: String,
    pub(crate) runtime_state: String,
    pub(crate) display_name_override: Option<String>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyCatalogRequest {
    entries: Vec<ContractCompanyCatalogEntry>,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyCatalogState {
    aggregation_kind: String,
    #[serde(default)]
    independent_market_present: bool,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyCatalogModeRequest {
    operation: String,
    #[serde(default)]
    states: Vec<ContractCompanyCatalogState>,
    #[serde(default)]
    instrument_ids: Vec<String>,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyMarketObservation {
    market_id: String,
    market_instance_id: String,
    market_fingerprint_hash: String,
    owner_faction_id: Option<String>,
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
    #[serde(default)]
    eligible_for_default_npc_aggregation: bool,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyObservationBatchCandidate {
    scan_id: String,
    idempotency_key: String,
    capture_sequence: i64,
    game_day: i64,
    scan_status: String,
    adapter_enabled: bool,
    baseline_ready: bool,
    environment_generation: i64,
    source_observation_hash: String,
    observations: Vec<ContractCompanyMarketObservation>,
    deletion_evidence_market_ids: Vec<String>,
    #[serde(default)]
    preserve_input_order_for_hash: bool,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
struct ContractCompanyObservationBatchResult {
    scan_id: String,
    idempotency_key: String,
    capture_sequence: i64,
    game_day: i64,
    scan_status: String,
    adapter_enabled: bool,
    baseline_ready: bool,
    environment_generation: i64,
    source_observation_hash: String,
    observations: Vec<ContractCompanyMarketObservation>,
    source_observations: Vec<ContractCompanyMarketObservation>,
    deletion_evidence_market_ids: Vec<String>,
    batch_hash: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyObservationBatchRequest {
    operation: String,
    batch: Option<ContractCompanyObservationBatchCandidate>,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyLifecyclePolicy {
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
    #[serde(default)]
    policy_hash: String,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyLifecycleState {
    identity: ContractCompanyIdentity,
    market_existence: String,
    observation_quality: String,
    history_maturity: String,
    ownership_review: String,
    instrument_lifecycle: String,
    listed: bool,
    lifecycle_version: i64,
    valid_observation_windows: i64,
    consecutive_complete_present_scans: i64,
    consecutive_complete_missing_scans: i64,
    consecutive_rebirth_scans: i64,
    consecutive_ownership_stable_scans: i64,
    consecutive_below_delist_scans: i64,
    last_valid_observation_game_day: i64,
    last_source_observation_hash: Option<String>,
    market_fingerprint_set_hash: String,
    ownership_evidence_hash: String,
    coverage_ppm: i64,
    economic_flow_proxy: i64,
    asset_proxy: i64,
    #[serde(default)]
    mobile_economic_flow_proxy: i64,
    #[serde(default)]
    mobile_asset_proxy: i64,
    covered_market_ids: Vec<String>,
    market_observations: Vec<ContractCompanyMarketObservation>,
    missing_market_ids: Vec<String>,
    blockers: Vec<String>,
    policy_hash: String,
    #[serde(default)]
    state_hash: String,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyLifecycleEvent {
    event_id: String,
    idempotency_key: String,
    company_id: String,
    before_state: Option<ContractCompanyLifecycleState>,
    after_state: ContractCompanyLifecycleState,
    game_day: i64,
    source_observation_hash: String,
    reason_code: String,
    policy_hash: String,
    #[serde(default)]
    event_hash: String,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyLifecycleBatchRecordInput {
    batch: ContractCompanyObservationBatchCandidate,
    policy_hash: String,
    events: Vec<ContractCompanyLifecycleEvent>,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
struct ContractCompanyLifecycleBatchRecordResult {
    batch: ContractCompanyObservationBatchResult,
    policy_hash: String,
    events: Vec<ContractCompanyLifecycleEvent>,
    record_hash: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyLifecycleBatchRecordRequest {
    record: ContractCompanyLifecycleBatchRecordInput,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyLifecycleSnapshotInput {
    states: Vec<ContractCompanyLifecycleState>,
    events: Vec<ContractCompanyLifecycleEvent>,
    batches: Vec<ContractCompanyLifecycleBatchRecordInput>,
    environment_generation: i64,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
struct ContractCompanyLifecycleSnapshotResult {
    states: Vec<ContractCompanyLifecycleState>,
    events: Vec<ContractCompanyLifecycleEvent>,
    batches: Vec<ContractCompanyLifecycleBatchRecordResult>,
    environment_generation: i64,
    state_hash: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyLifecycleSnapshotRequest {
    snapshot: Option<ContractCompanyLifecycleSnapshotInput>,
    empty: bool,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractEconomyAggregationKey {
    kind: String,
    faction_id: String,
    #[serde(default)]
    normalized_faction_id: String,
    aggregation_identity: String,
    #[serde(default)]
    key_hash: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractEconomyAggregationKeyRequest {
    operation: String,
    key: ContractEconomyAggregationKey,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractEconomyCommodityObservation {
    commodity_id: String,
    #[serde(default)]
    normalized_commodity_id: String,
    display_name: Option<String>,
    source_quantity: Option<i64>,
    #[serde(default)]
    tags: Vec<String>,
    #[serde(default)]
    categories: Vec<String>,
    #[serde(default)]
    observation_hash: String,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractEconomyOperationalEvidence {
    player_owned: bool,
    functional: bool,
    disrupted: bool,
    building: bool,
    upgrading: bool,
    #[serde(default)]
    operating_npc_industry: bool,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractEconomyIndustryObservation {
    market_id: String,
    faction_id: String,
    #[serde(default)]
    normalized_faction_id: String,
    industry_id: String,
    #[serde(default)]
    normalized_industry_id: String,
    industry_name: Option<String>,
    source_quantity: Option<i64>,
    kind: String,
    operational_evidence: ContractEconomyOperationalEvidence,
    income_minor_units: Option<i64>,
    upkeep_minor_units: Option<i64>,
    disrupted_days_milli: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    #[serde(default)]
    tags: Vec<String>,
    #[serde(default)]
    categories: Vec<String>,
    #[serde(default)]
    commodities: Vec<ContractEconomyCommodityObservation>,
    #[serde(default)]
    observation_hash: String,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractEconomySectorDefinition {
    sector_id: String,
    role: String,
    #[serde(default)]
    definition_hash: String,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractEconomySectorClassification {
    observation: ContractEconomyIndustryObservation,
    status: String,
    sector: Option<ContractEconomySectorDefinition>,
    selected_rule_key: Option<String>,
    #[serde(default)]
    candidate_rule_keys: Vec<String>,
    aggregation_key: ContractEconomyAggregationKey,
    #[serde(default)]
    classification_hash: String,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractEconomyClassificationBatch {
    #[serde(default)]
    results: Vec<ContractEconomySectorClassification>,
    #[serde(default)]
    observation_set_hash: String,
    #[serde(default)]
    classification_hash: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractEconomySourceModIdsRequest {
    source_mod_ids: Vec<String>,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractIndustryDisruptionFacility {
    facility_id: String,
    monthly_income_minor_units: Option<i64>,
    remaining_disrupted_days_milli: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    functional: bool,
    disrupted: bool,
}

#[derive(Clone, Debug, Default, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractIndustryDisruptionLedgerInput {
    last_game_day: i64,
    #[serde(default)]
    facilities: Vec<ContractIndustryDisruptionFacility>,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
struct ContractIndustryDisruptionLedgerResult {
    last_game_day: i64,
    observation_hash: String,
    facilities: Vec<ContractIndustryDisruptionFacility>,
    state_hash: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractIndustryDisruptionLedgerRequest {
    operation: String,
    ledger: Option<ContractIndustryDisruptionLedgerInput>,
}

#[derive(Clone, Debug, Default, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractEconomyCompanyProjectionPolicy {
    #[serde(default)]
    policy_version: String,
    #[serde(default)]
    eligible_roles: Vec<String>,
    #[serde(default)]
    eligible_kinds: Vec<String>,
    #[serde(default)]
    allow_player_owned: bool,
    #[serde(default)]
    allow_non_functional: bool,
    #[serde(default)]
    allow_building: bool,
    #[serde(default)]
    allow_upgrading: bool,
    #[serde(default)]
    policy_hash: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractEconomyCompanyProjectionPolicyRequest {
    #[serde(default)]
    use_default: bool,
    policy: Option<ContractEconomyCompanyProjectionPolicy>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractFactionCompanyPolicyEntry {
    source_mod_id: String,
    faction_id: String,
    policy: String,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractFactionIndustryEvidence {
    kind: String,
    role: String,
    #[serde(default)]
    sector_id: String,
    player_owned: bool,
    functional: bool,
    building: bool,
    upgrading: bool,
    #[serde(default)]
    tags: Vec<String>,
    #[serde(default)]
    commodity_tags: Vec<String>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractFactionNamingObservation {
    source_mod_id: String,
    faction_id: String,
    display_name: String,
    description: String,
    has_show_in_intel_tab: bool,
    show_in_intel_tab: bool,
    #[serde(default)]
    industries: Vec<ContractFactionIndustryEvidence>,
}

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ContractCompanyCatalogGenerationRequest {
    #[serde(default)]
    existing_entries: Vec<ContractCompanyCatalogEntry>,
    #[serde(default)]
    manual_entries: Vec<ContractCompanyCatalogEntry>,
    #[serde(default)]
    policies: Vec<ContractFactionCompanyPolicyEntry>,
    #[serde(default)]
    factions: Vec<ContractFactionNamingObservation>,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ContractFactionNamingDiagnostic {
    source_mod_id: String,
    faction_id: String,
    outcome: String,
    reason_code: String,
    matched_tags: Vec<String>,
    neutral_fallback: bool,
    generated_category_ids: Vec<String>,
    missing_category_ids: Vec<String>,
}

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ContractCompanyCatalogGenerationResult {
    policy_version: String,
    catalog_entries: Vec<ContractCompanyCatalogEntry>,
    diagnostics: Vec<ContractFactionNamingDiagnostic>,
    generated_count: u32,
    manual_added_count: u32,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct Response {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    generation_id: Option<ContractGenerationIdResult>,
    company_category_id: Option<String>,
    portable_company_id: Option<String>,
    company_identity: Option<ContractCompanyIdentity>,
    catalog_entries: Option<Vec<ContractCompanyCatalogEntry>>,
    boolean_result: Option<bool>,
    market_observation: Option<ContractCompanyMarketObservation>,
    observation_batch: Option<ContractCompanyObservationBatchResult>,
    lifecycle_policy: Option<ContractCompanyLifecyclePolicy>,
    lifecycle_state: Option<ContractCompanyLifecycleState>,
    lifecycle_event: Option<ContractCompanyLifecycleEvent>,
    lifecycle_batch_record: Option<ContractCompanyLifecycleBatchRecordResult>,
    lifecycle_snapshot: Option<ContractCompanyLifecycleSnapshotResult>,
    aggregation_key: Option<ContractEconomyAggregationKey>,
    commodity_observation: Option<ContractEconomyCommodityObservation>,
    industry_observation: Option<ContractEconomyIndustryObservation>,
    operational_evidence: Option<ContractEconomyOperationalEvidence>,
    sector_definition: Option<ContractEconomySectorDefinition>,
    sector_classification: Option<ContractEconomySectorClassification>,
    classification_batch: Option<ContractEconomyClassificationBatch>,
    source_mod_ids: Option<Vec<String>>,
    disruption_ledger: Option<ContractIndustryDisruptionLedgerResult>,
    projection_policy: Option<ContractEconomyCompanyProjectionPolicy>,
    company_catalog_generation: Option<ContractCompanyCatalogGenerationResult>,
}

impl Response {
    fn projected() -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            ..Self::default()
        }
    }

    fn invalid(code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(code),
            ..Self::default()
        }
    }
}

pub(crate) fn project_typed(request: Request) -> Response {
    if request.schema_version != SCHEMA_VERSION {
        return Response::invalid(DIAGNOSTIC_SCHEMA);
    }
    match evaluate(request) {
        Ok(response) => response,
        Err(code) => Response::invalid(code),
    }
}

fn evaluate(request: Request) -> Result<Response, &'static str> {
    match request.kind.as_str() {
        "GENERATION_ID" => evaluate_generation_id(request.generation_id.ok_or(DIAGNOSTIC_INPUT)?),
        "COMPANY_CATEGORY" => {
            evaluate_company_category(request.company_category.ok_or(DIAGNOSTIC_INPUT)?)
        }
        "COMPANY_PORTABLE_ID" => {
            evaluate_company_portable_id(request.company_portable_id.ok_or(DIAGNOSTIC_INPUT)?)
        }
        "COMPANY_IDENTITY" => {
            evaluate_company_identity(request.company_identity.ok_or(DIAGNOSTIC_INPUT)?)
        }
        "COMPANY_CATALOG" => {
            evaluate_company_catalog(request.company_catalog.ok_or(DIAGNOSTIC_INPUT)?)
        }
        "COMPANY_CATALOG_IDENTITY_MODE" => {
            evaluate_company_catalog_mode(request.company_catalog_mode.ok_or(DIAGNOSTIC_INPUT)?)
        }
        "COMPANY_MARKET_OBSERVATION" => evaluate_company_market_observation(
            request.company_market_observation.ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "COMPANY_OBSERVATION_BATCH" => evaluate_company_observation_batch(
            request.company_observation_batch.ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "COMPANY_LIFECYCLE_POLICY" => evaluate_company_lifecycle_policy(
            request.company_lifecycle_policy.ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "COMPANY_LIFECYCLE_STATE" => evaluate_company_lifecycle_state(
            request.company_lifecycle_state.ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "COMPANY_LIFECYCLE_EVENT" => evaluate_company_lifecycle_event(
            request.company_lifecycle_event.ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "COMPANY_LIFECYCLE_BATCH_RECORD" => evaluate_company_lifecycle_batch_record(
            request
                .company_lifecycle_batch_record
                .ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "COMPANY_LIFECYCLE_SNAPSHOT" => evaluate_company_lifecycle_snapshot(
            request.company_lifecycle_snapshot.ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "ECONOMY_AGGREGATION_KEY" => evaluate_economy_aggregation_key(
            request.economy_aggregation_key.ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "ECONOMY_COMMODITY_OBSERVATION" => evaluate_economy_commodity_observation(
            request
                .economy_commodity_observation
                .ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "ECONOMY_INDUSTRY_OBSERVATION" => evaluate_economy_industry_observation(
            request
                .economy_industry_observation
                .ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "ECONOMY_OPERATIONAL_EVIDENCE" => evaluate_economy_operational_evidence(
            request
                .economy_operational_evidence
                .ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "ECONOMY_SECTOR_DEFINITION" => evaluate_economy_sector_definition(
            request.economy_sector_definition.ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "ECONOMY_SECTOR_CLASSIFICATION" => evaluate_economy_sector_classification(
            request
                .economy_sector_classification
                .ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "ECONOMY_CLASSIFICATION_BATCH" => evaluate_economy_classification_batch(
            request
                .economy_classification_batch
                .ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "ECONOMY_SOURCE_MOD_IDS" => {
            evaluate_economy_source_mod_ids(request.economy_source_mod_ids.ok_or(DIAGNOSTIC_INPUT)?)
        }
        "INDUSTRY_DISRUPTION_LEDGER" => evaluate_industry_disruption_ledger(
            request.industry_disruption_ledger.ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "ECONOMY_COMPANY_PROJECTION_POLICY" => evaluate_economy_company_projection_policy(
            request
                .economy_company_projection_policy
                .ok_or(DIAGNOSTIC_INPUT)?,
        ),
        "COMPANY_CATALOG_GENERATION" => evaluate_company_catalog_generation(
            request.company_catalog_generation.ok_or(DIAGNOSTIC_INPUT)?,
        ),
        _ => Err(DIAGNOSTIC_KIND),
    }
}

fn evaluate_generation_id(request: ContractGenerationIdRequest) -> Result<Response, &'static str> {
    let result = match request.operation.as_str() {
        "PARSE" => {
            let value = GenerationId::parse(&request.value).map_err(|_| DIAGNOSTIC_INPUT)?;
            ContractGenerationIdResult {
                value: value.to_string(),
                numeric_value: i64::try_from(value.numeric_value())
                    .map_err(|_| DIAGNOSTIC_INPUT)?,
                comparison: 0,
            }
        }
        "FORMAT" => {
            let numeric = u64::try_from(request.numeric_value).map_err(|_| DIAGNOSTIC_INPUT)?;
            let value = GenerationId::from_numeric(numeric).map_err(|_| DIAGNOSTIC_INPUT)?;
            ContractGenerationIdResult {
                value: value.to_string(),
                numeric_value: request.numeric_value,
                comparison: 0,
            }
        }
        "NEXT" => {
            let value = GenerationId::parse(&request.value).map_err(|_| DIAGNOSTIC_INPUT)?;
            let next = value.next().map_err(|_| DIAGNOSTIC_INPUT)?;
            ContractGenerationIdResult {
                value: next.to_string(),
                numeric_value: i64::try_from(next.numeric_value()).map_err(|_| DIAGNOSTIC_INPUT)?,
                comparison: 0,
            }
        }
        "COMPARE" => {
            let left = GenerationId::parse(&request.value).map_err(|_| DIAGNOSTIC_INPUT)?;
            let right = GenerationId::parse(&request.other_value).map_err(|_| DIAGNOSTIC_INPUT)?;
            let comparison = match left.cmp(&right) {
                std::cmp::Ordering::Less => -1,
                std::cmp::Ordering::Equal => 0,
                std::cmp::Ordering::Greater => 1,
            };
            ContractGenerationIdResult {
                value: request.value,
                numeric_value: i64::try_from(left.numeric_value()).map_err(|_| DIAGNOSTIC_INPUT)?,
                comparison,
            }
        }
        _ => return Err(DIAGNOSTIC_INPUT),
    };
    let mut response = Response::projected();
    response.generation_id = Some(result);
    Ok(response)
}

fn evaluate_company_category(
    request: ContractCompanyCategoryRequest,
) -> Result<Response, &'static str> {
    let mut response = Response::projected();
    response.company_category_id =
        Some(resolve_company_category_v1(&request.sector_id).map_err(|_| DIAGNOSTIC_INPUT)?);
    Ok(response)
}

fn evaluate_company_portable_id(
    request: ContractCompanyPortableIdRequest,
) -> Result<Response, &'static str> {
    let company_id = derive_company_portable_id_v1(
        request.source_mod_id,
        request.faction_id,
        request.category_id,
        request.profile_id,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    let mut response = Response::projected();
    response.portable_company_id = Some(company_id);
    Ok(response)
}

fn evaluate_company_identity(
    request: ContractCompanyIdentityRequest,
) -> Result<Response, &'static str> {
    let identity = build_company_identity(&request.identity, Some(request.operation.as_str()))?;
    let mut response = Response::projected();
    response.company_identity = Some(company_identity_value(&identity));
    Ok(response)
}

fn evaluate_company_catalog(
    request: ContractCompanyCatalogRequest,
) -> Result<Response, &'static str> {
    let entries = request
        .entries
        .into_iter()
        .map(build_company_catalog_entry)
        .collect::<Result<Vec<_>, _>>()?;
    let catalog = CompanyCatalogV1::of(entries).map_err(|_| DIAGNOSTIC_INPUT)?;
    let mut response = Response::projected();
    response.catalog_entries = Some(
        catalog
            .entries()
            .iter()
            .map(company_catalog_entry_value)
            .collect(),
    );
    Ok(response)
}

fn evaluate_company_catalog_generation(
    request: ContractCompanyCatalogGenerationRequest,
) -> Result<Response, &'static str> {
    let mut existing_entries = Vec::with_capacity(request.existing_entries.len());
    for entry in request.existing_entries {
        existing_entries.push(build_company_catalog_entry(entry)?);
    }
    let mut manual_entries = Vec::with_capacity(request.manual_entries.len());
    for entry in request.manual_entries {
        manual_entries.push(build_company_catalog_entry(entry)?);
    }
    let mut policies = Vec::with_capacity(request.policies.len());
    for policy in request.policies {
        let value = FactionCompanyPolicyV1::parse(&policy.policy).ok_or(DIAGNOSTIC_INPUT)?;
        policies.push(FactionCompanyPolicyEntryV1 {
            source_mod_id: policy.source_mod_id,
            faction_id: policy.faction_id,
            policy: value,
        });
    }
    let mut factions = Vec::with_capacity(request.factions.len());
    for faction in request.factions {
        let mut industries = Vec::with_capacity(faction.industries.len());
        for industry in faction.industries {
            industries.push(FactionIndustryEvidenceV1 {
                kind: parse_industry_kind(&industry.kind)?,
                role: parse_economy_role(&industry.role)?,
                sector_id: industry.sector_id,
                player_owned: industry.player_owned,
                functional: industry.functional,
                building: industry.building,
                upgrading: industry.upgrading,
                tags: industry.tags,
                commodity_tags: industry.commodity_tags,
            });
        }
        factions.push(FactionNamingObservationV1 {
            source_mod_id: faction.source_mod_id,
            faction_id: faction.faction_id,
            display_name: faction.display_name,
            description: faction.description,
            show_in_intel_tab: faction
                .has_show_in_intel_tab
                .then_some(faction.show_in_intel_tab),
            industries,
        });
    }
    let result = generate_company_runtime_catalog_v1(CompanyRuntimeNamingRequestV1 {
        existing_entries,
        manual_entries,
        policies,
        factions,
    })
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    let mut response = Response::projected();
    response.company_catalog_generation = Some(ContractCompanyCatalogGenerationResult {
        policy_version: result.policy_version,
        catalog_entries: result
            .catalog
            .entries()
            .iter()
            .map(company_catalog_entry_value)
            .collect(),
        diagnostics: result
            .diagnostics
            .into_iter()
            .map(|diagnostic| ContractFactionNamingDiagnostic {
                source_mod_id: diagnostic.source_mod_id,
                faction_id: diagnostic.faction_id,
                outcome: diagnostic.outcome,
                reason_code: diagnostic.reason_code,
                matched_tags: diagnostic.matched_tags,
                neutral_fallback: diagnostic.neutral_fallback,
                generated_category_ids: diagnostic.generated_category_ids,
                missing_category_ids: diagnostic.missing_category_ids,
            })
            .collect(),
        generated_count: result.generated_count,
        manual_added_count: result.manual_added_count,
    });
    Ok(response)
}

fn evaluate_company_catalog_mode(
    request: ContractCompanyCatalogModeRequest,
) -> Result<Response, &'static str> {
    let value = match request.operation.as_str() {
        "CONTINUATION_ENABLED" => {
            let states = request
                .states
                .iter()
                .map(|state| {
                    Ok((
                        parse_enum::<CompanyAggregationKindV1>(&state.aggregation_kind)?,
                        state.independent_market_present,
                    ))
                })
                .collect::<Result<Vec<_>, &'static str>>()?;
            company_catalog_continuation_enabled(&states)
        }
        "MARKET_SET" => {
            company_catalog_market_set(&request.instrument_ids).map_err(|_| DIAGNOSTIC_INPUT)?
        }
        _ => return Err(DIAGNOSTIC_INPUT),
    };
    let mut response = Response::projected();
    response.boolean_result = Some(value);
    Ok(response)
}

fn evaluate_company_market_observation(
    request: ContractCompanyMarketObservation,
) -> Result<Response, &'static str> {
    let observation = build_company_market_observation(&request)?;
    let mut response = Response::projected();
    response.market_observation = Some(company_market_observation_value(&observation));
    Ok(response)
}

fn evaluate_company_observation_batch(
    request: ContractCompanyObservationBatchRequest,
) -> Result<Response, &'static str> {
    let batch = build_company_observation_batch(
        &request.batch.ok_or(DIAGNOSTIC_INPUT)?,
        request.operation == "RESTORE",
    )?;
    let mut response = Response::projected();
    response.observation_batch = Some(company_observation_batch_result(&batch));
    Ok(response)
}

fn evaluate_company_lifecycle_policy(
    request: ContractCompanyLifecyclePolicy,
) -> Result<Response, &'static str> {
    let policy = build_company_lifecycle_policy(&request)?;
    let mut response = Response::projected();
    response.lifecycle_policy = Some(company_lifecycle_policy_value(&policy));
    Ok(response)
}

fn evaluate_company_lifecycle_state(
    request: ContractCompanyLifecycleState,
) -> Result<Response, &'static str> {
    let state = build_company_lifecycle_state(&request)?;
    let mut response = Response::projected();
    response.lifecycle_state = Some(company_lifecycle_state_value(&state)?);
    Ok(response)
}

fn evaluate_company_lifecycle_event(
    request: ContractCompanyLifecycleEvent,
) -> Result<Response, &'static str> {
    let event = build_company_lifecycle_event(&request)?;
    let mut response = Response::projected();
    response.lifecycle_event = Some(company_lifecycle_event_value(&event)?);
    Ok(response)
}

fn evaluate_company_lifecycle_batch_record(
    request: ContractCompanyLifecycleBatchRecordRequest,
) -> Result<Response, &'static str> {
    let record = build_company_lifecycle_batch_record(&request.record)?;
    let mut response = Response::projected();
    response.lifecycle_batch_record = Some(company_lifecycle_batch_record_result(&record)?);
    Ok(response)
}

fn evaluate_company_lifecycle_snapshot(
    request: ContractCompanyLifecycleSnapshotRequest,
) -> Result<Response, &'static str> {
    let snapshot = if request.empty {
        CompanyLifecycleSnapshotV1::empty().map_err(|_| DIAGNOSTIC_INPUT)?
    } else {
        let input = request.snapshot.ok_or(DIAGNOSTIC_INPUT)?;
        let states = input
            .states
            .iter()
            .map(build_company_lifecycle_state)
            .collect::<Result<Vec<_>, _>>()?;
        let events = input
            .events
            .iter()
            .map(build_company_lifecycle_event)
            .collect::<Result<Vec<_>, _>>()?;
        let batches = input
            .batches
            .iter()
            .map(build_company_lifecycle_batch_record)
            .collect::<Result<Vec<_>, _>>()?;
        CompanyLifecycleSnapshotV1::new(states, events, batches, input.environment_generation)
            .map_err(|_| DIAGNOSTIC_INPUT)?
    };
    let mut response = Response::projected();
    response.lifecycle_snapshot = Some(company_lifecycle_snapshot_result(&snapshot)?);
    Ok(response)
}

fn evaluate_economy_aggregation_key(
    request: ContractEconomyAggregationKeyRequest,
) -> Result<Response, &'static str> {
    let kind = parse_aggregation_kind(&request.key.kind)?;
    if request.operation == "FACTION_SECTOR" && kind != EconomyAggregationKindV1::FactionSector {
        return Err(DIAGNOSTIC_INPUT);
    }
    if request.operation == "UNCLASSIFIED_INDUSTRY"
        && kind != EconomyAggregationKindV1::FactionUnclassifiedIndustry
    {
        return Err(DIAGNOSTIC_INPUT);
    }
    let key = canonicalize_economy_aggregation_key_v1(
        kind,
        request.key.faction_id,
        request.key.aggregation_identity,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    let mut response = Response::projected();
    response.aggregation_key = Some(aggregation_key_value(&key));
    Ok(response)
}

fn evaluate_economy_commodity_observation(
    request: ContractEconomyCommodityObservation,
) -> Result<Response, &'static str> {
    let value = build_economy_commodity_observation(&request)?;
    let mut response = Response::projected();
    response.commodity_observation = Some(economy_commodity_observation_value(&value));
    Ok(response)
}

fn evaluate_economy_industry_observation(
    request: ContractEconomyIndustryObservation,
) -> Result<Response, &'static str> {
    let value = build_economy_industry_observation(&request)?;
    let mut response = Response::projected();
    response.industry_observation = Some(economy_industry_observation_value(&value));
    Ok(response)
}

fn evaluate_economy_operational_evidence(
    request: ContractEconomyOperationalEvidence,
) -> Result<Response, &'static str> {
    let mut response = Response::projected();
    response.operational_evidence = Some(ContractEconomyOperationalEvidence {
        player_owned: request.player_owned,
        functional: request.functional,
        disrupted: request.disrupted,
        building: request.building,
        upgrading: request.upgrading,
        operating_npc_industry: operating_npc_industry_v1(
            request.player_owned,
            request.functional,
            request.building,
            request.upgrading,
        ),
    });
    Ok(response)
}

fn evaluate_economy_sector_definition(
    request: ContractEconomySectorDefinition,
) -> Result<Response, &'static str> {
    let role = parse_economy_role(&request.role)?;
    let (sector, definition_hash) =
        canonicalize_economy_sector_definition_v1(request.sector_id, role)
            .map_err(|_| DIAGNOSTIC_INPUT)?;
    let mut response = Response::projected();
    response.sector_definition = Some(ContractEconomySectorDefinition {
        sector_id: sector.sector_id,
        role: role_name(sector.role).to_owned(),
        definition_hash,
    });
    Ok(response)
}

fn evaluate_economy_sector_classification(
    request: ContractEconomySectorClassification,
) -> Result<Response, &'static str> {
    let classification = build_economy_sector_classification(&request)?;
    let mut response = Response::projected();
    response.sector_classification = Some(economy_sector_classification_value(&classification)?);
    Ok(response)
}

fn evaluate_economy_classification_batch(
    request: ContractEconomyClassificationBatch,
) -> Result<Response, &'static str> {
    let batch = build_economy_classification_batch(&request)?;
    let mut response = Response::projected();
    response.classification_batch = Some(economy_classification_batch_value(&batch)?);
    Ok(response)
}

fn evaluate_economy_source_mod_ids(
    request: ContractEconomySourceModIdsRequest,
) -> Result<Response, &'static str> {
    let mut response = Response::projected();
    response.source_mod_ids = Some(canonicalize_economy_source_mod_ids_v1(
        &request.source_mod_ids,
    ));
    Ok(response)
}

fn evaluate_industry_disruption_ledger(
    request: ContractIndustryDisruptionLedgerRequest,
) -> Result<Response, &'static str> {
    let ledger = match request.operation.as_str() {
        "EMPTY" => IndustryDisruptionLedgerSnapshotV1::empty().map_err(|_| DIAGNOSTIC_INPUT)?,
        "CREATE" => {
            let input = request.ledger.ok_or(DIAGNOSTIC_INPUT)?;
            let facilities = input
                .facilities
                .iter()
                .map(|facility| {
                    IndustryDisruptionFacilityEvidenceV1::new(
                        facility.facility_id.clone(),
                        facility.monthly_income_minor_units,
                        facility.remaining_disrupted_days_milli,
                        facility.permanent_damage_minor_units,
                        facility.restart_cost_minor_units,
                        facility.functional,
                        facility.disrupted,
                    )
                    .map_err(|_| DIAGNOSTIC_INPUT)
                })
                .collect::<Result<Vec<_>, _>>()?;
            IndustryDisruptionLedgerSnapshotV1::new(input.last_game_day, facilities)
                .map_err(|_| DIAGNOSTIC_INPUT)?
        }
        _ => return Err(DIAGNOSTIC_INPUT),
    };
    let mut response = Response::projected();
    response.disruption_ledger = Some(disruption_ledger_result(&ledger));
    Ok(response)
}

fn evaluate_economy_company_projection_policy(
    request: ContractEconomyCompanyProjectionPolicyRequest,
) -> Result<Response, &'static str> {
    let fact = if request.use_default {
        default_company_projection_policy_fact()
    } else {
        let input = request.policy.ok_or(DIAGNOSTIC_INPUT)?;
        EconomyCompanyProjectionPolicyFactV1 {
            policy_version: input.policy_version,
            eligible_roles: input
                .eligible_roles
                .iter()
                .map(|value| parse_economy_role(value))
                .collect::<Result<Vec<_>, _>>()?,
            eligible_kinds: input
                .eligible_kinds
                .iter()
                .map(|value| parse_industry_kind(value))
                .collect::<Result<Vec<_>, _>>()?,
            allow_player_owned: input.allow_player_owned,
            allow_non_functional: input.allow_non_functional,
            allow_building: input.allow_building,
            allow_upgrading: input.allow_upgrading,
        }
    };
    let policy =
        canonicalize_economy_company_projection_policy(&fact).map_err(|_| DIAGNOSTIC_INPUT)?;
    let mut response = Response::projected();
    response.projection_policy = Some(ContractEconomyCompanyProjectionPolicy {
        policy_version: policy.policy_version().to_owned(),
        eligible_roles: policy
            .eligible_roles()
            .iter()
            .map(|value| role_name(*value).to_owned())
            .collect(),
        eligible_kinds: policy
            .eligible_kinds()
            .iter()
            .map(|value| industry_kind_name(*value).to_owned())
            .collect(),
        allow_player_owned: policy.allow_player_owned(),
        allow_non_functional: policy.allow_non_functional(),
        allow_building: policy.allow_building(),
        allow_upgrading: policy.allow_upgrading(),
        policy_hash: policy.policy_hash().to_owned(),
    });
    Ok(response)
}

fn default_company_projection_policy_fact() -> EconomyCompanyProjectionPolicyFactV1 {
    default_economy_company_projection_policy_fact_v1()
}

fn parse_enum<T: DeserializeOwned>(value: &str) -> Result<T, &'static str> {
    serde_json::from_value(Value::String(value.to_owned())).map_err(|_| DIAGNOSTIC_INPUT)
}

fn enum_name<T: Serialize>(value: &T) -> Result<String, &'static str> {
    serde_json::to_value(value)
        .ok()
        .and_then(|value| value.as_str().map(str::to_owned))
        .ok_or(DIAGNOSTIC_INPUT)
}

fn parse_aggregation_kind(value: &str) -> Result<EconomyAggregationKindV1, &'static str> {
    match value {
        "FACTION_SECTOR" => Ok(EconomyAggregationKindV1::FactionSector),
        "FACTION_UNCLASSIFIED_INDUSTRY" => {
            Ok(EconomyAggregationKindV1::FactionUnclassifiedIndustry)
        }
        _ => Err(DIAGNOSTIC_INPUT),
    }
}

fn parse_classification_status(value: &str) -> Result<EconomyClassificationStatusV1, &'static str> {
    match value {
        "CLASSIFIED" => Ok(EconomyClassificationStatusV1::Classified),
        "UNCLASSIFIED" => Ok(EconomyClassificationStatusV1::Unclassified),
        "CONFLICT" => Ok(EconomyClassificationStatusV1::Conflict),
        _ => Err(DIAGNOSTIC_INPUT),
    }
}

fn classification_status_name(value: EconomyClassificationStatusV1) -> &'static str {
    match value {
        EconomyClassificationStatusV1::Classified => "CLASSIFIED",
        EconomyClassificationStatusV1::Unclassified => "UNCLASSIFIED",
        EconomyClassificationStatusV1::Conflict => "CONFLICT",
    }
}

fn parse_economy_role(value: &str) -> Result<EconomySectorRoleV1, &'static str> {
    EconomySectorRoleV1::from_name(value).ok_or(DIAGNOSTIC_INPUT)
}

fn role_name(value: EconomySectorRoleV1) -> &'static str {
    value.as_str()
}

fn parse_industry_kind(value: &str) -> Result<EconomyIndustryKindV1, &'static str> {
    match value {
        "INDUSTRY" => Ok(EconomyIndustryKindV1::Industry),
        "STRUCTURE" => Ok(EconomyIndustryKindV1::Structure),
        "OTHER" => Ok(EconomyIndustryKindV1::Other),
        "UNKNOWN" => Ok(EconomyIndustryKindV1::Unknown),
        _ => Err(DIAGNOSTIC_INPUT),
    }
}

fn industry_kind_name(value: EconomyIndustryKindV1) -> &'static str {
    value.persisted_name()
}

fn build_company_identity(
    input: &ContractCompanyIdentity,
    operation: Option<&str>,
) -> Result<CompanyIdentityV1, &'static str> {
    let aggregation_kind = parse_enum::<CompanyAggregationKindV1>(&input.aggregation_kind)?;
    let generation = u64::try_from(input.generation).map_err(|_| DIAGNOSTIC_INPUT)?;
    let origin = input
        .catalog_origin
        .as_ref()
        .map(|origin| {
            CompanyCatalogOriginV1::new(
                origin.source_mod_id.clone(),
                origin.faction_id.clone(),
                origin.category_id.clone(),
                origin.profile_id.clone(),
            )
            .map_err(|_| DIAGNOSTIC_INPUT)
        })
        .transpose()?;
    let identity = match operation {
        Some("FROM_CATALOG") => {
            if aggregation_kind != CompanyAggregationKindV1::CatalogPortableCompany {
                return Err(DIAGNOSTIC_INPUT);
            }
            let origin = origin.ok_or(DIAGNOSTIC_INPUT)?;
            CompanyIdentityV1::from_catalog(
                origin,
                input.normalized_sector.clone(),
                generation,
                input.display_name_key.clone(),
            )
            .map_err(|_| DIAGNOSTIC_INPUT)?
        }
        Some("WITH_GENERATION") => {
            let current = if aggregation_kind == CompanyAggregationKindV1::CatalogPortableCompany {
                let origin = origin.ok_or(DIAGNOSTIC_INPUT)?;
                CompanyIdentityV1::from_catalog(
                    origin,
                    input.normalized_sector.clone(),
                    generation,
                    input.display_name_key.clone(),
                )
                .map_err(|_| DIAGNOSTIC_INPUT)?
            } else {
                CompanyIdentityV1::new(
                    aggregation_kind,
                    input.faction_id.clone(),
                    input.normalized_sector.clone(),
                    input.independent_market_id.clone(),
                    generation,
                    input.display_name_key.clone(),
                )
                .map_err(|_| DIAGNOSTIC_INPUT)?
            };
            if !input.company_id.is_empty() && current.company_id() != input.company_id {
                return Err(DIAGNOSTIC_INPUT);
            }
            let next_generation =
                u64::try_from(input.next_generation).map_err(|_| DIAGNOSTIC_INPUT)?;
            current
                .with_generation(next_generation)
                .map_err(|_| DIAGNOSTIC_INPUT)?
        }
        Some("CREATE") | None => {
            if aggregation_kind == CompanyAggregationKindV1::CatalogPortableCompany {
                let origin = origin.ok_or(DIAGNOSTIC_INPUT)?;
                CompanyIdentityV1::from_catalog(
                    origin,
                    input.normalized_sector.clone(),
                    generation,
                    input.display_name_key.clone(),
                )
                .map_err(|_| DIAGNOSTIC_INPUT)?
            } else {
                if origin.is_some() {
                    return Err(DIAGNOSTIC_INPUT);
                }
                CompanyIdentityV1::new(
                    aggregation_kind,
                    input.faction_id.clone(),
                    input.normalized_sector.clone(),
                    input.independent_market_id.clone(),
                    generation,
                    input.display_name_key.clone(),
                )
                .map_err(|_| DIAGNOSTIC_INPUT)?
            }
        }
        _ => return Err(DIAGNOSTIC_INPUT),
    };
    if !input.company_id.is_empty() && identity.company_id() != input.company_id {
        return Err(DIAGNOSTIC_INPUT);
    }
    Ok(identity)
}

fn build_company_catalog_entry(
    input: ContractCompanyCatalogEntry,
) -> Result<CompanyCatalogEntryV1, &'static str> {
    let entry = CompanyCatalogEntryV1::new(
        input.company_id,
        input.profile_id,
        input.source_mod_id,
        input.faction_id,
        input.category_id,
        input.chinese_name,
        input.english_name,
        input.ticker,
        input.catalog_source,
        input.runtime_state,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)?;
    entry
        .with_display_name_override(input.display_name_override)
        .map_err(|_| DIAGNOSTIC_INPUT)
}

fn build_company_market_observation(
    input: &ContractCompanyMarketObservation,
) -> Result<CompanyMarketObservationV1, &'static str> {
    CompanyMarketObservationV1::new(
        input.market_id.clone(),
        input.market_instance_id.clone(),
        input.market_fingerprint_hash.clone(),
        input.owner_faction_id.clone(),
        parse_enum::<CompanyMarketOwnership>(&input.ownership)?,
        parse_enum::<CompanyMarketVisibility>(&input.visibility)?,
        input.normalized_sector.clone(),
        input.sector_classified,
        RatePpm::from_unit_interval(input.coverage_ppm).map_err(|_| DIAGNOSTIC_INPUT)?,
        u64::try_from(input.economic_flow_proxy).map_err(|_| DIAGNOSTIC_INPUT)?,
        u64::try_from(input.asset_proxy).map_err(|_| DIAGNOSTIC_INPUT)?,
        input.readable,
        input.active_economy,
        u64::try_from(input.market_generation).map_err(|_| DIAGNOSTIC_INPUT)?,
        input.replacement_evidence,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)
}

fn build_company_observation_batch(
    input: &ContractCompanyObservationBatchCandidate,
    preserve_input_order: bool,
) -> Result<CompanyObservationBatchV1, &'static str> {
    let observations = input
        .observations
        .iter()
        .map(build_company_market_observation)
        .collect::<Result<Vec<_>, _>>()?;
    CompanyObservationBatchV1::new_with_preserved_order(
        input.scan_id.clone(),
        input.idempotency_key.clone(),
        u64::try_from(input.capture_sequence).map_err(|_| DIAGNOSTIC_INPUT)?,
        u64::try_from(input.game_day).map_err(|_| DIAGNOSTIC_INPUT)?,
        parse_enum::<CompanyScanStatus>(&input.scan_status)?,
        input.adapter_enabled,
        input.baseline_ready,
        u64::try_from(input.environment_generation).map_err(|_| DIAGNOSTIC_INPUT)?,
        input.source_observation_hash.clone(),
        observations,
        input.deletion_evidence_market_ids.clone(),
        preserve_input_order || input.preserve_input_order_for_hash,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)
}

fn build_company_lifecycle_policy(
    input: &ContractCompanyLifecyclePolicy,
) -> Result<CompanyLifecyclePolicyV1, &'static str> {
    CompanyLifecyclePolicyV1::new(
        u32::try_from(input.schema_version).map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.canonical_encoding_version).map_err(|_| DIAGNOSTIC_INPUT)?,
        input.policy_version.clone(),
        u32::try_from(input.company_listing_min_complete_scans).map_err(|_| DIAGNOSTIC_INPUT)?,
        u64::try_from(input.company_listing_min_economic_flow_proxy)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        u64::try_from(input.company_listing_min_asset_proxy).map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(input.company_listing_min_sector_coverage_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        input.independent_market_split_enabled,
        u32::try_from(input.independent_market_split_min_market_count)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(input.independent_market_split_min_coverage_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        u64::try_from(input.independent_market_split_min_economic_flow_proxy)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        u64::try_from(input.independent_market_split_min_asset_proxy)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.tombstone_consecutive_complete_missing_scans)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.ownership_resolution_stable_scans).map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.rebirth_consecutive_complete_scans).map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.partial_history_min_valid_scans).map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.mature_history_min_valid_scans).map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.stale_after_game_days).map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(input.suspension_coverage_threshold_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        RatePpm::from_unit_interval(input.delist_review_coverage_threshold_ppm)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.delist_review_consecutive_complete_scans)
            .map_err(|_| DIAGNOSTIC_INPUT)?,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)
}

fn build_company_lifecycle_state(
    input: &ContractCompanyLifecycleState,
) -> Result<CompanyLifecycleStateV1, &'static str> {
    let identity = build_company_identity(&input.identity, None)?;
    let observations = input
        .market_observations
        .iter()
        .map(build_company_market_observation)
        .collect::<Result<Vec<_>, _>>()?;
    let blockers = input
        .blockers
        .iter()
        .map(|value| parse_enum::<CompanyLifecycleBlockerV1>(value))
        .collect::<Result<Vec<_>, _>>()?;
    CompanyLifecycleStateV1::new(
        identity,
        parse_enum::<MarketExistence>(&input.market_existence)?,
        parse_enum::<ObservationQuality>(&input.observation_quality)?,
        parse_enum::<HistoryMaturity>(&input.history_maturity)?,
        parse_enum::<OwnershipReview>(&input.ownership_review)?,
        parse_enum::<InstrumentLifecycle>(&input.instrument_lifecycle)?,
        input.listed,
        u64::try_from(input.lifecycle_version).map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.valid_observation_windows).map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.consecutive_complete_present_scans).map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.consecutive_complete_missing_scans).map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.consecutive_rebirth_scans).map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.consecutive_ownership_stable_scans).map_err(|_| DIAGNOSTIC_INPUT)?,
        u32::try_from(input.consecutive_below_delist_scans).map_err(|_| DIAGNOSTIC_INPUT)?,
        input.last_valid_observation_game_day,
        input.last_source_observation_hash.clone(),
        input.market_fingerprint_set_hash.clone(),
        input.ownership_evidence_hash.clone(),
        RatePpm::from_unit_interval(input.coverage_ppm).map_err(|_| DIAGNOSTIC_INPUT)?,
        u64::try_from(input.economic_flow_proxy).map_err(|_| DIAGNOSTIC_INPUT)?,
        u64::try_from(input.asset_proxy).map_err(|_| DIAGNOSTIC_INPUT)?,
        input.covered_market_ids.clone(),
        observations,
        input.missing_market_ids.clone(),
        blockers,
        input.policy_hash.clone(),
    )
    .map_err(|_| DIAGNOSTIC_INPUT)
}

fn build_company_lifecycle_event(
    input: &ContractCompanyLifecycleEvent,
) -> Result<CompanyLifecycleEventV1, &'static str> {
    let before_state = input
        .before_state
        .as_ref()
        .map(build_company_lifecycle_state)
        .transpose()?;
    let after_state = build_company_lifecycle_state(&input.after_state)?;
    CompanyLifecycleEventV1::new(
        input.event_id.clone(),
        input.idempotency_key.clone(),
        input.company_id.clone(),
        before_state,
        after_state,
        u64::try_from(input.game_day).map_err(|_| DIAGNOSTIC_INPUT)?,
        input.source_observation_hash.clone(),
        parse_enum::<CompanyLifecycleReasonCodeV1>(&input.reason_code)?,
        input.policy_hash.clone(),
    )
    .map_err(|_| DIAGNOSTIC_INPUT)
}

fn build_company_lifecycle_batch_record(
    input: &ContractCompanyLifecycleBatchRecordInput,
) -> Result<CompanyLifecycleBatchRecordV1, &'static str> {
    let batch = build_company_observation_batch(&input.batch, true)?;
    let events = input
        .events
        .iter()
        .map(build_company_lifecycle_event)
        .collect::<Result<Vec<_>, _>>()?;
    CompanyLifecycleBatchRecordV1::new(batch, input.policy_hash.clone(), events)
        .map_err(|_| DIAGNOSTIC_INPUT)
}

fn build_economy_commodity_observation(
    input: &ContractEconomyCommodityObservation,
) -> Result<EconomyCommodityObservationProjectionV1, &'static str> {
    canonicalize_economy_commodity_observation_v1(
        input.commodity_id.clone(),
        input.display_name.clone(),
        input.source_quantity,
        &input.tags,
        &input.categories,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)
}

fn build_economy_industry_observation(
    input: &ContractEconomyIndustryObservation,
) -> Result<EconomyIndustryObservationProjectionV1, &'static str> {
    let commodities = input
        .commodities
        .iter()
        .map(build_economy_commodity_observation)
        .collect::<Result<Vec<_>, _>>()?;
    let evidence = &input.operational_evidence;
    canonicalize_economy_industry_observation_v1(
        input.market_id.clone(),
        input.faction_id.clone(),
        input.industry_id.clone(),
        input.industry_name.clone(),
        input.source_quantity,
        parse_industry_kind(&input.kind)?,
        EconomyCompanyProjectionOperationalEvidenceFactV1 {
            player_owned: evidence.player_owned,
            functional: evidence.functional,
            disrupted: evidence.disrupted,
            building: evidence.building,
            upgrading: evidence.upgrading,
        },
        input.income_minor_units,
        input.upkeep_minor_units,
        input.disrupted_days_milli,
        input.permanent_damage_minor_units,
        input.restart_cost_minor_units,
        &input.tags,
        &input.categories,
        commodities,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)
}

fn build_economy_aggregation_key_value(
    input: &ContractEconomyAggregationKey,
) -> Result<sxb_application::EconomyCompanyProjectionAggregationKeyFactV1, &'static str> {
    canonicalize_economy_aggregation_key_v1(
        parse_aggregation_kind(&input.kind)?,
        input.faction_id.clone(),
        input.aggregation_identity.clone(),
    )
    .map_err(|_| DIAGNOSTIC_INPUT)
}

fn build_economy_sector_definition(
    input: &ContractEconomySectorDefinition,
) -> Result<(EconomySectorDefinitionV1, String), &'static str> {
    canonicalize_economy_sector_definition_v1(
        input.sector_id.clone(),
        parse_economy_role(&input.role)?,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)
}

fn build_economy_sector_classification(
    input: &ContractEconomySectorClassification,
) -> Result<EconomySectorClassificationResultProjectionV1, &'static str> {
    let observation = build_economy_industry_observation(&input.observation)?;
    let sector = input
        .sector
        .as_ref()
        .map(|sector| build_economy_sector_definition(sector).map(|value| value.0))
        .transpose()?;
    let key = build_economy_aggregation_key_value(&input.aggregation_key)?;
    canonicalize_economy_sector_classification_v1(
        observation,
        parse_classification_status(&input.status)?,
        sector,
        input.selected_rule_key.clone(),
        &input.candidate_rule_keys,
        key,
    )
    .map_err(|_| DIAGNOSTIC_INPUT)
}

fn build_economy_classification_batch(
    input: &ContractEconomyClassificationBatch,
) -> Result<EconomySectorClassificationBatchProjectionV1, &'static str> {
    let results = input
        .results
        .iter()
        .map(build_economy_sector_classification)
        .collect::<Result<Vec<_>, _>>()?;
    canonicalize_economy_classification_batch_v1(results).map_err(|_| DIAGNOSTIC_INPUT)
}

pub(super) fn company_catalog_entry_value(
    value: &CompanyCatalogEntryV1,
) -> ContractCompanyCatalogEntry {
    ContractCompanyCatalogEntry {
        company_id: value.company_id().to_owned(),
        profile_id: value.profile_id().to_owned(),
        source_mod_id: value.source_mod_id().to_owned(),
        faction_id: value.faction_id().to_owned(),
        category_id: value.category_id().to_owned(),
        chinese_name: value.chinese_name().to_owned(),
        english_name: value.english_name().to_owned(),
        ticker: value.ticker().to_owned(),
        catalog_source: value.catalog_source().to_owned(),
        runtime_state: value.runtime_state().to_owned(),
        display_name_override: value.display_name_override().map(str::to_owned),
    }
}

fn company_identity_value(value: &CompanyIdentityV1) -> ContractCompanyIdentity {
    ContractCompanyIdentity {
        company_id: value.company_id().to_owned(),
        aggregation_kind: enum_name(&value.aggregation_kind()).unwrap_or_default(),
        faction_id: value.faction_id().to_owned(),
        normalized_sector: value.normalized_sector().to_owned(),
        independent_market_id: value.independent_market_id().map(str::to_owned),
        generation: i64::try_from(value.generation()).unwrap_or(0),
        next_generation: 0,
        display_name_key: value.display_name_key().to_owned(),
        catalog_origin: value
            .catalog_origin()
            .map(|origin| ContractCompanyCatalogOrigin {
                source_mod_id: origin.source_mod_id().to_owned(),
                faction_id: origin.faction_id().to_owned(),
                category_id: origin.category_id().to_owned(),
                profile_id: origin.profile_id().to_owned(),
            }),
    }
}

fn company_market_observation_value(
    value: &CompanyMarketObservationV1,
) -> ContractCompanyMarketObservation {
    ContractCompanyMarketObservation {
        market_id: value.market_id().to_owned(),
        market_instance_id: value.market_instance_id().to_owned(),
        market_fingerprint_hash: value.market_fingerprint_hash().to_owned(),
        owner_faction_id: value.owner_faction_id().map(str::to_owned),
        ownership: enum_name(&value.ownership()).unwrap_or_default(),
        visibility: enum_name(&value.visibility()).unwrap_or_default(),
        normalized_sector: value.normalized_sector().to_owned(),
        sector_classified: value.sector_classified(),
        coverage_ppm: value.coverage().ppm(),
        economic_flow_proxy: i64::try_from(value.economic_flow_proxy()).unwrap_or(0),
        asset_proxy: i64::try_from(value.asset_proxy()).unwrap_or(0),
        readable: value.readable(),
        active_economy: value.active_economy(),
        market_generation: i64::try_from(value.market_generation()).unwrap_or(0),
        replacement_evidence: value.replacement_evidence(),
        eligible_for_default_npc_aggregation: value.eligible_for_default_npc_aggregation(),
    }
}

fn company_observation_batch_result(
    value: &CompanyObservationBatchV1,
) -> ContractCompanyObservationBatchResult {
    ContractCompanyObservationBatchResult {
        scan_id: value.scan_id().to_owned(),
        idempotency_key: value.idempotency_key().to_owned(),
        capture_sequence: i64::try_from(value.capture_sequence()).unwrap_or(0),
        game_day: i64::try_from(value.game_day()).unwrap_or(0),
        scan_status: enum_name(&value.scan_status()).unwrap_or_default(),
        adapter_enabled: value.adapter_enabled(),
        baseline_ready: value.baseline_ready(),
        environment_generation: i64::try_from(value.environment_generation()).unwrap_or(0),
        source_observation_hash: value.source_observation_hash().to_owned(),
        observations: value
            .observations()
            .iter()
            .map(company_market_observation_value)
            .collect(),
        source_observations: value
            .source_observations_for_persistence()
            .iter()
            .map(company_market_observation_value)
            .collect(),
        deletion_evidence_market_ids: value.deletion_evidence_market_ids().to_vec(),
        batch_hash: value.batch_hash().to_owned(),
    }
}

fn company_lifecycle_policy_value(
    value: &CompanyLifecyclePolicyV1,
) -> ContractCompanyLifecyclePolicy {
    ContractCompanyLifecyclePolicy {
        schema_version: i64::from(value.schema_version()),
        canonical_encoding_version: i64::from(value.canonical_encoding_version()),
        policy_version: value.policy_version().to_owned(),
        company_listing_min_complete_scans: i64::from(value.company_listing_min_complete_scans()),
        company_listing_min_economic_flow_proxy: i64::try_from(
            value.company_listing_min_economic_flow_proxy(),
        )
        .unwrap_or(0),
        company_listing_min_asset_proxy: i64::try_from(value.company_listing_min_asset_proxy())
            .unwrap_or(0),
        company_listing_min_sector_coverage_ppm: value.company_listing_min_sector_coverage().ppm(),
        independent_market_split_enabled: value.independent_market_split_enabled(),
        independent_market_split_min_market_count: i64::from(
            value.independent_market_split_min_market_count(),
        ),
        independent_market_split_min_coverage_ppm: value
            .independent_market_split_min_coverage()
            .ppm(),
        independent_market_split_min_economic_flow_proxy: i64::try_from(
            value.independent_market_split_min_economic_flow_proxy(),
        )
        .unwrap_or(0),
        independent_market_split_min_asset_proxy: i64::try_from(
            value.independent_market_split_min_asset_proxy(),
        )
        .unwrap_or(0),
        tombstone_consecutive_complete_missing_scans: i64::from(
            value.tombstone_consecutive_complete_missing_scans(),
        ),
        ownership_resolution_stable_scans: i64::from(value.ownership_resolution_stable_scans()),
        rebirth_consecutive_complete_scans: i64::from(value.rebirth_consecutive_complete_scans()),
        partial_history_min_valid_scans: i64::from(value.partial_history_min_valid_scans()),
        mature_history_min_valid_scans: i64::from(value.mature_history_min_valid_scans()),
        stale_after_game_days: i64::from(value.stale_after_game_days()),
        suspension_coverage_threshold_ppm: value.suspension_coverage_threshold().ppm(),
        delist_review_coverage_threshold_ppm: value.delist_review_coverage_threshold().ppm(),
        delist_review_consecutive_complete_scans: i64::from(
            value.delist_review_consecutive_complete_scans(),
        ),
        policy_hash: value.policy_hash().to_owned(),
    }
}

fn company_lifecycle_state_value(
    value: &CompanyLifecycleStateV1,
) -> Result<ContractCompanyLifecycleState, &'static str> {
    Ok(ContractCompanyLifecycleState {
        identity: company_identity_value(value.identity()),
        market_existence: enum_name(&value.market_existence())?,
        observation_quality: enum_name(&value.observation_quality())?,
        history_maturity: enum_name(&value.history_maturity())?,
        ownership_review: enum_name(&value.ownership_review())?,
        instrument_lifecycle: enum_name(&value.instrument_lifecycle())?,
        listed: value.listed(),
        lifecycle_version: i64::try_from(value.lifecycle_version())
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        valid_observation_windows: i64::from(value.valid_observation_windows()),
        consecutive_complete_present_scans: i64::from(value.consecutive_complete_present_scans()),
        consecutive_complete_missing_scans: i64::from(value.consecutive_complete_missing_scans()),
        consecutive_rebirth_scans: i64::from(value.consecutive_rebirth_scans()),
        consecutive_ownership_stable_scans: i64::from(value.consecutive_ownership_stable_scans()),
        consecutive_below_delist_scans: i64::from(value.consecutive_below_delist_scans()),
        last_valid_observation_game_day: value.last_valid_observation_game_day(),
        last_source_observation_hash: value.last_source_observation_hash().map(str::to_owned),
        market_fingerprint_set_hash: value.market_fingerprint_set_hash().to_owned(),
        ownership_evidence_hash: value.ownership_evidence_hash().to_owned(),
        coverage_ppm: value.coverage().ppm(),
        economic_flow_proxy: i64::try_from(value.economic_flow_proxy())
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        asset_proxy: i64::try_from(value.asset_proxy()).map_err(|_| DIAGNOSTIC_INPUT)?,
        mobile_economic_flow_proxy: i64::try_from(value.mobile_economic_flow_proxy())
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        mobile_asset_proxy: i64::try_from(value.mobile_asset_proxy())
            .map_err(|_| DIAGNOSTIC_INPUT)?,
        covered_market_ids: value.covered_market_ids().to_vec(),
        market_observations: value
            .market_observations()
            .iter()
            .map(company_market_observation_value)
            .collect(),
        missing_market_ids: value.missing_market_ids().to_vec(),
        blockers: value
            .blockers()
            .iter()
            .map(enum_name)
            .collect::<Result<Vec<_>, _>>()?,
        policy_hash: value.policy_hash().to_owned(),
        state_hash: value.state_hash().to_owned(),
    })
}

fn company_lifecycle_event_value(
    value: &CompanyLifecycleEventV1,
) -> Result<ContractCompanyLifecycleEvent, &'static str> {
    Ok(ContractCompanyLifecycleEvent {
        event_id: value.event_id().to_owned(),
        idempotency_key: value.idempotency_key().to_owned(),
        company_id: value.company_id().to_owned(),
        before_state: value
            .before_state()
            .map(company_lifecycle_state_value)
            .transpose()?,
        after_state: company_lifecycle_state_value(value.after_state())?,
        game_day: i64::try_from(value.game_day()).map_err(|_| DIAGNOSTIC_INPUT)?,
        source_observation_hash: value.source_observation_hash().to_owned(),
        reason_code: enum_name(&value.reason_code())?,
        policy_hash: value.policy_hash().to_owned(),
        event_hash: value.event_hash().to_owned(),
    })
}

fn company_lifecycle_batch_record_result(
    value: &CompanyLifecycleBatchRecordV1,
) -> Result<ContractCompanyLifecycleBatchRecordResult, &'static str> {
    Ok(ContractCompanyLifecycleBatchRecordResult {
        batch: company_observation_batch_result(value.batch()),
        policy_hash: value.policy_hash().to_owned(),
        events: value
            .events()
            .iter()
            .map(company_lifecycle_event_value)
            .collect::<Result<Vec<_>, _>>()?,
        record_hash: value.record_hash().to_owned(),
    })
}

fn company_lifecycle_snapshot_result(
    value: &CompanyLifecycleSnapshotV1,
) -> Result<ContractCompanyLifecycleSnapshotResult, &'static str> {
    Ok(ContractCompanyLifecycleSnapshotResult {
        states: value
            .states()
            .iter()
            .map(company_lifecycle_state_value)
            .collect::<Result<Vec<_>, _>>()?,
        events: value
            .events()
            .iter()
            .map(company_lifecycle_event_value)
            .collect::<Result<Vec<_>, _>>()?,
        batches: value
            .batches()
            .iter()
            .map(company_lifecycle_batch_record_result)
            .collect::<Result<Vec<_>, _>>()?,
        environment_generation: value.environment_generation(),
        state_hash: value.state_hash().to_owned(),
    })
}

fn aggregation_key_value(
    value: &sxb_application::EconomyCompanyProjectionAggregationKeyFactV1,
) -> ContractEconomyAggregationKey {
    ContractEconomyAggregationKey {
        kind: value.kind.as_str().to_owned(),
        faction_id: value.faction_id.clone(),
        normalized_faction_id: value.normalized_faction_id.clone(),
        aggregation_identity: value.aggregation_identity.clone(),
        key_hash: value.key_hash.clone(),
    }
}

fn economy_commodity_observation_value(
    value: &EconomyCommodityObservationProjectionV1,
) -> ContractEconomyCommodityObservation {
    ContractEconomyCommodityObservation {
        commodity_id: value.commodity_id.clone(),
        normalized_commodity_id: value.normalized_commodity_id.clone(),
        display_name: value.display_name.clone(),
        source_quantity: value.source_quantity,
        tags: value.tags.clone(),
        categories: value.categories.clone(),
        observation_hash: value.observation_hash.clone(),
    }
}

fn economy_operational_evidence_value(
    value: EconomyCompanyProjectionOperationalEvidenceFactV1,
) -> ContractEconomyOperationalEvidence {
    ContractEconomyOperationalEvidence {
        player_owned: value.player_owned,
        functional: value.functional,
        disrupted: value.disrupted,
        building: value.building,
        upgrading: value.upgrading,
        operating_npc_industry: operating_npc_industry_v1(
            value.player_owned,
            value.functional,
            value.building,
            value.upgrading,
        ),
    }
}

fn economy_industry_observation_value(
    value: &EconomyIndustryObservationProjectionV1,
) -> ContractEconomyIndustryObservation {
    ContractEconomyIndustryObservation {
        market_id: value.market_id.clone(),
        faction_id: value.faction_id.clone(),
        normalized_faction_id: value.normalized_faction_id.clone(),
        industry_id: value.industry_id.clone(),
        normalized_industry_id: value.normalized_industry_id.clone(),
        industry_name: value.industry_name.clone(),
        source_quantity: value.source_quantity,
        kind: industry_kind_name(value.kind).to_owned(),
        operational_evidence: economy_operational_evidence_value(value.operational_evidence),
        income_minor_units: value.income_minor_units,
        upkeep_minor_units: value.upkeep_minor_units,
        disrupted_days_milli: value.disrupted_days_milli,
        permanent_damage_minor_units: value.permanent_damage_minor_units,
        restart_cost_minor_units: value.restart_cost_minor_units,
        tags: value.tags.clone(),
        categories: value.categories.clone(),
        commodities: value
            .commodities
            .iter()
            .map(economy_commodity_observation_value)
            .collect(),
        observation_hash: value.observation_hash.clone(),
    }
}

fn economy_sector_definition_value(
    sector: &EconomySectorDefinitionV1,
    definition_hash: String,
) -> ContractEconomySectorDefinition {
    ContractEconomySectorDefinition {
        sector_id: sector.sector_id.clone(),
        role: role_name(sector.role).to_owned(),
        definition_hash,
    }
}

fn economy_sector_classification_value(
    value: &EconomySectorClassificationResultProjectionV1,
) -> Result<ContractEconomySectorClassification, &'static str> {
    let sector = value
        .sector
        .as_ref()
        .map(|sector| {
            let (_, hash) =
                canonicalize_economy_sector_definition_v1(sector.sector_id.clone(), sector.role)
                    .map_err(|_| DIAGNOSTIC_INPUT)?;
            Ok(economy_sector_definition_value(sector, hash))
        })
        .transpose()?;
    Ok(ContractEconomySectorClassification {
        observation: economy_industry_observation_value(&value.observation),
        status: classification_status_name(value.status).to_owned(),
        sector,
        selected_rule_key: value.selected_rule_key.clone(),
        candidate_rule_keys: value.candidate_rule_keys.clone(),
        aggregation_key: aggregation_key_value(&value.aggregation_key),
        classification_hash: value.classification_hash.clone(),
    })
}

fn economy_classification_batch_value(
    value: &EconomySectorClassificationBatchProjectionV1,
) -> Result<ContractEconomyClassificationBatch, &'static str> {
    Ok(ContractEconomyClassificationBatch {
        results: value
            .results
            .iter()
            .map(economy_sector_classification_value)
            .collect::<Result<Vec<_>, _>>()?,
        observation_set_hash: value.observation_set_hash.clone(),
        classification_hash: value.classification_hash.clone(),
    })
}

fn disruption_ledger_result(
    value: &IndustryDisruptionLedgerSnapshotV1,
) -> ContractIndustryDisruptionLedgerResult {
    ContractIndustryDisruptionLedgerResult {
        last_game_day: value.last_game_day(),
        observation_hash: value.observation_hash().to_owned(),
        facilities: value
            .facilities()
            .iter()
            .map(|facility| ContractIndustryDisruptionFacility {
                facility_id: facility.facility_id().to_owned(),
                monthly_income_minor_units: facility.monthly_income_minor_units(),
                remaining_disrupted_days_milli: facility.remaining_disrupted_days_milli(),
                permanent_damage_minor_units: facility.permanent_damage_minor_units(),
                restart_cost_minor_units: facility.restart_cost_minor_units(),
                functional: facility.functional(),
                disrupted: facility.disrupted(),
            })
            .collect(),
        state_hash: value.state_hash().to_owned(),
    }
}

// @sxb-wire-bindings-begin live_runtime_company_economy_equity_closure.rs
#[path = "wire_generated/live_runtime_company_economy_equity_closure.rs"]
mod _sxb_wire_generated_live_runtime_company_economy_equity_closure;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_company_economy_equity_closure::*;
// @sxb-wire-bindings-end live_runtime_company_economy_equity_closure.rs

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeSet;

    impl Request {
        fn of_kind(kind: &str) -> Self {
            Self {
                schema_version: SCHEMA_VERSION,
                kind: kind.to_owned(),
                generation_id: None,
                company_category: None,
                company_portable_id: None,
                company_identity: None,
                company_catalog: None,
                company_catalog_mode: None,
                company_market_observation: None,
                company_observation_batch: None,
                company_lifecycle_policy: None,
                company_lifecycle_state: None,
                company_lifecycle_event: None,
                company_lifecycle_batch_record: None,
                company_lifecycle_snapshot: None,
                economy_aggregation_key: None,
                economy_commodity_observation: None,
                economy_industry_observation: None,
                economy_operational_evidence: None,
                economy_sector_definition: None,
                economy_sector_classification: None,
                economy_classification_batch: None,
                economy_source_mod_ids: None,
                industry_disruption_ledger: None,
                economy_company_projection_policy: None,
                company_catalog_generation: None,
            }
        }
    }

    fn hash(byte: char) -> String {
        byte.to_string().repeat(64)
    }

    fn market_observation() -> ContractCompanyMarketObservation {
        ContractCompanyMarketObservation {
            market_id: "market-a".to_owned(),
            market_instance_id: "sxb-market-a".to_owned(),
            market_fingerprint_hash: hash('a'),
            owner_faction_id: Some("hegemony".to_owned()),
            ownership: "NPC".to_owned(),
            visibility: "VISIBLE".to_owned(),
            normalized_sector: "heavy_industry".to_owned(),
            sector_classified: true,
            coverage_ppm: 750_000,
            economic_flow_proxy: 1_000,
            asset_proxy: 2_000,
            readable: true,
            active_economy: true,
            market_generation: 7,
            replacement_evidence: false,
            eligible_for_default_npc_aggregation: false,
        }
    }

    fn lifecycle_policy() -> ContractCompanyLifecyclePolicy {
        ContractCompanyLifecyclePolicy {
            schema_version: 1,
            canonical_encoding_version: 1,
            policy_version: "abi155-policy".to_owned(),
            company_listing_min_complete_scans: 2,
            company_listing_min_economic_flow_proxy: 1,
            company_listing_min_asset_proxy: 1,
            company_listing_min_sector_coverage_ppm: 500_000,
            independent_market_split_enabled: true,
            independent_market_split_min_market_count: 2,
            independent_market_split_min_coverage_ppm: 250_000,
            independent_market_split_min_economic_flow_proxy: 1,
            independent_market_split_min_asset_proxy: 1,
            tombstone_consecutive_complete_missing_scans: 2,
            ownership_resolution_stable_scans: 2,
            rebirth_consecutive_complete_scans: 2,
            partial_history_min_valid_scans: 1,
            mature_history_min_valid_scans: 3,
            stale_after_game_days: 3,
            suspension_coverage_threshold_ppm: 200_000,
            delist_review_coverage_threshold_ppm: 100_000,
            delist_review_consecutive_complete_scans: 2,
            policy_hash: String::new(),
        }
    }

    fn lifecycle_state(policy_hash: &str) -> ContractCompanyLifecycleState {
        ContractCompanyLifecycleState {
            identity: ContractCompanyIdentity {
                company_id: String::new(),
                aggregation_kind: "FACTION_SECTOR_CONSORTIUM".to_owned(),
                faction_id: "hegemony".to_owned(),
                normalized_sector: "heavy_industry".to_owned(),
                independent_market_id: None,
                generation: 7,
                next_generation: 0,
                display_name_key: "company.hegemony.heavy_industry".to_owned(),
                catalog_origin: None,
            },
            market_existence: "PRESENT".to_owned(),
            observation_quality: "VALID".to_owned(),
            history_maturity: "PARTIAL_HISTORY".to_owned(),
            ownership_review: "NONE".to_owned(),
            instrument_lifecycle: "ACTIVE".to_owned(),
            listed: false,
            lifecycle_version: 1,
            valid_observation_windows: 1,
            consecutive_complete_present_scans: 1,
            consecutive_complete_missing_scans: 0,
            consecutive_rebirth_scans: 0,
            consecutive_ownership_stable_scans: 0,
            consecutive_below_delist_scans: 0,
            last_valid_observation_game_day: 7,
            last_source_observation_hash: Some(hash('a')),
            market_fingerprint_set_hash: hash('b'),
            ownership_evidence_hash: hash('c'),
            coverage_ppm: 750_000,
            economic_flow_proxy: 1_000,
            asset_proxy: 2_000,
            mobile_economic_flow_proxy: 0,
            mobile_asset_proxy: 0,
            covered_market_ids: vec!["market-a".to_owned()],
            market_observations: vec![market_observation()],
            missing_market_ids: Vec::new(),
            blockers: Vec::new(),
            policy_hash: policy_hash.to_owned(),
            state_hash: String::new(),
        }
    }

    #[test]
    fn generation_and_company_rules_are_closed_by_abi155() {
        let mut generation = Request::of_kind("GENERATION_ID");
        generation.generation_id = Some(ContractGenerationIdRequest {
            operation: "FORMAT".to_owned(),
            value: String::new(),
            numeric_value: 7,
            other_value: String::new(),
        });
        let formatted = project_typed(generation);
        assert_eq!(formatted.status, "PROJECTED");
        assert_eq!(
            formatted
                .generation_id
                .as_ref()
                .map(|value| value.value.as_str()),
            Some("0000000007")
        );

        let mut category = Request::of_kind("COMPANY_CATEGORY");
        category.company_category = Some(ContractCompanyCategoryRequest {
            sector_id: " Heavy_Industry ".to_owned(),
        });
        let category_response = project_typed(category);
        assert_eq!(
            category_response.company_category_id.as_deref(),
            Some("industry")
        );

        let mut invalid_mode = Request::of_kind("COMPANY_CATALOG_IDENTITY_MODE");
        invalid_mode.company_catalog_mode = Some(ContractCompanyCatalogModeRequest {
            operation: "MARKET_SET".to_owned(),
            states: Vec::new(),
            instrument_ids: vec!["eq.legacy".to_owned(), "eq.company.v1.abc".to_owned()],
        });
        assert_eq!(project_typed(invalid_mode).status, "INVALID_INPUT");
    }

    #[test]
    fn runtime_company_catalog_generation_is_closed_by_abi155() {
        let mut request = Request::of_kind("COMPANY_CATALOG_GENERATION");
        request.company_catalog_generation = Some(ContractCompanyCatalogGenerationRequest {
            existing_entries: Vec::new(),
            manual_entries: Vec::new(),
            policies: Vec::new(),
            factions: vec![ContractFactionNamingObservation {
                source_mod_id: "mod-a".to_owned(),
                faction_id: "test_faction".to_owned(),
                display_name: "Test Frontier".to_owned(),
                description: "A frontier mining and heavy industry polity.".to_owned(),
                has_show_in_intel_tab: true,
                show_in_intel_tab: true,
                industries: vec![ContractFactionIndustryEvidence {
                    kind: "INDUSTRY".to_owned(),
                    role: "PRODUCTIVE".to_owned(),
                    sector_id: "mining".to_owned(),
                    player_owned: false,
                    functional: true,
                    building: false,
                    upgrading: false,
                    tags: vec!["mining".to_owned(), "heavy_industry".to_owned()],
                    commodity_tags: vec!["ore".to_owned()],
                }],
            }],
        });
        let response = project_typed(request);
        assert_eq!(response.status, "PROJECTED");
        let result = response
            .company_catalog_generation
            .expect("generation result");
        assert_eq!(result.generated_count, 1);
        assert_eq!(result.catalog_entries.len(), 1);
        assert!(result
            .catalog_entries
            .iter()
            .all(|entry| entry.catalog_source == "RUNTIME_GENERATED"));
        assert_eq!(
            result
                .catalog_entries
                .iter()
                .map(|entry| entry.category_id.as_str())
                .collect::<BTreeSet<_>>()
                .len(),
            1
        );
        assert_eq!(
            result.catalog_entries[0].profile_id,
            "company.sector.test_faction.mining"
        );
        assert_eq!(result.catalog_entries[0].category_id, "resources");
    }

    #[test]
    fn lifecycle_policy_state_and_snapshot_share_rust_hashes() {
        let mut policy_request = Request::of_kind("COMPANY_LIFECYCLE_POLICY");
        policy_request.company_lifecycle_policy = Some(lifecycle_policy());
        let policy_response = project_typed(policy_request);
        assert_eq!(policy_response.status, "PROJECTED");
        let policy_hash = policy_response
            .lifecycle_policy
            .as_ref()
            .map(|value| value.policy_hash.clone())
            .unwrap_or_default();
        assert_eq!(policy_hash.len(), 64);

        let state = lifecycle_state(&policy_hash);
        let mut state_request = Request::of_kind("COMPANY_LIFECYCLE_STATE");
        state_request.company_lifecycle_state = Some(state.clone());
        let state_response = project_typed(state_request);
        assert_eq!(state_response.status, "PROJECTED");
        let state_hash = state_response
            .lifecycle_state
            .as_ref()
            .map(|value| value.state_hash.clone())
            .unwrap_or_default();
        assert_eq!(state_hash.len(), 64);

        let mut snapshot_request = Request::of_kind("COMPANY_LIFECYCLE_SNAPSHOT");
        snapshot_request.company_lifecycle_snapshot =
            Some(ContractCompanyLifecycleSnapshotRequest {
                snapshot: Some(ContractCompanyLifecycleSnapshotInput {
                    states: vec![state],
                    events: Vec::new(),
                    batches: Vec::new(),
                    environment_generation: 1,
                }),
                empty: false,
            });
        let snapshot = project_typed(snapshot_request);
        assert_eq!(snapshot.status, "PROJECTED");
        assert_eq!(
            snapshot
                .lifecycle_snapshot
                .as_ref()
                .map(|value| value.states.len()),
            Some(1)
        );
        assert_eq!(
            snapshot
                .lifecycle_snapshot
                .as_ref()
                .map(|value| value.state_hash.len()),
            Some(64)
        );
    }

    #[test]
    fn economy_observations_and_classification_batch_use_single_source() {
        let commodity = ContractEconomyCommodityObservation {
            commodity_id: "Fuel".to_owned(),
            normalized_commodity_id: String::new(),
            display_name: Some("Fuel".to_owned()),
            source_quantity: None,
            tags: vec!["Energy".to_owned(), "energy".to_owned()],
            categories: vec!["Input".to_owned()],
            observation_hash: String::new(),
        };
        let mut commodity_request = Request::of_kind("ECONOMY_COMMODITY_OBSERVATION");
        commodity_request.economy_commodity_observation = Some(commodity.clone());
        let commodity_response = project_typed(commodity_request);
        let projected_commodity = commodity_response
            .commodity_observation
            .clone()
            .expect("commodity");
        assert_eq!(projected_commodity.normalized_commodity_id, "fuel");
        assert_eq!(projected_commodity.tags, vec!["energy"]);
        assert_eq!(projected_commodity.observation_hash.len(), 64);

        let industry = ContractEconomyIndustryObservation {
            market_id: "market-a".to_owned(),
            faction_id: "Faction-A".to_owned(),
            normalized_faction_id: String::new(),
            industry_id: "Refining".to_owned(),
            normalized_industry_id: String::new(),
            industry_name: Some("Refining".to_owned()),
            source_quantity: Some(2),
            kind: "INDUSTRY".to_owned(),
            operational_evidence: ContractEconomyOperationalEvidence {
                player_owned: false,
                functional: true,
                disrupted: false,
                building: false,
                upgrading: false,
                operating_npc_industry: false,
            },
            income_minor_units: Some(30_000),
            upkeep_minor_units: Some(10_000),
            disrupted_days_milli: Some(0),
            permanent_damage_minor_units: Some(100),
            restart_cost_minor_units: Some(200),
            tags: vec!["Processing".to_owned()],
            categories: vec!["Industry".to_owned()],
            commodities: vec![commodity],
            observation_hash: String::new(),
        };
        let mut industry_request = Request::of_kind("ECONOMY_INDUSTRY_OBSERVATION");
        industry_request.economy_industry_observation = Some(industry.clone());
        let industry_response = project_typed(industry_request);
        assert_eq!(industry_response.status, "PROJECTED");
        let observation = industry_response
            .industry_observation
            .clone()
            .expect("industry");
        assert_eq!(observation.normalized_industry_id, "refining");

        let key = canonicalize_economy_aggregation_key_v1(
            EconomyAggregationKindV1::FactionSector,
            "Faction-A".to_owned(),
            "refining".to_owned(),
        )
        .expect("key");
        let classification = ContractEconomySectorClassification {
            observation,
            status: "CLASSIFIED".to_owned(),
            sector: Some(ContractEconomySectorDefinition {
                sector_id: "refining".to_owned(),
                role: "PROCESSING".to_owned(),
                definition_hash: String::new(),
            }),
            selected_rule_key: Some("rule-refining".to_owned()),
            candidate_rule_keys: vec!["rule-refining".to_owned()],
            aggregation_key: aggregation_key_value(&key),
            classification_hash: String::new(),
        };
        let mut batch_request = Request::of_kind("ECONOMY_CLASSIFICATION_BATCH");
        batch_request.economy_classification_batch = Some(ContractEconomyClassificationBatch {
            results: vec![classification],
            observation_set_hash: String::new(),
            classification_hash: String::new(),
        });
        let batch_response = project_typed(batch_request);
        let batch = batch_response.classification_batch.expect("batch");
        assert_eq!(batch.results.len(), 1);
        assert_eq!(batch.observation_set_hash.len(), 64);
        assert_eq!(batch.classification_hash.len(), 64);
    }

    #[test]
    fn default_projection_policy_and_disruption_ledger_match_frozen_contracts() {
        let mut policy_request = Request::of_kind("ECONOMY_COMPANY_PROJECTION_POLICY");
        policy_request.economy_company_projection_policy =
            Some(ContractEconomyCompanyProjectionPolicyRequest {
                use_default: true,
                policy: None,
            });
        let policy = project_typed(policy_request)
            .projection_policy
            .expect("policy");
        assert_eq!(policy.policy_version, "npc-equity-operating-company-v2");
        assert_eq!(
            policy.policy_hash,
            "6635988fc7173ba7bbf3c56370965a1025a5bf94baa7e8dd595ba85c506d44e6"
        );

        let mut empty_ledger = Request::of_kind("INDUSTRY_DISRUPTION_LEDGER");
        empty_ledger.industry_disruption_ledger = Some(ContractIndustryDisruptionLedgerRequest {
            operation: "EMPTY".to_owned(),
            ledger: None,
        });
        let empty = project_typed(empty_ledger)
            .disruption_ledger
            .expect("ledger");
        assert_eq!(empty.last_game_day, -1);
        assert_eq!(empty.state_hash.len(), 64);
    }
}
