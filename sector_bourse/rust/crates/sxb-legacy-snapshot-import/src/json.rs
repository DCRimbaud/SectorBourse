//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/json.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   为旧持久化文档提供严格 JSON 解析，拒绝重复键、浮点、非法控制字符、未配对代理项和截断。
//!
//! 边界与不变量：
//!   解析结果保留对象成员顺序，但不执行业务默认值填充；任何语法或规范错误都不返回部分对象。
//!
//! 已知风险：
//!   输入规模不做人为总字符上限，只限制递归深度并受当前内存约束。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use serde::de::{self, DeserializeSeed, MapAccess, SeqAccess, Visitor};
use serde_json::value::RawValue;
use std::collections::HashSet;
use std::fmt::{Display, Formatter};

const MAX_DEPTH: usize = 128;
const DUPLICATE_MARKER: &str = "__sxb_legacy_duplicate_object_key__:";

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum JsonValue {
    Null,
    Bool(bool),
    Integer(i64),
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

    pub(crate) fn as_object_mut(&mut self) -> Option<&mut JsonObject> {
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

    pub(crate) fn as_i64(&self) -> Option<i64> {
        match self {
            Self::Integer(value) => Some(*value),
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
    pub(crate) members: Vec<(String, JsonValue)>,
}

impl JsonObject {
    pub(crate) fn to_json_text(&self) -> String {
        JsonValue::Object(self.clone()).to_json_text()
    }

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

    pub(crate) fn insert(&mut self, key: impl Into<String>, value: JsonValue) {
        let key = key.into();
        if let Some((_, existing)) = self
            .members
            .iter_mut()
            .find(|(existing_key, _)| existing_key == &key)
        {
            *existing = value;
        } else {
            self.members.push((key, value));
        }
    }

    pub(crate) fn insert_after(
        &mut self,
        after: &str,
        key: impl Into<String>,
        value: JsonValue,
    ) -> bool {
        let Some(index) = self
            .members
            .iter()
            .position(|(existing_key, _)| existing_key == after)
        else {
            return false;
        };
        self.members
            .insert(index.saturating_add(1), (key.into(), value));
        true
    }

    pub(crate) fn position(&self, key: &str) -> Option<usize> {
        self.members
            .iter()
            .position(|(existing_key, _)| existing_key == key)
    }

    pub(crate) fn remove(&mut self, key: &str) -> Option<JsonValue> {
        self.position(key).map(|index| self.members.remove(index).1)
    }
}

impl JsonValue {
    pub(crate) fn to_json_text(&self) -> String {
        let mut output = String::new();
        append_json_text(self, &mut output);
        output
    }
}

pub(crate) fn append_json_text(value: &JsonValue, output: &mut String) {
    match value {
        JsonValue::Null => output.push_str("null"),
        JsonValue::Bool(true) => output.push_str("true"),
        JsonValue::Bool(false) => output.push_str("false"),
        JsonValue::Integer(value) => output.push_str(&value.to_string()),
        JsonValue::String(value) => crate::encoding::append_json_string(output, value),
        JsonValue::Array(values) => {
            output.push('[');
            for (index, value) in values.iter().enumerate() {
                if index > 0 {
                    output.push(',');
                }
                append_json_text(value, output);
            }
            output.push(']');
        }
        JsonValue::Object(object) => {
            output.push('{');
            for (index, (key, value)) in object.members.iter().enumerate() {
                if index > 0 {
                    output.push(',');
                }
                crate::encoding::append_json_string(output, key);
                output.push(':');
                append_json_text(value, output);
            }
            output.push('}');
        }
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct StrictJsonError {
    message: String,
    duplicate_key: bool,
    truncated: bool,
}

impl StrictJsonError {
    fn syntax(message: impl Into<String>) -> Self {
        Self {
            message: message.into(),
            duplicate_key: false,
            truncated: false,
        }
    }

    fn duplicate_key(key: &str) -> Self {
        Self {
            message: format!("duplicate object key \"{key}\""),
            duplicate_key: true,
            truncated: false,
        }
    }

    fn from_serde(error: serde_json::Error) -> Self {
        let text = error.to_string();
        let duplicate_key = text.contains(DUPLICATE_MARKER);
        let truncated = text.contains("EOF while parsing");
        Self {
            message: text.replace(DUPLICATE_MARKER, ""),
            duplicate_key,
            truncated,
        }
    }

    pub(crate) fn message(&self) -> &str {
        &self.message
    }

    pub(crate) fn is_duplicate_key(&self) -> bool {
        self.duplicate_key
    }

    pub(crate) fn is_truncated(&self) -> bool {
        self.truncated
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

pub(crate) fn parse_document(source: &str) -> Result<JsonValue, StrictJsonError> {
    let trimmed = source.trim_matches(is_json_whitespace);
    let first = trimmed
        .chars()
        .next()
        .ok_or_else(|| StrictJsonError::syntax("expected a JSON value"))?;
    match first {
        '{' => parse_object_value(trimmed, 1).map(JsonValue::Object),
        '[' => parse_array_value(trimmed, 1).map(JsonValue::Array),
        '"' => {
            let parsed =
                serde_json::from_str::<String>(trimmed).map_err(StrictJsonError::from_serde)?;
            reject_control_characters(&parsed)?;
            Ok(JsonValue::String(parsed))
        }
        't' if trimmed == "true" => Ok(JsonValue::Bool(true)),
        'f' if trimmed == "false" => Ok(JsonValue::Bool(false)),
        'n' if trimmed == "null" => Ok(JsonValue::Null),
        '-' | '0'..='9' => parse_integer(trimmed).map(JsonValue::Integer),
        _ => Err(StrictJsonError::syntax("invalid JSON document")),
    }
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
        '"' => {
            let parsed =
                serde_json::from_str::<String>(value).map_err(StrictJsonError::from_serde)?;
            reject_control_characters(&parsed)?;
            Ok(JsonValue::String(parsed))
        }
        't' => expect_literal(value, "true", JsonValue::Bool(true)),
        'f' => expect_literal(value, "false", JsonValue::Bool(false)),
        'n' => expect_literal(value, "null", JsonValue::Null),
        '-' | '0'..='9' => parse_integer(value).map(JsonValue::Integer),
        _ => Err(StrictJsonError::syntax(
            "unexpected character while reading a JSON value",
        )),
    }
}

fn expect_literal(
    value: &str,
    literal: &str,
    parsed: JsonValue,
) -> Result<JsonValue, StrictJsonError> {
    if value == literal {
        Ok(parsed)
    } else {
        Err(StrictJsonError::syntax("invalid JSON literal"))
    }
}

fn parse_integer(value: &str) -> Result<i64, StrictJsonError> {
    if value.bytes().any(|byte| matches!(byte, b'.' | b'e' | b'E')) {
        return Err(StrictJsonError::syntax(
            "canonical persistence documents require integer numbers",
        ));
    }
    value
        .parse::<i64>()
        .map_err(|_| StrictJsonError::syntax("integer is outside signed 64-bit range"))
}

fn reject_control_characters(value: &str) -> Result<(), StrictJsonError> {
    if value.chars().any(char::is_control) {
        return Err(StrictJsonError::syntax(
            "JSON string contains a control character",
        ));
    }
    Ok(())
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
            reject_control_characters(&key).map_err(StrictJsonError::into_de_error)?;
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

    #[test]
    fn rejects_duplicate_keys_and_non_integer_numbers() {
        assert!(parse_object(r#"{"a":1,"a":2}"#)
            .err()
            .is_some_and(|error| error.is_duplicate_key()));
        assert!(parse_object(r#"{"a":1.5}"#).is_err());
        assert!(parse_object(r#"{"a":1e3}"#).is_err());
    }

    #[test]
    fn rejects_escaped_and_raw_control_characters() {
        assert!(parse_object("{\"a\":\"line\\nfeed\"}").is_err());
        assert!(parse_object("{\"a\":\"bad\u{0001}\"}").is_err());
        assert!(parse_object("{\"a\":\n1}").is_ok());
    }
}
