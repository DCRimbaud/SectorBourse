//! 已提交公司生命周期到只读产品指数定义的确定性规划。
//!
//! 职责：筛选合资格公司、生成综合/行业/势力指数、稳定分组排序、等权分配和资源键派生。
//! 边界：不读取游戏、价格、UI、文件或持久化状态，也不计算最终产品目录规范哈希。

use std::collections::BTreeMap;

use sha2::{Digest, Sha256};

/// 综合指数稳定产品身份。
pub const COMPOSITE_INDEX_ID: &str = "sxb-composite";
/// 综合指数稳定显示资源键。
pub const COMPOSITE_DISPLAY_NAME_KEY: &str = "sxb.index.composite";

const WEIGHT_DENOMINATOR: i64 = 1_000_000;
const MAX_COMPANY_ID_CHARACTERS: usize = 61;

/// 产品指数规划输入或公司集合无效。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ProductIndexPlanErrorV1 {
    /// 策略范围、标识或金额无效。
    InvalidInput,
    /// 合资格公司映射到重复的股票工具身份。
    DuplicateInstrument,
}

impl ProductIndexPlanErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput => "SXB-PRODUCT-INDEX-INPUT",
            Self::DuplicateInstrument => "SXB-PRODUCT-INDEX-DUPLICATE-INSTRUMENT",
        }
    }
}

/// 公司市场存在维度。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ProductIndexMarketExistenceV1 {
    /// 市场存在于完整观察窗口。
    Present,
    /// 缺失候选。
    MissingCandidate,
    /// 已确认墓碑。
    TombstoneConfirmed,
    /// 重生候选。
    RebirthCandidate,
    /// 已替换。
    Replaced,
}

impl ProductIndexMarketExistenceV1 {
    /// 从严格枚举名解析。
    #[must_use]
    pub fn from_name(value: &str) -> Option<Self> {
        match value {
            "PRESENT" => Some(Self::Present),
            "MISSING_CANDIDATE" => Some(Self::MissingCandidate),
            "TOMBSTONE_CONFIRMED" => Some(Self::TombstoneConfirmed),
            "REBIRTH_CANDIDATE" => Some(Self::RebirthCandidate),
            "REPLACED" => Some(Self::Replaced),
            _ => None,
        }
    }
}

/// 工具生命周期维度。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ProductIndexInstrumentLifecycleV1 {
    /// 活跃。
    Active,
    /// 暂停。
    Suspended,
    /// 退市审查。
    DelistPending,
    /// 已结算。
    Settled,
}

impl ProductIndexInstrumentLifecycleV1 {
    /// 从严格枚举名解析。
    #[must_use]
    pub fn from_name(value: &str) -> Option<Self> {
        match value {
            "ACTIVE" => Some(Self::Active),
            "SUSPENDED" => Some(Self::Suspended),
            "DELIST_PENDING" => Some(Self::DelistPending),
            "SETTLED" => Some(Self::Settled),
            _ => None,
        }
    }
}

/// 最近观测质量维度。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ProductIndexObservationQualityV1 {
    /// 有效。
    Valid,
    /// 降级但可用。
    Degraded,
    /// 过期。
    Stale,
    /// 无效。
    Invalid,
}

impl ProductIndexObservationQualityV1 {
    /// 从严格枚举名解析。
    #[must_use]
    pub fn from_name(value: &str) -> Option<Self> {
        match value {
            "VALID" => Some(Self::Valid),
            "DEGRADED" => Some(Self::Degraded),
            "STALE" => Some(Self::Stale),
            "INVALID" => Some(Self::Invalid),
            _ => None,
        }
    }
}

/// 玩家可调指数生成策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ProductIndexPolicyV1 {
    /// 是否生成综合指数。
    pub composite_enabled: bool,
    /// 是否生成行业指数。
    pub industry_enabled: bool,
    /// 是否生成势力只读指数。
    pub faction_read_only_enabled: bool,
    /// 行业或势力指数最少公司数。
    pub minimum_group_components: i32,
    /// 行业指数数量软预算。
    pub maximum_industry_indices: i32,
    /// 势力只读指数数量软预算。
    pub maximum_faction_indices: i32,
}

