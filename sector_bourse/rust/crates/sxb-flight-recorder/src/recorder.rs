//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-flight-recorder/src/recorder.rs
//! Crate：sxb-flight-recorder
//!
//! 职责：
//!   维护调用方指定容量的有界记录窗口，执行最旧淘汰、受检丢弃计数、异常检测、
//!   只读快照、轮转和清空。
//!
//! 边界与不变量：
//!   `new` 一次性预分配逻辑容量，`record` 不分配内存、不阻塞且不改变业务结果；窗口满时
//!   先淘汰最旧项再写入新项。累计接收或丢弃计数无法继续递增时，`record` 返回错误且不修改
//!   窗口、计数与时间历史。`snapshot` 不改变状态，`rotate` 在快照成功后才清空，分配失败时
//!   状态保持不变。调用方不注入时间来源，代码不访问时钟或 I/O。
//!
//! 已知风险：
//!   累计计数达到 `u128` 上限后拒绝继续记录，调用方必须显式处理错误，不能把拒绝当作成功。
//!
//! 最近修改：2026-12-20 06:32:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::collections::VecDeque;
use std::error::Error;
use std::fmt::{Display, Formatter};

use crate::{
    AnomalyFlags, BoundaryRecord, FlightSnapshot, MonotonicTimestamp, RecordReceipt,
    RecordedBoundary,
};

/// recorder 构造、记录写入、快照或轮转失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum RecorderError {
    /// 逻辑容量必须大于零。
    ZeroCapacity,
    /// 无法为固定窗口或快照结果分配内存。
    AllocationFailed,
    /// 累计接收或丢弃计数已达到 `u128` 上限，无法保持计数守恒。
    CounterOverflow,
    /// 满窗口淘汰时内部队列未返回最旧记录。
    BufferInvariant,
}

impl Display for RecorderError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::ZeroCapacity => formatter.write_str("flight recorder capacity must be non-zero"),
            Self::AllocationFailed => formatter.write_str("flight recorder allocation failed"),
            Self::CounterOverflow => {
                formatter.write_str("flight recorder counter would overflow u128")
            }
            Self::BufferInvariant => {
                formatter.write_str("flight recorder buffer invariant was violated")
            }
        }
    }
}

impl Error for RecorderError {}

/// 固定容量、无 I/O 的 flight recorder。
///
/// `accepted_count` 与 `dropped_count` 按当前窗口生命周期累计；`clear` 和成功的 `rotate`
/// 都会开始新的计数周期。快照记录按最旧到最新排列。
#[derive(Debug)]
pub struct FlightRecorder {
    capacity: usize,
    buffer: VecDeque<RecordedBoundary>,
    accepted_count: u128,
    dropped_count: u128,
    max_started_at: Option<MonotonicTimestamp>,
}

impl FlightRecorder {
    /// 固定逻辑容量并一次性预分配窗口。
    pub fn new(capacity: usize) -> Result<Self, RecorderError> {
        if capacity == 0 {
            return Err(RecorderError::ZeroCapacity);
        }
        let mut buffer = VecDeque::new();
        buffer
            .try_reserve_exact(capacity)
            .map_err(|_| RecorderError::AllocationFailed)?;
        Ok(Self {
            capacity,
            buffer,
            accepted_count: 0,
            dropped_count: 0,
            max_started_at: None,
        })
    }

    /// 返回固定逻辑容量。
    #[must_use]
    pub const fn capacity(&self) -> usize {
        self.capacity
    }

    /// 返回当前保留记录数。
    #[must_use]
    pub fn len(&self) -> usize {
        self.buffer.len()
    }

