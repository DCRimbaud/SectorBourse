//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/confirmation.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   从已通过预检的只读预览签发稳定确认令牌，并在调用方显式确认时重算原始输入、校验证据摘要并发布不可变迁移交接结果。
//!
//! 边界与不变量：
//!   确认只接受来自原始不可变输入的完整重建；令牌按输入顺序绑定全部键值 bytes 的聚合摘要，任何摘要、顺序、阻断、冲突、不支持项或不完整重建均失败闭合。结果不写 StateStore、磁盘、JNI 或 live runtime，也不补默认值。
//!
//! 失败语义：
//!   预览类别错误、重建未就绪和令牌不匹配均返回稳定错误码及对应诊断切片；失败时不构造任何半完成的交接对象。
//!
//! 线程与生命周期：
//!   全部类型为普通值类型，无共享可变状态、后台任务或外部资源生命周期。
//!
//! 已知风险：
//!   令牌与交接身份只保证当前确认契约版本内的确定性；改变摘要域、令牌格式或确认前置条件时必须修订契约版本。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use crate::model::{LegacyFinding, LegacyImportPreview, LegacyIssueCode, LegacySnapshotInput};
use crate::reconstruction::{
    reconstruct, LegacyReconstruction, LegacyReconstructionGap, LegacyReconstructionStatus,
};
use serde::Serialize;
use sha2::{Digest, Sha256};
use std::fmt::{Display, Formatter};

const CONFIRMATION_SCHEMA_VERSION: u32 = 1;
const TOKEN_HASH_DOMAIN_V1: &[u8] = b"SXB_LEGACY_SNAPSHOT_IMPORT_CONFIRMATION_TOKEN_V1\0";
const HANDOFF_HASH_DOMAIN_V1: &[u8] = b"SXB_LEGACY_SNAPSHOT_IMPORT_HANDOFF_V1\0";

/// 绑定当前原始输入证据摘要的稳定确认令牌。
#[derive(Clone, Debug, Eq, Hash, PartialEq, Serialize)]
pub struct LegacyConfirmationToken {
    schema_version: u32,
    evidence_sha256: String,
    token_sha256: String,
}

impl LegacyConfirmationToken {
    /// 仅从通过只读预检且满足确认前提的预览签发确定性令牌。
    pub fn from_preview(preview: &LegacyImportPreview) -> Result<Self, LegacyConfirmationError> {
        if let Some(code) = preview_block_code(preview) {
            return Err(error_from_preview(preview, code));
        }
        let evidence_sha256 = preview.evidence().aggregate_sha256().to_owned();
        let token_sha256 = derive_token_sha256(&evidence_sha256);
        Ok(Self {
            schema_version: CONFIRMATION_SCHEMA_VERSION,
            evidence_sha256,
            token_sha256,
        })
    }

    /// 返回确认令牌契约版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回令牌绑定的原始输入聚合摘要。
    #[must_use]
    pub fn evidence_sha256(&self) -> &str {
        &self.evidence_sha256
    }

    /// 返回按确认契约版本和证据摘要派生的稳定令牌摘要。
    #[must_use]
    pub fn token_sha256(&self) -> &str {
        &self.token_sha256
    }

    /// 仅测试构建可用：从逐字段变异值构造令牌以验证确认绑定拒绝语义。
    #[cfg(test)]
    pub(crate) fn test_from_fields(
        schema_version: u32,
        evidence_sha256: String,
        token_sha256: String,
    ) -> Self {
        Self {
            schema_version,
            evidence_sha256,
            token_sha256,
        }
    }
}

impl Display for LegacyConfirmationToken {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.token_sha256)
    }
}

/// 显式确认失败使用的稳定原因码。
#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum LegacyConfirmationErrorCode {
    /// 预览未通过校验，且不存在更具体的冲突或不支持项。
    PreviewBlocked,
    /// 预览包含未解决冲突。
    PreviewConflict,
    /// 预览包含已识别但不支持的格式或版本。
    PreviewUnsupported,
    /// 预览通过但根或六域尚未全部完成强类型重建。
    ReconstructionNotReady,
    /// 调用方令牌与当前输入证据摘要或重算令牌不一致。
    ConfirmationTokenMismatch,
}

impl LegacyConfirmationErrorCode {
    /// 返回稳定大写字符串。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::PreviewBlocked => "PREVIEW_BLOCKED",
            Self::PreviewConflict => "PREVIEW_CONFLICT",
            Self::PreviewUnsupported => "PREVIEW_UNSUPPORTED",
            Self::ReconstructionNotReady => "RECONSTRUCTION_NOT_READY",
            Self::ConfirmationTokenMismatch => "CONFIRMATION_TOKEN_MISMATCH",
        }
    }
}

impl Display for LegacyConfirmationErrorCode {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(self.as_str())
    }
}

#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
struct LegacyConfirmationDiagnostics {
    missing: Vec<LegacyFinding>,
    conflicts: Vec<LegacyFinding>,
    rejections: Vec<LegacyFinding>,
    out_of_scope: Vec<LegacyFinding>,
    gaps: Vec<LegacyReconstructionGap>,
}

