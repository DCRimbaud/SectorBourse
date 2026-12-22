//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/root.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   严格解析 `sector_bourse.root` v1/v2 信封、manifest、part 描述符，并重算 manifest 与根提交哈希。
//!
//! 边界与不变量：
//!   只接受当前代码可证明的 root schema 1/2、state schema 5 与精确规范 JSON；未知版本报告 UNSUPPORTED，不跨版本猜字段。
//!
//! 已知风险：
//!   state schema 1-4 的 root 构造已不在当前代码可写范围，因此第一段核心不声称可解析。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use crate::diagnostics::ParserIssue;
use crate::encoding::{
    append_json_string, contains_control, hash_text, is_generation_id, is_prefixed_sha256,
    is_visible_ascii,
};
use crate::json::{parse_object, JsonObject, JsonValue};
use crate::model::{LegacyDomain, LegacyIssueCode};
use std::collections::BTreeMap;

const ROOT_KEYS_V1: &[&str] = &[
    "root_schema_version",
    "state_schema_version",
    "minimum_reader_root_schema_version",
    "minimum_reader_state_schema_version",
    "root_commit_sequence",
    "root_commit_id",
    "producer_mod_version",
    "lineage_id",
    "branch_id",
    "extension_schema",
    "active_generation",
    "previous_generation",
    "recovery_ref",
    "compatibility",
    "risk_policy",
    "economy_sample",
    "diagnostics_summary",
    "written_at_game_day",
    "terminal",
];

const ROOT_KEYS_V2: &[&str] = &[
    "root_schema_version",
    "state_schema_version",
    "minimum_reader_root_schema_version",
    "minimum_reader_state_schema_version",
    "root_commit_sequence",
    "root_commit_id",
    "producer_mod_version",
    "lineage_id",
    "branch_id",
    "opening_basis_id",
    "extension_schema",
    "active_generation",
    "previous_generation",
    "recovery_ref",
    "compatibility",
    "risk_policy",
    "economy_sample",
    "diagnostics_summary",
    "written_at_game_day",
    "terminal",
];

const MANIFEST_KEYS: &[&str] = &[
    "generation_id",
    "save_attempt_id",
    "manifest_sha256",
    "parts",
];
const PART_KEYS: &[&str] = &["key", "sha256_utf8", "java_chars", "utf8_bytes", "required"];
const COMPATIBILITY_KEYS: &[&str] = &[
    "extension_version",
    "decision",
    "host_version",
    "environment_hash",
    "mod_order_hash",
    "settings_hash",
];
const RISK_POLICY_KEYS: &[&str] = &[
    "policy_id",
    "default_max_leverage",
    "experimental_20x_enabled",
];
const ECONOMY_SAMPLE_KEYS: &[&str] = &["sample_id", "game_day", "sha256"];
const DIAGNOSTICS_KEYS: &[&str] = &[
    "extension_version",
    "report_id",
    "report_sha256",
    "game_day",
];
const RECOVERY_KEYS: &[&str] = &["key", "recovery_schema_version", "sha256_utf8"];
const TERMINAL_KEYS: &[&str] = &["state", "uninstall_id", "root_commit_id"];

#[derive(Clone, Debug)]
pub(crate) struct RootParseOutcome {
    pub root: Option<ParsedRoot>,
    pub root_schema_version: Option<u32>,
    pub state_schema_version: Option<u32>,
    pub issues: Vec<ParserIssue>,
}

#[derive(Clone, Debug)]
pub(crate) struct ParsedRoot {
    pub root_schema_version: u32,
    pub state_schema_version: u32,
    pub minimum_reader_root_schema_version: u32,
    pub minimum_reader_state_schema_version: u32,
    pub root_commit_sequence: u64,
    pub root_commit_id: String,
    pub metadata: RootMetadataView,
    pub active_generation: Option<GenerationManifest>,
    pub previous_generation: Option<GenerationManifest>,
    pub recovery_ref: Option<RecoveryRefView>,
    pub terminal: Option<TerminalView>,
}

impl ParsedRoot {
    pub(crate) fn opening_basis_id(&self) -> Option<&str> {
        self.metadata.opening_basis_id.as_deref()
    }
}

#[derive(Clone, Debug)]
pub(crate) struct RootMetadataView {
    pub producer_mod_version: String,
    pub lineage_id: String,
    pub branch_id: String,
    pub opening_basis_id: Option<String>,
    pub extension_schema: BTreeMap<String, u32>,
    pub compatibility: CompatibilityView,
    pub risk_policy: RiskPolicyView,
    pub economy_sample: EconomySampleView,
    pub diagnostics_summary: DiagnosticsView,
    pub written_at_game_day: u64,
}

#[derive(Clone, Debug)]
pub(crate) struct CompatibilityView {
    pub extension_version: u32,
    pub decision: String,
    pub host_version: String,
    pub environment_hash: String,
    pub mod_order_hash: String,
    pub settings_hash: String,
}

#[derive(Clone, Debug)]
pub(crate) struct RiskPolicyView {
    pub policy_id: String,
    pub default_max_leverage: u32,
    pub experimental_20x_enabled: bool,
}

#[derive(Clone, Debug)]
pub(crate) struct EconomySampleView {
    pub sample_id: String,
    pub game_day: u64,
    pub sha256: String,
}

