//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/src/codec.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   按固定 v1 wire 顺序编码、解码并离线复核 incident 诊断包及尾部 SHA-256。
//!
//! 边界与不变量：
//!   包只含有限标量、固定摘要、脱敏文本和诊断动作环，不含任意二进制载荷；
//!   必选 section 为 `ENV/HIST/FAIL`，可选 `CONF/UI` 可缺省，已知 section 顺序严格升序。
//!
//! 失败语义：
//!   在分配或返回模型前校验总长、section 长度、校验和、版本、重复、顺序和字段边界；
//!   任一失败都返回稳定错误且不返回部分解码结果。
//!
//! 已知风险：
//!   16 MiB 上限只是诊断包的单次物理传输边界，不代表业务状态容量，也不得用于保存路径。
//!
//! 最近修改：2026-12-19 21:14:57 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::error::IncidentCodecError;
use crate::model::{
    validate_capacity, validate_environment_context, AbiContext, ActionBoundary, ActionPhase,
    ActionRecord, BuildContext, BusinessStateEffect, ConfigContext, EnvironmentContext,
    FailureOperation, FailureRecoverability, FailureSemantics, FailureSeverity, GameContext,
    ModContext, ProtocolContext, RecentActionRing, RetrySemantics, SchemaContext, UiContext,
};
use crate::redaction::{
    RedactedText, RedactionContext, SafeIdentifier, MAX_IDENTIFIER_BYTES, MAX_TEXT_BYTES,
};
use crate::schema::{
    OfflineValidationReport, SectionId, Sha256Digest, CHECKSUM_LEN, HEADER_LEN,
    INCIDENT_SCHEMA_VERSION, MAGIC, MAX_PACKAGE_BYTES, MIN_PACKAGE_LEN, SECTION_HEADER_LEN,
    SECTION_VERSION_V1, WIRE_FORMAT_VERSION,
};
use sha2::{Digest, Sha256};

const WIRE_VERSION_OFFSET: usize = 8;
const SCHEMA_VERSION_OFFSET: usize = 10;
const TOTAL_LENGTH_OFFSET: usize = 14;
const SECTION_COUNT_OFFSET: usize = 22;
const MAX_SECTIONS: usize = 5;

/// 完整且语义已校验的 incident v1 诊断包。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct IncidentPackage {
    environment: EnvironmentContext,
    config: Option<ConfigContext>,
    ui: Option<UiContext>,
    recent_actions: RecentActionRing,
    failure: FailureSemantics,
}

impl IncidentPackage {
    /// 组装当前 schema v1 诊断包；编码时会重新校验全部语义约束。
    #[must_use]
    pub fn new(
        environment: EnvironmentContext,
        config: Option<ConfigContext>,
        ui: Option<UiContext>,
        recent_actions: RecentActionRing,
        failure: FailureSemantics,
    ) -> Self {
        Self {
            environment,
            config,
            ui,
            recent_actions,
            failure,
        }
    }

