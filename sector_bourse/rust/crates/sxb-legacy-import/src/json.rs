//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-import/src/json.rs
//! Crate：sxb-legacy-import
//!
//! 职责：
//!   通过 `serde_json` 校验 RFC 8259 文本，并在每个对象层拒绝重复键，保存有序值和精确十进制数。
//!
//! 边界与不变量：
//!   不把数字转换为二进制浮点；数字 token、嵌套深度和十进制 scale 均有固定上限。
//!
//! 已知风险：
//!   错误文本由 `serde_json` 诊断格式决定，稳定契约是原因码、路径和接受/拒绝结果。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use serde::de::{self, DeserializeSeed, MapAccess, SeqAccess, Visitor};
use serde_json::value::RawValue;
use std::collections::HashSet;
use std::fmt::{Display, Formatter};

const MAX_DEPTH: usize = 128;
const MAX_NUMBER_TOKEN_LENGTH: usize = 4096;
const MAX_ABSOLUTE_SCALE: i64 = 10_000;
const DUPLICATE_MARKER: &str = "__sxb_duplicate_object_key__:";

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum JsonValue {
    Null,
    Bool(bool),
    Number(Decimal),
    String(String),
    Array(Vec<JsonValue>),
    Object(JsonObject),
}

impl JsonValue {
    pub(crate) fn as_object(&self) -> Option<&JsonObject> {
        match self {
            Self::Object(value) => Some(value),
            _ => None,
        }
    }

    pub(crate) fn as_array(&self) -> Option<&[JsonValue]> {
        match self {
            Self::Array(value) => Some(value),
            _ => None,
        }
    }

    pub(crate) fn as_str(&self) -> Option<&str> {
        match self {
            Self::String(value) => Some(value),
            _ => None,
        }
    }

    pub(crate) fn as_decimal(&self) -> Option<&Decimal> {
        match self {
            Self::Number(value) => Some(value),
            _ => None,
        }
    }

    pub(crate) fn as_bool(&self) -> Option<bool> {
        match self {
            Self::Bool(value) => Some(*value),
            _ => None,
        }
    }
}

#[derive(Clone, Debug, Default, Eq, PartialEq)]
pub(crate) struct JsonObject {
    members: Vec<(String, JsonValue)>,
}

impl JsonObject {
    pub(crate) fn get(&self, key: &str) -> Option<&JsonValue> {
        self.members
            .iter()
            .find_map(|(name, value)| (name == key).then_some(value))
    }

    pub(crate) fn contains_key(&self, key: &str) -> bool {
        self.members.iter().any(|(name, _)| name == key)
    }

