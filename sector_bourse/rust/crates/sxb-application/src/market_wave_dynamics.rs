//! 市场日线波形的确定性动力学模型（market-wave-v2）。
//!
//! 职责：从已提交的日线收盘序列推导下一交易日的动量、波动状态和价格偏移，
//! 并为日线蜡烛生成模型隐含的日内高/低点；公开包装器供离线仿真复用同一结果。
//! 边界：只做规范整数定点运算与确定性哈希，不读取游戏、UI、订单或持久化；
//! 高/低点是已提交的日线模型证据，不代表可成交的分钟行情。

use sxb_types::MAX_PRICE_RAW;

/// 日线波形模型版本标识，写入文档与测试证据时使用。
pub const MARKET_WAVE_MODEL_VERSION: &str = "market-wave-v2";

const FNV_OFFSET_BASIS: u64 = 0xcbf2_9ce4_8422_2325;
const FNV_PRIME: u64 = 0x0000_0100_0000_01b3;
const PPM_DENOMINATOR: i64 = 1_000_000;
const BPS_DENOMINATOR: i64 = 10_000;
pub(crate) const MAX_HISTORY_CLOSES: usize = 11;
const MIN_DAILY_VOLATILITY_BPS: i64 = 55;
const MAX_DAILY_VOLATILITY_BPS: i64 = 900;
const MAX_WAVE_MOVE_BPS: i64 = 950;
const MAX_SESSION_RANGE_BPS: i64 = 1_600;
const MOMENTUM_WEIGHT_PPM: i64 = 420_000;
const MEDIUM_MOMENTUM_WEIGHT_PPM: i64 = 160_000;
const REVERSAL_THRESHOLD_BPS: i64 = 400;
const REVERSAL_WEIGHT_PPM: i64 = 420_000;
const VOLATILITY_SHOCK_WEIGHT_PPM: i64 = 850_000;
const MARKET_FACTOR_WEIGHT_PPM: i64 = 100_000;
const SLOW_REGIME_DRIFT_BPS: i64 = 18;
const FAST_REGIME_DRIFT_BPS: i64 = 10;
const MOOD_DRIFT_BPS: i64 = 20;
const BASELINE_RISK_PREMIUM_BPS: i64 = 0;
// 长期分量以半年和一年半为轮动尺度，给慢估值引力之外的多年牛熊周期提供记忆；
// 它们必须在已弱化基本面日收敛后才能保留下来，否则会被旧 3.5%/7.5% 日收敛迅速抹平。
const LONG_REGIME_BAND_DAYS: i64 = 180;
const LONG_REGIME_DRIFT_BPS: i64 = 7;
const MACRO_REGIME_BAND_DAYS: i64 = 540;
const MACRO_REGIME_DRIFT_BPS: i64 = 4;
const NEGATIVE_REGIME_COMPRESSION_PPM: i64 = 540_000;
const UPSIDE_EXTREME_THRESHOLD_PPM: i64 = 620_000;
const DOWNSIDE_EXTREME_THRESHOLD_PPM: i64 = 740_000;
const UPSIDE_EXTREME_SPAN_PPM: i64 = 380_000;
const DOWNSIDE_EXTREME_SPAN_PPM: i64 = 260_000;
const UPSIDE_EXTREME_DRIFT_BPS: i64 = 120;
const DOWNSIDE_EXTREME_DRIFT_BPS: i64 = 65;
const JUMP_THRESHOLD_PPM: i64 = 14_000;

/// 单个标的下一交易日的模型价格偏移。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) struct MarketWaveMoveV1 {
    /// 合成功量、均值回归、波动冲击与跳跃后的日收益偏移（基点）。
    pub(crate) move_bps: i64,
    /// 最近数日加权动量（基点）。
    pub(crate) momentum_bps: i64,
    /// 最近数日平均绝对收益所代表的波动率（基点）。
    pub(crate) volatility_bps: i64,
}