    /// 返回独立 incident schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        INCIDENT_SCHEMA_VERSION
    }

    /// 返回 wire framing 版本。
    #[must_use]
    pub const fn wire_format_version(&self) -> u16 {
        WIRE_FORMAT_VERSION
    }

    /// 返回必选环境上下文。
    #[must_use]
    pub const fn environment(&self) -> &EnvironmentContext {
        &self.environment
    }

    /// 返回可选配置上下文。
    #[must_use]
    pub const fn config(&self) -> Option<&ConfigContext> {
        self.config.as_ref()
    }

    /// 返回可选 UI 上下文。
    #[must_use]
    pub const fn ui(&self) -> Option<&UiContext> {
        self.ui.as_ref()
    }

    /// 返回有界近期诊断动作环。
    #[must_use]
    pub const fn recent_actions(&self) -> &RecentActionRing {
        &self.recent_actions
    }

    /// 返回结构化失败语义。
    #[must_use]
    pub const fn failure(&self) -> &FailureSemantics {
        &self.failure
    }

    /// 编码为确定性二进制 incident 包，并在尾部附加 SHA-256。
    pub fn encode(&self) -> Result<Vec<u8>, IncidentCodecError> {
        validate_environment_context(&self.environment)?;
        if let Some(config) = &self.config {
            config
                .scope_source
                .validate_canonical("config.scope_source")?;
        }
        if let Some(ui) = &self.ui {
            ui.surface.validate_canonical("ui.surface")?;
            ui.view.validate_canonical("ui.view")?;
            if let Some(control) = &ui.focused_control {
                control.validate_canonical("ui.focused_control")?;
            }
            if let Some(control) = &ui.last_hit_control {
                control.validate_canonical("ui.last_hit_control")?;
            }
        }
        self.recent_actions.validate_canonical()?;
        self.failure.validate_canonical()?;

        let mut sections = Vec::with_capacity(MAX_SECTIONS);
        sections.push((
            SectionId::Environment,
            encode_environment(&self.environment)?,
        ));
        if let Some(config) = &self.config {
            sections.push((SectionId::Config, encode_config(config)?));
        }
        if let Some(ui) = &self.ui {
            sections.push((SectionId::Ui, encode_ui(ui)?));
        }
        sections.push((
            SectionId::RecentActions,
            encode_recent_actions(&self.recent_actions)?,
        ));
        sections.push((SectionId::Failure, encode_failure(&self.failure)?));

        let section_count =
            u16::try_from(sections.len()).map_err(|_| IncidentCodecError::CounterOverflow)?;
        let mut total_length = HEADER_LEN
            .checked_add(CHECKSUM_LEN)
            .ok_or(IncidentCodecError::CounterOverflow)?;
        for (_, body) in &sections {
            u32::try_from(body.len()).map_err(|_| IncidentCodecError::CounterOverflow)?;
            let section_length = SECTION_HEADER_LEN
                .checked_add(body.len())
                .ok_or(IncidentCodecError::CounterOverflow)?;
            total_length = total_length
                .checked_add(section_length)
                .ok_or(IncidentCodecError::CounterOverflow)?;
        }
        if total_length > MAX_PACKAGE_BYTES {
            return Err(IncidentCodecError::PackageTooLarge {
                actual: total_length,
                maximum: MAX_PACKAGE_BYTES,
            });
        }
        let total_length_u64 =
            u64::try_from(total_length).map_err(|_| IncidentCodecError::CounterOverflow)?;

        let mut bytes = Vec::with_capacity(total_length);
        bytes.extend_from_slice(&MAGIC);
        bytes.extend_from_slice(&WIRE_FORMAT_VERSION.to_be_bytes());
        bytes.extend_from_slice(&INCIDENT_SCHEMA_VERSION.to_be_bytes());
        bytes.extend_from_slice(&total_length_u64.to_be_bytes());
        bytes.extend_from_slice(&section_count.to_be_bytes());

        for (id, body) in sections {
            let body_length =
                u32::try_from(body.len()).map_err(|_| IncidentCodecError::CounterOverflow)?;
            bytes.extend_from_slice(&id.code().to_be_bytes());
            bytes.extend_from_slice(&SECTION_VERSION_V1.to_be_bytes());
            bytes.extend_from_slice(&body_length.to_be_bytes());
            bytes.extend_from_slice(&body);
        }
        let expected_payload_length = total_length
            .checked_sub(CHECKSUM_LEN)
            .ok_or(IncidentCodecError::CounterOverflow)?;
        if bytes.len() != expected_payload_length {
            return Err(IncidentCodecError::CounterOverflow);
        }
        let checksum = Sha256::digest(&bytes);
        bytes.extend_from_slice(&checksum);
        if bytes.len() != total_length {
            return Err(IncidentCodecError::CounterOverflow);
        }
        Ok(bytes)
    }

    /// 解码并完整校验一个 incident v1 包；任一失败都不返回部分模型。
    pub fn decode(bytes: &[u8]) -> Result<Self, IncidentCodecError> {
        if bytes.len() > MAX_PACKAGE_BYTES {
            return Err(IncidentCodecError::PackageTooLarge {
                actual: bytes.len(),
                maximum: MAX_PACKAGE_BYTES,
            });
        }
        if bytes.len() < MIN_PACKAGE_LEN {
            return Err(IncidentCodecError::Truncated {
                expected: MIN_PACKAGE_LEN,
                actual: bytes.len(),
            });
        }
        if bytes.get(..MAGIC.len()) != Some(MAGIC.as_slice()) {
            return Err(IncidentCodecError::InvalidMagic);
        }

        let wire_version = read_header_u16(bytes, WIRE_VERSION_OFFSET)?;
        let schema_version = read_header_u32(bytes, SCHEMA_VERSION_OFFSET)?;
        let declared_length = read_header_u64(bytes, TOTAL_LENGTH_OFFSET)?;
        let section_count = read_header_u16(bytes, SECTION_COUNT_OFFSET)?;
        let minimum_u64 =
            u64::try_from(MIN_PACKAGE_LEN).map_err(|_| IncidentCodecError::CounterOverflow)?;
        let maximum_u64 =
            u64::try_from(MAX_PACKAGE_BYTES).map_err(|_| IncidentCodecError::CounterOverflow)?;
        if declared_length < minimum_u64 || declared_length > maximum_u64 {
            return Err(IncidentCodecError::InvalidTotalLength {
                declared: declared_length,
                actual: bytes.len(),
            });
        }
        let declared_usize = usize::try_from(declared_length).map_err(|_| {
            IncidentCodecError::InvalidTotalLength {
                declared: declared_length,
                actual: bytes.len(),
            }
        })?;
        if bytes.len() < declared_usize {
            return Err(IncidentCodecError::Truncated {
                expected: declared_usize,
                actual: bytes.len(),
            });
        }
        if bytes.len() > declared_usize {
            return Err(IncidentCodecError::TrailingBytes {
                declared: declared_length,
                actual: bytes.len(),
            });
        }
        if wire_version != WIRE_FORMAT_VERSION {
            return Err(IncidentCodecError::UnsupportedWireVersion(wire_version));
        }
        if schema_version != INCIDENT_SCHEMA_VERSION {
            return Err(IncidentCodecError::UnsupportedSchemaVersion(schema_version));
        }
        let section_count_usize = usize::from(section_count);
        if !(3..=MAX_SECTIONS).contains(&section_count_usize) {
            return Err(IncidentCodecError::InvalidSectionCount(section_count));
        }

        let payload_end =
            bytes
                .len()
                .checked_sub(CHECKSUM_LEN)
                .ok_or(IncidentCodecError::Truncated {
                    expected: MIN_PACKAGE_LEN,
                    actual: bytes.len(),
                })?;
        let payload = bytes
            .get(..payload_end)
            .ok_or(IncidentCodecError::Truncated {
                expected: MIN_PACKAGE_LEN,
                actual: bytes.len(),
            })?;
        let supplied_checksum = bytes
            .get(payload_end..)
            .ok_or(IncidentCodecError::ChecksumMismatch)?;
        let computed_checksum = Sha256::digest(payload);
        if supplied_checksum != computed_checksum.as_slice() {
            return Err(IncidentCodecError::ChecksumMismatch);
        }

        let mut position = HEADER_LEN;
        let mut seen = Vec::with_capacity(section_count_usize);
        let mut last_code = 0_u16;
        let mut environment: Option<EnvironmentContext> = None;
        let mut config: Option<ConfigContext> = None;
        let mut ui: Option<UiContext> = None;
        let mut recent_actions: Option<RecentActionRing> = None;
        let mut failure: Option<FailureSemantics> = None;

        for _ in 0..section_count_usize {
            let remaining = payload_end.saturating_sub(position);
            if remaining < SECTION_HEADER_LEN {
                return Err(IncidentCodecError::InvalidSectionHeader { remaining });
            }
            let section_header = payload
                .get(
                    position
                        ..position
                            .checked_add(SECTION_HEADER_LEN)
                            .ok_or(IncidentCodecError::CounterOverflow)?,
                )
                .ok_or(IncidentCodecError::InvalidSectionHeader { remaining })?;
            let section_code = read_slice_u16(section_header, 0)?;
            let section = SectionId::from_code(section_code)
                .ok_or(IncidentCodecError::UnknownSection(section_code))?;
            let section_version = read_slice_u16(section_header, 2)?;
            let body_length_u32 = read_slice_u32(section_header, 4)?;
            position = position
                .checked_add(SECTION_HEADER_LEN)
                .ok_or(IncidentCodecError::CounterOverflow)?;

            if seen.contains(&section) {
                return Err(IncidentCodecError::DuplicateSection(section));
            }
            if !seen.is_empty() && section_code < last_code {
                let previous = *seen.last().ok_or(IncidentCodecError::CounterOverflow)?;
                return Err(IncidentCodecError::NonCanonicalSectionOrder {
                    previous,
                    current: section,
                });
            }
            if section_version != SECTION_VERSION_V1 {
                return Err(IncidentCodecError::UnsupportedSectionVersion {
                    section,
                    required: section.is_required(),
                    version: section_version,
                });
            }
            let available = payload_end.saturating_sub(position);
            let body_length = usize::try_from(body_length_u32).map_err(|_| {
                IncidentCodecError::InvalidSectionLength {
                    section,
                    declared: body_length_u32,
                    available,
                }
            })?;
            if body_length > available {
                return Err(IncidentCodecError::InvalidSectionLength {
                    section,
                    declared: body_length_u32,
                    available,
                });
            }
            let body_end = position
                .checked_add(body_length)
                .ok_or(IncidentCodecError::CounterOverflow)?;
            let body = payload.get(position..body_end).ok_or(
                IncidentCodecError::InvalidSectionLength {
                    section,
                    declared: body_length_u32,
                    available,
                },
            )?;
            position = body_end;

            match section {
                SectionId::Environment => {
                    environment = Some(decode_environment(body)?);
                }
                SectionId::Config => {
                    config = Some(decode_config(body)?);
                }
                SectionId::Ui => {
                    ui = Some(decode_ui(body)?);
                }
                SectionId::RecentActions => {
                    recent_actions = Some(decode_recent_actions(body)?);
                }
                SectionId::Failure => {
                    failure = Some(decode_failure(body)?);
                }
            }
            seen.push(section);
            last_code = section_code;
        }

        let remaining = payload_end.saturating_sub(position);
        if remaining != 0 {
            return Err(IncidentCodecError::UnexpectedTrailingBytes {
                field: "package",
                remaining,
            });
        }
        let environment = environment.ok_or(IncidentCodecError::MissingRequiredSection(
            SectionId::Environment,
        ))?;
        let recent_actions = recent_actions.ok_or(IncidentCodecError::MissingRequiredSection(
            SectionId::RecentActions,
        ))?;
        let failure = failure.ok_or(IncidentCodecError::MissingRequiredSection(
            SectionId::Failure,
        ))?;
        Ok(Self {
            environment,
            config,
            ui,
            recent_actions,
            failure,
        })
    }
}

