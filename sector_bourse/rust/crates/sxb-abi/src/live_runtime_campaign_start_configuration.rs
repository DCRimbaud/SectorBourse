//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_campaign_start_configuration.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   提供无状态 ABI130 的开局配置冻结、规范编码、严格解码和估值政策核对入口，返回闭合配置字段与稳定诊断。
//!
//! 边界与不变量：
//!   不读取 live handle、文件、游戏 API、LunaLib 或持久化；所有默认值、范围、枚举归一、政策哈希与配置摘要
//!   均由 `sxb-application` 计算。
//!
//! 失败语义：
//!   请求畸形、未知操作、当前设置解析失败、配置非法或估值政策版本/哈希不一致均返回 INVALID_INPUT，
//!   不返回半份配置。序列化失败只返回稳定诊断。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

use serde::{Deserialize, Serialize};
use serde_json::Value;
use sxb_application::{CampaignStartConfigurationV1, NpcEquityBootstrapValuationPolicyV1};

use super::live_runtime_player_settings_policy::{
    resolve_company_policy, resolve_market_runtime_policy,
};

const SCHEMA_VERSION: u32 = 1;
const DIAGNOSTIC_CAPACITY: &str = "SXB-CAMPAIGN-START-CAPACITY";
const DIAGNOSTIC_REQUEST: &str = "SXB-CAMPAIGN-START-REQUEST";
const DIAGNOSTIC_SERIALIZE: &str = "SXB-CAMPAIGN-START-SERIALIZE";
const DIAGNOSTIC_VALUATION_POLICY: &str = "SXB-CAMPAIGN-START-VALUATION-POLICY";
const DIAGNOSTIC_VALUATION_VERSION: &str = "SXB-CAMPAIGN-START-VALUATION-VERSION";
const DIAGNOSTIC_VALUATION_HASH: &str = "SXB-CAMPAIGN-START-VALUATION-HASH";

#[derive(Deserialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum Request {
    Freeze { settings: Value },
    Encode { configuration_json: String },
    Decode { configuration_json: String },
    ResolveValuationPolicy { configuration_json: String },
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    warnings: Vec<&'static str>,
    configuration: Option<ConfigurationView>,
    valuation_policy: Option<ValuationPolicyView>,
}

