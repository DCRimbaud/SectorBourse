//! 独立保存尝试 sidecar 的显式比较并设置结算协议。
//!
//! 结算先校验当前记录、活动根关系、精确下一状态和稳定回读；过期请求不得写入。写入或回读失败
//! 必须恢复精确旧文本，无法证明恢复时返回写锁定；只有安全终态墓碑允许继续业务写入。
//!
//! 调用方必须串行化所有 sidecar 写入并提供已验证活动根。本模块不拥有游戏映射、进程锁、Save
//! 回调或 JNI，也不修改根、generation part、恢复文本或账本；跨进程 CAS 与崩溃恢复仍未验证。
//!
//! 最近修改：2026-12-05 22:00:30 +08:00

use super::publication_save_attempt::SAVE_ATTEMPT_SIDECAR_KEY;
use super::root::{RootCommitId, RootEnvelope};
use super::save_attempt_recovery::{
    decode_save_attempt_recovery, encode_save_attempt_recovery, RecoveryRecordStateV1,
    SaveAdjudicationDecisionV1, SaveAttemptPhaseV1, SaveAttemptRecoveryRecordV1,
    SaveCallbackOutcomeV1, SaveStorageProgressV1,
};
use super::{error, StateStoreErrorCode};
use super::{require_identifier, PublicationTextStoreV1, StateStoreError};

const READ_FAILURE: &str = "SXB-SAVE-ATTEMPT-READ";
const MISSING_FAILURE: &str = "SXB-SAVE-ATTEMPT-MISSING";
const IDENTITY_FAILURE: &str = "SXB-SAVE-ATTEMPT-IDENTITY";
const ROOT_FAILURE: &str = "SXB-SAVE-ATTEMPT-ROOT";
const CAS_FAILURE: &str = "SXB-SAVE-ATTEMPT-CAS";
const TRANSITION_FAILURE: &str = "SXB-SAVE-ATTEMPT-TRANSITION";
const SCHEMA_FAILURE: &str = "SXB-SAVE-ATTEMPT-SCHEMA";
const SETTLE_WRITE_FAILURE: &str = "SXB-SAVE-ATTEMPT-SETTLE-WRITE";
const SETTLE_READ_FAILURE: &str = "SXB-SAVE-ATTEMPT-SETTLE-READ";

/// 结果类别用于一个显式保存尝试 sidecar 结算。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SaveAttemptSettlementStatusV1 {
    /// 请求的记录曾已写入且读取 back 恰好。
    Applied,
    /// 请求的记录此前已经精确持久化。
    Replayed,
    /// 预期的记录版本、哈希、尝试身份或根已不再匹配存储。
    CasConflict,
    /// sidecar 键是缺失。
    NoRecord,
    /// 已保存或请求的记录失败 schema, 迁移, 或根校验。
    ValidationRejected,
    /// 写入失败，且先前记录已精确恢复。
    StorageFailed,
    /// 写入状态或回滚安全性无法证明，业务写入必须保持关闭。
    WriteLocked,
}

/// 不可变 compare-且-set 请求用于一个保存尝试 sidecar 迁移。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SaveAttemptSettlementRequestV1 {
    attempt_id: String,
    expected_record_version: u32,
    expected_record_hash: String,
    expected_root_commit_id: RootCommitId,
    next_record: SaveAttemptRecoveryRecordV1,
}

