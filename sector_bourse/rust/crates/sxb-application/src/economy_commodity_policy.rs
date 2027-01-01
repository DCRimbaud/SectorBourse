//! 公司商品资格、行业映射和商品锚分类。
//!
//! 职责：把宿主观察到的商品收束为“可进入公司基本面”的经济商品，并把商品稳定映射到
//! 原版整理出的基础行业或受控新增行业。这里不读取游戏对象、不扫描 Mod 文件、不访问持久化状态。
//! 边界：AI 核心、任务品、遗物、礼包、调查数据等 `nonecon/meta` 物品永远不能成为公司锚；
//! 非原版、非地改商品只能进入既有基础行业，且是否真正计入公司仍由当日是否存在有效建筑供给决定。
//! 不变量：同一商品在本模块最多得到一个主行业；同一笔供给不会被拆给多个公司重复计收入。

use crate::economy_sector_classifier::EconomySectorRoleV1;

/// 供公司投影使用的商品市场锚标记；分类结果据此判断来源是否有真实商品。
pub const COMMODITY_ANCHOR_CATEGORY_V1: &str = "commodity_anchor";
/// 顶栏可显示的公司行业白名单；顺序同时也是顶栏稳定顺序。
pub const APPROVED_COMPANY_SECTORS_V1: [&str; 9] = [
    "food_production",
    "mining",
    "refining",
    "energy_processing",
    "heavy_industry",
    "consumer_goods",
    "fleet_services",
    "medical_sciences",
    "advanced_materials",
];
/// 原版生产链整理出的六个基础行业；普通 Mod 商品默认只能归入这些既有行业。
pub const ORIGINAL_COMPANY_SECTORS_V1: [&str; 6] = [
    "food_production",
    "mining",
    "refining",
    "energy_processing",
    "heavy_industry",
    "consumer_goods",
];
/// 定向增加的三个受控行业。
///
/// 舰队勤务统一承接居住区产出的船员和军事基地产出的陆战队员；其余两个分别由
/// 专门医药研究或地改材料来源支撑。顶栏最多容纳十项，当前保留一个扩展位。
pub const NEW_COMPANY_SECTORS_V1: [&str; 3] =
    ["fleet_services", "medical_sciences", "advanced_materials"];

/// 商品技能的不可变输入切片；数值只用于判断是否存在真实市场供给。
#[derive(Clone, Copy, Debug)]
pub struct CommodityPolicyInputV1<'a> {
    /// 稳定商品标识。
    pub id: &'a str,
    /// 来源 Mod 标识；原版为 `vanilla`。
    pub source_mod_id: &'a str,
    /// 商品需求类别，对应 CommoditySpecAPI.getDemandClass()。
    pub demand_class: &'a str,
    /// 公开标签。
    pub tags: &'a [String],
    /// 当前势力是否把该商品列为违禁品。
    pub illegal: bool,
    /// 当前市场是否允许合法供给。
    pub supply_legal: bool,
    /// 当前市场是否允许合法需求。
    pub demand_legal: bool,
    /// 当前可用单位数。
    pub available_units: i32,
    /// 最大供给单位数。
    pub max_supply_units: i32,
    /// 当前出口收入观察值。
    pub export_income: i32,
}

/// 单个商品对公司行业的确定映射结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CommoditySectorAssignmentV1 {
    /// 稳定语义行业标识。
    pub sector_id: &'static str,
    /// 中性行业角色。
    pub role: EconomySectorRoleV1,
    /// 是否允许没有建筑观察时仅凭纯商品市场建立来源；只对原版商品和地改商品开放。
    pub allow_pure_market_source: bool,
}

/// 判断规范行业是否属于当前允许形成公司的九个行业。
#[must_use]
pub fn is_approved_company_sector(sector_id: &str) -> bool {
    let value = sector_id.trim();
    APPROVED_COMPANY_SECTORS_V1.contains(&value)
        || matches!(
            value,
            "agriculture"
                | "aquaculture"
                | "manufacturing"
                | "defense"
                | "defense_industry"
                | "crew_services"
                | "life_sciences"
                | "research_services"
        )
}

/// 判断规范行业是否属于受控新增行业。
#[must_use]
pub fn is_new_company_sector(sector_id: &str) -> bool {
    NEW_COMPANY_SECTORS_V1.contains(&sector_id.trim())
}

