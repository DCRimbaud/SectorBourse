//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/generation_assembly_shadow.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   执行六域 owner 载荷装配并构建根最后写入计划的仅测试影子入口。
//!
//! 边界与不变量：
//!   必须校验 canonical 六域、root schema、generation 和 root commit；只能返回诊断，不得写物理 map 或选择生产根。
//!
//! 已知风险：
//!   影子结果不能作为真实 Save 成功证据，且响应只保留有界诊断。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00
//! SXB-RUST-FILE-HEADER:END
use serde::{Deserialize, Serialize};
use std::cell::Cell;
use std::collections::BTreeMap;
use sxb_application::{
    ApplicationError, ApplicationErrorCode, GenerationAssemblyRequestV1,
    GenerationAssemblyServiceV1, GenerationOwnerPayloadsV1,
};
use sxb_statestore::{
    decode_root, GenerationDomain, GenerationManifest, RootEnvelope, StateStoreError,
};
use sxb_types::GenerationId;

pub(crate) const MAX_REQUEST_BYTES: usize = 8 * 1024 * 1024;
const MAX_DIAGNOSTIC_CHARS: usize = 512;

#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields)]
struct GenerationAssemblyShadowRequestV1 {
    generation: String,
    save_attempt_id: String,
    parts: GenerationAssemblyShadowPartsV1,
    root_json: String,
    root_schema_version: u32,
    state_schema_version: u32,
    minimum_reader_root_schema_version: u32,
    minimum_reader_state_schema_version: u32,
    root_commit_sequence: u64,
}

#[derive(Debug, Deserialize)]
#[serde(deny_unknown_fields)]
struct GenerationAssemblyShadowPartsV1 {
    market: String,
    accounts: String,
    companies: String,
    corporate: String,
    history: String,
    journal: String,
}

#[derive(Clone, Copy)]
struct RootTechnicalFieldsV1 {
    root_schema_version: u32,
    state_schema_version: u32,
    minimum_reader_root_schema_version: u32,
    minimum_reader_state_schema_version: u32,
    root_commit_sequence: u64,
}

#[derive(Debug, Serialize)]
struct GenerationAssemblyShadowResultV1 {
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    diagnostic: Option<String>,
    application_error_code: Option<&'static str>,
    generation_id: Option<String>,
    save_attempt_id: Option<String>,
    manifest_sha256: Option<String>,
    root_commit_id: Option<String>,
    write_count: usize,
    write_keys: Vec<String>,
}

impl GenerationAssemblyShadowResultV1 {
    fn rejected(failure: ShadowFailure) -> Self {
        Self {
            status: "INVALID_INPUT",
            diagnostic_code: Some(failure.diagnostic_code),
            diagnostic: Some(bounded_diagnostic(failure.diagnostic)),
            application_error_code: failure.application_error_code,
            generation_id: None,
            save_attempt_id: None,
            manifest_sha256: None,
            root_commit_id: None,
            write_count: 0,
            write_keys: Vec::new(),
        }
    }

    fn assembled(
        generation_id: GenerationId,
        manifest: &GenerationManifest,
        root: &RootEnvelope,
        write_keys: Vec<String>,
    ) -> Self {
        Self {
            status: "ASSEMBLED",
            diagnostic_code: None,
            diagnostic: None,
            application_error_code: None,
            generation_id: Some(generation_id.to_string()),
            save_attempt_id: Some(manifest.save_attempt_id().to_owned()),
            manifest_sha256: Some(manifest.manifest_sha256().to_owned()),
            root_commit_id: Some(root.root_commit_id().value().to_owned()),
            write_count: write_keys.len(),
            write_keys,
        }
    }
}

struct ShadowFailure {
    diagnostic_code: &'static str,
    diagnostic: String,
    application_error_code: Option<&'static str>,
}

impl ShadowFailure {
    fn new(diagnostic_code: &'static str, diagnostic: impl Into<String>) -> Self {
        Self {
            diagnostic_code,
            diagnostic: diagnostic.into(),
            application_error_code: None,
        }
    }

    fn application(error: ApplicationError) -> Self {
        Self {
            diagnostic_code: "SXB-ABI-ASSEMBLY",
            diagnostic: error.to_string(),
            application_error_code: Some(application_error_code(error.code())),
        }
    }