/// 从日线收盘序列推导下一交易日的价格偏移。
///
/// `daily_closes` 必须按游戏日从旧到新排列，至少保留最近 11 个日收盘价。
/// 没有任何历史收益时返回全零，保证首日与无历史样本的确定性路径不受影响。
pub(crate) fn derive_market_wave_move_v1(
    instrument_id: &str,
    generation_id: &str,
    day_id: i64,
    daily_closes: &[i64],
) -> MarketWaveMoveV1 {
    let returns = daily_returns_bps(daily_closes);
    if returns.is_empty() {
        return MarketWaveMoveV1 {
            move_bps: 0,
            momentum_bps: 0,
            volatility_bps: 0,
        };
    }
    let volatility_bps = daily_volatility_bps(&returns);
    let momentum_bps = weighted_momentum_bps(&returns);
    let medium_momentum_bps = mean_return_bps(&returns);
    let runup_bps = sum_recent_returns_bps(&returns);

    let raw_slow_regime_ppm = value_noise_ppm(instrument_id, generation_id, 19, day_id);
    let slow_regime_ppm = if raw_slow_regime_ppm < 0 {
        mul_div(
            raw_slow_regime_ppm,
            NEGATIVE_REGIME_COMPRESSION_PPM,
            PPM_DENOMINATOR,
        )
    } else {
        raw_slow_regime_ppm
    };
    let fast_regime_ppm = value_noise_ppm(instrument_id, generation_id, 4, day_id);
    let fast_direction_ppm = value_noise_ppm(
        &format!("{instrument_id}-direction"),
        generation_id,
        5,
        day_id,
    );
    let trend_scale_ppm =
        900_000_i64.saturating_add(mul_div(slow_regime_ppm, 350_000, PPM_DENOMINATOR));
    let trend_bps = mul_div(
        mul_div(momentum_bps, MOMENTUM_WEIGHT_PPM, PPM_DENOMINATOR),
        trend_scale_ppm,
        PPM_DENOMINATOR,
    )
    .saturating_add(mul_div(
        medium_momentum_bps,
        MEDIUM_MOMENTUM_WEIGHT_PPM,
        PPM_DENOMINATOR,
    ));
    let regime_drift_bps = mul_div(slow_regime_ppm, SLOW_REGIME_DRIFT_BPS, PPM_DENOMINATOR)
        .saturating_add(mul_div(
            fast_direction_ppm,
            FAST_REGIME_DRIFT_BPS,
            PPM_DENOMINATOR,
        ));
    let extreme_strength_ppm = if raw_slow_regime_ppm > UPSIDE_EXTREME_THRESHOLD_PPM {
        raw_slow_regime_ppm
            .saturating_sub(UPSIDE_EXTREME_THRESHOLD_PPM)
            .saturating_mul(PPM_DENOMINATOR)
            .checked_div(UPSIDE_EXTREME_SPAN_PPM)
            .unwrap_or(0)
    } else if raw_slow_regime_ppm < -DOWNSIDE_EXTREME_THRESHOLD_PPM {
        raw_slow_regime_ppm
            .saturating_neg()
            .saturating_sub(DOWNSIDE_EXTREME_THRESHOLD_PPM)
            .saturating_mul(PPM_DENOMINATOR)
            .checked_div(DOWNSIDE_EXTREME_SPAN_PPM)
            .unwrap_or(0)
    } else {
        0
    };
    let extreme_drift_bps = if raw_slow_regime_ppm > UPSIDE_EXTREME_THRESHOLD_PPM {
        mul_div(
            extreme_strength_ppm,
            UPSIDE_EXTREME_DRIFT_BPS,
            PPM_DENOMINATOR,
        )
    } else if raw_slow_regime_ppm < -DOWNSIDE_EXTREME_THRESHOLD_PPM {
        mul_div(
            extreme_strength_ppm,
            DOWNSIDE_EXTREME_DRIFT_BPS,
            PPM_DENOMINATOR,
        )
        .saturating_neg()
    } else {
        0
    };

    let excess_runup = if runup_bps > REVERSAL_THRESHOLD_BPS {
        runup_bps.saturating_sub(REVERSAL_THRESHOLD_BPS)
    } else if runup_bps < -REVERSAL_THRESHOLD_BPS {
        runup_bps.saturating_add(REVERSAL_THRESHOLD_BPS)
    } else {
        0
    };
    let reversal_bps = mul_div(
        excess_runup.saturating_neg(),
        REVERSAL_WEIGHT_PPM,
        PPM_DENOMINATOR,
    );

    let shock_scale_ppm = 850_000_i64
        .saturating_add(mul_div(fast_regime_ppm, 300_000, PPM_DENOMINATOR))
        .saturating_add(mul_div(extreme_strength_ppm, 500_000, PPM_DENOMINATOR));
    let shock_scale_bps = mul_div(
        MIN_DAILY_VOLATILITY_BPS.saturating_add(mul_div(
            volatility_bps,
            VOLATILITY_SHOCK_WEIGHT_PPM,
            PPM_DENOMINATOR,
        )),
        shock_scale_ppm,
        PPM_DENOMINATOR,
    );
    let shock_z_ppm = normal_ppm(stable_text(
        MARKET_WAVE_MODEL_VERSION,
        &[
            "wave-shock",
            instrument_id,
            generation_id,
            &day_id.to_string(),
        ],
    ));
    let shock_bps = mul_div(shock_z_ppm, shock_scale_bps, PPM_DENOMINATOR);

    let market_z_ppm = normal_ppm(stable_text(
        MARKET_WAVE_MODEL_VERSION,
        &["market-shock", generation_id, &day_id.to_string()],
    ));
    let market_scale_bps = 30_i64
        .saturating_add(mul_div(
            volatility_bps,
            MARKET_FACTOR_WEIGHT_PPM,
            PPM_DENOMINATOR,
        ))
        .max(0);
    let market_bps = mul_div(market_z_ppm, market_scale_bps, PPM_DENOMINATOR);
    let mood_ppm = value_noise_ppm("MARKET-MOOD", generation_id, 23, day_id);
    let mood_bps = mul_div(mood_ppm, MOOD_DRIFT_BPS, PPM_DENOMINATOR);
    // 个股长期风格与全市场长期周期使用半年/一年半平滑噪声：它们不预测具体日涨跌，
    // 只让价格在数个季度内形成可延续的强势或弱势阶段，并在反转时逐步过渡。
    let long_regime_ppm = value_noise_ppm(
        &format!("{instrument_id}-long"),
        generation_id,
        LONG_REGIME_BAND_DAYS,
        day_id,
    );
    let macro_regime_ppm = value_noise_ppm(
        "MARKET-LONG-REGIME",
        generation_id,
        MACRO_REGIME_BAND_DAYS,
        day_id,
    );
    let long_drift_bps = mul_div(long_regime_ppm, LONG_REGIME_DRIFT_BPS, PPM_DENOMINATOR)
        .saturating_add(mul_div(
            macro_regime_ppm,
            MACRO_REGIME_DRIFT_BPS,
            PPM_DENOMINATOR,
        ));

    let jump_seed = stable_text(
        MARKET_WAVE_MODEL_VERSION,
        &[
            "wave-jump",
            instrument_id,
            generation_id,
            &day_id.to_string(),
        ],
    );
    let jump_sample = uniform_ppm(jump_seed);
    let jump_bps = if jump_sample < JUMP_THRESHOLD_PPM {
        let magnitude = 140_i64.saturating_add(jump_sample % 360);
        if (jump_seed >> 63) == 0 {
            magnitude
        } else {
            mul_div(magnitude, 520_000, PPM_DENOMINATOR).saturating_neg()
        }
    } else {
        0
    };

    let move_bps = trend_bps
        .saturating_add(regime_drift_bps)
        .saturating_add(extreme_drift_bps)
        .saturating_add(reversal_bps)
        .saturating_add(shock_bps)
        .saturating_add(market_bps)
        .saturating_add(mood_bps)
        .saturating_add(long_drift_bps)
        .saturating_add(BASELINE_RISK_PREMIUM_BPS)
        .saturating_add(jump_bps)
        .clamp(-MAX_WAVE_MOVE_BPS, MAX_WAVE_MOVE_BPS);
    MarketWaveMoveV1 {
        move_bps,
        momentum_bps,
        volatility_bps,
    }
}

