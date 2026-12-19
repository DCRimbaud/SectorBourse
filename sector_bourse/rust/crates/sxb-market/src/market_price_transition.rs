//! 市场 tick 价格与双边报价的确定性转移算法。
//!
//! 职责：从上一已提交 clean mark、tick 预算与价差生成下一 clean mark、bid 和 ask。
//! 边界：只做规范整数与确定性哈希运算，不读取运行时、订单、成交、持久化或游戏 API。
//! 最近修改：2026-12-19。

use sxb_types::{Price, MAX_PRICE_RAW};

const FNV_OFFSET_BASIS: u64 = 0xcbf2_9ce4_8422_2325;
const FNV_PRIME: u64 = 0x0000_0100_0000_01b3;
const SPLITMIX_ADDEND: u64 = 0x9e37_79b9_7f4a_7c15;
const SPREAD_DENOMINATOR: i64 = 20_000;
const BASIS_POINT_DENOMINATOR: i64 = 10_000;

/// 价格转移失败的稳定类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarketPriceTransitionErrorV1 {
    /// 当前 clean mark 不在规范正价格范围内。
    InvalidCleanMark,
    /// 受检整数运算无法表示结果。
    ArithmeticOverflow,
}

impl MarketPriceTransitionErrorV1 {
    /// 返回跨 ABI 稳定的诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidCleanMark => "SXB-PRICE-TRANSITION-PRICE",
            Self::ArithmeticOverflow => "SXB-PRICE-TRANSITION-OVERFLOW",
        }
    }
}

/// 单次市场 tick 价格转移的闭合输入。
#[derive(Clone, Copy, Debug)]
pub struct MarketPriceTransitionInputV1<'a> {
    /// 标的稳定标识，按 UTF-16 码元参与确定性信号。
    pub instrument_id: &'a str,
    /// 运行时业务代次标识，按 UTF-16 码元参与确定性信号。
    pub generation_id: &'a str,
    /// 当前市场日编号。
    pub day_id: i64,
    /// 目标 tick 编号。
    pub next_tick: i64,
    /// 上一已提交 clean mark 的原始价格单位。
    pub current_clean_mark_raw: i64,
    /// 目标 tick 的基础活动预算数量。
    pub tick_budget_units: i64,
    /// 快照记录的市场价差基点。
    pub spread_bps: i64,
    /// 快照记录的有效价差基点。
    pub effective_spread_bps: i64,
}

/// 下一市场 tick 的不可变 clean mark 与双边报价。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MarketPriceTransitionV1 {
    clean_mark: Price,
    bid: Price,
    ask: Price,
}

impl MarketPriceTransitionV1 {
    /// 返回下一已提交 clean mark。
    #[must_use]
    pub const fn clean_mark(self) -> Price {
        self.clean_mark
    }

    /// 返回下一已提交 bid。
    #[must_use]
    pub const fn bid(self) -> Price {
        self.bid
    }

    /// 返回下一已提交 ask，始终不小于 bid。
    #[must_use]
    pub const fn ask(self) -> Price {
        self.ask
    }
}

