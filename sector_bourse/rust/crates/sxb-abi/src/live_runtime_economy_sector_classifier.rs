//! 经济行业分类的无状态 ABI。
//!
//! 职责：严格解析规则提供者与行业观察，调用 `sxb-application` 生成逐观察分类决策。
//! 边界：不读取游戏、运行时句柄、文件或存档，也不计算观察、规则或批次规范哈希。

use serde::{Deserialize, Serialize};
use sxb_application::{
    canonicalize_economy_sector_definition_v1, classify_economy_sectors, EconomyClassifierErrorV1,
    EconomyCommodityObservationFactV1, EconomyIndustryObservationFactV1, EconomyRuleCriteriaV1,
    EconomySectorDefinitionV1, EconomySectorRoleV1, EconomySectorRuleFactV1,
    EconomySectorRuleProviderFactV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ClassificationRequest {
    include_vanilla_defaults: bool,
    providers: Vec<ProviderRequest>,
    observations: Vec<ObservationRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ProviderRequest {
    provider_id: String,
    rules: Vec<RuleRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct RuleRequest {
    rule_id: String,
    priority: i32,
    criteria: CriteriaRequest,
    target: TargetRequest,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CriteriaRequest {
    industry_ids: Vec<String>,
    industry_tags: Vec<String>,
    industry_categories: Vec<String>,
    commodity_ids: Vec<String>,
    commodity_tags: Vec<String>,
    commodity_categories: Vec<String>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct TargetRequest {
    sector_id: String,
    role: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct ObservationRequest {
    normalized_faction_id: String,
    normalized_industry_id: String,
    tags: Vec<String>,
    categories: Vec<String>,
    commodities: Vec<CommodityRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CommodityRequest {
    normalized_commodity_id: String,
    tags: Vec<String>,
    categories: Vec<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ClassificationResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    decisions: Option<Vec<DecisionView>>,
}

impl ClassificationResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            decisions: None,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DecisionView {
    status: &'static str,
    sector: Option<SectorView>,
    selected_rule_key: Option<String>,
    candidate_rule_keys: Vec<String>,
    aggregation_kind: &'static str,
    aggregation_identity: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct SectorView {
    sector_id: String,
    role: &'static str,
    definition_hash: String,
}

fn sector_view(sector: EconomySectorDefinitionV1) -> Result<SectorView, EconomyClassifierErrorV1> {
    let (_, definition_hash) =
        canonicalize_economy_sector_definition_v1(sector.sector_id.clone(), sector.role)
            .map_err(|_| EconomyClassifierErrorV1::InvalidInput)?;
    Ok(SectorView {
        sector_id: sector.sector_id,
        role: sector.role.as_str(),
        definition_hash,
    })
}

fn classify_typed(request: ClassificationRequest) -> ClassificationResponse {
    let serialize_typed = |value: ClassificationResponse| value;
    let providers = match request
        .providers
        .into_iter()
        .map(prepare_provider)
        .collect::<Result<Vec<_>, _>>()
    {
        Ok(providers) => providers,
        Err(error) => {
            return serialize_typed(ClassificationResponse::invalid(error.diagnostic_code()))
        }
    };
    let observations = match request
        .observations
        .into_iter()
        .map(prepare_observation)
        .collect::<Result<Vec<_>, _>>()
    {
        Ok(observations) => observations,
        Err(error) => {
            return serialize_typed(ClassificationResponse::invalid(error.diagnostic_code()))
        }
    };
    let decisions =
        match classify_economy_sectors(request.include_vanilla_defaults, &providers, &observations)
        {
            Ok(decisions) => decisions,
            Err(error) => {
                return serialize_typed(ClassificationResponse::invalid(error.diagnostic_code()))
            }
        };
    let views = decisions
        .into_iter()
        .map(|decision| {
            Ok(DecisionView {
                status: decision.status.as_str(),
                sector: decision.sector.map(sector_view).transpose()?,
                selected_rule_key: decision.selected_rule_key,
                candidate_rule_keys: decision.candidate_rule_keys,
                aggregation_kind: decision.aggregation_kind.as_str(),
                aggregation_identity: decision.aggregation_identity,
            })
        })
        .collect::<Result<Vec<_>, EconomyClassifierErrorV1>>();
    let views = match views {
        Ok(views) => views,
        Err(error) => {
            return serialize_typed(ClassificationResponse::invalid(error.diagnostic_code()))
        }
    };
    serialize_typed(ClassificationResponse {
        schema_version: SCHEMA_VERSION,
        status: "PROJECTED",
        diagnostic_code: None,
        decisions: Some(views),
    })
}

#[cfg(test)]
pub(crate) fn classify_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize_typed(ClassificationResponse::invalid(
            "SXB-ECONOMY-CLASSIFIER-CAPACITY",
        ));
    }
    let request: ClassificationRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize_typed(ClassificationResponse::invalid(
                "SXB-ECONOMY-CLASSIFIER-REQUEST",
            ))
        }
    };
    let providers = match request
        .providers
        .into_iter()
        .map(prepare_provider)
        .collect::<Result<Vec<_>, _>>()
    {
        Ok(providers) => providers,
        Err(error) => {
            return serialize_typed(ClassificationResponse::invalid(error.diagnostic_code()))
        }
    };
    let observations = match request
        .observations
        .into_iter()
        .map(prepare_observation)
        .collect::<Result<Vec<_>, _>>()
    {
        Ok(observations) => observations,
        Err(error) => {
            return serialize_typed(ClassificationResponse::invalid(error.diagnostic_code()))
        }
    };
    let decisions =
        match classify_economy_sectors(request.include_vanilla_defaults, &providers, &observations)
        {
            Ok(decisions) => decisions,
            Err(error) => {
                return serialize_typed(ClassificationResponse::invalid(error.diagnostic_code()))
            }
        };
    let views = decisions
        .into_iter()
        .map(|decision| {
            Ok(DecisionView {
                status: decision.status.as_str(),
                sector: decision.sector.map(sector_view).transpose()?,
                selected_rule_key: decision.selected_rule_key,
                candidate_rule_keys: decision.candidate_rule_keys,
                aggregation_kind: decision.aggregation_kind.as_str(),
                aggregation_identity: decision.aggregation_identity,
            })
        })
        .collect::<Result<Vec<_>, EconomyClassifierErrorV1>>();
    let views = match views {
        Ok(views) => views,
        Err(error) => {
            return serialize_typed(ClassificationResponse::invalid(error.diagnostic_code()))
        }
    };
    serialize_typed(ClassificationResponse {
        schema_version: SCHEMA_VERSION,
        status: "PROJECTED",
        diagnostic_code: None,
        decisions: Some(views),
    })
}

fn prepare_provider(
    provider: ProviderRequest,
) -> Result<EconomySectorRuleProviderFactV1, EconomyClassifierErrorV1> {
    let rules = provider
        .rules
        .into_iter()
        .map(prepare_rule)
        .collect::<Result<Vec<_>, _>>()?;
    Ok(EconomySectorRuleProviderFactV1 {
        provider_id: provider.provider_id,
        rules,
    })
}

fn prepare_rule(rule: RuleRequest) -> Result<EconomySectorRuleFactV1, EconomyClassifierErrorV1> {
    let role = EconomySectorRoleV1::from_name(&rule.target.role)
        .ok_or(EconomyClassifierErrorV1::InvalidInput)?;
    Ok(EconomySectorRuleFactV1 {
        rule_id: rule.rule_id,
        priority: rule.priority,
        criteria: EconomyRuleCriteriaV1 {
            industry_ids: rule.criteria.industry_ids,
            industry_tags: rule.criteria.industry_tags,
            industry_categories: rule.criteria.industry_categories,
            commodity_ids: rule.criteria.commodity_ids,
            commodity_tags: rule.criteria.commodity_tags,
            commodity_categories: rule.criteria.commodity_categories,
        },
        target: sxb_application::EconomySectorDefinitionV1 {
            sector_id: rule.target.sector_id,
            role,
        },
    })
}

fn prepare_observation(
    observation: ObservationRequest,
) -> Result<EconomyIndustryObservationFactV1, EconomyClassifierErrorV1> {
    let commodities = observation
        .commodities
        .into_iter()
        .map(|commodity| EconomyCommodityObservationFactV1 {
            normalized_commodity_id: commodity.normalized_commodity_id,
            tags: commodity.tags,
            categories: commodity.categories,
        })
        .collect();
    Ok(EconomyIndustryObservationFactV1 {
        normalized_faction_id: observation.normalized_faction_id,
        normalized_industry_id: observation.normalized_industry_id,
        tags: observation.tags,
        categories: observation.categories,
        commodities,
    })
}

#[cfg(test)]
fn serialize_typed(response: ClassificationResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-ECONOMY-CLASSIFIER-SERIALIZE\",\"decisions\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_economy_sector_classifier.rs
#[path = "wire_generated/live_runtime_economy_sector_classifier.rs"]
mod _sxb_wire_generated_live_runtime_economy_sector_classifier;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_economy_sector_classifier::*;
// @sxb-wire-bindings-end live_runtime_economy_sector_classifier.rs

#[cfg(test)]
mod tests {
    use super::classify_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_vanilla_default_decision() {
        let response = parse(&classify_json(
            r#"{"includeVanillaDefaults":true,"providers":[],"observations":[{"normalizedFactionId":"hegemony","normalizedIndustryId":"farming","tags":[],"categories":[],"commodities":[]}]}"#,
        ));
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(response["decisions"][0]["status"], "CLASSIFIED");
        assert_eq!(
            response["decisions"][0]["sector"]["sectorId"],
            "food_production"
        );
        assert_eq!(response["decisions"][0]["sector"]["role"], "PRODUCTIVE");
        assert_eq!(
            response["decisions"][0]["selectedRuleKey"],
            "vanilla:farming"
        );
        assert_eq!(
            response["decisions"][0]["aggregationKind"],
            "FACTION_SECTOR"
        );
    }

    #[test]
    fn projects_custom_provider_and_conflict() {
        let request = r#"{"includeVanillaDefaults":false,"providers":[{"providerId":"alpha","rules":[{"ruleId":"x","priority":500,"criteria":{"industryIds":["special"],"industryTags":[],"industryCategories":[],"commodityIds":[],"commodityTags":[],"commodityCategories":[]},"target":{"sectorId":"sector_a","role":"SERVICES"}}]},{"providerId":"bravo","rules":[{"ruleId":"x","priority":500,"criteria":{"industryIds":["special"],"industryTags":[],"industryCategories":[],"commodityIds":[],"commodityTags":[],"commodityCategories":[]},"target":{"sectorId":"sector_b","role":"PROCESSING"}}]}],"observations":[{"normalizedFactionId":"faction-a","normalizedIndustryId":"special","tags":[],"categories":[],"commodities":[]}]}"#;
        let response = parse(&classify_json(request));
        assert_eq!(response["decisions"][0]["status"], "CONFLICT");
        assert_eq!(response["decisions"][0]["candidateRuleKeys"][0], "alpha:x");
        assert_eq!(response["decisions"][0]["candidateRuleKeys"][1], "bravo:x");
        assert_eq!(
            response["decisions"][0]["aggregationKind"],
            "FACTION_UNCLASSIFIED_INDUSTRY"
        );
        assert!(response["decisions"][0]["sector"].is_null());
    }

    #[test]
    fn rejects_unknown_fields_roles_and_duplicate_rules() {
        let unknown = parse(&classify_json(
            r#"{"includeVanillaDefaults":true,"providers":[],"observations":[],"extra":true}"#,
        ));
        assert_eq!(unknown["diagnosticCode"], "SXB-ECONOMY-CLASSIFIER-REQUEST");
        let role = parse(&classify_json(
            r#"{"includeVanillaDefaults":false,"providers":[{"providerId":"alpha","rules":[{"ruleId":"x","priority":1,"criteria":{"industryIds":["a"],"industryTags":[],"industryCategories":[],"commodityIds":[],"commodityTags":[],"commodityCategories":[]},"target":{"sectorId":"sector_a","role":"UNKNOWN"}}]}],"observations":[]}"#,
        ));
        assert_eq!(role["diagnosticCode"], "SXB-ECONOMY-CLASSIFIER-INPUT");
        let duplicate = parse(&classify_json(
            r#"{"includeVanillaDefaults":false,"providers":[{"providerId":"alpha","rules":[{"ruleId":"x","priority":1,"criteria":{"industryIds":["a"],"industryTags":[],"industryCategories":[],"commodityIds":[],"commodityTags":[],"commodityCategories":[]},"target":{"sectorId":"sector_a","role":"SERVICES"}},{"ruleId":"x","priority":2,"criteria":{"industryIds":["b"],"industryTags":[],"industryCategories":[],"commodityIds":[],"commodityTags":[],"commodityCategories":[]},"target":{"sectorId":"sector_b","role":"SERVICES"}}]}],"observations":[]}"#,
        ));
        assert_eq!(
            duplicate["diagnosticCode"],
            "SXB-ECONOMY-CLASSIFIER-DUPLICATE-RULE"
        );
        assert!(duplicate["decisions"].is_null());
    }
}