/// 离线验证一个 incident 包，返回不含敏感文本的校验摘要。
pub fn validate_offline(bytes: &[u8]) -> Result<OfflineValidationReport, IncidentCodecError> {
    let package = IncidentPackage::decode(bytes)?;
    let canonical = package.encode()?;
    if canonical != bytes {
        return Err(IncidentCodecError::NonCanonicalEncoding);
    }
    let checksum_start =
        bytes
            .len()
            .checked_sub(CHECKSUM_LEN)
            .ok_or(IncidentCodecError::Truncated {
                expected: MIN_PACKAGE_LEN,
                actual: bytes.len(),
            })?;
    let checksum_bytes = bytes
        .get(checksum_start..)
        .ok_or(IncidentCodecError::ChecksumMismatch)?;
    let mut checksum_array = [0_u8; 32];
    if checksum_bytes.len() != checksum_array.len() {
        return Err(IncidentCodecError::ChecksumMismatch);
    }
    checksum_array.copy_from_slice(checksum_bytes);

    let mut present_sections = Vec::with_capacity(MAX_SECTIONS);
    present_sections.push(SectionId::Environment);
    if package.config.is_some() {
        present_sections.push(SectionId::Config);
    }
    if package.ui.is_some() {
        present_sections.push(SectionId::Ui);
    }
    present_sections.push(SectionId::RecentActions);
    present_sections.push(SectionId::Failure);

    let package_bytes =
        u64::try_from(bytes.len()).map_err(|_| IncidentCodecError::CounterOverflow)?;
    let action_count = u32::try_from(package.recent_actions.len())
        .map_err(|_| IncidentCodecError::CounterOverflow)?;
    Ok(OfflineValidationReport::new(
        WIRE_FORMAT_VERSION,
        INCIDENT_SCHEMA_VERSION,
        Sha256Digest::from_bytes(checksum_array),
        package_bytes,
        present_sections,
        action_count,
        package.recent_actions.discarded_count(),
        package.failure.occurrence_count,
    ))
}

