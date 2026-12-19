//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/legacy_json.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   为旧版 MARKET/ACCOUNTS/JOURNAL 只读解码提供保序 JSON、同代账本事务索引、路径差量恢复与事务引用变换。
//!
//! 边界与不变量：
//!   只操作内存 JSON；所有未知字段、失配引用、非规范路径和丢失顺序都显式失败，不补默认值。
//!
//! 已知风险：
//!   该模块只实现旧持久化载体的可逆结构变换，不替代既有领域对象的业务闭包校验。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use crate::encoding::{decompress_stored, hash_text, raw_sha256_bytes};
use crate::json::{parse_object, JsonObject, JsonValue};
use std::collections::{BTreeMap, BTreeSet};
use sxb_ledger::{encode_transaction_json, LedgerSnapshot};

pub(crate) fn exact_keys(object: &JsonObject, expected: &[&str]) -> Result<(), String> {
    if object.members.len() != expected.len() {
        return Err(format!(
            "object keys differ: expected {expected:?}, actual {:?}",
            key_names(object)
        ));
    }
    ordered_keys(object, expected)
}

pub(crate) fn ordered_keys(object: &JsonObject, expected: &[&str]) -> Result<(), String> {
    let actual = key_names(object);
    if actual != expected {
        return Err(format!(
            "object key order differs: expected {expected:?}, actual {actual:?}"
        ));
    }
    Ok(())
}

pub(crate) fn key_names(object: &JsonObject) -> Vec<&str> {
    object.members.iter().map(|(key, _)| key.as_str()).collect()
}

pub(crate) fn expand_compact_envelope(
    source: &str,
    expected_outer_version: u32,
    expected_inner_version: u32,
    hash_key: &str,
) -> Result<String, String> {
    let object = parse_object(source)
        .map_err(|error| format!("compact envelope JSON decoding failed: {error}"))?;
    let expected_keys = [
        "schema_version",
        "canonical_encoding_version",
        "payload_codec",
        "expanded_java_chars",
        "payload_java_chars",
        "expanded_sha256",
        "payload_sha256",
        hash_key,
        "payload",
    ];
    exact_keys(&object, &expected_keys)?;
    if JsonValue::Object(object.clone()).to_json_text() != source {
        return Err("compact envelope is not exact canonical JSON".to_owned());
    }
    if required_i64(&object, "schema_version")? != 1 {
        return Err("compact envelope schema_version mismatch".to_owned());
    }
    if required_i64(&object, "canonical_encoding_version")? != i64::from(expected_outer_version) {
        return Err("compact envelope canonical_encoding_version mismatch".to_owned());
    }
    let codec = required_string(&object, "payload_codec")?;
    let payload = required_string(&object, "payload")?;
    let payload_chars = required_i64(&object, "payload_java_chars")?;
    let expanded_chars = required_i64(&object, "expanded_java_chars")?;
    if payload_chars <= 0 || expanded_chars <= 0 {
        return Err("compact envelope lengths must be positive".to_owned());
    }
    if usize::try_from(payload_chars).ok() != Some(payload.encode_utf16().count()) {
        return Err("compact payload_java_chars mismatch".to_owned());
    }
    if required_string(&object, "payload_sha256")? != hash_text(payload) {
        return Err("compact payload_sha256 mismatch".to_owned());
    }
    let (expanded, decoded_codec) = decompress_stored(payload)
        .map_err(|error| format!("compact payload decompression failed: {error:?}"))?;
    if decoded_codec != codec {
        return Err("compact payload_codec mismatch".to_owned());
    }
    if usize::try_from(expanded_chars).ok() != Some(expanded.encode_utf16().count()) {
        return Err("compact expanded_java_chars mismatch".to_owned());
    }
    if required_string(&object, "expanded_sha256")? != hash_text(&expanded) {
        return Err("compact expanded_sha256 mismatch".to_owned());
    }
    let expanded_object = parse_object(&expanded)
        .map_err(|error| format!("compact expanded JSON decoding failed: {error}"))?;
    if required_i64(&expanded_object, "canonical_encoding_version")?
        != i64::from(expected_inner_version)
    {
        return Err("compact expanded canonical_encoding_version mismatch".to_owned());
    }
    Ok(expanded)
}

