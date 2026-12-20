//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-funds/tests/codec_corruption_properties.rs
//! Crate：sxb-funds
//!
//! 职责：
//!   通过公开基金书与运行时快照 codec 执行固定 seed 损坏变异，并回归身份、额度、
//!   订单状态、终止记录和 NAV 游标的持久化闭合。
//!
//! 边界与不变量：
//!   测试只构造小型内存 owner 与规范 JSON，不读取存档、文件、Java 或共享文档；
//!   语义负例同步刷新内层实体哈希，使缺失的闭合检查不能被外层哈希失配掩盖。
//!
//! 失败语义：
//!   损坏输入必须返回 Err 且不得 panic；闭合负例必须命中稳定字段和错误类别，
//!   不得把业务容量拒绝或外层哈希失配误算为闭合校验成功。
//!
//! 已知风险：
//!   固定 seed 样本只覆盖公开 codec 的损坏鲁棒性，不替代真实持久化介质或完整变异门禁。
//!
//! 最近修改：2026-12-20
//! SXB-RUST-FILE-HEADER:END

use serde_json::{json, Value};
use std::any::Any;
use std::fmt::Debug;
use std::panic::{self, AssertUnwindSafe};
use sxb_canonical::CanonicalWriter;
use sxb_funds::{
    decode_fund_book, decode_fund_runtime_snapshot, encode_fund_book, encode_fund_runtime_snapshot,
    FundCalendarPolicyV1, FundDefinitionV1, FundError, FundErrorCodeV1, FundFeePolicyV1,
    FundNavSourceV1, FundOrderRequestV1, FundQuotaPolicyV1, FundRuntimeOwnerV1,
    COMPOSITE_INDEX_FUND_ID,
};
use sxb_types::{Money, Price, Quantity, MAX_QUANTITY_UNITS};

type TestResult<T> = Result<T, Box<dyn std::error::Error>>;

const RUNTIME_ID: &str = "fund-property-runtime-v1";
const INDEX_ID: &str = "index-fund-property-v1";
const MONEY_MARKET_POLICY_ID: &str = "money-market-property-v1";
const TERMINATION_ID: &str = "termination-property-v1";
const BOOK_SEED: u64 = 0x4642_4f4f_4b50_3707;
const RUNTIME_SEED: u64 = 0x4652_554e_5450_3707;
const CASES_PER_MUTATION: usize = 96;
const REPLACEMENTS: &[u8] = b"\"\\{}[]:,01x \t\n";
const FUND_BOOK_MAX_BYTES: usize = 32 * 1024 * 1024;
const FUND_RUNTIME_MAX_BYTES: usize = 64 * 1024 * 1024;

struct CodecFixture {
    owner: FundRuntimeOwnerV1,
    book: String,
    runtime: String,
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
        let Ok(divisor) = u64::try_from(upper) else {
            return 0;
        };
        let Some(remainder) = self.next_u64().checked_rem(divisor) else {
            return 0;
        };
        usize::try_from(remainder).unwrap_or(0)
    }
}

#[test]
fn public_codecs_roundtrip_and_fixed_seed_mutations_fail_closed() -> TestResult<()> {
    let fixture = fixture()?;
    assert_eq!(decode_fund_book(&fixture.book)?, *fixture.owner.book());
    assert_eq!(encode_fund_book(fixture.owner.book())?, fixture.book);
    assert_eq!(
        decode_fund_runtime_snapshot(&fixture.runtime)?,
        fixture.owner
    );
    assert_eq!(
        encode_fund_runtime_snapshot(&fixture.owner)?,
        fixture.runtime
    );

    verify_codec(
        "fund-book",
        BOOK_SEED,
        &fixture.book,
        decode_fund_book,
        encode_fund_book,
    )?;
    verify_codec(
        "fund-runtime",
        RUNTIME_SEED,
        &fixture.runtime,
        decode_fund_runtime_snapshot,
        encode_fund_runtime_snapshot,
    )?;
    Ok(())
}

