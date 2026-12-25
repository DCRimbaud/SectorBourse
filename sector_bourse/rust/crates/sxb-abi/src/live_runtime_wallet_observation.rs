//! 钱包 binary32 规范文本、HALF_UP 定点换算与观察哈希的聚合无状态 ABI152。
//!
//! 职责：在 Rust 单源内复现 Java 17 `Float.toString(float)` 的字节级输出，计算万分之一
//! 信用点金额、状态分类、往返证明以及 `GameWalletObservation` 的规范 SHA-256。
//! 边界：不读取 live handle、游戏对象、存档或 Java 状态；Java 仅转交原始 float 位值与观察元数据。

#![allow(
    clippy::approx_constant,
    clippy::arithmetic_side_effects,
    clippy::too_many_arguments
)]

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::cmp::Ordering;

const SCHEMA_VERSION: u32 = 1;
const KIND_CONVERT_FLOAT: &str = "CONVERT_FLOAT";
const KIND_PROJECT_OBSERVATION_FLOAT: &str = "PROJECT_OBSERVATION_FLOAT";
const KIND_PROJECT_OBSERVATION_UNAVAILABLE: &str = "PROJECT_OBSERVATION_UNAVAILABLE";
const KIND_VALIDATE_WALLET_QUANTUM: &str = "VALIDATE_WALLET_QUANTUM";
const DIAGNOSTIC_SCHEMA: &str = "SXB-WALLET-OBSERVATION-SCHEMA";
const DIAGNOSTIC_KIND: &str = "SXB-WALLET-OBSERVATION-KIND";
const DIAGNOSTIC_INPUT: &str = "SXB-WALLET-OBSERVATION-INPUT";
const DIAGNOSTIC_ISSUE: &str = "SXB-WALLET-OBSERVATION-ISSUE";
const HASH_DOMAIN: &str = "SXB_GAME_WALLET_OBSERVATION_V1";
const MONEY_DECIMAL_SCALE: i32 = 4;
const EXP_SHIFT: i32 = 52;
const SIGNIFICANT_WIDTH: i32 = 24;
const EXP_BIAS: i32 = 127;
const MAX_SMALL_BIN_EXP: i32 = 62;
const MIN_SMALL_BIN_EXP: i32 = -21;
const N_5_BITS: [i32; 27] = [
    0, 3, 5, 7, 10, 12, 14, 17, 19, 21, 24, 26, 28, 31, 33, 35, 38, 40, 42, 45, 47, 49, 52, 54, 56,
    59, 61,
];
const SMALL_5_POW: [i32; 14] = [
    1,
    5,
    25,
    125,
    625,
    3125,
    15625,
    78125,
    390625,
    1_953_125,
    9_765_625,
    48_828_125,
    244_140_625,
    1_220_703_125,
];
const LONG_5_POW: [u64; 28] = [
    1,
    5,
    25,
    125,
    625,
    3_125,
    15_625,
    78_125,
    390_625,
    1_953_125,
    9_765_625,
    48_828_125,
    244_140_625,
    1_220_703_125,
    6_103_515_625,
    30_517_578_125,
    152_587_890_625,
    762_939_453_125,
    3_814_697_265_625,
    19_073_486_328_125,
    95_367_431_640_625,
    476_837_158_203_125,
    2_384_185_791_015_625,
    11_920_928_955_078_125,
    59_604_644_775_390_625,
    298_023_223_876_953_125,
    1_490_116_119_384_765_625,
    7_450_580_596_923_828_125,
];
const INSIGNIFICANT_DIGITS: [i32; 64] = [
    0, 0, 0, 0, 1, 1, 1, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 5, 5, 5, 6, 6, 6, 6, 7, 7, 7, 8, 8, 8, 9, 9,
    9, 9, 10, 10, 10, 11, 11, 11, 12, 12, 12, 12, 13, 13, 13, 14, 14, 14, 15, 15, 15, 15, 16, 16,
    16, 17, 17, 17, 18, 18, 18, 19,
];

#[derive(Clone, Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
pub(super) struct WalletObservationRequest {
    pub(super) schema_version: u32,
    pub(super) kind: String,
    #[serde(default)]
    pub(super) has_observed_value: bool,
    #[serde(default)]
    pub(super) observed_value: f32,
    #[serde(default)]
    pub(super) wallet_quantum: i64,
    #[serde(default)]
    pub(super) has_game_day: bool,
    #[serde(default)]
    pub(super) game_day: i64,
    #[serde(default)]
    pub(super) game_date: String,
    #[serde(default)]
    pub(super) unavailable_issue: String,
}

#[derive(Clone, Debug, Default, Serialize)]
#[serde(rename_all = "camelCase")]
pub(super) struct WalletObservationResponse {
    pub(super) schema_version: u32,
    pub(super) status: &'static str,
    pub(super) diagnostic_code: Option<&'static str>,
    pub(super) conversion_status: String,
    pub(super) canonical_text: String,
    pub(super) raw_bits: i32,
    pub(super) has_minor_units: bool,
    pub(super) minor_units: i64,
    pub(super) raw_float_round_trips_exactly: bool,
    pub(super) observation_status: String,
    pub(super) observation_issue: String,
    pub(super) has_observation_raw_text: bool,
    pub(super) observation_raw_text: String,
    pub(super) has_observation_raw_bits: bool,
    pub(super) observation_raw_bits: i32,
    pub(super) has_observation_minor_units: bool,
    pub(super) observation_minor_units: i64,
    pub(super) has_game_day: bool,
    pub(super) game_day: i64,
    pub(super) game_date: String,
    pub(super) source_hash: String,
}

