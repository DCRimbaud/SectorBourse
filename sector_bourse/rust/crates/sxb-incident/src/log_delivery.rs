//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-incident/src/log_delivery.rs
//! Crate：sxb-incident
//!
//! 职责：
//!   提供诊断日志端口的有界排队、非递归重入隔离、异常与 panic 吞并以及精确背压计数。
//!
//! 边界与不变量：
//!   队列只接收已脱敏的 `RedactedText`，构造时一次性预留逻辑容量；满队列拒绝新日志并累计
//!   背压计数，不阻塞业务调用。日志器执行期间再次入队或刷写会立即被拒绝并计数，不会递归调用；
//!   日志器返回失败或 panic 时当前条目留在队首，由后续有限刷写重试，队列长度与内存分配不增长。
//!
//! 失败语义：
//!   构造仅因零容量或预留失败返回错误；运行期日志器失败、panic 和重入均被隔离在诊断侧，
//!   不向交易、账本或宿主业务传播。累计入队计数达到 `u128` 上限时置位耗尽标志并拒绝新入队。
//!
//! 线程与生命周期：
//!   `DiagnosticLogRelay` 使用 owner 线程局部 `Cell`/`RefCell`，不实现 `Sync`，不得跨线程并发调用；
//!   队列和日志器状态完全属于当前实例，析构不触发同步刷盘或递归日志。
//!
//! 最近修改：2026-12-22 05:52:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::RedactedText;
use std::cell::{Cell, RefCell};
use std::collections::VecDeque;
use std::error::Error;
use std::fmt::{Display, Formatter};
use std::panic::{catch_unwind, AssertUnwindSafe};

/// 诊断日志端口返回的失败标记。
///
/// 端口不携带原始异常文本或业务载荷，中继只统计失败并把条目留在队首重试。
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct DiagnosticLogWriteFailure;

/// 已脱敏诊断日志端口的同步写入契约。
///
/// 实现可以在日志器内部抛错或 panic；调用方必须通过 [`DiagnosticLogRelay`] 排队，
/// 由该边界吞并异常并保证业务调用不受影响。
pub trait DiagnosticLogSink {
    /// 写入一条已脱敏、无控制字符的诊断文本。
    fn write(&mut self, line: &RedactedText) -> Result<(), DiagnosticLogWriteFailure>;
}

/// 诊断日志中继构造失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DiagnosticLogRelayError {
    /// 队列逻辑容量必须大于零。
    ZeroCapacity,
    /// 无法一次性预留固定队列空间。
    AllocationFailed,
}

impl Display for DiagnosticLogRelayError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(match self {
            Self::ZeroCapacity => "diagnostic log relay capacity must be non-zero",
            Self::AllocationFailed => "diagnostic log relay allocation failed",
        })
    }
}

impl Error for DiagnosticLogRelayError {}

/// 单条日志入队结果；调用方无需因诊断结果改变业务事务。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DiagnosticLogEnqueue {
    /// 已进入有界队列。
    Queued,
    /// 队列已满，新日志被拒绝并计入背压。
    Backpressured,
    /// 日志器尚未返回时发生重入，新日志被拒绝并计入重入抑制。
    Reentrant,
    /// 累计计数达到上限，拒绝入队以保持计数语义。
    CounterExhausted,
}

/// 一次有界刷写的结果；所有计数只描述本次调用。
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct DiagnosticLogFlushReport {
    attempted: usize,
    delivered: usize,
    sink_failures: usize,
    panics: usize,
    reentrant_suppressed: usize,
    remaining: usize,
    counter_exhausted: bool,
}

impl DiagnosticLogFlushReport {
    /// 本次尝试交给日志器的条目数。
    #[must_use]
    pub const fn attempted(&self) -> usize {
        self.attempted
    }

    /// 本次成功写出的条目数。
    #[must_use]
    pub const fn delivered(&self) -> usize {
        self.delivered
    }

    /// 本次因日志器返回失败而停止前遇到的失败次数。
    #[must_use]
    pub const fn sink_failures(&self) -> usize {
        self.sink_failures
    }

    /// 本次因日志器 panic 而停止前捕获的 panic 次数。
    #[must_use]
    pub const fn panics(&self) -> usize {
        self.panics
    }

    /// 本次调用自身因外层日志器尚未返回而被抑制的次数。
    #[must_use]
    pub const fn reentrant_suppressed(&self) -> usize {
        self.reentrant_suppressed
    }

    /// 刷写结束后仍在有界队列中的条目数。
    #[must_use]
    pub const fn remaining(&self) -> usize {
        self.remaining
    }

    /// 本实例是否曾遇到累计计数溢出并拒绝后续计数写入。
    #[must_use]
    pub const fn counter_exhausted(&self) -> bool {
        self.counter_exhausted
    }
}