struct Encoder {
    bytes: Vec<u8>,
}

impl Encoder {
    fn new() -> Self {
        Self { bytes: Vec::new() }
    }

    fn u8(&mut self, value: u8) {
        self.bytes.push(value);
    }

    fn u16(&mut self, value: u16) {
        self.bytes.extend_from_slice(&value.to_be_bytes());
    }

    fn u32(&mut self, value: u32) {
        self.bytes.extend_from_slice(&value.to_be_bytes());
    }

    fn u64(&mut self, value: u64) {
        self.bytes.extend_from_slice(&value.to_be_bytes());
    }

    fn bool(&mut self, value: bool) {
        self.u8(u8::from(value));
    }

    fn digest(&mut self, value: Sha256Digest) {
        self.bytes.extend_from_slice(value.as_bytes());
    }

    fn identifier(
        &mut self,
        value: &SafeIdentifier,
        field: &'static str,
    ) -> Result<(), IncidentCodecError> {
        value.validate_canonical(field)?;
        let bytes = value.as_str().as_bytes();
        let length = u32::try_from(bytes.len()).map_err(|_| IncidentCodecError::CounterOverflow)?;
        self.u32(length);
        self.bytes.extend_from_slice(bytes);
        Ok(())
    }

    fn optional_identifier(
        &mut self,
        value: Option<&SafeIdentifier>,
        field: &'static str,
    ) -> Result<(), IncidentCodecError> {
        match value {
            None => self.u8(0),
            Some(identifier) => {
                self.u8(1);
                self.identifier(identifier, field)?;
            }
        }
        Ok(())
    }