impl WalletObservationResponse {
    fn projected() -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "PROJECTED",
            diagnostic_code: None,
            conversion_status: "NONE".to_owned(),
            canonical_text: String::new(),
            raw_bits: 0,
            has_minor_units: false,
            minor_units: 0,
            raw_float_round_trips_exactly: false,
            observation_status: "NONE".to_owned(),
            observation_issue: "NONE".to_owned(),
            has_observation_raw_text: false,
            observation_raw_text: String::new(),
            has_observation_raw_bits: false,
            observation_raw_bits: 0,
            has_observation_minor_units: false,
            observation_minor_units: 0,
            has_game_day: false,
            game_day: 0,
            game_date: String::new(),
            source_hash: String::new(),
        }
    }

    fn invalid(code: &'static str) -> Self {
        let mut response = Self::projected();
        response.status = "INVALID_INPUT";
        response.diagnostic_code = Some(code);
        response
    }
}

pub(crate) fn project_typed(request: WalletObservationRequest) -> WalletObservationResponse {
    if request.schema_version != SCHEMA_VERSION {
        return WalletObservationResponse::invalid(DIAGNOSTIC_SCHEMA);
    }
    match request.kind.as_str() {
        KIND_CONVERT_FLOAT => project_conversion(&request),
        KIND_PROJECT_OBSERVATION_FLOAT => project_observation_float(&request),
        KIND_PROJECT_OBSERVATION_UNAVAILABLE => project_observation_unavailable(&request),
        KIND_VALIDATE_WALLET_QUANTUM => {
            if request.wallet_quantum > 0 {
                WalletObservationResponse::projected()
            } else {
                WalletObservationResponse::invalid(DIAGNOSTIC_INPUT)
            }
        }
        _ => WalletObservationResponse::invalid(DIAGNOSTIC_KIND),
    }
}

fn project_conversion(request: &WalletObservationRequest) -> WalletObservationResponse {
    if !request.has_observed_value {
        return WalletObservationResponse::invalid(DIAGNOSTIC_INPUT);
    }
    let conversion = convert_float(request.observed_value);
    let mut response = WalletObservationResponse::projected();
    apply_conversion(&mut response, &conversion);
    response
}

fn project_observation_float(request: &WalletObservationRequest) -> WalletObservationResponse {
    if !request.has_observed_value
        || request.wallet_quantum <= 0
        || !request.has_game_day
        || request.game_day < 0
        || request.game_date.trim().is_empty()
    {
        return WalletObservationResponse::invalid(DIAGNOSTIC_INPUT);
    }
    let conversion = convert_float(request.observed_value);
    let mut response = WalletObservationResponse::projected();
    apply_conversion(&mut response, &conversion);
    let (status, issue, has_minor) = match conversion.status {
        "OBSERVED" => ("OBSERVED", "NONE", true),
        "NON_FINITE" => ("INVALID", "NON_FINITE", false),
        "NEGATIVE" => ("INVALID", "NEGATIVE", false),
        _ => ("INVALID", "OUT_OF_RANGE", false),
    };
    response.observation_status = status.to_owned();
    response.observation_issue = issue.to_owned();
    response.has_observation_raw_text = true;
    response.observation_raw_text = conversion.canonical_text.clone();
    response.has_observation_raw_bits = true;
    response.observation_raw_bits = conversion.raw_bits;
    response.has_observation_minor_units = has_minor;
    response.observation_minor_units = if has_minor { conversion.minor_units } else { 0 };
    response.has_game_day = true;
    response.game_day = request.game_day;
    response.game_date = request.game_date.clone();
    response.source_hash = observation_hash(&response, request.wallet_quantum);
    response
}

fn project_observation_unavailable(
    request: &WalletObservationRequest,
) -> WalletObservationResponse {
    if request.wallet_quantum <= 0
        || (request.has_game_day && request.game_day < 0)
        || !matches!(
            request.unavailable_issue.as_str(),
            "WALLET_UNAVAILABLE"
                | "WALLET_READ_FAILED"
                | "CLOCK_UNAVAILABLE"
                | "FRACTIONAL_CREDITS"
                | "CREDIT_LIMIT_EXCEEDED"
        )
    {
        return WalletObservationResponse::invalid(DIAGNOSTIC_ISSUE);
    }
    let mut response = WalletObservationResponse::projected();
    response.observation_status = "UNAVAILABLE".to_owned();
    response.observation_issue = request.unavailable_issue.clone();
    response.has_game_day = request.has_game_day;
    response.game_day = if request.has_game_day {
        request.game_day
    } else {
        0
    };
    response.game_date = request.game_date.clone();
    response.source_hash = observation_hash(&response, request.wallet_quantum);
    response
}

fn apply_conversion(response: &mut WalletObservationResponse, conversion: &FloatConversion) {
    response.conversion_status = conversion.status.to_owned();
    response.canonical_text = conversion.canonical_text.clone();
    response.raw_bits = conversion.raw_bits;
    response.has_minor_units = conversion.has_minor_units;
    response.minor_units = conversion.minor_units;
    response.raw_float_round_trips_exactly = conversion.round_trips_exactly;
}

struct FloatConversion {
    status: &'static str,
    canonical_text: String,
    raw_bits: i32,
    has_minor_units: bool,
    minor_units: i64,
    round_trips_exactly: bool,
}

