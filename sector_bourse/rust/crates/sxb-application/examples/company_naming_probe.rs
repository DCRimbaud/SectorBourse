//! 对一组势力按九个商品锚行业生成随机公司名，供离线审查随机词库质量。
//!
//! 输入是包含 `factions` 数组的 JSON；每个势力至少提供 `sourceModId`、`factionId`、
//! `displayName`、`description`。输出包含策略版本、生成条目和诊断。探针只调用生产
//! 命名函数，不读取游戏进程、不写存档，也不修改目录。

use serde_json::{json, Value};
use std::env;
use std::error::Error;
use std::fs;
use std::io::{Error as IoError, ErrorKind};
use sxb_application::{
    generate_company_runtime_catalog_v1, CompanyRuntimeNamingRequestV1, EconomyIndustryKindV1,
    EconomySectorRoleV1, FactionIndustryEvidenceV1, FactionNamingObservationV1,
};

struct SectorSpecV1 {
    sector_id: &'static str,
    role: EconomySectorRoleV1,
    tags: &'static [&'static str],
    commodity_tags: &'static [&'static str],
}

// 这些标签对应生产经济观察在真实商品上携带的类别与主题词，保证探针与运行时走同一路径。
const SECTORS_V1: [SectorSpecV1; 9] = [
    SectorSpecV1 {
        sector_id: "food_production",
        role: EconomySectorRoleV1::Productive,
        tags: &["food_production", "agriculture", "aquaculture"],
        commodity_tags: &["food", "aquaculture", "lobster"],
    },
    SectorSpecV1 {
        sector_id: "mining",
        role: EconomySectorRoleV1::Productive,
        tags: &["mining"],
        commodity_tags: &["ore", "rare_ore", "volatiles", "organics"],
    },
    SectorSpecV1 {
        sector_id: "refining",
        role: EconomySectorRoleV1::Processing,
        tags: &["refining"],
        commodity_tags: &["metals", "rare_metals", "red_water"],
    },
    SectorSpecV1 {
        sector_id: "energy_processing",
        role: EconomySectorRoleV1::Processing,
        tags: &["fuel-production", "energy_processing"],
        commodity_tags: &["fuel", "energy"],
    },
    SectorSpecV1 {
        sector_id: "heavy_industry",
        role: EconomySectorRoleV1::Manufacturing,
        tags: &["heavy-industry", "heavy_industry"],
        commodity_tags: &["heavy_machinery", "supplies", "hand_weapons"],
    },
    SectorSpecV1 {
        sector_id: "consumer_goods",
        role: EconomySectorRoleV1::Manufacturing,
        tags: &["consumer_goods", "light_industry", "consumer"],
        commodity_tags: &["domestic_goods", "luxury_goods", "consumer"],
    },
    SectorSpecV1 {
        sector_id: "fleet_services",
        role: EconomySectorRoleV1::Services,
        tags: &["population", "defense", "fleet_services"],
        commodity_tags: &["crew", "marines", "personnel", "fleet_services"],
    },
    SectorSpecV1 {
        sector_id: "medical_sciences",
        role: EconomySectorRoleV1::Research,
        tags: &["medical_sciences", "cryosanctum"],
        commodity_tags: &["drugs", "organs", "medical", "pharmaceuticals"],
    },
    SectorSpecV1 {
        sector_id: "advanced_materials",
        role: EconomySectorRoleV1::Manufacturing,
        tags: &["advanced_materials", "domain"],
        commodity_tags: &["domain_artifacts", "standard_parts", "precision_parts"],
    },
];

fn text_field(value: &Value, field: &str) -> String {
    value
        .get(field)
        .and_then(Value::as_str)
        .unwrap_or_default()
        .to_owned()
}

fn main() -> Result<(), Box<dyn Error>> {
    let mut args = env::args().skip(1);
    let input_path = args
        .next()
        .ok_or_else(|| IoError::new(ErrorKind::InvalidInput, "missing input path"))?;
    let output_path = args
        .next()
        .ok_or_else(|| IoError::new(ErrorKind::InvalidInput, "missing output path"))?;
    let input: Value = serde_json::from_str(&fs::read_to_string(input_path)?)?;
    let raw_factions = input
        .get("factions")
        .and_then(Value::as_array)
        .ok_or_else(|| IoError::new(ErrorKind::InvalidData, "missing factions array"))?;
    let mut factions = Vec::with_capacity(raw_factions.len());
    for raw in raw_factions {
        let industries = SECTORS_V1
            .iter()
            .map(|spec| FactionIndustryEvidenceV1 {
                kind: EconomyIndustryKindV1::Industry,
                role: spec.role,
                sector_id: spec.sector_id.to_owned(),
                player_owned: false,
                functional: true,
                building: false,
                upgrading: false,
                tags: spec.tags.iter().map(|value| (*value).to_owned()).collect(),
                commodity_tags: spec
                    .commodity_tags
                    .iter()
                    .map(|value| (*value).to_owned())
                    .collect(),
            })
            .collect();
        factions.push(FactionNamingObservationV1 {
            source_mod_id: text_field(raw, "sourceModId"),
            faction_id: text_field(raw, "factionId"),
            display_name: text_field(raw, "displayName"),
            description: text_field(raw, "description"),
            show_in_intel_tab: Some(true),
            industries,
        });
    }
    let result = generate_company_runtime_catalog_v1(CompanyRuntimeNamingRequestV1 {
        existing_entries: Vec::new(),
        manual_entries: Vec::new(),
        policies: Vec::new(),
        factions,
    })?;
    let entries = result
        .catalog
        .entries()
        .iter()
        .map(|entry| {
            json!({
                "companyId": entry.company_id(),
                "profileId": entry.profile_id(),
                "sourceModId": entry.source_mod_id(),
                "factionId": entry.faction_id(),
                "categoryId": entry.category_id(),
                "chineseName": entry.chinese_name(),
                "englishName": entry.english_name(),
                "ticker": entry.ticker()
            })
        })
        .collect::<Vec<_>>();
    let diagnostics = result
        .diagnostics
        .iter()
        .map(|diagnostic| {
            json!({
                "sourceModId": diagnostic.source_mod_id,
                "factionId": diagnostic.faction_id,
                "outcome": diagnostic.outcome,
                "reasonCode": diagnostic.reason_code,
                "matchedTags": diagnostic.matched_tags,
                "neutralFallback": diagnostic.neutral_fallback
            })
        })
        .collect::<Vec<_>>();
    let payload = json!({
        "policyVersion": result.policy_version,
        "generatedCount": result.generated_count,
        "entries": entries,
        "diagnostics": diagnostics
    });
    fs::write(output_path, serde_json::to_string_pretty(&payload)?)?;
    Ok(())
}
