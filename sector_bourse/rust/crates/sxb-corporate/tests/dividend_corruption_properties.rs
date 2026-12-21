//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-corporate/tests/dividend_corruption_properties.rs
//! Crate：sxb-corporate
//!
//! 职责：
//!   通过公开编码器构造固定分红 runtime 快照，并执行固定 seed 的字节损坏、重复身份、
//!   归属错误、状态闭合、非法方向/版本/顺序、hash/schema/长度篡改和容量边界回归。
//!
//! 边界与不变量：
//!   测试只持有内存字符串与公开强类型值，不访问游戏、文件、共享文档、Java 或外部依赖；
//!   关键语义负例在保留外层 stateHash 自洽的前提下验证内层校验，避免仅由哈希失配掩盖。
//!
//! 失败与恢复：
//!   每个损坏输入都捕获解码 panic；解码必须返回稳定 Err，不得返回部分 owner 或把
//!   超限集合误判为成功。正例继续验证空 claim 的 PAID action 无需伪造支付回执。
//!
//! 已知风险：
//!   本测试证明公开编解码边界上的损坏拒绝与可达状态闭合，不替代原子持久化、外部账本提交
//!   顺序或玩家进程恢复验证；record inputHash 中含零持仓账户时无法由已保存 claim 反推。
//!
//! 最近修改：2026-12-20 16:35:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::any::Any;
use std::collections::BTreeMap;
use std::error::Error;
use std::panic::{catch_unwind, AssertUnwindSafe};

use serde_json::{json, Value};
use sxb_canonical::CanonicalWriter;
use sxb_corporate::{
    decode_dividend_runtime_snapshot, encode_dividend_runtime_snapshot, DividendActionV1,
    DividendPaymentStatusV1, DividendPositionSnapshotV1, DividendRuntimeError,
    DividendRuntimeErrorCodeV1, DividendRuntimeOwnerV1, DIVIDEND_RUNTIME_SCHEMA_VERSION,
    MAX_DIVIDEND_ACTIONS_V1, MAX_DIVIDEND_CLAIMS_V1, MAX_DIVIDEND_PAYMENT_RECEIPTS_V1,
    MAX_DIVIDEND_RUNTIME_SNAPSHOT_BYTES_V1,
};
use sxb_types::Money;

type TestResult<T> = Result<T, Box<dyn Error>>;

const FIXED_SEED: u64 = 0x5342_5658_4750_3707;
const BIT_FLIP_SEED: u64 = FIXED_SEED ^ 0x4249_545f_464c_4950;
const REPLACE_SEED: u64 = FIXED_SEED ^ 0x5245_504c_4143_4531;
const INSERT_SEED: u64 = FIXED_SEED ^ 0x494e_5345_5254_3031;
const DELETE_SEED: u64 = FIXED_SEED ^ 0x4445_4c45_5445_3031;
const SEEDED_CASES_PER_OPERATION: usize = 192;

const RUNTIME_ID: &str = "dividend-corruption-runtime";
const ANNOUNCED_ACTION: &str = "dividend-01-announced";
const CANCELLED_ACTION: &str = "dividend-02-cancelled";
const FAILED_ACTION: &str = "dividend-03-failed";
const PAID_ACTION: &str = "dividend-04-paid";
const PARTIAL_ACTION: &str = "dividend-05-partial";
const UNPAID_ACTION: &str = "dividend-06-unpaid";

const MINIMAL_ACTION_JSON: &str = r#"{"actionId":"","companyId":"","instrumentId":"","announceDay":0,"recordDay":0,"exDay":0,"payDay":0,"amountPerShareMinorUnits":0,"status":"","actionHash":""}"#;
const MINIMAL_CLAIM_JSON: &str = r#"{"claimId":"","actionId":"","accountId":"","instrumentId":"","quantityUnits":0,"direction":"","amountMinorUnits":0,"recordDay":0,"claimHash":""}"#;
const MINIMAL_PAYMENT_RECEIPT_JSON: &str = r#"{"claimId":"","actionId":"","ledgerTransactionId":null,"status":"","previousCumulativePaidMinorUnits":0,"cumulativePaidMinorUnits":0,"paymentAmountMinorUnits":0,"remainingMinorUnits":0,"observedDay":0,"receiptHash":""}"#;

struct Fixture {
    owner: DividendRuntimeOwnerV1,
    encoded: String,
    document: Value,
}

struct DeterministicRng {
    state: u64,
}

impl DeterministicRng {
    const fn new(seed: u64) -> Self {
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
        let Ok(upper_u64) = u64::try_from(upper) else {
            return 0;
        };
        let Some(remainder) = self.next_u64().checked_rem(upper_u64) else {
            return 0;
        };
        usize::try_from(remainder).unwrap_or(0)
    }
}

#[test]
fn fixed_seed_corruption_mutations_fail_closed_without_panicking() -> TestResult<()> {
    let fixture = fixture()?;
    assert!(fixture.encoded.is_ascii());
    assert_eq!(
        decode_dividend_runtime_snapshot(&fixture.encoded)?,
        fixture.owner
    );

    for end in 0..fixture.encoded.len() {
        let prefix = fixture
            .encoded
            .get(..end)
            .ok_or("truncation boundary escaped snapshot bytes")?;
        let _ = assert_decode_rejected(&format!("truncate/end={end}"), prefix, None)?;
    }

    for (seed, operation) in [
        (BIT_FLIP_SEED, "bit-flip"),
        (REPLACE_SEED, "replace"),
        (INSERT_SEED, "insert"),
        (DELETE_SEED, "delete"),
    ] {
        let mut rng = DeterministicRng::new(seed);
        for case_index in 0..SEEDED_CASES_PER_OPERATION {
            let mut mutated = fixture.encoded.as_bytes().to_vec();
            let offset = match operation {
                "bit-flip" => {
                    let offset = rng.bounded(mutated.len());
                    let bit = rng.bounded(8);
                    mutated[offset] ^= 1 << bit;
                    format!("offset={offset}/bit={bit}")
                }
                "replace" => {
                    let offset = rng.bounded(mutated.len());
                    let original = mutated[offset];
                    let mut replacement = 0x21 + u8::try_from(rng.bounded(94))?;
                    if replacement == original {
                        replacement = if replacement == 0x7e {
                            0x21
                        } else {
                            replacement + 1
                        };
                    }
                    mutated[offset] = replacement;
                    format!("offset={offset}/byte={replacement:#04x}")
                }
                "insert" => {
                    let offset = rng.bounded(mutated.len() + 1);
                    let inserted = 0x20 + u8::try_from(rng.bounded(95))?;
                    mutated.insert(offset, inserted);
                    format!("offset={offset}/byte={inserted:#04x}")
                }
                "delete" => {
                    let offset = rng.bounded(mutated.len());
                    let removed = mutated.remove(offset);
                    format!("offset={offset}/byte={removed:#04x}")
                }
                _ => return Err("unknown fixed-seed mutation operation".into()),
            };
            let label = format!(
                "fixed-seed/seed={seed:#018x}/case={case_index}/operation={operation}/{offset}"
            );
            assert_bytes_rejected(&label, &mutated)?;
        }
    }
    Ok(())
}

