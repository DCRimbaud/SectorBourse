//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/journal.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   编码和校验完整仿真快照与追加式链式日志，为崩溃恢复提供可逐条重放的输入。
//!
//! 边界与不变量：
//!   未显式检查点前日志完整保留全部已提交记录，不设置记录数或字节容量上限，也不静默淘汰；
//!   `checkpoint` 用完整快照压缩已确认历史。版本、长度、SHA-256 与命令摘要任一不符都 fail closed。
//!
//! 失败语义：
//!   截断、尾随字节、未知版本、非规范命令编码、摘要不符或链头不一致都会拒绝恢复，不猜测或跳过记录。
//!
//! 线程与生命周期：
//!   存储为进程内值对象，无后台刷新或全局句柄；调用方负责在单个仿真所有权范围内串行读写。
//!
//! 已知风险：
//!   快照校验用于检测意外损坏和单写者语义，不提供针对能同时重算校验值对手的密码学认证。
//!
//! 未验证项：
//!   尚未对真实文件、断电介质或跨进程持久化格式进行验证。
//!
//! 最近修改：2026-12-20 07:34:11 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::error::SimError;
use crate::hash::{digest_parts, hash_command, hash_state, HashDigest, TrajectoryHash};
use crate::simulation::DeterministicCommand;

const SNAPSHOT_VERSION: u8 = 1;
const JOURNAL_VERSION: u8 = 1;
const SNAPSHOT_HASH_DOMAIN: &[u8] = b"SXB_SIM_SNAPSHOT_V1";
const JOURNAL_HASH_DOMAIN: &[u8] = b"SXB_SIM_JOURNAL_ENTRY_V1";

#[derive(Clone, Debug)]
pub(crate) struct SnapshotRecord {
    bytes: Vec<u8>,
    step: u64,
    log_head: HashDigest,
}

impl SnapshotRecord {
    pub(crate) fn new(
        step: u64,
        clock_now: u64,
        state_bytes: &[u8],
        state_hash: HashDigest,
        trajectory_hash: TrajectoryHash,
        log_head: HashDigest,
    ) -> Result<Self, SimError> {
        let state_length = u32::try_from(state_bytes.len())
            .map_err(|_| SimError::ArithmeticOverflow("snapshot state length"))?;
        let overhead = 1_usize
            .checked_add(8)
            .and_then(|value| value.checked_add(8))
            .and_then(|value| value.checked_add(4))
            .and_then(|value| value.checked_add(32))
            .and_then(|value| value.checked_add(32))
            .and_then(|value| value.checked_add(32))
            .and_then(|value| value.checked_add(32))
            .ok_or(SimError::ArithmeticOverflow("snapshot overhead"))?;
        let total_length = state_bytes
            .len()
            .checked_add(overhead)
            .ok_or(SimError::ArithmeticOverflow("snapshot length"))?;

        let mut body = Vec::with_capacity(total_length);
        body.push(SNAPSHOT_VERSION);
        body.extend_from_slice(&step.to_be_bytes());
        body.extend_from_slice(&clock_now.to_be_bytes());
        body.extend_from_slice(&state_length.to_be_bytes());
        body.extend_from_slice(state_bytes);
        body.extend_from_slice(state_hash.as_bytes());
        body.extend_from_slice(trajectory_hash.digest().as_bytes());
        body.extend_from_slice(log_head.as_bytes());
        let digest = digest_parts(SNAPSHOT_HASH_DOMAIN, &[&body]);
        body.extend_from_slice(digest.as_bytes());

        Ok(Self {
            bytes: body,
            step,
            log_head,
        })
    }

    pub(crate) const fn step(&self) -> u64 {
        self.step
    }

    pub(crate) const fn log_head(&self) -> HashDigest {
        self.log_head
    }
}

#[derive(Clone, Debug)]
pub(crate) struct DecodedSnapshot {
    pub(crate) step: u64,
    pub(crate) clock_now: u64,
    pub(crate) state_bytes: Vec<u8>,
    pub(crate) state_hash: HashDigest,
    pub(crate) trajectory_hash: TrajectoryHash,
    pub(crate) log_head: HashDigest,
}

