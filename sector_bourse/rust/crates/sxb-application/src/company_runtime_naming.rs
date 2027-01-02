//! 运行时公司目录准入与双语随机命名。
//!
//! 职责：按势力背景、实际产业证据和显式政策判定准入；用双语词根、搭配类正确的
//! 修饰词/中心词和形态生成缺失类别，并返回可提交的完整目录与稳定诊断。
//! 边界：只消费显式不可变输入；不读取游戏对象、不访问文件系统、不调用模型或即时翻译。
//! 失败语义：输入或内嵌词库不合法时整批拒绝；单个势力不满足准入或没有合适素材时记录诊断并
//! 跳过，绝不生成半语言名称、重复完整名或改写既有条目身份。

#![allow(clippy::arithmetic_side_effects)]

use crate::company_category::resolve_company_category;
use crate::economy_commodity_policy::{is_approved_company_sector, APPROVED_COMPANY_SECTORS_V1};
use crate::economy_company_projection::{
    canonicalize_economy_company_projection_policy,
    default_economy_company_projection_policy_fact_v1, EconomyIndustryKindV1,
};
use crate::economy_sector_classifier::EconomySectorRoleV1;
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Display, Formatter};
use std::sync::OnceLock;
use sxb_corporate::{
    company_catalog_sector_profile_id, derive_company_portable_id_v1, CompanyCatalogEntryV1,
    CompanyCatalogOriginV1, CompanyCatalogV1,
};

/// 当前运行时命名与准入策略版本。
pub const COMPANY_RUNTIME_NAMING_POLICY_VERSION_V1: &str = "company-runtime-naming-v3";
/// 运行时生成目录条目的来源标签。
pub const COMPANY_RUNTIME_GENERATED_CATALOG_SOURCE_V1: &str = "RUNTIME_GENERATED";
/// 运行时生成目录条目的初始展示状态。
pub const COMPANY_RUNTIME_GENERATED_RUNTIME_STATE_V1: &str = "ELIGIBLE_UNLISTED";

const COMPANY_CATEGORIES_V1: [&str; 5] = [
    "civil",
    "resources",
    "industry",
    "medical_research",
    "frontier",
];

const THEME_TAGS_V1: [&str; 65] = [
    "neutral",
    "mining",
    "heavy_industry",
    "light_industry",
    "refining",
    "fuel",
    "energy",
    "agriculture",
    "aquaculture",
    "manufacturing",
    "shipbuilding",
    "logistics",
    "trade",
    "finance",
    "services",
    "salvage",
    "repair",
    "research",
    "high_tech",
    "electronics",
    "robotics",
    "biotech",
    "medicine",
    "pharmaceuticals",
    "luxury",
    "hospitality",
    "entertainment",
    "military",
    "navy",
    "mercenary",
    "piracy",
    "frontier",
    "colonization",
    "nomad",
    "diaspora",
    "ancient",
    "domain",
    "independence",
    "revolution",
    "labor",
    "cooperative",
    "corporate",
    "aristocracy",
    "religion",
    "luddic",
    "order",
    "law",
    "crime",
    "smuggling",
    "asteroid",
    "desert",
    "ice",
    "volcanic",
    "ocean",
    "gas_giant",
    "nebula",
    "remote",
    "orbital",
    "industrial",
    "consumer",
    "defense",
    "academic",
    "medical",
    "exploration",
    "energy_grid",
];

const BUILTIN_NO_COMPANY_FACTION_IDS_V1: [&str; 4] =
    ["pirates", "luddic_path", "remnant", "remnants"];
const JOIN_PLACE_V1: u8 = 1;
const JOIN_FACILITY_V1: u8 = 2;
const BRAND_CLASS_SHORT_V1: u8 = 1;
const BRAND_CLASS_ROOT_V1: u8 = 2;
const BRAND_CLASS_PLACE_V1: u8 = 4;
const BRAND_CLASS_FACILITY_V1: u8 = 8;
const MAX_GENERATED_CHINESE_CHARS: usize = 9;
const MIN_GENERATED_CHINESE_CHARS: usize = 4;
const MAX_GENERATED_ENGLISH_CHARS: usize = 64;
const MAX_GENERATED_ENGLISH_SYLLABLES: u32 = 12;
const THEME_TAG_COUNT_V1: usize = THEME_TAGS_V1.len();
// 命名证据必须区分“势力为什么存在”和“它现在碰巧拥有什么产业”。以下权重让名称、背景描述
// 与产业标签分别贡献，并对重复出现封顶，避免长文本或大量殖民地把单一主题无限放大。
const DISPLAY_NAME_THEME_WEIGHT_V1: u16 = 20;
const DESCRIPTION_THEME_HIT_WEIGHT_V1: u16 = 6;
const DESCRIPTION_THEME_HIT_LIMIT_V1: u16 = 4;
const INDUSTRY_TAG_HIT_WEIGHT_V1: u16 = 3;
const INDUSTRY_TAG_HIT_LIMIT_V1: u16 = 4;
const COMPOUND_THEME_PENALTY_V1: u16 = 10;
const GENERIC_FALLBACK_FORM_IDS_V1: [&str; 4] = [
    "form.company",
    "form.generic_holdings",
    "form.generic_group",
    "form.generic_enterprises",
];

// 九个行业各自锚定不同商品，不能只按宽类别复用同一批形态。食品可以是粮油或渔业，
// 舰队勤务只能是船员、兵员与舰队保障，医药只能落到药品、器官与生命科学，先进材料只能
// 落到精密材料、部件与制造；每个列表末尾保留四个通用企业形态，供无主题证据时安全兜底。
const SECTOR_FORM_IDS_V1: [(&str, &[&str]); 9] = [
    (
        "food_production",
        &[
            "form.food_group",
            "form.food_industries",
            "form.grain_oil_group",
            "form.agrifood_group",
            "form.agriculture_group",
            "form.fisheries_group",
            "form.agritech",
            "form.nutrition_group",
            "form.food_systems",
            "form.generic_group",
            "form.generic_holdings",
            "form.generic_enterprises",
            "form.company",
        ],
    ),
    (
        "consumer_goods",
        &[
            "form.generic_group",
            "form.generic_holdings",
            "form.generic_enterprises",
            "form.company",
            "form.holdings",
            "form.international",
            "form.shares",
            "form.holding_group",
            "form.international_group",
            "form.enterprise_group",
        ],
    ),
    (
        "mining",
        &[
            "form.mining_group",
            "form.resources_group",
            "form.resource_development",
            "form.resource_holdings",
            "form.mineral_development",
            "form.mineral_exploration",
            "form.mining_industries",
            "form.extraction_group",
            "form.generic_group",
            "form.generic_holdings",
            "form.generic_enterprises",
            "form.company",
        ],
    ),
    (
        "refining",
        &[
            "form.materials_group",
            "form.materials_industries",
            "form.materials_tech",
            "form.materials_engineering",
            "form.chemical_group",
            "form.metallurgy_group",
            "form.alloy_works",
            "form.specialty_chemicals",
            "form.industrial_materials",
            "form.generic_group",
            "form.generic_holdings",
            "form.generic_enterprises",
            "form.company",
        ],
    ),
    (
        "energy_processing",
        &[
            "form.energy_group",
            "form.energy_tech",
            "form.energy_industries",
            "form.energy_systems",
            "form.power_group",
            "form.power_engineering",
            "form.dynamics",
            "form.fuels_group",
            "form.fuel_company",
            "form.generic_group",
            "form.generic_holdings",
            "form.generic_enterprises",
            "form.company",
        ],
    ),
    (
        "heavy_industry",
        &[
            "form.heavy_group",
            "form.heavy_systems",
            "form.manufacturing_group",
            "form.precision_casting",
            "form.fabrication",
            "form.shipbuilding_group",
            "form.shipbuilding_industries",
            "form.dockyard_industries",
            "form.machinery_group",
            "form.defense_group",
            "form.ordnance_group",
            "form.shipbuilding_systems",
            "form.generic_group",
            "form.generic_holdings",
            "form.generic_enterprises",
            "form.company",
        ],
    ),
    (
        "advanced_materials",
        &[
            "form.precision_materials",
            "form.advanced_materials",
            "form.precision_parts",
            "form.precision_industries",
            "form.precision_systems",
            "form.precision_optics",
            "form.precision_technology",
            "form.standard_parts",
            "form.material_systems",
            "form.materials_engineering",
            "form.generic_group",
            "form.generic_holdings",
            "form.generic_enterprises",
            "form.company",
        ],
    ),
    (
        "fleet_services",
        &[
            "form.fleet_services",
            "form.fleet_support",
            "form.fleet_operations",
            "form.crew_services",
            "form.crew_management",
            "form.personnel_services",
            "form.personnel_group",
            "form.troop_services",
            "form.troop_operations",
            "form.mercenary_group",
            "form.maritime_services",
            "form.operations_group",
            "form.generic_group",
            "form.generic_holdings",
            "form.generic_enterprises",
            "form.company",
        ],
    ),
    (
        "medical_sciences",
        &[
            "form.biopharma",
            "form.pharma_tech",
            "form.life_sciences",
            "form.biotech",
            "form.bio_group",
            "form.bio_engineering",
            "form.therapeutics",
            "form.biologicals",
            "form.clinical_research",
            "form.medical_research",
            "form.generic_group",
            "form.generic_holdings",
            "form.generic_enterprises",
            "form.company",
        ],
    ),
];

/// 单个势力显式公司政策。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FactionCompanyPolicyV1 {
    /// 允许在具备运营经济证据时生成公开公司。
    PublicCandidate,
    /// 只作为内部画像保留，不自动生成公开公司。
    PrivateOnly,
    /// 明确排除出公司体系。
    NoCompany,
}

impl FactionCompanyPolicyV1 {
    /// 解析稳定策略名。
    #[must_use]
    pub fn parse(value: &str) -> Option<Self> {
        match value.trim() {
            "PUBLIC_CANDIDATE" => Some(Self::PublicCandidate),
            "PRIVATE_ONLY" => Some(Self::PrivateOnly),
            "NO_COMPANY" => Some(Self::NoCompany),
            _ => None,
        }
    }

    /// 返回稳定策略名。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::PublicCandidate => "PUBLIC_CANDIDATE",
            Self::PrivateOnly => "PRIVATE_ONLY",
            Self::NoCompany => "NO_COMPANY",
        }
    }
}

/// 按来源 Mod 与势力身份声明的显式公司政策。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FactionCompanyPolicyEntryV1 {
    /// 规范来源 Mod ID。
    pub source_mod_id: String,
    /// 势力 ID。
    pub faction_id: String,
    /// 显式政策。
    pub policy: FactionCompanyPolicyV1,
}

/// 单个已观测行业的准入证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FactionIndustryEvidenceV1 {
    /// 行业来源种类。
    pub kind: EconomyIndustryKindV1,
    /// 分类后的语义角色。
    pub role: EconomySectorRoleV1,
    /// 分类后的稳定语义行业标识；空值来自旧测试或无商品锚证据。
    pub sector_id: String,
    /// 市场是否由玩家拥有。
    pub player_owned: bool,
    /// 行业当前是否运转。
    pub functional: bool,
    /// 行业当前是否在建。
    pub building: bool,
    /// 行业当前是否升级中。
    pub upgrading: bool,
    /// 行业公开标签，用于主题匹配。
    pub tags: Vec<String>,
    /// 当前商品锚的标签，用于把真实商品语义带入命名证据。
    pub commodity_tags: Vec<String>,
}

/// 宿主观察到的单个势力命名输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FactionNamingObservationV1 {
    /// 规范来源 Mod ID；无法唯一确定时为空。
    pub source_mod_id: String,
    /// 势力 ID。
    pub faction_id: String,
    /// 当前语言的势力显示名。
    pub display_name: String,
    /// 当前语言的势力背景描述。
    pub description: String,
    /// 情报页可见性；缺省表示宿主无法确认，不按 false 处理。
    pub show_in_intel_tab: Option<bool>,
    /// 当前存档中该势力的已分类行业证据。
    pub industries: Vec<FactionIndustryEvidenceV1>,
}

/// 单个势力的稳定目录生成诊断。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FactionNamingDiagnosticV1 {
    /// 规范来源 Mod ID。
    pub source_mod_id: String,
    /// 势力 ID。
    pub faction_id: String,
    /// `GENERATED`、`EXISTING`、`REJECTED` 或 `MANUAL`。
    pub outcome: String,
    /// 稳定原因码。
    pub reason_code: String,
    /// 本次命中的主题标签，按字典序排列。
    pub matched_tags: Vec<String>,
    /// 是否对任一缺失类别使用了中性兜底。
    pub neutral_fallback: bool,
    /// 本次生成的类别。
    pub generated_category_ids: Vec<String>,
    /// 生成后仍缺失的类别。
    pub missing_category_ids: Vec<String>,
}

/// 运行时目录生成请求。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyRuntimeNamingRequestV1 {
    /// 已提交或基础目录条目；这些条目永远不会被改写。
    pub existing_entries: Vec<CompanyCatalogEntryV1>,
    /// 显式静态目录中可追加的条目；只补不存在键。
    pub manual_entries: Vec<CompanyCatalogEntryV1>,
    /// 显式势力政策。
    pub policies: Vec<FactionCompanyPolicyEntryV1>,
    /// 当前观察到的势力。
    pub factions: Vec<FactionNamingObservationV1>,
}

/// 运行时目录生成结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanyRuntimeNamingResultV1 {
    /// 策略版本。
    pub policy_version: String,
    /// 合并后的完整目录。
    pub catalog: CompanyCatalogV1,
    /// 按规范键排序的势力诊断。
    pub diagnostics: Vec<FactionNamingDiagnosticV1>,
    /// 本次随机生成的条目数。
    pub generated_count: u32,
    /// 本次从显式目录追加的条目数。
    pub manual_added_count: u32,
}

/// 运行时目录生成失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyRuntimeNamingErrorV1 {
    /// 输入、词库或目录闭合非法。
    InvalidInput,
}

impl CompanyRuntimeNamingErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput => "SXB-COMPANY-RUNTIME-NAMING-INPUT",
        }
    }
}

impl Display for CompanyRuntimeNamingErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.diagnostic_code())
    }
}