fn convert_float(value: f32) -> FloatConversion {
    let formatted = format_java_float(value);
    let canonical_bits = if value.is_nan() {
        0x7fc0_0000_u32
    } else {
        value.to_bits()
    };
    let round_trips_exactly = if value.is_nan() || value.is_infinite() {
        true
    } else {
        formatted
            .text
            .parse::<f32>()
            .is_ok_and(|parsed| parsed.to_bits() == value.to_bits())
    };
    let raw_bits = canonical_bits as i32;
    if !value.is_finite() {
        return FloatConversion {
            status: "NON_FINITE",
            canonical_text: formatted.text,
            raw_bits,
            has_minor_units: false,
            minor_units: 0,
            round_trips_exactly,
        };
    }
    if value < 0.0 {
        return FloatConversion {
            status: "NEGATIVE",
            canonical_text: formatted.text,
            raw_bits,
            has_minor_units: false,
            minor_units: 0,
            round_trips_exactly,
        };
    }
    match scaled_minor_units(&formatted) {
        Some(minor_units) => FloatConversion {
            status: "OBSERVED",
            canonical_text: formatted.text,
            raw_bits,
            has_minor_units: true,
            minor_units,
            round_trips_exactly,
        },
        None => FloatConversion {
            status: "OUT_OF_RANGE",
            canonical_text: formatted.text,
            raw_bits,
            has_minor_units: false,
            minor_units: 0,
            round_trips_exactly,
        },
    }
}

fn scaled_minor_units(formatted: &JavaFloatFormat) -> Option<i64> {
    let digit_count = i32::try_from(formatted.digits.len()).ok()?;
    let scale = formatted.dec_exponent - digit_count + MONEY_DECIMAL_SCALE;
    let mut digits = 0_i128;
    for digit in &formatted.digits {
        digits = digits.checked_mul(10)?.checked_add(i128::from(*digit))?;
    }
    if scale >= 0 {
        let power = checked_pow10(scale)?;
        let scaled = digits.checked_mul(power)?;
        i64::try_from(scaled).ok()
    } else {
        let fractional_digits = scale.checked_neg()?;
        if fractional_digits >= 10 {
            return Some(0);
        }
        let divisor = checked_pow10(fractional_digits)?;
        let rounded = digits.checked_add(divisor / 2)?.checked_div(divisor)?;
        i64::try_from(rounded).ok()
    }
}

fn checked_pow10(exponent: i32) -> Option<i128> {
    if !(0..=38).contains(&exponent) {
        return None;
    }
    let mut value = 1_i128;
    for _ in 0..exponent {
        value = value.checked_mul(10)?;
    }
    Some(value)
}

struct JavaFloatFormat {
    text: String,
    digits: Vec<u32>,
    dec_exponent: i32,
}

fn format_java_float(value: f32) -> JavaFloatFormat {
    let bits = value.to_bits();
    let is_negative = bits & 0x8000_0000 != 0;
    let mut fract_bits = bits & 0x007f_ffff;
    let mut bin_exp = ((bits & 0x7f80_0000) >> 23) as i32;
    if bin_exp == 0xff {
        let text = if fract_bits == 0 {
            if is_negative {
                "-Infinity"
            } else {
                "Infinity"
            }
        } else {
            "NaN"
        };
        return JavaFloatFormat {
            text: text.to_owned(),
            digits: Vec::new(),
            dec_exponent: 0,
        };
    }
    if bin_exp == 0 && fract_bits == 0 {
        return JavaFloatFormat {
            text: if is_negative { "-0.0" } else { "0.0" }.to_owned(),
            digits: vec![0],
            dec_exponent: 1,
        };
    }
    let n_significant_bits: i32;
    if bin_exp == 0 {
        let leading_zeros = fract_bits.leading_zeros();
        let shift = leading_zeros - 8;
        fract_bits <<= shift;
        bin_exp = 1 - shift as i32;
        n_significant_bits = (32 - leading_zeros) as i32;
    } else {
        fract_bits |= 0x0080_0000;
        n_significant_bits = SIGNIFICANT_WIDTH;
    }
    bin_exp -= EXP_BIAS;
    let mut long_fract = u64::from(fract_bits) << 29;
    let tail_zeros = long_fract.trailing_zeros();
    let n_fract_bits = 53 - tail_zeros;
    let n_tiny_bits = (n_fract_bits as i32 - bin_exp - 1).max(0);
    if (MIN_SMALL_BIN_EXP..=MAX_SMALL_BIN_EXP).contains(&bin_exp)
        && n_tiny_bits < N_5_BITS.len() as i32
        && (n_fract_bits as i32 + N_5_BITS[n_tiny_bits as usize]) < 64
        && n_tiny_bits == 0
    {
        let p2 = bin_exp - n_significant_bits - 1;
        let insignificant = if p2 > 1 && (p2 as usize) < INSIGNIFICANT_DIGITS.len() {
            INSIGNIFICANT_DIGITS[p2 as usize]
        } else {
            0
        };
        if bin_exp >= EXP_SHIFT {
            long_fract <<= bin_exp - EXP_SHIFT;
        } else {
            long_fract >>= EXP_SHIFT - bin_exp;
        }
        let (text, digits, dec_exponent) =
            format_developed_digits(is_negative, long_fract, insignificant);
        return JavaFloatFormat {
            text,
            digits,
            dec_exponent,
        };
    }
    let dec_exp = estimate_dec_exp(long_fract, bin_exp);
    let b5 = (-dec_exp).max(0);
    let mut b2 = b5 + n_tiny_bits + bin_exp;
    let s5 = dec_exp.max(0);
    let mut s2 = s5 + n_tiny_bits;
    let m5 = b5;
    let mut m2 = b2 - n_significant_bits;
    long_fract >>= tail_zeros;
    b2 -= n_fract_bits as i32 - 1;
    let common2 = b2.min(s2);
    b2 -= common2;
    s2 -= common2;
    m2 -= common2;
    if n_fract_bits == 1 {
        m2 -= 1;
    }
    if m2 < 0 {
        b2 -= m2;
        s2 -= m2;
        m2 = 0;
    }
    let bbits = n_fract_bits as i32
        + b2
        + if (b5 as usize) < N_5_BITS.len() {
            N_5_BITS[b5 as usize]
        } else {
            b5 * 3
        };
    let ten_s_bits = s2
        + 1
        + if ((s5 + 1) as usize) < N_5_BITS.len() {
            N_5_BITS[(s5 + 1) as usize]
        } else {
            (s5 + 1) * 3
        };
    if bbits < 64 && ten_s_bits < 64 {
        if bbits < 32 && ten_s_bits < 32 {
            return format_int_path(
                is_negative,
                long_fract,
                n_significant_bits,
                dec_exp,
                b2,
                b5,
                s2,
                s5,
                m2,
                m5,
            );
        }
        return format_long_path(
            is_negative,
            long_fract,
            n_significant_bits,
            dec_exp,
            b2,
            b5,
            s2,
            s5,
            m2,
            m5,
        );
    }
    format_big_path(is_negative, long_fract, dec_exp, b2, b5, s2, s5, m2, m5)
}