/// 判断商品是否带有真实且合法的供给证据。
///
/// 仅有需求、仅有静态配置价格或仅出现在掉落表中都不算供给；必须有当前可用库存、
/// 正的最大供给或正出口收入，且当前势力允许合法供给。这样不会把“所有市场都列出的静态
/// 商品表”或黑市交易误当成公开公司生产来源。
#[must_use]
pub fn has_commodity_supply_evidence(input: &CommodityPolicyInputV1<'_>) -> bool {
    input.supply_legal
        && !input.illegal
        && (input.available_units > 0 || input.max_supply_units > 0 || input.export_income > 0)
}

/// 判断商品是否被禁止作为公司基本面锚。
///
/// 这里优先使用稳定 ID、需求类别和明确标签，不使用展示名猜测。原版蓝龙虾（`lobster`）
/// 带 `codex_unlockable` 但仍属于真实市场商品，因此不能把该标签整体封杀。
#[must_use]
pub fn is_excluded_company_commodity(input: &CommodityPolicyInputV1<'_>) -> bool {
    let id = normalize(input.id);
    let demand_class = normalize(input.demand_class);
    if id.is_empty() || demand_class.is_empty() && input.source_mod_id.trim().is_empty() {
        return true;
    }
    if matches!(
        demand_class.as_str(),
        "ai_cores" | "survey_data" | "blueprints" | "ship_weapons" | "ships" | "credits"
    ) {
        return true;
    }
    if matches!(
        id.as_str(),
        "ships"
            | "ai_cores"
            | "alpha_core"
            | "beta_core"
            | "gamma_core"
            | "omega_core"
            | "survey_data"
            | "blueprints"
            | "ship_weapons"
            | "credits"
    ) || id.starts_with("survey_data_")
    {
        return true;
    }
    input.tags.iter().any(|tag| {
        matches!(
            normalize(tag).as_str(),
            "nonecon"
                | "meta"
                | "ai_core"
                | "no_loss_from_combat"
                | "no_sell"
                | "restricted"
                | "hide_in_codex"
        )
    })
}

/// 判断商品是否可作为公司锚。只做静态资格判断，不要求当前有供给；调用方还需叠加
/// 当日建筑供给或纯商品市场证据。
#[must_use]
pub fn is_eligible_company_commodity(input: &CommodityPolicyInputV1<'_>) -> bool {
    !is_excluded_company_commodity(input)
}

/// 将商品映射到稳定语义行业。
///
/// 原版商品和地改商品可以进入受控新增行业；其他 Mod 商品默认只能进入六个基础行业。
/// 不能合理解释的商品返回 `None`，宁可不生成公司，也不凭名称硬造行业。
#[must_use]
pub fn classify_commodity_for_company(
    input: &CommodityPolicyInputV1<'_>,
) -> Option<CommoditySectorAssignmentV1> {
    if !is_eligible_company_commodity(input) || !has_commodity_supply_evidence(input) {
        return None;
    }
    let id = normalize(input.id);
    let demand_class = normalize(input.demand_class);
    let source = normalize(input.source_mod_id);
    let vanilla_or_terraforming = source.is_empty()
        || source == "vanilla"
        || source == "starsector-core"
        || source.contains("terraforming");
    let has_tag = |wanted: &str| {
        input
            .tags
            .iter()
            .any(|tag| normalize(tag) == normalize(wanted))
    };

    // 明确的原版/地改锚优先。ID 是稳定身份，展示名只供界面使用。
    if vanilla_or_terraforming {
        if let Some(sector) = vanilla_curated_sector(&id, &demand_class, input.tags) {
            return Some(assignment(sector, true));
        }
    }
    if id == "domain_artifacts" {
        return Some(assignment("advanced_materials", true));
    }

    // 非原版、非地改商品只能落入既有基础行业；即使其需求类别是药品或军用品，
    // 也不允许单独建立新增行业的公司。
    let existing_only = if vanilla_or_terraforming {
        existing_or_new_sector_from_class(&demand_class, &id, &has_tag)
    } else {
        existing_sector_from_class(&demand_class, &id, &has_tag)
    };
    existing_only.map(|sector| assignment(sector, vanilla_or_terraforming))
}

/// 派生用于分类器匹配的规范类别列表。
///
/// `supplied` 为 true 时加入 `commodity_anchor` 和对应行业锚类别；只有供给侧的
/// 商品才能成为公司锚，需求侧商品只参与行业识别，不会让消费建筑变成生产企业。
#[must_use]
pub fn commodity_categories(input: &CommodityPolicyInputV1<'_>, supplied: bool) -> Vec<String> {
    let mut categories = Vec::new();
    let demand_class = normalize(input.demand_class);
    if !demand_class.is_empty() {
        categories.push(demand_class);
    }
    if supplied {
        categories.push(COMMODITY_ANCHOR_CATEGORY_V1.to_owned());
        if let Some(assignment) = classify_commodity_for_company(input) {
            categories.push(format!("commodity_sector_{}", assignment.sector_id));
        }
    }
    categories.sort();
    categories.dedup();
    categories
}