/// 中继生命周期内的累计计数快照。
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct DiagnosticLogCounters {
    accepted: u128,
    backpressured: u128,
    delivered: u128,
    sink_failures: u128,
    panics: u128,
    reentrant_suppressed: u128,
    counter_exhausted: bool,
}

impl DiagnosticLogCounters {
    /// 累计成功入队条目数。
    #[must_use]
    pub const fn accepted(&self) -> u128 {
        self.accepted
    }

    /// 累计因满队列拒绝的条目数。
    #[must_use]
    pub const fn backpressured(&self) -> u128 {
        self.backpressured
    }

    /// 累计成功交给日志器的条目数。
    #[must_use]
    pub const fn delivered(&self) -> u128 {
        self.delivered
    }

    /// 累计日志器返回失败的次数；失败条目保留在队首。
    #[must_use]
    pub const fn sink_failures(&self) -> u128 {
        self.sink_failures
    }

    /// 累计被边界捕获的日志器 panic 次数；panic 条目保留在队首。
    #[must_use]
    pub const fn panics(&self) -> u128 {
        self.panics
    }

    /// 累计被非递归守卫拒绝的入队或刷写次数。
    #[must_use]
    pub const fn reentrant_suppressed(&self) -> u128 {
        self.reentrant_suppressed
    }

    /// 是否任一累计计数曾经无法继续递增。
    #[must_use]
    pub const fn counter_exhausted(&self) -> bool {
        self.counter_exhausted
    }
}

/// 有界、非递归且隔离异常的诊断日志中继。
pub struct DiagnosticLogRelay<S: DiagnosticLogSink> {
    sink: RefCell<S>,
    queue: RefCell<VecDeque<RedactedText>>,
    capacity: usize,
    dispatching: Cell<bool>,
    accepted: Cell<u128>,
    backpressured: Cell<u128>,
    delivered: Cell<u128>,
    sink_failures: Cell<u128>,
    panics: Cell<u128>,
    reentrant_suppressed: Cell<u128>,
    counter_exhausted: Cell<bool>,
}

impl<S: DiagnosticLogSink> DiagnosticLogRelay<S> {
    /// 用注入日志器和固定逻辑容量构造中继，并预先预留队列空间。
    pub fn new(sink: S, capacity: usize) -> Result<Self, DiagnosticLogRelayError> {
        if capacity == 0 {
            return Err(DiagnosticLogRelayError::ZeroCapacity);
        }
        let mut queue = VecDeque::new();
        queue
            .try_reserve_exact(capacity)
            .map_err(|_| DiagnosticLogRelayError::AllocationFailed)?;
        Ok(Self {
            sink: RefCell::new(sink),
            queue: RefCell::new(queue),
            capacity,
            dispatching: Cell::new(false),
            accepted: Cell::new(0),
            backpressured: Cell::new(0),
            delivered: Cell::new(0),
            sink_failures: Cell::new(0),
            panics: Cell::new(0),
            reentrant_suppressed: Cell::new(0),
            counter_exhausted: Cell::new(false),
        })
    }

    /// 返回固定的逻辑队列容量。
    #[must_use]
    pub const fn capacity(&self) -> usize {
        self.capacity
    }

    /// 返回当前等待日志器的条目数。
    #[must_use]
    pub fn pending_len(&self) -> usize {
        self.queue
            .try_borrow()
            .map(|queue| queue.len())
            .unwrap_or(0)
    }

    /// 尝试把已脱敏文本放入有界队列；满队列和重入都不会阻塞或影响业务结果。
    #[must_use]
    pub fn enqueue(&self, line: RedactedText) -> DiagnosticLogEnqueue {
        if self.dispatching.get() {
            self.record_reentrant();
            return DiagnosticLogEnqueue::Reentrant;
        }
        let Ok(mut queue) = self.queue.try_borrow_mut() else {
            self.record_reentrant();
            return DiagnosticLogEnqueue::Reentrant;
        };
        if queue.len() >= self.capacity {
            self.increment(&self.backpressured);
            return DiagnosticLogEnqueue::Backpressured;
        }
        if !self.increment(&self.accepted) {
            return DiagnosticLogEnqueue::CounterExhausted;
        }
        // 构造函数已预留完整逻辑容量，非满队列的 push_back 不会扩容。
        queue.push_back(line);
        DiagnosticLogEnqueue::Queued
    }