#[test]
fn schema_duplicate_missing_hash_and_noncanonical_corruption_fail_closed() -> TestResult<()> {
    let fixture = fixture()?;
    let book = &fixture.book;
    let runtime = &fixture.runtime;

    let book_cases = vec![
        ("empty", String::new()),
        ("whitespace-only", " \t\r\n".to_owned()),
        ("non-object-root", "[]".to_owned()),
        (
            "unknown-schema-v0",
            replace_once(book, "\"schemaVersion\":1", "\"schemaVersion\":0", "schema")?,
        ),
        (
            "unknown-schema-v2",
            replace_once(book, "\"schemaVersion\":1", "\"schemaVersion\":2", "schema")?,
        ),
        (
            "duplicate-schema",
            replace_once(
                book,
                "\"schemaVersion\":1",
                "\"schemaVersion\":1,\"schemaVersion\":1",
                "schema",
            )?,
        ),
        (
            "unknown-top-level-field",
            json_insert_top_level(book, "unexpected", json!(1))?,
        ),
        (
            "missing-state-hash",
            json_remove_top_level(book, "stateHash")?,
        ),
        (
            "missing-order-nullable",
            json_remove_order_field(book, "acceptedAmount")?,
        ),
        (
            "duplicate-definition",
            duplicate_array_entry(book, "definitions")?,
        ),
        ("duplicate-order", duplicate_array_entry(book, "orders")?),
        (
            "noncanonical-whitespace",
            replace_once(book, "{", "{ ", "top-level opener")?,
        ),
        (
            "escaped-schema-key",
            replace_once(
                book,
                "{\"schemaVersion\":1",
                "{\"\\u0073chemaVersion\":1",
                "top-level opener",
            )?,
        ),
        (
            "escaped-currency-value",
            replace_once(
                book,
                "\"baseCurrency\":\"CR\"",
                "\"baseCurrency\":\"\\u0043R\"",
                "base currency",
            )?,
        ),
        (
            "state-hash-tamper",
            json_set_top_level(book, "stateHash", json!("0".repeat(64)))?,
        ),
    ];
    for (label, source) in book_cases {
        assert_decode_rejected(&format!("fund-book/{label}"), &source, decode_fund_book)?;
    }

    let runtime_cases = vec![
        ("empty", String::new()),
        ("unknown-schema-v0", {
            replace_once(
                runtime,
                "\"schemaVersion\":1",
                "\"schemaVersion\":0",
                "runtime schema",
            )?
        }),
        ("unknown-schema-v2", {
            replace_once(
                runtime,
                "\"schemaVersion\":1",
                "\"schemaVersion\":2",
                "runtime schema",
            )?
        }),
        ("duplicate-schema", {
            replace_once(
                runtime,
                "\"schemaVersion\":1",
                "\"schemaVersion\":1,\"schemaVersion\":1",
                "runtime schema",
            )?
        }),
        ("unknown-top-level-field", {
            json_insert_top_level(runtime, "unexpected", json!(1))?
        }),
        ("missing-book-json", {
            json_remove_top_level(runtime, "bookJson")?
        }),
        ("duplicate-nav-cursor", {
            duplicate_array_entry(runtime, "navCursors")?
        }),
        ("noncanonical-whitespace", {
            replace_once(runtime, "{", "{ ", "runtime opener")?
        }),
        ("escaped-schema-key", {
            replace_once(
                runtime,
                "{\"schemaVersion\":1",
                "{\"\\u0073chemaVersion\":1",
                "runtime opener",
            )?
        }),
        ("book-state-hash-tamper", {
            json_set_top_level(runtime, "bookStateHash", json!("0".repeat(64)))?
        }),
        ("state-hash-tamper", {
            json_set_top_level(runtime, "stateHash", json!("0".repeat(64)))?
        }),
    ];
    for (label, source) in runtime_cases {
        assert_decode_rejected(
            &format!("fund-runtime/{label}"),
            &source,
            decode_fund_runtime_snapshot,
        )?;
    }
    Ok(())
}

