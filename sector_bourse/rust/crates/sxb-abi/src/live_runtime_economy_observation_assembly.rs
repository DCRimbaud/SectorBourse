//! 经济分类、游戏观察来源哈希/停产证据合并与公司日观察装配的无状态 ABI138。
//!
//! 职责：严格解析原始市场、已分类批次、完整性计数、公司覆盖、目录、投影政策与可选启动 fallback，
//! 并批量投影六类游戏观察来源哈希与逐工业停产证据；调用 `sxb-application` 单入口，返回分类批次、
//! 来源投影或 ABI117/ABI114 可直接消费的公司日观察对象。
//! 边界：只接受 handle 0，不读取 live handle、游戏 API、文件或持久化状态。
//! 失败语义：未知、重复、缺失、错误类型或显式空值违反协议时返回稳定诊断，不返回半成品。

use super::live_runtime_handle::economy_company_projection::{
    prepare_catalog as prepare_projection_catalog, prepare_classification_batch_with_disruptions,
    prepare_policy as prepare_projection_policy,
    CatalogEntryRequest as ProjectionCatalogEntryRequest,
    ClassificationBatchRequest as ProjectionClassificationBatchRequest,
    PolicyRequest as ProjectionPolicyRequest,
};
use serde::{Deserialize, Deserializer, Serialize};
use sxb_application::{
    assemble_economy_company_day_initialization_with_mobile_markets,
    assemble_economy_company_day_observation_from_classification_with_mobile_markets,
    canonicalize_economy_sector_definition_v1, classify_economy_market_observations,
    project_game_observation_sources_v1, EconomyCompanyBootstrapFallbackFactV1,
    EconomyCompanyCoverageFactV1, EconomyCompanyDayObservationAssemblyV1,
    EconomyCompanyProjectionPolicyFactV1, EconomyHostCommodityObservationV1,
    EconomyHostIndustryObservationV1, EconomyHostMarketObservationV1, EconomyIndustryKindV1,
    EconomyObservationCompletenessFactV1, EconomySectorClassificationBatchProjectionV1,
    EconomySectorClassificationResultProjectionV1, EconomySectorRoleV1,
    FallbackCompanyObservationIdentityFactV1, GameCommodityObservationSourceV1,
    GameIndustryObservationSourceV1, GameMarketConditionObservationSourceV1,
    GameMarketObservationSourceV1, GameObservationSourcesProjectionV1, GameObservationSourcesV1,
    GamePriceUpdateObservationSourceV1, GamePriceUpdateStateV1, GamePublicEventObservationSourceV1,
    IndustryDisruptionEvidenceSourceOutcomeV1, IndustryDisruptionEvidenceSourceV1,
};
use sxb_corporate::{
    encode_company_catalog_binary, CompanyAggregationKindV1, CompanyCatalogEntryV1,
    CompanyLifecyclePolicyV1, CompanyMarketObservationV1, CompanyObservationBatchV1,
    CompanyScanStatus,
};

const SCHEMA_VERSION: u32 = 1;
const REQUEST_DIAGNOSTIC: &str = "SXB-ECONOMY-OBSERVATION-REQUEST";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-ECONOMY-OBSERVATION-CAPACITY";
const INPUT_DIAGNOSTIC: &str = "SXB-ECONOMY-OBSERVATION-INPUT";
const SERIALIZE_DIAGNOSTIC: &str = "SXB-ECONOMY-OBSERVATION-SERIALIZE";

#[derive(Clone, Copy, Debug)]
struct PresentNullable<T>(Option<T>);

fn deserialize_present_nullable<'de, D, T>(
    deserializer: D,
) -> Result<Option<PresentNullable<T>>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<T>::deserialize(deserializer).map(|value| Some(PresentNullable(value)))
}

fn required_nullable<T>(value: Option<PresentNullable<T>>) -> Result<Option<T>, &'static str> {
    value.map(|present| present.0).ok_or(REQUEST_DIAGNOSTIC)
}