#[derive(Clone, Debug)]
pub(crate) struct DiagnosticsView {
    pub extension_version: u32,
    pub report_id: String,
    pub report_sha256: String,
    pub game_day: u64,
}

#[derive(Clone, Debug)]
pub(crate) struct RecoveryRefView {
    pub key: String,
    pub recovery_schema_version: u32,
    pub sha256_utf8: String,
}

#[derive(Clone, Debug)]
pub(crate) struct TerminalView {
    pub state: String,
    pub uninstall_id: String,
    pub root_commit_id: String,
}

#[derive(Clone, Debug)]
pub(crate) struct GenerationManifest {
    pub generation_id: String,
    pub save_attempt_id: String,
    pub manifest_sha256: String,
    pub parts: BTreeMap<LegacyDomain, PartDescriptor>,
}

#[derive(Clone, Debug)]
pub(crate) struct PartDescriptor {
    pub key: String,
    pub sha256_utf8: String,
    pub java_chars: u64,
    pub utf8_bytes: u64,
    pub required: bool,
}

pub(crate) fn parse_root(source: &str) -> RootParseOutcome {
    let mut issues = Vec::new();
    let root_object = match parse_object(source) {
        Ok(root) => root,
        Err(error) => {
            issues.push(json_issue("$", &error));
            return RootParseOutcome {
                root: None,
                root_schema_version: None,
                state_schema_version: None,
                issues,
            };
        }
    };
    let root_schema_version = optional_u32(&root_object, "root_schema_version", "$").ok();
    let state_schema_version = optional_u32(&root_object, "state_schema_version", "$").ok();

    let Some(root_version) = root_schema_version else {
        issues.push(missing_or_invalid_u32(
            &root_object,
            "root_schema_version",
            "$",
        ));
        return RootParseOutcome {
            root: None,
            root_schema_version: None,
            state_schema_version,
            issues,
        };
    };
    if !(1..=2).contains(&root_version) {
        issues.push(unsupported(
            "$.root_schema_version",
            format!("UNSUPPORTED root schema version {root_version}; current RootEnvelope accepts 1..2."),
            &[
                "src/main/java/org/sectorbourse/contracts/persistence/RootEnvelope.java:ROOT_SCHEMA_VERSION",
                "src/main/java/org/sectorbourse/contracts/persistence/RootEnvelope.java:MINIMUM_READER_ROOT_SCHEMA_VERSION",
            ],
        ));
        return RootParseOutcome {
            root: None,
            root_schema_version: Some(root_version),
            state_schema_version,
            issues,
        };
    }
    let Some(state_version) = state_schema_version else {
        issues.push(missing_or_invalid_u32(
            &root_object,
            "state_schema_version",
            "$",
        ));
        return RootParseOutcome {
            root: None,
            root_schema_version: Some(root_version),
            state_schema_version: None,
            issues,
        };
    };
    if state_version != 5 {
        issues.push(unsupported(
            "$.state_schema_version",
            format!("UNSUPPORTED state schema version {state_version}; current RootEnvelope requires 5."),
            &[
                "src/main/java/org/sectorbourse/contracts/persistence/RootEnvelope.java:STATE_SCHEMA_VERSION",
                "rust/crates/sxb-statestore/src/root.rs:STATE_SCHEMA_VERSION",
            ],
        ));
        return RootParseOutcome {
            root: None,
            root_schema_version: Some(root_version),
            state_schema_version: Some(state_version),
            issues,
        };
    }

    let expected_keys = if root_version >= 2 {
        ROOT_KEYS_V2
    } else {
        ROOT_KEYS_V1
    };
    issues.extend(exact_key_issues(&root_object, expected_keys, "$"));
    if !issues.is_empty() {
        return RootParseOutcome {
            root: None,
            root_schema_version: Some(root_version),
            state_schema_version: Some(state_version),
            issues,
        };
    }

    match parse_root_body(&root_object, root_version, state_version) {
        Ok(root) => {
            // 与重建阶段共用精确规范解码器，避免首段接受仅排版不同的根后签发无用令牌。
            if root.root_commit_id != root_commit_id(&root) {
                issues.push(ParserIssue::rejection(
                    LegacyIssueCode::RootHashMismatch,
                    "$.root_commit_id",
                    "root_commit_id 与规范根载荷重算结果不一致。",
                ));
                RootParseOutcome {
                    root: None,
                    root_schema_version: Some(root_version),
                    state_schema_version: Some(state_version),
                    issues,
                }
            } else if sxb_statestore::decode_root(source).is_err() {
                issues.push(ParserIssue::rejection(
                    LegacyIssueCode::SchemaInvalid,
                    "$",
                    "根信封不是精确规范 JSON，首段预览不得签发确认资格。",
                ));
                RootParseOutcome {
                    root: None,
                    root_schema_version: Some(root_version),
                    state_schema_version: Some(state_version),
                    issues,
                }
            } else {
                RootParseOutcome {
                    root: Some(root),
                    root_schema_version: Some(root_version),
                    state_schema_version: Some(state_version),
                    issues,
                }
            }
        }
        Err(issue) => {
            issues.push(issue);
            RootParseOutcome {
                root: None,
                root_schema_version: Some(root_version),
                state_schema_version: Some(state_version),
                issues,
            }
        }
    }
}