/// 返回公开、稳定的日线波形偏移（基点），供仿真和图表复用生产模型。
///
/// 生产日开路径仍使用完整结构读取动量与波动诊断；外部仿真只需要实际作用于价格的
/// 合成偏移。本包装器不改变算法，避免 MATLAB 或测试复制一份可能漂移的波形公式。
#[must_use]
pub fn market_wave_move_bps_v1(
    instrument_id: &str,
    generation_id: &str,
    day_id: i64,
    daily_closes: &[i64],
) -> i64 {
    derive_market_wave_move_v1(instrument_id, generation_id, day_id, daily_closes).move_bps
}

/// 返回一根生产模型日线蜡烛的 `(high, low)`，供仿真与图表复用隐式影线规则。
///
/// 该函数只读取调用方提供的开盘、收盘和历史收盘；不读取未来价格。输出满足影线
/// 包住实体且位于规范价格内，MATLAB 不再自行编造高低点。
#[must_use]
pub fn market_session_range_v1(
    instrument_id: &str,
    generation_id: &str,
    day_id: u64,
    open_raw: i64,
    close_raw: i64,
    daily_closes: &[i64],
) -> (i64, i64) {
    derive_session_range_v1(
        instrument_id,
        generation_id,
        day_id,
        open_raw,
        close_raw,
        daily_closes,
    )
}