    fn text(
        &mut self,
        value: &RedactedText,
        field: &'static str,
    ) -> Result<(), IncidentCodecError> {
        value.validate_canonical(field)?;
        let bytes = value.as_str().as_bytes();
        if bytes.len() > MAX_TEXT_BYTES {
            return Err(IncidentCodecError::FieldTooLong {
                field,
                length: bytes.len(),
                maximum: MAX_TEXT_BYTES,
            });
        }
        let length = u32::try_from(bytes.len()).map_err(|_| IncidentCodecError::CounterOverflow)?;
        self.u32(length);
        self.bytes.extend_from_slice(bytes);
        Ok(())
    }

    fn into_bytes(self) -> Vec<u8> {
        self.bytes
    }
}

fn encode_environment(environment: &EnvironmentContext) -> Result<Vec<u8>, IncidentCodecError> {
    let mut encoder = Encoder::new();
    encoder.text(&environment.game().version, "environment.game.version")?;
    encoder.identifier(&environment.game().locale, "environment.game.locale")?;
    let mod_context = environment.mod_context();
    encoder.identifier(&mod_context.mod_id, "environment.mod.mod_id")?;
    encoder.text(&mod_context.version, "environment.mod.version")?;
    encoder.identifier(&mod_context.build_id, "environment.mod.build_id")?;
    encoder.u32(mod_context.load_order);
    let build = environment.build();
    encoder.text(&build.core_version, "environment.build.core_version")?;
    encoder.identifier(&build.build_id, "environment.build.build_id")?;
    encoder.digest(build.native_hash);
    let abi = environment.abi();
    encoder.u32(abi.abi_version);
    encoder.u32(abi.minimum_abi_version);
    let schema = environment.schema();
    encoder.u32(schema.save_schema_version);
    encoder.u32(schema.canonical_encoding_version);
    encoder.u32(schema.state_schema_version);
    let protocol = environment.protocol();
    encoder.u32(protocol.protocol_version);
    encoder.digest(protocol.fingerprint);
    let redaction = environment.redaction();
    encoder.u16(redaction.policy_version());
    encoder.u8(redaction.formal_save_content().code());
    Ok(encoder.into_bytes())
}

fn encode_config(config: &ConfigContext) -> Result<Vec<u8>, IncidentCodecError> {
    let mut encoder = Encoder::new();
    encoder.u32(config.config_schema_version);
    encoder.identifier(&config.scope_source, "config.scope_source")?;
    encoder.bool(config.developer_mode);
    encoder.u64(config.runtime_policy_version);
    Ok(encoder.into_bytes())
}

fn encode_ui(ui: &UiContext) -> Result<Vec<u8>, IncidentCodecError> {
    let mut encoder = Encoder::new();
    encoder.identifier(&ui.surface, "ui.surface")?;
    encoder.identifier(&ui.view, "ui.view")?;
    encoder.optional_identifier(ui.focused_control.as_ref(), "ui.focused_control")?;
    encoder.optional_identifier(ui.last_hit_control.as_ref(), "ui.last_hit_control")?;
    Ok(encoder.into_bytes())
}

fn encode_recent_actions(ring: &RecentActionRing) -> Result<Vec<u8>, IncidentCodecError> {
    let mut encoder = Encoder::new();
    encoder.u32(ring.capacity());
    encoder.u64(ring.discarded_count());
    let action_count =
        u32::try_from(ring.len()).map_err(|_| IncidentCodecError::CounterOverflow)?;
    encoder.u32(action_count);
    for action in ring.actions() {
        encoder.u64(action.sequence);
        encoder.u64(action.at_unix_millis);
        encoder.u8(action.boundary.code());
        encoder.identifier(&action.action, "action.action")?;
        encoder.u8(action.phase.code());
        encoder.identifier(&action.operation_id, "action.operation_id")?;
        encoder.u32(action.attempt_id);
        encoder.optional_identifier(action.outcome_code.as_ref(), "action.outcome_code")?;
        encoder.text(&action.summary, "action.summary")?;
    }
    Ok(encoder.into_bytes())
}

