//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-flight-recorder/src/codec.rs
//! Crate：sxb-flight-recorder
//!
//! 职责：
//!   把不可变快照编码为固定字段顺序的稳定大端二进制，并提供不依赖 recorder 状态的
//!   纯离线解析器、严格不变量检查和 SHA-256 校验。
//!
//! 边界与不变量：
//!   编解码只处理内存字节，不读取时钟、文件或环境；编码先校验快照容量与计数守恒，解析要求
//!   magic、版本、头长、载荷长度、容量计数守恒、最小记录载荷、标识符、耗时规范性和尾部
//!   SHA-256 全部匹配。计数必须满足固定窗口生命周期关系；异常位必须与已保留历史一致，
//!   无淘汰历史时还要求双向精确。编码在一次性保留输出缓冲区后不再增长，失败返回错误而不 panic。
//!
//! 已知风险：
//!   格式版本一经发布不得复用；任何字段顺序、宽度或校验范围变化都必须提升格式版本。
//!
//! 最近修改：2026-12-22 18:43:19 +08:00
//! SXB-RUST-FILE-HEADER:END

use sha2::{Digest, Sha256};

use crate::{
    AnomalyFlags, BoundaryRecord, FlightSnapshot, Identifier, MonotonicTimestamp, RecordKind,
    RecordedBoundary, SnapshotError, Stage, StateHash, MAX_IDENTIFIER_BYTES,
};

/// 快照固定文件头 magic，对应版本 1。
pub const SNAPSHOT_MAGIC: [u8; 8] = *b"SXBFR001";

/// 当前稳定二进制格式版本。
pub const SNAPSHOT_FORMAT_VERSION: u16 = 1;

/// 固定头长度：magic 到载荷长度字段。
pub const SNAPSHOT_HEADER_BYTES: usize = 68;

/// 快照尾部 SHA-256 校验和长度。
pub const SNAPSHOT_CHECKSUM_BYTES: usize = 32;

const SNAPSHOT_HEADER_BYTES_U16: u16 = 68;
const RECORD_FIXED_BYTES: usize = 105;

/// 编码不可变快照。
pub fn encode_snapshot(snapshot: &FlightSnapshot) -> Result<Vec<u8>, SnapshotError> {
    let payload_length = payload_length(snapshot.records())?;
    let body_length = SNAPSHOT_HEADER_BYTES
        .checked_add(payload_length)
        .ok_or(SnapshotError::LengthOverflow)?;
    let total_length = body_length
        .checked_add(SNAPSHOT_CHECKSUM_BYTES)
        .ok_or(SnapshotError::LengthOverflow)?;
    let capacity =
        u64::try_from(snapshot.capacity()).map_err(|_| SnapshotError::CapacityOutOfRange)?;
    let retained_count =
        u64::try_from(snapshot.len()).map_err(|_| SnapshotError::RecordCountOutOfRange)?;
    if capacity == 0 {
        return Err(SnapshotError::ZeroCapacity);
    }
    if retained_count > capacity {
        return Err(SnapshotError::RecordCountOutOfRange);
    }
    validate_snapshot_accounting(
        snapshot.capacity(),
        snapshot.len(),
        snapshot.accepted_count(),
        snapshot.dropped_count(),
    )?;
    validate_record_history(snapshot.records(), snapshot.dropped_count() > 0)?;
    let payload_length_u64 =
        u64::try_from(payload_length).map_err(|_| SnapshotError::LengthOverflow)?;

    let mut output = Vec::new();
    output
        .try_reserve_exact(total_length)
        .map_err(|_| SnapshotError::AllocationFailed)?;
    output.extend_from_slice(&SNAPSHOT_MAGIC);
    output.extend_from_slice(&SNAPSHOT_FORMAT_VERSION.to_be_bytes());
    output.extend_from_slice(&SNAPSHOT_HEADER_BYTES_U16.to_be_bytes());
    output.extend_from_slice(&capacity.to_be_bytes());
    output.extend_from_slice(&retained_count.to_be_bytes());
    output.extend_from_slice(&snapshot.accepted_count().to_be_bytes());
    output.extend_from_slice(&snapshot.dropped_count().to_be_bytes());
    output.extend_from_slice(&payload_length_u64.to_be_bytes());
    for record in snapshot.records() {
        encode_record(&mut output, record);
    }
    let checksum = Sha256::digest(&output);
    output.extend_from_slice(checksum.as_slice());
    Ok(output)
}