/// 推导一根日线蜡烛的模型高/低点。
///
/// 输入的开盘与收盘 raw 必须为正；输出始终满足
/// `low <= min(open, close) <= max(open, close) <= high`，且位于规范价格范围内。
/// 上/下影线由已提交日收益波动与确定性哈希共同决定，不读取未来数据。
pub(crate) fn derive_session_range_v1(
    instrument_id: &str,
    generation_id: &str,
    day_id: u64,
    open_raw: i64,
    close_raw: i64,
    daily_closes: &[i64],
) -> (i64, i64) {
    let open = open_raw.clamp(1, MAX_PRICE_RAW);
    let close = close_raw.clamp(1, MAX_PRICE_RAW);
    let body_high = open.max(close);
    let body_low = open.min(close);
    let body_bps = i128_to_i64(
        i128::from(body_high)
            .saturating_sub(i128::from(body_low))
            .saturating_mul(i128::from(BPS_DENOMINATOR))
            .checked_div(i128::from(open))
            .unwrap_or(0),
    );
    let volatility_bps = daily_volatility_bps(&daily_returns_bps(daily_closes));
    let seed = stable_text(
        MARKET_WAVE_MODEL_VERSION,
        &[
            "session-range",
            instrument_id,
            generation_id,
            &day_id.to_string(),
            &open.to_string(),
            &close.to_string(),
        ],
    );
    let width_sample = uniform_ppm(seed);
    let upper_share = 250_000_i64.saturating_add(mul_div(width_sample, 500_000, PPM_DENOMINATOR));
    let range_sample = uniform_ppm(rotate_left(seed, 13));
    let wick_sample = uniform_ppm(rotate_left(seed, 29));
    let range_bps = body_bps
        .saturating_add(25)
        .max(
            mul_div(
                volatility_bps,
                850_000_i64.saturating_add(mul_div(range_sample, 1_400_000, PPM_DENOMINATOR)),
                PPM_DENOMINATOR,
            )
            .saturating_add(35),
        )
        .clamp(1, MAX_SESSION_RANGE_BPS);
    let wick_total_bps = range_bps.saturating_sub(body_bps).max(1);
    let mut upper_bps = mul_div(wick_total_bps, upper_share, PPM_DENOMINATOR);
    let mut lower_bps = wick_total_bps.saturating_sub(upper_bps);
    if wick_sample < 90_000 {
        let extra_bps = mul_div(
            volatility_bps,
            500_000_i64.saturating_add(wick_sample),
            PPM_DENOMINATOR,
        )
        .clamp(10, 400);
        if (rotate_left(seed, 41) & 1) == 0 {
            upper_bps = upper_bps.saturating_add(extra_bps);
        } else {
            lower_bps = lower_bps.saturating_add(extra_bps);
        }
    }
    let mut upper_delta = i128_to_i64(
        i128::from(body_high)
            .saturating_mul(i128::from(upper_bps))
            .checked_div(i128::from(BPS_DENOMINATOR))
            .unwrap_or(0),
    );
    if upper_delta == 0 && body_high < MAX_PRICE_RAW {
        upper_delta = 1;
    }
    let mut lower_delta = i128_to_i64(
        i128::from(body_low)
            .saturating_mul(i128::from(lower_bps))
            .checked_div(i128::from(BPS_DENOMINATOR))
            .unwrap_or(0),
    );
    if lower_delta == 0 && body_low > 1 {
        lower_delta = 1;
    }
    let high = body_high
        .saturating_add(upper_delta)
        .clamp(body_high, MAX_PRICE_RAW);
    let low = body_low.saturating_sub(lower_delta).clamp(1, body_low);
    (high, low)
}

fn daily_returns_bps(daily_closes: &[i64]) -> Vec<i64> {
    if daily_closes.len() < 2 {
        return Vec::new();
    }
    let from = daily_closes.len().saturating_sub(MAX_HISTORY_CLOSES);
    let recent = &daily_closes[from..];
    recent
        .windows(2)
        .filter_map(|pair| {
            let previous = *pair.first()?;
            let current = *pair.last()?;
            if previous <= 0 || current <= 0 {
                return None;
            }
            let difference = i128::from(current).saturating_sub(i128::from(previous));
            let bps = difference
                .saturating_mul(i128::from(BPS_DENOMINATOR))
                .checked_div(i128::from(previous))
                .unwrap_or(0);
            Some(i128_to_i64(bps))
        })
        .collect()
}

fn daily_volatility_bps(returns: &[i64]) -> i64 {
    if returns.is_empty() {
        return MIN_DAILY_VOLATILITY_BPS;
    }
    let total: i128 = returns
        .iter()
        .map(|value| i128::from(value.saturating_abs()))
        .sum();
    let mean = i128_to_i64(
        total
            .checked_div(i128::from(returns.len() as i64))
            .unwrap_or(0),
    );
    mean.clamp(MIN_DAILY_VOLATILITY_BPS, MAX_DAILY_VOLATILITY_BPS)
}

