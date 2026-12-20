//! `sector_bourse.root` 的规范 envelope、提交身份、活动/前一清单和终止墓碑。
//!
//! 根绑定 metadata seals、活动与可选上一代清单、恢复引用和根提交哈希，并使用严格规范
//! JSON 字段顺序。解码要求 schema、清单身份、恢复引用和根提交哈希全部可重新推导。
//!
//! 本模块只提供值、校验和规范编码，不写物理存档键，也不执行保存尝试恢复。旧根迁移、活动根
//! 选择和物理发布必须由 loader/publisher 适配器完成。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use super::manifest::{
    append_json_string, decode_manifest, encode_manifest, hash_text, require_identifier,
    require_sha256, GenerationManifest, ZERO_SHA256,
};
use super::{error, StateStoreError, StateStoreErrorCode};
use serde::Deserialize;
use serde_json::value::RawValue;
use std::collections::BTreeMap;

/// 当前规范根 schema 版本。
pub const ROOT_SCHEMA_VERSION: u32 = 2;
/// 当前业务-状态 schema 版本。
pub const STATE_SCHEMA_VERSION: u32 = 5;

const RECOVERY_KEY: &str = "sector_bourse.recovery";

/// Prefixed SHA-256 身份的一个规范根载荷。
#[derive(Clone, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub struct RootCommitId(String);

impl RootCommitId {
    /// 解析一个规范 prefixed SHA-256 身份。
    pub fn parse(value: String) -> Result<Self, StateStoreError> {
        require_sha256(value, "rootCommitId").map(Self)
    }

    /// 返回 prefixed 规范身份。
    #[must_use]
    pub fn value(&self) -> &str {
        &self.0
    }

    /// 返回 64 hexadecimal digits 不包含 prefix。
    #[must_use]
    pub fn hex(&self) -> &str {
        self.0.strip_prefix("sha256:").unwrap_or(self.0.as_str())
    }
}

/// Compatibility 证据内嵌在根元数据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompatibilitySeal {
    extension_version: u32,
    decision: String,
    host_version: String,
    environment_hash: String,
    mod_order_hash: String,
    settings_hash: String,
}

impl CompatibilitySeal {
    /// 创建一个已校验 compatibility 封印。
    pub fn new(
        extension_version: u32,
        decision: String,
        host_version: String,
        environment_hash: String,
        mod_order_hash: String,
        settings_hash: String,
    ) -> Result<Self, StateStoreError> {
        if extension_version == 0 {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "extensionVersion must be positive",
            ));
        }
        Ok(Self {
            extension_version,
            decision: require_identifier(decision, "decision")?,
            host_version: require_identifier(host_version, "hostVersion")?,
            environment_hash: require_sha256(environment_hash, "environmentHash")?,
            mod_order_hash: require_sha256(mod_order_hash, "modOrderHash")?,
            settings_hash: require_sha256(settings_hash, "settingsHash")?,
        })
    }
}

/// 风险策略封印内嵌在 根元数据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RiskPolicy {
    policy_id: String,
    default_max_leverage: u32,
    experimental_20x_enabled: bool,
}

impl RiskPolicy {
    /// 创建一个已校验风险策略封印。
    pub fn new(
        policy_id: String,
        default_max_leverage: u32,
        experimental_20x_enabled: bool,
    ) -> Result<Self, StateStoreError> {
        if !(1..=20).contains(&default_max_leverage) {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "defaultMaxLeverage must be between one and twenty",
            ));
        }
        Ok(Self {
            policy_id: require_identifier(policy_id, "policyId")?,
            default_max_leverage,
            experimental_20x_enabled,
        })
    }
}

/// Economy 样本封印内嵌在根元数据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct EconomySampleSeal {
    sample_id: String,
    game_day: u64,
    sha256: String,
}

impl EconomySampleSeal {
    /// 创建一个已校验 economy 样本封印。
    pub fn new(sample_id: String, game_day: u64, sha256: String) -> Result<Self, StateStoreError> {
        Ok(Self {
            sample_id: require_identifier(sample_id, "sampleId")?,
            game_day,
            sha256: require_sha256(sha256, "sha256")?,
        })
    }
}

