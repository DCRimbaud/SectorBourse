//! 独立保存尝试恢复 sidecar 的严格 schema-v1 值、编解码和状态迁移。
//!
//! 记录绑定回调与磁盘证据、尝试和记录哈希、候选 generation/manifest、活动根及线性生命周期。
//! 解码拒绝未知或缺失字段、非规范字节、非法枚举、哈希篡改和身份/阶段不一致；只有安全的终态
//! 墓碑可以重新允许写入。
//!
//! 本模块不写 sidecar、不执行 CAS、不访问 StateStore、游戏或 JNI，也不释放业务写入屏障。
//! 所有已结算状态的真实存档向量和真实映射行为在替换现有 sidecar 权威前仍须补齐。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use serde::Deserialize;
use sxb_canonical::CanonicalWriter;
use sxb_types::GenerationId;

use super::{error, StateStoreError, StateStoreErrorCode};

const SCHEMA_VERSION: u32 = 1;
const MAX_SOURCE_UTF16_CHARS: usize = 16_384;
const MAX_SOURCE_UTF8_BYTES: usize = 65_536;
const ZERO_HASH: &str = "0000000000000000000000000000000000000000000000000000000000000000";

/// 恢复-envelope 生命周期状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RecoveryRecordStateV1 {
    /// 活动尝试不包含 outer 结算证据。
    Active,
    /// Outer disk 证据持久化不包含决策。
    EvidencePersisted,
    /// 决策已持久化，可以继续结算。
    Settling,
    /// 终态墓碑。
    Tombstone,
}

impl RecoveryRecordStateV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Active => "ACTIVE",
            Self::EvidencePersisted => "EVIDENCE_PERSISTED",
            Self::Settling => "SETTLING",
            Self::Tombstone => "TOMBSTONE",
        }
    }

    fn parse(value: &str) -> Option<Self> {
        match value {
            "ACTIVE" => Some(Self::Active),
            "EVIDENCE_PERSISTED" => Some(Self::EvidencePersisted),
            "SETTLING" => Some(Self::Settling),
            "TOMBSTONE" => Some(Self::Tombstone),
            _ => None,
        }
    }
}

/// 候选存储进度。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SaveStorageProgressV1 {
    /// 尝试存在之前部分。
    Prepared,
    /// 候选部分暂存。
    PartsStaged,
    /// 根写入意图持久。
    RootWriteIntent,
    /// 根写入返回。
    RootWriteReturned,
    /// 候选根 已验证。
    RootVerified,
    /// 根写入/回读未知。
    RootUnknown,
}

impl SaveStorageProgressV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Prepared => "PREPARED",
            Self::PartsStaged => "PARTS_STAGED",
            Self::RootWriteIntent => "ROOT_WRITE_INTENT",
            Self::RootWriteReturned => "ROOT_WRITE_RETURNED",
            Self::RootVerified => "ROOT_VERIFIED",
            Self::RootUnknown => "ROOT_UNKNOWN",
        }
    }

    fn parse(value: &str) -> Option<Self> {
        match value {
            "PREPARED" => Some(Self::Prepared),
            "PARTS_STAGED" => Some(Self::PartsStaged),
            "ROOT_WRITE_INTENT" => Some(Self::RootWriteIntent),
            "ROOT_WRITE_RETURNED" => Some(Self::RootWriteReturned),
            "ROOT_VERIFIED" => Some(Self::RootVerified),
            "ROOT_UNKNOWN" => Some(Self::RootUnknown),
            _ => None,
        }
    }
}

/// 保存回调结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SaveCallbackOutcomeV1 {
    /// 尚未观察到回调。
    NotReported,
    /// 引擎报告回调成功。
    Succeeded,
    /// 引擎报告回调失败。
    Failed,
    /// 回调缺失或无法分类。
    Missing,
}

impl SaveCallbackOutcomeV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::NotReported => "NOT_REPORTED",
            Self::Succeeded => "SUCCEEDED",
            Self::Failed => "FAILED",
            Self::Missing => "MISSING",
        }
    }

    fn parse(value: &str) -> Option<Self> {
        match value {
            "NOT_REPORTED" => Some(Self::NotReported),
            "SUCCEEDED" => Some(Self::Succeeded),
            "FAILED" => Some(Self::Failed),
            "MISSING" => Some(Self::Missing),
            _ => None,
        }
    }
}

/// 保存尝试生命周期 phase。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SaveAttemptPhaseV1 {
    /// 写入冻结之前回调分类。
    Frozen,
    /// Success 回调已观察。
    CallbackSucceeded,
    /// 失败回调已观察。
    CallbackFailed,
    /// 回调缺失或 unclassifiable。
    Unknown,
    /// 外部证据已选择 safe 决策。
    Adjudicated,
    /// 证据是 unsafe 且恢复是 mandatory。
    RecoveryRequired,
}

impl SaveAttemptPhaseV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Frozen => "FROZEN",
            Self::CallbackSucceeded => "CALLBACK_SUCCEEDED",
            Self::CallbackFailed => "CALLBACK_FAILED",
            Self::Unknown => "UNKNOWN",
            Self::Adjudicated => "ADJUDICATED",
            Self::RecoveryRequired => "RECOVERY_REQUIRED",
        }
    }

    fn parse(value: &str) -> Option<Self> {
        match value {
            "FROZEN" => Some(Self::Frozen),
            "CALLBACK_SUCCEEDED" => Some(Self::CallbackSucceeded),
            "CALLBACK_FAILED" => Some(Self::CallbackFailed),
            "UNKNOWN" => Some(Self::Unknown),
            "ADJUDICATED" => Some(Self::Adjudicated),
            "RECOVERY_REQUIRED" => Some(Self::RecoveryRequired),
            _ => None,
        }
    }
}

/// Disk-证据分类。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SaveDiskEvidenceKindV1 {
    /// 候选根 完整。
    CandidateComplete,
    /// Old 根完整。
    OldRootComplete,
    /// Old 根完整带有 orphan 候选部分。
    OrphanCandidate,
    /// Mixed 证据。
    Mixed,
    /// Truncated 证据。
    Truncated,
}

impl SaveDiskEvidenceKindV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::CandidateComplete => "CANDIDATE_COMPLETE",
            Self::OldRootComplete => "OLD_ROOT_COMPLETE",
            Self::OrphanCandidate => "ORPHAN_CANDIDATE",
            Self::Mixed => "MIXED",
            Self::Truncated => "TRUNCATED",
        }
    }

    fn parse(value: &str) -> Option<Self> {
        match value {
            "CANDIDATE_COMPLETE" => Some(Self::CandidateComplete),
            "OLD_ROOT_COMPLETE" => Some(Self::OldRootComplete),
            "ORPHAN_CANDIDATE" => Some(Self::OrphanCandidate),
            "MIXED" => Some(Self::Mixed),
            "TRUNCATED" => Some(Self::Truncated),
            _ => None,
        }
    }
}

/// 下一个-load adjudication 决策。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SaveAdjudicationDecisionV1 {
    /// Adopt 完整候选。
    Adopt,
    /// 重放从 old 根。
    Replay,
    /// Discard 候选。
    Discard,
    /// 保持业务写入冻结。
    RecoveryRequired,
}