/// 独立解析并校验稳定二进制快照。
///
/// 该函数只依赖输入字节，不要求存在 [`crate::FlightRecorder`]，也不访问时钟或 I/O。
pub fn decode_snapshot(source: &[u8]) -> Result<FlightSnapshot, SnapshotError> {
    let minimum_length = SNAPSHOT_HEADER_BYTES
        .checked_add(SNAPSHOT_CHECKSUM_BYTES)
        .ok_or(SnapshotError::LengthOverflow)?;
    if source.len() < minimum_length {
        return Err(SnapshotError::Truncated);
    }
    let checksum_start = source
        .len()
        .checked_sub(SNAPSHOT_CHECKSUM_BYTES)
        .ok_or(SnapshotError::Truncated)?;
    let body = source
        .get(..checksum_start)
        .ok_or(SnapshotError::Truncated)?;
    let expected_checksum = source
        .get(checksum_start..)
        .ok_or(SnapshotError::Truncated)?;

    let mut header = Cursor::new(body);
    let magic = header.read_array::<8>()?;
    if magic != SNAPSHOT_MAGIC {
        return Err(SnapshotError::InvalidMagic);
    }
    let version = header.read_u16()?;
    if version != SNAPSHOT_FORMAT_VERSION {
        return Err(SnapshotError::UnsupportedVersion(version));
    }
    let header_length = header.read_u16()?;
    if header_length != SNAPSHOT_HEADER_BYTES_U16 {
        return Err(SnapshotError::InvalidHeaderLength(header_length));
    }
    let capacity_u64 = header.read_u64()?;
    if capacity_u64 == 0 {
        return Err(SnapshotError::ZeroCapacity);
    }
    let capacity = usize::try_from(capacity_u64).map_err(|_| SnapshotError::CapacityOutOfRange)?;
    let retained_u64 = header.read_u64()?;
    let retained_count =
        usize::try_from(retained_u64).map_err(|_| SnapshotError::RecordCountOutOfRange)?;
    if retained_u64 > capacity_u64 || retained_count > capacity {
        return Err(SnapshotError::RecordCountOutOfRange);
    }
    let accepted_count = header.read_u128()?;
    let dropped_count = header.read_u128()?;
    validate_snapshot_accounting(capacity, retained_count, accepted_count, dropped_count)?;
    let payload_length_u64 = header.read_u64()?;
    let payload_length =
        usize::try_from(payload_length_u64).map_err(|_| SnapshotError::PayloadLengthMismatch)?;
    let payload = header.remaining();
    if payload.len() != payload_length {
        return Err(SnapshotError::PayloadLengthMismatch);
    }

    let actual_checksum = Sha256::digest(body);
    if actual_checksum.as_slice() != expected_checksum {
        return Err(SnapshotError::ChecksumMismatch);
    }
    let minimum_payload_length = retained_count
        .checked_mul(RECORD_FIXED_BYTES)
        .ok_or(SnapshotError::LengthOverflow)?;
    if payload.len() < minimum_payload_length {
        return Err(SnapshotError::Truncated);
    }

    let mut payload_reader = Cursor::new(payload);
    let mut records = Vec::new();
    records
        .try_reserve_exact(retained_count)
        .map_err(|_| SnapshotError::AllocationFailed)?;
    for _ in 0..retained_count {
        records.push(decode_record(&mut payload_reader)?);
    }
    if !payload_reader.is_empty() {
        return Err(SnapshotError::TrailingBytes);
    }
    validate_record_history(&records, dropped_count > 0)?;

    Ok(FlightSnapshot::from_parts(
        capacity,
        accepted_count,
        dropped_count,
        records,
    ))
}

fn validate_snapshot_accounting(
    capacity: usize,
    retained_count: usize,
    accepted_count: u128,
    dropped_count: u128,
) -> Result<(), SnapshotError> {
    let capacity_width = u128::try_from(capacity).map_err(|_| SnapshotError::AccountingMismatch)?;
    let retained_width =
        u128::try_from(retained_count).map_err(|_| SnapshotError::AccountingMismatch)?;
    let expected_retained = accepted_count.min(capacity_width);
    let expected_dropped = accepted_count
        .checked_sub(expected_retained)
        .ok_or(SnapshotError::AccountingMismatch)?;
    if retained_width != expected_retained || dropped_count != expected_dropped {
        return Err(SnapshotError::AccountingMismatch);
    }
    Ok(())
}