fn parse_root_body(
    root: &JsonObject,
    root_schema_version: u32,
    state_schema_version: u32,
) -> Result<ParsedRoot, ParserIssue> {
    let minimum_reader_root_schema_version =
        required_u32(root, "minimum_reader_root_schema_version", "$")?;
    let minimum_reader_state_schema_version =
        required_u32(root, "minimum_reader_state_schema_version", "$")?;
    if minimum_reader_root_schema_version == 0
        || minimum_reader_root_schema_version > root_schema_version
        || minimum_reader_state_schema_version == 0
        || minimum_reader_state_schema_version > state_schema_version
    {
        return Err(schema_invalid(
            "$.minimum_reader_root_schema_version",
            "minimum reader 版本必须在 1 到当前 schema 版本之间。",
        ));
    }
    let root_commit_sequence = required_u64(root, "root_commit_sequence", "$")?;
    let root_commit_id = required_prefixed_sha256(root, "root_commit_id", "$")?;

    let producer_mod_version = required_identifier(root, "producer_mod_version", "$")?;
    let lineage_id = required_identifier(root, "lineage_id", "$")?;
    let branch_id = required_identifier(root, "branch_id", "$")?;
    let opening_basis_id = if root_schema_version >= 2 {
        Some(required_identifier(root, "opening_basis_id", "$")?)
    } else {
        None
    };
    let extension_schema = parse_extension_schema(root)?;
    let compatibility = parse_compatibility(required_object_value(root, "compatibility", "$")?)?;
    let risk_policy = parse_risk_policy(required_object_value(root, "risk_policy", "$")?)?;
    let economy_sample = parse_economy_sample(required_object_value(root, "economy_sample", "$")?)?;
    let diagnostics_summary =
        parse_diagnostics(required_object_value(root, "diagnostics_summary", "$")?)?;
    let written_at_game_day = required_u64(root, "written_at_game_day", "$")?;

    let active_generation =
        parse_optional_manifest(root.get("active_generation"), "active_generation")?;
    let previous_generation =
        parse_optional_manifest(root.get("previous_generation"), "previous_generation")?;
    let recovery_ref = parse_optional_recovery(root.get("recovery_ref"))?;
    let terminal = parse_optional_terminal(root.get("terminal"))?;

    if let (Some(active), Some(previous)) = (&active_generation, &previous_generation) {
        if active.generation_id <= previous.generation_id {
            return Err(ParserIssue::conflict(
                LegacyIssueCode::ManifestConflict,
                "$.previous_generation",
                "previous_generation 必须严格早于 active_generation。",
            ));
        }
    }
    if terminal.is_some() && (active_generation.is_some() || previous_generation.is_some()) {
        return Err(ParserIssue::conflict(
            LegacyIssueCode::ManifestConflict,
            "$.terminal",
            "终态根不得同时保留 active_generation 或 previous_generation。",
        ));
    }
    if terminal.is_none() && active_generation.is_none() {
        return Err(ParserIssue::missing(
            LegacyIssueCode::MissingDomain,
            "$.active_generation",
            "非终态根缺少 active_generation。",
        ));
    }

    Ok(ParsedRoot {
        root_schema_version,
        state_schema_version,
        minimum_reader_root_schema_version,
        minimum_reader_state_schema_version,
        root_commit_sequence,
        root_commit_id,
        metadata: RootMetadataView {
            producer_mod_version,
            lineage_id,
            branch_id,
            opening_basis_id,
            extension_schema,
            compatibility,
            risk_policy,
            economy_sample,
            diagnostics_summary,
            written_at_game_day,
        },
        active_generation,
        previous_generation,
        recovery_ref,
        terminal,
    })
}

fn parse_optional_manifest(
    value: Option<&JsonValue>,
    label: &str,
) -> Result<Option<GenerationManifest>, ParserIssue> {
    match value {
        Some(JsonValue::Null) | None => Ok(None),
        Some(JsonValue::Object(object)) => parse_manifest(object, &format!("$.{label}")).map(Some),
        Some(_) => Err(schema_invalid(
            &format!("$.{label}"),
            format!("{label} 必须是对象或 null。"),
        )),
    }
}

fn parse_manifest(object: &JsonObject, path: &str) -> Result<GenerationManifest, ParserIssue> {
    let key_issues = exact_key_issues(object, MANIFEST_KEYS, path);
    if let Some(issue) = key_issues.into_iter().next() {
        return Err(issue);
    }
    let generation_id = required_string(object, "generation_id", path)?;
    if !is_generation_id(&generation_id) {
        return Err(schema_invalid(
            &format!("{path}.generation_id"),
            "generation_id 必须是恰好 10 位 ASCII 数字。",
        ));
    }
    let save_attempt_id = required_identifier(object, "save_attempt_id", path)?;
    let manifest_sha256 = required_prefixed_sha256(object, "manifest_sha256", path)?;
    let parts_value = required_object_value(object, "parts", path)?;
    let mut parts = BTreeMap::new();
    for (domain_text, descriptor_value) in parts_value.iter() {
        let Some(domain) = LegacyDomain::from_suffix(domain_text) else {
            return Err(ParserIssue::rejection(
                LegacyIssueCode::UnknownDomain,
                format!("{path}.parts[\"{domain_text}\"]"),
                format!("manifest 包含未知 generation 域 {domain_text}。"),
            ));
        };
        let descriptor_object = descriptor_value.as_object().ok_or_else(|| {
            schema_invalid(
                &format!("{path}.parts.{domain_text}"),
                "manifest part descriptor 必须是对象。",
            )
        })?;
        let descriptor = parse_part_descriptor(
            descriptor_object,
            domain,
            &generation_id,
            &format!("{path}.parts.{domain_text}"),
        )?;
        parts.insert(domain, descriptor);
    }
    for domain in LegacyDomain::MANIFEST_ORDER {
        if domain.manifest_required() && !parts.contains_key(&domain) {
            return Err(ParserIssue::missing(
                LegacyIssueCode::MissingManifestPart,
                format!("{path}.parts.{}", domain.key_suffix()),
                format!("manifest 缺少必需域 {}。", domain.key_suffix()),
            ));
        }
    }
    let manifest = GenerationManifest {
        generation_id,
        save_attempt_id,
        manifest_sha256,
        parts,
    };
    if manifest.manifest_sha256 != hash_manifest_parts(&manifest.parts) {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::ManifestHashMismatch,
            format!("{path}.manifest_sha256"),
            "manifest_sha256 与规范 parts 重算结果不一致。",
        ));
    }
    Ok(manifest)
}

