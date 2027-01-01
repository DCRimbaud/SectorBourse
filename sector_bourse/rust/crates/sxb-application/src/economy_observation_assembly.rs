//! 经济观察分类与公司日观察装配的单入口应用流程。
//!
//! 职责：从宿主原始市场观察推导行业财务分摊、商品回退、分类、公司投影、市场覆盖集合、
//! 生命周期策略与停产证据，并生成完整公司日观察事实。
//! 边界：只消费不可变显式事实，不访问游戏 API、JNI、UI、文件或持久化状态。

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_corporate::{
    is_quarter_close_game_day, CompanyAggregationKindV1, CompanyCatalogEntryV1, CompanyCatalogV1,
    CompanyLifecyclePolicyV1, CompanyObservationBatchV1, CompanyQuarterlyFinancialObservationV1,
    CompanyScanStatus, IndustryDisruptionFacilityEvidenceV1, MobileOperatingObservationV1,
};

use crate::economy_commodity_policy::{
    classify_commodity_for_company, commodity_categories, has_commodity_supply_evidence,
    is_eligible_company_commodity, CommodityPolicyInputV1, COMMODITY_ANCHOR_CATEGORY_V1,
};
use crate::economy_company_observation_factory::EconomyCompanyObservationErrorV1;
use crate::economy_company_observation_factory::{
    create_economy_company_observation_batch,
    create_economy_company_observation_batch_with_evidence,
    create_fallback_company_observation_batch, project_economy_company_observations,
    EconomyCompanyObservationProjectionFactV1, EconomyCompanyObservationSourceFactV1,
    EconomyCompanyObservationSourceKindV1, FallbackCompanyObservationIdentityFactV1,
};
use crate::economy_company_projection::{
    project_economy_company_batch, EconomyCompanyProjectionAggregationKeyFactV1,
    EconomyCompanyProjectionBatchV1, EconomyCompanyProjectionClassificationBatchFactV1,
    EconomyCompanyProjectionClassificationFactV1, EconomyCompanyProjectionErrorV1,
    EconomyCompanyProjectionObservationFactV1, EconomyCompanyProjectionOperationalEvidenceFactV1,
    EconomyCompanyProjectionPolicyFactV1, EconomyIndustryKindV1,
};
use crate::economy_metric_allocation::{allocate_economy_metric, EconomyMetricAllocationErrorV1};
use crate::economy_sector_classifier::{
    classify_economy_sectors, EconomyAggregationKindV1, EconomyClassificationStatusV1,
    EconomyClassifierErrorV1, EconomyCommodityObservationFactV1, EconomyIndustryObservationFactV1,
    EconomySectorClassificationDecisionV1, EconomySectorDefinitionV1, EconomySectorRoleV1,
};
use crate::industry_disruption_valuation::{
    IndustryDisruptionClassificationV1, IndustryDisruptionObservationV1,
};
use crate::npc_equity_bootstrap::bootstrap_npc_equity_lifecycle_policy_v1;

const COMMODITY_OBSERVATION_DOMAIN: &str = "SXB_ECONOMY_COMMODITY_OBSERVATION_V1";
const INDUSTRY_OBSERVATION_DOMAIN: &str = "SXB_ECONOMY_INDUSTRY_OBSERVATION_V1";
const SECTOR_DEFINITION_DOMAIN: &str = "SXB_ECONOMY_SECTOR_DEFINITION_V1";
const AGGREGATION_KEY_DOMAIN: &str = "SXB_ECONOMY_AGGREGATION_KEY_V1";
const CLASSIFICATION_DOMAIN: &str = "SXB_ECONOMY_SECTOR_CLASSIFICATION_V1";
const OBSERVATION_SET_DOMAIN: &str = "SXB_ECONOMY_OBSERVATION_SET_V1";
const CLASSIFICATION_BATCH_DOMAIN: &str = "SXB_ECONOMY_CLASSIFICATION_BATCH_V1";
const STRUCTURED_DISRUPTION_COST_MARKER: &str = "structured-disruption-cost-v1";
/// 首日初始化占用捕获序号 0；同一游戏日首次收盘观察必须推进到 1。
const DAILY_OBSERVATION_CAPTURE_SEQUENCE: i64 = 1;
const MAX_IDENTIFIER_UTF16: usize = 256;
const MAX_DISPLAY_NAME_UTF16: usize = 512;
const MAX_MARKET_ID_UTF16: usize = 128;
const MAX_STABLE_SECTOR_BYTES: usize = 128;
const FULL_DIRECT_VALUE_SCALE: i64 = 10_000;

/// 经济观察分类与公司日装配的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EconomyObservationAssemblyErrorV1 {
    /// 输入、重复身份、范围或闭合关系不合法。
    InvalidInput,
    /// 分类规则表、规则匹配或角色输入不合法。
    Classifier(EconomyClassifierErrorV1),
    /// 市场级到行业级财务分摊溢出。
    Allocation(EconomyMetricAllocationErrorV1),
    /// 公司投影、政策或目录闭合不合法。
    Projection(EconomyCompanyProjectionErrorV1),
    /// 公司观察批次构造不合法。
    CompanyObservation(EconomyCompanyObservationErrorV1),
}

impl EconomyObservationAssemblyErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput => "SXB-ECONOMY-OBSERVATION-INPUT",
            Self::Classifier(error) => error.diagnostic_code(),
            Self::Allocation(error) => error.diagnostic_code(),
            Self::Projection(error) => error.diagnostic_code(),
            Self::CompanyObservation(error) => error.diagnostic_code(),
        }
    }
}

impl Display for EconomyObservationAssemblyErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.diagnostic_code())
    }
}

impl std::error::Error for EconomyObservationAssemblyErrorV1 {}

/// 宿主市场商品观察的不可变原始事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyHostCommodityObservationV1 {
    /// 稳定商品标识。
    pub id: String,
    /// 来源 Mod 标识；原版商品使用 `vanilla`。
    pub source_mod_id: String,
    /// 原版商品需求类别或 Mod 自定义需求类别。
    pub demand_class: String,
    /// 展示名称。
    pub display_name: String,
    /// 公开标签原始值。
    pub tags: Vec<String>,
    /// 当前势力是否把该商品列为违禁品。
    pub illegal: bool,
    /// 当前市场是否允许合法供给。
    pub supply_legal: bool,
    /// 当前市场是否允许合法需求。
    pub demand_legal: bool,
    /// 当前可用数量。
    pub available_units: i32,
    /// 最大供给数量。
    pub max_supply_units: i32,
    /// 最大需求数量。
    pub max_demand_units: i32,
    /// 基础价格，原始最小价格单位。
    pub base_price_raw: i64,
    /// 供给价格，原始最小价格单位。
    pub supply_price_raw: i64,
    /// 需求价格，原始最小价格单位。
    pub demand_price_raw: i64,
    /// 商品出口收入，单位万分之一信用点。
    pub export_income: i32,
    /// 商品需求价值，单位万分之一信用点。
    pub demand_value: i32,
}

/// 宿主行业观察的不可变原始事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyHostIndustryObservationV1 {
    /// 稳定行业标识。
    pub id: String,
    /// 展示名称。
    pub display_name: String,
    /// 是否为普通行业。
    pub industry: bool,
    /// 是否为结构设施。
    pub structure: bool,
    /// 是否为其他工业类型。
    pub other: bool,
    /// 当前是否运转。
    pub functional: bool,
    /// 当前是否停产。
    pub disrupted: bool,
    /// 当前是否建设中。
    pub building: bool,
    /// 当前是否升级中。
    pub upgrading: bool,
    /// 当前收入，单位万分之一信用点。
    pub income_minor_units: Option<i64>,
    /// 当前维护费，单位万分之一信用点。
    pub upkeep_minor_units: Option<i64>,
    /// 剩余停产时间，单位千分之一游戏日。
    pub disrupted_days_milli: Option<i64>,
    /// 公开标签原始值。
    pub tags: Vec<String>,
    /// 供给商品标识原始列表。
    pub supply_commodity_ids: Vec<String>,
    /// 需求商品标识原始列表。
    pub demand_commodity_ids: Vec<String>,
    /// 显式永久损伤证据。
    pub permanent_damage_minor_units: Option<i64>,
    /// 显式重启成本证据。
    pub restart_cost_minor_units: Option<i64>,
}

/// 宿主市场观察的不可变原始事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyHostMarketObservationV1 {
    /// 稳定市场标识。
    pub market_id: String,
    /// 稳定势力标识。
    pub faction_id: String,
    /// 市场是否由玩家拥有。
    pub player_owned: bool,
    /// 市场工业收入总量。
    pub industry_income_minor_units: Option<i64>,
    /// 市场总收入。
    pub gross_income_minor_units: Option<i64>,
    /// 市场净收入。
    pub net_income_minor_units: Option<i64>,
    /// 市场出口收入。
    pub export_income_minor_units: Option<i64>,
    /// 市场工业维护费总量。
    pub industry_upkeep_minor_units: Option<i64>,
    /// 市场工业观察。
    pub industries: Vec<EconomyHostIndustryObservationV1>,
    /// 市场经济商品观察。
    pub commodities: Vec<EconomyHostCommodityObservationV1>,
}

/// 公司日观察完整性与失败计数事实。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct EconomyObservationCompletenessFactV1 {
    /// 可见市场数。
    pub visible_market_count: u32,
    /// 读取失败并跳过的市场数。
    pub failed_market_count: u32,
    /// 读取失败并跳过的行业数。
    pub failed_industry_count: u32,
    /// 读取失败并跳过的商品数。
    pub failed_commodity_count: u32,
}

/// 既有公司状态提供的目录模式与市场覆盖事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyCoverageFactV1 {
    /// 公司聚合形式。
    pub aggregation_kind: CompanyAggregationKindV1,
    /// 可选独立市场身份。
    pub independent_market_id: Option<String>,
    /// 当前覆盖市场集合。
    pub covered_market_ids: Vec<String>,
    /// 最近完整扫描中缺失的已覆盖市场集合。
    pub missing_market_ids: Vec<String>,
}

/// 单个商品的闭合经济观察投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCommodityObservationProjectionV1 {
    /// 稳定商品标识。
    pub commodity_id: String,
    /// 规范化商品标识。
    pub normalized_commodity_id: String,
    /// 可选展示名称。
    pub display_name: Option<String>,
    /// 可选源数量。
    pub source_quantity: Option<i64>,
    /// 规范化标签。
    pub tags: Vec<String>,
    /// 规范化类别。
    pub categories: Vec<String>,
    /// 规范观察哈希。
    pub observation_hash: String,
}

/// 单个行业的闭合经济观察投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyIndustryObservationProjectionV1 {
    /// 稳定市场标识。
    pub market_id: String,
    /// 稳定势力标识。
    pub faction_id: String,
    /// 规范化势力标识。
    pub normalized_faction_id: String,
    /// 稳定行业标识。
    pub industry_id: String,
    /// 规范化行业标识。
    pub normalized_industry_id: String,
    /// 可选展示名称。
    pub industry_name: Option<String>,
    /// 可选源数量。
    pub source_quantity: Option<i64>,
    /// 行业来源类型。
    pub kind: EconomyIndustryKindV1,
    /// 所有权与运营证据。
    pub operational_evidence: EconomyCompanyProjectionOperationalEvidenceFactV1,
    /// 已分摊或回退后的收入。
    pub income_minor_units: Option<i64>,
    /// 已分摊或回退后的维护费。
    pub upkeep_minor_units: Option<i64>,
    /// 剩余停产时间。
    pub disrupted_days_milli: Option<i64>,
    /// 显式永久损伤证据。
    pub permanent_damage_minor_units: Option<i64>,
    /// 显式重启成本证据。
    pub restart_cost_minor_units: Option<i64>,
    /// 规范化标签。
    pub tags: Vec<String>,
    /// 规范化类别。
    pub categories: Vec<String>,
    /// 已去重并规范排序的关联商品。
    pub commodities: Vec<EconomyCommodityObservationProjectionV1>,
    /// 规范观察哈希。
    pub observation_hash: String,
}

/// 单条行业分类的闭合结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomySectorClassificationResultProjectionV1 {
    /// 分类规范哈希。
    pub classification_hash: String,
    /// 分类状态。
    pub status: EconomyClassificationStatusV1,
    /// 胜出语义行业；仅分类成功时存在。
    pub sector: Option<EconomySectorDefinitionV1>,
    /// 胜出规则键；仅分类成功时存在。
    pub selected_rule_key: Option<String>,
    /// 最高优先级候选规则键。
    pub candidate_rule_keys: Vec<String>,
    /// 分类聚合键。
    pub aggregation_key: EconomyCompanyProjectionAggregationKeyFactV1,
    /// 完整原始行业观察。
    pub observation: EconomyIndustryObservationProjectionV1,
}

/// 标准排序后的完整经济分类批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomySectorClassificationBatchProjectionV1 {
    /// 观察集规范哈希。
    pub observation_set_hash: String,
    /// 分类批次规范哈希。
    pub classification_hash: String,
    /// 按市场、势力、行业与证据排序的结果。
    pub results: Vec<EconomySectorClassificationResultProjectionV1>,
}

/// 公司日观察装配所需的完整领域输出。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyDayObservationAssemblyV1 {
    /// 已关闭市场日。
    pub game_day: i64,
    /// 本次实际生效的公司目录。
    pub catalog: CompanyCatalogV1,
    /// 完整公司观察批次。
    pub batch: CompanyObservationBatchV1,
    /// 冻结的默认公司生命周期策略。
    pub lifecycle_policy: CompanyLifecyclePolicyV1,
    /// 完整停产证据；缺失表示本次未观察停产基线。
    pub shutdown_evidence: Option<Vec<IndustryDisruptionFacilityEvidenceV1>>,
    /// 本次由活跃移动市场投影出的原始经营贡献，不属于固定市场批次。
    pub mobile_operating_observations: Vec<MobileOperatingObservationV1>,
    /// 仅在季末日填充的公司原始财务事实；非季末日保持空以压缩日常载荷。
    pub quarterly_financial_observations: Vec<CompanyQuarterlyFinancialObservationV1>,
}

/// 首日启动时可由 Rust 直接生成的公司日初始化 fallback 来源。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyBootstrapFallbackFactV1 {
    /// fallback 公司的稳定身份。
    pub company: FallbackCompanyObservationIdentityFactV1,
    /// fallback 来源市场标识。
    pub market_id: String,
    /// 来源市场的规范证据哈希。
    pub source_evidence_hash: String,
    /// 来源市场是否由玩家拥有。
    pub player_owned: bool,
}