fn encode_failure(failure: &FailureSemantics) -> Result<Vec<u8>, IncidentCodecError> {
    let mut encoder = Encoder::new();
    encoder.identifier(&failure.incident_id, "failure.incident_id")?;
    encoder.identifier(&failure.reason_code, "failure.reason_code")?;
    encoder.identifier(&failure.player_message_key, "failure.player_message_key")?;
    encoder.u8(failure.severity.code());
    encoder.u8(failure.recoverability.code());
    encoder.u8(failure.business_state_effect.code());
    encoder.identifier(&failure.operation.operation_id, "failure.operation_id")?;
    encoder.u32(failure.operation.attempt_id);
    encoder.bool(failure.retry.retryable);
    encoder.bool(failure.retry.idempotent_replay);
    encoder.bool(failure.retry.same_operation_id_required);
    encoder.u64(failure.first_seen_unix_millis);
    encoder.u64(failure.last_seen_unix_millis);
    encoder.u64(failure.occurrence_count);
    encoder.text(&failure.summary, "failure.summary")?;
    Ok(encoder.into_bytes())
}

fn decode_environment(body: &[u8]) -> Result<EnvironmentContext, IncidentCodecError> {
    let mut reader = Reader::new(body);
    let game = GameContext {
        version: reader.redacted_text("environment.game.version")?,
        locale: reader.identifier("environment.game.locale")?,
    };
    let mod_context = ModContext {
        mod_id: reader.identifier("environment.mod.mod_id")?,
        version: reader.redacted_text("environment.mod.version")?,
        build_id: reader.identifier("environment.mod.build_id")?,
        load_order: reader.u32("environment.mod.load_order")?,
    };
    let build = BuildContext {
        core_version: reader.redacted_text("environment.build.core_version")?,
        build_id: reader.identifier("environment.build.build_id")?,
        native_hash: reader.digest("environment.build.native_hash")?,
    };
    let abi = AbiContext {
        abi_version: reader.u32("environment.abi.abi_version")?,
        minimum_abi_version: reader.u32("environment.abi.minimum_abi_version")?,
    };
    let schema = SchemaContext {
        save_schema_version: reader.u32("environment.schema.save_schema_version")?,
        canonical_encoding_version: reader.u32("environment.schema.canonical_encoding_version")?,
        state_schema_version: reader.u32("environment.schema.state_schema_version")?,
    };
    let protocol = ProtocolContext {
        protocol_version: reader.u32("environment.protocol.protocol_version")?,
        fingerprint: reader.digest("environment.protocol.fingerprint")?,
    };
    let redaction = RedactionContext::from_canonical(
        reader.u16("environment.redaction.policy_version")?,
        reader.u8("environment.redaction.formal_save_content")?,
    )?;
    reader.finish("environment")?;
    Ok(EnvironmentContext::from_decoded(
        game,
        mod_context,
        build,
        abi,
        schema,
        protocol,
        redaction,
    ))
}

fn decode_config(body: &[u8]) -> Result<ConfigContext, IncidentCodecError> {
    let mut reader = Reader::new(body);
    let config = ConfigContext {
        config_schema_version: reader.u32("config.config_schema_version")?,
        scope_source: reader.identifier("config.scope_source")?,
        developer_mode: reader.bool("config.developer_mode")?,
        runtime_policy_version: reader.u64("config.runtime_policy_version")?,
    };
    reader.finish("config")?;
    Ok(config)
}

fn decode_ui(body: &[u8]) -> Result<UiContext, IncidentCodecError> {
    let mut reader = Reader::new(body);
    let ui = UiContext {
        surface: reader.identifier("ui.surface")?,
        view: reader.identifier("ui.view")?,
        focused_control: reader.optional_identifier("ui.focused_control")?,
        last_hit_control: reader.optional_identifier("ui.last_hit_control")?,
    };
    reader.finish("ui")?;
    Ok(ui)
}

fn decode_recent_actions(body: &[u8]) -> Result<RecentActionRing, IncidentCodecError> {
    let mut reader = Reader::new(body);
    let capacity = reader.u32("recent_actions.capacity")?;
    let discarded_count = reader.u64("recent_actions.discarded_count")?;
    let action_count = reader.u32("recent_actions.action_count")?;
    validate_capacity(capacity)?;
    let action_count_usize =
        usize::try_from(action_count).map_err(|_| IncidentCodecError::CounterOverflow)?;
    let capacity_usize =
        usize::try_from(capacity).map_err(|_| IncidentCodecError::CounterOverflow)?;
    if action_count_usize > capacity_usize {
        return Err(IncidentCodecError::RingCapacityExceeded {
            capacity,
            actual: action_count_usize,
        });
    }
    let mut actions = Vec::with_capacity(action_count_usize);
    for _ in 0..action_count_usize {
        let action = ActionRecord {
            sequence: reader.u64("action.sequence")?,
            at_unix_millis: reader.u64("action.at_unix_millis")?,
            boundary: ActionBoundary::from_code(reader.u8("action.boundary")?)?,
            action: reader.identifier("action.action")?,
            phase: ActionPhase::from_code(reader.u8("action.phase")?)?,
            operation_id: reader.identifier("action.operation_id")?,
            attempt_id: reader.u32("action.attempt_id")?,
            outcome_code: reader.optional_identifier("action.outcome_code")?,
            summary: reader.redacted_text("action.summary")?,
        };
        actions.push(action);
    }
    reader.finish("recent_actions")?;
    RecentActionRing::from_decoded(capacity, discarded_count, actions)
}

