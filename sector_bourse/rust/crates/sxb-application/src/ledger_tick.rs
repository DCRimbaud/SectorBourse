//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/ledger_tick.rs
//! Crate：sxb-application
//!
//! 职责：
//!   将市场日与日内 tick 映射为账本使用的严格单调全局 tick。
//!
//! 边界与不变量：
//!   只执行带范围校验的纯整数映射；不读取时钟、市场、订单、持久化、游戏或 JNI。
//!
//! 已知风险：
//!   调用方必须继续以同一 `ticksPerDay` 和游戏日推进输入，否则单调性无法由单个映射值恢复。
//!
//! 最近修改：2026-12-18
//! SXB-RUST-FILE-HEADER:END

use std::fmt::{Display, Formatter};

/// 市场时钟到账本 tick 映射的稳定失败原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum LedgerTickError {
    /// 游戏日不能为负数。
    NegativeDay,
    /// 日内 tick 不能为负数。
    NegativeIntradayTick,
    /// 每日 tick 数必须为正数。
    NonPositiveTicksPerDay,
    /// 日内 tick 必须小于每日 tick 数。
    IntradayTickOutOfRange,
    /// 计算结果超出有符号 64 位范围。
    Overflow,
}

impl Display for LedgerTickError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(match self {
            Self::NegativeDay => "dayId must be non-negative",
            Self::NegativeIntradayTick => "intradayTick must be non-negative",
            Self::NonPositiveTicksPerDay => "ticksPerDay must be positive",
            Self::IntradayTickOutOfRange => "intradayTick is outside the market day",
            Self::Overflow => "global ledger tick overflowed i64",
        })
    }
}

impl std::error::Error for LedgerTickError {}

/// 返回 `dayId * ticksPerDay + intradayTick`，所有非法输入和溢出均拒绝。
pub fn market_ledger_tick(
    day_id: i64,
    intraday_tick: i64,
    ticks_per_day: i32,
) -> Result<i64, LedgerTickError> {
    if day_id < 0 {
        return Err(LedgerTickError::NegativeDay);
    }
    if intraday_tick < 0 {
        return Err(LedgerTickError::NegativeIntradayTick);
    }
    if ticks_per_day <= 0 {
        return Err(LedgerTickError::NonPositiveTicksPerDay);
    }
    let ticks_per_day = i64::from(ticks_per_day);
    if intraday_tick >= ticks_per_day {
        return Err(LedgerTickError::IntradayTickOutOfRange);
    }
    day_id
        .checked_mul(ticks_per_day)
        .and_then(|base| base.checked_add(intraday_tick))
        .ok_or(LedgerTickError::Overflow)
}

#[cfg(test)]
#[allow(clippy::expect_used)]
mod tests {
    use super::{market_ledger_tick, LedgerTickError};

    #[test]
    fn cross_day_ticks_remain_monotonic_when_local_tick_resets() {
        let day_one = market_ledger_tick(1, 11, 12).expect("day one mapping");
        let day_two = market_ledger_tick(2, 0, 12).expect("day two mapping");

        assert_eq!(day_one, 23);
        assert_eq!(day_two, 24);
        assert!(day_two > day_one);
    }

    #[test]
    fn one_tick_per_day_maps_directly_to_global_day_sequence() {
        assert_eq!(market_ledger_tick(17, 0, 1), Ok(17));
    }

    #[test]
    fn invalid_market_clock_fails_closed() {
        assert_eq!(
            market_ledger_tick(-1, 0, 1),
            Err(LedgerTickError::NegativeDay)
        );
        assert_eq!(
            market_ledger_tick(1, -1, 1),
            Err(LedgerTickError::NegativeIntradayTick)
        );
        assert_eq!(
            market_ledger_tick(1, 0, 0),
            Err(LedgerTickError::NonPositiveTicksPerDay)
        );
        assert_eq!(
            market_ledger_tick(1, 1, 1),
            Err(LedgerTickError::IntradayTickOutOfRange)
        );
        assert_eq!(
            market_ledger_tick(i64::MAX, 0, 2),
            Err(LedgerTickError::Overflow)
        );
    }
}
