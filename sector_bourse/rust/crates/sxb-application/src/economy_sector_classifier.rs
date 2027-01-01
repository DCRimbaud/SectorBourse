//! 经济行业分类规则快照、最低风险默认规则与确定性冲突裁决。
//!
//! 职责：归一提供者与规则身份、按优先级匹配观察、判断同优先级目标冲突并输出稳定聚合身份。
//! 边界：只消费显式不可变观察和规则，不读取游戏、UI、文件、账本或持久化状态，也不构造规范哈希。

use std::collections::BTreeSet;

/// 单条规则匹配失败或规则集合无效。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EconomyClassifierErrorV1 {
    /// 提供者标识为空。
    BlankProviderId,
    /// 同一归一提供者被注册两次。
    DuplicateProvider,
    /// 同一限定规则键被注册两次。
    DuplicateRule,
    /// 规则、观察或枚举输入缺字段或不合法。
    InvalidInput,
}

impl EconomyClassifierErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::BlankProviderId => "SXB-ECONOMY-CLASSIFIER-PROVIDER-ID",
            Self::DuplicateProvider => "SXB-ECONOMY-CLASSIFIER-DUPLICATE-PROVIDER",
            Self::DuplicateRule => "SXB-ECONOMY-CLASSIFIER-DUPLICATE-RULE",
            Self::InvalidInput => "SXB-ECONOMY-CLASSIFIER-INPUT",
        }
    }
}

/// 分类结果状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EconomyClassificationStatusV1 {
    /// 存在唯一胜出语义定义。
    Classified,
    /// 没有任何规则匹配。
    Unclassified,
    /// 最高优先级匹配规则指向不同语义定义。
    Conflict,
}

impl EconomyClassificationStatusV1 {
    /// 返回稳定名称。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Classified => "CLASSIFIED",
            Self::Unclassified => "UNCLASSIFIED",
            Self::Conflict => "CONFLICT",
        }
    }
}

/// 中性经济角色。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub enum EconomySectorRoleV1 {
    /// 初级生产。
    Productive,
    /// 加工。
    Processing,
    /// 制造。
    Manufacturing,
    /// 物流。
    Logistics,
    /// 服务。
    Services,
    /// 防务。
    Defense,
    /// 治理。
    Governance,
    /// 社会活动。
    Social,
    /// 资本工程。
    CapitalProject,
    /// 研究。
    Research,
    /// 金融。
    Finance,
    /// 无法分类。
    Unclassified,
}

impl EconomySectorRoleV1 {
    /// 解析严格枚举名称。
    #[must_use]
    pub fn from_name(value: &str) -> Option<Self> {
        match value {
            "PRODUCTIVE" => Some(Self::Productive),
            "PROCESSING" => Some(Self::Processing),
            "MANUFACTURING" => Some(Self::Manufacturing),
            "LOGISTICS" => Some(Self::Logistics),
            "SERVICES" => Some(Self::Services),
            "DEFENSE" => Some(Self::Defense),
            "GOVERNANCE" => Some(Self::Governance),
            "SOCIAL" => Some(Self::Social),
            "CAPITAL_PROJECT" => Some(Self::CapitalProject),
            "RESEARCH" => Some(Self::Research),
            "FINANCE" => Some(Self::Finance),
            "UNCLASSIFIED" => Some(Self::Unclassified),
            _ => None,
        }
    }

    /// 返回稳定枚举名称。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Productive => "PRODUCTIVE",
            Self::Processing => "PROCESSING",
            Self::Manufacturing => "MANUFACTURING",
            Self::Logistics => "LOGISTICS",
            Self::Services => "SERVICES",
            Self::Defense => "DEFENSE",
            Self::Governance => "GOVERNANCE",
            Self::Social => "SOCIAL",
            Self::CapitalProject => "CAPITAL_PROJECT",
            Self::Research => "RESEARCH",
            Self::Finance => "FINANCE",
            Self::Unclassified => "UNCLASSIFIED",
        }
    }
}

/// 聚合范围。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum EconomyAggregationKindV1 {
    /// 同势力同语义行业跨市场聚合。
    FactionSector,
    /// 未分类行业保留原始身份。
    FactionUnclassifiedIndustry,
}