fn decode_failure(body: &[u8]) -> Result<FailureSemantics, IncidentCodecError> {
    let mut reader = Reader::new(body);
    let failure = FailureSemantics {
        incident_id: reader.identifier("failure.incident_id")?,
        reason_code: reader.identifier("failure.reason_code")?,
        player_message_key: reader.identifier("failure.player_message_key")?,
        severity: FailureSeverity::from_code(reader.u8("failure.severity")?)?,
        recoverability: FailureRecoverability::from_code(reader.u8("failure.recoverability")?)?,
        business_state_effect: BusinessStateEffect::from_code(
            reader.u8("failure.business_state_effect")?,
        )?,
        operation: FailureOperation {
            operation_id: reader.identifier("failure.operation_id")?,
            attempt_id: reader.u32("failure.attempt_id")?,
        },
        retry: RetrySemantics {
            retryable: reader.bool("failure.retry.retryable")?,
            idempotent_replay: reader.bool("failure.retry.idempotent_replay")?,
            same_operation_id_required: reader.bool("failure.retry.same_operation_id_required")?,
        },
        first_seen_unix_millis: reader.u64("failure.first_seen_unix_millis")?,
        last_seen_unix_millis: reader.u64("failure.last_seen_unix_millis")?,
        occurrence_count: reader.u64("failure.occurrence_count")?,
        summary: reader.redacted_text("failure.summary")?,
    };
    reader.finish("failure")?;
    failure.validate_canonical()?;
    Ok(failure)
}

struct Reader<'a> {
    bytes: &'a [u8],
    position: usize,
}

impl<'a> Reader<'a> {
    const fn new(bytes: &'a [u8]) -> Self {
        Self { bytes, position: 0 }
    }

    fn remaining(&self) -> usize {
        self.bytes.len().saturating_sub(self.position)
    }

    fn u8(&mut self, field: &'static str) -> Result<u8, IncidentCodecError> {
        let bytes = self.take(1, field)?;
        bytes
            .first()
            .copied()
            .ok_or(IncidentCodecError::InvalidFieldLength {
                field,
                length: 1,
                remaining: self.remaining(),
            })
    }

    fn u16(&mut self, field: &'static str) -> Result<u16, IncidentCodecError> {
        let bytes = self.take(2, field)?;
        let array: [u8; 2] = bytes
            .try_into()
            .map_err(|_| IncidentCodecError::CounterOverflow)?;
        Ok(u16::from_be_bytes(array))
    }

    fn u32(&mut self, field: &'static str) -> Result<u32, IncidentCodecError> {
        let bytes = self.take(4, field)?;
        let array: [u8; 4] = bytes
            .try_into()
            .map_err(|_| IncidentCodecError::CounterOverflow)?;
        Ok(u32::from_be_bytes(array))
    }

    fn u64(&mut self, field: &'static str) -> Result<u64, IncidentCodecError> {
        let bytes = self.take(8, field)?;
        let array: [u8; 8] = bytes
            .try_into()
            .map_err(|_| IncidentCodecError::CounterOverflow)?;
        Ok(u64::from_be_bytes(array))
    }

    fn bool(&mut self, field: &'static str) -> Result<bool, IncidentCodecError> {
        let value = self.u8(field)?;
        match value {
            0 => Ok(false),
            1 => Ok(true),
            _ => Err(IncidentCodecError::InvalidBoolean { field, value }),
        }
    }

    fn digest(&mut self, field: &'static str) -> Result<Sha256Digest, IncidentCodecError> {
        let bytes = self.take(32, field)?;
        let array: [u8; 32] = bytes
            .try_into()
            .map_err(|_| IncidentCodecError::CounterOverflow)?;
        Ok(Sha256Digest::from_bytes(array))
    }

    fn identifier(&mut self, field: &'static str) -> Result<SafeIdentifier, IncidentCodecError> {
        let length = self.length(field, MAX_IDENTIFIER_BYTES)?;
        let bytes = self.take(length, field)?;
        let text =
            std::str::from_utf8(bytes).map_err(|_| IncidentCodecError::InvalidUtf8 { field })?;
        SafeIdentifier::from_canonical(text.to_owned(), field)
    }