impl SaveAttemptSettlementRequestV1 {
    /// 创建一个显式结算请求。
    ///
    /// # 错误
    ///
    /// 返回身份或字段错误如果尝试身份, 版本, bare 记录哈希, 或
    /// 根身份无效。使用公开记录迁移构造请求的调用方，必须先由记录编解码器验证下一记录。
    pub fn new(
        attempt_id: String,
        expected_record_version: u32,
        expected_record_hash: String,
        expected_root_commit_id: RootCommitId,
        next_record: SaveAttemptRecoveryRecordV1,
    ) -> Result<Self, StateStoreError> {
        if expected_record_version == 0 {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "expected_record_version must be positive",
            ));
        }
        Ok(Self {
            attempt_id: require_identifier(attempt_id, "attempt_id", 128)?,
            expected_record_version,
            expected_record_hash: require_bare_sha256(
                expected_record_hash,
                "expected_record_hash",
            )?,
            expected_root_commit_id,
            next_record,
        })
    }

    /// 返回预期尝试身份。
    #[must_use]
    pub fn attempt_id(&self) -> &str {
        &self.attempt_id
    }

    /// 返回预期正 记录版本。
    #[must_use]
    pub const fn expected_record_version(&self) -> u32 {
        self.expected_record_version
    }

    /// 返回预期 bare 小写记录哈希。
    #[must_use]
    pub fn expected_record_hash(&self) -> &str {
        &self.expected_record_hash
    }

    /// 返回预期活动根提交身份。
    #[must_use]
    pub const fn expected_root_commit_id(&self) -> &RootCommitId {
        &self.expected_root_commit_id
    }

    /// 返回精确提议的下一记录。
    #[must_use]
    pub const fn next_record(&self) -> &SaveAttemptRecoveryRecordV1 {
        &self.next_record
    }
}

/// 不可变结果的一个显式保存尝试 sidecar 结算。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct SaveAttemptSettlementResultV1 {
    status: SaveAttemptSettlementStatusV1,
    current_record: Option<SaveAttemptRecoveryRecordV1>,
    diagnostic_code: Option<String>,
    writes_allowed: bool,
}

impl SaveAttemptSettlementResultV1 {
    /// 返回结算状态。
    #[must_use]
    pub const fn status(&self) -> SaveAttemptSettlementStatusV1 {
        self.status
    }

    /// 返回记录已观察之后操作, 当可用。
    #[must_use]
    pub fn current_record(&self) -> Option<&SaveAttemptRecoveryRecordV1> {
        self.current_record.as_ref()
    }

    /// 返回稳定诊断代码, 当操作失败或 conflicted。
    #[must_use]
    pub fn diagnostic_code(&self) -> Option<&str> {
        self.diagnostic_code.as_deref()
    }

    /// 判断已观察记录是否释放业务写入。
    #[must_use]
    pub const fn writes_allowed(&self) -> bool {
        self.writes_allowed
    }
}

/// Executor 用于一个保存尝试 sidecar compare-且-set 迁移。
pub struct SaveAttemptSettlementCasV1;

impl SaveAttemptSettlementCasV1 {
    /// 执行一个结算 against 活动根且调用方持有文本存储。
    ///
    /// # Arguments
    ///
    /// `store` 必须为 serialized 由调用方带有每个 other writer 的保存尝试键。
    /// `root` 必须为已经已校验活动根已选择由当前 load。
    ///
    /// # 错误
    ///
    /// 本函数把未分类存储失败转换为结构化的 `WriteLocked` 结果，而不是继续传播。
    /// 除已应用或精确重放的安全墓碑外，调用方必须让每个结果都保持业务写入关闭。
    pub fn settle(
        store: &mut dyn PublicationTextStoreV1,
        request: &SaveAttemptSettlementRequestV1,
        root: &RootEnvelope,
    ) -> SaveAttemptSettlementResultV1 {
        let current_text = match store.get(SAVE_ATTEMPT_SIDECAR_KEY) {
            Ok(Some(text)) => text,
            Ok(None) => {
                return result(
                    SaveAttemptSettlementStatusV1::NoRecord,
                    None,
                    Some(MISSING_FAILURE),
                );
            }
            Err(_) => {
                return result(
                    SaveAttemptSettlementStatusV1::WriteLocked,
                    None,
                    Some(READ_FAILURE),
                );
            }
        };
        let current = match decode_save_attempt_recovery(&current_text) {
            Ok(record) => record,
            Err(_) => {
                return result(
                    SaveAttemptSettlementStatusV1::ValidationRejected,
                    None,
                    Some(SCHEMA_FAILURE),
                );
            }
        };
        if current.attempt_id() != request.attempt_id() {
            return result(
                SaveAttemptSettlementStatusV1::CasConflict,
                Some(current),
                Some(IDENTITY_FAILURE),
            );
        }
        if root.root_commit_id() != request.expected_root_commit_id() {
            return result(
                SaveAttemptSettlementStatusV1::CasConflict,
                Some(current),
                Some(ROOT_FAILURE),
            );
        }
        let next = request.next_record();
        if &current == next {
            return result(SaveAttemptSettlementStatusV1::Replayed, Some(current), None);
        }
        if current.record_version() != request.expected_record_version()
            || current.record_hash() != request.expected_record_hash()
        {
            return result(
                SaveAttemptSettlementStatusV1::CasConflict,
                Some(current),
                Some(CAS_FAILURE),
            );
        }
        if advance_record(&current, next).is_err() {
            return result(
                SaveAttemptSettlementStatusV1::ValidationRejected,
                Some(current),
                Some(TRANSITION_FAILURE),
            );
        }
        if validate_against_root(next, root).is_err() {
            return result(
                SaveAttemptSettlementStatusV1::ValidationRejected,
                Some(current),
                Some(ROOT_FAILURE),
            );
        }
        let next_text = encode_save_attempt_recovery(next);
        if store.put(SAVE_ATTEMPT_SIDECAR_KEY, &next_text).is_err() {
            return restore_after_failure(store, &current_text, current);
        }
        let readback = stable_read(store, SAVE_ATTEMPT_SIDECAR_KEY);
        if readback.as_deref() != Some(next_text.as_str()) {
            return restore_after_failure(store, &current_text, current);
        }
        result(
            SaveAttemptSettlementStatusV1::Applied,
            Some(next.clone()),
            None,
        )
    }
}