impl EconomyAggregationKindV1 {
    /// 返回稳定名称。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::FactionSector => "FACTION_SECTOR",
            Self::FactionUnclassifiedIndustry => "FACTION_UNCLASSIFIED_INDUSTRY",
        }
    }
}

/// 规则条件；每个非空组都必须命中，同组值为 OR。
#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub struct EconomyRuleCriteriaV1 {
    /// 接受的规范化行业标识。
    pub industry_ids: Vec<String>,
    /// 接受的规范化行业标签。
    pub industry_tags: Vec<String>,
    /// 接受的规范化行业类别。
    pub industry_categories: Vec<String>,
    /// 接受的规范化商品标识。
    pub commodity_ids: Vec<String>,
    /// 接受的规范化商品标签。
    pub commodity_tags: Vec<String>,
    /// 接受的规范化商品类别。
    pub commodity_categories: Vec<String>,
}

impl EconomyRuleCriteriaV1 {
    fn has_any(&self) -> bool {
        !self.industry_ids.is_empty()
            || !self.industry_tags.is_empty()
            || !self.industry_categories.is_empty()
            || !self.commodity_ids.is_empty()
            || !self.commodity_tags.is_empty()
            || !self.commodity_categories.is_empty()
    }

    fn matches(&self, observation: &EconomyIndustryObservationFactV1) -> bool {
        if !self.industry_ids.is_empty()
            && !self
                .industry_ids
                .contains(&observation.normalized_industry_id)
        {
            return false;
        }
        if !self.industry_tags.is_empty() && !contains_any(&self.industry_tags, &observation.tags) {
            return false;
        }
        if !self.industry_categories.is_empty()
            && !contains_any(&self.industry_categories, &observation.categories)
        {
            return false;
        }
        if !self.commodity_ids.is_empty()
            && !observation.commodities.iter().any(|commodity| {
                self.commodity_ids
                    .contains(&commodity.normalized_commodity_id)
            })
        {
            return false;
        }
        if !self.commodity_tags.is_empty()
            && !observation
                .commodities
                .iter()
                .any(|commodity| contains_any(&self.commodity_tags, &commodity.tags))
        {
            return false;
        }
        if !self.commodity_categories.is_empty()
            && !observation
                .commodities
                .iter()
                .any(|commodity| contains_any(&self.commodity_categories, &commodity.categories))
        {
            return false;
        }
        true
    }
}

/// 规则目标语义行业。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomySectorDefinitionV1 {
    /// 规范化稳定行业标识。
    pub sector_id: String,
    /// 中性角色。
    pub role: EconomySectorRoleV1,
}

/// 单条声明式分类规则。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomySectorRuleFactV1 {
    /// 提供者内稳定规则标识。
    pub rule_id: String,
    /// 非负优先级。
    pub priority: i32,
    /// 匹配条件。
    pub criteria: EconomyRuleCriteriaV1,
    /// 胜出目标。
    pub target: EconomySectorDefinitionV1,
}

/// 一个显式或内置规则提供者。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomySectorRuleProviderFactV1 {
    /// 提供者标识。
    pub provider_id: String,
    /// 该提供者快照的规则。
    pub rules: Vec<EconomySectorRuleFactV1>,
}

/// 一条规范化商品观察。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyCommodityObservationFactV1 {
    /// 规范化商品标识。
    pub normalized_commodity_id: String,
    /// 规范化标签。
    pub tags: Vec<String>,
    /// 规范化类别。
    pub categories: Vec<String>,
}

/// 一条待分类行业观察。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomyIndustryObservationFactV1 {
    /// 规范化派系标识。
    pub normalized_faction_id: String,
    /// 规范化行业标识。
    pub normalized_industry_id: String,
    /// 规范化行业标签。
    pub tags: Vec<String>,
    /// 规范化行业类别。
    pub categories: Vec<String>,
    /// 关联商品。
    pub commodities: Vec<EconomyCommodityObservationFactV1>,
}