#[derive(Clone, Debug)]
pub(crate) struct ParsedJournalEntry<C> {
    pub(crate) step: u64,
    pub(crate) clock_now: u64,
    pub(crate) previous_entry_hash: HashDigest,
    pub(crate) command_hash: HashDigest,
    pub(crate) command: C,
    pub(crate) state_hash: HashDigest,
    pub(crate) trajectory_digest: HashDigest,
    pub(crate) entry_hash: HashDigest,
}

#[derive(Clone, Debug)]
pub(crate) struct DurableStore {
    snapshot: SnapshotRecord,
    journal: Vec<Vec<u8>>,
    journal_bytes: usize,
    log_head: HashDigest,
}

impl DurableStore {
    pub(crate) fn new(snapshot: SnapshotRecord) -> Self {
        let log_head = snapshot.log_head();
        Self {
            snapshot,
            journal: Vec::new(),
            journal_bytes: 0,
            log_head,
        }
    }

    pub(crate) const fn snapshot(&self) -> &SnapshotRecord {
        &self.snapshot
    }

    pub(crate) const fn log_head(&self) -> HashDigest {
        self.log_head
    }

    pub(crate) fn journal_len(&self) -> usize {
        self.journal.len()
    }

    pub(crate) const fn journal_bytes(&self) -> usize {
        self.journal_bytes
    }

    pub(crate) fn journal(&self) -> &[Vec<u8>] {
        &self.journal
    }

    pub(crate) fn validate_append(&self, record_length: usize) -> Result<(), SimError> {
        let _ = self
            .journal_bytes
            .checked_add(record_length)
            .ok_or(SimError::ArithmeticOverflow("journal bytes"))?;
        Ok(())
    }

    pub(crate) fn append(
        &mut self,
        record: Vec<u8>,
        entry_hash: HashDigest,
    ) -> Result<(), SimError> {
        self.validate_append(record.len())?;
        self.journal_bytes = self
            .journal_bytes
            .checked_add(record.len())
            .ok_or(SimError::ArithmeticOverflow("journal bytes"))?;
        self.journal.push(record);
        self.log_head = entry_hash;
        Ok(())
    }

    pub(crate) fn write_snapshot(&mut self, snapshot: SnapshotRecord) {
        self.log_head = snapshot.log_head();
        self.snapshot = snapshot;
        self.journal.clear();
        self.journal_bytes = 0;
    }

    pub(crate) fn decode_snapshot(&self) -> Result<DecodedSnapshot, SimError> {
        decode_snapshot_record(&self.snapshot.bytes)
    }

    #[cfg(test)]
    pub(crate) fn corrupt_first_journal_record_for_test(&mut self) -> bool {
        let Some(record) = self.journal.first_mut() else {
            return false;
        };
        let Some(byte) = record.last_mut() else {
            return false;
        };
        *byte ^= 0x01;
        true
    }
}

pub(crate) fn prepare_journal_record(
    step: u64,
    clock_now: u64,
    previous_entry_hash: HashDigest,
    command_bytes: &[u8],
    command_hash: HashDigest,
    state_hash: HashDigest,
    trajectory_hash: TrajectoryHash,
) -> Result<(Vec<u8>, HashDigest), SimError> {
    let command_length = u32::try_from(command_bytes.len())
        .map_err(|_| SimError::ArithmeticOverflow("journal command length"))?;
    let mut body = Vec::new();
    body.push(JOURNAL_VERSION);
    body.extend_from_slice(&step.to_be_bytes());
    body.extend_from_slice(&clock_now.to_be_bytes());
    body.extend_from_slice(previous_entry_hash.as_bytes());
    body.extend_from_slice(command_hash.as_bytes());
    body.extend_from_slice(&command_length.to_be_bytes());
    body.extend_from_slice(command_bytes);
    body.extend_from_slice(state_hash.as_bytes());
    body.extend_from_slice(trajectory_hash.digest().as_bytes());
    let entry_hash = digest_parts(JOURNAL_HASH_DOMAIN, &[&body]);
    body.extend_from_slice(entry_hash.as_bytes());
    Ok((body, entry_hash))
}