fn parse_part_descriptor(
    object: &JsonObject,
    domain: LegacyDomain,
    generation_id: &str,
    path: &str,
) -> Result<PartDescriptor, ParserIssue> {
    let key_issues = exact_key_issues(object, PART_KEYS, path);
    if let Some(issue) = key_issues.into_iter().next() {
        return Err(issue);
    }
    let key = required_string(object, "key", path)?;
    let expected_key = domain.key(generation_id);
    if key != expected_key {
        return Err(ParserIssue::conflict(
            LegacyIssueCode::GenerationMismatch,
            format!("{path}.key"),
            format!("part key 应为 {expected_key}。"),
        ));
    }
    let sha256_utf8 = required_prefixed_sha256(object, "sha256_utf8", path)?;
    let java_chars = required_u64(object, "java_chars", path)?;
    let utf8_bytes = required_u64(object, "utf8_bytes", path)?;
    let required = required_bool(object, "required", path)?;
    if required != domain.manifest_required() {
        return Err(ParserIssue::conflict(
            LegacyIssueCode::ManifestConflict,
            format!("{path}.required"),
            format!(
                "{} 的 required 标志必须为 {}。",
                domain.key_suffix(),
                domain.manifest_required()
            ),
        ));
    }
    Ok(PartDescriptor {
        key,
        sha256_utf8,
        java_chars,
        utf8_bytes,
        required,
    })
}

fn parse_extension_schema(root: &JsonObject) -> Result<BTreeMap<String, u32>, ParserIssue> {
    let object = required_object_value(root, "extension_schema", "$")?;
    let expected = ["compatibility", "diagnostics", "economy_sample"];
    let key_issues = exact_key_issues(object, &expected, "$.extension_schema");
    if let Some(issue) = key_issues.into_iter().next() {
        return Err(issue);
    }
    let mut result = BTreeMap::new();
    for (key, value) in object.iter() {
        if contains_control(key) || !is_visible_ascii(key) {
            return Err(identifier_issue(
                &format!("$.extension_schema[\"{key}\"]"),
                key,
            ));
        }
        let version = value.as_i64().ok_or_else(|| {
            schema_invalid(
                &format!("$.extension_schema.{key}"),
                "extension schema version 必须是整数。",
            )
        })?;
        let version = u32::try_from(version).map_err(|_| {
            schema_invalid(
                &format!("$.extension_schema.{key}"),
                "extension schema version 必须为正整数。",
            )
        })?;
        if version == 0 {
            return Err(schema_invalid(
                &format!("$.extension_schema.{key}"),
                "extension schema version 必须为正整数。",
            ));
        }
        result.insert(key.to_owned(), version);
    }
    Ok(result)
}

fn parse_compatibility(object: &JsonObject) -> Result<CompatibilityView, ParserIssue> {
    let key_issues = exact_key_issues(object, COMPATIBILITY_KEYS, "$.compatibility");
    if let Some(issue) = key_issues.into_iter().next() {
        return Err(issue);
    }
    let extension_version = required_u32(object, "extension_version", "$.compatibility")?;
    if extension_version == 0 {
        return Err(schema_invalid(
            "$.compatibility.extension_version",
            "extension_version 必须为正整数。",
        ));
    }
    Ok(CompatibilityView {
        extension_version,
        decision: required_identifier_nested(object, "decision", "$.compatibility")?,
        host_version: required_identifier_nested(object, "host_version", "$.compatibility")?,
        environment_hash: required_prefixed_sha256_nested(
            object,
            "environment_hash",
            "$.compatibility",
        )?,
        mod_order_hash: required_prefixed_sha256_nested(
            object,
            "mod_order_hash",
            "$.compatibility",
        )?,
        settings_hash: required_prefixed_sha256_nested(object, "settings_hash", "$.compatibility")?,
    })
}

fn parse_risk_policy(object: &JsonObject) -> Result<RiskPolicyView, ParserIssue> {
    let key_issues = exact_key_issues(object, RISK_POLICY_KEYS, "$.risk_policy");
    if let Some(issue) = key_issues.into_iter().next() {
        return Err(issue);
    }
    let leverage = required_u32(object, "default_max_leverage", "$.risk_policy")?;
    if !(1..=20).contains(&leverage) {
        return Err(schema_invalid(
            "$.risk_policy.default_max_leverage",
            "default_max_leverage 必须在 1..20。",
        ));
    }
    Ok(RiskPolicyView {
        policy_id: required_identifier_nested(object, "policy_id", "$.risk_policy")?,
        default_max_leverage: leverage,
        experimental_20x_enabled: required_bool(
            object,
            "experimental_20x_enabled",
            "$.risk_policy",
        )?,
    })
}

