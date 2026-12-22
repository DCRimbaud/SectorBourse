//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/production_diagnostics.rs
//! Crate：sxb-application
//!
//! 职责：
//!   把 flight recorder、incident 包和固定配额 incident store 组合为单个 Campaign 会话独占的
//!   生产诊断 owner，维护有界动作环、重复 incident 累计语义和最后完整 flight 快照。
//!
//! 边界与不变量：
//!   本模块不读取游戏对象或环境变量，全部时间、路径、配额和宿主上下文由调用方注入；磁盘错误
//!   不改变业务调用结果。包与快照均先验证完整字节再原子提交，失败保留旧提交依赖底层存储恢复。
//!
//! 失败语义：
//!   无效标识、超长脱敏文本、计数器耗尽、编码冲突和文件系统失败返回稳定错误；重复 incident
//!   保留首次发生时间、更新最后时间并受检累计次数。快照写入失败不回滚已提交 incident。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, VecDeque};
use std::error::Error;
use std::fmt::{Display, Formatter};
use std::path::{Component, Path, PathBuf};
use sxb_flight_recorder::{
    decode_snapshot, encode_snapshot, AnomalyFlags, BoundaryRecord, FlightRecorder, Identifier,
    MonotonicTimestamp, RecordKind, RecordedBoundary, RecorderError, SnapshotError, Stage,
    StateHash,
};
use sxb_incident::{
    ActionBoundary, ActionPhase, ActionRecord, EnvironmentContext, FailureOperation,
    FailureRecoverability, FailureSemantics, FailureSeverity, IncidentCodecError, IncidentPackage,
    RecentActionRing, RedactedText, RetrySemantics, SafeIdentifier,
};
use sxb_incident_store::{
    FileSystem, FsError, IncidentStore, PublishSummary, StoreError, StorePolicy,
};

/// 生产 incident 存储允许保留的包文件数量配额。
pub const DIAGNOSTIC_STORE_FILES: usize = 32;

/// 生产 incident 存储允许保留的包总字节配额。
pub const DIAGNOSTIC_STORE_BYTES: u64 = 16_777_216;

/// 单个 Campaign 会话 flight recorder 的固定记录容量。
pub const DIAGNOSTIC_FLIGHT_CAPACITY: usize = 512;

/// 单个 Campaign 会话近期动作环的固定容量。
pub const DIAGNOSTIC_ACTION_RING_CAPACITY: u32 = 256;

/// 单个 Campaign 会话跟踪重复 incident 的固定历史容量。
pub const DIAGNOSTIC_INCIDENT_HISTORY: usize = 64;

/// 最后完整 flight 快照的固定文件名。
pub const FLIGHT_SNAPSHOT_FILE_NAME: &str = "flight.sxb";

/// 最后完整 flight 快照的固定临时文件名。
pub const FLIGHT_SNAPSHOT_TEMP_FILE_NAME: &str = "flight.sxb.tmp";

const INCIDENT_ID_PREFIX: &str = "sxb-incident-v1-";
const LOGICAL_KEY_LIMIT: usize = 160;

/// 生产诊断会话的注入式打开参数。
#[derive(Clone, Debug)]
pub struct DiagnosticSessionConfigV1 {
    /// 当前 Campaign 会话的稳定诊断作用域 ID。
    pub session_id: String,
    /// incident store 与 flight 快照共享的绝对诊断根目录。
    pub root: PathBuf,
    /// 固定数量与字节配额。
    pub policy: StorePolicy,
    /// flight recorder 固定逻辑容量。
    pub flight_capacity: usize,
    /// 近期诊断动作环固定逻辑容量。
    pub action_ring_capacity: u32,
    /// 重复 incident 跟踪容量。
    pub history_capacity: usize,
    /// 当前构建与宿主的不可变环境上下文。
    pub environment: EnvironmentContext,
    /// 当前会话固定的可选配置上下文。
    pub config: Option<sxb_incident::ConfigContext>,
}