pub(crate) fn parse_journal_record<C: DeterministicCommand>(
    bytes: &[u8],
    expected_step: u64,
) -> Result<ParsedJournalEntry<C>, SimError> {
    let mut reader = Reader::new(bytes);
    let version = reader
        .read_u8()
        .map_err(|reason| corrupt(expected_step, reason))?;
    if version != JOURNAL_VERSION {
        return Err(corrupt(expected_step, "unsupported journal version"));
    }
    let step = reader
        .read_u64()
        .map_err(|reason| corrupt(expected_step, reason))?;
    if step != expected_step {
        return Err(corrupt(
            expected_step,
            format!("expected journal step {expected_step}, found {step}"),
        ));
    }
    let clock_now = reader.read_u64().map_err(|reason| corrupt(step, reason))?;
    let previous_entry_hash = reader.read_hash().map_err(|reason| corrupt(step, reason))?;
    let command_hash = reader.read_hash().map_err(|reason| corrupt(step, reason))?;
    let command_length = reader.read_u32().map_err(|reason| corrupt(step, reason))?;
    let command_length = usize::try_from(command_length)
        .map_err(|_| corrupt(step, "command length does not fit usize"))?;
    let command_bytes = reader
        .read_bytes(command_length)
        .map_err(|reason| corrupt(step, reason))?;
    let state_hash = reader.read_hash().map_err(|reason| corrupt(step, reason))?;
    let trajectory_digest = reader.read_hash().map_err(|reason| corrupt(step, reason))?;
    let body_length = reader.position();
    let stored_entry_hash = reader.read_hash().map_err(|reason| corrupt(step, reason))?;
    if reader.remaining() != 0 {
        return Err(corrupt(step, "trailing bytes after journal entry"));
    }
    let body = bytes
        .get(..body_length)
        .ok_or_else(|| corrupt(step, "journal body is truncated"))?;
    let expected_entry_hash = digest_parts(JOURNAL_HASH_DOMAIN, &[body]);
    if expected_entry_hash != stored_entry_hash {
        return Err(corrupt(step, "journal entry hash mismatch"));
    }
    let expected_command_hash = hash_command(command_bytes);
    if expected_command_hash != command_hash {
        return Err(corrupt(step, "journal command hash mismatch"));
    }
    let command = C::decode(command_bytes).map_err(|error| {
        corrupt(
            step,
            format!(
                "command decode failed: {}: {}",
                error.code(),
                error.detail()
            ),
        )
    })?;
    let mut canonical_command = Vec::new();
    command.encode(&mut canonical_command);
    if canonical_command.as_slice() != command_bytes {
        return Err(corrupt(step, "journal command encoding is not canonical"));
    }
    Ok(ParsedJournalEntry {
        step,
        clock_now,
        previous_entry_hash,
        command_hash,
        command,
        state_hash,
        trajectory_digest,
        entry_hash: stored_entry_hash,
    })
}

