//! 产品指数定义规划的无状态 ABI。
//!
//! 职责：严格解析策略与已提交公司生命周期事实，调用 `sxb-application` 生成 ABI24 指数定义替换体。
//! 边界：不读取运行时句柄、游戏 API、文件或存档，也不修改产品目录。

use serde::{Deserialize, Serialize};
use sxb_application::{
    plan_product_index_definitions, ProductIndexCompanyFactV1, ProductIndexInstrumentLifecycleV1,
    ProductIndexMarketExistenceV1, ProductIndexObservationQualityV1, ProductIndexPlanErrorV1,
    ProductIndexPolicyV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PlanRequest {
    policy: PolicyRequest,
    companies: Vec<CompanyRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PolicyRequest {
    composite_enabled: bool,
    industry_enabled: bool,
    faction_read_only_enabled: bool,
    minimum_group_components: i32,
    maximum_industry_indices: i32,
    maximum_faction_indices: i32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CompanyRequest {
    company_id: String,
    normalized_sector: String,
    faction_id: String,
    listed: bool,
    market_existence: String,
    instrument_lifecycle: String,
    observation_quality: String,
    has_blockers: bool,
    economic_flow_proxy: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PlanResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    body: Option<ReplacementBody>,
}

impl PlanResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            body: None,
        }
    }
}

#[derive(Serialize)]
struct ReplacementBody {
    indices: Vec<IndexView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct IndexView {
    index_id: String,
    display_name_key: String,
    kind: &'static str,
    components: Vec<ComponentView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ComponentView {
    instrument_id: String,
    weight_ppm: i64,
}

fn plan_typed(request: PlanRequest) -> PlanResponse {
    let serialize = |value: PlanResponse| value;
    let companies = match request
        .companies
        .into_iter()
        .map(prepare_company)
        .collect::<Result<Vec<_>, _>>()
    {
        Ok(companies) => companies,
        Err(error) => return serialize(PlanResponse::invalid(error.diagnostic_code())),
    };
    let policy = ProductIndexPolicyV1 {
        composite_enabled: request.policy.composite_enabled,
        industry_enabled: request.policy.industry_enabled,
        faction_read_only_enabled: request.policy.faction_read_only_enabled,
        minimum_group_components: request.policy.minimum_group_components,
        maximum_industry_indices: request.policy.maximum_industry_indices,
        maximum_faction_indices: request.policy.maximum_faction_indices,
    };
    let definitions = match plan_product_index_definitions(policy, &companies) {
        Ok(definitions) => definitions,
        Err(error) => return serialize(PlanResponse::invalid(error.diagnostic_code())),
    };
    let body = ReplacementBody {
        indices: definitions
            .into_iter()
            .map(|definition| IndexView {
                index_id: definition.index_id,
                display_name_key: definition.display_name_key,
                kind: definition.kind.as_str(),
                components: definition
                    .components
                    .into_iter()
                    .map(|component| ComponentView {
                        instrument_id: component.instrument_id,
                        weight_ppm: component.weight_ppm,
                    })
                    .collect(),
            })
            .collect(),
    };
    serialize(PlanResponse {
        schema_version: SCHEMA_VERSION,
        status: "PLANNED",
        diagnostic_code: None,
        body: Some(body),
    })
}

#[cfg(test)]
pub(crate) fn plan_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(PlanResponse::invalid("SXB-PRODUCT-INDEX-PLANNER-CAPACITY"));
    }
    let request: PlanRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(PlanResponse::invalid("SXB-PRODUCT-INDEX-PLANNER-REQUEST")),
    };
    let companies = match request
        .companies
        .into_iter()
        .map(prepare_company)
        .collect::<Result<Vec<_>, _>>()
    {
        Ok(companies) => companies,
        Err(error) => return serialize(PlanResponse::invalid(error.diagnostic_code())),
    };
    let policy = ProductIndexPolicyV1 {
        composite_enabled: request.policy.composite_enabled,
        industry_enabled: request.policy.industry_enabled,
        faction_read_only_enabled: request.policy.faction_read_only_enabled,
        minimum_group_components: request.policy.minimum_group_components,
        maximum_industry_indices: request.policy.maximum_industry_indices,
        maximum_faction_indices: request.policy.maximum_faction_indices,
    };
    let definitions = match plan_product_index_definitions(policy, &companies) {
        Ok(definitions) => definitions,
        Err(error) => return serialize(PlanResponse::invalid(error.diagnostic_code())),
    };
    let body = ReplacementBody {
        indices: definitions
            .into_iter()
            .map(|definition| IndexView {
                index_id: definition.index_id,
                display_name_key: definition.display_name_key,
                kind: definition.kind.as_str(),
                components: definition
                    .components
                    .into_iter()
                    .map(|component| ComponentView {
                        instrument_id: component.instrument_id,
                        weight_ppm: component.weight_ppm,
                    })
                    .collect(),
            })
            .collect(),
    };
    serialize(PlanResponse {
        schema_version: SCHEMA_VERSION,
        status: "PLANNED",
        diagnostic_code: None,
        body: Some(body),
    })
}

