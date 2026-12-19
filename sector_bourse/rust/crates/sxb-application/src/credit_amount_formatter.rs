//! 显示用信用点定点格式化。
//!
//! 职责：把四位小数定点金额转换为完整文本或有损数量级缩写。
//! 边界：只用于展示；完整值、审计、tooltip 和写回不得使用有损缩写。

const MINOR_SCALE: i128 = 10_000;
const PROMOTION_HUNDREDTHS: i128 = 100_000;
const SUFFIXES: [&str; 5] = ["", "K", "M", "B", "T"];

/// 金额格式化输出模式。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CreditAmountFormatModeV1 {
    /// 需要时缩写，不附加货币单位。
    Compact,
    /// 需要时缩写并附加 ` cr`。
    CompactCredits,
    /// 始终输出完整四位小数金额。
    Full,
}

/// 格式化定点信用点金额。
#[must_use]
pub fn format_credit_amount(
    minor_units: i64,
    abbreviate_large_amounts: bool,
    mode: CreditAmountFormatModeV1,
) -> String {
    match mode {
        CreditAmountFormatModeV1::Full => format_full(minor_units),
        CreditAmountFormatModeV1::Compact if !abbreviate_large_amounts => format_full(minor_units),
        CreditAmountFormatModeV1::Compact => compact_minor_units(minor_units),
        CreditAmountFormatModeV1::CompactCredits if !abbreviate_large_amounts => {
            format!("{} cr", format_full(minor_units))
        }
        CreditAmountFormatModeV1::CompactCredits => {
            format!("{} cr", compact_minor_units(minor_units))
        }
    }
}

fn format_full(minor_units: i64) -> String {
    let absolute = i128::from(minor_units).abs();
    let whole = absolute / MINOR_SCALE;
    let fraction = absolute % MINOR_SCALE;
    format!(
        "{}{}.{:04}",
        if minor_units < 0 { "-" } else { "" },
        whole,
        fraction
    )
}

fn compact_minor_units(minor_units: i64) -> String {
    let absolute = i128::from(minor_units).abs();
    let mut unit_index = 0_usize;
    let last_suffix_index = SUFFIXES.len().saturating_sub(1);
    for index in 1..SUFFIXES.len() {
        let threshold = MINOR_SCALE
            .checked_mul(
                1_000_i128
                    .checked_pow(u32::try_from(index).unwrap_or(u32::MAX))
                    .unwrap_or(i128::MAX),
            )
            .unwrap_or(i128::MAX);
        if absolute >= threshold {
            unit_index = index;
        }
    }
    if unit_index == 0 {
        return format_full(minor_units);
    }
    loop {
        let denominator = 100_i128
            .checked_mul(1_000_i128.pow(u32::try_from(unit_index).unwrap_or(u32::MAX)))
            .unwrap_or(i128::MAX);
        let rounded_hundredths = absolute
            .checked_add(denominator / 2)
            .and_then(|value| value.checked_div(denominator))
            .unwrap_or(i128::MAX);
        if rounded_hundredths < PROMOTION_HUNDREDTHS || unit_index == last_suffix_index {
            let whole = rounded_hundredths / 100;
            let fraction = rounded_hundredths % 100;
            return format!(
                "{}{}.{:02}{}",
                if minor_units < 0 { "-" } else { "" },
                whole,
                fraction,
                SUFFIXES[unit_index]
            );
        }
        unit_index = unit_index.saturating_add(1).min(last_suffix_index);
    }
}

#[cfg(test)]
mod tests {
    use super::{format_credit_amount, CreditAmountFormatModeV1};

    fn credits(amount: i64) -> i64 {
        amount.saturating_mul(10_000)
    }

    #[test]
    fn small_values_and_negative_values_preserve_exact_fixed_point() {
        assert_eq!(
            format_credit_amount(0, true, CreditAmountFormatModeV1::Compact),
            "0.0000"
        );
        assert_eq!(
            format_credit_amount(1, true, CreditAmountFormatModeV1::Compact),
            "0.0001"
        );
        assert_eq!(
            format_credit_amount(9_999_999, true, CreditAmountFormatModeV1::Compact),
            "999.9999"
        );
        assert_eq!(
            format_credit_amount(
                credits(-2_150_000_000),
                true,
                CreditAmountFormatModeV1::Compact
            ),
            "-2.15B"
        );
    }

    #[test]
    fn suffixes_round_and_promote_through_trillions() {
        assert_eq!(
            format_credit_amount(credits(1_000), true, CreditAmountFormatModeV1::Compact),
            "1.00K"
        );
        assert_eq!(
            format_credit_amount(credits(1_000_000), true, CreditAmountFormatModeV1::Compact),
            "1.00M"
        );
        assert_eq!(
            format_credit_amount(
                credits(2_150_000_000),
                true,
                CreditAmountFormatModeV1::CompactCredits
            ),
            "2.15B cr"
        );
        assert_eq!(
            format_credit_amount(credits(999_995), true, CreditAmountFormatModeV1::Compact),
            "1.00M"
        );
        assert_eq!(
            format_credit_amount(credits(999_994), true, CreditAmountFormatModeV1::Compact),
            "999.99K"
        );
        assert_eq!(
            format_credit_amount(
                credits(922_337_203_685_477),
                true,
                CreditAmountFormatModeV1::Compact
            ),
            "922.34T"
        );
    }

    #[test]
    fn full_mode_and_long_extremes_never_overflow_or_truncate() {
        assert_eq!(
            format_credit_amount(credits(1_000), false, CreditAmountFormatModeV1::Compact),
            "1000.0000"
        );
        assert_eq!(
            format_credit_amount(
                credits(2_150_000_000),
                false,
                CreditAmountFormatModeV1::CompactCredits
            ),
            "2150000000.0000 cr"
        );
        assert_eq!(
            format_credit_amount(i64::MAX, false, CreditAmountFormatModeV1::Full),
            "922337203685477.5807"
        );
        assert_eq!(
            format_credit_amount(i64::MIN, false, CreditAmountFormatModeV1::Full),
            "-922337203685477.5808"
        );
        assert_eq!(
            format_credit_amount(i64::MAX, true, CreditAmountFormatModeV1::Compact),
            "922.34T"
        );
        assert_eq!(
            format_credit_amount(i64::MIN, true, CreditAmountFormatModeV1::Compact),
            "-922.34T"
        );
    }
}