/// 生成下一 tick 的确定性价格路径和双边报价。
pub fn transition_market_price_v1(
    input: MarketPriceTransitionInputV1<'_>,
) -> Result<MarketPriceTransitionV1, MarketPriceTransitionErrorV1> {
    let current = Price::from_raw(input.current_clean_mark_raw)
        .map_err(|_| MarketPriceTransitionErrorV1::InvalidCleanMark)?;
    let signal = stable_signal(
        input.instrument_id,
        input.generation_id,
        input.day_id,
        input.next_tick,
    );
    let signal_bits = signal >> 32;
    let movement_from_budget = (input.tick_budget_units / 1_000).clamp(0, 4);
    let signal_modulus = i64::try_from(signal_bits & 0x7fff_ffff)
        .map_err(|_| MarketPriceTransitionErrorV1::ArithmeticOverflow)?
        % 7;
    let movement_bps = 1_i64
        .checked_add(signal_modulus)
        .and_then(|value| value.checked_add(movement_from_budget))
        .ok_or(MarketPriceTransitionErrorV1::ArithmeticOverflow)?
        .min(12);
    let delta = scaled_by_basis_points(current.raw(), movement_bps)?.max(1);
    let upward = if current.raw() == 1 {
        true
    } else if current.raw() == MAX_PRICE_RAW {
        false
    } else {
        signal & 1 == 0
    };
    let mut next_raw = if upward {
        current.raw().saturating_add(delta).min(MAX_PRICE_RAW)
    } else {
        current.raw().saturating_sub(delta).max(1)
    };
    if next_raw == current.raw() && current.raw() < MAX_PRICE_RAW {
        next_raw = next_raw
            .checked_add(1)
            .ok_or(MarketPriceTransitionErrorV1::ArithmeticOverflow)?;
    }
    let clean_mark =
        Price::from_raw(next_raw).map_err(|_| MarketPriceTransitionErrorV1::InvalidCleanMark)?;
    let half_spread = half_spread_raw(
        clean_mark.raw(),
        input.spread_bps.max(input.effective_spread_bps),
    )?;
    let bid_raw = clean_mark.raw().saturating_sub(half_spread).max(1);
    let ask_raw = clean_mark
        .raw()
        .saturating_add(half_spread)
        .max(bid_raw)
        .min(MAX_PRICE_RAW);
    let bid =
        Price::from_raw(bid_raw).map_err(|_| MarketPriceTransitionErrorV1::ArithmeticOverflow)?;
    let ask =
        Price::from_raw(ask_raw).map_err(|_| MarketPriceTransitionErrorV1::ArithmeticOverflow)?;
    Ok(MarketPriceTransitionV1 {
        clean_mark,
        bid,
        ask,
    })
}

fn half_spread_raw(mark_raw: i64, spread_bps: i64) -> Result<i64, MarketPriceTransitionErrorV1> {
    let bounded_spread_bps = spread_bps.clamp(0, SPREAD_DENOMINATOR);
    rounded_half_spread_raw(mark_raw, bounded_spread_bps)
}

pub(crate) fn rounded_half_spread_raw(
    mark_raw: i64,
    spread_bps: i64,
) -> Result<i64, MarketPriceTransitionErrorV1> {
    let effective_spread = spread_bps.max(0);
    let numerator = i128::from(mark_raw)
        .checked_mul(i128::from(effective_spread))
        .ok_or(MarketPriceTransitionErrorV1::ArithmeticOverflow)?;
    let rounded = numerator
        .checked_add(i128::from(SPREAD_DENOMINATOR - 1))
        .ok_or(MarketPriceTransitionErrorV1::ArithmeticOverflow)?
        .checked_div(i128::from(SPREAD_DENOMINATOR))
        .ok_or(MarketPriceTransitionErrorV1::ArithmeticOverflow)?;
    i64::try_from(rounded.max(1)).map_err(|_| MarketPriceTransitionErrorV1::ArithmeticOverflow)
}

fn scaled_by_basis_points(
    raw: i64,
    basis_points: i64,
) -> Result<i64, MarketPriceTransitionErrorV1> {
    let whole = checked_mul(raw / BASIS_POINT_DENOMINATOR, basis_points)?;
    let remainder = raw % BASIS_POINT_DENOMINATOR;
    let partial_numerator = checked_add(
        checked_mul(remainder, basis_points)?,
        BASIS_POINT_DENOMINATOR - 1,
    )?;
    checked_add(whole, partial_numerator / BASIS_POINT_DENOMINATOR)
}

fn checked_mul(left: i64, right: i64) -> Result<i64, MarketPriceTransitionErrorV1> {
    left.checked_mul(right)
        .ok_or(MarketPriceTransitionErrorV1::ArithmeticOverflow)
}

fn checked_add(left: i64, right: i64) -> Result<i64, MarketPriceTransitionErrorV1> {
    left.checked_add(right)
        .ok_or(MarketPriceTransitionErrorV1::ArithmeticOverflow)
}