fn prepare_company(
    company: CompanyRequest,
) -> Result<ProductIndexCompanyFactV1, ProductIndexPlanErrorV1> {
    let market_existence = ProductIndexMarketExistenceV1::from_name(&company.market_existence)
        .ok_or(ProductIndexPlanErrorV1::InvalidInput)?;
    let instrument_lifecycle =
        ProductIndexInstrumentLifecycleV1::from_name(&company.instrument_lifecycle)
            .ok_or(ProductIndexPlanErrorV1::InvalidInput)?;
    let observation_quality =
        ProductIndexObservationQualityV1::from_name(&company.observation_quality)
            .ok_or(ProductIndexPlanErrorV1::InvalidInput)?;
    Ok(ProductIndexCompanyFactV1 {
        company_id: company.company_id,
        normalized_sector: company.normalized_sector,
        faction_id: company.faction_id,
        listed: company.listed,
        market_existence,
        instrument_lifecycle,
        observation_quality,
        has_blockers: company.has_blockers,
        economic_flow_proxy: company.economic_flow_proxy,
    })
}

#[cfg(test)]
fn serialize(response: PlanResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-PRODUCT-INDEX-PLANNER-SERIALIZE\",\"body\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_product_index_definition_planner.rs
#[path = "wire_generated/live_runtime_product_index_definition_planner.rs"]
mod _sxb_wire_generated_live_runtime_product_index_definition_planner;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_product_index_definition_planner::*;
// @sxb-wire-bindings-end live_runtime_product_index_definition_planner.rs

#[cfg(test)]
mod tests {
    use super::plan_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_composite_body_for_one_eligible_company() {
        let response = parse(&plan_json(
            r#"{"policy":{"compositeEnabled":true,"industryEnabled":true,"factionReadOnlyEnabled":true,"minimumGroupComponents":2,"maximumIndustryIndices":12,"maximumFactionIndices":8},"companies":[{"companyId":"company.alpha","normalizedSector":"refining","factionId":"faction-a","listed":true,"marketExistence":"PRESENT","instrumentLifecycle":"ACTIVE","observationQuality":"VALID","hasBlockers":false,"economicFlowProxy":100}]}"#,
        ));
        assert_eq!(response["status"], "PLANNED");
        let body = &response["body"];
        assert_eq!(1, body["indices"].as_array().expect("indices").len());
        assert_eq!(body["indices"][0]["indexId"], "sxb-composite");
        assert_eq!(body["indices"][0]["kind"], "COMPOSITE");
        assert_eq!(body["indices"][0]["components"][0]["weightPpm"], 1_000_000);
        assert!(body["indices"][0]["components"][0]["instrumentId"]
            .as_str()
            .expect("instrument")
            .starts_with("eq."));
    }

    #[test]
    fn rejects_unknown_fields_and_duplicate_instrument_identity() {
        let unknown = parse(&plan_json(
            r#"{"policy":{"compositeEnabled":true,"industryEnabled":true,"factionReadOnlyEnabled":true,"minimumGroupComponents":2,"maximumIndustryIndices":12,"maximumFactionIndices":8},"companies":[],"extra":true}"#,
        ));
        assert_eq!(
            unknown["diagnosticCode"],
            "SXB-PRODUCT-INDEX-PLANNER-REQUEST"
        );
        let duplicate = parse(&plan_json(
            r#"{"policy":{"compositeEnabled":true,"industryEnabled":false,"factionReadOnlyEnabled":false,"minimumGroupComponents":2,"maximumIndustryIndices":0,"maximumFactionIndices":0},"companies":[{"companyId":"company.alpha","normalizedSector":"refining","factionId":"faction-a","listed":true,"marketExistence":"PRESENT","instrumentLifecycle":"ACTIVE","observationQuality":"VALID","hasBlockers":false,"economicFlowProxy":100},{"companyId":"company.alpha","normalizedSector":"refining","factionId":"faction-a","listed":true,"marketExistence":"PRESENT","instrumentLifecycle":"ACTIVE","observationQuality":"VALID","hasBlockers":false,"economicFlowProxy":100}]}"#,
        ));
        assert_eq!(
            duplicate["diagnosticCode"],
            "SXB-PRODUCT-INDEX-DUPLICATE-INSTRUMENT"
        );
        assert!(duplicate["body"].is_null());
    }
}