/// Diagnostics report 封印内嵌在根元数据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DiagnosticsSummary {
    extension_version: u32,
    report_id: String,
    report_sha256: String,
    game_day: u64,
}

impl DiagnosticsSummary {
    /// 创建一个已校验 diagnostics summary。
    pub fn new(
        extension_version: u32,
        report_id: String,
        report_sha256: String,
        game_day: u64,
    ) -> Result<Self, StateStoreError> {
        if extension_version == 0 {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "extensionVersion must be positive",
            ));
        }
        Ok(Self {
            extension_version,
            report_id: require_identifier(report_id, "reportId")?,
            report_sha256: require_sha256(report_sha256, "reportSha256")?,
            game_day,
        })
    }
}

/// 根提交身份覆盖的非 generation 元数据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RootMetadata {
    producer_mod_version: String,
    lineage_id: String,
    branch_id: String,
    opening_basis_id: Option<String>,
    extension_schema: BTreeMap<String, u32>,
    compatibility: CompatibilitySeal,
    risk_policy: RiskPolicy,
    economy_sample: EconomySampleSeal,
    diagnostics_summary: DiagnosticsSummary,
    written_at_game_day: u64,
}

impl RootMetadata {
    /// 创建一个已校验元数据值。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        producer_mod_version: String,
        lineage_id: String,
        branch_id: String,
        opening_basis_id: Option<String>,
        extension_schema: BTreeMap<String, u32>,
        compatibility: CompatibilitySeal,
        risk_policy: RiskPolicy,
        economy_sample: EconomySampleSeal,
        diagnostics_summary: DiagnosticsSummary,
        written_at_game_day: u64,
    ) -> Result<Self, StateStoreError> {
        let producer_mod_version = require_identifier(producer_mod_version, "producerModVersion")?;
        let lineage_id = require_identifier(lineage_id, "lineageId")?;
        let branch_id = require_identifier(branch_id, "branchId")?;
        let opening_basis_id = opening_basis_id
            .map(|value| require_identifier(value, "openingBasisId"))
            .transpose()?;
        if extension_schema.len() != 3
            || !extension_schema.contains_key("compatibility")
            || !extension_schema.contains_key("diagnostics")
            || !extension_schema.contains_key("economy_sample")
        {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "extension schema must contain compatibility, diagnostics, and economy_sample",
            ));
        }
        if extension_schema.values().any(|version| *version == 0) {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "extension versions must be positive",
            ));
        }
        Ok(Self {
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
        })
    }

    /// 返回 campaign lineage 身份绑定到每个代。
    #[must_use]
    pub fn lineage_id(&self) -> &str {
        &self.lineage_id
    }

    /// 返回可选期初基准身份用于 schema-两个 roots。
    #[must_use]
    pub fn opening_basis_id(&self) -> Option<&str> {
        self.opening_basis_id.as_deref()
    }
}

/// Conditional 引用到精确恢复证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RecoveryRef {
    key: String,
    recovery_schema_version: u32,
    sha256_utf8: String,
}

impl RecoveryRef {
    /// 创建 sole 规范恢复引用。
    pub fn create(
        recovery_schema_version: u32,
        sha256_utf8: String,
    ) -> Result<Self, StateStoreError> {
        if recovery_schema_version != 1 {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "recovery schema version must be one",
            ));
        }
        Ok(Self {
            key: RECOVERY_KEY.to_owned(),
            recovery_schema_version,
            sha256_utf8: require_sha256(sha256_utf8, "sha256Utf8")?,
        })
    }

    /// 返回 sole 规范恢复键。
    #[must_use]
    pub fn key(&self) -> &str {
        &self.key
    }

    /// 返回必需恢复 schema 版本。
    #[must_use]
    pub const fn recovery_schema_version(&self) -> u32 {
        self.recovery_schema_version
    }

    /// 返回精确恢复文本哈希。
    #[must_use]
    pub fn sha256_utf8(&self) -> &str {
        &self.sha256_utf8
    }
}

