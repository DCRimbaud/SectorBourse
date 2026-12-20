//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-snapshot-import/src/legacy_accounts_codec.rs
//! Crate：sxb-legacy-snapshot-import
//!
//! 职责：
//!   只读还原旧 ACCOUNTS v2/v3 的同代账本事务引用与紧凑封装，并复用现有 Rust ACCOUNTS 强类型解码器。
//!
//! 边界与不变量：
//!   账本引用、订单版本、杠杆字段、fill-policy 组合和账户状态哈希必须全部闭合。
//!
//! 已知风险：
//!   仅接受生产订单 owner 可验证的 fill-policy 组合；未知策略、非法组合和非规范输入均显式拒绝，不补默认值。
//!
//! 最近修改：2026-12-20
//! SXB-RUST-FILE-HEADER:END

use crate::json::{parse_object, JsonObject, JsonValue};
use crate::legacy_json::{
    collapse_transaction_references, exact_keys, expand_compact_envelope,
    expand_transaction_references, required_array_mut, required_i64, required_object,
    required_object_mut, required_string, set_integer, LegacyLedgerIndex,
};
use sxb_ledger::{decode_snapshot as decode_ledger_snapshot, LedgerSnapshot};
use sxb_orders::{
    decode_order_snapshot, encode_order_snapshot, InMemoryOrderOwner, RuntimeCashOrderSnapshotV1,
};
use sxb_statestore::{decode_accounts_part, encode_accounts_part, AccountsPartV1};

const ACCOUNTS_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "runtime_identity",
    "reservation_policy",
    "positions",
    "orders",
    "ledger",
    "state_hash",
];
const ORDER_KEYS: &[&str] = &[
    "schema_version",
    "canonical_encoding_version",
    "orders",
    "reservations",
    "events",
    "submissions",
    "fills",
    "observation_keys",
    "next_order_numbers",
    "next_sequences",
    "next_global_sequence",
    "state_hash",
];

#[derive(Debug)]
pub(crate) struct DecodedAccounts {
    pub(crate) part: AccountsPartV1,
    pub(crate) normalized_output: String,
}

#[derive(Debug)]
pub(crate) enum AccountsCodecError {
    Invalid(String),
}

impl From<String> for AccountsCodecError {
    fn from(value: String) -> Self {
        Self::Invalid(value)
    }
}

struct DecodedOrders {
    snapshot: RuntimeCashOrderSnapshotV1,
    canonical_referenced: String,
}

pub(crate) fn decode_accounts(
    source: &str,
    version: u32,
) -> Result<DecodedAccounts, AccountsCodecError> {
    match version {
        2 => decode_accounts_v2(source),
        3 => {
            let expanded = expand_compact_envelope(source, 3, 2, "state_hash")?;
            let decoded = decode_accounts_v2(&expanded)?;
            if decoded.normalized_output != expanded {
                return Err(AccountsCodecError::Invalid(
                    "compact ACCOUNTS v3 expanded payload is not canonical v2".to_owned(),
                ));
            }
            let outer = parse_object(source)
                .map_err(|error| format!("compact ACCOUNTS JSON decode failed: {error}"))?;
            if required_string(&outer, "state_hash")? != decoded.part.state_hash() {
                return Err(AccountsCodecError::Invalid(
                    "compact ACCOUNTS outer state_hash mismatch".to_owned(),
                ));
            }
            Ok(DecodedAccounts {
                part: decoded.part,
                normalized_output: source.to_owned(),
            })
        }
        _ => Err(AccountsCodecError::Invalid(format!(
            "unsupported ACCOUNTS codec version {version}"
        ))),
    }
}

pub(crate) fn extract_accounts_ledger(source: &str, version: u32) -> Option<LedgerSnapshot> {
    let expanded = if version == 3 {
        expand_compact_envelope(source, 3, 2, "state_hash").ok()?
    } else {
        source.to_owned()
    };
    let root = parse_object(&expanded).ok()?;
    let ledger = root.get("ledger")?.as_object()?;
    decode_ledger_snapshot(&ledger.to_json_text()).ok()
}

