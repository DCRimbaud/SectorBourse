//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/production_diagnostics.rs
//! Crate：sxb-application
//!
//! 职责：验证生产诊断会话的有界 flight、重复 incident 累计、固定配额轮转、真实临时目录落盘与故障恢复。
//!
//! 边界与不变量：测试只写独立临时目录，不接触游戏、正式存档、安装目录或 UI latest JSON。
//!
//! 失败语义：计数、时间、文件数、离线校验或恢复结果任一不符都使测试失败。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::fs;
use std::path::PathBuf;
use std::time::{SystemTime, UNIX_EPOCH};
use sxb_application::production_diagnostics::{
    DiagnosticBoundaryInputV1, DiagnosticIncidentInputV1, DiagnosticSession,
    DiagnosticSessionConfigV1, DiagnosticSessionErrorV1, FLIGHT_SNAPSHOT_FILE_NAME,
};
use sxb_flight_recorder::{decode_snapshot, RecordKind};
use sxb_incident::{
    validate_offline, AbiContext, ActionBoundary, ActionPhase, BuildContext, BusinessStateEffect,
    ConfigContext, EnvironmentContext, FailureRecoverability, FailureSeverity, GameContext,
    IncidentPackage, ModContext, ProtocolContext, RedactedText, SafeIdentifier, SchemaContext,
    Sha256Digest,
};
use sxb_incident_store::{IncidentStore, StdFileSystem, StorePolicy};

type TestResult<T = ()> = Result<T, Box<dyn Error>>;

fn temp_root(label: &str) -> TestResult<PathBuf> {
    let nanos = SystemTime::now().duration_since(UNIX_EPOCH)?.as_nanos();
    Ok(std::env::temp_dir().join(format!(
        "sxb-production-diagnostics-{label}-{}-{nanos}",
        std::process::id()
    )))
}

fn environment() -> TestResult<EnvironmentContext> {
    Ok(EnvironmentContext::new(
        GameContext {
            version: RedactedText::from_untrusted("0.98a-RC8")?,
            locale: SafeIdentifier::new("zh-CN")?,
        },
        ModContext {
            mod_id: SafeIdentifier::new("sector_bourse")?,
            version: RedactedText::from_untrusted("0.9.12-preview")?,
            build_id: SafeIdentifier::new("wp5-b14")?,
            load_order: 0,
        },
        BuildContext {
            core_version: RedactedText::from_untrusted("0.1.0")?,
            build_id: SafeIdentifier::new("sxb-rust-core")?,
            native_hash: Sha256Digest::from_bytes([0x11; 32]),
        },
        AbiContext {
            abi_version: 147,
            minimum_abi_version: 1,
        },
        SchemaContext {
            save_schema_version: 1,
            canonical_encoding_version: 1,
            state_schema_version: 2,
        },
        ProtocolContext {
            protocol_version: 1,
            fingerprint: Sha256Digest::from_bytes([0x22; 32]),
        },
    ))
}

fn boundary(at: u64) -> DiagnosticBoundaryInputV1<'static> {
    DiagnosticBoundaryInputV1 {
        kind: RecordKind::Boundary,
        started_tick: at,
        finished_tick: at.saturating_add(1),
        generation: 7,
        sequence: at,
        game_day: 3,
        tick: at,
        ledger_tick: at,
        state_hash: [0x33; 32],
        operation_id: Some("sxb-op-v1-test"),
        attempt_id: Some("sxb-attempt-v1-1"),
        attempt_number: 1,
        action: "live.request",
        outcome_code: Some("SXB-LIVE-SUCCESS"),
        summary: "bounded boundary",
        at_unix_millis: at,
        action_boundary: ActionBoundary::JniBoundary,
        action_phase: ActionPhase::Completed,
    }
}

fn incident(key: &str, at: u64) -> DiagnosticIncidentInputV1<'_> {
    DiagnosticIncidentInputV1 {
        incident_id: None,
        incident_key: key,
        reason_code: "SXB-LIVE-REQUEST",
        player_message_key: "sxb.error.ui.read_failed",
        severity: FailureSeverity::Error,
        recoverability: FailureRecoverability::Recoverable,
        business_state_effect: BusinessStateEffect::Unchanged,
        operation_id: None,
        attempt_number: 1,
        retryable: true,
        idempotent_replay: true,
        same_operation_id_required: true,
        summary: "bounded incident",
        at_unix_millis: at,
    }
}