fn stable_signal(instrument_id: &str, generation_id: &str, day_id: i64, tick: i64) -> u64 {
    let mut hash = mix_stable_signal(FNV_OFFSET_BASIS, instrument_id);
    hash = mix_stable_signal(hash, generation_id);
    hash = mix_stable_signal(hash, &day_id.to_string());
    hash = mix_stable_signal(hash, &tick.to_string());
    hash ^= (day_id as u64).wrapping_add(SPLITMIX_ADDEND);
    hash = hash.wrapping_mul(FNV_PRIME);
    hash ^= (tick as u64).wrapping_add(SPLITMIX_ADDEND);
    mix64(hash)
}

fn mix_stable_signal(seed: u64, value: &str) -> u64 {
    let mut hash = seed;
    for unit in value.encode_utf16() {
        hash ^= u64::from(unit & 0xff);
        hash = hash.wrapping_mul(FNV_PRIME);
        hash ^= u64::from((unit >> 8) & 0xff);
        hash = hash.wrapping_mul(FNV_PRIME);
    }
    hash
}

fn mix64(value: u64) -> u64 {
    let mut mixed = value;
    mixed = (mixed ^ (mixed >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
    mixed = (mixed ^ (mixed >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
    mixed ^ (mixed >> 31)
}

#[cfg(test)]
#[allow(clippy::expect_used)]
mod tests {
    use super::{
        half_spread_raw, scaled_by_basis_points, stable_signal, transition_market_price_v1,
        MarketPriceTransitionInputV1,
    };
    use sxb_types::{Price, MAX_PRICE_RAW};

    fn input(
        current_raw: i64,
        tick_budget_units: i64,
        spread_bps: i64,
    ) -> MarketPriceTransitionInputV1<'static> {
        MarketPriceTransitionInputV1 {
            instrument_id: "equity:aaa",
            generation_id: "0000000001",
            day_id: 101,
            next_tick: 3,
            current_clean_mark_raw: current_raw,
            tick_budget_units,
            spread_bps,
            effective_spread_bps: spread_bps,
        }
    }

    #[test]
    fn deterministic_signal_and_rounding_match_frozen_bits() {
        assert_eq!(
            stable_signal("equity:aaa", "0000000001", 101, 3),
            0x48d8_90ae_6cb3_ee7f
        );
        assert_eq!(scaled_by_basis_points(100_000, 8).expect("scaled"), 80);
        assert_eq!(half_spread_raw(100_000, 100).expect("spread"), 500);
        assert_eq!(half_spread_raw(1, 20_000).expect("minimum spread"), 1);
    }

    #[test]
    fn transitions_normal_boundary_and_clamped_inputs_without_fallback() {
        let normal = transition_market_price_v1(input(100_000, 800, 100)).expect("normal");
        assert_eq!(normal.clean_mark().raw(), 99_980);
        assert_eq!(normal.bid().raw(), 99_480);
        assert_eq!(normal.ask().raw(), 100_480);

        let minimum = transition_market_price_v1(input(1, 0, -50)).expect("minimum");
        assert_eq!(minimum.clean_mark().raw(), 2);
        assert_eq!(minimum.bid().raw(), 1);
        assert_eq!(minimum.ask().raw(), 3);

        let maximum =
            transition_market_price_v1(input(MAX_PRICE_RAW, 80_000, 20_000)).expect("maximum");
        assert_eq!(maximum.clean_mark().raw(), 999_400_000_000);
        assert_eq!(maximum.bid().raw(), 1);
        assert_eq!(maximum.ask().raw(), MAX_PRICE_RAW);
        assert!(maximum.bid() <= maximum.clean_mark());
        assert!(maximum.clean_mark() <= maximum.ask());
    }

    #[test]
    fn invalid_current_price_fails_closed() {
        assert_eq!(
            transition_market_price_v1(input(0, 0, 0)).map_err(|error| error.diagnostic_code()),
            Err("SXB-PRICE-TRANSITION-PRICE")
        );
        assert_eq!(Price::from_raw(1).expect("minimum valid price").raw(), 1);
    }
}