impl Response {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            warnings: Vec::new(),
            configuration: None,
            valuation_policy: None,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ConfigurationView {
    schema_version: u32,
    ticks_per_day: u32,
    board_lot_size: i64,
    bootstrap_shares_outstanding_units: i64,
    bootstrap_fallback_price_raw: i64,
    multi_instrument_enabled: bool,
    maximum_instrument_count: u32,
    company_projection_policy: ProjectionPolicyView,
    valuation_policy_version: String,
    minimum_market_cap_credits: i64,
    maximum_market_cap_credits: i64,
    valuation_policy_hash: String,
    configuration_hash: String,
    canonical_json: String,
}

impl ConfigurationView {
    fn from_configuration(configuration: &CampaignStartConfigurationV1) -> Self {
        Self {
            schema_version: 1,
            ticks_per_day: configuration.ticks_per_day(),
            board_lot_size: configuration.board_lot_size(),
            bootstrap_shares_outstanding_units: configuration.bootstrap_shares_outstanding_units(),
            bootstrap_fallback_price_raw: configuration.bootstrap_fallback_price_raw(),
            multi_instrument_enabled: configuration.multi_instrument_enabled(),
            maximum_instrument_count: configuration.maximum_instrument_count(),
            company_projection_policy: ProjectionPolicyView {
                policy_version: configuration.company_projection_policy_version().to_owned(),
                eligible_roles: configuration.eligible_roles().to_vec(),
                eligible_kinds: configuration.eligible_kinds().to_vec(),
                allow_player_owned: configuration.allow_player_owned(),
                allow_non_functional: configuration.allow_non_functional(),
                allow_building: configuration.allow_building(),
                allow_upgrading: configuration.allow_upgrading(),
                policy_hash: configuration.company_projection_policy_hash().to_owned(),
            },
            valuation_policy_version: configuration.valuation_policy_version().to_owned(),
            minimum_market_cap_credits: configuration.minimum_market_cap_credits(),
            maximum_market_cap_credits: configuration.maximum_market_cap_credits(),
            valuation_policy_hash: configuration.valuation_policy_hash().to_owned(),
            configuration_hash: configuration.configuration_hash().to_owned(),
            canonical_json: configuration.encode_canonical_json().to_owned(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProjectionPolicyView {
    policy_version: String,
    eligible_roles: Vec<String>,
    eligible_kinds: Vec<String>,
    allow_player_owned: bool,
    allow_non_functional: bool,
    allow_building: bool,
    allow_upgrading: bool,
    policy_hash: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ValuationPolicyView {
    policy_version: String,
    minimum_market_cap_credits: i64,
    maximum_market_cap_credits: i64,
    policy_hash: String,
}

impl ValuationPolicyView {
    fn from_policy(policy: NpcEquityBootstrapValuationPolicyV1) -> Self {
        Self {
            policy_version: policy.policy_version().to_owned(),
            minimum_market_cap_credits: policy.minimum_market_cap_credits(),
            maximum_market_cap_credits: policy.maximum_market_cap_credits(),
            policy_hash: policy.policy_hash().to_owned(),
        }
    }
}

pub(crate) fn resolve_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(DIAGNOSTIC_CAPACITY));
    }
    let request: Request = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(DIAGNOSTIC_REQUEST)),
    };
    let response = match request {
        Request::Freeze { settings } => freeze(settings),
        Request::Encode { configuration_json } => configuration_result(
            CampaignStartConfigurationV1::decode_json(&configuration_json),
            Vec::new(),
        ),
        Request::Decode { configuration_json } => configuration_result(
            CampaignStartConfigurationV1::decode_json(&configuration_json),
            Vec::new(),
        ),
        Request::ResolveValuationPolicy { configuration_json } => {
            resolve_valuation_policy(&configuration_json)
        }
    };
    serialize(response.unwrap_or_else(Response::invalid))
}

fn freeze(settings: Value) -> Result<Response, &'static str> {
    let root = settings.as_object().ok_or(DIAGNOSTIC_REQUEST)?;
    let (market, market_warnings) = resolve_market_runtime_policy(root)?;
    let (company, company_warnings) = resolve_company_policy(root)?;
    let configuration = CampaignStartConfigurationV1::from_resolved_settings(&market, &company)
        .map_err(|failure| failure.diagnostic_code())?;
    let mut warnings = market_warnings;
    warnings.extend(company_warnings);
    Ok(resolved_configuration(configuration, warnings))
}

fn configuration_result(
    result: Result<
        CampaignStartConfigurationV1,
        sxb_application::CampaignStartConfigurationErrorV1,
    >,
    warnings: Vec<&'static str>,
) -> Result<Response, &'static str> {
    result
        .map(|configuration| resolved_configuration(configuration, warnings))
        .map_err(|failure| failure.diagnostic_code())
}

fn resolved_configuration(
    configuration: CampaignStartConfigurationV1,
    warnings: Vec<&'static str>,
) -> Response {
    Response {
        schema_version: SCHEMA_VERSION,
        status: "RESOLVED",
        diagnostic_code: None,
        warnings,
        configuration: Some(ConfigurationView::from_configuration(&configuration)),
        valuation_policy: None,
    }
}