#[test]
fn semantic_order_quota_and_termination_closure_regressions_are_exact() -> TestResult<()> {
    let fixture = fixture()?;
    let accepted_mismatch = mutate_order(&fixture.book, |order| {
        order["acceptedAmount"] = json!(999_999);
        Ok(())
    })?;
    assert_error_details(
        "order/status-accepted-closure",
        &accepted_mismatch,
        decode_fund_book,
        FundErrorCodeV1::InvalidState,
        "fundOrder.status",
        "do not close",
    )?;

    let bad_cashflow = mutate_order(&fixture.book, |order| {
        order["grossCashflow"] = json!(1_000_001);
        Ok(())
    })?;
    assert_error_details(
        "order/confirmed-amount-closure",
        &bad_cashflow,
        decode_fund_book,
        FundErrorCodeV1::InvalidState,
        "fundOrder.confirmedValues",
        "confirmed units, fees, cashflows",
    )?;

    let oversized_units = mutate_order(&fixture.book, |order| {
        order["confirmedUnits"] = json!(MAX_QUANTITY_UNITS.checked_add(1).ok_or("overflow")?);
        Ok(())
    })?;
    assert_error_details(
        "order/confirmed-units-limit",
        &oversized_units,
        decode_fund_book,
        FundErrorCodeV1::InvalidState,
        "fundOrder.confirmedUnits",
        "quantity limit",
    )?;

    let changed_client = mutate_order(&fixture.book, |order| {
        order["clientRequestId"] = json!("client-property-changed");
        Ok(())
    })?;
    assert_error_details(
        "order/derived-identity-closure",
        &changed_client,
        decode_fund_book,
        FundErrorCodeV1::InvalidState,
        "fundOrder.orderId",
        "identity does not match",
    )?;

    let wrong_quota_day = mutate_order(&fixture.book, |order| {
        order["quotaDay"] = json!(6);
        Ok(())
    })?;
    assert_error_details(
        "order/calendar-schedule-closure",
        &wrong_quota_day,
        decode_fund_book,
        FundErrorCodeV1::InvalidState,
        "fundOrder.schedule",
        "timing does not match",
    )?;

    let submitted_after_cutoff = mutate_order(&fixture.book, |order| {
        order["submittedTick"] = json!(11);
        Ok(())
    })?;
    assert_error_details(
        "order/submission-cutoff-closure",
        &submitted_after_cutoff,
        decode_fund_book,
        FundErrorCodeV1::InvalidTime,
        "fundOrder.submittedTick",
        "submitted after",
    )?;

    let unknown_fund = mutate_order(&fixture.book, |order| {
        order["fundId"] = json!("fund-missing-v1");
        Ok(())
    })?;
    assert_error_details(
        "order/fund-reference-closure",
        &unknown_fund,
        decode_fund_book,
        FundErrorCodeV1::InvalidState,
        "fundBook",
        "identity, owner",
    )?;

    let stale_order_hash = mutate_order_without_rehash(&fixture.book, |order| {
        order["submittedTick"] = json!(2);
        Ok(())
    })?;
    assert_error_details(
        "order/hash-closure",
        &stale_order_hash,
        decode_fund_book,
        FundErrorCodeV1::InvalidState,
        "fundOrder.orderHash",
        "hash mismatch",
    )?;

    let wrong_usage = mutate_quota_usage(&fixture.book, |usage| {
        usage["usedSubscriptionAmount"] = json!(999_999);
        Ok(())
    })?;
    assert_error_details(
        "quota/accepted-amount-aggregate-closure",
        &wrong_usage,
        decode_fund_book,
        FundErrorCodeV1::InvalidState,
        "fundQuotaUsage",
        "does not close",
    )?;

    let redemption = redemption_book()?;
    let oversized_request = mutate_order(&redemption, |order| {
        order["requestedUnits"] = json!(MAX_QUANTITY_UNITS.checked_add(1).ok_or("overflow")?);
        Ok(())
    })?;
    assert_error_details(
        "order/requested-units-limit",
        &oversized_request,
        decode_fund_book,
        FundErrorCodeV1::InvalidState,
        "fundOrder.requestedUnits",
        "redemption order requires",
    )?;

    let termination = terminated_book()?;
    let decoded_termination = decode_fund_book(&termination)?;
    assert_eq!(encode_fund_book(&decoded_termination)?, termination);
    for (label, field, replacement) in [
        ("started-tick", "startedTick", json!(2)),
        ("certified-day", "certifiedGameDay", json!(13)),
        (
            "source-version",
            "sourceVersion",
            json!("property-termination-v2"),
        ),
    ] {
        let mutated = mutate_termination_record(&termination, |record| {
            record[field] = replacement.clone();
            Ok(())
        })?;
        assert_error_details(
            &format!("termination/{label}"),
            &mutated,
            decode_fund_book,
            FundErrorCodeV1::InvalidState,
            "terminationRecord",
            "does not close with fund runtime and final NAV snapshot",
        )?;
    }
    Ok(())
}

#[test]
fn runtime_cursor_and_oversized_inputs_fail_closed() -> TestResult<()> {
    let fixture = fixture()?;
    let cursor_drift = mutate_nav_cursor(&fixture.runtime, |cursor| {
        cursor["lastCutoffTick"] = json!(0);
        Ok(())
    })?;
    assert_error_details(
        "runtime/nav-cursor-reference-closure",
        &cursor_drift,
        decode_fund_runtime_snapshot,
        FundErrorCodeV1::InvalidState,
        "fundRuntime",
        "NAV cursor does not match",
    )?;

    let oversized_book = " ".repeat(
        FUND_BOOK_MAX_BYTES
            .checked_add(1)
            .ok_or("book limit overflow")?,
    );
    assert_error_details(
        "length/fund-book-over-limit",
        &oversized_book,
        decode_fund_book,
        FundErrorCodeV1::NonCanonicalJson,
        "fundBookJson",
        "exceeds the configured bound",
    )?;
    drop(oversized_book);

    let oversized_runtime = " ".repeat(
        FUND_RUNTIME_MAX_BYTES
            .checked_add(1)
            .ok_or("runtime limit overflow")?,
    );
    assert_error_details(
        "length/fund-runtime-over-limit",
        &oversized_runtime,
        decode_fund_runtime_snapshot,
        FundErrorCodeV1::NonCanonicalJson,
        "fundRuntimeSnapshot",
        "exceeds the configured bound",
    )?;
    Ok(())
}

#[test]
fn oversized_numeric_declarations_fail_closed() -> TestResult<()> {
    let fixture = fixture()?;
    let quota_too_large = json_set_nested(
        &fixture.book,
        "definitions",
        0,
        "quotaPolicy",
        "dailyRedemptionUnits",
        json!(MAX_QUANTITY_UNITS.checked_add(1).ok_or("overflow")?),
    )?;
    assert_error_details(
        "declaration/quota-units",
        &quota_too_large,
        decode_fund_book,
        FundErrorCodeV1::InvalidPolicy,
        "quotaPolicy",
        "quantity limit",
    )?;

    let sequence_too_large =
        json_set_top_level(&fixture.book, "nextSubmissionSequence", json!(u64::MAX))?;
    assert_error_details(
        "declaration/next-submission-sequence",
        &sequence_too_large,
        decode_fund_book,
        FundErrorCodeV1::ArithmeticOverflow,
        "u64 field exceeds signed long",
        "checked arithmetic overflowed",
    )?;

    let runtime_tick_too_large =
        json_set_top_level(&fixture.runtime, "serviceTick", json!(i64::MAX as u64 + 1))?;
    assert_error_details(
        "declaration/runtime-service-tick",
        &runtime_tick_too_large,
        decode_fund_runtime_snapshot,
        FundErrorCodeV1::NonCanonicalJson,
        "fundRuntimeSnapshot",
        "decoding failed",
    )?;
    Ok(())
}