fn weighted_momentum_bps(returns: &[i64]) -> i64 {
    const WEIGHTS: [i64; 5] = [30, 25, 20, 15, 10];
    let recent = &returns[returns.len().saturating_sub(WEIGHTS.len())..];
    let mut weighted: i128 = 0;
    let mut total_weight: i128 = 0;
    for (offset, value) in recent.iter().rev().enumerate() {
        let weight = i128::from(WEIGHTS[offset]);
        weighted = weighted.saturating_add(i128::from(*value).saturating_mul(weight));
        total_weight = total_weight.saturating_add(weight);
    }
    if total_weight == 0 {
        return 0;
    }
    i128_to_i64(weighted.checked_div(total_weight).unwrap_or(0))
}

fn mean_return_bps(returns: &[i64]) -> i64 {
    if returns.is_empty() {
        return 0;
    }
    let total: i128 = returns.iter().map(|value| i128::from(*value)).sum();
    i128_to_i64(
        total
            .checked_div(i128::from(returns.len() as i64))
            .unwrap_or(0),
    )
}

fn sum_recent_returns_bps(returns: &[i64]) -> i64 {
    let total: i128 = returns.iter().map(|value| i128::from(*value)).sum();
    i128_to_i64(total)
}

fn value_noise_ppm(domain: &str, generation_id: &str, band_days: i64, day_id: i64) -> i64 {
    let band = band_days.max(1);
    let block = day_id.div_euclid(band);
    let offset = day_id.rem_euclid(band);
    let left = signed_uniform_ppm(stable_text(domain, &[generation_id, &block.to_string()]));
    let right = signed_uniform_ppm(stable_text(
        domain,
        &[generation_id, &block.saturating_add(1).to_string()],
    ));
    let fraction_ppm = offset
        .saturating_mul(PPM_DENOMINATOR)
        .checked_div(band)
        .unwrap_or(0);
    let smooth_ppm = smoothstep_ppm(fraction_ppm);
    left.saturating_add(mul_div(
        right.saturating_sub(left),
        smooth_ppm,
        PPM_DENOMINATOR,
    ))
}

fn smoothstep_ppm(value_ppm: i64) -> i64 {
    let x = value_ppm.clamp(0, PPM_DENOMINATOR);
    let x2 = mul_div(x, x, PPM_DENOMINATOR);
    mul_div(
        x2,
        3_000_000_i64.saturating_sub(mul_div(2_000_000, x, PPM_DENOMINATOR)),
        PPM_DENOMINATOR,
    )
}

fn normal_ppm(seed: u64) -> i64 {
    let mut state = seed;
    let mut total = 0_i128;
    for _ in 0..4 {
        state = mix64(state.wrapping_add(0x9e37_79b9_7f4a_7c15));
        total = total.saturating_add(i128::from(uniform_ppm(state)));
    }
    // 4 个均匀样本均值约 2_000_000，标准差约 577_350 ppm。
    let centered = total.saturating_sub(2_000_000);
    let scaled = centered
        .saturating_mul(1_000_000)
        .checked_div(577_350)
        .unwrap_or(0);
    i128_to_i64(scaled).clamp(-3_000_000, 3_000_000)
}

fn signed_uniform_ppm(seed: u64) -> i64 {
    uniform_ppm(seed).saturating_sub(500_000)
}

fn uniform_ppm(seed: u64) -> i64 {
    ((mix64(seed) >> 24) % 1_000_001) as i64
}

fn stable_text(domain: &str, parts: &[&str]) -> u64 {
    let mut hash = FNV_OFFSET_BASIS;
    hash = mix_text(hash, domain);
    for part in parts {
        hash = mix_text(hash, part);
    }
    mix64(hash)
}

fn mix_text(seed: u64, value: &str) -> u64 {
    let mut hash = seed;
    for unit in value.encode_utf16() {
        hash ^= u64::from(unit & 0xff);
        hash = hash.wrapping_mul(FNV_PRIME);
        hash ^= u64::from((unit >> 8) & 0xff);
        hash = hash.wrapping_mul(FNV_PRIME);
    }
    hash
}

fn mix64(mut value: u64) -> u64 {
    value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
    value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
    value ^ (value >> 31)
}

fn rotate_left(value: u64, bits: u32) -> u64 {
    value.rotate_left(bits % 64)
}

fn mul_div(value: i64, multiplier: i64, divisor: i64) -> i64 {
    if divisor == 0 {
        return 0;
    }
    let result = i128::from(value)
        .saturating_mul(i128::from(multiplier))
        .checked_div(i128::from(divisor))
        .unwrap_or(0);
    i128_to_i64(result)
}

fn i128_to_i64(value: i128) -> i64 {
    value.clamp(i128::from(i64::MIN), i128::from(i64::MAX)) as i64
}

#[cfg(test)]
#[allow(clippy::arithmetic_side_effects, clippy::expect_used)]
mod tests {
    use super::super::market_day_open_derivation::apply_market_reference_move;
    use super::{derive_market_wave_move_v1, derive_session_range_v1, MARKET_WAVE_MODEL_VERSION};
    use sxb_types::{Price, MAX_PRICE_RAW, RATE_BPS_RAW_PER_BPS};

