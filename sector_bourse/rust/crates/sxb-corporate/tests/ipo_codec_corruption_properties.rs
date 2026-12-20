//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-corporate/tests/ipo_codec_corruption_properties.rs
//! Crate：sxb-corporate
//!
//! 职责：
//!   通过公开 IPO 编解码入口构造覆盖全部生命周期状态的固定夹具，验证全前缀截断、
//!   固定 seed 的单字节变异、非规范 JSON、重复/未知字段、错误哈希以及身份和顺序不变量。
//!
//! 边界与不变量：
//!   测试只持有内存字符串和公开强类型值，不访问文件、游戏或外部依赖；语义负例会重算
//!   依赖哈希，确保失败来自结构校验而不是外层哈希先拒绝。
//!
//! 失败与恢复：
//!   所有损坏输入都在 `catch_unwind` 下解码，必须返回稳定错误且不得 panic 或恢复出部分登记簿。
//!
//! 已知风险：
//!   本测试证明单进程公开编解码边界上的损坏拒绝与规范重编码稳定性，不替代真实存档 I/O、
//!   Java/Rust ABI 或玩家进程崩溃恢复验证。
//! SXB-RUST-FILE-HEADER:END

use std::any::Any;
use std::error::Error;
use std::io;
use std::panic::{catch_unwind, AssertUnwindSafe};

use serde_json::{json, Value};
use sxb_canonical::CanonicalWriter;
use sxb_corporate::{
    decode_ipo_application_book_snapshot, encode_ipo_application_book_snapshot,
    IpoApplicationBookSnapshotV1, IpoApplicationBookV1, IpoApplicationSubmissionInputV1,
    IpoApplicationSubmissionV1, IpoCancellationReasonV1, IpoCashIntentV1, IpoDisclosureInputV1,
    IpoDisclosureV1, IpoError, IpoErrorCodeV1, IpoListingPlanV1, IpoPolicyV1, IpoPricingInputV1,
    IpoReleaseRequestResultV1, IpoTrancheKindV1, IpoUnlockEvidenceV1, PlayerIpoApplicationV1,
};
use sxb_types::{Money, RatePpm};

type TestResult<T> = Result<T, Box<dyn Error>>;

const FIXED_SEED: u64 = 0x5342_5958_4950_4f31;
const BIT_FLIP_SEED: u64 = FIXED_SEED ^ 0x4249_545f_464c_4950;
const REPLACE_SEED: u64 = FIXED_SEED ^ 0x5245_504c_4143_4531;
const INSERT_SEED: u64 = FIXED_SEED ^ 0x494e_5345_5254_3031;
const DELETE_SEED: u64 = FIXED_SEED ^ 0x4445_4c45_5445_3031;
const SEEDED_CASES_PER_OPERATION: usize = 512;

const ASSET_BASIS_HASH: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

const CANDIDATE_ID: &str = "ipo-codec-candidate";
const ROADSHOW_ID: &str = "ipo-codec-roadshow";
const PREPARED_ID: &str = "ipo-codec-prepared";
const CANCELLED_ID: &str = "ipo-codec-cancelled";
const LISTED_LOCKED_ID: &str = "ipo-codec-listed-locked";
const LISTED_RELEASES_ID: &str = "ipo-codec-listed-releases";

const PRICING_HASH_DOMAIN: &str = "SXB_IPO_PRICING_V1";
const INTENT_HASH_DOMAIN: &str = "SXB_IPO_CASH_INTENT_V1";
const PLAN_HASH_DOMAIN: &str = "SXB_IPO_LISTING_PLAN_V1";
const TRANCHE_PLAN_HASH_DOMAIN: &str = "SXB_IPO_TRANCHE_PLAN_V1";
const ESCROW_HASH_DOMAIN: &str = "SXB_IPO_ESCROW_V1";
const APPLICATION_HASH_DOMAIN: &str = "SXB_IPO_APPLICATION_V1";
const BOOK_HASH_DOMAIN: &str = "SXB_IPO_APPLICATION_BOOK_V1";