/// 单家公司进入规划的只读生命周期事实。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProductIndexCompanyFactV1 {
    /// 稳定公司身份。
    pub company_id: String,
    /// 规范化行业。
    pub normalized_sector: String,
    /// 派系身份。
    pub faction_id: String,
    /// 当前是否上市。
    pub listed: bool,
    /// 市场存在维度。
    pub market_existence: ProductIndexMarketExistenceV1,
    /// 工具生命周期维度。
    pub instrument_lifecycle: ProductIndexInstrumentLifecycleV1,
    /// 观测质量维度。
    pub observation_quality: ProductIndexObservationQualityV1,
    /// 是否存在生命周期阻塞项。
    pub has_blockers: bool,
    /// 非负经济流代理。
    pub economic_flow_proxy: i64,
}

/// 指数产品类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ProductIndexKindV1 {
    /// 综合指数。
    Composite,
    /// 行业指数。
    Industry,
    /// 势力只读指数。
    FactionReadOnly,
}

impl ProductIndexKindV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::Composite => "COMPOSITE",
            Self::Industry => "INDUSTRY",
            Self::FactionReadOnly => "FACTION_READ_ONLY",
        }
    }
}

/// 单个指数成分和权重。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProductIndexComponentV1 {
    /// 股票工具身份。
    pub instrument_id: String,
    /// 百万分率权重。
    pub weight_ppm: i64,
}

/// 单个指数定义草案。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProductIndexDefinitionV1 {
    /// 稳定产品身份。
    pub index_id: String,
    /// 稳定显示资源键。
    pub display_name_key: String,
    /// 产品类别。
    pub kind: ProductIndexKindV1,
    /// 按工具身份排序的成分。
    pub components: Vec<ProductIndexComponentV1>,
}

/// 规划一份不可变指数定义列表。
pub fn plan_product_index_definitions(
    policy: ProductIndexPolicyV1,
    companies: &[ProductIndexCompanyFactV1],
) -> Result<Vec<ProductIndexDefinitionV1>, ProductIndexPlanErrorV1> {
    validate_policy(policy)?;
    if !policy.composite_enabled && !policy.industry_enabled && !policy.faction_read_only_enabled {
        return Ok(Vec::new());
    }

    let mut eligible_by_instrument = BTreeMap::<String, &ProductIndexCompanyFactV1>::new();
    for company in companies {
        if !eligible(company)? {
            continue;
        }
        let instrument_id = company_instrument_id(&company.company_id)?;
        if eligible_by_instrument
            .insert(instrument_id, company)
            .is_some()
        {
            return Err(ProductIndexPlanErrorV1::DuplicateInstrument);
        }
    }
    if eligible_by_instrument.is_empty() {
        return Ok(Vec::new());
    }

    let mut definitions = Vec::new();
    if policy.composite_enabled {
        definitions.push(definition(
            COMPOSITE_INDEX_ID.to_owned(),
            COMPOSITE_DISPLAY_NAME_KEY.to_owned(),
            ProductIndexKindV1::Composite,
            eligible_by_instrument.values().copied().collect(),
        )?);
    }
    if policy.industry_enabled && policy.maximum_industry_indices > 0 {
        let groups = group(&eligible_by_instrument, true);
        for sector in ranked_groups(
            &groups,
            policy.maximum_industry_indices as usize,
            policy.minimum_group_components as usize,
        ) {
            let group = groups
                .get(&sector)
                .ok_or(ProductIndexPlanErrorV1::InvalidInput)?;
            definitions.push(definition(
                format!("sxb-industry-{}", short_hash("industry", &sector)),
                display_key("industry", &sector),
                ProductIndexKindV1::Industry,
                group.clone(),
            )?);
        }
    }
    if policy.faction_read_only_enabled && policy.maximum_faction_indices > 0 {
        let groups = group(&eligible_by_instrument, false);
        for faction in ranked_groups(
            &groups,
            policy.maximum_faction_indices as usize,
            policy.minimum_group_components as usize,
        ) {
            let group = groups
                .get(&faction)
                .ok_or(ProductIndexPlanErrorV1::InvalidInput)?;
            definitions.push(definition(
                format!("sxb-faction-{}", short_hash("faction", &faction)),
                display_key("faction", &faction),
                ProductIndexKindV1::FactionReadOnly,
                group.clone(),
            )?);
        }
    }
    definitions.sort_by(|left, right| left.index_id.cmp(&right.index_id));
    Ok(definitions)
}