fn fixture() -> TestResult<CodecFixture> {
    let mut owner = runtime_owner()?;
    owner.advance_to(1, 0)?;
    owner.submit_order(
        "account-property-1".to_owned(),
        COMPOSITE_INDEX_FUND_ID,
        "client-property-1".to_owned(),
        FundOrderRequestV1::Subscribe {
            amount: Money::from_whole_credits(100)?,
        },
    )?;
    owner.advance_to(12, 6)?;
    owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        10,
        11,
        Price::from_raw(10_000)?,
        FundNavSourceV1::CompositeIndexClose {
            index_id: INDEX_ID.to_owned(),
            certified_snapshot_id: "property-close-1".to_owned(),
        },
        "property-nav-v1".to_owned(),
    )?;
    owner.advance_to(12, 6)?;
    let book = encode_fund_book(owner.book())?;
    let runtime = encode_fund_runtime_snapshot(&owner)?;
    Ok(CodecFixture {
        owner,
        book,
        runtime,
    })
}

fn redemption_book() -> TestResult<String> {
    let mut owner = runtime_owner()?;
    owner.advance_to(1, 0)?;
    owner.submit_order(
        "account-property-2".to_owned(),
        COMPOSITE_INDEX_FUND_ID,
        "client-property-2".to_owned(),
        FundOrderRequestV1::Redeem {
            units: Quantity::from_units(10)?,
        },
    )?;
    Ok(encode_fund_book(owner.book())?)
}

fn terminated_book() -> TestResult<String> {
    let mut owner = runtime_owner()?;
    owner.advance_to(1, 0)?;
    owner.begin_termination(COMPOSITE_INDEX_FUND_ID, TERMINATION_ID.to_owned())?;
    owner.advance_to(25, 12)?;
    let snapshot = owner.publish_nav(
        COMPOSITE_INDEX_FUND_ID,
        24,
        25,
        Price::from_raw(10_500)?,
        FundNavSourceV1::TerminationMedian {
            termination_id: TERMINATION_ID.to_owned(),
            record_series_id: "property-termination-series-v1".to_owned(),
            record_version: 1,
        },
        "property-termination-v1".to_owned(),
    )?;
    owner.complete_termination(
        COMPOSITE_INDEX_FUND_ID,
        TERMINATION_ID,
        snapshot.value().snapshot_id(),
    )?;
    Ok(encode_fund_book(owner.book())?)
}

fn runtime_owner() -> Result<FundRuntimeOwnerV1, FundError> {
    let fee_policy = FundFeePolicyV1::new(10, 10_000, 5_000)?;
    let quota = FundQuotaPolicyV1::new(Money::from_whole_credits(1_000)?, 1_000)?;
    let calendar = FundCalendarPolicyV1::stage5_default()?;
    let index =
        FundDefinitionV1::stage5_composite_index(INDEX_ID.to_owned(), fee_policy, calendar, quota)?;
    let money_market = FundDefinitionV1::stage5_money_market(
        MONEY_MARKET_POLICY_ID.to_owned(),
        FundFeePolicyV1::new(100, 0, 0)?,
        calendar,
        quota,
    )?;
    FundRuntimeOwnerV1::new(RUNTIME_ID.to_owned(), index, money_market)
}

