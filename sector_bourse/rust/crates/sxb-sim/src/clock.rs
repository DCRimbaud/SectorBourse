//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/clock.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   提供只由调用方推进的逻辑时钟，供事件队列和仿真提交使用。
//!
//! 边界与不变量：
//!   不读取系统时间，不允许回退或静默溢出；所有推进都使用受检 `u64` 运算。
//!
//! 最近修改：2026-12-19 21:23:45 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::error::SimError;

/// 受控逻辑时钟，单位为调用方定义的离散 tick。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Ord, PartialOrd, Hash)]
pub struct ControlledClock {
    now: u64,
}

impl ControlledClock {
    /// 从显式初始 tick 创建逻辑时钟。
    #[must_use]
    pub const fn new(now: u64) -> Self {
        Self { now }
    }

    /// 返回当前逻辑 tick。
    #[must_use]
    pub const fn now(&self) -> u64 {
        self.now
    }

    /// 向前推进指定 tick，溢出时保持原值并返回错误。
    pub fn advance(&mut self, ticks: u64) -> Result<u64, SimError> {
        let next = self.now.checked_add(ticks).ok_or(SimError::ClockOverflow)?;
        self.now = next;
        Ok(next)
    }

    /// 推进到指定绝对 tick，禁止时间回退。
    pub fn advance_to(&mut self, target: u64) -> Result<u64, SimError> {
        if target < self.now {
            return Err(SimError::ClockRegression {
                current: self.now,
                target,
            });
        }
        self.now = target;
        Ok(self.now)
    }
}

#[cfg(test)]
mod tests {
    use super::ControlledClock;
    use crate::error::SimError;

    #[test]
    fn clock_is_monotonic_and_rejects_overflow_without_partial_update() {
        let mut clock = ControlledClock::new(10);
        assert_eq!(clock.advance(5), Ok(15));
        assert_eq!(clock.advance_to(20), Ok(20));
        assert_eq!(
            clock.advance_to(19),
            Err(SimError::ClockRegression {
                current: 20,
                target: 19
            })
        );
        let mut maximum = ControlledClock::new(u64::MAX);
        assert_eq!(maximum.advance(1), Err(SimError::ClockOverflow));
        assert_eq!(maximum.now(), u64::MAX);
    }
}