impl SaveAdjudicationDecisionV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Adopt => "ADOPT",
            Self::Replay => "REPLAY",
            Self::Discard => "DISCARD",
            Self::RecoveryRequired => "RECOVERY_REQUIRED",
        }
    }

    fn parse(value: &str) -> Option<Self> {
        match value {
            "ADOPT" => Some(Self::Adopt),
            "REPLAY" => Some(Self::Replay),
            "DISCARD" => Some(Self::Discard),
            "RECOVERY_REQUIRED" => Some(Self::RecoveryRequired),
            _ => None,
        }
    }

    const fn is_safe(self) -> bool {
        !matches!(self, Self::RecoveryRequired)
    }
}

/// 保存写入模式。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SaveWriteModeV1 {
    /// Ordinary 保存超过当前 branch。
    Ordinary,
    /// Copy-style 保存为。
    SaveAs,
}

impl SaveWriteModeV1 {
    const fn persisted_name(self) -> &'static str {
        match self {
            Self::Ordinary => "ORDINARY",
            Self::SaveAs => "SAVE_AS",
        }
    }

    fn parse(value: &str) -> Option<Self> {
        match value {
            "ORDINARY" => Some(Self::Ordinary),
            "SAVE_AS" => Some(Self::SaveAs),
            _ => None,
        }
    }
}

/// 回调证据内嵌在 尝试快照。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SaveCallbackEvidenceV1 {
    outcome: SaveCallbackOutcomeV1,
    detail_code: Option<String>,
    evidence_hash: String,
}

impl SaveCallbackEvidenceV1 {
    /// 返回回调结果。
    #[must_use]
    pub const fn outcome(&self) -> SaveCallbackOutcomeV1 {
        self.outcome
    }

    /// 返回可选 detail 代码。
    #[must_use]
    pub fn detail_code(&self) -> Option<&str> {
        self.detail_code.as_deref()
    }

    /// 返回小写回调证据哈希。
    #[must_use]
    pub fn evidence_hash(&self) -> &str {
        &self.evidence_hash
    }
}

/// 外部 disk 证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SaveDiskEvidenceV1 {
    attempt_id: String,
    kind: SaveDiskEvidenceKindV1,
    observed_root_commit_id: Option<String>,
    opening_basis_id: Option<String>,
    evidence_code: Option<String>,
    evidence_hash: String,
}

impl SaveDiskEvidenceV1 {
    /// 构建证据用于完整候选根。
    ///
    /// # 错误
    ///
    /// 返回身份或 字段错误当 任意标识符或 哈希是 无效。
    pub fn candidate_complete(
        attempt_id: String,
        observed_root_commit_id: String,
        opening_basis_id: String,
    ) -> Result<Self, StateStoreError> {
        Self::with_root(
            SaveDiskEvidenceKindV1::CandidateComplete,
            attempt_id,
            observed_root_commit_id,
            opening_basis_id,
        )
    }

    /// 构建证据用于完整先前根。
    ///
    /// # 错误
    ///
    /// 返回身份或 字段错误当 任意标识符或 哈希是 无效。
    pub fn old_root_complete(
        attempt_id: String,
        observed_root_commit_id: String,
        opening_basis_id: String,
    ) -> Result<Self, StateStoreError> {
        Self::with_root(
            SaveDiskEvidenceKindV1::OldRootComplete,
            attempt_id,
            observed_root_commit_id,
            opening_basis_id,
        )
    }

    /// 构建证据用于完整先前根带有 orphan 候选部分。
    ///
    /// # 错误
    ///
    /// 返回身份或 字段错误当 任意标识符或 哈希是 无效。
    pub fn orphan_candidate(
        attempt_id: String,
        observed_root_commit_id: String,
        opening_basis_id: String,
    ) -> Result<Self, StateStoreError> {
        Self::with_root(
            SaveDiskEvidenceKindV1::OrphanCandidate,
            attempt_id,
            observed_root_commit_id,
            opening_basis_id,
        )
    }

    /// 返回尝试身份。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回 disk 证据种类。
    #[must_use]
    pub const fn kind(&self) -> SaveDiskEvidenceKindV1 {
        self.kind
    }

    /// 返回可选已观察根 身份。
    #[must_use]
    pub fn observed_root_commit_id(&self) -> Option<&str> {
        self.observed_root_commit_id.as_deref()
    }

    /// 返回可选已观察期初基准。
    #[must_use]
    pub fn opening_basis_id(&self) -> Option<&str> {
        self.opening_basis_id.as_deref()
    }

    /// 返回可选证据代码。
    #[must_use]
    pub fn evidence_code(&self) -> Option<&str> {
        self.evidence_code.as_deref()
    }

    /// 返回小写 disk 证据哈希。
    #[must_use]
    pub fn evidence_hash(&self) -> &str {
        &self.evidence_hash
    }

    fn with_root(
        kind: SaveDiskEvidenceKindV1,
        attempt_id: String,
        observed_root_commit_id: String,
        opening_basis_id: String,
    ) -> Result<Self, StateStoreError> {
        let mut evidence = Self {
            attempt_id: require_identifier(attempt_id, "disk_attempt_id", 128)?,
            kind,
            observed_root_commit_id: Some(require_prefixed_hash(
                observed_root_commit_id,
                "observed_root_commit_id",
            )?),
            opening_basis_id: Some(require_identifier(
                opening_basis_id,
                "disk_opening_basis_id",
                64,
            )?),
            evidence_code: None,
            evidence_hash: String::new(),
        };
        evidence.evidence_hash = compute_disk_hash(&evidence)?;
        Ok(evidence)
    }
}

/// 完整地已校验独立保存尝试恢复记录。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SaveAttemptRecoveryRecordV1 {
    schema_version: u32,
    record_version: u32,
    record_state: RecoveryRecordStateV1,
    storage_progress: SaveStorageProgressV1,
    session_nonce: String,
    ordinal: u64,
    attempt_id: String,
    lineage_id: String,
    opening_basis_id: String,
    old_root_commit_id: Option<String>,
    candidate_root_commit_id: String,
    phase: SaveAttemptPhaseV1,
    callback: SaveCallbackEvidenceV1,
    diagnostic_code: Option<String>,
    candidate_generation_id: GenerationId,
    candidate_manifest_sha256: String,
    write_mode: SaveWriteModeV1,
    disk_evidence: Option<SaveDiskEvidenceV1>,
    decision: Option<SaveAdjudicationDecisionV1>,
    attempt_hash: String,
    record_hash: String,
}