fn verify_codec<T>(
    name: &str,
    seed: u64,
    canonical: &str,
    decode: fn(&str) -> Result<T, FundError>,
    encode: fn(&T) -> Result<String, FundError>,
) -> TestResult<()>
where
    T: Debug + PartialEq,
{
    if !canonical.is_ascii() {
        return Err(format!("{name}: canonical fixture must be visible ASCII").into());
    }
    let decoded = decode_expect_ok(&format!("{name}/legal"), canonical, decode)?;
    assert_eq!(
        encode(&decoded)?,
        canonical,
        "{name}: canonical bytes changed"
    );

    let mut rng = DeterministicRng::new(seed);
    for case_index in 0..CASES_PER_MUTATION {
        let end = rng.bounded(canonical.len());
        let source = canonical
            .get(..end)
            .ok_or("truncation boundary escaped canonical fixture")?;
        assert_decode_rejected(
            &format!("{name}/truncate/seed={seed:#018x}/case={case_index}/end={end}"),
            source,
            decode,
        )?;
    }

    let mut rng = DeterministicRng::new(seed ^ 0x4249_545f_464c_4950);
    for case_index in 0..CASES_PER_MUTATION {
        let offset = rng.bounded(canonical.len());
        let bit = rng.bounded(7);
        let mut bytes = canonical.as_bytes().to_vec();
        let target = bytes
            .get_mut(offset)
            .ok_or("bit flip offset escaped canonical fixture")?;
        *target ^= 1_u8 << bit;
        let source = String::from_utf8(bytes)?;
        assert_decode_rejected(
            &format!(
                "{name}/bit-flip/seed={seed:#018x}/case={case_index}/offset={offset}/bit={bit}"
            ),
            &source,
            decode,
        )?;
    }

    let mut rng = DeterministicRng::new(seed ^ 0x5245_504c_4143_4531);
    for case_index in 0..CASES_PER_MUTATION {
        let offset = rng.bounded(canonical.len());
        let replacement_index = rng.bounded(REPLACEMENTS.len());
        let mut bytes = canonical.as_bytes().to_vec();
        let target = bytes
            .get_mut(offset)
            .ok_or("replacement offset escaped canonical fixture")?;
        let original = *target;
        let candidate = REPLACEMENTS
            .get(replacement_index)
            .copied()
            .ok_or("replacement index escaped table")?;
        let replacement = if candidate == original {
            if candidate == b'\n' {
                b' '
            } else {
                b'\n'
            }
        } else {
            candidate
        };
        *target = replacement;
        let source = String::from_utf8(bytes)?;
        assert_decode_rejected(
            &format!(
                "{name}/replace/seed={seed:#018x}/case={case_index}/offset={offset}/byte={:#04x}",
                replacement
            ),
            &source,
            decode,
        )?;
    }

    let mut rng = DeterministicRng::new(seed ^ 0x494e_5345_5254_3031);
    for case_index in 0..CASES_PER_MUTATION {
        let position = rng.bounded(canonical.len().saturating_add(1));
        let inserted = REPLACEMENTS
            .get(rng.bounded(REPLACEMENTS.len()))
            .copied()
            .ok_or("inserted byte index escaped table")?;
        let mut bytes = canonical.as_bytes().to_vec();
        bytes.insert(position, inserted);
        let source = String::from_utf8(bytes)?;
        assert_decode_rejected(
            &format!(
                "{name}/insert/seed={seed:#018x}/case={case_index}/position={position}/byte={inserted:#04x}"
            ),
            &source,
            decode,
        )?;
    }

    let mut rng = DeterministicRng::new(seed ^ 0x4445_4c45_5445_3031);
    for case_index in 0..CASES_PER_MUTATION {
        let position = rng.bounded(canonical.len());
        let mut bytes = canonical.as_bytes().to_vec();
        let removed = bytes.remove(position);
        let source = String::from_utf8(bytes)?;
        assert_decode_rejected(
            &format!(
                "{name}/delete/seed={seed:#018x}/case={case_index}/position={position}/byte={removed:#04x}"
            ),
            &source,
            decode,
        )?;
    }
    Ok(())
}

fn decode_expect_ok<T>(
    case: &str,
    source: &str,
    decode: fn(&str) -> Result<T, FundError>,
) -> TestResult<T> {
    match panic::catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Ok(value)) => Ok(value),
        Ok(Err(error)) => Err(format!("{case}: legal input rejected: {error}").into()),
        Err(payload) => Err(format!("{case}: decoder panicked: {}", panic_message(payload)).into()),
    }
}

fn assert_decode_rejected<T>(
    case: &str,
    source: &str,
    decode: fn(&str) -> Result<T, FundError>,
) -> TestResult<()> {
    assert_decode_rejected_any(case, source, decode)
}

fn assert_error_details<T>(
    case: &str,
    source: &str,
    decode: fn(&str) -> Result<T, FundError>,
    expected_code: FundErrorCodeV1,
    expected_field: &str,
    diagnostic_fragment: &str,
) -> TestResult<()> {
    match panic::catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Err(error)) => {
            if error.code() == FundErrorCodeV1::LimitExceeded
                && expected_code != FundErrorCodeV1::LimitExceeded
            {
                return Err(format!(
                    "{case}: business capacity rejection masked semantic validation: {}",
                    error.diagnostic()
                )
                .into());
            }
            if error.code() != expected_code {
                return Err(format!(
                    "{case}: expected {expected_code:?}, got {:?} at {} ({}) fingerprint={:#018x}",
                    error.code(),
                    error.field(),
                    error.diagnostic(),
                    input_fingerprint(source)
                )
                .into());
            }
            if error.field() != expected_field {
                return Err(format!(
                    "{case}: expected field {expected_field:?}, got {:?} fingerprint={:#018x}",
                    error.field(),
                    input_fingerprint(source)
                )
                .into());
            }
            if !error.diagnostic().contains(diagnostic_fragment) {
                return Err(format!(
                    "{case}: diagnostic {:?} does not contain {diagnostic_fragment:?}",
                    error.diagnostic()
                )
                .into());
            }
            Ok(())
        }
        Ok(Ok(_)) => Err(format!(
            "{case}: corrupted input decoded successfully; bytes={}; fingerprint={:#018x}",
            source.len(),
            input_fingerprint(source)
        )
        .into()),
        Err(payload) => Err(format!(
            "{case}: decoder panicked: {}; bytes={}; fingerprint={:#018x}",
            panic_message(payload),
            source.len(),
            input_fingerprint(source)
        )
        .into()),
    }
}

