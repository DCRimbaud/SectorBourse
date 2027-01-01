//! 经济公司投影、目录合并、公司工具链接和规范哈希。
//!
//! 职责：把分类后的经济证据按稳定聚合键分组，执行资格政策、角色冲突、受检指标聚合、
//! 目录身份映射、候选优选与重复排除，并生成闭合投影批次和公司工具链接。
//! 边界：只消费显式不可变事实，不访问游戏 API、UI、文件、账本或持久化状态。
//! 失败语义：非法输入、目录冲突、聚合键哈希碰撞或定点总和溢出均拒绝整批结果。

use crate::company_category::resolve_company_category;
use crate::economy_commodity_policy::is_approved_company_sector;
use crate::economy_sector_classifier::{
    EconomyAggregationKindV1, EconomyClassificationStatusV1, EconomySectorRoleV1,
};
use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_corporate::{
    mobile_income_cap_for_fixed, CompanyAggregationKindV1, CompanyCatalogEntryV1,
    CompanyCatalogOriginV1, CompanyCatalogV1, CompanyIdentityV1,
};
use sxb_market::{
    InstrumentKind, InstrumentSpec, InstrumentStatus, SettlementMode,
    MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use sxb_types::{Price, Quantity};

const DEFAULT_MARGIN_POLICY: &str = "cash-equity-v1";
const DEFAULT_LIQUIDITY_POLICY: &str = "npc-equity-depth-v1";
const MAX_SECTOR_CODE_LENGTH: usize = 11;
const DISPLAY_HASH_LENGTH: usize = 24;
const EQUITY_LINK_DOMAIN: &str = "SXB_EQUITY_INSTRUMENT_LINK_V1";
const EQUITY_POLICY_DOMAIN: &str = "SXB_EQUITY_COMPANY_PROJECTION_POLICY_V1";
const EQUITY_METRIC_DOMAIN: &str = "SXB_EQUITY_METRIC_AGGREGATE_V1";
const EQUITY_EXCLUSION_DOMAIN: &str = "SXB_EQUITY_COMPANY_EXCLUSION_V1";
const EQUITY_PROJECTION_DOMAIN: &str = "SXB_EQUITY_COMPANY_PROJECTION_V1";
const EQUITY_BATCH_DOMAIN: &str = "SXB_EQUITY_COMPANY_PROJECTION_BATCH_V1";

/// 经济公司投影输入、目录或算术约束不满足契约。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EconomyCompanyProjectionErrorV1 {
    /// 输入、目录、身份、哈希引用或状态闭合不合法。
    InvalidInput,
    /// 固定点指标汇总超出有符号 64 位整数范围。
    Overflow,
}

impl EconomyCompanyProjectionErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput => "SXB-EQUITY-PROJECTION-INPUT",
            Self::Overflow => "SXB-EQUITY-PROJECTION-OVERFLOW",
        }
    }
}

impl Display for EconomyCompanyProjectionErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.diagnostic_code())
    }
}

impl std::error::Error for EconomyCompanyProjectionErrorV1 {}

/// 经济行业来源类型。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum EconomyIndustryKindV1 {
    /// 生产性或商业行业实例。
    Industry,
    /// 非经营性市场结构。
    Structure,
    /// 其他公共行业类型。
    Other,
    /// 无法安全确定类型。
    Unknown,
}

impl EconomyIndustryKindV1 {
    /// 返回持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Industry => "INDUSTRY",
            Self::Structure => "STRUCTURE",
            Self::Other => "OTHER",
            Self::Unknown => "UNKNOWN",
        }
    }
}

/// 经济公司排除原因。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum EconomyCompanyExclusionReasonV1 {
    /// 分类器未找到语义部门。
    Unclassified,
    /// 多个不兼容规则阻止安全分类。
    ClassificationConflict,
    /// 语义角色不在资格政策内。
    RoleNotAdmissible,
    /// 来源不是运营行业类型。
    NonOperatingIndustryKind,
    /// 玩家拥有的市场被政策排除。
    PlayerOwned,
    /// 非功能性行业被排除。
    NonFunctional,
    /// 建设中行业被排除。
    UnderConstruction,
    /// 升级中行业被排除。
    Upgrading,
    /// 同一聚合键出现多个角色。
    InconsistentSectorRole,
    /// 非空目录没有覆盖该公司。
    CatalogEntryMissing,
    /// 同一目录公司已有更合适的代表。
    DuplicateCatalogCompany,
    /// 来源没有当前合法商品供给锚。
    NoCommodityAnchor,
    /// 语义行业不在当前允许形成公司的九个行业内。
    UnsupportedSector,
}

impl EconomyCompanyExclusionReasonV1 {
    /// 返回持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Unclassified => "UNCLASSIFIED",
            Self::ClassificationConflict => "CLASSIFICATION_CONFLICT",
            Self::RoleNotAdmissible => "ROLE_NOT_ADMISSIBLE",
            Self::NonOperatingIndustryKind => "NON_OPERATING_INDUSTRY_KIND",
            Self::PlayerOwned => "PLAYER_OWNED",
            Self::NonFunctional => "NON_FUNCTIONAL",
            Self::UnderConstruction => "UNDER_CONSTRUCTION",
            Self::Upgrading => "UPGRADING",
            Self::InconsistentSectorRole => "INCONSISTENT_SECTOR_ROLE",
            Self::CatalogEntryMissing => "CATALOG_ENTRY_MISSING",
            Self::DuplicateCatalogCompany => "DUPLICATE_CATALOG_COMPANY",
            Self::NoCommodityAnchor => "NO_COMMODITY_ANCHOR",
            Self::UnsupportedSector => "UNSUPPORTED_SECTOR",
        }
    }
}

/// 投影资格政策的原始输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyProjectionPolicyFactV1 {
    /// 稳定政策版本标识。
    pub policy_version: String,
    /// 合格语义角色集合。
    pub eligible_roles: Vec<EconomySectorRoleV1>,
    /// 合格来源类型集合。
    pub eligible_kinds: Vec<EconomyIndustryKindV1>,
    /// 是否允许玩家拥有的市场。
    pub allow_player_owned: bool,
    /// 是否允许非功能性行业。
    pub allow_non_functional: bool,
    /// 是否允许建设中行业。
    pub allow_building: bool,
    /// 是否允许升级中行业。
    pub allow_upgrading: bool,
}

/// 已归一且带 Rust 规范哈希的投影资格政策。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyProjectionPolicyV1 {
    policy_version: String,
    eligible_roles: Vec<EconomySectorRoleV1>,
    eligible_kinds: Vec<EconomyIndustryKindV1>,
    allow_player_owned: bool,
    allow_non_functional: bool,
    allow_building: bool,
    allow_upgrading: bool,
    policy_hash: String,
}

impl EconomyCompanyProjectionPolicyV1 {
    /// 返回稳定政策版本。
    #[must_use]
    pub fn policy_version(&self) -> &str {
        &self.policy_version
    }

    /// 返回按枚举顺序排列的合格角色。
    #[must_use]
    pub fn eligible_roles(&self) -> &[EconomySectorRoleV1] {
        &self.eligible_roles
    }

    /// 返回按枚举顺序排列的合格来源类型。
    #[must_use]
    pub fn eligible_kinds(&self) -> &[EconomyIndustryKindV1] {
        &self.eligible_kinds
    }

    /// 返回是否允许玩家拥有的市场。
    #[must_use]
    pub const fn allow_player_owned(&self) -> bool {
        self.allow_player_owned
    }

    /// 返回是否允许非功能性行业。
    #[must_use]
    pub const fn allow_non_functional(&self) -> bool {
        self.allow_non_functional
    }

    /// 返回是否允许建设中行业。
    #[must_use]
    pub const fn allow_building(&self) -> bool {
        self.allow_building
    }

    /// 返回是否允许升级中行业。
    #[must_use]
    pub const fn allow_upgrading(&self) -> bool {
        self.allow_upgrading
    }

    /// 返回规范政策哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }
}

/// 来源市场所有权与运营生命周期证据。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct EconomyCompanyProjectionOperationalEvidenceFactV1 {
    /// 市场是否由玩家拥有。
    pub player_owned: bool,
    /// 行业是否正常运作。
    pub functional: bool,
    /// 是否存在活跃破坏。
    pub disrupted: bool,
    /// 是否处于建设中。
    pub building: bool,
    /// 是否处于升级中。
    pub upgrading: bool,
}

/// 分类输出的聚合键。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyProjectionAggregationKeyFactV1 {
    /// 聚合范围。
    pub kind: EconomyAggregationKindV1,
    /// 原始势力标识。
    pub faction_id: String,
    /// 规范化势力标识。
    pub normalized_faction_id: String,
    /// 规范化语义行业或原始未分类行业身份。
    pub aggregation_identity: String,
    /// 聚合键规范哈希。
    pub key_hash: String,
}

/// 投影所需的单条行业观察事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyProjectionObservationFactV1 {
    /// 稳定市场标识。
    pub market_id: String,
    /// 原始势力标识。
    pub faction_id: String,
    /// 规范化势力标识。
    pub normalized_faction_id: String,
    /// 原始行业标识。
    pub industry_id: String,
    /// 规范化行业标识。
    pub normalized_industry_id: String,
    /// 可选源数量。
    pub source_quantity: Option<i64>,
    /// 行业来源类型。
    pub kind: EconomyIndustryKindV1,
    /// 所有权与运营生命周期证据。
    pub operational_evidence: EconomyCompanyProjectionOperationalEvidenceFactV1,
    /// 可选收入。
    pub income_minor_units: Option<i64>,
    /// 可选维护费。
    pub upkeep_minor_units: Option<i64>,
    /// 可选中断剩余时间。
    pub disrupted_days_milli: Option<i64>,
    /// 当前观察是否包含合法且实际供给的经济商品锚。
    pub has_commodity_anchor: bool,
    /// 观察规范哈希。
    pub observation_hash: String,
}

/// 投影所需的单条分类结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyProjectionClassificationFactV1 {
    /// 分类规范哈希。
    pub classification_hash: String,
    /// 分类状态。
    pub status: EconomyClassificationStatusV1,
    /// 生效语义角色；非已分类结果为未分类角色。
    pub role: EconomySectorRoleV1,
    /// 分类聚合键。
    pub aggregation_key: EconomyCompanyProjectionAggregationKeyFactV1,
    /// 原始行业观察。
    pub observation: EconomyCompanyProjectionObservationFactV1,
}

/// 投影输入的分类批次事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyProjectionClassificationBatchFactV1 {
    /// 输入分类批次规范哈希。
    pub classification_hash: String,
    /// 输入分类结果集合。
    pub results: Vec<EconomyCompanyProjectionClassificationFactV1>,
}

/// 已关闭并带规范哈希的公司工具链接。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EquityInstrumentLinkV1 {
    /// 被链接公司身份。
    pub company: CompanyIdentityV1,
    /// 确定性股票工具规格。
    pub instrument_spec: InstrumentSpec,
    /// 非负上市游戏日。
    pub listing_game_day: i64,
    /// 链接规范哈希。
    pub link_hash: String,
}

