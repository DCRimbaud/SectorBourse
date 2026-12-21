//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-flight-recorder/tests/offline_parser.rs
//! Crate：sxb-flight-recorder
//!
//! 职责：
//!   验证稳定二进制快照的确定性编码、无 recorder 状态参与的离线恢复解析、
//!   校验和及规范字段拒绝路径。
//!
//! 边界与不变量：
//!   测试只在内存中构造和修改字节，不访问文件、时钟或生产业务状态。
//!
//! 已知风险：
//!   这些测试固定当前 v1 编码契约；字段语义变化时必须显式升级格式版本。
//!
//! 最近修改：2026-12-22 05:52:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use sha2::{Digest, Sha256};
use sxb_flight_recorder::{
    decode_snapshot, encode_snapshot, BoundaryRecord, FlightRecorder, Identifier,
    MonotonicTimestamp, RecordKind, SnapshotError, Stage, StateHash, SNAPSHOT_CHECKSUM_BYTES,
    SNAPSHOT_FORMAT_VERSION, SNAPSHOT_HEADER_BYTES, SNAPSHOT_MAGIC,
};

const PINNED_V1_SHA256: [u8; 32] = [
    0x7f, 0xd4, 0x11, 0x29, 0x9f, 0xd3, 0x4a, 0x4f, 0x9d, 0x86, 0x40, 0xff, 0x5b, 0xde, 0x22, 0x59,
    0x71, 0x90, 0xc2, 0xa3, 0xc5, 0xf8, 0xa3, 0xfa, 0x79, 0x3a, 0xc2, 0x1b, 0x0f, 0x89, 0x38, 0x53,
];

fn identifier(value: &str) -> Result<Identifier, sxb_flight_recorder::IdentifierError> {
    Identifier::new(value)
}

fn record(sequence: u64) -> Result<BoundaryRecord, sxb_flight_recorder::IdentifierError> {
    let started = sequence.saturating_mul(10).saturating_add(1);
    Ok(BoundaryRecord {
        kind: if sequence == 4 {
            RecordKind::Incident
        } else {
            RecordKind::Boundary
        },
        stage: if sequence == 4 {
            Stage::DIAGNOSTIC_WRITE
        } else {
            Stage::LEDGER
        },
        started_at: MonotonicTimestamp::new(started),
        finished_at: MonotonicTimestamp::new(started.saturating_add(3)),
        operation_id: Some(identifier("sxb-op-77")?),
        attempt_id: if sequence == 4 {
            Some(identifier("attempt-failed-write")?)
        } else {
            None
        },
        generation: 2,
        sequence,
        game_day: 5,
        tick: sequence.saturating_mul(3),
        ledger_tick: sequence,
        state_hash: StateHash::from_bytes([sequence as u8; 32]),
    })
}

fn recompute_checksum(bytes: &mut [u8]) -> Result<(), Box<dyn std::error::Error>> {
    let body_length = bytes
        .len()
        .checked_sub(SNAPSHOT_CHECKSUM_BYTES)
        .ok_or("snapshot is shorter than checksum")?;
    let (body, checksum) = bytes.split_at_mut(body_length);
    let digest = Sha256::digest(body);
    checksum.copy_from_slice(digest.as_slice());
    Ok(())
}

#[test]
fn snapshot_bytes_are_deterministic_and_roundtrip_after_recorder_is_gone(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut first = FlightRecorder::new(4)?;
    let mut second = FlightRecorder::new(4)?;
    for sequence in 0_u64..7 {
        let value = record(sequence)?;
        first.record(value)?;
        second.record(value)?;
    }

    let first_snapshot = first.snapshot()?;
    let second_snapshot = second.snapshot()?;
    assert_eq!(first_snapshot, second_snapshot);

    let first_bytes = encode_snapshot(&first_snapshot)?;
    let second_bytes = encode_snapshot(&second_snapshot)?;
    assert_eq!(first_bytes, second_bytes);

    drop(first);
    drop(second);
    let decoded = decode_snapshot(&first_bytes)?;
    assert_eq!(decoded, first_snapshot);
    assert_eq!(decoded.len(), 4);
    assert_eq!(decoded.accepted_count(), 7);
    assert_eq!(decoded.dropped_count(), 3);
    assert_eq!(
        decoded
            .records()
            .iter()
            .map(|value| value.sequence())
            .collect::<Vec<_>>(),
        vec![3, 4, 5, 6]
    );
    assert_eq!(
        decoded.records().first().map(|value| value.kind()),
        Some(RecordKind::Boundary)
    );
    assert_eq!(
        decoded.records().get(1).map(|value| value.kind()),
        Some(RecordKind::Incident)
    );
    assert_eq!(encode_snapshot(&decoded)?, first_bytes);
    Ok(())
}