/// 单条观察的确定性分类决策。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomySectorClassificationDecisionV1 {
    /// 分类状态。
    pub status: EconomyClassificationStatusV1,
    /// 胜出语义定义；仅已分类时存在。
    pub sector: Option<EconomySectorDefinitionV1>,
    /// 所选限定规则键；仅已分类时存在。
    pub selected_rule_key: Option<String>,
    /// 最高优先级匹配规则键，稳定升序。
    pub candidate_rule_keys: Vec<String>,
    /// 默认聚合范围。
    pub aggregation_kind: EconomyAggregationKindV1,
    /// 默认聚合身份。
    pub aggregation_identity: String,
}

/// 执行一次无状态行业分类。
pub fn classify_economy_sectors(
    include_vanilla_defaults: bool,
    providers: &[EconomySectorRuleProviderFactV1],
    observations: &[EconomyIndustryObservationFactV1],
) -> Result<Vec<EconomySectorClassificationDecisionV1>, EconomyClassifierErrorV1> {
    let providers_snapshot = snapshot_rules(include_vanilla_defaults, providers)?;
    let decisions = observations
        .iter()
        .map(|observation| classify_one(observation, &providers_snapshot))
        .collect::<Result<Vec<_>, _>>()?;
    Ok(decisions)
}

struct RegisteredRule {
    provider_id: String,
    rule: EconomySectorRuleFactV1,
}

impl RegisteredRule {
    fn qualified_key(&self) -> String {
        format!("{}:{}", self.provider_id, self.rule.rule_id)
    }
}

fn snapshot_rules(
    include_vanilla_defaults: bool,
    custom_providers: &[EconomySectorRuleProviderFactV1],
) -> Result<Vec<RegisteredRule>, EconomyClassifierErrorV1> {
    let mut providers = Vec::new();
    if include_vanilla_defaults {
        providers.push(vanilla_provider());
    }
    providers.extend(custom_providers.iter().cloned());

    let mut provider_ids = BTreeSet::new();
    let mut qualified_rule_ids = BTreeSet::new();
    let mut registered = Vec::new();
    for provider in providers {
        let provider_id = provider.provider_id.trim().to_lowercase();
        if provider_id.is_empty() {
            return Err(EconomyClassifierErrorV1::BlankProviderId);
        }
        if !provider_ids.insert(provider_id.clone()) {
            return Err(EconomyClassifierErrorV1::DuplicateProvider);
        }
        for rule in provider.rules {
            if rule.rule_id.trim().is_empty()
                || rule.priority < 0
                || !rule.criteria.has_any()
                || rule.target.sector_id.trim().is_empty()
                || rule.target.role == EconomySectorRoleV1::Unclassified
            {
                return Err(EconomyClassifierErrorV1::InvalidInput);
            }
            let qualified_key = format!("{provider_id}:{}", rule.rule_id);
            if !qualified_rule_ids.insert(qualified_key) {
                return Err(EconomyClassifierErrorV1::DuplicateRule);
            }
            registered.push(RegisteredRule {
                provider_id: provider_id.clone(),
                rule,
            });
        }
    }
    registered.sort_by(|left, right| {
        right
            .rule
            .priority
            .cmp(&left.rule.priority)
            .then_with(|| left.provider_id.cmp(&right.provider_id))
            .then_with(|| left.rule.rule_id.cmp(&right.rule.rule_id))
    });
    Ok(registered)
}

fn classify_one(
    observation: &EconomyIndustryObservationFactV1,
    rules: &[RegisteredRule],
) -> Result<EconomySectorClassificationDecisionV1, EconomyClassifierErrorV1> {
    let matches = highest_precedence_matches(observation, rules);
    if matches.is_empty() {
        return unclassified(observation);
    }
    let mut target_hashes = BTreeSet::new();
    let mut candidate_keys = Vec::with_capacity(matches.len());
    for matched in &matches {
        target_hashes.insert((
            matched.rule.target.sector_id.clone(),
            matched.rule.target.role.as_str(),
        ));
        candidate_keys.push(matched.qualified_key());
    }
    candidate_keys.sort();
    if target_hashes.len() > 1 {
        return Ok(EconomySectorClassificationDecisionV1 {
            status: EconomyClassificationStatusV1::Conflict,
            sector: None,
            selected_rule_key: None,
            candidate_rule_keys: candidate_keys,
            aggregation_kind: EconomyAggregationKindV1::FactionUnclassifiedIndustry,
            aggregation_identity: observation.normalized_industry_id.clone(),
        });
    }
    let selected = matches[0];
    Ok(EconomySectorClassificationDecisionV1 {
        status: EconomyClassificationStatusV1::Classified,
        sector: Some(selected.rule.target.clone()),
        selected_rule_key: Some(selected.qualified_key()),
        candidate_rule_keys: candidate_keys,
        aggregation_kind: EconomyAggregationKindV1::FactionSector,
        aggregation_identity: selected.rule.target.sector_id.clone(),
    })
}