#[derive(Clone)]
struct PreparedCommoditySource {
    source_mod_id: String,
    demand_class: String,
    display_name: String,
    tags: Vec<String>,
    illegal: bool,
    supply_legal: bool,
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

struct PreparedIndustrySource {
    id: String,
    display_name: String,
    industry: bool,
    structure: bool,
    other: bool,
    functional: bool,
    disrupted: bool,
    building: bool,
    upgrading: bool,
    income_minor_units: Option<i64>,
    upkeep_minor_units: Option<i64>,
    disrupted_days_milli: Option<i64>,
    tags: Vec<String>,
    supply_commodity_ids: Vec<String>,
    demand_commodity_ids: Vec<String>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
}

/// 从宿主原始市场观察完成财务选择、分摊、商品投影和行业分类。
pub fn classify_economy_market_observations(
    markets: &[EconomyHostMarketObservationV1],
) -> Result<EconomySectorClassificationBatchProjectionV1, EconomyObservationAssemblyErrorV1> {
    let prepared = prepare_market_observations(markets)?;
    let decisions = classify_economy_sectors(true, &[], &prepared.classifier_observations)
        .map_err(EconomyObservationAssemblyErrorV1::Classifier)?;
    finish_classification(prepared.observations, decisions)
}

/// 从原始市场观察装配一个完整且可直接交给公司日事务的观察结果。
#[allow(clippy::too_many_arguments)]
pub fn assemble_economy_company_day_observation(
    completeness: EconomyObservationCompletenessFactV1,
    markets: &[EconomyHostMarketObservationV1],
    company_states: &[EconomyCompanyCoverageFactV1],
    catalog_entries: &[CompanyCatalogEntryV1],
    projection_policy: &EconomyCompanyProjectionPolicyFactV1,
    game_day: i64,
    shutdown_ledger_last_game_day: Option<i64>,
) -> Result<EconomyCompanyDayObservationAssemblyV1, EconomyObservationAssemblyErrorV1> {
    assemble_economy_company_day_observation_with_mobile_markets(
        completeness,
        markets,
        company_states,
        catalog_entries,
        projection_policy,
        game_day,
        shutdown_ledger_last_game_day,
        &[],
    )
}

/// 从原始市场观察装配公司日事实，并把指定移动市场的经营贡献隔离出固定市场批次。
#[allow(clippy::too_many_arguments)]
pub fn assemble_economy_company_day_observation_with_mobile_markets(
    completeness: EconomyObservationCompletenessFactV1,
    markets: &[EconomyHostMarketObservationV1],
    company_states: &[EconomyCompanyCoverageFactV1],
    catalog_entries: &[CompanyCatalogEntryV1],
    projection_policy: &EconomyCompanyProjectionPolicyFactV1,
    game_day: i64,
    shutdown_ledger_last_game_day: Option<i64>,
    mobile_market_ids: &[String],
) -> Result<EconomyCompanyDayObservationAssemblyV1, EconomyObservationAssemblyErrorV1> {
    validate_observation_input(completeness, markets, game_day)?;
    let classification = classify_economy_market_observations(markets)?;
    let projection_input = projection_input(&classification);
    let disruptions = disruption_classifications_from_classification(&classification);
    let mobile_market_ids = normalize_mobile_market_ids(mobile_market_ids)?;
    let (fixed_classification, fixed_disruptions, mobile_classification) =
        split_mobile_classification(&projection_input, &disruptions, &mobile_market_ids)?;
    assemble_classified_company_day_observation(
        completeness,
        &fixed_classification,
        &fixed_disruptions,
        company_states,
        catalog_entries,
        projection_policy,
        game_day,
        shutdown_ledger_last_game_day,
        mobile_classification.as_ref(),
    )
}

/// 使用已完成的分类和停产证据装配公司日观察，避免再次分类同一批市场。
///
/// 分类批次与停产证据必须逐项具有相同分类哈希；分类输入由 ABI 层完成严格字段解析，
/// 本入口仍校验完整性计数、游戏日以及公司覆盖/目录/投影闭合。
#[allow(clippy::too_many_arguments)]
pub fn assemble_economy_company_day_observation_from_classification(
    completeness: EconomyObservationCompletenessFactV1,
    classification: &EconomyCompanyProjectionClassificationBatchFactV1,
    disruptions: &[IndustryDisruptionClassificationV1],
    company_states: &[EconomyCompanyCoverageFactV1],
    catalog_entries: &[CompanyCatalogEntryV1],
    projection_policy: &EconomyCompanyProjectionPolicyFactV1,
    game_day: i64,
    shutdown_ledger_last_game_day: Option<i64>,
) -> Result<EconomyCompanyDayObservationAssemblyV1, EconomyObservationAssemblyErrorV1> {
    assemble_economy_company_day_observation_from_classification_with_mobile_markets(
        completeness,
        classification,
        disruptions,
        company_states,
        catalog_entries,
        projection_policy,
        game_day,
        shutdown_ledger_last_game_day,
        &[],
    )
}

/// 使用已完成分类装配公司日观察，并把指定移动市场从固定覆盖和停产证据中隔离。
#[allow(clippy::too_many_arguments)]
pub fn assemble_economy_company_day_observation_from_classification_with_mobile_markets(
    completeness: EconomyObservationCompletenessFactV1,
    classification: &EconomyCompanyProjectionClassificationBatchFactV1,
    disruptions: &[IndustryDisruptionClassificationV1],
    company_states: &[EconomyCompanyCoverageFactV1],
    catalog_entries: &[CompanyCatalogEntryV1],
    projection_policy: &EconomyCompanyProjectionPolicyFactV1,
    game_day: i64,
    shutdown_ledger_last_game_day: Option<i64>,
    mobile_market_ids: &[String],
) -> Result<EconomyCompanyDayObservationAssemblyV1, EconomyObservationAssemblyErrorV1> {
    validate_classification_observation(completeness, classification, disruptions, game_day)?;
    let mobile_market_ids = normalize_mobile_market_ids(mobile_market_ids)?;
    let (fixed_classification, fixed_disruptions, mobile_classification) =
        split_mobile_classification(classification, disruptions, &mobile_market_ids)?;
    assemble_classified_company_day_observation(
        completeness,
        &fixed_classification,
        &fixed_disruptions,
        company_states,
        catalog_entries,
        projection_policy,
        game_day,
        shutdown_ledger_last_game_day,
        mobile_classification.as_ref(),
    )
}

/// 从已由 Rust 生成的分类事实装配首日公司日初始化对象。
///
/// 无 `fallback` 时按公司投影生成普通观察批次；存在 `fallback` 时生成单市场非基本面批次。
/// 无论走哪条路径，都会校验完整分类事实、目录与投影政策，并在观察完整时才导出停产证据。
#[allow(clippy::too_many_arguments)]
pub fn assemble_economy_company_day_initialization(
    completeness: EconomyObservationCompletenessFactV1,
    classification: &EconomyCompanyProjectionClassificationBatchFactV1,
    disruptions: &[IndustryDisruptionClassificationV1],
    catalog_entries: &[CompanyCatalogEntryV1],
    projection_policy: &EconomyCompanyProjectionPolicyFactV1,
    game_day: i64,
    fallback: Option<&EconomyCompanyBootstrapFallbackFactV1>,
) -> Result<EconomyCompanyDayObservationAssemblyV1, EconomyObservationAssemblyErrorV1> {
    assemble_economy_company_day_initialization_with_mobile_markets(
        completeness,
        classification,
        disruptions,
        catalog_entries,
        projection_policy,
        game_day,
        fallback,
        &[],
    )
}

/// 从分类事实装配首日公司日初始化，并把指定移动市场完全排除在固定覆盖与停产证据之外。
#[allow(clippy::too_many_arguments)]
pub fn assemble_economy_company_day_initialization_with_mobile_markets(
    completeness: EconomyObservationCompletenessFactV1,
    classification: &EconomyCompanyProjectionClassificationBatchFactV1,
    disruptions: &[IndustryDisruptionClassificationV1],
    catalog_entries: &[CompanyCatalogEntryV1],
    projection_policy: &EconomyCompanyProjectionPolicyFactV1,
    game_day: i64,
    fallback: Option<&EconomyCompanyBootstrapFallbackFactV1>,
    mobile_market_ids: &[String],
) -> Result<EconomyCompanyDayObservationAssemblyV1, EconomyObservationAssemblyErrorV1> {
    validate_initialization_observation(completeness, classification, disruptions, game_day)?;
    let mobile_market_ids = normalize_mobile_market_ids(mobile_market_ids)?;
    if fallback.is_some_and(|value| mobile_market_ids.contains(&value.market_id)) {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    let (fixed_classification, fixed_disruptions, _) =
        split_mobile_classification(classification, disruptions, &mobile_market_ids)?;
    let validated_catalog = CompanyCatalogV1::of(catalog_entries.to_vec())
        .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?;
    let projection_batch = project_economy_company_batch(
        &fixed_classification,
        projection_policy,
        catalog_entries,
        game_day,
        1,
    )
    .map_err(EconomyObservationAssemblyErrorV1::Projection)?;
    let batch = if let Some(fallback) = fallback {
        create_fallback_company_observation_batch(
            &fallback.company,
            &fallback.market_id,
            &fallback.source_evidence_hash,
            fallback.player_owned,
            game_day,
            false,
        )
        .map_err(EconomyObservationAssemblyErrorV1::CompanyObservation)?
    } else {
        create_economy_company_observation_batch(
            &observation_projection_facts(&projection_batch),
            &projection_batch.projection_batch_hash,
            game_day,
            0,
            false,
            &[],
        )
        .map_err(EconomyObservationAssemblyErrorV1::CompanyObservation)?
    };
    let lifecycle_policy = bootstrap_npc_equity_lifecycle_policy_v1()
        .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?;
    let shutdown_evidence = if observation_is_complete(completeness) {
        let mut evidence = Vec::with_capacity(fixed_disruptions.len());
        for disruption in &fixed_disruptions {
            let observation = &disruption.observation;
            evidence.push(
                IndustryDisruptionFacilityEvidenceV1::new(
                    format!("{}:{}", observation.market_id, observation.industry_id),
                    observation.monthly_income_minor_units,
                    observation.remaining_disrupted_days_milli,
                    observation.permanent_damage_minor_units,
                    observation.restart_cost_minor_units,
                    observation.functional,
                    observation.disrupted,
                )
                .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?,
            );
        }
        Some(evidence)
    } else {
        None
    };
    Ok(EconomyCompanyDayObservationAssemblyV1 {
        game_day,
        catalog: validated_catalog,
        batch,
        lifecycle_policy,
        shutdown_evidence,
        mobile_operating_observations: Vec::new(),
        quarterly_financial_observations: Vec::new(),
    })
}

/// 从完整分类中排除指定移动市场并重算固定分类批次规范哈希。
///
/// 该入口供固定公司投影的 ABI 适配层使用；移动市场只能经独立经营观察通道进入系统。
pub fn exclude_mobile_market_classifications(
    classification: &EconomyCompanyProjectionClassificationBatchFactV1,
    mobile_market_ids: &[String],
) -> Result<EconomyCompanyProjectionClassificationBatchFactV1, EconomyObservationAssemblyErrorV1> {
    let mobile_market_ids = normalize_mobile_market_ids(mobile_market_ids)?;
    if mobile_market_ids.is_empty() {
        return Ok(classification.clone());
    }
    let fixed_results = classification
        .results
        .iter()
        .filter(|result| !mobile_market_ids.contains(&result.observation.market_id))
        .cloned()
        .collect::<Vec<_>>();
    if fixed_results.len() == classification.results.len() {
        return Ok(classification.clone());
    }
    classification_batch_from_results(fixed_results)
}

/// 规范化单条商品观察并派生规范哈希。
pub fn canonicalize_economy_commodity_observation_v1(
    commodity_id: String,
    display_name: Option<String>,
    source_quantity: Option<i64>,
    tags: &[String],
    categories: &[String],
) -> Result<EconomyCommodityObservationProjectionV1, EconomyObservationAssemblyErrorV1> {
    let commodity_id = require_identifier(&commodity_id)?;
    let normalized_commodity_id = commodity_id.to_lowercase();
    let display_name = display_name
        .map(|value| require_display_name(&value))
        .transpose()?;
    let tags = normalize_tokens(tags)?;
    let categories = normalize_tokens(categories)?;
    let observation_hash = canonical_commodity_observation_hash(
        &commodity_id,
        &normalized_commodity_id,
        source_quantity,
        &tags,
        &categories,
    )?;
    Ok(EconomyCommodityObservationProjectionV1 {
        commodity_id,
        normalized_commodity_id,
        display_name,
        source_quantity,
        tags,
        categories,
        observation_hash,
    })
}

/// 规范化单条行业观察、排序并去重商品证据后派生规范哈希。
#[allow(clippy::too_many_arguments)]
pub fn canonicalize_economy_industry_observation_v1(
    market_id: String,
    faction_id: String,
    industry_id: String,
    industry_name: Option<String>,
    source_quantity: Option<i64>,
    kind: EconomyIndustryKindV1,
    operational_evidence: EconomyCompanyProjectionOperationalEvidenceFactV1,
    income_minor_units: Option<i64>,
    upkeep_minor_units: Option<i64>,
    disrupted_days_milli: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    tags: &[String],
    categories: &[String],
    mut commodities: Vec<EconomyCommodityObservationProjectionV1>,
) -> Result<EconomyIndustryObservationProjectionV1, EconomyObservationAssemblyErrorV1> {
    let market_id = require_identifier(&market_id)?;
    let faction_id = require_identifier(&faction_id)?;
    let normalized_faction_id = faction_id.to_lowercase();
    let industry_id = require_identifier(&industry_id)?;
    let normalized_industry_id = industry_id.to_lowercase();
    let industry_name = industry_name
        .map(|value| require_display_name(&value))
        .transpose()?;
    if permanent_damage_minor_units.is_some_and(|value| value < 0)
        || restart_cost_minor_units.is_some_and(|value| value < 0)
    {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    let tags = normalize_tokens(tags)?;
    let categories = normalize_tokens(categories)?;
    commodities.sort_by(|left, right| {
        compare_java_text(&left.commodity_id, &right.commodity_id)
            .then_with(|| compare_optional_i64(left.source_quantity, right.source_quantity))
            .then_with(|| compare_java_text(&left.observation_hash, &right.observation_hash))
    });
    let observation_hash = canonical_industry_observation_hash(
        &market_id,
        &faction_id,
        &normalized_faction_id,
        &industry_id,
        &normalized_industry_id,
        source_quantity,
        kind,
        operational_evidence,
        income_minor_units,
        upkeep_minor_units,
        disrupted_days_milli,
        permanent_damage_minor_units,
        restart_cost_minor_units,
        &tags,
        &categories,
        &commodities,
    )?;
    Ok(EconomyIndustryObservationProjectionV1 {
        market_id,
        faction_id,
        normalized_faction_id,
        industry_id,
        normalized_industry_id,
        industry_name,
        source_quantity,
        kind,
        operational_evidence,
        income_minor_units,
        upkeep_minor_units,
        disrupted_days_milli,
        permanent_damage_minor_units,
        restart_cost_minor_units,
        tags,
        categories,
        commodities,
        observation_hash,
    })
}

/// 返回旧版 NPC 运营证据的保守判定。
#[must_use]
pub const fn operating_npc_industry_v1(
    player_owned: bool,
    functional: bool,
    building: bool,
    upgrading: bool,
) -> bool {
    !player_owned && functional && !building && !upgrading
}

/// 规范化带哈希的默认聚合键。
pub fn canonicalize_economy_aggregation_key_v1(
    kind: EconomyAggregationKindV1,
    faction_id: String,
    aggregation_identity: String,
) -> Result<EconomyCompanyProjectionAggregationKeyFactV1, EconomyObservationAssemblyErrorV1> {
    let faction_id = require_identifier(&faction_id)?;
    let normalized_faction_id = faction_id.to_lowercase();
    let aggregation_identity = if kind == EconomyAggregationKindV1::FactionSector {
        require_stable_sector_id(&aggregation_identity)?
    } else {
        require_identifier(&aggregation_identity)?.to_lowercase()
    };
    let key_hash =
        canonical_aggregation_key_hash(kind, &normalized_faction_id, &aggregation_identity)?;
    Ok(EconomyCompanyProjectionAggregationKeyFactV1 {
        kind,
        faction_id,
        normalized_faction_id,
        aggregation_identity,
        key_hash,
    })
}

/// 规范化语义板块定义并返回定义哈希。
pub fn canonicalize_economy_sector_definition_v1(
    sector_id: String,
    role: EconomySectorRoleV1,
) -> Result<(EconomySectorDefinitionV1, String), EconomyObservationAssemblyErrorV1> {
    if role == EconomySectorRoleV1::Unclassified {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    let sector = EconomySectorDefinitionV1 {
        sector_id: require_stable_sector_id(&sector_id)?,
        role,
    };
    let hash = canonical_sector_definition_hash(&sector)?;
    Ok((sector, hash))
}

/// 校验并闭合单条经济行业分类结果。
#[allow(clippy::too_many_arguments)]
pub fn canonicalize_economy_sector_classification_v1(
    observation: EconomyIndustryObservationProjectionV1,
    status: EconomyClassificationStatusV1,
    sector: Option<EconomySectorDefinitionV1>,
    selected_rule_key: Option<String>,
    candidate_rule_keys: &[String],
    aggregation_key: EconomyCompanyProjectionAggregationKeyFactV1,
) -> Result<EconomySectorClassificationResultProjectionV1, EconomyObservationAssemblyErrorV1> {
    let candidate_rule_keys = stable_tokens(candidate_rule_keys)?;
    let selected_rule_key = selected_rule_key
        .map(|value| require_identifier(&value))
        .transpose()?;
    if aggregation_key.normalized_faction_id != observation.normalized_faction_id {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    match status {
        EconomyClassificationStatusV1::Classified => {
            let sector = sector
                .as_ref()
                .ok_or(EconomyObservationAssemblyErrorV1::InvalidInput)?;
            let selected = selected_rule_key
                .as_ref()
                .ok_or(EconomyObservationAssemblyErrorV1::InvalidInput)?;
            if !candidate_rule_keys.contains(selected)
                || aggregation_key.kind != EconomyAggregationKindV1::FactionSector
                || aggregation_key.aggregation_identity != sector.sector_id
            {
                return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
            }
        }
        EconomyClassificationStatusV1::Unclassified | EconomyClassificationStatusV1::Conflict => {
            if sector.is_some() || selected_rule_key.is_some() {
                return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
            }
            if aggregation_key.kind != EconomyAggregationKindV1::FactionUnclassifiedIndustry
                || aggregation_key.aggregation_identity != observation.normalized_industry_id
                || (status == EconomyClassificationStatusV1::Unclassified
                    && !candidate_rule_keys.is_empty())
                || (status == EconomyClassificationStatusV1::Conflict
                    && candidate_rule_keys.is_empty())
            {
                return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
            }
        }
    }
    let classification_hash = canonical_classification_hash(
        &observation.observation_hash,
        status,
        sector.as_ref(),
        selected_rule_key.as_deref(),
        &candidate_rule_keys,
        &aggregation_key.key_hash,
    )?;
    Ok(EconomySectorClassificationResultProjectionV1 {
        classification_hash,
        status,
        sector,
        selected_rule_key,
        candidate_rule_keys,
        aggregation_key,
        observation,
    })
}

/// 规范化分类批次、拒绝重复行业来源并计算观察集与批次哈希。
pub fn canonicalize_economy_classification_batch_v1(
    mut results: Vec<EconomySectorClassificationResultProjectionV1>,
) -> Result<EconomySectorClassificationBatchProjectionV1, EconomyObservationAssemblyErrorV1> {
    let mut source_identities = BTreeSet::new();
    for result in &results {
        let key = (
            result.observation.market_id.clone(),
            result.observation.normalized_faction_id.clone(),
            result.observation.normalized_industry_id.clone(),
        );
        if !source_identities.insert(key) {
            return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
        }
    }
    results.sort_by(|left, right| compare_observations(&left.observation, &right.observation));
    let observation_set_hash = canonical_observation_set_hash(&results)?;
    let classification_hash = canonical_classification_batch_hash(&observation_set_hash, &results)?;
    Ok(EconomySectorClassificationBatchProjectionV1 {
        observation_set_hash,
        classification_hash,
        results,
    })
}

/// 规范化源模组标识符列表：去除空值、`unknown` 并稳定排序去重。
#[must_use]
pub fn canonicalize_economy_source_mod_ids_v1(source_mod_ids: &[String]) -> Vec<String> {
    let mut values = Vec::new();
    for value in source_mod_ids {
        let trimmed = trim_java(value);
        if trimmed.is_empty() || trimmed.to_lowercase() == "unknown" {
            continue;
        }
        values.push(trimmed.to_owned());
    }
    values.sort_by(|left, right| compare_java_text(left, right));
    values.dedup();
    values
}

fn validate_initialization_observation(
    completeness: EconomyObservationCompletenessFactV1,
    classification: &EconomyCompanyProjectionClassificationBatchFactV1,
    disruptions: &[IndustryDisruptionClassificationV1],
    game_day: i64,
) -> Result<(), EconomyObservationAssemblyErrorV1> {
    validate_classification_observation(completeness, classification, disruptions, game_day)
}

fn observation_is_complete(completeness: EconomyObservationCompletenessFactV1) -> bool {
    completeness.visible_market_count > 0
        && completeness.failed_market_count == 0
        && completeness.failed_industry_count == 0
        && completeness.failed_commodity_count == 0
}

fn observation_projection_facts(
    projection_batch: &EconomyCompanyProjectionBatchV1,
) -> Vec<EconomyCompanyObservationProjectionFactV1> {
    projection_batch
        .companies
        .iter()
        .map(|projection| EconomyCompanyObservationProjectionFactV1 {
            company_id: projection.company.company_id().to_owned(),
            faction_id: projection.company.faction_id().to_owned(),
            normalized_sector: projection.company.normalized_sector().to_owned(),
            income_known_sum_minor_units: projection.income.known_sum_minor_units,
            sources: projection
                .sources
                .iter()
                .map(|source| EconomyCompanyObservationSourceFactV1 {
                    market_id: source.market_id.clone(),
                    classification_hash: source.classification_hash.clone(),
                    kind: source_kind(source.kind),
                    player_owned: source.operational_evidence.player_owned,
                    functional: source.operational_evidence.functional,
                    disrupted: source.operational_evidence.disrupted,
                })
                .collect(),
        })
        .collect()
}

fn validate_observation_input(
    completeness: EconomyObservationCompletenessFactV1,
    markets: &[EconomyHostMarketObservationV1],
    game_day: i64,
) -> Result<(), EconomyObservationAssemblyErrorV1> {
    if game_day < 0 {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    let visible_market_count = u32::try_from(markets.len())
        .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?;
    if completeness.visible_market_count != visible_market_count {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    Ok(())
}

fn validate_classification_observation(
    completeness: EconomyObservationCompletenessFactV1,
    classification: &EconomyCompanyProjectionClassificationBatchFactV1,
    disruptions: &[IndustryDisruptionClassificationV1],
    game_day: i64,
) -> Result<(), EconomyObservationAssemblyErrorV1> {
    if game_day < 0 {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    if completeness.visible_market_count == 0 && !classification.results.is_empty() {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    let distinct_markets = classification
        .results
        .iter()
        .map(|result| result.observation.market_id.as_str())
        .collect::<BTreeSet<_>>();
    if u32::try_from(distinct_markets.len())
        .is_ok_and(|count| count > completeness.visible_market_count)
    {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    if classification.results.len() != disruptions.len()
        || classification
            .results
            .iter()
            .zip(disruptions)
            .any(|(result, disruption)| {
                result.classification_hash != disruption.classification_hash
            })
    {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    Ok(())
}

fn disruption_classifications_from_classification(
    classification: &EconomySectorClassificationBatchProjectionV1,
) -> Vec<IndustryDisruptionClassificationV1> {
    classification
        .results
        .iter()
        .map(|result| {
            let observation = &result.observation;
            IndustryDisruptionClassificationV1 {
                classification_hash: result.classification_hash.clone(),
                observation: IndustryDisruptionObservationV1 {
                    market_id: observation.market_id.clone(),
                    industry_id: observation.industry_id.clone(),
                    monthly_income_minor_units: observation.income_minor_units,
                    remaining_disrupted_days_milli: observation.disrupted_days_milli,
                    permanent_damage_minor_units: observation.permanent_damage_minor_units,
                    restart_cost_minor_units: observation.restart_cost_minor_units,
                    functional: observation.operational_evidence.functional,
                    disrupted: observation.operational_evidence.disrupted,
                },
            }
        })
        .collect()
}

#[allow(clippy::too_many_arguments)]
fn assemble_classified_company_day_observation(
    completeness: EconomyObservationCompletenessFactV1,
    classification: &EconomyCompanyProjectionClassificationBatchFactV1,
    disruptions: &[IndustryDisruptionClassificationV1],
    company_states: &[EconomyCompanyCoverageFactV1],
    catalog_entries: &[CompanyCatalogEntryV1],
    projection_policy: &EconomyCompanyProjectionPolicyFactV1,
    game_day: i64,
    shutdown_ledger_last_game_day: Option<i64>,
    mobile_classification: Option<&EconomyCompanyProjectionClassificationBatchFactV1>,
) -> Result<EconomyCompanyDayObservationAssemblyV1, EconomyObservationAssemblyErrorV1> {
    // 日观察装配只做事实拼装，不修改任何已提交公司状态。输入分为三层：宿主完整市场集合、
    // 行业分类/停产事实，以及上一份 committed 公司的覆盖身份；输出必须能让 Rust 生命周期
    // 在同一次事务里判断“继续覆盖、被接手、暂时不投影、全网消失”四种情况。
    //
    // 关键边界：projection_facts 只为当前目录内、可运营且有公开公司资格的来源生成观察；
    // deletion_evidence 则必须用原始完整市场集合与历史 expected_market_ids 比较，只有整个
    // 星区都不再存在的市场才可进入删除证据。仍在星区但转手给无目录势力、停业、升级或行业
    // 不再合格的 市场既不能伪造观察，也不能写成删除证据，而是作为“存在但未投影”的缺口交给
    // 生命周期引擎从旧公司覆盖中移除。
    //
    // 失败与恢复：输入缺失、分类/停产不一致或编号非法时整批返回错误，不产生半批次；扫描不完整
    // 时标记 Partial，让引擎只记账不推进状态。调整投影或删除证据语义时，必须同时回归
    // assembly → CompanyDayDomain 提交 → 次日恢复/重新上市 整条链路，不能只测本函数输出。
    let validated_catalog = CompanyCatalogV1::of(catalog_entries.to_vec())
        .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?;
    let catalog_continuation = validate_company_coverage_states(company_states)?;
    let active_catalog = if catalog_continuation {
        validated_catalog
    } else {
        CompanyCatalogV1::empty()
    };
    let expected_market_ids = expected_market_ids(company_states)?;
    let baseline_ready = !expected_market_ids.is_empty();

    let projection_batch = project_economy_company_batch(
        classification,
        projection_policy,
        active_catalog.entries(),
        game_day,
        1,
    )
    .map_err(EconomyObservationAssemblyErrorV1::Projection)?;
    let projection_facts = observation_projection_facts(&projection_batch);
    let mobile_operating_observations = match mobile_classification {
        Some(mobile) => project_mobile_operating_observations(
            mobile,
            &projection_batch,
            &active_catalog,
            projection_policy,
            game_day,
        )?,
        None => Vec::new(),
    };
    let quarterly_financial_observations = if u64::try_from(game_day)
        .ok()
        .is_some_and(is_quarter_close_game_day)
    {
        let mut observations = Vec::with_capacity(projection_batch.companies.len());
        for projection in &projection_batch.companies {
            observations.push(
                CompanyQuarterlyFinancialObservationV1::new(
                    projection.company.company_id().to_owned(),
                    projection
                        .instrument
                        .instrument_spec
                        .instrument_id()
                        .to_owned(),
                    projection.income.known_sum_minor_units,
                    u32::try_from(projection.income.source_count)
                        .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?,
                    u32::try_from(projection.income.present_source_count)
                        .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?,
                    projection.upkeep.known_sum_minor_units,
                    u32::try_from(projection.upkeep.source_count)
                        .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?,
                    u32::try_from(projection.upkeep.present_source_count)
                        .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?,
                    None,
                )
                .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?,
            );
        }
        observations
    } else {
        Vec::new()
    };
    let observation_complete = observation_is_complete(completeness);
    let scan_status = if observation_complete {
        CompanyScanStatus::Complete
    } else {
        CompanyScanStatus::Partial
    };
    // 删除证据必须来自拆分前的完整原始市场集合：固定批次的 classification 已经剔除本次
    // mobileMarketIds，因此必须把 mobile_classification 的观察并回 live 集合，否则一个
    // 原本属于固定覆盖的市场只要被宿主识别为移动市场，就会被误写成“全网删除”，连续扫描
    // 后触发墓碑/退市。移动市场只离开固定投影，绝不能离开“仍存在于星区”这一事实集合。
    let live_market_ids: BTreeSet<&str> = classification
        .results
        .iter()
        .map(|result| result.observation.market_id.as_str())
        .chain(
            mobile_classification
                .into_iter()
                .flat_map(|batch| batch.results.iter())
                .map(|result| result.observation.market_id.as_str()),
        )
        .collect();
    let deletion_evidence_market_ids: Vec<String> = expected_market_ids
        .iter()
        .filter(|market_id| !live_market_ids.contains(market_id.as_str()))
        .cloned()
        .collect();
    let batch = create_economy_company_observation_batch_with_evidence(
        &projection_facts,
        &projection_batch.projection_batch_hash,
        game_day,
        DAILY_OBSERVATION_CAPTURE_SEQUENCE,
        baseline_ready,
        scan_status,
        deletion_evidence_market_ids,
    )
    .map_err(EconomyObservationAssemblyErrorV1::CompanyObservation)?;
    let lifecycle_policy = bootstrap_npc_equity_lifecycle_policy_v1()
        .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?;
    let ledger_allows_observation =
        shutdown_ledger_last_game_day.is_none_or(|last_day| game_day >= last_day);
    let shutdown_evidence = if observation_complete && ledger_allows_observation {
        let mut evidence = Vec::with_capacity(disruptions.len());
        for disruption in disruptions {
            let observation = &disruption.observation;
            evidence.push(
                IndustryDisruptionFacilityEvidenceV1::new(
                    format!("{}:{}", observation.market_id, observation.industry_id),
                    observation.monthly_income_minor_units,
                    observation.remaining_disrupted_days_milli,
                    observation.permanent_damage_minor_units,
                    observation.restart_cost_minor_units,
                    observation.functional,
                    observation.disrupted,
                )
                .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?,
            );
        }
        Some(evidence)
    } else {
        None
    };
    Ok(EconomyCompanyDayObservationAssemblyV1 {
        game_day,
        catalog: active_catalog,
        batch,
        lifecycle_policy,
        shutdown_evidence,
        mobile_operating_observations,
        quarterly_financial_observations,
    })
}

/// 规范化并去重移动市场标识；空值、重复项或非法标识使整批输入失败。
pub fn normalize_mobile_market_ids(
    values: &[String],
) -> Result<BTreeSet<String>, EconomyObservationAssemblyErrorV1> {
    let mut normalized = BTreeSet::new();
    for value in values {
        let value = require_identifier(value)?;
        if !normalized.insert(value) {
            return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
        }
    }
    Ok(normalized)
}

fn split_mobile_classification(
    classification: &EconomyCompanyProjectionClassificationBatchFactV1,
    disruptions: &[IndustryDisruptionClassificationV1],
    mobile_market_ids: &BTreeSet<String>,
) -> Result<
    (
        EconomyCompanyProjectionClassificationBatchFactV1,
        Vec<IndustryDisruptionClassificationV1>,
        Option<EconomyCompanyProjectionClassificationBatchFactV1>,
    ),
    EconomyObservationAssemblyErrorV1,
> {
    if mobile_market_ids.is_empty() {
        return Ok((classification.clone(), disruptions.to_vec(), None));
    }
    let mut fixed_results = Vec::new();
    let mut mobile_results = Vec::new();
    for result in &classification.results {
        if mobile_market_ids.contains(&result.observation.market_id) {
            mobile_results.push(result.clone());
        } else {
            fixed_results.push(result.clone());
        }
    }
    if mobile_results.is_empty() {
        return Ok((classification.clone(), disruptions.to_vec(), None));
    }
    let mobile_hashes = mobile_results
        .iter()
        .map(|result| result.classification_hash.as_str())
        .collect::<BTreeSet<_>>();
    let fixed_disruptions = disruptions
        .iter()
        .filter(|item| !mobile_hashes.contains(item.classification_hash.as_str()))
        .cloned()
        .collect::<Vec<_>>();
    Ok((
        classification_batch_from_results(fixed_results)?,
        fixed_disruptions,
        Some(classification_batch_from_results(mobile_results)?),
    ))
}

fn classification_batch_from_results(
    mut results: Vec<EconomyCompanyProjectionClassificationFactV1>,
) -> Result<EconomyCompanyProjectionClassificationBatchFactV1, EconomyObservationAssemblyErrorV1> {
    results.sort_by(|left, right| {
        compare_java_text(&left.observation.market_id, &right.observation.market_id)
            .then_with(|| {
                compare_java_text(&left.observation.faction_id, &right.observation.faction_id)
            })
            .then_with(|| {
                compare_java_text(
                    &left.observation.industry_id,
                    &right.observation.industry_id,
                )
            })
            .then_with(|| {
                compare_optional_i64(
                    left.observation.source_quantity,
                    right.observation.source_quantity,
                )
            })
            .then_with(|| {
                compare_java_text(
                    &left.observation.observation_hash,
                    &right.observation.observation_hash,
                )
            })
    });
    let mut observation_writer = canonical_writer(OBSERVATION_SET_DOMAIN)?;
    write_text(&mut observation_writer, &results.len().to_string())?;
    for result in &results {
        write_text(
            &mut observation_writer,
            &result.observation.observation_hash,
        )?;
    }
    let observation_set_hash = observation_writer.finish_hex();
    let mut classification_writer = canonical_writer(CLASSIFICATION_BATCH_DOMAIN)?;
    write_text(&mut classification_writer, &observation_set_hash)?;
    write_text(&mut classification_writer, &results.len().to_string())?;
    for result in &results {
        write_text(&mut classification_writer, &result.classification_hash)?;
    }
    let classification_hash = classification_writer.finish_hex();
    Ok(EconomyCompanyProjectionClassificationBatchFactV1 {
        classification_hash,
        results,
    })
}

/// 把已拆出的移动市场分类转换为仅作用于既有上市公司的经营观察。
///
/// 这里只在移动经营专用的临时策略副本中允许 `STRUCTURE`，不会扩大固定市场投影的
/// `eligibleKinds`。移动批次仍按正式目录聚合，随后必须与固定批次已经存在的
/// `companyId` 求交：未由固定市场证明的公司、无法匹配目录的条目都只留在移动侧，
/// 不能创建公司或进入上市/退市证据。输出按公司和来源市场稳定排序并拒绝重复键，
/// 任何投影或标识错误都使整批公司日观察失败关闭。这个隔离保证存储中的舰船市场
/// 离开或重新进入经济系统时，只会改变移动经营贡献，绝不会被误写成固定市场删除。
fn project_mobile_operating_observations(
    mobile_classification: &EconomyCompanyProjectionClassificationBatchFactV1,
    fixed_batch: &EconomyCompanyProjectionBatchV1,
    active_catalog: &CompanyCatalogV1,
    projection_policy: &EconomyCompanyProjectionPolicyFactV1,
    game_day: i64,
) -> Result<Vec<MobileOperatingObservationV1>, EconomyObservationAssemblyErrorV1> {
    if mobile_classification.results.is_empty() || fixed_batch.companies.is_empty() {
        return Ok(Vec::new());
    }
    let mut mobile_policy = projection_policy.clone();
    mobile_policy.policy_version = format!("{}-mobile-v1", mobile_policy.policy_version);
    mobile_policy.eligible_kinds = vec![
        EconomyIndustryKindV1::Industry,
        EconomyIndustryKindV1::Structure,
    ];
    let mobile_batch = project_economy_company_batch(
        mobile_classification,
        &mobile_policy,
        active_catalog.entries(),
        game_day,
        1,
    )
    .map_err(EconomyObservationAssemblyErrorV1::Projection)?;
    let fixed_company_ids = fixed_batch
        .companies
        .iter()
        .map(|projection| projection.company.company_id())
        .collect::<BTreeSet<_>>();
    let mut observations = Vec::new();
    for projection in &mobile_batch.companies {
        let company_id = projection.company.company_id();
        if !fixed_company_ids.contains(company_id) {
            continue;
        }
        let fact = EconomyCompanyObservationProjectionFactV1 {
            company_id: company_id.to_owned(),
            faction_id: projection.company.faction_id().to_owned(),
            normalized_sector: projection.company.normalized_sector().to_owned(),
            income_known_sum_minor_units: projection.income.known_sum_minor_units,
            sources: projection
                .sources
                .iter()
                .map(|source| EconomyCompanyObservationSourceFactV1 {
                    market_id: source.market_id.clone(),
                    classification_hash: source.classification_hash.clone(),
                    kind: source_kind(source.kind),
                    player_owned: source.operational_evidence.player_owned,
                    functional: source.operational_evidence.functional,
                    disrupted: source.operational_evidence.disrupted,
                })
                .collect(),
        };
        let materialized = project_economy_company_observations(&fact)
            .map_err(EconomyObservationAssemblyErrorV1::CompanyObservation)?;
        for observation in materialized {
            observations.push(
                MobileOperatingObservationV1::new(
                    company_id.to_owned(),
                    observation.market_id().to_owned(),
                    projection.company.normalized_sector().to_owned(),
                    observation.market_fingerprint_hash().to_owned(),
                    observation.economic_flow_proxy(),
                    observation.asset_proxy(),
                )
                .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?,
            );
        }
    }
    observations.sort_by(|left, right| {
        left.company_id()
            .cmp(right.company_id())
            .then_with(|| left.source_market_id().cmp(right.source_market_id()))
    });
    if observations.windows(2).any(|pair| {
        pair[0].company_id() == pair[1].company_id()
            && pair[0].source_market_id() == pair[1].source_market_id()
    }) {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    Ok(observations)
}

struct PreparedObservationSet {
    observations: Vec<EconomyIndustryObservationProjectionV1>,
    classifier_observations: Vec<EconomyIndustryObservationFactV1>,
}

fn prepare_market_observations(
    markets: &[EconomyHostMarketObservationV1],
) -> Result<PreparedObservationSet, EconomyObservationAssemblyErrorV1> {
    let mut seen_market_ids = BTreeSet::new();
    let mut observations = Vec::new();
    let mut classifier_observations = Vec::new();
    for market in markets {
        let market_id = require_identifier(&market.market_id)?;
        let faction_id = require_identifier(&market.faction_id)?;
        if !seen_market_ids.insert(market_id.clone()) {
            return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
        }
        let normalized_faction_id = faction_id.to_lowercase();
        let commodities = prepare_commodities(&market.commodities)?;
        let industries = market
            .industries
            .iter()
            .map(prepare_industry)
            .collect::<Result<Vec<_>, _>>()?;
        let referenced_commodity_ids = industries
            .iter()
            .flat_map(|industry| {
                industry
                    .supply_commodity_ids
                    .iter()
                    .chain(industry.demand_commodity_ids.iter())
            })
            .cloned()
            .collect::<BTreeSet<_>>();
        let market_income =
            preferred_market_income(market).or_else(|| commodity_market_total(&commodities, true));
        let market_upkeep = market
            .industry_upkeep_minor_units
            .filter(|value| *value > 0)
            .or_else(|| commodity_market_total(&commodities, false));
        let industry_income_values = industries
            .iter()
            .map(|industry| industry.income_minor_units)
            .collect::<Vec<_>>();
        let industry_upkeep_values = industries
            .iter()
            .map(|industry| industry.upkeep_minor_units)
            .collect::<Vec<_>>();
        let allocated_income = allocate_economy_metric(market_income, &industry_income_values)
            .map_err(EconomyObservationAssemblyErrorV1::Allocation)?;
        let allocated_upkeep = allocate_economy_metric(market_upkeep, &industry_upkeep_values)
            .map_err(EconomyObservationAssemblyErrorV1::Allocation)?;
        for (index, industry) in industries.into_iter().enumerate() {
            let income = allocated_income
                .get(index)
                .copied()
                .flatten()
                .filter(|value| *value > 0)
                .or_else(|| commodity_value(&industry.supply_commodity_ids, &commodities, true));
            let upkeep = allocated_upkeep
                .get(index)
                .copied()
                .flatten()
                .filter(|value| *value > 0)
                .or_else(|| commodity_value(&industry.demand_commodity_ids, &commodities, false));
            let projected_commodities = project_industry_commodities(&industry, &commodities)?;
            let kind = industry_kind(&industry);
            let observation_hash = canonical_industry_observation_hash(
                &market_id,
                &faction_id,
                &normalized_faction_id,
                &industry.id,
                &industry.id.to_lowercase(),
                None,
                kind,
                EconomyCompanyProjectionOperationalEvidenceFactV1 {
                    player_owned: market.player_owned,
                    functional: industry.functional,
                    disrupted: industry.disrupted,
                    building: industry.building,
                    upgrading: industry.upgrading,
                },
                income,
                upkeep,
                industry.disrupted_days_milli,
                industry.permanent_damage_minor_units,
                industry.restart_cost_minor_units,
                &industry.tags,
                &[],
                &projected_commodities,
            )?;
            let normalized_industry_id = industry.id.to_lowercase();
            classifier_observations.push(EconomyIndustryObservationFactV1 {
                normalized_faction_id: normalized_faction_id.clone(),
                normalized_industry_id: normalized_industry_id.clone(),
                tags: industry.tags.clone(),
                categories: Vec::new(),
                commodities: projected_commodities
                    .iter()
                    .map(|commodity| EconomyCommodityObservationFactV1 {
                        normalized_commodity_id: commodity.normalized_commodity_id.clone(),
                        tags: commodity.tags.clone(),
                        categories: commodity.categories.clone(),
                    })
                    .collect(),
            });
            observations.push(EconomyIndustryObservationProjectionV1 {
                market_id: market_id.clone(),
                faction_id: faction_id.clone(),
                normalized_faction_id: normalized_faction_id.clone(),
                industry_id: industry.id,
                normalized_industry_id,
                industry_name: Some(industry.display_name),
                source_quantity: None,
                kind,
                operational_evidence: EconomyCompanyProjectionOperationalEvidenceFactV1 {
                    player_owned: market.player_owned,
                    functional: industry.functional,
                    disrupted: industry.disrupted,
                    building: industry.building,
                    upgrading: industry.upgrading,
                },
                income_minor_units: income,
                upkeep_minor_units: upkeep,
                disrupted_days_milli: industry.disrupted_days_milli,
                permanent_damage_minor_units: industry.permanent_damage_minor_units,
                restart_cost_minor_units: industry.restart_cost_minor_units,
                tags: industry.tags,
                categories: Vec::new(),
                commodities: projected_commodities,
                observation_hash,
            });
        }

        // 没有建筑观察时，只有原版商品和地改商品可以作为纯商品市场来源。Mod 独特商品
        // 必须由当前市场里真实运转的建筑供给，不能仅凭商品表或掉落表生成公司。
        let mut commodity_only_groups = BTreeMap::<&'static str, Vec<String>>::new();
        for (commodity_id, source) in &commodities {
            if referenced_commodity_ids.contains(commodity_id) {
                continue;
            }
            let input = commodity_policy_input(commodity_id, source);
            let Some(assignment) = classify_commodity_for_company(&input) else {
                continue;
            };
            if !assignment.allow_pure_market_source {
                continue;
            }
            commodity_only_groups
                .entry(assignment.sector_id)
                .or_default()
                .push(commodity_id.clone());
        }
        for (sector_id, mut commodity_ids) in commodity_only_groups {
            commodity_ids.sort_by(|left, right| compare_java_text(left, right));
            let projected_commodities = project_commodity_ids(
                commodity_ids.iter().map(|value| (value.as_str(), true)),
                &commodities,
            )?;
            let income = commodity_value_from_ids(
                commodity_ids.iter().map(String::as_str),
                &commodities,
                true,
            );
            let upkeep = commodity_value_from_ids(
                commodity_ids.iter().map(String::as_str),
                &commodities,
                false,
            );
            let synthetic_id = format!("commodity_source_{sector_id}");
            let normalized_industry_id = synthetic_id.to_lowercase();
            let tags = vec![
                "commodity_source".to_owned(),
                format!("commodity_sector_{sector_id}"),
            ];
            let categories = vec!["commodity_source".to_owned()];
            let operational_evidence = EconomyCompanyProjectionOperationalEvidenceFactV1 {
                player_owned: market.player_owned,
                functional: true,
                disrupted: false,
                building: false,
                upgrading: false,
            };
            let observation_hash = canonical_industry_observation_hash(
                &market_id,
                &faction_id,
                &normalized_faction_id,
                &synthetic_id,
                &normalized_industry_id,
                Some(
                    i64::try_from(commodity_ids.len())
                        .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?,
                ),
                EconomyIndustryKindV1::Industry,
                operational_evidence,
                income,
                upkeep,
                None,
                None,
                None,
                &tags,
                &categories,
                &projected_commodities,
            )?;
            classifier_observations.push(EconomyIndustryObservationFactV1 {
                normalized_faction_id: normalized_faction_id.clone(),
                normalized_industry_id: normalized_industry_id.clone(),
                tags: tags.clone(),
                categories: Vec::new(),
                commodities: projected_commodities
                    .iter()
                    .map(|commodity| EconomyCommodityObservationFactV1 {
                        normalized_commodity_id: commodity.normalized_commodity_id.clone(),
                        tags: commodity.tags.clone(),
                        categories: commodity.categories.clone(),
                    })
                    .collect(),
            });
            observations.push(EconomyIndustryObservationProjectionV1 {
                market_id: market_id.clone(),
                faction_id: faction_id.clone(),
                normalized_faction_id: normalized_faction_id.clone(),
                industry_id: synthetic_id,
                normalized_industry_id,
                industry_name: None,
                source_quantity: Some(
                    i64::try_from(commodity_ids.len())
                        .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)?,
                ),
                kind: EconomyIndustryKindV1::Industry,
                operational_evidence,
                income_minor_units: income,
                upkeep_minor_units: upkeep,
                disrupted_days_milli: None,
                permanent_damage_minor_units: None,
                restart_cost_minor_units: None,
                tags,
                categories,
                commodities: projected_commodities,
                observation_hash,
            });
        }
    }
    Ok(PreparedObservationSet {
        observations,
        classifier_observations,
    })
}

fn prepare_commodities(
    commodities: &[EconomyHostCommodityObservationV1],
) -> Result<BTreeMap<String, PreparedCommoditySource>, EconomyObservationAssemblyErrorV1> {
    let mut prepared = BTreeMap::new();
    for commodity in commodities {
        let id = require_identifier(&commodity.id)?;
        if prepared.contains_key(&id) {
            return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
        }
        prepared.insert(
            id,
            PreparedCommoditySource {
                source_mod_id: require_identifier(&commodity.source_mod_id)?,
                demand_class: if commodity.demand_class.trim().is_empty() {
                    String::new()
                } else {
                    require_identifier(&commodity.demand_class)?.to_lowercase()
                },
                display_name: require_display_name(&commodity.display_name)?,
                tags: normalize_tokens(&commodity.tags)?,
                illegal: commodity.illegal,
                supply_legal: commodity.supply_legal,
                demand_legal: commodity.demand_legal,
                available_units: commodity.available_units,
                max_supply_units: commodity.max_supply_units,
                max_demand_units: commodity.max_demand_units,
                base_price_raw: commodity.base_price_raw,
                supply_price_raw: commodity.supply_price_raw,
                demand_price_raw: commodity.demand_price_raw,
                export_income: commodity.export_income,
                demand_value: commodity.demand_value,
            },
        );
    }
    Ok(prepared)
}

fn prepare_industry(
    industry: &EconomyHostIndustryObservationV1,
) -> Result<PreparedIndustrySource, EconomyObservationAssemblyErrorV1> {
    if industry
        .permanent_damage_minor_units
        .is_some_and(|value| value < 0)
        || industry
            .restart_cost_minor_units
            .is_some_and(|value| value < 0)
    {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    Ok(PreparedIndustrySource {
        id: require_identifier(&industry.id)?,
        display_name: require_display_name(&industry.display_name)?,
        industry: industry.industry,
        structure: industry.structure,
        other: industry.other,
        functional: industry.functional,
        disrupted: industry.disrupted,
        building: industry.building,
        upgrading: industry.upgrading,
        income_minor_units: industry.income_minor_units,
        upkeep_minor_units: industry.upkeep_minor_units,
        disrupted_days_milli: industry.disrupted_days_milli,
        tags: normalize_tokens(&industry.tags)?,
        supply_commodity_ids: prepare_commodity_reference_list(&industry.supply_commodity_ids)?,
        demand_commodity_ids: prepare_commodity_reference_list(&industry.demand_commodity_ids)?,
        permanent_damage_minor_units: industry.permanent_damage_minor_units,
        restart_cost_minor_units: industry.restart_cost_minor_units,
    })
}

fn prepare_commodity_reference_list(
    values: &[String],
) -> Result<Vec<String>, EconomyObservationAssemblyErrorV1> {
    let mut result = Vec::with_capacity(values.len());
    let mut seen = BTreeSet::new();
    for value in values {
        let id = require_identifier(value)?;
        if !seen.insert(id.clone()) {
            return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
        }
        result.push(id);
    }
    Ok(result)
}

fn preferred_market_income(market: &EconomyHostMarketObservationV1) -> Option<i64> {
    [
        market.industry_income_minor_units,
        market.gross_income_minor_units,
        market.net_income_minor_units,
        market.export_income_minor_units,
    ]
    .into_iter()
    .flatten()
    .find(|value| *value > 0)
}

fn commodity_market_total(
    commodities: &BTreeMap<String, PreparedCommoditySource>,
    supply: bool,
) -> Option<i64> {
    commodity_value_from_ids(commodities.keys().map(String::as_str), commodities, supply)
}

fn commodity_value(
    commodity_ids: &[String],
    commodities: &BTreeMap<String, PreparedCommoditySource>,
    supply: bool,
) -> Option<i64> {
    commodity_value_from_ids(
        commodity_ids.iter().map(String::as_str),
        commodities,
        supply,
    )
}

fn commodity_value_from_ids<'a>(
    commodity_ids: impl Iterator<Item = &'a str>,
    commodities: &BTreeMap<String, PreparedCommoditySource>,
    supply: bool,
) -> Option<i64> {
    let mut total = 0_i64;
    let mut seen = false;
    for commodity_id in commodity_ids {
        let Some(commodity) = commodities.get(commodity_id) else {
            continue;
        };
        // 违禁品或不允许该方向交易的市场不能进入公开公司基本面。
        if (supply && (!commodity.supply_legal || commodity.illegal))
            || (!supply && !commodity.demand_legal)
        {
            continue;
        }
        let policy_input = commodity_policy_input(commodity_id, commodity);
        if !is_eligible_company_commodity(&policy_input) {
            continue;
        }
        let direct_value = i64::from(if supply {
            commodity.export_income
        } else {
            commodity.demand_value
        });
        let term = if direct_value > 0 {
            direct_value.checked_mul(FULL_DIRECT_VALUE_SCALE)?
        } else {
            let units = i64::from(if supply {
                commodity.max_supply_units.max(commodity.available_units)
            } else {
                commodity.max_demand_units
            });
            let price = if supply {
                commodity.supply_price_raw.max(commodity.base_price_raw)
            } else {
                commodity.demand_price_raw.max(commodity.base_price_raw)
            };
            if units <= 0 || price <= 0 {
                continue;
            }
            units.checked_mul(price)?
        };
        total = total.checked_add(term)?;
        seen = true;
    }
    seen.then_some(total)
}

fn project_industry_commodities(
    industry: &PreparedIndustrySource,
    commodities: &BTreeMap<String, PreparedCommoditySource>,
) -> Result<Vec<EconomyCommodityObservationProjectionV1>, EconomyObservationAssemblyErrorV1> {
    project_commodity_ids(
        industry
            .supply_commodity_ids
            .iter()
            .map(|id| (id.as_str(), true))
            .chain(
                industry
                    .demand_commodity_ids
                    .iter()
                    .map(|id| (id.as_str(), false)),
            ),
        commodities,
    )
}

fn project_commodity_ids<'a>(
    commodity_ids: impl Iterator<Item = (&'a str, bool)>,
    commodities: &BTreeMap<String, PreparedCommoditySource>,
) -> Result<Vec<EconomyCommodityObservationProjectionV1>, EconomyObservationAssemblyErrorV1> {
    let mut seen = BTreeSet::new();
    let mut projected = Vec::new();
    for (commodity_id, supplied) in commodity_ids {
        if !seen.insert(commodity_id.to_owned()) {
            continue;
        }
        let source = commodities.get(commodity_id);
        let normalized_commodity_id = commodity_id.to_lowercase();
        let display_name = source.map(|value| value.display_name.clone());
        let tags = source.map_or_else(Vec::new, |value| value.tags.clone());
        let categories = source.map_or_else(Vec::new, |value| {
            let input = commodity_policy_input(commodity_id, value);
            commodity_categories(
                &input,
                supplied
                    && has_commodity_supply_evidence(&input)
                    && is_eligible_company_commodity(&input),
            )
        });
        let observation_hash = canonical_commodity_observation_hash(
            commodity_id,
            &normalized_commodity_id,
            None,
            &tags,
            &categories,
        )?;
        projected.push(EconomyCommodityObservationProjectionV1 {
            commodity_id: commodity_id.to_owned(),
            normalized_commodity_id,
            display_name,
            source_quantity: None,
            tags,
            categories,
            observation_hash,
        });
    }
    projected.sort_by(|left, right| {
        compare_java_text(&left.commodity_id, &right.commodity_id)
            .then_with(|| compare_optional_i64(left.source_quantity, right.source_quantity))
            .then_with(|| compare_java_text(&left.observation_hash, &right.observation_hash))
    });
    Ok(projected)
}

fn commodity_policy_input<'a>(
    commodity_id: &'a str,
    source: &'a PreparedCommoditySource,
) -> CommodityPolicyInputV1<'a> {
    CommodityPolicyInputV1 {
        id: commodity_id,
        source_mod_id: &source.source_mod_id,
        demand_class: &source.demand_class,
        tags: &source.tags,
        illegal: source.illegal,
        supply_legal: source.supply_legal,
        demand_legal: source.demand_legal,
        available_units: source.available_units,
        max_supply_units: source.max_supply_units,
        export_income: source.export_income,
    }
}

fn industry_kind(industry: &PreparedIndustrySource) -> EconomyIndustryKindV1 {
    if industry.structure {
        EconomyIndustryKindV1::Structure
    } else if industry.industry {
        EconomyIndustryKindV1::Industry
    } else if industry.other {
        EconomyIndustryKindV1::Other
    } else {
        EconomyIndustryKindV1::Unknown
    }
}

fn finish_classification(
    observations: Vec<EconomyIndustryObservationProjectionV1>,
    decisions: Vec<EconomySectorClassificationDecisionV1>,
) -> Result<EconomySectorClassificationBatchProjectionV1, EconomyObservationAssemblyErrorV1> {
    if observations.len() != decisions.len() {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    let mut results = Vec::with_capacity(observations.len());
    for (observation, decision) in observations.into_iter().zip(decisions) {
        results.push(finish_classification_result(observation, decision)?);
    }
    results.sort_by(|left, right| compare_observations(&left.observation, &right.observation));
    let mut source_identities = BTreeSet::new();
    for result in &results {
        let identity = (
            result.observation.market_id.clone(),
            result.observation.normalized_faction_id.clone(),
            result.observation.normalized_industry_id.clone(),
        );
        if !source_identities.insert(identity) {
            return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
        }
    }
    let observation_set_hash = canonical_observation_set_hash(&results)?;
    let classification_hash = canonical_classification_batch_hash(&observation_set_hash, &results)?;
    Ok(EconomySectorClassificationBatchProjectionV1 {
        observation_set_hash,
        classification_hash,
        results,
    })
}

fn finish_classification_result(
    observation: EconomyIndustryObservationProjectionV1,
    decision: EconomySectorClassificationDecisionV1,
) -> Result<EconomySectorClassificationResultProjectionV1, EconomyObservationAssemblyErrorV1> {
    let sector = match (decision.status, decision.sector) {
        (EconomyClassificationStatusV1::Classified, Some(sector)) => {
            if sector.role == EconomySectorRoleV1::Unclassified {
                return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
            }
            Some(EconomySectorDefinitionV1 {
                sector_id: require_stable_sector_id(&sector.sector_id)?,
                role: sector.role,
            })
        }
        (EconomyClassificationStatusV1::Classified, None)
        | (EconomyClassificationStatusV1::Unclassified, Some(_))
        | (EconomyClassificationStatusV1::Conflict, Some(_)) => {
            return Err(EconomyObservationAssemblyErrorV1::InvalidInput)
        }
        (_, None) => None,
    };
    let aggregation_kind = match (decision.status, sector.as_ref()) {
        (EconomyClassificationStatusV1::Classified, Some(_)) => {
            EconomyAggregationKindV1::FactionSector
        }
        _ => EconomyAggregationKindV1::FactionUnclassifiedIndustry,
    };
    if decision.aggregation_kind != aggregation_kind {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    let aggregation_identity = match sector.as_ref() {
        Some(sector) => {
            if decision.aggregation_identity != sector.sector_id {
                return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
            }
            sector.sector_id.clone()
        }
        None => {
            if decision.aggregation_identity != observation.normalized_industry_id {
                return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
            }
            observation.normalized_industry_id.clone()
        }
    };
    let candidate_rule_keys = stable_tokens(&decision.candidate_rule_keys)?;
    let selected_rule_key = match (decision.status, decision.selected_rule_key) {
        (EconomyClassificationStatusV1::Classified, Some(value)) => {
            let selected = require_identifier(&value)?;
            if !candidate_rule_keys.contains(&selected) {
                return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
            }
            Some(selected)
        }
        (EconomyClassificationStatusV1::Classified, None)
        | (EconomyClassificationStatusV1::Unclassified, Some(_))
        | (EconomyClassificationStatusV1::Conflict, Some(_)) => {
            return Err(EconomyObservationAssemblyErrorV1::InvalidInput)
        }
        (_, None) => None,
    };
    if decision.status == EconomyClassificationStatusV1::Unclassified
        && !candidate_rule_keys.is_empty()
    {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    if decision.status == EconomyClassificationStatusV1::Conflict && candidate_rule_keys.is_empty()
    {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    let aggregation_key_hash = canonical_aggregation_key_hash(
        aggregation_kind,
        &observation.normalized_faction_id,
        &aggregation_identity,
    )?;
    let classification_hash = canonical_classification_hash(
        &observation.observation_hash,
        decision.status,
        sector.as_ref(),
        selected_rule_key.as_deref(),
        &candidate_rule_keys,
        &aggregation_key_hash,
    )?;
    Ok(EconomySectorClassificationResultProjectionV1 {
        classification_hash,
        status: decision.status,
        sector,
        selected_rule_key,
        candidate_rule_keys,
        aggregation_key: EconomyCompanyProjectionAggregationKeyFactV1 {
            kind: aggregation_kind,
            faction_id: observation.faction_id.clone(),
            normalized_faction_id: observation.normalized_faction_id.clone(),
            aggregation_identity,
            key_hash: aggregation_key_hash,
        },
        observation,
    })
}

fn validate_company_coverage_states(
    states: &[EconomyCompanyCoverageFactV1],
) -> Result<bool, EconomyObservationAssemblyErrorV1> {
    let mut catalog_continuation = true;
    for state in states {
        match state.aggregation_kind {
            CompanyAggregationKindV1::FactionSectorConsortium => {
                if state.independent_market_id.is_some() {
                    return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
                }
                catalog_continuation = false;
            }
            CompanyAggregationKindV1::IndependentMarketCompany => {
                require_market_id(
                    state
                        .independent_market_id
                        .as_deref()
                        .ok_or(EconomyObservationAssemblyErrorV1::InvalidInput)?,
                )?;
            }
            CompanyAggregationKindV1::CatalogPortableCompany => {
                if state.independent_market_id.is_some() {
                    return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
                }
            }
        }
        validate_covered_markets(state)?;
    }
    Ok(catalog_continuation)
}

fn validate_covered_markets(
    state: &EconomyCompanyCoverageFactV1,
) -> Result<(), EconomyObservationAssemblyErrorV1> {
    if state.covered_market_ids.is_empty() {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    let mut covered = BTreeSet::new();
    for market_id in &state.covered_market_ids {
        if !covered.insert(require_market_id(market_id)?) {
            return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
        }
    }
    let mut missing = BTreeSet::new();
    for market_id in &state.missing_market_ids {
        let market_id = require_market_id(market_id)?;
        if !missing.insert(market_id.clone()) || !covered.contains(&market_id) {
            return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
        }
    }
    Ok(())
}

fn expected_market_ids(
    states: &[EconomyCompanyCoverageFactV1],
) -> Result<Vec<String>, EconomyObservationAssemblyErrorV1> {
    let mut expected = BTreeSet::new();
    for state in states {
        for market_id in state
            .covered_market_ids
            .iter()
            .chain(state.missing_market_ids.iter())
        {
            expected.insert(require_market_id(market_id)?);
        }
    }
    let mut result = expected.into_iter().collect::<Vec<_>>();
    result.sort_by(|left, right| compare_java_text(left, right));
    Ok(result)
}

fn projection_input(
    batch: &EconomySectorClassificationBatchProjectionV1,
) -> EconomyCompanyProjectionClassificationBatchFactV1 {
    EconomyCompanyProjectionClassificationBatchFactV1 {
        classification_hash: batch.classification_hash.clone(),
        results: batch
            .results
            .iter()
            .map(|result| EconomyCompanyProjectionClassificationFactV1 {
                classification_hash: result.classification_hash.clone(),
                status: result.status,
                role: result
                    .sector
                    .as_ref()
                    .map_or(EconomySectorRoleV1::Unclassified, |sector| sector.role),
                aggregation_key: result.aggregation_key.clone(),
                observation: EconomyCompanyProjectionObservationFactV1 {
                    market_id: result.observation.market_id.clone(),
                    faction_id: result.observation.faction_id.clone(),
                    normalized_faction_id: result.observation.normalized_faction_id.clone(),
                    industry_id: result.observation.industry_id.clone(),
                    normalized_industry_id: result.observation.normalized_industry_id.clone(),
                    source_quantity: result.observation.source_quantity,
                    kind: result.observation.kind,
                    operational_evidence: result.observation.operational_evidence,
                    income_minor_units: result.observation.income_minor_units,
                    upkeep_minor_units: result.observation.upkeep_minor_units,
                    disrupted_days_milli: result.observation.disrupted_days_milli,
                    has_commodity_anchor: result.observation.commodities.iter().any(|commodity| {
                        commodity
                            .categories
                            .iter()
                            .any(|category| category == COMMODITY_ANCHOR_CATEGORY_V1)
                    }),
                    observation_hash: result.observation.observation_hash.clone(),
                },
            })
            .collect(),
    }
}

fn source_kind(kind: EconomyIndustryKindV1) -> EconomyCompanyObservationSourceKindV1 {
    match kind {
        EconomyIndustryKindV1::Industry => EconomyCompanyObservationSourceKindV1::Industry,
        EconomyIndustryKindV1::Structure => EconomyCompanyObservationSourceKindV1::Structure,
        EconomyIndustryKindV1::Other => EconomyCompanyObservationSourceKindV1::Other,
        EconomyIndustryKindV1::Unknown => EconomyCompanyObservationSourceKindV1::Unknown,
    }
}

fn trim_java(value: &str) -> &str {
    value.trim_matches(|character| character <= '\u{20}')
}

fn require_text(
    value: &str,
    maximum_utf16: usize,
) -> Result<String, EconomyObservationAssemblyErrorV1> {
    let trimmed = trim_java(value);
    if trimmed.is_empty()
        || trimmed.encode_utf16().count() > maximum_utf16
        || trimmed.chars().any(char::is_control)
    {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    Ok(trimmed.to_owned())
}

fn require_identifier(value: &str) -> Result<String, EconomyObservationAssemblyErrorV1> {
    require_text(value, MAX_IDENTIFIER_UTF16)
}

fn require_display_name(value: &str) -> Result<String, EconomyObservationAssemblyErrorV1> {
    require_text(value, MAX_DISPLAY_NAME_UTF16)
}

fn require_market_id(value: &str) -> Result<String, EconomyObservationAssemblyErrorV1> {
    require_text(value, MAX_MARKET_ID_UTF16)
}

fn require_stable_sector_id(value: &str) -> Result<String, EconomyObservationAssemblyErrorV1> {
    let normalized = require_identifier(value)?.to_lowercase();
    let mut bytes = normalized.bytes();
    let Some(first) = bytes.next() else {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    };
    if normalized.len() > MAX_STABLE_SECTOR_BYTES
        || !first.is_ascii_lowercase()
        || !bytes.all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(byte, b'_' | b'.' | b':' | b'-')
        })
    {
        return Err(EconomyObservationAssemblyErrorV1::InvalidInput);
    }
    Ok(normalized)
}

fn normalize_tokens(values: &[String]) -> Result<Vec<String>, EconomyObservationAssemblyErrorV1> {
    let mut normalized = Vec::with_capacity(values.len());
    for value in values {
        normalized.push(require_identifier(value)?.to_lowercase());
    }
    normalized.sort_by(|left, right| compare_java_text(left, right));
    normalized.dedup();
    Ok(normalized)
}

fn stable_tokens(values: &[String]) -> Result<Vec<String>, EconomyObservationAssemblyErrorV1> {
    let mut normalized = Vec::with_capacity(values.len());
    for value in values {
        normalized.push(require_identifier(value)?);
    }
    normalized.sort_by(|left, right| compare_java_text(left, right));
    normalized.dedup();
    Ok(normalized)
}

fn compare_java_text(left: &str, right: &str) -> std::cmp::Ordering {
    left.encode_utf16().cmp(right.encode_utf16())
}

fn compare_optional_i64(left: Option<i64>, right: Option<i64>) -> std::cmp::Ordering {
    match (left, right) {
        (None, None) => std::cmp::Ordering::Equal,
        (None, Some(_)) => std::cmp::Ordering::Less,
        (Some(_), None) => std::cmp::Ordering::Greater,
        (Some(left), Some(right)) => left.cmp(&right),
    }
}

fn compare_observations(
    left: &EconomyIndustryObservationProjectionV1,
    right: &EconomyIndustryObservationProjectionV1,
) -> std::cmp::Ordering {
    compare_java_text(&left.market_id, &right.market_id)
        .then_with(|| compare_java_text(&left.faction_id, &right.faction_id))
        .then_with(|| compare_java_text(&left.industry_id, &right.industry_id))
        .then_with(|| compare_optional_i64(left.source_quantity, right.source_quantity))
        .then_with(|| compare_java_text(&left.observation_hash, &right.observation_hash))
}

fn canonical_commodity_observation_hash(
    commodity_id: &str,
    normalized_commodity_id: &str,
    source_quantity: Option<i64>,
    tags: &[String],
    categories: &[String],
) -> Result<String, EconomyObservationAssemblyErrorV1> {
    let mut writer = canonical_writer(COMMODITY_OBSERVATION_DOMAIN)?;
    write_text(&mut writer, commodity_id)?;
    write_text(&mut writer, normalized_commodity_id)?;
    write_optional_long(&mut writer, source_quantity)?;
    write_text_list(&mut writer, tags)?;
    write_text_list(&mut writer, categories)?;
    Ok(writer.finish_hex())
}

#[allow(clippy::too_many_arguments)]
fn canonical_industry_observation_hash(
    market_id: &str,
    faction_id: &str,
    normalized_faction_id: &str,
    industry_id: &str,
    normalized_industry_id: &str,
    source_quantity: Option<i64>,
    kind: EconomyIndustryKindV1,
    operational_evidence: EconomyCompanyProjectionOperationalEvidenceFactV1,
    income_minor_units: Option<i64>,
    upkeep_minor_units: Option<i64>,
    disrupted_days_milli: Option<i64>,
    permanent_damage_minor_units: Option<i64>,
    restart_cost_minor_units: Option<i64>,
    tags: &[String],
    categories: &[String],
    commodities: &[EconomyCommodityObservationProjectionV1],
) -> Result<String, EconomyObservationAssemblyErrorV1> {
    let mut writer = canonical_writer(INDUSTRY_OBSERVATION_DOMAIN)?;
    for value in [
        market_id,
        faction_id,
        normalized_faction_id,
        industry_id,
        normalized_industry_id,
    ] {
        write_text(&mut writer, value)?;
    }
    write_optional_long(&mut writer, source_quantity)?;
    write_text(&mut writer, kind.persisted_name())?;
    for value in [
        operational_evidence.player_owned,
        operational_evidence.functional,
        operational_evidence.disrupted,
        operational_evidence.building,
        operational_evidence.upgrading,
    ] {
        write_text(&mut writer, boolean_text(value))?;
    }
    write_optional_long(&mut writer, income_minor_units)?;
    write_optional_long(&mut writer, upkeep_minor_units)?;
    write_optional_long(&mut writer, disrupted_days_milli)?;
    if permanent_damage_minor_units.is_some() || restart_cost_minor_units.is_some() {
        write_text(&mut writer, STRUCTURED_DISRUPTION_COST_MARKER)?;
        write_optional_long(&mut writer, permanent_damage_minor_units)?;
        write_optional_long(&mut writer, restart_cost_minor_units)?;
    }
    write_text_list(&mut writer, tags)?;
    write_text_list(&mut writer, categories)?;
    write_text(&mut writer, &commodities.len().to_string())?;
    for commodity in commodities {
        write_text(&mut writer, &commodity.observation_hash)?;
    }
    Ok(writer.finish_hex())
}

fn canonical_sector_definition_hash(
    sector: &EconomySectorDefinitionV1,
) -> Result<String, EconomyObservationAssemblyErrorV1> {
    let mut writer = canonical_writer(SECTOR_DEFINITION_DOMAIN)?;
    write_text(&mut writer, &sector.sector_id)?;
    write_text(&mut writer, sector.role.as_str())?;
    Ok(writer.finish_hex())
}

fn canonical_aggregation_key_hash(
    kind: EconomyAggregationKindV1,
    normalized_faction_id: &str,
    aggregation_identity: &str,
) -> Result<String, EconomyObservationAssemblyErrorV1> {
    let mut writer = canonical_writer(AGGREGATION_KEY_DOMAIN)?;
    write_text(&mut writer, kind.as_str())?;
    write_text(&mut writer, normalized_faction_id)?;
    write_text(&mut writer, aggregation_identity)?;
    Ok(writer.finish_hex())
}

fn canonical_classification_hash(
    observation_hash: &str,
    status: EconomyClassificationStatusV1,
    sector: Option<&EconomySectorDefinitionV1>,
    selected_rule_key: Option<&str>,
    candidate_rule_keys: &[String],
    aggregation_key_hash: &str,
) -> Result<String, EconomyObservationAssemblyErrorV1> {
    let mut writer = canonical_writer(CLASSIFICATION_DOMAIN)?;
    write_text(&mut writer, observation_hash)?;
    write_text(&mut writer, status.as_str())?;
    if let Some(sector) = sector {
        write_text(&mut writer, "sector")?;
        write_text(&mut writer, &canonical_sector_definition_hash(sector)?)?;
    } else {
        write_text(&mut writer, "no-sector")?;
    }
    write_optional_text(&mut writer, selected_rule_key)?;
    write_text_list(&mut writer, candidate_rule_keys)?;
    write_text(&mut writer, aggregation_key_hash)?;
    Ok(writer.finish_hex())
}

fn canonical_observation_set_hash(
    results: &[EconomySectorClassificationResultProjectionV1],
) -> Result<String, EconomyObservationAssemblyErrorV1> {
    let mut writer = canonical_writer(OBSERVATION_SET_DOMAIN)?;
    write_text(&mut writer, &results.len().to_string())?;
    for result in results {
        write_text(&mut writer, &result.observation.observation_hash)?;
    }
    Ok(writer.finish_hex())
}

fn canonical_classification_batch_hash(
    observation_set_hash: &str,
    results: &[EconomySectorClassificationResultProjectionV1],
) -> Result<String, EconomyObservationAssemblyErrorV1> {
    let mut writer = canonical_writer(CLASSIFICATION_BATCH_DOMAIN)?;
    write_text(&mut writer, observation_set_hash)?;
    write_text(&mut writer, &results.len().to_string())?;
    for result in results {
        write_text(&mut writer, &result.classification_hash)?;
    }
    Ok(writer.finish_hex())
}

fn canonical_writer(domain: &str) -> Result<CanonicalWriter, EconomyObservationAssemblyErrorV1> {
    CanonicalWriter::new(domain).map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)
}

fn write_text(
    writer: &mut CanonicalWriter,
    value: &str,
) -> Result<(), EconomyObservationAssemblyErrorV1> {
    writer
        .text(value)
        .map_err(|_| EconomyObservationAssemblyErrorV1::InvalidInput)
}

fn write_optional_long(
    writer: &mut CanonicalWriter,
    value: Option<i64>,
) -> Result<(), EconomyObservationAssemblyErrorV1> {
    match value {
        Some(value) => {
            write_text(writer, "some")?;
            write_text(writer, &value.to_string())
        }
        None => write_text(writer, "none"),
    }
}

fn write_optional_text(
    writer: &mut CanonicalWriter,
    value: Option<&str>,
) -> Result<(), EconomyObservationAssemblyErrorV1> {
    match value {
        Some(value) => {
            write_text(writer, "some")?;
            write_text(writer, value)
        }
        None => write_text(writer, "none"),
    }
}

fn write_text_list(
    writer: &mut CanonicalWriter,
    values: &[String],
) -> Result<(), EconomyObservationAssemblyErrorV1> {
    write_text(writer, &values.len().to_string())?;
    for value in values {
        write_text(writer, value)?;
    }
    Ok(())
}

fn boolean_text(value: bool) -> &'static str {
    if value {
        "true"
    } else {
        "false"
    }
}

#[cfg(test)]
mod tests {
    use super::{
        assemble_economy_company_day_initialization,
        assemble_economy_company_day_initialization_with_mobile_markets,
        assemble_economy_company_day_observation,
        assemble_economy_company_day_observation_with_mobile_markets,
        canonical_industry_observation_hash, classify_economy_market_observations,
        finish_classification, projection_input, EconomyCompanyBootstrapFallbackFactV1,
        EconomyCompanyCoverageFactV1, EconomyCompanyProjectionOperationalEvidenceFactV1,
        EconomyHostCommodityObservationV1, EconomyHostIndustryObservationV1,
        EconomyHostMarketObservationV1, EconomyIndustryKindV1, EconomyObservationAssemblyErrorV1,
        EconomyObservationCompletenessFactV1,
    };
    use crate::economy_company_observation_factory::FallbackCompanyObservationIdentityFactV1;
    use crate::economy_company_projection::EconomyCompanyProjectionClassificationBatchFactV1;
    use crate::economy_company_projection::{
        EconomyCompanyProjectionPolicyFactV1, EconomyIndustryKindV1 as ProjectionIndustryKindV1,
    };
    use crate::economy_metric_allocation::EconomyMetricAllocationErrorV1;
    use crate::economy_sector_classifier::{
        EconomyAggregationKindV1, EconomyClassificationStatusV1,
        EconomySectorClassificationDecisionV1 as Decision, EconomySectorDefinitionV1,
        EconomySectorRoleV1,
    };
    use crate::industry_disruption_valuation::{
        IndustryDisruptionClassificationV1, IndustryDisruptionObservationV1,
    };
    use crate::{
        advance_live_market_session, LiveCompanyDayObservationV1, LiveMarketAdvancePlanV1,
        LiveMarketSideDomainStateV1,
    };
    use std::collections::BTreeMap;
    use sxb_corporate::{
        CompanyAggregationKindV1, CompanyCatalogEntryV1, CompanyDayDomainV1,
        CompanyDayMutationStatusV1, CompanyMarketObservationV1, CompanyMarketOwnership,
        CompanyObservationBatchV1, CompanyScanStatus, ShutdownBaselineObservationV1,
    };
    use sxb_market::MarketClockTargetV1;

    fn npc_operating() -> EconomyCompanyProjectionOperationalEvidenceFactV1 {
        EconomyCompanyProjectionOperationalEvidenceFactV1 {
            player_owned: false,
            functional: true,
            disrupted: false,
            building: false,
            upgrading: false,
        }
    }

    fn industry(id: &str, kind_flag: &str) -> EconomyHostIndustryObservationV1 {
        EconomyHostIndustryObservationV1 {
            id: id.to_owned(),
            display_name: id.to_owned(),
            industry: kind_flag == "industry",
            structure: kind_flag == "structure",
            other: kind_flag == "other",
            functional: true,
            disrupted: false,
            building: false,
            upgrading: false,
            income_minor_units: None,
            upkeep_minor_units: None,
            disrupted_days_milli: None,
            tags: Vec::new(),
            supply_commodity_ids: Vec::new(),
            demand_commodity_ids: Vec::new(),
            permanent_damage_minor_units: None,
            restart_cost_minor_units: None,
        }
    }

    fn commodity(id: &str) -> EconomyHostCommodityObservationV1 {
        EconomyHostCommodityObservationV1 {
            id: id.to_owned(),
            source_mod_id: "vanilla".to_owned(),
            demand_class: id.to_ascii_lowercase(),
            display_name: id.to_owned(),
            tags: Vec::new(),
            illegal: false,
            supply_legal: true,
            demand_legal: true,
            available_units: 0,
            max_supply_units: 0,
            max_demand_units: 0,
            base_price_raw: 0,
            supply_price_raw: 0,
            demand_price_raw: 0,
            export_income: 0,
            demand_value: 0,
        }
    }

    fn market(id: &str) -> EconomyHostMarketObservationV1 {
        let mut default_industry = industry("heavyindustry", "industry");
        default_industry
            .supply_commodity_ids
            .push("sxb_anchor".to_owned());
        let mut anchor = commodity("sxb_anchor");
        anchor.demand_class = "ore".to_owned();
        anchor.max_supply_units = 1;
        EconomyHostMarketObservationV1 {
            market_id: id.to_owned(),
            faction_id: "Hegemony".to_owned(),
            player_owned: false,
            industry_income_minor_units: None,
            gross_income_minor_units: None,
            net_income_minor_units: None,
            export_income_minor_units: None,
            industry_upkeep_minor_units: None,
            industries: vec![default_industry],
            commodities: vec![anchor],
        }
    }

    fn default_policy() -> EconomyCompanyProjectionPolicyFactV1 {
        EconomyCompanyProjectionPolicyFactV1 {
            policy_version: "npc-equity-operating-company-v2".to_owned(),
            eligible_roles: vec![
                EconomySectorRoleV1::Productive,
                EconomySectorRoleV1::Processing,
                EconomySectorRoleV1::Manufacturing,
                EconomySectorRoleV1::Logistics,
                EconomySectorRoleV1::Services,
                EconomySectorRoleV1::Research,
                EconomySectorRoleV1::Finance,
            ],
            eligible_kinds: vec![ProjectionIndustryKindV1::Industry],
            allow_player_owned: true,
            allow_non_functional: false,
            allow_building: false,
            allow_upgrading: false,
        }
    }

    fn complete_observation(markets: usize) -> EconomyObservationCompletenessFactV1 {
        EconomyObservationCompletenessFactV1 {
            visible_market_count: u32::try_from(markets).expect("market count"),
            failed_market_count: 0,
            failed_industry_count: 0,
            failed_commodity_count: 0,
        }
    }

    fn catalog_entry() -> CompanyCatalogEntryV1 {
        CompanyCatalogEntryV1::new(
            "company.v1.5e4f46ef686d8bd43e9034386067a5e29364cb5fff711320119928b39bd8bd82"
                .to_owned(),
            "company.hegemony.industry_group".to_owned(),
            "vanilla".to_owned(),
            "hegemony".to_owned(),
            "industry".to_owned(),
            "测试公司".to_owned(),
            "Test Company".to_owned(),
            "TST".to_owned(),
            "MANUAL".to_owned(),
            "PUBLIC".to_owned(),
        )
        .expect("catalog entry")
    }

    fn legacy_market_instance_batch(
        batch: &CompanyObservationBatchV1,
    ) -> CompanyObservationBatchV1 {
        let observations = batch
            .observations()
            .iter()
            .map(|observation| {
                let legacy_instance_id =
                    format!("eqm-{}", &observation.market_fingerprint_hash()[..24]);
                CompanyMarketObservationV1::new(
                    observation.market_id().to_owned(),
                    legacy_instance_id,
                    observation.market_fingerprint_hash().to_owned(),
                    observation.owner_faction_id().map(str::to_owned),
                    observation.ownership(),
                    observation.visibility(),
                    observation.normalized_sector().to_owned(),
                    observation.sector_classified(),
                    observation.coverage(),
                    observation.economic_flow_proxy(),
                    observation.asset_proxy(),
                    observation.readable(),
                    observation.active_economy(),
                    observation.market_generation(),
                    observation.replacement_evidence(),
                )
                .expect("legacy market observation")
            })
            .collect();
        CompanyObservationBatchV1::new(
            batch.scan_id().to_owned(),
            batch.idempotency_key().to_owned(),
            batch.capture_sequence(),
            batch.game_day(),
            batch.scan_status(),
            batch.adapter_enabled(),
            batch.baseline_ready(),
            batch.environment_generation(),
            batch.source_observation_hash().to_owned(),
            observations,
            batch.deletion_evidence_market_ids().to_vec(),
        )
        .expect("legacy market observation batch")
    }

    fn income_for(
        batch: &super::EconomySectorClassificationBatchProjectionV1,
        market_id: &str,
    ) -> Option<i64> {
        batch
            .results
            .iter()
            .find(|result| result.observation.market_id == market_id)
            .and_then(|result| result.observation.income_minor_units)
    }

    fn upkeep_for(
        batch: &super::EconomySectorClassificationBatchProjectionV1,
        market_id: &str,
    ) -> Option<i64> {
        batch
            .results
            .iter()
            .find(|result| result.observation.market_id == market_id)
            .and_then(|result| result.observation.upkeep_minor_units)
    }

    #[test]
    fn market_income_uses_priority_then_supply_commodity_fallback(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut industry_total = market("income-industry");
        industry_total.industry_income_minor_units = Some(100);
        industry_total.gross_income_minor_units = Some(999);
        let mut gross = market("income-gross");
        gross.gross_income_minor_units = Some(200);
        gross.net_income_minor_units = Some(999);
        let mut net = market("income-net");
        net.net_income_minor_units = Some(300);
        net.export_income_minor_units = Some(999);
        let mut export = market("income-export");
        export.export_income_minor_units = Some(400);
        let mut fallback = market("income-commodity");
        fallback.industry_income_minor_units = Some(0);
        fallback.net_income_minor_units = Some(-5);
        let mut ore = commodity("ore");
        ore.export_income = 2;
        fallback.commodities.push(ore);
        fallback.industries[0]
            .supply_commodity_ids
            .push("ore".to_owned());

        let batch =
            classify_economy_market_observations(&[industry_total, gross, net, export, fallback])?;

        assert_eq!(Some(100), income_for(&batch, "income-industry"));
        assert_eq!(Some(200), income_for(&batch, "income-gross"));
        assert_eq!(Some(300), income_for(&batch, "income-net"));
        assert_eq!(Some(400), income_for(&batch, "income-export"));
        assert_eq!(Some(20_000), income_for(&batch, "income-commodity"));
        Ok(())
    }

    #[test]
    fn upkeep_prefers_positive_market_total_and_falls_back_to_demand(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut direct_total = market("upkeep-total");
        direct_total.industry_upkeep_minor_units = Some(70);
        direct_total.commodities.push({
            let mut value = commodity("fuel");
            value.demand_value = 3;
            value
        });
        direct_total.industries[0]
            .demand_commodity_ids
            .push("fuel".to_owned());

        let mut zero_total = market("upkeep-zero-fallback");
        zero_total.industry_upkeep_minor_units = Some(0);
        zero_total.commodities.push({
            let mut value = commodity("fuel");
            value.demand_value = 3;
            value
        });
        zero_total.industries[0]
            .demand_commodity_ids
            .push("fuel".to_owned());

        let mut unit_fallback = market("upkeep-units");
        unit_fallback.commodities.push({
            let mut value = commodity("parts");
            value.max_demand_units = 4;
            value.base_price_raw = 9;
            value.demand_price_raw = 5;
            value
        });
        unit_fallback.industries[0]
            .demand_commodity_ids
            .push("parts".to_owned());

        let batch =
            classify_economy_market_observations(&[direct_total, zero_total, unit_fallback])?;

        assert_eq!(Some(70), upkeep_for(&batch, "upkeep-total"));
        assert_eq!(Some(30_000), upkeep_for(&batch, "upkeep-zero-fallback"));
        assert_eq!(Some(36), upkeep_for(&batch, "upkeep-units"));
        Ok(())
    }

    #[test]
    fn overflowing_market_total_preserves_finite_industry_fallbacks(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut overflow = market("overflow-fallback");
        overflow.industries[0]
            .supply_commodity_ids
            .push("commodity-a".to_owned());
        let mut second = industry("orbitalworks", "industry");
        second.supply_commodity_ids.push("commodity-b".to_owned());
        overflow.industries.push(second);
        for id in ["commodity-a", "commodity-b"] {
            let mut value = commodity(id);
            value.max_supply_units = 2_000_000_000;
            value.base_price_raw = 3_000_000_000;
            value.supply_price_raw = 3_000_000_000;
            overflow.commodities.push(value);
        }
        let mut absent = market("all-absent");
        absent.commodities.push(commodity("inert"));
        absent.industries[0]
            .supply_commodity_ids
            .push("inert".to_owned());

        let batch = classify_economy_market_observations(&[overflow, absent])?;

        assert_eq!(
            Some(6_000_000_000_000_000_000),
            income_for(&batch, "overflow-fallback")
        );
        assert_eq!(None, income_for(&batch, "all-absent"));
        assert_eq!(None, upkeep_for(&batch, "all-absent"));
        Ok(())
    }

    #[test]
    fn absent_optional_financial_values_remain_missing() -> Result<(), Box<dyn std::error::Error>> {
        let batch = classify_economy_market_observations(&[market("all-missing-finance")])?;
        let observation = &batch.results[0].observation;
        assert_eq!(None, observation.income_minor_units);
        assert_eq!(None, observation.upkeep_minor_units);
        assert_eq!(None, observation.disrupted_days_milli);
        assert_eq!(None, observation.permanent_damage_minor_units);
        assert_eq!(None, observation.restart_cost_minor_units);
        Ok(())
    }

    #[test]
    fn overflowing_allocation_fails_closed() {
        let mut market = market("allocation-overflow");
        market.industry_income_minor_units = Some(i64::MAX);
        market.industries[0].income_minor_units = Some(i64::MAX);
        let mut second = industry("orbitalworks", "industry");
        second.income_minor_units = Some(i64::MAX);
        market.industries.push(second);

        let error = classify_economy_market_observations(&[market]).expect_err("overflow");
        assert_eq!(
            EconomyObservationAssemblyErrorV1::Allocation(
                EconomyMetricAllocationErrorV1::ArithmeticOverflow
            ),
            error
        );
        assert_eq!("SXB-ECONOMY-ALLOCATION-OVERFLOW", error.diagnostic_code());
    }

    #[test]
    fn industry_kind_and_commodity_projection_are_stable() -> Result<(), Box<dyn std::error::Error>>
    {
        let mut market = market("kind-market");
        market.industries = vec![
            industry("kind-structure", "structure"),
            industry("kind-industry", "industry"),
            industry("kind-other", "other"),
            industry("kind-unknown", "unknown"),
        ];
        market.industries[0].industry = true;
        market.industries[0].other = true;
        market.industries[1].supply_commodity_ids =
            vec!["zeta".to_owned(), "alpha".to_owned(), "missing".to_owned()];
        market.industries[1].demand_commodity_ids = vec!["alpha".to_owned(), "middle".to_owned()];
        let mut alpha = commodity("alpha");
        alpha.tags = vec!["Beta".to_owned(), "alpha".to_owned(), "ALPHA".to_owned()];
        market.commodities = vec![commodity("zeta"), alpha, commodity("middle")];

        let batch = classify_economy_market_observations(&[market])?;
        let kind_result = |id: &str| {
            batch
                .results
                .iter()
                .find(|result| result.observation.industry_id == id)
                .map(|result| result.observation.kind)
                .expect("kind result")
        };
        assert_eq!(
            ProjectionIndustryKindV1::Structure,
            kind_result("kind-structure")
        );
        assert_eq!(
            ProjectionIndustryKindV1::Industry,
            kind_result("kind-industry")
        );
        assert_eq!(ProjectionIndustryKindV1::Other, kind_result("kind-other"));
        assert_eq!(
            ProjectionIndustryKindV1::Unknown,
            kind_result("kind-unknown")
        );

        let projected = batch
            .results
            .iter()
            .find(|result| result.observation.industry_id == "kind-industry")
            .expect("industry result")
            .observation
            .commodities
            .clone();
        assert_eq!(
            vec!["alpha", "middle", "missing", "zeta"],
            projected
                .iter()
                .map(|value| value.commodity_id.as_str())
                .collect::<Vec<_>>()
        );
        assert_eq!(
            1,
            projected
                .iter()
                .filter(|value| value.commodity_id == "alpha")
                .count()
        );
        assert_eq!(vec!["alpha", "beta"], projected[0].tags);
        assert_eq!(None, projected[2].display_name);
        Ok(())
    }

    #[test]
    fn canonical_hashes_match_frozen_economy_projection_fixture(
    ) -> Result<(), Box<dyn std::error::Error>> {
        assert_eq!(
            "671863fbe09262b90f9e4f9e0a9b5853287ca5fea0e7996ee3e3958dd9e6b312",
            super::canonical_commodity_observation_hash(
                "ore",
                "ore",
                None,
                &["industrial".to_owned()],
                &[],
            )?
        );
        fn observation(
            market_id: &str,
            industry_id: &str,
            kind: EconomyIndustryKindV1,
            income: Option<i64>,
            upkeep: Option<i64>,
            disruption: Option<i64>,
        ) -> Result<super::EconomyIndustryObservationProjectionV1, EconomyObservationAssemblyErrorV1>
        {
            let normalized_industry_id = industry_id.to_lowercase();
            let hash = canonical_industry_observation_hash(
                market_id,
                "Hegemony",
                "hegemony",
                industry_id,
                &normalized_industry_id,
                None,
                kind,
                npc_operating(),
                income,
                upkeep,
                disruption,
                None,
                None,
                &[],
                &[],
                &[],
            )?;
            Ok(super::EconomyIndustryObservationProjectionV1 {
                market_id: market_id.to_owned(),
                faction_id: "Hegemony".to_owned(),
                normalized_faction_id: "hegemony".to_owned(),
                industry_id: industry_id.to_owned(),
                normalized_industry_id,
                industry_name: Some(industry_id.to_owned()),
                source_quantity: None,
                kind,
                operational_evidence: npc_operating(),
                income_minor_units: income,
                upkeep_minor_units: upkeep,
                disrupted_days_milli: disruption,
                permanent_damage_minor_units: None,
                restart_cost_minor_units: None,
                tags: Vec::new(),
                categories: Vec::new(),
                commodities: Vec::new(),
                observation_hash: hash,
            })
        }

        fn classified_decision() -> Decision {
            Decision {
                status: EconomyClassificationStatusV1::Classified,
                sector: Some(EconomySectorDefinitionV1 {
                    sector_id: "manufacturing".to_owned(),
                    role: EconomySectorRoleV1::Manufacturing,
                }),
                selected_rule_key: Some("rule-manufacturing".to_owned()),
                candidate_rule_keys: vec!["rule-manufacturing".to_owned()],
                aggregation_kind: EconomyAggregationKindV1::FactionSector,
                aggregation_identity: "manufacturing".to_owned(),
            }
        }

        let observations = vec![
            observation(
                "market-a",
                "heavy-industry",
                EconomyIndustryKindV1::Industry,
                Some(100),
                Some(20),
                Some(0),
            )?,
            observation(
                "market-b",
                "orbital-works",
                EconomyIndustryKindV1::Industry,
                Some(250),
                None,
                Some(500),
            )?,
            observation(
                "market-c",
                "station-structure",
                EconomyIndustryKindV1::Structure,
                Some(999),
                Some(999),
                Some(999),
            )?,
            observation(
                "market-d",
                "unknown-workshop",
                EconomyIndustryKindV1::Industry,
                None,
                None,
                None,
            )?,
        ];
        assert_eq!(
            "20cf500e45af506b9290f02153f54e7c179181df95f76472e7b2d6acff75eedf",
            observations[0].observation_hash
        );
        assert_eq!(
            "f4ae895123d72c305606c802082de9f63bccf357601837dd82686d4735ad8f48",
            observations[1].observation_hash
        );
        assert_eq!(
            "f207ba47b618e0fa530217cf1a771280a0b1525b9b325f501b53d8fb7705ca3d",
            observations[2].observation_hash
        );
        assert_eq!(
            "2333b8ae3dfe2a19b2512f7317f53b83df2c3509d1705a9565d4e9b03a17b26a",
            observations[3].observation_hash
        );
        let decisions = vec![
            classified_decision(),
            classified_decision(),
            classified_decision(),
            Decision {
                status: EconomyClassificationStatusV1::Unclassified,
                sector: None,
                selected_rule_key: None,
                candidate_rule_keys: Vec::new(),
                aggregation_kind: EconomyAggregationKindV1::FactionUnclassifiedIndustry,
                aggregation_identity: "unknown-workshop".to_owned(),
            },
        ];
        let batch = finish_classification(observations, decisions)?;
        assert_eq!(
            "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
            batch.results[0].aggregation_key.key_hash
        );
        assert_eq!(
            "db5e7177032cc7c5b0e558c3fca328f7a62a7cddaf2e3687b0ab6937661ef80c",
            batch.results[0].classification_hash
        );
        assert_eq!(
            "fe0c92648083c5d8a32dfca080995c3a772139ef39b6071a2493c7839202481e",
            batch.results[1].classification_hash
        );
        assert_eq!(
            "83a9a8e535ffd11068d9fb17d7e7fe08e83c523b05be37577d83eb76396a5c48",
            batch.results[2].classification_hash
        );
        assert_eq!(
            "30b8d2ce3eb50c60f0d01542347b5d5486298c954eb7f12e0f177bbc67bc3949",
            batch.results[3].classification_hash
        );
        assert_eq!(
            "e6c69726b0decc04e6ba5d8f710b94fb7392d8e85a770df5b7a6ab7d98b3d67e",
            batch.classification_hash
        );
        Ok(())
    }

    #[test]
    fn assembly_unions_company_coverage_and_uses_legacy_catalog_mode(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut market = market("market-b");
        market.industry_income_minor_units = Some(100);
        let states = vec![
            EconomyCompanyCoverageFactV1 {
                aggregation_kind: CompanyAggregationKindV1::FactionSectorConsortium,
                independent_market_id: None,
                covered_market_ids: vec!["market-b".to_owned(), "market-a".to_owned()],
                missing_market_ids: vec!["market-a".to_owned()],
            },
            EconomyCompanyCoverageFactV1 {
                aggregation_kind: CompanyAggregationKindV1::IndependentMarketCompany,
                independent_market_id: Some("market-c".to_owned()),
                covered_market_ids: vec!["market-c".to_owned()],
                missing_market_ids: Vec::new(),
            },
        ];
        let assembly = assemble_economy_company_day_observation(
            complete_observation(1),
            &[market],
            &states,
            &[catalog_entry()],
            &default_policy(),
            12,
            None,
        )?;

        assert!(assembly.catalog.entries().is_empty());
        assert!(assembly.batch.baseline_ready());
        assert_eq!(1, assembly.batch.capture_sequence());
        assert_eq!(
            vec!["market-a".to_owned(), "market-c".to_owned()],
            assembly.batch.deletion_evidence_market_ids()
        );
        assert_eq!(1, assembly.batch.observations().len());
        assert_eq!("market-b", assembly.batch.observations()[0].market_id());
        assert_eq!(
            CompanyMarketOwnership::Npc,
            assembly.batch.observations()[0].ownership()
        );
        Ok(())
    }

    #[test]
    fn catalog_excluded_live_market_does_not_become_deletion_evidence(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut captured = market("market-b");
        captured.faction_id = "red_stripe_vower".to_owned();
        captured.industry_income_minor_units = Some(100);
        let states = vec![EconomyCompanyCoverageFactV1 {
            aggregation_kind: CompanyAggregationKindV1::CatalogPortableCompany,
            independent_market_id: None,
            covered_market_ids: vec!["market-b".to_owned()],
            missing_market_ids: Vec::new(),
        }];

        let assembly = assemble_economy_company_day_observation(
            complete_observation(1),
            std::slice::from_ref(&captured),
            &states,
            &[catalog_entry()],
            &default_policy(),
            12,
            None,
        )?;

        assert_eq!(CompanyScanStatus::Complete, assembly.batch.scan_status());
        assert!(assembly.batch.observations().is_empty());
        assert!(assembly.batch.deletion_evidence_market_ids().is_empty());
        Ok(())
    }

    #[test]
    fn mobile_market_transition_does_not_become_deletion_evidence(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut moved = market("market-mobile-transition");
        moved.industry_income_minor_units = Some(100);
        let states = vec![EconomyCompanyCoverageFactV1 {
            aggregation_kind: CompanyAggregationKindV1::CatalogPortableCompany,
            independent_market_id: None,
            covered_market_ids: vec!["market-mobile-transition".to_owned()],
            missing_market_ids: Vec::new(),
        }];

        let assembly = assemble_economy_company_day_observation_with_mobile_markets(
            complete_observation(1),
            std::slice::from_ref(&moved),
            &states,
            &[catalog_entry()],
            &default_policy(),
            12,
            None,
            &["market-mobile-transition".to_owned()],
        )?;

        assert_eq!(CompanyScanStatus::Complete, assembly.batch.scan_status());
        assert!(assembly.batch.observations().is_empty());
        assert!(assembly.batch.deletion_evidence_market_ids().is_empty());
        Ok(())
    }

    #[test]
    fn incomplete_daily_observation_is_marked_partial() -> Result<(), Box<dyn std::error::Error>> {
        let mut observed = market("market-a");
        observed.industry_income_minor_units = Some(100);
        let states = vec![EconomyCompanyCoverageFactV1 {
            aggregation_kind: CompanyAggregationKindV1::FactionSectorConsortium,
            independent_market_id: None,
            covered_market_ids: vec!["market-a".to_owned()],
            missing_market_ids: Vec::new(),
        }];
        let mut incomplete = complete_observation(1);
        incomplete.failed_market_count = 1;

        let assembly = assemble_economy_company_day_observation(
            incomplete,
            &[observed],
            &states,
            &[catalog_entry()],
            &default_policy(),
            12,
            None,
        )?;

        assert_eq!(CompanyScanStatus::Partial, assembly.batch.scan_status());
        assert!(assembly.batch.deletion_evidence_market_ids().is_empty());
        Ok(())
    }

    #[test]
    fn shutdown_evidence_requires_complete_observation_and_non_stale_day(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut market = market("market-a");
        market.industries[0].income_minor_units = Some(100);
        market.industries[0].functional = false;
        market.industries[0].disrupted = true;
        let catalog = [catalog_entry()];
        let empty_states: [EconomyCompanyCoverageFactV1; 0] = [];

        let no_ledger = assemble_economy_company_day_observation(
            complete_observation(1),
            std::slice::from_ref(&market),
            &empty_states,
            &catalog,
            &default_policy(),
            12,
            None,
        )?;
        assert_eq!(1, no_ledger.catalog.entries().len());
        assert!(!no_ledger.batch.baseline_ready());
        let evidence = no_ledger
            .shutdown_evidence
            .as_ref()
            .expect("shutdown evidence");
        assert_eq!(1, evidence.len());
        assert_eq!("market-a:heavyindustry", evidence[0].facility_id());
        assert_eq!(Some(100), evidence[0].monthly_income_minor_units());
        assert!(!evidence[0].functional());
        assert!(evidence[0].disrupted());

        let equal_day = assemble_economy_company_day_observation(
            complete_observation(1),
            std::slice::from_ref(&market),
            &empty_states,
            &catalog,
            &default_policy(),
            12,
            Some(12),
        )?;
        assert!(equal_day.shutdown_evidence.is_some());

        let stale_day = assemble_economy_company_day_observation(
            complete_observation(1),
            std::slice::from_ref(&market),
            &empty_states,
            &catalog,
            &default_policy(),
            12,
            Some(13),
        )?;
        assert!(stale_day.shutdown_evidence.is_none());

        let mut incomplete = complete_observation(1);
        incomplete.failed_commodity_count = 1;
        let incomplete_assembly = assemble_economy_company_day_observation(
            incomplete,
            std::slice::from_ref(&market),
            &empty_states,
            &catalog,
            &default_policy(),
            12,
            None,
        )?;
        assert!(incomplete_assembly.shutdown_evidence.is_none());

        let mut mismatched = complete_observation(1);
        mismatched.visible_market_count = 2;
        assert_eq!(
            Err(EconomyObservationAssemblyErrorV1::InvalidInput),
            assemble_economy_company_day_observation(
                mismatched,
                std::slice::from_ref(&market),
                &empty_states,
                &catalog,
                &default_policy(),
                12,
                None,
            )
        );
        Ok(())
    }

    #[test]
    fn initialization_builds_normal_or_fallback_batch_and_gates_shutdown_evidence(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut market = market("market-a");
        market.industry_income_minor_units = Some(100);
        let classification = classify_economy_market_observations(std::slice::from_ref(&market))?;
        let projection_input: EconomyCompanyProjectionClassificationBatchFactV1 =
            projection_input(&classification);
        let disruptions = classification
            .results
            .iter()
            .map(|result| IndustryDisruptionClassificationV1 {
                classification_hash: result.classification_hash.clone(),
                observation: IndustryDisruptionObservationV1 {
                    market_id: result.observation.market_id.clone(),
                    industry_id: result.observation.industry_id.clone(),
                    monthly_income_minor_units: result.observation.income_minor_units,
                    remaining_disrupted_days_milli: result.observation.disrupted_days_milli,
                    permanent_damage_minor_units: result.observation.permanent_damage_minor_units,
                    restart_cost_minor_units: result.observation.restart_cost_minor_units,
                    functional: result.observation.operational_evidence.functional,
                    disrupted: result.observation.operational_evidence.disrupted,
                },
            })
            .collect::<Vec<_>>();
        let catalog = [catalog_entry()];
        let normal = assemble_economy_company_day_initialization(
            complete_observation(1),
            &projection_input,
            &disruptions,
            &catalog,
            &default_policy(),
            12,
            None,
        )?;

        assert!(!normal.batch.baseline_ready());
        assert_eq!(0, normal.batch.capture_sequence());
        assert_eq!(1, normal.catalog.entries().len());
        assert_eq!(1, normal.batch.observations().len());
        assert_eq!("market-a", normal.batch.observations()[0].market_id());
        let evidence = normal
            .shutdown_evidence
            .as_ref()
            .ok_or("missing shutdown evidence")?;
        assert_eq!(1, evidence.len());
        assert_eq!("market-a:heavyindustry", evidence[0].facility_id());

        let mut incomplete = complete_observation(1);
        incomplete.failed_commodity_count = 1;
        let incomplete_assembly = assemble_economy_company_day_initialization(
            incomplete,
            &projection_input,
            &disruptions,
            &catalog,
            &default_policy(),
            12,
            None,
        )?;
        assert!(incomplete_assembly.shutdown_evidence.is_none());

        let source_hash = "b".repeat(64);
        let fallback = EconomyCompanyBootstrapFallbackFactV1 {
            company: FallbackCompanyObservationIdentityFactV1 {
                aggregation_kind: CompanyAggregationKindV1::FactionSectorConsortium,
                faction_id: "Hegemony".to_owned(),
                normalized_sector: "heavy-industry".to_owned(),
                independent_market_id: None,
            },
            market_id: "market-a".to_owned(),
            source_evidence_hash: source_hash.clone(),
            player_owned: false,
        };
        let fallback_assembly = assemble_economy_company_day_initialization(
            complete_observation(1),
            &projection_input,
            &disruptions,
            &catalog,
            &default_policy(),
            12,
            Some(&fallback),
        )?;
        assert_eq!(0, fallback_assembly.batch.capture_sequence());
        let same_day_daily = assemble_economy_company_day_observation(
            complete_observation(1),
            std::slice::from_ref(&market),
            &[EconomyCompanyCoverageFactV1 {
                aggregation_kind: CompanyAggregationKindV1::CatalogPortableCompany,
                independent_market_id: None,
                covered_market_ids: vec!["market-a".to_owned()],
                missing_market_ids: Vec::new(),
            }],
            &catalog,
            &default_policy(),
            12,
            None,
        )?;
        assert!(
            same_day_daily.batch.capture_sequence() > normal.batch.capture_sequence(),
            "same-day close observation must advance beyond initialization capture sequence"
        );
        assert_eq!(1, fallback_assembly.batch.observations().len());
        assert_eq!(
            source_hash,
            fallback_assembly.batch.observations()[0].market_fingerprint_hash()
        );
        assert_eq!(
            Some("Hegemony"),
            fallback_assembly.batch.observations()[0].owner_faction_id()
        );
        assert_eq!(
            "heavy-industry",
            fallback_assembly.batch.observations()[0].normalized_sector()
        );

        assert_eq!(
            Err(EconomyObservationAssemblyErrorV1::InvalidInput),
            assemble_economy_company_day_initialization(
                complete_observation(1),
                &projection_input,
                &[],
                &catalog,
                &default_policy(),
                12,
                None,
            )
        );
        Ok(())
    }

    #[test]
    fn next_day_operating_evidence_change_does_not_replace_market_identity(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut opening = market("market-a");
        opening.industry_income_minor_units = Some(100);
        opening.industry_upkeep_minor_units = Some(20);
        opening.industries[0].income_minor_units = Some(100);
        opening.industries[0].upkeep_minor_units = Some(20);
        let opening_classification =
            classify_economy_market_observations(std::slice::from_ref(&opening))?;
        let opening_projection_input = projection_input(&opening_classification);
        let opening_disruptions = opening_classification
            .results
            .iter()
            .map(|result| IndustryDisruptionClassificationV1 {
                classification_hash: result.classification_hash.clone(),
                observation: IndustryDisruptionObservationV1 {
                    market_id: result.observation.market_id.clone(),
                    industry_id: result.observation.industry_id.clone(),
                    monthly_income_minor_units: result.observation.income_minor_units,
                    remaining_disrupted_days_milli: result.observation.disrupted_days_milli,
                    permanent_damage_minor_units: result.observation.permanent_damage_minor_units,
                    restart_cost_minor_units: result.observation.restart_cost_minor_units,
                    functional: result.observation.operational_evidence.functional,
                    disrupted: result.observation.operational_evidence.disrupted,
                },
            })
            .collect::<Vec<_>>();
        let catalog = [catalog_entry()];
        let initialization = assemble_economy_company_day_initialization(
            complete_observation(1),
            &opening_projection_input,
            &opening_disruptions,
            &catalog,
            &default_policy(),
            1,
            None,
        )?;
        let mut domain = CompanyDayDomainV1::new(initialization.catalog.clone())?;
        let initial = domain.observe_day(
            &initialization.batch,
            &initialization.lifecycle_policy,
            1,
            ShutdownBaselineObservationV1::NotObserved,
        )?;
        assert_eq!(CompanyDayMutationStatusV1::Applied, initial.status());

        let mut closing = opening;
        closing.industry_income_minor_units = Some(175);
        closing.industry_upkeep_minor_units = Some(35);
        closing.industries[0].income_minor_units = Some(175);
        closing.industries[0].upkeep_minor_units = Some(35);
        let daily = assemble_economy_company_day_observation(
            complete_observation(1),
            std::slice::from_ref(&closing),
            &[EconomyCompanyCoverageFactV1 {
                aggregation_kind: CompanyAggregationKindV1::CatalogPortableCompany,
                independent_market_id: None,
                covered_market_ids: vec!["market-a".to_owned()],
                missing_market_ids: Vec::new(),
            }],
            &catalog,
            &default_policy(),
            2,
            None,
        )?;
        assert_ne!(
            initialization.batch.observations()[0].market_fingerprint_hash(),
            daily.batch.observations()[0].market_fingerprint_hash(),
            "test fixture must change operating evidence between days"
        );
        let observed = domain.observe_day(
            &daily.batch,
            &daily.lifecycle_policy,
            2,
            ShutdownBaselineObservationV1::NotObserved,
        )?;
        assert_eq!(CompanyDayMutationStatusV1::Applied, observed.status());
        assert!(observed.reason_code().is_none());

        let legacy_batch = legacy_market_instance_batch(&initialization.batch);
        let mut legacy_domain = CompanyDayDomainV1::new(initialization.catalog.clone())?;
        let legacy_initial = legacy_domain.observe_day(
            &legacy_batch,
            &initialization.lifecycle_policy,
            1,
            ShutdownBaselineObservationV1::NotObserved,
        )?;
        assert_eq!(CompanyDayMutationStatusV1::Applied, legacy_initial.status());
        let migrated = legacy_domain.observe_day(
            &daily.batch,
            &daily.lifecycle_policy,
            2,
            ShutdownBaselineObservationV1::NotObserved,
        )?;
        assert_eq!(CompanyDayMutationStatusV1::Applied, migrated.status());
        assert!(migrated.reason_code().is_none());

        let bootstrap = crate::live_market_session_tests::bootstrap(1)?;
        let mut day_open_facts = BTreeMap::new();
        day_open_facts.insert(
            2,
            crate::live_market_session_tests::day_facts(&bootstrap.market_state, 2)?,
        );
        day_open_facts.insert(
            3,
            crate::live_market_session_tests::day_facts(&bootstrap.market_state, 3)?,
        );
        let outcome = advance_live_market_session(
            bootstrap.runtime,
            bootstrap.market_state,
            LiveMarketSideDomainStateV1 {
                fund_runtime: None,
                dividend_runtime: None,
                company_day: None,
            },
            LiveMarketAdvancePlanV1 {
                request_id: "company-day-full-chain".to_owned(),
                request_hash: "1".repeat(64),
                target: MarketClockTargetV1::new(3, 0)?,
                day_open_facts,
                company_day_observations: vec![
                    LiveCompanyDayObservationV1 {
                        game_day: 1,
                        batch: initialization.batch.clone(),
                        policy: initialization.lifecycle_policy.clone(),
                        shutdown_baseline: ShutdownBaselineObservationV1::NotObserved,
                        catalog: Some(initialization.catalog.clone()),
                        mobile_operating_observations: Vec::new(),
                        quarterly_financial_observations: Vec::new(),
                    },
                    LiveCompanyDayObservationV1 {
                        game_day: 2,
                        batch: daily.batch.clone(),
                        policy: daily.lifecycle_policy.clone(),
                        shutdown_baseline: ShutdownBaselineObservationV1::NotObserved,
                        catalog: Some(daily.catalog.clone()),
                        mobile_operating_observations: Vec::new(),
                        quarterly_financial_observations: Vec::new(),
                    },
                ],
            },
        )?;
        let payload =
            crate::live_market_session_tests::decode_advance_result(&outcome.result_snapshot)?;
        assert_eq!(payload.closed_days, vec![1, 2]);
        assert_eq!(payload.company_days.len(), 2);
        assert_eq!(payload.company_days[0].game_day, 1);
        assert_eq!(payload.company_days[0].status, "APPLIED");
        assert_eq!(payload.company_days[1].game_day, 2);
        assert_eq!(payload.company_days[1].status, "APPLIED");
        assert!(outcome.side_domains.company_day.is_some());
        Ok(())
    }

    #[test]
    fn first_close_refreshes_bootstrap_shutdown_baseline_for_same_day(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut opening = market("market-a");
        opening.industry_income_minor_units = Some(100);
        opening.industries[0].income_minor_units = Some(100);
        let opening_classification =
            classify_economy_market_observations(std::slice::from_ref(&opening))?;
        let opening_projection_input = projection_input(&opening_classification);
        let opening_disruptions = opening_classification
            .results
            .iter()
            .map(|result| IndustryDisruptionClassificationV1 {
                classification_hash: result.classification_hash.clone(),
                observation: IndustryDisruptionObservationV1 {
                    market_id: result.observation.market_id.clone(),
                    industry_id: result.observation.industry_id.clone(),
                    monthly_income_minor_units: result.observation.income_minor_units,
                    remaining_disrupted_days_milli: result.observation.disrupted_days_milli,
                    permanent_damage_minor_units: result.observation.permanent_damage_minor_units,
                    restart_cost_minor_units: result.observation.restart_cost_minor_units,
                    functional: result.observation.operational_evidence.functional,
                    disrupted: result.observation.operational_evidence.disrupted,
                },
            })
            .collect::<Vec<_>>();
        let catalog = [catalog_entry()];
        let initialization = assemble_economy_company_day_initialization(
            complete_observation(1),
            &opening_projection_input,
            &opening_disruptions,
            &catalog,
            &default_policy(),
            1,
            None,
        )?;
        let initial_evidence = initialization
            .shutdown_evidence
            .clone()
            .expect("complete bootstrap observation must carry shutdown evidence");
        let mut domain = CompanyDayDomainV1::new(initialization.catalog.clone())?;
        let initial = domain.observe_day(
            &initialization.batch,
            &initialization.lifecycle_policy,
            1,
            ShutdownBaselineObservationV1::Complete(initial_evidence.clone()),
        )?;
        assert_eq!(CompanyDayMutationStatusV1::Applied, initial.status());

        let mut closing = opening;
        closing.industry_income_minor_units = Some(175);
        closing.industries[0].income_minor_units = Some(175);
        let daily = assemble_economy_company_day_observation(
            complete_observation(1),
            std::slice::from_ref(&closing),
            &[EconomyCompanyCoverageFactV1 {
                aggregation_kind: CompanyAggregationKindV1::CatalogPortableCompany,
                independent_market_id: None,
                covered_market_ids: vec!["market-a".to_owned()],
                missing_market_ids: Vec::new(),
            }],
            &catalog,
            &default_policy(),
            1,
            None,
        )?;
        let closing_evidence = daily
            .shutdown_evidence
            .clone()
            .expect("complete close observation must carry shutdown evidence");
        assert_ne!(initial_evidence, closing_evidence);
        let observed = domain.observe_day(
            &daily.batch,
            &daily.lifecycle_policy,
            1,
            ShutdownBaselineObservationV1::Complete(closing_evidence),
        )?;
        assert_eq!(CompanyDayMutationStatusV1::Applied, observed.status());
        assert!(observed.reason_code().is_none());
        Ok(())
    }

    #[test]
    fn mobile_market_structure_contributes_separately_and_stays_out_of_fixed_evidence(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut fixed = market("fixed-market");
        fixed.industry_income_minor_units = Some(10_000);
        fixed.industries[0].income_minor_units = Some(10_000);
        let mut mobile = market("mobile-market");
        mobile.player_owned = true;
        mobile.industry_income_minor_units = Some(50_000);
        mobile.industries = vec![industry("heavyindustry", "structure")];
        mobile.industries[0].income_minor_units = Some(50_000);
        mobile.industries[0]
            .supply_commodity_ids
            .push("mobile_anchor".to_owned());
        let mut mobile_anchor = commodity("mobile_anchor");
        mobile_anchor.demand_class = "ore".to_owned();
        mobile_anchor.max_supply_units = 1;
        mobile.commodities = vec![mobile_anchor];

        let assembly = assemble_economy_company_day_observation_with_mobile_markets(
            complete_observation(2),
            &[fixed, mobile],
            &[],
            &[],
            &default_policy(),
            5,
            None,
            &["mobile-market".to_owned()],
        )?;

        let fixed_observations = assembly.batch.observations();
        assert_eq!(1, fixed_observations.len());
        assert_eq!("fixed-market", fixed_observations[0].market_id());
        assert_eq!(1, assembly.mobile_operating_observations.len());
        assert_eq!(
            "mobile-market",
            assembly.mobile_operating_observations[0].source_market_id()
        );
        let evidence = assembly
            .shutdown_evidence
            .as_ref()
            .ok_or("complete observation requires shutdown evidence")?;
        assert_eq!(1, evidence.len());
        assert_eq!("fixed-market:heavyindustry", evidence[0].facility_id());
        Ok(())
    }

    #[test]
    fn mobile_market_cannot_create_company_during_initialization_or_daily_projection(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut mobile_only = market("mobile-only");
        mobile_only.player_owned = true;
        mobile_only.industry_income_minor_units = Some(50_000);
        mobile_only.industries[0].income_minor_units = Some(50_000);
        let classified = classify_economy_market_observations(std::slice::from_ref(&mobile_only))?;
        let projection_input = projection_input(&classified);
        let disruptions = classified
            .results
            .iter()
            .map(|result| IndustryDisruptionClassificationV1 {
                classification_hash: result.classification_hash.clone(),
                observation: IndustryDisruptionObservationV1 {
                    market_id: result.observation.market_id.clone(),
                    industry_id: result.observation.industry_id.clone(),
                    monthly_income_minor_units: result.observation.income_minor_units,
                    remaining_disrupted_days_milli: result.observation.disrupted_days_milli,
                    permanent_damage_minor_units: result.observation.permanent_damage_minor_units,
                    restart_cost_minor_units: result.observation.restart_cost_minor_units,
                    functional: result.observation.operational_evidence.functional,
                    disrupted: result.observation.operational_evidence.disrupted,
                },
            })
            .collect::<Vec<_>>();

        let initialization = assemble_economy_company_day_initialization_with_mobile_markets(
            complete_observation(1),
            &projection_input,
            &disruptions,
            &[],
            &default_policy(),
            5,
            None,
            &["mobile-only".to_owned()],
        )?;
        assert!(initialization.batch.observations().is_empty());
        assert!(initialization
            .shutdown_evidence
            .as_ref()
            .is_some_and(Vec::is_empty));

        let daily = assemble_economy_company_day_observation_with_mobile_markets(
            complete_observation(1),
            std::slice::from_ref(&mobile_only),
            &[],
            &[],
            &default_policy(),
            5,
            None,
            &["mobile-only".to_owned()],
        )?;
        assert!(daily.batch.observations().is_empty());
        assert!(daily.mobile_operating_observations.is_empty());
        Ok(())
    }
}