fn decode_accounts_v2(source: &str) -> Result<DecodedAccounts, AccountsCodecError> {
    let root =
        parse_object(source).map_err(|error| format!("ACCOUNTS JSON decoding failed: {error}"))?;
    exact_keys(&root, ACCOUNTS_KEYS)?;
    if required_i64(&root, "schema_version")? != 1
        || required_i64(&root, "canonical_encoding_version")? != 2
    {
        return Err(AccountsCodecError::Invalid(
            "ACCOUNTS v2 schema or encoding version mismatch".to_owned(),
        ));
    }
    let ledger_object = required_object(&root, "ledger")?;
    let ledger_snapshot =
        decode_ledger_snapshot(&ledger_object.to_json_text()).map_err(|error| {
            AccountsCodecError::Invalid(format!(
                "ACCOUNTS ledger business decoding failed: {error}"
            ))
        })?;
    let ledger = LegacyLedgerIndex::from_snapshot(&ledger_snapshot)?;
    let orders_object = required_object(&root, "orders")?;
    let decoded_orders = decode_referenced_orders(&orders_object.to_json_text(), &ledger)?;
    let canonical_orders_v1 = encode_order_snapshot(&decoded_orders.snapshot).map_err(|error| {
        AccountsCodecError::Invalid(format!("ORDER canonical encoding failed: {error}"))
    })?;
    let orders_v1 = parse_object(&canonical_orders_v1)
        .map_err(|error| format!("canonical ORDER JSON decoding failed: {error}"))?;

    let mut self_contained = root.clone();
    set_integer(&mut self_contained, "canonical_encoding_version", 1)?;
    self_contained.insert("orders", JsonValue::Object(orders_v1));
    let self_contained_text = JsonValue::Object(self_contained).to_json_text();
    let part = decode_accounts_part(&self_contained_text).map_err(|error| {
        AccountsCodecError::Invalid(format!("ACCOUNTS business decoding failed: {error}"))
    })?;

    let canonical_v1 = encode_accounts_part(&part).map_err(|error| {
        AccountsCodecError::Invalid(format!("ACCOUNTS canonical encoding failed: {error}"))
    })?;
    let mut expected = parse_object(&canonical_v1)
        .map_err(|error| format!("canonical ACCOUNTS v1 JSON decode failed: {error}"))?;
    set_integer(&mut expected, "canonical_encoding_version", 2)?;
    let referenced_orders = parse_object(&decoded_orders.canonical_referenced)
        .map_err(|error| format!("canonical referenced ORDER JSON decode failed: {error}"))?;
    expected.insert("orders", JsonValue::Object(referenced_orders));
    let normalized_output = JsonValue::Object(expected).to_json_text();
    if normalized_output != source {
        return Err(AccountsCodecError::Invalid(
            "ACCOUNTS v2 is not exact canonical JSON".to_owned(),
        ));
    }
    Ok(DecodedAccounts {
        part,
        normalized_output,
    })
}

fn decode_referenced_orders(
    source: &str,
    ledger: &LegacyLedgerIndex,
) -> Result<DecodedOrders, AccountsCodecError> {
    let object = parse_object(source)
        .map_err(|error| format!("referenced ORDER JSON decoding failed: {error}"))?;
    exact_keys(&object, ORDER_KEYS)?;
    if required_i64(&object, "schema_version")? != 1 {
        return Err(AccountsCodecError::Invalid(
            "referenced ORDER schema_version mismatch".to_owned(),
        ));
    }
    let version = required_i64(&object, "canonical_encoding_version")?;
    if version != 5 && version != 6 {
        return Err(AccountsCodecError::Invalid(
            "referenced ORDER canonical_encoding_version must be v5 or v6".to_owned(),
        ));
    }
    inspect_fill_policy(&object, version)?;

    let mut expanded = object.clone();
    expand_transaction_references(required_array_mut(&mut expanded, "fills")?, ledger)?;

    let mut decoded = None;
    for candidate in [4_i64, 2, 1] {
        let mut candidate_object = expanded.clone();
        set_integer(
            &mut candidate_object,
            "canonical_encoding_version",
            candidate,
        )?;
        remove_reference_only_fields(&mut candidate_object, candidate != 4)?;
        let candidate_text = JsonValue::Object(candidate_object).to_json_text();
        if let Ok(snapshot) = decode_order_snapshot(&candidate_text) {
            decoded = Some((snapshot, candidate));
            break;
        }
    }
    let Some((snapshot, base_version)) = decoded else {
        return Err(AccountsCodecError::Invalid(
            "referenced ORDER snapshot does not close against the Rust order decoder".to_owned(),
        ));
    };
    InMemoryOrderOwner::restore_snapshot(snapshot.clone()).map_err(|error| {
        AccountsCodecError::Invalid(format!("referenced ORDER owner validation failed: {error}"))
    })?;

    let canonical_referenced = encode_referenced_orders_payload(&snapshot, base_version, ledger)?;
    if canonical_referenced != source {
        return Err(AccountsCodecError::Invalid(
            "referenced ORDER snapshot is not exact canonical JSON".to_owned(),
        ));
    }
    Ok(DecodedOrders {
        snapshot,
        canonical_referenced,
    })
}