fn unclassified(
    observation: &EconomyIndustryObservationFactV1,
) -> Result<EconomySectorClassificationDecisionV1, EconomyClassifierErrorV1> {
    if observation.normalized_faction_id.is_empty() || observation.normalized_industry_id.is_empty()
    {
        return Err(EconomyClassifierErrorV1::InvalidInput);
    }
    Ok(EconomySectorClassificationDecisionV1 {
        status: EconomyClassificationStatusV1::Unclassified,
        sector: None,
        selected_rule_key: None,
        candidate_rule_keys: Vec::new(),
        aggregation_kind: EconomyAggregationKindV1::FactionUnclassifiedIndustry,
        aggregation_identity: observation.normalized_industry_id.clone(),
    })
}

fn highest_precedence_matches<'a>(
    observation: &EconomyIndustryObservationFactV1,
    rules: &'a [RegisteredRule],
) -> Vec<&'a RegisteredRule> {
    let mut matches = Vec::new();
    let mut priority = None;
    for registered in rules {
        if !registered.rule.criteria.matches(observation) {
            continue;
        }
        match priority {
            None => priority = Some(registered.rule.priority),
            Some(current) if registered.rule.priority != current => break,
            Some(_) => {}
        }
        matches.push(registered);
    }
    matches
}

fn contains_any(accepted: &[String], observed: &[String]) -> bool {
    observed.iter().any(|value| accepted.contains(value))
}