/// 原版稳定商品 ID 的显式映射；未知 Mod 商品不能靠名字猜测行业。
fn vanilla_curated_sector(id: &str, demand_class: &str, _tags: &[String]) -> Option<&'static str> {
    match id {
        "food" | "lobster" => Some("food_production"),
        "ore" | "rare_ore" | "organics" | "volatiles" => Some("mining"),
        "metals" | "rare_metals" => Some("refining"),
        "fuel" => Some("energy_processing"),
        "heavy_machinery" | "supplies" | "hand_weapons" => Some("heavy_industry"),
        "domestic_goods" | "luxury_goods" => Some("consumer_goods"),
        "crew" | "marines" => Some("fleet_services"),
        "drugs" | "organs" => Some("medical_sciences"),
        _ => {
            let _ = demand_class;
            None
        }
    }
}

fn existing_or_new_sector_from_class(
    demand_class: &str,
    id: &str,
    has_tag: &impl Fn(&str) -> bool,
) -> Option<&'static str> {
    match demand_class {
        "food" => Some(if id.contains("pet_food") || id.contains("noodle") {
            "consumer_goods"
        } else {
            "food_production"
        }),
        "luxury_goods" | "domestic_goods" => Some("consumer_goods"),
        "ore" | "rare_ore" | "volatiles" => Some("mining"),
        "metals" | "rare_metals" => Some("refining"),
        "fuel" => Some("energy_processing"),
        "heavy_machinery" | "machinery" | "supplies" | "hand_weapons" | "military" => {
            Some("heavy_industry")
        }
        "crew" | "marines" | "personnel" | "fleet_services" => Some("fleet_services"),
        "drugs" | "organs" | "medical" => Some("medical_sciences"),
        _ if has_tag("personnel") => Some("fleet_services"),
        _ if has_tag("military") => Some("heavy_industry"),
        _ => existing_sector_from_class(demand_class, id, has_tag),
    }
}

fn existing_sector_from_class(
    demand_class: &str,
    id: &str,
    has_tag: &impl Fn(&str) -> bool,
) -> Option<&'static str> {
    if id.contains("neon_carp") || id.contains("fish") {
        return Some("food_production");
    }
    if id.contains("pet_food") || id.contains("noodle") || id.contains("wine") {
        return Some("consumer_goods");
    }
    if id.contains("nanite") {
        return Some("mining");
    }
    if id.contains("rare_metals") || id.contains("dys") || id.contains("red_water") {
        return Some("refining");
    }
    if id.contains("parts") || id.contains("batter") || id.contains("ammo") {
        return Some("heavy_industry");
    }
    match demand_class {
        "food" => Some(if has_tag("aquaculture") {
            "food_production"
        } else {
            "food_production"
        }),
        "luxury_goods" | "domestic_goods" => Some("consumer_goods"),
        "ore" | "rare_ore" | "organics" | "volatiles" | "mining" => Some("mining"),
        "metals" | "rare_metals" | "refining" => Some("refining"),
        "fuel" | "energy" => Some("energy_processing"),
        "heavy_machinery" | "machinery" | "industrial" => Some("heavy_industry"),
        "supplies" | "marines" | "hand_weapons" | "military" => Some("heavy_industry"),
        "drugs" | "organs" | "medical" => Some("refining"),
        _ if has_tag("food") => Some("food_production"),
        _ if has_tag("luxury") => Some("consumer_goods"),
        _ if has_tag("military") => Some("heavy_industry"),
        _ => None,
    }
}

fn assignment(
    sector_id: &'static str,
    allow_pure_market_source: bool,
) -> CommoditySectorAssignmentV1 {
    let role = match sector_id {
        "food_production" | "mining" => EconomySectorRoleV1::Productive,
        "refining" | "energy_processing" => EconomySectorRoleV1::Processing,
        "fleet_services" => EconomySectorRoleV1::Services,
        "medical_sciences" => EconomySectorRoleV1::Research,
        _ => EconomySectorRoleV1::Manufacturing,
    };
    CommoditySectorAssignmentV1 {
        sector_id,
        role,
        allow_pure_market_source,
    }
}

fn normalize(value: &str) -> String {
    value.trim().to_ascii_lowercase()
}

#[cfg(test)]
mod tests {
    use super::{
        classify_commodity_for_company, commodity_categories, has_commodity_supply_evidence,
        is_eligible_company_commodity, CommodityPolicyInputV1, COMMODITY_ANCHOR_CATEGORY_V1,
    };
    use crate::economy_sector_classifier::EconomySectorRoleV1;