pub(crate) fn encode_referenced_orders_payload(
    snapshot: &RuntimeCashOrderSnapshotV1,
    base_version: i64,
    ledger: &LegacyLedgerIndex,
) -> Result<String, AccountsCodecError> {
    let target_version = if snapshot.submissions().iter().any(|evidence| {
        evidence.command().fill_policy() != sxb_orders::OrderFillPolicy::PartialCancel
    }) {
        6
    } else {
        5
    };
    let canonical_base = encode_order_snapshot(snapshot).map_err(|error| {
        AccountsCodecError::Invalid(format!("ORDER canonical encoding failed: {error}"))
    })?;
    let mut expected = parse_object(&canonical_base)
        .map_err(|error| format!("canonical ORDER JSON decoding failed: {error}"))?;
    set_integer(&mut expected, "canonical_encoding_version", target_version)?;
    if base_version != 4 {
        insert_leverage_fields(&mut expected, snapshot)?;
    }
    if target_version == 6 {
        insert_fill_policy_fields(&mut expected, snapshot)?;
    }
    collapse_transaction_references(required_array_mut(&mut expected, "fills")?, ledger)?;
    Ok(JsonValue::Object(expected).to_json_text())
}

fn inspect_fill_policy(object: &JsonObject, version: i64) -> Result<(), AccountsCodecError> {
    let Some(submissions) = object.get("submissions").and_then(JsonValue::as_array) else {
        return Err(AccountsCodecError::Invalid(
            "ORDER submissions must be an array".to_owned(),
        ));
    };
    for submission in submissions {
        let Some(submission_object) = submission.as_object() else {
            return Err(AccountsCodecError::Invalid(
                "ORDER submission must be an object".to_owned(),
            ));
        };
        let Some(command) = submission_object
            .get("command")
            .and_then(JsonValue::as_object)
        else {
            return Err(AccountsCodecError::Invalid(
                "ORDER submission command must be an object".to_owned(),
            ));
        };
        match command.get("fill_policy") {
            Some(JsonValue::String(value)) if version == 6 => {
                if !matches!(
                    value.as_str(),
                    "PARTIAL_CANCEL" | "REMAINING_ACTIVE" | "DAY"
                ) {
                    return Err(AccountsCodecError::Invalid(format!(
                        "unknown ORDER submission fill_policy {value}"
                    )));
                }
            }
            Some(_) if version == 5 => {
                return Err(AccountsCodecError::Invalid(
                    "referenced ORDER v5 cannot contain submission fill_policy".to_owned(),
                ));
            }
            None if version == 6 => {
                return Err(AccountsCodecError::Invalid(
                    "referenced ORDER v6 requires submission fill_policy".to_owned(),
                ));
            }
            None => {}
            Some(_) => {
                return Err(AccountsCodecError::Invalid(
                    "ORDER submission fill_policy must be a string".to_owned(),
                ));
            }
        }
    }
    Ok(())
}

fn remove_reference_only_fields(
    object: &mut JsonObject,
    remove_leverage: bool,
) -> Result<(), AccountsCodecError> {
    if remove_leverage {
        for entry in required_array_mut(object, "reservations")? {
            entry
                .as_object_mut()
                .ok_or_else(|| {
                    AccountsCodecError::Invalid("ORDER reservation must be an object".to_owned())
                })?
                .remove("margin_leverage_half_units");
        }
    }
    for entry in required_array_mut(object, "submissions")? {
        let submission = entry.as_object_mut().ok_or_else(|| {
            AccountsCodecError::Invalid("ORDER submission must be an object".to_owned())
        })?;
        let command = required_object_mut(submission, "command")?;
        if remove_leverage {
            command.remove("margin_leverage_half_units");
        }
    }
    Ok(())
}