impl SaveAttemptRecoveryRecordV1 {
    /// 返回 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        self.schema_version
    }

    /// 返回正 记录版本。
    #[must_use]
    pub const fn record_version(&self) -> u32 {
        self.record_version
    }

    /// 返回记录生命周期状态。
    #[must_use]
    pub const fn record_state(&self) -> RecoveryRecordStateV1 {
        self.record_state
    }

    /// 返回存储进度。
    #[must_use]
    pub const fn storage_progress(&self) -> SaveStorageProgressV1 {
        self.storage_progress
    }

    /// 返回确定性尝试身份。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回正尝试 ordinal。
    #[must_use]
    pub const fn ordinal(&self) -> u64 {
        self.ordinal
    }

    /// 返回回调证据保留由 尝试快照。
    #[must_use]
    pub const fn callback(&self) -> &SaveCallbackEvidenceV1 {
        &self.callback
    }

    /// 返回 campaign lineage 身份。
    #[must_use]
    pub fn lineage_id(&self) -> &str {
        &self.lineage_id
    }

    /// 返回期初基准身份。
    #[must_use]
    pub fn opening_basis_id(&self) -> &str {
        &self.opening_basis_id
    }

    /// 返回可选先前活动根 身份。
    #[must_use]
    pub fn old_root_commit_id(&self) -> Option<&str> {
        self.old_root_commit_id.as_deref()
    }

    /// 返回候选活动根 身份。
    #[must_use]
    pub fn candidate_root_commit_id(&self) -> &str {
        &self.candidate_root_commit_id
    }

    /// 返回尝试 phase。
    #[must_use]
    pub const fn phase(&self) -> SaveAttemptPhaseV1 {
        self.phase
    }

    /// 返回尝试哈希。
    #[must_use]
    pub fn attempt_hash(&self) -> &str {
        &self.attempt_hash
    }

    /// 返回记录哈希。
    #[must_use]
    pub fn record_hash(&self) -> &str {
        &self.record_hash
    }

    /// 返回候选代。
    #[must_use]
    pub const fn candidate_generation_id(&self) -> GenerationId {
        self.candidate_generation_id
    }

    /// 返回候选清单哈希。
    #[must_use]
    pub fn candidate_manifest_sha256(&self) -> &str {
        &self.candidate_manifest_sha256
    }

    /// 返回持久化 disk 证据, 当存在。
    #[must_use]
    pub fn disk_evidence(&self) -> Option<&SaveDiskEvidenceV1> {
        self.disk_evidence.as_ref()
    }

    /// 返回持久化 adjudication 决策, 当存在。
    #[must_use]
    pub const fn decision(&self) -> Option<SaveAdjudicationDecisionV1> {
        self.decision
    }

    /// 返回后续尝试是否仅允许扫描。
    #[must_use]
    pub const fn writes_allowed(&self) -> bool {
        matches!(self.record_state, RecoveryRecordStateV1::Tombstone)
            && matches!(
                self.decision,
                Some(
                    SaveAdjudicationDecisionV1::Adopt
                        | SaveAdjudicationDecisionV1::Replay
                        | SaveAdjudicationDecisionV1::Discard
                )
            )
    }

    /// 推进候选存储进度并递增记录版本。
    ///
    /// # 错误
    ///
    /// 对墓碑记录或非前进式存储迁移返回字段错误。
    pub fn with_storage_progress(
        &self,
        next: SaveStorageProgressV1,
    ) -> Result<Self, StateStoreError> {
        if self.record_state == RecoveryRecordStateV1::Tombstone {
            return Err(field_error(
                "tombstone record cannot change storage progress",
            ));
        }
        if !is_allowed_storage_transition(self.storage_progress, next) {
            return Err(field_error(
                "storage progress cannot move to the requested state",
            ));
        }
        let mut next_record = self.clone();
        next_record.record_version = next_record_version(self.record_version)?;
        next_record.storage_progress = next;
        next_record.refresh_hashes()
    }

    /// 持久化外部证据，并把 ACTIVE 推进到 EVIDENCE_PERSISTED。
    ///
    /// # 错误
    ///
    /// 返回无效-字段/身份错误当来源状态或证据 coupling 是无效。
    pub fn with_evidence(&self, evidence: SaveDiskEvidenceV1) -> Result<Self, StateStoreError> {
        if self.record_state != RecoveryRecordStateV1::Active {
            return Err(field_error("evidence may only be persisted from ACTIVE"));
        }
        if evidence.attempt_id != self.attempt_id {
            return Err(identity_error("disk evidence belongs to another attempt"));
        }
        let mut next = self.clone();
        next.record_version = next_record_version(next.record_version)?;
        next.record_state = RecoveryRecordStateV1::EvidencePersisted;
        next.disk_evidence = Some(evidence);
        next.decision = None;
        next.refresh_hashes()
    }

    /// 记录决策且推进 EVIDENCE_PERSISTED 到 SETTLING。
    ///
    /// # 错误
    ///
    /// 返回无效-字段错误用于来源状态或不受支持证据/决策 coupling。
    pub fn with_decision(
        &self,
        decision: SaveAdjudicationDecisionV1,
    ) -> Result<Self, StateStoreError> {
        if self.record_state != RecoveryRecordStateV1::EvidencePersisted {
            return Err(field_error(
                "a decision may only be recorded from EVIDENCE_PERSISTED",
            ));
        }
        let mut next = self.clone();
        next.record_version = next_record_version(next.record_version)?;
        next.record_state = RecoveryRecordStateV1::Settling;
        next.decision = Some(decision);
        next.refresh_hashes()
    }

    /// Marks safe SETTLING 记录为终态墓碑。
    ///
    /// # 错误
    ///
    /// 来源不是 SETTLING，或携带 RECOVERY_REQUIRED 时，返回字段错误。
    pub fn mark_tombstone(&self) -> Result<Self, StateStoreError> {
        if self.record_state != RecoveryRecordStateV1::Settling {
            return Err(field_error("only a settling record may become a tombstone"));
        }
        if !self
            .decision
            .is_some_and(SaveAdjudicationDecisionV1::is_safe)
        {
            return Err(field_error(
                "recovery-required decision cannot become a tombstone",
            ));
        }
        let mut next = self.clone();
        next.record_version = next_record_version(next.record_version)?;
        next.record_state = RecoveryRecordStateV1::Tombstone;
        next.refresh_hashes()
    }

    /// 验证该此记录 describes 一个 concrete 候选清单且活动根。
    ///
    /// # 错误
    ///
    /// 返回身份错误当清单, 根, 代, 尝试, lineage, 或期初
    /// 基准不同从 此记录。
    pub fn validate_against_candidate(
        &self,
        manifest: &crate::GenerationManifest,
        root: &crate::RootEnvelope,
    ) -> Result<(), StateStoreError> {
        if self.candidate_generation_id != manifest.generation_id() {
            return Err(identity_error("candidate generation mismatch"));
        }
        if self.candidate_manifest_sha256 != manifest.manifest_sha256() {
            return Err(identity_error("candidate manifest hash mismatch"));
        }
        if self.attempt_id != manifest.save_attempt_id() {
            return Err(identity_error(
                "candidate manifest belongs to another attempt",
            ));
        }
        if self.lineage_id != root.metadata().lineage_id() {
            return Err(identity_error("candidate root lineage mismatch"));
        }
        if root.metadata().opening_basis_id() != Some(self.opening_basis_id.as_str()) {
            return Err(identity_error("candidate root opening basis mismatch"));
        }
        if root.terminal().is_some() || root.active_generation() != Some(manifest) {
            return Err(identity_error(
                "candidate root is not the active generation",
            ));
        }
        if root.root_commit_id().value() != self.candidate_root_commit_id {
            return Err(identity_error("candidate root commit mismatch"));
        }
        Ok(())
    }

    fn refresh_hashes(mut self) -> Result<Self, StateStoreError> {
        validate_record(&self)?;
        self.attempt_hash = compute_attempt_hash(&self)?;
        self.record_hash = compute_record_hash(&self)?;
        Ok(self)
    }

    /// 仅供 crate 内测试构造带已成功回调证据的活动记录。
    #[cfg(test)]
    pub(crate) fn with_test_succeeded_callback(mut self) -> Result<Self, StateStoreError> {
        self.phase = SaveAttemptPhaseV1::CallbackSucceeded;
        self.callback.outcome = SaveCallbackOutcomeV1::Succeeded;
        self.callback.detail_code = None;
        self.callback.evidence_hash = compute_callback_hash(&self.callback)?;
        self.refresh_hashes()
    }
}

