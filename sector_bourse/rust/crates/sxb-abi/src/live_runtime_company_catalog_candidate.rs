//! 公开公司目录候选投影的无状态 ABI。
//!
//! 职责：严格解析目录条目与身份，调用 `sxb-application` 完成过滤、身份校验和排序。
//! 边界：不读取市场、持仓、订单或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    company_catalog_candidates, CompanyCandidateCatalogEntryV1, CompanyCandidateIdentityV1,
    CompanyCatalogOriginV1, CompanyIdentityAggregationKindV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CatalogEntryRequest {
    company_id: String,
    profile_id: String,
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    runtime_state: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CatalogOriginRequest {
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    profile_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct IdentityRequest {
    company_id: String,
    aggregation_kind: String,
    faction_id: String,
    normalized_sector: String,
    independent_market_id: Option<String>,
    catalog_origin: Option<CatalogOriginRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CandidateRequest {
    catalog_entries: Vec<CatalogEntryRequest>,
    identities: Vec<IdentityRequest>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CandidateResult {
    schema_version: u32,
    status: &'static str,
    company_ids: Vec<String>,
    diagnostic_code: Option<&'static str>,
}

impl CandidateResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            company_ids: Vec::new(),
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_typed(request: CandidateRequest) -> CandidateResult {
    let serialize = |value: CandidateResult| value;
    let catalog = request
        .catalog_entries
        .into_iter()
        .map(|entry| CompanyCandidateCatalogEntryV1 {
            company_id: entry.company_id,
            profile_id: entry.profile_id,
            source_mod_id: entry.source_mod_id,
            faction_id: entry.faction_id,
            category_id: entry.category_id,
            runtime_state: entry.runtime_state,
        })
        .collect::<Vec<_>>();
    let mut identities = Vec::with_capacity(request.identities.len());
    for identity in request.identities {
        let aggregation_kind = match identity.aggregation_kind.as_str() {
            "FACTION_SECTOR_CONSORTIUM" => {
                CompanyIdentityAggregationKindV1::FactionSectorConsortium
            }
            "INDEPENDENT_MARKET_COMPANY" => {
                CompanyIdentityAggregationKindV1::IndependentMarketCompany
            }
            "CATALOG_PORTABLE_COMPANY" => CompanyIdentityAggregationKindV1::CatalogPortableCompany,
            _ => return serialize(CandidateResult::invalid("SXB-CANDIDATE-AGGREGATION")),
        };
        identities.push(CompanyCandidateIdentityV1 {
            company_id: identity.company_id,
            aggregation_kind,
            faction_id: identity.faction_id,
            normalized_sector: identity.normalized_sector,
            independent_market_id: identity.independent_market_id,
            catalog_origin: identity
                .catalog_origin
                .map(|origin| CompanyCatalogOriginV1 {
                    source_mod_id: origin.source_mod_id,
                    faction_id: origin.faction_id,
                    category_id: origin.category_id,
                    profile_id: origin.profile_id,
                }),
        });
    }
    match company_catalog_candidates(&catalog, &identities) {
        Ok(company_ids) => serialize(CandidateResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            company_ids,
            diagnostic_code: None,
        }),
        Err(error) => serialize(CandidateResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(CandidateResult::invalid("SXB-CANDIDATE-CAPACITY"));
    }
    let request: CandidateRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(CandidateResult::invalid("SXB-CANDIDATE-REQUEST")),
    };
    let catalog = request
        .catalog_entries
        .into_iter()
        .map(|entry| CompanyCandidateCatalogEntryV1 {
            company_id: entry.company_id,
            profile_id: entry.profile_id,
            source_mod_id: entry.source_mod_id,
            faction_id: entry.faction_id,
            category_id: entry.category_id,
            runtime_state: entry.runtime_state,
        })
        .collect::<Vec<_>>();
    let mut identities = Vec::with_capacity(request.identities.len());
    for identity in request.identities {
        let aggregation_kind = match identity.aggregation_kind.as_str() {
            "FACTION_SECTOR_CONSORTIUM" => {
                CompanyIdentityAggregationKindV1::FactionSectorConsortium
            }
            "INDEPENDENT_MARKET_COMPANY" => {
                CompanyIdentityAggregationKindV1::IndependentMarketCompany
            }
            "CATALOG_PORTABLE_COMPANY" => CompanyIdentityAggregationKindV1::CatalogPortableCompany,
            _ => return serialize(CandidateResult::invalid("SXB-CANDIDATE-AGGREGATION")),
        };
        identities.push(CompanyCandidateIdentityV1 {
            company_id: identity.company_id,
            aggregation_kind,
            faction_id: identity.faction_id,
            normalized_sector: identity.normalized_sector,
            independent_market_id: identity.independent_market_id,
            catalog_origin: identity
                .catalog_origin
                .map(|origin| CompanyCatalogOriginV1 {
                    source_mod_id: origin.source_mod_id,
                    faction_id: origin.faction_id,
                    category_id: origin.category_id,
                    profile_id: origin.profile_id,
                }),
        });
    }
    match company_catalog_candidates(&catalog, &identities) {
        Ok(company_ids) => serialize(CandidateResult {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            company_ids,
            diagnostic_code: None,
        }),
        Err(error) => serialize(CandidateResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
fn serialize(result: CandidateResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"companyIds\":[],\"diagnosticCode\":\"SXB-CANDIDATE-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_company_catalog_candidate.rs
#[path = "wire_generated/live_runtime_company_catalog_candidate.rs"]
mod _sxb_wire_generated_live_runtime_company_catalog_candidate;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_company_catalog_candidate::*;
// @sxb-wire-bindings-end live_runtime_company_catalog_candidate.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_visible_entries_in_stable_order_without_identities() {
        let result = parse(&project_json(
            r#"{"catalogEntries":[{"companyId":"company-b","profileId":"p-b","sourceModId":"m","factionId":"HeGemony","categoryId":"Industry","runtimeState":"PUBLIC"},{"companyId":"company-a","profileId":"p-a","sourceModId":"m","factionId":"hegemony","categoryId":"civil","runtimeState":"ELIGIBLE_UNLISTED"},{"companyId":"dormant","profileId":"p-d","sourceModId":"m","factionId":"hegemony","categoryId":"resources","runtimeState":"DORMANT"},{"companyId":"hidden","profileId":"p-h","sourceModId":"m","factionId":"hegemony","categoryId":"civil","runtimeState":"HIDDEN"}],"identities":[]}"#,
        ));
        assert_eq!(result["status"], "PROJECTED");
        assert_eq!(result["companyIds"][0], "company-a");
        assert_eq!(result["companyIds"][1], "company-b");
        assert_eq!(result["companyIds"].as_array().map_or(0, Vec::len), 2);
    }

    #[test]
    fn unknown_aggregation_or_extra_field_fails_closed() {
        let bad = parse(&project_json(
            r#"{"catalogEntries":[],"identities":[{"companyId":"x","aggregationKind":"OTHER","factionId":"f","normalizedSector":"industry","independentMarketId":null,"catalogOrigin":null}]}"#,
        ));
        assert_eq!(bad["status"], "INVALID_INPUT");
        assert_eq!(bad["diagnosticCode"], "SXB-CANDIDATE-AGGREGATION");

        let extra = parse(&project_json(
            r#"{"catalogEntries":[],"identities":[],"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-CANDIDATE-REQUEST");
    }
}