/// 一条请求或宿主边界的不可变输入。
#[derive(Clone, Copy, Debug)]
pub struct DiagnosticBoundaryInputV1<'a> {
    /// 正常边界或故障 incident 记录类别。
    pub kind: RecordKind,
    /// 调用方注入的单调开始 tick。
    pub started_tick: u64,
    /// 调用方注入的单调结束 tick。
    pub finished_tick: u64,
    /// 当前业务 generation 的稳定 64 位诊断投影。
    pub generation: u64,
    /// 当前业务提交序列。
    pub sequence: u64,
    /// 当前游戏日。
    pub game_day: u64,
    /// 当前游戏 tick。
    pub tick: u64,
    /// 当前账本 tick。
    pub ledger_tick: u64,
    /// 当前已提交状态哈希原始 32 字节。
    pub state_hash: [u8; 32],
    /// 可选稳定 operationId。
    pub operation_id: Option<&'a str>,
    /// 可选单次 attemptId。
    pub attempt_id: Option<&'a str>,
    /// 单次尝试序号，必须大于零。
    pub attempt_number: u32,
    /// 稳定动作名称。
    pub action: &'a str,
    /// 稳定结果码，可为空。
    pub outcome_code: Option<&'a str>,
    /// 调用方提供的不可信单行摘要，由 incident core 脱敏。
    pub summary: &'a str,
    /// 调用方注入的 Unix 毫秒时间。
    pub at_unix_millis: u64,
    /// 动作在宿主边界中的类别。
    pub action_boundary: ActionBoundary,
    /// 动作阶段。
    pub action_phase: ActionPhase,
}

/// 一次故障 incident 的不可变语义输入。
#[derive(Clone, Copy, Debug)]
pub struct DiagnosticIncidentInputV1<'a> {
    /// 可选既有 incidentId；空时由会话 id、逻辑键与原因码确定性派生。
    pub incident_id: Option<&'a str>,
    /// 仅用于重复归类的可见 ASCII 逻辑键。
    pub incident_key: &'a str,
    /// 稳定机器原因码。
    pub reason_code: &'a str,
    /// 玩家文案本地化键。
    pub player_message_key: &'a str,
    /// 失败严重度。
    pub severity: FailureSeverity,
    /// 失败可恢复性。
    pub recoverability: FailureRecoverability,
    /// 失败对业务状态的影响声明。
    pub business_state_effect: sxb_incident::BusinessStateEffect,
    /// 可选操作 ID；空时由 incidentId 派生。
    pub operation_id: Option<&'a str>,
    /// 操作尝试序号，必须大于零。
    pub attempt_number: u32,
    /// 是否允许重试。
    pub retryable: bool,
    /// 是否要求相同请求幂等重放。
    pub idempotent_replay: bool,
    /// 重试是否必须复用同一 operationId。
    pub same_operation_id_required: bool,
    /// 已由调用方构造的不可信单行故障摘要。
    pub summary: &'a str,
    /// 调用方注入的本次观测 Unix 毫秒。
    pub at_unix_millis: u64,
}

/// 单条边界写入的稳定回执。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct DiagnosticBoundaryReceiptV1 {
    /// 是否淘汰了窗口中最旧记录。
    pub evicted_oldest: bool,
    /// 写后保留记录数。
    pub retained_count: usize,
    /// 当前窗口周期累计接收记录数。
    pub accepted_count: u128,
    /// 当前窗口周期累计淘汰记录数。
    pub dropped_count: u128,
    /// 写入时检测到的异常位集。
    pub anomalies: AnomalyFlags,
    /// 精确耗时；倒置时间范围时为空。
    pub elapsed_ticks: Option<u64>,
}

/// 已成功原子写入的 flight 快照元数据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FlightSnapshotPublicationV1 {
    /// 快照声明的固定逻辑容量。
    pub capacity: usize,
    /// 当前保留记录数。
    pub retained_count: usize,
    /// 当前窗口累计接收数。
    pub accepted_count: u128,
    /// 当前窗口累计淘汰数。
    pub dropped_count: u128,
    /// 稳定快照二进制字节数。
    pub encoded_bytes: u64,
    /// 稳定快照 SHA-256 小写十六进制文本。
    pub sha256_hex: String,
}

/// 一次 incident 捕获的稳定结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DiagnosticIncidentReceiptV1 {
    /// 稳定 incident ID。
    pub incident_id: String,
    /// 当前已累计发生次数。
    pub occurrence_count: u64,
    /// 首次观测 Unix 毫秒。
    pub first_seen_unix_millis: u64,
    /// 最近观测 Unix 毫秒。
    pub last_seen_unix_millis: u64,
    /// 已提交 incident store 序号。
    pub store_sequence: u64,
    /// 发布后被配额轮转的旧包序号。
    pub evicted_sequences: Vec<u64>,
    /// 当前保留的已提交包数量。
    pub store_records: usize,
    /// 边界写入回执。
    pub boundary: DiagnosticBoundaryReceiptV1,
    /// 最后 flight 快照成功落盘时的元数据；写入失败时为空。
    pub flight_snapshot: Option<FlightSnapshotPublicationV1>,
    /// flight 快照写入失败的稳定错误码；成功时为空。
    pub snapshot_error_code: Option<&'static str>,
}