fn vanilla_provider() -> EconomySectorRuleProviderFactV1 {
    let mut rules = Vec::new();
    add_exact(
        &mut rules,
        "farming",
        "food_production",
        EconomySectorRoleV1::Productive,
        &["farming"],
    );
    add_exact(
        &mut rules,
        "aquaculture",
        "food_production",
        EconomySectorRoleV1::Productive,
        &["aquaculture"],
    );
    add_exact(
        &mut rules,
        "mining",
        "mining",
        EconomySectorRoleV1::Productive,
        &["mining", "techmining"],
    );
    add_exact(
        &mut rules,
        "refining",
        "refining",
        EconomySectorRoleV1::Processing,
        &["refining"],
    );
    add_exact(
        &mut rules,
        "fuel-production",
        "energy_processing",
        EconomySectorRoleV1::Processing,
        &["fuelprod"],
    );
    add_exact(
        &mut rules,
        "heavy-industry",
        "heavy_industry",
        EconomySectorRoleV1::Manufacturing,
        &["heavyindustry", "orbitalworks"],
    );
    add_exact(
        &mut rules,
        "light-industry",
        "consumer_goods",
        EconomySectorRoleV1::Manufacturing,
        &["lightindustry"],
    );
    add_exact(
        &mut rules,
        "commerce",
        "commercial_services",
        EconomySectorRoleV1::Services,
        &["commerce"],
    );
    add_exact(
        &mut rules,
        "logistics",
        "logistics",
        EconomySectorRoleV1::Logistics,
        &["spaceport", "megaport", "waystation"],
    );
    add_exact(
        &mut rules,
        "defense",
        "fleet_services",
        EconomySectorRoleV1::Services,
        &[
            "militarybase",
            "patrolhq",
            "highcommand",
            "grounddefenses",
            "heavybatteries",
            "battlestation",
            "starfortress",
            "orbitalstation",
        ],
    );
    add_exact(
        &mut rules,
        "population",
        "fleet_services",
        EconomySectorRoleV1::Services,
        &["population"],
    );
    add_exact(
        &mut rules,
        "planetary-shield",
        "planetary_infrastructure",
        EconomySectorRoleV1::CapitalProject,
        &["planetaryshield"],
    );
    add_exact(
        &mut rules,
        "cryosanctum",
        "medical_sciences",
        EconomySectorRoleV1::Research,
        &["cryosanctum"],
    );

    add_tag_fallback(
        &mut rules,
        "tag-mining",
        "mining",
        EconomySectorRoleV1::Productive,
        "mining",
    );
    add_tag_fallback(
        &mut rules,
        "tag-food-production",
        "food_production",
        EconomySectorRoleV1::Productive,
        "farming",
    );
    add_tag_fallback(
        &mut rules,
        "tag-refining",
        "refining",
        EconomySectorRoleV1::Processing,
        "refining",
    );
    add_tag_fallback(
        &mut rules,
        "tag-heavy-industry",
        "heavy_industry",
        EconomySectorRoleV1::Manufacturing,
        "heavyindustry",
    );
    add_tag_fallback(
        &mut rules,
        "tag-logistics",
        "logistics",
        EconomySectorRoleV1::Logistics,
        "spaceport",
    );
    add_tag_fallback(
        &mut rules,
        "tag-military",
        "fleet_services",
        EconomySectorRoleV1::Services,
        "military",
    );
    add_tag_fallback(
        &mut rules,
        "tag-population",
        "fleet_services",
        EconomySectorRoleV1::Services,
        "population",
    );
    add_category_fallback(
        &mut rules,
        "category-agriculture",
        "food_production",
        EconomySectorRoleV1::Productive,
        &["agriculture", "farming", "aquaculture"],
    );
    add_category_fallback(
        &mut rules,
        "category-research",
        "medical_sciences",
        EconomySectorRoleV1::Research,
        &["research"],
    );
    add_commodity_sector_rules(&mut rules);
    add_commodity_source_rules(&mut rules);
    EconomySectorRuleProviderFactV1 {
        provider_id: "vanilla".to_owned(),
        rules,
    }
}

fn add_commodity_sector_rules(rules: &mut Vec<EconomySectorRuleFactV1>) {
    for (sector_id, role) in [
        ("food_production", EconomySectorRoleV1::Productive),
        ("mining", EconomySectorRoleV1::Productive),
        ("refining", EconomySectorRoleV1::Processing),
        ("energy_processing", EconomySectorRoleV1::Processing),
        ("heavy_industry", EconomySectorRoleV1::Manufacturing),
        ("consumer_goods", EconomySectorRoleV1::Manufacturing),
        ("fleet_services", EconomySectorRoleV1::Services),
        ("medical_sciences", EconomySectorRoleV1::Research),
        ("advanced_materials", EconomySectorRoleV1::Manufacturing),
    ] {
        rules.push(EconomySectorRuleFactV1 {
            rule_id: format!("commodity-anchor-{sector_id}"),
            priority: 260,
            criteria: EconomyRuleCriteriaV1 {
                commodity_categories: vec![format!("commodity_sector_{sector_id}")],
                ..EconomyRuleCriteriaV1::default()
            },
            target: EconomySectorDefinitionV1 {
                sector_id: sector_id.to_owned(),
                role,
            },
        });
    }
}

fn add_commodity_source_rules(rules: &mut Vec<EconomySectorRuleFactV1>) {
    for (sector_id, role) in [
        ("food_production", EconomySectorRoleV1::Productive),
        ("mining", EconomySectorRoleV1::Productive),
        ("refining", EconomySectorRoleV1::Processing),
        ("energy_processing", EconomySectorRoleV1::Processing),
        ("heavy_industry", EconomySectorRoleV1::Manufacturing),
        ("consumer_goods", EconomySectorRoleV1::Manufacturing),
        ("fleet_services", EconomySectorRoleV1::Services),
        ("medical_sciences", EconomySectorRoleV1::Research),
        ("advanced_materials", EconomySectorRoleV1::Manufacturing),
    ] {
        rules.push(EconomySectorRuleFactV1 {
            rule_id: format!("commodity-source-{sector_id}"),
            priority: 320,
            criteria: EconomyRuleCriteriaV1 {
                industry_ids: vec![format!("commodity_source_{sector_id}")],
                ..EconomyRuleCriteriaV1::default()
            },
            target: EconomySectorDefinitionV1 {
                sector_id: sector_id.to_owned(),
                role,
            },
        });
    }
}