/// 终态生命周期状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum TerminalLifecycle {
    /// 保存已完成 decommissioning。
    Decommissioned,
}

impl TerminalLifecycle {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Decommissioned => "DECOMMISSIONED",
        }
    }
}

/// 终态墓碑已保存仅在 decommissioned 根。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerminalState {
    state: TerminalLifecycle,
    uninstall_id: String,
    root_commit_id: RootCommitId,
}

impl TerminalState {
    /// 创建一个已校验终态墓碑。
    pub fn new(
        state: TerminalLifecycle,
        uninstall_id: String,
        root_commit_id: RootCommitId,
    ) -> Result<Self, StateStoreError> {
        Ok(Self {
            state,
            uninstall_id: require_identifier(uninstall_id, "uninstallId")?,
            root_commit_id,
        })
    }
}

/// 不可变规范 sector_bourse.根 envelope。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RootEnvelope {
    root_schema_version: u32,
    state_schema_version: u32,
    minimum_reader_root_schema_version: u32,
    minimum_reader_state_schema_version: u32,
    root_commit_sequence: u64,
    root_commit_id: RootCommitId,
    metadata: RootMetadata,
    active_generation: Option<GenerationManifest>,
    previous_generation: Option<GenerationManifest>,
    recovery_ref: Option<RecoveryRef>,
    terminal: Option<TerminalState>,
}

impl RootEnvelope {
    /// 创建一个已校验根 envelope。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        root_schema_version: u32,
        state_schema_version: u32,
        minimum_reader_root_schema_version: u32,
        minimum_reader_state_schema_version: u32,
        root_commit_sequence: u64,
        root_commit_id: RootCommitId,
        metadata: RootMetadata,
        active_generation: Option<GenerationManifest>,
        previous_generation: Option<GenerationManifest>,
        recovery_ref: Option<RecoveryRef>,
        terminal: Option<TerminalState>,
    ) -> Result<Self, StateStoreError> {
        if !(1..=ROOT_SCHEMA_VERSION).contains(&root_schema_version)
            || state_schema_version != STATE_SCHEMA_VERSION
        {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "root and state schema versions must be supported",
            ));
        }
        if root_schema_version == 1 && metadata.opening_basis_id.is_some() {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "root schema 1 cannot encode an opening basis identity",
            ));
        }
        if root_schema_version >= 2 && metadata.opening_basis_id.is_none() {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "root schema 2 requires an opening basis identity",
            ));
        }
        if minimum_reader_root_schema_version == 0
            || minimum_reader_root_schema_version > root_schema_version
            || minimum_reader_state_schema_version == 0
            || minimum_reader_state_schema_version > state_schema_version
        {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "minimum reader versions are outside supported range",
            ));
        }
        if terminal.is_none() && active_generation.is_none() {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "non-terminal root requires activeGeneration",
            ));
        }
        if terminal.is_some() && (active_generation.is_some() || previous_generation.is_some()) {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "terminal root cannot retain generations",
            ));
        }
        if let (Some(active), Some(previous)) = (&active_generation, &previous_generation) {
            if active.generation_id() <= previous.generation_id() {
                return Err(error(
                    StateStoreErrorCode::InvalidField,
                    "previous generation must precede active",
                ));
            }
        }
        Ok(Self {
            root_schema_version,
            state_schema_version,
            minimum_reader_root_schema_version,
            minimum_reader_state_schema_version,
            root_commit_sequence,
            root_commit_id,
            metadata,
            active_generation,
            previous_generation,
            recovery_ref,
            terminal,
        })
    }

    /// 创建一个提交身份为零的草稿根。
    #[allow(clippy::too_many_arguments)]
    pub fn draft(
        root_schema_version: u32,
        state_schema_version: u32,
        minimum_reader_root_schema_version: u32,
        minimum_reader_state_schema_version: u32,
        root_commit_sequence: u64,
        metadata: RootMetadata,
        active_generation: Option<GenerationManifest>,
        previous_generation: Option<GenerationManifest>,
        recovery_ref: Option<RecoveryRef>,
        terminal: Option<TerminalState>,
    ) -> Result<Self, StateStoreError> {
        Self::new(
            root_schema_version,
            state_schema_version,
            minimum_reader_root_schema_version,
            minimum_reader_state_schema_version,
            root_commit_sequence,
            RootCommitId::parse(ZERO_SHA256.to_owned())?,
            metadata,
            active_generation,
            previous_generation,
            recovery_ref,
            terminal,
        )
    }

    /// 把此根重新绑定到新的提交身份。
    pub fn with_root_commit_id(mut self, root_commit_id: RootCommitId) -> Self {
        self.root_commit_id = root_commit_id;
        self
    }

    /// 在当前根载荷完成哈希后，把草稿重新绑定到该提交身份。
    pub fn bind_root_commit_id(self) -> Result<Self, StateStoreError> {
        let root_commit_id = RootCommitId::parse(self.compute_root_commit_id())?;
        Ok(self.with_root_commit_id(root_commit_id))
    }

    /// 返回根提交身份。
    #[must_use]
    pub const fn root_commit_id(&self) -> &RootCommitId {
        &self.root_commit_id
    }

    /// 返回根 schema 版本。
    #[must_use]
    pub const fn root_schema_version(&self) -> u32 {
        self.root_schema_version
    }

    /// 返回元数据。
    #[must_use]
    pub const fn metadata(&self) -> &RootMetadata {
        &self.metadata
    }

    /// 返回活动代 当存在。
    #[must_use]
    pub fn active_generation(&self) -> Option<&GenerationManifest> {
        self.active_generation.as_ref()
    }

    /// 返回先前代 当存在。
    #[must_use]
    pub fn previous_generation(&self) -> Option<&GenerationManifest> {
        self.previous_generation.as_ref()
    }

    /// 返回恢复引用当 存在。
    #[must_use]
    pub fn recovery_ref(&self) -> Option<&RecoveryRef> {
        self.recovery_ref.as_ref()
    }

    /// 返回终态墓碑当 存在。
    #[must_use]
    pub fn terminal(&self) -> Option<&TerminalState> {
        self.terminal.as_ref()
    }

    fn compute_root_commit_id(&self) -> String {
        hash_text(&encode_root_payload(self))
    }
}