#[derive(Debug, Deserialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum Request {
    ClassifyMarkets {
        markets: Vec<MarketRequest>,
    },
    AssembleCompanyDayObservation {
        game_day: i64,
        observation: ObservationRequest,
        classification: ProjectionClassificationBatchRequest,
        company_states: Vec<CompanyStateRequest>,
        catalog: Vec<CatalogEntryRequest>,
        projection_policy: PolicyRequest,
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        shutdown_ledger_last_game_day: Option<PresentNullable<i64>>,
        #[serde(default)]
        mobile_market_ids: Vec<String>,
    },
    AssembleCompanyDayInitialization {
        game_day: i64,
        observation: CompletenessRequest,
        classification: ProjectionClassificationBatchRequest,
        catalog: Vec<ProjectionCatalogEntryRequest>,
        projection_policy: ProjectionPolicyRequest,
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        bootstrap_fallback: Option<PresentNullable<BootstrapFallbackRequest>>,
        #[serde(default)]
        mobile_market_ids: Vec<String>,
    },
    ProjectObservationSources {
        industries: Vec<ObservationIndustryRequest>,
        commodities: Vec<ObservationCommodityRequest>,
        conditions: Vec<ObservationConditionRequest>,
        price_updates: Vec<ObservationPriceUpdateRequest>,
        events: Vec<ObservationEventRequest>,
        markets: Vec<ObservationMarketRequest>,
    },
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ObservationRequest {
    visible_market_count: u32,
    failed_market_count: u32,
    failed_industry_count: u32,
    failed_commodity_count: u32,
    markets: Vec<MarketRequest>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompletenessRequest {
    visible_market_count: u32,
    failed_market_count: u32,
    failed_industry_count: u32,
    failed_commodity_count: u32,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarketRequest {
    market_id: String,
    faction_id: String,
    player_owned: bool,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    industry_income_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    gross_income_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    net_income_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    export_income_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    industry_upkeep_minor_units: Option<PresentNullable<i64>>,
    industries: Vec<IndustryRequest>,
    commodities: Vec<CommodityRequest>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct IndustryRequest {
    id: String,
    display_name: String,
    industry: bool,
    structure: bool,
    other: bool,
    functional: bool,
    disrupted: bool,
    building: bool,
    upgrading: bool,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    income_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    upkeep_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    disrupted_days_milli: Option<PresentNullable<i64>>,
    tags: Vec<String>,
    supply_commodity_ids: Vec<String>,
    demand_commodity_ids: Vec<String>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    permanent_damage_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    restart_cost_minor_units: Option<PresentNullable<i64>>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityRequest {
    id: String,
    #[serde(default)]
    source_mod_id: String,
    #[serde(default)]
    demand_class: String,
    display_name: String,
    tags: Vec<String>,
    #[serde(default)]
    illegal: bool,
    #[serde(default)]
    supply_legal: bool,
    #[serde(default)]
    demand_legal: bool,
    available_units: i32,
    max_supply_units: i32,
    max_demand_units: i32,
    base_price_raw: i64,
    supply_price_raw: i64,
    demand_price_raw: i64,
    export_income: i32,
    demand_value: i32,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyStateRequest {
    aggregation_kind: String,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    independent_market_id: Option<PresentNullable<String>>,
    covered_market_ids: Vec<String>,
    missing_market_ids: Vec<String>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CatalogEntryRequest {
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
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    display_name_override: Option<PresentNullable<String>>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PolicyRequest {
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
struct BootstrapFallbackCompanyRequest {
    aggregation_kind: String,
    faction_id: String,
    normalized_sector: String,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    independent_market_id: Option<PresentNullable<String>>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BootstrapFallbackRequest {
    company: BootstrapFallbackCompanyRequest,
    market_id: String,
    source_evidence_hash: String,
    player_owned: bool,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ObservationIndustryRequest {
    id: String,
    source_mod_id: String,
    tags: Vec<String>,
    industry: bool,
    structure: bool,
    other: bool,
    functional: bool,
    disrupted: bool,
    building: bool,
    upgrading: bool,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    income_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    upkeep_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    disrupted_days_milli: Option<PresentNullable<i64>>,
    supply_commodity_ids: Vec<String>,
    demand_commodity_ids: Vec<String>,
    evidence_sources: Vec<ObservationEvidenceSourceRequest>,
}

#[derive(Debug, Deserialize)]
#[serde(
    tag = "status",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum ObservationEvidenceSourceRequest {
    Value {
        source_id: String,
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        permanent_damage_minor_units: Option<PresentNullable<i64>>,
        #[serde(default, deserialize_with = "deserialize_present_nullable")]
        restart_cost_minor_units: Option<PresentNullable<i64>>,
    },
    Unavailable {
        source_id: String,
    },
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ObservationCommodityRequest {
    id: String,
    source_mod_id: String,
    tags: Vec<String>,
    available_units: i32,
    max_supply_units: i32,
    max_demand_units: i32,
    stockpile_units: i64,
    base_price_raw: i64,
    supply_price_raw: i64,
    demand_price_raw: i64,
    export_income: i32,
    demand_value: i32,
    deficit_units: i32,
    excess_units: i32,
    illegal: bool,
    supply_legal: bool,
    demand_legal: bool,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    export_market_share_ppm: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    market_value_share_ppm: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    max_export_global: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    max_export_for_faction: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    market_value_raw: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    market_value_outside_faction_raw: Option<PresentNullable<i64>>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ObservationConditionRequest {
    condition_id: String,
    instance_id: String,
    source_mod_id: String,
    related_commodity_ids: Vec<String>,
    tags: Vec<String>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ObservationPriceUpdateRequest {
    market_id: String,
    commodity_id: String,
    state: String,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    supply_price_raw: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    demand_price_raw: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    demand_raw: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    available_raw: Option<PresentNullable<i64>>,
    timestamp: i64,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ObservationEventRequest {
    event_type: String,
    event_id: String,
    stage: String,
    market_id: String,
    faction_id: String,
    related_commodity_ids: Vec<String>,
    price_updates: Vec<ObservationPriceUpdateRequest>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ObservationMarketRequest {
    market_id: String,
    faction_id: String,
    size: i32,
    player_owned: bool,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    stability_milli: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    net_income_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    gross_income_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    export_income_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    industry_income_minor_units: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    industry_upkeep_minor_units: Option<PresentNullable<i64>>,
    tags: Vec<String>,
    industry_ids: Vec<String>,
    industry_refs: Vec<u32>,
    commodity_refs: Vec<u32>,
    condition_refs: Vec<u32>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    classification: Option<ClassificationBatchView>,
    company_day_observation: Option<CompanyDayObservationView>,
    #[serde(skip_serializing_if = "Option::is_none")]
    source_projection: Option<SourceProjectionView>,
}

impl Response {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            classification: None,
            company_day_observation: None,
            source_projection: None,
        }
    }

    fn classified(classification: ClassificationBatchView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "CLASSIFIED",
            diagnostic_code: None,
            classification: Some(classification),
            company_day_observation: None,
            source_projection: None,
        }
    }

    fn assembled(observation: CompanyDayObservationView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "ASSEMBLED",
            diagnostic_code: None,
            classification: None,
            company_day_observation: Some(observation),
            source_projection: None,
        }
    }

    fn initialized(observation: CompanyDayObservationView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INITIALIZED",
            diagnostic_code: None,
            classification: None,
            company_day_observation: Some(observation),
            source_projection: None,
        }
    }

    fn projected(projection: SourceProjectionView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            diagnostic_code: None,
            classification: None,
            company_day_observation: None,
            source_projection: Some(projection),
        }
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct SourceProjectionView {
    industries: Vec<ProjectedIndustryView>,
    commodities: Vec<ProjectedHashView>,
    conditions: Vec<ProjectedHashView>,
    price_updates: Vec<ProjectedHashView>,
    events: Vec<ProjectedHashView>,
    markets: Vec<ProjectedHashView>,
}

impl SourceProjectionView {
    fn from_projection(projection: GameObservationSourcesProjectionV1) -> Self {
        Self {
            industries: projection
                .industries
                .into_iter()
                .map(|industry| ProjectedIndustryView {
                    source_hash: industry.source_hash,
                    permanent_damage_minor_units: industry.evidence.permanent_damage_minor_units,
                    restart_cost_minor_units: industry.evidence.restart_cost_minor_units,
                })
                .collect(),
            commodities: projection
                .commodities
                .into_iter()
                .map(|item| ProjectedHashView {
                    source_hash: item.source_hash,
                })
                .collect(),
            conditions: projection
                .conditions
                .into_iter()
                .map(|item| ProjectedHashView {
                    source_hash: item.source_hash,
                })
                .collect(),
            price_updates: projection
                .price_updates
                .into_iter()
                .map(|item| ProjectedHashView {
                    source_hash: item.source_hash,
                })
                .collect(),
            events: projection
                .events
                .into_iter()
                .map(|item| ProjectedHashView {
                    source_hash: item.source_hash,
                })
                .collect(),
            markets: projection
                .markets
                .into_iter()
                .map(|item| ProjectedHashView {
                    source_hash: item.source_hash,
                })
                .collect(),
        }
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ProjectedIndustryView {
    source_hash: String,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ProjectedHashView {
    source_hash: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ClassificationBatchView {
    observation_set_hash: String,
    classification_hash: String,
    results: Vec<ClassificationResultView>,
}

impl ClassificationBatchView {
    fn try_from_batch(
        batch: EconomySectorClassificationBatchProjectionV1,
    ) -> Result<Self, &'static str> {
        let results = batch
            .results
            .into_iter()
            .map(ClassificationResultView::try_from_result)
            .collect::<Result<Vec<_>, _>>()?;
        Ok(Self {
            observation_set_hash: batch.observation_set_hash,
            classification_hash: batch.classification_hash,
            results,
        })
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ClassificationResultView {
    classification_hash: String,
    status: &'static str,
    sector: Option<SectorView>,
    selected_rule_key: Option<String>,
    candidate_rule_keys: Vec<String>,
    aggregation_key: AggregationKeyView,
    observation: IndustryObservationView,
}

impl ClassificationResultView {
    fn try_from_result(
        result: EconomySectorClassificationResultProjectionV1,
    ) -> Result<Self, &'static str> {
        Ok(Self {
            classification_hash: result.classification_hash,
            status: result.status.as_str(),
            sector: result
                .sector
                .map(|sector| {
                    let (_, definition_hash) = canonicalize_economy_sector_definition_v1(
                        sector.sector_id.clone(),
                        sector.role,
                    )
                    .map_err(|_| INPUT_DIAGNOSTIC)?;
                    Ok(SectorView {
                        sector_id: sector.sector_id,
                        role: sector.role.as_str(),
                        definition_hash,
                    })
                })
                .transpose()?,
            selected_rule_key: result.selected_rule_key,
            candidate_rule_keys: result.candidate_rule_keys,
            aggregation_key: AggregationKeyView {
                kind: result.aggregation_key.kind.as_str(),
                faction_id: result.aggregation_key.faction_id,
                normalized_faction_id: result.aggregation_key.normalized_faction_id,
                aggregation_identity: result.aggregation_key.aggregation_identity,
                key_hash: result.aggregation_key.key_hash,
            },
            observation: IndustryObservationView::try_from_observation(result.observation)?,
        })
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct SectorView {
    sector_id: String,
    role: &'static str,
    definition_hash: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct AggregationKeyView {
    kind: &'static str,
    faction_id: String,
    normalized_faction_id: String,
    aggregation_identity: String,
    key_hash: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct IndustryObservationView {
    market_id: String,
    faction_id: String,
    normalized_faction_id: String,
    industry_id: String,
    normalized_industry_id: String,
    industry_name: Option<String>,
    source_quantity: Option<i64>,
    kind: &'static str,
    player_owned: bool,
    functional: bool,
    disrupted: bool,
    building: bool,
    upgrading: bool,
    income_minor_units: Option<i64>,
    upkeep_minor_units: Option<i64>,
    disrupted_days_milli: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    tags: Vec<String>,
    categories: Vec<String>,
    commodities: Vec<CommodityObservationView>,
    observation_hash: String,
}

impl IndustryObservationView {
    fn try_from_observation(
        observation: sxb_application::EconomyIndustryObservationProjectionV1,
    ) -> Result<Self, &'static str> {
        let commodities = observation
            .commodities
            .into_iter()
            .map(|commodity| CommodityObservationView {
                commodity_id: commodity.commodity_id,
                normalized_commodity_id: commodity.normalized_commodity_id,
                display_name: commodity.display_name,
                source_quantity: commodity.source_quantity,
                tags: commodity.tags,
                categories: commodity.categories,
                observation_hash: commodity.observation_hash,
            })
            .collect();
        Ok(Self {
            market_id: observation.market_id,
            faction_id: observation.faction_id,
            normalized_faction_id: observation.normalized_faction_id,
            industry_id: observation.industry_id,
            normalized_industry_id: observation.normalized_industry_id,
            industry_name: observation.industry_name,
            source_quantity: observation.source_quantity,
            kind: observation.kind.persisted_name(),
            player_owned: observation.operational_evidence.player_owned,
            functional: observation.operational_evidence.functional,
            disrupted: observation.operational_evidence.disrupted,
            building: observation.operational_evidence.building,
            upgrading: observation.operational_evidence.upgrading,
            income_minor_units: observation.income_minor_units,
            upkeep_minor_units: observation.upkeep_minor_units,
            disrupted_days_milli: observation.disrupted_days_milli,
            permanent_damage_minor_units: observation.permanent_damage_minor_units,
            restart_cost_minor_units: observation.restart_cost_minor_units,
            tags: observation.tags,
            categories: observation.categories,
            commodities,
            observation_hash: observation.observation_hash,
        })
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct CommodityObservationView {
    commodity_id: String,
    normalized_commodity_id: String,
    display_name: Option<String>,
    source_quantity: Option<i64>,
    tags: Vec<String>,
    categories: Vec<String>,
    observation_hash: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyDayObservationView {
    game_day: i64,
    catalog_snapshot: Vec<u8>,
    batch: CompanyObservationBatchView,
    policy: CompanyLifecyclePolicyView,
    #[serde(skip_serializing_if = "Option::is_none")]
    shutdown_evidence: Option<Vec<ShutdownEvidenceView>>,
    mobile_operating_observations:
        Vec<crate::live_runtime_handle::company_day::MobileOperatingObservationRequest>,
    quarterly_financial_observations:
        Vec<crate::live_runtime_handle::company_day::QuarterlyFinancialObservationRequest>,
}

impl CompanyDayObservationView {
    fn try_from_assembly(
        assembly: EconomyCompanyDayObservationAssemblyV1,
    ) -> Result<Self, &'static str> {
        Ok(Self {
            game_day: assembly.game_day,
            catalog_snapshot: encode_company_catalog_binary(&assembly.catalog)
                .map_err(|_| SERIALIZE_DIAGNOSTIC)?,
            batch: CompanyObservationBatchView::from_batch(&assembly.batch),
            policy: CompanyLifecyclePolicyView::from_policy(&assembly.lifecycle_policy),
            shutdown_evidence: assembly.shutdown_evidence.map(|values| {
                values
                    .iter()
                    .map(ShutdownEvidenceView::from_evidence)
                    .collect()
            }),
            mobile_operating_observations: assembly
                .mobile_operating_observations
                .iter()
                .map(
                    crate::live_runtime_handle::company_day::MobileOperatingObservationRequest::from_domain,
                )
                .collect(),
            quarterly_financial_observations: assembly
                .quarterly_financial_observations
                .iter()
                .map(
                    crate::live_runtime_handle::company_day::QuarterlyFinancialObservationRequest::from_domain,
                )
                .collect(),
        })
    }

    fn try_from_initialization(
        assembly: EconomyCompanyDayObservationAssemblyV1,
    ) -> Result<Self, &'static str> {
        let shutdown_evidence = assembly
            .shutdown_evidence
            .as_ref()
            .map(|values| {
                values
                    .iter()
                    .map(ShutdownEvidenceView::from_evidence)
                    .collect()
            })
            .unwrap_or_default();
        Ok(Self {
            game_day: assembly.game_day,
            catalog_snapshot: encode_company_catalog_binary(&assembly.catalog)
                .map_err(|_| SERIALIZE_DIAGNOSTIC)?,
            batch: CompanyObservationBatchView::from_batch(&assembly.batch),
            policy: CompanyLifecyclePolicyView::from_policy(&assembly.lifecycle_policy),
            shutdown_evidence: Some(shutdown_evidence),
            mobile_operating_observations: Vec::new(),
            quarterly_financial_observations: Vec::new(),
        })
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyObservationBatchView {
    scan_id: String,
    idempotency_key: String,
    capture_sequence: u64,
    game_day: u64,
    scan_status: &'static str,
    adapter_enabled: bool,
    baseline_ready: bool,
    environment_generation: u64,
    source_observation_hash: String,
    observations: Vec<CompanyMarketObservationView>,
    deletion_evidence_market_ids: Vec<String>,
}

impl CompanyObservationBatchView {
    fn from_batch(batch: &CompanyObservationBatchV1) -> Self {
        Self {
            scan_id: batch.scan_id().to_owned(),
            idempotency_key: batch.idempotency_key().to_owned(),
            capture_sequence: batch.capture_sequence(),
            game_day: batch.game_day(),
            scan_status: match batch.scan_status() {
                CompanyScanStatus::Complete => "COMPLETE",
                CompanyScanStatus::Partial => "PARTIAL",
                CompanyScanStatus::Aborted => "ABORTED",
            },
            adapter_enabled: batch.adapter_enabled(),
            baseline_ready: batch.baseline_ready(),
            environment_generation: batch.environment_generation(),
            source_observation_hash: batch.source_observation_hash().to_owned(),
            observations: batch
                .observations()
                .iter()
                .map(CompanyMarketObservationView::from_observation)
                .collect(),
            deletion_evidence_market_ids: batch.deletion_evidence_market_ids().to_vec(),
        }
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyMarketObservationView {
    market_id: String,
    market_instance_id: String,
    market_fingerprint_hash: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    owner_faction_id: Option<String>,
    ownership: &'static str,
    visibility: &'static str,
    normalized_sector: String,
    sector_classified: bool,
    coverage_ppm: i64,
    economic_flow_proxy: u64,
    asset_proxy: u64,
    readable: bool,
    active_economy: bool,
    market_generation: u64,
    replacement_evidence: bool,
}

impl CompanyMarketObservationView {
    fn from_observation(observation: &CompanyMarketObservationV1) -> Self {
        Self {
            market_id: observation.market_id().to_owned(),
            market_instance_id: observation.market_instance_id().to_owned(),
            market_fingerprint_hash: observation.market_fingerprint_hash().to_owned(),
            owner_faction_id: observation.owner_faction_id().map(str::to_owned),
            ownership: match observation.ownership() {
                sxb_corporate::CompanyMarketOwnership::Npc => "NPC",
                sxb_corporate::CompanyMarketOwnership::Player => "PLAYER",
                sxb_corporate::CompanyMarketOwnership::Unknown => "UNKNOWN",
            },
            visibility: match observation.visibility() {
                sxb_corporate::CompanyMarketVisibility::Visible => "VISIBLE",
                sxb_corporate::CompanyMarketVisibility::Hidden => "HIDDEN",
                sxb_corporate::CompanyMarketVisibility::Temporary => "TEMPORARY",
                sxb_corporate::CompanyMarketVisibility::Story => "STORY",
            },
            normalized_sector: observation.normalized_sector().to_owned(),
            sector_classified: observation.sector_classified(),
            coverage_ppm: observation.coverage().ppm(),
            economic_flow_proxy: observation.economic_flow_proxy(),
            asset_proxy: observation.asset_proxy(),
            readable: observation.readable(),
            active_economy: observation.active_economy(),
            market_generation: observation.market_generation(),
            replacement_evidence: observation.replacement_evidence(),
        }
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct CompanyLifecyclePolicyView {
    schema_version: u32,
    canonical_encoding_version: u32,
    policy_version: String,
    company_listing_min_complete_scans: u32,
    company_listing_min_economic_flow_proxy: u64,
    company_listing_min_asset_proxy: u64,
    company_listing_min_sector_coverage_ppm: i64,
    independent_market_split_enabled: bool,
    independent_market_split_min_market_count: u32,
    independent_market_split_min_coverage_ppm: i64,
    independent_market_split_min_economic_flow_proxy: u64,
    independent_market_split_min_asset_proxy: u64,
    tombstone_consecutive_complete_missing_scans: u32,
    ownership_resolution_stable_scans: u32,
    rebirth_consecutive_complete_scans: u32,
    partial_history_min_valid_scans: u32,
    mature_history_min_valid_scans: u32,
    stale_after_game_days: u32,
    suspension_coverage_threshold_ppm: i64,
    delist_review_coverage_threshold_ppm: i64,
    delist_review_consecutive_complete_scans: u32,
}

impl CompanyLifecyclePolicyView {
    fn from_policy(policy: &CompanyLifecyclePolicyV1) -> Self {
        Self {
            schema_version: policy.schema_version(),
            canonical_encoding_version: policy.canonical_encoding_version(),
            policy_version: policy.policy_version().to_owned(),
            company_listing_min_complete_scans: policy.company_listing_min_complete_scans(),
            company_listing_min_economic_flow_proxy: policy
                .company_listing_min_economic_flow_proxy(),
            company_listing_min_asset_proxy: policy.company_listing_min_asset_proxy(),
            company_listing_min_sector_coverage_ppm: policy
                .company_listing_min_sector_coverage()
                .ppm(),
            independent_market_split_enabled: policy.independent_market_split_enabled(),
            independent_market_split_min_market_count: policy
                .independent_market_split_min_market_count(),
            independent_market_split_min_coverage_ppm: policy
                .independent_market_split_min_coverage()
                .ppm(),
            independent_market_split_min_economic_flow_proxy: policy
                .independent_market_split_min_economic_flow_proxy(),
            independent_market_split_min_asset_proxy: policy
                .independent_market_split_min_asset_proxy(),
            tombstone_consecutive_complete_missing_scans: policy
                .tombstone_consecutive_complete_missing_scans(),
            ownership_resolution_stable_scans: policy.ownership_resolution_stable_scans(),
            rebirth_consecutive_complete_scans: policy.rebirth_consecutive_complete_scans(),
            partial_history_min_valid_scans: policy.partial_history_min_valid_scans(),
            mature_history_min_valid_scans: policy.mature_history_min_valid_scans(),
            stale_after_game_days: policy.stale_after_game_days(),
            suspension_coverage_threshold_ppm: policy.suspension_coverage_threshold().ppm(),
            delist_review_coverage_threshold_ppm: policy.delist_review_coverage_threshold().ppm(),
            delist_review_consecutive_complete_scans: policy
                .delist_review_consecutive_complete_scans(),
        }
    }
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ShutdownEvidenceView {
    facility_id: String,
    monthly_income_minor_units: Option<i64>,
    remaining_disrupted_days_milli: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    functional: bool,
    disrupted: bool,
}

impl ShutdownEvidenceView {
    fn from_evidence(value: &sxb_corporate::IndustryDisruptionFacilityEvidenceV1) -> Self {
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

/// 执行一个 ABI138 无状态操作并返回严格 JSON。
fn evaluate_typed(request: Request) -> Response {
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
    let request: Request = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(REQUEST_DIAGNOSTIC)),
    };
    match evaluate(request) {
        Ok(response) => serialize(response),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

fn evaluate(request: Request) -> Result<Response, &'static str> {
    match request {
        Request::ClassifyMarkets { markets } => {
            let markets = markets
                .into_iter()
                .map(prepare_market)
                .collect::<Result<Vec<_>, _>>()?;
            let batch = classify_economy_market_observations(&markets)
                .map_err(|error| error.diagnostic_code())?;
            Ok(Response::classified(
                ClassificationBatchView::try_from_batch(batch)?,
            ))
        }
        Request::AssembleCompanyDayObservation {
            game_day,
            observation,
            classification,
            company_states,
            catalog,
            projection_policy,
            shutdown_ledger_last_game_day,
            mobile_market_ids,
        } => {
            let raw_markets = observation.markets;
            let completeness = EconomyObservationCompletenessFactV1 {
                visible_market_count: observation.visible_market_count,
                failed_market_count: observation.failed_market_count,
                failed_industry_count: observation.failed_industry_count,
                failed_commodity_count: observation.failed_commodity_count,
            };
            let markets = raw_markets
                .into_iter()
                .map(prepare_market)
                .collect::<Result<Vec<_>, _>>()?;
            if !markets.is_empty()
                && u32::try_from(markets.len()).ok() != Some(completeness.visible_market_count)
            {
                return Err(INPUT_DIAGNOSTIC);
            }
            let company_states = company_states
                .into_iter()
                .map(prepare_company_state)
                .collect::<Result<Vec<_>, _>>()?;
            let catalog = catalog
                .into_iter()
                .map(prepare_catalog_entry)
                .collect::<Result<Vec<_>, _>>()?;
            let projection_policy = prepare_policy(projection_policy)?;
            let shutdown_ledger_last_game_day = required_nullable(shutdown_ledger_last_game_day)?;
            let (classification, disruptions) =
                prepare_classification_batch_with_disruptions(classification)
                    .map_err(|error| error.diagnostic_code())?;
            if !markets.is_empty() {
                let observed_industry_count = markets
                    .iter()
                    .map(|market| market.industries.len())
                    .sum::<usize>();
                if observed_industry_count != classification.results.len() {
                    return Err(INPUT_DIAGNOSTIC);
                }
            }
            let assembly =
                assemble_economy_company_day_observation_from_classification_with_mobile_markets(
                    completeness,
                    &classification,
                    &disruptions,
                    &company_states,
                    &catalog,
                    &projection_policy,
                    game_day,
                    shutdown_ledger_last_game_day,
                    &mobile_market_ids,
                )
                .map_err(|error| error.diagnostic_code())?;
            Ok(Response::assembled(
                CompanyDayObservationView::try_from_assembly(assembly)?,
            ))
        }
        Request::AssembleCompanyDayInitialization {
            game_day,
            observation,
            classification,
            catalog,
            projection_policy,
            bootstrap_fallback,
            mobile_market_ids,
        } => {
            let completeness = EconomyObservationCompletenessFactV1 {
                visible_market_count: observation.visible_market_count,
                failed_market_count: observation.failed_market_count,
                failed_industry_count: observation.failed_industry_count,
                failed_commodity_count: observation.failed_commodity_count,
            };
            let (classification, disruptions) =
                prepare_classification_batch_with_disruptions(classification)
                    .map_err(|error| error.diagnostic_code())?;
            let catalog =
                prepare_projection_catalog(catalog).map_err(|error| error.diagnostic_code())?;
            let projection_policy = prepare_projection_policy(projection_policy)
                .map_err(|error| error.diagnostic_code())?;
            let bootstrap_fallback = required_nullable(bootstrap_fallback)?
                .map(prepare_bootstrap_fallback)
                .transpose()?;
            let assembly = assemble_economy_company_day_initialization_with_mobile_markets(
                completeness,
                &classification,
                &disruptions,
                &catalog,
                &projection_policy,
                game_day,
                bootstrap_fallback.as_ref(),
                &mobile_market_ids,
            )
            .map_err(|error| error.diagnostic_code())?;
            Ok(Response::initialized(
                CompanyDayObservationView::try_from_initialization(assembly)?,
            ))
        }
        Request::ProjectObservationSources {
            industries,
            commodities,
            conditions,
            price_updates,
            events,
            markets,
        } => {
            let input = GameObservationSourcesV1 {
                industries: industries
                    .into_iter()
                    .map(prepare_observation_industry)
                    .collect::<Result<Vec<_>, _>>()?,
                commodities: commodities
                    .into_iter()
                    .map(prepare_observation_commodity)
                    .collect::<Result<Vec<_>, _>>()?,
                conditions: conditions
                    .into_iter()
                    .map(prepare_observation_condition)
                    .collect(),
                price_updates: price_updates
                    .into_iter()
                    .map(prepare_observation_price_update)
                    .collect::<Result<Vec<_>, _>>()?,
                events: events
                    .into_iter()
                    .map(prepare_observation_event)
                    .collect::<Result<Vec<_>, _>>()?,
                markets: markets
                    .into_iter()
                    .map(prepare_observation_market)
                    .collect::<Result<Vec<_>, _>>()?,
            };
            let projection = project_game_observation_sources_v1(&input)
                .map_err(|error| error.diagnostic_code())?;
            Ok(Response::projected(SourceProjectionView::from_projection(
                projection,
            )))
        }
    }
}

fn prepare_observation_industry(
    request: ObservationIndustryRequest,
) -> Result<GameIndustryObservationSourceV1, &'static str> {
    let evidence_sources = request
        .evidence_sources
        .into_iter()
        .map(prepare_observation_evidence_source)
        .collect::<Result<Vec<_>, _>>()?;
    Ok(GameIndustryObservationSourceV1 {
        id: request.id,
        source_mod_id: request.source_mod_id,
        tags: request.tags,
        industry: request.industry,
        structure: request.structure,
        other: request.other,
        functional: request.functional,
        disrupted: request.disrupted,
        building: request.building,
        upgrading: request.upgrading,
        income_minor_units: required_nullable(request.income_minor_units)?,
        upkeep_minor_units: required_nullable(request.upkeep_minor_units)?,
        disrupted_days_milli: required_nullable(request.disrupted_days_milli)?,
        supply_commodity_ids: request.supply_commodity_ids,
        demand_commodity_ids: request.demand_commodity_ids,
        evidence_sources,
    })
}

fn prepare_observation_evidence_source(
    request: ObservationEvidenceSourceRequest,
) -> Result<IndustryDisruptionEvidenceSourceV1, &'static str> {
    match request {
        ObservationEvidenceSourceRequest::Value {
            source_id,
            permanent_damage_minor_units,
            restart_cost_minor_units,
        } => Ok(IndustryDisruptionEvidenceSourceV1 {
            source_id,
            outcome: IndustryDisruptionEvidenceSourceOutcomeV1::Value {
                permanent_damage_minor_units: required_nullable(permanent_damage_minor_units)?,
                restart_cost_minor_units: required_nullable(restart_cost_minor_units)?,
            },
        }),
        ObservationEvidenceSourceRequest::Unavailable { source_id } => {
            Ok(IndustryDisruptionEvidenceSourceV1 {
                source_id,
                outcome: IndustryDisruptionEvidenceSourceOutcomeV1::Unavailable,
            })
        }
    }
}

fn prepare_observation_commodity(
    request: ObservationCommodityRequest,
) -> Result<GameCommodityObservationSourceV1, &'static str> {
    Ok(GameCommodityObservationSourceV1 {
        id: request.id,
        source_mod_id: request.source_mod_id,
        tags: request.tags,
        available_units: request.available_units,
        max_supply_units: request.max_supply_units,
        max_demand_units: request.max_demand_units,
        stockpile_units: request.stockpile_units,
        base_price_raw: request.base_price_raw,
        supply_price_raw: request.supply_price_raw,
        demand_price_raw: request.demand_price_raw,
        export_income: request.export_income,
        demand_value: request.demand_value,
        deficit_units: request.deficit_units,
        excess_units: request.excess_units,
        illegal: request.illegal,
        supply_legal: request.supply_legal,
        demand_legal: request.demand_legal,
        export_market_share_ppm: required_nullable(request.export_market_share_ppm)?,
        market_value_share_ppm: required_nullable(request.market_value_share_ppm)?,
        max_export_global: required_nullable(request.max_export_global)?,
        max_export_for_faction: required_nullable(request.max_export_for_faction)?,
        market_value_raw: required_nullable(request.market_value_raw)?,
        market_value_outside_faction_raw: required_nullable(
            request.market_value_outside_faction_raw,
        )?,
    })
}

fn prepare_observation_condition(
    request: ObservationConditionRequest,
) -> GameMarketConditionObservationSourceV1 {
    GameMarketConditionObservationSourceV1 {
        condition_id: request.condition_id,
        instance_id: request.instance_id,
        source_mod_id: request.source_mod_id,
        related_commodity_ids: request.related_commodity_ids,
        tags: request.tags,
    }
}

fn prepare_observation_price_update(
    request: ObservationPriceUpdateRequest,
) -> Result<GamePriceUpdateObservationSourceV1, &'static str> {
    let state = GamePriceUpdateStateV1::parse(&request.state).map_err(|_| INPUT_DIAGNOSTIC)?;
    Ok(GamePriceUpdateObservationSourceV1 {
        market_id: request.market_id,
        commodity_id: request.commodity_id,
        state,
        supply_price_raw: required_nullable(request.supply_price_raw)?,
        demand_price_raw: required_nullable(request.demand_price_raw)?,
        demand_raw: required_nullable(request.demand_raw)?,
        available_raw: required_nullable(request.available_raw)?,
        timestamp: request.timestamp,
    })
}

fn prepare_observation_event(
    request: ObservationEventRequest,
) -> Result<GamePublicEventObservationSourceV1, &'static str> {
    Ok(GamePublicEventObservationSourceV1 {
        event_type: request.event_type,
        event_id: request.event_id,
        stage: request.stage,
        market_id: request.market_id,
        faction_id: request.faction_id,
        related_commodity_ids: request.related_commodity_ids,
        price_updates: request
            .price_updates
            .into_iter()
            .map(prepare_observation_price_update)
            .collect::<Result<Vec<_>, _>>()?,
    })
}

fn prepare_observation_market(
    request: ObservationMarketRequest,
) -> Result<GameMarketObservationSourceV1, &'static str> {
    let industry_refs = request
        .industry_refs
        .into_iter()
        .map(|index| usize::try_from(index).map_err(|_| INPUT_DIAGNOSTIC))
        .collect::<Result<Vec<_>, _>>()?;
    let commodity_refs = request
        .commodity_refs
        .into_iter()
        .map(|index| usize::try_from(index).map_err(|_| INPUT_DIAGNOSTIC))
        .collect::<Result<Vec<_>, _>>()?;
    let condition_refs = request
        .condition_refs
        .into_iter()
        .map(|index| usize::try_from(index).map_err(|_| INPUT_DIAGNOSTIC))
        .collect::<Result<Vec<_>, _>>()?;
    Ok(GameMarketObservationSourceV1 {
        market_id: request.market_id,
        faction_id: request.faction_id,
        size: request.size,
        player_owned: request.player_owned,
        stability_milli: required_nullable(request.stability_milli)?,
        net_income_minor_units: required_nullable(request.net_income_minor_units)?,
        gross_income_minor_units: required_nullable(request.gross_income_minor_units)?,
        export_income_minor_units: required_nullable(request.export_income_minor_units)?,
        industry_income_minor_units: required_nullable(request.industry_income_minor_units)?,
        industry_upkeep_minor_units: required_nullable(request.industry_upkeep_minor_units)?,
        tags: request.tags,
        industry_ids: request.industry_ids,
        industry_refs,
        commodity_refs,
        condition_refs,
    })
}

fn prepare_market(request: MarketRequest) -> Result<EconomyHostMarketObservationV1, &'static str> {
    let industry_income_minor_units = required_nullable(request.industry_income_minor_units)?;
    let gross_income_minor_units = required_nullable(request.gross_income_minor_units)?;
    let net_income_minor_units = required_nullable(request.net_income_minor_units)?;
    let export_income_minor_units = required_nullable(request.export_income_minor_units)?;
    let industry_upkeep_minor_units = required_nullable(request.industry_upkeep_minor_units)?;
    let industries = request
        .industries
        .into_iter()
        .map(prepare_industry)
        .collect::<Result<Vec<_>, _>>()?;
    Ok(EconomyHostMarketObservationV1 {
        market_id: request.market_id,
        faction_id: request.faction_id,
        player_owned: request.player_owned,
        industry_income_minor_units,
        gross_income_minor_units,
        net_income_minor_units,
        export_income_minor_units,
        industry_upkeep_minor_units,
        industries,
        commodities: request
            .commodities
            .into_iter()
            .map(prepare_commodity)
            .collect(),
    })
}

fn prepare_industry(
    request: IndustryRequest,
) -> Result<EconomyHostIndustryObservationV1, &'static str> {
    Ok(EconomyHostIndustryObservationV1 {
        id: request.id,
        display_name: request.display_name,
        industry: request.industry,
        structure: request.structure,
        other: request.other,
        functional: request.functional,
        disrupted: request.disrupted,
        building: request.building,
        upgrading: request.upgrading,
        income_minor_units: required_nullable(request.income_minor_units)?,
        upkeep_minor_units: required_nullable(request.upkeep_minor_units)?,
        disrupted_days_milli: required_nullable(request.disrupted_days_milli)?,
        tags: request.tags,
        supply_commodity_ids: request.supply_commodity_ids,
        demand_commodity_ids: request.demand_commodity_ids,
        permanent_damage_minor_units: required_nullable(request.permanent_damage_minor_units)?,
        restart_cost_minor_units: required_nullable(request.restart_cost_minor_units)?,
    })
}

fn prepare_commodity(request: CommodityRequest) -> EconomyHostCommodityObservationV1 {
    EconomyHostCommodityObservationV1 {
        id: request.id,
        source_mod_id: request.source_mod_id,
        demand_class: request.demand_class,
        display_name: request.display_name,
        tags: request.tags,
        illegal: request.illegal,
        supply_legal: request.supply_legal,
        demand_legal: request.demand_legal,
        available_units: request.available_units,
        max_supply_units: request.max_supply_units,
        max_demand_units: request.max_demand_units,
        base_price_raw: request.base_price_raw,
        supply_price_raw: request.supply_price_raw,
        demand_price_raw: request.demand_price_raw,
        export_income: request.export_income,
        demand_value: request.demand_value,
    }
}

fn prepare_company_state(
    request: CompanyStateRequest,
) -> Result<EconomyCompanyCoverageFactV1, &'static str> {
    let aggregation_kind = match request.aggregation_kind.as_str() {
        "FACTION_SECTOR_CONSORTIUM" => CompanyAggregationKindV1::FactionSectorConsortium,
        "INDEPENDENT_MARKET_COMPANY" => CompanyAggregationKindV1::IndependentMarketCompany,
        "CATALOG_PORTABLE_COMPANY" => CompanyAggregationKindV1::CatalogPortableCompany,
        _ => return Err(INPUT_DIAGNOSTIC),
    };
    Ok(EconomyCompanyCoverageFactV1 {
        aggregation_kind,
        independent_market_id: required_nullable(request.independent_market_id)?,
        covered_market_ids: request.covered_market_ids,
        missing_market_ids: request.missing_market_ids,
    })
}

fn prepare_bootstrap_fallback(
    request: BootstrapFallbackRequest,
) -> Result<EconomyCompanyBootstrapFallbackFactV1, &'static str> {
    let aggregation_kind = match request.company.aggregation_kind.as_str() {
        "FACTION_SECTOR_CONSORTIUM" => CompanyAggregationKindV1::FactionSectorConsortium,
        "INDEPENDENT_MARKET_COMPANY" => CompanyAggregationKindV1::IndependentMarketCompany,
        "CATALOG_PORTABLE_COMPANY" => CompanyAggregationKindV1::CatalogPortableCompany,
        _ => return Err(INPUT_DIAGNOSTIC),
    };
    let independent_market_id = required_nullable(request.company.independent_market_id)?;
    Ok(EconomyCompanyBootstrapFallbackFactV1 {
        company: FallbackCompanyObservationIdentityFactV1 {
            aggregation_kind,
            faction_id: request.company.faction_id,
            normalized_sector: request.company.normalized_sector,
            independent_market_id,
        },
        market_id: request.market_id,
        source_evidence_hash: request.source_evidence_hash,
        player_owned: request.player_owned,
    })
}

fn prepare_catalog_entry(
    request: CatalogEntryRequest,
) -> Result<CompanyCatalogEntryV1, &'static str> {
    let display_name_override = required_nullable(request.display_name_override)?;
    let entry = CompanyCatalogEntryV1::new(
        request.company_id,
        request.profile_id,
        request.source_mod_id,
        request.faction_id,
        request.category_id,
        request.chinese_name,
        request.english_name,
        request.ticker,
        request.catalog_source,
        request.runtime_state,
    )
    .map_err(|_| INPUT_DIAGNOSTIC)?;
    entry
        .with_display_name_override(display_name_override)
        .map_err(|_| INPUT_DIAGNOSTIC)
}

fn prepare_policy(
    request: PolicyRequest,
) -> Result<EconomyCompanyProjectionPolicyFactV1, &'static str> {
    let eligible_roles = request
        .eligible_roles
        .into_iter()
        .map(|value| EconomySectorRoleV1::from_name(&value).ok_or(INPUT_DIAGNOSTIC))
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

fn parse_industry_kind(value: &str) -> Result<EconomyIndustryKindV1, &'static str> {
    match value {
        "INDUSTRY" => Ok(EconomyIndustryKindV1::Industry),
        "STRUCTURE" => Ok(EconomyIndustryKindV1::Structure),
        "OTHER" => Ok(EconomyIndustryKindV1::Other),
        "UNKNOWN" => Ok(EconomyIndustryKindV1::Unknown),
        _ => Err(INPUT_DIAGNOSTIC),
    }
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-ECONOMY-OBSERVATION-SERIALIZE\",\"classification\":null,\"companyDayObservation\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_economy_observation_assembly.rs
#[path = "wire_generated/live_runtime_economy_observation_assembly.rs"]
mod _sxb_wire_generated_live_runtime_economy_observation_assembly;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_economy_observation_assembly::*;
// @sxb-wire-bindings-end live_runtime_economy_observation_assembly.rs

#[cfg(test)]
mod tests {
    use super::evaluate_json;
    use serde_json::{json, Value};
    use sxb_corporate::decode_company_catalog_binary;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("response JSON")
    }

    fn market_json(player_owned: bool) -> Value {
        json!({
            "marketId": "market-a",
            "factionId": "Hegemony",
            "playerOwned": player_owned,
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
                "incomeMinorUnits": 30000,
                "upkeepMinorUnits": 10000,
                "disruptedDaysMilli": 60000,
                "tags": ["Manufacturing"],
                "supplyCommodityIds": ["ore"],
                "demandCommodityIds": [],
                "permanentDamageMinorUnits": 500,
                "restartCostMinorUnits": 300
            }],
            "commodities": [{
                "id": "ore",
                "sourceModId": "vanilla",
                "demandClass": "ore",
                "displayName": "Ore",
                "tags": ["Industrial"],
                "illegal": false,
                "supplyLegal": true,
                "demandLegal": true,
                "availableUnits": 10,
                "maxSupplyUnits": 20,
                "maxDemandUnits": 5,
                "basePriceRaw": 100,
                "supplyPriceRaw": 110,
                "demandPriceRaw": 90,
                "exportIncome": 3,
                "demandValue": 2
            }]
        })
    }

    fn policy_json() -> Value {
        json!({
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
        })
    }

    fn assembly_request(player_owned: bool, catalog: Vec<Value>) -> Value {
        json!({
            "operation": "ASSEMBLE_COMPANY_DAY_OBSERVATION",
            "gameDay": 7,
            "observation": {
                "visibleMarketCount": 1,
                "failedMarketCount": 0,
                "failedIndustryCount": 0,
                "failedCommodityCount": 0,
                "markets": [market_json(player_owned)]
            },
            "classification": classification_request_for(player_owned),
            "companyStates": [],
            "catalog": catalog,
            "projectionPolicy": policy_json(),
            "shutdownLedgerLastGameDay": null
        })
    }

    fn classification_request() -> Value {
        classification_request_for(false)
    }

    fn classification_request_for(player_owned: bool) -> Value {
        let classify_request = json!({
            "operation": "CLASSIFY_MARKETS",
            "markets": [market_json(player_owned)]
        });
        let response = parse(&evaluate_json(&classify_request.to_string()));
        let batch = response["classification"]
            .as_object()
            .expect("classification batch");
        let results = batch["results"]
            .as_array()
            .expect("classification results")
            .iter()
            .map(|result| {
                let observation = result["observation"]
                    .as_object()
                    .expect("classification observation");
                json!({
                    "classificationHash": result["classificationHash"].clone(),
                    "status": result["status"].clone(),
                    "role": result["sector"]["role"].clone(),
                    "aggregationKey": result["aggregationKey"].clone(),
                    "observation": {
                        "marketId": observation["marketId"].clone(),
                        "factionId": observation["factionId"].clone(),
                        "normalizedFactionId": observation["normalizedFactionId"].clone(),
                        "industryId": observation["industryId"].clone(),
                        "normalizedIndustryId": observation["normalizedIndustryId"].clone(),
                        "sourceQuantity": observation["sourceQuantity"].clone(),
                        "kind": observation["kind"].clone(),
                        "playerOwned": observation["playerOwned"].clone(),
                        "functional": observation["functional"].clone(),
                        "disrupted": observation["disrupted"].clone(),
                        "building": observation["building"].clone(),
                        "upgrading": observation["upgrading"].clone(),
                        "incomeMinorUnits": observation["incomeMinorUnits"].clone(),
                        "upkeepMinorUnits": observation["upkeepMinorUnits"].clone(),
                        "disruptedDaysMilli": observation["disruptedDaysMilli"].clone(),
                        "permanentDamageMinorUnits":
                            observation["permanentDamageMinorUnits"].clone(),
                        "restartCostMinorUnits": observation["restartCostMinorUnits"].clone(),
                        "observationHash": observation["observationHash"].clone()
                    }
                })
            })
            .collect::<Vec<_>>();
        json!({
            "classificationHash": batch["classificationHash"].clone(),
            "results": results
        })
    }

    fn initialization_request(bootstrap_fallback: Value) -> Value {
        json!({
            "operation": "ASSEMBLE_COMPANY_DAY_INITIALIZATION",
            "gameDay": 7,
            "observation": {
                "visibleMarketCount": 1,
                "failedMarketCount": 0,
                "failedIndustryCount": 0,
                "failedCommodityCount": 0
            },
            "classification": classification_request(),
            "catalog": [],
            "projectionPolicy": policy_json(),
            "bootstrapFallback": bootstrap_fallback
        })
    }

    fn fallback_json(source_hash: &str) -> Value {
        json!({
            "company": {
                "aggregationKind": "FACTION_SECTOR_CONSORTIUM",
                "factionId": "Hegemony",
                "normalizedSector": "heavyindustry",
                "independentMarketId": null
            },
            "marketId": "market-a",
            "sourceEvidenceHash": source_hash,
            "playerOwned": false
        })
    }

    #[test]
    fn classify_markets_returns_closed_classification_batch() {
        let request = json!({
            "operation": "CLASSIFY_MARKETS",
            "markets": [market_json(false)]
        });
        let response = parse(&evaluate_json(&request.to_string()));
        assert_eq!(response["status"], "CLASSIFIED");
        assert!(response["diagnosticCode"].is_null());
        assert!(response["companyDayObservation"].is_null());
        assert_eq!(
            response["classification"]["classificationHash"].as_str(),
            Some("566beb31b3aa2f6e763967d842f6c2ea19cacc7e8a31365dfd2ee32013d9d760")
        );
        assert_eq!(
            response["classification"]["observationSetHash"].as_str(),
            Some("912cd3989c7699bfd6400514dafbf2751b661822cc8172d7023d34aaa1029aa5")
        );
        let result = &response["classification"]["results"][0];
        assert_eq!(
            result["classificationHash"],
            "61953fadff4819fe9fc84aee8e5095656ba01932f118efbecd8ce6c54cfc452e"
        );
        assert_eq!(result["status"], "CLASSIFIED");
        assert_eq!(result["sector"]["sectorId"], "heavy_industry");
        assert_eq!(result["sector"]["role"], "MANUFACTURING");
        assert_eq!(
            result["aggregationKey"]["aggregationIdentity"],
            "heavy_industry"
        );
        assert_eq!(
            result["aggregationKey"]["keyHash"],
            "302df5584976113b83fa8012ca7862c3941fb8d89d49b9d43bedc7c67efd1911"
        );
        assert_eq!(result["observation"]["incomeMinorUnits"], 30000);
        assert_eq!(
            result["observation"]["observationHash"],
            "f2e23b33a25e65151c2a3532a33d07360aff5f90e36fd4c126e2d4de088cb59b"
        );
    }

    #[test]
    fn nullable_fields_require_presence_and_reject_unknown_or_duplicate_fields() {
        let mut missing = json!({
            "operation": "CLASSIFY_MARKETS",
            "markets": [market_json(false)]
        });
        missing["markets"][0]
            .as_object_mut()
            .expect("market object")
            .remove("grossIncomeMinorUnits");
        let missing_response = parse(&evaluate_json(&missing.to_string()));
        assert_eq!(missing_response["status"], "INVALID_INPUT");
        assert_eq!(
            missing_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-REQUEST"
        );

        let mut extra = json!({
            "operation": "CLASSIFY_MARKETS",
            "markets": [market_json(false)]
        });
        extra["markets"][0]["extra"] = json!(true);
        let extra_response = parse(&evaluate_json(&extra.to_string()));
        assert_eq!(extra_response["status"], "INVALID_INPUT");
        assert_eq!(
            extra_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-REQUEST"
        );

        let duplicate = json!({
            "operation": "CLASSIFY_MARKETS",
            "markets": [market_json(false)]
        })
        .to_string()
        .replace(
            "\"marketId\":\"market-a\"",
            "\"marketId\":\"market-a\",\"marketId\":\"market-b\"",
        );
        let duplicate_response = parse(&evaluate_json(&duplicate));
        assert_eq!(duplicate_response["status"], "INVALID_INPUT");
        assert_eq!(
            duplicate_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-REQUEST"
        );
    }

    #[test]
    fn assembly_returns_abi117_shape_and_keeps_player_owner_without_catalog_override() {
        let catalog_entry = json!({
            "companyId": "company.v1.5e4f46ef686d8bd43e9034386067a5e29364cb5fff711320119928b39bd8bd82",
            "profileId": "company.hegemony.industry_group",
            "sourceModId": "vanilla",
            "factionId": "hegemony",
            "categoryId": "industry",
            "chineseName": "测试公司",
            "englishName": "Test Company",
            "ticker": "TST",
            "catalogSource": "MANUAL",
            "runtimeState": "PUBLIC",
            "displayNameOverride": null
        });
        let request = assembly_request(true, vec![catalog_entry]);
        let response = parse(&evaluate_json(&request.to_string()));
        assert_eq!(response["status"], "ASSEMBLED");
        assert!(response["diagnosticCode"].is_null());
        assert!(response["classification"].is_null());
        let observation = &response["companyDayObservation"];
        let observation_fields = observation
            .as_object()
            .expect("observation object")
            .keys()
            .cloned()
            .collect::<std::collections::BTreeSet<_>>();
        assert_eq!(
            observation_fields,
            [
                "gameDay",
                "catalogSnapshot",
                "batch",
                "policy",
                "shutdownEvidence",
                "mobileOperatingObservations",
                "quarterlyFinancialObservations"
            ]
            .into_iter()
            .map(str::to_owned)
            .collect()
        );
        assert_eq!(observation["gameDay"], 7);
        let catalog_snapshot: Vec<u8> =
            serde_json::from_value(observation["catalogSnapshot"].clone())
                .expect("catalog binary snapshot");
        let catalog = decode_company_catalog_binary(&catalog_snapshot).expect("catalog snapshot");
        let entry = &catalog.entries()[0];
        assert_eq!(
            entry.company_id(),
            "company.v1.5e4f46ef686d8bd43e9034386067a5e29364cb5fff711320119928b39bd8bd82"
        );
        assert!(entry.display_name_override().is_none());
        let batch = &observation["batch"];
        assert_eq!(batch["gameDay"], 7);
        assert_eq!(batch["scanStatus"], "COMPLETE");
        assert!(!batch["baselineReady"].as_bool().expect("baseline"));
        let company_observation = &batch["observations"][0];
        assert_eq!(company_observation["ownership"], "PLAYER");
        assert_eq!(company_observation["ownerFactionId"], "hegemony");
        assert!(observation["policy"].get("policyHash").is_none());
        assert_eq!(
            observation["shutdownEvidence"][0]["facilityId"],
            "market-a:heavyindustry"
        );
        assert_eq!(
            observation["shutdownEvidence"][0]["monthlyIncomeMinorUnits"],
            30000
        );
    }

    #[test]
    fn initialization_returns_company_day_object_from_classified_observation() {
        let request = initialization_request(Value::Null);
        let response = parse(&evaluate_json(&request.to_string()));

        assert_eq!(response["status"], "INITIALIZED");
        assert!(response["diagnosticCode"].is_null());
        assert!(response["classification"].is_null());
        let observation = &response["companyDayObservation"];
        assert_eq!(observation["gameDay"], 7);
        assert_eq!(
            observation["batch"]["sourceObservationHash"]
                .as_str()
                .map(str::len),
            Some(64)
        );
        assert!(!observation["batch"]["baselineReady"]
            .as_bool()
            .expect("baseline"));
        assert_eq!(
            observation["batch"]["observations"][0]["marketId"],
            "market-a"
        );
        assert_eq!(
            observation["shutdownEvidence"][0]["facilityId"],
            "market-a:heavyindustry"
        );
        assert_eq!(
            observation["shutdownEvidence"][0]["monthlyIncomeMinorUnits"],
            30000
        );
    }

    #[test]
    fn initialization_fallback_batch_and_incomplete_shutdown_wire_are_closed() {
        let source_hash = "a".repeat(64);
        let fallback = fallback_json(&source_hash);
        let mut complete_request = initialization_request(fallback.clone());
        complete_request["observation"]["failedCommodityCount"] = json!(0);
        let complete = parse(&evaluate_json(&complete_request.to_string()));
        assert_eq!(complete["status"], "INITIALIZED");
        let observation = &complete["companyDayObservation"];
        let batch_observation = &observation["batch"]["observations"][0];
        assert_eq!(batch_observation["marketId"], "market-a");
        assert_eq!(batch_observation["marketFingerprintHash"], source_hash);
        assert_eq!(
            batch_observation["marketInstanceId"],
            "eqm-aaaaaaaaaaaaaaaaaaaaaaaa"
        );
        assert_eq!(batch_observation["ownership"], "NPC");
        assert_eq!(batch_observation["ownerFactionId"], "Hegemony");
        assert_eq!(batch_observation["normalizedSector"], "heavyindustry");
        assert_eq!(
            observation["shutdownEvidence"][0]["facilityId"],
            "market-a:heavyindustry"
        );

        let mut incomplete_request = initialization_request(fallback);
        incomplete_request["observation"]["failedCommodityCount"] = json!(1);
        let incomplete = parse(&evaluate_json(&incomplete_request.to_string()));
        assert_eq!(incomplete["status"], "INITIALIZED");
        assert!(incomplete["companyDayObservation"]["shutdownEvidence"].is_array());
        assert!(incomplete["companyDayObservation"]["shutdownEvidence"]
            .as_array()
            .expect("shutdown evidence array")
            .is_empty());
    }

    #[test]
    fn initialization_rejects_missing_unknown_duplicate_and_invalid_fallback_fields() {
        let mut extra = initialization_request(Value::Null);
        extra["extra"] = json!(true);
        let extra_response = parse(&evaluate_json(&extra.to_string()));
        assert_eq!(extra_response["status"], "INVALID_INPUT");
        assert_eq!(
            extra_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-REQUEST"
        );

        let mut missing = initialization_request(Value::Null);
        missing
            .as_object_mut()
            .expect("request object")
            .remove("bootstrapFallback");
        let missing_response = parse(&evaluate_json(&missing.to_string()));
        assert_eq!(missing_response["status"], "INVALID_INPUT");
        assert_eq!(
            missing_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-REQUEST"
        );

        let duplicate = initialization_request(Value::Null)
            .to_string()
            .replace("\"gameDay\":7", "\"gameDay\":7,\"gameDay\":8");
        let duplicate_response = parse(&evaluate_json(&duplicate));
        assert_eq!(duplicate_response["status"], "INVALID_INPUT");
        assert_eq!(
            duplicate_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-REQUEST"
        );

        let invalid_fallback = initialization_request(fallback_json("not-a-sha256"));
        let invalid_response = parse(&evaluate_json(&invalid_fallback.to_string()));
        assert_eq!(invalid_response["status"], "INVALID_INPUT");
        assert_eq!(
            invalid_response["diagnosticCode"],
            "SXB-COMPANY-OBSERVATION-INPUT"
        );
    }

    #[test]
    fn assembly_accepts_preclassified_batch_without_reuploading_market_payloads() {
        let mut request = assembly_request(false, Vec::new());
        request["observation"]["markets"] = json!([]);
        let response = parse(&evaluate_json(&request.to_string()));
        assert_eq!(response["status"], "ASSEMBLED");
        assert_eq!(response["diagnosticCode"], Value::Null);
        assert!(response["companyDayObservation"].is_object());
    }

    #[test]
    fn assembly_rejects_negative_day_overflow_and_missing_nullable_field() {
        let mut negative = assembly_request(false, Vec::new());
        negative["gameDay"] = json!(-1);
        let negative_response = parse(&evaluate_json(&negative.to_string()));
        assert_eq!(negative_response["status"], "INVALID_INPUT");
        assert_eq!(
            negative_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-INPUT"
        );

        let mut overflow = assembly_request(false, Vec::new());
        overflow["observation"]["markets"][0]["industryIncomeMinorUnits"] =
            json!(9_223_372_036_854_775_807_i64);
        overflow["observation"]["markets"][0]["industries"][0]["incomeMinorUnits"] =
            json!(9_223_372_036_854_775_807_i64);
        let mut second = overflow["observation"]["markets"][0]["industries"][0].clone();
        second["id"] = json!("orbitalworks");
        overflow["observation"]["markets"][0]["industries"]
            .as_array_mut()
            .expect("industries")
            .push(second);
        let overflow_response = parse(&evaluate_json(&overflow.to_string()));
        assert_eq!(overflow_response["status"], "INVALID_INPUT");
        assert_eq!(
            overflow_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-INPUT"
        );
        let overflow_classification = parse(&evaluate_json(
            &json!({
                "operation": "CLASSIFY_MARKETS",
                "markets": [overflow["observation"]["markets"][0].clone()]
            })
            .to_string(),
        ));
        assert_eq!(overflow_classification["status"], "INVALID_INPUT");
        assert_eq!(
            overflow_classification["diagnosticCode"],
            "SXB-ECONOMY-ALLOCATION-OVERFLOW"
        );

        let mut missing = assembly_request(false, Vec::new());
        missing
            .as_object_mut()
            .expect("request object")
            .remove("shutdownLedgerLastGameDay");
        let missing_response = parse(&evaluate_json(&missing.to_string()));
        assert_eq!(missing_response["status"], "INVALID_INPUT");
        assert_eq!(
            missing_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-REQUEST"
        );
    }

    fn projection_request() -> Value {
        json!({
            "operation": "PROJECT_OBSERVATION_SOURCES",
            "industries": [
                {
                    "id": "heavy-industry",
                    "sourceModId": "vanilla",
                    "tags": ["Manufacturing", "Industrial"],
                    "industry": true,
                    "structure": false,
                    "other": false,
                    "functional": true,
                    "disrupted": false,
                    "building": false,
                    "upgrading": false,
                    "incomeMinorUnits": 30000,
                    "upkeepMinorUnits": 10000,
                    "disruptedDaysMilli": 60000,
                    "supplyCommodityIds": ["ore"],
                    "demandCommodityIds": ["supplies"],
                    "evidenceSources": [
                        {
                            "status": "VALUE",
                            "sourceId": "provider.a",
                            "permanentDamageMinorUnits": 500,
                            "restartCostMinorUnits": 300
                        },
                        {
                            "status": "VALUE",
                            "sourceId": "provider.b",
                            "permanentDamageMinorUnits": 500,
                            "restartCostMinorUnits": 300
                        }
                    ]
                },
                {
                    "id": "orbital-works",
                    "sourceModId": "mod.industry",
                    "tags": ["Orbital"],
                    "industry": true,
                    "structure": false,
                    "other": false,
                    "functional": true,
                    "disrupted": false,
                    "building": false,
                    "upgrading": false,
                    "incomeMinorUnits": null,
                    "upkeepMinorUnits": 4000,
                    "disruptedDaysMilli": 0,
                    "supplyCommodityIds": ["machinery", "fuel"],
                    "demandCommodityIds": [],
                    "evidenceSources": [
                        {
                            "status": "VALUE",
                            "sourceId": "provider.a",
                            "permanentDamageMinorUnits": null,
                            "restartCostMinorUnits": null
                        },
                        {
                            "status": "VALUE",
                            "sourceId": "provider.b",
                            "permanentDamageMinorUnits": 700,
                            "restartCostMinorUnits": 100
                        }
                    ]
                }
            ],
            "commodities": [
                {
                    "id": "ore",
                    "sourceModId": "vanilla",
                    "tags": ["Raw", "Industrial"],
                    "availableUnits": 10,
                    "maxSupplyUnits": 20,
                    "maxDemandUnits": 5,
                    "stockpileUnits": 30,
                    "basePriceRaw": 100000,
                    "supplyPriceRaw": 110000,
                    "demandPriceRaw": 90000,
                    "exportIncome": 3,
                    "demandValue": 2,
                    "deficitUnits": 2,
                    "excessUnits": 0,
                    "illegal": false,
                    "supplyLegal": true,
                    "demandLegal": true,
                    "exportMarketSharePpm": 250000,
                    "marketValueSharePpm": 400000,
                    "maxExportGlobal": 1000,
                    "maxExportForFaction": 500,
                    "marketValueRaw": null,
                    "marketValueOutsideFactionRaw": null
                },
                {
                    "id": "fuel",
                    "sourceModId": "mod.resource",
                    "tags": [],
                    "availableUnits": 15,
                    "maxSupplyUnits": 20,
                    "maxDemandUnits": 10,
                    "stockpileUnits": 40,
                    "basePriceRaw": 50000,
                    "supplyPriceRaw": 55000,
                    "demandPriceRaw": 45000,
                    "exportIncome": 0,
                    "demandValue": 0,
                    "deficitUnits": 0,
                    "excessUnits": 3,
                    "illegal": true,
                    "supplyLegal": false,
                    "demandLegal": true,
                    "exportMarketSharePpm": null,
                    "marketValueSharePpm": null,
                    "maxExportGlobal": 800,
                    "maxExportForFaction": null,
                    "marketValueRaw": null,
                    "marketValueOutsideFactionRaw": null
                }
            ],
            "conditions": [
                {
                    "conditionId": "recent_unrest",
                    "instanceId": "unrest-a",
                    "sourceModId": "vanilla",
                    "relatedCommodityIds": ["ore"],
                    "tags": ["Unrest", "Event"]
                },
                {
                    "conditionId": "trade_disruption",
                    "instanceId": "trade-b",
                    "sourceModId": "mod.events",
                    "relatedCommodityIds": ["ore", "fuel"],
                    "tags": ["Trade", "Disruption"]
                }
            ],
            "priceUpdates": [
                {
                    "marketId": "market-a",
                    "commodityId": "ore",
                    "state": "EXPENSIVE",
                    "supplyPriceRaw": 100000,
                    "demandPriceRaw": null,
                    "demandRaw": 500,
                    "availableRaw": null,
                    "timestamp": 44
                }
            ],
            "events": [
                {
                    "eventType": "listener.player_market_transaction",
                    "eventId": "event-a",
                    "stage": "signal_attention",
                    "marketId": "market-a",
                    "factionId": "hegemony",
                    "relatedCommodityIds": ["food"],
                    "priceUpdates": []
                }
            ],
            "markets": [
                {
                    "marketId": "market-a",
                    "factionId": "Hegemony",
                    "size": 5,
                    "playerOwned": false,
                    "stabilityMilli": 50000,
                    "netIncomeMinorUnits": 10000,
                    "grossIncomeMinorUnits": null,
                    "exportIncomeMinorUnits": 2000,
                    "industryIncomeMinorUnits": 30000,
                    "industryUpkeepMinorUnits": 10000,
                    "tags": ["Industrial", "Core"],
                    "industryIds": ["orbital-works", "heavy-industry"],
                    "industryRefs": [0, 1],
                    "commodityRefs": [0, 1],
                    "conditionRefs": [0, 1]
                }
            ]
        })
    }

    #[test]
    fn project_observation_sources_returns_hashes_and_merged_evidence() {
        let request = projection_request();
        let response = parse(&evaluate_json(&request.to_string()));
        assert_eq!(response["status"], "PROJECTED");
        assert!(response["diagnosticCode"].is_null());
        assert!(response["classification"].is_null());
        assert!(response["companyDayObservation"].is_null());
        let projection = &response["sourceProjection"];
        assert_eq!(projection["industries"].as_array().map(Vec::len), Some(2));
        assert_eq!(
            projection["industries"][0]["sourceHash"],
            "6efa8c6500c2ca9037756070f5e59e82632c25acc2ba9c36ff5274dfd4eb5d66"
        );
        assert_eq!(
            projection["industries"][0]["permanentDamageMinorUnits"],
            500
        );
        assert_eq!(projection["industries"][0]["restartCostMinorUnits"], 300);
        assert_eq!(
            projection["industries"][1]["sourceHash"],
            "7258fb54253452192609ad8e44a4497d11557c13b049717fc882b0a35643dcab"
        );
        assert_eq!(
            projection["industries"][1]["permanentDamageMinorUnits"],
            700
        );
        assert_eq!(projection["industries"][1]["restartCostMinorUnits"], 100);
        assert_eq!(
            projection["commodities"][0]["sourceHash"],
            "59214e5da9bce9434d7b6417d5470b76c51af26b06710d0e2f4266e0a0d0b240"
        );
        assert_eq!(
            projection["commodities"][1]["sourceHash"],
            "bb0a3fcc0056c9ac32b3e094e10b3253f63fb2a7d8070ccdf9591958133bc1e9"
        );
        assert_eq!(
            projection["conditions"][0]["sourceHash"],
            "36a2ee8ff7991709c4f87886d5474dc85409cd7ff56a50f7dc9f68266129ddd7"
        );
        assert_eq!(
            projection["conditions"][1]["sourceHash"],
            "681a7b27ca1a5a2115a1d394ebcbc9a1cda3df49b6531e50da5e5e3914f9904c"
        );
        assert_eq!(
            projection["priceUpdates"][0]["sourceHash"],
            "683fc14d0f89dd292fc46d341fe5808b1b103dacc520c28e13c22c39c48f8e58"
        );
        assert_eq!(
            projection["events"][0]["sourceHash"],
            "29062315c6bc266cf7ad5e4c75b8f5be13ed4be81c67f248ff2a5a437ff8e4e6"
        );
        assert_eq!(
            projection["markets"][0]["sourceHash"],
            "64846d3a4683542205c77f484c91a8fbd3371d6d95537b34c16010b2b0ea14f6"
        );
    }

    #[test]
    fn project_observation_sources_rejects_unknown_missing_duplicate_and_bad_refs() {
        let mut missing = projection_request();
        missing["markets"][0]
            .as_object_mut()
            .expect("market")
            .remove("grossIncomeMinorUnits");
        let missing_response = parse(&evaluate_json(&missing.to_string()));
        assert_eq!(missing_response["status"], "INVALID_INPUT");
        assert_eq!(
            missing_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-REQUEST"
        );

        let mut extra = projection_request();
        extra["industries"][0]["evidenceSources"][0]["extra"] = json!(true);
        let extra_response = parse(&evaluate_json(&extra.to_string()));
        assert_eq!(extra_response["status"], "INVALID_INPUT");
        assert_eq!(
            extra_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-REQUEST"
        );

        let mut duplicate = projection_request();
        let source = duplicate["industries"][0]["evidenceSources"][0].clone();
        duplicate["industries"][0]["evidenceSources"]
            .as_array_mut()
            .expect("evidence sources")
            .push(source);
        let duplicate_response = parse(&evaluate_json(&duplicate.to_string()));
        assert_eq!(duplicate_response["status"], "INVALID_INPUT");
        assert_eq!(
            duplicate_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-INPUT"
        );

        let mut bad_source = projection_request();
        bad_source["industries"][0]["evidenceSources"][0]["sourceId"] = json!("bad source");
        let bad_source_response = parse(&evaluate_json(&bad_source.to_string()));
        assert_eq!(bad_source_response["status"], "INVALID_INPUT");
        assert_eq!(
            bad_source_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-INPUT"
        );

        let mut bad_ref = projection_request();
        bad_ref["markets"][0]["conditionRefs"] = json!([99]);
        let bad_ref_response = parse(&evaluate_json(&bad_ref.to_string()));
        assert_eq!(bad_ref_response["status"], "INVALID_INPUT");
        assert_eq!(
            bad_ref_response["diagnosticCode"],
            "SXB-ECONOMY-OBSERVATION-INPUT"
        );
    }
}