    fn optional_identifier(
        &mut self,
        field: &'static str,
    ) -> Result<Option<SafeIdentifier>, IncidentCodecError> {
        let present = self.u8(field)?;
        match present {
            0 => Ok(None),
            1 => self.identifier(field).map(Some),
            _ => Err(IncidentCodecError::InvalidBoolean {
                field,
                value: present,
            }),
        }
    }

    fn redacted_text(&mut self, field: &'static str) -> Result<RedactedText, IncidentCodecError> {
        let length = self.length(field, MAX_TEXT_BYTES)?;
        let bytes = self.take(length, field)?;
        let text =
            std::str::from_utf8(bytes).map_err(|_| IncidentCodecError::InvalidUtf8 { field })?;
        RedactedText::from_canonical(text.to_owned(), field)
    }

    fn length(&mut self, field: &'static str, maximum: usize) -> Result<usize, IncidentCodecError> {
        let value = self.u32(field)?;
        let length =
            usize::try_from(value).map_err(|_| IncidentCodecError::InvalidFieldLength {
                field,
                length: usize::MAX,
                remaining: self.remaining(),
            })?;
        if length == 0 {
            return Err(IncidentCodecError::EmptyText { field });
        }
        if length > maximum {
            return Err(IncidentCodecError::FieldTooLong {
                field,
                length,
                maximum,
            });
        }
        Ok(length)
    }

    fn take(&mut self, length: usize, field: &'static str) -> Result<&'a [u8], IncidentCodecError> {
        let remaining = self.remaining();
        let end =
            self.position
                .checked_add(length)
                .ok_or(IncidentCodecError::InvalidFieldLength {
                    field,
                    length,
                    remaining,
                })?;
        let bytes =
            self.bytes
                .get(self.position..end)
                .ok_or(IncidentCodecError::InvalidFieldLength {
                    field,
                    length,
                    remaining,
                })?;
        self.position = end;
        Ok(bytes)
    }

    fn finish(&self, field: &'static str) -> Result<(), IncidentCodecError> {
        let remaining = self.remaining();
        if remaining == 0 {
            Ok(())
        } else {
            Err(IncidentCodecError::UnexpectedTrailingBytes { field, remaining })
        }
    }
}

fn read_header_u16(bytes: &[u8], offset: usize) -> Result<u16, IncidentCodecError> {
    let header = header_slice(bytes, offset, 2)?;
    read_slice_u16(header, 0)
}

fn read_header_u32(bytes: &[u8], offset: usize) -> Result<u32, IncidentCodecError> {
    let header = header_slice(bytes, offset, 4)?;
    read_slice_u32(header, 0)
}

fn read_header_u64(bytes: &[u8], offset: usize) -> Result<u64, IncidentCodecError> {
    let header = header_slice(bytes, offset, 8)?;
    read_slice_u64(header, 0)
}

fn header_slice(bytes: &[u8], offset: usize, length: usize) -> Result<&[u8], IncidentCodecError> {
    let end = offset
        .checked_add(length)
        .ok_or(IncidentCodecError::CounterOverflow)?;
    bytes.get(offset..end).ok_or(IncidentCodecError::Truncated {
        expected: end,
        actual: bytes.len(),
    })
}

fn read_slice_u16(bytes: &[u8], offset: usize) -> Result<u16, IncidentCodecError> {
    let end = offset
        .checked_add(2)
        .ok_or(IncidentCodecError::CounterOverflow)?;
    let slice = bytes
        .get(offset..end)
        .ok_or(IncidentCodecError::CounterOverflow)?;
    let array: [u8; 2] = slice
        .try_into()
        .map_err(|_| IncidentCodecError::CounterOverflow)?;
    Ok(u16::from_be_bytes(array))
}

fn read_slice_u32(bytes: &[u8], offset: usize) -> Result<u32, IncidentCodecError> {
    let end = offset
        .checked_add(4)
        .ok_or(IncidentCodecError::CounterOverflow)?;
    let slice = bytes
        .get(offset..end)
        .ok_or(IncidentCodecError::CounterOverflow)?;
    let array: [u8; 4] = slice
        .try_into()
        .map_err(|_| IncidentCodecError::CounterOverflow)?;
    Ok(u32::from_be_bytes(array))
}

fn read_slice_u64(bytes: &[u8], offset: usize) -> Result<u64, IncidentCodecError> {
    let end = offset
        .checked_add(8)
        .ok_or(IncidentCodecError::CounterOverflow)?;
    let slice = bytes
        .get(offset..end)
        .ok_or(IncidentCodecError::CounterOverflow)?;
    let array: [u8; 8] = slice
        .try_into()
        .map_err(|_| IncidentCodecError::CounterOverflow)?;
    Ok(u64::from_be_bytes(array))
}