impl std::error::Error for CompanyRuntimeNamingErrorV1 {}

/// 执行公司目录准入、静态条目补充和缺失类别随机命名。
pub fn generate_company_runtime_catalog_v1(
    request: CompanyRuntimeNamingRequestV1,
) -> Result<CompanyRuntimeNamingResultV1, CompanyRuntimeNamingErrorV1> {
    let lexicon = production_lexicon().map_err(|_| CompanyRuntimeNamingErrorV1::InvalidInput)?;
    generate_with_lexicon(request, lexicon)
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum HeadClassV1 {
    Place,
    Facility,
}

impl HeadClassV1 {
    fn bit(self) -> u8 {
        match self {
            Self::Place => JOIN_PLACE_V1,
            Self::Facility => JOIN_FACILITY_V1,
        }
    }

    fn brand_class_bit(self) -> u8 {
        match self {
            Self::Place => BRAND_CLASS_PLACE_V1,
            Self::Facility => BRAND_CLASS_FACILITY_V1,
        }
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct PinyinSyllableV1 {
    text: String,
    tone: u8,
}

#[derive(Clone, Debug)]
struct BrandRootV1 {
    zh: String,
    en: String,
    tag_mask: u128,
    category_mask: u8,
    brand_class: u8,
    /// 0=国际化语义概念，1=现代补充词根，2=旧词根；排序只作质量偏好，不影响身份。
    brand_tier: u8,
    pinyin: Vec<PinyinSyllableV1>,
}

#[derive(Clone, Debug)]
struct BrandModifierV1 {
    zh: String,
    en: String,
    tag_mask: u128,
    category_mask: u8,
    join_mask: u8,
    pinyin: Vec<PinyinSyllableV1>,
}

#[derive(Clone, Debug)]
struct BrandHeadV1 {
    zh: String,
    en: String,
    tag_mask: u128,
    category_mask: u8,
    head_class: Option<HeadClassV1>,
    pinyin: Vec<PinyinSyllableV1>,
}

#[derive(Clone, Debug)]
struct CompanyFormV1 {
    id: String,
    zh: String,
    en: String,
    category_mask: u8,
    accepted_brand_classes: u8,
    /// 表单文字通过主题别名命中的标签；零表示“公司/集团”等中性通用形态。
    theme_mask: u128,
    pinyin: Vec<PinyinSyllableV1>,
}

#[derive(Clone, Debug)]
struct ThemeAliasV1 {
    tag_index: usize,
    tag_bit: u128,
    alias: String,
}

/// 一次势力观察得到的主题证据。
///
/// `mask` 只表达是否命中，供诊断和中性兜底判断；真正参与候选排序的是 `weights` 中按来源
/// 累加并封顶的证据分。显示名高于背景描述，背景描述又高于当前产业标签，防止某座农场或
/// 矿场压过势力的长期身份。结构非空、无业务上限，所有累计均使用饱和加法避免异常长文本溢出。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct ThemeEvidenceV1 {
    mask: u128,
    /// 仅来自当前语义行业标签与商品的命中位，不含势力名和背景描述。
    industry_mask: u128,
    weights: [u16; THEME_TAG_COUNT_V1],
}

impl Default for ThemeEvidenceV1 {
    fn default() -> Self {
        Self {
            mask: 0,
            industry_mask: 0,
            weights: [0; THEME_TAG_COUNT_V1],
        }
    }
}

impl ThemeEvidenceV1 {
    /// 为一个已经由受控词库解析出下标的主题累计权重，并同步记录命中位。
    fn record(&mut self, tag_index: usize, tag_bit: u128, weight: u16) {
        self.mask |= tag_bit;
        self.weights[tag_index] = self.weights[tag_index].saturating_add(weight);
    }

    /// 返回候选标签中属于指定类别亲和集合的证据总和。
    fn score(&self, candidate_tags: u128) -> u16 {
        let mut remaining = candidate_tags;
        let mut score = 0_u16;
        while remaining != 0 {
            let tag_index = remaining.trailing_zeros() as usize;
            if let Some(weight) = self.weights.get(tag_index) {
                score = score.saturating_add(*weight);
            }
            remaining &= remaining - 1;
        }
        score
    }
}

#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
enum CandidateKeyV1 {
    Root(u32),
    Combo(u32, u32),
}

#[derive(Clone, Copy, Debug)]
struct CandidatePropertiesV1 {
    /// 原子词根只使用第一项；组合词分别保存修饰词和中心词掩码，供组合评分避免简单叠标签。
    scoring_masks: [u128; 2],
    compound: bool,
    neutral: bool,
    first_neutral: bool,
    second_neutral: bool,
    rhythm_score: i32,
}

#[derive(Clone, Debug)]
struct CompiledLexiconV1 {
    roots: Vec<BrandRootV1>,
    modifiers: Vec<BrandModifierV1>,
    heads: Vec<BrandHeadV1>,
    forms: Vec<CompanyFormV1>,
    aliases: Vec<ThemeAliasV1>,
    candidates_by_category: BTreeMap<usize, Vec<(CandidateKeyV1, CandidatePropertiesV1)>>,
    forms_by_category: BTreeMap<usize, Vec<usize>>,
}

static PRODUCTION_LEXICON_V1: OnceLock<Result<CompiledLexiconV1, String>> = OnceLock::new();

fn production_lexicon() -> Result<&'static CompiledLexiconV1, &'static str> {
    match PRODUCTION_LEXICON_V1.get_or_init(build_production_lexicon) {
        Ok(value) => Ok(value),
        Err(_) => Err("company runtime naming lexicon is invalid"),
    }
}

/// 合并手工现代词根与生成的国际化语义概念，再构造运行时只读词库。
///
/// 国际化表只提供完整品牌概念，不参与行业形态决策；形态仍由九行业白名单决定，
/// 防止品牌词悄悄改变舰队勤务、医药或先进材料的业务边界。
fn build_production_lexicon() -> Result<CompiledLexiconV1, String> {
    let base_roots = include_str!("../data/company_naming/brand_roots.tsv");
    let international_roots = include_str!("../data/company_naming/brand_roots_intl.tsv");
    let mut combined_roots =
        String::with_capacity(base_roots.len() + international_roots.len() + 1);
    combined_roots.push_str(base_roots);
    combined_roots.push('\n');
    for line in international_roots.lines().skip(1) {
        if !line.trim().is_empty() {
            combined_roots.push_str(line);
            combined_roots.push('\n');
        }
    }
    build_lexicon(
        &combined_roots,
        include_str!("../data/company_naming/brand_modifiers.tsv"),
        include_str!("../data/company_naming/brand_heads.tsv"),
        include_str!("../data/company_naming/company_forms.tsv"),
        include_str!("../data/company_naming/theme_aliases.tsv"),
    )
}

fn tag_index(tag: &str) -> Option<usize> {
    THEME_TAGS_V1.iter().position(|candidate| *candidate == tag)
}

fn tag_bit(tag: &str) -> Option<u128> {
    tag_index(tag).and_then(|index| 1_u128.checked_shl(u32::try_from(index).ok()?))
}

fn category_index(category: &str) -> Option<usize> {
    match category {
        "C" => Some(0),
        "R" => Some(1),
        "I" => Some(2),
        "M" => Some(3),
        "F" => Some(4),
        _ => COMPANY_CATEGORIES_V1
            .iter()
            .position(|candidate| *candidate == category),
    }
}

fn parse_category_mask(value: &str) -> Result<u8, String> {
    let mut mask = 0_u8;
    for item in value.split(';').filter(|item| !item.trim().is_empty()) {
        let index = category_index(item.trim()).ok_or_else(|| "unknown category".to_owned())?;
        mask |= 1_u8 << index;
    }
    if mask == 0 {
        return Err("category mask is empty".to_owned());
    }
    Ok(mask)
}

fn parse_tag_list(value: &str) -> Result<(Vec<String>, u128), String> {
    let mut tags = Vec::new();
    let mut mask = 0_u128;
    for item in value.split(';').filter(|item| !item.trim().is_empty()) {
        let tag = item.trim();
        let bit = tag_bit(tag).ok_or_else(|| format!("unknown theme tag: {tag}"))?;
        if !tags.iter().any(|existing| existing == tag) {
            tags.push(tag.to_owned());
            mask |= bit;
        }
    }
    if tags.is_empty() || mask == 0 {
        return Err("tag list is empty".to_owned());
    }
    tags.sort();
    Ok((tags, mask))
}

fn parse_pinyin(value: &str, zh: &str) -> Result<Vec<PinyinSyllableV1>, String> {
    let mut syllables = Vec::new();
    for raw in value.split_whitespace() {
        let mut token = raw.trim().to_ascii_lowercase();
        let tone = token
            .chars()
            .next_back()
            .filter(char::is_ascii_digit)
            .and_then(|digit| digit.to_digit(10))
            .and_then(|digit| u8::try_from(digit).ok())
            .unwrap_or(0);
        if tone != 0 {
            token.pop();
        }
        if token.is_empty() {
            return Err("empty pinyin syllable".to_owned());
        }
        syllables.push(PinyinSyllableV1 { text: token, tone });
    }
    if syllables.len() != zh.chars().count() {
        return Err("pinyin syllable count differs from Chinese token length".to_owned());
    }
    Ok(syllables)
}

fn parse_join_mask(value: &str) -> Result<u8, String> {
    let mut mask = 0_u8;
    for item in value.split(';').filter(|item| !item.trim().is_empty()) {
        match item.trim() {
            "PLACE" => mask |= JOIN_PLACE_V1,
            "FACILITY" => mask |= JOIN_FACILITY_V1,
            "NONE" => {}
            _ => return Err(format!("unknown join class: {item}")),
        }
    }
    Ok(mask)
}

fn parse_head_class(value: &str) -> Result<Option<HeadClassV1>, String> {
    match value.trim() {
        "PLACE" => Ok(Some(HeadClassV1::Place)),
        "FACILITY" => Ok(Some(HeadClassV1::Facility)),
        "NONE" => Ok(None),
        _ => Err(format!("unknown head class: {value}")),
    }
}

fn parse_brand_class_mask(value: &str) -> Result<u8, String> {
    let mut mask = 0_u8;
    for item in value.split(';').filter(|item| !item.trim().is_empty()) {
        match item.trim() {
            "SHORT" => mask |= BRAND_CLASS_SHORT_V1,
            "ROOT" => mask |= BRAND_CLASS_ROOT_V1,
            "PLACE" => mask |= BRAND_CLASS_PLACE_V1,
            "FACILITY" => mask |= BRAND_CLASS_FACILITY_V1,
            _ => return Err(format!("unknown accepted brand class: {item}")),
        }
    }
    if mask == 0 {
        return Err("accepted brand class mask is empty".to_owned());
    }
    Ok(mask)
}

fn build_lexicon(
    roots_source: &str,
    modifiers_source: &str,
    heads_source: &str,
    forms_source: &str,
    aliases_source: &str,
) -> Result<CompiledLexiconV1, String> {
    let mut ids = BTreeSet::new();
    let mut roots = Vec::new();
    let mut root_zh = BTreeSet::new();
    let mut root_en = BTreeSet::new();
    for (line_index, line) in roots_source.lines().enumerate() {
        if line_index == 0 && line.starts_with("BrandId\t") {
            continue;
        }
        if line.trim().is_empty() {
            continue;
        }
        let columns: Vec<&str> = line.split('\t').collect();
        if columns.len() != 7 {
            return Err(format!(
                "brand root row {} has wrong column count",
                line_index + 1
            ));
        }
        let id = columns[0].trim().to_owned();
        let zh = columns[1].trim().to_owned();
        let en = columns[2].trim().to_owned();
        let pattern = columns[3].trim().to_owned();
        if id.is_empty() || zh.is_empty() || en.is_empty() || pattern.is_empty() {
            return Err(format!(
                "brand root row {} has empty identity",
                line_index + 1
            ));
        }
        if !ids.insert(id.clone())
            || !root_zh.insert(zh.clone())
            || !root_en.insert(en.to_lowercase())
        {
            return Err(format!("brand root row {} is duplicated", line_index + 1));
        }
        let (_, tag_mask) = parse_tag_list(columns[4])?;
        let category_mask = parse_category_mask(columns[5])?;
        let pinyin = parse_pinyin(columns[6], &zh)?;
        let brand_class = if pattern == "SINGLE_CHAR" {
            BRAND_CLASS_SHORT_V1
        } else {
            BRAND_CLASS_ROOT_V1
        };
        let brand_tier = if id.starts_with("root.i") {
            0
        } else if id.starts_with("root.m") {
            1
        } else {
            2
        };
        roots.push(BrandRootV1 {
            zh,
            en,
            tag_mask,
            category_mask,
            brand_class,
            brand_tier,
            pinyin,
        });
    }

    let mut modifiers = Vec::new();
    let mut modifier_zh = BTreeSet::new();
    let mut modifier_en = BTreeSet::new();
    for (line_index, line) in modifiers_source.lines().enumerate() {
        if line_index == 0 && line.starts_with("TokenId\t") {
            continue;
        }
        if line.trim().is_empty() {
            continue;
        }
        let columns: Vec<&str> = line.split('\t').collect();
        if columns.len() != 7 {
            return Err(format!(
                "brand modifier row {} has wrong column count",
                line_index + 1
            ));
        }
        let id = columns[0].trim().to_owned();
        let zh = columns[1].trim().to_owned();
        let en = columns[2].trim().to_owned();
        if id.is_empty()
            || zh.is_empty()
            || en.is_empty()
            || !ids.insert(id.clone())
            || !modifier_zh.insert(zh.clone())
            || !modifier_en.insert(en.to_lowercase())
        {
            return Err(format!(
                "brand modifier row {} is duplicated or empty",
                line_index + 1
            ));
        }
        let (_, tag_mask) = parse_tag_list(columns[3])?;
        let category_mask = parse_category_mask(columns[4])?;
        let join_mask = parse_join_mask(columns[5])?;
        let pinyin = parse_pinyin(columns[6], &zh)?;
        modifiers.push(BrandModifierV1 {
            zh,
            en,
            tag_mask,
            category_mask,
            join_mask,
            pinyin,
        });
    }

    let mut heads = Vec::new();
    let mut head_zh = BTreeSet::new();
    let mut head_en = BTreeSet::new();
    for (line_index, line) in heads_source.lines().enumerate() {
        if line_index == 0 && line.starts_with("TokenId\t") {
            continue;
        }
        if line.trim().is_empty() {
            continue;
        }
        let columns: Vec<&str> = line.split('\t').collect();
        if columns.len() != 7 {
            return Err(format!(
                "brand head row {} has wrong column count",
                line_index + 1
            ));
        }
        let id = columns[0].trim().to_owned();
        let zh = columns[1].trim().to_owned();
        let en = columns[2].trim().to_owned();
        if id.is_empty()
            || zh.is_empty()
            || en.is_empty()
            || !ids.insert(id.clone())
            || !head_zh.insert(zh.clone())
            || !head_en.insert(en.to_lowercase())
        {
            return Err(format!(
                "brand head row {} is duplicated or empty",
                line_index + 1
            ));
        }
        let (_, tag_mask) = parse_tag_list(columns[3])?;
        let category_mask = parse_category_mask(columns[4])?;
        let head_class = parse_head_class(columns[5])?;
        let pinyin = parse_pinyin(columns[6], &zh)?;
        heads.push(BrandHeadV1 {
            zh,
            en,
            tag_mask,
            category_mask,
            head_class,
            pinyin,
        });
    }

    let mut forms = Vec::new();
    let mut form_ids = BTreeSet::new();
    let mut form_zh = BTreeSet::new();
    let mut form_en = BTreeSet::new();
    for (line_index, line) in forms_source.lines().enumerate() {
        if line_index == 0 && line.starts_with("FormId\t") {
            continue;
        }
        if line.trim().is_empty() {
            continue;
        }
        let columns: Vec<&str> = line.split('\t').collect();
        if columns.len() != 6 {
            return Err(format!(
                "company form row {} has wrong column count",
                line_index + 1
            ));
        }
        let id = columns[0].trim().to_owned();
        let zh = columns[1].trim().to_owned();
        let en = columns[2].trim().to_owned();
        if id.is_empty()
            || zh.is_empty()
            || en.is_empty()
            || !form_ids.insert(id.clone())
            || !form_zh.insert(zh.clone())
            || !form_en.insert(en.to_lowercase())
        {
            return Err(format!("company form row {} is invalid", line_index + 1));
        }
        let category_mask = parse_category_mask(columns[3])?;
        let accepted_brand_classes = parse_brand_class_mask(columns[4])?;
        let pinyin = parse_pinyin(columns[5], &zh)?;
        forms.push(CompanyFormV1 {
            id,
            zh,
            en,
            category_mask,
            accepted_brand_classes,
            theme_mask: 0,
            pinyin,
        });
    }

    let mut aliases = Vec::new();
    for (line_index, line) in aliases_source.lines().enumerate() {
        if line_index == 0 && line.starts_with("Tag\t") {
            continue;
        }
        if line.trim().is_empty() {
            continue;
        }
        let columns: Vec<&str> = line.split('\t').collect();
        if columns.len() != 2 {
            return Err(format!(
                "theme alias row {} has wrong column count",
                line_index + 1
            ));
        }
        let tag = columns[0].trim();
        let alias = columns[1].trim().to_lowercase();
        let tag_index = tag_index(tag).ok_or_else(|| format!("unknown alias tag: {tag}"))?;
        let tag_bit = 1_u128
            .checked_shl(u32::try_from(tag_index).map_err(|_| "theme tag index overflow")?)
            .ok_or_else(|| "theme tag bit overflow".to_owned())?;
        if tag == "neutral" || alias.is_empty() {
            return Err(format!("theme alias row {} is invalid", line_index + 1));
        }
        aliases.push(ThemeAliasV1 {
            tag_index,
            tag_bit,
            alias,
        });
    }
    for form in &mut forms {
        let zh = normalize_lookup(&form.zh);
        let en = normalize_lookup(&form.en);
        let en_singular = en
            .strip_suffix('s')
            .filter(|value| value.len() >= 3 && !value.ends_with('s'));
        let mut theme_mask = 0_u128;
        for alias in &aliases {
            if matches_alias(&zh, &alias.alias)
                || matches_alias(&en, &alias.alias)
                || en_singular.is_some_and(|value| matches_alias(value, &alias.alias))
            {
                theme_mask |= alias.tag_bit;
            }
        }
        form.theme_mask = theme_mask;
    }
    if roots.is_empty()
        || modifiers.is_empty()
        || heads.is_empty()
        || forms.is_empty()
        || aliases.is_empty()
    {
        return Err("company naming lexicon is incomplete".to_owned());
    }

    let neutral_bit = tag_bit("neutral").ok_or_else(|| "neutral tag is missing".to_owned())?;
    let mut candidates_by_category: BTreeMap<usize, Vec<(CandidateKeyV1, CandidatePropertiesV1)>> =
        BTreeMap::new();
    let mut forms_by_category: BTreeMap<usize, Vec<usize>> = BTreeMap::new();
    for category in 0..COMPANY_CATEGORIES_V1.len() {
        candidates_by_category.insert(category, Vec::new());
        forms_by_category.insert(category, Vec::new());
    }
    for (index, form) in forms.iter().enumerate() {
        for category in 0..COMPANY_CATEGORIES_V1.len() {
            if form.category_mask & (1_u8 << category) != 0 {
                forms_by_category.entry(category).or_default().push(index);
            }
        }
    }
    for (index, root) in roots.iter().enumerate() {
        let index = u32::try_from(index).map_err(|_| "root index overflow")?;
        let words = english_words(&root.en);
        let syllables: u32 = words.iter().map(|word| english_syllables(word)).sum();
        let properties = CandidatePropertiesV1 {
            scoring_masks: [root.tag_mask, 0],
            compound: false,
            neutral: root.tag_mask & neutral_bit != 0,
            first_neutral: root.tag_mask & neutral_bit != 0,
            second_neutral: false,
            rhythm_score: candidate_rhythm_score(&root.pinyin, &root.en, words.len(), syllables),
        };
        for category in 0..COMPANY_CATEGORIES_V1.len() {
            if root.category_mask & (1_u8 << category) != 0
                && !forms_by_category.get(&category).is_none_or(Vec::is_empty)
            {
                candidates_by_category
                    .entry(category)
                    .or_default()
                    .push((CandidateKeyV1::Root(index), properties));
            }
        }
    }
    for (modifier_index, modifier) in modifiers.iter().enumerate() {
        if modifier.join_mask == 0 {
            continue;
        }
        for (head_index, head) in heads.iter().enumerate() {
            let Some(head_class) = head.head_class else {
                continue;
            };
            if modifier.join_mask & head_class.bit() == 0 {
                continue;
            }
            let mask = modifier.category_mask & head.category_mask;
            if mask == 0 {
                continue;
            }
            let zh_len = modifier.zh.chars().count() + head.zh.chars().count();
            let en_len = modifier.en.chars().count() + 1 + head.en.chars().count();
            if zh_len > 5 || en_len > 40 {
                continue;
            }
            let modifier_index =
                u32::try_from(modifier_index).map_err(|_| "modifier index overflow")?;
            let head_index = u32::try_from(head_index).map_err(|_| "head index overflow")?;
            // 两个都带明确语义的部件必须“相关但不等义”：零交集会拼出“神经 + 交易所”
            // 这类跨域词堆，交集占并集一半及以上又会拼出“神经 + 智脑”这类同义重复。
            // 中性部件仍可自由充当品牌锚点。
            let modifier_theme_tags = modifier.tag_mask & !neutral_bit;
            let head_theme_tags = head.tag_mask & !neutral_bit;
            if modifier_theme_tags != 0 && head_theme_tags != 0 {
                let shared_tags = modifier_theme_tags & head_theme_tags;
                if shared_tags == 0 {
                    continue;
                }
                let shared_count = shared_tags.count_ones();
                let union_count = (modifier_theme_tags | head_theme_tags).count_ones();
                if shared_count.saturating_mul(2) >= union_count {
                    continue;
                }
            }
            let mut combined_pinyin = Vec::with_capacity(modifier.pinyin.len() + head.pinyin.len());
            combined_pinyin.extend(modifier.pinyin.iter().cloned());
            combined_pinyin.extend(head.pinyin.iter().cloned());
            let combined_en = format!("{} {}", modifier.en, head.en);
            let words = english_words(&combined_en);
            let syllables: u32 = words.iter().map(|word| english_syllables(word)).sum();
            let properties = CandidatePropertiesV1 {
                scoring_masks: [modifier.tag_mask, head.tag_mask],
                compound: true,
                neutral: modifier.tag_mask & neutral_bit != 0 && head.tag_mask & neutral_bit != 0,
                first_neutral: modifier.tag_mask & neutral_bit != 0,
                second_neutral: head.tag_mask & neutral_bit != 0,
                rhythm_score: candidate_rhythm_score(
                    &combined_pinyin,
                    &combined_en,
                    words.len(),
                    syllables,
                ),
            };
            for category in 0..COMPANY_CATEGORIES_V1.len() {
                if mask & (1_u8 << category) != 0 {
                    candidates_by_category.entry(category).or_default().push((
                        CandidateKeyV1::Combo(modifier_index, head_index),
                        properties,
                    ));
                }
            }
        }
    }
    Ok(CompiledLexiconV1 {
        roots,
        modifiers,
        heads,
        forms,
        aliases,
        candidates_by_category,
        forms_by_category,
    })
}

fn normalize_lookup(value: &str) -> String {
    value.trim().to_lowercase()
}

fn is_ascii_word_char(ch: char) -> bool {
    ch.is_ascii_alphanumeric() || ch == '_'
}

/// 统计一个词库别名在规范化文本中的有效出现次数。
///
/// 纯 ASCII 词或短语按 ASCII 单词边界匹配：边界只看 ASCII 字母数字和下划线，因此
/// “AI领域”里的 `ai` 能命中，而英文 `revolutionary` 不会误命中 `revolution`。
/// 中文等非 ASCII 别名没有天然分词边界，按子串出现次数统计；调用方必须为容易产生
/// 词性误判的词使用更具体的短语，而不是把单字泛词直接放入词库。
fn alias_occurrence_count(text: &str, alias: &str) -> usize {
    if alias.is_empty() {
        return 0;
    }
    let ascii_word = alias
        .chars()
        .all(|ch| ch.is_ascii_alphanumeric() || ch == ' ' || ch == '-' || ch == '_');
    if !ascii_word {
        return text.match_indices(alias).count();
    }
    let mut count = 0_usize;
    for (index, _) in text.match_indices(alias) {
        let before = text[..index].chars().next_back();
        let after = text[index + alias.len()..].chars().next();
        let left_ok = before.is_none_or(|ch| !is_ascii_word_char(ch));
        let right_ok = after.is_none_or(|ch| !is_ascii_word_char(ch));
        if left_ok && right_ok {
            count = count.saturating_add(1);
        }
    }
    count
}

fn matches_alias(text: &str, alias: &str) -> bool {
    alias_occurrence_count(text, alias) > 0
}

/// 按证据来源汇总一个势力的主题权重。
///
/// 显示名每个主题只记一次最高来源权重；背景描述按同一主题的全部别名总出现次数计分并封顶；
/// 产业标签和当前商品锚标签合并后按原始标签去重，再按每个主题命中的不同标签数计分并封顶，
/// 避免多个市场重复报告同一座基础产业时人为放大权重，也避免完全忽略真实商品语义。
fn collect_theme_evidence(
    lexicon: &CompiledLexiconV1,
    observation: &FactionNamingObservationV1,
) -> ThemeEvidenceV1 {
    collect_theme_evidence_scoped(lexicon, observation, None)
}

/// 汇总单个语义行业的归因证据。
///
/// 同一势力可能同时经营多个行业；若把全部行业标签合并后给每家公司共用，会出现矿业标签
/// 选出的品牌被拿去命名医药公司。这里只加入 `sector_id` 匹配的行业与商品标签，势力名称和
/// 背景仍作为所有公司的共同身份基础。
fn collect_theme_evidence_for_sector(
    lexicon: &CompiledLexiconV1,
    observation: &FactionNamingObservationV1,
    sector_id: &str,
) -> ThemeEvidenceV1 {
    collect_theme_evidence_scoped(lexicon, observation, Some(sector_id))
}

fn collect_theme_evidence_scoped(
    lexicon: &CompiledLexiconV1,
    observation: &FactionNamingObservationV1,
    sector_filter: Option<&str>,
) -> ThemeEvidenceV1 {
    let mut evidence = ThemeEvidenceV1::default();
    let display_name = normalize_lookup(&observation.display_name);
    let description = normalize_lookup(&observation.description);

    let mut display_matched = [false; THEME_TAG_COUNT_V1];
    for alias in &lexicon.aliases {
        if !display_matched[alias.tag_index] && matches_alias(&display_name, &alias.alias) {
            display_matched[alias.tag_index] = true;
            evidence.record(alias.tag_index, alias.tag_bit, DISPLAY_NAME_THEME_WEIGHT_V1);
        }
    }

    let mut description_counts = [0_u16; THEME_TAG_COUNT_V1];
    for alias in &lexicon.aliases {
        let hits = alias_occurrence_count(&description, &alias.alias);
        if hits == 0 {
            continue;
        }
        let contribution = u16::try_from(hits).unwrap_or(u16::MAX);
        description_counts[alias.tag_index] =
            description_counts[alias.tag_index].saturating_add(contribution);
    }
    for (tag_index, count) in description_counts.into_iter().enumerate() {
        let capped = count.min(DESCRIPTION_THEME_HIT_LIMIT_V1);
        if capped == 0 {
            continue;
        }
        let tag_bit = 1_u128 << tag_index;
        evidence.record(
            tag_index,
            tag_bit,
            capped.saturating_mul(DESCRIPTION_THEME_HIT_WEIGHT_V1),
        );
    }

    let mut unique_industry_tags = BTreeSet::new();
    for industry in &observation.industries {
        if let Some(sector) = sector_filter {
            if !industry
                .sector_id
                .trim()
                .eq_ignore_ascii_case(sector.trim())
            {
                continue;
            }
        }
        for raw_tag in industry.tags.iter().chain(industry.commodity_tags.iter()) {
            let normalized = normalize_lookup(raw_tag);
            if !normalized.is_empty() {
                unique_industry_tags.insert(normalized);
            }
        }
    }
    let mut industry_counts = [0_u16; THEME_TAG_COUNT_V1];
    let industry_hit_weight = if sector_filter.is_some() {
        30_u16
    } else {
        INDUSTRY_TAG_HIT_WEIGHT_V1
    };
    for raw_tag in unique_industry_tags {
        let mut matched_in_tag = [false; THEME_TAG_COUNT_V1];
        for alias in &lexicon.aliases {
            if !matched_in_tag[alias.tag_index] && matches_alias(&raw_tag, &alias.alias) {
                matched_in_tag[alias.tag_index] = true;
                industry_counts[alias.tag_index] =
                    industry_counts[alias.tag_index].saturating_add(1);
            }
        }
    }
    for (tag_index, count) in industry_counts.into_iter().enumerate() {
        let capped = count.min(INDUSTRY_TAG_HIT_LIMIT_V1);
        if capped == 0 {
            continue;
        }
        let tag_bit = 1_u128 << tag_index;
        evidence.industry_mask |= tag_bit;
        evidence.record(
            tag_index,
            tag_bit,
            capped.saturating_mul(industry_hit_weight),
        );
    }
    evidence
}

fn matched_theme_tags(evidence: &ThemeEvidenceV1) -> Vec<String> {
    THEME_TAGS_V1
        .iter()
        .enumerate()
        .filter_map(|(index, tag)| {
            let bit = 1_u128.checked_shl(u32::try_from(index).ok()?)?;
            (evidence.mask & bit != 0).then(|| (*tag).to_owned())
        })
        .collect()
}

fn is_generic_fallback_form_id(form_id: &str) -> bool {
    GENERIC_FALLBACK_FORM_IDS_V1.contains(&form_id)
}

/// 返回九个已批准语义行业的专属形态白名单。
///
/// 随机品牌可以跨行业复用词根，但企业形态必须服从当前商品锚：舰队勤务不能落成普通
/// 物流公司，医药生科不能落成诊所，先进材料不能落成泛网络公司。未知或历史行业返回
/// `None`，继续沿用旧的主题一致性检查，避免把新规则误用到未批准行业。
fn approved_sector_form_ids(sector_id: &str) -> Option<&'static [&'static str]> {
    SECTOR_FORM_IDS_V1
        .iter()
        .find_map(|(sector, form_ids)| (*sector == sector_id.trim()).then_some(*form_ids))
}

fn category_affinity_mask(category: &str) -> u128 {
    let tags: &[&str] = match category {
        "civil" => &[
            "trade",
            "finance",
            "services",
            "consumer",
            "agriculture",
            "aquaculture",
            "hospitality",
            "entertainment",
            "labor",
            "cooperative",
            "corporate",
            "law",
            "order",
            "religion",
            "frontier",
            "colonization",
            "logistics",
            "luxury",
            "medical",
            "medicine",
            "pharmaceuticals",
            "biotech",
            "research",
            "academic",
            "high_tech",
            "electronics",
            "robotics",
            "manufacturing",
            "shipbuilding",
            "industrial",
            "defense",
            "military",
            "navy",
            "domain",
            "ancient",
            "independence",
            "diaspora",
            "nomad",
            "salvage",
        ],
        "resources" => &[
            "mining",
            "refining",
            "fuel",
            "energy",
            "energy_grid",
            "agriculture",
            "aquaculture",
            "ocean",
            "asteroid",
            "gas_giant",
            "industrial",
            "manufacturing",
            "heavy_industry",
            "shipbuilding",
            "logistics",
            "salvage",
            "repair",
            "ice",
            "desert",
            "volcanic",
            "nebula",
            "frontier",
            "remote",
        ],
        "industry" => &[
            "heavy_industry",
            "light_industry",
            "manufacturing",
            "shipbuilding",
            "high_tech",
            "electronics",
            "robotics",
            "industrial",
            "energy",
            "energy_grid",
            "defense",
            "military",
            "navy",
            "repair",
            "salvage",
            "mining",
            "refining",
            "logistics",
            "orbital",
            "research",
            "domain",
        ],
        "medical_research" => &[
            "medicine",
            "medical",
            "pharmaceuticals",
            "biotech",
            "research",
            "academic",
            "high_tech",
            "electronics",
            "robotics",
            "services",
            "labor",
        ],
        "frontier" => &[
            "frontier",
            "colonization",
            "exploration",
            "remote",
            "orbital",
            "asteroid",
            "desert",
            "ice",
            "volcanic",
            "ocean",
            "gas_giant",
            "nebula",
            "salvage",
            "military",
            "defense",
            "mercenary",
            "piracy",
            "logistics",
            "trade",
            "navy",
            "shipbuilding",
            "high_tech",
            "electronics",
            "robotics",
            "research",
            "industrial",
            "independence",
            "diaspora",
            "nomad",
        ],
        _ => &[],
    };
    tags.iter()
        .filter_map(|tag| tag_bit(tag))
        .fold(0_u128, |mask, bit| mask | bit)
}

/// 计算一个候选在当前类别中的主题分。
///
/// 原子词根的整词标签全部计入；组合词分别计算两侧证据，只取较强一侧，并给较弱一侧四分之一
/// 的补充分，再扣除固定复合惩罚。这样“整词品牌”不会因为组合词多拼了两个标签就被机械复
/// 合词压过，同时保留两侧语义都强时的有限加分，避免出现“投资 + 市 + 商会”这类标签数量
/// 虚高的词堆。
fn candidate_theme_score(
    evidence: &ThemeEvidenceV1,
    properties: &CandidatePropertiesV1,
    category_affinity: u128,
) -> u16 {
    let first = evidence.score(properties.scoring_masks[0] & category_affinity);
    let second = evidence.score(properties.scoring_masks[1] & category_affinity);
    let stronger = first.max(second);
    let weaker = first.min(second);
    let raw_score = stronger.saturating_add(weaker / 4);
    if properties.compound && raw_score > 0 {
        raw_score.saturating_sub(COMPOUND_THEME_PENALTY_V1).max(1)
    } else {
        raw_score
    }
}

/// 判断组合词的两个非中性部件是否都命中当前行业的专属证据。
///
/// 只按合并权重排序时，势力背景里的“矿业”主题会把“钻机采掘”推成重工业公司的首选；
/// 这里把两个部件分别对照 `industry_mask`，优先选择两侧都属于当前行业的组合。
fn candidate_parts_match_sector(
    evidence: &ThemeEvidenceV1,
    properties: &CandidatePropertiesV1,
) -> bool {
    if !properties.compound {
        return true;
    }
    let sector_mask = if evidence.industry_mask != 0 {
        evidence.industry_mask
    } else {
        evidence.mask
    };
    let first = properties.first_neutral || properties.scoring_masks[0] & sector_mask != 0;
    let second = properties.second_neutral || properties.scoring_masks[1] & sector_mask != 0;
    first && second
}

fn english_words(value: &str) -> Vec<String> {
    value
        .split(|ch: char| !ch.is_ascii_alphanumeric())
        .filter(|word| !word.is_empty())
        .map(str::to_lowercase)
        .collect()
}

fn english_syllables(word: &str) -> u32 {
    let mut count = 0_u32;
    let mut in_group = false;
    for ch in word.chars().filter(char::is_ascii_alphabetic) {
        let vowel = matches!(ch.to_ascii_lowercase(), 'a' | 'e' | 'i' | 'o' | 'u' | 'y');
        if vowel && !in_group {
            count += 1;
            in_group = true;
        } else if !vowel {
            in_group = false;
        }
    }
    count.max(1)
}

fn repeated_adjacent<T: PartialEq>(values: &[T]) -> bool {
    values.windows(2).any(|pair| pair[0] == pair[1])
}

fn candidate_rhythm_score(
    pinyin: &[PinyinSyllableV1],
    english: &str,
    english_word_count: usize,
    english_syllable_count: u32,
) -> i32 {
    let mut score = 20_i32;
    let syllable_text: Vec<&str> = pinyin.iter().map(|item| item.text.as_str()).collect();
    if repeated_adjacent(&syllable_text) {
        score -= 40;
    }
    let tones: Vec<u8> = pinyin.iter().map(|item| item.tone).collect();
    for pair in tones.windows(2) {
        if pair[0] == pair[1] {
            score -= 2;
        }
    }
    for triple in tones.windows(3) {
        if triple[0] == triple[1] && triple[1] == triple[2] {
            score -= 8;
        }
    }
    let words = english_words(english);
    if words.windows(2).any(|pair| pair[0] == pair[1]) {
        score -= 12;
    }
    score -= i32::try_from(english_word_count.saturating_sub(3)).unwrap_or(0) * 2;
    score -= i32::try_from(english_syllable_count.saturating_sub(6)).unwrap_or(0) * 2;
    score
}

fn full_name_rhythm_score(
    brand_zh: &str,
    brand_en: &str,
    brand_pinyin: &[PinyinSyllableV1],
    form: &CompanyFormV1,
    chinese_name: &str,
    english_name: &str,
) -> Option<i32> {
    let chinese_length = chinese_name.chars().count();
    if !(MIN_GENERATED_CHINESE_CHARS..=MAX_GENERATED_CHINESE_CHARS).contains(&chinese_length)
        || english_name.chars().count() > MAX_GENERATED_ENGLISH_CHARS
    {
        return None;
    }
    let brand_characters: Vec<char> = brand_zh.chars().collect();
    let form_characters: Vec<char> = form.zh.chars().collect();
    for (index, left) in brand_characters.iter().enumerate() {
        if brand_characters
            .iter()
            .skip(index + 1)
            .any(|right| right == left)
        {
            return None;
        }
    }
    if brand_zh
        .chars()
        .next_back()
        .zip(form.zh.chars().next())
        .is_some_and(|(left, right)| left == right)
    {
        return None;
    }
    // 品牌词与组织形态若共享连续双字（例如“采掘”+“采掘工会”或“科技”+“源域科技”），
    // 拼出的全名会出现语义重复；此时继续检索下一候选，而不是产出拗口名称。
    if brand_characters.windows(2).any(|left| {
        form_characters
            .windows(2)
            .any(|right| left[0] == right[0] && left[1] == right[1])
    }) {
        return None;
    }
    let mut pinyin = Vec::with_capacity(brand_pinyin.len() + form.pinyin.len());
    pinyin.extend_from_slice(brand_pinyin);
    pinyin.extend_from_slice(&form.pinyin);
    let syllables: Vec<&str> = pinyin.iter().map(|item| item.text.as_str()).collect();
    if repeated_adjacent(&syllables) {
        return None;
    }
    let brand_words = english_words(brand_en);
    let form_words = english_words(&form.en);
    if brand_words
        .iter()
        .any(|word| word.len() >= 3 && form_words.contains(word))
    {
        return None;
    }
    let all_words: Vec<String> = brand_words.into_iter().chain(form_words).collect();
    if all_words.len() > 6 || all_words.windows(2).any(|pair| pair[0] == pair[1]) {
        return None;
    }
    let syllables_count: u32 = all_words.iter().map(|word| english_syllables(word)).sum();
    if syllables_count > MAX_GENERATED_ENGLISH_SYLLABLES {
        return None;
    }
    Some(candidate_rhythm_score(
        &pinyin,
        &all_words.join(" "),
        all_words.len(),
        syllables_count,
    ))
}

fn operating_evidence_passes(
    industry: &FactionIndustryEvidenceV1,
    eligible_roles: &[EconomySectorRoleV1],
    eligible_kinds: &[EconomyIndustryKindV1],
    allow_player_owned: bool,
    allow_non_functional: bool,
    allow_building: bool,
    allow_upgrading: bool,
) -> bool {
    eligible_kinds.contains(&industry.kind)
        && eligible_roles.contains(&industry.role)
        && (!industry.player_owned || allow_player_owned)
        && (industry.functional || allow_non_functional)
        && (!industry.building || allow_building)
        && (!industry.upgrading || allow_upgrading)
}

struct MaterializedCandidateV1 {
    zh: String,
    en: String,
    pinyin: Vec<PinyinSyllableV1>,
    neutral: bool,
    brand_class: u8,
    theme_mask: u128,
}

fn materialize_candidate(
    lexicon: &CompiledLexiconV1,
    key: CandidateKeyV1,
) -> Option<MaterializedCandidateV1> {
    let neutral_bit = tag_bit("neutral")?;
    match key {
        CandidateKeyV1::Root(index) => {
            let root = lexicon.roots.get(index as usize)?;
            Some(MaterializedCandidateV1 {
                zh: root.zh.clone(),
                en: root.en.clone(),
                pinyin: root.pinyin.clone(),
                neutral: root.tag_mask & neutral_bit != 0,
                brand_class: root.brand_class,
                theme_mask: root.tag_mask & !neutral_bit,
            })
        }
        CandidateKeyV1::Combo(modifier_index, head_index) => {
            let modifier = lexicon.modifiers.get(modifier_index as usize)?;
            let head = lexicon.heads.get(head_index as usize)?;
            let mut pinyin = Vec::with_capacity(modifier.pinyin.len() + head.pinyin.len());
            pinyin.extend(modifier.pinyin.iter().cloned());
            pinyin.extend(head.pinyin.iter().cloned());
            Some(MaterializedCandidateV1 {
                zh: format!("{}{}", modifier.zh, head.zh),
                en: format!("{} {}", modifier.en, head.en),
                pinyin,
                neutral: modifier.tag_mask & neutral_bit != 0 && head.tag_mask & neutral_bit != 0,
                brand_class: head
                    .head_class
                    .map(HeadClassV1::brand_class_bit)
                    .unwrap_or(BRAND_CLASS_ROOT_V1),
                theme_mask: (modifier.tag_mask | head.tag_mask) & !neutral_bit,
            })
        }
    }
}

/// 只取候选品牌的前两个中文字符，用于全批前缀多样性排序。
///
/// 不构造完整字符串，避免候选池很大时为了排序制造大量临时分配；组合候选与物化结果
/// 保持同一拼接顺序：修饰词在前、中心词在后。
fn candidate_zh_prefix(lexicon: &CompiledLexiconV1, key: CandidateKeyV1) -> Option<String> {
    match key {
        CandidateKeyV1::Root(index) => {
            let root = lexicon.roots.get(index as usize)?;
            Some(root.zh.chars().take(2).collect())
        }
        CandidateKeyV1::Combo(modifier_index, head_index) => {
            let modifier = lexicon.modifiers.get(modifier_index as usize)?;
            let head = lexicon.heads.get(head_index as usize)?;
            Some(modifier.zh.chars().chain(head.zh.chars()).take(2).collect())
        }
    }
}

fn stable_u64(parts: &[&str]) -> u64 {
    // 命名排序只需稳定且分布均匀的非加密摘要；用 FNV-1a 避免每个候选都做一次 SHA-256。
    let mut value = 0xcbf2_9ce4_8422_2325_u64;
    for part in parts {
        for byte in (part.len() as u32).to_be_bytes() {
            value ^= u64::from(byte);
            value = value.wrapping_mul(0x0000_0100_0000_01b3);
        }
        for byte in part.as_bytes() {
            value ^= u64::from(*byte);
            value = value.wrapping_mul(0x0000_0100_0000_01b3);
        }
    }
    value
}

fn assign_ticker(
    brand_en: &str,
    form_en: &str,
    seed: u64,
    used_tickers: &BTreeSet<String>,
) -> Option<String> {
    let brand_letters: String = brand_en
        .chars()
        .filter(char::is_ascii_alphabetic)
        .map(|ch| ch.to_ascii_uppercase())
        .collect();
    let all_letters: String = format!("{brand_en}{form_en}")
        .chars()
        .filter(char::is_ascii_alphabetic)
        .map(|ch| ch.to_ascii_uppercase())
        .collect();
    if all_letters.len() < 2 {
        return None;
    }
    for offset in 0_u32..512 {
        let round = offset.wrapping_add((seed % 17) as u32);
        let mut candidates = Vec::new();
        if round == 0 && brand_letters.len() >= 3 {
            candidates.push(brand_letters[..3].to_owned());
        }
        let digest = {
            let mut hasher = Sha256::new();
            hasher.update(brand_en.as_bytes());
            hasher.update(b"|");
            hasher.update(form_en.as_bytes());
            hasher.update(b"|");
            hasher.update(round.to_be_bytes());
            hasher.finalize()
        };
        let mut letters = [b'A'; 3];
        for (index, value) in letters.iter_mut().enumerate() {
            *value = b'A' + digest[index] % 26;
        }
        candidates.push(String::from_utf8_lossy(&letters).into_owned());
        for candidate in candidates {
            if candidate.len() == 3 && !used_tickers.contains(&candidate) {
                return Some(candidate);
            }
        }
    }
    None
}

fn generate_with_lexicon(
    request: CompanyRuntimeNamingRequestV1,
    lexicon: &CompiledLexiconV1,
) -> Result<CompanyRuntimeNamingResultV1, CompanyRuntimeNamingErrorV1> {
    let existing_catalog = CompanyCatalogV1::of(request.existing_entries)
        .map_err(|_| CompanyRuntimeNamingErrorV1::InvalidInput)?;
    let mut entries: Vec<CompanyCatalogEntryV1> = existing_catalog.entries().to_vec();
    let mut by_company_id: BTreeSet<String> = BTreeSet::new();
    let mut by_faction_profile: BTreeSet<(String, String)> = BTreeSet::new();
    let mut used_zh: BTreeSet<String> = BTreeSet::new();
    let mut used_en: BTreeSet<String> = BTreeSet::new();
    let mut used_tickers: BTreeSet<String> = BTreeSet::new();
    for entry in &entries {
        by_company_id.insert(entry.company_id().to_owned());
        by_faction_profile.insert((
            normalize_lookup(entry.faction_id()),
            normalize_lookup(entry.profile_id()),
        ));
        used_zh.insert(entry.chinese_name().to_owned());
        used_en.insert(normalize_lookup(entry.english_name()));
        used_tickers.insert(entry.ticker().to_owned());
    }

    let mut diagnostics = Vec::new();
    let mut manual_added_count = 0_u32;
    let mut curated_factions: BTreeSet<(String, String)> = BTreeSet::new();
    for manual in request.manual_entries {
        let faction = normalize_lookup(manual.faction_id());
        let key = (faction.clone(), normalize_lookup(manual.profile_id()));
        let origin = CompanyCatalogOriginV1::new(
            manual.source_mod_id().to_owned(),
            manual.faction_id().to_owned(),
            manual.category_id().to_owned(),
            manual.profile_id().to_owned(),
        )
        .map_err(|_| CompanyRuntimeNamingErrorV1::InvalidInput)?;
        let expected_id = derive_company_portable_id_v1(
            origin.source_mod_id().to_owned(),
            origin.faction_id().to_owned(),
            origin.category_id().to_owned(),
            origin.profile_id().to_owned(),
        )
        .map_err(|_| CompanyRuntimeNamingErrorV1::InvalidInput)?;
        if expected_id != manual.company_id()
            || category_index(&normalize_lookup(manual.category_id())).is_none()
        {
            diagnostics.push(manual_diagnostic(&manual, "MANUAL_ENTRY_INVALID"));
            continue;
        }
        // 只要人工目录为该势力提供过任意有效条目，该势力就视为已适配；后续缺少的语义
        // 行业必须继续补进 CSV，禁止同一势力在运行时混入随机名称。
        curated_factions.insert((normalize_lookup(manual.source_mod_id()), faction.clone()));
        if by_faction_profile.contains(&key) {
            let same = entries.iter().any(|entry| entry == &manual);
            if !same {
                diagnostics.push(manual_diagnostic(&manual, "MANUAL_ENTRY_IGNORED_EXISTING"));
            }
            continue;
        }
        if by_company_id.contains(manual.company_id())
            || used_zh.contains(manual.chinese_name())
            || used_en.contains(&normalize_lookup(manual.english_name()))
            || used_tickers.contains(manual.ticker())
        {
            diagnostics.push(manual_diagnostic(&manual, "MANUAL_ENTRY_CONFLICT"));
            continue;
        }
        by_company_id.insert(manual.company_id().to_owned());
        by_faction_profile.insert(key);
        used_zh.insert(manual.chinese_name().to_owned());
        used_en.insert(normalize_lookup(manual.english_name()));
        used_tickers.insert(manual.ticker().to_owned());
        entries.push(manual);
        manual_added_count = manual_added_count
            .checked_add(1)
            .ok_or(CompanyRuntimeNamingErrorV1::InvalidInput)?;
    }

    let mut policy_map = BTreeMap::new();
    for policy in request.policies {
        let key = (
            policy.source_mod_id.trim().to_owned(),
            policy.faction_id.trim().to_owned(),
        );
        if key.0.is_empty() || key.1.is_empty() {
            return Err(CompanyRuntimeNamingErrorV1::InvalidInput);
        }
        if policy_map.insert(key, policy.policy).is_some() {
            return Err(CompanyRuntimeNamingErrorV1::InvalidInput);
        }
    }

    let default_policy = canonicalize_economy_company_projection_policy(
        &default_economy_company_projection_policy_fact_v1(),
    )
    .map_err(|_| CompanyRuntimeNamingErrorV1::InvalidInput)?;
    let eligible_roles = default_policy.eligible_roles();
    let eligible_kinds = default_policy.eligible_kinds();

    let mut factions = request.factions;
    factions.sort_by(|left, right| {
        left.source_mod_id
            .trim()
            .cmp(right.source_mod_id.trim())
            .then_with(|| left.faction_id.trim().cmp(right.faction_id.trim()))
    });
    for pair in factions.windows(2) {
        if pair[0].source_mod_id.trim() == pair[1].source_mod_id.trim()
            && pair[0].faction_id.trim() == pair[1].faction_id.trim()
        {
            return Err(CompanyRuntimeNamingErrorV1::InvalidInput);
        }
    }

    let mut generated_count = 0_u32;
    // 品牌候选在全批生成中只使用一次；否则几十个背景相似的势力会反复得到同一个头部品牌。
    // 形态则按势力内部去重，允许不同势力自然使用相同公司形态。
    let mut used_brand_keys: BTreeSet<CandidateKeyV1> = BTreeSet::new();
    let mut brand_prefix_counts: BTreeMap<String, u16> = BTreeMap::new();
    for faction in factions {
        let source_mod_id = faction.source_mod_id.trim().to_owned();
        let faction_id = faction.faction_id.trim().to_owned();
        if faction_id.is_empty() {
            return Err(CompanyRuntimeNamingErrorV1::InvalidInput);
        }
        if source_mod_id.is_empty() {
            diagnostics.push(faction_diagnostic(
                &source_mod_id,
                &faction_id,
                "REJECTED",
                "SOURCE_MOD_UNKNOWN",
                &[],
                false,
                &[],
                &COMPANY_CATEGORIES_V1,
            ));
            continue;
        }
        let explicit_policy = policy_map
            .get(&(source_mod_id.clone(), faction_id.clone()))
            .copied();
        let policy = explicit_policy.unwrap_or_else(|| {
            if BUILTIN_NO_COMPANY_FACTION_IDS_V1
                .iter()
                .any(|candidate| *candidate == faction_id)
            {
                FactionCompanyPolicyV1::NoCompany
            } else {
                FactionCompanyPolicyV1::PublicCandidate
            }
        });
        if policy == FactionCompanyPolicyV1::NoCompany {
            diagnostics.push(faction_diagnostic(
                &source_mod_id,
                &faction_id,
                "REJECTED",
                "NO_COMPANY_POLICY",
                &[],
                false,
                &[],
                &COMPANY_CATEGORIES_V1,
            ));
            continue;
        }
        if policy == FactionCompanyPolicyV1::PrivateOnly {
            diagnostics.push(faction_diagnostic(
                &source_mod_id,
                &faction_id,
                "REJECTED",
                "PRIVATE_ONLY_POLICY",
                &[],
                false,
                &[],
                &COMPANY_CATEGORIES_V1,
            ));
            continue;
        }
        match faction.show_in_intel_tab {
            Some(false) if explicit_policy != Some(FactionCompanyPolicyV1::PublicCandidate) => {
                diagnostics.push(faction_diagnostic(
                    &source_mod_id,
                    &faction_id,
                    "REJECTED",
                    "HIDDEN_FACTION",
                    &[],
                    false,
                    &[],
                    &COMPANY_CATEGORIES_V1,
                ));
                continue;
            }
            None if explicit_policy != Some(FactionCompanyPolicyV1::PublicCandidate) => {
                diagnostics.push(faction_diagnostic(
                    &source_mod_id,
                    &faction_id,
                    "REJECTED",
                    "VISIBILITY_UNKNOWN",
                    &[],
                    false,
                    &[],
                    &COMPANY_CATEGORIES_V1,
                ));
                continue;
            }
            _ => {}
        }
        let has_operating_industry = faction.industries.iter().any(|industry| {
            operating_evidence_passes(
                industry,
                eligible_roles,
                eligible_kinds,
                default_policy.allow_player_owned(),
                default_policy.allow_non_functional(),
                default_policy.allow_building(),
                default_policy.allow_upgrading(),
            )
        });
        if !has_operating_industry {
            diagnostics.push(faction_diagnostic(
                &source_mod_id,
                &faction_id,
                "REJECTED",
                "NO_OPERATING_INDUSTRY",
                &[],
                false,
                &[],
                &COMPANY_CATEGORIES_V1,
            ));
            continue;
        }

        let mut anchored_sectors = BTreeSet::new();
        for industry in &faction.industries {
            if !operating_evidence_passes(
                industry,
                eligible_roles,
                eligible_kinds,
                default_policy.allow_player_owned(),
                default_policy.allow_non_functional(),
                default_policy.allow_building(),
                default_policy.allow_upgrading(),
            ) {
                continue;
            }
            let sector = industry.sector_id.trim().to_ascii_lowercase();
            if is_approved_company_sector(&sector) {
                anchored_sectors.insert(sector);
            }
        }
        if anchored_sectors.is_empty() {
            diagnostics.push(faction_diagnostic(
                &source_mod_id,
                &faction_id,
                "REJECTED",
                "NO_COMMODITY_ANCHORED_SECTOR",
                &[],
                false,
                &[],
                &APPROVED_COMPANY_SECTORS_V1,
            ));
            continue;
        }

        let mut missing = Vec::new();
        for sector in anchored_sectors {
            let Ok(category) = resolve_company_category(&sector) else {
                continue;
            };
            let profile_id = company_catalog_sector_profile_id(&faction_id, &sector);
            let key = (normalize_lookup(&faction_id), normalize_lookup(&profile_id));
            if !by_faction_profile.contains(&key) {
                missing.push((sector, category, profile_id));
            }
        }
        if !missing.is_empty()
            && curated_factions.contains(&(
                normalize_lookup(&source_mod_id),
                normalize_lookup(&faction_id),
            ))
        {
            let missing_sectors = missing
                .iter()
                .map(|(sector, _, _)| sector.clone())
                .collect::<Vec<_>>();
            let missing_refs = missing_sectors
                .iter()
                .map(String::as_str)
                .collect::<Vec<_>>();
            diagnostics.push(faction_diagnostic(
                &source_mod_id,
                &faction_id,
                "FROZEN",
                "CURATED_CATALOG_INCOMPLETE",
                &[],
                false,
                &[],
                &missing_refs,
            ));
            continue;
        }
        if missing.is_empty() {
            diagnostics.push(faction_diagnostic(
                &source_mod_id,
                &faction_id,
                "EXISTING",
                "CATALOG_COMPLETE",
                &[],
                false,
                &[],
                &[],
            ));
            continue;
        }

        let theme_evidence = collect_theme_evidence(lexicon, &faction);
        let matched_tags = matched_theme_tags(&theme_evidence);
        let mut generated_categories = Vec::new();
        let mut still_missing = Vec::new();
        let mut neutral_fallback = false;
        // 同一势力跨行业生成时优先不复用相同企业形态，防止九家公司最后都落成“集团”。
        let mut used_form_ids: BTreeSet<String> = BTreeSet::new();
        let mut used_form_tails: BTreeSet<String> = BTreeSet::new();
        for (sector, category, profile_id) in missing {
            let sector_theme_evidence =
                collect_theme_evidence_for_sector(lexicon, &faction, &sector);
            // 已批准行业直接使用商品锚专属形态白名单；未知/历史行业保持旧的主题匹配路径。
            let sector_form_ids = approved_sector_form_ids(&sector);
            if sector_theme_evidence.mask == 0 {
                neutral_fallback = true;
            }
            let Some(category_index_value) = category_index(&category) else {
                continue;
            };
            let category_mask = 1_u8 << category_index_value;
            let category_affinity = category_affinity_mask(&category);
            let mut themed_candidates: Vec<(CandidateKeyV1, u16, i32, bool)> = Vec::new();
            let mut neutral_candidates: Vec<(CandidateKeyV1, u16, i32, bool)> = Vec::new();
            // 候选排序只使用“候选自身标签 ∩ 当前类别可接受主题”的加权证据。产业标签只能
            // 在对应类别中加分，不能用矿业或农业分数替所有类别选同一个品牌词。
            if let Some(candidates) = lexicon.candidates_by_category.get(&category_index_value) {
                for (key, properties) in candidates {
                    let score = candidate_theme_score(
                        &sector_theme_evidence,
                        properties,
                        category_affinity,
                    );
                    if score > 0 {
                        themed_candidates.push((
                            *key,
                            score,
                            properties.rhythm_score,
                            candidate_parts_match_sector(&sector_theme_evidence, properties),
                        ));
                    } else if properties.neutral {
                        neutral_candidates.push((*key, 0, properties.rhythm_score, false));
                    }
                }
            }
            let mut selected_entry = None;
            for (candidate_pool, is_fallback) in
                [(themed_candidates, false), (neutral_candidates, true)]
            {
                if candidate_pool.is_empty() {
                    continue;
                }
                let mut ranked: Vec<(bool, u8, u8, bool, u16, i32, u64, CandidateKeyV1)> =
                    candidate_pool
                        .into_iter()
                        .filter(|(key, _, _, _)| !used_brand_keys.contains(key))
                        .map(|(key, score, rhythm, both_match)| {
                            let prefix = candidate_zh_prefix(lexicon, key).unwrap_or_default();
                            // 同一双字前缀最多保留三档差异：0 次、1 次、2 次以上。优先让全批
                            // 612 家公司分散到不同品牌头部，同时不彻底封死少量优秀词根。
                            let prefix_tier = brand_prefix_counts
                                .get(&prefix)
                                .copied()
                                .unwrap_or(0)
                                .min(2) as u8;
                            let root_preferred = matches!(key, CandidateKeyV1::Root(_));
                            let brand_tier = match key {
                                CandidateKeyV1::Root(index) => lexicon
                                    .roots
                                    .get(index as usize)
                                    .map(|root| root.brand_tier)
                                    .unwrap_or(3),
                                CandidateKeyV1::Combo(_, _) => 3,
                            };
                            (
                                both_match,
                                brand_tier,
                                prefix_tier,
                                root_preferred,
                                score,
                                rhythm,
                                stable_u64(&[&faction_id, &sector, &format!("{key:?}")]),
                                key,
                            )
                        })
                        .collect();
                ranked.sort_by(|left, right| {
                    right
                        .0
                        .cmp(&left.0)
                        .then_with(|| left.1.cmp(&right.1))
                        .then_with(|| left.2.cmp(&right.2))
                        .then_with(|| right.3.cmp(&left.3))
                        .then_with(|| right.4.cmp(&left.4))
                        .then_with(|| right.5.cmp(&left.5))
                        .then_with(|| left.6.cmp(&right.6))
                        .then_with(|| left.7.cmp(&right.7))
                });
                'candidate_loop: for (_, _, _, _, _, _, _, key) in ranked {
                    if used_brand_keys.contains(&key) {
                        continue;
                    }
                    let Some(view) = materialize_candidate(lexicon, key) else {
                        continue;
                    };
                    let Some(form_indices) = lexicon.forms_by_category.get(&category_index_value)
                    else {
                        continue;
                    };
                    let mut ordered_forms: Vec<(bool, bool, u8, i32, u64, usize)> = form_indices
                        .iter()
                        .filter_map(|form_index| {
                            let form = lexicon.forms.get(*form_index)?;
                            if form.category_mask & category_mask == 0 {
                                return None;
                            }
                            if let Some(allowed_form_ids) = sector_form_ids {
                                if !allowed_form_ids
                                    .iter()
                                    .any(|allowed| *allowed == form.id.as_str())
                                {
                                    return None;
                                }
                            }
                            // 已批准语义行业本身已是明确业务证据，可直接使用该行业的形态白名单；
                            // 只有未知历史行业在缺少主题证据时才强制退回通用形态，避免凭空编造业务。
                            if is_fallback
                                && sector_form_ids.is_none()
                                && !is_generic_fallback_form_id(&form.id)
                            {
                                return None;
                            }
                            let form_theme_filter = if sector_theme_evidence.industry_mask != 0 {
                                sector_theme_evidence.industry_mask
                            } else {
                                sector_theme_evidence.mask
                            };
                            let generic_form = is_generic_fallback_form_id(&form.id);
                            let theme_specificity = if sector_form_ids.is_some() {
                                // 白名单形态已由行业锚定；通用形态排到专属形态之后。
                                u8::from(generic_form)
                            } else {
                                if !generic_form
                                    && form.theme_mask != 0
                                    && form_theme_filter != 0
                                    && form.theme_mask & form_theme_filter == 0
                                {
                                    return None;
                                }
                                // 品牌已经带有明确行业主题时，再叠同类行业形态会生成“矿业集团采掘工会”
                                // 这类语义重复名称；此时优先使用中性公司形态或另一主题形态。
                                if !generic_form
                                    && form.theme_mask != 0
                                    && view.theme_mask & form.theme_mask != 0
                                {
                                    return None;
                                }
                                u8::from(
                                    form.theme_mask == 0
                                        || form_theme_filter == 0
                                        || form.theme_mask & form_theme_filter == 0,
                                )
                            };
                            if form.accepted_brand_classes & view.brand_class == 0 {
                                return None;
                            }
                            let chinese_name = format!("{}{}", view.zh, form.zh);
                            let english_name = format!("{} {}", view.en, form.en);
                            let rhythm = full_name_rhythm_score(
                                &view.zh,
                                &view.en,
                                &view.pinyin,
                                form,
                                &chinese_name,
                                &english_name,
                            )?;
                            let form_characters: Vec<char> = form.zh.chars().collect();
                            let form_tail: String = form_characters
                                [form_characters.len().saturating_sub(2)..]
                                .iter()
                                .collect();
                            Some((
                                used_form_ids.contains(&form.id),
                                used_form_tails.contains(&form_tail),
                                theme_specificity,
                                rhythm.saturating_neg(),
                                stable_u64(&[&faction_id, &sector, &format!("{key:?}"), &form.id]),
                                *form_index,
                            ))
                        })
                        .collect();
                    ordered_forms.sort_by_key(
                        |(reused, tail_reused, specificity, penalty, hash, index)| {
                            (*reused, *tail_reused, *specificity, *penalty, *hash, *index)
                        },
                    );
                    for (_, _, _, _, _, form_index) in ordered_forms {
                        let form = &lexicon.forms[form_index];
                        let chinese_name = format!("{}{}", view.zh, form.zh);
                        let english_name = format!("{} {}", view.en, form.en);
                        if used_zh.contains(&chinese_name)
                            || used_en.contains(&english_name.to_lowercase())
                        {
                            continue;
                        }
                        let seed = stable_u64(&[&faction_id, &sector, &english_name]);
                        let Some(ticker) = assign_ticker(&view.en, &form.en, seed, &used_tickers)
                        else {
                            continue;
                        };
                        let company_id = derive_company_portable_id_v1(
                            source_mod_id.clone(),
                            faction_id.clone(),
                            category.to_owned(),
                            profile_id.clone(),
                        )
                        .map_err(|_| CompanyRuntimeNamingErrorV1::InvalidInput)?;
                        if by_company_id.contains(&company_id) {
                            continue;
                        }
                        let entry = CompanyCatalogEntryV1::new(
                            company_id.clone(),
                            profile_id.clone(),
                            source_mod_id.clone(),
                            faction_id.clone(),
                            category.to_owned(),
                            chinese_name.clone(),
                            english_name.clone(),
                            ticker.clone(),
                            COMPANY_RUNTIME_GENERATED_CATALOG_SOURCE_V1.to_owned(),
                            COMPANY_RUNTIME_GENERATED_RUNTIME_STATE_V1.to_owned(),
                        )
                        .map_err(|_| CompanyRuntimeNamingErrorV1::InvalidInput)?;
                        by_company_id.insert(company_id);
                        by_faction_profile
                            .insert((normalize_lookup(&faction_id), normalize_lookup(&profile_id)));
                        used_zh.insert(chinese_name);
                        used_en.insert(english_name.to_lowercase());
                        used_tickers.insert(ticker);
                        used_brand_keys.insert(key);
                        let prefix: String = view.zh.chars().take(2).collect();
                        let prefix_entry = brand_prefix_counts.entry(prefix).or_insert(0);
                        *prefix_entry = prefix_entry.saturating_add(1);
                        used_form_ids.insert(form.id.clone());
                        let form_characters: Vec<char> = form.zh.chars().collect();
                        used_form_tails.insert(
                            form_characters[form_characters.len().saturating_sub(2)..]
                                .iter()
                                .collect(),
                        );
                        entries.push(entry.clone());
                        generated_count = generated_count
                            .checked_add(1)
                            .ok_or(CompanyRuntimeNamingErrorV1::InvalidInput)?;
                        generated_categories.push(sector.clone());
                        neutral_fallback |= view.neutral || is_fallback;
                        selected_entry = Some(entry);
                        break 'candidate_loop;
                    }
                }
                if selected_entry.is_some() {
                    break;
                }
            }
            if selected_entry.is_none() {
                still_missing.push(sector);
            }
        }
        let outcome = if generated_categories.is_empty() {
            "REJECTED"
        } else {
            "GENERATED"
        };
        let reason_code = if generated_categories.is_empty() {
            "CAPACITY_EXHAUSTED"
        } else if neutral_fallback {
            "GENERATED_NEUTRAL_OR_FALLBACK"
        } else {
            "GENERATED_THEMED"
        };
        let still_missing_refs: Vec<&str> = still_missing.iter().map(String::as_str).collect();
        diagnostics.push(faction_diagnostic(
            &source_mod_id,
            &faction_id,
            outcome,
            reason_code,
            &matched_tags,
            neutral_fallback,
            &generated_categories,
            &still_missing_refs,
        ));
    }

    let catalog =
        CompanyCatalogV1::of(entries).map_err(|_| CompanyRuntimeNamingErrorV1::InvalidInput)?;
    diagnostics.sort_by(|left, right| {
        left.source_mod_id
            .cmp(&right.source_mod_id)
            .then_with(|| left.faction_id.cmp(&right.faction_id))
            .then_with(|| left.outcome.cmp(&right.outcome))
            .then_with(|| left.reason_code.cmp(&right.reason_code))
    });
    diagnostics.dedup();
    Ok(CompanyRuntimeNamingResultV1 {
        policy_version: COMPANY_RUNTIME_NAMING_POLICY_VERSION_V1.to_owned(),
        catalog,
        diagnostics,
        generated_count,
        manual_added_count,
    })
}