fn validate_policy(policy: ProductIndexPolicyV1) -> Result<(), ProductIndexPlanErrorV1> {
    if !(1..=32).contains(&policy.minimum_group_components)
        || !(0..=32).contains(&policy.maximum_industry_indices)
        || !(0..=32).contains(&policy.maximum_faction_indices)
    {
        return Err(ProductIndexPlanErrorV1::InvalidInput);
    }
    Ok(())
}

fn eligible(company: &ProductIndexCompanyFactV1) -> Result<bool, ProductIndexPlanErrorV1> {
    if company.economic_flow_proxy < 0
        || company.normalized_sector.trim().is_empty()
        || company.faction_id.trim().is_empty()
    {
        return Err(ProductIndexPlanErrorV1::InvalidInput);
    }
    Ok(company.listed
        && company.market_existence == ProductIndexMarketExistenceV1::Present
        && company.instrument_lifecycle == ProductIndexInstrumentLifecycleV1::Active
        && !company.has_blockers
        && matches!(
            company.observation_quality,
            ProductIndexObservationQualityV1::Valid | ProductIndexObservationQualityV1::Degraded
        ))
}

fn company_instrument_id(company_id: &str) -> Result<String, ProductIndexPlanErrorV1> {
    if company_id.is_empty()
        || !company_id
            .bytes()
            .all(|value| (0x21..=0x7e).contains(&value))
    {
        return Err(ProductIndexPlanErrorV1::InvalidInput);
    }
    let prefix = &company_id[..company_id.len().min(MAX_COMPANY_ID_CHARACTERS)];
    Ok(format!("eq.{prefix}"))
}

fn group<'a>(
    companies: &BTreeMap<String, &'a ProductIndexCompanyFactV1>,
    by_sector: bool,
) -> BTreeMap<String, Vec<&'a ProductIndexCompanyFactV1>> {
    let mut groups = BTreeMap::<String, Vec<&ProductIndexCompanyFactV1>>::new();
    for company in companies.values().copied() {
        let key = if by_sector {
            company.normalized_sector.clone()
        } else {
            company.faction_id.clone()
        };
        groups.entry(key).or_default().push(company);
    }
    groups
}

fn ranked_groups(
    groups: &BTreeMap<String, Vec<&ProductIndexCompanyFactV1>>,
    maximum: usize,
    minimum_components: usize,
) -> Vec<String> {
    let mut ranked = groups.iter().collect::<Vec<_>>();
    ranked.sort_by(|(left_key, left), (right_key, right)| {
        total_flow(right)
            .cmp(&total_flow(left))
            .then_with(|| right.len().cmp(&left.len()))
            .then_with(|| left_key.cmp(right_key))
    });
    let mut selected = Vec::new();
    for (key, members) in ranked {
        if selected.len() >= maximum {
            break;
        }
        if members.len() >= minimum_components {
            selected.push(key.clone());
        }
    }
    selected
}

fn total_flow(companies: &[&ProductIndexCompanyFactV1]) -> i64 {
    companies.iter().fold(0_i64, |total, company| {
        total.saturating_add(company.economic_flow_proxy)
    })
}

fn definition(
    index_id: String,
    display_name_key: String,
    kind: ProductIndexKindV1,
    members: Vec<&ProductIndexCompanyFactV1>,
) -> Result<ProductIndexDefinitionV1, ProductIndexPlanErrorV1> {
    let mut ordered = members
        .into_iter()
        .map(|company| Ok((company_instrument_id(&company.company_id)?, company)))
        .collect::<Result<Vec<_>, ProductIndexPlanErrorV1>>()?;
    ordered.sort_by(|left, right| left.0.cmp(&right.0));
    let count = i64::try_from(ordered.len()).map_err(|_| ProductIndexPlanErrorV1::InvalidInput)?;
    if count == 0 {
        return Err(ProductIndexPlanErrorV1::InvalidInput);
    }
    let base = WEIGHT_DENOMINATOR
        .checked_div(count)
        .ok_or(ProductIndexPlanErrorV1::InvalidInput)?;
    let remainder = WEIGHT_DENOMINATOR
        .checked_rem(count)
        .ok_or(ProductIndexPlanErrorV1::InvalidInput)?;
    let components = ordered
        .into_iter()
        .enumerate()
        .map(|(index, (instrument_id, _))| {
            let index = i64::try_from(index).map_err(|_| ProductIndexPlanErrorV1::InvalidInput)?;
            let weight_ppm = if index < remainder {
                base.checked_add(1)
                    .ok_or(ProductIndexPlanErrorV1::InvalidInput)?
            } else {
                base
            };
            Ok(ProductIndexComponentV1 {
                instrument_id,
                weight_ppm,
            })
        })
        .collect::<Result<Vec<_>, ProductIndexPlanErrorV1>>()?;
    Ok(ProductIndexDefinitionV1 {
        index_id,
        display_name_key,
        kind,
        components,
    })
}