/// 编码一个完整规范根 JSON。
pub fn encode_root(root: &RootEnvelope) -> String {
    encode_root_internal(root, true)
}

/// 解码且验证一个规范根 JSON。
pub fn decode_root(source: &str) -> Result<RootEnvelope, StateStoreError> {
    let document: RootDto = serde_json::from_str(source).map_err(|failure| {
        error(
            StateStoreErrorCode::InvalidJson,
            format!("root JSON decoding failed: {failure}"),
        )
    })?;
    let metadata = RootMetadata::new(
        document.producer_mod_version,
        document.lineage_id,
        document.branch_id,
        document.opening_basis_id,
        document.extension_schema,
        CompatibilitySeal::new(
            document.compatibility.extension_version,
            document.compatibility.decision,
            document.compatibility.host_version,
            document.compatibility.environment_hash,
            document.compatibility.mod_order_hash,
            document.compatibility.settings_hash,
        )?,
        RiskPolicy::new(
            document.risk_policy.policy_id,
            document.risk_policy.default_max_leverage,
            document.risk_policy.experimental_20x_enabled,
        )?,
        EconomySampleSeal::new(
            document.economy_sample.sample_id,
            document.economy_sample.game_day,
            document.economy_sample.sha256,
        )?,
        DiagnosticsSummary::new(
            document.diagnostics_summary.extension_version,
            document.diagnostics_summary.report_id,
            document.diagnostics_summary.report_sha256,
            document.diagnostics_summary.game_day,
        )?,
        document.written_at_game_day,
    )?;
    let active_generation = document
        .active_generation
        .as_deref()
        .map(|value| decode_manifest(value.get()))
        .transpose()?;
    let previous_generation = document
        .previous_generation
        .as_deref()
        .map(|value| decode_manifest(value.get()))
        .transpose()?;
    let recovery_ref = document
        .recovery_ref
        .map(|value| {
            if value.key != RECOVERY_KEY {
                return Err(error(
                    StateStoreErrorCode::InvalidField,
                    "recovery key must be canonical",
                ));
            }
            RecoveryRef::create(value.recovery_schema_version, value.sha256_utf8)
        })
        .transpose()?;
    let terminal = document
        .terminal
        .map(|value| {
            TerminalState::new(
                parse_terminal_state(&value.state)?,
                value.uninstall_id,
                RootCommitId::parse(value.root_commit_id)?,
            )
        })
        .transpose()?;
    let root = RootEnvelope::new(
        document.root_schema_version,
        document.state_schema_version,
        document.minimum_reader_root_schema_version,
        document.minimum_reader_state_schema_version,
        document.root_commit_sequence,
        RootCommitId::parse(document.root_commit_id)?,
        metadata,
        active_generation,
        previous_generation,
        recovery_ref,
        terminal,
    )?;
    if root.root_commit_id.value() != root.compute_root_commit_id() || encode_root(&root) != source
    {
        return Err(error(
            StateStoreErrorCode::InvalidHash,
            "root commit id or canonical JSON mismatch",
        ));
    }
    Ok(root)
}