pub(crate) fn required_object<'a>(
    object: &'a JsonObject,
    key: &str,
) -> Result<&'a JsonObject, String> {
    object
        .get(key)
        .and_then(JsonValue::as_object)
        .ok_or_else(|| format!("{key} must be an object"))
}

pub(crate) fn required_object_mut<'a>(
    object: &'a mut JsonObject,
    key: &str,
) -> Result<&'a mut JsonObject, String> {
    object
        .members
        .iter_mut()
        .find_map(|(name, value)| (name == key).then_some(value))
        .and_then(json_object_mut)
        .ok_or_else(|| format!("{key} must be an object"))
}

pub(crate) fn required_array<'a>(
    object: &'a JsonObject,
    key: &str,
) -> Result<&'a [JsonValue], String> {
    object
        .get(key)
        .and_then(JsonValue::as_array)
        .ok_or_else(|| format!("{key} must be an array"))
}

pub(crate) fn required_array_mut<'a>(
    object: &'a mut JsonObject,
    key: &str,
) -> Result<&'a mut Vec<JsonValue>, String> {
    object
        .members
        .iter_mut()
        .find_map(|(name, value)| (name == key).then_some(value))
        .and_then(json_array_mut)
        .ok_or_else(|| format!("{key} must be an array"))
}

pub(crate) fn required_string<'a>(object: &'a JsonObject, key: &str) -> Result<&'a str, String> {
    object
        .get(key)
        .and_then(JsonValue::as_str)
        .ok_or_else(|| format!("{key} must be a string"))
}

pub(crate) fn required_i64(object: &JsonObject, key: &str) -> Result<i64, String> {
    object
        .get(key)
        .and_then(JsonValue::as_i64)
        .ok_or_else(|| format!("{key} must be an integer"))
}

pub(crate) fn required_bool(object: &JsonObject, key: &str) -> Result<bool, String> {
    object
        .get(key)
        .and_then(JsonValue::as_bool)
        .ok_or_else(|| format!("{key} must be a boolean"))
}

pub(crate) fn json_object_mut(value: &mut JsonValue) -> Option<&mut JsonObject> {
    match value {
        JsonValue::Object(object) => Some(object),
        _ => None,
    }
}

fn json_array_mut(value: &mut JsonValue) -> Option<&mut Vec<JsonValue>> {
    match value {
        JsonValue::Array(values) => Some(values),
        _ => None,
    }
}

pub(crate) fn set_integer(object: &mut JsonObject, key: &str, value: i64) -> Result<(), String> {
    let Some((_, existing)) = object
        .members
        .iter_mut()
        .find(|(existing_key, _)| existing_key == key)
    else {
        return Err(format!("missing integer field {key}"));
    };
    *existing = JsonValue::Integer(value);
    Ok(())
}

pub(crate) fn decode_delta_history(value: &JsonValue) -> Result<Vec<JsonValue>, String> {
    let Some(encoded) = value.as_array() else {
        return Err("market_history must be an array".to_owned());
    };
    let Some(first) = encoded.first() else {
        return Err("market_history must not be empty".to_owned());
    };
    let Some(base_object) = first.as_object() else {
        return Err("market delta base must be an object".to_owned());
    };
    let mut current = JsonValue::Object(base_object.clone());
    let mut result = Vec::with_capacity(encoded.len());
    result.push(current.clone());
    for encoded_delta in encoded.iter().skip(1) {
        let delta = encoded_delta
            .as_object()
            .ok_or_else(|| "market delta must be an object".to_owned())?;
        exact_keys(delta, &["changes"])?;
        let changes = required_array(delta, "changes")?;
        if changes.is_empty() {
            return Err("market delta changes must not be empty".to_owned());
        }
        let mut previous_path: Option<&str> = None;
        let mut parsed_changes = Vec::with_capacity(changes.len());
        for value in changes {
            let change = value
                .as_object()
                .ok_or_else(|| "market delta change must be an object".to_owned())?;
            exact_keys(change, &["path", "value"])?;
            let path = required_string(change, "path")?;
            if let Some(previous) = previous_path {
                if previous >= path {
                    return Err("market delta changes are not strictly sorted".to_owned());
                }
            }
            previous_path = Some(path);
            let replacement = change
                .get("value")
                .ok_or_else(|| "market delta value is missing".to_owned())?;
            parsed_changes.push((path.to_owned(), replacement.clone()));
        }
        for (path, replacement) in parsed_changes {
            apply_delta_change(&mut current, &path, replacement)?;
        }
        result.push(current.clone());
    }
    Ok(result)
}