#[test]
fn duplicate_identities_and_claim_ownership_errors_are_rejected() -> TestResult<()> {
    let fixture = fixture()?;

    for (field, expected_diagnostic) in [
        ("actions", "duplicate dividend action identity"),
        ("claims", "duplicate dividend claim identity"),
        ("recordReceipts", "duplicate record-day receipt identity"),
        ("paymentReceipts", "duplicate payment receipt identity"),
    ] {
        let mut document = fixture.document.clone();
        let duplicate = document
            .get(field)
            .and_then(Value::as_array)
            .and_then(|values| values.first())
            .cloned()
            .ok_or_else(|| format!("{field} fixture is empty"))?;
        document
            .get_mut(field)
            .and_then(Value::as_array_mut)
            .ok_or_else(|| format!("{field} is not an array"))?
            .push(duplicate);
        let source = serde_json::to_string(&document)?;
        let failure = assert_decode_rejected(
            &format!("duplicate/{field}"),
            &source,
            Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
        )?;
        assert!(
            failure.diagnostic().contains(expected_diagnostic),
            "{field}: {}",
            failure.diagnostic()
        );
    }

    let mut wrong_action = fixture.document.clone();
    let partial_claim_index = find_named_index(
        document_array(&wrong_action, "claims")?,
        "actionId",
        PARTIAL_ACTION,
    )?;
    wrong_action["claims"][partial_claim_index]["actionId"] =
        Value::String(UNPAID_ACTION.to_owned());
    refresh_state_hash(&mut wrong_action)?;
    let source = serde_json::to_string(&wrong_action)?;
    let failure = assert_decode_rejected(
        "claim/wrong-action",
        &source,
        Some(DividendRuntimeErrorCodeV1::RegistryRejected),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("instrument differs from action"),
        "{}",
        failure.diagnostic()
    );

    let mut missing_action = fixture.document.clone();
    let claim_index = find_named_index(
        document_array(&missing_action, "claims")?,
        "actionId",
        PARTIAL_ACTION,
    )?;
    missing_action["claims"][claim_index]["actionId"] =
        Value::String("dividend-missing-action".to_owned());
    refresh_state_hash(&mut missing_action)?;
    let source = serde_json::to_string(&missing_action)?;
    let failure = assert_decode_rejected(
        "claim/missing-action",
        &source,
        Some(DividendRuntimeErrorCodeV1::RegistryRejected),
    )?;
    assert!(
        failure.diagnostic().contains("unknown action"),
        "{}",
        failure.diagnostic()
    );

    let mut wrong_instrument = fixture.document.clone();
    let claim_index = find_named_index(
        document_array(&wrong_instrument, "claims")?,
        "actionId",
        PARTIAL_ACTION,
    )?;
    wrong_instrument["claims"][claim_index]["instrumentId"] =
        Value::String("equity:unpaid".to_owned());
    refresh_state_hash(&mut wrong_instrument)?;
    let source = serde_json::to_string(&wrong_instrument)?;
    let failure = assert_decode_rejected(
        "claim/wrong-instrument",
        &source,
        Some(DividendRuntimeErrorCodeV1::RegistryRejected),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("instrument differs from action"),
        "{}",
        failure.diagnostic()
    );

    let mut cross_record_claim = fixture.document.clone();
    let partial_claim_id = claim_id_for_action(
        document_array(&cross_record_claim, "claims")?,
        PARTIAL_ACTION,
    )?;
    let other_claim_id = claim_id_for_action(
        document_array(&cross_record_claim, "claims")?,
        UNPAID_ACTION,
    )?;
    let record_index = find_named_index(
        document_array(&cross_record_claim, "recordReceipts")?,
        "actionId",
        PARTIAL_ACTION,
    )?;
    cross_record_claim["recordReceipts"][record_index]["claimIds"] =
        Value::Array(vec![Value::String(other_claim_id)]);
    rehash_record_receipt(&mut cross_record_claim, record_index)?;
    refresh_state_hash(&mut cross_record_claim)?;
    let source = serde_json::to_string(&cross_record_claim)?;
    let failure = assert_decode_rejected(
        "record-receipt/cross-action-claim",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("cross-action claim"),
        "{}",
        failure.diagnostic()
    );

    let mut cross_payment_action = fixture.document.clone();
    let payment_index = find_named_index(
        document_array(&cross_payment_action, "paymentReceipts")?,
        "claimId",
        &partial_claim_id,
    )?;
    cross_payment_action["paymentReceipts"][payment_index]["actionId"] =
        Value::String(UNPAID_ACTION.to_owned());
    rehash_payment_receipt(&mut cross_payment_action, payment_index)?;
    refresh_state_hash(&mut cross_payment_action)?;
    let source = serde_json::to_string(&cross_payment_action)?;
    let failure = assert_decode_rejected(
        "payment-receipt/wrong-action",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("does not close with its claim"),
        "{}",
        failure.diagnostic()
    );
    Ok(())
}

