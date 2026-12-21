//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-flight-recorder/tests/flight_recorder.rs
//! Crate：sxb-flight-recorder
//!
//! 职责：
//!   验证固定容量窗口、精确丢弃计数、乱序和重复阶段、incident 故障边界以及
//!   snapshot/rotate/clear 状态语义。
//!
//! 边界与不变量：
//!   测试只使用调用方注入的时间戳，不访问时钟、文件或生产业务状态。
//!
//! 已知风险：
//!   集成测试通过公开 API 验证逻辑容量与计数；底层预留容量由 recorder 模块单元测试补充检查。
//!
//! 最近修改：2026-12-22 05:52:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use sxb_flight_recorder::{
    AnomalyFlags, BoundaryRecord, FlightRecorder, Identifier, IdentifierError, MonotonicTimestamp,
    RecordKind, Stage, StateHash, StateHashError,
};

fn identifier(value: &str) -> Result<Identifier, IdentifierError> {
    Identifier::new(value)
}

fn boundary(sequence: u64, started: u64, finished: u64) -> BoundaryRecord {
    BoundaryRecord {
        kind: RecordKind::Boundary,
        stage: Stage::SAVE,
        started_at: MonotonicTimestamp::new(started),
        finished_at: MonotonicTimestamp::new(finished),
        operation_id: None,
        attempt_id: None,
        generation: 7,
        sequence,
        game_day: 3,
        tick: sequence.saturating_mul(10),
        ledger_tick: sequence,
        state_hash: StateHash::from_bytes([0x11; 32]),
    }
}

#[test]
fn overflow_is_bounded_and_dropped_count_is_exact() -> Result<(), Box<dyn std::error::Error>> {
    let mut recorder = FlightRecorder::new(3)?;
    let mut retained_sequences = Vec::new();
    let mut last_receipt = None;

    for sequence in 0_u64..10 {
        let started = sequence.saturating_mul(10);
        let receipt = recorder.record(boundary(sequence, started, started.saturating_add(4)))?;
        if sequence < 3 {
            assert!(!receipt.evicted_oldest());
            assert_eq!(receipt.dropped_count(), 0);
        } else {
            assert!(receipt.evicted_oldest());
            assert_eq!(
                receipt.dropped_count(),
                u128::from(sequence.saturating_sub(2))
            );
        }
        last_receipt = Some(receipt);
        retained_sequences.push(sequence);
    }

    let receipt = last_receipt.ok_or("missing final receipt")?;
    assert_eq!(recorder.capacity(), 3);
    assert_eq!(recorder.len(), 3);
    assert_eq!(recorder.accepted_count(), 10);
    assert_eq!(recorder.dropped_count(), 7);
    assert_eq!(receipt.retained_count(), 3);
    assert_eq!(receipt.accepted_count(), 10);
    assert_eq!(receipt.dropped_count(), 7);

    let snapshot = recorder.snapshot()?;
    let sequences = snapshot
        .records()
        .iter()
        .map(|record| record.sequence())
        .collect::<Vec<_>>();
    assert_eq!(sequences, vec![7, 8, 9]);
    assert_eq!(snapshot.accepted_count(), 10);
    assert_eq!(snapshot.dropped_count(), 7);
    assert_eq!(retained_sequences.len(), 10);
    Ok(())
}

#[test]
fn sustained_flood_keeps_fixed_window_and_exact_backpressure_count(
) -> Result<(), Box<dyn std::error::Error>> {
    const CAPACITY: usize = 16;
    const SAMPLES: u64 = 100_000;
    let mut recorder = FlightRecorder::new(CAPACITY)?;
    let mut last_receipt = None;
    for sequence in 0_u64..SAMPLES {
        let started = sequence.saturating_mul(4);
        last_receipt =
            Some(recorder.record(boundary(sequence, started, started.saturating_add(2)))?);
    }
    let receipt = last_receipt.ok_or("missing flood receipt")?;
    assert_eq!(receipt.retained_count(), CAPACITY);
    assert_eq!(receipt.accepted_count(), u128::from(SAMPLES));
    assert_eq!(
        receipt.dropped_count(),
        u128::from(
            SAMPLES
                .checked_sub(CAPACITY as u64)
                .ok_or("capacity exceeded samples")?
        )
    );
    let snapshot = recorder.snapshot()?;
    assert_eq!(snapshot.len(), CAPACITY);
    assert_eq!(
        snapshot.records().first().map(|record| record.sequence()),
        Some(
            SAMPLES
                .checked_sub(CAPACITY as u64)
                .ok_or("invalid first sequence")?
        )
    );
    assert_eq!(
        snapshot.records().last().map(|record| record.sequence()),
        Some(SAMPLES.checked_sub(1).ok_or("invalid last sequence")?)
    );
    Ok(())
}

#[test]
fn snapshot_rotate_and_clear_have_distinct_non_mutating_semantics(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut recorder = FlightRecorder::new(2)?;
    recorder.record(boundary(1, 10, 12))?;
    recorder.record(boundary(2, 20, 24))?;
    recorder.record(boundary(3, 30, 33))?;

    let first = recorder.snapshot()?;
    let second = recorder.snapshot()?;
    assert_eq!(first, second);
    assert_eq!(recorder.len(), 2);
    assert_eq!(recorder.dropped_count(), 1);

    let rotated = recorder.rotate()?;
    assert_eq!(rotated, first);
    assert!(recorder.is_empty());
    assert_eq!(recorder.accepted_count(), 0);
    assert_eq!(recorder.dropped_count(), 0);
    assert_eq!(recorder.capacity(), 2);

    recorder.record(boundary(10, 100, 101))?;
    recorder.clear();
    let cleared = recorder.snapshot()?;
    assert!(cleared.is_empty());
    assert_eq!(cleared.capacity(), 2);
    assert_eq!(cleared.accepted_count(), 0);
    assert_eq!(cleared.dropped_count(), 0);
    Ok(())
}