fn resolve_valuation_policy(configuration_json: &str) -> Result<Response, &'static str> {
    let configuration = CampaignStartConfigurationV1::decode_json(configuration_json)
        .map_err(|failure| failure.diagnostic_code())?;
    let policy = NpcEquityBootstrapValuationPolicyV1::new(
        configuration.minimum_market_cap_credits(),
        configuration.maximum_market_cap_credits(),
    )
    .map_err(|_| DIAGNOSTIC_VALUATION_POLICY)?;
    if policy.policy_version() != configuration.valuation_policy_version() {
        return Err(DIAGNOSTIC_VALUATION_VERSION);
    }
    if policy.policy_hash() != configuration.valuation_policy_hash() {
        return Err(DIAGNOSTIC_VALUATION_HASH);
    }
    Ok(Response {
        schema_version: SCHEMA_VERSION,
        status: "RESOLVED",
        diagnostic_code: None,
        warnings: Vec::new(),
        configuration: None,
        valuation_policy: Some(ValuationPolicyView::from_policy(policy)),
    })
}

fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"{DIAGNOSTIC_SERIALIZE}\",\"warnings\":[],\"configuration\":null,\"valuationPolicy\":null}}"
        )
    })
}

#[cfg(test)]
mod tests {
    use super::resolve_json;
    use serde_json::{json, Value};
    use sxb_application::CampaignStartConfigurationV1;