#[test]
fn action_status_and_receipt_closure_are_enforced_semantically() -> TestResult<()> {
    let fixture = fixture()?;

    let mut announced_receipt = empty_record_fixture_document()?;
    let action_index = find_named_index(
        document_array(&announced_receipt, "actions")?,
        "actionId",
        "dividend-empty-record",
    )?;
    announced_receipt["actions"][action_index]["status"] = Value::String("ANNOUNCED".to_owned());
    refresh_state_hash(&mut announced_receipt)?;
    let source = serde_json::to_string(&announced_receipt)?;
    let failure = assert_decode_rejected(
        "closure/announced-with-record-receipt",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("announced dividend action"),
        "{}",
        failure.diagnostic()
    );

    let mut missing_record_receipt = fixture.document.clone();
    let receipts = missing_record_receipt
        .get_mut("recordReceipts")
        .and_then(Value::as_array_mut)
        .ok_or("recordReceipts is not an array")?;
    let position = receipts
        .iter()
        .position(|receipt| receipt["actionId"].as_str() == Some(UNPAID_ACTION))
        .ok_or("unpaid record receipt is missing")?;
    receipts.remove(position);
    refresh_state_hash(&mut missing_record_receipt)?;
    let source = serde_json::to_string(&missing_record_receipt)?;
    let failure = assert_decode_rejected(
        "closure/payable-missing-record-receipt",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("missing its frozen input receipt"),
        "{}",
        failure.diagnostic()
    );

    let mut early_payable = recorded_fixture_document()?;
    let action_index = find_named_index(
        document_array(&early_payable, "actions")?,
        "actionId",
        "dividend-recorded",
    )?;
    early_payable["actions"][action_index]["status"] = Value::String("PAYABLE".to_owned());
    refresh_state_hash(&mut early_payable)?;
    let source = serde_json::to_string(&early_payable)?;
    let failure = assert_decode_rejected(
        "closure/payable-before-pay-day",
        &source,
        Some(DividendRuntimeErrorCodeV1::InvalidDay),
    )?;
    assert!(
        failure.diagnostic().contains("pay day"),
        "{}",
        failure.diagnostic()
    );

    for (case, action_id, expected_diagnostic) in [
        ("paid-without-receipt", UNPAID_ACTION, "unpaid claim"),
        ("paid-with-partial-receipt", PARTIAL_ACTION, "unpaid claim"),
    ] {
        let mut document = fixture.document.clone();
        let action_index =
            find_named_index(document_array(&document, "actions")?, "actionId", action_id)?;
        document["actions"][action_index]["status"] = Value::String("PAID".to_owned());
        refresh_state_hash(&mut document)?;
        let source = serde_json::to_string(&document)?;
        let failure = assert_decode_rejected(
            &format!("closure/{case}"),
            &source,
            Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
        )?;
        assert!(
            failure.diagnostic().contains(expected_diagnostic),
            "{case}: {}",
            failure.diagnostic()
        );
    }

    let mut payable_but_paid = fixture.document.clone();
    let paid_action_index = find_named_index(
        document_array(&payable_but_paid, "actions")?,
        "actionId",
        PAID_ACTION,
    )?;
    payable_but_paid["actions"][paid_action_index]["status"] = Value::String("PAYABLE".to_owned());
    refresh_state_hash(&mut payable_but_paid)?;
    let source = serde_json::to_string(&payable_but_paid)?;
    let failure = assert_decode_rejected(
        "closure/payable-with-all-claims-paid",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("unpaid claim"),
        "{}",
        failure.diagnostic()
    );

    let mut recorded_with_payment = fixture.document.clone();
    let partial_action_index = find_named_index(
        document_array(&recorded_with_payment, "actions")?,
        "actionId",
        PARTIAL_ACTION,
    )?;
    recorded_with_payment["actions"][partial_action_index]["status"] =
        Value::String("RECORDED".to_owned());
    refresh_state_hash(&mut recorded_with_payment)?;
    let source = serde_json::to_string(&recorded_with_payment)?;
    let failure = assert_decode_rejected(
        "closure/recorded-with-payment-receipt",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("payment receipt"),
        "{}",
        failure.diagnostic()
    );

    let mut failed_after_partial = fixture.document.clone();
    let partial_claim_id = claim_id_for_action(
        document_array(&failed_after_partial, "claims")?,
        PARTIAL_ACTION,
    )?;
    let payment_index = find_named_index(
        document_array(&failed_after_partial, "paymentReceipts")?,
        "claimId",
        &partial_claim_id,
    )?;
    failed_after_partial["paymentReceipts"][payment_index]["status"] =
        Value::String("FAILED".to_owned());
    failed_after_partial["paymentReceipts"][payment_index]["previousCumulativePaidMinorUnits"] =
        json!(20);
    failed_after_partial["paymentReceipts"][payment_index]["cumulativePaidMinorUnits"] = json!(20);
    failed_after_partial["paymentReceipts"][payment_index]["paymentAmountMinorUnits"] = json!(0);
    failed_after_partial["paymentReceipts"][payment_index]["remainingMinorUnits"] = json!(30);
    rehash_payment_receipt(&mut failed_after_partial, payment_index)?;
    refresh_state_hash(&mut failed_after_partial)?;
    let source = serde_json::to_string(&failed_after_partial)?;
    let failure = assert_decode_rejected(
        "closure/failed-after-partial",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("failed payment receipt"),
        "{}",
        failure.diagnostic()
    );

    let mut mismatched_claim_closure = fixture.document.clone();
    let payment_index = find_named_index(
        document_array(&mismatched_claim_closure, "paymentReceipts")?,
        "claimId",
        &partial_claim_id,
    )?;
    mismatched_claim_closure["paymentReceipts"][payment_index]["remainingMinorUnits"] = json!(31);
    rehash_payment_receipt(&mut mismatched_claim_closure, payment_index)?;
    refresh_state_hash(&mut mismatched_claim_closure)?;
    let source = serde_json::to_string(&mismatched_claim_closure)?;
    let failure = assert_decode_rejected(
        "closure/payment-receipt-claim-amount",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("does not close with its claim"),
        "{}",
        failure.diagnostic()
    );

    let mut wrong_record_day = fixture.document.clone();
    let record_index = find_named_index(
        document_array(&wrong_record_day, "recordReceipts")?,
        "actionId",
        UNPAID_ACTION,
    )?;
    wrong_record_day["recordReceipts"][record_index]["recordDay"] = json!(3);
    rehash_record_receipt(&mut wrong_record_day, record_index)?;
    refresh_state_hash(&mut wrong_record_day)?;
    let source = serde_json::to_string(&wrong_record_day)?;
    let failure = assert_decode_rejected(
        "closure/record-receipt-wrong-day",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("record receipt day"),
        "{}",
        failure.diagnostic()
    );

    let mut early_observation = fixture.document.clone();
    let payment_index = find_named_index(
        document_array(&early_observation, "paymentReceipts")?,
        "claimId",
        &partial_claim_id,
    )?;
    early_observation["paymentReceipts"][payment_index]["observedDay"] = json!(3);
    rehash_payment_receipt(&mut early_observation, payment_index)?;
    refresh_state_hash(&mut early_observation)?;
    let source = serde_json::to_string(&early_observation)?;
    let failure = assert_decode_rejected(
        "closure/payment-before-pay-day",
        &source,
        Some(DividendRuntimeErrorCodeV1::InvalidDay),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("outside the runtime timeline"),
        "{}",
        failure.diagnostic()
    );

    let mut bad_record_high_water = fixture.document.clone();
    bad_record_high_water["lastRecordDay"] = json!(3);
    refresh_state_hash(&mut bad_record_high_water)?;
    let source = serde_json::to_string(&bad_record_high_water)?;
    let failure = assert_decode_rejected(
        "closure/record-high-water",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("record-day high water"),
        "{}",
        failure.diagnostic()
    );

    let mut bad_payment_high_water = fixture.document.clone();
    bad_payment_high_water["lastPaymentDay"] = json!(3);
    refresh_state_hash(&mut bad_payment_high_water)?;
    let source = serde_json::to_string(&bad_payment_high_water)?;
    let failure = assert_decode_rejected(
        "closure/payment-high-water",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("payment-day high water"),
        "{}",
        failure.diagnostic()
    );

    let mut unsourced_payment_high_water = fixture.document.clone();
    unsourced_payment_high_water["paymentReceipts"] = Value::Array(Vec::new());
    let paid_action_index = find_named_index(
        document_array(&unsourced_payment_high_water, "actions")?,
        "actionId",
        PAID_ACTION,
    )?;
    unsourced_payment_high_water["actions"][paid_action_index]["status"] =
        Value::String("PAYABLE".to_owned());
    refresh_state_hash(&mut unsourced_payment_high_water)?;
    let source = serde_json::to_string(&unsourced_payment_high_water)?;
    let failure = assert_decode_rejected(
        "closure/unsourced-payment-high-water",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("payment-day high water"),
        "{}",
        failure.diagnostic()
    );
    Ok(())
}

