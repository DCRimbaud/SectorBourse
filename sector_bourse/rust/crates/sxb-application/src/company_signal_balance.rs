//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/company_signal_balance.rs
//! Crate：sxb-application
//!
//! 职责：
//!   从有效公开信号原始字段和基本面单日收敛汇总当前公司多空方向权重与来源计数。
//!
//! 边界与不变量：
//!   只计入当前游戏日有效的唯一 sourceId；同一来源保留输入中的首次出现，过期信号忽略，权重饱和累加。
//!
//! 已知风险：
//!   信号原始压力与来源权重仍由上游公开信号合同校验，本模块不访问游戏、UI、存档或 JNI。
//!
//! 最近修改：2026-12-18
//! SXB-RUST-FILE-HEADER:END

use crate::source_pressure::effective_pressure_delta_bps as shared_source_pressure;
use std::collections::BTreeMap;

const RAW_UNITS_PER_PPM: i64 = 100;
const MAX_PRESSURE_BPS_RAW: i64 = 100_000_000;
const MAX_SOURCE_WEIGHT_PPM: i64 = 1_000_000;

/// 信号平衡输入校验失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanySignalBalanceErrorV1 {
    /// 输入字段不在公开信号合同允许的范围。
    InvalidInput(&'static str),
    /// 活跃来源计数超出协议整数范围。
    ArithmeticOverflow(&'static str),
}

impl CompanySignalBalanceErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput(_) => "SXB-SIGNAL-BALANCE-INVALID-INPUT",
            Self::ArithmeticOverflow(_) => "SXB-SIGNAL-BALANCE-OVERFLOW",
        }
    }
}

/// 一个公开市场信号的原始加权输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CompanySignalInputV1 {
    source_id: String,
    source_day: i64,
    expires_after_days: u32,
    pressure_delta_bps_raw: i64,
    source_weight_ppm: i64,
}

impl CompanySignalInputV1 {
    /// 创建经范围校验的公开信号输入。
    pub fn new(
        source_id: String,
        source_day: i64,
        expires_after_days: u32,
        pressure_delta_bps_raw: i64,
        source_weight_ppm: i64,
    ) -> Result<Self, CompanySignalBalanceErrorV1> {
        if source_id.is_empty() {
            return Err(CompanySignalBalanceErrorV1::InvalidInput("sourceId"));
        }
        if source_day < 0 {
            return Err(CompanySignalBalanceErrorV1::InvalidInput("sourceDay"));
        }
        if expires_after_days > 30 {
            return Err(CompanySignalBalanceErrorV1::InvalidInput(
                "expiresAfterDays",
            ));
        }
        if !(-MAX_PRESSURE_BPS_RAW..=MAX_PRESSURE_BPS_RAW).contains(&pressure_delta_bps_raw) {
            return Err(CompanySignalBalanceErrorV1::InvalidInput(
                "pressureDeltaBpsRaw",
            ));
        }
        if !(0..=MAX_SOURCE_WEIGHT_PPM).contains(&source_weight_ppm) {
            return Err(CompanySignalBalanceErrorV1::InvalidInput("sourceWeightPpm"));
        }
        Ok(Self {
            source_id,
            source_day,
            expires_after_days,
            pressure_delta_bps_raw,
            source_weight_ppm,
        })
    }

    fn active_on(&self, game_day: i64) -> bool {
        if game_day < self.source_day {
            return false;
        }
        game_day
            .checked_sub(self.source_day)
            .is_some_and(|elapsed| elapsed <= i64::from(self.expires_after_days))
    }
}

/// 当前公司公开信号与估值来源的多空权重只读投影。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CompanySignalBalanceV1 {
    bullish_weight_raw: i64,
    bearish_weight_raw: i64,
    bullish_signal_count: u32,
    bearish_signal_count: u32,
    neutral_signal_count: u32,
    valuation_available: bool,
    valuation_contribution_raw: i64,
}

impl CompanySignalBalanceV1 {
    /// 返回偏多总权重。
    #[must_use]
    pub const fn bullish_weight_raw(self) -> i64 {
        self.bullish_weight_raw
    }

    /// 返回偏空总权重绝对值。
    #[must_use]
    pub const fn bearish_weight_raw(self) -> i64 {
        self.bearish_weight_raw
    }

    /// 返回偏多信号数量。
    #[must_use]
    pub const fn bullish_signal_count(self) -> u32 {
        self.bullish_signal_count
    }