/// 具备覆盖信息的定点指标汇总。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyMetricAggregateV1 {
    /// 已存在值的受检总和。
    pub known_sum_minor_units: i64,
    /// 来源总数。
    pub source_count: i32,
    /// 提供该指标的来源数。
    pub present_source_count: i32,
    /// 指标汇总规范哈希。
    pub aggregate_hash: String,
}

/// 投影保留的单条来源证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyProjectionSourceV1 {
    /// 来源市场标识。
    pub market_id: String,
    /// 来源分类哈希。
    pub classification_hash: String,
    /// 来源行业类型。
    pub kind: EconomyIndustryKindV1,
    /// 来源所有权与运营证据。
    pub operational_evidence: EconomyCompanyProjectionOperationalEvidenceFactV1,
}

/// 一家被投影公司及其闭合证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyProjectionV1 {
    /// 公司身份。
    pub company: CompanyIdentityV1,
    /// 公司工具链接。
    pub instrument: EquityInstrumentLinkV1,
    /// 来源聚合键。
    pub aggregation_key: EconomyCompanyProjectionAggregationKeyFactV1,
    /// 生效语义角色。
    pub role: EconomySectorRoleV1,
    /// 收入汇总。
    pub income: EconomyMetricAggregateV1,
    /// 维护费汇总。
    pub upkeep: EconomyMetricAggregateV1,
    /// 中断时间汇总。
    pub disruption: EconomyMetricAggregateV1,
    /// 按市场和分类哈希排序的来源证据。
    pub sources: Vec<EconomyCompanyProjectionSourceV1>,
    /// 投影规范哈希。
    pub projection_hash: String,
}

/// 单条显式排除记录。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyExclusionV1 {
    /// 排除原因。
    pub reason: EconomyCompanyExclusionReasonV1,
    /// 来源市场标识。
    pub market_id: String,
    /// 来源行业标识。
    pub industry_id: String,
    /// 来源分类哈希。
    pub classification_hash: String,
    /// 来源聚合键哈希。
    pub aggregation_key_hash: String,
    /// 排除记录规范哈希。
    pub exclusion_hash: String,
}

/// 完全闭合的经济公司投影批次。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyProjectionBatchV1 {
    /// 输入分类批次哈希。
    pub input_classification_hash: String,
    /// 输入分类数量。
    pub input_classification_count: i32,
    /// 实际应用的资格政策。
    pub policy: EconomyCompanyProjectionPolicyV1,
    /// 按公司身份排序的投影。
    pub companies: Vec<EconomyCompanyProjectionV1>,
    /// 按市场、行业与原因排序的排除记录。
    pub exclusions: Vec<EconomyCompanyExclusionV1>,
    /// 批次规范哈希。
    pub projection_batch_hash: String,
}

/// 目录公司候选择优所需的最小投影事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyCatalogSelectionFactV1 {
    /// 候选公司身份。
    pub company: CompanyIdentityV1,
    /// 已存在收入的受检总和。
    pub income_known_sum_minor_units: i64,
    /// 候选投影哈希。
    pub projection_hash: String,
}

/// 已提交移动经营账本向固定公司投影提供的额外月度经营收入。
///
/// 该值只用于已经由固定市场投影出的公司；没有匹配固定投影的条目会被忽略，不能借此
/// 创建新公司、增加上市来源或扩大市场覆盖。单位与投影收入一致，为 minor units。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCompanyMobileIncomeAdjustmentFactV1 {
    /// 目标公司身份。
    pub company_id: String,
    /// 非负的平滑移动经营收入增量。
    pub extra_income_minor_units: i64,
}