#[test]
fn invalid_direction_version_and_order_are_rejected() -> TestResult<()> {
    let fixture = fixture()?;

    for direction in ["SIDEWAYS", "receivable"] {
        let mut document = fixture.document.clone();
        let claim_index = find_named_index(
            document_array(&document, "claims")?,
            "actionId",
            PARTIAL_ACTION,
        )?;
        document["claims"][claim_index]["direction"] = Value::String(direction.to_owned());
        let source = serde_json::to_string(&document)?;
        let failure = assert_decode_rejected(
            &format!("direction/{direction}"),
            &source,
            Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
        )?;
        assert!(
            failure
                .diagnostic()
                .contains("unknown dividend claim direction"),
            "{direction}: {}",
            failure.diagnostic()
        );
    }

    let mut flipped_direction = fixture.document.clone();
    let claim_index = find_named_index(
        document_array(&flipped_direction, "claims")?,
        "actionId",
        PARTIAL_ACTION,
    )?;
    flipped_direction["claims"][claim_index]["direction"] = Value::String("PAYABLE".to_owned());
    refresh_state_hash(&mut flipped_direction)?;
    let source = serde_json::to_string(&flipped_direction)?;
    let failure = assert_decode_rejected(
        "direction/quantity-sign-mismatch",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("constructor-derived claim"),
        "{}",
        failure.diagnostic()
    );

    for version in [0, DIVIDEND_RUNTIME_SCHEMA_VERSION + 1] {
        let mut document = fixture.document.clone();
        document["schemaVersion"] = json!(version);
        let source = serde_json::to_string(&document)?;
        let failure = assert_decode_rejected(
            &format!("schema-version/{version}"),
            &source,
            Some(DividendRuntimeErrorCodeV1::UnsupportedVersion),
        )?;
        assert!(
            failure.diagnostic().contains("schema is not supported"),
            "{version}: {}",
            failure.diagnostic()
        );
    }

    for (case, field, value) in [
        ("announce-after-record", "announceDay", json!(3)),
        ("record-at-ex", "recordDay", json!(3)),
        ("ex-after-pay", "exDay", json!(5)),
    ] {
        let mut document = fixture.document.clone();
        let action_index = find_named_index(
            document_array(&document, "actions")?,
            "actionId",
            UNPAID_ACTION,
        )?;
        document["actions"][action_index][field] = value;
        let source = serde_json::to_string(&document)?;
        let failure = assert_decode_rejected(
            &format!("action-day-order/{case}"),
            &source,
            Some(DividendRuntimeErrorCodeV1::RegistryRejected),
        )?;
        assert!(
            failure.diagnostic().contains("day ordering is invalid"),
            "{case}: {}",
            failure.diagnostic()
        );
    }

    for field in [
        "actions",
        "claims",
        "recordReceipts",
        "paymentReceipts",
        "domainClaims",
    ] {
        let mut document = fixture.document.clone();
        let values = document
            .get_mut(field)
            .and_then(Value::as_array_mut)
            .ok_or_else(|| format!("{field} is not an array"))?;
        if values.len() < 2 {
            return Err(format!("{field} needs at least two entries for order test").into());
        }
        values.swap(0, 1);
        let source = serde_json::to_string(&document)?;
        let failure = assert_decode_rejected(
            &format!("unsorted/{field}"),
            &source,
            Some(DividendRuntimeErrorCodeV1::NonCanonicalJson),
        )?;
        assert!(
            failure.diagnostic().contains("not in canonical byte form"),
            "{field}: {}",
            failure.diagnostic()
        );
    }

    let mut unsorted_claim_ids = fixture.document.clone();
    let record_index = find_named_index(
        document_array(&unsorted_claim_ids, "recordReceipts")?,
        "actionId",
        PAID_ACTION,
    )?;
    let claim_ids = unsorted_claim_ids["recordReceipts"][record_index]["claimIds"]
        .as_array()
        .cloned()
        .ok_or("paid record receipt claimIds is not an array")?;
    if claim_ids.len() != 2 {
        return Err("paid record receipt must contain two claim IDs".into());
    }
    unsorted_claim_ids["recordReceipts"][record_index]["claimIds"] =
        Value::Array(vec![claim_ids[1].clone(), claim_ids[0].clone()]);
    rehash_record_receipt(&mut unsorted_claim_ids, record_index)?;
    refresh_state_hash(&mut unsorted_claim_ids)?;
    let source = serde_json::to_string(&unsorted_claim_ids)?;
    let failure = assert_decode_rejected(
        "record-receipt/unsorted-claim-ids",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("strictly sorted"),
        "{}",
        failure.diagnostic()
    );

    let mut duplicate_claim_ids = fixture.document.clone();
    duplicate_claim_ids["recordReceipts"][record_index]["claimIds"] =
        Value::Array(vec![claim_ids[0].clone(), claim_ids[0].clone()]);
    rehash_record_receipt(&mut duplicate_claim_ids, record_index)?;
    refresh_state_hash(&mut duplicate_claim_ids)?;
    let source = serde_json::to_string(&duplicate_claim_ids)?;
    let failure = assert_decode_rejected(
        "record-receipt/duplicate-claim-ids",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("strictly sorted"),
        "{}",
        failure.diagnostic()
    );

    let mut oversized_runtime_id = fixture.document.clone();
    oversized_runtime_id["runtimeId"] = Value::String("r".repeat(129));
    refresh_state_hash(&mut oversized_runtime_id)?;
    let source = serde_json::to_string(&oversized_runtime_id)?;
    let failure = assert_decode_rejected(
        "identifier/runtime-id-oversize",
        &source,
        Some(DividendRuntimeErrorCodeV1::InvalidInput),
    )?;
    assert!(
        failure.diagnostic().contains("bounded visible ASCII"),
        "{}",
        failure.diagnostic()
    );

    let mut spaced_runtime_id = fixture.document.clone();
    spaced_runtime_id["runtimeId"] = Value::String("invalid runtime".to_owned());
    refresh_state_hash(&mut spaced_runtime_id)?;
    let source = serde_json::to_string(&spaced_runtime_id)?;
    let failure = assert_decode_rejected(
        "identifier/runtime-id-space",
        &source,
        Some(DividendRuntimeErrorCodeV1::InvalidInput),
    )?;
    assert!(
        failure.diagnostic().contains("bounded visible ASCII"),
        "{}",
        failure.diagnostic()
    );
    Ok(())
}