fn apply_delta_change(
    root: &mut JsonValue,
    path: &str,
    replacement: JsonValue,
) -> Result<(), String> {
    if path.is_empty() {
        if replacement.as_object().is_none() {
            return Err("market delta root replacement must be an object".to_owned());
        }
        *root = replacement;
        return Ok(());
    }
    let segments: Vec<&str> = path.split('/').collect();
    let Some((leaf, parents)) = segments.split_last() else {
        return Err("market delta path is empty".to_owned());
    };
    let mut current = root;
    for segment in parents {
        validate_path_segment(segment, path)?;
        current = match current {
            JsonValue::Object(object) => object
                .members
                .iter_mut()
                .find_map(|(key, value)| (key == segment).then_some(value))
                .ok_or_else(|| format!("market delta path is missing: {path}"))?,
            JsonValue::Array(values) => {
                let index = parse_delta_index(segment, values.len(), path)?;
                values
                    .get_mut(index)
                    .ok_or_else(|| format!("market delta array index is outside range: {path}"))?
            }
            _ => {
                return Err(format!(
                    "market delta path traverses a scalar before {segment}: {path}"
                ));
            }
        };
    }
    validate_path_segment(leaf, path)?;
    match current {
        JsonValue::Object(object) => {
            let Some((_, value)) = object.members.iter_mut().find(|(key, _)| key == leaf) else {
                return Err(format!("market delta leaf is missing: {path}"));
            };
            *value = replacement;
        }
        JsonValue::Array(values) => {
            let index = parse_delta_index(leaf, values.len(), path)?;
            let Some(value) = values.get_mut(index) else {
                return Err(format!("market delta array index is outside range: {path}"));
            };
            *value = replacement;
        }
        _ => {
            return Err(format!("market delta leaf parent is a scalar: {path}"));
        }
    }
    Ok(())
}

fn validate_path_segment(segment: &str, path: &str) -> Result<(), String> {
    if segment.is_empty()
        || segment == "."
        || segment == ".."
        || segment.contains('/')
        || is_noncanonical_numeric_segment(segment)
    {
        return Err(format!(
            "market delta path segment is not canonical: {path}"
        ));
    }
    Ok(())
}

fn is_noncanonical_numeric_segment(segment: &str) -> bool {
    segment.len() > 1
        && segment.starts_with('0')
        && segment.bytes().all(|byte| byte.is_ascii_digit())
}

fn parse_delta_index(segment: &str, size: usize, path: &str) -> Result<usize, String> {
    if segment.is_empty() || is_noncanonical_numeric_segment(segment) {
        return Err(format!("market delta array index is not canonical: {path}"));
    }
    let index = segment
        .parse::<usize>()
        .map_err(|_| format!("market delta array index is invalid: {path}"))?;
    if index >= size {
        return Err(format!("market delta array index is outside range: {path}"));
    }
    Ok(index)
}

pub(crate) fn encode_delta_history(history: &[JsonValue]) -> Result<JsonValue, String> {
    let Some(first) = history.first() else {
        return Err("market_history must not be empty".to_owned());
    };
    if first.as_object().is_none() {
        return Err("market history base must be an object".to_owned());
    }
    let mut encoded = Vec::with_capacity(history.len());
    encoded.push(first.clone());
    let mut previous = first;
    for current in history.iter().skip(1) {
        let mut changes = Vec::new();
        diff_json(previous, current, "", &mut changes)?;
        changes.sort_by(|left, right| left.0.cmp(&right.0));
        if changes.is_empty() {
            return Err("market history contains an unchanged delta".to_owned());
        }
        let encoded_changes = changes
            .into_iter()
            .map(|(path, value)| {
                JsonValue::Object(JsonObject {
                    members: vec![
                        ("path".to_owned(), JsonValue::String(path)),
                        ("value".to_owned(), value),
                    ],
                })
            })
            .collect();
        encoded.push(JsonValue::Object(JsonObject {
            members: vec![("changes".to_owned(), JsonValue::Array(encoded_changes))],
        }));
        previous = current;
    }
    Ok(JsonValue::Array(encoded))
}