    fn root_build(error: ApplicationError) -> Self {
        Self {
            diagnostic_code: "SXB-ABI-ROOT-BUILD",
            diagnostic: error.to_string(),
            application_error_code: Some(application_error_code(error.code())),
        }
    }
}

pub(crate) fn shadow_generation_assembly(source: &str) -> String {
    let result = if source.len() > MAX_REQUEST_BYTES {
        Err(ShadowFailure::new(
            "SXB-ABI-CAPACITY",
            format!(
                "request exceeds {MAX_REQUEST_BYTES} UTF-8 bytes: {}",
                source.len()
            ),
        ))
    } else {
        shadow_generation_assembly_inner(source)
    };
    let output = match result {
        Ok(value) => value,
        Err(failure) => GenerationAssemblyShadowResultV1::rejected(failure),
    };
    match serde_json::to_string(&output) {
        Ok(json) => json,
        Err(_) => {
            "{\"status\":\"INVALID_INPUT\",\"diagnostic_code\":\"SXB-ABI-SERIALIZE\",\"diagnostic\":\"response serialization failed\",\"application_error_code\":null,\"generation_id\":null,\"save_attempt_id\":null,\"manifest_sha256\":null,\"root_commit_id\":null,\"write_count\":0,\"write_keys\":[]}".to_owned()
        }
    }
}

fn shadow_generation_assembly_inner(
    source: &str,
) -> Result<GenerationAssemblyShadowResultV1, ShadowFailure> {
    let request: GenerationAssemblyShadowRequestV1 = serde_json::from_str(source)
        .map_err(|failure| ShadowFailure::new("SXB-ABI-REQUEST", failure.to_string()))?;
    let generation = GenerationId::parse(&request.generation)
        .map_err(|failure| ShadowFailure::new("SXB-ABI-GENERATION", failure.to_string()))?;
    let root_template = decode_root(&request.root_json)
        .map_err(|failure| ShadowFailure::new("SXB-ABI-ROOT", failure.to_string()))?;
    if root_template.root_schema_version() != request.root_schema_version {
        return Err(ShadowFailure::new(
            "SXB-ABI-ROOT",
            "root schema version differs from root_json",
        ));
    }
    if root_template.recovery_ref().is_some() {
        return Err(ShadowFailure::new(
            "SXB-ABI-ROOT-RECOVERY-UNSUPPORTED",
            "ABI-3 generation shadow does not accept recovery references",
        ));
    }
    if root_template.terminal().is_some() {
        return Err(ShadowFailure::new(
            "SXB-ABI-ROOT",
            "generation shadow requires a non-terminal root template",
        ));
    }
    if request.root_commit_sequence == 0 {
        return Err(ShadowFailure::new(
            "SXB-ABI-ROOT",
            "root_commit_sequence must be positive",
        ));
    }

    let root_technical = RootTechnicalFieldsV1 {
        root_schema_version: request.root_schema_version,
        state_schema_version: request.state_schema_version,
        minimum_reader_root_schema_version: request.minimum_reader_root_schema_version,
        minimum_reader_state_schema_version: request.minimum_reader_state_schema_version,
        root_commit_sequence: request.root_commit_sequence,
    };
    let physical_parts = BTreeMap::from([
        (
            GenerationDomain::Market.key(generation),
            request.parts.market,
        ),
        (
            GenerationDomain::Accounts.key(generation),
            request.parts.accounts,
        ),
        (
            GenerationDomain::Companies.key(generation),
            request.parts.companies,
        ),
        (
            GenerationDomain::Corporate.key(generation),
            request.parts.corporate,
        ),
        (
            GenerationDomain::History.key(generation),
            request.parts.history,
        ),
        (
            GenerationDomain::Journal.key(generation),
            request.parts.journal,
        ),
    ]);
    let assembly_request = GenerationAssemblyRequestV1::new(
        generation,
        request.save_attempt_id,
        GenerationOwnerPayloadsV1::new(physical_parts),
    );
    let metadata = root_template.metadata().clone();
    let previous_generation = root_template.previous_generation().cloned();
    let root_builder_attempted = Cell::new(false);
    let assembled = GenerationAssemblyServiceV1::new()
        .assemble_and_plan(assembly_request, |manifest| {
            root_builder_attempted.set(true);
            build_root(
                root_technical,
                metadata.clone(),
                previous_generation.clone(),
                manifest,
            )
        })
        .map_err(|failure| {
            if root_builder_attempted.get() {
                ShadowFailure::root_build(failure)
            } else {
                ShadowFailure::application(failure)
            }
        })?;

    let manifest = assembled.assembly().manifest();
    let root = assembled.root();
    let write_keys = assembled
        .publication_plan()
        .writes()
        .iter()
        .map(|write| write.key().to_owned())
        .collect();
    Ok(GenerationAssemblyShadowResultV1::assembled(
        generation, manifest, root, write_keys,
    ))
}