    /// 返回偏空信号数量。
    #[must_use]
    pub const fn bearish_signal_count(self) -> u32 {
        self.bearish_signal_count
    }

    /// 返回中性信号数量。
    #[must_use]
    pub const fn neutral_signal_count(self) -> u32 {
        self.neutral_signal_count
    }

    /// 返回活跃来源总数，包含中性信号。
    #[must_use]
    pub const fn active_signal_count(self) -> u32 {
        self.bullish_signal_count
            .saturating_add(self.bearish_signal_count)
            .saturating_add(self.neutral_signal_count)
    }

    /// 返回估值缺口是否可用。
    #[must_use]
    pub const fn valuation_available(self) -> bool {
        self.valuation_available
    }

    /// 返回估值向基本面参考价收敛的有符号来源权重。
    #[must_use]
    pub const fn valuation_contribution_raw(self) -> i64 {
        self.valuation_contribution_raw
    }
}

/// 汇总当前游戏日的唯一有效信号和可选基本面单日收敛权重。
pub fn company_signal_balance(
    game_day: i64,
    signals: &[CompanySignalInputV1],
    one_day_convergence_move_ppm: Option<i64>,
) -> Result<CompanySignalBalanceV1, CompanySignalBalanceErrorV1> {
    if game_day < 0 {
        return Err(CompanySignalBalanceErrorV1::InvalidInput("gameDay"));
    }
    let mut unique_active: BTreeMap<&str, &CompanySignalInputV1> = BTreeMap::new();
    for signal in signals {
        if signal.active_on(game_day) {
            unique_active
                .entry(signal.source_id.as_str())
                .or_insert(signal);
        }
    }

    let mut bullish_weight_raw = 0i64;
    let mut bearish_weight_raw = 0i64;
    let mut bullish_signal_count = 0u32;
    let mut bearish_signal_count = 0u32;
    let mut neutral_signal_count = 0u32;
    for signal in unique_active.values() {
        let pressure = effective_pressure_delta_bps_raw(
            signal.pressure_delta_bps_raw,
            signal.source_weight_ppm,
        )?;
        if pressure > 0 {
            bullish_weight_raw = saturating_add_non_negative(bullish_weight_raw, pressure);
            bullish_signal_count = increment_count(bullish_signal_count, "bullishSignalCount")?;
        } else if pressure < 0 {
            let absolute = saturating_negate(pressure);
            bearish_weight_raw = saturating_add_non_negative(bearish_weight_raw, absolute);
            bearish_signal_count = increment_count(bearish_signal_count, "bearishSignalCount")?;
        } else {
            neutral_signal_count = increment_count(neutral_signal_count, "neutralSignalCount")?;
        }
    }

    let valuation_available = one_day_convergence_move_ppm.is_some();
    let valuation_contribution_raw = one_day_convergence_move_ppm
        .map(|move_ppm| saturating_multiply(move_ppm, RAW_UNITS_PER_PPM))
        .unwrap_or(0);
    if valuation_contribution_raw > 0 {
        bullish_weight_raw =
            saturating_add_non_negative(bullish_weight_raw, valuation_contribution_raw);
    } else if valuation_contribution_raw < 0 {
        bearish_weight_raw = saturating_add_non_negative(
            bearish_weight_raw,
            saturating_negate(valuation_contribution_raw),
        );
    }
    Ok(CompanySignalBalanceV1 {
        bullish_weight_raw,
        bearish_weight_raw,
        bullish_signal_count,
        bearish_signal_count,
        neutral_signal_count,
        valuation_available,
        valuation_contribution_raw,
    })
}

fn effective_pressure_delta_bps_raw(
    pressure_delta_bps_raw: i64,
    source_weight_ppm: i64,
) -> Result<i64, CompanySignalBalanceErrorV1> {
    shared_source_pressure(pressure_delta_bps_raw, source_weight_ppm).ok_or(
        CompanySignalBalanceErrorV1::ArithmeticOverflow("effectivePressureDeltaBpsRaw"),
    )
}

fn increment_count(value: u32, field: &'static str) -> Result<u32, CompanySignalBalanceErrorV1> {
    value
        .checked_add(1)
        .ok_or(CompanySignalBalanceErrorV1::ArithmeticOverflow(field))
}

fn saturating_add_non_negative(left: i64, right: i64) -> i64 {
    if left < 0 || right < 0 {
        return i64::MAX;
    }
    i64::MAX.checked_sub(left).map_or(i64::MAX, |remaining| {
        if remaining < right {
            i64::MAX
        } else {
            left.saturating_add(right)
        }
    })
}