    pub(crate) fn iter(&self) -> impl Iterator<Item = (&str, &JsonValue)> {
        self.members
            .iter()
            .map(|(key, value)| (key.as_str(), value))
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct Decimal {
    canonical: String,
}

impl Decimal {
    fn from_validated_token(token: &str) -> Result<Self, StrictJsonError> {
        if token.len() > MAX_NUMBER_TOKEN_LENGTH {
            return Err(StrictJsonError::syntax(
                "number token exceeds supported length",
            ));
        }
        let (negative, unsigned) = token
            .strip_prefix('-')
            .map_or((false, token), |value| (true, value));
        let (mantissa, exponent_text) = unsigned
            .split_once('e')
            .or_else(|| unsigned.split_once('E'))
            .map_or((unsigned, None), |(mantissa, exponent)| {
                (mantissa, Some(exponent))
            });
        let exponent = match exponent_text {
            Some(value) => parse_exponent(value)?,
            None => 0,
        };
        let (integer, fraction) = mantissa.split_once('.').unwrap_or((mantissa, ""));
        let fraction_length = i64::try_from(fraction.len())
            .map_err(|_| StrictJsonError::syntax("number scale exceeds supported range"))?;
        let mut scale = fraction_length
            .checked_sub(exponent)
            .ok_or_else(|| StrictJsonError::syntax("number scale exceeds supported range"))?;
        if !(-MAX_ABSOLUTE_SCALE..=MAX_ABSOLUTE_SCALE).contains(&scale) {
            return Err(StrictJsonError::syntax(
                "number scale exceeds supported range",
            ));
        }

        let combined = format!("{integer}{fraction}");
        let Some(first_nonzero) = combined.find(|character| character != '0') else {
            return Ok(Self {
                canonical: "0".to_owned(),
            });
        };
        let mut digits = combined[first_nonzero..].to_owned();
        while digits.ends_with('0') {
            digits.pop();
            scale = scale
                .checked_sub(1)
                .ok_or_else(|| StrictJsonError::syntax("number scale exceeds supported range"))?;
        }

        let mut canonical = String::new();
        if negative {
            canonical.push('-');
        }
        if scale <= 0 {
            canonical.push_str(&digits);
            let zeros = scale
                .checked_neg()
                .and_then(|value| usize::try_from(value).ok())
                .ok_or_else(|| StrictJsonError::syntax("number scale exceeds supported range"))?;
            canonical.extend(std::iter::repeat_n('0', zeros));
        } else {
            let scale = usize::try_from(scale)
                .map_err(|_| StrictJsonError::syntax("number scale exceeds supported range"))?;
            if digits.len() > scale {
                let split = digits.len().checked_sub(scale).ok_or_else(|| {
                    StrictJsonError::syntax("number scale exceeds supported range")
                })?;
                canonical.push_str(&digits[..split]);
                canonical.push('.');
                canonical.push_str(&digits[split..]);
            } else {
                canonical.push_str("0.");
                let zeros = scale.checked_sub(digits.len()).ok_or_else(|| {
                    StrictJsonError::syntax("number scale exceeds supported range")
                })?;
                canonical.extend(std::iter::repeat_n('0', zeros));
                canonical.push_str(&digits);
            }
        }
        Ok(Self { canonical })
    }

    pub(crate) fn canonical(&self) -> &str {
        &self.canonical
    }

    pub(crate) fn is_negative(&self) -> bool {
        self.canonical.starts_with('-')
    }

    pub(crate) fn is_unit_interval(&self) -> bool {
        if self.is_negative() {
            return false;
        }
        match self.canonical.split_once('.') {
            Some((integer, _)) => integer == "0",
            None => self.canonical == "0" || self.canonical == "1",
        }
    }

    pub(crate) fn exact_i32(&self) -> Option<i32> {
        if self.canonical.contains('.') {
            return None;
        }
        self.canonical.parse::<i32>().ok()
    }

    pub(crate) fn exact_i64(&self) -> Option<i64> {
        if self.canonical.contains('.') {
            return None;
        }
        self.canonical.parse::<i64>().ok()
    }
}

fn parse_exponent(value: &str) -> Result<i64, StrictJsonError> {
    let (negative, digits) = value
        .strip_prefix('-')
        .map_or((false, value), |rest| (true, rest));
    let digits = digits.strip_prefix('+').unwrap_or(digits);
    let significant = digits.trim_start_matches('0');
    if significant.is_empty() {
        return Ok(0);
    }
    if significant.len() > 18 {
        return Err(StrictJsonError::syntax(
            "number scale exceeds supported range",
        ));
    }
    let magnitude = significant
        .parse::<i64>()
        .map_err(|_| StrictJsonError::syntax("number scale exceeds supported range"))?;
    if negative {
        magnitude
            .checked_neg()
            .ok_or_else(|| StrictJsonError::syntax("number scale exceeds supported range"))
    } else {
        Ok(magnitude)
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct StrictJsonError {
    message: String,
    duplicate_key: bool,
}

impl StrictJsonError {
    fn syntax(message: impl Into<String>) -> Self {
        Self {
            message: message.into(),
            duplicate_key: false,
        }
    }

    fn duplicate_key(key: &str) -> Self {
        Self {
            message: format!("duplicate object key \"{key}\""),
            duplicate_key: true,
        }
    }

    fn from_serde(error: serde_json::Error) -> Self {
        let text = error.to_string();
        let duplicate_key = text.contains(DUPLICATE_MARKER);
        Self {
            message: text.replace(DUPLICATE_MARKER, ""),
            duplicate_key,
        }
    }

    pub(crate) fn message(&self) -> &str {
        &self.message
    }

    pub(crate) fn is_duplicate_key(&self) -> bool {
        self.duplicate_key
    }

    fn into_de_error<E: de::Error>(self) -> E {
        if self.duplicate_key {
            E::custom(format!("{DUPLICATE_MARKER}{}", self.message))
        } else {
            E::custom(self.message)
        }
    }
}

impl Display for StrictJsonError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.message)
    }
}

impl std::error::Error for StrictJsonError {}

pub(crate) fn parse_object(source: &str) -> Result<JsonObject, StrictJsonError> {
    let trimmed = source.trim_start_matches(is_json_whitespace);
    if !trimmed.starts_with('{') {
        return Err(StrictJsonError::syntax("root value must be a JSON object"));
    }
    parse_object_value(trimmed, 1)
}

fn parse_value(raw: &str, depth: usize) -> Result<JsonValue, StrictJsonError> {
    if depth > MAX_DEPTH {
        return Err(StrictJsonError::syntax(format!(
            "JSON nesting exceeds {MAX_DEPTH} levels"
        )));
    }
    let value = raw.trim_matches(is_json_whitespace);
    let first = value
        .chars()
        .next()
        .ok_or_else(|| StrictJsonError::syntax("expected a JSON value"))?;
    match first {
        '{' => parse_object_value(value, depth.saturating_add(1)).map(JsonValue::Object),
        '[' => parse_array_value(value, depth.saturating_add(1)).map(JsonValue::Array),
        '"' => serde_json::from_str::<String>(value)
            .map(JsonValue::String)
            .map_err(StrictJsonError::from_serde),
        't' => Ok(JsonValue::Bool(true)),
        'f' => Ok(JsonValue::Bool(false)),
        'n' => Ok(JsonValue::Null),
        '-' | '0'..='9' => Decimal::from_validated_token(value).map(JsonValue::Number),
        _ => Err(StrictJsonError::syntax(
            "unexpected character while reading a JSON value",
        )),
    }
}

fn is_json_whitespace(character: char) -> bool {
    matches!(character, ' ' | '\t' | '\n' | '\r')
}

struct ObjectSeed {
    child_depth: usize,
}

impl<'de> DeserializeSeed<'de> for ObjectSeed {
    type Value = JsonObject;