/// 编码一个记录为精确规范 JSON。
#[must_use]
pub fn encode_save_attempt_recovery(record: &SaveAttemptRecoveryRecordV1) -> String {
    let mut json = String::with_capacity(1536);
    json.push('{');
    append_u32(&mut json, "schema_version", record.schema_version, true);
    append_u32(&mut json, "record_version", record.record_version, false);
    append_str(
        &mut json,
        "record_state",
        record.record_state.persisted_name(),
        false,
    );
    append_str(
        &mut json,
        "storage_progress",
        record.storage_progress.persisted_name(),
        false,
    );
    append_str(&mut json, "session_nonce", &record.session_nonce, false);
    append_u64(&mut json, "ordinal", record.ordinal, false);
    append_str(&mut json, "attempt_id", &record.attempt_id, false);
    append_str(&mut json, "lineage_id", &record.lineage_id, false);
    append_str(
        &mut json,
        "opening_basis_id",
        &record.opening_basis_id,
        false,
    );
    append_optional_str(
        &mut json,
        "old_root_commit_id",
        record.old_root_commit_id.as_deref(),
        false,
    );
    append_str(
        &mut json,
        "candidate_root_commit_id",
        &record.candidate_root_commit_id,
        false,
    );
    append_str(&mut json, "phase", record.phase.persisted_name(), false);
    append_key(&mut json, "callback", false);
    append_callback(&mut json, &record.callback);
    append_optional_str(
        &mut json,
        "diagnostic_code",
        record.diagnostic_code.as_deref(),
        false,
    );
    append_str(
        &mut json,
        "candidate_generation_id",
        &record.candidate_generation_id.to_string(),
        false,
    );
    append_str(
        &mut json,
        "candidate_manifest_sha256",
        &record.candidate_manifest_sha256,
        false,
    );
    append_str(
        &mut json,
        "write_mode",
        record.write_mode.persisted_name(),
        false,
    );
    append_key(&mut json, "disk_evidence", false);
    match &record.disk_evidence {
        Some(disk) => append_disk(&mut json, disk),
        None => json.push_str("null"),
    }
    append_optional_str(
        &mut json,
        "decision",
        record
            .decision
            .map(SaveAdjudicationDecisionV1::persisted_name),
        false,
    );
    append_str(&mut json, "attempt_hash", &record.attempt_hash, false);
    append_str(&mut json, "record_hash", &record.record_hash, false);
    json.push('}');
    json
}

/// 解码且 验证一个精确规范恢复记录。
pub fn decode_save_attempt_recovery(
    source: &str,
) -> Result<SaveAttemptRecoveryRecordV1, StateStoreError> {
    validate_source_bounds(source)?;
    let dto: RecordDto = serde_json::from_str(source).map_err(|failure| {
        error(
            StateStoreErrorCode::InvalidJson,
            format!("save-attempt recovery JSON decoding failed: {failure}"),
        )
    })?;
    if dto.schema_version != SCHEMA_VERSION {
        return Err(field_error("unsupported recovery schema version"));
    }
    if dto.record_version < 1 {
        return Err(field_error("record_version must be positive"));
    }
    let record_state = RecoveryRecordStateV1::parse(&dto.record_state)
        .ok_or_else(|| field_error("unsupported record_state"))?;
    let storage_progress = SaveStorageProgressV1::parse(&dto.storage_progress)
        .ok_or_else(|| field_error("unsupported storage_progress"))?;
    let phase =
        SaveAttemptPhaseV1::parse(&dto.phase).ok_or_else(|| field_error("unsupported phase"))?;
    let write_mode = SaveWriteModeV1::parse(&dto.write_mode)
        .ok_or_else(|| field_error("unsupported write_mode"))?;
    let callback = decode_callback(dto.callback)?;
    let disk_evidence = dto.disk_evidence.map(decode_disk).transpose()?;
    let decision = dto
        .decision
        .as_deref()
        .map(|value| {
            SaveAdjudicationDecisionV1::parse(value)
                .ok_or_else(|| field_error("unsupported decision"))
        })
        .transpose()?;
    let candidate_generation_id = GenerationId::parse(&dto.candidate_generation_id)
        .map_err(|_| field_error("invalid candidate_generation_id"))?;
    let ordinal = u64::try_from(dto.ordinal)
        .map_err(|_| field_error("ordinal must be a positive Java long"))?;
    if ordinal < 1 {
        return Err(field_error("ordinal must be positive"));
    }
    let session_nonce = require_identifier(dto.session_nonce, "session_nonce", 64)?;
    let expected_attempt_id = format!("sxb-save-{session_nonce}-{ordinal:020}");
    if dto.attempt_id != expected_attempt_id {
        return Err(identity_error(
            "attempt_id does not match session_nonce and ordinal",
        ));
    }
    let lineage_id = require_identifier(dto.lineage_id, "lineage_id", 64)?;
    let opening_basis_id = require_identifier(dto.opening_basis_id, "opening_basis_id", 64)?;
    let old_root_commit_id = dto
        .old_root_commit_id
        .map(|value| require_prefixed_hash(value, "old_root_commit_id"))
        .transpose()?;
    let candidate_root_commit_id =
        require_prefixed_hash(dto.candidate_root_commit_id, "candidate_root_commit_id")?;
    if old_root_commit_id.as_ref() == Some(&candidate_root_commit_id) {
        return Err(identity_error("candidate root must differ from old root"));
    }
    let diagnostic_code = dto
        .diagnostic_code
        .map(|value| require_identifier(value, "diagnostic_code", 96))
        .transpose()?;
    if candidate_generation_id.to_string() == "0000000000" {
        return Err(identity_error("candidate generation must be at least one"));
    }
    let candidate_manifest_sha256 =
        require_prefixed_hash(dto.candidate_manifest_sha256, "candidate_manifest_sha256")?;
    require_nonzero_prefixed_hash(&candidate_manifest_sha256, "candidate_manifest_sha256")?;

    let mut record = SaveAttemptRecoveryRecordV1 {
        schema_version: dto.schema_version,
        record_version: dto.record_version,
        record_state,
        storage_progress,
        session_nonce,
        ordinal,
        attempt_id: dto.attempt_id,
        lineage_id,
        opening_basis_id,
        old_root_commit_id,
        candidate_root_commit_id,
        phase,
        callback,
        diagnostic_code,
        candidate_generation_id,
        candidate_manifest_sha256,
        write_mode,
        disk_evidence,
        decision,
        attempt_hash: String::new(),
        record_hash: String::new(),
    };
    validate_record(&record)?;
    let attempt_hash = compute_attempt_hash(&record)?;
    if attempt_hash != dto.attempt_hash {
        return Err(hash_error("attempt_hash mismatch"));
    }
    record.attempt_hash = attempt_hash;
    let record_hash = compute_record_hash(&record)?;
    if record_hash != dto.record_hash {
        return Err(hash_error("record_hash mismatch"));
    }
    record.record_hash = record_hash;
    if encode_save_attempt_recovery(&record) != source {
        return Err(hash_error("recovery record is not canonical JSON"));
    }
    Ok(record)
}

