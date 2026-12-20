//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/event.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   按到期 tick 和严格插入顺序保存事件，并基于受控时钟弹出到期事件。
//!
//! 边界与不变量：
//!   队列不设置元素容量上限；单次批量的 `limit` 只限制本次取出数量，剩余到期事件继续留在队列中。
//!   同一到期 tick 按插入序号稳定排序，不依赖哈希容器遍历顺序。
//!
//! 最近修改：2026-12-20 07:34:11 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::clock::ControlledClock;
use crate::error::SimError;
use std::collections::BTreeMap;

/// 事件在队列中的稳定身份。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct EventId {
    due_at: u64,
    sequence: u64,
}

impl EventId {
    /// 返回事件到期 tick。
    #[must_use]
    pub const fn due_at(self) -> u64 {
        self.due_at
    }

    /// 返回同一到期 tick 内的稳定插入序号。
    #[must_use]
    pub const fn sequence(self) -> u64 {
        self.sequence
    }
}

/// 不设业务容量上限、顺序稳定的逻辑事件队列。
#[derive(Clone, Debug)]
pub struct EventQueue<T> {
    events: BTreeMap<EventId, T>,
    next_sequence: Option<u64>,
}

impl<T> Default for EventQueue<T> {
    fn default() -> Self {
        Self::new()
    }
}

impl<T> EventQueue<T> {
    /// 创建空事件队列。
    #[must_use]
    pub fn new() -> Self {
        Self {
            events: BTreeMap::new(),
            next_sequence: Some(0),
        }
    }

    /// 返回当前事件数。
    #[must_use]
    pub fn len(&self) -> usize {
        self.events.len()
    }

    /// 判断队列是否为空。
    #[must_use]
    pub fn is_empty(&self) -> bool {
        self.events.is_empty()
    }

    /// 在指定绝对 tick 调度事件；只有单调序号耗尽时才 fail closed。
    pub fn schedule(&mut self, due_at: u64, payload: T) -> Result<EventId, SimError> {
        let sequence = self
            .next_sequence
            .ok_or(SimError::SequenceExhausted("event queue"))?;
        let next_sequence = sequence.checked_add(1);
        let id = EventId { due_at, sequence };
        if self.events.contains_key(&id) {
            return Err(SimError::SequenceExhausted("event queue"));
        }
        self.events.insert(id, payload);
        self.next_sequence = next_sequence;
        Ok(id)
    }

    /// 查看最早事件，不关心它是否已到期。
    #[must_use]
    pub fn peek(&self) -> Option<(EventId, &T)> {
        self.events
            .first_key_value()
            .map(|(id, payload)| (*id, payload))
    }

    /// 查看最早事件，仅当它已经到期时返回。
    #[must_use]
    pub fn peek_due(&self, now: u64) -> Option<(EventId, &T)> {
        let (id, payload) = self.events.first_key_value()?;
        if id.due_at <= now {
            Some((*id, payload))
        } else {
            None
        }
    }

    /// 弹出最早事件，不检查当前时间。
    pub fn pop_next(&mut self) -> Option<(EventId, T)> {
        let id = *self.events.first_key_value()?.0;
        self.events.remove(&id).map(|payload| (id, payload))
    }

    /// 弹出最早且已到期的事件。
    pub fn pop_due(&mut self, now: u64) -> Option<(EventId, T)> {
        let id = *self.events.first_key_value()?.0;
        if id.due_at > now {
            return None;
        }
        self.events.remove(&id).map(|payload| (id, payload))
    }

    /// 取消尚未交付的事件。
    pub fn remove(&mut self, id: EventId) -> Option<T> {
        self.events.remove(&id)
    }

    pub(crate) fn due_count(&self, now: u64) -> usize {
        let upper = EventId {
            due_at: now,
            sequence: u64::MAX,
        };
        self.events.range(..=upper).count()
    }

    /// 按受控时钟弹出至多 `limit` 条到期事件，显式限制单次批大小。
    ///
    /// 未取出的到期事件仍保留在队列中，后续调用可以继续消费，不属于静默截断。
    pub fn drain_due(&mut self, clock: &ControlledClock, limit: usize) -> Vec<(EventId, T)> {
        self.drain_due_at(clock.now(), limit)
    }

    pub(crate) fn drain_due_at(&mut self, now: u64, limit: usize) -> Vec<(EventId, T)> {
        let mut drained = Vec::with_capacity(limit.min(self.events.len()));
        while drained.len() < limit {
            let Some(event) = self.pop_due(now) else {
                break;
            };
            drained.push(event);
        }
        drained
    }
}

#[cfg(test)]
mod tests {
    use super::EventQueue;
    use crate::clock::ControlledClock;
    use crate::error::SimError;

    #[test]
    fn same_due_time_uses_insertion_order_and_respects_due_time() -> Result<(), SimError> {
        let mut queue = EventQueue::new();
        assert_eq!(queue.schedule(5, "b").map(|id| id.sequence())?, 0);
        assert_eq!(queue.schedule(5, "a").map(|id| id.sequence())?, 1);
        assert_eq!(queue.schedule(7, "late").map(|id| id.sequence())?, 2);
        assert_eq!(queue.pop_due(4), None);
        assert_eq!(queue.pop_due(5).map(|(_, value)| value), Some("b"));
        assert_eq!(queue.pop_due(5).map(|(_, value)| value), Some("a"));
        assert_eq!(queue.pop_due(7).map(|(_, value)| value), Some("late"));
        assert!(queue.is_empty());
        Ok(())
    }

    #[test]
    fn drain_limit_keeps_remaining_events_and_queue_grows_without_capacity_limit(
    ) -> Result<(), SimError> {
        let mut queue = EventQueue::new();
        let mut clock = ControlledClock::new(10);
        for value in 0_u64..1024 {
            let _ = queue.schedule(10, value)?;
        }
        assert_eq!(queue.len(), 1024);
        let first_batch = queue.drain_due(&clock, 300);
        assert_eq!(first_batch.len(), 300);
        assert_eq!(queue.len(), 724);
        let remaining_due = queue.drain_due(&clock, usize::MAX);
        assert_eq!(remaining_due.len(), 724);
        assert!(queue.is_empty());

        let _ = queue.schedule(11, 1)?;
        let _ = queue.schedule(12, 2)?;
        assert_eq!(clock.advance_to(11), Ok(11));
        let first = queue.drain_due(&clock, 1);
        assert_eq!(first.len(), 1);
        assert_eq!(queue.len(), 1);
        assert_eq!(clock.advance_to(12), Ok(12));
        assert_eq!(queue.drain_due(&clock, 10).len(), 1);
        Ok(())
    }

    #[test]
    fn sequence_exhaustion_is_fail_closed_without_losing_queued_events() -> Result<(), SimError> {
        let mut queue = EventQueue::new();
        queue.next_sequence = Some(u64::MAX);
        let id = queue.schedule(5, "last")?;
        assert_eq!(id.sequence(), u64::MAX);
        assert!(matches!(
            queue.schedule(5, "overflow"),
            Err(SimError::SequenceExhausted("event queue"))
        ));
        assert_eq!(queue.len(), 1);
        assert_eq!(queue.pop_due(5).map(|(_, value)| value), Some("last"));
        Ok(())
    }
}
