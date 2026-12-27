//! 进程内两阶段账本候选、分区栅栏和跨 owner 原子发布协调。
//!
//! PREPARED 交易对投影、哈希、快照和已提交查询保持不可见，并绑定保存 generation、账户分区版本
//! 和准备时全局 revision。身份预占阻止冲突直接提交；同一 token 的提交和丢弃结果必须幂等。
//!
//! 原子批次先在私有候选账本验证并提交，再由调用方选择单独发布或提供回调发布预构造的非账本
//! owner。回调失败必须恢复账本并调用回调回滚；回滚无法证明完整时返回 RECOVERY_REQUIRED。
//! token 不得持久化，类型不内建同步，要求一个逻辑写线程；物理崩溃恢复不在本 crate。
//!
//! 最近修改：2026-12-12

use crate::{
    AccountProjection, CommitResult, InMemoryLedger, LedgerError, LedgerErrorCode, LedgerSnapshot,
    LedgerTransaction,
};
use std::collections::BTreeMap;
use std::fmt::{Display, Formatter};
use sxb_types::GenerationId;

/// 单调已提交交易数量用于一个账户分区。
#[derive(Clone, Copy, Debug, Default, Eq, Hash, Ord, PartialEq, PartialOrd)]
#[repr(transparent)]
pub struct LedgerPartitionVersion(u64);

impl LedgerPartitionVersion {
    /// 空账户分区的版本。
    pub const ZERO: Self = Self(0);

    /// 从已提交交易数量创建分区版本。
    #[must_use]
    pub const fn from_count(value: u64) -> Self {
        Self(value)
    }

    /// 返回已提交交易数量。
    #[must_use]
    pub const fn value(self) -> u64 {
        self.0
    }

    /// 未溢出时返回下一个版本。
    #[must_use]
    pub fn next(self) -> Option<Self> {
        self.0.checked_add(1).map(Self)
    }
}

/// 标识一个已准备候选的进程内不透明能力。
#[derive(Clone, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct StagingToken(u64);

impl StagingToken {
    /// 仅用于诊断时返回进程内不透明 token 值。
    #[must_use]
    pub const fn value(&self) -> u64 {
        self.0
    }
}

/// 稳定的暂存操作结果。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum StagingStatus {
    /// 私有候选已准备，可以提交。
    Prepared,
    /// 候选刚刚提交成功。
    Committed,
    /// 等价交易此前已经提交。
    Replayed,
    /// 候选已丢弃。
    Discarded,
    /// 操作失败，且没有发布候选。
    Rejected,
}

/// 一次暂存操作的不可变结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct StagingResult {
    status: StagingStatus,
    token: Option<StagingToken>,
    version: Option<LedgerPartitionVersion>,
    commit_result: Option<CommitResult>,
    error: Option<LedgerError>,
}

impl StagingResult {
    /// 返回稳定结果。
    #[must_use]
    pub const fn status(&self) -> StagingStatus {
        self.status
    }

    /// 结果包含进程内 token 时返回该 token。
    #[must_use]
    pub fn token(&self) -> Option<&StagingToken> {
        self.token.as_ref()
    }

    /// 返回结果或已观察的分区版本。
    #[must_use]
    pub const fn version(&self) -> Option<LedgerPartitionVersion> {
        self.version
    }

    /// 返回原始的已提交或已重放账本结果。
    #[must_use]
    pub const fn commit_result(&self) -> Option<CommitResult> {
        self.commit_result
    }

    /// 返回结构化拒绝。
    #[must_use]
    pub fn error(&self) -> Option<&LedgerError> {
        self.error.as_ref()
    }

    fn prepared(token: StagingToken, version: LedgerPartitionVersion) -> Self {
        Self {
            status: StagingStatus::Prepared,
            token: Some(token),
            version: Some(version),
            commit_result: None,
            error: None,
        }
    }

    fn committed(token: StagingToken, version: LedgerPartitionVersion) -> Self {
        Self {
            status: StagingStatus::Committed,
            token: Some(token),
            version: Some(version),
            commit_result: Some(CommitResult::Committed),
            error: None,
        }
    }

    fn replayed(version: LedgerPartitionVersion) -> Self {
        Self {
            status: StagingStatus::Replayed,
            token: None,
            version: Some(version),
            commit_result: Some(CommitResult::Replayed),
            error: None,
        }
    }

    fn discarded(token: StagingToken) -> Self {
        Self {
            status: StagingStatus::Discarded,
            token: Some(token),
            version: None,
            commit_result: None,
            error: None,
        }
    }

    fn rejected(error: LedgerError) -> Self {
        Self {
            status: StagingStatus::Rejected,
            token: None,
            version: None,
            commit_result: None,
            error: Some(error),
        }
    }
}

/// 不可分割账本批次中的一个受栅栏约束交易。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AtomicTransactionRequest {
    transaction: LedgerTransaction,
    expected_generation: GenerationId,
    expected_version: LedgerPartitionVersion,
}

impl AtomicTransactionRequest {
    /// 创建一个受栅栏约束的原子请求。
    #[must_use]
    pub const fn new(
        transaction: LedgerTransaction,
        expected_generation: GenerationId,
        expected_version: LedgerPartitionVersion,
    ) -> Self {
        Self {
            transaction,
            expected_generation,
            expected_version,
        }
    }

    /// 返回交易。
    #[must_use]
    pub const fn transaction(&self) -> &LedgerTransaction {
        &self.transaction
    }

    /// 返回预期保存代。
    #[must_use]
    pub const fn expected_generation(&self) -> GenerationId {
        self.expected_generation
    }

    /// 返回预期账户-分区版本。
    #[must_use]
    pub const fn expected_version(&self) -> LedgerPartitionVersion {
        self.expected_version
    }
}

/// 稳定的账本 owner 原子批次结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum AtomicCommitResult {
    /// 批次中的每笔交易都已新提交。
    Committed,
    /// 批次中的每笔交易此前都已提交。
    Replayed,
    /// 批次中没有交易被发布。
    Rejected(LedgerError),
}

/// 一次账本批次加跨 owner 发布回调的稳定结果。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum AtomicPublicationStatus {
    /// 账本与回调 owner 状态都已发布。
    Committed,
    /// 每个请求的账本交易此前都已以相同载荷提交。
    Replayed,
    /// 发布失败，账本与回调 owner 状态都已恢复。
    Rejected,
    /// 在至少一个 owner 可能保持已改变因为回调回滚失败。
    RecoveryRequired,
}

