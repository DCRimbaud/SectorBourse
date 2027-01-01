//! 公司语义行业到公开目录宽口径类别的保守映射。
//!
//! 边界：只规范板块标识，不修改公司身份、目录条目或上市状态。

/// 语义行业无法解析为目录类别的原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum CompanyCategoryErrorV1 {
    /// 板块标识为空或只包含空白。
    EmptySector,
}

/// 将语义板块映射为五个公开目录类别之一；未知非空板块进入 `frontier`。
pub(crate) fn resolve_company_category(sector_id: &str) -> Result<String, CompanyCategoryErrorV1> {
    let value = sector_id.trim().to_lowercase();
    if value.is_empty() {
        return Err(CompanyCategoryErrorV1::EmptySector);
    }
    if matches!(
        value.as_str(),
        "civil" | "resources" | "industry" | "medical_research" | "frontier"
    ) {
        return Ok(value);
    }
    if matches!(
        value.as_str(),
        "agriculture"
            | "aquaculture"
            | "food_production"
            | "consumer_goods"
            | "fleet_services"
            | "commercial_services"
            | "logistics"
            | "population"
    ) {
        return Ok("civil".to_owned());
    }
    if matches!(value.as_str(), "mining" | "refining" | "energy_processing") {
        return Ok("resources".to_owned());
    }
    if matches!(
        value.as_str(),
        "heavy_industry"
            | "defense"
            | "defense_industry"
            | "advanced_materials"
            | "planetary_infrastructure"
    ) {
        return Ok("industry".to_owned());
    }
    if matches!(
        value.as_str(),
        "life_sciences" | "medical_sciences" | "research_services"
    ) {
        return Ok("medical_research".to_owned());
    }
    Ok("frontier".to_owned())
}

#[cfg(test)]
mod tests {
    use super::{resolve_company_category, CompanyCategoryErrorV1};

    #[test]
    fn maps_known_industries_and_unknown_nonempty_sector() {
        assert_eq!(
            resolve_company_category(" Heavy_Industry ").as_deref(),
            Ok("industry")
        );
        assert_eq!(
            resolve_company_category("logistics").as_deref(),
            Ok("civil")
        );
        assert_eq!(
            resolve_company_category("energy_processing").as_deref(),
            Ok("resources")
        );
        assert_eq!(
            resolve_company_category("fleet_services").as_deref(),
            Ok("civil")
        );
        assert_eq!(
            resolve_company_category("life_sciences").as_deref(),
            Ok("medical_research")
        );
        assert_eq!(
            resolve_company_category("mod_industry").as_deref(),
            Ok("frontier")
        );
    }

    #[test]
    fn rejects_blank_sector() {
        assert_eq!(
            resolve_company_category(" \t"),
            Err(CompanyCategoryErrorV1::EmptySector)
        );
    }
}