#[test]
fn hash_schema_and_snapshot_length_tampering_are_rejected() -> TestResult<()> {
    let fixture = fixture()?;

    let mut state_hash = fixture.document.clone();
    state_hash["stateHash"] = Value::String(flip_hex_char(fixture.owner.state_hash())?);
    let source = serde_json::to_string(&state_hash)?;
    let failure = assert_decode_rejected(
        "hash/state",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("state hash mismatch"),
        "{}",
        failure.diagnostic()
    );

    let mut action_hash = fixture.document.clone();
    action_hash["actions"][0]["actionHash"] = Value::String(flip_hex_char(str_field(
        &action_hash["actions"][0],
        "actionHash",
    )?)?);
    refresh_state_hash(&mut action_hash)?;
    let source = serde_json::to_string(&action_hash)?;
    let failure = assert_decode_rejected(
        "hash/action",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("action hash mismatch"),
        "{}",
        failure.diagnostic()
    );

    let mut claim_hash = fixture.document.clone();
    claim_hash["claims"][0]["claimHash"] = Value::String(flip_hex_char(str_field(
        &claim_hash["claims"][0],
        "claimHash",
    )?)?);
    refresh_state_hash(&mut claim_hash)?;
    let source = serde_json::to_string(&claim_hash)?;
    let failure = assert_decode_rejected(
        "hash/claim",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure.diagnostic().contains("constructor-derived claim"),
        "{}",
        failure.diagnostic()
    );

    let mut domain_hash = fixture.document.clone();
    domain_hash["domainClaims"][0]["payloadHash"] = Value::String(flip_hex_char(str_field(
        &domain_hash["domainClaims"][0],
        "payloadHash",
    )?)?);
    refresh_state_hash(&mut domain_hash)?;
    let source = serde_json::to_string(&domain_hash)?;
    let failure = assert_decode_rejected(
        "hash/domain-claim-payload",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("dividend domain claim payload hash mismatch"),
        "{}",
        failure.diagnostic()
    );

    let mut record_receipt_hash = fixture.document.clone();
    record_receipt_hash["recordReceipts"][0]["receiptHash"] = Value::String(flip_hex_char(
        str_field(&record_receipt_hash["recordReceipts"][0], "receiptHash")?,
    )?);
    refresh_state_hash(&mut record_receipt_hash)?;
    let source = serde_json::to_string(&record_receipt_hash)?;
    let failure = assert_decode_rejected(
        "hash/record-receipt",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("record receipt hash mismatch"),
        "{}",
        failure.diagnostic()
    );

    let mut record_input_hash = fixture.document.clone();
    record_input_hash["recordReceipts"][0]["inputHash"] = Value::String(flip_hex_char(str_field(
        &record_input_hash["recordReceipts"][0],
        "inputHash",
    )?)?);
    refresh_state_hash(&mut record_input_hash)?;
    let source = serde_json::to_string(&record_input_hash)?;
    let failure = assert_decode_rejected(
        "hash/record-input",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("record receipt hash mismatch"),
        "{}",
        failure.diagnostic()
    );

    let mut payment_receipt_hash = fixture.document.clone();
    payment_receipt_hash["paymentReceipts"][0]["receiptHash"] = Value::String(flip_hex_char(
        str_field(&payment_receipt_hash["paymentReceipts"][0], "receiptHash")?,
    )?);
    refresh_state_hash(&mut payment_receipt_hash)?;
    let source = serde_json::to_string(&payment_receipt_hash)?;
    let failure = assert_decode_rejected(
        "hash/payment-receipt",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("payment receipt hash mismatch"),
        "{}",
        failure.diagnostic()
    );

    let mut unknown_field = fixture.document.clone();
    unknown_field["unexpected"] = json!(true);
    let source = serde_json::to_string(&unknown_field)?;
    let _ = assert_decode_rejected(
        "schema/unknown-field",
        &source,
        Some(DividendRuntimeErrorCodeV1::NonCanonicalJson),
    )?;

    let mut missing_field = fixture.document.clone();
    let removed = missing_field
        .as_object_mut()
        .ok_or("snapshot root is not an object")?
        .remove("stateHash")
        .ok_or("stateHash is missing")?;
    if removed.is_null() {
        return Err("stateHash fixture unexpectedly null".into());
    }
    let source = serde_json::to_string(&missing_field)?;
    let _ = assert_decode_rejected(
        "schema/missing-field",
        &source,
        Some(DividendRuntimeErrorCodeV1::NonCanonicalJson),
    )?;

    let duplicate_key = fixture.encoded.replacen(
        "\"schemaVersion\":2",
        "\"schemaVersion\":2,\"schemaVersion\":2",
        1,
    );
    assert_ne!(duplicate_key, fixture.encoded);
    let _ = assert_decode_rejected(
        "schema/duplicate-key",
        &duplicate_key,
        Some(DividendRuntimeErrorCodeV1::NonCanonicalJson),
    )?;

    let _ = assert_decode_rejected(
        "length/empty",
        "",
        Some(DividendRuntimeErrorCodeV1::NonCanonicalJson),
    )?;
    let trailing = format!("{} ", fixture.encoded);
    let _ = assert_decode_rejected(
        "canonical/trailing-space",
        &trailing,
        Some(DividendRuntimeErrorCodeV1::NonCanonicalJson),
    )?;
    let oversized = " ".repeat(MAX_DIVIDEND_RUNTIME_SNAPSHOT_BYTES_V1 + 1);
    let _ = assert_decode_rejected(
        "length/snapshot-over-limit",
        &oversized,
        Some(DividendRuntimeErrorCodeV1::NonCanonicalJson),
    )?;

    let mut short_state_hash = fixture.document.clone();
    short_state_hash["stateHash"] = Value::String("0".repeat(63));
    let source = serde_json::to_string(&short_state_hash)?;
    let failure = assert_decode_rejected(
        "length/state-hash-short",
        &source,
        Some(DividendRuntimeErrorCodeV1::InvalidInput),
    )?;
    assert!(
        failure.diagnostic().contains("64 lower-case hexadecimal"),
        "{}",
        failure.diagnostic()
    );
    Ok(())
}

#[test]
fn business_collection_limits_are_exact_errors_not_success() -> TestResult<()> {
    let action_boundary = capacity_document(MAX_DIVIDEND_ACTIONS_V1, 0, 0)?;
    let boundary_failure =
        assert_decode_rejected("capacity/actions-at-limit-content", &action_boundary, None)?;
    assert_ne!(
        boundary_failure.code(),
        DividendRuntimeErrorCodeV1::LimitExceeded,
        "content at the exact configured boundary must reach semantic validation"
    );

    for (case, actions, claims, payment_receipts) in [
        ("actions-plus-one", MAX_DIVIDEND_ACTIONS_V1 + 1, 0, 0),
        ("claims-plus-one", 0, MAX_DIVIDEND_CLAIMS_V1 + 1, 0),
        (
            "payment-receipts-plus-one",
            0,
            0,
            MAX_DIVIDEND_PAYMENT_RECEIPTS_V1 + 1,
        ),
    ] {
        let source = capacity_document(actions, claims, payment_receipts)?;
        assert!(
            source.len() <= MAX_DIVIDEND_RUNTIME_SNAPSHOT_BYTES_V1,
            "{case} fixture unexpectedly exceeds the snapshot byte bound"
        );
        let failure = assert_decode_rejected(
            &format!("capacity/{case}"),
            &source,
            Some(DividendRuntimeErrorCodeV1::LimitExceeded),
        )?;
        assert!(
            failure
                .diagnostic()
                .contains("collection exceeds its bound"),
            "{case}: {}",
            failure.diagnostic()
        );
    }
    Ok(())
}