/// 显式刷盘、恢复与 flight 快照读取结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DiagnosticFlushReportV1 {
    /// incident store 显式恢复是否成功。
    pub store_healthy: bool,
    /// incident store 恢复失败时的稳定错误码。
    pub store_error_code: Option<&'static str>,
    /// 当前已提交 incident 数量。
    pub store_records: usize,
    /// 刷盘后是否仍要求恢复。
    pub recovery_required: bool,
    /// 最后 flight 快照成功落盘时的元数据。
    pub flight_snapshot: Option<FlightSnapshotPublicationV1>,
    /// 成功落盘快照的完整十六进制字节，可直接离线解析。
    pub flight_snapshot_hex: Option<String>,
    /// flight 快照编码或文件提交失败时的稳定错误码。
    pub snapshot_error_code: Option<&'static str>,
}

/// 生产诊断会话稳定错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum DiagnosticSessionErrorV1 {
    /// 注入参数或协议值无效。
    InvalidInput(&'static str),
    /// flight recorder 拒绝写入或快照。
    FlightRecorder(RecorderError),
    /// 稳定 flight 快照编码或解码失败。
    FlightSnapshot(SnapshotError),
    /// incident 模型或包编码失败。
    Incident(IncidentCodecError),
    /// incident store 打开、恢复或发布失败。
    Store(StoreError),
    /// flight 快照文件端口失败。
    FlightFile {
        /// 失败发生的固定步骤。
        operation: &'static str,
        /// 文件系统端口返回的稳定错误。
        source: FsError,
    },
}

impl DiagnosticSessionErrorV1 {
    /// 返回稳定、可分支、无线程或路径文本的诊断错误码。
    #[must_use]
    pub fn code(&self) -> &'static str {
        match self {
            Self::InvalidInput(_) => "SXB-DIAG-INPUT",
            Self::FlightRecorder(_) => "SXB-DIAG-FLIGHT",
            Self::FlightSnapshot(_) => "SXB-DIAG-FLIGHT",
            Self::Incident(_) => "SXB-DIAG-PACKAGE",
            Self::Store(error) => store_error_code(error),
            Self::FlightFile { .. } => "SXB-DIAG-FLIGHT-FILE",
        }
    }
}

impl Display for DiagnosticSessionErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::InvalidInput(field) => write!(formatter, "invalid diagnostic input: {field}"),
            Self::FlightRecorder(error) => write!(formatter, "flight recorder: {error}"),
            Self::FlightSnapshot(error) => write!(formatter, "flight snapshot: {error}"),
            Self::Incident(error) => write!(formatter, "incident package: {error}"),
            Self::Store(error) => write!(formatter, "incident store: {error}"),
            Self::FlightFile { operation, source } => {
                write!(formatter, "flight snapshot {operation} failed: {source}")
            }
        }
    }
}

impl Error for DiagnosticSessionErrorV1 {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        match self {
            Self::FlightRecorder(error) => Some(error),
            Self::FlightSnapshot(error) => Some(error),
            Self::Incident(error) => Some(error),
            Self::Store(error) => Some(error),
            Self::FlightFile { source, .. } => Some(source),
            Self::InvalidInput(_) => None,
        }
    }
}

impl From<RecorderError> for DiagnosticSessionErrorV1 {
    fn from(error: RecorderError) -> Self {
        Self::FlightRecorder(error)
    }
}

impl From<SnapshotError> for DiagnosticSessionErrorV1 {
    fn from(error: SnapshotError) -> Self {
        Self::FlightSnapshot(error)
    }
}

impl From<IncidentCodecError> for DiagnosticSessionErrorV1 {
    fn from(error: IncidentCodecError) -> Self {
        Self::Incident(error)
    }
}

impl From<StoreError> for DiagnosticSessionErrorV1 {
    fn from(error: StoreError) -> Self {
        Self::Store(error)
    }
}

/// 返回 incident store 错误对应的稳定诊断码。
#[must_use]
pub fn store_error_code(error: &StoreError) -> &'static str {
    match error {
        StoreError::InvalidRoot
        | StoreError::InvalidPolicy { .. }
        | StoreError::PackageExceedsQuota { .. } => "SXB-DIAG-STORE-POLICY",
        StoreError::InvalidPackage(_) | StoreError::ReferencedPackageInvalid { .. } => {
            "SXB-DIAG-PACKAGE"
        }
        StoreError::IndexCorrupt(_) => "SXB-DIAG-STORE-INDEX",
        StoreError::IndexMissingWithPackages { .. }
        | StoreError::ReferencedPackageMissing { .. }
        | StoreError::ReferencedPackageSizeMismatch { .. }
        | StoreError::ReferencedPackageDigestMismatch { .. }
        | StoreError::UnexpectedArtifactKind { .. } => "SXB-DIAG-STORE-RECOVERY",
        StoreError::RotationDeleteFailed { .. } => "SXB-DIAG-STORE-ROTATION",
        StoreError::FileSystem { source, .. } => fs_error_code(source),
        StoreError::SequenceExhausted
        | StoreError::IndexEncodeOverflow
        | StoreError::ReadbackMismatch { .. }
        | StoreError::StoredIncidentNotFound(_) => "SXB-DIAG-STORE",
    }
}