fn assert_decode_rejected_any<T>(
    case: &str,
    source: &str,
    decode: fn(&str) -> Result<T, FundError>,
) -> TestResult<()> {
    match panic::catch_unwind(AssertUnwindSafe(|| decode(source))) {
        Ok(Err(_)) => Ok(()),
        Ok(Ok(_)) => Err(format!(
            "{case}: corrupted input decoded successfully; bytes={}; fingerprint={:#018x}",
            source.len(),
            input_fingerprint(source)
        )
        .into()),
        Err(payload) => Err(format!(
            "{case}: decoder panicked: {}; bytes={}; fingerprint={:#018x}",
            panic_message(payload),
            source.len(),
            input_fingerprint(source)
        )
        .into()),
    }
}

fn mutate_order(
    source: &str,
    mutate: impl FnOnce(&mut Value) -> TestResult<()>,
) -> TestResult<String> {
    let mut document: Value = serde_json::from_str(source)?;
    let order = document
        .get_mut("orders")
        .and_then(Value::as_array_mut)
        .and_then(|orders| orders.first_mut())
        .ok_or("order fixture is missing")?;
    mutate(order)?;
    rehash_order(order)?;
    Ok(serde_json::to_string(&document)?)
}

fn mutate_order_without_rehash(
    source: &str,
    mutate: impl FnOnce(&mut Value) -> TestResult<()>,
) -> TestResult<String> {
    let mut document: Value = serde_json::from_str(source)?;
    let order = document
        .get_mut("orders")
        .and_then(Value::as_array_mut)
        .and_then(|orders| orders.first_mut())
        .ok_or("order fixture is missing")?;
    mutate(order)?;
    Ok(serde_json::to_string(&document)?)
}

fn mutate_quota_usage(
    source: &str,
    mutate: impl FnOnce(&mut Value) -> TestResult<()>,
) -> TestResult<String> {
    let mut document: Value = serde_json::from_str(source)?;
    let usage = document
        .get_mut("quotaUsage")
        .and_then(Value::as_array_mut)
        .and_then(|values| values.first_mut())
        .ok_or("quota usage fixture is missing")?;
    mutate(usage)?;
    rehash_quota_usage(usage)?;
    Ok(serde_json::to_string(&document)?)
}

fn mutate_termination_record(
    source: &str,
    mutate: impl FnOnce(&mut Value) -> TestResult<()>,
) -> TestResult<String> {
    let mut document: Value = serde_json::from_str(source)?;
    let record = document
        .get_mut("terminationRecords")
        .and_then(Value::as_array_mut)
        .and_then(|values| values.first_mut())
        .ok_or("termination record fixture is missing")?;
    mutate(record)?;
    rehash_termination_record(record)?;
    Ok(serde_json::to_string(&document)?)
}

fn mutate_nav_cursor(
    source: &str,
    mutate: impl FnOnce(&mut Value) -> TestResult<()>,
) -> TestResult<String> {
    let mut document: Value = serde_json::from_str(source)?;
    let cursor = document
        .get_mut("navCursors")
        .and_then(Value::as_array_mut)
        .and_then(|values| values.first_mut())
        .ok_or("NAV cursor fixture is missing")?;
    mutate(cursor)?;
    rehash_nav_cursor(cursor)?;
    Ok(serde_json::to_string(&document)?)
}

fn rehash_order(order: &mut Value) -> TestResult<()> {
    let order_hash = {
        let mut writer = CanonicalWriter::new("SXB_FUND_ORDER_V1")?;
        hash_unsigned(
            &mut writer,
            "schemaVersion",
            u32_field(order, "schemaVersion")?,
        )?;
        hash_text(&mut writer, str_field(order, "orderId")?)?;
        hash_text(&mut writer, str_field(order, "clientRequestId")?)?;
        hash_text(&mut writer, str_field(order, "accountId")?)?;
        hash_text(&mut writer, str_field(order, "fundId")?)?;
        hash_text(&mut writer, str_field(order, "side")?)?;
        hash_optional_long(
            &mut writer,
            "requestedAmountMinorUnits",
            optional_i64(order, "requestedAmount")?,
        )?;
        hash_optional_long(
            &mut writer,
            "requestedUnits",
            optional_i64(order, "requestedUnits")?,
        )?;
        hash_optional_long(
            &mut writer,
            "acceptedAmountMinorUnits",
            optional_i64(order, "acceptedAmount")?,
        )?;
        hash_optional_long(
            &mut writer,
            "acceptedUnits",
            optional_i64(order, "acceptedUnits")?,
        )?;
        hash_optional_long(
            &mut writer,
            "queuedAmountMinorUnits",
            optional_i64(order, "queuedAmount")?,
        )?;
        hash_optional_long(
            &mut writer,
            "queuedUnits",
            optional_i64(order, "queuedUnits")?,
        )?;
        hash_long(
            &mut writer,
            "submittedTick",
            i64_field(order, "submittedTick")?,
        )?;
        hash_unsigned_u64(
            &mut writer,
            "submissionSequence",
            u64_field(order, "submissionSequence")?,
        )?;
        hash_long(
            &mut writer,
            "navCutoffTick",
            i64_field(order, "navCutoffTick")?,
        )?;
        hash_long(
            &mut writer,
            "confirmationTick",
            i64_field(order, "confirmationTick")?,
        )?;
        hash_long(
            &mut writer,
            "settlementTick",
            i64_field(order, "settlementTick")?,
        )?;
        hash_unsigned_u64(&mut writer, "quotaDay", u64_field(order, "quotaDay")?)?;
        hash_optional_long(
            &mut writer,
            "confirmedNavRaw",
            optional_i64(order, "confirmedNav")?,
        )?;
        hash_optional_text(
            &mut writer,
            "navSnapshotId",
            optional_text(order, "navSnapshotId")?,
        )?;
        hash_optional_long(
            &mut writer,
            "confirmationProcessedTick",
            optional_i64(order, "confirmationProcessedTick")?,
        )?;
        hash_optional_long(
            &mut writer,
            "confirmedUnits",
            optional_i64(order, "confirmedUnits")?,
        )?;
        hash_optional_long(
            &mut writer,
            "grossCashflowMinorUnits",
            optional_i64(order, "grossCashflow")?,
        )?;
        hash_optional_long(
            &mut writer,
            "netCashflowMinorUnits",
            optional_i64(order, "netCashflow")?,
        )?;
        hash_optional_long(
            &mut writer,
            "subscriptionFeeMinorUnits",
            optional_i64(order, "subscriptionFee")?,
        )?;
        hash_optional_long(
            &mut writer,
            "redemptionFeeMinorUnits",
            optional_i64(order, "redemptionFee")?,
        )?;
        let queue_position = optional_i64(order, "queuePosition")?;
        writer.optional_signed_long("queuePosition", queue_position)?;
        hash_optional_long(
            &mut writer,
            "settlementPreparedTick",
            optional_i64(order, "settlementPreparedTick")?,
        )?;
        hash_optional_long(
            &mut writer,
            "settledTick",
            optional_i64(order, "settledTick")?,
        )?;
        hash_optional_text(
            &mut writer,
            "ledgerTransactionId",
            optional_text(order, "ledgerTransactionId")?,
        )?;
        hash_optional_text(
            &mut writer,
            "reasonCode",
            optional_text(order, "reasonCode")?,
        )?;
        hash_text(&mut writer, str_field(order, "status")?)?;
        writer.finish_hex()
    };
    order["orderHash"] = Value::String(order_hash);
    Ok(())
}