fn validate_record(record: &SaveAttemptRecoveryRecordV1) -> Result<(), StateStoreError> {
    validate_callback(&record.callback)?;
    if let Some(disk) = &record.disk_evidence {
        validate_disk(disk)?;
        if disk.attempt_id != record.attempt_id {
            return Err(identity_error("disk evidence belongs to another attempt"));
        }
    }
    match record.phase {
        SaveAttemptPhaseV1::Frozen => {
            require_callback(record, SaveCallbackOutcomeV1::NotReported)?;
            require_unsettled(record)?;
        }
        SaveAttemptPhaseV1::CallbackSucceeded => {
            require_callback(record, SaveCallbackOutcomeV1::Succeeded)?;
            require_unsettled(record)?;
        }
        SaveAttemptPhaseV1::CallbackFailed => {
            require_callback(record, SaveCallbackOutcomeV1::Failed)?;
            require_unsettled(record)?;
        }
        SaveAttemptPhaseV1::Unknown => {
            require_callback(record, SaveCallbackOutcomeV1::Missing)?;
            require_unsettled(record)?;
        }
        SaveAttemptPhaseV1::Adjudicated => validate_adjudicated(record)?,
        SaveAttemptPhaseV1::RecoveryRequired => {
            if record.decision != Some(SaveAdjudicationDecisionV1::RecoveryRequired)
                || record.diagnostic_code.is_none()
            {
                return Err(field_error(
                    "recovery-required phase needs decision and diagnostic",
                ));
            }
        }
    }
    if let Some(decision) = record.decision {
        validate_decision_evidence(record, decision)?;
    }
    match record.record_state {
        RecoveryRecordStateV1::Active => {
            if record.disk_evidence.is_some() || record.decision.is_some() {
                return Err(field_error(
                    "active record cannot contain outer settlement data",
                ));
            }
        }
        RecoveryRecordStateV1::EvidencePersisted => {
            if record.disk_evidence.is_none() || record.decision.is_some() {
                return Err(field_error(
                    "evidence-persisted record needs evidence and no decision",
                ));
            }
        }
        RecoveryRecordStateV1::Settling => {
            if record.decision.is_none() {
                return Err(field_error("settling record requires decision"));
            }
        }
        RecoveryRecordStateV1::Tombstone => {
            if !record
                .decision
                .is_some_and(SaveAdjudicationDecisionV1::is_safe)
            {
                return Err(field_error(
                    "tombstone requires a safe non-recovery decision",
                ));
            }
        }
    }
    if record.write_mode == SaveWriteModeV1::SaveAs && record.old_root_commit_id.is_none() {
        return Err(field_error("Save As requires a prior root"));
    }
    Ok(())
}

fn validate_callback(callback: &SaveCallbackEvidenceV1) -> Result<(), StateStoreError> {
    let requires_detail = matches!(
        callback.outcome,
        SaveCallbackOutcomeV1::Failed | SaveCallbackOutcomeV1::Missing
    );
    if requires_detail != callback.detail_code.is_some() {
        return Err(field_error("callback outcome has an invalid detail code"));
    }
    let expected = crate::save_attempt_recovery::compute_callback_hash(callback)?;
    if expected != callback.evidence_hash {
        return Err(hash_error("callback evidence hash mismatch"));
    }
    Ok(())
}

fn validate_disk(disk: &SaveDiskEvidenceV1) -> Result<(), StateStoreError> {
    let root_required = matches!(
        disk.kind,
        SaveDiskEvidenceKindV1::CandidateComplete
            | SaveDiskEvidenceKindV1::OldRootComplete
            | SaveDiskEvidenceKindV1::OrphanCandidate
    );
    if root_required && (disk.observed_root_commit_id.is_none() || disk.opening_basis_id.is_none())
    {
        return Err(field_error(
            "disk evidence kind has missing root or opening basis",
        ));
    }
    let expected = compute_disk_hash(disk)?;
    if expected != disk.evidence_hash {
        return Err(hash_error("disk evidence hash mismatch"));
    }
    Ok(())
}

fn require_callback(
    record: &SaveAttemptRecoveryRecordV1,
    outcome: SaveCallbackOutcomeV1,
) -> Result<(), StateStoreError> {
    if record.callback.outcome != outcome {
        return Err(field_error("phase and callback evidence disagree"));
    }
    Ok(())
}

fn require_unsettled(record: &SaveAttemptRecoveryRecordV1) -> Result<(), StateStoreError> {
    if record.diagnostic_code.is_some() {
        return Err(field_error(
            "unsettled attempt cannot contain adjudication diagnostic",
        ));
    }
    Ok(())
}

fn validate_adjudicated(record: &SaveAttemptRecoveryRecordV1) -> Result<(), StateStoreError> {
    if record.disk_evidence.is_none() {
        return Err(field_error("adjudicated attempt requires disk evidence"));
    }
    let decision = record
        .decision
        .ok_or_else(|| field_error("adjudicated attempt requires decision"))?;
    if decision == SaveAdjudicationDecisionV1::RecoveryRequired {
        return Err(field_error("adjudicated attempt needs a safe decision"));
    }
    Ok(())
}

fn validate_decision_evidence(
    record: &SaveAttemptRecoveryRecordV1,
    decision: SaveAdjudicationDecisionV1,
) -> Result<(), StateStoreError> {
    if decision == SaveAdjudicationDecisionV1::RecoveryRequired {
        return Ok(());
    }
    let disk = record
        .disk_evidence
        .as_ref()
        .ok_or_else(|| field_error("safe decision requires disk evidence"))?;
    if disk.opening_basis_id.as_deref() != Some(record.opening_basis_id.as_str()) {
        return Err(identity_error("adjudicated evidence changed opening basis"));
    }
    match decision {
        SaveAdjudicationDecisionV1::Adopt => {
            if disk.kind != SaveDiskEvidenceKindV1::CandidateComplete
                || disk.observed_root_commit_id.as_deref()
                    != Some(record.candidate_root_commit_id.as_str())
            {
                return Err(identity_error(
                    "adopt decision requires complete candidate root",
                ));
            }
        }
        SaveAdjudicationDecisionV1::Replay => {
            validate_old_root_decision_evidence(record, disk)?;
            if record.callback.outcome != SaveCallbackOutcomeV1::Succeeded {
                return Err(field_error("replay decision requires a succeeded callback"));
            }
        }
        SaveAdjudicationDecisionV1::Discard => {
            if record.callback.outcome == SaveCallbackOutcomeV1::Succeeded {
                return Err(field_error(
                    "discard decision requires an unsuccessful callback",
                ));
            }
            validate_old_root_decision_evidence(record, disk)?;
        }
        SaveAdjudicationDecisionV1::RecoveryRequired => {}
    }
    if record.phase == SaveAttemptPhaseV1::Adjudicated
        && !matches!(
            record.record_state,
            RecoveryRecordStateV1::Settling | RecoveryRecordStateV1::Tombstone
        )
    {
        return Err(field_error(
            "settled attempt requires settling or tombstone state",
        ));
    }
    Ok(())
}