fn fs_error_code(error: &FsError) -> &'static str {
    match error.kind() {
        sxb_incident_store::FsErrorKind::DiskFull => "SXB-DIAG-DISK-FULL",
        sxb_incident_store::FsErrorKind::ReadOnlyFilesystem => "SXB-DIAG-DISK-READ-ONLY",
        sxb_incident_store::FsErrorKind::PermissionDenied => "SXB-DIAG-DISK-PERMISSION",
        sxb_incident_store::FsErrorKind::NotFound => "SXB-DIAG-DISK-NOT-FOUND",
        sxb_incident_store::FsErrorKind::AlreadyExists => "SXB-DIAG-DISK-CONFLICT",
        sxb_incident_store::FsErrorKind::InvalidInput => "SXB-DIAG-DISK-INPUT",
        sxb_incident_store::FsErrorKind::Other => "SXB-DIAG-DISK-IO",
    }
}

/// 单个 Campaign 会话独占的生产诊断 owner。
#[derive(Debug)]
pub struct DiagnosticSession<F: FileSystem + Clone> {
    store: IncidentStore<F>,
    snapshot_fs: F,
    root: PathBuf,
    session_id: String,
    environment: EnvironmentContext,
    config: Option<sxb_incident::ConfigContext>,
    flight: FlightRecorder,
    action_ring_capacity: u32,
    recent_wall_millis: VecDeque<u64>,
    incident_history_capacity: usize,
    incident_history: BTreeMap<String, FailureSemantics>,
    incident_history_order: VecDeque<String>,
}