fn diff_json(
    previous: &JsonValue,
    current: &JsonValue,
    path: &str,
    output: &mut Vec<(String, JsonValue)>,
) -> Result<(), String> {
    match (previous, current) {
        (JsonValue::Object(before), JsonValue::Object(after)) => {
            let before_keys: BTreeSet<&str> = before.iter().map(|(key, _)| key).collect();
            let after_keys: BTreeSet<&str> = after.iter().map(|(key, _)| key).collect();
            if before_keys != after_keys {
                output.push((path.to_owned(), current.clone()));
                return Ok(());
            }
            for key in before_keys {
                let Some(before_value) = before.get(key) else {
                    return Err("market delta object key disappeared".to_owned());
                };
                let Some(after_value) = after.get(key) else {
                    return Err("market delta object key disappeared".to_owned());
                };
                diff_json(before_value, after_value, &child_path(path, key)?, output)?;
            }
        }
        (JsonValue::Array(before), JsonValue::Array(after)) => {
            if before.len() != after.len() {
                output.push((path.to_owned(), current.clone()));
                return Ok(());
            }
            for (index, (before_value, after_value)) in before.iter().zip(after.iter()).enumerate()
            {
                diff_json(
                    before_value,
                    after_value,
                    &child_path(path, &index.to_string())?,
                    output,
                )?;
            }
        }
        _ if previous == current => {}
        _ => output.push((path.to_owned(), current.clone())),
    }
    Ok(())
}

fn child_path(path: &str, segment: &str) -> Result<String, String> {
    if segment.is_empty() || segment.contains('/') || segment == "." || segment == ".." {
        return Err("market delta path segment is not canonical".to_owned());
    }
    if path.is_empty() {
        Ok(segment.to_owned())
    } else {
        Ok(format!("{path}/{segment}"))
    }
}

#[derive(Clone, Debug, Default)]
pub(crate) struct LegacyLedgerIndex {
    transactions: BTreeMap<(String, String), LedgerIndexEntry>,
}

#[derive(Clone, Debug)]
struct LedgerIndexEntry {
    canonical_json: String,
    hash: String,
}

impl LegacyLedgerIndex {
    pub(crate) fn from_snapshot(snapshot: &LedgerSnapshot) -> Result<Self, String> {
        let mut transactions = BTreeMap::new();
        for (account_id, values) in snapshot.transactions_by_account() {
            for transaction in values {
                let canonical_json = encode_transaction_json(transaction)
                    .map_err(|error| format!("ledger transaction encoding failed: {error}"))?;
                let key = (
                    transaction.account_id().to_owned(),
                    transaction.transaction_id().to_owned(),
                );
                let entry = LedgerIndexEntry {
                    hash: raw_sha256_bytes(canonical_json.as_bytes()),
                    canonical_json,
                };
                if transactions.insert(key, entry).is_some() {
                    return Err("duplicate ledger transaction identity".to_owned());
                }
            }
            if !values.iter().all(|transaction| {
                transactions.contains_key(&(
                    transaction.account_id().to_owned(),
                    transaction.transaction_id().to_owned(),
                ))
            }) {
                return Err(format!("ledger account {account_id} index mismatch"));
            }
        }
        Ok(Self { transactions })
    }

    pub(crate) fn resolve_object(
        &self,
        account_id: &str,
        transaction_id: &str,
        expected_hash: &str,
    ) -> Result<JsonObject, String> {
        let Some(entry) = self
            .transactions
            .get(&(account_id.to_owned(), transaction_id.to_owned()))
        else {
            return Err(format!(
                "transaction reference {account_id}/{transaction_id} is missing from ledger"
            ));
        };
        if entry.hash != expected_hash {
            return Err(format!(
                "transaction reference {account_id}/{transaction_id} hash mismatch"
            ));
        }
        parse_object(&entry.canonical_json)
            .map_err(|error| format!("ledger transaction JSON decode failed: {error}"))
    }

