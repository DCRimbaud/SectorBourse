//! 持仓平均成本价格文本投影。
//!
//! 职责：把按股汇总的定精度成本换算回价格文本，使用半远离零整数舍入和固定四位价格标度。
//! 边界：只生成显示文本；无有效正平均价、零股或 `i64::MIN` 输入返回 `-`，不修改持仓或账本。

const PRICE_SCALE: i64 = 10_000;
const MINIMUM_DECIMAL_PLACES: usize = 2;

/// 返回平均成本价格的稳定十进制文本。
#[must_use]
pub fn holding_average_cost_price_text(signed_cost_minor: i64, signed_units: i64) -> String {
    if signed_units == 0
        || signed_cost_minor == i64::MIN
        || signed_units == i64::MIN
        || signed_cost_minor == 0
        || (signed_cost_minor < 0) != (signed_units < 0)
    {
        return "-".to_owned();
    }

    let numerator = i128::from(signed_cost_minor).abs();
    let denominator = i128::from(signed_units).abs();
    let Some(mut rounded) = numerator.checked_div(denominator) else {
        return "-".to_owned();
    };
    let Some(remainder) = numerator.checked_rem(denominator) else {
        return "-".to_owned();
    };
    let Some(doubled_remainder) = remainder.checked_mul(2) else {
        return "-".to_owned();
    };
    if doubled_remainder >= denominator {
        let Some(incremented) = rounded.checked_add(1) else {
            return "-".to_owned();
        };
        rounded = incremented;
    }
    let Ok(average_raw) = i64::try_from(rounded) else {
        return "-".to_owned();
    };
    if average_raw <= 0 {
        return "-".to_owned();
    }

    let Some(integer_part) = average_raw.checked_div(PRICE_SCALE) else {
        return "-".to_owned();
    };
    let Some(fraction_raw) = average_raw.checked_rem(PRICE_SCALE) else {
        return "-".to_owned();
    };
    let mut fraction = format!("{fraction_raw:04}");
    while fraction.len() > MINIMUM_DECIMAL_PLACES && fraction.ends_with('0') {
        fraction.pop();
    }
    format!("{integer_part}.{fraction}")
}

#[cfg(test)]
mod tests {
    use super::holding_average_cost_price_text;

    #[test]
    fn converts_aggregate_cost_back_to_display_price() {
        assert_eq!(
            holding_average_cost_price_text(12_833_291 * 100, 100),
            "1283.3291"
        );
        assert_eq!(
            holding_average_cost_price_text(9_973_000 * 100, 100),
            "997.30"
        );
        assert_eq!(
            holding_average_cost_price_text(-9_973_000 * 100, -100),
            "997.30"
        );
        assert_eq!(holding_average_cost_price_text(10, 1), "0.001");
        assert_eq!(holding_average_cost_price_text(100, 1), "0.01");
        assert_eq!(holding_average_cost_price_text(100_000, 1), "10.00");
    }

    #[test]
    fn rounds_half_away_from_zero_at_integer_price_raw_scale() {
        assert_eq!(holding_average_cost_price_text(1, 2), "0.0001");
        assert_eq!(holding_average_cost_price_text(-1, -2), "0.0001");
        assert_eq!(holding_average_cost_price_text(1, 3), "-");
        assert_eq!(holding_average_cost_price_text(-1, 3), "-");
    }

    #[test]
    fn invalid_average_cost_fails_visibly() {
        assert_eq!(holding_average_cost_price_text(100, 0), "-");
        assert_eq!(holding_average_cost_price_text(i64::MIN, 1), "-");
        assert_eq!(holding_average_cost_price_text(1, i64::MIN), "-");
        assert_eq!(holding_average_cost_price_text(-100, 10), "-");
        assert_eq!(holding_average_cost_price_text(0, 10), "-");
    }
}