fn add_exact(
    rules: &mut Vec<EconomySectorRuleFactV1>,
    rule_id: &str,
    sector_id: &str,
    role: EconomySectorRoleV1,
    industry_ids: &[&str],
) {
    rules.push(EconomySectorRuleFactV1 {
        rule_id: rule_id.to_owned(),
        priority: 300,
        criteria: EconomyRuleCriteriaV1 {
            industry_ids: strings(industry_ids),
            ..EconomyRuleCriteriaV1::default()
        },
        target: EconomySectorDefinitionV1 {
            sector_id: sector_id.to_owned(),
            role,
        },
    });
}

fn add_tag_fallback(
    rules: &mut Vec<EconomySectorRuleFactV1>,
    rule_id: &str,
    sector_id: &str,
    role: EconomySectorRoleV1,
    tag: &str,
) {
    rules.push(EconomySectorRuleFactV1 {
        rule_id: rule_id.to_owned(),
        priority: 100,
        criteria: EconomyRuleCriteriaV1 {
            industry_tags: vec![tag.to_owned()],
            ..EconomyRuleCriteriaV1::default()
        },
        target: EconomySectorDefinitionV1 {
            sector_id: sector_id.to_owned(),
            role,
        },
    });
}

fn add_category_fallback(
    rules: &mut Vec<EconomySectorRuleFactV1>,
    rule_id: &str,
    sector_id: &str,
    role: EconomySectorRoleV1,
    categories: &[&str],
) {
    rules.push(EconomySectorRuleFactV1 {
        rule_id: rule_id.to_owned(),
        priority: 100,
        criteria: EconomyRuleCriteriaV1 {
            industry_categories: strings(categories),
            ..EconomyRuleCriteriaV1::default()
        },
        target: EconomySectorDefinitionV1 {
            sector_id: sector_id.to_owned(),
            role,
        },
    });
}

fn strings(values: &[&str]) -> Vec<String> {
    values.iter().map(|value| (*value).to_owned()).collect()
}

#[cfg(test)]
mod tests {
    use super::{
        classify_economy_sectors, EconomyAggregationKindV1, EconomyClassifierErrorV1,
        EconomyCommodityObservationFactV1, EconomyIndustryObservationFactV1, EconomyRuleCriteriaV1,
        EconomySectorDefinitionV1, EconomySectorRoleV1, EconomySectorRuleFactV1,
        EconomySectorRuleProviderFactV1,
    };

    #[test]
    fn vanilla_defaults_map_exact_industries_and_roles() {
        let observations = vec![
            observation("hegemony", "farming"),
            observation("hegemony", "refining"),
            observation("hegemony", "heavyindustry"),
            observation("hegemony", "spaceport"),
        ];
        let decisions = classify_economy_sectors(true, &[], &observations).expect("classification");
        assert_eq!(
            decisions[0].sector.as_ref().expect("farming").sector_id,
            "food_production"
        );
        assert_eq!(
            decisions[1].sector.as_ref().expect("refining").role,
            EconomySectorRoleV1::Processing
        );
        assert_eq!(
            decisions[2].sector.as_ref().expect("heavy").sector_id,
            "heavy_industry"
        );
        assert_eq!(
            decisions[3].sector.as_ref().expect("spaceport").role,
            EconomySectorRoleV1::Logistics
        );
    }