fn insert_leverage_fields(
    object: &mut JsonObject,
    snapshot: &RuntimeCashOrderSnapshotV1,
) -> Result<(), AccountsCodecError> {
    for (entry, reservation) in required_array_mut(object, "reservations")?
        .iter_mut()
        .zip(snapshot.reservations())
    {
        let reservation_object = entry.as_object_mut().ok_or_else(|| {
            AccountsCodecError::Invalid("ORDER reservation must be an object".to_owned())
        })?;
        if !reservation_object.insert_after(
            "cash_buffer_minor_units",
            "margin_leverage_half_units",
            JsonValue::Integer(reservation.margin_leverage().half_units()),
        ) {
            return Err(AccountsCodecError::Invalid(
                "ORDER reservation cash_buffer_minor_units is missing".to_owned(),
            ));
        }
    }
    for (entry, submission) in required_array_mut(object, "submissions")?
        .iter_mut()
        .zip(snapshot.submissions())
    {
        let submission_object = entry.as_object_mut().ok_or_else(|| {
            AccountsCodecError::Invalid("ORDER submission must be an object".to_owned())
        })?;
        let command = required_object_mut(submission_object, "command")?;
        if !command.insert_after(
            "global_sequence_no",
            "margin_leverage_half_units",
            JsonValue::Integer(submission.command().margin_leverage().half_units()),
        ) {
            return Err(AccountsCodecError::Invalid(
                "ORDER submission global_sequence_no is missing".to_owned(),
            ));
        }
    }
    Ok(())
}