fn parse_economy_sample(object: &JsonObject) -> Result<EconomySampleView, ParserIssue> {
    let key_issues = exact_key_issues(object, ECONOMY_SAMPLE_KEYS, "$.economy_sample");
    if let Some(issue) = key_issues.into_iter().next() {
        return Err(issue);
    }
    Ok(EconomySampleView {
        sample_id: required_identifier_nested(object, "sample_id", "$.economy_sample")?,
        game_day: required_u64(object, "game_day", "$.economy_sample")?,
        sha256: required_prefixed_sha256_nested(object, "sha256", "$.economy_sample")?,
    })
}

fn parse_diagnostics(object: &JsonObject) -> Result<DiagnosticsView, ParserIssue> {
    let key_issues = exact_key_issues(object, DIAGNOSTICS_KEYS, "$.diagnostics_summary");
    if let Some(issue) = key_issues.into_iter().next() {
        return Err(issue);
    }
    let extension_version = required_u32(object, "extension_version", "$.diagnostics_summary")?;
    if extension_version == 0 {
        return Err(schema_invalid(
            "$.diagnostics_summary.extension_version",
            "extension_version 必须为正整数。",
        ));
    }
    Ok(DiagnosticsView {
        extension_version,
        report_id: required_identifier_nested(object, "report_id", "$.diagnostics_summary")?,
        report_sha256: required_prefixed_sha256_nested(
            object,
            "report_sha256",
            "$.diagnostics_summary",
        )?,
        game_day: required_u64(object, "game_day", "$.diagnostics_summary")?,
    })
}

fn parse_optional_recovery(
    value: Option<&JsonValue>,
) -> Result<Option<RecoveryRefView>, ParserIssue> {
    match value {
        Some(JsonValue::Null) | None => Ok(None),
        Some(JsonValue::Object(object)) => {
            let key_issues = exact_key_issues(object, RECOVERY_KEYS, "$.recovery_ref");
            if let Some(issue) = key_issues.into_iter().next() {
                return Err(issue);
            }
            let key = required_identifier_nested(object, "key", "$.recovery_ref")?;
            if key != "sector_bourse.recovery" {
                return Err(ParserIssue::conflict(
                    LegacyIssueCode::SchemaInvalid,
                    "$.recovery_ref.key",
                    "recovery_ref.key 必须是 sector_bourse.recovery。",
                ));
            }
            let recovery_schema_version =
                required_u32(object, "recovery_schema_version", "$.recovery_ref")?;
            if recovery_schema_version != 1 {
                return Err(unsupported(
                    "$.recovery_ref.recovery_schema_version",
                    format!(
                        "UNSUPPORTED recovery schema version {recovery_schema_version}; current codec requires 1."
                    ),
                    &[
                        "src/main/java/org/sectorbourse/contracts/persistence/RecoveryRef.java:recoverySchemaVersion",
                    ],
                ));
            }
            Ok(Some(RecoveryRefView {
                key,
                recovery_schema_version,
                sha256_utf8: required_prefixed_sha256_nested(
                    object,
                    "sha256_utf8",
                    "$.recovery_ref",
                )?,
            }))
        }
        Some(_) => Err(schema_invalid(
            "$.recovery_ref",
            "recovery_ref 必须是对象或 null。",
        )),
    }
}

fn parse_optional_terminal(value: Option<&JsonValue>) -> Result<Option<TerminalView>, ParserIssue> {
    match value {
        Some(JsonValue::Null) | None => Ok(None),
        Some(JsonValue::Object(object)) => {
            let key_issues = exact_key_issues(object, TERMINAL_KEYS, "$.terminal");
            if let Some(issue) = key_issues.into_iter().next() {
                return Err(issue);
            }
            let state = required_string(object, "state", "$.terminal")?;
            if state != "DECOMMISSIONED" {
                return Err(unsupported(
                    "$.terminal.state",
                    format!("UNSUPPORTED terminal state {state}."),
                    &[
                        "src/main/java/org/sectorbourse/contracts/persistence/TerminalState.java:State.DECOMMISSIONED",
                    ],
                ));
            }
            Ok(Some(TerminalView {
                state,
                uninstall_id: required_identifier_nested(object, "uninstall_id", "$.terminal")?,
                root_commit_id: required_prefixed_sha256_nested(
                    object,
                    "root_commit_id",
                    "$.terminal",
                )?,
            }))
        }
        Some(_) => Err(schema_invalid("$.terminal", "terminal 必须是对象或 null。")),
    }
}

pub(crate) fn hash_manifest_parts(parts: &BTreeMap<LegacyDomain, PartDescriptor>) -> String {
    hash_text(&encode_manifest_parts(parts))
}