fn advance_record(
    current: &SaveAttemptRecoveryRecordV1,
    next: &SaveAttemptRecoveryRecordV1,
) -> Result<(), StateStoreError> {
    if current.attempt_id() != next.attempt_id() {
        return validate_next_attempt(current, next);
    }
    if current.record_state() != next.record_state() {
        let expected = match current.record_state() {
            RecoveryRecordStateV1::Active => {
                let evidence = next.disk_evidence().cloned().ok_or_else(|| {
                    error(
                        StateStoreErrorCode::InvalidField,
                        "evidence transition requires disk evidence",
                    )
                })?;
                current.with_evidence(evidence)?
            }
            RecoveryRecordStateV1::EvidencePersisted => {
                let decision = next.decision().ok_or_else(|| {
                    error(
                        StateStoreErrorCode::InvalidField,
                        "decision transition requires a decision",
                    )
                })?;
                current.with_decision(decision)?
            }
            RecoveryRecordStateV1::Settling => current.mark_tombstone()?,
            RecoveryRecordStateV1::Tombstone => {
                return Err(error(
                    StateStoreErrorCode::InvalidField,
                    "tombstone record cannot change state",
                ));
            }
        };
        if &expected != next {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "requested record is not the exact next state transition",
            ));
        }
        return Ok(());
    }
    if current.storage_progress() != next.storage_progress() {
        let expected = current.with_storage_progress(next.storage_progress())?;
        if &expected != next {
            return Err(error(
                StateStoreErrorCode::InvalidField,
                "requested record is not the exact storage transition",
            ));
        }
        return Ok(());
    }
    if current != next {
        return Err(error(
            StateStoreErrorCode::InvalidField,
            "requested record has no allowed transition",
        ));
    }
    Ok(())
}