fn short_hash(domain: &str, value: &str) -> String {
    let mut digest = Sha256::new();
    digest.update(domain.as_bytes());
    digest.update([0]);
    digest.update(value.as_bytes());
    let bytes = digest.finalize();
    bytes[..8]
        .iter()
        .map(|byte| format!("{byte:02x}"))
        .collect()
}

fn display_key(category: &str, identity: &str) -> String {
    let normalized = identity.to_ascii_lowercase();
    let mut slug = String::new();
    let mut previous_separator = false;
    for character in normalized.chars() {
        if slug.len() >= 96 {
            break;
        }
        let supported =
            character.is_ascii_lowercase() || character.is_ascii_digit() || character == '_';
        if supported {
            slug.push(character);
            previous_separator = false;
        } else if !previous_separator && !slug.is_empty() {
            slug.push('_');
            previous_separator = true;
        }
    }
    while slug.ends_with('_') {
        slug.pop();
    }
    if slug.is_empty() {
        slug.push_str("unknown");
    }
    format!(
        "sxb.index.{category}.{slug}.{}",
        short_hash(&format!("{category}-key"), identity)
    )
}

#[cfg(test)]
mod tests {
    use super::{
        plan_product_index_definitions, ProductIndexCompanyFactV1,
        ProductIndexInstrumentLifecycleV1, ProductIndexKindV1, ProductIndexMarketExistenceV1,
        ProductIndexObservationQualityV1, ProductIndexPolicyV1,
    };

    const DEFAULT_POLICY: ProductIndexPolicyV1 = ProductIndexPolicyV1 {
        composite_enabled: true,
        industry_enabled: true,
        faction_read_only_enabled: true,
        minimum_group_components: 2,
        maximum_industry_indices: 12,
        maximum_faction_indices: 8,
    };

    #[test]
    fn plans_composite_industry_and_read_only_faction_with_equal_weights() {
        let definitions = plan(
            DEFAULT_POLICY,
            vec![
                company("alpha", "faction-a", "REFINING", true, 300),
                company("beta", "faction-a", "REFINING", true, 200),
                company("gamma", "faction-a", "REFINING", true, 100),
                company("delta", "faction-a", "REFINING", false, 900),
            ],
        )
        .expect("plan");
        assert_eq!(3, definitions.len());
        assert_eq!("sxb-composite", definitions[0].index_id);
        assert!(definitions[1].index_id.starts_with("sxb-faction-"));
        assert!(definitions[2].index_id.starts_with("sxb-industry-"));
        assert_eq!(ProductIndexKindV1::Composite, definitions[0].kind);
        assert_eq!(ProductIndexKindV1::FactionReadOnly, definitions[1].kind);
        assert_eq!(ProductIndexKindV1::Industry, definitions[2].kind);
        assert!(definitions[1]
            .display_name_key
            .starts_with("sxb.index.faction.faction_a."));
        assert!(definitions[2]
            .display_name_key
            .starts_with("sxb.index.industry.refining."));
        for definition in definitions {
            assert_weights(&definition.components, 3);
        }
    }

    #[test]
    fn omits_single_company_groups_and_rejects_no_eligible_company() {
        let definitions = plan(
            DEFAULT_POLICY,
            vec![
                company("alpha", "faction-a", "REFINING", true, 100),
                company("beta", "faction-b", "TRADE", true, 100),
            ],
        )
        .expect("plan");
        assert_eq!(1, definitions.len());
        assert_eq!("sxb-composite", definitions[0].index_id);
        assert_weights(&definitions[0].components, 2);
        assert!(definitions[0].components[0]
            .instrument_id
            .starts_with("eq."));
        assert!(plan(
            DEFAULT_POLICY,
            vec![company("alpha", "faction-a", "REFINING", false, 100)]
        )
        .expect("plan")
        .is_empty());
    }