/// 显式确认或令牌签发失败时保留的稳定错误与诊断。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyConfirmationError {
    code: LegacyConfirmationErrorCode,
    message: &'static str,
    actual_evidence_sha256: String,
    expected_evidence_sha256: Option<String>,
    reconstruction_status: Option<LegacyReconstructionStatus>,
    diagnostics: Box<LegacyConfirmationDiagnostics>,
}

impl LegacyConfirmationError {
    /// 返回稳定失败原因码。
    #[must_use]
    pub const fn code(&self) -> LegacyConfirmationErrorCode {
        self.code
    }

    /// 返回当前契约说明。
    #[must_use]
    pub const fn message(&self) -> &'static str {
        self.message
    }

    /// 返回失败输入当前派生出的聚合证据摘要。
    #[must_use]
    pub fn actual_evidence_sha256(&self) -> &str {
        &self.actual_evidence_sha256
    }

    /// 返回调用方令牌绑定的聚合证据摘要；签发令牌阶段无此值。
    #[must_use]
    pub fn expected_evidence_sha256(&self) -> Option<&str> {
        self.expected_evidence_sha256.as_deref()
    }

    /// 返回确认阶段重新派生的重建状态；令牌签发阶段无此值。
    #[must_use]
    pub const fn reconstruction_status(&self) -> Option<LegacyReconstructionStatus> {
        self.reconstruction_status
    }

    /// 返回预览缺项诊断。
    #[must_use]
    pub fn missing(&self) -> &[LegacyFinding] {
        &self.diagnostics.missing
    }

    /// 返回预览冲突诊断。
    #[must_use]
    pub fn conflicts(&self) -> &[LegacyFinding] {
        &self.diagnostics.conflicts
    }

    /// 返回预览拒绝诊断。
    #[must_use]
    pub fn rejections(&self) -> &[LegacyFinding] {
        &self.diagnostics.rejections
    }

    /// 返回保留在证据中的越界键诊断。
    #[must_use]
    pub fn out_of_scope(&self) -> &[LegacyFinding] {
        &self.diagnostics.out_of_scope
    }

    /// 返回重建缺口；令牌签发阶段为空。
    #[must_use]
    pub fn gaps(&self) -> &[LegacyReconstructionGap] {
        &self.diagnostics.gaps
    }
}

impl Display for LegacyConfirmationError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.code, self.message)
    }
}

impl std::error::Error for LegacyConfirmationError {}

/// 显式确认后发布的不可变、确定性迁移交接结果。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
pub struct LegacyMigrationHandoff {
    schema_version: u32,
    confirmation_token: LegacyConfirmationToken,
    evidence_sha256: String,
    handoff_sha256: String,
    reconstruction: LegacyReconstruction,
}

impl LegacyMigrationHandoff {
    /// 返回交接结果契约版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回本次确认使用的稳定令牌。
    #[must_use]
    pub const fn confirmation_token(&self) -> &LegacyConfirmationToken {
        &self.confirmation_token
    }

    /// 返回交接结果绑定的原始输入聚合证据摘要。
    #[must_use]
    pub fn evidence_sha256(&self) -> &str {
        &self.evidence_sha256
    }

    /// 返回由证据摘要与确认令牌派生的稳定交接身份，可用作幂等身份。
    #[must_use]
    pub fn handoff_sha256(&self) -> &str {
        &self.handoff_sha256
    }

    /// 返回本次确认重新派生的完整只读重建结果。
    #[must_use]
    pub const fn reconstruction(&self) -> &LegacyReconstruction {
        &self.reconstruction
    }

    /// 消费交接对象并返回既有重建结果。
    #[must_use]
    pub fn into_reconstruction(self) -> LegacyReconstruction {
        self.reconstruction
    }
}

/// 基于原始不可变输入重算预览与重建，并在令牌与当前证据完全一致时生成迁移交接结果。
///
/// 该函数只读取调用方输入并执行纯 Rust 校验与重建，不修改输入、不写 StateStore、磁盘、JNI 或 live runtime。
pub fn confirm(
    input: &LegacySnapshotInput,
    token: &LegacyConfirmationToken,
) -> Result<LegacyMigrationHandoff, LegacyConfirmationError> {
    // 只信任原始输入；reconstruct 会重新执行 preview，调用方持有的旧预览不参与确认。
    let reconstruction = reconstruct(input);
    let preview = reconstruction.preview();
    if let Some(code) = preview_block_code(preview) {
        return Err(error_from_reconstruction(&reconstruction, token, code));
    }

    let evidence_sha256 = preview.evidence().aggregate_sha256().to_owned();
    let expected_token_sha256 = derive_token_sha256(&evidence_sha256);
    if token.schema_version != CONFIRMATION_SCHEMA_VERSION
        || token.evidence_sha256 != evidence_sha256
        || token.token_sha256 != expected_token_sha256
    {
        return Err(error_from_reconstruction(
            &reconstruction,
            token,
            LegacyConfirmationErrorCode::ConfirmationTokenMismatch,
        ));
    }

    if !reconstruction.is_ready_for_confirmation() {
        return Err(error_from_reconstruction(
            &reconstruction,
            token,
            LegacyConfirmationErrorCode::ReconstructionNotReady,
        ));
    }

    let handoff_sha256 = derive_handoff_sha256(&token.token_sha256, &evidence_sha256);
    Ok(LegacyMigrationHandoff {
        schema_version: CONFIRMATION_SCHEMA_VERSION,
        confirmation_token: token.clone(),
        evidence_sha256,
        handoff_sha256,
        reconstruction,
    })
}