fn rehash_quota_usage(usage: &mut Value) -> TestResult<()> {
    let usage_hash = {
        let mut writer = CanonicalWriter::new("SXB_FUND_DAILY_QUOTA_USAGE_V1")?;
        hash_unsigned_u64(&mut writer, "quotaDay", u64_field(usage, "quotaDay")?)?;
        hash_long(
            &mut writer,
            "usedSubscriptionAmountMinorUnits",
            i64_field(usage, "usedSubscriptionAmount")?,
        )?;
        hash_long(
            &mut writer,
            "usedRedemptionUnits",
            i64_field(usage, "usedRedemptionUnits")?,
        )?;
        writer.finish_hex()
    };
    usage["usageHash"] = Value::String(usage_hash);
    Ok(())
}

fn rehash_termination_record(record: &mut Value) -> TestResult<()> {
    let record_hash = {
        let mut writer = CanonicalWriter::new("SXB_FUND_TERMINATION_RECORD_V1")?;
        hash_text(&mut writer, str_field(record, "recordId")?)?;
        hash_text(&mut writer, str_field(record, "fundId")?)?;
        hash_text(&mut writer, str_field(record, "terminationId")?)?;
        hash_long(
            &mut writer,
            "startedTick",
            i64_field(record, "startedTick")?,
        )?;
        hash_long(
            &mut writer,
            "completedTick",
            i64_field(record, "completedTick")?,
        )?;
        hash_text(&mut writer, str_field(record, "finalNavSnapshotId")?)?;
        hash_unsigned_u64(
            &mut writer,
            "certifiedGameDay",
            u64_field(record, "certifiedGameDay")?,
        )?;
        hash_long(&mut writer, "finalNavRaw", i64_field(record, "finalNav")?)?;
        hash_text(&mut writer, str_field(record, "sourceVersion")?)?;
        writer.finish_hex()
    };
    record["recordHash"] = Value::String(record_hash);
    Ok(())
}

fn rehash_nav_cursor(cursor: &mut Value) -> TestResult<()> {
    let cursor_hash = {
        let mut writer = CanonicalWriter::new("SXB_FUND_NAV_CURSOR_V1")?;
        hash_text(&mut writer, str_field(cursor, "fundId")?)?;
        hash_optional_long(
            &mut writer,
            "lastCutoffTick",
            Some(i64_field(cursor, "lastCutoffTick")?),
        )?;
        hash_optional_long(
            &mut writer,
            "lastPublishedTick",
            Some(i64_field(cursor, "lastPublishedTick")?),
        )?;
        hash_text(&mut writer, str_field(cursor, "lastSnapshotId")?)?;
        hash_text(&mut writer, str_field(cursor, "lastSnapshotHash")?)?;
        writer.finish_hex()
    };
    cursor["cursorHash"] = Value::String(cursor_hash);
    Ok(())
}

fn hash_text(writer: &mut CanonicalWriter, value: &str) -> TestResult<()> {
    writer.text(value)?;
    Ok(())
}

fn hash_long(writer: &mut CanonicalWriter, tag: &str, value: i64) -> TestResult<()> {
    writer.signed_long(tag, value)?;
    Ok(())
}