#[test]
fn domain_claim_duplicates_missing_coverage_and_invalid_payloads_are_rejected() -> TestResult<()> {
    let fixture = fixture()?;

    let mut duplicate = fixture.document.clone();
    let domain_claims = duplicate["domainClaims"]
        .as_array_mut()
        .ok_or("domainClaims is not an array")?;
    let first = domain_claims
        .first()
        .cloned()
        .ok_or("domain claim fixture is missing")?;
    domain_claims.push(first);
    let source = serde_json::to_string(&duplicate)?;
    let failure = assert_decode_rejected(
        "domain-claim/duplicate",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("duplicate dividend income domain claim"),
        "{}",
        failure.diagnostic()
    );

    let mut missing = fixture.document.clone();
    missing["domainClaims"]
        .as_array_mut()
        .ok_or("domainClaims is not an array")?
        .remove(0);
    refresh_state_hash(&mut missing)?;
    let source = serde_json::to_string(&missing)?;
    let failure = assert_decode_rejected(
        "domain-claim/missing-explicit",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("missing its income domain ownership"),
        "{}",
        failure.diagnostic()
    );

    let mut invalid_domain = fixture.document.clone();
    invalid_domain["domainClaims"][0]["domain"] = Value::String("UNKNOWN_DOMAIN".to_owned());
    let source = serde_json::to_string(&invalid_domain)?;
    let failure = assert_decode_rejected(
        "domain-claim/unknown-domain",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("unknown dividend income domain kind"),
        "{}",
        failure.diagnostic()
    );

    let mut explicit_mark = fixture.document.clone();
    explicit_mark["domainClaims"][0]["cleanMarkRaw"] = Value::Number(1.into());
    let source = serde_json::to_string(&explicit_mark)?;
    let failure = assert_decode_rejected(
        "domain-claim/explicit-mark",
        &source,
        Some(DividendRuntimeErrorCodeV1::CorruptedSnapshot),
    )?;
    assert!(
        failure
            .diagnostic()
            .contains("must not carry a valuation mark"),
        "{}",
        failure.diagnostic()
    );
    Ok(())
}

#[test]
fn paid_empty_action_without_fake_payment_receipt_still_round_trips() -> TestResult<()> {
    let mut owner = DividendRuntimeOwnerV1::new("dividend-empty-paid-runtime".to_owned())?;
    owner.register_action(action("dividend-empty-paid", "equity:empty-paid", 2, 4)?)?;
    owner.advance_to(1)?;
    owner.advance_to(2)?;
    let frozen =
        owner.freeze_record_day("dividend-empty-paid", 2, &DividendPositionSnapshotV1::new())?;
    if !frozen.claims().is_empty() {
        return Err("empty position fixture generated claims".into());
    }
    owner.advance_to(4)?;
    owner.mark_action_paid("dividend-empty-paid", 4)?;
    assert_eq!(owner.last_payment_day(), Some(4));
    assert!(owner.payment_receipts().is_empty());

    let encoded = encode_dividend_runtime_snapshot(&owner)?;
    assert_eq!(decode_dividend_runtime_snapshot(&encoded)?, owner);
    Ok(())
}

fn fixture() -> TestResult<Fixture> {
    let mut owner = DividendRuntimeOwnerV1::new(RUNTIME_ID.to_owned())?;
    for (action_id, instrument_id, record_day, pay_day) in [
        (ANNOUNCED_ACTION, "equity:announced", 8, 10),
        (CANCELLED_ACTION, "equity:cancelled", 8, 10),
        (FAILED_ACTION, "equity:failed", 2, 4),
        (PAID_ACTION, "equity:paid", 2, 4),
        (PARTIAL_ACTION, "equity:partial", 2, 4),
        (UNPAID_ACTION, "equity:unpaid", 2, 4),
    ] {
        owner.register_action(action(action_id, instrument_id, record_day, pay_day)?)?;
    }
    owner.advance_to(1)?;
    owner.cancel_action(CANCELLED_ACTION, 1)?;
    owner.advance_to(2)?;
    owner.freeze_record_day(
        FAILED_ACTION,
        2,
        &positions("equity:failed", &[("acct-failed", 10)]),
    )?;
    owner.freeze_record_day(
        PAID_ACTION,
        2,
        &positions(
            "equity:paid",
            &[("acct-paid-long", 10), ("acct-paid-short", -4)],
        ),
    )?;
    owner.freeze_record_day(
        PARTIAL_ACTION,
        2,
        &positions("equity:partial", &[("acct-partial", 5)]),
    )?;
    owner.freeze_record_day(
        UNPAID_ACTION,
        2,
        &positions("equity:unpaid", &[("acct-unpaid", 7)]),
    )?;
    owner.advance_to(4)?;

    let failed_claim = claim_id(&owner, FAILED_ACTION, "acct-failed")?;
    owner.record_payment_result(
        &failed_claim,
        None,
        DividendPaymentStatusV1::Failed,
        Money::zero(),
        4,
    )?;

    let paid_long_claim = claim_id(&owner, PAID_ACTION, "acct-paid-long")?;
    let paid_long_amount = owner
        .registry()
        .claim(&paid_long_claim)
        .ok_or("paid long claim is missing")?
        .amount();
    owner.record_payment_result(
        &paid_long_claim,
        Some("ledger-paid-long".to_owned()),
        DividendPaymentStatusV1::Paid,
        paid_long_amount,
        4,
    )?;
    let paid_short_claim = claim_id(&owner, PAID_ACTION, "acct-paid-short")?;
    let paid_short_amount = owner
        .registry()
        .claim(&paid_short_claim)
        .ok_or("paid short claim is missing")?
        .amount();
    owner.record_payment_result(
        &paid_short_claim,
        Some("ledger-paid-short".to_owned()),
        DividendPaymentStatusV1::Paid,
        paid_short_amount,
        4,
    )?;

    let partial_claim = claim_id(&owner, PARTIAL_ACTION, "acct-partial")?;
    owner.record_payment_result(
        &partial_claim,
        Some("ledger-partial".to_owned()),
        DividendPaymentStatusV1::PartiallyPaid,
        Money::from_minor_units(20),
        4,
    )?;

    let encoded = encode_dividend_runtime_snapshot(&owner)?;
    let document: Value = serde_json::from_str(&encoded)?;
    Ok(Fixture {
        owner,
        encoded,
        document,
    })
}