fn validate_old_root_decision_evidence(
    record: &SaveAttemptRecoveryRecordV1,
    disk: &SaveDiskEvidenceV1,
) -> Result<(), StateStoreError> {
    let old_root_evidence = matches!(
        disk.kind,
        SaveDiskEvidenceKindV1::OldRootComplete | SaveDiskEvidenceKindV1::OrphanCandidate
    );
    if !old_root_evidence
        || record.old_root_commit_id.is_none()
        || disk.observed_root_commit_id.as_deref() != record.old_root_commit_id.as_deref()
    {
        return Err(identity_error(
            "replay or discard requires complete old root",
        ));
    }
    Ok(())
}

fn compute_callback_hash(callback: &SaveCallbackEvidenceV1) -> Result<String, StateStoreError> {
    let mut writer = canonical_writer("SXB_SAVE_CALLBACK_EVIDENCE_V1")?;
    canonical_text(&mut writer, callback.outcome.persisted_name())?;
    canonical_optional(&mut writer, callback.detail_code.as_deref())?;
    Ok(writer.finish_hex())
}

fn compute_disk_hash(disk: &SaveDiskEvidenceV1) -> Result<String, StateStoreError> {
    let mut writer = canonical_writer("SXB_SAVE_DISK_EVIDENCE_V1")?;
    canonical_text(&mut writer, &disk.attempt_id)?;
    canonical_text(&mut writer, disk.kind.persisted_name())?;
    canonical_optional_root(&mut writer, disk.observed_root_commit_id.as_deref())?;
    canonical_optional(&mut writer, disk.opening_basis_id.as_deref())?;
    canonical_optional(&mut writer, disk.evidence_code.as_deref())?;
    Ok(writer.finish_hex())
}

fn compute_attempt_hash(record: &SaveAttemptRecoveryRecordV1) -> Result<String, StateStoreError> {
    let snapshot_consumes_outer_data = matches!(
        record.phase,
        SaveAttemptPhaseV1::Adjudicated | SaveAttemptPhaseV1::RecoveryRequired
    );
    let mut writer = canonical_writer("SXB_SAVE_ATTEMPT_V1")?;
    canonical_text(&mut writer, &record.session_nonce)?;
    canonical_text(&mut writer, &record.ordinal.to_string())?;
    canonical_text(&mut writer, &record.lineage_id)?;
    canonical_text(&mut writer, &record.opening_basis_id)?;
    canonical_optional_root(&mut writer, record.old_root_commit_id.as_deref())?;
    canonical_text(&mut writer, &record.candidate_root_commit_id)?;
    canonical_text(&mut writer, record.phase.persisted_name())?;
    canonical_text(&mut writer, &record.callback.evidence_hash)?;
    match if snapshot_consumes_outer_data {
        record.disk_evidence.as_ref()
    } else {
        None
    } {
        Some(disk) => {
            canonical_text(&mut writer, "disk")?;
            canonical_text(&mut writer, &disk.evidence_hash)?;
        }
        None => canonical_text(&mut writer, "no-disk")?,
    }
    canonical_text(
        &mut writer,
        if snapshot_consumes_outer_data {
            record
                .decision
                .map(SaveAdjudicationDecisionV1::persisted_name)
                .unwrap_or("no-decision")
        } else {
            "no-decision"
        },
    )?;
    canonical_optional(
        &mut writer,
        if snapshot_consumes_outer_data {
            record.diagnostic_code.as_deref()
        } else {
            None
        },
    )?;
    Ok(writer.finish_hex())
}

fn compute_record_hash(record: &SaveAttemptRecoveryRecordV1) -> Result<String, StateStoreError> {
    let mut writer = canonical_writer("SXB_SAVE_ATTEMPT_RECOVERY_RECORD_V1")?;
    canonical_text(&mut writer, &record.schema_version.to_string())?;
    canonical_text(&mut writer, &record.record_version.to_string())?;
    canonical_text(&mut writer, record.record_state.persisted_name())?;
    canonical_text(&mut writer, record.storage_progress.persisted_name())?;
    canonical_text(&mut writer, &record.session_nonce)?;
    canonical_text(&mut writer, &record.ordinal.to_string())?;
    canonical_text(&mut writer, &record.attempt_id)?;
    canonical_text(&mut writer, &record.lineage_id)?;
    canonical_text(&mut writer, &record.opening_basis_id)?;
    canonical_optional_root(&mut writer, record.old_root_commit_id.as_deref())?;
    canonical_text(&mut writer, &record.candidate_root_commit_id)?;
    canonical_text(&mut writer, record.phase.persisted_name())?;
    canonical_text(&mut writer, record.callback.outcome.persisted_name())?;
    canonical_optional(&mut writer, record.callback.detail_code.as_deref())?;
    canonical_text(&mut writer, &record.callback.evidence_hash)?;
    canonical_optional(&mut writer, record.diagnostic_code.as_deref())?;
    canonical_text(&mut writer, &record.candidate_generation_id.to_string())?;
    canonical_text(&mut writer, &record.candidate_manifest_sha256)?;
    canonical_text(&mut writer, record.write_mode.persisted_name())?;
    match &record.disk_evidence {
        Some(disk) => {
            canonical_text(&mut writer, "disk")?;
            canonical_text(&mut writer, &disk.attempt_id)?;
            canonical_text(&mut writer, disk.kind.persisted_name())?;
            canonical_optional_root(&mut writer, disk.observed_root_commit_id.as_deref())?;
            canonical_optional(&mut writer, disk.opening_basis_id.as_deref())?;
            canonical_optional(&mut writer, disk.evidence_code.as_deref())?;
            canonical_text(&mut writer, &disk.evidence_hash)?;
        }
        None => canonical_text(&mut writer, "no-disk")?,
    }
    canonical_text(
        &mut writer,
        record
            .decision
            .map(SaveAdjudicationDecisionV1::persisted_name)
            .unwrap_or("no-decision"),
    )?;
    canonical_text(&mut writer, &record.attempt_hash)?;
    Ok(writer.finish_hex())
}

fn canonical_writer(domain: &str) -> Result<CanonicalWriter, StateStoreError> {
    CanonicalWriter::new(domain).map_err(|failure| field_error(failure.to_string()))
}

fn canonical_text(writer: &mut CanonicalWriter, value: &str) -> Result<(), StateStoreError> {
    writer
        .text(value)
        .map_err(|failure| field_error(failure.to_string()))
}

fn canonical_optional(
    writer: &mut CanonicalWriter,
    value: Option<&str>,
) -> Result<(), StateStoreError> {
    canonical_text(writer, if value.is_some() { "present" } else { "absent" })?;
    if let Some(value) = value {
        canonical_text(writer, value)?;
    }
    Ok(())
}

fn canonical_optional_root(
    writer: &mut CanonicalWriter,
    value: Option<&str>,
) -> Result<(), StateStoreError> {
    canonical_optional(writer, value)
}