fn build_root(
    technical: RootTechnicalFieldsV1,
    metadata: sxb_statestore::RootMetadata,
    previous_generation: Option<GenerationManifest>,
    manifest: &GenerationManifest,
) -> Result<RootEnvelope, StateStoreError> {
    RootEnvelope::draft(
        technical.root_schema_version,
        technical.state_schema_version,
        technical.minimum_reader_root_schema_version,
        technical.minimum_reader_state_schema_version,
        technical.root_commit_sequence,
        metadata,
        Some(manifest.clone()),
        previous_generation,
        None,
        None,
    )?
    .bind_root_commit_id()
}

fn bounded_diagnostic(value: String) -> String {
    value.chars().take(MAX_DIAGNOSTIC_CHARS).collect()
}

fn application_error_code(code: ApplicationErrorCode) -> &'static str {
    match code {
        ApplicationErrorCode::Ledger => "LEDGER",
        ApplicationErrorCode::Order => "ORDER",
        ApplicationErrorCode::Position => "POSITION",
        ApplicationErrorCode::Fill => "FILL",
        ApplicationErrorCode::StateStore => "STATE_STORE",
        ApplicationErrorCode::OrderRejected => "ORDER_REJECTED",
        ApplicationErrorCode::AtomicPublication => "ATOMIC_PUBLICATION",
        ApplicationErrorCode::RecoveryRequired => "RECOVERY_REQUIRED",
    }
}

#[cfg(test)]
mod tests {
    use super::shadow_generation_assembly;
    use serde_json::Value;
    use std::collections::BTreeMap;
    use sxb_application::{decode_runtime_fill_market_part, encode_sector_bourse_journal};
    use sxb_corporate::{
        decode_company_lifecycle_snapshot, CompaniesStatePartV1, CorporateStatePartV1,
    };
    use sxb_ledger::decode_snapshot as decode_ledger_snapshot;
    use sxb_orders::{decode_order_snapshot, OrderReservationPolicyV1};
    use sxb_positions::decode_position_snapshot;
    use sxb_settlement::{TerminationEventSnapshotV1, TerminationStoreSnapshotV1};
    use sxb_statestore::{
        encode_accounts_part, encode_domain_placeholder, AccountsPartV1, GenerationDomain,
    };
    use sxb_types::{GenerationId, Money, RateBps};

    const MARKET_JSON: &str =
        include_str!("../../../fixtures/fill/runtime-fill-portfolio-snapshot-v1.json");
    const POSITIONS_JSON: &str = include_str!("../../../fixtures/position/position-v1.json");
    const ORDERS_JSON: &str =
        include_str!("../../../fixtures/order/order-fill-restore-snapshot-v1.json");
    const LEDGER_JSON: &str =
        include_str!("../../../fixtures/ledger/opening-balance-snapshot-v1.json");
    const COMPANIES_JSON: &str =
        include_str!("../../../fixtures/company/company-lifecycle-snapshot-v1.json");
    const JOURNAL_JSON: &str =
        include_str!("../../../fixtures/journal/sector-bourse-journal-empty-wallet-v1.json");
    const ROOT_JSON: &str =
        include_str!("../../../fixtures/statestore/root-envelope-legacy-v1.json");
    const ROOT_WITH_RECOVERY_JSON: &str =
        include_str!("../../../fixtures/statestore/root-envelope-v1.json");
    const LEGACY_ASSEMBLY_FIXTURE: &str =
        include_str!("../../../fixtures/abi/generation-assembly-shadow-legacy-request-v1.json");
    const SHARED_ASSEMBLY_FIXTURE: &str =
        include_str!("../../../fixtures/abi/generation-assembly-shadow-request-v1.json");
    const SHARED_ASSEMBLY_EXPECTED: &str =
        include_str!("../../../fixtures/abi/generation-assembly-shadow-expected-v1.properties");