fn parse_terminal_state(value: &str) -> Result<TerminalLifecycle, StateStoreError> {
    if value == "DECOMMISSIONED" {
        Ok(TerminalLifecycle::Decommissioned)
    } else {
        Err(error(
            StateStoreErrorCode::InvalidField,
            "unknown terminal state",
        ))
    }
}

fn encode_root_internal(root: &RootEnvelope, include_commit_id: bool) -> String {
    let mut json = String::new();
    json.push('{');
    append_named_int(
        &mut json,
        "root_schema_version",
        root.root_schema_version,
        true,
    );
    append_named_int(
        &mut json,
        "state_schema_version",
        root.state_schema_version,
        false,
    );
    append_named_int(
        &mut json,
        "minimum_reader_root_schema_version",
        root.minimum_reader_root_schema_version,
        false,
    );
    append_named_int(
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
    if include_commit_id {
        append_named_string(
            &mut json,
            "root_commit_id",
            root.root_commit_id.value(),
            false,
        );
    }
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
    append_extension_schema(&mut json, &root.metadata.extension_schema);
    append_named_key(&mut json, "active_generation", false);
    append_optional_manifest(&mut json, root.active_generation.as_ref());
    append_named_key(&mut json, "previous_generation", false);
    append_optional_manifest(&mut json, root.previous_generation.as_ref());
    append_named_key(&mut json, "recovery_ref", false);
    append_optional_recovery(&mut json, root.recovery_ref.as_ref());
    append_named_key(&mut json, "compatibility", false);
    append_compatibility(&mut json, &root.metadata.compatibility);
    append_named_key(&mut json, "risk_policy", false);
    append_risk_policy(&mut json, &root.metadata.risk_policy);
    append_named_key(&mut json, "economy_sample", false);
    append_economy_sample(&mut json, &root.metadata.economy_sample);
    append_named_key(&mut json, "diagnostics_summary", false);
    append_diagnostics(&mut json, &root.metadata.diagnostics_summary);
    append_named_u64(
        &mut json,
        "written_at_game_day",
        root.metadata.written_at_game_day,
        false,
    );
    append_named_key(&mut json, "terminal", false);
    append_optional_terminal(&mut json, root.terminal.as_ref());
    json.push('}');
    json
}

fn encode_root_payload(root: &RootEnvelope) -> String {
    encode_root_internal(root, false)
}

fn append_extension_schema(json: &mut String, schema: &BTreeMap<String, u32>) {
    json.push('{');
    let mut first = true;
    for (key, value) in schema {
        if !first {
            json.push(',');
        }
        append_json_string(json, key);
        json.push(':');
        json.push_str(&value.to_string());
        first = false;
    }
    json.push('}');
}

fn append_optional_manifest(json: &mut String, manifest: Option<&GenerationManifest>) {
    match manifest {
        Some(value) => json.push_str(&encode_manifest(value)),
        None => json.push_str("null"),
    }
}

fn append_optional_recovery(json: &mut String, recovery: Option<&RecoveryRef>) {
    let Some(value) = recovery else {
        json.push_str("null");
        return;
    };
    json.push('{');
    append_named_string(json, "key", &value.key, true);
    append_named_int(
        json,
        "recovery_schema_version",
        value.recovery_schema_version,
        false,
    );
    append_named_string(json, "sha256_utf8", &value.sha256_utf8, false);
    json.push('}');
}

fn append_compatibility(json: &mut String, value: &CompatibilitySeal) {
    json.push('{');
    append_named_int(json, "extension_version", value.extension_version, true);
    append_named_string(json, "decision", &value.decision, false);
    append_named_string(json, "host_version", &value.host_version, false);
    append_named_string(json, "environment_hash", &value.environment_hash, false);
    append_named_string(json, "mod_order_hash", &value.mod_order_hash, false);
    append_named_string(json, "settings_hash", &value.settings_hash, false);
    json.push('}');
}

fn append_risk_policy(json: &mut String, value: &RiskPolicy) {
    json.push('{');
    append_named_string(json, "policy_id", &value.policy_id, true);
    append_named_int(
        json,
        "default_max_leverage",
        value.default_max_leverage,
        false,
    );
    append_named_bool(
        json,
        "experimental_20x_enabled",
        value.experimental_20x_enabled,
        false,
    );
    json.push('}');
}

fn append_economy_sample(json: &mut String, value: &EconomySampleSeal) {
    json.push('{');
    append_named_string(json, "sample_id", &value.sample_id, true);
    append_named_u64(json, "game_day", value.game_day, false);
    append_named_string(json, "sha256", &value.sha256, false);
    json.push('}');
}

fn append_diagnostics(json: &mut String, value: &DiagnosticsSummary) {
    json.push('{');
    append_named_int(json, "extension_version", value.extension_version, true);
    append_named_string(json, "report_id", &value.report_id, false);
    append_named_string(json, "report_sha256", &value.report_sha256, false);
    append_named_u64(json, "game_day", value.game_day, false);
    json.push('}');
}

fn append_optional_terminal(json: &mut String, terminal: Option<&TerminalState>) {
    let Some(value) = terminal else {
        json.push_str("null");
        return;
    };
    json.push('{');
    append_named_string(json, "state", value.state.persisted_name(), true);
    append_named_string(json, "uninstall_id", &value.uninstall_id, false);
    append_named_string(json, "root_commit_id", value.root_commit_id.value(), false);
    json.push('}');
}

fn append_named_key(json: &mut String, key: &str, first: bool) {
    if !first {
        json.push(',');
    }
    append_json_string(json, key);
    json.push(':');
}

fn append_named_string(json: &mut String, key: &str, value: &str, first: bool) {
    append_named_key(json, key, first);
    append_json_string(json, value);
}

fn append_named_int(json: &mut String, key: &str, value: u32, first: bool) {
    append_named_key(json, key, first);
    json.push_str(&value.to_string());
}

fn append_named_u64(json: &mut String, key: &str, value: u64, first: bool) {
    append_named_key(json, key, first);
    json.push_str(&value.to_string());
}

fn append_named_bool(json: &mut String, key: &str, value: bool, first: bool) {
    append_named_key(json, key, first);
    json.push_str(if value { "true" } else { "false" });
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RootDto {
    root_schema_version: u32,
    state_schema_version: u32,
    minimum_reader_root_schema_version: u32,
    minimum_reader_state_schema_version: u32,
    root_commit_sequence: u64,
    root_commit_id: String,
    producer_mod_version: String,
    lineage_id: String,
    branch_id: String,
    #[serde(default)]
    opening_basis_id: Option<String>,
    extension_schema: BTreeMap<String, u32>,
    active_generation: Option<Box<RawValue>>,
    previous_generation: Option<Box<RawValue>>,
    recovery_ref: Option<RecoveryDto>,
    compatibility: CompatibilityDto,
    risk_policy: RiskPolicyDto,
    economy_sample: EconomySampleDto,
    diagnostics_summary: DiagnosticsDto,
    written_at_game_day: u64,
    terminal: Option<TerminalDto>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RecoveryDto {
    key: String,
    recovery_schema_version: u32,
    sha256_utf8: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct CompatibilityDto {
    extension_version: u32,
    decision: String,
    host_version: String,
    environment_hash: String,
    mod_order_hash: String,
    settings_hash: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RiskPolicyDto {
    policy_id: String,
    default_max_leverage: u32,
    experimental_20x_enabled: bool,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct EconomySampleDto {
    sample_id: String,
    game_day: u64,
    sha256: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct DiagnosticsDto {
    extension_version: u32,
    report_id: String,
    report_sha256: String,
    game_day: u64,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct TerminalDto {
    state: String,
    uninstall_id: String,
    root_commit_id: String,
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIXTURE: &str = include_str!("../../../fixtures/statestore/root-envelope-v1.properties");
    const ACTIVE: &str = include_str!("../../../fixtures/statestore/root-envelope-v1.json");
    const TERMINAL: &str =
        include_str!("../../../fixtures/statestore/root-envelope-terminal-v1.json");
    const LEGACY: &str = include_str!("../../../fixtures/statestore/root-envelope-legacy-v1.json");

    fn value<'a>(key: &str) -> Result<&'a str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    #[test]
    fn active_root_matches_java_commit_and_generations() -> Result<(), Box<dyn std::error::Error>> {
        let root = decode_root(ACTIVE.trim_end_matches(['\r', '\n']))?;
        assert_eq!(root.root_commit_id().value(), value("RootCommitId")?);
        assert_eq!(
            root.active_generation()
                .map(GenerationManifest::generation_id)
                .map(|generation| generation.to_string()),
            Some(value("ActiveGenerationId")?.to_owned())
        );
        assert_eq!(
            root.previous_generation()
                .map(GenerationManifest::generation_id)
                .map(|generation| generation.to_string()),
            Some(value("PreviousGenerationId")?.to_owned())
        );
        assert_eq!(
            root.active_generation()
                .map(GenerationManifest::manifest_sha256),
            Some(value("ActiveManifestSha256")?)
        );
        assert_eq!(
            root.previous_generation()
                .map(GenerationManifest::manifest_sha256),
            Some(value("PreviousManifestSha256")?)
        );
        assert!(root.recovery_ref().is_some());
        assert_eq!(encode_root(&root), ACTIVE.trim_end_matches(['\r', '\n']));
        Ok(())
    }

    #[test]
    fn terminal_root_matches_java_commit_and_round_trips() -> Result<(), Box<dyn std::error::Error>>
    {
        let root = decode_root(TERMINAL.trim_end_matches(['\r', '\n']))?;
        assert_eq!(
            root.root_commit_id().value(),
            value("TerminalRootCommitId")?
        );
        assert!(root.terminal().is_some());
        assert!(root.active_generation().is_none());
        assert!(root.previous_generation().is_none());
        assert_eq!(encode_root(&root), TERMINAL.trim_end_matches(['\r', '\n']));
        Ok(())
    }

    #[test]
    fn root_rejects_commit_tampering() -> Result<(), Box<dyn std::error::Error>> {
        let changed = ACTIVE.replace(
            value("RootCommitId")?,
            &format!("sha256:{}", "0".repeat(64)),
        );
        assert!(decode_root(changed.trim_end_matches(['\r', '\n'])).is_err());
        Ok(())
    }

    #[test]
    fn schema_one_root_remains_readable() -> Result<(), Box<dyn std::error::Error>> {
        let root = decode_root(LEGACY.trim_end_matches(['\r', '\n']))?;
        assert_eq!(root.root_commit_id().value(), value("LegacyRootCommitId")?);
        assert_eq!(root.root_schema_version(), 1);
        assert!(root.active_generation().is_some());
        assert_eq!(encode_root(&root), LEGACY.trim_end_matches(['\r', '\n']));
        Ok(())
    }
}