/// 跨 owner 发布回调返回的进程内失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AtomicPublicationError {
    diagnostic: String,
}

impl AtomicPublicationError {
    /// 创建一个诊断非空的回调失败。
    pub fn new(diagnostic: impl Into<String>) -> Self {
        let diagnostic = diagnostic.into();
        Self {
            diagnostic: if diagnostic.trim().is_empty() {
                "atomic publication callback failed".to_owned()
            } else {
                diagnostic
            },
        }
    }

    /// 返回稳定诊断文本。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for AtomicPublicationError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.diagnostic)
    }
}

impl std::error::Error for AtomicPublicationError {}

/// 当试探性账本批次可见时，执行回调 owner 发布。
///
/// 实现必须在调用 `publish` 前预构造每个替换值，只替换不可变引用，不修改账本、不执行阻塞
/// I/O，并在 `rollback` 中恢复所有已被部分 `publish` 修改的 owner。
pub trait AtomicPublication {
    /// 发布全部已预构造的非账本 owner 引用。
    fn publish(&mut self) -> Result<(), AtomicPublicationError>;

    /// 尝试恢复每个被 `publish` 修改的非账本 owner。
    fn rollback(&mut self) -> Result<(), AtomicPublicationError>;
}

/// 不可变结果的一个账本批次加跨 owner 发布回调。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct AtomicPublicationResult {
    status: AtomicPublicationStatus,
    error: Option<LedgerError>,
    recovery_evidence: Option<String>,
}

impl AtomicPublicationResult {
    /// 返回稳定聚合结果。
    #[must_use]
    pub const fn status(&self) -> AtomicPublicationStatus {
        self.status
    }

    /// 返回结构化账本失败当 存在。
    #[must_use]
    pub fn error(&self) -> Option<&LedgerError> {
        self.error.as_ref()
    }

    /// 回滚完整性无法证明时，返回非空的恢复证据。
    #[must_use]
    pub fn recovery_evidence(&self) -> Option<&str> {
        self.recovery_evidence.as_deref()
    }

    fn committed() -> Self {
        Self {
            status: AtomicPublicationStatus::Committed,
            error: None,
            recovery_evidence: None,
        }
    }

    fn replayed() -> Self {
        Self {
            status: AtomicPublicationStatus::Replayed,
            error: None,
            recovery_evidence: None,
        }
    }

    fn rejected(error: LedgerError) -> Self {
        Self {
            status: AtomicPublicationStatus::Rejected,
            error: Some(error),
            recovery_evidence: None,
        }
    }

    fn recovery_required(error: LedgerError, evidence: String) -> Self {
        Self {
            status: AtomicPublicationStatus::RecoveryRequired,
            error: Some(error),
            recovery_evidence: Some(evidence),
        }
    }
}

#[derive(Clone, Debug)]
enum CandidateState {
    Prepared {
        transaction: Box<LedgerTransaction>,
        expected_generation: GenerationId,
        expected_version: LedgerPartitionVersion,
        base_revision: u64,
        resulting_version: LedgerPartitionVersion,
    },
    Committed {
        version: LedgerPartitionVersion,
    },
    Discarded,
}

#[derive(Clone, Debug)]
struct Candidate {
    state: CandidateState,
}

/// 进程内暂存且原子包装 around 一个已提交账本。
#[derive(Clone, Debug)]
pub struct InMemoryStagedLedger {
    ledger: InMemoryLedger,
    candidates: BTreeMap<u64, Candidate>,
    reserved_by_transaction_id: BTreeMap<String, u64>,
    reserved_by_idempotency_key: BTreeMap<String, u64>,
    next_token: u64,
}

impl Default for InMemoryStagedLedger {
    fn default() -> Self {
        Self::new(InMemoryLedger::new())
    }
}

impl InMemoryStagedLedger {
    /// 创建一个空的暂存账本。
    #[must_use]
    pub fn new(ledger: InMemoryLedger) -> Self {
        Self {
            ledger,
            candidates: BTreeMap::new(),
            reserved_by_transaction_id: BTreeMap::new(),
            reserved_by_idempotency_key: BTreeMap::new(),
            next_token: 1,
        }
    }

    /// 从已提交快照恢复暂存账本。
    pub fn restore_snapshot(snapshot: &LedgerSnapshot) -> Result<Self, LedgerError> {
        InMemoryLedger::restore_snapshot(snapshot).map(Self::new)
    }

    /// 返回已提交账本。
    #[must_use]
    pub const fn ledger(&self) -> &InMemoryLedger {
        &self.ledger
    }

    /// 捕获当前已提交快照，不暴露暂存候选。
    pub fn capture_snapshot(&self) -> Result<LedgerSnapshot, LedgerError> {
        self.ledger.capture_snapshot()
    }

    /// 直接从当前已提交索引派生快照状态哈希，不复制完整交易历史。
    pub fn state_hash(&self) -> Result<String, LedgerError> {
        self.ledger.state_hash()
    }

    /// 返回已提交投影用于一个账户。
    #[must_use]
    pub fn account_projection(&self, account_id: &str) -> AccountProjection {
        self.ledger.account_projection(account_id)
    }

    /// 返回已提交账户-分区哈希。
    #[must_use]
    pub fn ledger_hash(&self, account_id: &str) -> String {
        self.ledger.ledger_hash(account_id)
    }

    /// 返回一个账户的已提交交易数量。
    #[must_use]
    pub fn current_version(&self, account_id: &str) -> LedgerPartitionVersion {
        LedgerPartitionVersion::from_count(self.ledger.account_transaction_count(account_id))
    }

    /// 返回限定到所属账户的一笔已提交交易。
    #[must_use]
    pub fn find_committed_transaction(
        &self,
        account_id: &str,
        transaction_id: &str,
    ) -> Option<&LedgerTransaction> {
        self.ledger
            .find_committed_transaction(account_id, transaction_id)
    }

    /// 返回账户最近的已提交交易，结果按规范时间从新到旧排列。
    ///
    /// 查询不包含暂存候选，不复制完整账本，也不计算分区哈希。
    #[must_use]
    pub fn recent_committed_transactions(
        &self,
        account_id: &str,
        limit: usize,
    ) -> Vec<&LedgerTransaction> {
        self.ledger.recent_committed_transactions(account_id, limit)
    }