    fn canonical(source: &str) -> &str {
        source.trim_end_matches(['\r', '\n'])
    }

    fn generation() -> Result<GenerationId, Box<dyn std::error::Error>> {
        Ok(GenerationId::parse("0000000001")?)
    }

    fn complete_parts() -> Result<BTreeMap<String, String>, Box<dyn std::error::Error>> {
        let generation = generation()?;
        let positions = decode_position_snapshot(canonical(POSITIONS_JSON))?;
        let orders = decode_order_snapshot(canonical(ORDERS_JSON))?;
        let ledger = decode_ledger_snapshot(canonical(LEDGER_JSON))?;
        let policy = OrderReservationPolicyV1::new(
            "cash-reservation-v1".to_owned(),
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(0)?,
            Money::zero(),
        )?;
        let accounts = encode_accounts_part(&AccountsPartV1::new(
            "runtime-abi3".to_owned(),
            generation,
            vec![
                "org.sectorbourse.ledger".to_owned(),
                "org.sectorbourse.orders".to_owned(),
                "org.sectorbourse.positions".to_owned(),
            ],
            "a".repeat(64),
            policy,
            positions,
            orders,
            ledger,
        )?)?;
        let companies_snapshot = decode_company_lifecycle_snapshot(canonical(COMPANIES_JSON))?;
        let companies = CompaniesStatePartV1::new(generation, &companies_snapshot)?;
        let corporate = CorporateStatePartV1::new(
            generation,
            &TerminationEventSnapshotV1::empty()?,
            &TerminationStoreSnapshotV1::empty()?,
            &companies_snapshot,
        )?;
        let history = encode_domain_placeholder(GenerationDomain::History)?;
        let market = canonical(MARKET_JSON).to_owned();
        decode_runtime_fill_market_part(&market)?;
        let journal = canonical(JOURNAL_JSON).to_owned();
        let decoded = sxb_application::decode_sector_bourse_journal(&journal)?;
        assert_eq!(encode_sector_bourse_journal(&decoded)?, journal);
        Ok(BTreeMap::from([
            ("market".to_owned(), market),
            ("accounts".to_owned(), accounts),
            ("companies".to_owned(), companies.payload().to_owned()),
            ("corporate".to_owned(), corporate.payload().to_owned()),
            ("history".to_owned(), history),
            ("journal".to_owned(), journal),
        ]))
    }