    #[test]
    fn custom_rules_match_industry_and_commodity_identifiers() {
        let provider = provider(
            "custom-provider",
            vec![
                rule(
                    "academy",
                    600,
                    criteria(vec!["custom_academy"], Vec::new(), Vec::new(), Vec::new()),
                    "education_services",
                    EconomySectorRoleV1::Services,
                ),
                rule(
                    "parts-manufacturing",
                    550,
                    EconomyRuleCriteriaV1 {
                        commodity_ids: vec!["custom_parts".to_owned()],
                        ..EconomyRuleCriteriaV1::default()
                    },
                    "advanced_manufacturing",
                    EconomySectorRoleV1::Manufacturing,
                ),
            ],
        );
        let decisions = classify_economy_sectors(
            true,
            &[provider],
            &[
                observation("hegemony", "Custom_Academy"),
                EconomyIndustryObservationFactV1 {
                    normalized_faction_id: "hegemony".to_owned(),
                    normalized_industry_id: "custom_admanuf".to_owned(),
                    tags: vec!["industrial".to_owned()],
                    categories: Vec::new(),
                    commodities: vec![commodity("custom_parts")],
                },
            ],
        )
        .expect("classification");
        assert_eq!(
            decisions[0].sector.as_ref().expect("academy").sector_id,
            "education_services"
        );
        assert_eq!(
            decisions[1].sector.as_ref().expect("parts").sector_id,
            "advanced_manufacturing"
        );
    }

    #[test]
    fn public_tags_support_capital_project_without_mod_specific_branching() {
        let provider = provider(
            "custom-provider",
            vec![rule(
                "capital-project",
                700,
                EconomyRuleCriteriaV1 {
                    industry_tags: vec![
                        "capital_project".to_owned(),
                        "planetary_engineering".to_owned(),
                    ],
                    ..EconomyRuleCriteriaV1::default()
                },
                "capital_project",
                EconomySectorRoleV1::CapitalProject,
            )],
        );
        let decision = classify_economy_sectors(
            true,
            &[provider],
            &[EconomyIndustryObservationFactV1 {
                normalized_faction_id: "hegemony".to_owned(),
                normalized_industry_id: "example_capital_array".to_owned(),
                tags: vec!["capital_project".to_owned(), "structure".to_owned()],
                categories: Vec::new(),
                commodities: Vec::new(),
            }],
        )
        .expect("classification")
        .remove(0);
        assert_eq!(
            decision.sector.as_ref().expect("sector").role,
            EconomySectorRoleV1::CapitalProject
        );
    }

    #[test]
    fn unknown_observation_keeps_raw_identity_in_unclassified_aggregation() {
        let decision = classify_economy_sectors(
            true,
            &[],
            &[observation("unknown_faction", "Mystery_Industry")],
        )
        .expect("classification")
        .remove(0);
        assert!(decision.sector.is_none());
        assert!(decision.candidate_rule_keys.is_empty());
        assert_eq!(
            decision.aggregation_kind,
            EconomyAggregationKindV1::FactionUnclassifiedIndustry
        );
        assert_eq!(decision.aggregation_identity, "mystery_industry");
    }

    #[test]
    fn same_priority_conflicts_are_stable_and_higher_priority_resolves() {
        let alpha = provider(
            "alpha",
            vec![rule(
                "conflict",
                500,
                criteria(
                    vec!["conflict_industry"],
                    Vec::new(),
                    Vec::new(),
                    Vec::new(),
                ),
                "sector_a",
                EconomySectorRoleV1::Processing,
            )],
        );
        let bravo = provider(
            "bravo",
            vec![rule(
                "conflict",
                500,
                criteria(
                    vec!["conflict_industry"],
                    Vec::new(),
                    Vec::new(),
                    Vec::new(),
                ),
                "sector_b",
                EconomySectorRoleV1::Manufacturing,
            )],
        );
        let source = observation("faction-a", "conflict_industry");
        let first = classify_economy_sectors(
            true,
            &[alpha.clone(), bravo.clone()],
            std::slice::from_ref(&source),
        )
        .expect("first");
        let reversed = classify_economy_sectors(
            true,
            &[bravo.clone(), alpha.clone()],
            std::slice::from_ref(&source),
        )
        .expect("reversed");
        assert_eq!(first, reversed);
        assert_eq!(
            first[0].candidate_rule_keys,
            vec!["alpha:conflict", "bravo:conflict"]
        );

        let override_provider = provider(
            "override",
            vec![rule(
                "override",
                600,
                criteria(
                    vec!["conflict_industry"],
                    Vec::new(),
                    Vec::new(),
                    Vec::new(),
                ),
                "sector_c",
                EconomySectorRoleV1::Services,
            )],
        );
        let resolved =
            classify_economy_sectors(true, &[alpha, bravo, override_provider], &[source])
                .expect("resolved");
        assert_eq!(
            resolved[0].sector.as_ref().expect("sector").sector_id,
            "sector_c"
        );
        assert_eq!(
            resolved[0].selected_rule_key.as_deref(),
            Some("override:override")
        );
    }