    const EXISTING_HASH: &str = "50aa2ac9c48b1f76b0d8dcfc605710a0981d18a026bb22b553aac03a50eb4325";

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("response JSON")
    }

    fn invoke(request: Value) -> Value {
        parse(&resolve_json(&request.to_string()))
    }

    fn existing_vector_json(roles: &[&str]) -> String {
        json!({
            "schemaVersion": 1,
            "ticksPerDay": 1,
            "boardLotSize": 100,
            "bootstrapSharesOutstandingUnits": 1_000_000,
            "bootstrapFallbackPriceRaw": 10_000,
            "multiInstrumentEnabled": true,
            "maximumInstrumentCount": 16,
            "companyProjectionPolicy": {
                "policyVersion": "npc-equity-operating-company-v2",
                "eligibleRoles": roles,
                "eligibleKinds": ["INDUSTRY"],
                "allowPlayerOwned": true,
                "allowNonFunctional": false,
                "allowBuilding": false,
                "allowUpgrading": false,
                "policyHash": "1".repeat(64),
            },
            "valuationPolicyVersion": "valuation-v1",
            "minimumMarketCapCredits": 100,
            "maximumMarketCapCredits": 1_000_000,
            "valuationPolicyHash": "2".repeat(64),
            "configurationHash": EXISTING_HASH,
        })
        .to_string()
    }

    #[test]
    fn freezes_resolved_current_settings_with_warnings() {
        let response = invoke(json!({
            "operation": "FREEZE",
            "settings": {
                "market": {
                    "ticksPerDay": 0,
                    "boardLotSize": 25
                },
                "company": {
                    "bootstrapSharesOutstandingBillions": 0.25
                }
            }
        }));
        assert_eq!(response["status"], "RESOLVED");
        assert!(response["diagnosticCode"].is_null());
        assert_eq!(
            response["warnings"],
            json!(["MARKET_TICKS_PER_DAY_INVALID"])
        );
        assert_eq!(response["configuration"]["ticksPerDay"], 1);
        assert_eq!(response["configuration"]["boardLotSize"], 25);
        assert_eq!(
            response["configuration"]["bootstrapSharesOutstandingUnits"],
            250_000_000_i64
        );
        assert_eq!(
            response["configuration"]["companyProjectionPolicy"]["eligibleRoles"],
            json!([
                "PRODUCTIVE",
                "PROCESSING",
                "MANUFACTURING",
                "LOGISTICS",
                "SERVICES",
                "RESEARCH",
                "FINANCE"
            ])
        );
        let canonical = response["configuration"]["canonicalJson"]
            .as_str()
            .expect("canonical JSON");
        let restored = CampaignStartConfigurationV1::decode_json(canonical)
            .expect("canonical configuration decodes");
        assert_eq!(
            restored.configuration_hash(),
            response["configuration"]["configurationHash"]
                .as_str()
                .expect("hash")
        );
        assert_eq!(restored.ticks_per_day(), 1);
        assert_eq!(restored.board_lot_size(), 25);
        assert_eq!(restored.bootstrap_shares_outstanding_units(), 250_000_000);
    }

    #[test]
    fn decode_and_encode_preserve_existing_vector_and_normalize_enum_order() {
        let canonical = existing_vector_json(&["PRODUCTIVE", "PROCESSING", "SERVICES"]);
        let decoded = invoke(json!({
            "operation": "DECODE",
            "configurationJson": canonical
        }));
        assert_eq!(decoded["status"], "RESOLVED");
        assert_eq!(decoded["configuration"]["configurationHash"], EXISTING_HASH);
        assert_eq!(
            decoded["configuration"]["companyProjectionPolicy"]["eligibleRoles"],
            json!(["PRODUCTIVE", "PROCESSING", "SERVICES"])
        );

        let unordered = existing_vector_json(&["SERVICES", "PRODUCTIVE", "PROCESSING"]);
        let normalized = invoke(json!({
            "operation": "ENCODE",
            "configurationJson": unordered
        }));
        assert_eq!(normalized["status"], "RESOLVED");
        assert_eq!(
            normalized["configuration"]["canonicalJson"],
            decoded["configuration"]["canonicalJson"]
        );
        assert_eq!(
            normalized["configuration"]["configurationHash"],
            EXISTING_HASH
        );
    }

    #[test]
    fn rejects_tampering_unknown_missing_duplicate_out_of_range_and_schema() {
        let base: Value = serde_json::from_str(&existing_vector_json(&[
            "PRODUCTIVE",
            "PROCESSING",
            "SERVICES",
        ]))
        .expect("fixture");

        let mut tampered = base.clone();
        tampered["configurationHash"] = json!("0".repeat(64));

        let mut unknown_field = base.clone();
        unknown_field["unexpected"] = json!(true);

        let mut missing_field = base.clone();
        missing_field
            .as_object_mut()
            .expect("object")
            .remove("boardLotSize");

        let mut duplicate_enum = base.clone();
        duplicate_enum["companyProjectionPolicy"]["eligibleRoles"]
            .as_array_mut()
            .expect("roles")
            .push(json!("PRODUCTIVE"));

        let mut unknown_enum = base.clone();
        unknown_enum["companyProjectionPolicy"]["eligibleKinds"] = json!(["FICTIONAL"]);

        let mut out_of_range = base.clone();
        out_of_range["ticksPerDay"] = json!(0);

        let mut schema = base;
        schema["schemaVersion"] = json!(2);

        for (name, document, expected_code) in [
            ("tampered", tampered, "SXB-CAMPAIGN-START-HASH"),
            ("unknown", unknown_field, "SXB-CAMPAIGN-START-JSON"),
            ("missing", missing_field, "SXB-CAMPAIGN-START-JSON"),
            ("duplicate", duplicate_enum, "SXB-CAMPAIGN-START-ENUM"),
            ("range", out_of_range, "SXB-CAMPAIGN-START-RANGE"),
            ("schema", schema, "SXB-CAMPAIGN-START-SCHEMA"),
        ] {
            let response = invoke(json!({
                "operation": "DECODE",
                "configurationJson": document.to_string()
            }));
            assert_eq!(response["status"], "INVALID_INPUT", "{name}");
            assert_eq!(response["diagnosticCode"], expected_code, "{name}");
            assert!(response["configuration"].is_null(), "{name}");
            assert!(response["valuationPolicy"].is_null(), "{name}");
        }

        let unknown_enum_response = invoke(json!({
            "operation": "DECODE",
            "configurationJson": unknown_enum.to_string()
        }));
        assert_eq!(
            unknown_enum_response["diagnosticCode"],
            "SXB-CAMPAIGN-START-ENUM"
        );
    }

    #[test]
    fn resolves_frozen_valuation_policy_and_rejects_mismatches() {
        let frozen = invoke(json!({"operation": "FREEZE", "settings": {}}));
        let canonical = frozen["configuration"]["canonicalJson"]
            .as_str()
            .expect("canonical")
            .to_owned();
        let resolved = invoke(json!({
            "operation": "RESOLVE_VALUATION_POLICY",
            "configurationJson": canonical
        }));
        assert_eq!(resolved["status"], "RESOLVED");
        assert!(resolved["configuration"].is_null());
        assert_eq!(
            resolved["valuationPolicy"]["policyVersion"],
            "npc-equity-market-cap-anchor-v4"
        );
        assert_eq!(
            resolved["valuationPolicy"]["minimumMarketCapCredits"],
            6_300_000_000_i64
        );
        assert_eq!(
            resolved["valuationPolicy"]["maximumMarketCapCredits"],
            20_000_000_000_i64
        );
        assert_eq!(
            resolved["valuationPolicy"]["policyHash"]
                .as_str()
                .expect("hash")
                .len(),
            64
        );

        let version_mismatch = invoke(json!({
            "operation": "RESOLVE_VALUATION_POLICY",
            "configurationJson": existing_vector_json(&[
                "PRODUCTIVE",
                "PROCESSING",
                "SERVICES"
            ])
        }));
        assert_eq!(version_mismatch["status"], "INVALID_INPUT");
        assert_eq!(
            version_mismatch["diagnosticCode"],
            "SXB-CAMPAIGN-START-VALUATION-VERSION"
        );

        let hash_mismatch_document = json!({
            "schemaVersion": 1,
            "ticksPerDay": 1,
            "boardLotSize": 100,
            "bootstrapSharesOutstandingUnits": 1_000_000,
            "bootstrapFallbackPriceRaw": 10_000,
            "multiInstrumentEnabled": true,
            "maximumInstrumentCount": 16,
            "companyProjectionPolicy": {
                "policyVersion": "npc-equity-operating-company-v2",
                "eligibleRoles": ["PRODUCTIVE", "PROCESSING", "SERVICES"],
                "eligibleKinds": ["INDUSTRY"],
                "allowPlayerOwned": true,
                "allowNonFunctional": false,
                "allowBuilding": false,
                "allowUpgrading": false,
                "policyHash": "1".repeat(64),
            },
            "valuationPolicyVersion": "npc-equity-market-cap-anchor-v4",
            "minimumMarketCapCredits": 100,
            "maximumMarketCapCredits": 1_000_000,
            "valuationPolicyHash": "3".repeat(64),
            "configurationHash":
                "66a106cde9e0d21de6ace369a3c0a5a92b643aaf9a90301b4057c280142dcae0",
        });
        let hash_mismatch = invoke(json!({
            "operation": "RESOLVE_VALUATION_POLICY",
            "configurationJson": hash_mismatch_document.to_string()
        }));
        assert_eq!(hash_mismatch["status"], "INVALID_INPUT");
        assert_eq!(
            hash_mismatch["diagnosticCode"],
            "SXB-CAMPAIGN-START-VALUATION-HASH"
        );
    }

    #[test]
    fn rejects_malformed_requests_and_unknown_operations() {
        for (request, code) in [
            ("{", "SXB-CAMPAIGN-START-REQUEST"),
            (r#"{"operation":"UNKNOWN"}"#, "SXB-CAMPAIGN-START-REQUEST"),
            (
                r#"{"operation":"FREEZE","settings":[]}"#,
                "SXB-CAMPAIGN-START-REQUEST",
            ),
            (
                r#"{"operation":"DECODE","configurationJson":"{}","extra":true}"#,
                "SXB-CAMPAIGN-START-REQUEST",
            ),
        ] {
            let response = parse(&resolve_json(request));
            assert_eq!(response["status"], "INVALID_INPUT", "{request}");
            assert_eq!(response["diagnosticCode"], code, "{request}");
        }
    }
}