    /// 判断窗口是否为空。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.buffer.is_empty()
    }

    /// 返回当前生命周期累计接收记录数。
    #[must_use]
    pub const fn accepted_count(&self) -> u128 {
        self.accepted_count
    }

    /// 返回当前生命周期累计容量淘汰数。
    #[must_use]
    pub const fn dropped_count(&self) -> u128 {
        self.dropped_count
    }

    /// 立即写入一条记录；窗口满时淘汰最旧记录。
    ///
    /// 该调用不分配、不阻塞、不执行 I/O，也不改变调用方业务结果。累计计数将溢出时返回
    /// [`RecorderError::CounterOverflow`] 且保持状态不变。乱序、倒置时间范围和保留窗口内
    /// 重复阶段只会写入异常位集，不会拒绝记录。
    pub fn record(&mut self, record: BoundaryRecord) -> Result<RecordReceipt, RecorderError> {
        let elapsed_ticks = record.elapsed_ticks();
        let mut anomalies = AnomalyFlags::NONE;
        if elapsed_ticks.is_none() {
            anomalies = anomalies.union(AnomalyFlags::INVALID_TIME_RANGE);
        }
        if let Some(previous) = self.max_started_at {
            if record.started_at < previous {
                anomalies = anomalies.union(AnomalyFlags::OUT_OF_ORDER_TIMESTAMP);
            }
        }
        if self
            .buffer
            .iter()
            .any(|retained| record.duplicate_identity_matches(&retained.record()))
        {
            anomalies = anomalies.union(AnomalyFlags::DUPLICATE_STAGE);
        }

        let evicted_oldest = self.buffer.len() == self.capacity;
        let next_accepted = self
            .accepted_count
            .checked_add(1)
            .ok_or(RecorderError::CounterOverflow)?;
        let next_dropped = if evicted_oldest {
            self.dropped_count
                .checked_add(1)
                .ok_or(RecorderError::CounterOverflow)?
        } else {
            self.dropped_count
        };
        if evicted_oldest && self.buffer.pop_front().is_none() {
            return Err(RecorderError::BufferInvariant);
        }
        self.buffer
            .push_back(RecordedBoundary::new(record, elapsed_ticks, anomalies));
        self.accepted_count = next_accepted;
        self.dropped_count = next_dropped;
        self.max_started_at = match self.max_started_at {
            Some(previous) if previous >= record.started_at => Some(previous),
            _ => Some(record.started_at),
        };

        Ok(RecordReceipt::new(
            evicted_oldest,
            self.buffer.len(),
            self.accepted_count,
            self.dropped_count,
            anomalies,
        ))
    }

    /// 复制当前窗口为不可变快照，不改变 recorder 状态。
    pub fn snapshot(&self) -> Result<FlightSnapshot, RecorderError> {
        let mut records = Vec::new();
        records
            .try_reserve_exact(self.buffer.len())
            .map_err(|_| RecorderError::AllocationFailed)?;
        records.extend(self.buffer.iter().copied());
        Ok(FlightSnapshot::from_parts(
            self.capacity,
            self.accepted_count,
            self.dropped_count,
            records,
        ))
    }

    /// 返回当前生命周期快照，并在快照成功生成后清空窗口与计数。
    ///
    /// 若快照分配失败，返回错误且 recorder 保持原状。
    pub fn rotate(&mut self) -> Result<FlightSnapshot, RecorderError> {
        let snapshot = self.snapshot()?;
        self.clear();
        Ok(snapshot)
    }

    /// 丢弃当前保留记录并重置累计计数与异常检测历史，保留固定容量。
    pub fn clear(&mut self) {
        self.buffer.clear();
        self.accepted_count = 0;
        self.dropped_count = 0;
        self.max_started_at = None;
    }
}

#[cfg(test)]
mod tests {
    use super::{FlightRecorder, RecorderError};
    use crate::{BoundaryRecord, MonotonicTimestamp, RecordKind, Stage, StateHash};

    fn boundary(sequence: u64) -> BoundaryRecord {
        let started = sequence.saturating_mul(2);
        BoundaryRecord {
            kind: RecordKind::Boundary,
            stage: Stage::TICK,
            started_at: MonotonicTimestamp::new(started),
            finished_at: MonotonicTimestamp::new(started.saturating_add(1)),
            operation_id: None,
            attempt_id: None,
            generation: 1,
            sequence,
            game_day: 1,
            tick: sequence,
            ledger_tick: sequence,
            state_hash: StateHash::from_bytes([0x11; 32]),
        }
    }

    #[test]
    fn fixed_window_keeps_reserved_allocation_after_overflow(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let mut recorder = FlightRecorder::new(4)?;
        let allocated_before = recorder.buffer.capacity();
        for sequence in 0_u64..100 {
            recorder.record(boundary(sequence))?;
        }
        assert_eq!(recorder.len(), 4);
        assert_eq!(recorder.buffer.capacity(), allocated_before);
        assert_eq!(recorder.dropped_count(), 96);
        Ok(())
    }

    #[test]
    fn counter_overflow_rejects_without_mutating_recorder() -> Result<(), Box<dyn std::error::Error>>
    {
        let mut recorder = FlightRecorder::new(1)?;
        recorder.record(boundary(1))?;
        recorder.accepted_count = u128::MAX;
        recorder.dropped_count = u128::MAX
            .checked_sub(1)
            .ok_or("u128 maximum cannot be decremented")?;
        let before = recorder.snapshot()?;

        assert_eq!(
            recorder.record(boundary(2)),
            Err(RecorderError::CounterOverflow)
        );
        assert_eq!(recorder.snapshot()?, before);
        assert_eq!(
            recorder
                .snapshot()?
                .records()
                .first()
                .map(|value| value.sequence()),
            Some(1)
        );
        Ok(())
    }
}
