//! 已提交市场状态的确定性单 tick 图表活动量投影。
//!
//! 该投影只生成只读图表样本的活动量字段，不参与可成交预算、撮合、风险或持久化业务状态；
//! 公式保持与既有 UI 合同相同的版本、舍入和稳定脉冲，供 Rust 价格历史 owner 统一执行。

use sxb_market::LiquiditySnapshot;
use sxb_math::mul_div_floor;

const PPM_DENOMINATOR: i64 = 1_000_000;
const NEUTRAL_ACTIVITY_MULTIPLIER_PPM: i64 = 750_000;
const MIN_ACTIVITY_MULTIPLIER_PPM: i64 = 250_000;
const MAX_ACTIVITY_MULTIPLIER_PPM: i64 = 2_500_000;
const MAX_PULSE_PPM: i64 = 350_000;
const PULSE_RANGE: i64 = MAX_PULSE_PPM * 2 + 1;

/// 投影一个已提交市场 lane 的当前 tick 图表活动量。
///
/// 返回值只用于图表展示，不是可成交数量。基础活动量为零或负值时返回零；tick 数非法、日/tick
/// 超出有符号 64 位或受检乘积溢出时返回 `None`，由调用方映射为稳定协议失败。
pub fn project_market_activity_tick_units_v1(
    snapshot: &LiquiditySnapshot,
    ticks_per_day: u32,
) -> Option<u64> {
    let base = snapshot.base_volume_at_open().units();
    if base <= 0 {
        return Some(0);
    }
    if ticks_per_day == 0
        || snapshot.day_id() > i64::MAX as u64
        || snapshot.tick() > i64::MAX as u64
    {
        return None;
    }
    let instrument_id = snapshot.instrument_id();
    let seed = utf16_string_hash(instrument_id) as i64;
    let tick_divisor = i64::from(ticks_per_day).checked_add(1)?;
    let per_tick_base = base.checked_div(tick_divisor)?.max(1);
    let pulse = deterministic_pulse_ppm(
        seed,
        instrument_id,
        snapshot.day_id() as i64,
        snapshot.tick() as i64,
    )?;
    let pulsed_multiplier = NEUTRAL_ACTIVITY_MULTIPLIER_PPM
        .checked_add(pulse)?
        .clamp(MIN_ACTIVITY_MULTIPLIER_PPM, MAX_ACTIVITY_MULTIPLIER_PPM);
    let mut activity = mul_div_floor(per_tick_base, pulsed_multiplier, PPM_DENOMINATOR).ok()?;
    if activity <= 0 {
        activity = 1;
    }
    Some(activity.min(base) as u64)
}

fn deterministic_pulse_ppm(seed: i64, instrument_id: &str, day_id: i64, tick: i64) -> Option<i64> {
    let mut mixed = seed;
    mixed ^= day_id.wrapping_mul(0x9E37_79B9_7F4A_7C15_u64 as i64);
    mixed ^= tick.wrapping_mul(0xC2B2_AE3D_27D4_EB4F_u64 as i64);
    mixed ^= (utf16_string_hash(instrument_id) as i64) << 32;
    mixed ^= ((mixed as u64) >> 33) as i64;
    mixed = mixed.wrapping_mul(0xFF51_AFD7_ED55_8CCD_u64 as i64);
    mixed ^= ((mixed as u64) >> 33) as i64;
    mixed = mixed.wrapping_mul(0xC4CE_B9FE_1A85_EC53_u64 as i64);
    mixed ^= ((mixed as u64) >> 33) as i64;
    mixed.rem_euclid(PULSE_RANGE).checked_sub(MAX_PULSE_PPM)
}

fn utf16_string_hash(value: &str) -> i32 {
    value.encode_utf16().fold(0_i32, |hash, unit| {
        hash.wrapping_mul(31).wrapping_add(i32::from(unit))
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn utf16_string_hash_matches_known_values() {
        assert_eq!(utf16_string_hash(""), 0);
        assert_eq!(utf16_string_hash("equity:alpha"), -1_291_289_495);
        assert_eq!(utf16_string_hash("equity:aaa"), -868_382_196);
    }

    #[test]
    fn activity_is_deterministic_and_tick_sensitive() {
        let base = 120_000_i64;
        let first = project_for(base, 12, "equity:alpha", 4, 0).expect("first activity");
        let repeated = project_for(base, 12, "equity:alpha", 4, 0).expect("repeated activity");
        let next = project_for(base, 12, "equity:alpha", 4, 1).expect("next activity");
        assert_eq!(first, repeated);
        assert_ne!(first, next);
        assert!(first > 0 && first <= base as u64);
    }

    #[test]
    fn non_positive_base_cannot_form_a_committed_snapshot() {
        let base = 0_i64;
        assert_eq!(None, project_for(base, 12, "equity:alpha", 4, 0));
        assert_eq!(None, project_for(100, 0, "equity:alpha", 4, 0));
    }

    fn project_for(
        base: i64,
        ticks_per_day: u32,
        instrument_id: &str,
        day_id: u64,
        tick: u64,
    ) -> Option<u64> {
        let activity_base = sxb_types::Quantity::from_units(base).ok()?;
        let snapshot = sxb_market::LiquiditySnapshot::new(
            1,
            1,
            instrument_id.to_owned(),
            tick,
            day_id,
            "0000000001".to_owned(),
            sxb_types::Price::from_raw(100_000).ok()?,
            sxb_types::Price::from_raw(99_000).ok()?,
            sxb_types::Price::from_raw(101_000).ok()?,
            sxb_types::RateBps::from_minor_units(10_000).ok()?,
            sxb_types::RateBps::from_minor_units(10_000).ok()?,
            sxb_types::Quantity::from_units(1).ok()?,
            activity_base,
            sxb_types::Quantity::from_units(100).ok()?,
            sxb_types::Quantity::from_units(base).ok()?,
            sxb_types::Quantity::from_units(0).ok()?,
            sxb_types::RateBps::from_minor_units(0).ok()?,
            sxb_types::RateBps::from_minor_units(10_000).ok()?,
            sxb_types::RateBps::from_minor_units(10_000).ok()?,
            sxb_types::RateBps::from_minor_units(0).ok()?,
            sxb_types::RateBps::from_minor_units(10_000).ok()?,
            1,
            "e".repeat(64),
            1,
            "9".repeat(64),
            "9".repeat(64),
            "open-input".to_owned(),
            "e".repeat(64),
            "liquidity-input".to_owned(),
            "f".repeat(64),
            1,
        )
        .ok()?;
        project_market_activity_tick_units_v1(&snapshot, ticks_per_day)
    }
}