fn hash_optional_long(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: Option<i64>,
) -> TestResult<()> {
    writer.optional_signed_long(tag, value)?;
    Ok(())
}

fn hash_optional_text(
    writer: &mut CanonicalWriter,
    tag: &str,
    value: Option<&str>,
) -> TestResult<()> {
    writer.optional_text(tag, value)?;
    Ok(())
}

fn hash_unsigned(writer: &mut CanonicalWriter, tag: &str, value: u32) -> TestResult<()> {
    writer.unsigned_int(tag, value)?;
    Ok(())
}

fn hash_unsigned_u64(writer: &mut CanonicalWriter, tag: &str, value: u64) -> TestResult<()> {
    writer.signed_long(tag, i64::try_from(value)?)?;
    Ok(())
}

fn str_field<'a>(value: &'a Value, field: &str) -> TestResult<&'a str> {
    value
        .get(field)
        .and_then(Value::as_str)
        .ok_or_else(|| format!("{field} is not a string").into())
}

fn i64_field(value: &Value, field: &str) -> TestResult<i64> {
    value
        .get(field)
        .and_then(Value::as_i64)
        .ok_or_else(|| format!("{field} is not a signed 64-bit integer").into())
}

fn u64_field(value: &Value, field: &str) -> TestResult<u64> {
    value
        .get(field)
        .and_then(Value::as_u64)
        .ok_or_else(|| format!("{field} is not an unsigned 64-bit integer").into())
}

fn u32_field(value: &Value, field: &str) -> TestResult<u32> {
    u32::try_from(u64_field(value, field)?).map_err(Into::into)
}

fn optional_i64(value: &Value, field: &str) -> TestResult<Option<i64>> {
    match value.get(field) {
        Some(Value::Null) => Ok(None),
        Some(current) => current
            .as_i64()
            .map(Some)
            .ok_or_else(|| format!("{field} is not null or a signed 64-bit integer").into()),
        None => Err(format!("{field} is missing").into()),
    }
}

fn optional_text<'a>(value: &'a Value, field: &str) -> TestResult<Option<&'a str>> {
    match value.get(field) {
        Some(Value::Null) => Ok(None),
        Some(current) => current
            .as_str()
            .map(Some)
            .ok_or_else(|| format!("{field} is not null or a string").into()),
        None => Err(format!("{field} is missing").into()),
    }
}

fn replace_once(source: &str, old: &str, new: &str, label: &str) -> TestResult<String> {
    let changed = source.replacen(old, new, 1);
    if changed == source {
        return Err(format!("fixture is missing required {label}").into());
    }
    Ok(changed)
}

fn json_remove_top_level(source: &str, key: &str) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let object = value.as_object_mut().ok_or("JSON root is not an object")?;
    if object.remove(key).is_none() {
        return Err(format!("top-level field {key} is missing").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn json_insert_top_level(source: &str, key: &str, replacement: Value) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let object = value.as_object_mut().ok_or("JSON root is not an object")?;
    if object.insert(key.to_owned(), replacement).is_some() {
        return Err(format!("top-level field {key} already exists").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn json_set_top_level(source: &str, key: &str, replacement: Value) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let object = value.as_object_mut().ok_or("JSON root is not an object")?;
    if object.insert(key.to_owned(), replacement).is_none() {
        return Err(format!("top-level field {key} is missing").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn json_remove_order_field(source: &str, field: &str) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let order = value
        .get_mut("orders")
        .and_then(Value::as_array_mut)
        .and_then(|orders| orders.first_mut())
        .and_then(Value::as_object_mut)
        .ok_or("order fixture is missing")?;
    if order.remove(field).is_none() {
        return Err(format!("order field {field} is missing").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn json_set_nested(
    source: &str,
    array_key: &str,
    index: usize,
    object_key: &str,
    field: &str,
    replacement: Value,
) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let object = value
        .get_mut(array_key)
        .and_then(Value::as_array_mut)
        .and_then(|values| values.get_mut(index))
        .and_then(|entry| entry.get_mut(object_key))
        .and_then(Value::as_object_mut)
        .ok_or_else(|| format!("nested object {array_key}[{index}].{object_key} is missing"))?;
    if object.insert(field.to_owned(), replacement).is_none() {
        return Err(format!("nested field {field} is missing").into());
    }
    Ok(serde_json::to_string(&value)?)
}

fn duplicate_array_entry(source: &str, key: &str) -> TestResult<String> {
    let mut value: Value = serde_json::from_str(source)?;
    let array = value
        .get_mut(key)
        .and_then(Value::as_array_mut)
        .ok_or_else(|| format!("array {key} is missing"))?;
    let duplicate = array
        .first()
        .cloned()
        .ok_or_else(|| format!("array {key} is empty"))?;
    array.push(duplicate);
    Ok(serde_json::to_string(&value)?)
}

fn input_fingerprint(source: &str) -> u64 {
    let mut hash = 0xcbf2_9ce4_8422_2325_u64;
    for byte in source.bytes() {
        hash ^= u64::from(byte);
        hash = hash.wrapping_mul(0x0000_0100_0000_01b3);
    }
    hash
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