    /// 返回限定到所属账户、按稳定幂等键索引的一笔已提交交易。
    ///
    /// 该查询只读取账本 owner，不提交、不消耗暂存 token，也不把其他账户的结果暴露给调用方。
    #[must_use]
    pub fn find_committed_transaction_by_idempotency_key(
        &self,
        account_id: &str,
        idempotency_key: &str,
    ) -> Option<&LedgerTransaction> {
        self.ledger
            .transaction_by_idempotency_key(idempotency_key)
            .filter(|transaction| transaction.account_id() == account_id)
    }

    /// 在遵守活动暂存身份预占的前提下直接提交。
    pub fn commit_direct(
        &mut self,
        transaction: LedgerTransaction,
    ) -> Result<CommitResult, LedgerError> {
        let transaction_reserved = self
            .reserved_by_transaction_id
            .get(transaction.transaction_id())
            .copied();
        let key_reserved = self
            .reserved_by_idempotency_key
            .get(transaction.idempotency_key())
            .copied();
        if transaction_reserved.is_none() && key_reserved.is_none() {
            return self.ledger.commit(transaction);
        }

        let mut preview = self.ledger.clone();
        let preview_result = preview.commit(transaction.clone())?;
        if preview_result == CommitResult::Replayed {
            return Ok(CommitResult::Replayed);
        }
        if transaction_reserved.is_some() {
            return Err(staging_error(
                LedgerErrorCode::TransactionIdConflict,
                "transaction id is reserved by a staged ledger candidate",
            ));
        }
        if key_reserved.is_some() {
            return Err(staging_error(
                LedgerErrorCode::IdempotencyKeyConflict,
                "idempotency key is reserved by a staged ledger candidate",
            ));
        }
        self.ledger.commit(transaction)
    }