fn encode_manifest_parts(parts: &BTreeMap<LegacyDomain, PartDescriptor>) -> String {
    let mut json = String::from("{");
    let mut first = true;
    for domain in LegacyDomain::MANIFEST_ORDER {
        let Some(part) = parts.get(&domain) else {
            continue;
        };
        if !first {
            json.push(',');
        }
        append_json_string(&mut json, domain.key_suffix());
        json.push_str(":{\"key\":");
        append_json_string(&mut json, &part.key);
        json.push_str(",\"sha256_utf8\":");
        append_json_string(&mut json, &part.sha256_utf8);
        json.push_str(",\"java_chars\":");
        json.push_str(&part.java_chars.to_string());
        json.push_str(",\"utf8_bytes\":");
        json.push_str(&part.utf8_bytes.to_string());
        json.push_str(",\"required\":");
        json.push_str(if part.required { "true" } else { "false" });
        json.push('}');
        first = false;
    }
    json.push('}');
    json
}

fn encode_manifest(manifest: &GenerationManifest) -> String {
    let mut json = String::from("{\"generation_id\":");
    append_json_string(&mut json, &manifest.generation_id);
    json.push_str(",\"save_attempt_id\":");
    append_json_string(&mut json, &manifest.save_attempt_id);
    json.push_str(",\"manifest_sha256\":");
    append_json_string(&mut json, &manifest.manifest_sha256);
    json.push_str(",\"parts\":");
    json.push_str(&encode_manifest_parts(&manifest.parts));
    json.push('}');
    json
}

fn root_commit_id(root: &ParsedRoot) -> String {
    let mut json = String::from("{");
    append_named_u32(
        &mut json,
        "root_schema_version",
        root.root_schema_version,
        true,
    );
    append_named_u32(
        &mut json,
        "state_schema_version",
        root.state_schema_version,
        false,
    );
    append_named_u32(
        &mut json,
        "minimum_reader_root_schema_version",
        root.minimum_reader_root_schema_version,
        false,
    );
    append_named_u32(
        &mut json,
        "minimum_reader_state_schema_version",
        root.minimum_reader_state_schema_version,
        false,
    );
    append_named_u64(
        &mut json,
        "root_commit_sequence",
        root.root_commit_sequence,
        false,
    );
    append_named_string(
        &mut json,
        "producer_mod_version",
        &root.metadata.producer_mod_version,
        false,
    );
    append_named_string(&mut json, "lineage_id", &root.metadata.lineage_id, false);
    append_named_string(&mut json, "branch_id", &root.metadata.branch_id, false);
    if root.root_schema_version >= 2 {
        if let Some(opening_basis_id) = &root.metadata.opening_basis_id {
            append_named_string(&mut json, "opening_basis_id", opening_basis_id, false);
        }
    }
    append_named_key(&mut json, "extension_schema", false);
    json.push('{');
    let mut first = true;
    for (key, version) in &root.metadata.extension_schema {
        if !first {
            json.push(',');
        }
        append_json_string(&mut json, key);
        json.push(':');
        json.push_str(&version.to_string());
        first = false;
    }
    json.push('}');
    append_named_key(&mut json, "active_generation", false);
    append_optional_manifest(&mut json, root.active_generation.as_ref());
    append_named_key(&mut json, "previous_generation", false);
    append_optional_manifest(&mut json, root.previous_generation.as_ref());
    append_named_key(&mut json, "recovery_ref", false);
    append_optional_recovery(&mut json, root.recovery_ref.as_ref());
    append_named_key(&mut json, "compatibility", false);
    json.push_str("{\"extension_version\":");
    json.push_str(&root.metadata.compatibility.extension_version.to_string());
    json.push_str(",\"decision\":");
    append_json_string(&mut json, &root.metadata.compatibility.decision);
    json.push_str(",\"host_version\":");
    append_json_string(&mut json, &root.metadata.compatibility.host_version);
    json.push_str(",\"environment_hash\":");
    append_json_string(&mut json, &root.metadata.compatibility.environment_hash);
    json.push_str(",\"mod_order_hash\":");
    append_json_string(&mut json, &root.metadata.compatibility.mod_order_hash);
    json.push_str(",\"settings_hash\":");
    append_json_string(&mut json, &root.metadata.compatibility.settings_hash);
    json.push('}');
    append_named_key(&mut json, "risk_policy", false);
    json.push_str("{\"policy_id\":");
    append_json_string(&mut json, &root.metadata.risk_policy.policy_id);
    json.push_str(",\"default_max_leverage\":");
    json.push_str(&root.metadata.risk_policy.default_max_leverage.to_string());
    json.push_str(",\"experimental_20x_enabled\":");
    json.push_str(if root.metadata.risk_policy.experimental_20x_enabled {
        "true"
    } else {
        "false"
    });
    json.push('}');
    append_named_key(&mut json, "economy_sample", false);
    json.push_str("{\"sample_id\":");
    append_json_string(&mut json, &root.metadata.economy_sample.sample_id);
    json.push_str(",\"game_day\":");
    json.push_str(&root.metadata.economy_sample.game_day.to_string());
    json.push_str(",\"sha256\":");
    append_json_string(&mut json, &root.metadata.economy_sample.sha256);
    json.push('}');
    append_named_key(&mut json, "diagnostics_summary", false);
    json.push_str("{\"extension_version\":");
    json.push_str(
        &root
            .metadata
            .diagnostics_summary
            .extension_version
            .to_string(),
    );
    json.push_str(",\"report_id\":");
    append_json_string(&mut json, &root.metadata.diagnostics_summary.report_id);
    json.push_str(",\"report_sha256\":");
    append_json_string(&mut json, &root.metadata.diagnostics_summary.report_sha256);
    json.push_str(",\"game_day\":");
    json.push_str(&root.metadata.diagnostics_summary.game_day.to_string());
    json.push('}');
    append_named_u64(
        &mut json,
        "written_at_game_day",
        root.metadata.written_at_game_day,
        false,
    );
    append_named_key(&mut json, "terminal", false);
    if let Some(terminal) = &root.terminal {
        json.push_str("{\"state\":");
        append_json_string(&mut json, &terminal.state);
        json.push_str(",\"uninstall_id\":");
        append_json_string(&mut json, &terminal.uninstall_id);
        json.push_str(",\"root_commit_id\":");
        append_json_string(&mut json, &terminal.root_commit_id);
        json.push('}');
    } else {
        json.push_str("null");
    }
    json.push('}');
    hash_text(&json)
}