impl<F: FileSystem + Clone> DiagnosticSession<F> {
    /// 打开或恢复固定诊断目录，并预分配全部会话级有界结构。
    pub fn open(
        store_fs: F,
        snapshot_fs: F,
        config: DiagnosticSessionConfigV1,
    ) -> Result<Self, DiagnosticSessionErrorV1> {
        validate_root(&config.root)?;
        SafeIdentifier::new(config.session_id.clone())
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("session id"))?;
        let history_capacity = if config.history_capacity == 0 {
            return Err(DiagnosticSessionErrorV1::InvalidInput("history capacity"));
        } else {
            config.history_capacity
        };
        let store = IncidentStore::open(store_fs, config.root.clone(), config.policy)?;
        let flight = FlightRecorder::new(config.flight_capacity)?;
        RecentActionRing::new(config.action_ring_capacity)?;
        let mut recent_wall_millis = VecDeque::new();
        recent_wall_millis
            .try_reserve_exact(config.flight_capacity)
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("wall-time buffer"))?;
        Ok(Self {
            store,
            snapshot_fs,
            root: config.root,
            session_id: config.session_id,
            environment: config.environment,
            config: config.config,
            flight,
            action_ring_capacity: config.action_ring_capacity,
            recent_wall_millis,
            incident_history_capacity: history_capacity,
            incident_history: BTreeMap::new(),
            incident_history_order: VecDeque::new(),
        })
    }

    /// 记录一条有界请求或宿主边界；任一步失败都不保留部分窗口变更。
    pub fn record_boundary(
        &mut self,
        input: &DiagnosticBoundaryInputV1<'_>,
    ) -> Result<DiagnosticBoundaryReceiptV1, DiagnosticSessionErrorV1> {
        if input.attempt_number == 0 {
            return Err(DiagnosticSessionErrorV1::InvalidInput("attempt number"));
        }
        let operation_id = input
            .operation_id
            .map(Identifier::new)
            .transpose()
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("operation id"))?;
        let attempt_id = input
            .attempt_id
            .map(Identifier::new)
            .transpose()
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("attempt id"))?;
        let record = BoundaryRecord {
            kind: input.kind,
            stage: stage_for_boundary(input.action_boundary),
            started_at: MonotonicTimestamp::new(input.started_tick),
            finished_at: MonotonicTimestamp::new(input.finished_tick),
            operation_id,
            attempt_id,
            generation: input.generation,
            sequence: input.sequence,
            game_day: input.game_day,
            tick: input.tick,
            ledger_tick: input.ledger_tick,
            state_hash: StateHash::from_bytes(input.state_hash),
        };
        let elapsed_ticks = record.elapsed_ticks();
        let flight_receipt = self.flight.record(record)?;
        if self.recent_wall_millis.len() >= self.flight.capacity() {
            self.recent_wall_millis.pop_front();
        }
        self.recent_wall_millis.push_back(input.at_unix_millis);
        Ok(DiagnosticBoundaryReceiptV1 {
            evicted_oldest: flight_receipt.evicted_oldest(),
            retained_count: flight_receipt.retained_count(),
            accepted_count: flight_receipt.accepted_count(),
            dropped_count: flight_receipt.dropped_count(),
            anomalies: flight_receipt.anomalies(),
            elapsed_ticks,
        })
    }

    /// 记录一次故障边界、累计重复 incident，并原子发布新的不可变 incident 包。
    pub fn capture_incident(
        &mut self,
        boundary: DiagnosticBoundaryInputV1<'_>,
        incident: DiagnosticIncidentInputV1<'_>,
    ) -> Result<DiagnosticIncidentReceiptV1, DiagnosticSessionErrorV1> {
        if incident.attempt_number == 0 {
            return Err(DiagnosticSessionErrorV1::InvalidInput("attempt number"));
        }
        validate_incident_key(incident.incident_key)?;
        let boundary_receipt = self.record_boundary(&boundary)?;
        let recent_actions = self.recent_action_ring(&boundary)?;
        let reason_code = SafeIdentifier::new(incident.reason_code)
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("reason code"))?;
        let player_message_key = SafeIdentifier::new(incident.player_message_key)
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("player message key"))?;
        let summary = RedactedText::from_untrusted(incident.summary)?;
        let incident_id = match incident.incident_id {
            Some(value) => {
                validate_incident_id(value)?;
                value.to_owned()
            }
            None => derive_incident_id(
                &self.session_id,
                incident.incident_key,
                reason_code.as_str(),
            ),
        };
        let operation_id = match incident.operation_id {
            Some(value) => SafeIdentifier::new(value)
                .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("operation id"))?,
            None => SafeIdentifier::new(format!(
                "diag-operation-{}",
                incident_id
                    .strip_prefix(INCIDENT_ID_PREFIX)
                    .unwrap_or("invalid")
            ))
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("operation id"))?,
        };
        let failure = if let Some(existing) = self.incident_history.get(&incident_id) {
            let mut repeated = existing.clone();
            let observed = incident.at_unix_millis.max(repeated.last_seen_unix_millis);
            repeated.observe_repetition(observed)?;
            repeated
        } else {
            FailureSemantics::new(
                SafeIdentifier::new(incident_id.clone())
                    .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("incident id"))?,
                reason_code,
                player_message_key,
                incident.severity,
                incident.recoverability,
                incident.business_state_effect,
                FailureOperation {
                    operation_id,
                    attempt_id: incident.attempt_number,
                },
                RetrySemantics {
                    retryable: incident.retryable,
                    idempotent_replay: incident.idempotent_replay,
                    same_operation_id_required: incident.same_operation_id_required,
                },
                incident.at_unix_millis,
                incident.at_unix_millis,
                1,
                summary,
            )?
        };
        let package = IncidentPackage::new(
            self.environment.clone(),
            self.config.clone(),
            None,
            recent_actions,
            failure.clone(),
        );
        let encoded = package.encode()?;
        // 本次故障已在运行期发生；即使包发布失败也保留累计次数和首末时间，磁盘恢复后的下一次成功包必须带上它。
        self.remember_incident(&incident_id, failure.clone());
        let published = self.store.publish(&encoded)?;
        let (flight_snapshot, snapshot_error_code) = match self.persist_flight_snapshot() {
            Ok((publication, _)) => (Some(publication), None),
            Err(error) => (None, Some(error.code())),
        };
        Ok(receipt_from_publish(
            published,
            &failure,
            boundary_receipt,
            self.store.records().len(),
            flight_snapshot,
            snapshot_error_code,
        ))
    }

    /// 显式恢复 incident store 并原子刷新最后完整 flight 快照。
    #[must_use]
    pub fn flush(&mut self) -> DiagnosticFlushReportV1 {
        let store_error_code = if self.store.is_recovery_required() {
            match self.store.recover() {
                Ok(_) => None,
                Err(error) => Some(store_error_code(&error)),
            }
        } else {
            None
        };
        let (snapshot, snapshot_hex, snapshot_error) = match self.persist_flight_snapshot() {
            Ok((publication, encoded_hex)) => (Some(publication), Some(encoded_hex), None),
            Err(error) => (None, None, Some(error.code())),
        };
        DiagnosticFlushReportV1 {
            store_healthy: store_error_code.is_none() && !self.store.is_recovery_required(),
            store_error_code,
            store_records: self.store.records().len(),
            recovery_required: self.store.is_recovery_required(),
            flight_snapshot: snapshot,
            flight_snapshot_hex: snapshot_hex,
            snapshot_error_code: snapshot_error,
        }
    }

    /// 返回当前 incident store 已提交记录数。
    #[must_use]
    pub fn stored_incident_count(&self) -> usize {
        self.store.records().len()
    }

    fn recent_action_ring(
        &self,
        latest: &DiagnosticBoundaryInputV1<'_>,
    ) -> Result<RecentActionRing, DiagnosticSessionErrorV1> {
        let snapshot = self.flight.snapshot()?;
        let configured = usize::try_from(self.action_ring_capacity)
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("action ring capacity"))?;
        let effective_capacity = configured.min(snapshot.capacity());
        let effective_capacity_u32 = u32::try_from(effective_capacity)
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("action ring capacity"))?;
        let tail_start = snapshot.records().len().saturating_sub(effective_capacity);
        let tail = snapshot
            .records()
            .get(tail_start..)
            .ok_or(DiagnosticSessionErrorV1::InvalidInput("action ring tail"))?;
        let wall_start = self.recent_wall_millis.len().saturating_sub(tail.len());
        let tail_u64 = u64::try_from(tail.len())
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("action ring length"))?;
        let end_sequence = u64::try_from(snapshot.accepted_count()).unwrap_or(u64::MAX);
        let first_sequence = end_sequence.saturating_sub(tail_u64).saturating_add(1);
        let mut actions = Vec::new();
        actions
            .try_reserve_exact(tail.len())
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("action ring allocation"))?;
        for (index, record) in tail.iter().enumerate() {
            let at_unix_millis = self
                .recent_wall_millis
                .get(wall_start.saturating_add(index))
                .copied()
                .unwrap_or(latest.at_unix_millis);
            let sequence = first_sequence
                .checked_add(
                    u64::try_from(index)
                        .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("action sequence"))?,
                )
                .ok_or(DiagnosticSessionErrorV1::InvalidInput("action sequence"))?;
            let is_latest = index.saturating_add(1) == tail.len();
            actions.push(action_from_record(
                record,
                at_unix_millis,
                sequence,
                is_latest.then_some(latest),
            )?);
        }
        let discarded_u128 = snapshot
            .accepted_count()
            .saturating_sub(u128::try_from(tail.len()).unwrap_or(u128::MAX));
        let discarded_count = u64::try_from(discarded_u128).unwrap_or(u64::MAX);
        Ok(RecentActionRing::from_retained(
            effective_capacity_u32,
            discarded_count,
            actions,
        )?)
    }

    fn remember_incident(&mut self, incident_id: &str, failure: FailureSemantics) {
        if !self.incident_history.contains_key(incident_id) {
            while self.incident_history.len() >= self.incident_history_capacity {
                if let Some(oldest) = self.incident_history_order.pop_front() {
                    self.incident_history.remove(&oldest);
                } else {
                    break;
                }
            }
            self.incident_history_order
                .push_back(incident_id.to_owned());
        }
        self.incident_history
            .insert(incident_id.to_owned(), failure);
    }

    fn persist_flight_snapshot(
        &mut self,
    ) -> Result<(FlightSnapshotPublicationV1, String), DiagnosticSessionErrorV1> {
        let snapshot = self.flight.snapshot()?;
        let encoded = encode_snapshot(&snapshot)?;
        let validated = decode_snapshot(&encoded)?;
        if validated != snapshot {
            return Err(DiagnosticSessionErrorV1::FlightSnapshot(
                SnapshotError::ChecksumMismatch,
            ));
        }
        let temp = self.root.join(FLIGHT_SNAPSHOT_TEMP_FILE_NAME);
        let final_path = self.root.join(FLIGHT_SNAPSHOT_FILE_NAME);
        write_flight_file(&mut self.snapshot_fs, "write-temp", &temp, &encoded)?;
        write_flight_sync(&mut self.snapshot_fs, "sync-temp", &temp)?;
        let temporary = write_flight_read(&mut self.snapshot_fs, "read-temp", &temp)?;
        if temporary != encoded {
            return Err(DiagnosticSessionErrorV1::InvalidInput(
                "flight temp readback",
            ));
        }
        self.snapshot_fs
            .rename_replace(&temp, &final_path)
            .map_err(|source| DiagnosticSessionErrorV1::FlightFile {
                operation: "rename",
                source,
            })?;
        self.snapshot_fs
            .sync_directory(&self.root)
            .map_err(|source| DiagnosticSessionErrorV1::FlightFile {
                operation: "sync-directory",
                source,
            })?;
        let published = write_flight_read(&mut self.snapshot_fs, "read-published", &final_path)?;
        if published != encoded {
            return Err(DiagnosticSessionErrorV1::InvalidInput(
                "flight published readback",
            ));
        }
        decode_snapshot(&published)?;
        let digest = Sha256::digest(&encoded);
        let encoded_bytes = u64::try_from(encoded.len())
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("length"))?;
        let publication = FlightSnapshotPublicationV1 {
            capacity: validated.capacity(),
            retained_count: validated.len(),
            accepted_count: validated.accepted_count(),
            dropped_count: validated.dropped_count(),
            encoded_bytes,
            sha256_hex: hex_lower(digest.as_slice()),
        };
        Ok((publication, hex_lower(&encoded)))
    }
}