fn empty_record_fixture_document() -> TestResult<Value> {
    let mut owner = DividendRuntimeOwnerV1::new("dividend-empty-record-runtime".to_owned())?;
    owner.register_action(action(
        "dividend-empty-record",
        "equity:empty-record",
        2,
        4,
    )?)?;
    owner.advance_to(1)?;
    owner.advance_to(2)?;
    owner.freeze_record_day(
        "dividend-empty-record",
        2,
        &DividendPositionSnapshotV1::new(),
    )?;
    let encoded = encode_dividend_runtime_snapshot(&owner)?;
    Ok(serde_json::from_str(&encoded)?)
}

fn recorded_fixture_document() -> TestResult<Value> {
    let mut owner = DividendRuntimeOwnerV1::new("dividend-recorded-runtime".to_owned())?;
    owner.register_action(action("dividend-recorded", "equity:recorded", 2, 4)?)?;
    owner.advance_to(1)?;
    owner.advance_to(2)?;
    owner.freeze_record_day(
        "dividend-recorded",
        2,
        &positions("equity:recorded", &[("acct-recorded", 3)]),
    )?;
    let encoded = encode_dividend_runtime_snapshot(&owner)?;
    Ok(serde_json::from_str(&encoded)?)
}

fn action(
    action_id: &str,
    instrument_id: &str,
    record_day: u64,
    pay_day: u64,
) -> TestResult<DividendActionV1> {
    let ex_day = record_day
        .checked_add(1)
        .ok_or("fixture ex day overflowed")?;
    Ok(DividendActionV1::new(
        action_id.to_owned(),
        "company-dividend-corruption".to_owned(),
        instrument_id.to_owned(),
        1,
        record_day,
        ex_day,
        pay_day,
        Money::from_minor_units(10),
    )?)
}

fn positions(instrument_id: &str, values: &[(&str, i64)]) -> DividendPositionSnapshotV1 {
    let mut accounts = BTreeMap::new();
    for (account_id, signed_units) in values {
        accounts.insert((*account_id).to_owned(), *signed_units);
    }
    let mut positions = DividendPositionSnapshotV1::new();
    positions.insert(instrument_id.to_owned(), accounts);
    positions
}

fn claim_id(
    owner: &DividendRuntimeOwnerV1,
    action_id: &str,
    account_id: &str,
) -> TestResult<String> {
    owner
        .registry()
        .claims()
        .values()
        .find(|claim| claim.action_id() == action_id && claim.account_id() == account_id)
        .map(|claim| claim.claim_id().to_owned())
        .ok_or_else(|| format!("claim is missing for {action_id}/{account_id}").into())
}

fn claim_id_for_action(claims: &[Value], action_id: &str) -> TestResult<String> {
    let index = find_named_index(claims, "actionId", action_id)?;
    str_field(&claims[index], "claimId").map(str::to_owned)
}

fn document_array<'a>(document: &'a Value, field: &str) -> TestResult<&'a [Value]> {
    document
        .get(field)
        .and_then(Value::as_array)
        .map(Vec::as_slice)
        .ok_or_else(|| format!("{field} is not an array").into())
}

fn find_named_index(values: &[Value], field: &str, expected: &str) -> TestResult<usize> {
    values
        .iter()
        .position(|value| value[field].as_str() == Some(expected))
        .ok_or_else(|| format!("{field}={expected} entry is missing").into())
}

fn str_field<'a>(value: &'a Value, field: &str) -> TestResult<&'a str> {
    value[field]
        .as_str()
        .ok_or_else(|| format!("{field} is not a string").into())
}

fn i64_field(value: &Value, field: &str) -> TestResult<i64> {
    value[field]
        .as_i64()
        .ok_or_else(|| format!("{field} is not a signed 64-bit integer").into())
}

fn u64_field(value: &Value, field: &str) -> TestResult<u64> {
    value[field]
        .as_u64()
        .ok_or_else(|| format!("{field} is not an unsigned 64-bit integer").into())
}

fn optional_day_i64(value: &Value, field: &str) -> TestResult<Option<i64>> {
    match value[field] {
        Value::Null => Ok(None),
        _ => Ok(Some(i64::try_from(u64_field(value, field)?)?)),
    }
}

fn flip_hex_char(value: &str) -> TestResult<String> {
    let mut bytes = value.as_bytes().to_vec();
    let first = bytes.first_mut().ok_or("hash value is empty")?;
    *first = if *first == b'0' { b'1' } else { b'0' };
    Ok(String::from_utf8(bytes)?)
}

fn refresh_state_hash(document: &mut Value) -> TestResult<()> {
    let state_hash = {
        let schema_version = u32::try_from(u64_field(document, "schemaVersion")?)?;
        let runtime_id = str_field(document, "runtimeId")?;
        let service_day = optional_day_i64(document, "serviceDay")?;
        let last_record_day = optional_day_i64(document, "lastRecordDay")?;
        let last_payment_day = optional_day_i64(document, "lastPaymentDay")?;

        let mut actions = document_array(document, "actions")?
            .iter()
            .map(|action| {
                Ok((
                    str_field(action, "actionId")?.to_owned(),
                    str_field(action, "actionHash")?.to_owned(),
                    str_field(action, "status")?.to_owned(),
                ))
            })
            .collect::<TestResult<Vec<_>>>()?;
        actions.sort_by(|left, right| left.0.cmp(&right.0));

        let mut claims = document_array(document, "claims")?
            .iter()
            .map(|claim| {
                Ok((
                    str_field(claim, "claimId")?.to_owned(),
                    str_field(claim, "claimHash")?.to_owned(),
                ))
            })
            .collect::<TestResult<Vec<_>>>()?;
        claims.sort_by(|left, right| left.0.cmp(&right.0));

        let mut record_receipts = document_array(document, "recordReceipts")?
            .iter()
            .map(|receipt| {
                Ok((
                    str_field(receipt, "actionId")?.to_owned(),
                    str_field(receipt, "receiptHash")?.to_owned(),
                ))
            })
            .collect::<TestResult<Vec<_>>>()?;
        record_receipts.sort_by(|left, right| left.0.cmp(&right.0));

        let mut payment_receipts = document_array(document, "paymentReceipts")?
            .iter()
            .map(|receipt| {
                Ok((
                    str_field(receipt, "claimId")?.to_owned(),
                    str_field(receipt, "receiptHash")?.to_owned(),
                ))
            })
            .collect::<TestResult<Vec<_>>>()?;
        payment_receipts.sort_by(|left, right| left.0.cmp(&right.0));

        let mut domain_claims = document_array(document, "domainClaims")?
            .iter()
            .map(|claim| {
                Ok((
                    str_field(claim, "accountId")?.to_owned(),
                    str_field(claim, "instrumentId")?.to_owned(),
                    i64::try_from(u64_field(claim, "period")?)?,
                    str_field(claim, "payloadHash")?.to_owned(),
                ))
            })
            .collect::<TestResult<Vec<_>>>()?;
        domain_claims
            .sort_by(|left, right| (&left.0, &left.1, left.2).cmp(&(&right.0, &right.1, right.2)));

        let mut writer = CanonicalWriter::new("SXB_DIVIDEND_RUNTIME_V2")?;
        writer.unsigned_int("schemaVersion", schema_version)?;
        writer.text(runtime_id)?;
        writer.optional_signed_long("serviceDay", service_day)?;
        writer.optional_signed_long("lastRecordDay", last_record_day)?;
        writer.optional_signed_long("lastPaymentDay", last_payment_day)?;
        for (action_id, action_hash, status) in actions {
            writer.text(&action_id)?;
            writer.text(&action_hash)?;
            writer.text(&status)?;
        }
        for (claim_id, claim_hash) in claims {
            writer.text(&claim_id)?;
            writer.text(&claim_hash)?;
        }
        for (action_id, receipt_hash) in record_receipts {
            writer.text(&action_id)?;
            writer.text(&receipt_hash)?;
        }
        for (claim_id, receipt_hash) in payment_receipts {
            writer.text(&claim_id)?;
            writer.text(&receipt_hash)?;
        }
        for (account_id, instrument_id, period, payload_hash) in domain_claims {
            writer.text(&account_id)?;
            writer.text(&instrument_id)?;
            writer.signed_long("period", period)?;
            writer.text(&payload_hash)?;
        }
        writer.finish_hex()
    };
    document["stateHash"] = Value::String(state_hash);
    Ok(())
}