    fn deserialize<D>(self, deserializer: D) -> Result<Self::Value, D::Error>
    where
        D: de::Deserializer<'de>,
    {
        deserializer.deserialize_map(ObjectVisitor {
            child_depth: self.child_depth,
        })
    }
}

struct ObjectVisitor {
    child_depth: usize,
}

impl<'de> Visitor<'de> for ObjectVisitor {
    type Value = JsonObject;

    fn expecting(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str("a JSON object")
    }

    fn visit_map<A>(self, mut map: A) -> Result<Self::Value, A::Error>
    where
        A: MapAccess<'de>,
    {
        let mut seen = HashSet::new();
        let mut members = Vec::new();
        while let Some(key) = map.next_key::<String>()? {
            if !seen.insert(key.clone()) {
                return Err(StrictJsonError::duplicate_key(&key).into_de_error());
            }
            let raw = map.next_value::<Box<RawValue>>()?;
            let value =
                parse_value(raw.get(), self.child_depth).map_err(StrictJsonError::into_de_error)?;
            members.push((key, value));
        }
        Ok(JsonObject { members })
    }
}

struct ArraySeed {
    child_depth: usize,
}

impl<'de> DeserializeSeed<'de> for ArraySeed {
    type Value = Vec<JsonValue>;

    fn deserialize<D>(self, deserializer: D) -> Result<Self::Value, D::Error>
    where
        D: de::Deserializer<'de>,
    {
        deserializer.deserialize_seq(ArrayVisitor {
            child_depth: self.child_depth,
        })
    }
}

struct ArrayVisitor {
    child_depth: usize,
}

impl<'de> Visitor<'de> for ArrayVisitor {
    type Value = Vec<JsonValue>;

    fn expecting(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str("a JSON array")
    }

    fn visit_seq<A>(self, mut sequence: A) -> Result<Self::Value, A::Error>
    where
        A: SeqAccess<'de>,
    {
        let mut values = Vec::new();
        while let Some(raw) = sequence.next_element::<Box<RawValue>>()? {
            values.push(
                parse_value(raw.get(), self.child_depth).map_err(StrictJsonError::into_de_error)?,
            );
        }
        Ok(values)
    }
}

fn parse_object_value(raw: &str, child_depth: usize) -> Result<JsonObject, StrictJsonError> {
    let mut deserializer = serde_json::Deserializer::from_str(raw);
    let object = ObjectSeed { child_depth }
        .deserialize(&mut deserializer)
        .map_err(StrictJsonError::from_serde)?;
    deserializer.end().map_err(StrictJsonError::from_serde)?;
    Ok(object)
}

fn parse_array_value(raw: &str, child_depth: usize) -> Result<Vec<JsonValue>, StrictJsonError> {
    let mut deserializer = serde_json::Deserializer::from_str(raw);
    let array = ArraySeed { child_depth }
        .deserialize(&mut deserializer)
        .map_err(StrictJsonError::from_serde)?;
    deserializer.end().map_err(StrictJsonError::from_serde)?;
    Ok(array)
}

#[cfg(test)]
mod tests {
    use super::*;

    type TestResult = Result<(), Box<dyn std::error::Error>>;

    fn number(token: &str) -> Result<String, StrictJsonError> {
        Decimal::from_validated_token(token).map(|value| value.canonical().to_owned())
    }

    #[test]
    fn decimal_normalization_is_exact_and_plain() -> TestResult {
        assert_eq!(number("1234.500")?, "1234.5");
        assert_eq!(number("-0.000")?, "0");
        assert_eq!(number("1e3")?, "1000");
        assert_eq!(number("1.2300e-2")?, "0.0123");
        assert_eq!(
            number("0.1000000000000000000001")?,
            "0.1000000000000000000001"
        );
        assert!(number("1e10001").is_err());
        assert!(number("1e-10001").is_err());
        Ok(())
    }

    #[test]
    fn decimal_integer_and_unit_interval_checks_are_exact() -> TestResult {
        let one = Decimal::from_validated_token("1.000")?;
        assert_eq!(one.exact_i32(), Some(1));
        assert_eq!(one.exact_i64(), Some(1));
        assert!(one.is_unit_interval());

        let over = Decimal::from_validated_token("1.0001")?;
        assert_eq!(over.exact_i32(), None);
        assert!(!over.is_unit_interval());

        let fractional = Decimal::from_validated_token("0.999")?;
        assert!(fractional.is_unit_interval());
        Ok(())
    }
}