#[test]
fn durable_snapshot_recovers_last_committed_boundary_after_unpersisted_tail(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut recorder = FlightRecorder::new(8)?;
    let mut committed = record(40)?;
    committed.stage = Stage::LEDGER;
    committed.state_hash = StateHash::from_bytes([0xa5; 32]);
    recorder.record(committed)?;
    let durable = encode_snapshot(&recorder.snapshot()?)?;

    for sequence in 41_u64..=55_u64 {
        let mut tail = record(sequence)?;
        tail.state_hash = StateHash::from_bytes([sequence as u8; 32]);
        recorder.record(tail)?;
    }
    drop(recorder);

    let recovered = decode_snapshot(&durable)?;
    let last = recovered
        .records()
        .last()
        .ok_or("durable snapshot lost committed record")?;
    assert_eq!(last.sequence(), 40);
    assert_eq!(last.stage(), Stage::LEDGER);
    assert_eq!(last.state_hash().as_bytes(), &[0xa5; 32]);
    assert_eq!(recovered.accepted_count(), 1);
    assert_eq!(recovered.dropped_count(), 0);

    let mut corrupted = durable;
    *corrupted
        .last_mut()
        .ok_or("durable snapshot missing checksum")? ^= 0x80;
    assert_eq!(
        decode_snapshot(&corrupted),
        Err(SnapshotError::ChecksumMismatch)
    );
    Ok(())
}

#[test]
fn v1_header_and_checksum_are_stable() -> Result<(), Box<dyn std::error::Error>> {
    let mut recorder = FlightRecorder::new(3)?;
    let mut value = record(1)?;
    value.stage = Stage::TICK;
    value.operation_id = None;
    value.attempt_id = None;
    value.generation = 1;
    value.sequence = 2;
    value.game_day = 3;
    value.tick = 4;
    value.ledger_tick = 5;
    value.started_at = MonotonicTimestamp::new(10);
    value.finished_at = MonotonicTimestamp::new(25);
    value.state_hash = StateHash::from_bytes([0xab; 32]);
    recorder.record(value)?;

    let snapshot = recorder.snapshot()?;
    let encoded = encode_snapshot(&snapshot)?;
    assert!(encoded.starts_with(&SNAPSHOT_MAGIC));
    assert_eq!(
        encoded.get(8..10),
        Some(SNAPSHOT_FORMAT_VERSION.to_be_bytes().as_slice())
    );
    assert_eq!(
        encoded.get(10..12),
        Some((SNAPSHOT_HEADER_BYTES as u16).to_be_bytes().as_slice())
    );
    let payload_start = SNAPSHOT_HEADER_BYTES;
    let checksum_start = encoded
        .len()
        .checked_sub(SNAPSHOT_CHECKSUM_BYTES)
        .ok_or("missing checksum")?;
    let payload_length = encoded
        .get(payload_start..checksum_start)
        .map(<[u8]>::len)
        .ok_or("missing payload")?;
    assert_eq!(payload_length, 105);
    let expected_length = SNAPSHOT_HEADER_BYTES
        .checked_add(105)
        .and_then(|value| value.checked_add(SNAPSHOT_CHECKSUM_BYTES))
        .ok_or("length overflow")?;
    assert_eq!(encoded.len(), expected_length);

    let body = encoded.get(..checksum_start).ok_or("missing body")?;
    let checksum = encoded
        .get(checksum_start..)
        .ok_or("missing checksum bytes")?;
    let digest = Sha256::digest(body);
    assert_eq!(checksum, digest.as_slice());
    assert_eq!(checksum, PINNED_V1_SHA256);
    Ok(())
}