    /// 在下一 generation 和版本栅栏下准备一个私有候选。
    #[must_use]
    pub fn prepare(
        &mut self,
        transaction: LedgerTransaction,
        expected_generation: GenerationId,
        current_generation: GenerationId,
        expected_version: Option<LedgerPartitionVersion>,
    ) -> StagingResult {
        if transaction.status() != crate::LedgerStatus::Committed {
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::InvalidTransactionStatus,
                "only COMMITTED transactions may be staged",
            ));
        }
        if expected_generation != current_generation {
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::StagingGenerationMismatch,
                "staging generation does not match the current ledger generation",
            ));
        }

        if let Some(existing) = self.ledger.transaction_by_id(transaction.transaction_id()) {
            if existing == &transaction {
                return StagingResult::replayed(self.current_version(transaction.account_id()));
            }
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::TransactionIdConflict,
                "transaction id already has a different committed payload",
            ));
        }
        if self
            .ledger
            .transaction_by_idempotency_key(transaction.idempotency_key())
            .is_some()
        {
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::IdempotencyKeyConflict,
                "idempotency key already has a different committed transaction",
            ));
        }

        let transaction_reservation = self.active_reservation(
            self.reserved_by_transaction_id
                .get(transaction.transaction_id())
                .copied(),
        );
        let key_reservation = self.active_reservation(
            self.reserved_by_idempotency_key
                .get(transaction.idempotency_key())
                .copied(),
        );
        let current_version = self.current_version(transaction.account_id());

        if transaction_reservation.is_some()
            && transaction_reservation == key_reservation
            && self
                .candidate_transaction(transaction_reservation)
                .is_some_and(|candidate| candidate == &transaction)
        {
            let token = transaction_reservation.unwrap_or(0);
            let (candidate_expected_version, resulting_version) =
                match self.candidate_prepared_versions(token) {
                    Some(value) => value,
                    None => {
                        return StagingResult::rejected(staging_error(
                            LedgerErrorCode::StagingStale,
                            "staged candidate state is inconsistent",
                        ));
                    }
                };
            if expected_version != Some(current_version) {
                self.discard_candidate(token);
                return StagingResult::rejected(staging_error(
                    LedgerErrorCode::StagingVersionMismatch,
                    "caller staging version is stale for the existing candidate",
                ));
            }
            if candidate_expected_version != current_version {
                self.discard_candidate(token);
                return StagingResult::rejected(staging_error(
                    LedgerErrorCode::StagingStale,
                    "existing staged candidate version is stale",
                ));
            }
            return StagingResult::prepared(StagingToken(token), resulting_version);
        }
        if transaction_reservation.is_some() {
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::TransactionIdConflict,
                "transaction id is reserved by a different staged payload",
            ));
        }
        if key_reservation.is_some() {
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::IdempotencyKeyConflict,
                "idempotency key is reserved by a different staged payload",
            ));
        }

        let Some(expected_version) = expected_version else {
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::StagingVersionMismatch,
                "staging ledger version is required",
            ));
        };
        if expected_version != current_version {
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::StagingVersionMismatch,
                "staging ledger version does not match the account partition",
            ));
        }
        let Some(resulting_version) = current_version.next() else {
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::AccountingOverflow,
                "ledger partition version overflow",
            ));
        };
        let mut preview = self.ledger.clone();
        if let Err(error) = preview.commit(transaction.clone()) {
            return StagingResult::rejected(error);
        }
        let token = self.next_token;
        let Some(next_token) = token.checked_add(1) else {
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::AccountingOverflow,
                "staging token sequence exhausted",
            ));
        };
        self.next_token = next_token;
        let staging_token = StagingToken(token);
        self.reserved_by_transaction_id
            .insert(transaction.transaction_id().to_owned(), token);
        self.reserved_by_idempotency_key
            .insert(transaction.idempotency_key().to_owned(), token);
        self.candidates.insert(
            token,
            Candidate {
                state: CandidateState::Prepared {
                    transaction: Box::new(transaction),
                    expected_generation,
                    expected_version,
                    base_revision: self.ledger.revision(),
                    resulting_version,
                },
            },
        );
        StagingResult::prepared(staging_token, resulting_version)
    }

    /// 发布一个已准备候选，或返回其终态结果。
    #[must_use]
    pub fn commit(
        &mut self,
        token: &StagingToken,
        current_generation: GenerationId,
    ) -> StagingResult {
        let Some(candidate) = self.candidates.get(&token.value()) else {
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::UnknownStagingToken,
                "staging token is unknown",
            ));
        };
        match &candidate.state {
            CandidateState::Committed { version } => {
                return StagingResult::committed(token.clone(), *version);
            }
            CandidateState::Discarded => {
                return StagingResult::rejected(staging_error(
                    LedgerErrorCode::StagingDiscarded,
                    "staged ledger candidate was discarded",
                ));
            }
            CandidateState::Prepared { .. } => {}
        }

        let (transaction, expected_generation, expected_version, base_revision, resulting_version) =
            match &candidate.state {
                CandidateState::Prepared {
                    transaction,
                    expected_generation,
                    expected_version,
                    base_revision,
                    resulting_version,
                } => (
                    transaction.as_ref().clone(),
                    *expected_generation,
                    *expected_version,
                    *base_revision,
                    *resulting_version,
                ),
                CandidateState::Committed { .. } | CandidateState::Discarded => {
                    return StagingResult::rejected(staging_error(
                        LedgerErrorCode::StagingStale,
                        "staged candidate state changed during commit",
                    ));
                }
            };
        if expected_generation != current_generation {
            self.discard_candidate(token.value());
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::StagingGenerationMismatch,
                "staged ledger candidate generation is stale",
            ));
        }
        if expected_version != self.current_version(transaction.account_id()) {
            self.discard_candidate(token.value());
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::StagingVersionMismatch,
                "staged ledger candidate version is stale",
            ));
        }
        if base_revision != self.ledger.revision() {
            self.discard_candidate(token.value());
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::StagingStale,
                "staged ledger candidate indexes are stale",
            ));
        }
        if self.active_reservation(
            self.reserved_by_transaction_id
                .get(transaction.transaction_id())
                .copied(),
        ) != Some(token.value())
            || self.active_reservation(
                self.reserved_by_idempotency_key
                    .get(transaction.idempotency_key())
                    .copied(),
            ) != Some(token.value())
        {
            self.discard_candidate(token.value());
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::StagingStale,
                "staged ledger candidate no longer owns its identity reservation",
            ));
        }

        let mut next = self.ledger.clone();
        match next.commit(transaction) {
            Ok(CommitResult::Committed) => {
                self.ledger = next;
                self.release_reservations(token.value());
                if let Some(current) = self.candidates.get_mut(&token.value()) {
                    current.state = CandidateState::Committed {
                        version: resulting_version,
                    };
                }
                StagingResult::committed(token.clone(), resulting_version)
            }
            Ok(CommitResult::Replayed) => {
                self.discard_candidate(token.value());
                StagingResult::rejected(staging_error(
                    LedgerErrorCode::StagingStale,
                    "staged ledger transaction was committed after preparation",
                ))
            }
            Err(error) => {
                self.discard_candidate(token.value());
                StagingResult::rejected(error)
            }
        }
    }

    /// 丢弃一个已准备候选，或返回其终态结果。
    #[must_use]
    pub fn discard(&mut self, token: &StagingToken) -> StagingResult {
        let Some(candidate) = self.candidates.get(&token.value()) else {
            return StagingResult::rejected(staging_error(
                LedgerErrorCode::UnknownStagingToken,
                "staging token is unknown",
            ));
        };
        match &candidate.state {
            CandidateState::Committed { version } => {
                return StagingResult::committed(token.clone(), *version);
            }
            CandidateState::Discarded => {
                return StagingResult::discarded(token.clone());
            }
            CandidateState::Prepared { .. } => {}
        }
        self.discard_candidate(token.value());
        StagingResult::discarded(token.clone())
    }

    /// 执行一个不带回调、不可分割的账本 owner 交易批次。
    #[must_use]
    pub fn execute_atomic_batch(
        &mut self,
        requests: &[AtomicTransactionRequest],
        current_generation: GenerationId,
    ) -> AtomicCommitResult {
        if requests.is_empty() {
            return AtomicCommitResult::Rejected(staging_error(
                LedgerErrorCode::InvalidPosting,
                "atomic batch must contain at least one request",
            ));
        }
        for request in requests {
            let transaction = request.transaction();
            if transaction.status() != crate::LedgerStatus::Committed {
                return AtomicCommitResult::Rejected(staging_error(
                    LedgerErrorCode::InvalidTransactionStatus,
                    "only COMMITTED transactions may enter an atomic ledger batch",
                ));
            }
            if request.expected_generation != current_generation {
                return AtomicCommitResult::Rejected(staging_error(
                    LedgerErrorCode::StagingGenerationMismatch,
                    "atomic request generation does not match the current generation",
                ));
            }
            if request.expected_version != self.current_version(transaction.account_id()) {
                return AtomicCommitResult::Rejected(staging_error(
                    LedgerErrorCode::StagingVersionMismatch,
                    "atomic request version does not match the account partition",
                ));
            }
            if self
                .active_reservation(
                    self.reserved_by_transaction_id
                        .get(transaction.transaction_id())
                        .copied(),
                )
                .is_some()
                || self
                    .active_reservation(
                        self.reserved_by_idempotency_key
                            .get(transaction.idempotency_key())
                            .copied(),
                    )
                    .is_some()
            {
                return AtomicCommitResult::Rejected(staging_error(
                    LedgerErrorCode::StagingStale,
                    "atomic request identity is reserved by a staged candidate",
                ));
            }
        }

        let mut all_committed = true;
        for request in requests {
            let transaction = request.transaction();
            let Some(existing) = self.ledger.transaction_by_id(transaction.transaction_id()) else {
                all_committed = false;
                continue;
            };
            if existing != transaction {
                return AtomicCommitResult::Rejected(staging_error(
                    LedgerErrorCode::TransactionIdConflict,
                    "atomic transaction id already has a different payload",
                ));
            }
            if self
                .ledger
                .transaction_by_idempotency_key(transaction.idempotency_key())
                != Some(transaction)
            {
                return AtomicCommitResult::Rejected(staging_error(
                    LedgerErrorCode::IdempotencyKeyConflict,
                    "atomic idempotency key already has a different payload",
                ));
            }
        }
        if all_committed {
            return AtomicCommitResult::Replayed;
        }

        let mut candidate = self.ledger.clone();
        for request in requests {
            let transaction = request.transaction();
            if candidate
                .transaction_by_id(transaction.transaction_id())
                .is_some()
            {
                return AtomicCommitResult::Rejected(staging_error(
                    LedgerErrorCode::TransactionIdConflict,
                    "atomic batch reuses a transaction identity",
                ));
            }
            if candidate
                .transaction_by_idempotency_key(transaction.idempotency_key())
                .is_some()
            {
                return AtomicCommitResult::Rejected(staging_error(
                    LedgerErrorCode::IdempotencyKeyConflict,
                    "atomic batch reuses an idempotency key",
                ));
            }
            if request.expected_version != self.current_version(transaction.account_id()) {
                return AtomicCommitResult::Rejected(staging_error(
                    LedgerErrorCode::StagingVersionMismatch,
                    "atomic batch account version is not contiguous",
                ));
            }
            if let Err(error) = candidate.commit(transaction.clone()) {
                return AtomicCommitResult::Rejected(error);
            }
        }
        self.ledger = candidate;
        AtomicCommitResult::Committed
    }

    /// 执行一个不可分割账本批次，并调用跨 owner 发布回调。
    ///
    /// 批次先提交到此进程内账本 owner，使试探性候选对回调可见。回调失败时恢复精确的先前
    /// 账本，不暴露候选，然后调用回调回滚。回滚失败返回带显式证据的
    /// [`AtomicPublicationStatus::RecoveryRequired`]，不得声称每个 owner 都已恢复。
    pub fn execute_atomic_batch_with_publication<P: AtomicPublication>(
        &mut self,
        requests: &[AtomicTransactionRequest],
        current_generation: GenerationId,
        publication: &mut P,
    ) -> AtomicPublicationResult {
        let prior_ledger = self.ledger.clone();
        match self.execute_atomic_batch(requests, current_generation) {
            AtomicCommitResult::Replayed => return AtomicPublicationResult::replayed(),
            AtomicCommitResult::Rejected(error) => {
                return AtomicPublicationResult::rejected(error);
            }
            AtomicCommitResult::Committed => {}
        }

        match publication.publish() {
            Ok(()) => AtomicPublicationResult::committed(),
            Err(publish_failure) => {
                self.ledger = prior_ledger;
                let error = LedgerError::new(
                    LedgerErrorCode::AtomicPublicationRejected,
                    Some(publish_failure.to_string()),
                );
                match publication.rollback() {
                    Ok(()) => AtomicPublicationResult::rejected(error),
                    Err(rollback_failure) => AtomicPublicationResult::recovery_required(
                        LedgerError::new(
                            LedgerErrorCode::AtomicRecoveryRequired,
                            Some(error.to_string()),
                        ),
                        format!("ledger=restored,publication=rollback-failed:{rollback_failure}"),
                    ),
                }
            }
        }
    }

    fn active_reservation(&self, token: Option<u64>) -> Option<u64> {
        token.filter(|value| {
            self.candidates.get(value).is_some_and(|candidate| {
                matches!(&candidate.state, CandidateState::Prepared { .. })
            })
        })
    }

    fn candidate_transaction(&self, token: Option<u64>) -> Option<&LedgerTransaction> {
        let token = token?;
        match &self.candidates.get(&token)?.state {
            CandidateState::Prepared { transaction, .. } => Some(transaction.as_ref()),
            CandidateState::Committed { .. } | CandidateState::Discarded => None,
        }
    }

    fn candidate_prepared_versions(
        &self,
        token: u64,
    ) -> Option<(LedgerPartitionVersion, LedgerPartitionVersion)> {
        match &self.candidates.get(&token)?.state {
            CandidateState::Prepared {
                expected_version,
                resulting_version,
                ..
            } => Some((*expected_version, *resulting_version)),
            CandidateState::Committed { .. } | CandidateState::Discarded => None,
        }
    }

    fn release_reservations(&mut self, token: u64) {
        let identities = match self
            .candidates
            .get(&token)
            .map(|candidate| &candidate.state)
        {
            Some(CandidateState::Prepared { transaction, .. }) => Some((
                transaction.transaction_id().to_owned(),
                transaction.idempotency_key().to_owned(),
            )),
            _ => None,
        };
        if let Some((transaction_id, idempotency_key)) = identities {
            if self.reserved_by_transaction_id.get(&transaction_id) == Some(&token) {
                self.reserved_by_transaction_id.remove(&transaction_id);
            }
            if self.reserved_by_idempotency_key.get(&idempotency_key) == Some(&token) {
                self.reserved_by_idempotency_key.remove(&idempotency_key);
            }
        }
    }

    fn discard_candidate(&mut self, token: u64) {
        self.release_reservations(token);
        if let Some(candidate) = self.candidates.get_mut(&token) {
            candidate.state = CandidateState::Discarded;
        }
    }
}