    fn valid_request_value() -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::json!({
            "generation": "0000000001",
            "save_attempt_id": "save-attempt-abi3",
            "parts": complete_parts()?,
            "root_json": canonical(ROOT_JSON),
            "root_schema_version": 1,
            "state_schema_version": 5,
            "minimum_reader_root_schema_version": 1,
            "minimum_reader_state_schema_version": 1,
            "root_commit_sequence": 15
        }))
    }

    fn shadow(request: &Value) -> Result<Value, Box<dyn std::error::Error>> {
        Ok(serde_json::from_str(&shadow_generation_assembly(
            &serde_json::to_string(request)?,
        ))?)
    }

    #[test]
    fn valid_request_returns_manifest_root_and_root_last_plan(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let generated = valid_request_value()?;
        let request = serde_json::to_string(&generated)?;
        let result: Value = serde_json::from_str(&shadow_generation_assembly(&request))?;
        assert_eq!(result["status"], "ASSEMBLED");
        assert_eq!(result["generation_id"], "0000000001");
        assert_eq!(result["save_attempt_id"], "save-attempt-abi3");
        assert_eq!(result["write_count"], 7);
        let keys = result["write_keys"]
            .as_array()
            .ok_or("write keys are missing")?;
        assert_eq!(
            keys.last().and_then(Value::as_str),
            Some("sector_bourse.root")
        );
        assert!(result["manifest_sha256"]
            .as_str()
            .is_some_and(|value| value.starts_with("sha256:")));
        assert!(result["root_commit_id"]
            .as_str()
            .is_some_and(|value| value.starts_with("sha256:")));
        Ok(())
    }

    #[test]
    fn populated_legacy_wallet_journal_fixture_is_rejected(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let result: Value =
            serde_json::from_str(&shadow_generation_assembly(LEGACY_ASSEMBLY_FIXTURE))?;
        assert_eq!(result["status"], "INVALID_INPUT", "{result}");
        Ok(())
    }

    #[test]
    fn shared_native_probe_fixture_matches_current_assembly_expected_values(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let result =
            serde_json::from_str::<Value>(&shadow_generation_assembly(SHARED_ASSEMBLY_FIXTURE))?;
        let expected = SHARED_ASSEMBLY_EXPECTED
            .lines()
            .filter_map(|line| line.split_once('='))
            .collect::<BTreeMap<_, _>>();
        assert_eq!(result["status"], "ASSEMBLED", "{result}");
        for key in [
            "status",
            "generation_id",
            "save_attempt_id",
            "manifest_sha256",
            "root_commit_id",
            "write_count",
        ] {
            assert_eq!(
                result[key]
                    .as_str()
                    .map(str::to_owned)
                    .or_else(|| { result[key].as_u64().map(|value| value.to_string()) }),
                expected.get(key).map(|value| (*value).to_owned()),
                "shared assembly fixture field mismatch: {key}"
            );
        }
        let keys = result["write_keys"]
            .as_array()
            .ok_or("assembly write_keys are missing")?;
        assert_eq!(
            keys.last().and_then(Value::as_str),
            expected.get("last_write_key").copied()
        );
        Ok(())
    }

    #[test]
    fn invalid_generation_noncanonical_hash_and_missing_domain_fail_closed(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let baseline = valid_request_value()?;

        let mut invalid_generation = baseline.clone();
        invalid_generation["generation"] = Value::String("00000000X".to_owned());
        assert_eq!(
            shadow(&invalid_generation)?["diagnostic_code"],
            "SXB-ABI-GENERATION"
        );

        let mut mismatched_generation = baseline.clone();
        mismatched_generation["generation"] = Value::String("0000000002".to_owned());
        assert_eq!(
            shadow(&mismatched_generation)?["diagnostic_code"],
            "SXB-ABI-ASSEMBLY"
        );

        let mut noncanonical = baseline.clone();
        let market = noncanonical["parts"]["market"]
            .as_str()
            .ok_or("market payload is missing")?;
        noncanonical["parts"]["market"] = Value::String(format!("\n{market}"));
        let noncanonical_result = shadow(&noncanonical)?;
        assert_eq!(noncanonical_result["status"], "INVALID_INPUT");
        assert_eq!(noncanonical_result["write_count"], 0);

        let mut hash_mismatch = baseline.clone();
        let root = hash_mismatch["root_json"]
            .as_str()
            .ok_or("root template is missing")?;
        hash_mismatch["root_json"] = Value::String(root.replacen(
            "\"root_commit_sequence\":14",
            "\"root_commit_sequence\":15",
            1,
        ));
        assert_eq!(shadow(&hash_mismatch)?["diagnostic_code"], "SXB-ABI-ROOT");

        let mut missing_domain = baseline;
        missing_domain["parts"]
            .as_object_mut()
            .ok_or("parts object is missing")?
            .remove("history");
        assert_eq!(
            shadow(&missing_domain)?["diagnostic_code"],
            "SXB-ABI-REQUEST"
        );

        let mut unsupported_recovery = valid_request_value()?;
        unsupported_recovery["root_json"] =
            Value::String(canonical(ROOT_WITH_RECOVERY_JSON).to_owned());
        unsupported_recovery["root_schema_version"] = Value::from(2);
        assert_eq!(
            shadow(&unsupported_recovery)?["diagnostic_code"],
            "SXB-ABI-ROOT-RECOVERY-UNSUPPORTED"
        );

        let mut unknown_domain = valid_request_value()?;
        unknown_domain["parts"]["unknown"] = Value::String("{}".to_owned());
        assert_eq!(
            shadow(&unknown_domain)?["diagnostic_code"],
            "SXB-ABI-REQUEST"
        );
        Ok(())
    }

    #[test]
    fn oversized_request_is_rejected_before_json_parsing() {
        let response = serde_json::from_str::<Value>(&shadow_generation_assembly(
            &"x".repeat(super::MAX_REQUEST_BYTES + 1),
        ))
        .unwrap_or(Value::Null);
        assert_eq!(response["diagnostic_code"], "SXB-ABI-CAPACITY");
    }
}