fn format_int_path(
    is_negative: bool,
    fract_bits: u64,
    _n_significant_bits: i32,
    mut dec_exp: i32,
    b2: i32,
    b5: i32,
    s2: i32,
    s5: i32,
    m2: i32,
    m5: i32,
) -> JavaFloatFormat {
    let mut b = (fract_bits as i32)
        .wrapping_mul(SMALL_5_POW[b5 as usize])
        .wrapping_shl(b2 as u32);
    let s = SMALL_5_POW[s5 as usize].wrapping_shl(s2 as u32);
    let mut m = SMALL_5_POW[m5 as usize].wrapping_shl(m2 as u32);
    let tens = s.wrapping_mul(10);
    let mut digits = Vec::new();
    let mut q = b / s;
    b = 10_i32.wrapping_mul(b % s);
    m = m.wrapping_mul(10);
    let mut low = b < m;
    let mut high = b.wrapping_add(m) > tens;
    if q == 0 && !high {
        dec_exp -= 1;
    } else {
        digits.push(q as u32);
    }
    if !(-3..8).contains(&dec_exp) {
        low = false;
        high = false;
    }
    while !low && !high {
        q = b / s;
        b = 10_i32.wrapping_mul(b % s);
        m = m.wrapping_mul(10);
        if m > 0 {
            low = b < m;
            high = b.wrapping_add(m) > tens;
        } else {
            low = true;
            high = true;
        }
        digits.push(q as u32);
    }
    let low_digit_difference = i64::from(b.wrapping_shl(1).wrapping_sub(tens));
    finish_java_digits(
        is_negative,
        dec_exp,
        digits,
        low,
        high,
        low_digit_difference,
    )
}

fn format_long_path(
    is_negative: bool,
    fract_bits: u64,
    _n_significant_bits: i32,
    mut dec_exp: i32,
    b2: i32,
    b5: i32,
    s2: i32,
    s5: i32,
    m2: i32,
    m5: i32,
) -> JavaFloatFormat {
    let mut b = (fract_bits as i64)
        .wrapping_mul(LONG_5_POW[b5 as usize] as i64)
        .wrapping_shl(b2 as u32);
    let s = (LONG_5_POW[s5 as usize] as i64).wrapping_shl(s2 as u32);
    let mut m = (LONG_5_POW[m5 as usize] as i64).wrapping_shl(m2 as u32);
    let tens = s.wrapping_mul(10);
    let mut digits = Vec::new();
    let mut q = (b / s) as u32;
    b = 10_i64.wrapping_mul(b % s);
    m = m.wrapping_mul(10);
    let mut low = b < m;
    let mut high = b.wrapping_add(m) > tens;
    if q == 0 && !high {
        dec_exp -= 1;
    } else {
        digits.push(q);
    }
    if !(-3..8).contains(&dec_exp) {
        low = false;
        high = false;
    }
    while !low && !high {
        q = (b / s) as u32;
        b = 10_i64.wrapping_mul(b % s);
        m = m.wrapping_mul(10);
        if m > 0 {
            low = b < m;
            high = b.wrapping_add(m) > tens;
        } else {
            low = true;
            high = true;
        }
        digits.push(q);
    }
    let low_digit_difference = b.wrapping_shl(1).wrapping_sub(tens);
    finish_java_digits(
        is_negative,
        dec_exp,
        digits,
        low,
        high,
        low_digit_difference,
    )
}

fn format_big_path(
    is_negative: bool,
    fract_bits: u64,
    mut dec_exp: i32,
    b2: i32,
    b5: i32,
    s2: i32,
    s5: i32,
    m2: i32,
    m5: i32,
) -> JavaFloatFormat {
    let mut sval = Big::pow5(s5 as usize);
    sval.shl(s2 as usize);
    let mut bval = Big::from_u64(fract_bits);
    for _ in 0..b5 {
        bval.mul_small(5);
    }
    bval.shl(b2 as usize);
    let mut mval = Big::pow5((m5 + 1) as usize);
    mval.shl((m2 + 1) as usize);
    let mut ten_sval = Big::pow5((s5 + 1) as usize);
    ten_sval.shl((s2 + 1) as usize);

    let mut digits = Vec::new();
    let q = bval.div_small_quotient(&sval);
    bval.mul_small(10);
    let mut low = bval.cmp_big(&mval) == Ordering::Less;
    let mut high = bval.add(&mval).cmp_big(&ten_sval) != Ordering::Less;
    if q == 0 && !high {
        dec_exp -= 1;
    } else {
        digits.push(q);
    }
    if !(-3..8).contains(&dec_exp) {
        high = false;
        low = false;
    }
    while !low && !high {
        let q = bval.div_small_quotient(&sval);
        bval.mul_small(10);
        mval.mul_small(10);
        low = bval.cmp_big(&mval) == Ordering::Less;
        high = bval.add(&mval).cmp_big(&ten_sval) != Ordering::Less;
        digits.push(q);
    }
    let low_digit_difference = if high && low {
        let mut doubled = bval.clone();
        doubled.shl(1);
        doubled.cmp_big(&ten_sval)
    } else {
        Ordering::Equal
    };
    finish_java_digits_big(
        is_negative,
        dec_exp,
        digits,
        low,
        high,
        low_digit_difference,
    )
}