fn staging_error(code: LedgerErrorCode, diagnostic: &str) -> LedgerError {
    LedgerError::new(code, Some(diagnostic.to_owned()))
}

#[cfg(test)]
mod tests {
    use super::{
        AtomicCommitResult, AtomicPublication, AtomicPublicationError, AtomicPublicationStatus,
        AtomicTransactionRequest, InMemoryStagedLedger, LedgerPartitionVersion, StagingStatus,
        StagingToken,
    };
    use crate::{
        AccountCode, InMemoryLedger, LedgerErrorCode, LedgerPosting, LedgerStatus,
        LedgerTransaction, LedgerTransactionKind,
    };
    use sxb_types::{GenerationId, Money};

    fn generation() -> Result<GenerationId, sxb_types::DomainError> {
        GenerationId::from_numeric(1)
    }

    fn opening(
        account_id: &str,
        transaction_id: &str,
        idempotency_key: &str,
        tick: u64,
        amount: i64,
    ) -> Result<LedgerTransaction, crate::LedgerError> {
        let debit =
            LedgerPosting::debit_posting(AccountCode::CashFree, Money::from_minor_units(amount))?;
        let credit = LedgerPosting::credit_posting(
            AccountCode::ExternalFleet,
            Money::from_minor_units(amount),
        )?;
        LedgerTransaction::new(
            transaction_id.to_owned(),
            account_id.to_owned(),
            idempotency_key.to_owned(),
            tick,
            LedgerTransactionKind::OpeningBalance,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![credit, debit],
        )
    }