    fn simulated_closes(days: usize) -> Vec<i64> {
        let anchor_raw = 10_000_000_i64;
        let mut closes = vec![anchor_raw];
        for day in 2..=days {
            let day_id = i64::try_from(day).expect("day");
            let wave = derive_market_wave_move_v1("equity:alpha", "0000000001", day_id, &closes);
            let previous = Price::from_raw(*closes.last().expect("previous close"))
                .expect("valid simulated close");
            let anchor = Price::from_raw(anchor_raw).expect("valid simulated anchor");
            let next = apply_market_reference_move(
                previous,
                anchor,
                wave.move_bps.saturating_mul(RATE_BPS_RAW_PER_BPS),
            )
            .expect("valid simulated reference move");
            closes.push(next.raw());
        }
        closes
    }

    #[test]
    fn long_horizon_paths_stay_dispersed_cyclical_and_active() {
        for days in [1_800_usize, 3_600_usize] {
            let mut returns = Vec::new();
            let mut drawdowns = Vec::new();
            let mut gains = Vec::new();
            let mut daily_abs_total = 0_i128;
            let mut weekly_abs_total = 0_i128;
            let mut daily_samples = 0_i128;
            let mut weekly_samples = 0_i128;
            for index in 0..100 {
                let instrument = format!("equity:probe-{index}");
                let closes = simulate_instrument(&instrument, days, 10_000_000);
                let start = closes[0];
                let end = *closes.last().expect("end");
                returns.push(((i128::from(end - start) * 10_000) / i128::from(start)) as i64);
                let mut peak = start;
                let mut trough_after_peak = 0_i64;
                let mut low = start;
                let mut best_gain = 0_i64;
                for close in &closes {
                    peak = peak.max(*close);
                    trough_after_peak = trough_after_peak
                        .min(((i128::from(*close - peak) * 10_000) / i128::from(peak)) as i64);
                    low = low.min(*close);
                    best_gain = best_gain
                        .max(((i128::from(*close - low) * 10_000) / i128::from(low)) as i64);
                }
                drawdowns.push(-trough_after_peak);
                gains.push(best_gain);
                for pair in closes.windows(2) {
                    daily_abs_total += i128::from(
                        ((i128::from(pair[1] - pair[0]) * 10_000) / i128::from(pair[0]))
                            .unsigned_abs() as i64,
                    );
                    daily_samples += 1;
                }
                for offset in 0..closes.len().saturating_sub(5) {
                    let start = closes[offset];
                    let end = closes[offset + 5];
                    weekly_abs_total += i128::from(
                        ((i128::from(end - start) * 10_000) / i128::from(start)).unsigned_abs()
                            as i64,
                    );
                    weekly_samples += 1;
                }
            }
            returns.sort_unstable();
            drawdowns.sort_unstable();
            gains.sort_unstable();
            let positive = returns.iter().filter(|value| **value > 0).count();
            let daily_mean_abs = daily_abs_total / daily_samples.max(1);
            let weekly_mean_abs = weekly_abs_total / weekly_samples.max(1);
            assert!(
                returns[0] <= -1_000,
                "days={days} worst final return too flat: {}",
                returns[0]
            );
            assert!(
                returns[9] <= -500,
                "days={days} weak cohort has no lasting downside: {}",
                returns[9]
            );
            assert!(
                returns[49].abs() <= 2_500,
                "days={days} median became a blanket melt-up: {}",
                returns[49]
            );
            assert!(
                returns[89] >= 2_000,
                "days={days} strong cohort lacks trend: {}",
                returns[89]
            );
            assert!(
                returns[99] >= 5_000,
                "days={days} best path lacks long-cycle upside: {}",
                returns[99]
            );
            assert!(
                (45..=90).contains(&positive),
                "days={days} cross-section lost two-sided outcomes: positive={positive}"
            );
            assert!(
                (2_000..=7_000).contains(&drawdowns[49]),
                "days={days} median max drawdown is outside cycle band: {}",
                drawdowns[49]
            );
            assert!(
                gains[49] >= 3_000,
                "days={days} median rebound is too weak: {}",
                gains[49]
            );
            assert!(
                (60..=250).contains(&daily_mean_abs),
                "days={days} daily activity vanished or exploded: {daily_mean_abs}bps"
            );
            assert!(
                (150..=700).contains(&weekly_mean_abs),
                "days={days} weekly activity vanished or exploded: {weekly_mean_abs}bps"
            );
        }
    }

