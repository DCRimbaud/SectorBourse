//! 公司生命周期目录迁移的无状态 ABI110。
//!
//! 职责：严格解析 camelCase typed 生命周期快照与迁移计划，调用 `sxb-application` 单源迁移算法，
//! 返回同一 typed 快照对象与重绑定映射；Java 只做 DTO 映射与顶层哈希核对。
//! 边界：只处理值型 wire，不访问 live handle、运行时、存档或游戏 API；Rust 重建并校验哈希与闭包。
//! 失败语义：未知/缺失字段、错误 schema、非法快照、计划或身份闭包失败均返回稳定诊断码。
//! 最近修改：2026-12-21。

use crate::live_runtime_company_lifecycle_wire::CompanyLifecycleSnapshotWireV1;
use serde::de::DeserializeOwned;
use serde::{Deserialize, Deserializer, Serialize};
use std::collections::BTreeMap;
use sxb_application::{
    migrate_company_catalog_lifecycle, CompanyCatalogLifecycleAliasV1,
    CompanyCatalogLifecycleMigrationStatusV1, CompanyCatalogLifecyclePlanItemV1,
    CompanyCatalogLifecyclePlanV1,
};

const SCHEMA_VERSION: u32 = 1;
const REQUEST_DIAGNOSTIC: &str = "SXB-COMPANY-MIGRATION-REQUEST";
const SNAPSHOT_DIAGNOSTIC: &str = "SXB-COMPANY-MIGRATION-SNAPSHOT";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-COMPANY-MIGRATION-CAPACITY";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-COMPANY-MIGRATION-SERIALIZE";

type Diagnostic = &'static str;

#[derive(Clone, Debug)]
struct Nullable<T>(Option<T>);

