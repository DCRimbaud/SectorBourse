//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-orders/tests/order_codec_corruption_properties.rs
//! Crate：sxb-orders
//!
//! 职责：
//!   使用固定 seed 对 `RuntimeCashOrderSnapshotV1` 的规范 JSON 编解码执行确定性损坏测试，
//!   覆盖截断、位翻转、替换、插入删除、重复缺失键、版本、哈希、长度、规范顺序与跨记录闭合。
//!
//! 边界与不变量：
//!   测试只读取离线 fixture 并调用公共 API；合法 v1/v2/v3/v4 快照必须逐值往返且规范重编码不变，
//!   任何损坏输入只能返回 `Err`，不得 panic 或返回部分快照；闭合回归使用业务范围内的微小变化，
//!   不把容量或范围拒绝误记为完整性校验成功。
//!
//! 失败语义：
//!   解码 panic 或错误输入返回 `Ok` 时记录固定 seed、用例参数、原始字节数和 SHA-256；
//!   owner 恢复失败时不发布候选 owner，成功基线则必须原样保留规范文本和快照值。
//!
//! 已知风险：
//!   测试不证明真实持久化介质、游戏 JVM、JNI 边界或长稳运行；固定 seed 随机变异只补充而非替代
//!   定向边界、覆盖引导 fuzz 与外部变异测试。
//!
//! 最近修改：2026-12-20 16:39:26 +08:00
//! SXB-RUST-FILE-HEADER:END

use serde_json::Value;
use sha2::{Digest, Sha256};
use std::any::Any;
use std::fmt::Debug;
use std::panic::{self, AssertUnwindSafe};
use sxb_ledger::LedgerTransaction;
use sxb_orders::{
    decode_order_snapshot, encode_order_snapshot, AdvancedOrderSpecV1, CashFillExecutionCommandV1,
    FillProposalV1, InMemoryOrderOwner, OrderCommandStatus, OrderEventBucketV1, OrderEventV1,
    OrderReasonCode, OrderSide, OrderStatus, OrderSubmissionCommandV1, OrderType, OrderV2,
    PositionLotV1, ReservationKind, ReservationState, ReservationV1, RuntimeCashOrderSnapshotV1,
    RuntimeOrderFillEvidenceV1, RuntimeOrderSubmissionEvidenceV1, TimeInForce,
};
use sxb_types::{GenerationId, MarginLeverageV1, Money, Price, Quantity, RateBps};

type TestResult<T> = Result<T, Box<dyn std::error::Error>>;

const ORDER_SNAPSHOT_V1: &str = include_str!("../../../fixtures/order/order-snapshot-v1.json");
const RESTORE_SNAPSHOT_V1: &str =
    include_str!("../../../fixtures/order/order-restore-snapshot-v1.json");
const FILL_RESTORE_SNAPSHOT_V1: &str =
    include_str!("../../../fixtures/order/order-fill-restore-snapshot-v1.json");
const MARGIN_SNAPSHOT_V2: &str =
    include_str!("../../../fixtures/order/margin-order-snapshot-v2.json");
const OBSERVE_SNAPSHOT_V1: &str =
    include_str!("../../../fixtures/order/order-observe-snapshot-v1.json");
const CANCEL_SNAPSHOT_V1: &str =
    include_str!("../../../fixtures/order/order-cancel-snapshot-v1.json");

const CORRUPTION_SEED: u64 = 0x5747_4f52_4445_5251;
const RANDOM_CASES_PER_SAMPLE: usize = 128;
const MAX_CANONICAL_BYTES: usize = 48 * 1024 * 1024;
const RISK_POLICY_HASH: &str = "30150d14607824e858dad7e091bd782cd3b5b26cfd798656b32c7277e10578d1";
const REPLACEMENT_BYTES: &[u8] = b"\"\\{}[]:,01x \t\n";
const INSERTED_BYTES: &[u8] = b"\"\\{}[]:,01x \t\n09";

