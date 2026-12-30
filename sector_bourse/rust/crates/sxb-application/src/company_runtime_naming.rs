//! 运行时公司目录准入与双语随机命名。
//!
//! 职责：按势力背景、实际产业证据和显式政策判定准入；用双语词根、搭配类正确的
//! 修饰词/中心词和形态生成缺失类别，并返回可提交的完整目录与稳定诊断。
//! 边界：只消费显式不可变输入；不读取游戏对象、不访问文件系统、不调用模型或即时翻译。
//! 失败语义：输入或内嵌词库不合法时整批拒绝；单个势力不满足准入或没有合适素材时记录诊断并
//! 跳过，绝不生成半语言名称、重复完整名或改写既有条目身份。

#![allow(clippy::arithmetic_side_effects)]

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
    derive_company_portable_id_v1, CompanyCatalogEntryV1, CompanyCatalogOriginV1, CompanyCatalogV1,
};

/// 当前运行时命名与准入策略版本。
pub const COMPANY_RUNTIME_NAMING_POLICY_VERSION_V1: &str = "company-runtime-naming-v1";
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
const MAX_GENERATED_ENGLISH_CHARS: usize = 64;
const MAX_GENERATED_ENGLISH_SYLLABLES: u32 = 12;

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
    pinyin: Vec<PinyinSyllableV1>,
}

#[derive(Clone, Debug)]
struct ThemeAliasV1 {
    tag_bit: u128,
    tag: String,
    alias: String,
}

#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
enum CandidateKeyV1 {
    Root(u32),
    Combo(u32, u32),
}

#[derive(Clone, Copy, Debug)]
struct CandidatePropertiesV1 {
    tag_mask: u128,
    neutral: bool,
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
    match PRODUCTION_LEXICON_V1.get_or_init(|| {
        build_lexicon(
            include_str!("../data/company_naming/brand_roots.tsv"),
            include_str!("../data/company_naming/brand_modifiers.tsv"),
            include_str!("../data/company_naming/brand_heads.tsv"),
            include_str!("../data/company_naming/company_forms.tsv"),
            include_str!("../data/company_naming/theme_aliases.tsv"),
        )
    }) {
        Ok(value) => Ok(value),
        Err(_) => Err("company runtime naming lexicon is invalid"),
    }
}