fn decode_snapshot_record(bytes: &[u8]) -> Result<DecodedSnapshot, SimError> {
    let mut reader = Reader::new(bytes);
    let version = reader.read_u8().map_err(snapshot_corrupt)?;
    if version != SNAPSHOT_VERSION {
        return Err(SimError::SnapshotCorrupt {
            reason: "unsupported snapshot version".to_owned(),
        });
    }
    let step = reader.read_u64().map_err(snapshot_corrupt)?;
    let clock_now = reader.read_u64().map_err(snapshot_corrupt)?;
    let state_length = reader.read_u32().map_err(snapshot_corrupt)?;
    let state_length = usize::try_from(state_length)
        .map_err(|_| snapshot_corrupt("state length does not fit usize"))?;
    let state_bytes = reader
        .read_bytes(state_length)
        .map_err(snapshot_corrupt)?
        .to_vec();
    let state_hash = reader.read_hash().map_err(snapshot_corrupt)?;
    let trajectory_digest = reader.read_hash().map_err(snapshot_corrupt)?;
    let log_head = reader.read_hash().map_err(snapshot_corrupt)?;
    let body_length = reader.position();
    let stored_hash = reader.read_hash().map_err(snapshot_corrupt)?;
    if reader.remaining() != 0 {
        return Err(snapshot_corrupt("trailing bytes after snapshot"));
    }
    let body = bytes
        .get(..body_length)
        .ok_or_else(|| snapshot_corrupt("snapshot body is truncated"))?;
    let expected_hash = digest_parts(SNAPSHOT_HASH_DOMAIN, &[body]);
    if expected_hash != stored_hash {
        return Err(snapshot_corrupt("snapshot hash mismatch"));
    }
    let expected_state_hash = hash_state(&state_bytes);
    if expected_state_hash != state_hash {
        return Err(snapshot_corrupt("snapshot state hash mismatch"));
    }
    Ok(DecodedSnapshot {
        step,
        clock_now,
        state_bytes,
        state_hash,
        trajectory_hash: TrajectoryHash::from_digest(trajectory_digest),
        log_head,
    })
}

fn corrupt(step: u64, reason: impl Into<String>) -> SimError {
    SimError::JournalCorrupt {
        step,
        reason: reason.into(),
    }
}

fn snapshot_corrupt(reason: impl Into<String>) -> SimError {
    SimError::SnapshotCorrupt {
        reason: reason.into(),
    }
}

struct Reader<'a> {
    bytes: &'a [u8],
    offset: usize,
}

impl<'a> Reader<'a> {
    const fn new(bytes: &'a [u8]) -> Self {
        Self { bytes, offset: 0 }
    }

    const fn position(&self) -> usize {
        self.offset
    }

    fn remaining(&self) -> usize {
        match self.bytes.get(self.offset..) {
            Some(bytes) => bytes.len(),
            None => 0,
        }
    }

    fn read_u8(&mut self) -> Result<u8, &'static str> {
        let bytes = self.read_bytes(1)?;
        bytes.first().copied().ok_or("truncated byte")
    }

    fn read_u32(&mut self) -> Result<u32, &'static str> {
        let bytes = self.read_bytes(4)?;
        let mut value = [0_u8; 4];
        value.copy_from_slice(bytes);
        Ok(u32::from_be_bytes(value))
    }

    fn read_u64(&mut self) -> Result<u64, &'static str> {
        let bytes = self.read_bytes(8)?;
        let mut value = [0_u8; 8];
        value.copy_from_slice(bytes);
        Ok(u64::from_be_bytes(value))
    }

    fn read_hash(&mut self) -> Result<HashDigest, &'static str> {
        let bytes = self.read_bytes(32)?;
        let mut value = [0_u8; 32];
        value.copy_from_slice(bytes);
        Ok(HashDigest::from_bytes(value))
    }

    fn read_bytes(&mut self, length: usize) -> Result<&'a [u8], &'static str> {
        let end = self
            .offset
            .checked_add(length)
            .ok_or("record offset overflow")?;
        let value = self
            .bytes
            .get(self.offset..end)
            .ok_or("record is truncated")?;
        self.offset = end;
        Ok(value)
    }
}

#[cfg(test)]
mod tests {
    use super::{
        decode_snapshot_record, parse_journal_record, prepare_journal_record, SnapshotRecord,
    };
    use crate::error::{MachineError, SimError};
    use crate::hash::{hash_command, hash_state, HashDigest, TrajectoryHash};
    use crate::rng::Seed;
    use crate::simulation::DeterministicCommand;

    #[derive(Clone, Debug, Eq, PartialEq)]
    struct LenientCommand(u8);

    impl DeterministicCommand for LenientCommand {
        fn encode(&self, output: &mut Vec<u8>) {
            output.extend_from_slice(&[0, self.0]);
        }

        fn decode(bytes: &[u8]) -> Result<Self, MachineError> {
            match bytes {
                [0 | 1, value] => Ok(Self(*value)),
                _ => Err(MachineError::new(
                    "invalid_lenient_command",
                    "expected two command bytes",
                )),
            }
        }
    }