fn validate_record_history(
    records: &[RecordedBoundary],
    has_dropped_history: bool,
) -> Result<(), SnapshotError> {
    let mut max_started_at: Option<MonotonicTimestamp> = None;
    for (index, current) in records.iter().enumerate() {
        let anomalies = current.anomalies();
        let known_out_of_order =
            max_started_at.is_some_and(|previous| current.started_at() < previous);
        let out_of_order_flagged = anomalies.contains(AnomalyFlags::OUT_OF_ORDER_TIMESTAMP);
        if known_out_of_order && !out_of_order_flagged {
            return Err(SnapshotError::InvalidAnomalyFlags(anomalies.bits()));
        }

        let known_duplicate = records.get(..index).unwrap_or(&[]).iter().any(|previous| {
            current
                .record()
                .duplicate_identity_matches(&previous.record())
        });
        let duplicate_flagged = anomalies.contains(AnomalyFlags::DUPLICATE_STAGE);
        if known_duplicate && !duplicate_flagged {
            return Err(SnapshotError::InvalidAnomalyFlags(anomalies.bits()));
        }

        if !has_dropped_history
            && (out_of_order_flagged != known_out_of_order || duplicate_flagged != known_duplicate)
        {
            return Err(SnapshotError::InvalidAnomalyFlags(anomalies.bits()));
        }

        max_started_at = match max_started_at {
            Some(previous) if previous >= current.started_at() => Some(previous),
            _ => Some(current.started_at()),
        };
    }
    Ok(())
}

fn payload_length(records: &[RecordedBoundary]) -> Result<usize, SnapshotError> {
    let mut total = 0_usize;
    for record in records {
        let mut record_length = RECORD_FIXED_BYTES;
        for value in [record.operation_id(), record.attempt_id()]
            .into_iter()
            .flatten()
        {
            let encoded_identifier = usize::from(value.encoded_len())
                .checked_add(1)
                .ok_or(SnapshotError::LengthOverflow)?;
            record_length = record_length
                .checked_add(encoded_identifier)
                .ok_or(SnapshotError::LengthOverflow)?;
        }
        total = total
            .checked_add(record_length)
            .ok_or(SnapshotError::LengthOverflow)?;
    }
    Ok(total)
}

fn encode_record(output: &mut Vec<u8>, record: &RecordedBoundary) {
    let value = record.record();
    output.push(value.kind.code());
    output.push(0);
    output.extend_from_slice(&value.stage.code().to_be_bytes());
    output.extend_from_slice(&value.generation.to_be_bytes());
    output.extend_from_slice(&value.sequence.to_be_bytes());
    output.extend_from_slice(&value.game_day.to_be_bytes());
    output.extend_from_slice(&value.tick.to_be_bytes());
    output.extend_from_slice(&value.ledger_tick.to_be_bytes());
    output.extend_from_slice(&value.started_at.ticks().to_be_bytes());
    output.extend_from_slice(&value.finished_at.ticks().to_be_bytes());
    match record.elapsed_ticks() {
        Some(elapsed) => {
            output.push(1);
            output.extend_from_slice(&elapsed.to_be_bytes());
        }
        None => {
            output.push(0);
            output.extend_from_slice(&0_u64.to_be_bytes());
        }
    }
    output.extend_from_slice(&record.anomalies().bits().to_be_bytes());
    output.extend_from_slice(value.state_hash.as_bytes());
    encode_optional_identifier(output, record.operation_id());
    encode_optional_identifier(output, record.attempt_id());
}

fn encode_optional_identifier(output: &mut Vec<u8>, identifier: Option<Identifier>) {
    match identifier {
        Some(value) => {
            output.push(1);
            output.push(value.encoded_len());
            output.extend_from_slice(value.as_bytes());
        }
        None => output.push(0),
    }
}