fn tag_bit(tag: &str) -> Option<u128> {
    THEME_TAGS_V1
        .iter()
        .position(|candidate| *candidate == tag)
        .and_then(|index| 1_u128.checked_shl(u32::try_from(index).ok()?))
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
        roots.push(BrandRootV1 {
            zh,
            en,
            tag_mask,
            category_mask,
            brand_class,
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
        let tag_bit = tag_bit(tag).ok_or_else(|| format!("unknown alias tag: {tag}"))?;
        if tag == "neutral" || alias.is_empty() {
            return Err(format!("theme alias row {} is invalid", line_index + 1));
        }
        aliases.push(ThemeAliasV1 {
            tag_bit,
            tag: tag.to_owned(),
            alias,
        });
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
            tag_mask: root.tag_mask,
            neutral: root.tag_mask & neutral_bit != 0,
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
            let mut combined_pinyin = Vec::with_capacity(modifier.pinyin.len() + head.pinyin.len());
            combined_pinyin.extend(modifier.pinyin.iter().cloned());
            combined_pinyin.extend(head.pinyin.iter().cloned());
            let combined_en = format!("{} {}", modifier.en, head.en);
            let words = english_words(&combined_en);
            let syllables: u32 = words.iter().map(|word| english_syllables(word)).sum();
            let properties = CandidatePropertiesV1 {
                tag_mask: modifier.tag_mask | head.tag_mask,
                neutral: modifier.tag_mask & neutral_bit != 0 && head.tag_mask & neutral_bit != 0,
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

fn matches_alias(text: &str, alias: &str) -> bool {
    if alias.is_empty() {
        return false;
    }
    let ascii_word = alias
        .chars()
        .all(|ch| ch.is_ascii_alphanumeric() || ch == ' ' || ch == '-' || ch == '_');
    if !ascii_word {
        return text.contains(alias);
    }
    for (index, _) in text.match_indices(alias) {
        let before = text[..index].chars().next_back();
        let after = text[index + alias.len()..].chars().next();
        let left_ok = before.is_none_or(|ch| !(ch.is_alphanumeric() || ch == '_'));
        let right_ok = after.is_none_or(|ch| !(ch.is_alphanumeric() || ch == '_'));
        if left_ok && right_ok {
            return true;
        }
    }
    false
}

fn collect_theme_tags(
    lexicon: &CompiledLexiconV1,
    observation: &FactionNamingObservationV1,
) -> (Vec<String>, u128) {
    let mut text = String::new();
    text.push_str(&observation.display_name);
    text.push(' ');
    text.push_str(&observation.description);
    for industry in &observation.industries {
        text.push(' ');
        for tag in &industry.tags {
            text.push_str(tag);
            text.push(' ');
        }
    }
    let normalized = normalize_lookup(&text);
    let mut mask = 0_u128;
    let mut tags = BTreeSet::new();
    for alias in &lexicon.aliases {
        if matches_alias(&normalized, &alias.alias) {
            mask |= alias.tag_bit;
            tags.insert(alias.tag.clone());
        }
    }
    (tags.into_iter().collect(), mask)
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
            "academic",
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
            "defense",
            "repair",
            "salvage",
            "mining",
            "refining",
            "logistics",
            "military",
            "navy",
            "orbital",
            "research",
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
    if chinese_name.chars().count() > MAX_GENERATED_CHINESE_CHARS
        || english_name.chars().count() > MAX_GENERATED_ENGLISH_CHARS
    {
        return None;
    }
    if brand_zh
        .chars()
        .next_back()
        .zip(form.zh.chars().next())
        .is_some_and(|(left, right)| left == right)
    {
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
            })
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

fn base36_digit(value: u8) -> char {
    const DIGITS: &[u8; 36] = b"0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ";
    char::from(DIGITS[(value as usize) % 36])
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
        if round == 0 && brand_letters.len() >= 2 {
            candidates.push(brand_letters[..brand_letters.len().min(4)].to_owned());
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
        let prefix3 = if brand_letters.len() >= 3 {
            brand_letters[..3].to_owned()
        } else {
            let mut prefix = brand_letters.clone();
            while prefix.len() < 3 {
                prefix.push('X');
            }
            prefix
        };
        candidates.push(format!("{prefix3}{}", base36_digit(digest[0])));
        candidates.push(format!(
            "{}{}{}{}",
            all_letters[..2].to_owned(),
            base36_digit(digest[0]),
            base36_digit(digest[1]),
            base36_digit(digest[2])
        ));
        for candidate in candidates {
            if (2..=5).contains(&candidate.len()) && !used_tickers.contains(&candidate) {
                return Some(candidate);
            }
        }
    }
    None
}

fn sanitize_profile_component(value: &str) -> String {
    let mut output = String::new();
    for ch in value.chars() {
        if ch.is_ascii_alphanumeric() {
            output.push(ch.to_ascii_lowercase());
        } else if ch == '_' || ch == '-' || ch == ':' || ch == '.' {
            output.push(ch);
        } else {
            output.push('_');
        }
    }
    if output.is_empty() {
        "faction".to_owned()
    } else {
        output
    }
}

fn generate_with_lexicon(
    request: CompanyRuntimeNamingRequestV1,
    lexicon: &CompiledLexiconV1,
) -> Result<CompanyRuntimeNamingResultV1, CompanyRuntimeNamingErrorV1> {
    let existing_catalog = CompanyCatalogV1::of(request.existing_entries)
        .map_err(|_| CompanyRuntimeNamingErrorV1::InvalidInput)?;
    let mut entries: Vec<CompanyCatalogEntryV1> = existing_catalog.entries().to_vec();
    let mut by_company_id: BTreeSet<String> = BTreeSet::new();
    let mut by_faction_category: BTreeSet<(String, String)> = BTreeSet::new();
    let mut used_zh: BTreeSet<String> = BTreeSet::new();
    let mut used_en: BTreeSet<String> = BTreeSet::new();
    let mut used_tickers: BTreeSet<String> = BTreeSet::new();
    for entry in &entries {
        by_company_id.insert(entry.company_id().to_owned());
        by_faction_category.insert((
            normalize_lookup(entry.faction_id()),
            normalize_lookup(entry.category_id()),
        ));
        used_zh.insert(entry.chinese_name().to_owned());
        used_en.insert(normalize_lookup(entry.english_name()));
        used_tickers.insert(entry.ticker().to_owned());
    }

    let mut diagnostics = Vec::new();
    let mut manual_added_count = 0_u32;
    for manual in request.manual_entries {
        let category = normalize_lookup(manual.category_id());
        let faction = normalize_lookup(manual.faction_id());
        let key = (faction, category);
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
        if expected_id != manual.company_id() || category_index(&key.1).is_none() {
            diagnostics.push(manual_diagnostic(&manual, "MANUAL_ENTRY_INVALID"));
            continue;
        }
        if by_faction_category.contains(&key) {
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
        by_faction_category.insert(key);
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
        let has_industry = faction.industries.iter().any(|industry| {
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
        if !has_industry {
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

        let mut missing = Vec::new();
        for category in COMPANY_CATEGORIES_V1 {
            if !by_faction_category.contains(&(normalize_lookup(&faction_id), category.to_owned()))
            {
                missing.push(category);
            }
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

        let (matched_tags, matched_mask) = collect_theme_tags(lexicon, &faction);
        let mut generated_categories = Vec::new();
        let mut still_missing = Vec::new();
        let mut neutral_fallback = matched_mask == 0;
        let mut used_brand_keys: BTreeSet<CandidateKeyV1> = BTreeSet::new();
        for category in missing {
            let Some(category_index_value) = category_index(category) else {
                continue;
            };
            let category_mask = 1_u8 << category_index_value;
            let category_matched_mask = matched_mask & category_affinity_mask(category);
            let mut themed_candidates: Vec<(CandidateKeyV1, u8, i32)> = Vec::new();
            let mut neutral_candidates: Vec<(CandidateKeyV1, u8, i32)> = Vec::new();
            if let Some(candidates) = lexicon.candidates_by_category.get(&category_index_value) {
                for (key, properties) in candidates {
                    if category_matched_mask == 0 {
                        if properties.neutral {
                            neutral_candidates.push((*key, 0, properties.rhythm_score));
                        }
                    } else {
                        let score = (properties.tag_mask & category_matched_mask).count_ones();
                        if score > 0 {
                            themed_candidates.push((
                                *key,
                                u8::try_from(score).unwrap_or(255),
                                properties.rhythm_score,
                            ));
                        } else if properties.neutral {
                            neutral_candidates.push((*key, 0, properties.rhythm_score));
                        }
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
                let mut ranked: Vec<(u8, i32, u64, CandidateKeyV1)> = candidate_pool
                    .into_iter()
                    .filter(|(key, _, _)| !used_brand_keys.contains(key))
                    .map(|(key, score, rhythm)| {
                        (
                            score,
                            rhythm,
                            stable_u64(&[&faction_id, category, &format!("{key:?}")]),
                            key,
                        )
                    })
                    .collect();
                ranked.sort_by(|left, right| {
                    right
                        .0
                        .cmp(&left.0)
                        .then_with(|| right.1.cmp(&left.1))
                        .then_with(|| left.2.cmp(&right.2))
                        .then_with(|| left.3.cmp(&right.3))
                });
                'candidate_loop: for (_, _, _, key) in ranked {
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
                    let mut ordered_forms: Vec<(i32, u64, usize)> = form_indices
                        .iter()
                        .filter_map(|form_index| {
                            let form = lexicon.forms.get(*form_index)?;
                            if form.category_mask & category_mask == 0 {
                                return None;
                            }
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
                            Some((
                                rhythm.saturating_neg(),
                                stable_u64(&[&faction_id, category, &format!("{key:?}"), &form.id]),
                                *form_index,
                            ))
                        })
                        .collect();
                    ordered_forms.sort_by_key(|(penalty, hash, index)| (*penalty, *hash, *index));
                    for (_, _, form_index) in ordered_forms {
                        let form = &lexicon.forms[form_index];
                        let chinese_name = format!("{}{}", view.zh, form.zh);
                        let english_name = format!("{} {}", view.en, form.en);
                        if used_zh.contains(&chinese_name)
                            || used_en.contains(&english_name.to_lowercase())
                        {
                            continue;
                        }
                        let seed = stable_u64(&[&faction_id, category, &english_name]);
                        let Some(ticker) = assign_ticker(&view.en, &form.en, seed, &used_tickers)
                        else {
                            continue;
                        };
                        let profile_id = format!(
                            "company.{}.{}.primary",
                            sanitize_profile_component(&faction_id),
                            category
                        );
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
                            profile_id,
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
                        by_faction_category
                            .insert((normalize_lookup(&faction_id), category.to_owned()));
                        used_zh.insert(chinese_name);
                        used_en.insert(english_name.to_lowercase());
                        used_tickers.insert(ticker);
                        used_brand_keys.insert(key);
                        entries.push(entry.clone());
                        generated_count = generated_count
                            .checked_add(1)
                            .ok_or(CompanyRuntimeNamingErrorV1::InvalidInput)?;
                        generated_categories.push(category.to_owned());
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
                still_missing.push(category.to_owned());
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
            player_owned: false,
            functional: true,
            building: false,
            upgrading: false,
            tags: tags.iter().map(|value| (*value).to_owned()).collect(),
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
    fn generates_five_bilingual_categories_with_unique_names_and_tickers() {
        let lexicon = test_lexicon();
        let result = generate_with_lexicon(
            request(vec![faction("mod-a", "miners", "A frontier mining polity")]),
            &lexicon,
        )
        .expect("generation");
        assert_eq!(
            result.catalog.entries().len(),
            5,
            "diagnostics={:?}",
            result.diagnostics
        );
        assert_eq!(result.generated_count, 5);
        let mut tickers = BTreeSet::new();
        for entry in result.catalog.entries() {
            assert!(tickers.insert(entry.ticker().to_owned()));
            assert!(entry.catalog_source() == COMPANY_RUNTIME_GENERATED_CATALOG_SOURCE_V1);
        }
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
            "company.miners.civil.other",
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
                .find_by_faction_category("miners", "resources")
                .expect("resources"),
            &manual
        );
        assert_eq!(result.manual_added_count, 1);
        assert_eq!(result.generated_count, 3);
        assert!(result
            .diagnostics
            .iter()
            .any(|diagnostic| diagnostic.reason_code == "MANUAL_ENTRY_IGNORED_EXISTING"));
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
        let mut input = request(vec![
            no_industry,
            structure_only,
            building,
            hidden,
            override_hidden,
            private_only,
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
        assert_eq!(by_faction["declared"].outcome, "GENERATED");
        assert_eq!(
            result
                .catalog
                .entries()
                .iter()
                .filter(|entry| entry.faction_id() == "declared")
                .count(),
            5
        );
    }

    #[test]
    fn generated_names_and_tickers_remain_unique_across_many_factions() {
        let lexicon = production_lexicon().expect("production lexicon");
        let mut factions = Vec::new();
        for index in 0..24 {
            factions.push(faction(
                "mod-a",
                &format!("miners_{index}"),
                "frontier mining and heavy industry polity",
            ));
        }
        let result = generate_with_lexicon(request(factions), lexicon).expect("generation");
        assert_eq!(result.catalog.entries().len(), 120);
        let mut company_ids = BTreeSet::new();
        let mut zh = BTreeSet::new();
        let mut en = BTreeSet::new();
        let mut tickers = BTreeSet::new();
        for entry in result.catalog.entries() {
            assert!(company_ids.insert(entry.company_id().to_owned()));
            assert!(zh.insert(entry.chinese_name().to_owned()));
            assert!(en.insert(entry.english_name().to_lowercase()));
            assert!(tickers.insert(entry.ticker().to_owned()));
        }
    }

    #[test]
    fn production_lexicon_builds_and_names_a_themed_faction() {
        let lexicon = build_lexicon(
            include_str!("../data/company_naming/brand_roots.tsv"),
            include_str!("../data/company_naming/brand_modifiers.tsv"),
            include_str!("../data/company_naming/brand_heads.tsv"),
            include_str!("../data/company_naming/company_forms.tsv"),
            include_str!("../data/company_naming/theme_aliases.tsv"),
        )
        .expect("production lexicon");
        assert!(lexicon.roots.len() >= 160, "roots={}", lexicon.roots.len());
        assert!(
            lexicon.modifiers.len() >= 140,
            "modifiers={}",
            lexicon.modifiers.len()
        );
        assert!(lexicon.forms.len() >= 40, "forms={}", lexicon.forms.len());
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
        assert!(combo_count >= 15_000, "comboCount={combo_count}");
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
        assert_eq!(result.catalog.entries().len(), 5);
        for entry in result.catalog.entries() {
            assert!(entry.chinese_name().chars().count() <= MAX_GENERATED_CHINESE_CHARS);
            assert!(entry.english_name().chars().count() <= MAX_GENERATED_ENGLISH_CHARS);
        }
    }
}