struct Fixture {
    snapshot: IpoApplicationBookSnapshotV1,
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
fn ipo_book_codec_roundtrips_rich_fixture_and_rejects_every_prefix() -> TestResult<()> {
    let fixture = fixture()?;
    assert!(fixture.encoded.is_ascii());
    assert_eq!(
        decode_ipo_application_book_snapshot(&fixture.encoded)?,
        fixture.snapshot
    );
    assert_eq!(
        encode_ipo_application_book_snapshot(&fixture.snapshot)?,
        fixture.encoded
    );

    for end in 0..fixture.encoded.len() {
        let prefix = fixture
            .encoded
            .get(..end)
            .ok_or_else(|| test_error("truncation boundary escaped encoded snapshot"))?;
        let _ = assert_decode_rejected(
            &format!("truncate/end={end}"),
            prefix,
            Some(IpoErrorCodeV1::CorruptedSnapshot),
        )?;
    }
    Ok(())
}

#[test]
fn ipo_book_codec_fixed_seed_mutations_fail_closed_without_panicking() -> TestResult<()> {
    let fixture = fixture()?;
    let encoded = fixture.encoded.as_bytes();

    for (seed, operation) in [
        (BIT_FLIP_SEED, "bit-flip"),
        (REPLACE_SEED, "replace"),
        (INSERT_SEED, "insert"),
        (DELETE_SEED, "delete"),
    ] {
        let mut rng = DeterministicRng::new(seed);
        for case_index in 0..SEEDED_CASES_PER_OPERATION {
            let mut mutated = encoded.to_vec();
            let detail = match operation {
                "bit-flip" => {
                    let offset = rng.bounded(mutated.len());
                    let bit = rng.bounded(7);
                    mutated[offset] ^= 1_u8 << bit;
                    format!("offset={offset}/bit={bit}")
                }
                "replace" => {
                    let offset = rng.bounded(mutated.len());
                    let original = mutated[offset];
                    let mut replacement = 0x20 + u8::try_from(rng.bounded(95))?;
                    if replacement == original {
                        replacement = if replacement == 0x7e {
                            0x20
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
                _ => return Err(test_error("unknown fixed-seed mutation operation")),
            };
            let source = std::str::from_utf8(&mutated).map_err(|error| {
                test_error(&format!("ASCII mutation was invalid UTF-8: {error}"))
            })?;
            let label = format!(
                "fixed-seed/seed={seed:#018x}/case={case_index}/operation={operation}/{detail}"
            );
            let _ = assert_decode_rejected(&label, source, None)?;
        }
    }
    Ok(())
}

#[test]
fn ipo_book_codec_rejects_noncanonical_json_and_whitespace() -> TestResult<()> {
    let fixture = fixture()?;
    let encoded = fixture.encoded;
    let pretty = serde_json::to_string_pretty(&fixture.document)?;
    let swapped_prefix = encoded.replacen(
        r#"{"schemaVersion":1,"policyId":"ipo-backing-v1""#,
        r#"{"policyId":"ipo-backing-v1","schemaVersion":1"#,
        1,
    );
    let escaped_policy = encoded.replacen(
        r#""policyId":"ipo-backing-v1""#,
        r#""policyId":"ipo-b\u0061cking-v1""#,
        1,
    );
    assert_ne!(swapped_prefix, encoded);
    assert_ne!(escaped_policy, encoded);

    for (label, source) in [
        ("leading-space", format!(" {encoded}")),
        ("trailing-newline", format!("{encoded}\n")),
        ("pretty-printed", pretty),
        ("reordered-root-fields", swapped_prefix),
        ("escaped-text", escaped_policy),
        ("trailing-garbage", format!("{encoded}null")),
        ("utf8-bom", format!("\u{feff}{encoded}")),
        ("non-object", "[]".to_owned()),
        ("empty", String::new()),
    ] {
        let _ = assert_decode_rejected(label, &source, Some(IpoErrorCodeV1::CorruptedSnapshot))?;
    }
    Ok(())
}

#[test]
fn ipo_book_codec_rejects_duplicate_fields_and_identities() -> TestResult<()> {
    let fixture = fixture()?;
    let duplicate_schema = fixture.encoded.replacen(
        r#""schemaVersion":1,"#,
        r#""schemaVersion":1,"schemaVersion":1,"#,
        1,
    );
    assert_ne!(duplicate_schema, fixture.encoded);
    let _ = assert_decode_rejected(
        "duplicate/root-schema-version",
        &duplicate_schema,
        Some(IpoErrorCodeV1::CorruptedSnapshot),
    )?;

    let duplicate_tranche_status = fixture.encoded.replacen(
        r#""status":"RELEASE_PREPARED""#,
        r#""status":"RELEASE_PREPARED","status":"RELEASE_PREPARED""#,
        1,
    );
    assert_ne!(duplicate_tranche_status, fixture.encoded);
    let _ = assert_decode_rejected(
        "duplicate/tranche-status",
        &duplicate_tranche_status,
        Some(IpoErrorCodeV1::CorruptedSnapshot),
    )?;

    let mut duplicate_identity = fixture.document.clone();
    let first_application = duplicate_identity["applications"]
        .as_array()
        .and_then(|applications| applications.first())
        .cloned()
        .ok_or_else(|| test_error("fixture applications are empty"))?;
    duplicate_identity["applications"]
        .as_array_mut()
        .ok_or_else(|| test_error("fixture applications are not an array"))?
        .push(first_application);
    let duplicate_identity = serde_json::to_string(&duplicate_identity)?;
    let _ = assert_decode_rejected(
        "duplicate/application-identity",
        &duplicate_identity,
        Some(IpoErrorCodeV1::CorruptedSnapshot),
    )?;
    Ok(())
}

#[test]
fn ipo_book_codec_rejects_unknown_missing_versions_and_enums() -> TestResult<()> {
    let fixture = fixture()?;
    let prepared_index = find_application(&fixture.document, PREPARED_ID)?;
    let releases_index = find_application(&fixture.document, LISTED_RELEASES_ID)?;

    for (label, pointer) in [
        ("unknown/root-field", String::new()),
        ("unknown/application-field", "/applications/0".to_owned()),
        (
            "unknown/listing-plan-field",
            format!("/applications/{prepared_index}/listingPlan"),
        ),
    ] {
        let mut document = fixture.document.clone();
        let target = document
            .pointer_mut(&pointer)
            .ok_or_else(|| test_error(&format!("{label}: parent pointer is missing")))?;
        target
            .as_object_mut()
            .ok_or_else(|| test_error(&format!("{label}: parent is not an object")))?
            .insert("unexpected".to_owned(), Value::Bool(true));
        let source = serde_json::to_string(&document)?;
        let _ = assert_decode_rejected(label, &source, Some(IpoErrorCodeV1::CorruptedSnapshot))?;
    }

    for (label, pointer) in [
        ("missing/root-policy-version", "/policyVersion".to_owned()),
        (
            "missing/application-last-day",
            "/applications/0/lastGameDay".to_owned(),
        ),
        (
            "missing/pricing-disclosure",
            format!("/applications/{prepared_index}/listingPlan/pricing/disclosureId"),
        ),
    ] {
        let mut document = fixture.document.clone();
        let (parent_pointer, field) = split_pointer(&pointer)?;
        document
            .pointer_mut(parent_pointer)
            .and_then(Value::as_object_mut)
            .ok_or_else(|| test_error(&format!("{label}: parent object is missing")))?
            .remove(field);
        let source = serde_json::to_string(&document)?;
        let _ = assert_decode_rejected(label, &source, Some(IpoErrorCodeV1::CorruptedSnapshot))?;
    }

    let mut wrong_version = fixture.document.clone();
    wrong_version["schemaVersion"] = json!(2);
    let _ = assert_decode_rejected(
        "version/schema-2",
        &serde_json::to_string(&wrong_version)?,
        Some(IpoErrorCodeV1::CorruptedSnapshot),
    )?;

    for (label, field, value) in [
        ("policy/unknown-id", "policyId", json!("other-policy")),
        ("policy/unknown-version", "policyVersion", json!(2)),
    ] {
        let mut document = fixture.document.clone();
        document[field] = value;
        let _ = assert_decode_rejected(
            label,
            &serde_json::to_string(&document)?,
            Some(IpoErrorCodeV1::UnsupportedPolicy),
        )?;
    }

    let tranche_status_pointer = format!("/applications/{releases_index}/escrow/tranche90/status");
    let tranche_kind_pointer = format!("/applications/{releases_index}/escrow/tranche90/plan/kind");
    let intent_kind_pointer =
        format!("/applications/{prepared_index}/listingPlan/founderImmediateIntent/kind");
    for (label, pointer, value) in [
        (
            "enum/application-status",
            "/applications/0/status".to_owned(),
            json!("UNKNOWN_STATUS"),
        ),
        (
            "enum/tranche-status",
            tranche_status_pointer,
            json!("UNKNOWN_STATUS"),
        ),
        ("enum/tranche-kind", tranche_kind_pointer, json!("T270")),
        (
            "enum/cash-intent-kind",
            intent_kind_pointer,
            json!("UNKNOWN_KIND"),
        ),
    ] {
        let mut document = fixture.document.clone();
        *document
            .pointer_mut(&pointer)
            .ok_or_else(|| test_error(&format!("{label}: pointer is missing")))? = value;
        let _ = assert_decode_rejected(
            label,
            &serde_json::to_string(&document)?,
            Some(IpoErrorCodeV1::CorruptedSnapshot),
        )?;
    }
    Ok(())
}

#[test]
fn ipo_book_codec_rejects_every_tampered_hash_field() -> TestResult<()> {
    let fixture = fixture()?;
    let mut paths = Vec::new();
    collect_string_fields(
        &fixture.document,
        "",
        |key, _| key.ends_with("Hash"),
        &mut paths,
    );
    assert!(
        paths.len() >= 12,
        "fixture exposed too few hash fields: {}",
        paths.len()
    );

    for path in paths {
        let mut document = fixture.document.clone();
        let field = document
            .pointer_mut(&path)
            .ok_or_else(|| test_error(&format!("hash pointer disappeared: {path}")))?;
        *field = Value::String("0".repeat(64));
        let source = serde_json::to_string(&document)?;
        let _ = assert_decode_rejected(&format!("hash{path}"), &source, None)?;
    }

    let mut state_hash = fixture.document.clone();
    state_hash["stateHash"] = Value::String("0".repeat(64));
    let _ = assert_decode_rejected(
        "hash/book-state",
        &serde_json::to_string(&state_hash)?,
        Some(IpoErrorCodeV1::CorruptedSnapshot),
    )?;
    Ok(())
}

#[test]
fn ipo_book_codec_rejects_identity_and_order_invariants() -> TestResult<()> {
    let fixture = fixture()?;
    let mut identity_paths = Vec::new();
    collect_string_fields(
        &fixture.document,
        "",
        |key, _| key.ends_with("Id"),
        &mut identity_paths,
    );
    assert!(
        identity_paths.len() >= 20,
        "fixture exposed too few identity fields: {}",
        identity_paths.len()
    );

    for path in identity_paths {
        let mut document = fixture.document.clone();
        let field = document
            .pointer_mut(&path)
            .ok_or_else(|| test_error(&format!("identity pointer disappeared: {path}")))?;
        let original = field
            .as_str()
            .ok_or_else(|| test_error(&format!("identity field is not a string: {path}")))?;
        if original == "tampered-identity" {
            continue;
        }
        *field = Value::String("tampered-identity".to_owned());
        let _ = assert_decode_rejected(
            &format!("identity{path}"),
            &serde_json::to_string(&document)?,
            None,
        )?;
    }

    let mut reversed = fixture.document.clone();
    reversed["applications"]
        .as_array_mut()
        .ok_or_else(|| test_error("fixture applications are not an array"))?
        .reverse();
    let _ = assert_decode_rejected(
        "order/reversed-applications",
        &render_canonical(&reversed)?,
        Some(IpoErrorCodeV1::CorruptedSnapshot),
    )?;

    let mut swapped_tranches = fixture.document.clone();
    let releases_index = find_application(&swapped_tranches, LISTED_RELEASES_ID)?;
    let escrow = swapped_tranches["applications"][releases_index]["escrow"]
        .as_object_mut()
        .ok_or_else(|| test_error("listed releases escrow is not an object"))?;
    let tranche_90 = escrow
        .remove("tranche90")
        .ok_or_else(|| test_error("fixture tranche90 is missing"))?;
    let tranche_180 = escrow
        .remove("tranche180")
        .ok_or_else(|| test_error("fixture tranche180 is missing"))?;
    escrow.insert("tranche90".to_owned(), tranche_180);
    escrow.insert("tranche180".to_owned(), tranche_90);
    let _ = assert_decode_rejected(
        "order/swapped-escrow-tranches",
        &render_canonical(&swapped_tranches)?,
        Some(IpoErrorCodeV1::CorruptedSnapshot),
    )?;
    Ok(())
}

#[test]
fn ipo_book_codec_pricing_day_must_match_roadshow_end_even_with_valid_hashes() -> TestResult<()> {
    let fixture = fixture()?;
    let mut document = fixture.document.clone();
    let index = find_application(&document, PREPARED_ID)?;
    let application = &mut document["applications"][index];
    let application_id = str_field(&application["submission"], "applicationId")?.to_owned();
    let company_id = str_field(&application["submission"], "companyId")?.to_owned();
    let plan = &mut application["listingPlan"];
    let pricing = &mut plan["pricing"];
    pricing["priceDay"] = json!(121);
    rehash_pricing(pricing)?;
    let pricing_hash = str_field(pricing, "pricingHash")?.to_owned();

    let plan_id = stable_id(
        "ipo-plan",
        &[&application_id, &company_id, &pricing_hash],
        PLAN_HASH_DOMAIN,
    )?;
    let action_id = format!(
        "ipo-action-{}",
        plan_id
            .strip_prefix("ipo-plan-")
            .ok_or_else(|| test_error("derived IPO plan id has the wrong prefix"))?
    );
    plan["planId"] = Value::String(plan_id.clone());
    plan["actionId"] = Value::String(action_id.clone());
    let intent = &mut plan["founderImmediateIntent"];
    intent["intentId"] = Value::String(stable_id(
        "ipo-intent",
        &[&application_id, &plan_id, "FOUNDER_IMMEDIATE"],
        INTENT_HASH_DOMAIN,
    )?);
    intent["claimId"] = Value::String(stable_id(
        "ipo-claim",
        &[&application_id, &plan_id, "FOUNDER_IMMEDIATE"],
        INTENT_HASH_DOMAIN,
    )?);
    intent["actionId"] = Value::String(action_id);
    intent["createdDay"] = json!(121);
    rehash_intent(intent)?;
    rehash_plan(plan)?;

    rehash_application(application)?;
    rehash_book(&mut document)?;
    let source = render_canonical(&document)?;
    let _ = assert_decode_rejected(
        "hash-consistent/pricing-day-differs-from-roadshow-end",
        &source,
        Some(IpoErrorCodeV1::CorruptedSnapshot),
    )?;
    Ok(())
}

#[test]
fn ipo_book_codec_release_fields_must_keep_valid_shape_even_with_valid_hashes() -> TestResult<()> {
    let fixture = fixture()?;
    for (label, field, value, expected) in [
        (
            "hash-consistent/empty-release-request-id",
            "releaseRequestId",
            json!(""),
            IpoErrorCodeV1::InvalidInput,
        ),
        (
            "hash-consistent/invalid-release-evidence-hash",
            "releaseEvidenceHash",
            json!("not-a-sha256-hash"),
            IpoErrorCodeV1::InvalidInput,
        ),
    ] {
        let mut document = fixture.document.clone();
        let index = find_application(&document, LISTED_RELEASES_ID)?;
        let application = &mut document["applications"][index];
        application["escrow"]["tranche90"][field] = value;
        rehash_escrow(&mut application["escrow"])?;
        rehash_application(application)?;
        rehash_book(&mut document)?;
        let _ = assert_decode_rejected(label, &render_canonical(&document)?, Some(expected))?;
    }
    Ok(())
}

#[test]
fn ipo_book_codec_released_day_cannot_predate_its_intent_with_valid_hashes() -> TestResult<()> {
    let fixture = fixture()?;
    let mut document = fixture.document.clone();
    let index = find_application(&document, LISTED_RELEASES_ID)?;
    let application = &mut document["applications"][index];
    application["escrow"]["tranche180"]["appliedDay"] = json!(309);
    rehash_escrow(&mut application["escrow"])?;
    rehash_application(application)?;
    rehash_book(&mut document)?;
    let _ = assert_decode_rejected(
        "hash-consistent/released-day-before-intent",
        &render_canonical(&document)?,
        Some(IpoErrorCodeV1::CorruptedSnapshot),
    )?;
    Ok(())
}

fn fixture() -> TestResult<Fixture> {
    let mut book = IpoApplicationBookV1::empty();
    for (application_id, company_id) in [
        (CANDIDATE_ID, "company-candidate"),
        (ROADSHOW_ID, "company-roadshow"),
        (PREPARED_ID, "company-prepared"),
        (CANCELLED_ID, "company-cancelled"),
        (LISTED_LOCKED_ID, "company-listed-locked"),
        (LISTED_RELEASES_ID, "company-listed-releases"),
    ] {
        book.submit(submission(application_id, company_id)?)?;
    }

    application_mut(&mut book, ROADSHOW_ID)?
        .begin_roadshow(format!("roadshow-{ROADSHOW_ID}"), 100)?;

    let prepared = application_mut(&mut book, PREPARED_ID)?;
    prepare_listing(prepared, PREPARED_ID)?;

    let cancelled = application_mut(&mut book, CANCELLED_ID)?;
    prepare_listing(cancelled, CANCELLED_ID)?;
    cancelled.cancel(
        format!("cancel-{CANCELLED_ID}"),
        131,
        IpoCancellationReasonV1::PlayerRequested,
    )?;

    let listed_locked = application_mut(&mut book, LISTED_LOCKED_ID)?;
    let plan = prepare_listing(listed_locked, LISTED_LOCKED_ID)?;
    listed_locked.acknowledge_listing(
        plan.plan_id(),
        130,
        plan.founder_immediate_intent().amount(),
    )?;

    let listed_releases = application_mut(&mut book, LISTED_RELEASES_ID)?;
    let plan = prepare_listing(listed_releases, LISTED_RELEASES_ID)?;
    listed_releases.acknowledge_listing(
        plan.plan_id(),
        130,
        plan.founder_immediate_intent().amount(),
    )?;
    let _tranche_90 = prepare_release(listed_releases, IpoTrancheKindV1::Day90, 220)?;
    let tranche_180 = prepare_release(listed_releases, IpoTrancheKindV1::Day180, 310)?;
    listed_releases.acknowledge_tranche_release(
        IpoTrancheKindV1::Day180,
        tranche_180.intent_id(),
        310,
        tranche_180.amount(),
    )?;

    let snapshot = book.snapshot()?;
    let encoded = encode_ipo_application_book_snapshot(&snapshot)?;
    let document: Value = serde_json::from_str(&encoded)?;
    assert_eq!(render_canonical(&document)?, encoded);
    Ok(Fixture {
        snapshot,
        encoded,
        document,
    })
}

fn test_disclosure(company_id: &str) -> Result<IpoDisclosureV1, IpoError> {
    IpoDisclosureV1::new(IpoDisclosureInputV1 {
        disclosure_id: format!("disclosure-{company_id}"),
        company_id: company_id.to_owned(),
        disclosure_version: 1,
        as_of_day: 90,
        asset_basis_id: format!("asset-basis-{company_id}"),
        asset_basis_hash: ASSET_BASIS_HASH.to_owned(),
        asset_count: 3,
        operating_history_days: 90,
        base_revenue: Money::from_minor_units(1_000_000),
        base_profit: Money::from_minor_units(100_000),
        asset_coverage: RatePpm::from_unit_interval(900_000).unwrap_or_default(),
        material_events_open: false,
        obligations_clear: true,
    })
}

fn submission(application_id: &str, company_id: &str) -> TestResult<IpoApplicationSubmissionV1> {
    Ok(IpoApplicationSubmissionV1::new(
        IpoApplicationSubmissionInputV1 {
            application_id: application_id.to_owned(),
            player_id: "ipo-codec-player".to_owned(),
            company_id: company_id.to_owned(),
            instrument_id: format!("equity-{company_id}"),
            policy_id: IpoPolicyV1::stage5_v1().policy_id().to_owned(),
            policy_version: IpoPolicyV1::stage5_v1().version(),
            submitted_day: 100,
            disclosure: test_disclosure(company_id)?,
        },
    )?)
}

fn application_mut<'a>(
    book: &'a mut IpoApplicationBookV1,
    application_id: &str,
) -> TestResult<&'a mut PlayerIpoApplicationV1> {
    book.application_mut(application_id)
        .ok_or_else(|| test_error(&format!("missing fixture application: {application_id}")))
}

fn prepare_listing(
    application: &mut PlayerIpoApplicationV1,
    application_id: &str,
) -> TestResult<IpoListingPlanV1> {
    application.begin_roadshow(format!("roadshow-{application_id}"), 100)?;
    let disclosure = application.submission().disclosure();
    let result = application.price_and_prepare_listing(IpoPricingInputV1 {
        request_id: format!("pricing-{application_id}"),
        price_day: 130,
        disclosure_id: disclosure.disclosure_id().to_owned(),
        disclosure_hash: disclosure.disclosure_hash().to_owned(),
        approved_fair_price_per_share: Money::from_minor_units(1_000_000),
        total_shares: 1_000_000,
        float_ppm: RatePpm::from_unit_interval(300_000)
            .map_err(|error| test_error(&format!("invalid fixture float ratio: {error}")))?,
    })?;
    Ok(result.plan().clone())
}

fn prepare_release(
    application: &mut PlayerIpoApplicationV1,
    kind: IpoTrancheKindV1,
    game_day: u64,
) -> TestResult<IpoCashIntentV1> {
    let disclosure = application.submission().disclosure();
    let evidence = IpoUnlockEvidenceV1::new(
        format!("release-{game_day}"),
        game_day,
        disclosure.disclosure_id().to_owned(),
        disclosure.disclosure_hash().to_owned(),
        disclosure.asset_basis_hash().to_owned(),
        RatePpm::from_unit_interval(900_000)
            .map_err(|error| test_error(&format!("invalid fixture coverage: {error}")))?,
        false,
        true,
        0,
        false,
    )?;
    match application.request_tranche_release(kind, evidence)? {
        IpoReleaseRequestResultV1::Prepared { intent } => Ok(intent),
        _ => Err(test_error("fixture release was not prepared")),
    }
}

fn render_canonical(document: &Value) -> TestResult<String> {
    render_book(document)
}

fn render_book(document: &Value) -> TestResult<String> {
    let applications = document["applications"]
        .as_array()
        .ok_or_else(|| test_error("applications are not an array"))?
        .iter()
        .map(render_application)
        .collect::<TestResult<Vec<_>>>()?;
    render_object(&[
        ("schemaVersion", scalar(&document["schemaVersion"])?),
        ("policyId", scalar(&document["policyId"])?),
        ("policyVersion", scalar(&document["policyVersion"])?),
        ("applications", format!("[{}]", applications.join(","))),
        ("stateHash", scalar(&document["stateHash"])?),
    ])
}

fn render_application(application: &Value) -> TestResult<String> {
    render_object(&[
        ("submission", render_submission(&application["submission"])?),
        ("status", scalar(&application["status"])?),
        (
            "roadshow",
            nullable(&application["roadshow"], render_roadshow)?,
        ),
        (
            "listingPlan",
            nullable(&application["listingPlan"], render_listing_plan)?,
        ),
        ("listingDay", scalar(&application["listingDay"])?),
        (
            "listingAppliedAmountMinorUnits",
            scalar(&application["listingAppliedAmountMinorUnits"])?,
        ),
        ("escrow", nullable(&application["escrow"], render_escrow)?),
        (
            "cancellation",
            nullable(&application["cancellation"], render_cancellation)?,
        ),
        ("lastGameDay", scalar(&application["lastGameDay"])?),
        ("stateHash", scalar(&application["stateHash"])?),
    ])
}

fn render_submission(submission: &Value) -> TestResult<String> {
    render_object(&[
        ("applicationId", scalar(&submission["applicationId"])?),
        ("playerId", scalar(&submission["playerId"])?),
        ("companyId", scalar(&submission["companyId"])?),
        ("instrumentId", scalar(&submission["instrumentId"])?),
        ("policyId", scalar(&submission["policyId"])?),
        ("policyVersion", scalar(&submission["policyVersion"])?),
        ("submittedDay", scalar(&submission["submittedDay"])?),
        ("disclosure", render_disclosure(&submission["disclosure"])?),
        ("submissionHash", scalar(&submission["submissionHash"])?),
    ])
}

fn render_disclosure(disclosure: &Value) -> TestResult<String> {
    render_object(&[
        ("disclosureId", scalar(&disclosure["disclosureId"])?),
        ("companyId", scalar(&disclosure["companyId"])?),
        (
            "disclosureVersion",
            scalar(&disclosure["disclosureVersion"])?,
        ),
        ("asOfDay", scalar(&disclosure["asOfDay"])?),
        ("assetBasisId", scalar(&disclosure["assetBasisId"])?),
        ("assetBasisHash", scalar(&disclosure["assetBasisHash"])?),
        ("assetCount", scalar(&disclosure["assetCount"])?),
        (
            "operatingHistoryDays",
            scalar(&disclosure["operatingHistoryDays"])?,
        ),
        (
            "baseRevenueMinorUnits",
            scalar(&disclosure["baseRevenueMinorUnits"])?,
        ),
        (
            "baseProfitMinorUnits",
            scalar(&disclosure["baseProfitMinorUnits"])?,
        ),
        ("assetCoveragePpm", scalar(&disclosure["assetCoveragePpm"])?),
        (
            "materialEventsOpen",
            scalar(&disclosure["materialEventsOpen"])?,
        ),
        ("obligationsClear", scalar(&disclosure["obligationsClear"])?),
        ("disclosureHash", scalar(&disclosure["disclosureHash"])?),
    ])
}

fn render_roadshow(roadshow: &Value) -> TestResult<String> {
    render_object(&[
        ("requestId", scalar(&roadshow["requestId"])?),
        ("startDay", scalar(&roadshow["startDay"])?),
        ("endDay", scalar(&roadshow["endDay"])?),
        ("roadshowHash", scalar(&roadshow["roadshowHash"])?),
    ])
}

fn render_listing_plan(plan: &Value) -> TestResult<String> {
    render_object(&[
        ("planId", scalar(&plan["planId"])?),
        ("actionId", scalar(&plan["actionId"])?),
        ("applicationId", scalar(&plan["applicationId"])?),
        ("companyId", scalar(&plan["companyId"])?),
        ("instrumentId", scalar(&plan["instrumentId"])?),
        ("policyId", scalar(&plan["policyId"])?),
        ("policyVersion", scalar(&plan["policyVersion"])?),
        ("pricing", render_pricing(&plan["pricing"])?),
        (
            "founderImmediateIntent",
            render_intent(&plan["founderImmediateIntent"])?,
        ),
        ("planHash", scalar(&plan["planHash"])?),
    ])
}

fn render_pricing(pricing: &Value) -> TestResult<String> {
    render_object(&[
        ("requestId", scalar(&pricing["requestId"])?),
        ("priceDay", scalar(&pricing["priceDay"])?),
        ("disclosureId", scalar(&pricing["disclosureId"])?),
        ("disclosureHash", scalar(&pricing["disclosureHash"])?),
        (
            "approvedFairPriceMinorUnits",
            scalar(&pricing["approvedFairPriceMinorUnits"])?,
        ),
        (
            "issuePricePerShareMinorUnits",
            scalar(&pricing["issuePricePerShareMinorUnits"])?,
        ),
        ("totalShares", scalar(&pricing["totalShares"])?),
        ("publicFloatShares", scalar(&pricing["publicFloatShares"])?),
        ("floatPpm", scalar(&pricing["floatPpm"])?),
        (
            "grossProceedsMinorUnits",
            scalar(&pricing["grossProceedsMinorUnits"])?,
        ),
        (
            "underwritingFeeMinorUnits",
            scalar(&pricing["underwritingFeeMinorUnits"])?,
        ),
        (
            "netProceedsMinorUnits",
            scalar(&pricing["netProceedsMinorUnits"])?,
        ),
        (
            "founderImmediateMinorUnits",
            scalar(&pricing["founderImmediateMinorUnits"])?,
        ),
        (
            "tranche90AmountMinorUnits",
            scalar(&pricing["tranche90AmountMinorUnits"])?,
        ),
        (
            "tranche180AmountMinorUnits",
            scalar(&pricing["tranche180AmountMinorUnits"])?,
        ),
        ("pricingHash", scalar(&pricing["pricingHash"])?),
    ])
}

fn render_intent(intent: &Value) -> TestResult<String> {
    render_object(&[
        ("intentId", scalar(&intent["intentId"])?),
        ("claimId", scalar(&intent["claimId"])?),
        ("actionId", scalar(&intent["actionId"])?),
        ("kind", scalar(&intent["kind"])?),
        ("source", scalar(&intent["source"])?),
        ("destination", scalar(&intent["destination"])?),
        ("amountMinorUnits", scalar(&intent["amountMinorUnits"])?),
        ("createdDay", scalar(&intent["createdDay"])?),
        ("intentHash", scalar(&intent["intentHash"])?),
    ])
}

fn render_escrow(escrow: &Value) -> TestResult<String> {
    render_object(&[
        ("applicationId", scalar(&escrow["applicationId"])?),
        ("planId", scalar(&escrow["planId"])?),
        (
            "initialBalanceMinorUnits",
            scalar(&escrow["initialBalanceMinorUnits"])?,
        ),
        (
            "releasedTotalMinorUnits",
            scalar(&escrow["releasedTotalMinorUnits"])?,
        ),
        ("tranche90", render_tranche(&escrow["tranche90"])?),
        ("tranche180", render_tranche(&escrow["tranche180"])?),
        ("scheduleHash", scalar(&escrow["scheduleHash"])?),
    ])
}

fn render_tranche(tranche: &Value) -> TestResult<String> {
    render_object(&[
        ("plan", render_tranche_plan(&tranche["plan"])?),
        ("status", scalar(&tranche["status"])?),
        ("releaseRequestId", scalar(&tranche["releaseRequestId"])?),
        (
            "releaseEvidenceHash",
            scalar(&tranche["releaseEvidenceHash"])?,
        ),
        ("intent", nullable(&tranche["intent"], render_intent)?),
        ("appliedDay", scalar(&tranche["appliedDay"])?),
    ])
}

fn render_tranche_plan(plan: &Value) -> TestResult<String> {
    render_object(&[
        ("kind", scalar(&plan["kind"])?),
        ("offsetDays", scalar(&plan["offsetDays"])?),
        ("amountMinorUnits", scalar(&plan["amountMinorUnits"])?),
        ("claimId", scalar(&plan["claimId"])?),
        ("planHash", scalar(&plan["planHash"])?),
    ])
}

fn render_cancellation(cancellation: &Value) -> TestResult<String> {
    render_object(&[
        ("requestId", scalar(&cancellation["requestId"])?),
        ("gameDay", scalar(&cancellation["gameDay"])?),
        ("reason", scalar(&cancellation["reason"])?),
        (
            "cancellationHash",
            scalar(&cancellation["cancellationHash"])?,
        ),
    ])
}

fn nullable(value: &Value, render: fn(&Value) -> TestResult<String>) -> TestResult<String> {
    if value.is_null() {
        Ok("null".to_owned())
    } else if value.is_object() {
        render(value)
    } else {
        Err(test_error(
            "nullable document field is not null or an object",
        ))
    }
}

fn scalar(value: &Value) -> TestResult<String> {
    if value.is_array() || value.is_object() {
        return Err(test_error("scalar document field is structured"));
    }
    Ok(serde_json::to_string(value)?)
}

fn render_object(fields: &[(&str, String)]) -> TestResult<String> {
    let mut rendered = String::from("{");
    for (index, (key, value)) in fields.iter().enumerate() {
        if index != 0 {
            rendered.push(',');
        }
        rendered.push_str(&serde_json::to_string(key)?);
        rendered.push(':');
        rendered.push_str(value);
    }
    rendered.push('}');
    Ok(rendered)
}

fn rehash_intent(intent: &mut Value) -> TestResult<()> {
    let mut writer = CanonicalWriter::new(INTENT_HASH_DOMAIN)?;
    writer.text(str_field(intent, "intentId")?)?;
    writer.text(str_field(intent, "claimId")?)?;
    writer.text(str_field(intent, "actionId")?)?;
    writer.text(str_field(intent, "kind")?)?;
    writer.text(str_field(intent, "source")?)?;
    writer.text(str_field(intent, "destination")?)?;
    writer.signed_long("amountMinorUnits", i64_field(intent, "amountMinorUnits")?)?;
    writer.signed_long("createdDay", i64_field(intent, "createdDay")?)?;
    intent["intentHash"] = Value::String(writer.finish_hex());
    Ok(())
}

fn rehash_pricing(pricing: &mut Value) -> TestResult<()> {
    let mut writer = CanonicalWriter::new(PRICING_HASH_DOMAIN)?;
    writer.text(str_field(pricing, "requestId")?)?;
    writer.signed_long("priceDay", i64_field(pricing, "priceDay")?)?;
    writer.text(str_field(pricing, "disclosureId")?)?;
    writer.text(str_field(pricing, "disclosureHash")?)?;
    for (field, label) in [
        ("approvedFairPriceMinorUnits", "approvedFairPriceMinorUnits"),
        ("issuePricePerShareMinorUnits", "issuePriceMinorUnits"),
        ("totalShares", "totalShares"),
        ("publicFloatShares", "publicFloatShares"),
        ("floatPpm", "floatPpm"),
        ("grossProceedsMinorUnits", "grossProceedsMinorUnits"),
        ("underwritingFeeMinorUnits", "underwritingFeeMinorUnits"),
        ("netProceedsMinorUnits", "netProceedsMinorUnits"),
        ("founderImmediateMinorUnits", "founderImmediateMinorUnits"),
        ("tranche90AmountMinorUnits", "tranche90AmountMinorUnits"),
        ("tranche180AmountMinorUnits", "tranche180AmountMinorUnits"),
    ] {
        writer.signed_long(label, i64_field(pricing, field)?)?;
    }
    pricing["pricingHash"] = Value::String(writer.finish_hex());
    Ok(())
}

fn rehash_plan(plan: &mut Value) -> TestResult<()> {
    let pricing = plan
        .get("pricing")
        .ok_or_else(|| test_error("listing plan pricing is missing"))?;
    let intent = plan
        .get("founderImmediateIntent")
        .ok_or_else(|| test_error("listing plan founder intent is missing"))?;
    let pricing_hash = str_field(pricing, "pricingHash")?.to_owned();
    let intent_hash = str_field(intent, "intentHash")?.to_owned();

    let mut writer = CanonicalWriter::new(PLAN_HASH_DOMAIN)?;
    writer.text(str_field(plan, "planId")?)?;
    writer.text(str_field(plan, "actionId")?)?;
    writer.text(str_field(plan, "applicationId")?)?;
    writer.text(str_field(plan, "companyId")?)?;
    writer.text(str_field(plan, "instrumentId")?)?;
    writer.text(str_field(plan, "policyId")?)?;
    writer.unsigned_int("policyVersion", u32_field(plan, "policyVersion")?)?;
    writer.text(&pricing_hash)?;
    writer.text(&intent_hash)?;
    plan["planHash"] = Value::String(writer.finish_hex());
    Ok(())
}

fn rehash_escrow(escrow: &mut Value) -> TestResult<()> {
    for tranche_name in ["tranche90", "tranche180"] {
        let tranche = escrow.get_mut(tranche_name).ok_or_else(|| {
            test_error(&format!("missing fixture escrow tranche: {tranche_name}"))
        })?;
        let plan = tranche
            .get_mut("plan")
            .ok_or_else(|| test_error("escrow tranche plan is missing"))?;
        let mut writer = CanonicalWriter::new(TRANCHE_PLAN_HASH_DOMAIN)?;
        writer.text(str_field(plan, "kind")?)?;
        writer.signed_long("offsetDays", i64_field(plan, "offsetDays")?)?;
        writer.signed_long("amountMinorUnits", i64_field(plan, "amountMinorUnits")?)?;
        writer.text(str_field(plan, "claimId")?)?;
        plan["planHash"] = Value::String(writer.finish_hex());
    }

    let initial_balance = i64_field(escrow, "initialBalanceMinorUnits")?;
    let released_total = i64_field(escrow, "releasedTotalMinorUnits")?;
    let mut writer = CanonicalWriter::new(ESCROW_HASH_DOMAIN)?;
    writer.text(str_field(escrow, "applicationId")?)?;
    writer.text(str_field(escrow, "planId")?)?;
    writer.signed_long("initialBalanceMinorUnits", initial_balance)?;
    writer.signed_long("releasedTotalMinorUnits", released_total)?;
    for tranche_name in ["tranche90", "tranche180"] {
        let tranche = &escrow[tranche_name];
        let plan = &tranche["plan"];
        writer.text(str_field(plan, "planHash")?)?;
        writer.text(str_field(tranche, "status")?)?;
        writer.optional_text(
            "releaseRequestId",
            optional_str_field(tranche, "releaseRequestId")?,
        )?;
        writer.optional_text(
            "releaseEvidenceHash",
            optional_str_field(tranche, "releaseEvidenceHash")?,
        )?;
        let intent_hash = match &tranche["intent"] {
            Value::Null => None,
            intent => Some(str_field(intent, "intentHash")?),
        };
        writer.optional_text("releaseIntentHash", intent_hash)?;
        writer.optional_signed_long("appliedDay", optional_i64_field(tranche, "appliedDay")?)?;
    }
    escrow["scheduleHash"] = Value::String(writer.finish_hex());
    Ok(())
}

fn rehash_application(application: &mut Value) -> TestResult<()> {
    let submission_hash = str_field(&application["submission"], "submissionHash")?.to_owned();
    let roadshow_hash = match &application["roadshow"] {
        Value::Null => None,
        value => Some(str_field(value, "roadshowHash")?.to_owned()),
    };
    let listing_plan_hash = match &application["listingPlan"] {
        Value::Null => None,
        value => Some(str_field(value, "planHash")?.to_owned()),
    };
    let listing_day = optional_i64_field(application, "listingDay")?;
    let listing_applied_amount = optional_i64_field(application, "listingAppliedAmountMinorUnits")?;
    let escrow_hash = match &application["escrow"] {
        Value::Null => None,
        value => Some(str_field(value, "scheduleHash")?.to_owned()),
    };
    let cancellation_hash = match &application["cancellation"] {
        Value::Null => None,
        value => Some(str_field(value, "cancellationHash")?.to_owned()),
    };

    let mut writer = CanonicalWriter::new(APPLICATION_HASH_DOMAIN)?;
    writer.text(&submission_hash)?;
    writer.text(str_field(application, "status")?)?;
    writer.optional_text("roadshowHash", roadshow_hash.as_deref())?;
    writer.optional_text("listingPlanHash", listing_plan_hash.as_deref())?;
    writer.optional_signed_long("listingDay", listing_day)?;
    writer.optional_signed_long("listingAppliedAmountMinorUnits", listing_applied_amount)?;
    writer.optional_text("escrowHash", escrow_hash.as_deref())?;
    writer.optional_text("cancellationHash", cancellation_hash.as_deref())?;
    writer.signed_long("lastGameDay", i64_field(application, "lastGameDay")?)?;
    application["stateHash"] = Value::String(writer.finish_hex());
    Ok(())
}

fn rehash_book(document: &mut Value) -> TestResult<()> {
    let mut applications = document["applications"]
        .as_array()
        .ok_or_else(|| test_error("fixture applications are not an array"))?
        .iter()
        .map(|application| {
            Ok((
                str_field(&application["submission"], "applicationId")?.to_owned(),
                application,
            ))
        })
        .collect::<TestResult<Vec<_>>>()?;
    applications.sort_by(|left, right| left.0.cmp(&right.0));

    let mut writer = CanonicalWriter::new(BOOK_HASH_DOMAIN)?;
    for (application_id, application) in applications {
        writer.text(&application_id)?;
        writer.text(str_field(application, "stateHash")?)?;
    }
    document["stateHash"] = Value::String(writer.finish_hex());
    Ok(())
}

fn stable_id(prefix: &str, values: &[&str], domain: &str) -> TestResult<String> {
    let mut writer = CanonicalWriter::new(domain)?;
    for value in values {
        writer.text(value)?;
    }
    let hash = writer.finish_hex();
    let short = hash
        .get(..32)
        .ok_or_else(|| test_error("canonical hash is shorter than a stable id suffix"))?;
    Ok(format!("{prefix}-{short}"))
}

fn find_application(document: &Value, application_id: &str) -> TestResult<usize> {
    document["applications"]
        .as_array()
        .ok_or_else(|| test_error("applications are not an array"))?
        .iter()
        .position(|application| {
            application["submission"]["applicationId"].as_str() == Some(application_id)
        })
        .ok_or_else(|| test_error(&format!("application is missing: {application_id}")))
}

fn collect_string_fields(
    value: &Value,
    prefix: &str,
    predicate: impl Fn(&str, &str) -> bool + Copy,
    paths: &mut Vec<String>,
) {
    match value {
        Value::Object(object) => {
            for (key, child) in object {
                let path = format!("{prefix}/{}", key.replace('~', "~0").replace('/', "~1"));
                if let Some(text) = child.as_str() {
                    if predicate(key, text) {
                        paths.push(path.clone());
                    }
                } else {
                    collect_string_fields(child, &path, predicate, paths);
                }
            }
        }
        Value::Array(array) => {
            for (index, child) in array.iter().enumerate() {
                collect_string_fields(child, &format!("{prefix}/{index}"), predicate, paths);
            }
        }
        _ => {}
    }
}

fn split_pointer(pointer: &str) -> TestResult<(&str, &str)> {
    let (parent, field) = pointer
        .rsplit_once('/')
        .ok_or_else(|| test_error(&format!("pointer has no field segment: {pointer}")))?;
    Ok((parent, field))
}

fn str_field<'a>(value: &'a Value, field: &str) -> TestResult<&'a str> {
    value
        .get(field)
        .and_then(Value::as_str)
        .ok_or_else(|| test_error(&format!("field {field} is not a string")))
}