fn preview_block_code(preview: &LegacyImportPreview) -> Option<LegacyConfirmationErrorCode> {
    if preview
        .rejections()
        .iter()
        .any(|finding| finding.code() == LegacyIssueCode::Unsupported)
    {
        return Some(LegacyConfirmationErrorCode::PreviewUnsupported);
    }
    if !preview.conflicts().is_empty() {
        return Some(LegacyConfirmationErrorCode::PreviewConflict);
    }
    if !preview.missing().is_empty()
        || !preview.rejections().is_empty()
        || !preview.is_validated_preview()
        || !preview.needs_confirmation()
    {
        return Some(LegacyConfirmationErrorCode::PreviewBlocked);
    }
    None
}

fn message_for(
    code: LegacyConfirmationErrorCode,
    reconstruction_status: Option<LegacyReconstructionStatus>,
) -> &'static str {
    match code {
        LegacyConfirmationErrorCode::PreviewBlocked => {
            "预览未通过只读校验，不能签发确认令牌或生成迁移交接结果。"
        }
        LegacyConfirmationErrorCode::PreviewConflict => {
            "预览包含未解决冲突，不能签发确认令牌或生成迁移交接结果。"
        }
        LegacyConfirmationErrorCode::PreviewUnsupported => {
            "预览包含不支持的格式或版本，不能签发确认令牌或生成迁移交接结果。"
        }
        LegacyConfirmationErrorCode::ReconstructionNotReady => {
            if matches!(
                reconstruction_status,
                Some(LegacyReconstructionStatus::Blocked)
            ) {
                "重建状态为 BLOCKED，不能生成迁移交接结果。"
            } else {
                "根与六域尚未全部完成强类型重建，不能生成迁移交接结果。"
            }
        }
        LegacyConfirmationErrorCode::ConfirmationTokenMismatch => {
            "调用方确认令牌与当前输入证据摘要不一致。"
        }
    }
}

fn error_from_preview(
    preview: &LegacyImportPreview,
    code: LegacyConfirmationErrorCode,
) -> LegacyConfirmationError {
    LegacyConfirmationError {
        code,
        message: message_for(code, None),
        actual_evidence_sha256: preview.evidence().aggregate_sha256().to_owned(),
        expected_evidence_sha256: None,
        reconstruction_status: None,
        diagnostics: Box::new(LegacyConfirmationDiagnostics {
            missing: preview.missing().to_vec(),
            conflicts: preview.conflicts().to_vec(),
            rejections: preview.rejections().to_vec(),
            out_of_scope: preview.out_of_scope().to_vec(),
            gaps: Vec::new(),
        }),
    }
}

fn error_from_reconstruction(
    reconstruction: &LegacyReconstruction,
    token: &LegacyConfirmationToken,
    code: LegacyConfirmationErrorCode,
) -> LegacyConfirmationError {
    let preview = reconstruction.preview();
    let reconstruction_status = Some(reconstruction.status());
    LegacyConfirmationError {
        code,
        message: message_for(code, reconstruction_status),
        actual_evidence_sha256: preview.evidence().aggregate_sha256().to_owned(),
        expected_evidence_sha256: Some(token.evidence_sha256.clone()),
        reconstruction_status,
        diagnostics: Box::new(LegacyConfirmationDiagnostics {
            missing: preview.missing().to_vec(),
            conflicts: preview.conflicts().to_vec(),
            rejections: preview.rejections().to_vec(),
            out_of_scope: preview.out_of_scope().to_vec(),
            gaps: reconstruction.gaps().to_vec(),
        }),
    }
}

fn derive_token_sha256(evidence_sha256: &str) -> String {
    let mut digest = Sha256::new();
    digest.update(TOKEN_HASH_DOMAIN_V1);
    digest.update(evidence_sha256.as_bytes());
    prefixed_digest(digest.finalize())
}

fn derive_handoff_sha256(token_sha256: &str, evidence_sha256: &str) -> String {
    let mut digest = Sha256::new();
    digest.update(HANDOFF_HASH_DOMAIN_V1);
    digest.update(token_sha256.as_bytes());
    digest.update([0]);
    digest.update(evidence_sha256.as_bytes());
    prefixed_digest(digest.finalize())
}

fn prefixed_digest(digest: impl AsRef<[u8]>) -> String {
    let mut output = String::with_capacity(71);
    output.push_str("sha256:");
    for byte in digest.as_ref() {
        use std::fmt::Write as _;
        let _ = write!(&mut output, "{byte:02x}");
    }
    output
}