impl<'de, T> Deserialize<'de> for Nullable<T>
where
    T: DeserializeOwned,
{
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: Deserializer<'de>,
    {
        let value = serde_json::Value::deserialize(deserializer)?;
        if value.is_null() {
            Ok(Self(None))
        } else {
            serde_json::from_value(value)
                .map(|value| Self(Some(value)))
                .map_err(serde::de::Error::custom)
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Request {
    schema_version: u32,
    snapshot: CompanyLifecycleSnapshotWireV1,
    plan: PlanRequest,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PlanRequest {
    items: Vec<PlanItemRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PlanItemRequest {
    legacy_company_id: String,
    status: StatusRequest,
    alias: Nullable<AliasRequest>,
    legacy_instrument_id: String,
    target_instrument_id: String,
}

#[derive(Clone, Copy, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
enum StatusRequest {
    Mapped,
    IndependentMarketUnchanged,
    AlreadyCatalogBacked,
    CatalogEntryMissing,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct AliasRequest {
    portable_company_id: String,
    source_mod_id: String,
    faction_id: String,
    category_id: String,
    profile_id: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    snapshot: Option<CompanyLifecycleSnapshotWireV1>,
    snapshot_state_hash: Option<String>,
    state_hashes_by_legacy_hash: Option<BTreeMap<String, String>>,
    company_ids_by_legacy_id: Option<BTreeMap<String, String>>,
    event_hashes_by_legacy_hash: Option<BTreeMap<String, String>>,
    changed_companies: Option<u32>,
    changed_states: Option<u32>,
    diagnostic_code: Option<Diagnostic>,
}

impl Response {
    fn invalid(diagnostic_code: Diagnostic) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            snapshot: None,
            snapshot_state_hash: None,
            state_hashes_by_legacy_hash: None,
            company_ids_by_legacy_id: None,
            event_hashes_by_legacy_hash: None,
            changed_companies: None,
            changed_states: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn evaluate_typed(request: Request) -> Response {
    let serialize = |value: Response| value;
    if request.schema_version != SCHEMA_VERSION {
        return serialize(Response::invalid(REQUEST_DIAGNOSTIC));
    }
    match evaluate(&request) {
        Ok(response) => serialize(response),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

#[cfg(test)]
pub(crate) fn evaluate_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: Request = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(REQUEST_DIAGNOSTIC)),
    };
    if request.schema_version != SCHEMA_VERSION {
        return serialize(Response::invalid(REQUEST_DIAGNOSTIC));
    }
    match evaluate(&request) {
        Ok(response) => serialize(response),
        Err(diagnostic) => serialize(Response::invalid(diagnostic)),
    }
}

fn evaluate(request: &Request) -> Result<Response, Diagnostic> {
    let snapshot = request
        .snapshot
        .try_into_domain()
        .map_err(|_| SNAPSHOT_DIAGNOSTIC)?;
    let plan = CompanyCatalogLifecyclePlanV1 {
        items: request
            .plan
            .items
            .iter()
            .map(|item| CompanyCatalogLifecyclePlanItemV1 {
                legacy_company_id: item.legacy_company_id.clone(),
                status: map_status(item.status),
                alias: item
                    .alias
                    .0
                    .as_ref()
                    .map(|alias| CompanyCatalogLifecycleAliasV1 {
                        portable_company_id: alias.portable_company_id.clone(),
                        source_mod_id: alias.source_mod_id.clone(),
                        faction_id: alias.faction_id.clone(),
                        category_id: alias.category_id.clone(),
                        profile_id: alias.profile_id.clone(),
                    }),
                legacy_instrument_id: item.legacy_instrument_id.clone(),
                target_instrument_id: item.target_instrument_id.clone(),
            })
            .collect(),
    };
    let result = migrate_company_catalog_lifecycle(&snapshot, &plan)
        .map_err(|error| error.diagnostic_code())?;
    let snapshot = CompanyLifecycleSnapshotWireV1::from(result.snapshot());
    Ok(Response {
        schema_version: SCHEMA_VERSION,
        status: "MIGRATED",
        snapshot_state_hash: Some(result.snapshot().state_hash().to_owned()),
        snapshot: Some(snapshot),
        state_hashes_by_legacy_hash: Some(result.state_hashes_by_legacy_hash().clone()),
        company_ids_by_legacy_id: Some(result.company_ids_by_legacy_id().clone()),
        event_hashes_by_legacy_hash: Some(result.event_hashes_by_legacy_hash().clone()),
        changed_companies: Some(result.changed_companies()),
        changed_states: Some(result.changed_states()),
        diagnostic_code: None,
    })
}

const fn map_status(status: StatusRequest) -> CompanyCatalogLifecycleMigrationStatusV1 {
    match status {
        StatusRequest::Mapped => CompanyCatalogLifecycleMigrationStatusV1::Mapped,
        StatusRequest::IndependentMarketUnchanged => {
            CompanyCatalogLifecycleMigrationStatusV1::IndependentMarketUnchanged
        }
        StatusRequest::AlreadyCatalogBacked => {
            CompanyCatalogLifecycleMigrationStatusV1::AlreadyCatalogBacked
        }
        StatusRequest::CatalogEntryMissing => {
            CompanyCatalogLifecycleMigrationStatusV1::CatalogEntryMissing
        }
    }
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        serde_json::to_string(&Response::invalid(SERIALIZE_DIAGNOSTIC)).unwrap_or_else(|_| {
            "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"snapshot\":null,\"snapshotStateHash\":null,\"stateHashesByLegacyHash\":null,\"companyIdsByLegacyId\":null,\"eventHashesByLegacyHash\":null,\"changedCompanies\":null,\"changedStates\":null,\"diagnosticCode\":\"SXB-COMPANY-MIGRATION-SERIALIZE\"}".to_owned()
        })
    })
}

// @sxb-wire-bindings-begin live_runtime_company_catalog_lifecycle_migration.rs
#[path = "wire_generated/live_runtime_company_catalog_lifecycle_migration.rs"]
mod _sxb_wire_generated_live_runtime_company_catalog_lifecycle_migration;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_company_catalog_lifecycle_migration::*;
// @sxb-wire-bindings-end live_runtime_company_catalog_lifecycle_migration.rs

#[cfg(test)]
mod tests {
    use super::evaluate_json;
    use crate::live_runtime_company_lifecycle_wire::CompanyLifecycleSnapshotWireV1;
    use serde_json::{json, Value};
    use sxb_corporate::decode_company_lifecycle_snapshot;

    const SOURCE_JSON: &str =
        include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");
    const LEGACY_COMPANY_ID: &str =
        "00ec0ff6d6cf8a13a85a14bdd0b39721c309deec66dd48cfc11d08a237057668";
    const LEGACY_STATE_HASH: &str =
        "ba936d1910d711c345d74e2267eb0f4543c0119a41d3eb2b83c2ec8ea9e3188b";
    const LEGACY_EVENT_HASH: &str =
        "62d444129fd8d3c6dc1cc528952d6b4f9a32530c09f513369579b09b69d1ceb0";
    const PORTABLE_COMPANY_ID: &str =
        "company.v1.e69c9ecf676f5f9d3570b647b22f60264472b85628cc0b7c9d6adf5b6734d26d";
    const PORTABLE_STATE_HASH: &str =
        "5c9c9c386fa599dd85c09b5605cfd4d833be92fd8a98ce4d594ee41612a52844";
    const PORTABLE_EVENT_HASH: &str =
        "ff5f3dcbde375295e30b1779f348c1979c78d6225830b7a5744657239f1fc51f";
    const PORTABLE_SNAPSHOT_HASH: &str =
        "02c9285216f4b03e636cd5ff57a24da778788018e4ae2bf91168450fda1f552b";
    const LEGACY_INSTRUMENT_ID: &str =
        "eq.00ec0ff6d6cf8a13a85a14bdd0b39721c309deec66dd48cfc11d08a237057";
    const PORTABLE_INSTRUMENT_ID: &str =
        "eq.company.v1.e69c9ecf676f5f9d3570b647b22f60264472b85628cc0b7c9d";

    fn request() -> Value {
        let source = decode_company_lifecycle_snapshot(SOURCE_JSON.trim_end_matches(['\r', '\n']))
            .expect("source lifecycle fixture");
        json!({
            "schemaVersion": 1,
            "snapshot": CompanyLifecycleSnapshotWireV1::from(&source),
            "plan": {
                "items": [{
                    "legacyCompanyId": LEGACY_COMPANY_ID,
                    "status": "MAPPED",
                    "alias": {
                        "portableCompanyId": PORTABLE_COMPANY_ID,
                        "sourceModId": "vanilla",
                        "factionId": "hegemony",
                        "categoryId": "frontier",
                        "profileId": "company.hegemony.core_catalog"
                    },
                    "legacyInstrumentId": LEGACY_INSTRUMENT_ID,
                    "targetInstrumentId": PORTABLE_INSTRUMENT_ID
                }]
            }
        })
    }

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("response JSON")
    }

    #[test]
    fn abi110_returns_closed_snapshot_and_all_rebinding_maps(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let response = parse(&evaluate_json(&request().to_string()));
        assert_eq!(response["schemaVersion"], 1);
        assert_eq!(response["status"], "MIGRATED");
        assert_eq!(response["snapshotStateHash"], PORTABLE_SNAPSHOT_HASH);
        assert_eq!(response["changedCompanies"], 1);
        assert_eq!(response["changedStates"], 1);
        assert!(response["diagnosticCode"].is_null());
        assert_eq!(
            response["stateHashesByLegacyHash"][LEGACY_STATE_HASH],
            PORTABLE_STATE_HASH
        );
        assert_eq!(
            response["companyIdsByLegacyId"][LEGACY_COMPANY_ID],
            PORTABLE_COMPANY_ID
        );
        assert_eq!(
            response["eventHashesByLegacyHash"][LEGACY_EVENT_HASH],
            PORTABLE_EVENT_HASH
        );
        let snapshot_wire: CompanyLifecycleSnapshotWireV1 =
            serde_json::from_value(response["snapshot"].clone())?;
        let snapshot = snapshot_wire.try_into_domain()?;
        assert_eq!(snapshot.state_hash(), PORTABLE_SNAPSHOT_HASH);
        assert_eq!(snapshot.states()[0].state_hash(), PORTABLE_STATE_HASH);
        assert_eq!(snapshot.events()[0].event_hash(), PORTABLE_EVENT_HASH);
        assert_eq!(snapshot.events()[0].company_id(), PORTABLE_COMPANY_ID);
        assert_eq!(
            snapshot.events()[0].after_state().identity().company_id(),
            PORTABLE_COMPANY_ID
        );
        assert_eq!(
            snapshot.batches()[0].events()[0].event_hash(),
            PORTABLE_EVENT_HASH
        );
        Ok(())
    }

    #[test]
    fn abi110_rejects_unknown_missing_fields_bad_snapshot_and_missing_catalog(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut unknown = request();
        unknown["unexpected"] = json!(true);
        let rejected = parse(&evaluate_json(&unknown.to_string()));
        assert_eq!(rejected["status"], "INVALID_INPUT");
        assert_eq!(rejected["diagnosticCode"], "SXB-COMPANY-MIGRATION-REQUEST");
        assert!(rejected["snapshot"].is_null());

        let mut missing_alias = request();
        missing_alias["plan"]["items"][0]
            .as_object_mut()
            .ok_or("plan item is not an object")?
            .remove("alias");
        let rejected = parse(&evaluate_json(&missing_alias.to_string()));
        assert_eq!(rejected["diagnosticCode"], "SXB-COMPANY-MIGRATION-REQUEST");

        let mut bad_snapshot = request();
        bad_snapshot["snapshot"]["stateHash"] = json!("f".repeat(64));
        let rejected = parse(&evaluate_json(&bad_snapshot.to_string()));
        assert_eq!(rejected["diagnosticCode"], "SXB-COMPANY-MIGRATION-SNAPSHOT");

        let mut missing_catalog = request();
        missing_catalog["plan"]["items"][0]["status"] = json!("CATALOG_ENTRY_MISSING");
        missing_catalog["plan"]["items"][0]["alias"] = Value::Null;
        let rejected = parse(&evaluate_json(&missing_catalog.to_string()));
        assert_eq!(rejected["status"], "INVALID_INPUT");
        assert_eq!(rejected["diagnosticCode"], "SXB-COMPANY-MIGRATION-PLAN");
        assert!(rejected["stateHashesByLegacyHash"].is_null());
        Ok(())
    }

    #[test]
    fn abi110_dispatches_only_for_stateless_handle() {
        let request = request().to_string();
        let response = crate::dispatch_live_runtime_buffer_operation(
            0,
            crate::LIVE_BUFFER_OPERATION_MIGRATE_COMPANY_CATALOG_LIFECYCLE,
            &request,
        )
        .expect("ABI110 dispatch");
        assert_eq!(parse(&response)["status"], "MIGRATED");
        assert!(crate::dispatch_live_runtime_buffer_operation(
            1,
            crate::LIVE_BUFFER_OPERATION_MIGRATE_COMPANY_CATALOG_LIFECYCLE,
            &request,
        )
        .is_err());
    }
}