fn append_optional_manifest(target: &mut String, manifest: Option<&GenerationManifest>) {
    match manifest {
        Some(value) => target.push_str(&encode_manifest(value)),
        None => target.push_str("null"),
    }
}

fn append_optional_recovery(target: &mut String, recovery: Option<&RecoveryRefView>) {
    let Some(value) = recovery else {
        target.push_str("null");
        return;
    };
    target.push_str("{\"key\":");
    append_json_string(target, &value.key);
    target.push_str(",\"recovery_schema_version\":");
    target.push_str(&value.recovery_schema_version.to_string());
    target.push_str(",\"sha256_utf8\":");
    append_json_string(target, &value.sha256_utf8);
    target.push('}');
}

fn append_named_key(target: &mut String, key: &str, first: bool) {
    if !first {
        target.push(',');
    }
    append_json_string(target, key);
    target.push(':');
}

fn append_named_string(target: &mut String, key: &str, value: &str, first: bool) {
    append_named_key(target, key, first);
    append_json_string(target, value);
}

fn append_named_u32(target: &mut String, key: &str, value: u32, first: bool) {
    append_named_key(target, key, first);
    target.push_str(&value.to_string());
}

fn append_named_u64(target: &mut String, key: &str, value: u64, first: bool) {
    append_named_key(target, key, first);
    target.push_str(&value.to_string());
}

fn json_issue(path: &str, error: &crate::json::StrictJsonError) -> ParserIssue {
    let code = if error.is_duplicate_key() {
        LegacyIssueCode::JsonDuplicateKey
    } else if error.is_truncated() {
        LegacyIssueCode::TruncatedJson
    } else {
        LegacyIssueCode::JsonSyntaxInvalid
    };
    ParserIssue::rejection(
        code,
        path,
        format!("严格 JSON 解析失败：{}", error.message()),
    )
}

fn exact_key_issues(object: &JsonObject, expected: &[&str], path: &str) -> Vec<ParserIssue> {
    let mut issues = Vec::new();
    for key in expected {
        if !object.contains_key(key) {
            issues.push(ParserIssue::missing(
                LegacyIssueCode::MissingField,
                format!("{path}.{key}"),
                format!("缺少必需字段 {key}。"),
            ));
        }
    }
    for (key, _) in object.iter() {
        if !expected.contains(&key) {
            issues.push(ParserIssue::rejection(
                LegacyIssueCode::SchemaInvalid,
                format!("{path}.{key}"),
                format!("固定 schema 不接受未知字段 {key}。"),
            ));
        }
    }
    issues
}

fn optional_u32(object: &JsonObject, key: &str, _path: &str) -> Result<u32, ParserIssue> {
    let Some(value) = object.get(key) else {
        return Err(ParserIssue::missing(
            LegacyIssueCode::MissingField,
            format!("$.{key}"),
            format!("缺少必需字段 {key}。"),
        ));
    };
    let integer = value
        .as_i64()
        .ok_or_else(|| schema_invalid(&format!("$.{key}"), format!("{key} 必须是精确整数。")))?;
    u32::try_from(integer)
        .map_err(|_| schema_invalid(&format!("$.{key}"), format!("{key} 超出 u32 范围。")))
}

fn missing_or_invalid_u32(object: &JsonObject, key: &str, path: &str) -> ParserIssue {
    if !object.contains_key(key) {
        ParserIssue::missing(
            LegacyIssueCode::MissingField,
            format!("{path}.{key}"),
            format!("缺少必需字段 {key}。"),
        )
    } else {
        schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是精确整数。"))
    }
}

fn required_u32(object: &JsonObject, key: &str, path: &str) -> Result<u32, ParserIssue> {
    let value = required_value(object, key, path)?;
    let integer = value.as_i64().ok_or_else(|| {
        schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是精确整数。"))
    })?;
    u32::try_from(integer)
        .map_err(|_| schema_invalid(&format!("{path}.{key}"), format!("{key} 超出 u32 范围。")))
}