fn manual_diagnostic(
    entry: &CompanyCatalogEntryV1,
    reason_code: &str,
) -> FactionNamingDiagnosticV1 {
    FactionNamingDiagnosticV1 {
        source_mod_id: entry.source_mod_id().to_owned(),
        faction_id: entry.faction_id().to_owned(),
        outcome: "MANUAL".to_owned(),
        reason_code: reason_code.to_owned(),
        matched_tags: Vec::new(),
        neutral_fallback: false,
        generated_category_ids: Vec::new(),
        missing_category_ids: vec![entry.category_id().to_owned()],
    }
}

#[allow(clippy::too_many_arguments)]
fn faction_diagnostic(
    source_mod_id: &str,
    faction_id: &str,
    outcome: &str,
    reason_code: &str,
    matched_tags: &[String],
    neutral_fallback: bool,
    generated_category_ids: &[String],
    missing_category_ids: &[&str],
) -> FactionNamingDiagnosticV1 {
    FactionNamingDiagnosticV1 {
        source_mod_id: source_mod_id.to_owned(),
        faction_id: faction_id.to_owned(),
        outcome: outcome.to_owned(),
        reason_code: reason_code.to_owned(),
        matched_tags: matched_tags.to_vec(),
        neutral_fallback,
        generated_category_ids: generated_category_ids.to_vec(),
        missing_category_ids: missing_category_ids
            .iter()
            .map(|value| (*value).to_owned())
            .collect(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const TEST_ROOTS: &str = "BrandId\tZhHans\tEnUS\tPattern\tTags\tAllowedCategories\tPinyin\n\
root.dawn\t晨曙\tDawnreturn\tVALUE\tneutral\tcivil;resources;industry;medical_research;frontier\tchen2 shu3\n\
root.iron\t赤铁\tRustiron\tCOMPOUND\tmining;industrial\tresources;industry\tchi4 tie3\n\
root.med\t杏林\tApricotgrove\tCLASSICAL\tmedicine;research\tmedical_research\txing4 lin2\n\
root.xuan\t玄\tUmbrae\tSINGLE_CHAR\tneutral\tcivil;resources;industry;medical_research;frontier\txuan2\n\
root.frost\t霜原\tFrostmere\tLANDSCAPE\tneutral\tcivil;resources;industry;medical_research;frontier\tshuang1 yuan2\n\
root.harbor\t港桥\tHarborcross\tLANDSCAPE\tneutral\tcivil;resources;industry;medical_research;frontier\tgang3 qiao2\n";
    const TEST_MODIFIERS: &str = "TokenId\tZhHans\tEnUS\tTags\tAllowedCategories\tJoinClasses\tPinyin\n\
mod.star\t星港\tStarport\tneutral;frontier\tcivil;resources;industry;medical_research;frontier\tPLACE;FACILITY\txing1 gang3\n\
mod.deep\t深穹\tDeepvault\texploration;remote\tfrontier;resources\tPLACE\tshen1 qiong2\n";
    const TEST_HEADS: &str = "TokenId\tZhHans\tEnUS\tTags\tAllowedCategories\tHeadClass\tPinyin\n\
head.harbor\t湾\tBay\tneutral\tcivil;resources;industry;medical_research;frontier\tPLACE\twan1\n\
head.forge\t炉\tForge\theavy_industry;manufacturing\tindustry\tFACILITY\tlu2\n";
    const TEST_FORMS: &str = "FormId\tZhHans\tEnUS\tAllowedCategories\tAcceptedClasses\tPinyin\n\
form.company\t公司\tCompany\tcivil;resources;industry;medical_research;frontier\tSHORT;ROOT;PLACE;FACILITY\tgong1 si1\n\
form.coop\t合作社\tCooperative\tcivil\tSHORT;ROOT;PLACE;FACILITY\the2 zuo4 she4\n";
    const TEST_ALIASES: &str =
        "Tag\tAlias\nmining\tmining\nheavy_industry\theavy industry\nresearch\tresearch\n";

    fn test_lexicon() -> CompiledLexiconV1 {
        build_lexicon(
            TEST_ROOTS,
            TEST_MODIFIERS,
            TEST_HEADS,
            TEST_FORMS,
            TEST_ALIASES,
        )
        .expect("test lexicon")
    }

    fn qualifying_industry(tags: &[&str]) -> FactionIndustryEvidenceV1 {
        FactionIndustryEvidenceV1 {
            kind: EconomyIndustryKindV1::Industry,
            role: EconomySectorRoleV1::Productive,
            sector_id: tags.first().copied().unwrap_or("mining").to_owned(),
            player_owned: false,
            functional: true,
            building: false,
            upgrading: false,
            tags: tags.iter().map(|value| (*value).to_owned()).collect(),
            commodity_tags: Vec::new(),
        }
    }

    fn faction(source: &str, id: &str, description: &str) -> FactionNamingObservationV1 {
        FactionNamingObservationV1 {
            source_mod_id: source.to_owned(),
            faction_id: id.to_owned(),
            display_name: id.to_owned(),
            description: description.to_owned(),
            show_in_intel_tab: Some(true),
            industries: vec![qualifying_industry(&["mining"])],
        }
    }

    fn request(factions: Vec<FactionNamingObservationV1>) -> CompanyRuntimeNamingRequestV1 {
        CompanyRuntimeNamingRequestV1 {
            existing_entries: Vec::new(),
            manual_entries: Vec::new(),
            policies: Vec::new(),
            factions,
        }
    }

    #[test]
    fn generates_one_company_per_anchored_sector_with_unique_names_and_tickers() {
        let lexicon = test_lexicon();
        let result = generate_with_lexicon(
            request(vec![faction("mod-a", "miners", "A frontier mining polity")]),
            &lexicon,
        )
        .expect("generation");
        assert_eq!(
            result.catalog.entries().len(),
            1,
            "diagnostics={:?}",
            result.diagnostics
        );
        assert_eq!(result.generated_count, 1);
        let mut tickers = BTreeSet::new();
        for entry in result.catalog.entries() {
            assert!(tickers.insert(entry.ticker().to_owned()));
            assert!(entry.catalog_source() == COMPANY_RUNTIME_GENERATED_CATALOG_SOURCE_V1);
            assert_eq!(entry.profile_id(), "company.sector.miners.mining");
        }
    }

    #[test]
    fn one_sector_does_not_leak_theme_into_another_sector_name() {
        let lexicon = production_lexicon().expect("production lexicon");
        let mut mining_only = faction(
            "mod-a",
            "mine-corp",
            "A frontier mining company extracting ore from remote asteroids.",
        );
        mining_only.industries = vec![qualifying_industry(&["mining", "mineral resources"])];
        let mining_only_result = generate_with_lexicon(request(vec![mining_only.clone()]), lexicon)
            .expect("mining-only generation");
        let mining_only_name = mining_only_result
            .catalog
            .find_for_faction_sector("mine-corp", "resources", "mining")
            .expect("mining company")
            .english_name()
            .to_owned();

        mining_only.industries.push(qualifying_industry(&[
            "medical_sciences",
            "medicine",
            "biotech",
            "research",
        ]));
        let mixed_result = generate_with_lexicon(request(vec![mining_only]), lexicon)
            .expect("mixed-sector generation");
        let mixed_mining_name = mixed_result
            .catalog
            .find_for_faction_sector("mine-corp", "resources", "mining")
            .expect("mining company with medical sibling")
            .english_name()
            .to_owned();

        assert_eq!(mining_only_name, mixed_mining_name);
    }

    #[test]
    fn denies_hidden_and_no_company_factions_without_allocating_names() {
        let lexicon = test_lexicon();
        let mut hidden = faction("mod-a", "secret", "mining");
        hidden.show_in_intel_tab = Some(false);
        let result = generate_with_lexicon(
            request(vec![hidden, faction("vanilla", "pirates", "mining")]),
            &lexicon,
        )
        .expect("generation");
        assert!(result.catalog.entries().is_empty());
        assert_eq!(
            result
                .diagnostics
                .iter()
                .map(|entry| entry.reason_code.as_str())
                .collect::<Vec<_>>(),
            vec!["HIDDEN_FACTION", "NO_COMPANY_POLICY"]
        );
    }

    #[test]
    fn duplicate_faction_observation_is_rejected() {
        let lexicon = test_lexicon();
        let result = generate_with_lexicon(
            request(vec![
                faction("mod-a", "miners", "mining"),
                faction("mod-a", "miners", "mining"),
            ]),
            &lexicon,
        );
        assert_eq!(result, Err(CompanyRuntimeNamingErrorV1::InvalidInput));
    }

    #[test]
    fn ascii_word_boundaries_handle_cjk_neighbors_without_matching_inflections() {
        let lexicon = production_lexicon().expect("production lexicon");
        let mut observation = faction(
            "mod-a",
            "boundary-check",
            "次-德尔塔AI领域与革命性的技术，以及 revolutionary technology。",
        );
        observation.display_name = "边界测试".to_owned();
        let evidence = collect_theme_evidence(lexicon, &observation);
        let tags = matched_theme_tags(&evidence);

        assert!(tags.iter().any(|tag| tag == "high_tech"), "tags={tags:?}");
        assert!(!tags.iter().any(|tag| tag == "revolution"), "tags={tags:?}");
        assert_eq!(alias_occurrence_count(&normalize_lookup("AI领域"), "ai"), 1);
        assert_eq!(alias_occurrence_count("revolutionary", "revolution"), 0);
        assert!(matches_alias("革命军", "革命军"));
    }

    #[test]
    fn core_description_outweighs_incidental_industry_tags() {
        let lexicon = production_lexicon().expect("production lexicon");
        let mut observation = faction(
            "mod-a",
            "neutrinocorp",
            "人之领企业，发展人工智能、自动化无人机、星际飞船、货运物流、民用产品和防御计划；股东财务稳健，但绝不涉及政治革命。",
        );
        observation.display_name = "中微子".to_owned();
        observation.industries = vec![qualifying_industry(&[
            "consumer_goods",
            "farming",
            "mining",
            "refining",
            "industry",
            "industrial",
            "military",
            "population",
        ])];
        let evidence = collect_theme_evidence(lexicon, &observation);
        let high_tech = tag_bit("high_tech").expect("high_tech bit");
        let robotics = tag_bit("robotics").expect("robotics bit");
        let agriculture = tag_bit("agriculture").expect("agriculture bit");
        let hospitality = tag_bit("hospitality").expect("hospitality bit");

        assert!(evidence.score(high_tech) > evidence.score(agriculture));
        assert!(evidence.score(robotics) > evidence.score(agriculture));
        assert_eq!(evidence.score(hospitality), 0);

        let result = generate_with_lexicon(request(vec![observation]), lexicon)
            .expect("production generation");
        let civil = result
            .catalog
            .find_for_faction_sector("neutrinocorp", "civil", "consumer_goods")
            .expect("civil company");
        assert!(!civil.chinese_name().contains("酒香"), "{civil:?}");
        assert!(!civil.english_name().contains("Brewmist"), "{civil:?}");
    }

    #[test]
    fn approved_sector_without_theme_uses_sector_specific_form() {
        let lexicon = production_lexicon().expect("production lexicon");
        let mut observation = faction(
            "mod-a",
            "mining_only",
            "A mining and refining company focused only on ore extraction and furnaces.",
        );
        let mut industry = qualifying_industry(&["unmapped_theme"]);
        industry.sector_id = "medical_sciences".to_owned();
        observation.industries = vec![industry];
        let result = generate_with_lexicon(request(vec![observation]), lexicon)
            .expect("production generation");
        let medical = result
            .catalog
            .find_for_faction_sector("mining_only", "medical_research", "medical_sciences")
            .expect("medical science company");
        let english = medical.english_name();
        let allowed_suffixes = [
            " Biopharma",
            " Pharma Technologies",
            " Life Sciences",
            " Biotech",
            " Biotech Group",
            " Bioengineering",
            " Therapeutics",
            " Biologics",
            " Clinical Research",
            " Pharmaceutical Research",
        ];
        assert!(
            allowed_suffixes
                .iter()
                .any(|suffix| english.ends_with(suffix)),
            "unexpected medical form: {medical:?}"
        );
        assert!(!english.ends_with(" Company"), "{medical:?}");
    }

    #[test]
    fn expanded_lore_aliases_cover_diaspora_technology_and_entertainment() {
        let lexicon = production_lexicon().expect("production lexicon");
        let hiigaran = collect_theme_evidence(
            lexicon,
            &faction(
                "hiigaran_descendants",
                "hiigaran_descendants",
                "来自希格拉的后裔，在大流放期间离开故乡，流落边境并延续文明。",
            ),
        );
        let hiigaran_tags = matched_theme_tags(&hiigaran);
        assert!(hiigaran_tags.iter().any(|tag| tag == "diaspora"));
        assert!(hiigaran_tags.iter().any(|tag| tag == "frontier"));

        let mem = collect_theme_evidence(
            lexicon,
            &faction(
                "MechExpansionModule",
                "mem_miles",
                "机甲设计制造与军工集团，提供安保服务，并经营游戏、旅游和影视作品。",
            ),
        );
        let mem_tags = matched_theme_tags(&mem);
        for required in [
            "manufacturing",
            "military",
            "defense",
            "services",
            "entertainment",
            "hospitality",
        ] {
            assert!(
                mem_tags.iter().any(|tag| tag == required),
                "missing {required}: {mem_tags:?}"
            );
        }

        let neutrino = collect_theme_evidence(
            lexicon,
            &faction(
                "Neutrino SLEEPYFISH AKA NOSTALGIA",
                "neutrinocorp",
                "人之领企业，发展人工智能、自动化无人机、星际飞船、货运物流和股东财务；技术革命性十足。",
            ),
        );
        let neutrino_tags = matched_theme_tags(&neutrino);
        for required in [
            "domain",
            "corporate",
            "high_tech",
            "robotics",
            "shipbuilding",
            "logistics",
            "finance",
        ] {
            assert!(
                neutrino_tags.iter().any(|tag| tag == required),
                "missing {required}: {neutrino_tags:?}"
            );
        }
        assert!(!neutrino_tags.iter().any(|tag| tag == "revolution"));
    }

    /// 测试夹具需显式列出全部目录字段，避免为一个样例额外引入生产抽象。
    #[allow(clippy::too_many_arguments)]
    fn catalog_entry(
        source_mod_id: &str,
        faction_id: &str,
        category_id: &str,
        profile_id: &str,
        zh: &str,
        en: &str,
        ticker: &str,
        catalog_source: &str,
        runtime_state: &str,
    ) -> CompanyCatalogEntryV1 {
        let company_id = derive_company_portable_id_v1(
            source_mod_id.to_owned(),
            faction_id.to_owned(),
            category_id.to_owned(),
            profile_id.to_owned(),
        )
        .expect("portable id");
        CompanyCatalogEntryV1::new(
            company_id,
            profile_id.to_owned(),
            source_mod_id.to_owned(),
            faction_id.to_owned(),
            category_id.to_owned(),
            zh.to_owned(),
            en.to_owned(),
            ticker.to_owned(),
            catalog_source.to_owned(),
            runtime_state.to_owned(),
        )
        .expect("catalog entry")
    }

    #[test]
    fn existing_and_manual_entries_win_and_are_never_rewritten() {
        let lexicon = test_lexicon();
        let existing = catalog_entry(
            "mod-a",
            "miners",
            "civil",
            "company.miners.civil.legacy",
            "旧民社",
            "Old Civic",
            "OLD",
            "MANUAL",
            "PUBLIC",
        );
        let manual = catalog_entry(
            "mod-a",
            "miners",
            "resources",
            "company.miners.resources.manual",
            "赤砾会社",
            "Redgravel House",
            "RGH",
            "MANUAL",
            "PUBLIC",
        );
        let conflicting = catalog_entry(
            "mod-a",
            "miners",
            "civil",
            "company.miners.civil.legacy",
            "新民社",
            "New Civic",
            "NEW",
            "MANUAL",
            "PUBLIC",
        );
        let mut input = request(vec![faction("mod-a", "miners", "mining")]);
        input.existing_entries = vec![existing.clone()];
        input.manual_entries = vec![manual.clone(), conflicting];
        let result = generate_with_lexicon(input, &lexicon).expect("generation");
        assert_eq!(
            result
                .catalog
                .find_by_faction_category("miners", "civil")
                .expect("civil"),
            &existing
        );
        assert_eq!(
            result
                .catalog
                .find_by_company_id(manual.company_id())
                .expect("manual"),
            &manual
        );
        assert_eq!(
            result
                .catalog
                .find_for_faction_sector("miners", "resources", "mining")
                .expect("manual sector fallback")
                .profile_id(),
            "company.miners.resources.manual"
        );
        assert_eq!(result.manual_added_count, 1);
        assert_eq!(result.generated_count, 0);
        assert!(result
            .diagnostics
            .iter()
            .any(|diagnostic| diagnostic.reason_code == "MANUAL_ENTRY_IGNORED_EXISTING"));
        assert!(result
            .diagnostics
            .iter()
            .any(|diagnostic| diagnostic.reason_code == "CURATED_CATALOG_INCOMPLETE"));
    }

    #[test]
    fn curated_five_category_catalog_freezes_missing_semantic_sectors() {
        let lexicon = production_lexicon().expect("production lexicon");
        let legacy_categories = [
            ("civil", "旧民生社", "Old Civic", "OCV"),
            ("resources", "旧资源社", "Old Resources", "ORS"),
            ("industry", "旧工业社", "Old Industry", "OIN"),
            ("medical_research", "旧生医社", "Old Medical", "OMD"),
            ("frontier", "旧前沿社", "Old Frontier", "OFR"),
        ];
        let manual_entries = legacy_categories
            .iter()
            .map(|(category, zh, en, ticker)| {
                catalog_entry(
                    "mod-a",
                    "frontier-major",
                    category,
                    &format!("company.legacy.frontier_major.{category}"),
                    zh,
                    en,
                    ticker,
                    "CURATED_DEFAULT",
                    "DORMANT",
                )
            })
            .collect::<Vec<_>>();
        let mut observation = faction(
            "mod-a",
            "frontier-major",
            "A broad industrial polity with food, extraction and fleet operations.",
        );
        observation.industries = vec![
            qualifying_industry(&["food_production"]),
            qualifying_industry(&["mining"]),
            qualifying_industry(&["refining"]),
            qualifying_industry(&["heavy_industry"]),
            qualifying_industry(&["fleet_services"]),
            qualifying_industry(&["medical_sciences"]),
        ];
        let mut input = request(vec![observation]);
        input.manual_entries = manual_entries;
        let result = generate_with_lexicon(input, lexicon).expect("generation");

        // 人工目录势力缺少新语义行业条目时必须暴露缺口，禁止用随机名称偷偷补齐。
        assert_eq!(
            result.generated_count, 0,
            "diagnostics={:?}",
            result.diagnostics
        );
        assert_eq!(result.catalog.entries().len(), 5);
        assert_eq!(
            result
                .catalog
                .entries()
                .iter()
                .filter(|entry| entry.profile_id().starts_with("company.sector."))
                .count(),
            0
        );
        assert!(result
            .diagnostics
            .iter()
            .any(|diagnostic| diagnostic.reason_code == "CURATED_CATALOG_INCOMPLETE"));
    }

    #[test]
    fn admission_requires_operating_industry_and_explicit_policy_can_override_visibility() {
        let lexicon = test_lexicon();
        let mut no_industry = faction("mod-a", "empty", "mining");
        no_industry.industries.clear();
        let mut structure_only = faction("mod-a", "fortress", "mining");
        structure_only.industries[0].kind = EconomyIndustryKindV1::Structure;
        let mut building = faction("mod-a", "builder", "mining");
        building.industries[0].building = true;
        let mut hidden = faction("mod-a", "hidden", "mining");
        hidden.show_in_intel_tab = Some(false);
        let mut override_hidden = faction("mod-a", "declared", "mining");
        override_hidden.show_in_intel_tab = Some(false);
        let mut private_only = faction("mod-a", "private", "mining");
        private_only.show_in_intel_tab = Some(true);
        let mut commercial = faction("mod-a", "commercial", "mining");
        commercial.industries[0].sector_id = "commercial_services".to_owned();
        let mut input = request(vec![
            no_industry,
            structure_only,
            building,
            hidden,
            override_hidden,
            private_only,
            commercial,
        ]);
        input.policies = vec![
            FactionCompanyPolicyEntryV1 {
                source_mod_id: "mod-a".to_owned(),
                faction_id: "declared".to_owned(),
                policy: FactionCompanyPolicyV1::PublicCandidate,
            },
            FactionCompanyPolicyEntryV1 {
                source_mod_id: "mod-a".to_owned(),
                faction_id: "private".to_owned(),
                policy: FactionCompanyPolicyV1::PrivateOnly,
            },
        ];
        let result = generate_with_lexicon(input, &lexicon).expect("generation");
        let by_faction: BTreeMap<&str, &FactionNamingDiagnosticV1> = result
            .diagnostics
            .iter()
            .map(|diagnostic| (diagnostic.faction_id.as_str(), diagnostic))
            .collect();
        assert_eq!(by_faction["empty"].reason_code, "NO_OPERATING_INDUSTRY");
        assert_eq!(by_faction["fortress"].reason_code, "NO_OPERATING_INDUSTRY");
        assert_eq!(by_faction["builder"].reason_code, "NO_OPERATING_INDUSTRY");
        assert_eq!(by_faction["hidden"].reason_code, "HIDDEN_FACTION");
        assert_eq!(by_faction["private"].reason_code, "PRIVATE_ONLY_POLICY");
        assert_eq!(
            by_faction["commercial"].reason_code,
            "NO_COMMODITY_ANCHORED_SECTOR"
        );
        assert_eq!(by_faction["declared"].outcome, "GENERATED");
        assert_eq!(
            result
                .catalog
                .entries()
                .iter()
                .filter(|entry| entry.faction_id() == "declared")
                .count(),
            1
        );
    }

    #[test]
    fn generated_names_and_tickers_remain_unique_across_many_factions() {
        let lexicon = production_lexicon().expect("production lexicon");
        let mut factions = Vec::new();
        for index in 0..24 {
            let mut observation = faction(
                "mod-a",
                &format!("miners_{index}"),
                "frontier mining and heavy industry polity",
            );
            observation.industries = vec![
                qualifying_industry(&["mining"]),
                qualifying_industry(&["medical_sciences"]),
                qualifying_industry(&["fleet_services"]),
            ];
            factions.push(observation);
        }
        let result = generate_with_lexicon(request(factions), lexicon).expect("generation");
        assert_eq!(
            result.catalog.entries().len(),
            72,
            "diagnostics={:?}",
            result.diagnostics
        );
        let mut company_ids = BTreeSet::new();
        let mut zh = BTreeSet::new();
        let mut en = BTreeSet::new();
        let mut tickers = BTreeSet::new();
        let mut zh_prefixes = BTreeSet::new();
        for entry in result.catalog.entries() {
            assert!(company_ids.insert(entry.company_id().to_owned()));
            assert!(zh.insert(entry.chinese_name().to_owned()));
            assert!(en.insert(entry.english_name().to_lowercase()));
            assert!(tickers.insert(entry.ticker().to_owned()));
            let prefix: String = entry.chinese_name().chars().take(2).collect();
            assert!(
                zh_prefixes.insert(prefix),
                "generated Chinese prefix reused: {}",
                entry.chinese_name()
            );
            assert!(entry.chinese_name().chars().count() >= MIN_GENERATED_CHINESE_CHARS);
        }
    }

    #[test]
    fn generated_names_follow_sector_anchor_style_for_all_nine_sectors() {
        let lexicon = production_lexicon().expect("production lexicon");
        let sectors = [
            ("food_production", &["food_production", "agriculture"][..]),
            ("mining", &["mining", "ore"][..]),
            ("refining", &["refining", "metals"][..]),
            ("energy_processing", &["fuel-production", "fuel"][..]),
            ("heavy_industry", &["heavy_industry", "heavy_machinery"][..]),
            ("consumer_goods", &["consumer_goods", "domestic_goods"][..]),
            ("fleet_services", &["fleet_services", "crew", "marines"][..]),
            (
                "medical_sciences",
                &["medical_sciences", "drugs", "organs"][..],
            ),
            (
                "advanced_materials",
                &["advanced_materials", "domain_artifacts"][..],
            ),
        ];
        let mut observation = faction(
            "mod-a",
            "anchor_style",
            "A diversified interstellar corporation with real commodity anchors.",
        );
        observation.industries = sectors
            .iter()
            .map(|(sector, tags)| {
                let mut evidence = qualifying_industry(tags);
                evidence.sector_id = (*sector).to_owned();
                evidence
            })
            .collect();
        let result =
            generate_with_lexicon(request(vec![observation]), lexicon).expect("generation");
        assert_eq!(
            result.catalog.entries().len(),
            9,
            "{:?}",
            result.diagnostics
        );
        let forbidden = [
            "合作社",
            "公社",
            "工坊",
            "诊所",
            "医院",
            "家居",
            "百货",
            "零售",
            "商贸",
            "供应",
            "消费品",
            "收藏品",
            "奢侈品",
            "生活科技",
            "家庭科技",
            "医疗",
            "诊疗",
            "反应堆",
        ];
        for (sector, _) in sectors {
            let category = resolve_company_category(sector).expect("category");
            let entry = result
                .catalog
                .find_for_faction_sector("anchor_style", &category, sector)
                .expect("sector entry");
            let allowed_forms = approved_sector_form_ids(sector).expect("approved sector forms");
            let chinese = entry.chinese_name();
            assert!(
                allowed_forms.iter().any(|form_id| {
                    lexicon
                        .forms
                        .iter()
                        .find(|form| form.id == *form_id)
                        .is_some_and(|form| chinese.ends_with(&form.zh))
                }),
                "sector {sector} used unexpected form: {entry:?}"
            );
            assert!(
                forbidden.iter().all(|word| !chinese.contains(word)),
                "generated name contains forbidden word: {entry:?}"
            );
        }
    }

    #[test]
    fn production_lexicon_builds_and_names_a_themed_faction() {
        let lexicon = build_production_lexicon().expect("production lexicon");
        // 词库是运行时公司名称的唯一素材来源；用最低容量门禁防止后续整理时无意删薄，
        // 同时保留随业务继续扩张的空间，不把当前精确数量写死。
        assert!(
            lexicon.roots.len() >= 1_200,
            "roots={}",
            lexicon.roots.len()
        );
        assert!(
            lexicon
                .roots
                .iter()
                .filter(|root| root.brand_tier == 0)
                .count()
                >= 630,
            "international roots are missing"
        );
        assert!(
            lexicon.modifiers.len() >= 450,
            "modifiers={}",
            lexicon.modifiers.len()
        );
        assert!(lexicon.heads.len() >= 185, "heads={}", lexicon.heads.len());
        assert!(lexicon.forms.len() >= 100, "forms={}", lexicon.forms.len());
        assert!(
            lexicon.aliases.len() >= 1_000,
            "aliases={}",
            lexicon.aliases.len()
        );
        let combo_count: usize = lexicon
            .candidates_by_category
            .values()
            .map(|candidates| {
                candidates
                    .iter()
                    .filter(|(key, _)| matches!(key, CandidateKeyV1::Combo(_, _)))
                    .count()
            })
            .sum();
        assert!(combo_count >= 45_000, "comboCount={combo_count}");
        for form_id in GENERIC_FALLBACK_FORM_IDS_V1 {
            assert!(
                lexicon.forms.iter().any(|form| form.id == form_id),
                "missing generic form {form_id}"
            );
        }
        for (sector, form_ids) in SECTOR_FORM_IDS_V1 {
            assert!(
                form_ids.len() >= 8,
                "sector {sector} has too few approved forms"
            );
            for form_id in form_ids {
                assert!(
                    lexicon.forms.iter().any(|form| form.id == *form_id),
                    "sector {sector} references missing form {form_id}"
                );
            }
        }
        for phrase in [
            "合作社",
            "公社",
            "工坊",
            "诊所",
            "医院",
            "家居",
            "百货",
            "零售",
            "商贸",
            "供应",
            "消费品",
            "收藏品",
            "奢侈品",
            "生活科技",
            "家庭科技",
            "医疗",
            "诊疗",
        ] {
            assert!(
                lexicon.forms.iter().all(|form| !form.zh.contains(phrase)),
                "forbidden company form still present: {phrase}"
            );
        }
        let forbidden_legacy = [
            "祖传",
            "驿站",
            "当铺",
            "仓廪",
            "古卷",
            "残灯",
            "药圃",
            "杏林",
            "暗渠",
            "驿路",
            "格物",
            "寨",
            "邸",
            "圩",
            "酒窖",
            "稻浪",
            "麦浪",
            "青禾",
            "渔火",
            "桑田",
            "谷雨",
            "芒种",
            "霜葡",
            "茶岭",
            "橡堂",
            "织巷",
            "灯坊",
            "票号",
            "学院",
            "书院",
            "行会",
            "市集",
            "疫苗",
            "免疫",
            "临床",
            "诊疗",
            "医疗",
            "健康",
            "家居",
            "优选",
            "反应堆",
            "机器人",
            "采掘",
            "精炼",
            "安保",
            "通信",
            "船工",
        ];
        for token in forbidden_legacy {
            assert!(
                lexicon.roots.iter().all(|root| root.zh != token)
                    && lexicon.modifiers.iter().all(|item| item.zh != token)
                    && lexicon.heads.iter().all(|item| item.zh != token),
                "legacy token still present: {token}"
            );
        }
        let forbidden_transliterations =
            ["埃克索", "维西恩", "赛诺瓦", "奥瑞克", "诺瓦提", "菲诺瓦"];
        for token in forbidden_transliterations {
            assert!(
                lexicon.roots.iter().all(|root| root.zh != token),
                "transliterated token still present: {token}"
            );
        }
        assert!(
            lexicon
                .roots
                .iter()
                .all(|root| root.zh.chars().count() >= 2),
            "single-character roots are no longer allowed"
        );
        let lex = production_lexicon().expect("cached production lexicon");
        let mut observation = faction(
            "amc",
            "amc_republic",
            "A shipbuilding and mining frontier republic with heavy industry and trade.",
        );
        observation.industries = vec![
            qualifying_industry(&["mining", "smelting"]),
            FactionIndustryEvidenceV1 {
                role: EconomySectorRoleV1::Manufacturing,
                ..qualifying_industry(&["heavy_industry", "shipbuilding"])
            },
        ];
        let result =
            generate_with_lexicon(request(vec![observation]), lex).expect("production generation");
        assert_eq!(
            result.catalog.entries().len(),
            2,
            "diagnostics={:?}",
            result.diagnostics
        );
        for entry in result.catalog.entries() {
            assert!(entry.chinese_name().chars().count() <= MAX_GENERATED_CHINESE_CHARS);
            assert!(entry.english_name().chars().count() <= MAX_GENERATED_ENGLISH_CHARS);
        }
    }
}