#[test]
fn production_session_persists_rotates_and_keeps_repeated_incident_semantics() -> TestResult {
    let root = temp_root("rotation")?;
    let policy = StorePolicy::new(4, 1_048_576)?;
    let config = DiagnosticSessionConfigV1 {
        session_id: "campaign-session-test".to_owned(),
        root: root.clone(),
        policy,
        flight_capacity: 16,
        action_ring_capacity: 8,
        history_capacity: 4,
        environment: environment()?,
        config: Some(ConfigContext {
            config_schema_version: 1,
            scope_source: SafeIdentifier::new("session-runtime")?,
            developer_mode: true,
            runtime_policy_version: 0,
        }),
    };
    let mut session = DiagnosticSession::open(StdFileSystem, StdFileSystem, config.clone())?;

    for index in 0_u64..200_u64 {
        let receipt = session.record_boundary(&boundary(index.saturating_mul(2)))?;
        assert!(receipt.retained_count <= 16);
    }

    let first = session.capture_incident(boundary(1_000), incident("repeat", 1_000))?;
    let second = session.capture_incident(boundary(2_000), incident("repeat", 2_000))?;
    assert_eq!(first.incident_id, second.incident_id);
    assert_eq!(first.occurrence_count, 1);
    assert_eq!(second.occurrence_count, 2);
    assert_eq!(first.first_seen_unix_millis, second.first_seen_unix_millis);
    assert!(second.last_seen_unix_millis >= second.first_seen_unix_millis);
    assert_eq!(second.last_seen_unix_millis, 2_000);

    for index in 0_u64..12_u64 {
        let key = format!("unique-{index}");
        session.capture_incident(
            boundary(3_000_u64.saturating_add(index)),
            incident(&key, 3_000_u64.saturating_add(index)),
        )?;
    }
    let flushed = session.flush();
    assert!(flushed.store_healthy, "{:?}", flushed.store_error_code);
    assert!(!flushed.recovery_required);
    assert!(flushed.store_records <= 4);
    let snapshot_hex = flushed
        .flight_snapshot_hex
        .ok_or("missing flight snapshot hex")?;
    let snapshot_bytes = decode_hex(&snapshot_hex)?;
    let decoded = decode_snapshot(&snapshot_bytes)?;
    assert_eq!(decoded.capacity(), 16);
    assert!(decoded.len() <= 16);
    assert_eq!(
        fs::read(root.join(FLIGHT_SNAPSHOT_FILE_NAME))?,
        snapshot_bytes
    );

    drop(session);
    let mut reopened = IncidentStore::open(StdFileSystem, root.clone(), policy)?;
    assert!(reopened.records().len() <= 4);
    let sequences: Vec<u64> = reopened
        .records()
        .iter()
        .map(|record| record.sequence())
        .collect();
    for sequence in sequences {
        let package = reopened.read_package(sequence)?;
        validate_offline(&package)?;
    }
    fs::remove_dir_all(&root)?;
    Ok(())
}

#[test]
fn store_publish_failure_preserves_observed_duplicate_history_across_recovery() -> TestResult {
    let root = temp_root("fault")?;
    let policy = StorePolicy::new(4, 1_048_576)?;
    let config = DiagnosticSessionConfigV1 {
        session_id: "campaign-session-fault".to_owned(),
        root: root.clone(),
        policy,
        flight_capacity: 8,
        action_ring_capacity: 4,
        history_capacity: 4,
        environment: environment()?,
        config: None,
    };
    let mut session = DiagnosticSession::open(StdFileSystem, StdFileSystem, config)?;
    let blocked_temp = root.join("incident.tmp");
    fs::create_dir(&blocked_temp)?;

    let error = match session.capture_incident(boundary(10), incident("fault-repeat", 10)) {
        Ok(_) => return Err("store failure unexpectedly succeeded".into()),
        Err(error) => error,
    };
    assert!(matches!(error, DiagnosticSessionErrorV1::Store(_)));
    let during_fault = session.flush();
    assert!(!during_fault.store_healthy);
    assert!(during_fault.store_error_code.is_some());
    assert!(during_fault.flight_snapshot.is_some());

    fs::remove_dir(&blocked_temp)?;
    let recovered = session.flush();
    assert!(recovered.store_healthy, "{:?}", recovered.store_error_code);
    let second = session.capture_incident(boundary(20), incident("fault-repeat", 20))?;
    assert_eq!(second.occurrence_count, 2);
    assert_eq!(second.first_seen_unix_millis, 10);
    assert_eq!(second.last_seen_unix_millis, 20);
    let bytes = session
        .flush()
        .flight_snapshot_hex
        .ok_or("missing snapshot after recovery")?;
    assert!(!decode_snapshot(&decode_hex(&bytes)?)?.is_empty());
    fs::remove_dir_all(&root)?;
    Ok(())
}

#[test]
fn retry_attempt_three_projects_consistently_into_decoded_latest_action_and_failure() -> TestResult
{
    let root = temp_root("retry-attempt")?;
    let policy = StorePolicy::new(4, 1_048_576)?;
    let config = DiagnosticSessionConfigV1 {
        session_id: "campaign-session-attempt-three".to_owned(),
        root: root.clone(),
        policy,
        flight_capacity: 8,
        action_ring_capacity: 4,
        history_capacity: 4,
        environment: environment()?,
        config: None,
    };
    let mut session = DiagnosticSession::open(StdFileSystem, StdFileSystem, config)?;
    session.record_boundary(&boundary(100))?;

    let mut retry_boundary = boundary(200);
    retry_boundary.attempt_id = Some("sxb-attempt-v1-3");
    retry_boundary.attempt_number = 3;
    let mut retry_incident = incident("retry-attempt-three", 200);
    retry_incident.operation_id = Some("sxb-op-v1-test");
    retry_incident.attempt_number = 3;
    let receipt = session.capture_incident(retry_boundary, retry_incident)?;

    let mut store = IncidentStore::open(StdFileSystem, root.clone(), policy)?;
    let package_bytes = store.read_package(receipt.store_sequence)?;
    validate_offline(&package_bytes)?;
    let package = IncidentPackage::decode(&package_bytes)?;
    let actions = package.recent_actions().actions();
    let latest = actions.last().ok_or("missing latest decoded action")?;
    let fallback = actions
        .get(actions.len().saturating_sub(2))
        .ok_or("missing historical decoded action")?;
    assert_eq!(fallback.attempt_id, 1);
    assert_eq!(latest.attempt_id, 3);
    assert_eq!(latest.attempt_id, package.failure().operation.attempt_id);
    assert_eq!(
        latest.operation_id.as_str(),
        package.failure().operation.operation_id.as_str()
    );
    drop(store);
    fs::remove_dir_all(&root)?;
    Ok(())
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