fn i64_field(value: &Value, field: &str) -> TestResult<i64> {
    value
        .get(field)
        .and_then(Value::as_i64)
        .ok_or_else(|| test_error(&format!("field {field} is not an i64")))
}

fn u32_field(value: &Value, field: &str) -> TestResult<u32> {
    let value = i64_field(value, field)?;
    u32::try_from(value).map_err(|_| test_error(&format!("field {field} is not a u32")))
}

fn optional_str_field<'a>(value: &'a Value, field: &str) -> TestResult<Option<&'a str>> {
    match value.get(field) {
        Some(Value::Null) | None => Ok(None),
        Some(Value::String(text)) => Ok(Some(text)),
        Some(_) => Err(test_error(&format!("field {field} is not null or string"))),
    }
}

fn optional_i64_field(value: &Value, field: &str) -> TestResult<Option<i64>> {
    match value.get(field) {
        Some(Value::Null) | None => Ok(None),
        Some(Value::Number(number)) => number
            .as_i64()
            .map(Some)
            .ok_or_else(|| test_error(&format!("field {field} is not an i64"))),
        Some(_) => Err(test_error(&format!("field {field} is not null or number"))),
    }
}

fn assert_decode_rejected(
    label: &str,
    source: &str,
    expected: Option<IpoErrorCodeV1>,
) -> TestResult<IpoError> {
    let outcome = catch_unwind(AssertUnwindSafe(|| {
        decode_ipo_application_book_snapshot(source)
    }));
    let failure = match outcome {
        Ok(Ok(_snapshot)) => {
            return Err(test_error(&format!(
                "{label}: corrupted IPO book was accepted"
            )));
        }
        Ok(Err(failure)) => failure,
        Err(payload) => {
            return Err(test_error(&format!(
                "{label}: decoder panicked: {}",
                panic_message(payload)
            )));
        }
    };
    if let Some(expected) = expected {
        if failure.code() != expected {
            return Err(test_error(&format!(
                "{label}: expected {expected:?}, got {:?} ({})",
                failure.code(),
                failure.diagnostic()
            )));
        }
    }
    Ok(failure)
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

fn test_error(message: &str) -> Box<dyn Error> {
    Box::new(io::Error::other(message.to_owned()))
}