    pub(crate) fn reference_for_object(
        &self,
        transaction: &JsonObject,
    ) -> Result<Vec<(String, JsonValue)>, String> {
        let account_id = required_string(transaction, "account_id")?;
        let transaction_id = required_string(transaction, "transaction_id")?;
        let Some(entry) = self
            .transactions
            .get(&(account_id.to_owned(), transaction_id.to_owned()))
        else {
            return Err(format!(
                "embedded transaction {account_id}/{transaction_id} is missing from ledger"
            ));
        };
        if entry.canonical_json != JsonValue::Object(transaction.clone()).to_json_text() {
            return Err(format!(
                "embedded transaction {account_id}/{transaction_id} is not canonical ledger JSON"
            ));
        }
        Ok(vec![
            (
                "transaction_account_id".to_owned(),
                JsonValue::String(account_id.to_owned()),
            ),
            (
                "transaction_id".to_owned(),
                JsonValue::String(transaction_id.to_owned()),
            ),
            (
                "transaction_hash".to_owned(),
                JsonValue::String(entry.hash.clone()),
            ),
        ])
    }
}

pub(crate) fn expand_transaction_references(
    array: &mut [JsonValue],
    ledger: &LegacyLedgerIndex,
) -> Result<(), String> {
    for value in array {
        let object = json_object_mut(value)
            .ok_or_else(|| "transaction reference container must be an object".to_owned())?;
        let position = object
            .position("transaction_account_id")
            .ok_or_else(|| "transaction_account_id is missing".to_owned())?;
        let range_end = position
            .checked_add(3)
            .ok_or_else(|| "transaction reference position overflow".to_owned())?;
        let members = object
            .members
            .get(position..range_end)
            .ok_or_else(|| "transaction reference fields are truncated".to_owned())?;
        if members.len() != 3
            || members[0].0 != "transaction_account_id"
            || members[1].0 != "transaction_id"
            || members[2].0 != "transaction_hash"
        {
            return Err("transaction reference field order is invalid".to_owned());
        }
        let Some(account_id) = members[0].1.as_str() else {
            return Err("transaction_account_id must be a string".to_owned());
        };
        let Some(transaction_id) = members[1].1.as_str() else {
            return Err("transaction_id must be a string".to_owned());
        };
        let Some(hash) = members[2].1.as_str() else {
            return Err("transaction_hash must be a string".to_owned());
        };
        let transaction = ledger.resolve_object(account_id, transaction_id, hash)?;
        object.members.splice(
            position..range_end,
            [("transaction".to_owned(), JsonValue::Object(transaction))],
        );
    }
    Ok(())
}

pub(crate) fn collapse_transaction_references(
    array: &mut [JsonValue],
    ledger: &LegacyLedgerIndex,
) -> Result<(), String> {
    for value in array {
        let object = json_object_mut(value)
            .ok_or_else(|| "transaction container must be an object".to_owned())?;
        let position = object
            .position("transaction")
            .ok_or_else(|| "embedded transaction is missing".to_owned())?;
        let transaction = match &object.members[position].1 {
            JsonValue::Object(transaction) => transaction,
            _ => return Err("embedded transaction must be an object".to_owned()),
        };
        let reference = ledger.reference_for_object(transaction)?;
        object.members.splice(position..=position, reference);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::decode_delta_history;
    use crate::json::parse_object;

    #[test]
    fn delta_history_requires_sorted_existing_paths_and_canonical_indices(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let valid = parse_object(
            r#"{"history":[{"a":0,"items":[1]},{"changes":[{"path":"a","value":1},{"path":"items/0","value":2}]}]}"#,
        )?;
        let expanded = decode_delta_history(valid.get("history").ok_or("history missing")?)?;
        assert_eq!(expanded.len(), 2);

        let unsorted = parse_object(
            r#"{"history":[{"a":0,"b":0},{"changes":[{"path":"b","value":1},{"path":"a","value":1}]}]}"#,
        )?;
        assert!(decode_delta_history(unsorted.get("history").ok_or("history missing")?).is_err());

        let leading_zero = parse_object(
            r#"{"history":[{"items":[1]},{"changes":[{"path":"items/01","value":2}]}]}"#,
        )?;
        assert!(
            decode_delta_history(leading_zero.get("history").ok_or("history missing")?).is_err()
        );

        let missing_path =
            parse_object(r#"{"history":[{"a":0},{"changes":[{"path":"missing","value":1}]}]}"#)?;
        assert!(
            decode_delta_history(missing_path.get("history").ok_or("history missing")?).is_err()
        );
        Ok(())
    }
}
