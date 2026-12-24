//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_diagnostics.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   为单个 Campaign 会话提供显式诊断句柄，把生产 live 请求和宿主故障边界接入 flight recorder、
//!   incident 包与固定配额 incident store，并严格解析全部新增 ABI 请求。
//!
//! 边界与不变量：
//!   句柄注册只保存当前打开会话的 owner 线程与诊断 owner，关闭后按单调句柄高水位永久拒绝，
//!   不保留可复活会话状态。诊断 I/O 失败只返回稳定错误码，绝不改写业务响应。
//!
//! 失败语义：
//!   无效请求、版本漂移、未知字段、错误枚举、错误线程、关闭句柄、磁盘满、只读、损坏和轮转
//!   失败都 fail-closed 为稳定诊断错误；重复 incident 共享派生 ID 并累计次数。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Mutex, MutexGuard, OnceLock};
use std::thread::{self, ThreadId};
use std::time::{Instant, SystemTime, UNIX_EPOCH};
use sxb_application::production_diagnostics::{
    DiagnosticBoundaryInputV1, DiagnosticFlushReportV1, DiagnosticIncidentInputV1,
    DiagnosticIncidentReceiptV1, DiagnosticSession, DiagnosticSessionConfigV1,
    DiagnosticSessionErrorV1, FlightSnapshotPublicationV1, DIAGNOSTIC_ACTION_RING_CAPACITY,
    DIAGNOSTIC_FLIGHT_CAPACITY, DIAGNOSTIC_INCIDENT_HISTORY, DIAGNOSTIC_STORE_BYTES,
    DIAGNOSTIC_STORE_FILES,
};
use sxb_flight_recorder::RecordKind;
use sxb_incident::{
    AbiContext, ActionBoundary, ActionPhase, BuildContext, BusinessStateEffect, ConfigContext,
    EnvironmentContext, FailureRecoverability, FailureSeverity, GameContext, ModContext,
    ProtocolContext, RedactedText, SafeIdentifier, SchemaContext,
};
use sxb_incident_store::{StdFileSystem, StorePolicy};

#[cfg(test)]
use crate::live_runtime_handle::LiveDispatchOutcome;
use crate::live_runtime_handle::LiveFailure;

const SCHEMA_VERSION: u32 = 1;
#[cfg(test)]
const MAX_REQUEST_BYTES: usize = 1024 * 1024;
const DIAGNOSTIC_ABI_VERSION: u32 = 147;
const OPEN_STATUS: &str = "OPENED";
const CAPTURE_STATUS: &str = "CAPTURED";
const FLUSH_STATUS: &str = "FLUSHED";
const CLOSE_STATUS: &str = "CLOSED";
#[cfg(test)]
const ERROR_STATUS: &str = "ERROR";

static NEXT_HANDLE_ID: AtomicU64 = AtomicU64::new(1);
static REGISTRY: OnceLock<Mutex<BTreeMap<u64, HandleSlot>>> = OnceLock::new();

struct DiagnosticHandleEntry {
    owner: ThreadId,
    origin: Instant,
    session: DiagnosticSession<StdFileSystem>,
}

enum HandleSlot {
    Open(Box<DiagnosticHandleEntry>),
    Busy(ThreadId),
}

#[derive(Clone, Copy, Debug)]
struct DiagnosticFailure {
    code: &'static str,
    message: &'static str,
}

