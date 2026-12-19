//! 玩家数值输入的精确解析。
//!
//! 职责：解析整信用点、整数量、最多四位小数价格和最多两位小数百分比。
//! 边界：只做确定性文本转换，不使用浮点；空文本、前导零、超精度、非正数和越界均失败。

use sxb_types::{MAX_PRICE_RAW, MAX_QUANTITY_UNITS, MAX_WHOLE_CREDITS};

const PRICE_DECIMAL_PLACES: u32 = 4;
const PERCENT_DECIMAL_PLACES: u32 = 2;
const MAX_PERCENT_BPS: i64 = 999_900;

/// 玩家数值文本解析失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PlayerNumericInputErrorV1 {
    /// 文本不符合对应十进制格式。
    InvalidFormat(&'static str),
    /// 数值为零、为负、超出范围或无法表示为 64 位整数。
    OutOfRange(&'static str),
}

impl PlayerNumericInputErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidFormat(_) => "SXB-NUMERIC-FORMAT",
            Self::OutOfRange(_) => "SXB-NUMERIC-RANGE",
        }
    }
}

/// 在精确账本范围内解析正整信用点。
pub fn parse_player_credits(text: &str) -> Result<i64, PlayerNumericInputErrorV1> {
    parse_positive_whole(text, MAX_WHOLE_CREDITS, "credits")
}

/// 在终端数量边界内解析正订单数量。
pub fn parse_player_quantity(text: &str) -> Result<i64, PlayerNumericInputErrorV1> {
    parse_positive_whole(text, MAX_QUANTITY_UNITS, "order quantity")
}

/// 解析最多四位小数的正价格并返回规范原始单位。
pub fn parse_player_price_raw(text: &str) -> Result<i64, PlayerNumericInputErrorV1> {
    parse_fixed_scaled(text, PRICE_DECIMAL_PLACES, MAX_PRICE_RAW, "price")
}

/// 解析最多两位小数的正百分比并返回基点整数。
pub fn parse_player_percent_bps(text: &str) -> Result<i64, PlayerNumericInputErrorV1> {
    parse_fixed_scaled(text, PERCENT_DECIMAL_PLACES, MAX_PERCENT_BPS, "percent")
}

fn parse_positive_whole(
    text: &str,
    maximum: i64,
    label: &'static str,
) -> Result<i64, PlayerNumericInputErrorV1> {
    let value = trimmed(text, label)?;
    if !is_unsigned_whole(value) {
        return Err(PlayerNumericInputErrorV1::InvalidFormat(label));
    }
    let parsed = parse_digits_i64(value).ok_or(PlayerNumericInputErrorV1::OutOfRange(label))?;
    if parsed <= 0 || parsed > maximum {
        return Err(PlayerNumericInputErrorV1::OutOfRange(label));
    }
    Ok(parsed)
}

fn parse_fixed_scaled(
    text: &str,
    decimal_places: u32,
    maximum: i64,
    label: &'static str,
) -> Result<i64, PlayerNumericInputErrorV1> {
    let value = trimmed(text, label)?;
    let mut parts = value.split('.');
    let integer_text = parts
        .next()
        .ok_or(PlayerNumericInputErrorV1::InvalidFormat(label))?;
    if !is_unsigned_whole(integer_text) {
        return Err(PlayerNumericInputErrorV1::InvalidFormat(label));
    }
    let fraction_text = match parts.next() {
        Some(fraction) => {
            if fraction.is_empty()
                || fraction.len() > decimal_places as usize
                || !fraction.bytes().all(|byte| byte.is_ascii_digit())
            {
                return Err(PlayerNumericInputErrorV1::InvalidFormat(label));
            }
            Some(fraction)
        }
        None => None,
    };
    if parts.next().is_some() {
        return Err(PlayerNumericInputErrorV1::InvalidFormat(label));
    }
    let integer =
        parse_digits_i64(integer_text).ok_or(PlayerNumericInputErrorV1::OutOfRange(label))?;
    let scale = 10_i64
        .checked_pow(decimal_places)
        .ok_or(PlayerNumericInputErrorV1::OutOfRange(label))?;
    let mut scaled = integer
        .checked_mul(scale)
        .ok_or(PlayerNumericInputErrorV1::OutOfRange(label))?;
    if let Some(fraction) = fraction_text {
        let fraction_value =
            parse_digits_i64(fraction).ok_or(PlayerNumericInputErrorV1::InvalidFormat(label))?;
        let remaining_scale = decimal_places
            .checked_sub(
                u32::try_from(fraction.len())
                    .map_err(|_| PlayerNumericInputErrorV1::InvalidFormat(label))?,
            )
            .ok_or(PlayerNumericInputErrorV1::InvalidFormat(label))?;
        let multiplier = 10_i64
            .checked_pow(remaining_scale)
            .ok_or(PlayerNumericInputErrorV1::OutOfRange(label))?;
        scaled = scaled
            .checked_add(
                fraction_value
                    .checked_mul(multiplier)
                    .ok_or(PlayerNumericInputErrorV1::OutOfRange(label))?,
            )
            .ok_or(PlayerNumericInputErrorV1::OutOfRange(label))?;
    }
    if scaled <= 0 || scaled > maximum {
        return Err(PlayerNumericInputErrorV1::OutOfRange(label));
    }
    Ok(scaled)
}