    fn input<'a>(
        id: &'a str,
        source: &'a str,
        class: &'a str,
        tags: &'a [String],
    ) -> CommodityPolicyInputV1<'a> {
        CommodityPolicyInputV1 {
            id,
            source_mod_id: source,
            demand_class: class,
            tags,
            illegal: false,
            supply_legal: true,
            demand_legal: true,
            available_units: 10,
            max_supply_units: 10,
            export_income: 1,
        }
    }

    #[test]
    fn vanilla_and_terraforming_goods_can_anchor_controlled_sectors() {
        let supplies = input("supplies", "vanilla", "supplies", &[]);
        let crew = input("crew", "vanilla", "crew", &[]);
        let marines = input("marines", "vanilla", "marines", &[]);
        let drugs = input("drugs", "vanilla", "drugs", &[]);
        let artifacts = input(
            "domain_artifacts",
            "Terraforming & Station Construction",
            "domain_artifacts",
            &[],
        );

        assert_eq!(
            classify_commodity_for_company(&supplies)
                .expect("supplies")
                .sector_id,
            "heavy_industry"
        );
        assert_eq!(
            classify_commodity_for_company(&drugs)
                .expect("drugs")
                .sector_id,
            "medical_sciences"
        );
        assert_eq!(
            classify_commodity_for_company(&crew)
                .expect("crew")
                .sector_id,
            "fleet_services"
        );
        assert_eq!(
            classify_commodity_for_company(&crew).expect("crew").role,
            EconomySectorRoleV1::Services
        );
        assert_eq!(
            classify_commodity_for_company(&marines)
                .expect("marines")
                .sector_id,
            "fleet_services"
        );
        assert_eq!(
            classify_commodity_for_company(&artifacts)
                .expect("artifacts")
                .sector_id,
            "advanced_materials"
        );
    }

    #[test]
    fn mod_goods_never_create_new_sectors_and_special_items_are_excluded() {
        let nanites = input("nanites", "Hdbyunm", "nanites", &[]);
        let red_water = input("red_water", "HMI", "drugs", &[]);
        let core_tags = ["ai_core".to_owned()];
        let core = input("alpha_core", "vanilla", "ai_cores", &core_tags);
        let gift = input("sfcgift1", "PAGSM", "survey_data", &[]);

        assert_eq!(
            classify_commodity_for_company(&nanites)
                .expect("nanites")
                .sector_id,
            "mining"
        );
        assert_eq!(
            classify_commodity_for_company(&red_water)
                .expect("red water")
                .sector_id,
            "refining"
        );
        assert!(!is_eligible_company_commodity(&core));
        assert!(!is_eligible_company_commodity(&gift));
    }

    #[test]
    fn demand_only_or_excluded_goods_do_not_anchor_company() {
        let mut no_supply = input("lobster", "vanilla", "luxury_goods", &[]);
        no_supply.available_units = 0;
        no_supply.max_supply_units = 0;
        no_supply.export_income = 0;
        assert!(!has_commodity_supply_evidence(&no_supply));
        assert!(classify_commodity_for_company(&no_supply).is_none());

        let excluded_tags = ["no_loss_from_combat".to_owned()];
        let excluded = input(
            "IndEvo_rare_parts",
            "IndEvo",
            "IndEvo_rare_parts",
            &excluded_tags,
        );
        assert!(classify_commodity_for_company(&excluded).is_none());
    }

    #[test]
    fn contraband_is_only_an_anchor_when_current_market_allows_legal_supply() {
        let mut drugs = input("drugs", "vanilla", "drugs", &[]);
        drugs.illegal = true;
        drugs.supply_legal = false;
        drugs.demand_legal = false;
        assert!(classify_commodity_for_company(&drugs).is_none());

        drugs.illegal = false;
        drugs.supply_legal = true;
        drugs.demand_legal = true;
        assert_eq!(
            classify_commodity_for_company(&drugs)
                .expect("legal drug market")
                .sector_id,
            "medical_sciences"
        );
    }

    #[test]
    fn categories_mark_only_supplied_side_as_anchor() {
        let marines = input("marines", "vanilla", "marines", &[]);
        let supplied = commodity_categories(&marines, true);
        let demanded = commodity_categories(&marines, false);
        assert!(supplied
            .iter()
            .any(|value| value == COMMODITY_ANCHOR_CATEGORY_V1));
        assert!(supplied
            .iter()
            .any(|value| value == "commodity_sector_fleet_services"));
        assert!(!demanded
            .iter()
            .any(|value| value == COMMODITY_ANCHOR_CATEGORY_V1));
    }
}