fn validate_next_attempt(
    current: &SaveAttemptRecoveryRecordV1,
    next: &SaveAttemptRecoveryRecordV1,
) -> Result<(), StateStoreError> {
    if current.record_state() != RecoveryRecordStateV1::Tombstone || !current.writes_allowed() {
        return Err(error(
            StateStoreErrorCode::InvalidField,
            "next attempt requires a safe tombstone",
        ));
    }
    if next.record_state() != RecoveryRecordStateV1::Active
        || next.storage_progress() != SaveStorageProgressV1::Prepared
        || next.phase() != SaveAttemptPhaseV1::Frozen
        || next.callback().outcome() != SaveCallbackOutcomeV1::NotReported
        || next.disk_evidence().is_some()
        || next.decision().is_some()
    {
        return Err(error(
            StateStoreErrorCode::InvalidField,
            "next attempt must start active, prepared, and frozen",
        ));
    }
    if next.ordinal() <= current.ordinal()
        || next.lineage_id() != current.lineage_id()
        || next.opening_basis_id() != current.opening_basis_id()
    {
        return Err(error(
            StateStoreErrorCode::InvalidIdentity,
            "next attempt changed campaign identity or ordinal ordering",
        ));
    }
    let expected_old_root = match current.decision() {
        Some(SaveAdjudicationDecisionV1::Adopt) => Some(current.candidate_root_commit_id()),
        Some(SaveAdjudicationDecisionV1::Replay | SaveAdjudicationDecisionV1::Discard) => {
            current.old_root_commit_id()
        }
        _ => None,
    };
    if expected_old_root.is_none() || next.old_root_commit_id() != expected_old_root {
        return Err(error(
            StateStoreErrorCode::InvalidIdentity,
            "next attempt does not start from the settled root",
        ));
    }
    if next.candidate_generation_id() <= current.candidate_generation_id()
        || next.record_version()
            != current.record_version().checked_add(1).ok_or_else(|| {
                error(
                    StateStoreErrorCode::InvalidField,
                    "record version exhausted",
                )
            })?
    {
        return Err(error(
            StateStoreErrorCode::InvalidField,
            "next attempt generation or record version is invalid",
        ));
    }
    Ok(())
}

fn validate_against_root(
    record: &SaveAttemptRecoveryRecordV1,
    root: &RootEnvelope,
) -> Result<(), StateStoreError> {
    if root.terminal().is_some()
        || root.metadata().lineage_id() != record.lineage_id()
        || root.metadata().opening_basis_id() != Some(record.opening_basis_id())
    {
        return Err(error(
            StateStoreErrorCode::InvalidIdentity,
            "save attempt does not match active root metadata",
        ));
    }
    let candidate_matches = record.candidate_root_commit_id() == root.root_commit_id().value()
        && root
            .active_generation()
            .is_some_and(|manifest| record.validate_against_candidate(manifest, root).is_ok());
    let old_root_matches = record.old_root_commit_id() == Some(root.root_commit_id().value());
    match record.decision() {
        Some(SaveAdjudicationDecisionV1::Adopt) if candidate_matches => Ok(()),
        Some(SaveAdjudicationDecisionV1::Replay | SaveAdjudicationDecisionV1::Discard)
            if old_root_matches =>
        {
            Ok(())
        }
        Some(SaveAdjudicationDecisionV1::RecoveryRequired)
            if candidate_matches || old_root_matches =>
        {
            Ok(())
        }
        None if candidate_matches || old_root_matches => Ok(()),
        _ => Err(error(
            StateStoreErrorCode::InvalidIdentity,
            "save attempt is not bound to the active root",
        )),
    }
}

fn stable_read(store: &mut dyn PublicationTextStoreV1, key: &str) -> Option<String> {
    let first = store.get(key).ok().flatten()?;
    let second = store.get(key).ok().flatten()?;
    (first == second).then_some(first)
}

fn restore_after_failure(
    store: &mut dyn PublicationTextStoreV1,
    previous_text: &str,
    current: SaveAttemptRecoveryRecordV1,
) -> SaveAttemptSettlementResultV1 {
    let restored = store.put(SAVE_ATTEMPT_SIDECAR_KEY, previous_text).is_ok();
    let readback = stable_read(store, SAVE_ATTEMPT_SIDECAR_KEY);
    if restored && readback.as_deref() == Some(previous_text) {
        result(
            SaveAttemptSettlementStatusV1::StorageFailed,
            Some(current),
            Some(SETTLE_WRITE_FAILURE),
        )
    } else {
        result(
            SaveAttemptSettlementStatusV1::WriteLocked,
            Some(current),
            Some(SETTLE_READ_FAILURE),
        )
    }
}

fn result(
    status: SaveAttemptSettlementStatusV1,
    current_record: Option<SaveAttemptRecoveryRecordV1>,
    diagnostic_code: Option<&str>,
) -> SaveAttemptSettlementResultV1 {
    let writes_allowed = matches!(
        (status, current_record.as_ref()),
        (
            SaveAttemptSettlementStatusV1::Applied | SaveAttemptSettlementStatusV1::Replayed,
            Some(record)
        ) if record.writes_allowed()
    );
    SaveAttemptSettlementResultV1 {
        status,
        current_record,
        diagnostic_code: diagnostic_code.map(str::to_owned),
        writes_allowed,
    }
}