fn finish_java_digits(
    is_negative: bool,
    mut dec_exp: i32,
    mut digits: Vec<u32>,
    low: bool,
    high: bool,
    low_digit_difference: i64,
) -> JavaFloatFormat {
    if high {
        if low {
            if low_digit_difference == 0 {
                if digits.last().is_some_and(|digit| digit % 2 != 0) {
                    roundup(&mut digits, &mut dec_exp);
                }
            } else if low_digit_difference > 0 {
                roundup(&mut digits, &mut dec_exp);
            }
        } else {
            roundup(&mut digits, &mut dec_exp);
        }
    }
    format_digits(is_negative, dec_exp + 1, digits)
}

fn finish_java_digits_big(
    is_negative: bool,
    mut dec_exp: i32,
    mut digits: Vec<u32>,
    low: bool,
    high: bool,
    low_digit_difference: Ordering,
) -> JavaFloatFormat {
    if high {
        if low {
            if low_digit_difference == Ordering::Equal {
                if digits.last().is_some_and(|digit| digit % 2 != 0) {
                    roundup(&mut digits, &mut dec_exp);
                }
            } else if low_digit_difference == Ordering::Greater {
                roundup(&mut digits, &mut dec_exp);
            }
        } else {
            roundup(&mut digits, &mut dec_exp);
        }
    }
    format_digits(is_negative, dec_exp + 1, digits)
}

fn format_developed_digits(
    is_negative: bool,
    mut value: u64,
    insignificant: i32,
) -> (String, Vec<u32>, i32) {
    let mut dec_exp = 0_i32;
    if insignificant != 0 {
        let mut pow10 = 1_u64;
        for _ in 0..insignificant {
            pow10 *= 5;
        }
        pow10 <<= insignificant;
        let residue = value % pow10;
        value /= pow10;
        dec_exp += insignificant;
        if residue >= (pow10 >> 1) {
            value += 1;
        }
    }
    let mut text = value.to_string().into_bytes();
    while text.last() == Some(&b'0') {
        text.pop();
        dec_exp += 1;
    }
    let digits: Vec<u32> = text
        .into_iter()
        .map(|byte| u32::from(byte - b'0'))
        .collect();
    let dec_exponent = dec_exp + digits.len() as i32;
    let formatted = format_digits(is_negative, dec_exponent, digits);
    (formatted.text, formatted.digits, formatted.dec_exponent)
}

fn format_digits(is_negative: bool, dec_exponent: i32, digits: Vec<u32>) -> JavaFloatFormat {
    let mut result = String::new();
    if is_negative {
        result.push('-');
    }
    let n_digits = digits.len() as i32;
    if dec_exponent > 0 && dec_exponent < 8 {
        let char_length = n_digits.min(dec_exponent) as usize;
        for digit in &digits[..char_length] {
            result.push(char::from(b'0' + *digit as u8));
        }
        if (char_length as i32) < dec_exponent {
            for _ in 0..(dec_exponent - char_length as i32) {
                result.push('0');
            }
            result.push_str(".0");
        } else {
            result.push('.');
            if char_length < digits.len() {
                for digit in &digits[char_length..] {
                    result.push(char::from(b'0' + *digit as u8));
                }
            } else {
                result.push('0');
            }
        }
    } else if dec_exponent <= 0 && dec_exponent > -3 {
        result.push_str("0.");
        if dec_exponent != 0 {
            for _ in 0..(-dec_exponent) {
                result.push('0');
            }
        }
        for digit in &digits {
            result.push(char::from(b'0' + *digit as u8));
        }
    } else {
        result.push(char::from(b'0' + digits[0] as u8));
        result.push('.');
        if digits.len() > 1 {
            for digit in &digits[1..] {
                result.push(char::from(b'0' + *digit as u8));
            }
        } else {
            result.push('0');
        }
        result.push('E');
        let exponent = if dec_exponent <= 0 {
            result.push('-');
            -dec_exponent + 1
        } else {
            dec_exponent - 1
        };
        result.push_str(&exponent.to_string());
    }
    JavaFloatFormat {
        text: result,
        digits,
        dec_exponent,
    }
}

fn roundup(digits: &mut [u32], dec_exp: &mut i32) {
    let mut index = digits.len() - 1;
    while digits[index] == 9 && index > 0 {
        digits[index] = 0;
        index -= 1;
    }
    if digits[index] == 9 {
        *dec_exp += 1;
        digits[0] = 1;
    } else {
        digits[index] += 1;
    }
}