fn saturating_multiply(value: i64, multiplier: i64) -> i64 {
    if value == 0 || multiplier == 0 {
        return 0;
    }
    value
        .checked_mul(multiplier)
        .unwrap_or(if value > 0 { i64::MAX } else { i64::MIN })
}

fn saturating_negate(value: i64) -> i64 {
    value.checked_neg().unwrap_or(i64::MAX)
}

#[cfg(test)]
#[allow(clippy::arithmetic_side_effects, clippy::expect_used)]
mod tests {
    use super::{company_signal_balance, CompanySignalBalanceErrorV1, CompanySignalInputV1};

    fn signal(
        source_id: &str,
        source_day: i64,
        expires: u32,
        pressure: i64,
        weight_ppm: i64,
    ) -> CompanySignalInputV1 {
        CompanySignalInputV1::new(
            source_id.to_owned(),
            source_day,
            expires,
            pressure,
            weight_ppm,
        )
        .expect("signal")
    }

    #[test]
    fn aggregates_weighted_signals_and_one_day_valuation_pull() {
        let balance = company_signal_balance(
            40,
            &[
                signal("event.bullish", 40, 4, 25_000, 800_000),
                signal("event.bullish", 39, 4, -99_000, 1_000_000),
                signal("event.bearish", 40, 4, -50_000, 800_000),
                signal("event.neutral", 40, 4, 0, 1_000_000),
                signal("event.expired", 10, 5, -100_000, 1_000_000),
            ],
            Some(5_000),
        )
        .expect("balance");
        assert_eq!(balance.bullish_weight_raw(), 520_000);
        assert_eq!(balance.bearish_weight_raw(), 40_000);
        assert_eq!(balance.bullish_signal_count(), 1);
        assert_eq!(balance.bearish_signal_count(), 1);
        assert_eq!(balance.neutral_signal_count(), 1);
        assert_eq!(balance.active_signal_count(), 3);
        assert!(balance.valuation_available());
        assert_eq!(balance.valuation_contribution_raw(), 500_000);
    }

    #[test]
    fn equal_or_missing_evidence_stays_balanced_and_zero() {
        let balance = company_signal_balance(
            40,
            &[
                signal("event.positive", 40, 4, 25_000, 800_000),
                signal("event.negative", 40, 4, -25_000, 800_000),
            ],
            None,
        )
        .expect("balance");
        assert_eq!(balance.bullish_weight_raw(), 20_000);
        assert_eq!(balance.bearish_weight_raw(), 20_000);
        assert!(!balance.valuation_available());
        assert_eq!(balance.valuation_contribution_raw(), 0);
        let empty = company_signal_balance(40, &[], None).expect("empty");
        assert_eq!(empty.bullish_weight_raw(), 0);
        assert_eq!(empty.bearish_weight_raw(), 0);
        assert_eq!(empty.active_signal_count(), 0);
    }

    #[test]
    fn first_duplicate_source_wins_and_rounding_is_symmetric() {
        let balance = company_signal_balance(
            10,
            &[
                signal("event.same", 10, 1, 3, 500_000),
                signal("event.same", 10, 1, -99, 1_000_000),
                signal("event.negative", 10, 1, -3, 500_000),
            ],
            None,
        )
        .expect("balance");
        assert_eq!(balance.bullish_weight_raw(), 2);
        assert_eq!(balance.bearish_weight_raw(), 2);
        assert_eq!(balance.active_signal_count(), 2);
    }

    #[test]
    fn extreme_valuation_saturates_without_overflow() {
        let balance = company_signal_balance(10, &[], Some(i64::MAX)).expect("balance");
        assert_eq!(balance.valuation_contribution_raw(), i64::MAX);
        assert_eq!(balance.bullish_weight_raw(), i64::MAX);
    }

    #[test]
    fn invalid_day_and_signal_ranges_fail_closed() {
        assert_eq!(
            company_signal_balance(-1, &[], None),
            Err(CompanySignalBalanceErrorV1::InvalidInput("gameDay"))
        );
        assert_eq!(
            CompanySignalInputV1::new(String::new(), 0, 0, 0, 0),
            Err(CompanySignalBalanceErrorV1::InvalidInput("sourceId"))
        );
        assert_eq!(
            CompanySignalInputV1::new("source".to_owned(), 0, 31, 0, 0),
            Err(CompanySignalBalanceErrorV1::InvalidInput(
                "expiresAfterDays"
            ))
        );
    }
}