fn decode_callback(dto: CallbackDto) -> Result<SaveCallbackEvidenceV1, StateStoreError> {
    let outcome = SaveCallbackOutcomeV1::parse(&dto.outcome)
        .ok_or_else(|| field_error("unsupported callback outcome"))?;
    let detail_code = dto
        .detail_code
        .map(|value| require_identifier(value, "callback_detail_code", 96))
        .transpose()?;
    let evidence_hash = require_hash(dto.evidence_hash, "callback_evidence_hash")?;
    let callback = SaveCallbackEvidenceV1 {
        outcome,
        detail_code,
        evidence_hash,
    };
    validate_callback(&callback)?;
    Ok(callback)
}

fn decode_disk(dto: DiskDto) -> Result<SaveDiskEvidenceV1, StateStoreError> {
    let attempt_id = require_identifier(dto.attempt_id, "disk_attempt_id", 128)?;
    let kind = SaveDiskEvidenceKindV1::parse(&dto.kind)
        .ok_or_else(|| field_error("unsupported disk evidence kind"))?;
    let observed_root_commit_id = dto
        .observed_root_commit_id
        .map(|value| require_prefixed_hash(value, "observed_root_commit_id"))
        .transpose()?;
    let opening_basis_id = dto
        .opening_basis_id
        .map(|value| require_identifier(value, "disk_opening_basis_id", 64))
        .transpose()?;
    let evidence_code = dto
        .evidence_code
        .map(|value| require_identifier(value, "disk_evidence_code", 96))
        .transpose()?;
    let evidence_hash = require_hash(dto.evidence_hash, "disk_evidence_hash")?;
    let disk = SaveDiskEvidenceV1 {
        attempt_id,
        kind,
        observed_root_commit_id,
        opening_basis_id,
        evidence_code,
        evidence_hash,
    };
    validate_disk(&disk)?;
    Ok(disk)
}

fn append_callback(json: &mut String, callback: &SaveCallbackEvidenceV1) {
    json.push('{');
    append_str(json, "outcome", callback.outcome.persisted_name(), true);
    append_optional_str(json, "detail_code", callback.detail_code.as_deref(), false);
    append_str(json, "evidence_hash", &callback.evidence_hash, false);
    json.push('}');
}

fn append_disk(json: &mut String, disk: &SaveDiskEvidenceV1) {
    json.push('{');
    append_str(json, "attempt_id", &disk.attempt_id, true);
    append_str(json, "kind", disk.kind.persisted_name(), false);
    append_optional_str(
        json,
        "observed_root_commit_id",
        disk.observed_root_commit_id.as_deref(),
        false,
    );
    append_optional_str(
        json,
        "opening_basis_id",
        disk.opening_basis_id.as_deref(),
        false,
    );
    append_optional_str(json, "evidence_code", disk.evidence_code.as_deref(), false);
    append_str(json, "evidence_hash", &disk.evidence_hash, false);
    json.push('}');
}

fn append_str(json: &mut String, key: &str, value: &str, first: bool) {
    append_key(json, key, first);
    append_json_string(json, value);
}

fn append_optional_str(json: &mut String, key: &str, value: Option<&str>, first: bool) {
    append_key(json, key, first);
    match value {
        Some(value) => append_json_string(json, value),
        None => json.push_str("null"),
    }
}

fn append_u32(json: &mut String, key: &str, value: u32, first: bool) {
    append_key(json, key, first);
    json.push_str(&value.to_string());
}

fn append_u64(json: &mut String, key: &str, value: u64, first: bool) {
    append_key(json, key, first);
    json.push_str(&value.to_string());
}

fn append_key(json: &mut String, key: &str, first: bool) {
    if !first {
        json.push(',');
    }
    append_json_string(json, key);
    json.push(':');
}

fn append_json_string(json: &mut String, value: &str) {
    json.push('"');
    for character in value.chars() {
        match character {
            '"' => json.push_str("\\\""),
            '\\' => json.push_str("\\\\"),
            '\u{08}' => json.push_str("\\b"),
            '\u{0c}' => json.push_str("\\f"),
            '\n' => json.push_str("\\n"),
            '\r' => json.push_str("\\r"),
            '\t' => json.push_str("\\t"),
            '\u{00}'..='\u{1f}' => {
                json.push_str(&format!("\\u{:04x}", u32::from(character)));
            }
            _ => json.push(character),
        }
    }
    json.push('"');
}

fn validate_source_bounds(source: &str) -> Result<(), StateStoreError> {
    if source.encode_utf16().count() > MAX_SOURCE_UTF16_CHARS
        || source.len() > MAX_SOURCE_UTF8_BYTES
        || source.starts_with('\u{feff}')
    {
        return Err(field_error("save-attempt recovery source exceeds bounds"));
    }
    Ok(())
}

fn next_record_version(current: u32) -> Result<u32, StateStoreError> {
    current
        .checked_add(1)
        .ok_or_else(|| field_error("record version exhausted"))
}

fn is_allowed_storage_transition(
    current: SaveStorageProgressV1,
    next: SaveStorageProgressV1,
) -> bool {
    matches!(
        (current, next),
        (
            SaveStorageProgressV1::Prepared,
            SaveStorageProgressV1::PartsStaged
        ) | (
            SaveStorageProgressV1::PartsStaged,
            SaveStorageProgressV1::RootWriteIntent
        ) | (
            SaveStorageProgressV1::RootWriteIntent,
            SaveStorageProgressV1::RootWriteReturned | SaveStorageProgressV1::RootUnknown
        ) | (
            SaveStorageProgressV1::RootWriteReturned,
            SaveStorageProgressV1::RootVerified | SaveStorageProgressV1::RootUnknown
        ) | (
            SaveStorageProgressV1::RootUnknown,
            SaveStorageProgressV1::RootVerified
        )
    )
}

fn require_identifier(
    value: String,
    label: &str,
    maximum: usize,
) -> Result<String, StateStoreError> {
    if value.is_empty()
        || value.len() > maximum
        || !value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
    {
        return Err(identity_error(format!(
            "{label} must be visible ASCII without spaces"
        )));
    }
    Ok(value)
}

fn require_hash(value: String, label: &str) -> Result<String, StateStoreError> {
    if value.len() != 64 || !value.bytes().all(is_lower_hex) {
        return Err(hash_error(format!("{label} must be lower-case SHA-256")));
    }
    Ok(value)
}

fn require_prefixed_hash(value: String, label: &str) -> Result<String, StateStoreError> {
    let Some(hash) = value.strip_prefix("sha256:") else {
        return Err(hash_error(format!("{label} must use sha256: prefix")));
    };
    require_hash(hash.to_owned(), label)?;
    Ok(value)
}

fn require_nonzero_prefixed_hash(value: &str, label: &str) -> Result<(), StateStoreError> {
    let hash = value
        .strip_prefix("sha256:")
        .ok_or_else(|| hash_error(format!("{label} must use sha256: prefix")))?;
    if hash == ZERO_HASH {
        return Err(hash_error(format!("{label} cannot be all zero")));
    }
    Ok(())
}

fn is_lower_hex(byte: u8) -> bool {
    byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte)
}

fn field_error(diagnostic: impl Into<String>) -> StateStoreError {
    error(StateStoreErrorCode::InvalidField, diagnostic)
}