/// 归一政策集合并计算规范政策哈希。
pub fn canonicalize_economy_company_projection_policy(
    fact: &EconomyCompanyProjectionPolicyFactV1,
) -> Result<EconomyCompanyProjectionPolicyV1, EconomyCompanyProjectionErrorV1> {
    let policy_version = required_trimmed_text(&fact.policy_version, "policyVersion", 96)?;
    if !policy_version.bytes().all(|byte| {
        byte.is_ascii_lowercase()
            || byte.is_ascii_digit()
            || matches!(byte, b'-' | b'_' | b'.' | b':')
    }) {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    let mut eligible_roles = fact.eligible_roles.clone();
    let mut eligible_kinds = fact.eligible_kinds.clone();
    if eligible_roles.is_empty() || eligible_kinds.is_empty() {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    let role_count = eligible_roles.len();
    let role_set: BTreeSet<EconomySectorRoleV1> = eligible_roles.iter().copied().collect();
    if role_set.len() != role_count {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    let kind_count = eligible_kinds.len();
    let kind_set: BTreeSet<EconomyIndustryKindV1> = eligible_kinds.iter().copied().collect();
    if kind_set.len() != kind_count {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    eligible_roles.sort();
    eligible_kinds.sort();
    let policy_hash = projection_policy_hash(
        &policy_version,
        &eligible_roles,
        &eligible_kinds,
        fact.allow_player_owned,
        fact.allow_non_functional,
        fact.allow_building,
        fact.allow_upgrading,
    )?;
    Ok(EconomyCompanyProjectionPolicyV1 {
        policy_version,
        eligible_roles,
        eligible_kinds,
        allow_player_owned: fact.allow_player_owned,
        allow_non_functional: fact.allow_non_functional,
        allow_building: fact.allow_building,
        allow_upgrading: fact.allow_upgrading,
        policy_hash,
    })
}

/// 返回默认 NPC 运营公司投影策略的未规范化事实。
///
/// 该入口供运行时目录准入与 ABI155 策略投影共用，避免两处各自维护角色/
/// 生命周期白名单而出现“能上市公司”和“能生成公司”判定漂移。
#[must_use]
pub fn default_economy_company_projection_policy_fact_v1() -> EconomyCompanyProjectionPolicyFactV1 {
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
        eligible_kinds: vec![EconomyIndustryKindV1::Industry],
        allow_player_owned: true,
        allow_non_functional: false,
        allow_building: false,
        allow_upgrading: false,
    }
}

/// 创建确定性的 NPC 公司工具链接。
pub fn create_equity_instrument_link(
    company: &CompanyIdentityV1,
    listing_game_day: i64,
    lot_size_units: i64,
) -> Result<EquityInstrumentLinkV1, EconomyCompanyProjectionErrorV1> {
    if listing_game_day < 0 || lot_size_units <= 0 {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    let instrument_id = equity_instrument_id(company.company_id())?;
    let code = instrument_code(company)?;
    let display_name_key = instrument_display_name_key(company);
    let lot_size = Quantity::from_units(lot_size_units)
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
    let tick_size =
        Price::from_raw(100).map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
    let instrument_spec = InstrumentSpec::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        instrument_id,
        InstrumentKind::Stock,
        code,
        lot_size,
        tick_size,
        None,
        SettlementMode::None,
        DEFAULT_MARGIN_POLICY.to_owned(),
        DEFAULT_LIQUIDITY_POLICY.to_owned(),
        display_name_key,
        InstrumentStatus::Active,
        None,
    )
    .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
    let link_hash = equity_link_hash(
        company.company_id(),
        company.generation(),
        instrument_spec.instrument_id(),
        instrument_spec.instrument_spec_hash(),
        listing_game_day,
    )?;
    Ok(EquityInstrumentLinkV1 {
        company: company.clone(),
        instrument_spec,
        listing_game_day,
        link_hash,
    })
}

/// 在目录存在时映射可移植身份，再创建公司工具链接。
pub fn create_catalog_equity_instrument_link(
    company: &CompanyIdentityV1,
    catalog: &[CompanyCatalogEntryV1],
    listing_game_day: i64,
    lot_size_units: i64,
) -> Result<EquityInstrumentLinkV1, EconomyCompanyProjectionErrorV1> {
    let catalog = CompanyCatalogV1::of(catalog.to_vec())
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
    let effective = portable_identity(company, &catalog)?.unwrap_or_else(|| company.clone());
    create_equity_instrument_link(&effective, listing_game_day, lot_size_units)
}

/// 按目录可移植身份选择唯一公司代表，并返回输入索引。
pub fn select_unique_catalog_company_indices(
    facts: &[EconomyCompanyCatalogSelectionFactV1],
    catalog: &[CompanyCatalogEntryV1],
) -> Result<Vec<usize>, EconomyCompanyProjectionErrorV1> {
    for fact in facts {
        require_sha256(&fact.projection_hash)?;
    }
    if catalog.is_empty() {
        return Ok((0..facts.len()).collect());
    }
    let catalog = CompanyCatalogV1::of(catalog.to_vec())
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
    let mut selected = BTreeMap::<String, usize>::new();
    for (index, fact) in facts.iter().enumerate() {
        let Some(portable) = portable_identity(&fact.company, &catalog)? else {
            continue;
        };
        let key = portable.company_id().to_owned();
        let replace = match selected.get(&key) {
            None => true,
            Some(current_index) => {
                let current = facts
                    .get(*current_index)
                    .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;
                better_catalog_selection(fact, current)
            }
        };
        if replace {
            selected.insert(key, index);
        }
    }
    Ok(selected.into_values().collect())
}

/// 生成闭合经济公司投影批次。
#[allow(clippy::too_many_arguments)]
pub fn project_economy_company_batch(
    input: &EconomyCompanyProjectionClassificationBatchFactV1,
    policy_input: &EconomyCompanyProjectionPolicyFactV1,
    catalog: &[CompanyCatalogEntryV1],
    listing_game_day: i64,
    lot_size_units: i64,
) -> Result<EconomyCompanyProjectionBatchV1, EconomyCompanyProjectionErrorV1> {
    project_economy_company_batch_with_mobile_adjustments(
        input,
        policy_input,
        catalog,
        listing_game_day,
        lot_size_units,
        &[],
    )
}

/// 在固定市场投影闭合后叠加已验证的移动经营收入。
///
/// 调整值只改已有公司的收入汇总、指标哈希和投影哈希；不生成公司、不改变排除证据、
/// 资格分类或固定市场来源列表。未匹配的调整被忽略。
pub fn project_economy_company_batch_with_mobile_adjustments(
    input: &EconomyCompanyProjectionClassificationBatchFactV1,
    policy_input: &EconomyCompanyProjectionPolicyFactV1,
    catalog: &[CompanyCatalogEntryV1],
    listing_game_day: i64,
    lot_size_units: i64,
    mobile_adjustments: &[EconomyCompanyMobileIncomeAdjustmentFactV1],
) -> Result<EconomyCompanyProjectionBatchV1, EconomyCompanyProjectionErrorV1> {
    if listing_game_day < 0 || lot_size_units <= 0 {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    let policy = canonicalize_economy_company_projection_policy(policy_input)?;
    validate_projection_input(input)?;
    let catalog = CompanyCatalogV1::of(catalog.to_vec())
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
    let mut ordered_results = input.results.clone();
    ordered_results.sort_by(|left, right| {
        let left_observation = &left.observation;
        let right_observation = &right.observation;
        compare_java_text(&left_observation.market_id, &right_observation.market_id)
            .then_with(|| {
                compare_java_text(&left_observation.faction_id, &right_observation.faction_id)
            })
            .then_with(|| {
                compare_java_text(
                    &left_observation.industry_id,
                    &right_observation.industry_id,
                )
            })
            .then_with(|| {
                compare_optional_i64(
                    left_observation.source_quantity,
                    right_observation.source_quantity,
                )
            })
            .then_with(|| {
                compare_java_text(
                    &left_observation.observation_hash,
                    &right_observation.observation_hash,
                )
            })
    });

    let mut groups = BTreeMap::<String, ProjectionGroup>::new();
    for result in ordered_results {
        let key_hash = result.aggregation_key.key_hash.clone();
        match groups.get_mut(&key_hash) {
            Some(group) => {
                if group.key.kind != result.aggregation_key.kind
                    || group.key.normalized_faction_id
                        != result.aggregation_key.normalized_faction_id
                    || group.key.aggregation_identity != result.aggregation_key.aggregation_identity
                {
                    return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
                }
                group.results.push(result);
            }
            None => {
                groups.insert(
                    key_hash,
                    ProjectionGroup {
                        key: result.aggregation_key.clone(),
                        results: vec![result],
                    },
                );
            }
        }
    }

    let classifications_by_hash: BTreeMap<String, &EconomyCompanyProjectionClassificationFactV1> =
        input
            .results
            .iter()
            .map(|result| (result.classification_hash.clone(), result))
            .collect();
    if classifications_by_hash.len() != input.results.len() {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }

    let mut projections = Vec::new();
    let mut exclusions = Vec::new();
    for group in groups.values() {
        project_group(
            group,
            &policy,
            listing_game_day,
            lot_size_units,
            &mut projections,
            &mut exclusions,
        )?;
    }

    if !catalog.entries().is_empty() {
        // 非空目录是公开公司注册边界：未登记势力/行业只记录排除，不生成可交易公司；
        // 新增动态势力或分裂势力时必须先提供对应目录条目。
        let (catalog_companies, catalog_exclusions) = catalogize(
            projections,
            exclusions,
            &classifications_by_hash,
            &catalog,
            listing_game_day,
        )?;
        projections = catalog_companies;
        exclusions = catalog_exclusions;
    }
    apply_mobile_income_adjustments(&mut projections, mobile_adjustments)?;
    projections.sort_by(|left, right| {
        compare_java_text(left.company.company_id(), right.company.company_id())
            .then_with(|| left.company.generation().cmp(&right.company.generation()))
    });
    exclusions.sort_by(|left, right| {
        compare_java_text(&left.market_id, &right.market_id)
            .then_with(|| compare_java_text(&left.industry_id, &right.industry_id))
            .then_with(|| {
                compare_java_text(left.reason.persisted_name(), right.reason.persisted_name())
            })
    });
    validate_projection_coverage(input, &projections, &exclusions)?;
    let input_classification_count = i32::try_from(input.results.len())
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
    let projection_batch_hash = projection_batch_hash(
        &input.classification_hash,
        input_classification_count,
        &policy.policy_hash,
        &projections,
        &exclusions,
    )?;
    Ok(EconomyCompanyProjectionBatchV1 {
        input_classification_hash: input.classification_hash.clone(),
        input_classification_count,
        policy,
        companies: projections,
        exclusions,
        projection_batch_hash,
    })
}

fn apply_mobile_income_adjustments(
    projections: &mut [EconomyCompanyProjectionV1],
    adjustments: &[EconomyCompanyMobileIncomeAdjustmentFactV1],
) -> Result<(), EconomyCompanyProjectionErrorV1> {
    if adjustments.is_empty() {
        return Ok(());
    }
    let mut by_company = BTreeMap::new();
    for adjustment in adjustments {
        require_canonical_text(&adjustment.company_id, "companyId", 192)?;
        if adjustment.extra_income_minor_units < 0
            || by_company
                .insert(
                    adjustment.company_id.as_str(),
                    adjustment.extra_income_minor_units,
                )
                .is_some()
        {
            return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
        }
    }
    for projection in projections {
        let Some(extra) = by_company.get(projection.company.company_id()).copied() else {
            continue;
        };
        if extra == 0 {
            continue;
        }
        // 固定经营面可能在当日先发生变化；在投影入口再次按当前固定额收紧，保证移动来源
        // 始终非支配且不会因旧日平滑值暂时超过新上限而阻断整日开盘。
        let applied_extra = extra.min(mobile_income_cap_for_fixed(
            projection.income.known_sum_minor_units,
        ));
        let known_sum_minor_units = projection
            .income
            .known_sum_minor_units
            .checked_add(applied_extra)
            .ok_or(EconomyCompanyProjectionErrorV1::Overflow)?;
        let aggregate_hash = metric_aggregate_hash(
            known_sum_minor_units,
            projection.income.source_count,
            projection.income.present_source_count,
        )?;
        projection.income = EconomyMetricAggregateV1 {
            known_sum_minor_units,
            source_count: projection.income.source_count,
            present_source_count: projection.income.present_source_count,
            aggregate_hash,
        };
        projection.projection_hash = compute_projection_hash(
            &projection.company,
            &projection.instrument,
            &projection.aggregation_key,
            projection.role,
            &projection.income,
            &projection.upkeep,
            &projection.disruption,
            &projection.sources,
        )?;
    }
    Ok(())
}

#[derive(Debug)]
struct ProjectionGroup {
    key: EconomyCompanyProjectionAggregationKeyFactV1,
    results: Vec<EconomyCompanyProjectionClassificationFactV1>,
}

fn catalogize(
    legacy_projections: Vec<EconomyCompanyProjectionV1>,
    mut exclusions: Vec<EconomyCompanyExclusionV1>,
    classifications_by_hash: &BTreeMap<String, &EconomyCompanyProjectionClassificationFactV1>,
    catalog: &CompanyCatalogV1,
    listing_game_day: i64,
) -> Result<
    (
        Vec<EconomyCompanyProjectionV1>,
        Vec<EconomyCompanyExclusionV1>,
    ),
    EconomyCompanyProjectionErrorV1,
> {
    let mut candidates_by_portable_id = BTreeMap::<String, Vec<EconomyCompanyProjectionV1>>::new();
    for projection in legacy_projections {
        match portable_identity(&projection.company, catalog)? {
            Some(portable) => {
                candidates_by_portable_id
                    .entry(portable.company_id().to_owned())
                    .or_default()
                    .push(projection);
            }
            None => add_source_exclusions(
                &mut exclusions,
                &projection,
                classifications_by_hash,
                EconomyCompanyExclusionReasonV1::CatalogEntryMissing,
            )?,
        }
    }

    let mut companies = Vec::with_capacity(candidates_by_portable_id.len());
    for candidates in candidates_by_portable_id.values() {
        let mut selected_index = 0usize;
        for index in 1..candidates.len() {
            let candidate = candidates
                .get(index)
                .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;
            let selected = candidates
                .get(selected_index)
                .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;
            if better_catalog_candidate(candidate, selected) {
                selected_index = index;
            }
        }
        let selected = candidates
            .get(selected_index)
            .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;
        for (index, candidate) in candidates.iter().enumerate() {
            if index != selected_index {
                add_source_exclusions(
                    &mut exclusions,
                    candidate,
                    classifications_by_hash,
                    EconomyCompanyExclusionReasonV1::DuplicateCatalogCompany,
                )?;
            }
        }
        let portable_company = portable_identity(&selected.company, catalog)?
            .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;
        let lot_size = selected.instrument.instrument_spec.lot_size_units().units();
        let instrument =
            create_equity_instrument_link(&portable_company, listing_game_day, lot_size)?;
        let projection_hash = compute_projection_hash(
            &portable_company,
            &instrument,
            &selected.aggregation_key,
            selected.role,
            &selected.income,
            &selected.upkeep,
            &selected.disruption,
            &selected.sources,
        )?;
        companies.push(EconomyCompanyProjectionV1 {
            company: portable_company,
            instrument,
            aggregation_key: selected.aggregation_key.clone(),
            role: selected.role,
            income: selected.income.clone(),
            upkeep: selected.upkeep.clone(),
            disruption: selected.disruption.clone(),
            sources: selected.sources.clone(),
            projection_hash,
        });
    }
    Ok((companies, exclusions))
}

fn project_group(
    group: &ProjectionGroup,
    policy: &EconomyCompanyProjectionPolicyV1,
    listing_game_day: i64,
    lot_size_units: i64,
    projections: &mut Vec<EconomyCompanyProjectionV1>,
    exclusions: &mut Vec<EconomyCompanyExclusionV1>,
) -> Result<(), EconomyCompanyProjectionErrorV1> {
    let mut all_roles = BTreeSet::new();
    for result in &group.results {
        if result.status == EconomyClassificationStatusV1::Classified {
            all_roles.insert(result.role);
        }
    }
    if all_roles.len() > 1 {
        exclude_inconsistent_roles(&group.results, policy, exclusions)?;
        return Ok(());
    }

    let mut eligible = Vec::new();
    for result in &group.results {
        match exclusion_reason(result, policy) {
            Some(reason) => exclusions.push(new_exclusion(reason, result)?),
            None => eligible.push(result),
        }
    }
    if eligible.is_empty() {
        return Ok(());
    }

    let roles: BTreeSet<EconomySectorRoleV1> = eligible.iter().map(|result| result.role).collect();
    if roles.len() != 1 {
        exclude_inconsistent_roles(&group.results, policy, exclusions)?;
        return Ok(());
    }
    let role = *roles
        .iter()
        .next()
        .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;

    let mut income = MetricAccumulator::new();
    let mut upkeep = MetricAccumulator::new();
    let mut disruption = MetricAccumulator::new();
    let mut sources = Vec::with_capacity(eligible.len());
    for result in eligible {
        income.add(result.observation.income_minor_units)?;
        upkeep.add(result.observation.upkeep_minor_units)?;
        disruption.add(result.observation.disrupted_days_milli)?;
        sources.push(EconomyCompanyProjectionSourceV1 {
            market_id: result.observation.market_id.clone(),
            classification_hash: result.classification_hash.clone(),
            kind: result.observation.kind,
            operational_evidence: result.observation.operational_evidence,
        });
    }
    sources.sort_by(|left, right| {
        compare_java_text(&left.market_id, &right.market_id)
            .then_with(|| compare_java_text(&left.classification_hash, &right.classification_hash))
    });
    let income = income.finish()?;
    let upkeep = upkeep.finish()?;
    let disruption = disruption.finish()?;
    let company = legacy_projection_company(&group.key)?;
    let instrument = create_equity_instrument_link(&company, listing_game_day, lot_size_units)?;
    let projection_hash = compute_projection_hash(
        &company,
        &instrument,
        &group.key,
        role,
        &income,
        &upkeep,
        &disruption,
        &sources,
    )?;
    projections.push(EconomyCompanyProjectionV1 {
        company,
        instrument,
        aggregation_key: group.key.clone(),
        role,
        income,
        upkeep,
        disruption,
        sources,
        projection_hash,
    });
    Ok(())
}

fn exclude_inconsistent_roles(
    results: &[EconomyCompanyProjectionClassificationFactV1],
    policy: &EconomyCompanyProjectionPolicyV1,
    exclusions: &mut Vec<EconomyCompanyExclusionV1>,
) -> Result<(), EconomyCompanyProjectionErrorV1> {
    for result in results {
        let reason = if result.status == EconomyClassificationStatusV1::Classified {
            EconomyCompanyExclusionReasonV1::InconsistentSectorRole
        } else {
            exclusion_reason(result, policy).ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?
        };
        exclusions.push(new_exclusion(reason, result)?);
    }
    Ok(())
}

fn exclusion_reason(
    result: &EconomyCompanyProjectionClassificationFactV1,
    policy: &EconomyCompanyProjectionPolicyV1,
) -> Option<EconomyCompanyExclusionReasonV1> {
    if result.status == EconomyClassificationStatusV1::Unclassified {
        return Some(EconomyCompanyExclusionReasonV1::Unclassified);
    }
    if result.status == EconomyClassificationStatusV1::Conflict {
        return Some(EconomyCompanyExclusionReasonV1::ClassificationConflict);
    }
    if !is_approved_company_sector(&result.aggregation_key.aggregation_identity) {
        return Some(EconomyCompanyExclusionReasonV1::UnsupportedSector);
    }
    if !result.observation.has_commodity_anchor {
        return Some(EconomyCompanyExclusionReasonV1::NoCommodityAnchor);
    }
    if !policy.eligible_roles.contains(&result.role) {
        return Some(EconomyCompanyExclusionReasonV1::RoleNotAdmissible);
    }
    if !policy.eligible_kinds.contains(&result.observation.kind) {
        return Some(EconomyCompanyExclusionReasonV1::NonOperatingIndustryKind);
    }
    let evidence = result.observation.operational_evidence;
    if !policy.allow_player_owned && evidence.player_owned {
        return Some(EconomyCompanyExclusionReasonV1::PlayerOwned);
    }
    if !policy.allow_non_functional && !evidence.functional {
        return Some(EconomyCompanyExclusionReasonV1::NonFunctional);
    }
    if !policy.allow_building && evidence.building {
        return Some(EconomyCompanyExclusionReasonV1::UnderConstruction);
    }
    if !policy.allow_upgrading && evidence.upgrading {
        return Some(EconomyCompanyExclusionReasonV1::Upgrading);
    }
    None
}

fn new_exclusion(
    reason: EconomyCompanyExclusionReasonV1,
    result: &EconomyCompanyProjectionClassificationFactV1,
) -> Result<EconomyCompanyExclusionV1, EconomyCompanyProjectionErrorV1> {
    let exclusion_hash = exclusion_hash(
        reason,
        &result.observation.market_id,
        &result.observation.industry_id,
        &result.classification_hash,
        &result.aggregation_key.key_hash,
    )?;
    Ok(EconomyCompanyExclusionV1 {
        reason,
        market_id: result.observation.market_id.clone(),
        industry_id: result.observation.industry_id.clone(),
        classification_hash: result.classification_hash.clone(),
        aggregation_key_hash: result.aggregation_key.key_hash.clone(),
        exclusion_hash,
    })
}

fn add_source_exclusions(
    exclusions: &mut Vec<EconomyCompanyExclusionV1>,
    projection: &EconomyCompanyProjectionV1,
    classifications_by_hash: &BTreeMap<String, &EconomyCompanyProjectionClassificationFactV1>,
    reason: EconomyCompanyExclusionReasonV1,
) -> Result<(), EconomyCompanyProjectionErrorV1> {
    for source in &projection.sources {
        let classification = classifications_by_hash
            .get(&source.classification_hash)
            .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;
        exclusions.push(new_exclusion(reason, classification)?);
    }
    Ok(())
}

fn legacy_projection_company(
    key: &EconomyCompanyProjectionAggregationKeyFactV1,
) -> Result<CompanyIdentityV1, EconomyCompanyProjectionErrorV1> {
    let short_hash = key
        .key_hash
        .get(..DISPLAY_HASH_LENGTH)
        .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;
    CompanyIdentityV1::new(
        CompanyAggregationKindV1::FactionSectorConsortium,
        key.normalized_faction_id.clone(),
        key.aggregation_identity.clone(),
        None,
        0,
        format!("sxb.company.equity.c{short_hash}"),
    )
    .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)
}

fn better_catalog_candidate(
    candidate: &EconomyCompanyProjectionV1,
    current: &EconomyCompanyProjectionV1,
) -> bool {
    let candidate_income = candidate.income.known_sum_minor_units.max(0);
    let current_income = current.income.known_sum_minor_units.max(0);
    if candidate_income != current_income {
        return candidate_income > current_income;
    }
    let company_order =
        compare_java_text(candidate.company.company_id(), current.company.company_id());
    if company_order != std::cmp::Ordering::Equal {
        return company_order == std::cmp::Ordering::Less;
    }
    compare_java_text(&candidate.projection_hash, &current.projection_hash)
        == std::cmp::Ordering::Less
}

fn better_catalog_selection(
    candidate: &EconomyCompanyCatalogSelectionFactV1,
    current: &EconomyCompanyCatalogSelectionFactV1,
) -> bool {
    let candidate_income = candidate.income_known_sum_minor_units.max(0);
    let current_income = current.income_known_sum_minor_units.max(0);
    if candidate_income != current_income {
        return candidate_income > current_income;
    }
    let company_order =
        compare_java_text(candidate.company.company_id(), current.company.company_id());
    if company_order != std::cmp::Ordering::Equal {
        return company_order == std::cmp::Ordering::Less;
    }
    compare_java_text(&candidate.projection_hash, &current.projection_hash)
        == std::cmp::Ordering::Less
}

fn portable_identity(
    identity: &CompanyIdentityV1,
    catalog: &CompanyCatalogV1,
) -> Result<Option<CompanyIdentityV1>, EconomyCompanyProjectionErrorV1> {
    if identity.aggregation_kind() == CompanyAggregationKindV1::CatalogPortableCompany {
        let Some(entry) = catalog.find_by_company_id(identity.company_id()) else {
            return Ok(None);
        };
        let origin = identity
            .catalog_origin()
            .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;
        let origin_check = CompanyCatalogOriginV1::new(
            entry.source_mod_id().to_owned(),
            entry.faction_id().to_owned(),
            entry.category_id().to_owned(),
            entry.profile_id().to_owned(),
        )
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
        let rebuilt = CompanyIdentityV1::from_catalog(
            origin_check,
            identity.normalized_sector().to_owned(),
            identity.generation(),
            identity.display_name_key().to_owned(),
        )
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
        let category = resolve_company_category(identity.normalized_sector())
            .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
        if entry.source_mod_id() != origin.source_mod_id()
            || entry.faction_id() != origin.faction_id()
            || entry.category_id() != origin.category_id()
            || entry.profile_id() != origin.profile_id()
            || entry.company_id() != rebuilt.company_id()
            || !category.eq_ignore_ascii_case(entry.category_id())
        {
            return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
        }
        return Ok(Some(identity.clone()));
    }
    if identity.aggregation_kind() != CompanyAggregationKindV1::FactionSectorConsortium
        || identity.independent_market_id().is_some()
    {
        return Ok(None);
    }
    let category = resolve_company_category(identity.normalized_sector())
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
    let Some(entry) = catalog.find_for_faction_sector(
        identity.faction_id(),
        &category,
        identity.normalized_sector(),
    ) else {
        return Ok(None);
    };
    if !identity
        .faction_id()
        .eq_ignore_ascii_case(entry.faction_id())
        || !category.eq_ignore_ascii_case(entry.category_id())
    {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    let origin = CompanyCatalogOriginV1::new(
        entry.source_mod_id().to_owned(),
        entry.faction_id().to_owned(),
        entry.category_id().to_owned(),
        entry.profile_id().to_owned(),
    )
    .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
    let rebuilt = CompanyIdentityV1::from_catalog(
        origin,
        identity.normalized_sector().to_owned(),
        identity.generation(),
        identity.display_name_key().to_owned(),
    )
    .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)?;
    if rebuilt.company_id() != entry.company_id() {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    Ok(Some(rebuilt))
}

struct MetricAccumulator {
    sum_minor_units: i64,
    source_count: i32,
    present_source_count: i32,
}

impl MetricAccumulator {
    fn new() -> Self {
        Self {
            sum_minor_units: 0,
            source_count: 0,
            present_source_count: 0,
        }
    }

    fn add(&mut self, value: Option<i64>) -> Result<(), EconomyCompanyProjectionErrorV1> {
        self.source_count = self
            .source_count
            .checked_add(1)
            .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;
        let Some(value) = value else {
            return Ok(());
        };
        self.sum_minor_units = self
            .sum_minor_units
            .checked_add(value)
            .ok_or(EconomyCompanyProjectionErrorV1::Overflow)?;
        self.present_source_count = self
            .present_source_count
            .checked_add(1)
            .ok_or(EconomyCompanyProjectionErrorV1::InvalidInput)?;
        Ok(())
    }

    fn finish(self) -> Result<EconomyMetricAggregateV1, EconomyCompanyProjectionErrorV1> {
        let aggregate_hash = metric_aggregate_hash(
            self.sum_minor_units,
            self.source_count,
            self.present_source_count,
        )?;
        Ok(EconomyMetricAggregateV1 {
            known_sum_minor_units: self.sum_minor_units,
            source_count: self.source_count,
            present_source_count: self.present_source_count,
            aggregate_hash,
        })
    }
}

fn validate_projection_input(
    input: &EconomyCompanyProjectionClassificationBatchFactV1,
) -> Result<(), EconomyCompanyProjectionErrorV1> {
    require_sha256(&input.classification_hash)?;
    let mut source_identities = BTreeSet::new();
    let mut classification_hashes = BTreeSet::new();
    for result in &input.results {
        require_sha256(&result.classification_hash)?;
        if !classification_hashes.insert(result.classification_hash.as_str()) {
            return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
        }
        require_sha256(&result.aggregation_key.key_hash)?;
        require_sha256(&result.observation.observation_hash)?;
        require_canonical_text(&result.observation.market_id, "marketId", 256)?;
        require_canonical_text(&result.observation.faction_id, "factionId", 256)?;
        require_canonical_text(
            &result.observation.normalized_faction_id,
            "normalizedFactionId",
            256,
        )?;
        require_canonical_text(&result.observation.industry_id, "industryId", 256)?;
        require_canonical_text(
            &result.observation.normalized_industry_id,
            "normalizedIndustryId",
            256,
        )?;
        if result.observation.normalized_faction_id
            != result.observation.faction_id.trim().to_lowercase()
            || result.observation.normalized_industry_id
                != result.observation.industry_id.trim().to_lowercase()
            || result.aggregation_key.normalized_faction_id
                != result.observation.normalized_faction_id
        {
            return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
        }
        require_canonical_text(
            &result.aggregation_key.faction_id,
            "aggregationKeyFactionId",
            256,
        )?;
        require_canonical_text(
            &result.aggregation_key.aggregation_identity,
            "aggregationIdentity",
            256,
        )?;
        let source_identity = (
            result.observation.market_id.clone(),
            result.observation.normalized_faction_id.clone(),
            result.observation.normalized_industry_id.clone(),
        );
        if !source_identities.insert(source_identity) {
            return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
        }
        match result.status {
            EconomyClassificationStatusV1::Classified => {
                if result.role == EconomySectorRoleV1::Unclassified
                    || result.aggregation_key.kind != EconomyAggregationKindV1::FactionSector
                    || !valid_stable_sector_syntax(&result.aggregation_key.aggregation_identity)
                {
                    return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
                }
            }
            EconomyClassificationStatusV1::Unclassified
            | EconomyClassificationStatusV1::Conflict => {
                if result.role != EconomySectorRoleV1::Unclassified
                    || result.aggregation_key.kind
                        != EconomyAggregationKindV1::FactionUnclassifiedIndustry
                    || result.aggregation_key.aggregation_identity
                        != result.observation.normalized_industry_id
                {
                    return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
                }
            }
        }
    }
    Ok(())
}

fn validate_projection_coverage(
    input: &EconomyCompanyProjectionClassificationBatchFactV1,
    companies: &[EconomyCompanyProjectionV1],
    exclusions: &[EconomyCompanyExclusionV1],
) -> Result<(), EconomyCompanyProjectionErrorV1> {
    let mut expected: Vec<&str> = input
        .results
        .iter()
        .map(|result| result.classification_hash.as_str())
        .collect();
    let mut accounted: Vec<&str> = exclusions
        .iter()
        .map(|exclusion| exclusion.classification_hash.as_str())
        .collect();
    for company in companies {
        accounted.extend(
            company
                .sources
                .iter()
                .map(|source| source.classification_hash.as_str()),
        );
    }
    expected.sort_unstable();
    accounted.sort_unstable();
    if expected != accounted {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    Ok(())
}

fn projection_policy_hash(
    policy_version: &str,
    eligible_roles: &[EconomySectorRoleV1],
    eligible_kinds: &[EconomyIndustryKindV1],
    allow_player_owned: bool,
    allow_non_functional: bool,
    allow_building: bool,
    allow_upgrading: bool,
) -> Result<String, EconomyCompanyProjectionErrorV1> {
    let mut writer = writer(EQUITY_POLICY_DOMAIN)?;
    write_text(&mut writer, policy_version)?;
    for role in eligible_roles {
        write_text(&mut writer, role.as_str())?;
    }
    write_text(&mut writer, &eligible_roles.len().to_string())?;
    for kind in eligible_kinds {
        write_text(&mut writer, kind.persisted_name())?;
    }
    write_text(&mut writer, &eligible_kinds.len().to_string())?;
    for value in [
        allow_player_owned,
        allow_non_functional,
        allow_building,
        allow_upgrading,
    ] {
        write_text(&mut writer, boolean_text(value))?;
    }
    Ok(writer.finish_hex())
}

fn metric_aggregate_hash(
    known_sum_minor_units: i64,
    source_count: i32,
    present_source_count: i32,
) -> Result<String, EconomyCompanyProjectionErrorV1> {
    let mut writer = writer(EQUITY_METRIC_DOMAIN)?;
    write_text(&mut writer, &known_sum_minor_units.to_string())?;
    write_text(&mut writer, &source_count.to_string())?;
    write_text(&mut writer, &present_source_count.to_string())?;
    Ok(writer.finish_hex())
}

fn exclusion_hash(
    reason: EconomyCompanyExclusionReasonV1,
    market_id: &str,
    industry_id: &str,
    classification_hash: &str,
    aggregation_key_hash: &str,
) -> Result<String, EconomyCompanyProjectionErrorV1> {
    let mut writer = writer(EQUITY_EXCLUSION_DOMAIN)?;
    for value in [
        reason.persisted_name(),
        market_id,
        industry_id,
        classification_hash,
        aggregation_key_hash,
    ] {
        write_text(&mut writer, value)?;
    }
    Ok(writer.finish_hex())
}

#[allow(clippy::too_many_arguments)]
fn compute_projection_hash(
    company: &CompanyIdentityV1,
    instrument: &EquityInstrumentLinkV1,
    aggregation_key: &EconomyCompanyProjectionAggregationKeyFactV1,
    role: EconomySectorRoleV1,
    income: &EconomyMetricAggregateV1,
    upkeep: &EconomyMetricAggregateV1,
    disruption: &EconomyMetricAggregateV1,
    sources: &[EconomyCompanyProjectionSourceV1],
) -> Result<String, EconomyCompanyProjectionErrorV1> {
    let mut writer = writer(EQUITY_PROJECTION_DOMAIN)?;
    for value in [
        company.company_id().to_owned(),
        company.generation().to_string(),
        instrument.link_hash.clone(),
        aggregation_key.key_hash.clone(),
        role.as_str().to_owned(),
        income.aggregate_hash.clone(),
        upkeep.aggregate_hash.clone(),
        disruption.aggregate_hash.clone(),
        sources.len().to_string(),
    ] {
        write_text(&mut writer, &value)?;
    }
    for source in sources {
        for value in [
            source.market_id.as_str(),
            source.classification_hash.as_str(),
            source.kind.persisted_name(),
            boolean_text(source.operational_evidence.player_owned),
            boolean_text(source.operational_evidence.functional),
            boolean_text(source.operational_evidence.disrupted),
            boolean_text(source.operational_evidence.building),
            boolean_text(source.operational_evidence.upgrading),
        ] {
            write_text(&mut writer, value)?;
        }
    }
    Ok(writer.finish_hex())
}

fn projection_batch_hash(
    input_classification_hash: &str,
    input_classification_count: i32,
    policy_hash: &str,
    companies: &[EconomyCompanyProjectionV1],
    exclusions: &[EconomyCompanyExclusionV1],
) -> Result<String, EconomyCompanyProjectionErrorV1> {
    let mut writer = writer(EQUITY_BATCH_DOMAIN)?;
    for value in [
        input_classification_hash.to_owned(),
        input_classification_count.to_string(),
        policy_hash.to_owned(),
        companies.len().to_string(),
    ] {
        write_text(&mut writer, &value)?;
    }
    for company in companies {
        write_text(&mut writer, &company.projection_hash)?;
    }
    write_text(&mut writer, &exclusions.len().to_string())?;
    for exclusion in exclusions {
        write_text(&mut writer, &exclusion.exclusion_hash)?;
    }
    Ok(writer.finish_hex())
}

fn equity_link_hash(
    company_id: &str,
    generation: u64,
    instrument_id: &str,
    instrument_spec_hash: &str,
    listing_game_day: i64,
) -> Result<String, EconomyCompanyProjectionErrorV1> {
    let mut writer = writer(EQUITY_LINK_DOMAIN)?;
    for value in [
        company_id.to_owned(),
        generation.to_string(),
        instrument_id.to_owned(),
        instrument_spec_hash.to_owned(),
        listing_game_day.to_string(),
    ] {
        write_text(&mut writer, &value)?;
    }
    Ok(writer.finish_hex())
}

pub(crate) fn equity_instrument_id(
    company_id: &str,
) -> Result<String, EconomyCompanyProjectionErrorV1> {
    require_visible_ascii(company_id, "companyId", 192)?;
    let prefix: String = company_id.chars().take(61).collect();
    Ok(format!("eq.{prefix}"))
}

fn instrument_code(company: &CompanyIdentityV1) -> Result<String, EconomyCompanyProjectionErrorV1> {
    let mut normalized = String::new();
    for character in company.normalized_sector().chars() {
        let upper = character.to_ascii_uppercase();
        if upper.is_ascii_uppercase() || upper.is_ascii_digit() {
            normalized.push(upper);
            if normalized.len() == MAX_SECTOR_CODE_LENGTH {
                break;
            }
        }
    }
    if normalized.is_empty()
        || !normalized
            .as_bytes()
            .first()
            .is_some_and(u8::is_ascii_uppercase)
    {
        normalized.insert(0, 'S');
        if normalized.len() > MAX_SECTOR_CODE_LENGTH {
            normalized.truncate(MAX_SECTOR_CODE_LENGTH);
        }
    }
    let suffix: String = company
        .company_id()
        .chars()
        .take(4)
        .map(|character| character.to_ascii_uppercase())
        .collect();
    if suffix.chars().count() != 4 {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    Ok(format!("{normalized}-{suffix}"))
}

fn instrument_display_name_key(company: &CompanyIdentityV1) -> String {
    if company.aggregation_kind() == CompanyAggregationKindV1::CatalogPortableCompany {
        format!(
            "sxb.company.equity.{}",
            company.company_id().replace('.', "_")
        )
    } else {
        let short_hash: String = company
            .company_id()
            .chars()
            .take(DISPLAY_HASH_LENGTH)
            .collect();
        format!("sxb.company.equity.c{short_hash}")
    }
}

fn writer(domain: &str) -> Result<CanonicalWriter, EconomyCompanyProjectionErrorV1> {
    CanonicalWriter::new(domain).map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)
}

fn write_text(
    writer: &mut CanonicalWriter,
    value: &str,
) -> Result<(), EconomyCompanyProjectionErrorV1> {
    writer
        .text(value)
        .map_err(|_| EconomyCompanyProjectionErrorV1::InvalidInput)
}

fn boolean_text(value: bool) -> &'static str {
    if value {
        "true"
    } else {
        "false"
    }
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

fn require_sha256(value: &str) -> Result<(), EconomyCompanyProjectionErrorV1> {
    if value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        Ok(())
    } else {
        Err(EconomyCompanyProjectionErrorV1::InvalidInput)
    }
}

fn require_canonical_text(
    value: &str,
    _label: &str,
    maximum_utf16: usize,
) -> Result<(), EconomyCompanyProjectionErrorV1> {
    if value.is_empty()
        || value != value.trim()
        || value.encode_utf16().count() > maximum_utf16
        || value.chars().any(char::is_control)
    {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    Ok(())
}

fn required_trimmed_text(
    value: &str,
    _label: &str,
    maximum_utf16: usize,
) -> Result<String, EconomyCompanyProjectionErrorV1> {
    let trimmed = value.trim();
    if trimmed.is_empty()
        || trimmed.encode_utf16().count() > maximum_utf16
        || trimmed.chars().any(char::is_control)
    {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    Ok(trimmed.to_owned())
}

fn require_visible_ascii(
    value: &str,
    _label: &str,
    maximum: usize,
) -> Result<(), EconomyCompanyProjectionErrorV1> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(EconomyCompanyProjectionErrorV1::InvalidInput);
    }
    Ok(())
}

fn valid_stable_sector_syntax(value: &str) -> bool {
    let mut bytes = value.bytes();
    let Some(first) = bytes.next() else {
        return false;
    };
    value.len() <= 128
        && first.is_ascii_lowercase()
        && bytes.all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(byte, b'_' | b'.' | b':' | b'-')
        })
}

#[cfg(test)]
mod tests {
    use super::{
        canonicalize_economy_company_projection_policy, create_catalog_equity_instrument_link,
        project_economy_company_batch, project_economy_company_batch_with_mobile_adjustments,
        select_unique_catalog_company_indices, EconomyCompanyCatalogSelectionFactV1,
        EconomyCompanyExclusionV1, EconomyCompanyMobileIncomeAdjustmentFactV1,
        EconomyCompanyProjectionAggregationKeyFactV1,
        EconomyCompanyProjectionClassificationBatchFactV1,
        EconomyCompanyProjectionClassificationFactV1, EconomyCompanyProjectionErrorV1,
        EconomyCompanyProjectionObservationFactV1,
        EconomyCompanyProjectionOperationalEvidenceFactV1, EconomyCompanyProjectionPolicyFactV1,
        EconomyIndustryKindV1,
    };
    use crate::economy_sector_classifier::{
        EconomyAggregationKindV1, EconomyClassificationStatusV1, EconomySectorRoleV1,
    };
    use sxb_corporate::{mobile_income_cap_for_fixed, CompanyCatalogEntryV1, CompanyIdentityV1};

    const FIXTURE: &str =
        include_str!("../../../fixtures/equity/economy-company-projection-v1.properties");

    fn value(key: &str) -> Result<&'static str, String> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}"))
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
            eligible_kinds: vec![EconomyIndustryKindV1::Industry],
            allow_player_owned: true,
            allow_non_functional: false,
            allow_building: false,
            allow_upgrading: false,
        }
    }

    fn no_player_policy() -> EconomyCompanyProjectionPolicyFactV1 {
        let mut policy = default_policy();
        policy.policy_version = "test-no-player-owned".to_owned();
        policy.allow_player_owned = false;
        policy
    }

    fn npc_operating() -> EconomyCompanyProjectionOperationalEvidenceFactV1 {
        EconomyCompanyProjectionOperationalEvidenceFactV1 {
            player_owned: false,
            functional: true,
            disrupted: false,
            building: false,
            upgrading: false,
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn fact(
        observation_hash: &str,
        key_hash: &str,
        classification_hash: &str,
        status: EconomyClassificationStatusV1,
        role: EconomySectorRoleV1,
        aggregation_kind: EconomyAggregationKindV1,
        faction_id: &str,
        aggregation_identity: &str,
        market_id: &str,
        industry_id: &str,
        kind: EconomyIndustryKindV1,
        evidence: EconomyCompanyProjectionOperationalEvidenceFactV1,
        income: Option<i64>,
        upkeep: Option<i64>,
        disruption: Option<i64>,
    ) -> EconomyCompanyProjectionClassificationFactV1 {
        let normalized_faction = faction_id.to_lowercase();
        let normalized_industry = industry_id.to_lowercase();
        EconomyCompanyProjectionClassificationFactV1 {
            classification_hash: classification_hash.to_owned(),
            status,
            role,
            aggregation_key: EconomyCompanyProjectionAggregationKeyFactV1 {
                kind: aggregation_kind,
                faction_id: faction_id.to_owned(),
                normalized_faction_id: normalized_faction.clone(),
                aggregation_identity: aggregation_identity.to_owned(),
                key_hash: key_hash.to_owned(),
            },
            observation: EconomyCompanyProjectionObservationFactV1 {
                market_id: market_id.to_owned(),
                faction_id: faction_id.to_owned(),
                normalized_faction_id: normalized_faction,
                industry_id: industry_id.to_owned(),
                normalized_industry_id: normalized_industry,
                source_quantity: None,
                kind,
                operational_evidence: evidence,
                income_minor_units: income,
                upkeep_minor_units: upkeep,
                disrupted_days_milli: disruption,
                has_commodity_anchor: true,
                observation_hash: observation_hash.to_owned(),
            },
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn classified(
        observation_hash: &str,
        key_hash: &str,
        classification_hash: &str,
        role: EconomySectorRoleV1,
        faction_id: &str,
        sector: &str,
        market_id: &str,
        industry_id: &str,
        kind: EconomyIndustryKindV1,
        evidence: EconomyCompanyProjectionOperationalEvidenceFactV1,
        income: Option<i64>,
        upkeep: Option<i64>,
        disruption: Option<i64>,
    ) -> EconomyCompanyProjectionClassificationFactV1 {
        fact(
            observation_hash,
            key_hash,
            classification_hash,
            EconomyClassificationStatusV1::Classified,
            role,
            EconomyAggregationKindV1::FactionSector,
            faction_id,
            sector,
            market_id,
            industry_id,
            kind,
            evidence,
            income,
            upkeep,
            disruption,
        )
    }

    fn aggregate_results() -> Vec<EconomyCompanyProjectionClassificationFactV1> {
        vec![
            classified(
                "20cf500e45af506b9290f02153f54e7c179181df95f76472e7b2d6acff75eedf",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "db5e7177032cc7c5b0e558c3fca328f7a62a7cddaf2e3687b0ab6937661ef80c",
                EconomySectorRoleV1::Manufacturing,
                "Hegemony",
                "manufacturing",
                "market-a",
                "heavy-industry",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                Some(100),
                Some(20),
                Some(0),
            ),
            classified(
                "f4ae895123d72c305606c802082de9f63bccf357601837dd82686d4735ad8f48",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "fe0c92648083c5d8a32dfca080995c3a772139ef39b6071a2493c7839202481e",
                EconomySectorRoleV1::Manufacturing,
                "Hegemony",
                "manufacturing",
                "market-b",
                "orbital-works",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                Some(250),
                None,
                Some(500),
            ),
            classified(
                "f207ba47b618e0fa530217cf1a771280a0b1525b9b325f501b53d8fb7705ca3d",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "83a9a8e535ffd11068d9fb17d7e7fe08e83c523b05be37577d83eb76396a5c48",
                EconomySectorRoleV1::Manufacturing,
                "Hegemony",
                "manufacturing",
                "market-c",
                "station-structure",
                EconomyIndustryKindV1::Structure,
                npc_operating(),
                Some(999),
                Some(999),
                Some(999),
            ),
            fact(
                "2333b8ae3dfe2a19b2512f7317f53b83df2c3509d1705a9565d4e9b03a17b26a",
                "139df5eb498fb2048c718eb059ad15eea1eb64b5b63d11e3535c5a8f5f2bdf03",
                "30b8d2ce3eb50c60f0d01542347b5d5486298c954eb7f12e0f177bbc67bc3949",
                EconomyClassificationStatusV1::Unclassified,
                EconomySectorRoleV1::Unclassified,
                EconomyAggregationKindV1::FactionUnclassifiedIndustry,
                "Hegemony",
                "unknown-workshop",
                "market-d",
                "unknown-workshop",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                None,
                None,
                None,
            ),
        ]
    }

    fn catalog_entry() -> Result<CompanyCatalogEntryV1, String> {
        CompanyCatalogEntryV1::new(
            value("Catalog.CompanyId")?.to_owned(),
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
        .map_err(|_| "catalog entry".to_owned())
    }

    fn missing_catalog_entry() -> Result<CompanyCatalogEntryV1, String> {
        CompanyCatalogEntryV1::new(
            "company.v1.441a8788b647d6c023660cc4c3ec4b0c685a935d19fed2b876b513950bd15b77"
                .to_owned(),
            "company.persean.civil_group".to_owned(),
            "vanilla".to_owned(),
            "persean".to_owned(),
            "civil".to_owned(),
            "测试公司".to_owned(),
            "Test Company".to_owned(),
            "TST".to_owned(),
            "MANUAL".to_owned(),
            "PUBLIC".to_owned(),
        )
        .map_err(|_| "missing catalog entry".to_owned())
    }

    fn exclusion_text(exclusion: &EconomyCompanyExclusionV1) -> String {
        format!(
            "{}|{}|{}",
            exclusion.reason.persisted_name(),
            exclusion.market_id,
            exclusion.exclusion_hash
        )
    }

    #[test]
    fn default_policy_hash_matches_frozen_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let policy = canonicalize_economy_company_projection_policy(&default_policy())?;
        assert_eq!(value("DefaultPolicyHash")?, policy.policy_hash());
        assert_eq!(7, policy.eligible_roles().len());
        assert_eq!(&[EconomyIndustryKindV1::Industry], policy.eligible_kinds());
        Ok(())
    }

    #[test]
    fn aggregate_projection_matches_frozen_fixture_and_is_order_independent(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut results = aggregate_results();
        let input = EconomyCompanyProjectionClassificationBatchFactV1 {
            classification_hash: value("Aggregate.InputHash")?.to_owned(),
            results: results.clone(),
        };
        let batch = project_economy_company_batch(&input, &default_policy(), &[], 12, 1)?;
        assert_eq!(
            value("Aggregate.InputHash")?,
            batch.input_classification_hash
        );
        assert_eq!(value("Aggregate.BatchHash")?, batch.projection_batch_hash);
        assert_eq!(1, batch.companies.len());
        assert_eq!(2, batch.exclusions.len());
        let company = batch
            .companies
            .first()
            .ok_or("aggregate company is missing")?;
        assert_eq!(value("Aggregate.CompanyId")?, company.company.company_id());
        assert_eq!(
            value("Aggregate.InstrumentId")?,
            company.instrument.instrument_spec.instrument_id()
        );
        assert_eq!(
            value("Aggregate.Code")?,
            company.instrument.instrument_spec.code()
        );
        assert_eq!(
            value("Aggregate.SpecHash")?,
            company.instrument.instrument_spec.instrument_spec_hash()
        );
        assert_eq!(value("Aggregate.LinkHash")?, company.instrument.link_hash);
        assert_eq!(
            value("Aggregate.IncomeHash")?,
            company.income.aggregate_hash
        );
        assert_eq!(
            value("Aggregate.UpkeepHash")?,
            company.upkeep.aggregate_hash
        );
        assert_eq!(
            value("Aggregate.DisruptionHash")?,
            company.disruption.aggregate_hash
        );
        assert_eq!(value("Aggregate.ProjectionHash")?, company.projection_hash);
        assert_eq!(
            value("Aggregate.IncomeSum")?.parse::<i64>()?,
            company.income.known_sum_minor_units
        );
        assert_eq!(
            value("Aggregate.IncomePresent")?.parse::<i32>()?,
            company.income.present_source_count
        );
        assert_eq!(
            value("Aggregate.UpkeepSum")?.parse::<i64>()?,
            company.upkeep.known_sum_minor_units
        );
        assert_eq!(
            value("Aggregate.UpkeepPresent")?.parse::<i32>()?,
            company.upkeep.present_source_count
        );
        assert_eq!(
            value("Aggregate.DisruptionSum")?.parse::<i64>()?,
            company.disruption.known_sum_minor_units
        );
        assert_eq!(
            value("Aggregate.DisruptionPresent")?.parse::<i32>()?,
            company.disruption.present_source_count
        );
        assert_eq!(
            value("Aggregate.Exclusion0")?,
            exclusion_text(batch.exclusions.first().ok_or("exclusion missing")?)
        );
        assert_eq!(
            value("Aggregate.Exclusion1")?,
            exclusion_text(batch.exclusions.get(1).ok_or("second exclusion missing")?)
        );

        results.reverse();
        let reversed = project_economy_company_batch(
            &EconomyCompanyProjectionClassificationBatchFactV1 {
                classification_hash: value("Aggregate.InputHash")?.to_owned(),
                results,
            },
            &default_policy(),
            &[],
            12,
            1,
        )?;
        assert_eq!(batch.projection_batch_hash, reversed.projection_batch_hash);
        Ok(())
    }

    #[test]
    fn mobile_income_adjustment_is_capped_and_changes_only_existing_projection(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let input = EconomyCompanyProjectionClassificationBatchFactV1 {
            classification_hash: value("Aggregate.InputHash")?.to_owned(),
            results: aggregate_results(),
        };
        let base = project_economy_company_batch(&input, &default_policy(), &[], 12, 1)?;
        let company = base
            .companies
            .first()
            .ok_or("aggregate company is missing")?;
        let company_id = company.company.company_id().to_owned();
        let fixed_income = company.income.known_sum_minor_units;
        let requested = fixed_income.saturating_mul(4);
        let adjusted = project_economy_company_batch_with_mobile_adjustments(
            &input,
            &default_policy(),
            &[],
            12,
            1,
            &[
                EconomyCompanyMobileIncomeAdjustmentFactV1 {
                    company_id: company_id.clone(),
                    extra_income_minor_units: requested,
                },
                EconomyCompanyMobileIncomeAdjustmentFactV1 {
                    company_id: "unmatched-company".to_owned(),
                    extra_income_minor_units: i64::MAX,
                },
            ],
        )?;
        let adjusted_company = adjusted
            .companies
            .iter()
            .find(|projection| projection.company.company_id() == company_id)
            .ok_or("adjusted aggregate company is missing")?;
        assert_eq!(
            fixed_income + mobile_income_cap_for_fixed(fixed_income),
            adjusted_company.income.known_sum_minor_units
        );
        assert_eq!(
            company.income.source_count,
            adjusted_company.income.source_count
        );
        assert_eq!(
            company.income.present_source_count,
            adjusted_company.income.present_source_count
        );
        assert_ne!(company.projection_hash, adjusted_company.projection_hash);
        assert_ne!(base.projection_batch_hash, adjusted.projection_batch_hash);
        assert_eq!(base.companies.len(), adjusted.companies.len());
        assert_eq!(base.exclusions, adjusted.exclusions);
        Ok(())
    }

    #[test]
    fn eligibility_and_role_conflict_match_frozen_fixture() -> Result<(), Box<dyn std::error::Error>>
    {
        let exclusions = [
            classified(
                "846f7d7b19b8265b16b21db1bf5fd276bb2cee40efad16883b53a929e766afc7",
                "ed4019197b55113f4341d83f7c83cbe790d6ab2931f13f1ca42180667780128c",
                "c37f69fc840d04d09377cb82a75f2cae6973cdec9c1e0158a85f16d6206c1577",
                EconomySectorRoleV1::Defense,
                "hegemony",
                "defense",
                "market-a",
                "patrol-hq",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                Some(10),
                Some(5),
                Some(0),
            ),
            classified(
                "72cb195d4db15873984b7dcbfb9bcef932b8721e32d2c78048f7ccd4a307bd89",
                "5083f5e1a943e2eea91c74a82204bf7ec9749283723ac3a5c09dcd93bc68d7d7",
                "042ef1a9f3e93042582b45e1abfa4e3f7248f39bec6da2b49765ec3f84cb955d",
                EconomySectorRoleV1::Processing,
                "hegemony",
                "refining",
                "market-b",
                "refinery-structure",
                EconomyIndustryKindV1::Structure,
                npc_operating(),
                Some(10),
                Some(5),
                Some(0),
            ),
            fact(
                "d0f479a69c1e73c59900c10987b3b84df386735dc2524e425d5228de8c978c34",
                "77d737b45a8d12d50f2e719918a89c612ef633b21dc220fc3c78f29101d6046f",
                "1aec57fa294a23a443f4496e388af5a8dd164379678eaad682375b4d474975ae",
                EconomyClassificationStatusV1::Conflict,
                EconomySectorRoleV1::Unclassified,
                EconomyAggregationKindV1::FactionUnclassifiedIndustry,
                "hegemony",
                "ambiguous-industry",
                "market-c",
                "ambiguous-industry",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                None,
                None,
                None,
            ),
        ];
        let batch = project_economy_company_batch(
            &EconomyCompanyProjectionClassificationBatchFactV1 {
                classification_hash: value("Exclusions.InputHash")?.to_owned(),
                results: exclusions.to_vec(),
            },
            &default_policy(),
            &[],
            12,
            1,
        )?;
        assert_eq!(value("Exclusions.BatchHash")?, batch.projection_batch_hash);
        assert_eq!(
            value("Exclusions.Reason0")?,
            exclusion_text(batch.exclusions.first().ok_or("reason0 missing")?)
        );
        assert_eq!(
            value("Exclusions.Reason1")?,
            exclusion_text(batch.exclusions.get(1).ok_or("reason1 missing")?)
        );
        assert_eq!(
            value("Exclusions.Reason2")?,
            exclusion_text(batch.exclusions.get(2).ok_or("reason2 missing")?)
        );

        let roles = [
            classified(
                "515c44272134c71a6ce5d903e1ce6e043c332b131635b849e5772988c2d9912d",
                "d131fc716ff6bc2231f1e70a9077f2918489718c108ecc45eb930c2878fef9ca",
                "e739d319f2892cd23c05604b5b83a428404fb561865385956c9c0ca485d81a2c",
                EconomySectorRoleV1::Manufacturing,
                "hegemony",
                "mixed",
                "market-a",
                "factory",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                Some(10),
                Some(5),
                Some(0),
            ),
            classified(
                "fe9e25969fc5e23d077055f4cdf9a615e8b9b698913d28986c2dc6181812c301",
                "d131fc716ff6bc2231f1e70a9077f2918489718c108ecc45eb930c2878fef9ca",
                "bbc4520bbb47f6d83845a8dce1df4b0b15c99a9961fd884e21e6ea5678e7dc3b",
                EconomySectorRoleV1::Defense,
                "hegemony",
                "mixed",
                "market-b",
                "fortress",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                Some(20),
                Some(7),
                Some(0),
            ),
        ];
        let conflict = project_economy_company_batch(
            &EconomyCompanyProjectionClassificationBatchFactV1 {
                classification_hash: value("RoleConflict.InputHash")?.to_owned(),
                results: roles.to_vec(),
            },
            &default_policy(),
            &[],
            12,
            1,
        )?;
        assert_eq!(
            value("RoleConflict.BatchHash")?,
            conflict.projection_batch_hash
        );
        assert_eq!(
            value("RoleConflict.Exclusion0")?,
            exclusion_text(
                conflict
                    .exclusions
                    .first()
                    .ok_or("role exclusion0 missing")?
            )
        );
        assert_eq!(
            value("RoleConflict.Exclusion1")?,
            exclusion_text(
                conflict
                    .exclusions
                    .get(1)
                    .ok_or("role exclusion1 missing")?
            )
        );
        Ok(())
    }

    #[test]
    fn player_owned_policy_and_operational_exclusions_match_frozen_fixture(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let player_owned = EconomyCompanyProjectionOperationalEvidenceFactV1 {
            player_owned: true,
            functional: true,
            disrupted: false,
            building: false,
            upgrading: false,
        };
        let results = [
            classified(
                "4c9d6e7bc123a75f748b4e15003e449b00791e3f0e23995a99c95f6e0083e145",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "2e6dd3773d685056920a6c31a71f240ac0efb07e5578490234791623b72c9e86",
                EconomySectorRoleV1::Manufacturing,
                "hegemony",
                "manufacturing",
                "player-market",
                "player-industry",
                EconomyIndustryKindV1::Industry,
                player_owned,
                Some(100),
                Some(20),
                Some(0),
            ),
            classified(
                "9d94a5464c789bc46d08ca23bcab68332549db5542920d17a247a1cc8efe2f20",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "1177405c5e8ab9eddf83b6a42565d16218f2c097948ff34f5f7217d17c11cc59",
                EconomySectorRoleV1::Manufacturing,
                "hegemony",
                "manufacturing",
                "market-b",
                "stopped-industry",
                EconomyIndustryKindV1::Industry,
                EconomyCompanyProjectionOperationalEvidenceFactV1 {
                    player_owned: false,
                    functional: false,
                    disrupted: false,
                    building: false,
                    upgrading: false,
                },
                Some(100),
                Some(20),
                Some(0),
            ),
            classified(
                "03cd433f5dc0d9d80961935301e0d8f95e02d018c03d2915369f2f193dcb9879",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "1afbd2cd99401a3e3bdf3dd33e264428630f72fa6630f6c2d799bb5aaea4ac15",
                EconomySectorRoleV1::Manufacturing,
                "hegemony",
                "manufacturing",
                "market-c",
                "building-industry",
                EconomyIndustryKindV1::Industry,
                EconomyCompanyProjectionOperationalEvidenceFactV1 {
                    player_owned: false,
                    functional: true,
                    disrupted: false,
                    building: true,
                    upgrading: false,
                },
                Some(100),
                Some(20),
                Some(0),
            ),
            classified(
                "d304d6a92e8fc2833624a363da0a13119eb6e6fc83af0027e9a157f10bc3fd5b",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "7af558159e4b2bacebc50e1a08a26317ca70889eb2e1bb4a191b38713b245d5f",
                EconomySectorRoleV1::Manufacturing,
                "hegemony",
                "manufacturing",
                "market-d",
                "upgrading-industry",
                EconomyIndustryKindV1::Industry,
                EconomyCompanyProjectionOperationalEvidenceFactV1 {
                    player_owned: false,
                    functional: true,
                    disrupted: false,
                    building: false,
                    upgrading: true,
                },
                Some(100),
                Some(20),
                Some(0),
            ),
        ];
        let batch = project_economy_company_batch(
            &EconomyCompanyProjectionClassificationBatchFactV1 {
                classification_hash: value("PlayerOwnedDefault.InputHash")?.to_owned(),
                results: results.to_vec(),
            },
            &default_policy(),
            &[],
            12,
            1,
        )?;
        assert_eq!(
            value("PlayerOwnedDefault.BatchHash")?,
            batch.projection_batch_hash
        );
        assert_eq!(1, batch.companies.len());
        assert_eq!(
            value("PlayerOwnedDefault.ProjectionHash")?,
            batch.companies[0].projection_hash
        );
        assert_eq!(
            value("PlayerOwnedDefault.Exclusion0")?,
            exclusion_text(
                batch
                    .exclusions
                    .first()
                    .ok_or("nonfunctional exclusion missing")?
            )
        );
        assert_eq!(
            value("PlayerOwnedDefault.Exclusion1")?,
            exclusion_text(
                batch
                    .exclusions
                    .get(1)
                    .ok_or("building exclusion missing")?
            )
        );
        assert_eq!(
            value("PlayerOwnedDefault.Exclusion2")?,
            exclusion_text(
                batch
                    .exclusions
                    .get(2)
                    .ok_or("upgrading exclusion missing")?
            )
        );

        let denied = project_economy_company_batch(
            &EconomyCompanyProjectionClassificationBatchFactV1 {
                classification_hash: value("PlayerOwnedDenied.InputHash")?.to_owned(),
                results: vec![results[0].clone()],
            },
            &no_player_policy(),
            &[],
            12,
            1,
        )?;
        assert_eq!(
            value("PlayerOwnedDenied.PolicyHash")?,
            denied.policy.policy_hash()
        );
        assert_eq!(
            value("PlayerOwnedDenied.BatchHash")?,
            denied.projection_batch_hash
        );
        assert_eq!(
            value("PlayerOwnedDenied.Exclusion0")?,
            exclusion_text(
                denied
                    .exclusions
                    .first()
                    .ok_or("player exclusion missing")?
            )
        );
        Ok(())
    }

    #[test]
    fn catalog_preference_duplicates_tie_and_missing_entry_match_frozen_fixture(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let catalog = [catalog_entry()?];
        let preference = [
            classified(
                "c7410316a213130de7c149c7eb64db19e1bd2952a83e5e1b6e29bfe57f3c7b3d",
                "302df5584976113b83fa8012ca7862c3941fb8d89d49b9d43bedc7c67efd1911",
                "e2a062ec4b232117c7e0736b3e1cb8fad06bf2f7a7939e2ea8232b11e4232275",
                EconomySectorRoleV1::Manufacturing,
                "hegemony",
                "heavy_industry",
                "market-a",
                "heavy-industry",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                Some(360_000),
                Some(120_000),
                Some(0),
            ),
            classified(
                "a3f56ba7fabde5468b9ffad84627171ce2488bfe718e631f25ae18ec3d57bdd3",
                "ed4019197b55113f4341d83f7c83cbe790d6ab2931f13f1ca42180667780128c",
                "cfc106c37abbd4c2e244df59f214a7af75a69b54716c181d6afbd527bad08686",
                EconomySectorRoleV1::Manufacturing,
                "hegemony",
                "defense",
                "market-b",
                "patrol-hq",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                Some(480_000),
                Some(160_000),
                Some(0),
            ),
        ];
        let batch = project_economy_company_batch(
            &EconomyCompanyProjectionClassificationBatchFactV1 {
                classification_hash: value("Catalog.InputHash")?.to_owned(),
                results: preference.to_vec(),
            },
            &default_policy(),
            &catalog,
            12,
            1,
        )?;
        assert_eq!(value("Catalog.BatchHash")?, batch.projection_batch_hash);
        let company = batch.companies.first().ok_or("catalog company missing")?;
        assert_eq!(value("Catalog.CompanyId")?, company.company.company_id());
        assert_eq!("defense", company.company.normalized_sector());
        assert_eq!(
            value("Catalog.InstrumentId")?,
            company.instrument.instrument_spec.instrument_id()
        );
        assert_eq!(
            value("Catalog.Code")?,
            company.instrument.instrument_spec.code()
        );
        assert_eq!(
            value("Catalog.SpecHash")?,
            company.instrument.instrument_spec.instrument_spec_hash()
        );
        assert_eq!(value("Catalog.LinkHash")?, company.instrument.link_hash);
        assert_eq!(value("Catalog.ProjectionHash")?, company.projection_hash);
        assert_eq!(
            value("Catalog.DuplicateExclusion")?,
            exclusion_text(
                batch
                    .exclusions
                    .first()
                    .ok_or("duplicate exclusion missing")?
            )
        );

        let tie_results = [
            classified(
                "63b759b49e4a5129b7723e36fa294fe728d32e1df74cea7fe77b45d8e7d2f763",
                "302df5584976113b83fa8012ca7862c3941fb8d89d49b9d43bedc7c67efd1911",
                "298602eea200e1f1e911e2477245df2cace13dcca45c2c16e2f5f706503fabc4",
                EconomySectorRoleV1::Manufacturing,
                "hegemony",
                "heavy_industry",
                "market-a",
                "heavy-industry",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                Some(420_000),
                Some(120_000),
                Some(0),
            ),
            classified(
                "ea9cc53e13172265ba3346a104840078270d3984e25b6ed16a926673437f564c",
                "ed4019197b55113f4341d83f7c83cbe790d6ab2931f13f1ca42180667780128c",
                "e74febb53b6c431b21b81c6c0c701399c7bbb87c31a679aab909ee2fd49d673c",
                EconomySectorRoleV1::Manufacturing,
                "hegemony",
                "defense",
                "market-b",
                "patrol-hq",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                Some(420_000),
                Some(160_000),
                Some(0),
            ),
        ];
        let tie_input = EconomyCompanyProjectionClassificationBatchFactV1 {
            classification_hash: value("CatalogTie.InputHash")?.to_owned(),
            results: tie_results.to_vec(),
        };
        let tie = project_economy_company_batch(&tie_input, &default_policy(), &catalog, 12, 1)?;
        assert_eq!(value("CatalogTie.BatchHash")?, tie.projection_batch_hash);
        let tie_company = tie.companies.first().ok_or("catalog tie company missing")?;
        assert_eq!("defense", tie_company.company.normalized_sector());
        assert_eq!(
            value("CatalogTie.ProjectionHash")?,
            tie_company.projection_hash
        );
        assert_eq!(
            value("CatalogTie.DuplicateExclusion")?,
            exclusion_text(tie.exclusions.first().ok_or("tie duplicate missing")?)
        );

        let legacy = project_economy_company_batch(&tie_input, &default_policy(), &[], 12, 1)?;
        let selection_facts: Vec<EconomyCompanyCatalogSelectionFactV1> = legacy
            .companies
            .iter()
            .map(|projection| EconomyCompanyCatalogSelectionFactV1 {
                company: projection.company.clone(),
                income_known_sum_minor_units: projection.income.known_sum_minor_units,
                projection_hash: projection.projection_hash.clone(),
            })
            .collect();
        let selected = select_unique_catalog_company_indices(&selection_facts, &catalog)?;
        let selected_index = *selected.first().ok_or("single selected company missing")?;
        let selected_company = legacy
            .companies
            .get(selected_index)
            .ok_or("selected company missing")?;
        assert_eq!("defense", selected_company.company.normalized_sector());
        let linked =
            create_catalog_equity_instrument_link(&selected_company.company, &catalog, 12, 1)?;
        assert_eq!(value("Catalog.LinkHash")?, linked.link_hash);

        let missing_results = [classified(
            "b1004adcaf4030d065fbef199e1892ae9a6790b7e8361b22dd8291ec49e0d574",
            "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
            "52cc70c120a99daa44f197088b7045655ccbe4926d75adc62afeb2d4f41b01f5",
            EconomySectorRoleV1::Manufacturing,
            "hegemony",
            "manufacturing",
            "market-a",
            "heavy-industry",
            EconomyIndustryKindV1::Industry,
            npc_operating(),
            Some(100),
            Some(20),
            Some(0),
        )];
        let missing = project_economy_company_batch(
            &EconomyCompanyProjectionClassificationBatchFactV1 {
                classification_hash: value("CatalogMissing.InputHash")?.to_owned(),
                results: missing_results.to_vec(),
            },
            &default_policy(),
            &[missing_catalog_entry()?],
            12,
            1,
        )?;
        assert_eq!(
            value("CatalogMissing.BatchHash")?,
            missing.projection_batch_hash
        );
        assert_eq!(
            value("CatalogMissing.Exclusion0")?,
            exclusion_text(
                missing
                    .exclusions
                    .first()
                    .ok_or("missing exclusion missing")?
            )
        );
        Ok(())
    }

    #[test]
    fn arithmetic_overflow_rejects_batch_closed() -> Result<(), Box<dyn std::error::Error>> {
        let results = [
            classified(
                "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                EconomySectorRoleV1::Manufacturing,
                "hegemony",
                "manufacturing",
                "market-a",
                "factory-a",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                Some(i64::MAX),
                Some(0),
                Some(0),
            ),
            classified(
                "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc",
                "582e87b11ef28961cda0c815cb3e982f52ace7267a816129f8a38ae8ab74212a",
                "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
                EconomySectorRoleV1::Manufacturing,
                "hegemony",
                "manufacturing",
                "market-b",
                "factory-b",
                EconomyIndustryKindV1::Industry,
                npc_operating(),
                Some(1),
                Some(0),
                Some(0),
            ),
        ];
        let error = project_economy_company_batch(
            &EconomyCompanyProjectionClassificationBatchFactV1 {
                classification_hash:
                    "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee".to_owned(),
                results: results.to_vec(),
            },
            &default_policy(),
            &[],
            12,
            1,
        )
        .err();
        assert_eq!(Some(EconomyCompanyProjectionErrorV1::Overflow), error);
        assert_eq!(
            value("OverflowDiagnostic")?,
            EconomyCompanyProjectionErrorV1::Overflow.diagnostic_code()
        );
        Ok(())
    }

    #[test]
    fn catalog_identity_validation_rejects_forged_portable_identity(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let entry = catalog_entry()?;
        let forged = CompanyIdentityV1::new(
            sxb_corporate::CompanyAggregationKindV1::FactionSectorConsortium,
            "hegemony".to_owned(),
            "defense".to_owned(),
            None,
            0,
            "sxb.company.equity.cforged".to_owned(),
        )?;
        let catalog = [CompanyCatalogEntryV1::new(
            entry.company_id().to_owned(),
            "company.hegemony.industry_group.changed".to_owned(),
            entry.source_mod_id().to_owned(),
            entry.faction_id().to_owned(),
            entry.category_id().to_owned(),
            entry.chinese_name().to_owned(),
            entry.english_name().to_owned(),
            entry.ticker().to_owned(),
            entry.catalog_source().to_owned(),
            entry.runtime_state().to_owned(),
        )?];
        assert!(create_catalog_equity_instrument_link(&forged, &catalog, 12, 1).is_err());
        Ok(())
    }

    #[test]
    fn player_resources_catalog_maps_player_owned_mining_to_catalog_company(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let entry = CompanyCatalogEntryV1::new(
            "company.v1.0fad0d401fbd19aff14d4b2e073d9092163fae65ee2994db57fa929a4eb0e7b9"
                .to_owned(),
            "company.player.resources_default".to_owned(),
            "sector_bourse".to_owned(),
            "player".to_owned(),
            "resources".to_owned(),
            "织流资源开发".to_owned(),
            "Weftstream Resources".to_owned(),
            "FRC".to_owned(),
            "PLAYER_FACTION_DEFAULT".to_owned(),
            "PUBLIC".to_owned(),
        )?;
        let player_owned = EconomyCompanyProjectionOperationalEvidenceFactV1 {
            player_owned: true,
            functional: true,
            disrupted: false,
            building: false,
            upgrading: false,
        };
        let results = [classified(
            &"a".repeat(64),
            &"b".repeat(64),
            &"c".repeat(64),
            EconomySectorRoleV1::Productive,
            "player",
            "mining",
            "market_1a26:planet_1",
            "indeo_switchable_mining",
            EconomyIndustryKindV1::Industry,
            player_owned,
            Some(100),
            Some(20),
            Some(0),
        )];
        let batch = project_economy_company_batch(
            &EconomyCompanyProjectionClassificationBatchFactV1 {
                classification_hash: "d".repeat(64),
                results: results.to_vec(),
            },
            &default_policy(),
            &[entry],
            12,
            1,
        )?;
        let company = batch.companies.first().ok_or("player company missing")?;
        assert_eq!(
            "company.v1.0fad0d401fbd19aff14d4b2e073d9092163fae65ee2994db57fa929a4eb0e7b9",
            company.company.company_id()
        );
        assert_eq!("player", company.company.faction_id());
        assert_eq!("mining", company.company.normalized_sector());
        Ok(())
    }
}