fn insert_fill_policy_fields(
    object: &mut JsonObject,
    snapshot: &RuntimeCashOrderSnapshotV1,
) -> Result<(), AccountsCodecError> {
    for (entry, submission) in required_array_mut(object, "submissions")?
        .iter_mut()
        .zip(snapshot.submissions())
    {
        let submission_object = entry.as_object_mut().ok_or_else(|| {
            AccountsCodecError::Invalid("ORDER submission must be an object".to_owned())
        })?;
        let command = required_object_mut(submission_object, "command")?;
        if let Some(existing) = command.get("fill_policy") {
            if !matches!(
                existing,
                JsonValue::String(value)
                    if value == submission.command().fill_policy().persisted_name()
            ) {
                return Err(AccountsCodecError::Invalid(
                    "ORDER submission fill_policy differs from snapshot".to_owned(),
                ));
            }
            continue;
        }
        if !command.insert_after(
            "margin_leverage_half_units",
            "fill_policy",
            JsonValue::String(
                submission
                    .command()
                    .fill_policy()
                    .persisted_name()
                    .to_owned(),
            ),
        ) {
            return Err(AccountsCodecError::Invalid(
                "ORDER submission leverage field is missing".to_owned(),
            ));
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use sxb_orders::{
        OrderFillPolicy, OrderSubmissionCommandV1, OrderV2, RuntimeOrderSubmissionEvidenceV1,
        TimeInForce,
    };

    const ACCOUNTS_V2: &str = include_str!("../tests/vectors/accounts-v2.json");

    fn io_error(error: impl std::fmt::Debug) -> std::io::Error {
        std::io::Error::other(format!("{error:?}"))
    }

    fn rebuild_order_policy(
        order: &OrderV2,
        time_in_force: TimeInForce,
        fill_policy: OrderFillPolicy,
    ) -> Result<OrderV2, sxb_orders::OrderError> {
        assert!(order.advanced_spec().is_none());
        OrderV2::new(
            order.account_id().to_owned(),
            order.generation_id(),
            order.order_id().to_owned(),
            order.instrument_id().to_owned(),
            order.order_type(),
            order.side(),
            order.requested_quantity(),
            order.remaining_quantity(),
            order.limit_price(),
            order.trigger_price(),
            order.protection_bps(),
            time_in_force,
            order.status(),
            order.reservation_id().map(str::to_owned),
            fill_policy,
            order.version(),
            order.idempotency_key().to_owned(),
            order.created_moment(),
            order.sequence_no(),
            order.global_sequence_no(),
            order.reason_code(),
        )
    }

    fn rebuild_submission(
        evidence: &RuntimeOrderSubmissionEvidenceV1,
        time_in_force: TimeInForce,
        fill_policy: OrderFillPolicy,
    ) -> Result<RuntimeOrderSubmissionEvidenceV1, sxb_orders::OrderError> {
        let command = evidence.command();
        let rebuilt = OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            command.account_id().to_owned(),
            command.instrument_id().to_owned(),
            command.order_type(),
            command.side(),
            command.requested_quantity(),
            command.limit_price(),
            command.trigger_price(),
            command.protection_bps(),
            time_in_force,
            command.generation_id(),
            command.idempotency_key().to_owned(),
            command.created_moment(),
            command.global_sequence_no(),
            command.advanced_spec().cloned(),
            command.margin_leverage(),
            fill_policy,
        )?;
        RuntimeOrderSubmissionEvidenceV1::new(
            rebuilt,
            evidence.account_id().to_owned(),
            evidence.order_id().to_owned(),
        )
    }

    fn decode_base_accounts_orders(
    ) -> Result<(DecodedOrders, LegacyLedgerIndex), Box<dyn std::error::Error>> {
        let root = parse_object(ACCOUNTS_V2).map_err(io_error)?;
        let ledger_object = required_object(&root, "ledger").map_err(io_error)?;
        let ledger_snapshot = decode_ledger_snapshot(&ledger_object.to_json_text())?;
        let ledger = LegacyLedgerIndex::from_snapshot(&ledger_snapshot).map_err(io_error)?;
        let orders_object = required_object(&root, "orders").map_err(io_error)?;
        let base =
            decode_referenced_orders(&orders_object.to_json_text(), &ledger).map_err(io_error)?;
        Ok((base, ledger))
    }

    fn build_policy_variant(
        base: &DecodedOrders,
        time_in_force: TimeInForce,
        fill_policy: OrderFillPolicy,
    ) -> Result<RuntimeCashOrderSnapshotV1, Box<dyn std::error::Error>> {
        let orders = base
            .snapshot
            .orders()
            .iter()
            .map(|order| rebuild_order_policy(order, time_in_force, fill_policy))
            .collect::<Result<Vec<_>, _>>()?;
        let submissions = base
            .snapshot
            .submissions()
            .iter()
            .map(|evidence| rebuild_submission(evidence, time_in_force, fill_policy))
            .collect::<Result<Vec<_>, _>>()?;
        let mutated = RuntimeCashOrderSnapshotV1::new(
            orders,
            base.snapshot.reservations().to_vec(),
            base.snapshot.event_buckets().to_vec(),
            submissions,
            base.snapshot.fills().to_vec(),
            base.snapshot.observation_keys().clone(),
            base.snapshot.next_order_numbers().clone(),
            base.snapshot.next_sequences().clone(),
            base.snapshot.next_global_sequence(),
        )?;
        InMemoryOrderOwner::restore_snapshot(mutated.clone())?;
        Ok(mutated)
    }

    fn reencode_policy_variant(
        base: &DecodedOrders,
        ledger: &LegacyLedgerIndex,
        time_in_force: TimeInForce,
        fill_policy: OrderFillPolicy,
    ) -> Result<String, Box<dyn std::error::Error>> {
        let mutated = build_policy_variant(base, time_in_force, fill_policy)?;
        let encoded = encode_referenced_orders_payload(&mutated, 2, ledger).map_err(io_error)?;
        let decoded = decode_referenced_orders(&encoded, ledger).map_err(io_error)?;
        assert_eq!(decoded.snapshot, mutated);
        assert_eq!(decoded.canonical_referenced, encoded);
        Ok(encoded)
    }

    #[test]
    fn decodes_and_reencodes_referenced_order_v6_remaining_active(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let (base, ledger) = decode_base_accounts_orders()?;
        let encoded = reencode_policy_variant(
            &base,
            &ledger,
            TimeInForce::Gtc,
            OrderFillPolicy::RemainingActive,
        )?;
        assert!(encoded.contains("\"canonical_encoding_version\":6"));
        assert!(encoded.contains("\"fill_policy\":\"REMAINING_ACTIVE\""));
        Ok(())
    }

    #[test]
    fn decodes_and_reencodes_referenced_order_v6_day() -> Result<(), Box<dyn std::error::Error>> {
        let (base, ledger) = decode_base_accounts_orders()?;
        let encoded =
            reencode_policy_variant(&base, &ledger, TimeInForce::Day, OrderFillPolicy::Day)?;
        assert!(encoded.contains("\"canonical_encoding_version\":6"));
        assert!(encoded.contains("\"time_in_force\":\"DAY\""));
        assert!(encoded.contains("\"fill_policy\":\"DAY\""));
        Ok(())
    }
}