fn validate_root(root: &Path) -> Result<(), DiagnosticSessionErrorV1> {
    if !root.is_absolute()
        || root
            .components()
            .any(|component| matches!(component, Component::ParentDir | Component::CurDir))
    {
        return Err(DiagnosticSessionErrorV1::InvalidInput("absolute root"));
    }
    Ok(())
}

fn validate_visible_ascii(
    value: &str,
    field: &'static str,
) -> Result<(), DiagnosticSessionErrorV1> {
    let bytes = value.as_bytes();
    if bytes.is_empty()
        || bytes.len() > LOGICAL_KEY_LIMIT
        || bytes.iter().any(|byte| *byte < 0x21 || *byte > 0x7e)
    {
        return Err(DiagnosticSessionErrorV1::InvalidInput(field));
    }
    Ok(())
}

fn validate_incident_key(value: &str) -> Result<(), DiagnosticSessionErrorV1> {
    validate_visible_ascii(value, "incident key")
}

fn validate_incident_id(value: &str) -> Result<(), DiagnosticSessionErrorV1> {
    let Some(digest) = value.strip_prefix(INCIDENT_ID_PREFIX) else {
        return Err(DiagnosticSessionErrorV1::InvalidInput("incident id"));
    };
    if digest.len() != 64
        || !digest
            .bytes()
            .all(|byte| matches!(byte, b'0'..=b'9' | b'a'..=b'f'))
    {
        return Err(DiagnosticSessionErrorV1::InvalidInput("incident id"));
    }
    Ok(())
}