    #[test]
    fn prepared_candidate_is_invisible_until_commit() -> Result<(), Box<dyn std::error::Error>> {
        let transaction = opening("account-player", "tx-1", "key-1", 1, 10_000)?;
        let mut ledger = InMemoryStagedLedger::new(InMemoryLedger::new());
        let before = ledger.capture_snapshot()?;
        let prepared = ledger.prepare(
            transaction.clone(),
            generation()?,
            generation()?,
            Some(LedgerPartitionVersion::ZERO),
        );
        assert_eq!(prepared.status(), StagingStatus::Prepared);
        assert_eq!(
            prepared.version(),
            Some(LedgerPartitionVersion::from_count(1))
        );
        assert_eq!(ledger.capture_snapshot()?, before);
        assert_eq!(
            ledger.current_version("account-player"),
            LedgerPartitionVersion::ZERO
        );

        let token = prepared.token().cloned().ok_or_else(|| {
            std::io::Error::new(std::io::ErrorKind::InvalidData, "missing staging token")
        })?;
        let committed = ledger.commit(&token, generation()?);
        assert_eq!(committed.status(), StagingStatus::Committed);
        assert_eq!(
            committed.commit_result(),
            Some(crate::CommitResult::Committed)
        );
        assert_eq!(
            ledger.current_version("account-player"),
            LedgerPartitionVersion::from_count(1)
        );
        assert_eq!(
            ledger
                .find_committed_transaction("account-player", "tx-1")
                .cloned(),
            Some(transaction)
        );
        Ok(())
    }

    #[test]
    fn reservation_blocks_direct_commit_until_discard() -> Result<(), Box<dyn std::error::Error>> {
        let transaction = opening("account-player", "tx-1", "key-1", 1, 10_000)?;
        let mut ledger = InMemoryStagedLedger::default();
        let prepared = ledger.prepare(
            transaction.clone(),
            generation()?,
            generation()?,
            Some(LedgerPartitionVersion::ZERO),
        );
        let token = prepared.token().cloned().ok_or_else(|| {
            std::io::Error::new(std::io::ErrorKind::InvalidData, "missing staging token")
        })?;
        assert!(matches!(
            ledger.commit_direct(transaction.clone()),
            Err(error) if error.code() == LedgerErrorCode::TransactionIdConflict
        ));
        assert_eq!(ledger.discard(&token).status(), StagingStatus::Discarded);
        assert_eq!(ledger.discard(&token).status(), StagingStatus::Discarded);
        assert_eq!(
            ledger.commit(&token, generation()?).status(),
            StagingStatus::Rejected
        );
        assert_eq!(
            ledger.commit_direct(transaction),
            Ok(crate::CommitResult::Committed)
        );
        Ok(())
    }

    #[test]
    fn atomic_batch_commits_all_accounts_or_none() -> Result<(), Box<dyn std::error::Error>> {
        let first = opening("account-a", "tx-a", "key-a", 1, 1_000)?;
        let second = opening("account-b", "tx-b", "key-b", 1, 2_000)?;
        let mut ledger = InMemoryStagedLedger::default();
        let requests = vec![
            AtomicTransactionRequest::new(first, generation()?, LedgerPartitionVersion::ZERO),
            AtomicTransactionRequest::new(second, generation()?, LedgerPartitionVersion::ZERO),
        ];
        assert_eq!(
            ledger.execute_atomic_batch(&requests, generation()?),
            AtomicCommitResult::Committed
        );
        assert_eq!(
            ledger.current_version("account-a"),
            LedgerPartitionVersion::from_count(1)
        );
        assert_eq!(
            ledger.current_version("account-b"),
            LedgerPartitionVersion::from_count(1)
        );
        Ok(())
    }

    #[test]
    fn atomic_batch_rejects_one_bad_request_without_partial_publication(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let valid = opening("account-a", "tx-a", "key-a", 1, 1_000)?;
        let bad_version_request = AtomicTransactionRequest::new(
            valid,
            generation()?,
            LedgerPartitionVersion::from_count(9),
        );
        let mut ledger = InMemoryStagedLedger::default();
        assert!(matches!(
            ledger.execute_atomic_batch(&[bad_version_request], generation()?),
            AtomicCommitResult::Rejected(error)
                if error.code() == LedgerErrorCode::StagingVersionMismatch
        ));
        assert_eq!(
            ledger.current_version("account-a"),
            LedgerPartitionVersion::ZERO
        );
        Ok(())
    }

    #[test]
    fn atomic_publication_commits_ledger_and_callback() -> Result<(), Box<dyn std::error::Error>> {
        let transaction = opening("account-a", "tx-a", "key-a", 1, 1_000)?;
        let request =
            AtomicTransactionRequest::new(transaction, generation()?, LedgerPartitionVersion::ZERO);
        let mut ledger = InMemoryStagedLedger::default();
        let mut publication = TestPublication::new(None, None);

        let result = ledger.execute_atomic_batch_with_publication(
            &[request],
            generation()?,
            &mut publication,
        );

        assert_eq!(result.status(), AtomicPublicationStatus::Committed);
        assert_eq!(result.error(), None);
        assert_eq!(result.recovery_evidence(), None);
        assert_eq!(publication.publish_calls, 1);
        assert_eq!(publication.rollback_calls, 0);
        assert_eq!(
            ledger.current_version("account-a"),
            LedgerPartitionVersion::from_count(1)
        );
        Ok(())
    }

    #[test]
    fn atomic_publication_failure_restores_ledger_and_rolls_back_owner(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let transaction = opening("account-a", "tx-a", "key-a", 1, 1_000)?;
        let request =
            AtomicTransactionRequest::new(transaction, generation()?, LedgerPartitionVersion::ZERO);
        let mut ledger = InMemoryStagedLedger::default();
        let before = ledger.capture_snapshot()?;
        let mut publication = TestPublication::new(Some("owner publication failed"), None);

        let result = ledger.execute_atomic_batch_with_publication(
            &[request],
            generation()?,
            &mut publication,
        );

        assert_eq!(result.status(), AtomicPublicationStatus::Rejected);
        assert_eq!(
            result.error().map(crate::LedgerError::code),
            Some(LedgerErrorCode::AtomicPublicationRejected)
        );
        assert_eq!(result.recovery_evidence(), None);
        assert_eq!(publication.publish_calls, 1);
        assert_eq!(publication.rollback_calls, 1);
        assert_eq!(ledger.capture_snapshot()?, before);
        assert_eq!(
            ledger.current_version("account-a"),
            LedgerPartitionVersion::ZERO
        );
        Ok(())
    }

