//! 公司目录公开主体资格的只读 ABI。
//!
//! 职责：严格解析目录条目与公司身份，调用 `sxb-application` 单源分组规则并返回主体键。
//! 边界：不读取 live handle、市场、持仓、价格或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    company_catalog_public_group_key, CompanyCatalogEligibilityEntryV1,
    CompanyCatalogEligibilityIdentityV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EligibilityRequest {
    catalog_entries: Vec<CatalogEntryRequest>,
    identity: IdentityRequest,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CatalogEntryRequest {
    faction_id: String,
    category_id: String,
    #[serde(default)]
    profile_id: String,
    company_id: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct IdentityRequest {
    company_id: String,
    faction_id: String,
    normalized_sector: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct EligibilityResult {
    schema_version: u32,
    status: &'static str,
    group_key: Option<String>,
    diagnostic_code: Option<&'static str>,
}

impl EligibilityResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            group_key: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_typed(request: EligibilityRequest) -> EligibilityResult {
    let serialize = |value: EligibilityResult| value;
    let catalog = request
        .catalog_entries
        .into_iter()
        .map(|entry| CompanyCatalogEligibilityEntryV1 {
            faction_id: entry.faction_id,
            category_id: entry.category_id,
            profile_id: entry.profile_id,
            company_id: entry.company_id,
        })
        .collect::<Vec<_>>();
    let identity = CompanyCatalogEligibilityIdentityV1 {
        company_id: request.identity.company_id,
        faction_id: request.identity.faction_id,
        normalized_sector: request.identity.normalized_sector,
    };
    match company_catalog_public_group_key(&catalog, &identity) {
        Ok(Some(group_key)) => serialize(EligibilityResult {
            schema_version: SCHEMA_VERSION,
            status: "PUBLIC",
            group_key: Some(group_key),
            diagnostic_code: None,
        }),
        Ok(None) => serialize(EligibilityResult {
            schema_version: SCHEMA_VERSION,
            status: "ABSENT",
            group_key: None,
            diagnostic_code: None,
        }),
        Err(error) => serialize(EligibilityResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(EligibilityResult::invalid(
            "SXB-CATALOG-ELIGIBILITY-CAPACITY",
        ));
    }
    let request: EligibilityRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize(EligibilityResult::invalid(
                "SXB-CATALOG-ELIGIBILITY-REQUEST",
            ));
        }
    };
    let catalog = request
        .catalog_entries
        .into_iter()
        .map(|entry| CompanyCatalogEligibilityEntryV1 {
            faction_id: entry.faction_id,
            category_id: entry.category_id,
            profile_id: entry.profile_id,
            company_id: entry.company_id,
        })
        .collect::<Vec<_>>();
    let identity = CompanyCatalogEligibilityIdentityV1 {
        company_id: request.identity.company_id,
        faction_id: request.identity.faction_id,
        normalized_sector: request.identity.normalized_sector,
    };
    match company_catalog_public_group_key(&catalog, &identity) {
        Ok(Some(group_key)) => serialize(EligibilityResult {
            schema_version: SCHEMA_VERSION,
            status: "PUBLIC",
            group_key: Some(group_key),
            diagnostic_code: None,
        }),
        Ok(None) => serialize(EligibilityResult {
            schema_version: SCHEMA_VERSION,
            status: "ABSENT",
            group_key: None,
            diagnostic_code: None,
        }),
        Err(error) => serialize(EligibilityResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
fn serialize(result: EligibilityResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"groupKey\":null,\"diagnosticCode\":\"SXB-CATALOG-ELIGIBILITY-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_company_catalog_instrument_eligibility.rs
#[path = "wire_generated/live_runtime_company_catalog_instrument_eligibility.rs"]
mod _sxb_wire_generated_live_runtime_company_catalog_instrument_eligibility;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_company_catalog_instrument_eligibility::*;
// @sxb-wire-bindings-end live_runtime_company_catalog_instrument_eligibility.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_public_absent_and_legacy_groups() {
        let public = parse(&project_json(
            r#"{"catalogEntries":[{"factionId":"CFU","categoryId":"industry","profileId":"company.sector.cfu.heavy_industry","companyId":"company.v1.abc"}],"identity":{"companyId":"legacy-a","factionId":"CFU","normalizedSector":"heavy_industry"}}"#,
        ));
        assert_eq!(public["status"], "PUBLIC");
        assert_eq!(public["groupKey"], "catalog:cfu|industry|company.v1.abc");

        let absent = parse(&project_json(
            r#"{"catalogEntries":[{"factionId":"CFU","categoryId":"industry","profileId":"company.sector.cfu.heavy_industry","companyId":"company.v1.abc"}],"identity":{"companyId":"legacy-b","factionId":"pirates","normalizedSector":"defense"}}"#,
        ));
        assert_eq!(absent["status"], "ABSENT");
        assert!(absent["groupKey"].is_null());

        let legacy = parse(&project_json(
            r#"{"catalogEntries":[],"identity":{"companyId":"legacy-c","factionId":"CFU","normalizedSector":"defense"}}"#,
        ));
        assert_eq!(legacy["status"], "PUBLIC");
        assert_eq!(legacy["groupKey"], "legacy:legacy-c");
    }

    #[test]
    fn invalid_input_and_extra_fields_fail_closed() {
        let extra = parse(&project_json(
            r#"{"catalogEntries":[],"identity":{"companyId":"legacy-c","factionId":"CFU","normalizedSector":"defense"},"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-CATALOG-ELIGIBILITY-REQUEST");

        let invalid = parse(&project_json(
            r#"{"catalogEntries":[],"identity":{"companyId":"legacy-c","factionId":" ","normalizedSector":"defense"}}"#,
        ));
        assert_eq!(
            invalid["diagnosticCode"],
            "SXB-CATALOG-ELIGIBILITY-IDENTITY"
        );
    }
}