fn required_u64(object: &JsonObject, key: &str, path: &str) -> Result<u64, ParserIssue> {
    let value = required_value(object, key, path)?;
    let integer = value.as_i64().ok_or_else(|| {
        schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是非负整数。"))
    })?;
    u64::try_from(integer)
        .map_err(|_| schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是非负整数。")))
}

fn required_bool(object: &JsonObject, key: &str, path: &str) -> Result<bool, ParserIssue> {
    required_value(object, key, path)?
        .as_bool()
        .ok_or_else(|| schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是布尔值。")))
}

fn required_string(object: &JsonObject, key: &str, path: &str) -> Result<String, ParserIssue> {
    required_value(object, key, path)?
        .as_str()
        .map(str::to_owned)
        .ok_or_else(|| schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是字符串。")))
}

fn required_identifier(object: &JsonObject, key: &str, path: &str) -> Result<String, ParserIssue> {
    required_identifier_nested(object, key, path)
}

fn required_identifier_nested(
    object: &JsonObject,
    key: &str,
    path: &str,
) -> Result<String, ParserIssue> {
    let value = required_string(object, key, path)?;
    let value_path = format!("{path}.{key}");
    if contains_control(&value) {
        return Err(ParserIssue::rejection(
            LegacyIssueCode::ControlCharacter,
            value_path,
            format!("{key} 包含控制字符。"),
        ));
    }
    if value.is_empty() || !is_visible_ascii(&value) {
        return Err(schema_invalid(
            &value_path,
            format!("{key} 必须是非空可见 ASCII 且不含空格。"),
        ));
    }
    Ok(value)
}

fn required_prefixed_sha256(
    object: &JsonObject,
    key: &str,
    path: &str,
) -> Result<String, ParserIssue> {
    required_prefixed_sha256_nested(object, key, path)
}

fn required_prefixed_sha256_nested(
    object: &JsonObject,
    key: &str,
    path: &str,
) -> Result<String, ParserIssue> {
    let value = required_string(object, key, path)?;
    if !is_prefixed_sha256(&value) {
        return Err(schema_invalid(
            &format!("{path}.{key}"),
            format!("{key} 必须是 sha256: 加 64 位小写十六进制。"),
        ));
    }
    Ok(value)
}

fn required_object_value<'a>(
    object: &'a JsonObject,
    key: &str,
    path: &str,
) -> Result<&'a JsonObject, ParserIssue> {
    required_value(object, key, path)?
        .as_object()
        .ok_or_else(|| schema_invalid(&format!("{path}.{key}"), format!("{key} 必须是对象。")))
}

fn required_value<'a>(
    object: &'a JsonObject,
    key: &str,
    path: &str,
) -> Result<&'a JsonValue, ParserIssue> {
    object.get(key).ok_or_else(|| {
        ParserIssue::missing(
            LegacyIssueCode::MissingField,
            format!("{path}.{key}"),
            format!("缺少必需字段 {key}。"),
        )
    })
}

fn schema_invalid(path: &str, message: impl Into<String>) -> ParserIssue {
    ParserIssue::rejection(LegacyIssueCode::SchemaInvalid, path, message)
}

fn unsupported(path: &str, message: impl Into<String>, evidence: &[&str]) -> ParserIssue {
    ParserIssue::rejection(LegacyIssueCode::Unsupported, path, message)
        .with_code_evidence(evidence.iter().copied())
}

fn identifier_issue(path: &str, value: &str) -> ParserIssue {
    if contains_control(value) {
        ParserIssue::rejection(
            LegacyIssueCode::ControlCharacter,
            path,
            "标识包含控制字符。",
        )
    } else {
        schema_invalid(path, "标识必须是可见 ASCII。")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const ROOT: &str = include_str!("../../../fixtures/statestore/root-envelope-v1.json");
    const LEGACY_ROOT: &str =
        include_str!("../../../fixtures/statestore/root-envelope-legacy-v1.json");

    #[test]
    fn validates_current_and_schema_one_roots() -> Result<(), Box<dyn std::error::Error>> {
        let current = parse_root(ROOT.trim_end_matches(['\r', '\n']));
        assert!(current.issues.is_empty(), "{:?}", current.issues);
        let parsed = current.root.ok_or("missing current root")?;
        assert_eq!(parsed.root_schema_version, 2);
        assert_eq!(
            parsed
                .active_generation
                .as_ref()
                .ok_or("missing active")?
                .generation_id,
            "0000000007"
        );

        let legacy = parse_root(LEGACY_ROOT.trim_end_matches(['\r', '\n']));
        assert!(legacy.issues.is_empty(), "{:?}", legacy.issues);
        assert_eq!(
            legacy
                .root
                .ok_or("missing legacy root")?
                .root_schema_version,
            1
        );
        Ok(())
    }

    #[test]
    fn rejects_root_commit_tampering() {
        let tampered = ROOT.replace(
            "6d14eb37fdbdeb215ba1f67c16a2639576dd8d4f3925fa0e942ba9467e6256b2",
            "0000000000000000000000000000000000000000000000000000000000000000",
        );
        let result = parse_root(&tampered);
        assert!(result.root.is_none());
        assert!(result
            .issues
            .iter()
            .any(|issue| issue.finding.code() == LegacyIssueCode::RootHashMismatch));
    }

    #[test]
    fn rejects_noncanonical_root_formatting() {
        let spaced = ROOT.replacen(
            "\"root_schema_version\":2,",
            "\"root_schema_version\": 2,",
            1,
        );
        assert_ne!(spaced, ROOT);
        let result = parse_root(spaced.trim_end_matches(['\r', '\n']));
        assert!(result.root.is_none());
        assert!(result
            .issues
            .iter()
            .any(|issue| issue.finding.code() == LegacyIssueCode::SchemaInvalid));
    }
}