fn derive_incident_id(session_id: &str, incident_key: &str, reason_code: &str) -> String {
    let mut digest = Sha256::new();
    digest.update(b"SXB_PRODUCTION_INCIDENT_ID_V1");
    update_length_prefixed(&mut digest, session_id);
    update_length_prefixed(&mut digest, incident_key);
    update_length_prefixed(&mut digest, reason_code);
    format!(
        "{INCIDENT_ID_PREFIX}{}",
        hex_lower(digest.finalize().as_slice())
    )
}

fn update_length_prefixed(digest: &mut Sha256, value: &str) {
    let bytes = value.as_bytes();
    let length = u32::try_from(bytes.len()).unwrap_or(u32::MAX);
    digest.update(length.to_be_bytes());
    digest.update(bytes);
}

fn stage_for_boundary(boundary: ActionBoundary) -> Stage {
    match boundary {
        ActionBoundary::UiInput => Stage::COMMAND,
        ActionBoundary::JniBoundary => Stage::JNI,
        ActionBoundary::TickBoundary => Stage::TICK,
        ActionBoundary::SaveBoundary => Stage::SAVE,
        ActionBoundary::WalletBoundary => Stage::WALLET,
        ActionBoundary::DividendBoundary => Stage::DIVIDEND,
        ActionBoundary::Diagnostics => Stage::DIAGNOSTIC_WRITE,
    }
}

fn action_boundary_for_stage(stage: Stage) -> ActionBoundary {
    match stage {
        Stage::COMMAND => ActionBoundary::UiInput,
        Stage::TICK | Stage::MARKET => ActionBoundary::TickBoundary,
        Stage::SAVE | Stage::LOAD => ActionBoundary::SaveBoundary,
        Stage::WALLET => ActionBoundary::WalletBoundary,
        Stage::DIVIDEND => ActionBoundary::DividendBoundary,
        Stage::DIAGNOSTIC_WRITE | Stage::DIAGNOSTIC_FLUSH | Stage::INCIDENT => {
            ActionBoundary::Diagnostics
        }
        _ => ActionBoundary::JniBoundary,
    }
}