const REQUIRED_SNAPSHOT_KEYS: &[&str] = &[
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

struct DeterministicRng {
    state: u64,
}

impl DeterministicRng {
    fn new(seed: u64) -> Self {
        Self { state: seed }
    }

    fn next_u64(&mut self) -> u64 {
        self.state = self.state.wrapping_add(0x9e37_79b9_7f4a_7c15);
        let mut value = self.state;
        value = (value ^ (value >> 30)).wrapping_mul(0xbf58_476d_1ce4_e5b9);
        value = (value ^ (value >> 27)).wrapping_mul(0x94d0_49bb_1331_11eb);
        value ^ (value >> 31)
    }

    fn bounded(&mut self, upper: usize) -> usize {
        if upper <= 1 {
            return 0;
        }
        let Ok(divisor) = u64::try_from(upper) else {
            return 0;
        };
        let Some(remainder) = self.next_u64().checked_rem(divisor) else {
            return 0;
        };
        let Ok(remainder) = usize::try_from(remainder) else {
            return 0;
        };
        remainder
    }
}

#[test]
fn canonical_order_snapshot_codec_versions_roundtrip() -> TestResult<()> {
    let corpus = canonical_corpus()?;
    for (label, canonical) in &corpus {
        let snapshot = decode_order_snapshot(canonical)
            .map_err(|failure| failure_context(label, "legal decode", failure))?;
        let reencoded = encode_order_snapshot(&snapshot)
            .map_err(|failure| failure_context(label, "legal encode", failure))?;
        assert_eq!(&reencoded, canonical, "{label}: canonical bytes changed");
        let decoded_again = decode_order_snapshot(&reencoded)
            .map_err(|failure| failure_context(label, "roundtrip decode", failure))?;
        assert_eq!(decoded_again, snapshot, "{label}: snapshot value changed");
    }

    for (label, canonical) in corpus {
        if label != "order-v1" {
            assert_restores_canonically(&label, &canonical)?;
        }
    }
    Ok(())
}

#[test]
fn fixed_seed_snapshot_mutations_fail_closed_without_panic() -> TestResult<()> {
    let corpus = canonical_corpus()?;
    for (sample_index, (label, canonical)) in corpus.iter().enumerate() {
        let seed = sample_seed(CORRUPTION_SEED, sample_index)?;
        verify_random_truncations(label, canonical, seed)?;
        verify_random_bit_flips(label, canonical, seed ^ 0x4249_5446_4c49_5031)?;
        verify_random_replacements(label, canonical, seed ^ 0x5245_504c_4143_4531)?;
        verify_random_insertions(label, canonical, seed ^ 0x494e_5345_5254_3031)?;
        verify_random_deletions(label, canonical, seed ^ 0x4445_4c45_5445_3031)?;
    }
    Ok(())
}

#[test]
fn targeted_schema_hash_length_and_key_corruption_fail_closed() -> TestResult<()> {
    let canonical = canonical_fixture(ORDER_SNAPSHOT_V1);
    let hash_start = canonical
        .rfind("\"state_hash\":\"")
        .and_then(|index| index.checked_add("\"state_hash\":\"".len()))
        .ok_or("state_hash marker is missing")?;
    let hash = canonical
        .get(hash_start..)
        .and_then(|value| value.get(..64))
        .ok_or("state_hash value is missing")?;
    let first_hash_byte = hash
        .as_bytes()
        .first()
        .copied()
        .ok_or("state_hash is empty")?;
    let changed_first = if first_hash_byte == b'0' { b'1' } else { b'0' };
    let mut changed_hash = hash.as_bytes().to_vec();
    let first = changed_hash
        .first_mut()
        .ok_or("state_hash buffer is empty")?;
    *first = changed_first;
    let changed_hash = String::from_utf8(changed_hash)?;
    let mutated_hash = replace_once(canonical, hash, &changed_hash, "state_hash digest")?;
    let non_hex_hash = replace_once(
        canonical,
        hash,
        &format!("g{}", hash.get(1..).ok_or("hash suffix is missing")?),
        "state_hash digest",
    )?;
    let shortened_hash = replace_once(
        canonical,
        &format!("\"{hash}\""),
        &format!(
            "\"{}\"",
            hash.get(..63).ok_or("short hash prefix is missing")?
        ),
        "state_hash field",
    )?;
    let lengthened_hash = replace_once(
        canonical,
        &format!("\"{hash}\""),
        &format!("\"{hash}0\""),
        "state_hash field",
    )?;
    let duplicate_hash = replace_once(
        canonical,
        &format!("\"state_hash\":\"{hash}\""),
        &format!("\"state_hash\":\"{hash}\",\"state_hash\":\"{hash}\""),
        "state_hash field",
    )?;
    let duplicate_schema = replace_once(
        canonical,
        "\"schema_version\":1",
        "\"schema_version\":1,\"schema_version\":1",
        "schema_version field",
    )?;
    let duplicate_nullable = replace_once(
        canonical,
        "\"limit_price_raw\":null",
        "\"limit_price_raw\":null,\"limit_price_raw\":null",
        "limit_price_raw field",
    )?;
    let unknown_top_level = replace_once(
        canonical,
        "{",
        "{\"unexpected\":0,",
        "top-level object opener",
    )?;
    let unknown_nested = replace_once(
        canonical,
        "\"orders\":[{\"account_id\"",
        "\"orders\":[{\"unexpected\":0,\"account_id\"",
        "first order opener",
    )?;
    let escaped_key = replace_once(
        canonical,
        "{\"schema_version\":1",
        "{\"\\u0073chema_version\":1",
        "top-level schema key",
    )?;
    let inserted_whitespace = replace_once(canonical, "{", "{ ", "top-level opener")?;
    let reordered_keys = replace_once(
        canonical,
        "{\"schema_version\":1,\"canonical_encoding_version\":1",
        "{\"canonical_encoding_version\":1,\"schema_version\":1",
        "top-level version keys",
    )?;

    let cases = vec![
        ("empty-input", String::new()),
        ("whitespace-only", " \t\r\n".to_owned()),
        ("non-object-root", "[]".to_owned()),
        ("duplicate-schema-key", duplicate_schema),
        ("duplicate-nullable-key", duplicate_nullable),
        ("duplicate-hash-key", duplicate_hash),
        ("unknown-top-level-field", unknown_top_level),
        ("unknown-nested-field", unknown_nested),
        ("mutated-hash-digit", mutated_hash),
        ("non-hex-hash", non_hex_hash),
        ("short-hash", shortened_hash),
        ("long-hash", lengthened_hash),
        ("escaped-schema-key", escaped_key),
        ("inserted-whitespace", inserted_whitespace),
        ("reordered-top-level-keys", reordered_keys),
        ("leading-whitespace", format!(" {canonical}")),
        ("trailing-newline", format!("{canonical}\n")),
        ("duplicated-document", format!("{canonical}{canonical}")),
        (
            "raw-nul-control",
            replace_once(canonical, "\"", "\"\u{0000}", "first string quote")?,
        ),
        (
            "escaped-nul-control",
            replace_once(canonical, "\"", "\"\\u0000", "first string quote")?,
        ),
    ];
    for (label, source) in cases {
        assert_decode_rejected(label, &source)?;
    }

    for key in REQUIRED_SNAPSHOT_KEYS {
        let source = json_remove_top_level_field(canonical, key)?;
        assert_decode_rejected_with_diagnostic(
            &format!("missing-top-level-{key}"),
            &source,
            &format!("missing field `{key}`"),
        )?;
    }
    let missing_nullable = json_remove_nested_field(canonical, "orders", 0, "limit_price_raw")?;
    assert_decode_rejected("missing-order-nullable", &missing_nullable)?;
    let missing_event_status = json_remove_nested_field(canonical, "events", 0, "events")?;
    assert_decode_rejected("missing-event-array", &missing_event_status)?;

    let null_hash = json_set_top_level_field(canonical, "state_hash", Value::Null)?;
    assert_decode_rejected("hash-null-type", &null_hash)?;
    let numeric_schema =
        json_set_top_level_field(canonical, "schema_version", Value::String("1".to_owned()))?;
    assert_decode_rejected("schema-wrong-type", &numeric_schema)?;
    let object_orders =
        json_set_top_level_field(canonical, "orders", Value::Object(Default::default()))?;
    assert_decode_rejected("orders-wrong-type", &object_orders)?;

    let oversized_length = MAX_CANONICAL_BYTES
        .checked_add(1)
        .ok_or("canonical byte limit overflowed")?;
    let oversized = " ".repeat(oversized_length);
    let oversized_error = decode_order_snapshot(&oversized)
        .err()
        .ok_or("oversized canonical input unexpectedly decoded")?;
    assert_eq!(oversized_error.code(), sxb_orders::OrderErrorCode::Overflow);
    drop(oversized);

    let exact_padding = MAX_CANONICAL_BYTES
        .checked_sub(canonical.len())
        .ok_or("canonical fixture exceeds byte limit")?;
    let at_limit = format!("{canonical}{}", " ".repeat(exact_padding));
    assert_eq!(at_limit.len(), MAX_CANONICAL_BYTES);
    let at_limit_error = decode_order_snapshot(&at_limit)
        .err()
        .ok_or("noncanonical at-limit input unexpectedly decoded")?;
    assert_eq!(
        at_limit_error.code(),
        sxb_orders::OrderErrorCode::InvalidOrderShape
    );
    Ok(())
}

#[test]
fn unknown_mismatched_versions_and_leverage_shapes_fail_closed() -> TestResult<()> {
    let corpus = canonical_corpus()?;
    let versioned: Vec<(&str, &str, u64)> = corpus
        .iter()
        .filter_map(|(label, canonical)| {
            let version = if label.contains("v1") {
                Some(1)
            } else if label.contains("v2") {
                Some(2)
            } else if label.contains("v3") {
                Some(3)
            } else if label.contains("v4") {
                Some(4)
            } else {
                None
            };
            version.map(|value| (label.as_str(), canonical.as_str(), value))
        })
        .collect();
    assert!(versioned.len() >= 4);

    for (label, canonical, current) in versioned {
        for wrong in [0_u64, 2, 3, 4, 5, 999] {
            if wrong == current {
                continue;
            }
            let source = json_set_top_level_field(
                canonical,
                "canonical_encoding_version",
                Value::from(wrong),
            )?;
            assert_decode_rejected(
                &format!("{label}/canonical-encoding-version-{wrong}"),
                &source,
            )?;
        }
        for schema in [0_u64, 2, 999] {
            let source =
                json_set_top_level_field(canonical, "schema_version", Value::from(schema))?;
            assert_decode_rejected(&format!("{label}/schema-version-{schema}"), &source)?;
        }
        let negative_schema =
            json_set_top_level_field(canonical, "schema_version", Value::from(-1_i64))?;
        assert_decode_rejected(&format!("{label}/negative-schema"), &negative_schema)?;
    }

    let v1 = canonical_fixture(ORDER_SNAPSHOT_V1);
    let v4 = corpus
        .iter()
        .find_map(|(label, source)| (label == "generated-v4").then_some(source.as_str()))
        .ok_or("generated v4 canonical snapshot is missing")?;
    let v3 = corpus
        .iter()
        .find_map(|(label, source)| (label == "generated-v3").then_some(source.as_str()))
        .ok_or("generated v3 canonical snapshot is missing")?;

    let v4_without_reservation_leverage =
        json_remove_nested_field(v4, "reservations", 0, "margin_leverage_half_units")?;
    assert_decode_rejected(
        "v4/missing-reservation-leverage",
        &v4_without_reservation_leverage,
    )?;
    let v4_without_submission_leverage =
        json_remove_submission_command_field(v4, 0, "margin_leverage_half_units")?;
    assert_decode_rejected(
        "v4/missing-submission-leverage",
        &v4_without_submission_leverage,
    )?;
    let v1_with_leverage = json_insert_nested_field(
        v1,
        "reservations",
        0,
        "margin_leverage_half_units",
        Value::from(4_i64),
    )?;
    assert_decode_rejected("v1/leverage-field-present", &v1_with_leverage)?;
    let v3_with_leverage = json_insert_submission_command_field(
        v3,
        0,
        "margin_leverage_half_units",
        Value::from(4_i64),
    )?;
    assert_decode_rejected("v3/leverage-field-present", &v3_with_leverage)?;

    for invalid in [1_i64, 11] {
        let reservation = json_set_nested_field(
            v4,
            "reservations",
            0,
            "margin_leverage_half_units",
            Value::from(invalid),
        )?;
        let both = json_set_submission_command_field(
            &reservation,
            0,
            "margin_leverage_half_units",
            Value::from(invalid),
        )?;
        assert_decode_rejected(&format!("v4/leverage-out-of-range-{invalid}"), &both)?;
    }
    let cash_kind_with_custom_leverage =
        json_set_nested_field(v4, "reservations", 0, "kind", Value::from("OPEN_CASH_BUY"))?;
    assert_decode_rejected(
        "v4/non-margin-kind-with-leverage",
        &cash_kind_with_custom_leverage,
    )?;
    let missing_advanced_clock = json_remove_top_level_field(v3, "advanced_clock_moment")?;
    assert_decode_rejected("v3/missing-advanced-clock", &missing_advanced_clock)?;
    let v1_with_clock =
        json_insert_top_level_field(v1, "advanced_clock_moment", Value::from(0_i64))?;
    assert_decode_rejected("v1/unexpected-advanced-clock", &v1_with_clock)?;
    Ok(())
}

#[test]
fn noncanonical_order_arrays_and_keys_fail_closed() -> TestResult<()> {
    let two_orders = two_order_canonical_snapshot()?;
    let reordered_orders = swap_first_two_array_elements(&two_orders, "\"orders\":[")?;
    assert_decode_rejected_with_diagnostic(
        "reordered-orders-array",
        &reordered_orders,
        "order snapshot is not canonical",
    )?;

    let canonical = canonical_fixture(ORDER_SNAPSHOT_V1);
    let reordered_top_level = replace_once(
        canonical,
        "{\"schema_version\":1,\"canonical_encoding_version\":1",
        "{\"canonical_encoding_version\":1,\"schema_version\":1",
        "top-level version prefix",
    )?;
    assert_decode_rejected_with_diagnostic(
        "reordered-top-level-keys",
        &reordered_top_level,
        "order snapshot is not canonical",
    )?;
    Ok(())
}

#[test]
fn restore_rejects_broken_reference_index_and_event_order() -> TestResult<()> {
    let source = decode_fixture(RESTORE_SNAPSHOT_V1)?;
    assert_restore_succeeds("restore-baseline", &source)?;
    let order = source
        .orders()
        .first()
        .ok_or("restore order is missing")?
        .clone();
    let reservation = source
        .reservations()
        .first()
        .ok_or("restore reservation is missing")?
        .clone();
    let bucket = source
        .event_buckets()
        .first()
        .ok_or("restore event bucket is missing")?
        .clone();
    let submission = source
        .submissions()
        .first()
        .ok_or("restore submission evidence is missing")?
        .clone();

    let duplicate_order = rebuild_snapshot(
        &source,
        vec![order.clone(), order.clone()],
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("duplicate-order-identity", duplicate_order)?;

    let missing_reservation = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        Vec::new(),
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("missing-reservation-reference", missing_reservation)?;

    let duplicate_reservation = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        vec![reservation.clone(), reservation.clone()],
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("duplicate-reservation-identity", duplicate_reservation)?;

    let wrong_reservation_order = reservation_variant(
        &reservation,
        "ord-acct-cash-1-999".to_owned(),
        reservation.kind(),
        reservation.reserved_quantity(),
        reservation.margin_amount(),
        reservation.margin_leverage(),
        reservation.reservation_version(),
        reservation.state(),
    )?;
    let broken_reservation_reference = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        vec![wrong_reservation_order],
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected(
        "reservation-order-reference-mismatch",
        broken_reservation_reference,
    )?;

    let released_reservation = reservation_variant(
        &reservation,
        reservation.order_id().to_owned(),
        reservation.kind(),
        reservation.reserved_quantity(),
        reservation.margin_amount(),
        reservation.margin_leverage(),
        reservation
            .reservation_version()
            .checked_add(1)
            .ok_or("reservation version overflowed")?,
        ReservationState::Released,
    )?;
    let invalid_state_matrix = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        vec![released_reservation],
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("active-order-released-reservation", invalid_state_matrix)?;

    let missing_submission = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        Vec::new(),
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("missing-submission-evidence", missing_submission)?;

    let duplicate_submission = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        vec![submission.clone(), submission.clone()],
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("duplicate-submission-evidence", duplicate_submission)?;

    let wrong_quantity_command = submission_command_variant(
        submission.command(),
        Quantity::from_units(3)?,
        submission.command().margin_leverage(),
    )?;
    let wrong_quantity_submission = RuntimeOrderSubmissionEvidenceV1::new(
        wrong_quantity_command,
        submission.account_id().to_owned(),
        submission.order_id().to_owned(),
    )?;
    let mismatched_submission = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        vec![wrong_quantity_submission],
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("submission-quantity-mismatch", mismatched_submission)?;

    let wrong_submission_order = RuntimeOrderSubmissionEvidenceV1::new(
        submission.command().clone(),
        submission.account_id().to_owned(),
        "ord-acct-cash-1-999".to_owned(),
    )?;
    let broken_submission_reference = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        vec![wrong_submission_order],
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected(
        "submission-order-reference-mismatch",
        broken_submission_reference,
    )?;

    let missing_event_bucket = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        Vec::new(),
        source.submissions().to_vec(),
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("missing-event-bucket", missing_event_bucket)?;

    let duplicate_event_bucket = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        vec![bucket.clone(), bucket.clone()],
        source.submissions().to_vec(),
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("duplicate-event-bucket", duplicate_event_bucket)?;

    let first_event = bucket.events().first().ok_or("initial event is missing")?;
    let wrong_sequence = event_variant(
        first_event,
        2,
        first_event.from_status(),
        first_event.to_status(),
        first_event.tick(),
        first_event.reservation_delta(),
        first_event.trade_id(),
        first_event.reason_code(),
    )?;
    let gapless_bucket = OrderEventBucketV1::new(
        bucket.account_id().to_owned(),
        bucket.order_id().to_owned(),
        vec![wrong_sequence],
    )?;
    let sequence_gap = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        vec![gapless_bucket],
        source.submissions().to_vec(),
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("event-sequence-gap", sequence_gap)?;

    let fill_source = decode_fixture(FILL_RESTORE_SNAPSHOT_V1)?;
    assert_restore_succeeds("fill-restore-baseline", &fill_source)?;
    let fill_bucket = fill_source
        .event_buckets()
        .first()
        .ok_or("fill event bucket is missing")?;
    let reversed_events: Vec<OrderEventV1> = fill_bucket.events().iter().rev().cloned().collect();
    let reversed_bucket = OrderEventBucketV1::new(
        fill_bucket.account_id().to_owned(),
        fill_bucket.order_id().to_owned(),
        reversed_events,
    )?;
    let reversed_history = rebuild_snapshot(
        &fill_source,
        fill_source.orders().to_vec(),
        fill_source.reservations().to_vec(),
        vec![reversed_bucket],
        fill_source.submissions().to_vec(),
        fill_source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("event-history-order-reversed", reversed_history)?;

    let fill = fill_source
        .fills()
        .first()
        .ok_or("fill evidence is missing")?;
    let bad_fill_version = fill_variant(
        fill,
        fill.command().clone(),
        fill.transaction().clone(),
        fill.resulting_order_version()
            .checked_add(1)
            .ok_or("fill version overflowed")?,
        fill.resulting_order_status(),
        fill.resulting_lot_version(),
        fill.resulting_lots().to_vec(),
    )?;
    let invalid_fill_index = rebuild_snapshot(
        &fill_source,
        fill_source.orders().to_vec(),
        fill_source.reservations().to_vec(),
        fill_source.event_buckets().to_vec(),
        fill_source.submissions().to_vec(),
        vec![bad_fill_version],
    )?;
    assert_decode_ok_restore_rejected("fill-result-version-index", invalid_fill_index)?;
    Ok(())
}

#[test]
fn restore_rejects_amount_quantity_leverage_and_cost_inconsistency() -> TestResult<()> {
    let active = decode_fixture(RESTORE_SNAPSHOT_V1)?;
    let reservation = active
        .reservations()
        .first()
        .ok_or("active reservation is missing")?;
    let changed_amount = Money::from_minor_units(
        reservation
            .margin_amount()
            .minor_units()
            .checked_add(1)
            .ok_or("reservation amount overflowed")?,
    );
    let amount_variant = reservation_variant(
        reservation,
        reservation.order_id().to_owned(),
        reservation.kind(),
        reservation.reserved_quantity(),
        changed_amount,
        reservation.margin_leverage(),
        reservation.reservation_version(),
        reservation.state(),
    )?;
    let mismatch_amount = rebuild_snapshot(
        &active,
        active.orders().to_vec(),
        vec![amount_variant],
        active.event_buckets().to_vec(),
        active.submissions().to_vec(),
        active.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected(
        "reservation-amount-event-aggregate-mismatch",
        mismatch_amount,
    )?;

    let first_bucket = active
        .event_buckets()
        .first()
        .ok_or("active event bucket is missing")?;
    let first_event = first_bucket
        .events()
        .first()
        .ok_or("active initial event is missing")?;
    let changed_delta = Money::from_minor_units(
        first_event
            .reservation_delta()
            .minor_units()
            .checked_add(1)
            .ok_or("event reservation delta overflowed")?,
    );
    let delta_event = event_variant(
        first_event,
        first_event.event_sequence(),
        first_event.from_status(),
        first_event.to_status(),
        first_event.tick(),
        changed_delta,
        first_event.trade_id(),
        first_event.reason_code(),
    )?;
    let delta_bucket = OrderEventBucketV1::new(
        first_bucket.account_id().to_owned(),
        first_bucket.order_id().to_owned(),
        vec![delta_event],
    )?;
    let mismatch_delta = rebuild_snapshot(
        &active,
        active.orders().to_vec(),
        active.reservations().to_vec(),
        vec![delta_bucket],
        active.submissions().to_vec(),
        active.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("event-delta-balance-mismatch", mismatch_delta)?;

    let order = active.orders().first().ok_or("active order is missing")?;
    let changed_order = order_variant(
        order,
        Quantity::from_units(3)?,
        Quantity::from_units(3)?,
        order.status(),
        order.reason_code(),
    )?;
    let mismatch_order_quantity = rebuild_snapshot(
        &active,
        vec![changed_order],
        active.reservations().to_vec(),
        active.event_buckets().to_vec(),
        active.submissions().to_vec(),
        active.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected(
        "order-reservation-quantity-mismatch",
        mismatch_order_quantity,
    )?;

    let fill_source = decode_fixture(FILL_RESTORE_SNAPSHOT_V1)?;
    let fill = fill_source
        .fills()
        .first()
        .ok_or("fill evidence is missing")?;
    let command = fill.command();
    let proposal = command.proposal();
    let quantity_one = Quantity::from_units(1)?;
    let changed_proposal = proposal_variant(
        proposal,
        quantity_one,
        proposal.fill_price(),
        proposal.remainder_instruction_id(),
    )?;
    let changed_command = fill_command_variant(
        command,
        changed_proposal,
        command.remainder_instruction().cloned(),
    )?;
    let quantity_fill = fill_variant(
        fill,
        changed_command,
        fill.transaction().clone(),
        fill.resulting_order_version(),
        fill.resulting_order_status(),
        fill.resulting_lot_version(),
        fill.resulting_lots().to_vec(),
    )?;
    let mismatch_fill_quantity = rebuild_snapshot(
        &fill_source,
        fill_source.orders().to_vec(),
        fill_source.reservations().to_vec(),
        fill_source.event_buckets().to_vec(),
        fill_source.submissions().to_vec(),
        vec![quantity_fill],
    )?;
    assert_decode_ok_restore_rejected("fill-executable-quantity-mismatch", mismatch_fill_quantity)?;

    let lot = fill.resulting_lots().first().ok_or("fill lot is missing")?;
    let changed_cost = Money::from_minor_units(
        lot.cost_per_unit()
            .minor_units()
            .checked_add(1)
            .ok_or("lot cost overflowed")?,
    );
    let cost_lot = lot_variant(lot, lot.signed_quantity(), changed_cost)?;
    let cost_fill = fill_variant(
        fill,
        fill.command().clone(),
        fill.transaction().clone(),
        fill.resulting_order_version(),
        fill.resulting_order_status(),
        fill.resulting_lot_version(),
        vec![cost_lot],
    )?;
    let mismatch_cost = rebuild_snapshot(
        &fill_source,
        fill_source.orders().to_vec(),
        fill_source.reservations().to_vec(),
        fill_source.event_buckets().to_vec(),
        fill_source.submissions().to_vec(),
        vec![cost_fill],
    )?;
    assert_decode_ok_restore_rejected("fill-lot-cost-mismatch", mismatch_cost)?;

    let quantity_lot = lot_variant(lot, 1, lot.cost_per_unit())?;
    let quantity_lot_fill = fill_variant(
        fill,
        fill.command().clone(),
        fill.transaction().clone(),
        fill.resulting_order_version(),
        fill.resulting_order_status(),
        fill.resulting_lot_version(),
        vec![quantity_lot],
    )?;
    let mismatch_lot_quantity = rebuild_snapshot(
        &fill_source,
        fill_source.orders().to_vec(),
        fill_source.reservations().to_vec(),
        fill_source.event_buckets().to_vec(),
        fill_source.submissions().to_vec(),
        vec![quantity_lot_fill],
    )?;
    assert_decode_ok_restore_rejected("fill-lot-quantity-mismatch", mismatch_lot_quantity)?;

    let v4 = decode_named_corpus("generated-v4")?;
    assert_restore_succeeds("v4-leverage-baseline", &v4)?;
    let v4_reservation = v4
        .reservations()
        .first()
        .ok_or("v4 reservation is missing")?;
    let four_turn_leverage = MarginLeverageV1::from_half_units(8)?;
    let five_turn_leverage = MarginLeverageV1::from_half_units(10)?;
    assert_ne!(v4_reservation.margin_leverage(), four_turn_leverage);
    let changed_leverage = if v4_reservation.margin_leverage() == four_turn_leverage {
        five_turn_leverage
    } else {
        four_turn_leverage
    };
    let v4_canonical = encode_order_snapshot(&v4)?;
    let mutated_reservation_leverage = json_set_nested_field(
        &v4_canonical,
        "reservations",
        0,
        "margin_leverage_half_units",
        Value::from(changed_leverage.half_units()),
    )?;
    assert_decode_rejected_with_diagnostic(
        "decoded-reservation-leverage-mismatch",
        &mutated_reservation_leverage,
        "订单提交杠杆与预占种类或杠杆不一致",
    )?;
    let mutated_submission_leverage = json_set_submission_command_field(
        &v4_canonical,
        0,
        "margin_leverage_half_units",
        Value::from(changed_leverage.half_units()),
    )?;
    assert_decode_rejected_with_diagnostic(
        "decoded-submission-leverage-mismatch",
        &mutated_submission_leverage,
        "订单提交杠杆与预占种类或杠杆不一致",
    )?;
    let reservation_leverage_variant = reservation_variant(
        v4_reservation,
        v4_reservation.order_id().to_owned(),
        v4_reservation.kind(),
        v4_reservation.reserved_quantity(),
        v4_reservation.margin_amount(),
        changed_leverage,
        v4_reservation.reservation_version(),
        v4_reservation.state(),
    )?;
    let mismatch_reservation_leverage = rebuild_snapshot(
        &v4,
        v4.orders().to_vec(),
        vec![reservation_leverage_variant],
        v4.event_buckets().to_vec(),
        v4.submissions().to_vec(),
        v4.fills().to_vec(),
    );
    assert_snapshot_pipeline_rejects(
        "submission-reservation-leverage-mismatch-reservation-side",
        mismatch_reservation_leverage,
    )?;

    let v4_submission = v4.submissions().first().ok_or("v4 submission is missing")?;
    let changed_command = submission_command_variant(
        v4_submission.command(),
        v4_submission.command().requested_quantity(),
        changed_leverage,
    )?;
    let changed_evidence = RuntimeOrderSubmissionEvidenceV1::new(
        changed_command,
        v4_submission.account_id().to_owned(),
        v4_submission.order_id().to_owned(),
    )?;
    let mismatch_submission_leverage = rebuild_snapshot(
        &v4,
        v4.orders().to_vec(),
        v4.reservations().to_vec(),
        v4.event_buckets().to_vec(),
        vec![changed_evidence.clone()],
        v4.fills().to_vec(),
    );
    assert_snapshot_pipeline_rejects(
        "submission-reservation-leverage-mismatch-submission-side",
        mismatch_submission_leverage,
    )?;
    let orphan_custom_leverage = rebuild_snapshot(
        &v4,
        v4.orders().to_vec(),
        Vec::new(),
        v4.event_buckets().to_vec(),
        vec![changed_evidence],
        v4.fills().to_vec(),
    );
    assert_snapshot_pipeline_rejects("orphan-custom-leverage-submission", orphan_custom_leverage)?;
    Ok(())
}

#[test]
fn restore_rejects_unclosed_fill_and_event_evidence() -> TestResult<()> {
    let source = decode_fixture(FILL_RESTORE_SNAPSHOT_V1)?;
    assert_restore_succeeds("fill-closure-baseline", &source)?;

    let missing_fills = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        Vec::new(),
    )?;
    assert_decode_ok_restore_rejected("completed-order-missing-fill", missing_fills)?;

    let fill = source
        .fills()
        .first()
        .ok_or("fill evidence is missing")?
        .clone();
    let duplicate_fills = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        vec![fill.clone(), fill.clone()],
    )?;
    assert_decode_ok_restore_rejected("duplicate-fill-evidence", duplicate_fills)?;

    let bucket = source
        .event_buckets()
        .first()
        .ok_or("fill event bucket is missing")?;
    let terminal_event = bucket.events().last().ok_or("terminal event is missing")?;
    let changed_trade_event = event_variant(
        terminal_event,
        terminal_event.event_sequence(),
        terminal_event.from_status(),
        terminal_event.to_status(),
        terminal_event.tick(),
        terminal_event.reservation_delta(),
        Some("fill-missing-evidence"),
        terminal_event.reason_code(),
    )?;
    let mut events = bucket.events().to_vec();
    if let Some(last) = events.last_mut() {
        *last = changed_trade_event;
    }
    let wrong_trade_bucket = OrderEventBucketV1::new(
        bucket.account_id().to_owned(),
        bucket.order_id().to_owned(),
        events.clone(),
    )?;
    let unbound_trade_event = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        vec![wrong_trade_bucket],
        source.submissions().to_vec(),
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("fill-event-trade-reference-mismatch", unbound_trade_event)?;

    let mut terminal_delta_events = events;
    if let Some(last) = terminal_delta_events.last_mut() {
        let delta = Money::from_minor_units(
            terminal_event
                .reservation_delta()
                .minor_units()
                .checked_add(1)
                .ok_or("terminal event delta overflowed")?,
        );
        *last = event_variant(
            terminal_event,
            terminal_event.event_sequence(),
            terminal_event.from_status(),
            terminal_event.to_status(),
            terminal_event.tick(),
            delta,
            terminal_event.trade_id(),
            terminal_event.reason_code(),
        )?;
    }
    let wrong_delta_bucket = OrderEventBucketV1::new(
        bucket.account_id().to_owned(),
        bucket.order_id().to_owned(),
        terminal_delta_events,
    )?;
    let unclosed_delta = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        vec![wrong_delta_bucket],
        source.submissions().to_vec(),
        source.fills().to_vec(),
    )?;
    assert_decode_ok_restore_rejected("fill-event-reservation-delta-mismatch", unclosed_delta)?;

    let transaction = fill.transaction();
    let wrong_source_business_key = LedgerTransaction::new(
        transaction.transaction_id().to_owned(),
        transaction.account_id().to_owned(),
        transaction.idempotency_key().to_owned(),
        transaction.tick(),
        transaction.kind(),
        transaction.status(),
        transaction.source_event_id().map(str::to_owned),
        Some("sector_bourse.fill/wrong-fill".to_owned()),
        transaction
            .termination_batch_identity_hash()
            .map(str::to_owned),
        transaction.settlement_cashflow_version(),
        transaction.postings().to_vec(),
    )?;
    let wrong_transaction_fill = fill_variant(
        &fill,
        fill.command().clone(),
        wrong_source_business_key,
        fill.resulting_order_version(),
        fill.resulting_order_status(),
        fill.resulting_lot_version(),
        fill.resulting_lots().to_vec(),
    )?;
    let unclosed_transaction = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        vec![wrong_transaction_fill],
    )?;
    assert_decode_ok_restore_rejected("fill-transaction-source-mismatch", unclosed_transaction)?;

    let missing_lots_fill = fill_variant(
        &fill,
        fill.command().clone(),
        fill.transaction().clone(),
        fill.resulting_order_version(),
        fill.resulting_order_status(),
        fill.resulting_lot_version(),
        Vec::new(),
    )?;
    let missing_lots = rebuild_snapshot(
        &source,
        source.orders().to_vec(),
        source.reservations().to_vec(),
        source.event_buckets().to_vec(),
        source.submissions().to_vec(),
        vec![missing_lots_fill],
    )?;
    assert_decode_ok_restore_rejected("fill-lot-evidence-missing", missing_lots)?;
    Ok(())
}

fn canonical_corpus() -> TestResult<Vec<(String, String)>> {
    let entries = vec![
        (
            "order-v1".to_owned(),
            canonical_fixture(ORDER_SNAPSHOT_V1).to_owned(),
        ),
        (
            "restore-v1".to_owned(),
            canonical_fixture(RESTORE_SNAPSHOT_V1).to_owned(),
        ),
        (
            "fill-restore-v1".to_owned(),
            canonical_fixture(FILL_RESTORE_SNAPSHOT_V1).to_owned(),
        ),
        (
            "margin-v2".to_owned(),
            canonical_fixture(MARGIN_SNAPSHOT_V2).to_owned(),
        ),
        (
            "observe-v1".to_owned(),
            canonical_fixture(OBSERVE_SNAPSHOT_V1).to_owned(),
        ),
        (
            "cancel-v1".to_owned(),
            canonical_fixture(CANCEL_SNAPSHOT_V1).to_owned(),
        ),
        ("generated-v3".to_owned(), generated_v3_canonical()?),
        ("generated-v4".to_owned(), generated_v4_canonical()?),
    ];
    Ok(entries)
}

fn generated_v3_canonical() -> TestResult<String> {
    let account = "acct-codec-v3";
    let instrument = "equity:codec-v3";
    let generation = generation()?;
    let command = OrderSubmissionCommandV1::new_with_advanced_spec(
        account.to_owned(),
        instrument.to_owned(),
        OrderType::BasicStop,
        OrderSide::Sell,
        Quantity::from_units(2)?,
        None,
        Some(Price::from_raw(1_200_000)?),
        Some(RateBps::from_minor_units(0)?),
        TimeInForce::Gtc,
        generation,
        "v3-submit".to_owned(),
        1,
        0,
        Some(AdvancedOrderSpecV1::take_profit(None, None)?),
    )?;
    let order_id = format!("ord-{account}-1");
    let reservation = ReservationV1::new(
        format!("res-{order_id}"),
        account.to_owned(),
        generation,
        order_id,
        instrument.to_owned(),
        ReservationKind::CloseLong,
        Quantity::from_units(2)?,
        Price::from_raw(1_200_000)?,
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        "cash-reservation-v1".to_owned(),
        RISK_POLICY_HASH.to_owned(),
        1,
        1,
        ReservationState::Held,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    let result = owner.submit(&command, &reservation, generation, 20)?;
    assert_eq!(result.status(), OrderCommandStatus::Accepted);
    let encoded = encode_order_snapshot(&owner.capture_snapshot())?;
    assert!(encoded.contains("\"canonical_encoding_version\":3"));
    Ok(encoded)
}

fn generated_v4_canonical() -> TestResult<String> {
    let account = "acct-codec-v4";
    let instrument = "equity:codec-v4";
    let generation = generation()?;
    let leverage = MarginLeverageV1::from_half_units(6)?;
    let command = OrderSubmissionCommandV1::new_with_advanced_spec_and_leverage(
        account.to_owned(),
        instrument.to_owned(),
        OrderType::Market,
        OrderSide::Buy,
        Quantity::from_units(2)?,
        None,
        None,
        None,
        TimeInForce::Gtc,
        generation,
        "v4-submit".to_owned(),
        1,
        0,
        None,
        leverage,
    )?;
    let order_id = format!("ord-{account}-1");
    let reservation = ReservationV1::new_with_leverage(
        format!("res-{order_id}"),
        account.to_owned(),
        generation,
        order_id,
        instrument.to_owned(),
        ReservationKind::OpenMarginLong,
        Quantity::from_units(2)?,
        Price::from_raw(100_000)?,
        Money::from_minor_units(200_000),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        leverage,
        "margin-reservation-v1".to_owned(),
        RISK_POLICY_HASH.to_owned(),
        1,
        1,
        ReservationState::Held,
    )?;
    let mut owner = InMemoryOrderOwner::empty()?;
    let result = owner.submit_margin_long(&command, &reservation, generation, 20)?;
    assert_eq!(result.status(), OrderCommandStatus::Accepted);
    let encoded = encode_order_snapshot(&owner.capture_snapshot())?;
    assert!(encoded.contains("\"canonical_encoding_version\":4"));
    Ok(encoded)
}

fn two_order_canonical_snapshot() -> TestResult<String> {
    let account = "acct-two-orders";
    let instrument = "equity:codec-two";
    let generation = generation()?;
    let mut owner = InMemoryOrderOwner::empty()?;
    for key in ["two-1", "two-2"] {
        let order_id = if key == "two-1" {
            format!("ord-{account}-1")
        } else {
            format!("ord-{account}-2")
        };
        let command = OrderSubmissionCommandV1::new(
            account.to_owned(),
            instrument.to_owned(),
            OrderType::Market,
            OrderSide::Buy,
            Quantity::from_units(2)?,
            None,
            None,
            None,
            TimeInForce::Gtc,
            generation,
            key.to_owned(),
            1,
            0,
        )?;
        let reservation = ReservationV1::new(
            format!("res-{order_id}"),
            account.to_owned(),
            generation,
            order_id,
            instrument.to_owned(),
            ReservationKind::OpenCashBuy,
            Quantity::from_units(2)?,
            Price::from_raw(100_000)?,
            Money::from_minor_units(200_000),
            Money::zero(),
            Money::zero(),
            Money::zero(),
            "cash-reservation-v1".to_owned(),
            RISK_POLICY_HASH.to_owned(),
            1,
            1,
            ReservationState::Held,
        )?;
        let result = owner.submit(&command, &reservation, generation, 20)?;
        assert_eq!(result.status(), OrderCommandStatus::Accepted);
    }
    Ok(encode_order_snapshot(&owner.capture_snapshot())?)
}

fn decode_fixture(source: &str) -> TestResult<RuntimeCashOrderSnapshotV1> {
    decode_order_snapshot(canonical_fixture(source)).map_err(Into::into)
}

fn decode_named_corpus(label: &str) -> TestResult<RuntimeCashOrderSnapshotV1> {
    let corpus = canonical_corpus()?;
    let canonical = corpus
        .iter()
        .find_map(|(name, source)| (name == label).then_some(source.as_str()))
        .ok_or_else(|| format!("canonical corpus entry {label} is missing"))?;
    decode_order_snapshot(canonical).map_err(Into::into)
}

fn canonical_fixture(source: &str) -> &str {
    source.trim_end_matches(['\r', '\n'])
}

fn generation() -> TestResult<GenerationId> {
    Ok(GenerationId::parse("0000000001")?)
}

fn sample_seed(seed: u64, index: usize) -> TestResult<u64> {
    let factor = u64::try_from(index)?;
    Ok(seed ^ factor.wrapping_mul(0x9e37_79b9_7f4a_7c15))
}

fn verify_random_truncations(label: &str, canonical: &str, seed: u64) -> TestResult<()> {
    let boundaries: Vec<usize> = canonical.char_indices().map(|(index, _)| index).collect();
    if boundaries.is_empty() {
        return Err(format!("{label}: canonical input has no truncation boundary").into());
    }
    let mut rng = DeterministicRng::new(seed);
    for case_index in 0..RANDOM_CASES_PER_SAMPLE {
        let boundary_index = rng.bounded(boundaries.len());
        let end = boundaries
            .get(boundary_index)
            .copied()
            .ok_or("truncation boundary index is missing")?;
        let source = canonical
            .get(..end)
            .ok_or("truncation offset is not a character boundary")?;
        assert_decode_rejected(
            &format!("{label}/random-truncation/seed={seed:#018x}/case={case_index}/end={end}"),
            source,
        )?;
    }
    for end in [
        0,
        1,
        2,
        canonical.len().saturating_sub(2),
        canonical.len().saturating_sub(1),
    ] {
        let source = canonical
            .get(..end)
            .ok_or("boundary truncation offset is invalid")?;
        assert_decode_rejected(
            &format!("{label}/boundary-truncation/seed={seed:#018x}/end={end}"),
            source,
        )?;
    }
    Ok(())
}

fn verify_random_bit_flips(label: &str, canonical: &str, seed: u64) -> TestResult<()> {
    let ascii_positions: Vec<usize> = canonical
        .bytes()
        .enumerate()
        .filter_map(|(index, byte)| byte.is_ascii().then_some(index))
        .collect();
    if ascii_positions.is_empty() {
        return Err(format!("{label}: canonical input has no ASCII byte").into());
    }
    let mut rng = DeterministicRng::new(seed);
    for case_index in 0..RANDOM_CASES_PER_SAMPLE {
        let offset = ascii_positions
            .get(rng.bounded(ascii_positions.len()))
            .copied()
            .ok_or("bit-flip offset is missing")?;
        let bit = rng.bounded(7);
        let mut bytes = canonical.as_bytes().to_vec();
        let target = bytes
            .get_mut(offset)
            .ok_or("bit-flip offset escaped canonical bytes")?;
        *target ^= 1_u8 << bit;
        let source = String::from_utf8(bytes)?;
        assert_decode_rejected(
            &format!(
                "{label}/random-bit-flip/seed={seed:#018x}/case={case_index}/offset={offset}/bit={bit}"
            ),
            &source,
        )?;
    }
    Ok(())
}

fn verify_random_replacements(label: &str, canonical: &str, seed: u64) -> TestResult<()> {
    let ascii_positions: Vec<usize> = canonical
        .bytes()
        .enumerate()
        .filter_map(|(index, byte)| byte.is_ascii().then_some(index))
        .collect();
    if ascii_positions.is_empty() {
        return Err(format!("{label}: canonical input has no ASCII byte").into());
    }
    let mut rng = DeterministicRng::new(seed);
    for case_index in 0..RANDOM_CASES_PER_SAMPLE {
        let offset = ascii_positions
            .get(rng.bounded(ascii_positions.len()))
            .copied()
            .ok_or("replacement offset is missing")?;
        let replacement_index = rng.bounded(REPLACEMENT_BYTES.len());
        let mut replacement = REPLACEMENT_BYTES
            .get(replacement_index)
            .copied()
            .ok_or("replacement byte is missing")?;
        let mut bytes = canonical.as_bytes().to_vec();
        let target = bytes
            .get_mut(offset)
            .ok_or("replacement offset escaped canonical bytes")?;
        if *target == replacement {
            let next = if replacement_index.saturating_add(1) < REPLACEMENT_BYTES.len() {
                replacement_index.saturating_add(1)
            } else {
                0
            };
            replacement = REPLACEMENT_BYTES
                .get(next)
                .copied()
                .ok_or("fallback replacement byte is missing")?;
        }
        *target = replacement;
        let source = String::from_utf8(bytes)?;
        assert_decode_rejected(
            &format!(
                "{label}/random-replacement/seed={seed:#018x}/case={case_index}/offset={offset}/byte={replacement:#04x}"
            ),
            &source,
        )?;
    }
    Ok(())
}

fn verify_random_insertions(label: &str, canonical: &str, seed: u64) -> TestResult<()> {
    let boundaries: Vec<usize> = canonical
        .char_indices()
        .map(|(index, _)| index)
        .chain(std::iter::once(canonical.len()))
        .collect();
    if boundaries.is_empty() {
        return Err(format!("{label}: canonical input has no insertion boundary").into());
    }
    let mut rng = DeterministicRng::new(seed);
    for case_index in 0..RANDOM_CASES_PER_SAMPLE {
        let offset = boundaries
            .get(rng.bounded(boundaries.len()))
            .copied()
            .ok_or("insertion offset is missing")?;
        let insertion = INSERTED_BYTES
            .get(rng.bounded(INSERTED_BYTES.len()))
            .copied()
            .ok_or("inserted byte is missing")?;
        let prefix = canonical
            .get(..offset)
            .ok_or("insertion prefix is invalid")?;
        let suffix = canonical
            .get(offset..)
            .ok_or("insertion suffix is invalid")?;
        let mut source = String::with_capacity(canonical.len().saturating_add(1));
        source.push_str(prefix);
        source.push(char::from(insertion));
        source.push_str(suffix);
        assert_decode_rejected(
            &format!(
                "{label}/random-insertion/seed={seed:#018x}/case={case_index}/offset={offset}/byte={insertion:#04x}"
            ),
            &source,
        )?;
    }
    Ok(())
}

fn verify_random_deletions(label: &str, canonical: &str, seed: u64) -> TestResult<()> {
    let ascii_positions: Vec<usize> = canonical
        .bytes()
        .enumerate()
        .filter_map(|(index, byte)| byte.is_ascii().then_some(index))
        .collect();
    if ascii_positions.is_empty() {
        return Err(format!("{label}: canonical input has no ASCII byte to delete").into());
    }
    let mut rng = DeterministicRng::new(seed);
    for case_index in 0..RANDOM_CASES_PER_SAMPLE {
        let offset = ascii_positions
            .get(rng.bounded(ascii_positions.len()))
            .copied()
            .ok_or("deletion offset is missing")?;
        let suffix_start = offset
            .checked_add(1)
            .ok_or("deletion suffix offset overflowed")?;
        let prefix = canonical
            .get(..offset)
            .ok_or("deletion prefix is invalid")?;
        let suffix = canonical
            .get(suffix_start..)
            .ok_or("deletion suffix is invalid")?;
        let mut source = String::with_capacity(canonical.len().saturating_sub(1));
        source.push_str(prefix);
        source.push_str(suffix);
        assert_decode_rejected(
            &format!("{label}/random-deletion/seed={seed:#018x}/case={case_index}/offset={offset}"),
            &source,
        )?;
    }
    Ok(())
}

fn assert_decode_rejected(label: &str, source: &str) -> TestResult<()> {
    match panic::catch_unwind(AssertUnwindSafe(|| decode_order_snapshot(source))) {
        Ok(Err(_)) => Ok(()),
        Ok(Ok(_)) => Err(format!(
            "{label}: corrupted input unexpectedly decoded as Ok; bytes={}; sha256={:x}",
            source.len(),
            Sha256::digest(source.as_bytes())
        )
        .into()),
        Err(payload) => Err(format!(
            "{label}: decoder panicked instead of returning Err: {}; bytes={}; sha256={:x}",
            panic_message(payload),
            source.len(),
            Sha256::digest(source.as_bytes())
        )
        .into()),
    }
}

fn assert_decode_rejected_with_diagnostic(
    label: &str,
    source: &str,
    expected: &str,
) -> TestResult<()> {
    match panic::catch_unwind(AssertUnwindSafe(|| decode_order_snapshot(source))) {
        Ok(Err(failure)) => {
            let diagnostic = failure.diagnostic().unwrap_or_default();
            if diagnostic.contains(expected) {
                Ok(())
            } else {
                Err(format!(
                    "{label}: expected diagnostic containing {expected:?}, got {diagnostic:?}; sha256={:x}",
                    Sha256::digest(source.as_bytes())
                )
                .into())
            }
        }
        Ok(Ok(_)) => Err(format!(
            "{label}: corrupted input unexpectedly decoded as Ok; sha256={:x}",
            Sha256::digest(source.as_bytes())
        )
        .into()),
        Err(payload) => Err(format!(
            "{label}: decoder panicked instead of returning Err: {}; sha256={:x}",
            panic_message(payload),
            Sha256::digest(source.as_bytes())
        )
        .into()),
    }
}

fn assert_restores_canonically(label: &str, canonical: &str) -> TestResult<()> {
    let snapshot = decode_order_snapshot(canonical)
        .map_err(|failure| failure_context(label, "restore decode", failure))?;
    let owner = InMemoryOrderOwner::restore_snapshot(snapshot.clone())
        .map_err(|failure| failure_context(label, "owner restore", failure))?;
    assert_eq!(
        owner.capture_snapshot(),
        snapshot,
        "{label}: restore changed snapshot"
    );
    assert_eq!(
        encode_order_snapshot(&owner.capture_snapshot())?,
        canonical,
        "{label}: restore changed canonical bytes"
    );
    Ok(())
}

fn assert_restore_succeeds(label: &str, snapshot: &RuntimeCashOrderSnapshotV1) -> TestResult<()> {
    let owner = InMemoryOrderOwner::restore_snapshot(snapshot.clone())
        .map_err(|failure| failure_context(label, "owner restore baseline", failure))?;
    assert_eq!(
        &owner.capture_snapshot(),
        snapshot,
        "{label}: restore changed snapshot"
    );
    Ok(())
}

fn assert_decode_ok_restore_rejected(
    label: &str,
    snapshot: RuntimeCashOrderSnapshotV1,
) -> TestResult<()> {
    let encoded = encode_order_snapshot(&snapshot)
        .map_err(|failure| failure_context(label, "mutant encode", failure))?;
    let decoded = decode_order_snapshot(&encoded)
        .map_err(|failure| failure_context(label, "mutant decode expected Ok", failure))?;
    if decoded != snapshot {
        return Err(format!(
            "{label}: canonical decode changed mutant snapshot; encoded sha256={:x}",
            Sha256::digest(encoded.as_bytes())
        )
        .into());
    }
    match panic::catch_unwind(AssertUnwindSafe(|| {
        InMemoryOrderOwner::restore_snapshot(decoded)
    })) {
        Ok(Err(_)) => Ok(()),
        Ok(Ok(_)) => Err(format!(
            "{label}: owner restore unexpectedly accepted inconsistent snapshot; sha256={:x}",
            Sha256::digest(encoded.as_bytes())
        )
        .into()),
        Err(payload) => Err(format!(
            "{label}: owner restore panicked: {}; sha256={:x}",
            panic_message(payload),
            Sha256::digest(encoded.as_bytes())
        )
        .into()),
    }
}

fn assert_snapshot_pipeline_rejects(
    label: &str,
    candidate: TestResult<RuntimeCashOrderSnapshotV1>,
) -> TestResult<()> {
    match candidate {
        Err(_) => Ok(()),
        Ok(snapshot) => assert_decode_ok_restore_rejected(label, snapshot),
    }
}

#[allow(clippy::too_many_arguments)]
fn rebuild_snapshot(
    source: &RuntimeCashOrderSnapshotV1,
    orders: Vec<OrderV2>,
    reservations: Vec<ReservationV1>,
    event_buckets: Vec<OrderEventBucketV1>,
    submissions: Vec<RuntimeOrderSubmissionEvidenceV1>,
    fills: Vec<RuntimeOrderFillEvidenceV1>,
) -> TestResult<RuntimeCashOrderSnapshotV1> {
    Ok(RuntimeCashOrderSnapshotV1::new(
        orders,
        reservations,
        event_buckets,
        submissions,
        fills,
        source.observation_keys().clone(),
        source.next_order_numbers().clone(),
        source.next_sequences().clone(),
        source.next_global_sequence(),
    )?)
}

fn order_variant(
    source: &OrderV2,
    requested_quantity: Quantity,
    remaining_quantity: Quantity,
    status: OrderStatus,
    reason_code: Option<OrderReasonCode>,
) -> TestResult<OrderV2> {
    Ok(OrderV2::new(
        source.account_id().to_owned(),
        source.generation_id(),
        source.order_id().to_owned(),
        source.instrument_id().to_owned(),
        source.order_type(),
        source.side(),
        requested_quantity,
        remaining_quantity,
        source.limit_price(),
        source.trigger_price(),
        source.protection_bps(),
        source.time_in_force(),
        status,
        source.reservation_id().map(str::to_owned),
        source.fill_policy(),
        source.version(),
        source.idempotency_key().to_owned(),
        source.created_moment(),
        source.sequence_no(),
        source.global_sequence_no(),
        reason_code,
    )?)
}

#[allow(clippy::too_many_arguments)]
fn reservation_variant(
    source: &ReservationV1,
    order_id: String,
    kind: ReservationKind,
    reserved_quantity: Quantity,
    margin_amount: Money,
    margin_leverage: MarginLeverageV1,
    reservation_version: u64,
    state: ReservationState,
) -> TestResult<ReservationV1> {
    Ok(ReservationV1::new_with_leverage(
        source.reservation_id().to_owned(),
        source.account_id().to_owned(),
        source.generation_id(),
        order_id,
        source.instrument_id().to_owned(),
        kind,
        reserved_quantity,
        source.reference_price(),
        margin_amount,
        source.fee_buffer(),
        source.impact_buffer(),
        source.cash_buffer(),
        margin_leverage,
        source.risk_policy_id().to_owned(),
        source.risk_policy_hash().to_owned(),
        reservation_version,
        source.created_moment(),
        state,
    )?)
}

fn submission_command_variant(
    source: &OrderSubmissionCommandV1,
    requested_quantity: Quantity,
    margin_leverage: MarginLeverageV1,
) -> TestResult<OrderSubmissionCommandV1> {
    Ok(
        OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
            source.account_id().to_owned(),
            source.instrument_id().to_owned(),
            source.order_type(),
            source.side(),
            requested_quantity,
            source.limit_price(),
            source.trigger_price(),
            source.protection_bps(),
            source.time_in_force(),
            source.generation_id(),
            source.idempotency_key().to_owned(),
            source.created_moment(),
            source.global_sequence_no(),
            source.advanced_spec().cloned(),
            margin_leverage,
            source.fill_policy(),
        )?,
    )
}

#[allow(clippy::too_many_arguments)]
fn event_variant(
    source: &OrderEventV1,
    event_sequence: u64,
    from_status: Option<OrderStatus>,
    to_status: OrderStatus,
    tick: u64,
    reservation_delta: Money,
    trade_id: Option<&str>,
    reason_code: Option<OrderReasonCode>,
) -> TestResult<OrderEventV1> {
    Ok(OrderEventV1::new(
        source.event_id().to_owned(),
        source.order_id().to_owned(),
        event_sequence,
        from_status,
        to_status,
        tick,
        source.attempt_id().map(str::to_owned),
        reservation_delta,
        trade_id.map(str::to_owned),
        reason_code,
        source.correlation_id().to_owned(),
        source.snapshot_hash().map(str::to_owned),
    )?)
}

fn proposal_variant(
    source: &FillProposalV1,
    executable_quantity: Quantity,
    fill_price: Price,
    remainder_instruction_id: Option<&str>,
) -> TestResult<FillProposalV1> {
    Ok(FillProposalV1::new(
        source.proposal_id().to_owned(),
        source.intent_id().to_owned(),
        source.generation_id(),
        source.tick(),
        executable_quantity,
        source.reference_price(),
        fill_price,
        source.temporary_impact_bps(),
        source.requested_permanent_impact_bps(),
        source.realized_permanent_impact_bps(),
        remainder_instruction_id.map(str::to_owned),
        source.participant_liquidity_input_hash().to_owned(),
        source.market_base_snapshot_hash().to_owned(),
    )?)
}

fn fill_command_variant(
    source: &CashFillExecutionCommandV1,
    proposal: FillProposalV1,
    remainder_instruction: Option<sxb_orders::RemainderInstructionV1>,
) -> TestResult<CashFillExecutionCommandV1> {
    Ok(CashFillExecutionCommandV1::new(
        source.account_id().to_owned(),
        source.order_id().to_owned(),
        source.expected_order_version(),
        source.generation_id(),
        source.expected_ledger_version(),
        proposal,
        source.transaction_tick(),
        source.transaction_id().to_owned(),
        source.transaction_idempotency_key().to_owned(),
        source.fill_id().to_owned(),
        source.risk_policy_id().to_owned(),
        source.risk_policy_hash().to_owned(),
        source.execution_snapshot_hash().to_owned(),
        source.expire_remainder(),
        remainder_instruction,
        source.global_sequence_no(),
    )?)
}

#[allow(clippy::too_many_arguments)]
fn fill_variant(
    source: &RuntimeOrderFillEvidenceV1,
    command: CashFillExecutionCommandV1,
    transaction: LedgerTransaction,
    resulting_order_version: u64,
    resulting_order_status: OrderStatus,
    resulting_lot_version: u64,
    resulting_lots: Vec<PositionLotV1>,
) -> TestResult<RuntimeOrderFillEvidenceV1> {
    Ok(RuntimeOrderFillEvidenceV1::new(
        command,
        source.tick_command().cloned(),
        transaction,
        resulting_order_version,
        resulting_order_status,
        resulting_lot_version,
        resulting_lots,
    )?)
}

fn lot_variant(
    source: &PositionLotV1,
    signed_quantity: u64,
    cost_per_unit: Money,
) -> TestResult<PositionLotV1> {
    Ok(PositionLotV1::new(
        source.lot_id().to_owned(),
        source.instrument_id().to_owned(),
        signed_quantity,
        source.opened_tick(),
        cost_per_unit,
        source.source_fill_id().to_owned(),
    )?)
}

fn json_remove_top_level_field(source: &str, key: &str) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let object = value
        .as_object_mut()
        .ok_or("snapshot JSON root is not an object")?;
    if object.remove(key).is_none() {
        return Err(format!("snapshot field {key} is missing").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn json_remove_nested_field(
    source: &str,
    array_key: &str,
    index: usize,
    field: &str,
) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let array = value
        .get_mut(array_key)
        .and_then(Value::as_array_mut)
        .ok_or_else(|| format!("snapshot array {array_key} is missing"))?;
    let object = array
        .get_mut(index)
        .and_then(Value::as_object_mut)
        .ok_or_else(|| format!("snapshot element {array_key}[{index}] is missing"))?;
    if object.remove(field).is_none() {
        return Err(format!("nested field {array_key}[{index}].{field} is missing").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn json_remove_submission_command_field(
    source: &str,
    index: usize,
    field: &str,
) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let submissions = value
        .get_mut("submissions")
        .and_then(Value::as_array_mut)
        .ok_or("snapshot submissions array is missing")?;
    let command = submissions
        .get_mut(index)
        .and_then(|submission| submission.get_mut("command"))
        .and_then(Value::as_object_mut)
        .ok_or_else(|| format!("snapshot submissions[{index}].command is missing"))?;
    if command.remove(field).is_none() {
        return Err(format!("submission command field {field} is missing").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn json_insert_nested_field(
    source: &str,
    array_key: &str,
    index: usize,
    field: &str,
    replacement: Value,
) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let array = value
        .get_mut(array_key)
        .and_then(Value::as_array_mut)
        .ok_or_else(|| format!("snapshot array {array_key} is missing"))?;
    let object = array
        .get_mut(index)
        .and_then(Value::as_object_mut)
        .ok_or_else(|| format!("snapshot element {array_key}[{index}] is missing"))?;
    if object.insert(field.to_owned(), replacement).is_some() {
        return Err(format!("nested field {array_key}[{index}].{field} already exists").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn json_insert_submission_command_field(
    source: &str,
    index: usize,
    field: &str,
    replacement: Value,
) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let submissions = value
        .get_mut("submissions")
        .and_then(Value::as_array_mut)
        .ok_or("snapshot submissions array is missing")?;
    let command = submissions
        .get_mut(index)
        .and_then(|submission| submission.get_mut("command"))
        .and_then(Value::as_object_mut)
        .ok_or_else(|| format!("snapshot submissions[{index}].command is missing"))?;
    if command.insert(field.to_owned(), replacement).is_some() {
        return Err(format!("submission command field {field} already exists").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn json_set_nested_field(
    source: &str,
    array_key: &str,
    index: usize,
    field: &str,
    replacement: Value,
) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let array = value
        .get_mut(array_key)
        .and_then(Value::as_array_mut)
        .ok_or_else(|| format!("snapshot array {array_key} is missing"))?;
    let object = array
        .get_mut(index)
        .and_then(Value::as_object_mut)
        .ok_or_else(|| format!("snapshot element {array_key}[{index}] is missing"))?;
    if object.insert(field.to_owned(), replacement).is_none() {
        return Err(format!("nested field {array_key}[{index}].{field} is missing").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn json_set_submission_command_field(
    source: &str,
    index: usize,
    field: &str,
    replacement: Value,
) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let submissions = value
        .get_mut("submissions")
        .and_then(Value::as_array_mut)
        .ok_or("snapshot submissions array is missing")?;
    let command = submissions
        .get_mut(index)
        .and_then(|submission| submission.get_mut("command"))
        .and_then(Value::as_object_mut)
        .ok_or_else(|| format!("snapshot submissions[{index}].command is missing"))?;
    if command.insert(field.to_owned(), replacement).is_none() {
        return Err(format!("submission command field {field} is missing").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn json_set_top_level_field(source: &str, key: &str, replacement: Value) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let object = value
        .as_object_mut()
        .ok_or("snapshot JSON root is not an object")?;
    if object.insert(key.to_owned(), replacement).is_none() {
        return Err(format!("snapshot field {key} is missing").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn json_insert_top_level_field(source: &str, key: &str, replacement: Value) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let object = value
        .as_object_mut()
        .ok_or("snapshot JSON root is not an object")?;
    if object.insert(key.to_owned(), replacement).is_some() {
        return Err(format!("snapshot field {key} already exists").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn swap_first_two_array_elements(source: &str, marker: &str) -> TestResult<String> {
    let marker_start = source
        .find(marker)
        .ok_or_else(|| format!("array marker {marker:?} is missing"))?;
    let array_start = marker_start
        .checked_add(marker.len())
        .ok_or("array marker offset overflowed")?;
    let bytes = source.as_bytes();
    let mut depth = 0_usize;
    let mut in_string = false;
    let mut escaped = false;
    let mut first_end = None;
    let mut closing = None;

    for (index, byte) in bytes.iter().copied().enumerate().skip(array_start) {
        if in_string {
            if escaped {
                escaped = false;
            } else if byte == b'\\' {
                escaped = true;
            } else if byte == b'"' {
                in_string = false;
            }
            continue;
        }
        match byte {
            b'"' => in_string = true,
            b'[' | b'{' => {
                depth = depth.checked_add(1).ok_or("JSON depth overflowed")?;
            }
            b']' | b'}' => {
                if depth == 0 && byte == b']' {
                    closing = Some(index);
                    break;
                }
                depth = depth.checked_sub(1).ok_or("JSON depth underflowed")?;
            }
            b',' if depth == 0 && first_end.is_none() => {
                first_end = Some(index);
            }
            _ => {}
        }
    }

    let comma = first_end.ok_or("first array separator is missing")?;
    let array_end = closing.ok_or("array closing bracket is missing")?;
    let second_start = comma
        .checked_add(1)
        .ok_or("second array element offset overflowed")?;
    let first = source
        .get(array_start..comma)
        .ok_or("first array element is invalid UTF-8")?;
    let second = source
        .get(second_start..array_end)
        .ok_or("second array element is invalid UTF-8")?;
    let prefix = source
        .get(..array_start)
        .ok_or("array prefix is invalid UTF-8")?;
    let suffix = source
        .get(array_end..)
        .ok_or("array suffix is invalid UTF-8")?;
    let mut result = String::with_capacity(source.len());
    result.push_str(prefix);
    result.push_str(second);
    result.push(',');
    result.push_str(first);
    result.push_str(suffix);
    if result == source {
        return Err("array element swap did not change input".into());
    }
    Ok(result)
}

fn replace_once(source: &str, old: &str, new: &str, label: &str) -> TestResult<String> {
    let replaced = source.replacen(old, new, 1);
    if replaced == source {
        return Err(format!("fixture is missing required {label}").into());
    }
    Ok(replaced)
}

fn failure_context(
    label: &str,
    operation: &str,
    failure: impl Debug,
) -> Box<dyn std::error::Error> {
    format!("{label}: {operation} failed: {failure:?}").into()
}

fn panic_message(payload: Box<dyn Any + Send>) -> String {
    if let Some(message) = payload.downcast_ref::<&str>() {
        return (*message).to_owned();
    }
    if let Some(message) = payload.downcast_ref::<String>() {
        return message.clone();
    }
    "non-string panic payload".to_owned()
}