fn estimate_dec_exp(fract_bits: u64, bin_exp: i32) -> i32 {
    const EXP_ONE: u64 = 0x3ff0_0000_0000_0000;
    const SIGNIF_MASK: u64 = 0x000f_ffff_ffff_ffff;
    const SIGN_MASK: u64 = 0x8000_0000_0000_0000;
    const EXP_MASK: u64 = 0x7ff0_0000_0000_0000;
    const FRACT_HOB: u64 = 1_u64 << 52;
    let d2 = f64::from_bits(EXP_ONE | (fract_bits & SIGNIF_MASK));
    let d = (d2 - 1.5) * 0.289529654 + 0.176091259 + f64::from(bin_exp) * 0.301029995663981;
    let bits = d.to_bits();
    let exponent = ((bits & EXP_MASK) >> 52) as i32 - 1023;
    let negative = (bits & SIGN_MASK) != 0;
    if (0..52).contains(&exponent) {
        let mask = SIGNIF_MASK >> exponent;
        let r = (((bits & SIGNIF_MASK) | FRACT_HOB) >> (52 - exponent)) as i32;
        if negative {
            if mask & bits == 0 {
                -r
            } else {
                -r - 1
            }
        } else {
            r
        }
    } else if exponent < 0 {
        if bits & !SIGN_MASK == 0 {
            0
        } else if negative {
            -1
        } else {
            0
        }
    } else {
        d as i32
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct Big(Vec<u32>);

impl Big {
    fn from_u64(mut value: u64) -> Self {
        let mut words = Vec::new();
        while value != 0 {
            words.push(value as u32);
            value >>= 32;
        }
        Self(words)
    }

    fn normalize(&mut self) {
        while self.0.last() == Some(&0) {
            self.0.pop();
        }
    }

    fn is_zero(&self) -> bool {
        self.0.is_empty()
    }

    fn mul_small(&mut self, factor: u32) {
        let mut carry = 0_u64;
        for word in &mut self.0 {
            let value = u64::from(*word) * u64::from(factor) + carry;
            *word = value as u32;
            carry = value >> 32;
        }
        if carry != 0 {
            self.0.push(carry as u32);
        }
        self.normalize();
    }

    fn add(&self, other: &Self) -> Self {
        let mut result = Vec::with_capacity(self.0.len().max(other.0.len()) + 1);
        let mut carry = 0_u64;
        for index in 0..self.0.len().max(other.0.len()) {
            let left = u64::from(*self.0.get(index).unwrap_or(&0));
            let right = u64::from(*other.0.get(index).unwrap_or(&0));
            let value = left + right + carry;
            result.push(value as u32);
            carry = value >> 32;
        }
        if carry != 0 {
            result.push(carry as u32);
        }
        Self(result)
    }

    fn sub_assign(&mut self, other: &Self) {
        let mut borrow = 0_i64;
        for index in 0..self.0.len() {
            let left = i64::from(self.0[index]);
            let right = i64::from(*other.0.get(index).unwrap_or(&0));
            let value = left - right - borrow;
            if value < 0 {
                self.0[index] = (value + (1_i64 << 32)) as u32;
                borrow = 1;
            } else {
                self.0[index] = value as u32;
                borrow = 0;
            }
        }
        self.normalize();
    }

    fn shl(&mut self, bits: usize) {
        if self.is_zero() || bits == 0 {
            return;
        }
        let words = bits / 32;
        let rem = bits % 32;
        if rem == 0 {
            self.0.splice(0..0, std::iter::repeat_n(0, words));
            return;
        }
        let mut result = vec![0_u32; words];
        let mut carry = 0_u32;
        for word in &self.0 {
            result.push((*word << rem) | carry);
            carry = *word >> (32 - rem);
        }
        if carry != 0 {
            result.push(carry);
        }
        self.0 = result;
    }

    fn pow5(power: usize) -> Self {
        let mut value = Self::from_u64(1);
        for _ in 0..power {
            value.mul_small(5);
        }
        value
    }

    fn cmp_big(&self, other: &Self) -> Ordering {
        match self.0.len().cmp(&other.0.len()) {
            Ordering::Equal => {
                for index in (0..self.0.len()).rev() {
                    match self.0[index].cmp(&other.0[index]) {
                        Ordering::Equal => {}
                        non_equal => return non_equal,
                    }
                }
                Ordering::Equal
            }
            non_equal => non_equal,
        }
    }

    fn div_small_quotient(&mut self, divisor: &Self) -> u32 {
        let mut quotient = 0;
        while self.cmp_big(divisor) != Ordering::Less {
            self.sub_assign(divisor);
            quotient += 1;
        }
        quotient
    }
}

fn observation_hash(response: &WalletObservationResponse, wallet_quantum: i64) -> String {
    let mut writer = HashWriter::new();
    writer.text(HASH_DOMAIN);
    writer.unsigned_int("schemaVersion", 1);
    writer.field_text("status", &response.observation_status);
    writer.field_text("issue", &response.observation_issue);
    writer.optional_text(
        "rawCreditsText",
        response
            .has_observation_raw_text
            .then_some(response.observation_raw_text.as_str()),
    );
    writer.optional_int(
        "rawCreditsBits",
        response
            .has_observation_raw_bits
            .then_some(response.observation_raw_bits),
    );
    writer.field_bool(
        "rawFloatRoundTripsExactly",
        response.raw_float_round_trips_exactly,
    );
    writer.optional_long(
        "minorUnits",
        response
            .has_observation_minor_units
            .then_some(response.observation_minor_units),
    );
    writer.signed_long("walletQuantum", wallet_quantum);
    writer.optional_long(
        "gameDay",
        response.has_game_day.then_some(response.game_day),
    );
    writer.field_text("gameDate", &response.game_date);
    writer.finish()
}

struct HashWriter {
    bytes: Vec<u8>,
}

impl HashWriter {
    fn new() -> Self {
        Self { bytes: Vec::new() }
    }

    fn text(&mut self, value: &str) {
        let encoded = value.as_bytes();
        self.write_int(encoded.len() as i32);
        self.bytes.extend_from_slice(encoded);
    }

    fn field_text(&mut self, tag: &str, value: &str) {
        self.text(tag);
        self.text(value);
    }

    fn optional_text(&mut self, tag: &str, value: Option<&str>) {
        self.text(tag);
        self.write_bool(value.is_some());
        if let Some(value) = value {
            self.text(value);
        }
    }

    fn optional_int(&mut self, tag: &str, value: Option<i32>) {
        self.text(tag);
        self.write_bool(value.is_some());
        if let Some(value) = value {
            self.write_int(value);
        }
    }

    fn optional_long(&mut self, tag: &str, value: Option<i64>) {
        self.text(tag);
        self.write_bool(value.is_some());
        if let Some(value) = value {
            self.write_long(value);
        }
    }

    fn unsigned_int(&mut self, tag: &str, value: i32) {
        self.text(tag);
        self.write_int(value);
    }

    fn signed_long(&mut self, tag: &str, value: i64) {
        self.text(tag);
        self.write_long(value);
    }

    fn field_bool(&mut self, tag: &str, value: bool) {
        self.text(tag);
        self.write_bool(value);
    }

    fn write_bool(&mut self, value: bool) {
        self.bytes.push(u8::from(value));
    }

    fn write_int(&mut self, value: i32) {
        self.bytes.extend_from_slice(&value.to_be_bytes());
    }

    fn write_long(&mut self, value: i64) {
        self.bytes.extend_from_slice(&value.to_be_bytes());
    }

    fn finish(self) -> String {
        let digest = Sha256::digest(&self.bytes);
        let mut output = String::with_capacity(64);
        const HEX: &[u8; 16] = b"0123456789abcdef";
        for byte in digest {
            output.push(char::from(HEX[usize::from(byte >> 4)]));
            output.push(char::from(HEX[usize::from(byte & 0x0f)]));
        }
        output
    }
}

// @sxb-wire-bindings-begin live_runtime_wallet_observation.rs
#[path = "wire_generated/live_runtime_wallet_observation.rs"]
mod _sxb_wire_generated_live_runtime_wallet_observation;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_wallet_observation::*;
// @sxb-wire-bindings-end live_runtime_wallet_observation.rs

#[cfg(test)]
mod tests {
    use super::{project_typed, WalletObservationRequest, SCHEMA_VERSION};

    const JAVA17_CORPUS: &str =
        include_str!("../../../../protocol/golden/wallet_float_java17_v1.tsv");

    fn convert(value: f32) -> super::WalletObservationResponse {
        project_typed(WalletObservationRequest {
            schema_version: SCHEMA_VERSION,
            kind: "CONVERT_FLOAT".to_owned(),
            has_observed_value: true,
            observed_value: value,
            wallet_quantum: 0,
            has_game_day: false,
            game_day: 0,
            game_date: String::new(),
            unavailable_issue: String::new(),
        })
    }

    #[test]
    fn matches_frozen_java_float_text_and_half_up_vectors() {
        let vectors = [
            (0.0_f32, "0.0", 0_i64),
            (-0.0_f32, "-0.0", 0_i64),
            (0.1_f32, "0.1", 1_000_i64),
            (1.234_45_f32, "1.23445", 12_345_i64),
            (1.234_44_f32, "1.23444", 12_344_i64),
            (1_234.567_8_f32, "1234.5677", 12_345_677_i64),
            (f32::from_bits(1), "1.4E-45", 0_i64),
            (
                9.223_371_8e14_f32,
                "9.2233718E14",
                9_223_371_800_000_000_000_i64,
            ),
            (f32::from_bits(1_779_290_803), "4.2863384E25", 0_i64),
        ];
        for (value, text, minor) in vectors {
            let result = convert(value);
            assert_eq!(result.canonical_text, text);
            if value > 1.0e20 {
                assert_eq!(result.conversion_status, "OUT_OF_RANGE");
            } else {
                assert_eq!(result.conversion_status, "OBSERVED");
                assert_eq!(result.minor_units, minor);
            }
            assert!(result.raw_float_round_trips_exactly);
        }
        assert_eq!(convert(f32::NAN).conversion_status, "NON_FINITE");
        assert_eq!(convert(f32::NAN).canonical_text, "NaN");
        assert_eq!(convert(f32::INFINITY).canonical_text, "Infinity");
        assert_eq!(convert(-1.0).conversion_status, "NEGATIVE");
        assert_eq!(convert(f32::MAX).conversion_status, "OUT_OF_RANGE");
    }

    #[test]
    fn matches_java17_frozen_differential_corpus() {
        let mut count = 0_usize;
        for line in JAVA17_CORPUS.lines() {
            let fields: Vec<&str> = line.split('\t').collect();
            assert_eq!(fields.len(), 6, "corpus row: {line}");
            let input_bits =
                u32::from_str_radix(fields[0], 16).expect("corpus input bits must be hexadecimal");
            let expected_raw_bits = fields[1].parse::<i32>().expect("corpus raw bits");
            let expected_minor = if fields[4] == "-" {
                None
            } else {
                Some(fields[4].parse::<i64>().expect("corpus minor units"))
            };
            let result = convert(f32::from_bits(input_bits));
            assert_eq!(result.conversion_status, fields[2], "bits={input_bits:08x}");
            assert_eq!(result.canonical_text, fields[3], "bits={input_bits:08x}");
            assert_eq!(result.raw_bits, expected_raw_bits, "bits={input_bits:08x}");
            assert_eq!(result.has_minor_units, expected_minor.is_some());
            if let Some(expected) = expected_minor {
                assert_eq!(result.minor_units, expected, "bits={input_bits:08x}");
            }
            assert_eq!(
                result.raw_float_round_trips_exactly,
                fields[5] == "true",
                "bits={input_bits:08x}"
            );
            count += 1;
        }
        assert!(count >= 10_000, "Java 17 differential corpus is too small");
    }

    #[test]
    fn projects_frozen_observation_hash_and_invalid_states() {
        let response = project_typed(WalletObservationRequest {
            schema_version: SCHEMA_VERSION,
            kind: "PROJECT_OBSERVATION_FLOAT".to_owned(),
            has_observed_value: true,
            observed_value: 1_234.567_8,
            wallet_quantum: 10_000,
            has_game_day: true,
            game_day: 12_345,
            game_date: "218-3-14".to_owned(),
            unavailable_issue: String::new(),
        });
        assert_eq!(response.observation_status, "OBSERVED");
        assert_eq!(
            response.source_hash,
            "a26e111dde34332baa85bdde77c1363028c02da31b13df2e0ef690dda0b548de"
        );
        let negative = project_typed(WalletObservationRequest {
            schema_version: SCHEMA_VERSION,
            kind: "PROJECT_OBSERVATION_FLOAT".to_owned(),
            has_observed_value: true,
            observed_value: -1.0,
            wallet_quantum: 10_000,
            has_game_day: true,
            game_day: 12_345,
            game_date: "218-3-14".to_owned(),
            unavailable_issue: String::new(),
        });
        assert_eq!(negative.observation_status, "INVALID");
        assert_eq!(negative.observation_issue, "NEGATIVE");
    }

    #[test]
    fn projects_unavailable_observation_hash() {
        let response = project_typed(WalletObservationRequest {
            schema_version: SCHEMA_VERSION,
            kind: "PROJECT_OBSERVATION_UNAVAILABLE".to_owned(),
            has_observed_value: false,
            observed_value: 0.0,
            wallet_quantum: 10_000,
            has_game_day: true,
            game_day: 12_345,
            game_date: "218-3-14".to_owned(),
            unavailable_issue: "WALLET_UNAVAILABLE".to_owned(),
        });
        assert_eq!(response.observation_status, "UNAVAILABLE");
        assert_eq!(
            response.source_hash,
            "b3d40c8510e805e796c8d6654b9d332d8f766c6ce06e59f86986cd9d75d01262"
        );
    }

    #[test]
    fn source_hash_matches_frozen_java_for_invalid_and_unavailable_variants() {
        let invalid_cases = [
            (
                -1.0_f32,
                "NEGATIVE",
                "f929ccfd49a96ae20eeb3af7ea699deabc52ceab6b346d739edf2f37b6945102",
            ),
            (
                f32::NAN,
                "NON_FINITE",
                "74deb87445d204730f09173de74f77fe82d44e3f10c4613a81c13c9f7a49b860",
            ),
            (
                f32::MAX,
                "OUT_OF_RANGE",
                "a63c4f986055178d5d00442b72b9a32e7fdf0eb7031d6cdbccbdb64ffa61f2a4",
            ),
        ];
        for (value, issue, expected_hash) in invalid_cases {
            let response = project_typed(WalletObservationRequest {
                schema_version: SCHEMA_VERSION,
                kind: "PROJECT_OBSERVATION_FLOAT".to_owned(),
                has_observed_value: true,
                observed_value: value,
                wallet_quantum: 10_000,
                has_game_day: true,
                game_day: 12_345,
                game_date: "218-3-14".to_owned(),
                unavailable_issue: String::new(),
            });
            assert_eq!(response.observation_issue, issue);
            assert_eq!(response.source_hash, expected_hash);
        }
        let unavailable_cases = [
            (
                "FRACTIONAL_CREDITS",
                true,
                78_553,
                "218-3-14",
                "adcde9bbfcc4bdd8f72347d235a41c7c516039657e6bc4ab8dedba2daff6f6ee",
            ),
            (
                "CREDIT_LIMIT_EXCEEDED",
                true,
                78_553,
                "218-3-14",
                "d6d466da95005076bf93fda123f6cf4a35a249625fd17d384edce2de13640e08",
            ),
            (
                "CLOCK_UNAVAILABLE",
                false,
                0,
                "",
                "6d22f1606bbd8762a20dae697137d119a6290918e79fc982e5e39d71a0cdb2b9",
            ),
            (
                "CLOCK_UNAVAILABLE",
                true,
                12_345,
                "",
                "21f49aabcae10ee96fb5f43d1c917b1454966b22a13abf037455fb6a63d5e0ae",
            ),
            (
                "CLOCK_UNAVAILABLE",
                false,
                0,
                "218-3-14",
                "8d588f5c2cac9c0978c7e68c5b4f64b04615e0c7f0e19de97fe69a4b3036a2c6",
            ),
        ];
        for (issue, has_day, day, date, expected_hash) in unavailable_cases {
            let response = project_typed(WalletObservationRequest {
                schema_version: SCHEMA_VERSION,
                kind: "PROJECT_OBSERVATION_UNAVAILABLE".to_owned(),
                has_observed_value: false,
                observed_value: 0.0,
                wallet_quantum: 10_000,
                has_game_day: has_day,
                game_day: day,
                game_date: date.to_owned(),
                unavailable_issue: issue.to_owned(),
            });
            assert_eq!(response.source_hash, expected_hash);
        }
    }
}