fn action_from_record(
    record: &RecordedBoundary,
    at_unix_millis: u64,
    sequence: u64,
    latest: Option<&DiagnosticBoundaryInputV1<'_>>,
) -> Result<ActionRecord, DiagnosticSessionErrorV1> {
    let (action, phase, outcome_code, summary) = match latest {
        Some(boundary) => {
            let action = SafeIdentifier::new(boundary.action)
                .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("action"))?;
            let outcome = boundary
                .outcome_code
                .map(SafeIdentifier::new)
                .transpose()
                .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("outcome code"))?;
            let summary = RedactedText::from_untrusted(boundary.summary)?;
            (action, boundary.action_phase, outcome, summary)
        }
        None => {
            let action = SafeIdentifier::new(format!("stage-{}", record.stage().code()))
                .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("action"))?;
            let phase = if record.kind() == RecordKind::Incident || record.elapsed_ticks().is_none()
            {
                ActionPhase::Failed
            } else {
                ActionPhase::Completed
            };
            let outcome = if record.kind() == RecordKind::Incident {
                Some(
                    SafeIdentifier::new("SXB-DIAG-INCIDENT")
                        .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("outcome code"))?,
                )
            } else {
                None
            };
            let summary = RedactedText::from_untrusted(&format!(
                "stage={};generation={};sequence={};anomalies={:#06x}",
                record.stage().code(),
                record.generation(),
                record.sequence(),
                record.anomalies().bits()
            ))?;
            (action, phase, outcome, summary)
        }
    };
    let operation_id = match record.operation_id() {
        Some(value) => SafeIdentifier::new(value.as_str().to_owned())
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("operation id"))?,
        None => SafeIdentifier::new("legacy-operation")
            .map_err(|_| DiagnosticSessionErrorV1::InvalidInput("operation id"))?,
    };
    // latest 边界携带当前重试次数；更早的 flight 记录只保留文本 attemptedId，缺失数字序号时保守为 1。
    let attempt_id = latest.map_or(1, |boundary| boundary.attempt_number);
    Ok(ActionRecord {
        sequence,
        at_unix_millis,
        boundary: action_boundary_for_stage(record.stage()),
        action,
        phase,
        operation_id,
        attempt_id,
        outcome_code,
        summary,
    })
}

fn receipt_from_publish(
    published: PublishSummary,
    failure: &FailureSemantics,
    boundary: DiagnosticBoundaryReceiptV1,
    store_records: usize,
    flight_snapshot: Option<FlightSnapshotPublicationV1>,
    snapshot_error_code: Option<&'static str>,
) -> DiagnosticIncidentReceiptV1 {
    DiagnosticIncidentReceiptV1 {
        incident_id: failure.incident_id.as_str().to_owned(),
        occurrence_count: failure.occurrence_count,
        first_seen_unix_millis: failure.first_seen_unix_millis,
        last_seen_unix_millis: failure.last_seen_unix_millis,
        store_sequence: published.stored().sequence(),
        evicted_sequences: published
            .evicted()
            .iter()
            .map(|item| item.sequence())
            .collect(),
        store_records,
        boundary,
        flight_snapshot,
        snapshot_error_code,
    }
}

fn write_flight_file<F: FileSystem>(
    fs: &mut F,
    operation: &'static str,
    path: &Path,
    bytes: &[u8],
) -> Result<(), DiagnosticSessionErrorV1> {
    fs.write_file(path, bytes)
        .map_err(|source| DiagnosticSessionErrorV1::FlightFile { operation, source })
}

fn write_flight_sync<F: FileSystem>(
    fs: &mut F,
    operation: &'static str,
    path: &Path,
) -> Result<(), DiagnosticSessionErrorV1> {
    fs.sync_file(path)
        .map_err(|source| DiagnosticSessionErrorV1::FlightFile { operation, source })
}

fn write_flight_read<F: FileSystem>(
    fs: &mut F,
    operation: &'static str,
    path: &Path,
) -> Result<Vec<u8>, DiagnosticSessionErrorV1> {
    fs.read_file(path)
        .map_err(|source| DiagnosticSessionErrorV1::FlightFile { operation, source })
}

fn hex_lower(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(bytes.len().saturating_mul(2));
    for byte in bytes {
        let high = usize::from(byte >> 4);
        let low = usize::from(byte & 0x0f);
        if let Some(value) = HEX.get(high) {
            output.push(char::from(*value));
        }
        if let Some(value) = HEX.get(low) {
            output.push(char::from(*value));
        }
    }
    output
}