fn decode_record(reader: &mut Cursor<'_>) -> Result<RecordedBoundary, SnapshotError> {
    let kind_code = reader.read_u8()?;
    let kind =
        RecordKind::from_code(kind_code).ok_or(SnapshotError::InvalidRecordKind(kind_code))?;
    let reserved = reader.read_u8()?;
    if reserved != 0 {
        return Err(SnapshotError::NonZeroReservedByte(reserved));
    }
    let stage_code = reader.read_u16()?;
    let stage = Stage::from_code(stage_code).ok_or(SnapshotError::InvalidStage(stage_code))?;
    let generation = reader.read_u64()?;
    let sequence = reader.read_u64()?;
    let game_day = reader.read_u64()?;
    let tick = reader.read_u64()?;
    let ledger_tick = reader.read_u64()?;
    let started_at = MonotonicTimestamp::new(reader.read_u64()?);
    let finished_at = MonotonicTimestamp::new(reader.read_u64()?);
    let elapsed_marker = reader.read_u8()?;
    let encoded_elapsed = reader.read_u64()?;
    let elapsed_ticks = match elapsed_marker {
        0 => {
            if encoded_elapsed != 0 {
                return Err(SnapshotError::InvalidElapsedEncoding);
            }
            None
        }
        1 => Some(encoded_elapsed),
        _ => return Err(SnapshotError::InvalidElapsedEncoding),
    };
    let computed_elapsed = if finished_at.ticks() >= started_at.ticks() {
        finished_at.ticks().checked_sub(started_at.ticks())
    } else {
        None
    };
    if elapsed_ticks != computed_elapsed {
        return Err(SnapshotError::InvalidElapsedEncoding);
    }
    let anomaly_bits = reader.read_u16()?;
    let anomalies = AnomalyFlags::from_bits(anomaly_bits)
        .ok_or(SnapshotError::InvalidAnomalyFlags(anomaly_bits))?;
    if anomalies.contains(AnomalyFlags::INVALID_TIME_RANGE) != elapsed_ticks.is_none() {
        return Err(SnapshotError::InvalidAnomalyFlags(anomaly_bits));
    }
    let state_hash = StateHash::from_bytes(reader.read_array::<32>()?);
    let operation_id = decode_optional_identifier(reader)?;
    let attempt_id = decode_optional_identifier(reader)?;
    let record = BoundaryRecord {
        kind,
        stage,
        started_at,
        finished_at,
        operation_id,
        attempt_id,
        generation,
        sequence,
        game_day,
        tick,
        ledger_tick,
        state_hash,
    };
    Ok(RecordedBoundary::new(record, elapsed_ticks, anomalies))
}

fn decode_optional_identifier(
    reader: &mut Cursor<'_>,
) -> Result<Option<Identifier>, SnapshotError> {
    match reader.read_u8()? {
        0 => Ok(None),
        1 => {
            let length = usize::from(reader.read_u8()?);
            if length == 0 || length > MAX_IDENTIFIER_BYTES {
                return Err(SnapshotError::InvalidIdentifier);
            }
            let bytes = reader.read_exact(length)?;
            Identifier::from_encoded(bytes)
                .map(Some)
                .map_err(|_| SnapshotError::InvalidIdentifier)
        }
        marker => Err(SnapshotError::InvalidOptionalMarker(marker)),
    }
}

struct Cursor<'a> {
    source: &'a [u8],
    offset: usize,
}

impl<'a> Cursor<'a> {
    const fn new(source: &'a [u8]) -> Self {
        Self { source, offset: 0 }
    }

    fn read_u8(&mut self) -> Result<u8, SnapshotError> {
        let value = self
            .source
            .get(self.offset)
            .copied()
            .ok_or(SnapshotError::Truncated)?;
        self.offset = self
            .offset
            .checked_add(1)
            .ok_or(SnapshotError::LengthOverflow)?;
        Ok(value)
    }

    fn read_u16(&mut self) -> Result<u16, SnapshotError> {
        Ok(u16::from_be_bytes(self.read_array::<2>()?))
    }

    fn read_u64(&mut self) -> Result<u64, SnapshotError> {
        Ok(u64::from_be_bytes(self.read_array::<8>()?))
    }

    fn read_u128(&mut self) -> Result<u128, SnapshotError> {
        Ok(u128::from_be_bytes(self.read_array::<16>()?))
    }

    fn read_array<const LENGTH: usize>(&mut self) -> Result<[u8; LENGTH], SnapshotError> {
        let bytes = self.read_exact(LENGTH)?;
        <[u8; LENGTH]>::try_from(bytes).map_err(|_| SnapshotError::Truncated)
    }

    fn read_exact(&mut self, length: usize) -> Result<&'a [u8], SnapshotError> {
        let end = self
            .offset
            .checked_add(length)
            .ok_or(SnapshotError::LengthOverflow)?;
        let bytes = self
            .source
            .get(self.offset..end)
            .ok_or(SnapshotError::Truncated)?;
        self.offset = end;
        Ok(bytes)
    }

    fn remaining(&self) -> &'a [u8] {
        match self.source.get(self.offset..) {
            Some(remaining) => remaining,
            None => &[],
        }
    }

    fn is_empty(&self) -> bool {
        self.remaining().is_empty()
    }
}

#[cfg(test)]
mod tests {
    use super::{encode_snapshot, FlightSnapshot, SnapshotError};

    #[test]
    fn encoder_rejects_invalid_snapshot_accounting() {
        let zero_capacity = FlightSnapshot::from_parts(0, 0, 0, Vec::new());
        assert_eq!(
            encode_snapshot(&zero_capacity),
            Err(SnapshotError::ZeroCapacity)
        );

        let broken_accounting = FlightSnapshot::from_parts(1, 0, 1, Vec::new());
        assert_eq!(
            encode_snapshot(&broken_accounting),
            Err(SnapshotError::AccountingMismatch)
        );
    }
}