fn trimmed<'a>(text: &'a str, label: &'static str) -> Result<&'a str, PlayerNumericInputErrorV1> {
    let value = text.trim_matches(|character: char| character <= '\u{0020}');
    if value.is_empty() {
        return Err(PlayerNumericInputErrorV1::InvalidFormat(label));
    }
    Ok(value)
}

fn is_unsigned_whole(value: &str) -> bool {
    let bytes = value.as_bytes();
    if bytes.is_empty() {
        return false;
    }
    if bytes.len() == 1 {
        return bytes[0].is_ascii_digit();
    }
    bytes[0].is_ascii_digit() && bytes[0] != b'0' && bytes.iter().all(u8::is_ascii_digit)
}

fn parse_digits_i64(value: &str) -> Option<i64> {
    let mut result = 0_i64;
    for byte in value.bytes() {
        let digit = i64::from(byte.checked_sub(b'0')?);
        if !(0..=9).contains(&digit) {
            return None;
        }
        result = result.checked_mul(10)?.checked_add(digit)?;
    }
    Some(result)
}

#[cfg(test)]
mod tests {
    use super::{
        parse_player_credits, parse_player_percent_bps, parse_player_price_raw,
        parse_player_quantity, PlayerNumericInputErrorV1,
    };

    #[test]
    fn parses_credits_and_quantities_at_exact_boundaries() {
        assert_eq!(parse_player_credits(" 1000 "), Ok(1_000));
        assert_eq!(
            parse_player_credits("922337203685477"),
            Ok(922_337_203_685_477)
        );
        assert_eq!(parse_player_quantity("25"), Ok(25));
        assert_eq!(parse_player_quantity("5503100"), Ok(5_503_100));
        assert_eq!(
            parse_player_quantity("1000000000000"),
            Ok(1_000_000_000_000)
        );
        assert!(matches!(
            parse_player_quantity("1000000000001"),
            Err(PlayerNumericInputErrorV1::OutOfRange("order quantity"))
        ));
    }

    #[test]
    fn parses_prices_and_percentages_without_floating_point() {
        assert_eq!(parse_player_price_raw("1"), Ok(10_000));
        assert_eq!(parse_player_price_raw("1.2345"), Ok(12_345));
        assert_eq!(parse_player_price_raw("0.0001"), Ok(1));
        assert_eq!(parse_player_price_raw("10"), Ok(100_000));
        assert_eq!(parse_player_percent_bps("0.01"), Ok(1));
        assert_eq!(parse_player_percent_bps("10"), Ok(1_000));
        assert_eq!(parse_player_percent_bps("10.5"), Ok(1_050));
        assert_eq!(parse_player_percent_bps("1000"), Ok(100_000));
        assert_eq!(parse_player_percent_bps("9999"), Ok(999_900));
    }

    #[test]
    fn rejects_leading_zero_extra_precision_and_out_of_range_values() {
        for value in ["0", "-1", "01", "1e3", "922337203685478", "0.0"] {
            assert!(parse_player_credits(value).is_err(), "{value}");
        }
        for value in ["0.00001", "100000000.0001", "NaN", "1.", ".5"] {
            assert!(parse_player_price_raw(value).is_err(), "{value}");
        }
        for value in ["0", "10.555", "10000"] {
            assert!(parse_player_percent_bps(value).is_err(), "{value}");
        }
    }
}