impl DiagnosticFailure {
    const fn new(code: &'static str, message: &'static str) -> Self {
        Self { code, message }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
#[cfg(test)]
struct DiagnosticEnvelope {
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    diagnostic: Option<&'static str>,
    handle_id: Option<u64>,
    result: Option<serde_json::Value>,
}

#[cfg(test)]
impl DiagnosticEnvelope {
    fn success(status: &'static str, handle_id: u64, result: serde_json::Value) -> Self {
        Self {
            status,
            diagnostic_code: None,
            diagnostic: None,
            handle_id: Some(handle_id),
            result: Some(result),
        }
    }

    fn closed(handle_id: u64) -> Self {
        Self {
            status: CLOSE_STATUS,
            diagnostic_code: None,
            diagnostic: None,
            handle_id: Some(handle_id),
            result: None,
        }
    }

    fn error(handle_id: Option<u64>, failure: DiagnosticFailure) -> Self {
        Self {
            status: ERROR_STATUS,
            diagnostic_code: Some(failure.code),
            diagnostic: Some(failure.message),
            handle_id,
            result: None,
        }
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OpenRequest {
    schema_version: u32,
    session_id: String,
    root_path: String,
    game_version: String,
    locale: String,
    mod_version: String,
    developer_mode: bool,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CaptureRequest {
    schema_version: u32,
    incident_key: String,
    boundary: String,
    action: String,
    outcome_code: String,
    reason_code: String,
    player_message_key: String,
    severity: String,
    recoverability: String,
    business_state_effect: String,
    retryable: bool,
    idempotent_replay: bool,
    same_operation_id_required: bool,
    summary: String,
    #[serde(default)]
    operation_id: Option<String>,
    attempt_number: u32,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct FlushRequest {
    schema_version: u32,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct OpenDiagnosticSessionResult {
    pub(super) session_id: String,
    pub(super) root_path: String,
    pub(super) store_max_files: u64,
    pub(super) store_max_bytes: u64,
    pub(super) flight_capacity: u64,
    pub(super) action_ring_capacity: u64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct DiagnosticFlightSnapshotView {
    pub(super) capacity: u64,
    pub(super) retained_count: u64,
    pub(super) accepted_count: String,
    pub(super) dropped_count: String,
    pub(super) encoded_bytes: u64,
    pub(super) sha256: String,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct CaptureDiagnosticIncidentResult {
    pub(super) incident_id: String,
    pub(super) occurrence_count: u64,
    pub(super) first_seen_unix_millis: u64,
    pub(super) last_seen_unix_millis: u64,
    pub(super) store_sequence: u64,
    pub(super) evicted_sequences: Vec<u64>,
    pub(super) store_records: u64,
    pub(super) flight_accepted_count: String,
    pub(super) flight_dropped_count: String,
    pub(super) flight_retained_count: u64,
    pub(super) flight_anomalies: u64,
    pub(super) flight_snapshot: Option<DiagnosticFlightSnapshotView>,
    pub(super) snapshot_error_code: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct FlushDiagnosticSessionResult {
    pub(super) store_healthy: bool,
    pub(super) store_error_code: Option<String>,
    pub(super) store_records: u64,
    pub(super) recovery_required: bool,
    pub(super) flight_snapshot: Option<DiagnosticFlightSnapshotView>,
    pub(super) flight_snapshot_binary: Option<Vec<u8>>,
    pub(super) snapshot_error_code: Option<String>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct CloseDiagnosticSessionResult {}

fn live_failure(failure: DiagnosticFailure) -> LiveFailure {
    LiveFailure::diagnostic(failure.code, failure.message)
}

fn wire_u64(value: usize) -> Result<u64, LiveFailure> {
    u64::try_from(value)
        .map_err(|_| LiveFailure::diagnostic("SXB-LIVE-OVERFLOW", "diagnostic counter exceeds u64"))
}

fn snapshot_model(
    publication: &FlightSnapshotPublicationV1,
) -> Result<DiagnosticFlightSnapshotView, LiveFailure> {
    Ok(DiagnosticFlightSnapshotView {
        capacity: wire_u64(publication.capacity)?,
        retained_count: wire_u64(publication.retained_count)?,
        accepted_count: publication.accepted_count.to_string(),
        dropped_count: publication.dropped_count.to_string(),
        encoded_bytes: publication.encoded_bytes,
        sha256: publication.sha256_hex.clone(),
    })
}

fn capture_model(
    receipt: &DiagnosticIncidentReceiptV1,
) -> Result<CaptureDiagnosticIncidentResult, LiveFailure> {
    Ok(CaptureDiagnosticIncidentResult {
        incident_id: receipt.incident_id.clone(),
        occurrence_count: receipt.occurrence_count,
        first_seen_unix_millis: receipt.first_seen_unix_millis,
        last_seen_unix_millis: receipt.last_seen_unix_millis,
        store_sequence: receipt.store_sequence,
        evicted_sequences: receipt.evicted_sequences.clone(),
        store_records: wire_u64(receipt.store_records)?,
        flight_accepted_count: receipt.boundary.accepted_count.to_string(),
        flight_dropped_count: receipt.boundary.dropped_count.to_string(),
        flight_retained_count: wire_u64(receipt.boundary.retained_count)?,
        flight_anomalies: u64::from(receipt.boundary.anomalies.bits()),
        flight_snapshot: receipt
            .flight_snapshot
            .as_ref()
            .map(snapshot_model)
            .transpose()?,
        snapshot_error_code: receipt.snapshot_error_code.map(str::to_owned),
    })
}

fn decode_flight_hex(value: &str) -> Result<Vec<u8>, LiveFailure> {
    let bytes = value.as_bytes();
    if !bytes.chunks_exact(2).remainder().is_empty() {
        return Err(LiveFailure::diagnostic(
            "SXB-DIAG-FLIGHT",
            "flight snapshot hexadecimal payload has odd length",
        ));
    }
    let mut decoded = Vec::with_capacity(bytes.len() / 2);
    for pair in bytes.chunks_exact(2) {
        let high = hex_nibble(pair[0]).ok_or_else(|| {
            LiveFailure::diagnostic(
                "SXB-DIAG-FLIGHT",
                "flight snapshot hexadecimal payload is invalid",
            )
        })?;
        let low = hex_nibble(pair[1]).ok_or_else(|| {
            LiveFailure::diagnostic(
                "SXB-DIAG-FLIGHT",
                "flight snapshot hexadecimal payload is invalid",
            )
        })?;
        decoded.push((high << 4) | low);
    }
    Ok(decoded)
}

fn flush_model(
    report: &DiagnosticFlushReportV1,
) -> Result<FlushDiagnosticSessionResult, LiveFailure> {
    let flight_snapshot_binary = report
        .flight_snapshot_hex
        .as_deref()
        .map(decode_flight_hex)
        .transpose()?;
    Ok(FlushDiagnosticSessionResult {
        store_healthy: report.store_healthy,
        store_error_code: report.store_error_code.map(str::to_owned),
        store_records: wire_u64(report.store_records)?,
        recovery_required: report.recovery_required,
        flight_snapshot: report
            .flight_snapshot
            .as_ref()
            .map(snapshot_model)
            .transpose()?,
        flight_snapshot_binary,
        snapshot_error_code: report.snapshot_error_code.map(str::to_owned),
    })
}

fn op_144_open_diagnostic_session_direct_typed(
    handle_id: u64,
    request: OpenRequest,
) -> Result<(Option<u64>, &'static str, OpenDiagnosticSessionResult), LiveFailure> {
    if handle_id != 0 {
        return Err(LiveFailure::diagnostic(
            "SXB-DIAG-REQUEST",
            "diagnostic session open requires handleId 0",
        ));
    }
    if request.schema_version != SCHEMA_VERSION {
        return Err(LiveFailure::diagnostic(
            "SXB-DIAG-VERSION",
            "diagnostic schema version is unsupported",
        ));
    }
    let environment = environment_for(&request.game_version, &request.locale, &request.mod_version)
        .map_err(live_failure)?;
    let config_context = config_for(request.developer_mode).map_err(live_failure)?;
    let policy =
        StorePolicy::new(DIAGNOSTIC_STORE_FILES, DIAGNOSTIC_STORE_BYTES).map_err(|_| {
            LiveFailure::diagnostic(
                "SXB-DIAG-STORE-POLICY",
                "diagnostic store policy is invalid",
            )
        })?;
    let root = PathBuf::from(request.root_path);
    let session_id = request.session_id;
    let config = DiagnosticSessionConfigV1 {
        session_id: session_id.clone(),
        root: root.clone(),
        policy,
        flight_capacity: DIAGNOSTIC_FLIGHT_CAPACITY,
        action_ring_capacity: DIAGNOSTIC_ACTION_RING_CAPACITY,
        history_capacity: DIAGNOSTIC_INCIDENT_HISTORY,
        environment,
        config: Some(config_context),
    };
    let session = DiagnosticSession::open(StdFileSystem, StdFileSystem, config)
        .map_err(|error| live_failure(failure_from_session(error)))?;
    let handle_id = next_handle_id().map_err(live_failure)?;
    lock_registry().insert(
        handle_id,
        HandleSlot::Open(Box::new(DiagnosticHandleEntry {
            owner: thread::current().id(),
            origin: Instant::now(),
            session,
        })),
    );
    let result = OpenDiagnosticSessionResult {
        session_id,
        root_path: root.to_string_lossy().into_owned(),
        store_max_files: wire_u64(DIAGNOSTIC_STORE_FILES)?,
        store_max_bytes: DIAGNOSTIC_STORE_BYTES,
        flight_capacity: wire_u64(DIAGNOSTIC_FLIGHT_CAPACITY)?,
        action_ring_capacity: u64::from(DIAGNOSTIC_ACTION_RING_CAPACITY),
    };
    Ok((Some(handle_id), OPEN_STATUS, result))
}

fn op_145_capture_diagnostic_incident_direct_typed(
    handle_id: u64,
    request: CaptureRequest,
) -> Result<(Option<u64>, &'static str, CaptureDiagnosticIncidentResult), LiveFailure> {
    if request.schema_version != SCHEMA_VERSION {
        return Err(LiveFailure::diagnostic(
            "SXB-DIAG-VERSION",
            "diagnostic schema version is unsupported",
        ));
    }
    let boundary = boundary_from_wire(&request.boundary).ok_or_else(|| {
        LiveFailure::diagnostic("SXB-DIAG-INPUT", "diagnostic boundary is invalid")
    })?;
    let severity = severity_from_wire(&request.severity).ok_or_else(|| {
        LiveFailure::diagnostic("SXB-DIAG-INPUT", "diagnostic severity is invalid")
    })?;
    let recoverability = recoverability_from_wire(&request.recoverability).ok_or_else(|| {
        LiveFailure::diagnostic("SXB-DIAG-INPUT", "diagnostic recoverability is invalid")
    })?;
    let state_effect = state_effect_from_wire(&request.business_state_effect).ok_or_else(|| {
        LiveFailure::diagnostic("SXB-DIAG-INPUT", "diagnostic state effect is invalid")
    })?;
    let attempt_id = format!("attempt-{}", request.attempt_number);
    let receipt = with_handle(handle_id, |entry| {
        let now_tick = monotonic_tick_for(entry);
        let now_millis = unix_millis_now();
        let boundary_input = DiagnosticBoundaryInputV1 {
            kind: RecordKind::Incident,
            started_tick: now_tick,
            finished_tick: now_tick,
            generation: 0,
            sequence: 0,
            game_day: 0,
            tick: 0,
            ledger_tick: 0,
            state_hash: [0; 32],
            operation_id: request.operation_id.as_deref(),
            attempt_id: Some(attempt_id.as_str()),
            attempt_number: request.attempt_number,
            action: request.action.as_str(),
            outcome_code: Some(request.outcome_code.as_str()),
            summary: request.summary.as_str(),
            at_unix_millis: now_millis,
            action_boundary: boundary,
            action_phase: ActionPhase::Failed,
        };
        let incident_input = DiagnosticIncidentInputV1 {
            incident_id: None,
            incident_key: request.incident_key.as_str(),
            reason_code: request.reason_code.as_str(),
            player_message_key: request.player_message_key.as_str(),
            severity,
            recoverability,
            business_state_effect: state_effect,
            operation_id: request.operation_id.as_deref(),
            attempt_number: request.attempt_number,
            retryable: request.retryable,
            idempotent_replay: request.idempotent_replay,
            same_operation_id_required: request.same_operation_id_required,
            summary: request.summary.as_str(),
            at_unix_millis: now_millis,
        };
        entry
            .session
            .capture_incident(boundary_input, incident_input)
            .map_err(failure_from_session)
    })
    .map_err(live_failure)?;
    Ok((Some(handle_id), CAPTURE_STATUS, capture_model(&receipt)?))
}

fn op_146_flush_diagnostic_session_direct_typed(
    handle_id: u64,
    request: FlushRequest,
) -> Result<(Option<u64>, &'static str, FlushDiagnosticSessionResult), LiveFailure> {
    if request.schema_version != SCHEMA_VERSION {
        return Err(LiveFailure::diagnostic(
            "SXB-DIAG-VERSION",
            "diagnostic schema version is unsupported",
        ));
    }
    let report = with_handle(handle_id, |entry| Ok(entry.session.flush())).map_err(live_failure)?;
    Ok((Some(handle_id), FLUSH_STATUS, flush_model(&report)?))
}

fn op_147_close_diagnostic_session_direct_typed(
    handle_id: u64,
    request: FlushRequest,
) -> Result<(Option<u64>, &'static str, CloseDiagnosticSessionResult), LiveFailure> {
    if request.schema_version != SCHEMA_VERSION {
        return Err(LiveFailure::diagnostic(
            "SXB-DIAG-VERSION",
            "diagnostic schema version is unsupported",
        ));
    }
    close_handle(handle_id).map_err(live_failure)?;
    Ok((
        Some(handle_id),
        CLOSE_STATUS,
        CloseDiagnosticSessionResult {},
    ))
}

/// 打开一个新的会话独占诊断句柄。
#[cfg(test)]
pub(crate) fn open(source: &str) -> String {
    serialize(open_inner(source))
}

#[cfg(test)]
fn open_inner(source: &str) -> DiagnosticEnvelope {
    if source.len() > MAX_REQUEST_BYTES {
        return DiagnosticEnvelope::error(
            None,
            DiagnosticFailure::new("SXB-DIAG-REQUEST", "diagnostic request is too large"),
        );
    }
    let request: OpenRequest = match serde_json::from_str(source) {
        Ok(value) => value,
        Err(_) => {
            return DiagnosticEnvelope::error(
                None,
                DiagnosticFailure::new("SXB-DIAG-REQUEST", "diagnostic request is invalid"),
            );
        }
    };
    if request.schema_version != SCHEMA_VERSION {
        return DiagnosticEnvelope::error(
            None,
            DiagnosticFailure::new(
                "SXB-DIAG-VERSION",
                "diagnostic schema version is unsupported",
            ),
        );
    }
    let environment =
        match environment_for(&request.game_version, &request.locale, &request.mod_version) {
            Ok(value) => value,
            Err(failure) => return DiagnosticEnvelope::error(None, failure),
        };
    let config_context = match config_for(request.developer_mode) {
        Ok(value) => Some(value),
        Err(failure) => return DiagnosticEnvelope::error(None, failure),
    };
    let policy = match StorePolicy::new(DIAGNOSTIC_STORE_FILES, DIAGNOSTIC_STORE_BYTES) {
        Ok(value) => value,
        Err(_) => {
            return DiagnosticEnvelope::error(
                None,
                DiagnosticFailure::new(
                    "SXB-DIAG-STORE-POLICY",
                    "diagnostic store policy is invalid",
                ),
            );
        }
    };
    let root = PathBuf::from(request.root_path);
    let session_id = request.session_id;
    let config = DiagnosticSessionConfigV1 {
        session_id: session_id.clone(),
        root: root.clone(),
        policy,
        flight_capacity: DIAGNOSTIC_FLIGHT_CAPACITY,
        action_ring_capacity: DIAGNOSTIC_ACTION_RING_CAPACITY,
        history_capacity: DIAGNOSTIC_INCIDENT_HISTORY,
        environment,
        config: config_context,
    };
    let session = match DiagnosticSession::open(StdFileSystem, StdFileSystem, config) {
        Ok(value) => value,
        Err(error) => {
            return DiagnosticEnvelope::error(None, failure_from_session(error));
        }
    };
    let handle_id = match next_handle_id() {
        Ok(value) => value,
        Err(failure) => return DiagnosticEnvelope::error(None, failure),
    };
    let entry = DiagnosticHandleEntry {
        owner: thread::current().id(),
        origin: Instant::now(),
        session,
    };
    lock_registry().insert(handle_id, HandleSlot::Open(Box::new(entry)));
    DiagnosticEnvelope::success(
        OPEN_STATUS,
        handle_id,
        serde_json::json!({
            "sessionId": session_id,
            "rootPath": root.to_string_lossy(),
            "storeMaxFiles": DIAGNOSTIC_STORE_FILES,
            "storeMaxBytes": DIAGNOSTIC_STORE_BYTES,
            "flightCapacity": DIAGNOSTIC_FLIGHT_CAPACITY,
            "actionRingCapacity": DIAGNOSTIC_ACTION_RING_CAPACITY,
        }),
    )
}

/// 记录一条 Java 宿主导出的故障 incident。
#[cfg(test)]
pub(crate) fn capture(handle_id: u64, source: &str) -> String {
    serialize(capture_inner(handle_id, source))
}

#[cfg(test)]
fn capture_inner(handle_id: u64, source: &str) -> DiagnosticEnvelope {
    if source.len() > MAX_REQUEST_BYTES {
        return DiagnosticEnvelope::error(
            Some(handle_id),
            DiagnosticFailure::new("SXB-DIAG-REQUEST", "diagnostic request is too large"),
        );
    }
    let request: CaptureRequest = match serde_json::from_str(source) {
        Ok(value) => value,
        Err(_) => {
            return DiagnosticEnvelope::error(
                Some(handle_id),
                DiagnosticFailure::new("SXB-DIAG-REQUEST", "diagnostic request is invalid"),
            );
        }
    };
    if request.schema_version != SCHEMA_VERSION {
        return DiagnosticEnvelope::error(
            Some(handle_id),
            DiagnosticFailure::new(
                "SXB-DIAG-VERSION",
                "diagnostic schema version is unsupported",
            ),
        );
    }
    let boundary = match boundary_from_wire(&request.boundary) {
        Some(value) => value,
        None => {
            return DiagnosticEnvelope::error(
                Some(handle_id),
                DiagnosticFailure::new("SXB-DIAG-INPUT", "diagnostic boundary is invalid"),
            );
        }
    };
    let severity = match severity_from_wire(&request.severity) {
        Some(value) => value,
        None => {
            return DiagnosticEnvelope::error(
                Some(handle_id),
                DiagnosticFailure::new("SXB-DIAG-INPUT", "diagnostic severity is invalid"),
            );
        }
    };
    let recoverability = match recoverability_from_wire(&request.recoverability) {
        Some(value) => value,
        None => {
            return DiagnosticEnvelope::error(
                Some(handle_id),
                DiagnosticFailure::new("SXB-DIAG-INPUT", "diagnostic recoverability is invalid"),
            );
        }
    };
    let state_effect = match state_effect_from_wire(&request.business_state_effect) {
        Some(value) => value,
        None => {
            return DiagnosticEnvelope::error(
                Some(handle_id),
                DiagnosticFailure::new("SXB-DIAG-INPUT", "diagnostic state effect is invalid"),
            );
        }
    };
    let attempt_id = format!("attempt-{}", request.attempt_number);
    let result = with_handle(handle_id, |entry| {
        let now_tick = monotonic_tick_for(entry);
        let now_millis = unix_millis_now();
        let boundary_input = DiagnosticBoundaryInputV1 {
            kind: RecordKind::Incident,
            started_tick: now_tick,
            finished_tick: now_tick,
            generation: 0,
            sequence: 0,
            game_day: 0,
            tick: 0,
            ledger_tick: 0,
            state_hash: [0; 32],
            operation_id: request.operation_id.as_deref(),
            attempt_id: Some(attempt_id.as_str()),
            attempt_number: request.attempt_number,
            action: request.action.as_str(),
            outcome_code: Some(request.outcome_code.as_str()),
            summary: request.summary.as_str(),
            at_unix_millis: now_millis,
            action_boundary: boundary,
            action_phase: ActionPhase::Failed,
        };
        let incident_input = DiagnosticIncidentInputV1 {
            incident_id: None,
            incident_key: request.incident_key.as_str(),
            reason_code: request.reason_code.as_str(),
            player_message_key: request.player_message_key.as_str(),
            severity,
            recoverability,
            business_state_effect: state_effect,
            operation_id: request.operation_id.as_deref(),
            attempt_number: request.attempt_number,
            retryable: request.retryable,
            idempotent_replay: request.idempotent_replay,
            same_operation_id_required: request.same_operation_id_required,
            summary: request.summary.as_str(),
            at_unix_millis: now_millis,
        };
        entry
            .session
            .capture_incident(boundary_input, incident_input)
            .map_err(failure_from_session)
    });
    match result {
        Ok(receipt) => {
            DiagnosticEnvelope::success(CAPTURE_STATUS, handle_id, capture_result_json(&receipt))
        }
        Err(failure) => DiagnosticEnvelope::error(Some(handle_id), failure),
    }
}

/// 显式恢复持久化并返回可离线解析的完整 flight 快照。
#[cfg(test)]
pub(crate) fn flush(handle_id: u64, source: &str) -> String {
    serialize(flush_inner(handle_id, source))
}

#[cfg(test)]
fn flush_inner(handle_id: u64, source: &str) -> DiagnosticEnvelope {
    if source.len() > MAX_REQUEST_BYTES {
        return DiagnosticEnvelope::error(
            Some(handle_id),
            DiagnosticFailure::new("SXB-DIAG-REQUEST", "diagnostic request is too large"),
        );
    }
    let request: FlushRequest = match serde_json::from_str(source) {
        Ok(value) => value,
        Err(_) => {
            return DiagnosticEnvelope::error(
                Some(handle_id),
                DiagnosticFailure::new("SXB-DIAG-REQUEST", "diagnostic request is invalid"),
            );
        }
    };
    if request.schema_version != SCHEMA_VERSION {
        return DiagnosticEnvelope::error(
            Some(handle_id),
            DiagnosticFailure::new(
                "SXB-DIAG-VERSION",
                "diagnostic schema version is unsupported",
            ),
        );
    }
    match with_handle(handle_id, |entry| Ok(entry.session.flush())) {
        Ok(report) => {
            DiagnosticEnvelope::success(FLUSH_STATUS, handle_id, flush_result_json(&report))
        }
        Err(failure) => DiagnosticEnvelope::error(Some(handle_id), failure),
    }
}

/// 关闭当前诊断句柄并永久留下关闭墓碑。
#[cfg(test)]
pub(crate) fn close(handle_id: u64, source: &str) -> String {
    serialize(close_inner(handle_id, source))
}

#[cfg(test)]
fn close_inner(handle_id: u64, source: &str) -> DiagnosticEnvelope {
    if source.len() > MAX_REQUEST_BYTES {
        return DiagnosticEnvelope::error(
            Some(handle_id),
            DiagnosticFailure::new("SXB-DIAG-REQUEST", "diagnostic request is too large"),
        );
    }
    let request: FlushRequest = match serde_json::from_str(source) {
        Ok(value) => value,
        Err(_) => {
            return DiagnosticEnvelope::error(
                Some(handle_id),
                DiagnosticFailure::new("SXB-DIAG-REQUEST", "diagnostic request is invalid"),
            );
        }
    };
    if request.schema_version != SCHEMA_VERSION {
        return DiagnosticEnvelope::error(
            Some(handle_id),
            DiagnosticFailure::new(
                "SXB-DIAG-VERSION",
                "diagnostic schema version is unsupported",
            ),
        );
    }
    match close_handle(handle_id) {
        Ok(()) => DiagnosticEnvelope::closed(handle_id),
        Err(failure) => DiagnosticEnvelope::error(Some(handle_id), failure),
    }
}

/// 返回当前诊断句柄的 owner 单调 tick；句柄关闭或忙碌时返回空。
#[cfg(test)]
pub(crate) fn monotonic_tick(handle_id: u64) -> Option<u64> {
    let registry = lock_registry();
    let entry = match registry.get(&handle_id) {
        Some(HandleSlot::Open(entry)) if entry.owner == thread::current().id() => entry,
        _ => return None,
    };
    Some(monotonic_tick_for(entry))
}

/// 在 live 请求完成后记录有界边界和错误 incident。
#[cfg(test)]
pub(crate) fn record_live_dispatch(
    diagnostics_handle_id: Option<u64>,
    live_handle_id: u64,
    operation: i32,
    outcome: &LiveDispatchOutcome,
) {
    let Some(diagnostics_handle_id) = diagnostics_handle_id else {
        return;
    };
    if matches!(
        operation,
        crate::LIVE_BUFFER_OPERATION_OPEN_DIAGNOSTIC_SESSION
            | crate::LIVE_BUFFER_OPERATION_CAPTURE_DIAGNOSTIC_INCIDENT
            | crate::LIVE_BUFFER_OPERATION_FLUSH_DIAGNOSTIC_SESSION
            | crate::LIVE_BUFFER_OPERATION_CLOSE_DIAGNOSTIC_SESSION
    ) {
        return;
    }
    let now_millis = unix_millis_now();
    let _ = with_handle(diagnostics_handle_id, |entry| {
        let started_tick = outcome.started_tick;
        let finished_tick = monotonic_tick_for(entry).max(started_tick);
        let status = outcome.response.as_ref().map_or(
            if outcome.output.is_err() {
                "ERROR"
            } else {
                "SUCCESS"
            },
            |response| response.status,
        );
        let operation_context = outcome.operation_context.as_ref();
        let action_boundary = action_boundary_for_origin(
            operation_context.map_or("JNI_BOUNDARY", |context| context.origin),
        );
        let is_error = status == "ERROR";
        let phase = if is_error {
            ActionPhase::Failed
        } else {
            ActionPhase::Completed
        };
        let outcome_code = match outcome.response.as_ref().and_then(|v| v.diagnostic_code) {
            Some(code) => code,
            None if status == "REJECTED" => "SXB-LIVE-COMMAND-REJECTED",
            None if is_error => "SXB-LIVE-REQUEST",
            None => "SXB-LIVE-SUCCESS",
        };
        let action = action_name(operation);
        let observation = outcome
            .response
            .as_ref()
            .and_then(|value| value.observation.as_ref());
        let (generation, sequence, game_day, tick, ledger_tick, state_hash) = match observation {
            Some(value) => (
                generation_fingerprint(&value.generation),
                value.sequence,
                value.day_id,
                value.tick,
                value.ledger_tick,
                decode_state_hash(&value.state_hash),
            ),
            None => (0, 0, 0, 0, 0, [0; 32]),
        };
        let summary = if is_error {
            format!("live op={operation} action={action} status={status} code={outcome_code}")
        } else {
            String::new()
        };
        let action_text = if is_error { action } else { "" };
        let outcome_text = if is_error { Some(outcome_code) } else { None };
        let operation_id = operation_context.map(|context| context.operation_id.as_str());
        let attempt_id = operation_context.map(|context| context.attempt_id.as_str());
        let attempt_number = operation_context.map_or(1, |context| context.attempt_number.max(1));
        let boundary = DiagnosticBoundaryInputV1 {
            kind: if is_error {
                RecordKind::Incident
            } else {
                RecordKind::Boundary
            },
            started_tick,
            finished_tick,
            generation,
            sequence,
            game_day,
            tick,
            ledger_tick,
            state_hash,
            operation_id,
            attempt_id,
            attempt_number,
            action: action_text,
            outcome_code: outcome_text,
            summary: summary.as_str(),
            at_unix_millis: now_millis,
            action_boundary,
            action_phase: phase,
        };
        if !is_error {
            return entry
                .session
                .record_boundary(&boundary)
                .map(|_| ())
                .map_err(failure_from_session);
        }
        let code = outcome_code;
        let (severity_text, recoverability_text, retryable, player_message_key) =
            crate::live_runtime_handle::diagnostic_error_contract(code);
        let severity = match severity_text {
            "CRITICAL" => FailureSeverity::Fatal,
            _ => FailureSeverity::Error,
        };
        let recoverability = match recoverability_text {
            "RECOVERABLE" => FailureRecoverability::Recoverable,
            "FATAL" => FailureRecoverability::Unrecoverable,
            _ => FailureRecoverability::RestartRequired,
        };
        let business_state_effect = if recoverability_text == "RECOVERABLE" {
            BusinessStateEffect::Unchanged
        } else {
            BusinessStateEffect::Unknown
        };
        let incident_key = format!("live-handle-{live_handle_id}-op-{operation}");
        let incident = DiagnosticIncidentInputV1 {
            incident_id: operation_context.map(|context| context.incident_id.as_str()),
            incident_key: incident_key.as_str(),
            reason_code: code,
            player_message_key,
            severity,
            recoverability,
            business_state_effect,
            operation_id,
            attempt_number,
            retryable,
            idempotent_replay: retryable,
            same_operation_id_required: true,
            summary: summary.as_str(),
            at_unix_millis: now_millis,
        };
        entry
            .session
            .capture_incident(boundary, incident)
            .map(|_| ())
            .map_err(failure_from_session)
    });
}

fn environment_for(
    game_version: &str,
    locale: &str,
    mod_version: &str,
) -> Result<EnvironmentContext, DiagnosticFailure> {
    let game_version = RedactedText::from_untrusted(game_version)
        .map_err(|_| DiagnosticFailure::new("SXB-DIAG-INPUT", "game version context is invalid"))?;
    let locale = SafeIdentifier::new(locale)
        .map_err(|_| DiagnosticFailure::new("SXB-DIAG-INPUT", "locale context is invalid"))?;
    let mod_version = RedactedText::from_untrusted(mod_version)
        .map_err(|_| DiagnosticFailure::new("SXB-DIAG-INPUT", "mod version context is invalid"))?;
    let build_id = SafeIdentifier::new("sxb-rust-core-0.1.0")
        .map_err(|_| DiagnosticFailure::new("SXB-DIAG-INPUT", "build context is invalid"))?;
    let native_hash = Sha256::digest(b"SECTOR_BOURSE_CORE_ABI_147");
    let protocol_fingerprint = Sha256::digest(b"SXB_LIVE_REQUEST_PROTOCOL_V1");
    Ok(EnvironmentContext::new(
        GameContext {
            version: game_version,
            locale,
        },
        ModContext {
            mod_id: SafeIdentifier::new("sector_bourse")
                .map_err(|_| DiagnosticFailure::new("SXB-DIAG-INPUT", "mod context is invalid"))?,
            version: mod_version,
            build_id: build_id.clone(),
            load_order: 0,
        },
        BuildContext {
            core_version: RedactedText::from_untrusted(env!("CARGO_PKG_VERSION")).map_err(
                |_| DiagnosticFailure::new("SXB-DIAG-INPUT", "core version context is invalid"),
            )?,
            build_id,
            native_hash: digest_from_array(native_hash.into()),
        },
        AbiContext {
            abi_version: DIAGNOSTIC_ABI_VERSION,
            minimum_abi_version: 1,
        },
        SchemaContext {
            save_schema_version: 1,
            canonical_encoding_version: 1,
            state_schema_version: 2,
        },
        ProtocolContext {
            protocol_version: 1,
            fingerprint: digest_from_array(protocol_fingerprint.into()),
        },
    ))
}

fn config_for(developer_mode: bool) -> Result<ConfigContext, DiagnosticFailure> {
    Ok(ConfigContext {
        config_schema_version: 1,
        scope_source: SafeIdentifier::new("session-runtime")
            .map_err(|_| DiagnosticFailure::new("SXB-DIAG-INPUT", "config context is invalid"))?,
        developer_mode,
        runtime_policy_version: 0,
    })
}

fn digest_from_array(bytes: [u8; 32]) -> sxb_incident::Sha256Digest {
    sxb_incident::Sha256Digest::from_bytes(bytes)
}

fn failure_from_session(error: DiagnosticSessionErrorV1) -> DiagnosticFailure {
    failure_from_code(error.code())
}

fn failure_from_code(code: &'static str) -> DiagnosticFailure {
    let message = match code {
        "SXB-DIAG-INPUT" => "diagnostic input is invalid",
        "SXB-DIAG-PACKAGE" => "incident package validation failed",
        "SXB-DIAG-STORE-INDEX" => "incident index is corrupt",
        "SXB-DIAG-STORE-RECOVERY" => "incident recovery is required",
        "SXB-DIAG-STORE-ROTATION" => "incident rotation cleanup failed",
        "SXB-DIAG-STORE-POLICY" => "incident store policy is invalid",
        "SXB-DIAG-DISK-FULL" => "diagnostic disk is full",
        "SXB-DIAG-DISK-READ-ONLY" => "diagnostic disk is read-only",
        "SXB-DIAG-DISK-PERMISSION" => "diagnostic disk permission denied",
        "SXB-DIAG-DISK-NOT-FOUND" => "diagnostic path is missing",
        "SXB-DIAG-DISK-CONFLICT" => "diagnostic path conflicts",
        "SXB-DIAG-FLIGHT" | "SXB-DIAG-FLIGHT-FILE" => "flight snapshot failed",
        _ => "diagnostic operation failed",
    };
    DiagnosticFailure::new(code, message)
}

#[cfg(test)]
fn capture_result_json(receipt: &DiagnosticIncidentReceiptV1) -> serde_json::Value {
    serde_json::json!({
        "incidentId": receipt.incident_id,
        "occurrenceCount": receipt.occurrence_count,
        "firstSeenUnixMillis": receipt.first_seen_unix_millis,
        "lastSeenUnixMillis": receipt.last_seen_unix_millis,
        "storeSequence": receipt.store_sequence,
        "evictedSequences": receipt.evicted_sequences,
        "storeRecords": receipt.store_records,
        "flightAcceptedCount": receipt.boundary.accepted_count.to_string(),
        "flightDroppedCount": receipt.boundary.dropped_count.to_string(),
        "flightRetainedCount": receipt.boundary.retained_count,
        "flightAnomalies": receipt.boundary.anomalies.bits(),
        "flightSnapshot": receipt.flight_snapshot.as_ref().map(snapshot_json),
        "snapshotErrorCode": receipt.snapshot_error_code,
    })
}

#[cfg(test)]
fn flush_result_json(report: &DiagnosticFlushReportV1) -> serde_json::Value {
    serde_json::json!({
        "storeHealthy": report.store_healthy,
        "storeErrorCode": report.store_error_code,
        "storeRecords": report.store_records,
        "recoveryRequired": report.recovery_required,
        "flightSnapshot": report.flight_snapshot.as_ref().map(snapshot_json),
        "flightSnapshotHex": report.flight_snapshot_hex,
        "snapshotErrorCode": report.snapshot_error_code,
    })
}

#[cfg(test)]
fn snapshot_json(publication: &FlightSnapshotPublicationV1) -> serde_json::Value {
    serde_json::json!({
        "capacity": publication.capacity,
        "retainedCount": publication.retained_count,
        "acceptedCount": publication.accepted_count.to_string(),
        "droppedCount": publication.dropped_count.to_string(),
        "encodedBytes": publication.encoded_bytes,
        "sha256": publication.sha256_hex,
    })
}

fn boundary_from_wire(value: &str) -> Option<ActionBoundary> {
    match value {
        "UI_INPUT" => Some(ActionBoundary::UiInput),
        "JNI_BOUNDARY" => Some(ActionBoundary::JniBoundary),
        "TICK_BOUNDARY" => Some(ActionBoundary::TickBoundary),
        "SAVE_BOUNDARY" => Some(ActionBoundary::SaveBoundary),
        "WALLET_BOUNDARY" => Some(ActionBoundary::WalletBoundary),
        "DIVIDEND_BOUNDARY" => Some(ActionBoundary::DividendBoundary),
        "DIAGNOSTICS" => Some(ActionBoundary::Diagnostics),
        _ => None,
    }
}

fn severity_from_wire(value: &str) -> Option<FailureSeverity> {
    match value {
        "INFO" => Some(FailureSeverity::Info),
        "WARNING" => Some(FailureSeverity::Warning),
        "ERROR" => Some(FailureSeverity::Error),
        "FATAL" => Some(FailureSeverity::Fatal),
        _ => None,
    }
}

fn recoverability_from_wire(value: &str) -> Option<FailureRecoverability> {
    match value {
        "RECOVERABLE" => Some(FailureRecoverability::Recoverable),
        "RESTART_REQUIRED" => Some(FailureRecoverability::RestartRequired),
        "READ_ONLY" => Some(FailureRecoverability::ReadOnly),
        "UNRECOVERABLE" => Some(FailureRecoverability::Unrecoverable),
        _ => None,
    }
}

fn state_effect_from_wire(value: &str) -> Option<BusinessStateEffect> {
    match value {
        "UNCHANGED" => Some(BusinessStateEffect::Unchanged),
        "ROLLED_BACK" => Some(BusinessStateEffect::RolledBack),
        "UNKNOWN" => Some(BusinessStateEffect::Unknown),
        _ => None,
    }
}

#[cfg(test)]
fn action_boundary_for_origin(origin: &str) -> ActionBoundary {
    match origin {
        "UI_CLICK" => ActionBoundary::UiInput,
        "TICK" => ActionBoundary::TickBoundary,
        "SAVE" => ActionBoundary::SaveBoundary,
        "WALLET" => ActionBoundary::WalletBoundary,
        "DIVIDEND" | "MONTHLY_REPORT" => ActionBoundary::DividendBoundary,
        _ => ActionBoundary::JniBoundary,
    }
}

#[cfg(test)]
fn action_name(operation: i32) -> &'static str {
    match operation {
        0 | 1 | 120 | 121 => "runtime.lifecycle",
        2 | 3 | 4 | 18 | 19 | 21 | 22 | 23 | 24 | 45 | 46 | 47 => "order.command",
        25 | 26 | 27 | 28 | 125 => "wallet.command",
        29..=38 => "product.observation",
        39..=41 => "fund.command",
        42..=44 => "dividend.command",
        48 | 49 | 118 | 119 | 123 => "settlement.command",
        50 | 51 | 52 | 124 => "history.read",
        117 => "market.advance",
        132 | 133 => "public_event.command",
        144..=147 => "diagnostic.session",
        _ => "live.request",
    }
}

#[cfg(test)]
fn decode_state_hash(value: &str) -> [u8; 32] {
    let text = value.as_bytes();
    if text.len() != 64 {
        return [0; 32];
    }
    let mut output = [0_u8; 32];
    for (slot, pair) in output.iter_mut().zip(text.chunks_exact(2)) {
        let Some(high) = pair.first().and_then(|value| hex_nibble(*value)) else {
            return [0; 32];
        };
        let Some(low) = pair.get(1).and_then(|value| hex_nibble(*value)) else {
            return [0; 32];
        };
        *slot = high << 4 | low;
    }
    output
}

fn hex_nibble(value: u8) -> Option<u8> {
    match value {
        b'0'..=b'9' => Some(value.saturating_sub(b'0')),
        b'a'..=b'f' => Some(value.saturating_sub(b'a').saturating_add(10)),
        _ => None,
    }
}

#[cfg(test)]
fn generation_fingerprint(value: &str) -> u64 {
    if let Ok(parsed) = value.parse::<u64>() {
        return parsed;
    }
    let mut hash = 0xcbf2_9ce4_8422_2325_u64;
    for byte in value.as_bytes() {
        hash ^= u64::from(*byte);
        hash = hash.wrapping_mul(0x0000_0100_0000_01b3_u64);
    }
    hash
}

fn unix_millis_now() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |duration| {
            u64::try_from(duration.as_millis()).unwrap_or(u64::MAX)
        })
}

#[cfg(test)]
fn serialize(envelope: DiagnosticEnvelope) -> String {
    match serde_json::to_string(&envelope) {
        Ok(output) => output,
        Err(_) => {
            "{\"status\":\"ERROR\",\"diagnosticCode\":\"SXB-DIAG-SERIALIZE\",\"diagnostic\":\"diagnostic response serialization failed\",\"handleId\":null,\"result\":null}".to_owned()
        }
    }
}

fn registry() -> &'static Mutex<BTreeMap<u64, HandleSlot>> {
    REGISTRY.get_or_init(|| Mutex::new(BTreeMap::new()))
}

fn lock_registry() -> MutexGuard<'static, BTreeMap<u64, HandleSlot>> {
    match registry().lock() {
        Ok(guard) => guard,
        Err(poisoned) => poisoned.into_inner(),
    }
}

fn next_handle_id() -> Result<u64, DiagnosticFailure> {
    let mut current = NEXT_HANDLE_ID.load(Ordering::Relaxed);
    loop {
        let next = current.checked_add(1).ok_or(DiagnosticFailure::new(
            "SXB-DIAG-HANDLE",
            "diagnostic handle ids are exhausted",
        ))?;
        match NEXT_HANDLE_ID.compare_exchange_weak(
            current,
            next,
            Ordering::Relaxed,
            Ordering::Relaxed,
        ) {
            Ok(_) => return Ok(current),
            Err(actual) => current = actual,
        }
    }
}

fn acquire_handle(handle_id: u64) -> Result<Box<DiagnosticHandleEntry>, DiagnosticFailure> {
    let owner = thread::current().id();
    let mut registry = lock_registry();
    match registry.get(&handle_id) {
        None if handle_id < NEXT_HANDLE_ID.load(Ordering::Relaxed) => {
            return Err(DiagnosticFailure::new(
                "SXB-DIAG-HANDLE-CLOSED",
                "diagnostic handle is closed",
            ));
        }
        None => {
            return Err(DiagnosticFailure::new(
                "SXB-DIAG-HANDLE-NOT-FOUND",
                "diagnostic handle was not found",
            ));
        }
        Some(HandleSlot::Busy(busy_owner)) if *busy_owner == owner => {
            return Err(DiagnosticFailure::new(
                "SXB-DIAG-HANDLE-REENTRANT",
                "diagnostic handle is reentrant",
            ));
        }
        Some(HandleSlot::Busy(_)) => {
            return Err(DiagnosticFailure::new(
                "SXB-DIAG-HANDLE-THREAD",
                "diagnostic handle belongs to another thread",
            ));
        }
        Some(HandleSlot::Open(entry)) if entry.owner != owner => {
            return Err(DiagnosticFailure::new(
                "SXB-DIAG-HANDLE-THREAD",
                "diagnostic handle belongs to another thread",
            ));
        }
        Some(HandleSlot::Open(_)) => {}
    }
    let entry = match registry.remove(&handle_id) {
        Some(HandleSlot::Open(entry)) => entry,
        _ => {
            return Err(DiagnosticFailure::new(
                "SXB-DIAG-HANDLE-NOT-FOUND",
                "diagnostic handle was not found",
            ));
        }
    };
    registry.insert(handle_id, HandleSlot::Busy(owner));
    Ok(entry)
}

fn restore_handle(handle_id: u64, entry: Box<DiagnosticHandleEntry>) {
    lock_registry().insert(handle_id, HandleSlot::Open(entry));
}

fn drop_handle(handle_id: u64) {
    lock_registry().remove(&handle_id);
}

fn with_handle<T>(
    handle_id: u64,
    operation: impl FnOnce(&mut DiagnosticHandleEntry) -> Result<T, DiagnosticFailure>,
) -> Result<T, DiagnosticFailure> {
    let mut entry = acquire_handle(handle_id)?;
    let outcome = catch_unwind(AssertUnwindSafe(|| operation(&mut entry)));
    match outcome {
        Ok(Ok(value)) => {
            restore_handle(handle_id, entry);
            Ok(value)
        }
        Ok(Err(failure)) => {
            restore_handle(handle_id, entry);
            Err(failure)
        }
        Err(_) => {
            drop_handle(handle_id);
            Err(DiagnosticFailure::new(
                "SXB-DIAG-INTERNAL",
                "diagnostic operation panicked",
            ))
        }
    }
}

fn close_handle(handle_id: u64) -> Result<(), DiagnosticFailure> {
    let mut entry = acquire_handle(handle_id)?;
    drop_handle(handle_id);
    let outcome = catch_unwind(AssertUnwindSafe(|| entry.session.flush()));
    match outcome {
        Ok(report) => {
            if let Some(code) = report.store_error_code {
                return Err(failure_from_code(code));
            }
            if let Some(code) = report.snapshot_error_code {
                return Err(failure_from_code(code));
            }
            if !report.store_healthy || report.recovery_required {
                return Err(failure_from_code("SXB-DIAG-STORE-RECOVERY"));
            }
            if report.flight_snapshot.is_none() || report.flight_snapshot_hex.is_none() {
                return Err(failure_from_code("SXB-DIAG-FLIGHT-FILE"));
            }
            Ok(())
        }
        Err(_) => Err(DiagnosticFailure::new(
            "SXB-DIAG-INTERNAL",
            "diagnostic close flush panicked",
        )),
    }
}

fn monotonic_tick_for(entry: &DiagnosticHandleEntry) -> u64 {
    u64::try_from(entry.origin.elapsed().as_nanos()).unwrap_or(u64::MAX)
}

// @sxb-wire-bindings-begin live_runtime_diagnostics.rs
#[path = "wire_generated/live_runtime_diagnostics.rs"]
mod _sxb_wire_generated_live_runtime_diagnostics;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_diagnostics::*;
// @sxb-wire-bindings-end live_runtime_diagnostics.rs

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::time::{SystemTime, UNIX_EPOCH};
    use sxb_flight_recorder::decode_snapshot;
    use sxb_incident::validate_offline;
    use sxb_incident_store::IncidentStore;

    type TestResult<T = ()> = Result<T, Box<dyn std::error::Error>>;

    #[test]
    fn wire_enums_reject_unknown_values() {
        assert_eq!(boundary_from_wire("NOPE"), None);
        assert_eq!(severity_from_wire("CRITICAL"), None);
        assert_eq!(recoverability_from_wire("FATAL"), None);
        assert_eq!(state_effect_from_wire("UNKNOWN").is_some(), true);
    }

    #[test]
    fn closed_handle_ids_are_not_reused() {
        let first = match next_handle_id() {
            Ok(value) => value,
            Err(_) => return,
        };
        let second = match next_handle_id() {
            Ok(value) => value,
            Err(_) => return,
        };
        assert!(second > first);
        assert!(acquire_handle(first).is_err());
    }

    #[test]
    fn pending_older_handle_never_aliases_a_later_campaign_handle() -> TestResult {
        let root = temp_root("pending-handle")?;
        let first = open_handle(&root, "session-pending-old")?;
        let second = open_handle(&root, "session-pending-new")?;
        assert!(second > first);
        let first_closed: serde_json::Value =
            serde_json::from_str(&close(first, r#"{"schemaVersion":1}"#))?;
        let second_closed: serde_json::Value =
            serde_json::from_str(&close(second, r#"{"schemaVersion":1}"#))?;
        assert_eq!(first_closed["status"], "CLOSED");
        assert_eq!(second_closed["status"], "CLOSED");
        fs::remove_dir_all(&root)?;
        Ok(())
    }

    #[test]
    fn abi_capture_duplicate_flush_and_offline_parse_close_over_tombstone() -> TestResult {
        let root = temp_root("abi")?;
        let handle = open_handle(&root, "session-abi")?;
        let request = capture_request("repeat-incident");
        let first: serde_json::Value = serde_json::from_str(&capture(handle, &request))?;
        let second: serde_json::Value = serde_json::from_str(&capture(handle, &request))?;
        assert_eq!(first["status"], "CAPTURED");
        assert_eq!(second["status"], "CAPTURED");
        assert_eq!(
            first["result"]["incidentId"],
            second["result"]["incidentId"]
        );
        assert_eq!(first["result"]["occurrenceCount"], 1);
        assert_eq!(second["result"]["occurrenceCount"], 2);

        let flushed: serde_json::Value =
            serde_json::from_str(&flush(handle, r#"{"schemaVersion":1}"#))?;
        assert_eq!(flushed["status"], "FLUSHED");
        assert_eq!(flushed["result"]["storeHealthy"], true);
        let snapshot_hex = flushed["result"]["flightSnapshotHex"]
            .as_str()
            .ok_or("missing snapshot hex")?;
        decode_snapshot(&decode_hex(snapshot_hex)?)?;

        let policy = StorePolicy::new(DIAGNOSTIC_STORE_FILES, DIAGNOSTIC_STORE_BYTES)?;
        let mut store = IncidentStore::open(StdFileSystem, root.clone(), policy)?;
        let latest = store
            .latest_record()
            .ok_or("missing stored incident")?
            .sequence();
        let package = store.read_package(latest)?;
        assert_eq!(validate_offline(&package)?.incident_occurrence_count(), 2);
        drop(store);

        let closed: serde_json::Value =
            serde_json::from_str(&close(handle, r#"{"schemaVersion":1}"#))?;
        assert_eq!(closed["status"], "CLOSED");
        let late: serde_json::Value = serde_json::from_str(&capture(handle, &request))?;
        assert_eq!(late["status"], "ERROR");
        assert_eq!(late["diagnosticCode"], "SXB-DIAG-HANDLE-CLOSED");
        let replacement = open_handle(&root, "session-abi-next")?;
        assert_ne!(replacement, handle);
        let after_close: serde_json::Value = serde_json::from_str(&capture(handle, &request))?;
        assert_eq!(after_close["diagnosticCode"], "SXB-DIAG-HANDLE-CLOSED");
        let _: serde_json::Value =
            serde_json::from_str(&close(replacement, r#"{"schemaVersion":1}"#))?;
        fs::remove_dir_all(&root)?;
        Ok(())
    }

    #[test]
    fn close_flushes_final_flight_snapshot_and_releases_handle() -> TestResult {
        let root = temp_root("close-flush")?;
        let handle = open_handle(&root, "session-close-flush")?;
        let record = DiagnosticBoundaryInputV1 {
            kind: RecordKind::Boundary,
            started_tick: 10,
            finished_tick: 11,
            generation: 1,
            sequence: 2,
            game_day: 3,
            tick: 4,
            ledger_tick: 5,
            state_hash: [0x44; 32],
            operation_id: Some("op-close-flush"),
            attempt_id: Some("attempt-1"),
            attempt_number: 1,
            action: "live.boundary",
            outcome_code: Some("SXB-LIVE-SUCCESS"),
            summary: "",
            at_unix_millis: 100,
            action_boundary: ActionBoundary::JniBoundary,
            action_phase: ActionPhase::Completed,
        };
        let recorded = with_handle(handle, |entry| {
            entry
                .session
                .record_boundary(&record)
                .map_err(failure_from_session)
        });
        if let Err(failure) = recorded {
            return Err(format!("boundary failed: {}", failure.code).into());
        }
        if root.join("flight.sxb").exists() {
            return Err("flight snapshot existed before close flush".into());
        }

        let closed: serde_json::Value =
            serde_json::from_str(&close(handle, r#"{"schemaVersion":1}"#))?;
        assert_eq!(closed["status"], "CLOSED");
        let bytes = fs::read(root.join("flight.sxb"))?;
        let snapshot = decode_snapshot(&bytes)?;
        assert!(snapshot.len() > 0);
        let late: serde_json::Value =
            serde_json::from_str(&flush(handle, r#"{"schemaVersion":1}"#))?;
        assert_eq!(late["diagnosticCode"], "SXB-DIAG-HANDLE-CLOSED");
        fs::remove_dir_all(&root)?;
        Ok(())
    }

    #[test]
    fn close_flush_failure_is_reported_and_still_releases_handle() -> TestResult {
        let root = temp_root("close-failure")?;
        let handle = open_handle(&root, "session-close-failure")?;
        fs::create_dir(root.join("flight.sxb.tmp"))?;

        let closed: serde_json::Value =
            serde_json::from_str(&close(handle, r#"{"schemaVersion":1}"#))?;
        assert_eq!(closed["status"], "ERROR");
        assert_eq!(closed["diagnosticCode"], "SXB-DIAG-FLIGHT-FILE");
        assert_eq!(closed["handleId"], handle);
        let late: serde_json::Value =
            serde_json::from_str(&capture(handle, &capture_request("late-close")))?;
        assert_eq!(late["diagnosticCode"], "SXB-DIAG-HANDLE-CLOSED");
        fs::remove_dir_all(&root)?;
        Ok(())
    }

    #[test]
    fn flush_and_close_reject_oversized_requests_without_releasing_handle() -> TestResult {
        let root = temp_root("request-limit")?;
        let handle = open_handle(&root, "session-request-limit")?;
        let oversized = " ".repeat(MAX_REQUEST_BYTES + 1);

        let flushed: serde_json::Value = serde_json::from_str(&flush(handle, &oversized))?;
        assert_eq!(flushed["status"], "ERROR");
        assert_eq!(flushed["diagnosticCode"], "SXB-DIAG-REQUEST");
        let closed: serde_json::Value = serde_json::from_str(&close(handle, &oversized))?;
        assert_eq!(closed["status"], "ERROR");
        assert_eq!(closed["diagnosticCode"], "SXB-DIAG-REQUEST");
        let still_open: serde_json::Value =
            serde_json::from_str(&close(handle, r#"{"schemaVersion":1}"#))?;
        assert_eq!(still_open["status"], "CLOSED");
        fs::remove_dir_all(&root)?;
        Ok(())
    }

    #[test]
    fn automatic_live_boundary_captures_error_and_closed_callback_cannot_write() -> TestResult {
        let root = temp_root("auto")?;
        let handle = open_handle(&root, "session-auto")?;
        let request = format!(r#"{{"diagnosticSessionHandleId":{handle}}}"#);
        let live_handle = u64::MAX.saturating_sub(100);
        let first_response = match crate::dispatch_live_runtime_buffer_operation(
            live_handle,
            crate::LIVE_BUFFER_OPERATION_READ_VIEW,
            &request,
        ) {
            Ok(value) => value,
            Err(status) => return Err(format!("first dispatch failed: {status}").into()),
        };
        let first_json: serde_json::Value = serde_json::from_str(&first_response)?;
        assert_eq!(first_json["status"], "ERROR");
        let second_response = match crate::dispatch_live_runtime_buffer_operation(
            live_handle,
            crate::LIVE_BUFFER_OPERATION_READ_VIEW,
            &request,
        ) {
            Ok(value) => value,
            Err(status) => return Err(format!("second dispatch failed: {status}").into()),
        };
        let second_json: serde_json::Value = serde_json::from_str(&second_response)?;
        assert_eq!(second_json["status"], "ERROR");
        let policy = StorePolicy::new(DIAGNOSTIC_STORE_FILES, DIAGNOSTIC_STORE_BYTES)?;
        let mut store = IncidentStore::open(StdFileSystem, root.clone(), policy)?;
        let latest = store
            .latest_record()
            .ok_or("missing automatic incident")?
            .sequence();
        let package = store.read_package(latest)?;
        assert_eq!(validate_offline(&package)?.incident_occurrence_count(), 2);
        drop(store);

        let _: serde_json::Value = serde_json::from_str(&close(handle, r#"{"schemaVersion":1}"#))?;
        let after_close = match crate::dispatch_live_runtime_buffer_operation(
            live_handle,
            crate::LIVE_BUFFER_OPERATION_READ_VIEW,
            &request,
        ) {
            Ok(value) => value,
            Err(status) => return Err(format!("late dispatch failed: {status}").into()),
        };
        let after_json: serde_json::Value = serde_json::from_str(&after_close)?;
        assert_eq!(after_json["status"], "ERROR");
        assert_ne!(after_json["diagnosticCode"], "SXB-DIAG-HANDLE-CLOSED");
        let store = IncidentStore::open(StdFileSystem, root.clone(), policy)?;
        assert_eq!(store.records().len(), 2);
        drop(store);
        fs::remove_dir_all(&root)?;
        Ok(())
    }

    fn open_handle(root: &std::path::Path, session_id: &str) -> TestResult<u64> {
        let request = serde_json::json!({
            "schemaVersion": 1,
            "sessionId": session_id,
            "rootPath": root.to_string_lossy(),
            "gameVersion": "0.98a-RC8",
            "locale": "zh-CN",
            "modVersion": "0.9.12-preview",
            "developerMode": true
        });
        let response: serde_json::Value = serde_json::from_str(&open(&request.to_string()))?;
        assert_eq!(response["status"], "OPENED", "{response}");
        Ok(response["handleId"].as_u64().ok_or("missing handle id")?)
    }

    fn capture_request(key: &str) -> String {
        serde_json::json!({
            "schemaVersion": 1,
            "incidentKey": key,
            "boundary": "UI_INPUT",
            "action": "ui.warning",
            "outcomeCode": "SXB-UI-WARN",
            "reasonCode": "SXB-UI-WARN",
            "playerMessageKey": "sxb.error.ui.read_failed",
            "severity": "WARNING",
            "recoverability": "RECOVERABLE",
            "businessStateEffect": "UNCHANGED",
            "retryable": false,
            "idempotentReplay": false,
            "sameOperationIdRequired": true,
            "summary": "bounded diagnostic summary",
            "operationId": null,
            "attemptNumber": 1
        })
        .to_string()
    }

    fn temp_root(label: &str) -> TestResult<PathBuf> {
        let nanos = SystemTime::now().duration_since(UNIX_EPOCH)?.as_nanos();
        Ok(std::env::temp_dir().join(format!(
            "sxb-abi-diagnostics-{label}-{}-{nanos}",
            std::process::id()
        )))
    }

    fn decode_hex(value: &str) -> TestResult<Vec<u8>> {
        if value.len() % 2 != 0 {
            return Err("odd hex length".into());
        }
        let mut output = Vec::with_capacity(value.len() / 2);
        for pair in value.as_bytes().chunks_exact(2) {
            let high = hex_nibble(pair[0]).ok_or("invalid hex")?;
            let low = hex_nibble(pair[1]).ok_or("invalid hex")?;
            output.push(high << 4 | low);
        }
        Ok(output)
    }

    fn hex_nibble(value: u8) -> Option<u8> {
        match value {
            b'0'..=b'9' => Some(value.saturating_sub(b'0')),
            b'a'..=b'f' => Some(value.saturating_sub(b'a').saturating_add(10)),
            _ => None,
        }
    }
}