fn require_bare_sha256(value: String, label: &str) -> Result<String, StateStoreError> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(error(
            StateStoreErrorCode::InvalidHash,
            format!("{label} must contain 64 lower-case hexadecimal digits"),
        ));
    }
    Ok(value)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        CompatibilitySeal, DiagnosticsSummary, EconomySampleSeal, GenerationDomain,
        GenerationManifest, PartDescriptor, RiskPolicy, RootMetadata, SaveDiskEvidenceV1,
    };
    use std::collections::BTreeMap;
    use sxb_types::GenerationId;

    const RECORD_JSON: &str = include_str!("../../../fixtures/save/save-attempt-recovery-v1.json");
    #[test]
    fn applies_evidence_decision_and_tombstone_and_keeps_root_unchanged(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let active = active_record()?;
        let root = candidate_root(&active)?;
        let mut store = BTreeMap::new();
        store.insert(
            SAVE_ATTEMPT_SIDECAR_KEY.to_owned(),
            encode_save_attempt_recovery(&active),
        );

        let evidence = active.with_evidence(SaveDiskEvidenceV1::candidate_complete(
            active.attempt_id().to_owned(),
            active.candidate_root_commit_id().to_owned(),
            active.opening_basis_id().to_owned(),
        )?)?;
        let first = settle(&mut store, &root, &active, &evidence)?;
        assert_eq!(first.status(), SaveAttemptSettlementStatusV1::Applied);
        assert!(!first.writes_allowed());

        let settling = evidence.with_decision(SaveAdjudicationDecisionV1::Adopt)?;
        let second = settle(&mut store, &root, &evidence, &settling)?;
        assert_eq!(second.status(), SaveAttemptSettlementStatusV1::Applied);
        assert!(!second.writes_allowed());

        let tombstone = settling.mark_tombstone()?;
        let third = settle(&mut store, &root, &settling, &tombstone)?;
        assert_eq!(third.status(), SaveAttemptSettlementStatusV1::Applied);
        assert!(third.writes_allowed());
        let expected = encode_save_attempt_recovery(&tombstone);
        assert_eq!(
            store.get(SAVE_ATTEMPT_SIDECAR_KEY).map(String::as_str),
            Some(expected.as_str())
        );
        Ok(())
    }

    #[test]
    fn exact_replay_is_reported_without_a_second_write() -> Result<(), Box<dyn std::error::Error>> {
        let active = active_record()?;
        let root = candidate_root(&active)?;
        let evidence = active.with_evidence(SaveDiskEvidenceV1::candidate_complete(
            active.attempt_id().to_owned(),
            active.candidate_root_commit_id().to_owned(),
            active.opening_basis_id().to_owned(),
        )?)?;
        let request = request_for(&active, &root, &evidence)?;
        let mut store = BTreeMap::new();
        store.insert(
            SAVE_ATTEMPT_SIDECAR_KEY.to_owned(),
            encode_save_attempt_recovery(&active),
        );
        let before = store.get(SAVE_ATTEMPT_SIDECAR_KEY).cloned();

        let applied = SaveAttemptSettlementCasV1::settle(&mut store, &request, &root);
        let replayed = SaveAttemptSettlementCasV1::settle(&mut store, &request, &root);
        assert_eq!(applied.status(), SaveAttemptSettlementStatusV1::Applied);
        assert_eq!(replayed.status(), SaveAttemptSettlementStatusV1::Replayed);
        assert_ne!(
            before.as_deref(),
            store.get(SAVE_ATTEMPT_SIDECAR_KEY).map(String::as_str)
        );
        Ok(())
    }

    #[test]
    fn stale_or_wrong_root_request_conflicts_without_mutation(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let active = active_record()?;
        let root = candidate_root(&active)?;
        let evidence = active.with_evidence(SaveDiskEvidenceV1::candidate_complete(
            active.attempt_id().to_owned(),
            active.candidate_root_commit_id().to_owned(),
            active.opening_basis_id().to_owned(),
        )?)?;
        let mut store = BTreeMap::new();
        let original = encode_save_attempt_recovery(&active);
        store.insert(SAVE_ATTEMPT_SIDECAR_KEY.to_owned(), original.clone());

        let wrong_root = RootCommitId::parse(
            "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa".to_owned(),
        )?;
        let wrong_root_request = SaveAttemptSettlementRequestV1::new(
            active.attempt_id().to_owned(),
            active.record_version(),
            active.record_hash().to_owned(),
            wrong_root,
            evidence.clone(),
        )?;
        let wrong_root_result =
            SaveAttemptSettlementCasV1::settle(&mut store, &wrong_root_request, &root);
        assert_eq!(
            wrong_root_result.status(),
            SaveAttemptSettlementStatusV1::CasConflict
        );
        assert_eq!(store.get(SAVE_ATTEMPT_SIDECAR_KEY), Some(&original));

        let stale_request = SaveAttemptSettlementRequestV1::new(
            active.attempt_id().to_owned(),
            active.record_version() + 1,
            active.record_hash().to_owned(),
            root.root_commit_id().clone(),
            evidence,
        )?;
        let stale_result = SaveAttemptSettlementCasV1::settle(&mut store, &stale_request, &root);
        assert_eq!(
            stale_result.status(),
            SaveAttemptSettlementStatusV1::CasConflict
        );
        assert_eq!(store.get(SAVE_ATTEMPT_SIDECAR_KEY), Some(&original));
        Ok(())
    }

    #[test]
    fn write_failure_restores_previous_text_and_storage_failed(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let active = active_record()?;
        let root = candidate_root(&active)?;
        let evidence = active.with_evidence(SaveDiskEvidenceV1::candidate_complete(
            active.attempt_id().to_owned(),
            active.candidate_root_commit_id().to_owned(),
            active.opening_basis_id().to_owned(),
        )?)?;
        let request = request_for(&active, &root, &evidence)?;
        let original = encode_save_attempt_recovery(&active);
        let mut store = FailingStore {
            values: BTreeMap::from([(SAVE_ATTEMPT_SIDECAR_KEY.to_owned(), original.clone())]),
            fail_next_put: true,
        };

        let result = SaveAttemptSettlementCasV1::settle(&mut store, &request, &root);
        assert_eq!(
            result.status(),
            SaveAttemptSettlementStatusV1::StorageFailed
        );
        assert_eq!(store.values.get(SAVE_ATTEMPT_SIDECAR_KEY), Some(&original));
        Ok(())
    }

    #[test]
    fn replay_and_discard_use_the_old_root_and_release_only_at_tombstone(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let active = active_record()?.with_test_succeeded_callback()?;
        let root = old_root(&active)?;
        let old_root_id = active
            .old_root_commit_id()
            .ok_or("fixture must retain an old root")?
            .to_owned();
        let evidence = active.with_evidence(SaveDiskEvidenceV1::old_root_complete(
            active.attempt_id().to_owned(),
            old_root_id,
            active.opening_basis_id().to_owned(),
        )?)?;
        let mut store = BTreeMap::new();
        store.insert(
            SAVE_ATTEMPT_SIDECAR_KEY.to_owned(),
            encode_save_attempt_recovery(&active),
        );
        let first = settle(&mut store, &root, &active, &evidence)?;
        assert_eq!(first.status(), SaveAttemptSettlementStatusV1::Applied);
        assert!(!first.writes_allowed());

        let settling = evidence.with_decision(SaveAdjudicationDecisionV1::Replay)?;
        let second = settle(&mut store, &root, &evidence, &settling)?;
        assert_eq!(second.status(), SaveAttemptSettlementStatusV1::Applied);
        assert!(!second.writes_allowed());

        let tombstone = settling.mark_tombstone()?;
        let third = settle(&mut store, &root, &settling, &tombstone)?;
        assert_eq!(third.status(), SaveAttemptSettlementStatusV1::Applied);
        assert!(third.writes_allowed());
        Ok(())
    }

    #[test]
    fn rollback_readback_failure_returns_write_locked() -> Result<(), Box<dyn std::error::Error>> {
        let active = active_record()?;
        let root = candidate_root(&active)?;
        let evidence = active.with_evidence(SaveDiskEvidenceV1::candidate_complete(
            active.attempt_id().to_owned(),
            active.candidate_root_commit_id().to_owned(),
            active.opening_basis_id().to_owned(),
        )?)?;
        let request = request_for(&active, &root, &evidence)?;
        let original = encode_save_attempt_recovery(&active);
        let mut store = ReadbackFaultStore {
            values: BTreeMap::from([(SAVE_ATTEMPT_SIDECAR_KEY.to_owned(), original)]),
            fail_reads_after_put: true,
            write_seen: false,
        };

        let result = SaveAttemptSettlementCasV1::settle(&mut store, &request, &root);
        assert_eq!(result.status(), SaveAttemptSettlementStatusV1::WriteLocked);
        assert!(!result.writes_allowed());
        Ok(())
    }

    #[test]
    fn absent_sidecar_returns_no_record_and_bad_transition_is_rejected(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let active = active_record()?;
        let root = candidate_root(&active)?;
        let mut store = BTreeMap::new();
        let request = request_for(
            &active,
            &root,
            &active.with_storage_progress(SaveStorageProgressV1::PartsStaged)?,
        )?;
        let absent = SaveAttemptSettlementCasV1::settle(&mut store, &request, &root);
        assert_eq!(absent.status(), SaveAttemptSettlementStatusV1::NoRecord);

        store.insert(
            SAVE_ATTEMPT_SIDECAR_KEY.to_owned(),
            encode_save_attempt_recovery(&active),
        );
        let invalid_next = active
            .with_storage_progress(SaveStorageProgressV1::PartsStaged)?
            .with_evidence(SaveDiskEvidenceV1::candidate_complete(
                active.attempt_id().to_owned(),
                active.candidate_root_commit_id().to_owned(),
                active.opening_basis_id().to_owned(),
            )?)?;
        let invalid = SaveAttemptSettlementRequestV1::new(
            active.attempt_id().to_owned(),
            active.record_version(),
            active.record_hash().to_owned(),
            root.root_commit_id().clone(),
            invalid_next,
        )?;
        let rejected = SaveAttemptSettlementCasV1::settle(&mut store, &invalid, &root);
        assert_eq!(
            rejected.status(),
            SaveAttemptSettlementStatusV1::ValidationRejected
        );
        Ok(())
    }

    fn settle(
        store: &mut BTreeMap<String, String>,
        root: &RootEnvelope,
        current: &SaveAttemptRecoveryRecordV1,
        next: &SaveAttemptRecoveryRecordV1,
    ) -> Result<SaveAttemptSettlementResultV1, Box<dyn std::error::Error>> {
        let request = request_for(current, root, next)?;
        Ok(SaveAttemptSettlementCasV1::settle(store, &request, root))
    }

    fn request_for(
        current: &SaveAttemptRecoveryRecordV1,
        root: &RootEnvelope,
        next: &SaveAttemptRecoveryRecordV1,
    ) -> Result<SaveAttemptSettlementRequestV1, Box<dyn std::error::Error>> {
        Ok(SaveAttemptSettlementRequestV1::new(
            current.attempt_id().to_owned(),
            current.record_version(),
            current.record_hash().to_owned(),
            root.root_commit_id().clone(),
            next.clone(),
        )?)
    }

    fn active_record() -> Result<SaveAttemptRecoveryRecordV1, Box<dyn std::error::Error>> {
        Ok(decode_save_attempt_recovery(
            RECORD_JSON.trim_end_matches(['\r', '\n']),
        )?)
    }

    fn candidate_root(
        record: &SaveAttemptRecoveryRecordV1,
    ) -> Result<RootEnvelope, Box<dyn std::error::Error>> {
        let generation = record.candidate_generation_id();
        let manifest = GenerationManifest::new(
            generation,
            record.attempt_id().to_owned(),
            record.candidate_manifest_sha256().to_owned(),
            parts(generation)?,
        )?;
        let metadata = RootMetadata::new(
            "test".to_owned(),
            record.lineage_id().to_owned(),
            "main".to_owned(),
            Some(record.opening_basis_id().to_owned()),
            BTreeMap::from([
                ("compatibility".to_owned(), 1),
                ("diagnostics".to_owned(), 1),
                ("economy_sample".to_owned(), 1),
            ]),
            CompatibilitySeal::new(
                1,
                "pass".to_owned(),
                "test".to_owned(),
                "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                    .to_owned(),
                "sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                    .to_owned(),
                "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                    .to_owned(),
            )?,
            RiskPolicy::new("risk".to_owned(), 2, false)?,
            EconomySampleSeal::new(
                "sample".to_owned(),
                1,
                "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                    .to_owned(),
            )?,
            DiagnosticsSummary::new(
                1,
                "diagnostics".to_owned(),
                "sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
                    .to_owned(),
                1,
            )?,
            1,
        )?;
        Ok(
            RootEnvelope::draft(2, 5, 1, 1, 1, metadata, Some(manifest), None, None, None)?
                .with_root_commit_id(RootCommitId::parse(
                    record.candidate_root_commit_id().to_owned(),
                )?),
        )
    }

    fn old_root(
        record: &SaveAttemptRecoveryRecordV1,
    ) -> Result<RootEnvelope, Box<dyn std::error::Error>> {
        let old = record
            .old_root_commit_id()
            .ok_or("fixture must retain an old root")?;
        Ok(candidate_root(record)?.with_root_commit_id(RootCommitId::parse(old.to_owned())?))
    }

    fn parts(
        generation: GenerationId,
    ) -> Result<BTreeMap<GenerationDomain, PartDescriptor>, Box<dyn std::error::Error>> {
        Ok(BTreeMap::from([
            (
                GenerationDomain::Accounts,
                PartDescriptor::describe(generation, GenerationDomain::Accounts, "accounts")?,
            ),
            (
                GenerationDomain::Companies,
                PartDescriptor::describe(generation, GenerationDomain::Companies, "companies")?,
            ),
            (
                GenerationDomain::Corporate,
                PartDescriptor::describe(generation, GenerationDomain::Corporate, "corporate")?,
            ),
            (
                GenerationDomain::Journal,
                PartDescriptor::describe(generation, GenerationDomain::Journal, "journal")?,
            ),
            (
                GenerationDomain::History,
                PartDescriptor::describe(generation, GenerationDomain::History, "history")?,
            ),
            (
                GenerationDomain::Market,
                PartDescriptor::describe(generation, GenerationDomain::Market, "market")?,
            ),
        ]))
    }

    struct FailingStore {
        values: BTreeMap<String, String>,
        fail_next_put: bool,
    }

    impl PublicationTextStoreV1 for FailingStore {
        fn keys(&mut self) -> Result<Vec<String>, String> {
            Ok(self.values.keys().cloned().collect())
        }

        fn get(&mut self, key: &str) -> Result<Option<String>, String> {
            Ok(self.values.get(key).cloned())
        }

        fn put(&mut self, key: &str, value: &str) -> Result<(), String> {
            if self.fail_next_put {
                self.fail_next_put = false;
                return Err("injected put failure".to_owned());
            }
            self.values.insert(key.to_owned(), value.to_owned());
            Ok(())
        }

        fn remove(&mut self, key: &str) -> Result<(), String> {
            self.values.remove(key);
            Ok(())
        }
    }

    struct ReadbackFaultStore {
        values: BTreeMap<String, String>,
        fail_reads_after_put: bool,
        write_seen: bool,
    }

    impl PublicationTextStoreV1 for ReadbackFaultStore {
        fn keys(&mut self) -> Result<Vec<String>, String> {
            Ok(self.values.keys().cloned().collect())
        }

        fn get(&mut self, key: &str) -> Result<Option<String>, String> {
            if self.fail_reads_after_put && self.write_seen {
                return Err("injected readback failure".to_owned());
            }
            Ok(self.values.get(key).cloned())
        }

        fn put(&mut self, key: &str, value: &str) -> Result<(), String> {
            self.values.insert(key.to_owned(), value.to_owned());
            self.write_seen = true;
            Ok(())
        }

        fn remove(&mut self, key: &str) -> Result<(), String> {
            self.values.remove(key);
            Ok(())
        }
    }
}