fn rehash_record_receipt(document: &mut Value, index: usize) -> TestResult<()> {
    let receipt_hash = {
        let receipt = document["recordReceipts"]
            .get(index)
            .ok_or("record receipt index is missing")?;
        let action_id = str_field(receipt, "actionId")?;
        let record_day = i64::try_from(u64_field(receipt, "recordDay")?)?;
        let input_hash = str_field(receipt, "inputHash")?;
        let claim_ids = receipt["claimIds"]
            .as_array()
            .ok_or("record receipt claimIds is not an array")?;

        let mut writer = CanonicalWriter::new("SXB_DIVIDEND_RECORD_RECEIPT_V1")?;
        writer.text(action_id)?;
        writer.signed_long("recordDay", record_day)?;
        writer.text(input_hash)?;
        writer.unsigned_int("claimCount", u32::try_from(claim_ids.len())?)?;
        for claim_id in claim_ids {
            writer.text(
                claim_id
                    .as_str()
                    .ok_or("record receipt claimId is not a string")?,
            )?;
        }
        writer.finish_hex()
    };
    document["recordReceipts"][index]["receiptHash"] = Value::String(receipt_hash);
    Ok(())
}

fn rehash_payment_receipt(document: &mut Value, index: usize) -> TestResult<()> {
    let receipt_hash = {
        let receipt = document["paymentReceipts"]
            .get(index)
            .ok_or("payment receipt index is missing")?;
        let ledger_transaction_id = match &receipt["ledgerTransactionId"] {
            Value::Null => None,
            Value::String(value) => Some(value.as_str()),
            _ => return Err("ledgerTransactionId is not null or string".into()),
        };
        let mut writer = CanonicalWriter::new("SXB_DIVIDEND_PAYMENT_RECEIPT_V1")?;
        writer.text(str_field(receipt, "claimId")?)?;
        writer.text(str_field(receipt, "actionId")?)?;
        writer.optional_text("ledgerTransactionId", ledger_transaction_id)?;
        writer.text(str_field(receipt, "status")?)?;
        writer.signed_long(
            "previousCumulativePaidAmountMinorUnits",
            i64_field(receipt, "previousCumulativePaidMinorUnits")?,
        )?;
        writer.signed_long(
            "cumulativePaidAmountMinorUnits",
            i64_field(receipt, "cumulativePaidMinorUnits")?,
        )?;
        writer.signed_long(
            "paymentAmountMinorUnits",
            i64_field(receipt, "paymentAmountMinorUnits")?,
        )?;
        writer.signed_long(
            "remainingAmountMinorUnits",
            i64_field(receipt, "remainingMinorUnits")?,
        )?;
        writer.signed_long(
            "observedDay",
            i64::try_from(u64_field(receipt, "observedDay")?)?,
        )?;
        writer.finish_hex()
    };
    document["paymentReceipts"][index]["receiptHash"] = Value::String(receipt_hash);
    Ok(())
}

fn capacity_document(actions: usize, claims: usize, payment_receipts: usize) -> TestResult<String> {
    let capacity = MINIMAL_ACTION_JSON
        .len()
        .saturating_mul(actions)
        .saturating_add(MINIMAL_CLAIM_JSON.len().saturating_mul(claims))
        .saturating_add(
            MINIMAL_PAYMENT_RECEIPT_JSON
                .len()
                .saturating_mul(payment_receipts),
        )
        .saturating_add(512);
    let mut source = String::with_capacity(capacity);
    source.push_str("{\"schemaVersion\":2,\"runtimeId\":\"capacity\",");
    source.push_str("\"serviceDay\":null,\"lastRecordDay\":null,\"lastPaymentDay\":null,");
    append_repeated_array(&mut source, "actions", MINIMAL_ACTION_JSON, actions);
    source.push(',');
    append_repeated_array(&mut source, "claims", MINIMAL_CLAIM_JSON, claims);
    source.push_str(",\"recordReceipts\":[],");
    append_repeated_array(
        &mut source,
        "paymentReceipts",
        MINIMAL_PAYMENT_RECEIPT_JSON,
        payment_receipts,
    );
    source.push_str(",\"domainClaims\":[],\"stateHash\":\"");
    source.push_str(&"0".repeat(64));
    source.push_str("\"}");
    Ok(source)
}

fn append_repeated_array(source: &mut String, field: &str, item: &str, count: usize) {
    source.push('"');
    source.push_str(field);
    source.push_str("\":[");
    for index in 0..count {
        if index != 0 {
            source.push(',');
        }
        source.push_str(item);
    }
    source.push(']');
}

fn assert_decode_rejected(
    label: &str,
    source: &str,
    expected: Option<DividendRuntimeErrorCodeV1>,
) -> TestResult<DividendRuntimeError> {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        decode_dividend_runtime_snapshot(source)
    }));
    let failure = match outcome {
        Ok(Ok(_owner)) => {
            return Err(format!("{label}: corrupted snapshot was accepted as an owner").into());
        }
        Ok(Err(failure)) => failure,
        Err(payload) => {
            return Err(format!("{label}: decoder panicked: {}", panic_message(payload)).into());
        }
    };
    if let Some(expected) = expected {
        if failure.code() != expected {
            return Err(format!(
                "{label}: expected {expected:?}, got {:?} ({})",
                failure.code(),
                failure.diagnostic()
            )
            .into());
        }
    }
    Ok(failure)
}

fn assert_bytes_rejected(label: &str, bytes: &[u8]) -> TestResult<()> {
    if let Ok(source) = std::str::from_utf8(bytes) {
        let _ = assert_decode_rejected(label, source, None)?;
    }
    Ok(())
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