#[test]
fn offline_parser_rejects_corruption_without_panicking() -> Result<(), Box<dyn std::error::Error>> {
    let mut recorder = FlightRecorder::new(3)?;
    let mut source = record(1)?;
    source.operation_id = Some(identifier("sxb-op-parser")?);
    source.attempt_id = Some(identifier("sxb-attempt-parser")?);
    recorder.record(source)?;
    let valid = encode_snapshot(&recorder.snapshot()?)?;

    let mut bad_magic = valid.clone();
    *bad_magic.first_mut().ok_or("missing magic byte")? = b'X';
    assert_eq!(
        decode_snapshot(&bad_magic),
        Err(SnapshotError::InvalidMagic)
    );

    let short = valid.get(..50).ok_or("invalid short snapshot")?;
    assert_eq!(decode_snapshot(short), Err(SnapshotError::Truncated));
    let truncated = valid.get(..99).ok_or("invalid truncated header")?;
    assert_eq!(decode_snapshot(truncated), Err(SnapshotError::Truncated));

    let shortened_payload = valid
        .get(..valid.len().saturating_sub(1))
        .ok_or("invalid truncation")?;
    assert_eq!(
        decode_snapshot(shortened_payload),
        Err(SnapshotError::PayloadLengthMismatch)
    );

    let mut bad_checksum = valid.clone();
    *bad_checksum.last_mut().ok_or("missing checksum byte")? ^= 0x01;
    assert_eq!(
        decode_snapshot(&bad_checksum),
        Err(SnapshotError::ChecksumMismatch)
    );

    let mut unknown_version = valid.clone();
    *unknown_version.get_mut(9).ok_or("missing version byte")? = 2;
    recompute_checksum(&mut unknown_version)?;
    assert_eq!(
        decode_snapshot(&unknown_version),
        Err(SnapshotError::UnsupportedVersion(2))
    );

    let mut accounting_mismatch = valid.clone();
    *accounting_mismatch
        .get_mut(43)
        .ok_or("missing accepted byte")? = 2;
    recompute_checksum(&mut accounting_mismatch)?;
    assert_eq!(
        decode_snapshot(&accounting_mismatch),
        Err(SnapshotError::AccountingMismatch)
    );

    let mut payload_mismatch = valid.clone();
    *payload_mismatch
        .get_mut(67)
        .ok_or("missing payload length byte")? = 0x6a;
    recompute_checksum(&mut payload_mismatch)?;
    assert_eq!(
        decode_snapshot(&payload_mismatch),
        Err(SnapshotError::PayloadLengthMismatch)
    );

    let mut invalid_elapsed = valid.clone();
    *invalid_elapsed
        .get_mut(128)
        .ok_or("missing elapsed marker")? = 0;
    for byte in invalid_elapsed
        .get_mut(129..137)
        .ok_or("missing elapsed bytes")?
    {
        *byte = 0;
    }
    recompute_checksum(&mut invalid_elapsed)?;
    assert_eq!(
        decode_snapshot(&invalid_elapsed),
        Err(SnapshotError::InvalidElapsedEncoding)
    );

    let mut invalid_anomalies = valid.clone();
    *invalid_anomalies
        .get_mut(138)
        .ok_or("missing anomaly byte")? = 0x80;
    recompute_checksum(&mut invalid_anomalies)?;
    assert_eq!(
        decode_snapshot(&invalid_anomalies),
        Err(SnapshotError::InvalidAnomalyFlags(0x0080))
    );

    let mut invalid_optional = valid;
    *invalid_optional
        .get_mut(171)
        .ok_or("missing optional marker")? = 2;
    recompute_checksum(&mut invalid_optional)?;
    assert_eq!(
        decode_snapshot(&invalid_optional),
        Err(SnapshotError::InvalidOptionalMarker(2))
    );
    Ok(())
}

#[test]
fn forged_record_count_is_rejected_before_allocation() -> Result<(), Box<dyn std::error::Error>> {
    let recorder = FlightRecorder::new(1)?;
    let mut forged = encode_snapshot(&recorder.snapshot()?)?;
    let retained_count =
        u64::try_from(usize::MAX / 256).map_err(|_| "forged record count does not fit u64")?;
    let retained_count_bytes = retained_count.to_be_bytes();
    let accepted_count = u128::from(retained_count).to_be_bytes();

    forged
        .get_mut(12..20)
        .ok_or("missing capacity bytes")?
        .copy_from_slice(&retained_count_bytes);
    forged
        .get_mut(20..28)
        .ok_or("missing retained count bytes")?
        .copy_from_slice(&retained_count_bytes);
    forged
        .get_mut(28..44)
        .ok_or("missing accepted count bytes")?
        .copy_from_slice(&accepted_count);
    forged
        .get_mut(44..60)
        .ok_or("missing dropped count bytes")?
        .fill(0);
    recompute_checksum(&mut forged)?;

    assert_eq!(decode_snapshot(&forged), Err(SnapshotError::Truncated));
    Ok(())
}