    fn simulate_instrument(instrument: &str, days: usize, anchor_raw: i64) -> Vec<i64> {
        let anchor = Price::from_raw(anchor_raw).expect("valid simulated anchor");
        let mut closes = vec![anchor_raw];
        for day in 2..=days {
            let day_id = i64::try_from(day).expect("day");
            let wave = derive_market_wave_move_v1(instrument, "0000000001", day_id, &closes);
            let previous =
                Price::from_raw(*closes.last().expect("previous close")).expect("valid close");
            let next = apply_market_reference_move(
                previous,
                anchor,
                wave.move_bps.saturating_mul(RATE_BPS_RAW_PER_BPS),
            )
            .expect("valid reference move");
            closes.push(next.raw());
        }
        closes
    }

    fn simulate_instrument_with_anchor_scale(
        instrument: &str,
        days: usize,
        base_anchor_raw: i64,
        scale_ppm_at_day: impl Fn(usize) -> i64,
    ) -> Vec<i64> {
        let mut closes = vec![base_anchor_raw];
        for day in 2..=days {
            let day_id = i64::try_from(day).expect("day");
            let wave = derive_market_wave_move_v1(instrument, "0000000001", day_id, &closes);
            let previous =
                Price::from_raw(*closes.last().expect("previous close")).expect("valid close");
            let anchor_raw = base_anchor_raw
                .saturating_mul(scale_ppm_at_day(day))
                .checked_div(1_000_000)
                .unwrap_or(base_anchor_raw)
                .max(1);
            let anchor = Price::from_raw(anchor_raw).expect("valid scaled anchor");
            let next = apply_market_reference_move(
                previous,
                anchor,
                wave.move_bps.saturating_mul(RATE_BPS_RAW_PER_BPS),
            )
            .expect("valid reference move");
            closes.push(next.raw());
        }
        closes
    }

    #[test]
    fn fundamental_growth_and_decline_drive_distinct_long_term_paths() {
        let base = 10_000_000_i64;
        let days = 1_800_usize;
        let mut rise_minus_flat = Vec::new();
        let mut fall_minus_flat = Vec::new();
        for index in 0..24 {
            let instrument = format!("equity:fundamental-probe-{index}");
            let flat =
                simulate_instrument_with_anchor_scale(&instrument, days, base, |_| 1_000_000);
            let rising = simulate_instrument_with_anchor_scale(&instrument, days, base, |day| {
                if day <= 200 {
                    1_000_000
                } else if day >= 900 {
                    1_600_000
                } else {
                    1_000_000 + (600_000_i64 * (day - 200) as i64 / 700)
                }
            });
            let falling = simulate_instrument_with_anchor_scale(&instrument, days, base, |day| {
                if day <= 200 {
                    1_000_000
                } else if day >= 900 {
                    650_000
                } else {
                    1_000_000 - (350_000_i64 * (day - 200) as i64 / 700)
                }
            });
            rise_minus_flat.push(
                rising.last().copied().unwrap_or(base) - flat.last().copied().unwrap_or(base),
            );
            fall_minus_flat.push(
                falling.last().copied().unwrap_or(base) - flat.last().copied().unwrap_or(base),
            );
        }
        let rise_sum: i128 = rise_minus_flat.iter().map(|value| i128::from(*value)).sum();
        let fall_sum: i128 = fall_minus_flat.iter().map(|value| i128::from(*value)).sum();
        let rise_wins = rise_minus_flat.iter().filter(|value| **value > 0).count();
        let fall_loses = fall_minus_flat.iter().filter(|value| **value < 0).count();
        assert!(rise_wins >= 22, "rise_wins={rise_wins}");
        assert!(fall_loses >= 22, "fall_loses={fall_loses}");
        assert!(
            rise_sum / 24 >= 500_000,
            "fundamental growth premium is too small: {}",
            rise_sum / 24
        );
        assert!(
            fall_sum / 24 <= -250_000,
            "fundamental decline discount is too small: {}",
            fall_sum / 24
        );
    }

    fn simulate_instrument_with_shock(
        instrument: &str,
        days: usize,
        anchor_raw: i64,
        shock_day: usize,
        shock_bps: i64,
    ) -> Vec<i64> {
        let anchor = Price::from_raw(anchor_raw).expect("valid simulated anchor");
        let mut closes = vec![anchor_raw];
        for day in 2..=days {
            let day_id = i64::try_from(day).expect("day");
            let wave = derive_market_wave_move_v1(instrument, "0000000001", day_id, &closes);
            let previous =
                Price::from_raw(*closes.last().expect("previous close")).expect("valid close");
            let mut raw_bps = wave.move_bps.saturating_mul(RATE_BPS_RAW_PER_BPS);
            if day == shock_day {
                raw_bps = raw_bps.saturating_add(shock_bps.saturating_mul(RATE_BPS_RAW_PER_BPS));
            }
            let next = apply_market_reference_move(previous, anchor, raw_bps)
                .expect("valid shocked reference move");
            closes.push(next.raw());
        }
        closes
    }