    /// 在给定条目预算内顺序刷写队列；日志器失败或 panic 时保留当前条目并立即停止本轮。
    ///
    /// 外层日志器执行期间发生的重入刷写直接返回被抑制报告，不再次借用或调用日志器。
    #[must_use]
    pub fn flush_bounded(&self, maximum_lines: usize) -> DiagnosticLogFlushReport {
        if self.dispatching.replace(true) {
            self.record_reentrant();
            return DiagnosticLogFlushReport {
                reentrant_suppressed: 1,
                remaining: self.pending_len(),
                counter_exhausted: self.counter_exhausted.get(),
                ..DiagnosticLogFlushReport::default()
            };
        }
        let _guard = DispatchResetGuard {
            flag: &self.dispatching,
        };
        let mut report = DiagnosticLogFlushReport::default();
        while report.attempted < maximum_lines {
            let Some(line) = self.pop_front() else {
                break;
            };
            report.attempted = report.attempted.saturating_add(1);
            let outcome = catch_unwind(AssertUnwindSafe(|| {
                let mut sink = self
                    .sink
                    .try_borrow_mut()
                    .map_err(|_| DiagnosticLogWriteFailure)?;
                sink.write(&line)
            }));
            match outcome {
                Ok(Ok(())) => {
                    report.delivered = report.delivered.saturating_add(1);
                    self.increment(&self.delivered);
                }
                Ok(Err(DiagnosticLogWriteFailure)) => {
                    report.sink_failures = 1;
                    self.increment(&self.sink_failures);
                    self.restore_front(line);
                    break;
                }
                Err(_) => {
                    report.panics = 1;
                    self.increment(&self.panics);
                    self.restore_front(line);
                    break;
                }
            }
        }
        report.remaining = self.pending_len();
        report.counter_exhausted = self.counter_exhausted.get();
        report
    }

    /// 返回当前累计计数快照。
    #[must_use]
    pub fn counters(&self) -> DiagnosticLogCounters {
        DiagnosticLogCounters {
            accepted: self.accepted.get(),
            backpressured: self.backpressured.get(),
            delivered: self.delivered.get(),
            sink_failures: self.sink_failures.get(),
            panics: self.panics.get(),
            reentrant_suppressed: self.reentrant_suppressed.get(),
            counter_exhausted: self.counter_exhausted.get(),
        }
    }

    fn pop_front(&self) -> Option<RedactedText> {
        self.queue.try_borrow_mut().ok()?.pop_front()
    }

    fn restore_front(&self, line: RedactedText) {
        if let Ok(mut queue) = self.queue.try_borrow_mut() {
            queue.push_front(line);
        }
    }

    fn record_reentrant(&self) {
        self.increment(&self.reentrant_suppressed);
    }

    fn increment(&self, counter: &Cell<u128>) -> bool {
        match counter.get().checked_add(1) {
            Some(next) => {
                counter.set(next);
                true
            }
            None => {
                self.counter_exhausted.set(true);
                false
            }
        }
    }
}

struct DispatchResetGuard<'a> {
    flag: &'a Cell<bool>,
}

impl Drop for DispatchResetGuard<'_> {
    fn drop(&mut self) {
        self.flag.set(false);
    }
}

#[cfg(test)]
mod tests {
    use super::{
        DiagnosticLogEnqueue, DiagnosticLogRelay, DiagnosticLogRelayError, DiagnosticLogSink,
        DiagnosticLogWriteFailure,
    };
    use crate::RedactedText;

    struct NoopSink;

    impl DiagnosticLogSink for NoopSink {
        fn write(&mut self, _line: &RedactedText) -> Result<(), DiagnosticLogWriteFailure> {
            Ok(())
        }
    }

    #[test]
    fn fixed_queue_capacity_never_grows_under_flood() -> Result<(), Box<dyn std::error::Error>> {
        let relay = DiagnosticLogRelay::new(NoopSink, 8)?;
        let allocated_before = relay.queue.try_borrow()?.capacity();
        let line = RedactedText::from_untrusted("bounded diagnostic")?;
        for _ in 0..10_000 {
            let _ = relay.enqueue(line.clone());
        }
        let queue = relay.queue.try_borrow()?;
        assert_eq!(queue.len(), 8);
        assert_eq!(queue.capacity(), allocated_before);
        assert_eq!(relay.counters().backpressured(), 9_992);
        Ok(())
    }

    #[test]
    fn zero_capacity_is_rejected() {
        assert!(matches!(
            DiagnosticLogRelay::new(NoopSink, 0),
            Err(DiagnosticLogRelayError::ZeroCapacity)
        ));
    }

    #[test]
    fn accepted_counter_exhaustion_rejects_without_queue_growth(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let relay = DiagnosticLogRelay::new(NoopSink, 2)?;
        relay.accepted.set(u128::MAX);
        let outcome = relay.enqueue(RedactedText::from_untrusted("bounded diagnostic")?);
        assert_eq!(outcome, DiagnosticLogEnqueue::CounterExhausted);
        assert_eq!(relay.pending_len(), 0);
        assert!(relay.counters().counter_exhausted());
        Ok(())
    }
}