    fn sample_record() -> Result<(Vec<u8>, HashDigest), SimError> {
        let command = LenientCommand(7);
        let mut command_bytes = Vec::new();
        command.encode(&mut command_bytes);
        let command_hash = hash_command(&command_bytes);
        let state_hash = hash_state(b"state");
        let trajectory = TrajectoryHash::genesis(Seed::new(1), state_hash);
        prepare_journal_record(
            1,
            10,
            HashDigest::ZERO,
            &command_bytes,
            command_hash,
            state_hash,
            trajectory,
        )
    }

    #[test]
    fn journal_parser_rejects_truncation_trailing_bytes_unknown_version_and_wrong_step(
    ) -> Result<(), SimError> {
        let (record, _) = sample_record()?;
        let parsed = parse_journal_record::<LenientCommand>(&record, 1)?;
        assert_eq!(parsed.step, 1);

        let truncated = &record[..record.len().saturating_sub(1)];
        assert!(matches!(
            parse_journal_record::<LenientCommand>(truncated, 1),
            Err(SimError::JournalCorrupt { .. })
        ));

        let mut trailing = record.clone();
        trailing.push(0);
        assert!(matches!(
            parse_journal_record::<LenientCommand>(&trailing, 1),
            Err(SimError::JournalCorrupt { .. })
        ));

        let mut unknown_version = record.clone();
        if let Some(version) = unknown_version.first_mut() {
            *version = 99;
        }
        assert!(matches!(
            parse_journal_record::<LenientCommand>(&unknown_version, 1),
            Err(SimError::JournalCorrupt { .. })
        ));

        assert!(matches!(
            parse_journal_record::<LenientCommand>(&record, 2),
            Err(SimError::JournalCorrupt { .. })
        ));
        Ok(())
    }

    #[test]
    fn journal_parser_rejects_non_canonical_command_bytes() -> Result<(), SimError> {
        let command_hash = hash_command(&[1, 7]);
        let state_hash = hash_state(b"state");
        let trajectory = TrajectoryHash::genesis(Seed::new(1), state_hash);
        let (record, _) = prepare_journal_record(
            1,
            10,
            HashDigest::ZERO,
            &[1, 7],
            command_hash,
            state_hash,
            trajectory,
        )?;
        assert!(matches!(
            parse_journal_record::<LenientCommand>(&record, 1),
            Err(SimError::JournalCorrupt { reason, .. }) if reason.contains("not canonical")
        ));
        Ok(())
    }

    #[test]
    fn snapshot_parser_rejects_truncation_trailing_bytes_version_and_hash_damage(
    ) -> Result<(), SimError> {
        let state = b"state";
        let state_hash = hash_state(state);
        let trajectory = TrajectoryHash::genesis(Seed::new(1), state_hash);
        let snapshot = SnapshotRecord::new(4, 20, state, state_hash, trajectory, HashDigest::ZERO)?;
        let decoded = decode_snapshot_record(&snapshot.bytes)?;
        assert_eq!(decoded.step, 4);

        let truncated = &snapshot.bytes[..snapshot.bytes.len().saturating_sub(1)];
        assert!(matches!(
            decode_snapshot_record(truncated),
            Err(SimError::SnapshotCorrupt { .. })
        ));

        let mut trailing = snapshot.bytes.clone();
        trailing.push(0);
        assert!(matches!(
            decode_snapshot_record(&trailing),
            Err(SimError::SnapshotCorrupt { .. })
        ));

        let mut unknown_version = snapshot.bytes.clone();
        if let Some(version) = unknown_version.first_mut() {
            *version = 99;
        }
        assert!(matches!(
            decode_snapshot_record(&unknown_version),
            Err(SimError::SnapshotCorrupt { .. })
        ));

        let mut damaged = snapshot.bytes.clone();
        if let Some(byte) = damaged.get_mut(2) {
            *byte ^= 0x01;
        }
        assert!(matches!(
            decode_snapshot_record(&damaged),
            Err(SimError::SnapshotCorrupt { .. })
        ));
        Ok(())
    }
}