fn identity_error(diagnostic: impl Into<String>) -> StateStoreError {
    error(StateStoreErrorCode::InvalidIdentity, diagnostic)
}

fn hash_error(diagnostic: impl Into<String>) -> StateStoreError {
    error(StateStoreErrorCode::InvalidHash, diagnostic)
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct RecordDto {
    schema_version: u32,
    record_version: u32,
    record_state: String,
    storage_progress: String,
    session_nonce: String,
    ordinal: i64,
    attempt_id: String,
    lineage_id: String,
    opening_basis_id: String,
    old_root_commit_id: Option<String>,
    candidate_root_commit_id: String,
    phase: String,
    callback: CallbackDto,
    diagnostic_code: Option<String>,
    candidate_generation_id: String,
    candidate_manifest_sha256: String,
    write_mode: String,
    disk_evidence: Option<DiskDto>,
    decision: Option<String>,
    attempt_hash: String,
    record_hash: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct CallbackDto {
    outcome: String,
    detail_code: Option<String>,
    evidence_hash: String,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct DiskDto {
    attempt_id: String,
    kind: String,
    observed_root_commit_id: Option<String>,
    opening_basis_id: Option<String>,
    evidence_code: Option<String>,
    evidence_hash: String,
}

#[cfg(test)]
mod tests {
    use super::*;

    const JSON: &str = include_str!("../../../fixtures/save/save-attempt-recovery-v1.json");
    const VERIFIED_JSON: &str =
        include_str!("../../../fixtures/save/save-attempt-recovery-verified-v1.json");
    const TOMBSTONE_JSON: &str =
        include_str!("../../../fixtures/save/save-attempt-recovery-tombstone-v1.json");
    const VALUES: &str = include_str!("../../../fixtures/save/save-attempt-recovery-v1.properties");

    #[test]
    fn active_record_matches_java_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let values = parse_values(VALUES);
        let source = JSON.trim_end_matches(['\r', '\n']);
        let record = decode_save_attempt_recovery(source)?;
        assert_eq!(record.attempt_id(), required(&values, "AttemptId")?);
        assert_eq!(record.attempt_hash(), required(&values, "AttemptHash")?);
        assert_eq!(record.record_hash(), required(&values, "RecordHash")?);
        assert_eq!(
            record.candidate_generation_id().to_string(),
            required(&values, "CandidateGenerationId")?
        );
        assert_eq!(
            record.callback.evidence_hash(),
            required(&values, "CallbackHash")?
        );
        assert_eq!(encode_save_attempt_recovery(&record), source);
        Ok(())
    }

    #[test]
    fn rejects_noncanonical_unknown_and_hash_tampering() {
        let source = JSON.trim_end_matches(['\r', '\n']);
        assert!(decode_save_attempt_recovery(&format!(" {source}")).is_err());
        let duplicate = source.replacen(
            "\"schema_version\":1",
            "\"schema_version\":1,\"schema_version\":1",
            1,
        );
        assert!(decode_save_attempt_recovery(&duplicate).is_err());
        let tampered = source.replacen(
            "0579228f48b76b52dcd248deb8dadb87ba081386cfc525bbf86ee47362822025",
            "1579228f48b76b52dcd248deb8dadb87ba081386cfc525bbf86ee47362822025",
            1,
        );
        assert!(decode_save_attempt_recovery(&tampered).is_err());
        let wrong_hash = source.replacen(
            "b870ffa2ce75a8aae5267c7f63a4ae0805b61133a6637d5daa977c39d7f6ee9b",
            "c870ffa2ce75a8aae5267c7f63a4ae0805b61133a6637d5daa977c39d7f6ee9b",
            1,
        );
        assert!(decode_save_attempt_recovery(&wrong_hash).is_err());
    }

    #[test]
    fn storage_progress_transitions_match_java_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let values = parse_values(VALUES);
        let record = decode_save_attempt_recovery(JSON.trim_end_matches(['\r', '\n']))?;
        let verified = record
            .with_storage_progress(SaveStorageProgressV1::PartsStaged)?
            .with_storage_progress(SaveStorageProgressV1::RootWriteIntent)?
            .with_storage_progress(SaveStorageProgressV1::RootWriteReturned)?
            .with_storage_progress(SaveStorageProgressV1::RootVerified)?;
        assert_eq!(
            verified.record_version().to_string(),
            required(&values, "VerifiedRecordVersion")?
        );
        assert_eq!(
            verified.record_hash(),
            required(&values, "VerifiedRecordHash")?
        );
        assert_eq!(
            encode_save_attempt_recovery(&verified),
            VERIFIED_JSON.trim_end_matches(['\r', '\n'])
        );
        Ok(())
    }

    #[test]
    fn evidence_decision_tombstone_match_java_fixture() -> Result<(), Box<dyn std::error::Error>> {
        let values = parse_values(VALUES);
        let record = decode_save_attempt_recovery(JSON.trim_end_matches(['\r', '\n']))?;
        let mut evidence = SaveDiskEvidenceV1 {
            attempt_id: record.attempt_id.clone(),
            kind: SaveDiskEvidenceKindV1::CandidateComplete,
            observed_root_commit_id: Some(record.candidate_root_commit_id.clone()),
            opening_basis_id: Some(record.opening_basis_id.clone()),
            evidence_code: None,
            evidence_hash: String::new(),
        };
        evidence.evidence_hash = compute_disk_hash(&evidence)?;
        assert_eq!(
            evidence.evidence_hash,
            required(&values, "DiskEvidenceHash")?
        );
        let tombstone = record
            .with_evidence(evidence)?
            .with_decision(SaveAdjudicationDecisionV1::Adopt)?
            .mark_tombstone()?;
        assert_eq!(
            tombstone.record_version().to_string(),
            required(&values, "TombstoneRecordVersion")?
        );
        assert_eq!(
            tombstone.record_hash(),
            required(&values, "TombstoneRecordHash")?
        );
        assert!(tombstone.writes_allowed());
        assert_eq!(
            encode_save_attempt_recovery(&tombstone),
            TOMBSTONE_JSON.trim_end_matches(['\r', '\n'])
        );
        Ok(())
    }

    #[test]
    fn rejects_illegal_state_transitions() -> Result<(), Box<dyn std::error::Error>> {
        let record = decode_save_attempt_recovery(JSON.trim_end_matches(['\r', '\n']))?;
        assert!(record
            .with_storage_progress(SaveStorageProgressV1::RootVerified)
            .is_err());
        assert!(record.mark_tombstone().is_err());
        assert!(record
            .with_decision(SaveAdjudicationDecisionV1::Adopt)
            .is_err());
        Ok(())
    }

    fn parse_values(source: &str) -> std::collections::BTreeMap<String, String> {
        source
            .lines()
            .filter_map(|line| line.split_once('='))
            .map(|(key, value)| (key.to_owned(), value.to_owned()))
            .collect()
    }

    fn required<'a>(
        values: &'a std::collections::BTreeMap<String, String>,
        key: &str,
    ) -> Result<&'a str, Box<dyn std::error::Error>> {
        values
            .get(key)
            .map(String::as_str)
            .ok_or_else(|| format!("missing fixture key: {key}").into())
    }
}