    #[test]
    fn atomic_publication_rollback_failure_requires_recovery(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let transaction = opening("account-a", "tx-a", "key-a", 1, 1_000)?;
        let request =
            AtomicTransactionRequest::new(transaction, generation()?, LedgerPartitionVersion::ZERO);
        let mut ledger = InMemoryStagedLedger::default();
        let before = ledger.capture_snapshot()?;
        let mut publication = TestPublication::new(
            Some("owner publication failed"),
            Some("owner rollback failed"),
        );

        let result = ledger.execute_atomic_batch_with_publication(
            &[request],
            generation()?,
            &mut publication,
        );

        assert_eq!(result.status(), AtomicPublicationStatus::RecoveryRequired);
        assert_eq!(
            result.error().map(crate::LedgerError::code),
            Some(LedgerErrorCode::AtomicRecoveryRequired)
        );
        assert!(result
            .recovery_evidence()
            .is_some_and(|value| value.contains("publication=rollback-failed")));
        assert_eq!(publication.publish_calls, 1);
        assert_eq!(publication.rollback_calls, 1);
        assert_eq!(ledger.capture_snapshot()?, before);
        Ok(())
    }

    #[test]
    fn atomic_publication_replay_and_validation_skip_callback(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let transaction = opening("account-a", "tx-a", "key-a", 1, 1_000)?;
        let request =
            AtomicTransactionRequest::new(transaction, generation()?, LedgerPartitionVersion::ZERO);
        let mut ledger = InMemoryStagedLedger::default();
        let mut first_publication = TestPublication::new(None, None);
        assert_eq!(
            ledger
                .execute_atomic_batch_with_publication(
                    std::slice::from_ref(&request),
                    generation()?,
                    &mut first_publication,
                )
                .status(),
            AtomicPublicationStatus::Committed
        );

        let mut replay_publication = TestPublication::new(None, None);
        let replay_request = AtomicTransactionRequest::new(
            request.transaction().clone(),
            generation()?,
            LedgerPartitionVersion::from_count(1),
        );
        let replay = ledger.execute_atomic_batch_with_publication(
            &[replay_request],
            generation()?,
            &mut replay_publication,
        );
        assert_eq!(replay.status(), AtomicPublicationStatus::Replayed);
        assert_eq!(replay_publication.publish_calls, 0);
        assert_eq!(replay_publication.rollback_calls, 0);

        let stale = AtomicTransactionRequest::new(
            opening("account-b", "tx-b", "key-b", 1, 2_000)?,
            generation()?,
            LedgerPartitionVersion::from_count(9),
        );
        let mut rejected_publication = TestPublication::new(None, None);
        let rejected = ledger.execute_atomic_batch_with_publication(
            &[stale],
            generation()?,
            &mut rejected_publication,
        );
        assert_eq!(rejected.status(), AtomicPublicationStatus::Rejected);
        assert_eq!(
            rejected.error().map(crate::LedgerError::code),
            Some(LedgerErrorCode::StagingVersionMismatch)
        );
        assert_eq!(rejected_publication.publish_calls, 0);
        assert_eq!(rejected_publication.rollback_calls, 0);
        Ok(())
    }

    #[test]
    fn generation_and_version_fences_discard_the_candidate(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let transaction = opening("account-player", "tx-1", "key-1", 1, 1_000)?;
        let current_generation = generation()?;
        let next_generation = GenerationId::from_numeric(2)?;
        let mut ledger = InMemoryStagedLedger::default();
        let generation_mismatch = ledger.prepare(
            transaction.clone(),
            next_generation,
            current_generation,
            Some(LedgerPartitionVersion::ZERO),
        );
        assert_eq!(
            generation_mismatch.error().map(crate::LedgerError::code),
            Some(LedgerErrorCode::StagingGenerationMismatch)
        );
        let version_mismatch = ledger.prepare(
            transaction.clone(),
            current_generation,
            current_generation,
            Some(LedgerPartitionVersion::from_count(1)),
        );
        assert_eq!(
            version_mismatch.error().map(crate::LedgerError::code),
            Some(LedgerErrorCode::StagingVersionMismatch)
        );

        let prepared = ledger.prepare(
            transaction,
            current_generation,
            current_generation,
            Some(LedgerPartitionVersion::ZERO),
        );
        let token = prepared.token().cloned().ok_or_else(|| {
            std::io::Error::new(std::io::ErrorKind::InvalidData, "missing staging token")
        })?;
        let stale = ledger.commit(&token, next_generation);
        assert_eq!(
            stale.error().map(crate::LedgerError::code),
            Some(LedgerErrorCode::StagingGenerationMismatch)
        );
        assert_eq!(
            ledger
                .commit(&token, current_generation)
                .error()
                .map(crate::LedgerError::code),
            Some(LedgerErrorCode::StagingDiscarded)
        );
        Ok(())
    }

    #[test]
    fn atomic_batch_rolls_back_earlier_accounts_when_a_later_request_fails(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let valid = opening("account-a", "tx-a", "key-a", 1, 1_000)?;
        let cash_out =
            LedgerPosting::credit_posting(AccountCode::CashFree, Money::from_minor_units(1_000))?;
        let external_in = LedgerPosting::debit_posting(
            AccountCode::ExternalFleet,
            Money::from_minor_units(1_000),
        )?;
        let invalid = LedgerTransaction::new(
            "tx-b".to_owned(),
            "account-b".to_owned(),
            "key-b".to_owned(),
            1,
            LedgerTransactionKind::Withdrawal,
            LedgerStatus::Committed,
            None,
            None,
            None,
            None,
            vec![external_in, cash_out],
        )?;
        let requests = [
            AtomicTransactionRequest::new(valid, generation()?, LedgerPartitionVersion::ZERO),
            AtomicTransactionRequest::new(invalid, generation()?, LedgerPartitionVersion::ZERO),
        ];
        let mut ledger = InMemoryStagedLedger::default();
        assert!(matches!(
            ledger.execute_atomic_batch(&requests, generation()?),
            AtomicCommitResult::Rejected(error)
                if error.code() == LedgerErrorCode::NegativeCashSubaccount
        ));
        assert_eq!(
            ledger.current_version("account-a"),
            LedgerPartitionVersion::ZERO
        );
        assert_eq!(
            ledger.current_version("account-b"),
            LedgerPartitionVersion::ZERO
        );
        Ok(())
    }