#[test]
fn out_of_order_and_duplicate_stages_are_preserved_with_flags(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut recorder = FlightRecorder::new(8)?;
    let operation = identifier("sxb-op-42")?;
    let first_attempt = identifier("sxb-attempt-1")?;
    let second_attempt = identifier("sxb-attempt-2")?;

    let mut first = boundary(42, 100, 110);
    first.operation_id = Some(operation);
    first.attempt_id = Some(first_attempt);
    let first_receipt = recorder.record(first)?;
    assert_eq!(first_receipt.anomalies(), AnomalyFlags::NONE);

    let mut out_of_order = first;
    out_of_order.stage = Stage::JNI;
    out_of_order.started_at = MonotonicTimestamp::new(80);
    out_of_order.finished_at = MonotonicTimestamp::new(120);
    let out_of_order_receipt = recorder.record(out_of_order)?;
    assert!(out_of_order_receipt
        .anomalies()
        .contains(AnomalyFlags::OUT_OF_ORDER_TIMESTAMP));
    assert!(!out_of_order_receipt
        .anomalies()
        .contains(AnomalyFlags::DUPLICATE_STAGE));

    let mut duplicate = first;
    duplicate.started_at = MonotonicTimestamp::new(130);
    duplicate.finished_at = MonotonicTimestamp::new(140);
    let duplicate_receipt = recorder.record(duplicate)?;
    assert!(duplicate_receipt
        .anomalies()
        .contains(AnomalyFlags::DUPLICATE_STAGE));
    assert!(!duplicate_receipt
        .anomalies()
        .contains(AnomalyFlags::OUT_OF_ORDER_TIMESTAMP));

    let mut retry = first;
    retry.attempt_id = Some(second_attempt);
    retry.started_at = MonotonicTimestamp::new(150);
    retry.finished_at = MonotonicTimestamp::new(160);
    let retry_receipt = recorder.record(retry)?;
    assert_eq!(retry_receipt.anomalies(), AnomalyFlags::NONE);

    let snapshot = recorder.snapshot()?;
    assert_eq!(snapshot.len(), 4);
    assert_eq!(
        snapshot.records().first().map(|record| record.stage()),
        Some(Stage::SAVE)
    );
    assert_eq!(
        snapshot.records().get(1).map(|record| record.stage()),
        Some(Stage::JNI)
    );
    Ok(())
}

#[test]
fn incident_fault_boundary_is_a_caller_reported_record() -> Result<(), Box<dyn std::error::Error>> {
    let mut recorder = FlightRecorder::new(4)?;
    let mut incident = boundary(9, 200, 150);
    incident.kind = RecordKind::Incident;
    incident.stage = Stage::DIAGNOSTIC_FLUSH;
    incident.operation_id = Some(identifier("sxb-op-flush")?);
    incident.attempt_id = Some(identifier("sxb-attempt-7")?);

    let receipt = recorder.record(incident)?;
    assert!(receipt
        .anomalies()
        .contains(AnomalyFlags::INVALID_TIME_RANGE));
    assert_eq!(receipt.retained_count(), 1);

    let snapshot = recorder.snapshot()?;
    let stored = snapshot
        .records()
        .first()
        .ok_or("missing incident record")?;
    assert_eq!(stored.kind(), RecordKind::Incident);
    assert_eq!(stored.stage(), Stage::DIAGNOSTIC_FLUSH);
    assert_eq!(stored.elapsed_ticks(), None);
    assert_eq!(
        stored.operation_id().map(|value| value.as_str().to_owned()),
        Some("sxb-op-flush".to_owned())
    );
    assert_eq!(
        stored.attempt_id().map(|value| value.as_str().to_owned()),
        Some("sxb-attempt-7".to_owned())
    );
    Ok(())
}

#[test]
fn zero_capacity_and_invalid_identifiers_are_rejected_without_panicking(
) -> Result<(), Box<dyn std::error::Error>> {
    assert!(FlightRecorder::new(0).is_err());
    assert_eq!(Identifier::new(""), Err(IdentifierError::Empty));
    assert_eq!(
        Identifier::new("contains space"),
        Err(IdentifierError::ControlOrWhitespace)
    );
    assert_eq!(
        Identifier::new("line\nbreak"),
        Err(IdentifierError::ControlOrWhitespace)
    );
    assert_eq!(
        Identifier::new("op\u{202e}spoof"),
        Err(IdentifierError::ControlOrWhitespace)
    );
    assert_eq!(
        Identifier::new("op\u{200b}hidden"),
        Err(IdentifierError::ControlOrWhitespace)
    );
    assert_eq!(
        Identifier::new("op\u{2066}isolate"),
        Err(IdentifierError::ControlOrWhitespace)
    );
    assert_eq!(Identifier::new(&"x".repeat(160))?.as_str().len(), 160);
    assert_eq!(
        Identifier::new(&"x".repeat(161)),
        Err(IdentifierError::TooLong)
    );
    assert_eq!(
        StateHash::from_hex(&"A".repeat(64)),
        Err(StateHashError::InvalidHex)
    );
    Ok(())
}
