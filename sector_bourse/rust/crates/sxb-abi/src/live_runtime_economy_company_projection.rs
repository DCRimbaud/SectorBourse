//! 经济公司投影、目录选择与公司工具链接的无状态 ABI102。
//!
//! 职责：严格解析政策、分类批次、目录和公司身份，调用 `sxb-application`，并返回闭合 DTO。
//! 边界：不读取运行时句柄、游戏 API、文件或存档；所有业务规则和规范哈希由 Rust owner 产出。
//! 最近修改：2026-12-21。

use serde::{Deserialize, Serialize};
use sxb_application::{
    canonicalize_economy_company_projection_policy, create_catalog_equity_instrument_link,
    exclude_mobile_market_classifications, project_economy_company_batch_with_mobile_adjustments,
    select_unique_catalog_company_indices, EconomyCompanyCatalogSelectionFactV1,
    EconomyCompanyExclusionV1, EconomyCompanyMobileIncomeAdjustmentFactV1,
    EconomyCompanyProjectionAggregationKeyFactV1,
    EconomyCompanyProjectionClassificationBatchFactV1,
    EconomyCompanyProjectionClassificationFactV1, EconomyCompanyProjectionErrorV1,
    EconomyCompanyProjectionObservationFactV1, EconomyCompanyProjectionOperationalEvidenceFactV1,
    EconomyCompanyProjectionPolicyFactV1, EconomyCompanyProjectionPolicyV1,
    EconomyCompanyProjectionSourceV1, EconomyCompanyProjectionV1, EconomyIndustryKindV1,
    EconomyMetricAggregateV1, EquityInstrumentLinkV1, IndustryDisruptionClassificationV1,
    IndustryDisruptionObservationV1,
};
use sxb_application::{
    EconomyAggregationKindV1, EconomyClassificationStatusV1, EconomySectorRoleV1,
};
use sxb_corporate::{
    CompanyAggregationKindV1, CompanyCatalogEntryV1, CompanyCatalogOriginV1, CompanyIdentityV1,
};
use sxb_market::{InstrumentKind, InstrumentSpec, SettlementMode};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum ProjectionRequest {
    Policy {
        policy: PolicyRequest,
    },
    Project {
        classifications: ClassificationBatchRequest,
        policy: PolicyRequest,
        catalog: Vec<CatalogEntryRequest>,
        listing_game_day: i64,
        lot_size_units: i64,
        #[serde(default)]
        mobile_income_adjustments: Vec<MobileIncomeAdjustmentRequest>,
        #[serde(default)]
        mobile_market_ids: Vec<String>,
    },
    Link {
        company: CompanyIdentityRequest,
        catalog: Vec<CatalogEntryRequest>,
        listing_game_day: i64,
        lot_size_units: i64,
    },
    SelectCatalog {
        projections: Vec<SelectionRequest>,
        catalog: Vec<CatalogEntryRequest>,
    },
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct MobileIncomeAdjustmentRequest {
    pub(crate) company_id: String,
    pub(crate) extra_income_minor_units: i64,
}

fn prepare_mobile_income_adjustments(
    requests: Vec<MobileIncomeAdjustmentRequest>,
) -> Vec<EconomyCompanyMobileIncomeAdjustmentFactV1> {
    requests
        .into_iter()
        .map(|request| EconomyCompanyMobileIncomeAdjustmentFactV1 {
            company_id: request.company_id,
            extra_income_minor_units: request.extra_income_minor_units,
        })
        .collect()
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct PolicyRequest {
    policy_version: String,
    eligible_roles: Vec<String>,
    eligible_kinds: Vec<String>,
    allow_player_owned: bool,
    allow_non_functional: bool,
    allow_building: bool,
    allow_upgrading: bool,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct ClassificationBatchRequest {
    classification_hash: String,
    results: Vec<ClassificationRequest>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ClassificationRequest {
    classification_hash: String,
    status: String,
    role: String,
    aggregation_key: AggregationKeyRequest,
    observation: ObservationRequest,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct AggregationKeyRequest {
    kind: String,
    faction_id: String,
    normalized_faction_id: String,
    aggregation_identity: String,
    key_hash: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ObservationRequest {
    market_id: String,
    faction_id: String,
    normalized_faction_id: String,
    industry_id: String,
    normalized_industry_id: String,
    source_quantity: Option<i64>,
    kind: String,
    player_owned: bool,
    functional: bool,
    disrupted: bool,
    building: bool,
    upgrading: bool,
    #[serde(default = "legacy_json_anchor_default")]
    has_commodity_anchor: bool,
    income_minor_units: Option<i64>,
    upkeep_minor_units: Option<i64>,
    disrupted_days_milli: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    observation_hash: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(crate) struct CatalogEntryRequest {
    company_id: String,
    profile_id: String,
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    chinese_name: String,
    english_name: String,
    ticker: String,
    catalog_source: String,
    runtime_state: String,
    display_name_override: Option<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyIdentityRequest {
    company_id: String,
    aggregation_kind: String,
    faction_id: String,
    normalized_sector: String,
    independent_market_id: Option<String>,
    generation: i64,
    display_name_key: String,
    catalog_origin: Option<CatalogOriginRequest>,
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
struct SelectionRequest {
    company: CompanyIdentityRequest,
    income_known_sum_minor_units: i64,
    projection_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProjectionResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    policy: Option<PolicyView>,
    batch: Option<BatchView>,
    instrument_link: Option<InstrumentLinkView>,
    selected_indices: Option<Vec<i64>>,
}

impl ProjectionResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            policy: None,
            batch: None,
            instrument_link: None,
            selected_indices: None,
        }
    }

    fn policy(policy: PolicyView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "POLICY_READY",
            diagnostic_code: None,
            policy: Some(policy),
            batch: None,
            instrument_link: None,
            selected_indices: None,
        }
    }

    fn projected(batch: BatchView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            diagnostic_code: None,
            policy: None,
            batch: Some(batch),
            instrument_link: None,
            selected_indices: None,
        }
    }

    fn linked(instrument_link: InstrumentLinkView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "LINKED",
            diagnostic_code: None,
            policy: None,
            batch: None,
            instrument_link: Some(instrument_link),
            selected_indices: None,
        }
    }

    fn selected(selected_indices: Vec<i64>) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "SELECTED",
            diagnostic_code: None,
            policy: None,
            batch: None,
            instrument_link: None,
            selected_indices: Some(selected_indices),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PolicyView {
    policy_version: String,
    eligible_roles: Vec<String>,
    eligible_kinds: Vec<String>,
    allow_player_owned: bool,
    allow_non_functional: bool,
    allow_building: bool,
    allow_upgrading: bool,
    policy_hash: String,
}

impl PolicyView {
    fn from_policy(policy: &EconomyCompanyProjectionPolicyV1) -> Self {
        Self {
            policy_version: policy.policy_version().to_owned(),
            eligible_roles: policy
                .eligible_roles()
                .iter()
                .map(|role| role.as_str().to_owned())
                .collect(),
            eligible_kinds: policy
                .eligible_kinds()
                .iter()
                .map(|kind| kind.persisted_name().to_owned())
                .collect(),
            allow_player_owned: policy.allow_player_owned(),
            allow_non_functional: policy.allow_non_functional(),
            allow_building: policy.allow_building(),
            allow_upgrading: policy.allow_upgrading(),
            policy_hash: policy.policy_hash().to_owned(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct BatchView {
    input_classification_hash: String,
    input_classification_count: i64,
    policy: PolicyView,
    companies: Vec<ProjectionView>,
    exclusions: Vec<ExclusionView>,
    projection_batch_hash: String,
}

impl BatchView {
    pub(crate) fn from_batch(
        batch: &sxb_application::EconomyCompanyProjectionBatchV1,
    ) -> Result<Self, EconomyCompanyProjectionErrorV1> {
        let input_classification_count = i64::from(batch.input_classification_count);
        let companies = batch
            .companies
            .iter()
            .map(ProjectionView::try_from_projection)
            .collect::<Result<Vec<_>, _>>()?;
        let exclusions = batch
            .exclusions
            .iter()
            .map(ExclusionView::from_exclusion)
            .collect();
        Ok(Self {
            input_classification_hash: batch.input_classification_hash.clone(),
            input_classification_count,
            policy: PolicyView::from_policy(&batch.policy),
            companies,
            exclusions,
            projection_batch_hash: batch.projection_batch_hash.clone(),
        })
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProjectionView {
    company: CompanyView,
    instrument: ProjectionInstrumentView,
    aggregation_key: AggregationKeyView,
    role: &'static str,
    income: MetricView,
    upkeep: MetricView,
    disruption: MetricView,
    sources: Vec<SourceView>,
    market_ids: Vec<String>,
    source_classification_hashes: Vec<String>,
    projection_hash: String,
}

impl ProjectionView {
    fn try_from_projection(
        projection: &EconomyCompanyProjectionV1,
    ) -> Result<Self, EconomyCompanyProjectionErrorV1> {
        Ok(Self {
            company: CompanyView::try_from_company(&projection.company)?,
            instrument: ProjectionInstrumentView::try_from_instrument(&projection.instrument)?,
            aggregation_key: AggregationKeyView::from_key(&projection.aggregation_key),
            role: projection.role.as_str(),
            income: MetricView::from_metric(&projection.income),
            upkeep: MetricView::from_metric(&projection.upkeep),
            disruption: MetricView::from_metric(&projection.disruption),
            sources: projection
                .sources
                .iter()
                .map(SourceView::from_source)
                .collect(),
            market_ids: projection
                .sources
                .iter()
                .map(|source| source.market_id.clone())
                .collect::<std::collections::BTreeSet<_>>()
                .into_iter()
                .collect(),
            source_classification_hashes: projection
                .sources
                .iter()
                .map(|source| source.classification_hash.clone())
                .collect::<std::collections::BTreeSet<_>>()
                .into_iter()
                .collect(),
            projection_hash: projection.projection_hash.clone(),
        })
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AggregationKeyView {
    kind: &'static str,
    faction_id: String,
    normalized_faction_id: String,
    aggregation_identity: String,
    key_hash: String,
}

impl AggregationKeyView {
    fn from_key(key: &EconomyCompanyProjectionAggregationKeyFactV1) -> Self {
        Self {
            kind: key.kind.as_str(),
            faction_id: key.faction_id.clone(),
            normalized_faction_id: key.normalized_faction_id.clone(),
            aggregation_identity: key.aggregation_identity.clone(),
            key_hash: key.key_hash.clone(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct MetricView {
    known_sum_minor_units: i64,
    source_count: i64,
    present_source_count: i64,
    aggregate_hash: String,
    complete: bool,
}

impl MetricView {
    fn from_metric(metric: &EconomyMetricAggregateV1) -> Self {
        Self {
            known_sum_minor_units: metric.known_sum_minor_units,
            source_count: i64::from(metric.source_count),
            present_source_count: i64::from(metric.present_source_count),
            aggregate_hash: metric.aggregate_hash.clone(),
            complete: metric.present_source_count == metric.source_count,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SourceView {
    market_id: String,
    classification_hash: String,
    kind: &'static str,
    player_owned: bool,
    functional: bool,
    disrupted: bool,
    building: bool,
    upgrading: bool,
}

impl SourceView {
    fn from_source(source: &EconomyCompanyProjectionSourceV1) -> Self {
        Self {
            market_id: source.market_id.clone(),
            classification_hash: source.classification_hash.clone(),
            kind: source.kind.persisted_name(),
            player_owned: source.operational_evidence.player_owned,
            functional: source.operational_evidence.functional,
            disrupted: source.operational_evidence.disrupted,
            building: source.operational_evidence.building,
            upgrading: source.operational_evidence.upgrading,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ExclusionView {
    reason: &'static str,
    market_id: String,
    industry_id: String,
    classification_hash: String,
    aggregation_key_hash: String,
    exclusion_hash: String,
}

impl ExclusionView {
    fn from_exclusion(exclusion: &EconomyCompanyExclusionV1) -> Self {
        Self {
            reason: exclusion.reason.persisted_name(),
            market_id: exclusion.market_id.clone(),
            industry_id: exclusion.industry_id.clone(),
            classification_hash: exclusion.classification_hash.clone(),
            aggregation_key_hash: exclusion.aggregation_key_hash.clone(),
            exclusion_hash: exclusion.exclusion_hash.clone(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyView {
    company_id: String,
    aggregation_kind: &'static str,
    faction_id: String,
    normalized_sector: String,
    independent_market_id: Option<String>,
    generation: i64,
    display_name_key: String,
    catalog_origin: Option<CatalogOriginView>,
}

impl CompanyView {
    fn try_from_company(
        company: &CompanyIdentityV1,
    ) -> Result<Self, EconomyCompanyProjectionErrorV1> {
        Ok(Self {
            company_id: company.company_id().to_owned(),
            aggregation_kind: aggregation_kind_name(company.aggregation_kind()),
            faction_id: company.faction_id().to_owned(),
            normalized_sector: company.normalized_sector().to_owned(),
            independent_market_id: company.independent_market_id().map(str::to_owned),
            generation: i64::try_from(company.generation())
                .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?,
            display_name_key: company.display_name_key().to_owned(),
            catalog_origin: company.catalog_origin().map(|origin| CatalogOriginView {
                source_mod_id: origin.source_mod_id().to_owned(),
                faction_id: origin.faction_id().to_owned(),
                category_id: origin.category_id().to_owned(),
                profile_id: origin.profile_id().to_owned(),
            }),
        })
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CatalogOriginView {
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    profile_id: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProjectionInstrumentView {
    instrument_spec: InstrumentSpecView,
    listing_game_day: i64,
    link_hash: String,
}

impl ProjectionInstrumentView {
    fn try_from_instrument(
        link: &EquityInstrumentLinkV1,
    ) -> Result<Self, EconomyCompanyProjectionErrorV1> {
        Ok(Self {
            instrument_spec: InstrumentSpecView::try_from_spec(&link.instrument_spec)?,
            listing_game_day: link.listing_game_day,
            link_hash: link.link_hash.clone(),
        })
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct InstrumentLinkView {
    company: CompanyView,
    instrument_spec: InstrumentSpecView,
    listing_game_day: i64,
    link_hash: String,
}

impl InstrumentLinkView {
    pub(crate) fn try_from_link(
        link: &EquityInstrumentLinkV1,
    ) -> Result<Self, EconomyCompanyProjectionErrorV1> {
        Ok(Self {
            company: CompanyView::try_from_company(&link.company)?,
            instrument_spec: InstrumentSpecView::try_from_spec(&link.instrument_spec)?,
            listing_game_day: link.listing_game_day,
            link_hash: link.link_hash.clone(),
        })
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct InstrumentSpecView {
    schema_version: i64,
    canonical_encoding_version: i64,
    instrument_id: String,
    kind: &'static str,
    code: String,
    lot_size_units: i64,
    tick_size: i64,
    expiry_day: Option<i64>,
    settlement_mode: &'static str,
    margin_policy_id: String,
    liquidity_policy_id: String,
    display_name_key: String,
    status: &'static str,
    termination_policy_id: Option<String>,
    instrument_spec_hash: String,
}

impl InstrumentSpecView {
    fn try_from_spec(spec: &InstrumentSpec) -> Result<Self, EconomyCompanyProjectionErrorV1> {
        Ok(Self {
            schema_version: i64::from(spec.schema_version()),
            canonical_encoding_version: i64::from(spec.canonical_encoding_version()),
            instrument_id: spec.instrument_id().to_owned(),
            kind: instrument_kind_name(spec.kind()),
            code: spec.code().to_owned(),
            lot_size_units: spec.lot_size_units().units(),
            tick_size: spec.tick_size().raw(),
            expiry_day: spec
                .expiry_day()
                .map(i64::try_from)
                .transpose()
                .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?,
            settlement_mode: settlement_mode_name(spec.settlement_mode()),
            margin_policy_id: spec.margin_policy_id().to_owned(),
            liquidity_policy_id: spec.liquidity_policy_id().to_owned(),
            display_name_key: spec.display_name_key().to_owned(),
            status: spec.status().persisted_name(),
            termination_policy_id: spec.termination_policy_id().map(str::to_owned),
            instrument_spec_hash: spec.instrument_spec_hash().to_owned(),
        })
    }
}

fn evaluate_typed(request: ProjectionRequest) -> ProjectionResponse {
    let serialize = |value: ProjectionResponse| value;
    match evaluate(request) {
        Ok(response) => serialize(response),
        Err(error) => serialize(ProjectionResponse::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(ProjectionResponse::invalid(
            "SXB-EQUITY-PROJECTION-CAPACITY",
        ));
    }
    let request: ProjectionRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize(ProjectionResponse::invalid("SXB-EQUITY-PROJECTION-REQUEST"));
        }
    };
    match evaluate(request) {
        Ok(response) => serialize(response),
        Err(error) => serialize(ProjectionResponse::invalid(error.diagnostic_code())),
    }
}

fn evaluate(
    request: ProjectionRequest,
) -> Result<ProjectionResponse, EconomyCompanyProjectionErrorV1> {
    match request {
        ProjectionRequest::Policy { policy } => {
            let fact = prepare_policy(policy)?;
            let canonical = canonicalize_economy_company_projection_policy(&fact)?;
            Ok(ProjectionResponse::policy(PolicyView::from_policy(
                &canonical,
            )))
        }
        ProjectionRequest::Project {
            classifications,
            policy,
            catalog,
            listing_game_day,
            lot_size_units,
            mobile_income_adjustments,
            mobile_market_ids,
        } => {
            let classifications = exclude_mobile_market_classifications(
                &prepare_classification_batch(classifications)?,
                &mobile_market_ids,
            )
            .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
            let policy = prepare_policy(policy)?;
            let catalog = prepare_catalog(catalog)?;
            let mobile_income_adjustments =
                prepare_mobile_income_adjustments(mobile_income_adjustments);
            let batch = project_economy_company_batch_with_mobile_adjustments(
                &classifications,
                &policy,
                &catalog,
                listing_game_day,
                lot_size_units,
                &mobile_income_adjustments,
            )?;
            Ok(ProjectionResponse::projected(BatchView::from_batch(
                &batch,
            )?))
        }
        ProjectionRequest::Link {
            company,
            catalog,
            listing_game_day,
            lot_size_units,
        } => {
            let company = prepare_company(company)?;
            let catalog = prepare_catalog(catalog)?;
            let link = create_catalog_equity_instrument_link(
                &company,
                &catalog,
                listing_game_day,
                lot_size_units,
            )?;
            Ok(ProjectionResponse::linked(
                InstrumentLinkView::try_from_link(&link)?,
            ))
        }
        ProjectionRequest::SelectCatalog {
            projections,
            catalog,
        } => {
            let mut facts = Vec::with_capacity(projections.len());
            for projection in projections {
                facts.push(EconomyCompanyCatalogSelectionFactV1 {
                    company: prepare_company(projection.company)?,
                    income_known_sum_minor_units: projection.income_known_sum_minor_units,
                    projection_hash: projection.projection_hash,
                });
            }
            let catalog = prepare_catalog(catalog)?;
            let selected = select_unique_catalog_company_indices(&facts, &catalog)?;
            let selected = selected
                .into_iter()
                .map(|index| {
                    i64::try_from(index).map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)
                })
                .collect::<Result<Vec<_>, _>>()?;
            Ok(ProjectionResponse::selected(selected))
        }
    }
}

pub(crate) fn prepare_policy(
    request: PolicyRequest,
) -> Result<EconomyCompanyProjectionPolicyFactV1, EconomyCompanyProjectionErrorV1> {
    let eligible_roles = request
        .eligible_roles
        .into_iter()
        .map(|value| {
            EconomySectorRoleV1::from_name(&value)
                .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)
        })
        .collect::<Result<Vec<_>, _>>()?;
    let eligible_kinds = request
        .eligible_kinds
        .into_iter()
        .map(|value| parse_industry_kind(&value))
        .collect::<Result<Vec<_>, _>>()?;
    Ok(EconomyCompanyProjectionPolicyFactV1 {
        policy_version: request.policy_version,
        eligible_roles,
        eligible_kinds,
        allow_player_owned: request.allow_player_owned,
        allow_non_functional: request.allow_non_functional,
        allow_building: request.allow_building,
        allow_upgrading: request.allow_upgrading,
    })
}

pub(crate) fn prepare_classification_batch_with_disruptions(
    request: ClassificationBatchRequest,
) -> Result<
    (
        EconomyCompanyProjectionClassificationBatchFactV1,
        Vec<IndustryDisruptionClassificationV1>,
    ),
    EconomyCompanyProjectionErrorV1,
> {
    let mut results = Vec::with_capacity(request.results.len());
    let mut disruptions = Vec::with_capacity(request.results.len());
    for result in request.results {
        let (fact, disruption) = prepare_classification(result)?;
        results.push(fact);
        disruptions.push(disruption);
    }
    Ok((
        EconomyCompanyProjectionClassificationBatchFactV1 {
            classification_hash: request.classification_hash,
            results,
        },
        disruptions,
    ))
}

fn prepare_classification_batch(
    request: ClassificationBatchRequest,
) -> Result<EconomyCompanyProjectionClassificationBatchFactV1, EconomyCompanyProjectionErrorV1> {
    prepare_classification_batch_with_disruptions(request).map(|(batch, _)| batch)
}

fn prepare_classification(
    request: ClassificationRequest,
) -> Result<
    (
        EconomyCompanyProjectionClassificationFactV1,
        IndustryDisruptionClassificationV1,
    ),
    EconomyCompanyProjectionErrorV1,
> {
    let status = match request.status.as_str() {
        "CLASSIFIED" => EconomyClassificationStatusV1::Classified,
        "UNCLASSIFIED" => EconomyClassificationStatusV1::Unclassified,
        "CONFLICT" => EconomyClassificationStatusV1::Conflict,
        _ => return Err(EconomyCompanyProjectionErrorV1::InvalidInput),
    };
    let role = EconomySectorRoleV1::from_name(&request.role)
        .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;
    let aggregation_kind = match request.aggregation_key.kind.as_str() {
        "FACTION_SECTOR" => EconomyAggregationKindV1::FactionSector,
        "FACTION_UNCLASSIFIED_INDUSTRY" => EconomyAggregationKindV1::FactionUnclassifiedIndustry,
        _ => return Err(EconomyCompanyProjectionErrorV1::InvalidInput),
    };
    let observation = request.observation;
    let disruption_observation = IndustryDisruptionObservationV1 {
        market_id: observation.market_id.clone(),
        industry_id: observation.industry_id.clone(),
        monthly_income_minor_units: observation.income_minor_units,
        remaining_disrupted_days_milli: observation.disrupted_days_milli,
        permanent_damage_minor_units: observation.permanent_damage_minor_units,
        restart_cost_minor_units: observation.restart_cost_minor_units,
        functional: observation.functional,
        disrupted: observation.disrupted,
    };
    let classification_hash = request.classification_hash;
    Ok((
        EconomyCompanyProjectionClassificationFactV1 {
            classification_hash: classification_hash.clone(),
            status,
            role,
            aggregation_key: EconomyCompanyProjectionAggregationKeyFactV1 {
                kind: aggregation_kind,
                faction_id: request.aggregation_key.faction_id,
                normalized_faction_id: request.aggregation_key.normalized_faction_id,
                aggregation_identity: request.aggregation_key.aggregation_identity,
                key_hash: request.aggregation_key.key_hash,
            },
            observation: EconomyCompanyProjectionObservationFactV1 {
                market_id: observation.market_id,
                faction_id: observation.faction_id,
                normalized_faction_id: observation.normalized_faction_id,
                industry_id: observation.industry_id,
                normalized_industry_id: observation.normalized_industry_id,
                source_quantity: observation.source_quantity,
                kind: parse_industry_kind(&observation.kind)?,
                operational_evidence: EconomyCompanyProjectionOperationalEvidenceFactV1 {
                    player_owned: observation.player_owned,
                    functional: observation.functional,
                    disrupted: observation.disrupted,
                    building: observation.building,
                    upgrading: observation.upgrading,
                },
                has_commodity_anchor: observation.has_commodity_anchor,
                income_minor_units: observation.income_minor_units,
                upkeep_minor_units: observation.upkeep_minor_units,
                disrupted_days_milli: observation.disrupted_days_milli,
                observation_hash: observation.observation_hash,
            },
        },
        IndustryDisruptionClassificationV1 {
            classification_hash,
            observation: disruption_observation,
        },
    ))
}

fn legacy_json_anchor_default() -> bool {
    // 旧 JSON 入口只服务历史测试夹具；生产 typed wire 总是显式携带该字段且缺省为 false。
    true
}

pub(crate) fn prepare_catalog(
    request: Vec<CatalogEntryRequest>,
) -> Result<Vec<CompanyCatalogEntryV1>, EconomyCompanyProjectionErrorV1> {
    request
        .into_iter()
        .map(|entry| {
            let parsed = CompanyCatalogEntryV1::new(
                entry.company_id,
                entry.profile_id,
                entry.source_mod_id,
                entry.faction_id,
                entry.category_id,
                entry.chinese_name,
                entry.english_name,
                entry.ticker,
                entry.catalog_source,
                entry.runtime_state,
            )
            .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
            parsed
                .with_display_name_override(entry.display_name_override)
                .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)
        })
        .collect()
}

fn prepare_company(
    request: CompanyIdentityRequest,
) -> Result<CompanyIdentityV1, EconomyCompanyProjectionErrorV1> {
    let expected_company_id = request.company_id.clone();
    let expected_faction_id = request.faction_id.clone();
    let generation = u64::try_from(request.generation)
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
    let aggregation_kind = match request.aggregation_kind.as_str() {
        "FACTION_SECTOR_CONSORTIUM" => CompanyAggregationKindV1::FactionSectorConsortium,
        "INDEPENDENT_MARKET_COMPANY" => CompanyAggregationKindV1::IndependentMarketCompany,
        "CATALOG_PORTABLE_COMPANY" => CompanyAggregationKindV1::CatalogPortableCompany,
        _ => return Err(EconomyCompanyProjectionErrorV1::InvalidInput),
    };
    let identity = if aggregation_kind == CompanyAggregationKindV1::CatalogPortableCompany {
        if request.independent_market_id.is_some() {
            return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
        }
        let origin = request
            .catalog_origin
            .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;
        let origin = CompanyCatalogOriginV1::new(
            origin.source_mod_id,
            origin.faction_id,
            origin.category_id,
            origin.profile_id,
        )
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
        CompanyIdentityV1::from_catalog(
            origin,
            request.normalized_sector,
            generation,
            request.display_name_key,
        )
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?
    } else {
        if request.catalog_origin.is_some() {
            return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
        }
        CompanyIdentityV1::new(
            aggregation_kind,
            request.faction_id,
            request.normalized_sector,
            request.independent_market_id,
            generation,
            request.display_name_key,
        )
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?
    };
    if identity.company_id() != expected_company_id || identity.faction_id() != expected_faction_id
    {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    Ok(identity)
}

fn parse_industry_kind(
    value: &str,
) -> Result<EconomyIndustryKindV1, EconomyCompanyProjectionErrorV1> {
    match value {
        "INDUSTRY" => Ok(EconomyIndustryKindV1::Industry),
        "STRUCTURE" => Ok(EconomyIndustryKindV1::Structure),
        "OTHER" => Ok(EconomyIndustryKindV1::Other),
        "UNKNOWN" => Ok(EconomyIndustryKindV1::Unknown),
        _ => Err(EconomyCompanyProjectionErrorV1::InvalidInput),
    }
}

fn aggregation_kind_name(kind: CompanyAggregationKindV1) -> &'static str {
    match kind {
        CompanyAggregationKindV1::FactionSectorConsortium => "FACTION_SECTOR_CONSORTIUM",
        CompanyAggregationKindV1::IndependentMarketCompany => "INDEPENDENT_MARKET_COMPANY",
        CompanyAggregationKindV1::CatalogPortableCompany => "CATALOG_PORTABLE_COMPANY",
    }
}

fn instrument_kind_name(kind: InstrumentKind) -> &'static str {
    match kind {
        InstrumentKind::Stock => "STOCK",
        InstrumentKind::Index => "INDEX",
    }
}

fn settlement_mode_name(mode: SettlementMode) -> &'static str {
    match mode {
        SettlementMode::None => "NONE",
        SettlementMode::CashOnly => "CASH_ONLY",
        SettlementMode::MarketThenCash => "MARKET_THEN_CASH",
    }
}

#[cfg(test)]
fn serialize(response: ProjectionResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-EQUITY-PROJECTION-SERIALIZE\",\"policy\":null,\"batch\":null,\"instrumentLink\":null,\"selectedIndices\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_economy_company_projection.rs
#[path = "wire_generated/live_runtime_economy_company_projection.rs"]
mod _sxb_wire_generated_live_runtime_economy_company_projection;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_economy_company_projection::*;
// @sxb-wire-bindings-end live_runtime_economy_company_projection.rs

#[cfg(test)]
mod tests {
    use super::evaluate_json;
    use serde_json::Value;

    const FIXTURE: &str =
        include_str!("../../../fixtures/equity/economy-company-projection-v1.properties");

    fn value(key: &str) -> Result<&'static str, String> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}"))
    }

    fn policy_json() -> &'static str {
        r#"{"policyVersion":"npc-equity-operating-company-v2","eligibleRoles":["PRODUCTIVE","PROCESSING","MANUFACTURING","LOGISTICS","SERVICES","RESEARCH","FINANCE"],"eligibleKinds":["INDUSTRY"],"allowPlayerOwned":true,"allowNonFunctional":false,"allowBuilding":false,"allowUpgrading":false}"#
    }

    fn policy_request() -> String {
        format!(r#"{{"operation":"POLICY","policy":{}}}"#, policy_json())
    }

    #[test]
    fn policy_request_returns_frozen_hash_and_normalized_sets(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let response: Value = serde_json::from_str(&evaluate_json(&policy_request()))?;
        assert_eq!(response["status"], "POLICY_READY");
        assert_eq!(
            response["policy"]["policyHash"],
            value("DefaultPolicyHash")?
        );
        assert_eq!(response["policy"]["eligibleRoles"][0], "PRODUCTIVE");
        assert_eq!(response["policy"]["eligibleRoles"][6], "FINANCE");
        Ok(())
    }

    #[test]
    fn aggregate_request_returns_frozen_hashes_and_closed_batch(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let response: Value = serde_json::from_str(&evaluate_json(&aggregate_request()))?;
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(
            response["batch"]["projectionBatchHash"],
            value("Aggregate.BatchHash")?
        );
        assert_eq!(
            response["batch"]["companies"][0]["projectionHash"],
            value("Aggregate.ProjectionHash")?
        );
        assert_eq!(
            response["batch"]["companies"][0]["company"]["companyId"],
            value("Aggregate.CompanyId")?
        );
        assert_eq!(
            response["batch"]["companies"][0]["instrument"]["linkHash"],
            value("Aggregate.LinkHash")?
        );
        assert_eq!(
            response["batch"]["exclusions"][0]["exclusionHash"],
            "7a40ab3e49a07e328125e6feafed0b556d5b78104b7dc0245e4cd1f5fe6a0160"
        );
        Ok(())
    }

    #[test]
    fn mobile_market_filter_and_income_adjustment_share_one_projection_boundary(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let filtered = aggregate_request().replace(
            "\"operation\":\"PROJECT\",",
            "\"operation\":\"PROJECT\",\"mobileMarketIds\":[\"market-a\"],",
        );
        let response: Value = serde_json::from_str(&evaluate_json(&filtered))?;
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(response["batch"]["inputClassificationCount"], 3);
        let companies = response["batch"]["companies"]
            .as_array()
            .ok_or("projection companies are missing")?;
        assert_eq!(1, companies.len());
        assert!(companies[0]["marketIds"]
            .as_array()
            .ok_or("projection marketIds are missing")?
            .iter()
            .all(|value| value != "market-a"));
        let fixed_income = companies[0]["income"]["knownSumMinorUnits"]
            .as_i64()
            .ok_or("projection income is missing")?;

        let company_id = value("Aggregate.CompanyId")?;
        let requested = i64::MAX / 4;
        let adjusted = filtered.replace(
            "\"listingGameDay\"",
            &format!(
                "\"mobileIncomeAdjustments\":[{{\"companyId\":\"{company_id}\",\"extraIncomeMinorUnits\":{requested}}}],\"listingGameDay\""
            ),
        );
        let response: Value = serde_json::from_str(&evaluate_json(&adjusted))?;
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(
            response["batch"]["companies"][0]["income"]["knownSumMinorUnits"],
            fixed_income
                + fixed_income / 1_000_000 * 350_000
                + fixed_income % 1_000_000 * 350_000 / 1_000_000
        );
        assert_eq!(
            response["batch"]["companies"][0]["income"]["sourceCount"],
            1
        );
        Ok(())
    }

    #[test]
    fn overflow_returns_stable_diagnostic_without_payload() -> Result<(), Box<dyn std::error::Error>>
    {
        let response: Value = serde_json::from_str(&evaluate_json(&overflow_request()))?;
        assert_eq!(response["status"], "INVALID_INPUT");
        assert_eq!(response["diagnosticCode"], value("OverflowDiagnostic")?);
        assert!(response["batch"].is_null());
        Ok(())
    }

    #[test]
    fn malformed_or_unknown_fields_fail_closed() -> Result<(), Box<dyn std::error::Error>> {
        let response: Value =
            serde_json::from_str(&evaluate_json(r#"{"operation":"POLICY","extra":true}"#))?;
        assert_eq!(response["diagnosticCode"], "SXB-EQUITY-PROJECTION-REQUEST");
        assert_eq!(response["status"], "INVALID_INPUT");
        assert!(response["policy"].is_null());
        Ok(())
    }

    fn aggregate_request() -> String {
        format!(
            r#"{{"operation":"PROJECT","classifications":{{"classificationHash":"{}","results":[{},{},{},{}]}},"policy":{},"catalog":[],"listingGameDay":12,"lotSizeUnits":1}}"#,
            value("Aggregate.InputHash").unwrap_or(""),
            aggregate_classification(
                "20cf500e45af506b9290f02153f54e7c179181df95f76472e7b2d6acff75eedf",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "db5e7177032cc7c5b0e558c3fca328f7a62a7cddaf2e3687b0ab6937661ef80c",
                "MANUFACTURING",
                "FACTION_SECTOR",
                "manufacturing",
                "Hegemony",
                "market-a",
                "heavy-industry",
                "INDUSTRY",
                "false,true,false,false,false",
                "100,20,0"
            ),
            aggregate_classification(
                "f4ae895123d72c305606c802082de9f63bccf357601837dd82686d4735ad8f48",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "fe0c92648083c5d8a32dfca080995c3a772139ef39b6071a2493c7839202481e",
                "MANUFACTURING",
                "FACTION_SECTOR",
                "manufacturing",
                "Hegemony",
                "market-b",
                "orbital-works",
                "INDUSTRY",
                "false,true,false,false,false",
                "250,null,500"
            ),
            aggregate_classification(
                "f207ba47b618e0fa530217cf1a771280a0b1525b9b325f501b53d8fb7705ca3d",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "83a9a8e535ffd11068d9fb17d7e7fe08e83c523b05be37577d83eb76396a5c48",
                "MANUFACTURING",
                "FACTION_SECTOR",
                "manufacturing",
                "Hegemony",
                "market-c",
                "station-structure",
                "STRUCTURE",
                "false,true,false,false,false",
                "999,999,999"
            ),
            aggregate_classification(
                "2333b8ae3dfe2a19b2512f7317f53b83df2c3509d1705a9565d4e9b03a17b26a",
                "139df5eb498fb2048c718eb059ad15eea1eb64b5b63d11e3535c5a8f5f2bdf03",
                "30b8d2ce3eb50c60f0d01542347b5d5486298c954eb7f12e0f177bbc67bc3949",
                "UNCLASSIFIED",
                "FACTION_UNCLASSIFIED_INDUSTRY",
                "unknown-workshop",
                "Hegemony",
                "market-d",
                "unknown-workshop",
                "INDUSTRY",
                "false,true,false,false,false",
                "null,null,null"
            ),
            policy_json()
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn aggregate_classification(
        observation_hash: &str,
        key_hash: &str,
        classification_hash: &str,
        role: &str,
        aggregation_kind: &str,
        aggregation_identity: &str,
        faction: &str,
        market_id: &str,
        industry_id: &str,
        kind: &str,
        flags: &str,
        metrics: &str,
    ) -> String {
        let flag_parts: Vec<&str> = flags.split(',').collect();
        let metric_parts: Vec<&str> = metrics.split(',').collect();
        format!(
            r#"{{"classificationHash":"{classification_hash}","status":"{}","role":"{role}","aggregationKey":{{"kind":"{aggregation_kind}","factionId":"{faction}","normalizedFactionId":"{}","aggregationIdentity":"{aggregation_identity}","keyHash":"{key_hash}"}},"observation":{{"marketId":"{market_id}","factionId":"{faction}","normalizedFactionId":"{}","industryId":"{industry_id}","normalizedIndustryId":"{}","sourceQuantity":null,"kind":"{kind}","playerOwned":{},"functional":{},"disrupted":{},"building":{},"upgrading":{},"incomeMinorUnits":{},"upkeepMinorUnits":{},"disruptedDaysMilli":{},"observationHash":"{observation_hash}"}}}}"#,
            if aggregation_kind == "FACTION_SECTOR" {
                "CLASSIFIED"
            } else {
                "UNCLASSIFIED"
            },
            faction.to_lowercase(),
            faction.to_lowercase(),
            industry_id.to_lowercase(),
            flag_parts.first().copied().unwrap_or("false"),
            flag_parts.get(1).copied().unwrap_or("false"),
            flag_parts.get(2).copied().unwrap_or("false"),
            flag_parts.get(3).copied().unwrap_or("false"),
            flag_parts.get(4).copied().unwrap_or("false"),
            metric_parts.first().copied().unwrap_or("null"),
            metric_parts.get(1).copied().unwrap_or("null"),
            metric_parts.get(2).copied().unwrap_or("null"),
        )
    }

    fn overflow_request() -> String {
        format!(
            r#"{{"operation":"PROJECT","classifications":{{"classificationHash":"eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee","results":[{},{}]}},"policy":{},"catalog":[],"listingGameDay":12,"lotSizeUnits":1}}"#,
            aggregate_classification(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                "MANUFACTURING",
                "FACTION_SECTOR",
                "manufacturing",
                "Hegemony",
                "market-a",
                "factory-a",
                "INDUSTRY",
                "false,true,false,false,false",
                "9223372036854775807,0,0"
            ),
            aggregate_classification(
                "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
                "MANUFACTURING",
                "FACTION_SECTOR",
                "manufacturing",
                "Hegemony",
                "market-b",
                "factory-b",
                "INDUSTRY",
                "false,true,false,false,false",
                "1,0,0"
            ),
            policy_json()
        )
    }
}