    #[test]
    fn output_is_stable_across_input_order_and_policy_budgets_apply() {
        let first = plan(
            DEFAULT_POLICY,
            vec![
                company("charlie", "faction-a", "TRADE", true, 50),
                company("alpha", "faction-b", "TRADE", true, 50),
                company("bravo", "faction-a", "INDUSTRY", true, 500),
            ],
        )
        .expect("first");
        let reversed = plan(
            DEFAULT_POLICY,
            vec![
                company("bravo", "faction-a", "INDUSTRY", true, 500),
                company("alpha", "faction-b", "TRADE", true, 50),
                company("charlie", "faction-a", "TRADE", true, 50),
            ],
        )
        .expect("reversed");
        assert_eq!(first, reversed);

        let industry_only = plan(
            ProductIndexPolicyV1 {
                composite_enabled: false,
                industry_enabled: true,
                faction_read_only_enabled: false,
                minimum_group_components: 1,
                maximum_industry_indices: 1,
                maximum_faction_indices: 1,
            },
            vec![
                company("alpha", "faction-a", "REFINING", true, 100),
                company("beta", "faction-b", "TRADE", true, 200),
                company("gamma", "faction-c", "TRADE", true, 300),
            ],
        )
        .expect("industry only");
        assert_eq!(1, industry_only.len());
        assert_eq!(ProductIndexKindV1::Industry, industry_only[0].kind);
        assert!(industry_only[0]
            .display_name_key
            .starts_with("sxb.index.industry.trade."));
        assert_weights(&industry_only[0].components, 2);
        assert!(plan(
            ProductIndexPolicyV1 {
                composite_enabled: false,
                industry_enabled: false,
                faction_read_only_enabled: false,
                ..DEFAULT_POLICY
            },
            vec![company("alpha", "faction-a", "REFINING", true, 100)]
        )
        .expect("disabled")
        .is_empty());
    }

    #[test]
    fn accepts_more_than_256_components_without_business_cap() {
        let companies = (0..300)
            .map(|index| company(&format!("c{index:03}"), "faction-a", "REFINING", true, 100))
            .collect::<Vec<_>>();
        let definitions = plan(
            ProductIndexPolicyV1 {
                composite_enabled: true,
                industry_enabled: false,
                faction_read_only_enabled: false,
                ..DEFAULT_POLICY
            },
            companies,
        )
        .expect("plan");
        assert_eq!(300, definitions[0].components.len());
        let total = definitions[0]
            .components
            .iter()
            .map(|component| component.weight_ppm)
            .sum::<i64>();
        assert_eq!(1_000_000, total);
    }

    fn plan(
        policy: ProductIndexPolicyV1,
        companies: Vec<ProductIndexCompanyFactV1>,
    ) -> Result<Vec<super::ProductIndexDefinitionV1>, super::ProductIndexPlanErrorV1> {
        plan_product_index_definitions(policy, &companies)
    }

    fn company(
        name: &str,
        faction: &str,
        sector: &str,
        listed: bool,
        economic_flow: i64,
    ) -> ProductIndexCompanyFactV1 {
        ProductIndexCompanyFactV1 {
            company_id: format!("company.{name}"),
            normalized_sector: sector.to_ascii_lowercase(),
            faction_id: faction.to_owned(),
            listed,
            market_existence: ProductIndexMarketExistenceV1::Present,
            instrument_lifecycle: ProductIndexInstrumentLifecycleV1::Active,
            observation_quality: ProductIndexObservationQualityV1::Valid,
            has_blockers: false,
            economic_flow_proxy: economic_flow,
        }
    }

    fn assert_weights(components: &[super::ProductIndexComponentV1], count: usize) {
        assert_eq!(count, components.len());
        let mut total = 0_i64;
        for (index, component) in components.iter().enumerate() {
            let expected = if count == 3 {
                333_333 + i64::from(index == 0)
            } else {
                500_000
            };
            assert_eq!(expected, component.weight_ppm);
            if index > 0 {
                assert!(
                    components[index - 1].instrument_id < component.instrument_id,
                    "instrument order must be strictly ascending"
                );
            }
            total += component.weight_ppm;
        }
        assert_eq!(1_000_000, total);
    }
}