    #[test]
    fn disabled_vanilla_fallback_leaves_default_industries_unclassified() {
        let decision =
            classify_economy_sectors(false, &[], &[observation("faction-a", "heavyindustry")])
                .expect("classification")
                .remove(0);
        assert!(decision.sector.is_none());
    }

    #[test]
    fn duplicate_provider_and_qualified_rule_fail_closed() {
        let duplicate_provider = EconomySectorRuleProviderFactV1 {
            provider_id: " Same ".to_owned(),
            rules: Vec::new(),
        };
        assert_eq!(
            classify_economy_sectors(
                false,
                &[duplicate_provider.clone(), duplicate_provider],
                &[],
            ),
            Err(EconomyClassifierErrorV1::DuplicateProvider)
        );
        let provider = provider(
            "same",
            vec![
                rule(
                    "rule",
                    1,
                    criteria(vec!["a"], Vec::new(), Vec::new(), Vec::new()),
                    "sector_a",
                    EconomySectorRoleV1::Services,
                ),
                rule(
                    "rule",
                    2,
                    criteria(vec!["b"], Vec::new(), Vec::new(), Vec::new()),
                    "sector_b",
                    EconomySectorRoleV1::Services,
                ),
            ],
        );
        assert_eq!(
            classify_economy_sectors(false, &[provider], &[]),
            Err(EconomyClassifierErrorV1::DuplicateRule)
        );
    }

    fn observation(faction: &str, industry: &str) -> EconomyIndustryObservationFactV1 {
        EconomyIndustryObservationFactV1 {
            normalized_faction_id: faction.to_ascii_lowercase(),
            normalized_industry_id: industry.to_ascii_lowercase(),
            tags: Vec::new(),
            categories: Vec::new(),
            commodities: Vec::new(),
        }
    }

    fn commodity(id: &str) -> EconomyCommodityObservationFactV1 {
        EconomyCommodityObservationFactV1 {
            normalized_commodity_id: id.to_ascii_lowercase(),
            tags: Vec::new(),
            categories: Vec::new(),
        }
    }

    fn provider(
        provider_id: &str,
        rules: Vec<EconomySectorRuleFactV1>,
    ) -> EconomySectorRuleProviderFactV1 {
        EconomySectorRuleProviderFactV1 {
            provider_id: provider_id.to_owned(),
            rules,
        }
    }

    fn rule(
        rule_id: &str,
        priority: i32,
        criteria: EconomyRuleCriteriaV1,
        sector_id: &str,
        role: EconomySectorRoleV1,
    ) -> EconomySectorRuleFactV1 {
        EconomySectorRuleFactV1 {
            rule_id: rule_id.to_owned(),
            priority,
            criteria,
            target: EconomySectorDefinitionV1 {
                sector_id: sector_id.to_owned(),
                role,
            },
        }
    }

    fn criteria(
        industry_ids: Vec<&str>,
        industry_tags: Vec<&str>,
        commodity_ids: Vec<&str>,
        commodity_tags: Vec<&str>,
    ) -> EconomyRuleCriteriaV1 {
        EconomyRuleCriteriaV1 {
            industry_ids: industry_ids.into_iter().map(str::to_owned).collect(),
            industry_tags: industry_tags.into_iter().map(str::to_owned).collect(),
            commodity_ids: commodity_ids.into_iter().map(str::to_owned).collect(),
            commodity_tags: commodity_tags.into_iter().map(str::to_owned).collect(),
            ..EconomyRuleCriteriaV1::default()
        }
    }
}