    #[test]
    fn stale_revision_fails_closed_without_version_change() -> Result<(), Box<dyn std::error::Error>>
    {
        let first = opening("account-player", "tx-1", "key-1", 1, 1_000)?;
        let second = opening("account-other", "tx-2", "key-2", 1, 1_000)?;
        let mut ledger = InMemoryStagedLedger::default();
        let prepared = ledger.prepare(
            first,
            generation()?,
            generation()?,
            Some(LedgerPartitionVersion::ZERO),
        );
        let token = prepared.token().cloned().ok_or_else(|| {
            std::io::Error::new(std::io::ErrorKind::InvalidData, "missing staging token")
        })?;
        ledger.commit_direct(second)?;
        let result = ledger.commit(&token, generation()?);
        assert_eq!(result.status(), StagingStatus::Rejected);
        assert_eq!(
            result.error().map(crate::LedgerError::code),
            Some(LedgerErrorCode::StagingStale)
        );
        Ok(())
    }

    #[test]
    fn shared_staging_fixture_matches_java_prepare_commit_and_replay(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let fixture = include_str!("../../../fixtures/ledger/opening-balance-v1.properties");
        let value = |key: &str| {
            fixture
                .lines()
                .find_map(|line| line.strip_prefix(&format!("{key}=")))
                .ok_or_else(|| format!("missing fixture key {key}"))
        };
        let generation = GenerationId::parse(value("generation")?)?;
        let expected_version =
            LedgerPartitionVersion::from_count(value("expectedStagedVersion")?.parse()?);
        let transaction = opening(
            value("accountId")?,
            value("transactionId")?,
            value("idempotencyKey")?,
            value("tick")?.parse()?,
            value("cashDebitMinor")?.parse()?,
        )?;
        let mut ledger = InMemoryStagedLedger::default();

        let prepared = ledger.prepare(
            transaction.clone(),
            generation,
            generation,
            Some(LedgerPartitionVersion::ZERO),
        );
        let duplicate = ledger.prepare(
            transaction.clone(),
            generation,
            generation,
            Some(LedgerPartitionVersion::ZERO),
        );
        assert_eq!(prepared.status(), StagingStatus::Prepared);
        assert_eq!(duplicate, prepared);
        assert_eq!(prepared.version(), Some(expected_version));
        assert_eq!(
            ledger.current_version(value("accountId")?),
            LedgerPartitionVersion::ZERO
        );
        assert!(ledger
            .find_committed_transaction(value("accountId")?, value("transactionId")?)
            .is_none());

        let token = prepared.token().cloned().ok_or_else(|| {
            std::io::Error::new(std::io::ErrorKind::InvalidData, "missing staging token")
        })?;
        let committed = ledger.commit(&token, generation);
        assert_eq!(committed.status(), StagingStatus::Committed);
        assert_eq!(ledger.commit(&token, generation), committed);
        assert_eq!(ledger.discard(&token), committed);
        assert_eq!(
            ledger.current_version(value("accountId")?),
            expected_version
        );

        let replay = ledger.prepare(transaction, generation, generation, Some(expected_version));
        assert_eq!(replay.status(), StagingStatus::Replayed);
        assert_eq!(replay.token(), None);
        assert_eq!(replay.commit_result(), Some(crate::CommitResult::Replayed));
        Ok(())
    }

    #[test]
    fn shared_atomic_batch_fixture_matches_java_commit() -> Result<(), Box<dyn std::error::Error>> {
        let fixture = include_str!("../../../fixtures/ledger/staging-atomic-batch-v1.properties");
        let value = |key: &str| {
            fixture
                .lines()
                .find_map(|line| line.strip_prefix(&format!("{key}=")))
                .ok_or_else(|| format!("missing fixture key {key}"))
        };
        let generation = GenerationId::parse(value("generation")?)?;
        let first = opening(
            value("firstAccountId")?,
            value("firstTransactionId")?,
            value("firstIdempotencyKey")?,
            value("firstTick")?.parse()?,
            value("firstAmountMinor")?.parse()?,
        )?;
        let second = opening(
            value("secondAccountId")?,
            value("secondTransactionId")?,
            value("secondIdempotencyKey")?,
            value("secondTick")?.parse()?,
            value("secondAmountMinor")?.parse()?,
        )?;
        let requests = [
            AtomicTransactionRequest::new(first, generation, LedgerPartitionVersion::ZERO),
            AtomicTransactionRequest::new(second, generation, LedgerPartitionVersion::ZERO),
        ];
        let mut ledger = InMemoryStagedLedger::default();
        assert_eq!(
            ledger.execute_atomic_batch(&requests, generation),
            AtomicCommitResult::Committed
        );
        assert_eq!(
            ledger.current_version(value("firstAccountId")?),
            LedgerPartitionVersion::from_count(1)
        );
        assert_eq!(
            ledger.current_version(value("secondAccountId")?),
            LedgerPartitionVersion::from_count(1)
        );
        Ok(())
    }

    #[test]
    fn unknown_token_is_rejected_without_mutation() -> Result<(), sxb_types::DomainError> {
        let mut ledger = InMemoryStagedLedger::default();
        let unknown = StagingToken(999);
        assert!(matches!(
            ledger.commit(&unknown, generation()?),
            result if result.status() == StagingStatus::Rejected
        ));
        Ok(())
    }

    struct TestPublication {
        publish_failure: Option<&'static str>,
        rollback_failure: Option<&'static str>,
        publish_calls: usize,
        rollback_calls: usize,
    }

    impl TestPublication {
        fn new(
            publish_failure: Option<&'static str>,
            rollback_failure: Option<&'static str>,
        ) -> Self {
            Self {
                publish_failure,
                rollback_failure,
                publish_calls: 0,
                rollback_calls: 0,
            }
        }
    }

    impl AtomicPublication for TestPublication {
        fn publish(&mut self) -> Result<(), AtomicPublicationError> {
            self.publish_calls = self.publish_calls.saturating_add(1);
            match self.publish_failure {
                Some(diagnostic) => Err(AtomicPublicationError::new(diagnostic)),
                None => Ok(()),
            }
        }

        fn rollback(&mut self) -> Result<(), AtomicPublicationError> {
            self.rollback_calls = self.rollback_calls.saturating_add(1);
            match self.rollback_failure {
                Some(diagnostic) => Err(AtomicPublicationError::new(diagnostic)),
                None => Ok(()),
            }
        }
    }
}
