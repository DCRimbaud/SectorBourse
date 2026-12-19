//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-import/src/tests.rs
//! Crate：sxb-legacy-import
//!
//! 职责：
//!   固定严格 JSON 解析器的 RFC 8259、重复键、精确数字、深度和 Unicode 拒绝边界。
//!
//! 边界与不变量：
//!   测试只读取内存文本，不依赖文件、游戏、终端或持久化状态。
//!
//! 已知风险：
//!   `serde_json` 的错误文本可能随依赖版本变化，因此断言使用接受/拒绝结果和重复键分类。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use crate::json::{parse_object, JsonValue};
use crate::model::LegacyFounderPendingOffer;

type TestResult = Result<(), Box<dyn std::error::Error>>;

#[test]
fn parses_exact_numbers_and_nested_values_without_binary_float() -> TestResult {
    let root = parse_object("{\"decimal\":12.3400,\"integer\":-7,\"array\":[true,false,null]}")?;
    assert_eq!(
        root.get("decimal")
            .and_then(JsonValue::as_decimal)
            .map(|value| value.canonical()),
        Some("12.34")
    );
    assert_eq!(
        root.get("integer")
            .and_then(JsonValue::as_decimal)
            .and_then(|value| value.exact_i64()),
        Some(-7)
    );
    let array = root
        .get("array")
        .and_then(JsonValue::as_array)
        .ok_or("missing array")?;
    assert_eq!(array[0].as_bool(), Some(true));
    assert_eq!(array[1].as_bool(), Some(false));
    assert!(matches!(array[2], JsonValue::Null));
    Ok(())
}

#[test]
fn rejects_duplicate_keys_at_every_object_level() -> TestResult {
    for source in [
        "{\"a\":1,\"a\":2}",
        "{\"a\":1,\"a\":}",
        "{\"outer\":{\"x\":1,\"x\":2}}",
        "{\"outer\":[{\"x\":1,\"x\":2}]}",
        "{\"\\u0061\":1,\"a\":2}",
    ] {
        let error = match parse_object(source) {
            Ok(_) => return Err(format!("duplicate source was accepted: {source}").into()),
            Err(error) => error,
        };
        assert!(error.is_duplicate_key(), "{source}: {error}");
    }
    Ok(())
}

#[test]
fn rejects_non_finite_literals_and_non_strict_number_forms() {
    for source in [
        "{\"value\":NaN}",
        "{\"value\":Infinity}",
        "{\"value\":-Infinity}",
        "{\"value\":01}",
        "{\"value\":1.}",
        "{\"value\":1e}",
        "{\"value\":1e999999999}",
        "{\"value\":1e-10001}",
    ] {
        assert!(parse_object(source).is_err(), "{source}");
    }
}

#[test]
fn rejects_truncation_trailing_commas_trailing_content_and_non_object_roots() {
    for source in [
        "{\"value\":[1,2",
        "{\"value\":[1,2,]}",
        "{\"value\":{\"nested\":1,}}",
        "{\"value\":1} trailing",
        "[]",
        "null",
        "",
    ] {
        assert!(parse_object(source).is_err(), "{source}");
    }
}

#[test]
fn decodes_chinese_newlines_and_escaped_surrogate_pairs() -> TestResult {
    let root = parse_object("{\"text\":\"中文\\n\\uD83D\\uDE80\",\"emoji\":\"🚀\"}")?;
    let text = root
        .get("text")
        .and_then(JsonValue::as_str)
        .ok_or("missing text")?;
    let emoji = root
        .get("emoji")
        .and_then(JsonValue::as_str)
        .ok_or("missing emoji")?;
    assert_eq!(text, "中文\n🚀");
    assert_eq!(emoji, "🚀");
    assert_eq!(text.encode_utf16().count(), 5);
    Ok(())
}

#[test]
fn rejects_unpaired_surrogates_raw_controls_and_non_ascii_escapes() {
    for source in [
        "{\"value\":\"\\uD83D\"}",
        "{\"value\":\"\\uDE80\"}",
        "{\"value\":\"\\u１２３４\"}",
        "{\"value\":\"line\nbreak\"}",
    ] {
        assert!(parse_object(source).is_err(), "{source}");
    }
}

#[test]
fn enforces_nesting_and_number_token_limits() {
    let mut nested = String::new();
    for _ in 0..130 {
        nested.push('[');
    }
    nested.push('0');
    for _ in 0..130 {
        nested.push(']');
    }
    assert!(parse_object(&format!("{{\"value\":{nested}}}")).is_err());

    let oversized = format!("{{\"value\":1{}}}", "0".repeat(4096));
    assert!(parse_object(&oversized).is_err());
}

#[test]
fn accepts_exact_depth_boundary_and_rejects_the_next_value() {
    let nested = |count: usize, leaf: &str| {
        let mut text = String::new();
        for _ in 0..count {
            text.push('[');
        }
        text.push_str(leaf);
        for _ in 0..count {
            text.push(']');
        }
        format!("{{\"value\":{text}}}")
    };
    assert!(parse_object(&nested(127, "0")).is_ok());
    assert!(parse_object(&nested(128, "0")).is_err());
    assert!(parse_object(&nested(128, "")).is_ok());
}

#[test]
fn preserves_exact_decimal_precision_and_plain_form() -> TestResult {
    let root =
        parse_object("{\"tiny\":0.1000000000000000000001,\"exponent\":1.2300e2,\"negzero\":-0.0}")?;
    assert_eq!(
        root.get("tiny")
            .and_then(JsonValue::as_decimal)
            .map(|value| value.canonical()),
        Some("0.1000000000000000000001")
    );
    assert_eq!(
        root.get("exponent")
            .and_then(JsonValue::as_decimal)
            .map(|value| value.canonical()),
        Some("123")
    );
    assert_eq!(
        root.get("negzero")
            .and_then(JsonValue::as_decimal)
            .map(|value| value.canonical()),
        Some("0")
    );
    Ok(())
}

#[test]
fn pending_offer_constructor_rejects_negative_days() {
    let create = |applied_day, list_day| {
        LegacyFounderPendingOffer::new(
            "company:aurora".to_owned(),
            Some("energy".to_owned()),
            "0.25".to_owned(),
            1_000_000,
            250_000,
            "24.5".to_owned(),
            "20".to_owned(),
            "5000000".to_owned(),
            "250000".to_owned(),
            "4750000".to_owned(),
            applied_day,
            list_day,
        )
    };
    assert!(create(-1, 0).is_err());
    assert!(create(0, i32::MIN).is_err());
}