    #[test]
    fn one_sided_shock_survives_twenty_trading_days() {
        let base = 10_000_000_i64;
        let days = 500;
        let shock_day = 250;
        for shock_bps in [400_i64, -400_i64] {
            let mut at_twenty = Vec::new();
            let mut same_sign = 0;
            for index in 0..12 {
                let instrument = format!("equity:shock-probe-{index}");
                let control = simulate_instrument(&instrument, days, base);
                let shocked =
                    simulate_instrument_with_shock(&instrument, days, base, shock_day, shock_bps);
                let shock_index = shock_day - 1;
                let horizon_index = (shock_index + 20).min(days - 1);
                let residual = ((i128::from(shocked[horizon_index] - control[horizon_index])
                    * 10_000)
                    / i128::from(control[horizon_index])) as i64;
                at_twenty.push(residual);
                if (residual > 0) == (shock_bps > 0) {
                    same_sign += 1;
                }
            }
            at_twenty.sort_unstable();
            assert!(
                same_sign >= 10,
                "shock={shock_bps}bps same_sign={same_sign}/12 residuals={at_twenty:?}"
            );
            assert!(
                at_twenty[6].abs() >= 100,
                "shock={shock_bps}bps median residual vanished: {}",
                at_twenty[6]
            );
        }
    }

    #[test]
    fn model_version_and_empty_history_are_stable() {
        assert_eq!("market-wave-v2", MARKET_WAVE_MODEL_VERSION);
        let empty = derive_market_wave_move_v1("equity:alpha", "0000000001", 5, &[]);
        assert_eq!(empty.move_bps, 0);
        assert_eq!(empty.momentum_bps, 0);
        assert_eq!(empty.volatility_bps, 0);
        let single = derive_market_wave_move_v1("equity:alpha", "0000000001", 5, &[10_000_000]);
        assert_eq!(single, empty);
    }

    #[test]
    fn simulated_daily_paths_are_two_sided_and_bounded() {
        let closes = simulated_closes(800);
        let mut ups = 0_usize;
        let mut downs = 0_usize;
        let mut flips = 0_usize;
        let mut extreme_days = 0_usize;
        let mut previous_sign = 0_i32;
        let mut total_abs = 0_i128;
        for pair in closes.windows(2) {
            let return_bps =
                ((i128::from(pair[1] - pair[0]) * 10_000) / i128::from(pair[0])) as i64;
            total_abs += i128::from(return_bps.abs());
            let sign = return_bps.signum() as i32;
            if sign > 0 {
                ups += 1;
            } else if sign < 0 {
                downs += 1;
            }
            if sign != 0 && previous_sign != 0 && sign != previous_sign {
                flips += 1;
            }
            if sign != 0 {
                previous_sign = sign;
            }
            if return_bps.abs() >= 180 {
                extreme_days += 1;
            }
            assert!(return_bps.abs() <= 1_050);
        }
        let mean_abs = i64::try_from(total_abs / 799).expect("mean");
        assert!(ups > 150, "ups={ups}");
        assert!(downs > 150, "downs={downs}");
        assert!(flips > 60, "flips={flips}");
        assert!((25..=350).contains(&mean_abs), "mean_abs={mean_abs}");
        assert!(extreme_days > 0, "extreme_days={extreme_days}");
    }

    #[test]
    fn instruments_follow_distinct_deterministic_waves() {
        let closes = simulated_closes(60);
        let first = derive_market_wave_move_v1("equity:alpha", "0000000001", 61, &closes).move_bps;
        let same = derive_market_wave_move_v1("equity:alpha", "0000000001", 61, &closes).move_bps;
        let other = derive_market_wave_move_v1("equity:beta", "0000000001", 61, &closes).move_bps;
        assert_eq!(first, same);
        assert_ne!(first, other);
    }

    #[test]
    fn session_range_contains_body_and_stays_in_domain() {
        let closes = simulated_closes(40);
        for (open, close, day) in [
            (10_000_000_i64, 10_200_000_i64, 41_u64),
            (10_000_000, 9_800_000, 42),
            (10_000_000, 10_000_000, 43),
            (1, 2, 44),
            (MAX_PRICE_RAW - 5, MAX_PRICE_RAW, 45),
        ] {
            let (high, low) =
                derive_session_range_v1("equity:alpha", "0000000001", day, open, close, &closes);
            assert!(high >= open.max(close));
            assert!(low <= open.min(close));
            assert!(low >= 1);
            assert!(high <= MAX_PRICE_RAW);
            assert!(high > open.max(close) || low < open.min(close));
        }
    }
}
