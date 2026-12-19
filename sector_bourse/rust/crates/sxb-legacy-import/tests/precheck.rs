//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-import/tests/precheck.rs
//! Crate：sxb-legacy-import
//!
//! 职责：
//!   验证 v3 只读预检的证据、摘要、条件默认值、阻断/警告、排序、差异和恢复提示完整契约。
//!
//! 边界与不变量：
//!   测试只处理内存文本，不连接持久化、游戏、终端或命令路径。
//!
//! 已知风险：
//!   任何原因码、路径、消息、数值规范或排序变化都必须显式更新本文件与冻结向量。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

mod common;

use common::{
    complete, missing_root_field, mixed_public_company_without_float, multiple_pending_offers,
    non_public_company, pending_day, public_company_missing_field, replace_once, unknown_fields,
};
use sxb_legacy_import::{
    precheck, LegacyImportFinding, LegacyImportPreview, LegacyImportStatus,
    LegacyPositionDirection, LegacyReasonCode,
};

type TestResult = Result<(), Box<dyn std::error::Error>>;

const COMPLETE_SHA256: &str =
    "sha256:e874258b556dd2b3c6084bea313c4a8a40ed7eb020a200dc57699043ce5fe9d1";

fn has_finding(findings: &[LegacyImportFinding], code: LegacyReasonCode, path: &str) -> bool {
    findings
        .iter()
        .any(|finding| finding.code() == code && finding.path() == path)
}

fn has_difference(preview: &LegacyImportPreview, path: &str, value: &str) -> bool {
    preview
        .differences()
        .iter()
        .any(|entry| entry.source_path() == path && entry.source_value() == value)
}

fn has_difference_path(preview: &LegacyImportPreview, path: &str) -> bool {
    preview
        .differences()
        .iter()
        .any(|entry| entry.source_path() == path)
}

fn has_item(preview: &LegacyImportPreview, path: &str, code: LegacyReasonCode) -> bool {
    preview
        .migratable_items()
        .iter()
        .any(|item| item.source_path() == path && item.reason_code() == code)
}

#[test]
fn maps_complete_fixture_and_keeps_exact_evidence() -> TestResult {
    let source = complete();
    let preview = precheck(Some(&source));

    assert!(!preview.is_blocked(), "{:?}", preview.blockers());
    assert_eq!(preview.status(), LegacyImportStatus::PreviewReady);
    assert_eq!(preview.source_version(), Some(3));
    let evidence = preview.source_evidence().ok_or("missing source evidence")?;
    assert_eq!(evidence.raw_java_string(), source);
    assert_eq!(evidence.java_chars(), source.encode_utf16().count() as u64);
    assert_eq!(evidence.utf8_bytes(), source.len() as u64);
    assert_eq!(evidence.sha256_utf8(), COMPLETE_SHA256);
    assert_eq!(evidence.source_key(), "legacy_external_state");
    assert_eq!(evidence.exact_utf8_bytes(), source.as_bytes());

    let root = preview.root_summary().ok_or("missing root summary")?;
    assert_eq!(root.seed(), 424_242);
    assert_eq!(root.day(), 17);
    assert_eq!(root.moment(), 123_456_789);
    assert!(root.started());
    assert_eq!(root.start_timestamp(), 1_000_000);
    assert_eq!(root.start_day_fraction(), "0.25");
    assert_eq!(root.start_cycle(), 2);
    assert_eq!(root.start_month(), 6);
    assert_eq!(root.start_day(), 12);
    assert_eq!(root.revenue_mode(), "market");
    assert_eq!(root.average_value("revEma", "AUR"), Some("12.5"));
    assert_eq!(root.streaks().get("AUR"), Some(&[2, -1]));
    assert_eq!(
        root.owners().get("colony:aurora").map(String::as_str),
        Some("hegemony")
    );
    assert_eq!(root.codes(), &["AUR".to_owned(), "指数".to_owned()]);
    assert_eq!(root.listed_count(), 1);
    assert_eq!(root.delisted_count(), 0);
    assert_eq!(root.news_count(), 0);

    let account = preview.account().ok_or("missing account")?;
    assert_eq!(account.cash(), "1234.5");
    assert_eq!(account.debt(), "10");
    assert_eq!(account.fees(), "3.5");
    assert_eq!(account.position_count(), 1);
    assert_eq!(account.order_count(), 1);
    assert_eq!(account.trade_count(), 1);
    assert_eq!(account.history_point_count(), 2);
    assert_eq!(account.watch().len(), 2);

    assert_eq!(preview.positions().len(), 1);
    let position = &preview.positions()[0];
    assert_eq!(position.shares(), -4);
    assert_eq!(position.direction(), LegacyPositionDirection::Short);
    assert_eq!(position.cost(), "12.25");

    assert_eq!(preview.companies().len(), 1);
    let company = &preview.companies()[0];
    assert_eq!(company.kind(), "stock");
    assert_eq!(company.previous_close(), "24");
    assert_eq!(company.float_fraction(), "0.4");
    assert_eq!(company.paid_total(), "500");
    assert_eq!(company.raised(), "8000000");
    assert_eq!(company.base_profit(), "120000");
    assert_eq!(company.report_ratio(), "0.8");
    assert_eq!(company.shell_months(), 2);
    assert_eq!(company.period_start(), 4);
    assert_eq!(company.offer_ban_until(), 9);
    assert_eq!(company.withheld().len(), 2);
    assert_eq!(company.withheld()[1].amount(), "25.5");

    let founder = preview.founder().ok_or("missing founder")?;
    assert!(founder.pending().is_empty());
    assert_eq!(founder.since().get("company:aurora"), Some(&3));
    assert_eq!(founder.ban().get("energy"), Some(&9));

    assert!(has_finding(
        preview.warnings(),
        LegacyReasonCode::FieldUnavailableInV3,
        "$.founder.lastPayment"
    ));
    assert!(has_finding(
        preview.warnings(),
        LegacyReasonCode::ConditionalOrderRequiresConfirmation,
        "$.account.orders[0]"
    ));
    assert!(has_finding(
        preview.warnings(),
        LegacyReasonCode::TradesNotMigratable,
        "$.account.trades"
    ));
    assert!(!preview.migratable_items().is_empty());
    assert!(!preview.differences().is_empty());
    assert!(has_difference(&preview, "$.listed[0].float", "0.4"));
    assert!(has_difference(&preview, "$.listed[0].paid", "500"));
    assert!(has_difference(&preview, "$.listed[0].raised", "8000000"));
    assert!(has_difference(
        &preview,
        "$.listed[0].withheld[0]",
        "day=1|amount=100"
    ));
    assert!(has_difference(
        &preview,
        "$.listed[0].withheld[1]",
        "day=2|amount=25.5"
    ));
    Ok(())
}

#[test]
fn blocks_every_missing_required_root_field() -> TestResult {
    for field in [
        "version",
        "seed",
        "day",
        "moment",
        "started",
        "revenueMode",
        "startTs",
        "startFrac",
        "startCycle",
        "startMonth",
        "startDay",
        "revEma",
        "profitEma",
        "totalEma",
        "playerEma",
        "revLong",
        "profitLong",
        "sectorRevLong",
        "sectorProfitLong",
        "streaks",
        "owners",
        "codes",
        "listed",
        "delisted",
        "news",
        "account",
        "markets",
        "founder",
    ] {
        let source = missing_root_field(field)?;
        let preview = precheck(Some(&source));
        let expected = if field == "version" {
            LegacyReasonCode::VersionMissing
        } else {
            LegacyReasonCode::FieldMissing
        };
        assert!(preview.is_blocked(), "{field}");
        assert!(
            has_finding(preview.blockers(), expected, &format!("$.{field}")),
            "{field}: {:?}",
            preview.blockers()
        );
        assert!(preview.root_summary().is_none(), "{field}");
    }
    Ok(())
}

#[test]
fn blocks_malformed_unconditional_root_field_types() -> TestResult {
    let moment = replace_once(&complete(), "\"moment\": 123456789", "\"moment\": \"soon\"")?;
    let started = replace_once(&complete(), "\"started\": true", "\"started\": 0")?;
    let markets = replace_once(&complete(), "\"markets\": {}", "\"markets\": []")?;
    assert!(has_finding(
        precheck(Some(&moment)).blockers(),
        LegacyReasonCode::FieldTypeInvalid,
        "$.moment"
    ));
    assert!(has_finding(
        precheck(Some(&started)).blockers(),
        LegacyReasonCode::FieldTypeInvalid,
        "$.started"
    ));
    assert!(has_finding(
        precheck(Some(&markets)).blockers(),
        LegacyReasonCode::FieldTypeInvalid,
        "$.markets"
    ));
    Ok(())
}

#[test]
fn distinguishes_explicit_false_from_missing_required_boolean() -> TestResult {
    let explicit = replace_once(&complete(), "\"started\": true", "\"started\": false")?;
    let explicit_preview = precheck(Some(&explicit));
    assert!(!explicit_preview.is_blocked());
    assert!(!explicit_preview
        .root_summary()
        .ok_or("missing explicit-false root")?
        .started());

    let missing = precheck(Some(&missing_root_field("started")?));
    assert!(missing.is_blocked());
    assert!(has_finding(
        missing.blockers(),
        LegacyReasonCode::FieldMissing,
        "$.started"
    ));
    assert!(missing.root_summary().is_none());
    Ok(())
}

#[test]
fn treats_absent_source_as_missing_key_and_retains_broken_source_evidence() {
    let absent = precheck(None);
    assert!(absent.is_blocked());
    assert!(absent.source_evidence().is_none());
    assert!(absent.source_version().is_none());
    assert!(has_finding(
        absent.blockers(),
        LegacyReasonCode::LegacyKeyAbsent,
        "$"
    ));

    let unsupported = precheck(Some("{\"version\":2,\"account\":{\"cash\":1}}"));
    assert_eq!(unsupported.source_version(), Some(2));
    assert!(has_finding(
        unsupported.blockers(),
        LegacyReasonCode::VersionUnsupported,
        "$.version"
    ));

    let truncated = "{\"version\":3,\"account\":{\"cash\":1";
    let malformed = precheck(Some(truncated));
    assert!(has_finding(
        malformed.blockers(),
        LegacyReasonCode::JsonSyntaxInvalid,
        "$"
    ));
    assert_eq!(
        malformed
            .source_evidence()
            .ok_or("missing malformed evidence")
            .map(|evidence| evidence.raw_java_string()),
        Ok(truncated)
    );
}

#[test]
fn classifies_duplicate_keys_separately_from_generic_syntax_failure() {
    let duplicate = precheck(Some("{\"version\":3,\"version\":3}"));
    let not_finite = precheck(Some("{\"version\":3,\"account\":{\"cash\":NaN}}"));
    assert!(has_finding(
        duplicate.blockers(),
        LegacyReasonCode::JsonDuplicateKey,
        "$"
    ));
    assert!(has_finding(
        not_finite.blockers(),
        LegacyReasonCode::JsonSyntaxInvalid,
        "$"
    ));
}

#[test]
fn validates_version_as_exact_integer_and_accepts_equivalent_decimal_forms() -> TestResult {
    let version_decimal = replace_once(&complete(), "\"version\": 3,", "\"version\": 3.000e0,")?;
    let preview = precheck(Some(&version_decimal));
    assert!(!preview.is_blocked(), "{:?}", preview.blockers());
    assert_eq!(preview.source_version(), Some(3));

    let version_string = replace_once(&complete(), "\"version\": 3,", "\"version\": \"3\",")?;
    let malformed = precheck(Some(&version_string));
    assert_eq!(malformed.source_version(), None);
    assert!(has_finding(
        malformed.blockers(),
        LegacyReasonCode::FieldTypeInvalid,
        "$.version"
    ));
    Ok(())
}

#[test]
fn blocks_negative_cash_negative_cost_and_position_code_conflicts() -> TestResult {
    let cash = precheck(Some(&replace_once(
        &complete(),
        "\"cash\": 1234.50",
        "\"cash\": -1234.50",
    )?));
    let cost = precheck(Some(&replace_once(
        &complete(),
        "\"cost\": 12.2500",
        "\"cost\": -12.2500",
    )?));
    let conflicting = precheck(Some(&replace_once(
        &complete(),
        concat!(
            "\"key\": \"company:aurora\",\n",
            "        \"code\": \"AUR\",\n",
            "        \"shares\": -4"
        ),
        concat!(
            "\"key\": \"company:aurora\",\n",
            "        \"code\": \"BAD\",\n",
            "        \"shares\": -4"
        ),
    )?));
    assert!(has_finding(
        cash.blockers(),
        LegacyReasonCode::FieldRangeInvalid,
        "$.account.cash"
    ));
    assert!(has_finding(
        cost.blockers(),
        LegacyReasonCode::FieldRangeInvalid,
        "$.account.positions[0].cost"
    ));
    assert!(has_finding(
        conflicting.blockers(),
        LegacyReasonCode::FieldConflict,
        "$.account.positions[0].code"
    ));
    Ok(())
}

#[test]
fn warns_for_future_fund_and_unknown_company_kinds() -> TestResult {
    for (kind, code) in [
        (
            "future",
            LegacyReasonCode::FutureContractRequiresConfirmation,
        ),
        ("fund", LegacyReasonCode::FundProductRequiresConfirmation),
        (
            "unknown-future-family",
            LegacyReasonCode::UnknownInstrumentKind,
        ),
    ] {
        let source = replace_once(
            &complete(),
            "\"listed\": 3,",
            &format!("\"kind\": \"{kind}\",\n      \"listed\": 3,"),
        )?;
        let preview = precheck(Some(&source));
        assert!(!preview.is_blocked(), "{kind}: {:?}", preview.blockers());
        assert!(has_finding(preview.warnings(), code, "$.listed[0].kind"));
    }
    Ok(())
}

#[test]
fn applies_non_public_defaults_without_hiding_missing_fields() -> TestResult {
    let preview = precheck(Some(&non_public_company()?));
    assert!(!preview.is_blocked(), "{:?}", preview.blockers());
    let company = preview.companies().first().ok_or("missing company")?;
    assert_eq!(company.float_fraction(), "0");
    assert_eq!(company.paid_total(), "0");
    assert_eq!(company.raised(), "0");
    assert_eq!(company.base_profit(), "-1");
    assert_eq!(company.report_ratio(), "1");
    assert_eq!(company.shell_months(), 0);
    assert_eq!(company.period_start(), -1);
    assert_eq!(company.offer_ban_until(), 0);
    assert!(company.withheld().is_empty());
    for path in [
        "$.listed[0].float",
        "$.listed[0].offerDay",
        "$.listed[0].paid",
        "$.listed[0].raised",
    ] {
        assert!(has_finding(
            preview.warnings(),
            LegacyReasonCode::FieldMissing,
            path
        ));
    }
    Ok(())
}

#[test]
fn rejects_mixed_public_shape_zero_float_and_missing_public_fields() -> TestResult {
    let mixed = precheck(Some(&mixed_public_company_without_float()?));
    assert!(mixed.is_blocked());
    assert!(has_finding(
        mixed.blockers(),
        LegacyReasonCode::FieldConflict,
        "$.listed[0].float"
    ));
    assert!(mixed.companies().is_empty());

    for field in [
        "float", "offerDay", "paid", "raised", "base", "report", "shell", "period", "offerBan",
        "withheld",
    ] {
        let preview = precheck(Some(&public_company_missing_field(field)?));
        let expected = if field == "float" {
            LegacyReasonCode::FieldConflict
        } else {
            LegacyReasonCode::FieldMissing
        };
        assert!(preview.is_blocked(), "{field}");
        assert!(
            has_finding(
                preview.blockers(),
                expected,
                &format!("$.listed[0].{field}")
            ),
            "{field}: {:?}",
            preview.blockers()
        );
    }

    let zero_float = replace_once(&complete(), "\"float\": 0.4", "\"float\": 0")?;
    let preview = precheck(Some(&zero_float));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldConflict,
        "$.listed[0].float"
    ));
    Ok(())
}

#[test]
fn maps_pending_offer_array_and_rejects_bad_shapes_and_negative_days() -> TestResult {
    let empty = precheck(Some(&complete()));
    assert!(empty
        .founder()
        .ok_or("missing empty founder")?
        .pending()
        .is_empty());

    let multiple = precheck(Some(&multiple_pending_offers()?));
    assert!(!multiple.is_blocked(), "{:?}", multiple.blockers());
    let pending = multiple.founder().ok_or("missing founder")?.pending();
    assert_eq!(pending.len(), 2);
    assert_eq!(pending[0].key(), "company:aurora");
    assert_eq!(pending[1].key(), "company:helios");
    assert!(has_finding(
        multiple.warnings(),
        LegacyReasonCode::FounderStateRequiresConfirmation,
        "$.founder"
    ));

    for source in [
        replace_once(&complete(), "\"pending\": []", "\"pending\": {}")?,
        replace_once(&complete(), "\"pending\": []", "\"pending\": 7")?,
    ] {
        let preview = precheck(Some(&source));
        assert!(preview.is_blocked());
        assert!(has_finding(
            preview.blockers(),
            LegacyReasonCode::FieldTypeInvalid,
            "$.founder.pending"
        ));
    }
    for day in [-1, i32::MIN] {
        let applied = precheck(Some(&pending_day("applied", day)?));
        let list = precheck(Some(&pending_day("list", day)?));
        assert!(has_finding(
            applied.blockers(),
            LegacyReasonCode::FieldRangeInvalid,
            "$.founder.pending[0].applied"
        ));
        assert!(has_finding(
            list.blockers(),
            LegacyReasonCode::FieldRangeInvalid,
            "$.founder.pending[0].list"
        ));
    }
    Ok(())
}

#[test]
fn reports_unknown_fields_across_all_recognized_objects() -> TestResult {
    let preview = precheck(Some(&unknown_fields()?));
    assert!(!preview.is_blocked(), "{:?}", preview.blockers());
    for path in [
        "$.futureRootField",
        "$.listed[0].futureCompanyField",
        "$.news[0].futureNewsField",
        "$.account.futureAccountField",
        "$.account.positions[0].futurePositionField",
        "$.account.orders[0].futureOrderField",
        "$.account.trades[0].futureTradeField",
        "$.founder.futureFounderField",
        "$.founder.pending[0].futurePendingField",
        "$.markets.futureMarketField",
    ] {
        assert!(
            has_finding(
                preview.warnings(),
                LegacyReasonCode::FieldUnrecognized,
                path
            ),
            "missing unknown-field warning: {path}"
        );
    }
    assert!(!has_finding(
        preview.warnings(),
        LegacyReasonCode::FieldUnrecognized,
        "$.listed[0].anchor"
    ));
    Ok(())
}

#[test]
fn preserves_original_indices_after_invalid_rows() -> TestResult {
    let mixed = replace_once(
        &complete(),
        "\"positions\": [\n      {",
        "\"positions\": [\n      null,\n      {",
    )?;
    let preview = precheck(Some(&mixed));
    assert!(preview.is_blocked());
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldTypeInvalid,
        "$.account.positions[0]"
    ));
    assert!(has_item(
        &preview,
        "$.account.positions[1]",
        LegacyReasonCode::LegacyPositionFromV3
    ));
    assert!(!has_item(
        &preview,
        "$.account.positions[0]",
        LegacyReasonCode::LegacyPositionFromV3
    ));

    let with_unknown = replace_once(
        &mixed,
        "\"positions\": [\n      null,\n      {\n        \"key\"",
        "\"positions\": [\n      null,\n      {\n        \"futurePositionField\": true,\n        \"key\"",
    )?;
    let preview = precheck(Some(&with_unknown));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldTypeInvalid,
        "$.account.positions[0]"
    ));
    assert!(has_finding(
        preview.warnings(),
        LegacyReasonCode::FieldUnrecognized,
        "$.account.positions[1].futurePositionField"
    ));
    Ok(())
}

#[test]
fn maps_delisted_company_and_retains_reason_evidence() -> TestResult {
    let source = replace_once(
        &complete(),
        "  \"listed\": [\n",
        "  \"listed\": [],\n  \"delisted\": [\n",
    )?;
    let source = replace_once(&source, "  \"delisted\": [],\n", "")?;
    let source = replace_once(
        &source,
        "      \"raised\": 8000000,\n",
        "      \"raised\": 8000000,\n      \"delisted\": 12,\n      \"reason\": \"gone\",\n",
    )?;
    let preview = precheck(Some(&source));
    assert!(!preview.is_blocked(), "{:?}", preview.blockers());
    let company = preview
        .companies()
        .first()
        .ok_or("missing delisted company")?;
    assert!(company.is_delisted());
    assert_eq!(company.delisted_day(), Some(12));
    assert_eq!(company.delist_reason(), "gone");
    assert!(has_difference(&preview, "$.delisted[0].reason", "gone"));
    Ok(())
}

#[test]
fn maps_empty_single_and_partially_invalid_withheld_entries() -> TestResult {
    let source = replace_once(
        &complete(),
        "\"withheld\": [[1, 100], [2, 25.5]]",
        "\"withheld\": []",
    )?;
    let empty = precheck(Some(&source));
    assert!(!empty.is_blocked(), "{:?}", empty.blockers());
    assert!(has_difference(&empty, "$.listed[0].withheld", "[]"));

    let source = replace_once(
        &complete(),
        "\"withheld\": [[1, 100], [2, 25.5]]",
        "\"withheld\": [[3, 0.1000000000000000000001]]",
    )?;
    let single = precheck(Some(&source));
    assert!(!single.is_blocked(), "{:?}", single.blockers());
    let entry = single
        .companies()
        .first()
        .ok_or("missing company")?
        .withheld()
        .first()
        .ok_or("missing withheld")?;
    assert_eq!(entry.source_index(), 0);
    assert_eq!(entry.day(), 3);
    assert_eq!(entry.amount(), "0.1000000000000000000001");
    assert!(has_difference(
        &single,
        "$.listed[0].withheld[0]",
        "day=3|amount=0.1000000000000000000001"
    ));

    let source = replace_once(
        &complete(),
        "\"withheld\": [[1, 100], [2, 25.5]]",
        "\"withheld\": [[1, 100], [2, -1], [3, 7.125]]",
    )?;
    let invalid = precheck(Some(&source));
    assert!(invalid.is_blocked());
    assert!(has_finding(
        invalid.blockers(),
        LegacyReasonCode::FieldRangeInvalid,
        "$.listed[0].withheld[1][1]"
    ));
    assert!(has_difference(
        &invalid,
        "$.listed[0].withheld[0]",
        "day=1|amount=100"
    ));
    assert!(has_difference(
        &invalid,
        "$.listed[0].withheld[2]",
        "day=3|amount=7.125"
    ));
    assert!(!has_difference_path(&invalid, "$.listed[0].withheld[1]"));
    Ok(())
}

#[test]
fn rejects_duplicate_company_identity_and_code_and_reads_delisted_contract() -> TestResult {
    let duplicate_key = replace_once(
        &complete(),
        "  ],\n  \"delisted\": [],",
        concat!(
            "    ,{\n",
            "      \"key\": \"company:aurora\",\n",
            "      \"code\": \"AUR2\",\n",
            "      \"listed\": 3,\n",
            "      \"shares\": 10,\n",
            "      \"price\": 1,\n",
            "      \"fair\": 1,\n",
            "      \"prev\": 1,\n",
            "      \"ipo\": 1\n",
            "    }\n",
            "  ],\n  \"delisted\": [],"
        ),
    )?;
    let preview = precheck(Some(&duplicate_key));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::DuplicateIdentity,
        "$.listed[1].key"
    ));

    let duplicate_code = replace_once(
        &complete(),
        "  ],\n  \"delisted\": [],",
        concat!(
            "    ,{\n",
            "      \"key\": \"company:other\",\n",
            "      \"code\": \"AUR\",\n",
            "      \"listed\": 3,\n",
            "      \"shares\": 10,\n",
            "      \"price\": 1,\n",
            "      \"fair\": 1,\n",
            "      \"prev\": 1,\n",
            "      \"ipo\": 1\n",
            "    }\n",
            "  ],\n  \"delisted\": [],"
        ),
    )?;
    let preview = precheck(Some(&duplicate_code));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::DuplicateIdentity,
        "$.listed[1].code"
    ));
    Ok(())
}

#[test]
fn blocks_zero_position_unresolved_order_and_duplicate_order_id() -> TestResult {
    let zero_position = replace_once(&complete(), "\"shares\": -4,", "\"shares\": 0,")?;
    let preview = precheck(Some(&zero_position));
    assert!(!preview.is_blocked(), "{:?}", preview.blockers());
    assert!(preview.positions().is_empty());
    assert!(has_finding(
        preview.warnings(),
        LegacyReasonCode::FieldRangeInvalid,
        "$.account.positions[0].shares"
    ));

    let unresolved = replace_once(
        &complete(),
        "        \"key\": \"company:aurora\",\n        \"code\": \"AUR\",\n        \"shares\": -4",
        "        \"key\": \"company:missing\",\n        \"code\": \"AUR\",\n        \"shares\": -4",
    )?;
    let preview = precheck(Some(&unresolved));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::PositionReferenceUnresolved,
        "$.account.positions[0].key"
    ));

    let zero_order = replace_once(&complete(), "\"shares\": 2", "\"shares\": 0")?;
    let preview = precheck(Some(&zero_order));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldRangeInvalid,
        "$.account.orders[0].shares"
    ));

    let duplicate_order = replace_once(
        &complete(),
        "        \"shares\": 2\n      }\n    ],",
        concat!(
            "        \"shares\": 2\n",
            "      },\n",
            "      {\n",
            "        \"id\": 7,\n",
            "        \"day\": 15,\n",
            "        \"key\": \"company:aurora\",\n",
            "        \"code\": \"AUR\",\n",
            "        \"type\": \"stop\",\n",
            "        \"side\": \"sell\",\n",
            "        \"trigger\": 11,\n",
            "        \"shares\": 1\n",
            "      }\n",
            "    ],"
        ),
    )?;
    let preview = precheck(Some(&duplicate_order));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::DuplicateIdentity,
        "$.account.orders[1].id"
    ));

    let unknown_order = replace_once(
        &complete(),
        "\"type\": \"limit\",\n        \"side\": \"buy\"",
        "\"type\": \"trailing\",\n        \"side\": \"borrow\"",
    )?;
    let preview = precheck(Some(&unknown_order));
    assert!(has_finding(
        preview.warnings(),
        LegacyReasonCode::FieldUnrecognized,
        "$.account.orders[0].type"
    ));
    assert!(has_finding(
        preview.warnings(),
        LegacyReasonCode::FieldUnrecognized,
        "$.account.orders[0].side"
    ));
    Ok(())
}

#[test]
fn validates_trade_and_history_rows_while_retaining_counts_and_evidence() -> TestResult {
    let invalid_trade = replace_once(
        &complete(),
        "\"trades\": [\n      {",
        "\"trades\": [\n      null,\n      {",
    )?;
    let preview = precheck(Some(&invalid_trade));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldTypeInvalid,
        "$.account.trades[0]"
    ));
    assert_eq!(preview.account().ok_or("missing account")?.trade_count(), 2);
    assert!(has_item(
        &preview,
        "$.account.trades",
        LegacyReasonCode::TradesNotMigratable
    ));

    let invalid_history = replace_once(
        &complete(),
        "\"history\": [[16, 1980.25], [17, 1999.75]]",
        "\"history\": [[16.5, 1980.25], [17, 1999.75]]",
    )?;
    let preview = precheck(Some(&invalid_history));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldTypeInvalid,
        "$.account.history[0]"
    ));
    assert_eq!(
        preview
            .account()
            .ok_or("missing account")?
            .history_point_count(),
        2
    );

    let scalar_history = replace_once(
        &complete(),
        "\"history\": [[16, 1980.25], [17, 1999.75]]",
        "\"history\": [7, [17, 1999.75]]",
    )?;
    let preview = precheck(Some(&scalar_history));
    assert!(preview.blockers().iter().any(|finding| {
        finding.path() == "$.account.history[0]"
            && finding.message() == "Each legacy account-curve row must be a JSON array."
    }));
    Ok(())
}

#[test]
fn validates_missing_account_arrays_and_watch_entries() -> TestResult {
    let missing_trades = replace_once(
        &complete(),
        concat!(
            "    \"trades\": [\n",
            "      {\n",
            "        \"day\": 16,\n",
            "        \"code\": \"AUR\",\n",
            "        \"side\": \"short\",\n",
            "        \"shares\": 4,\n",
            "        \"price\": 12.25,\n",
            "        \"fee\": 0.1,\n",
            "        \"cash\": 48.9,\n",
            "        \"note\": \"历史成交\",\n",
            "        \"pnl\": null\n",
            "      }\n",
            "    ],\n"
        ),
        "",
    )?;
    let preview = precheck(Some(&missing_trades));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldMissing,
        "$.account.trades"
    ));

    let bad_watch = replace_once(
        &complete(),
        "\"watch\": [\"company:aurora\", \"指数\"]",
        "\"watch\": [7, \" \", \"company:aurora\"]",
    )?;
    let preview = precheck(Some(&bad_watch));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldTypeInvalid,
        "$.account.watch[0]"
    ));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldRangeInvalid,
        "$.account.watch[1]"
    ));
    assert_eq!(
        preview.account().ok_or("missing account")?.watch(),
        &["company:aurora".to_owned()]
    );
    Ok(())
}

#[test]
fn validates_founder_day_maps_and_duplicate_pending_keys() -> TestResult {
    let bad_since = replace_once(
        &complete(),
        "\"since\": {\"company:aurora\": 3}",
        "\"since\": {\"\": 3, \"bad\": 1.5, \"negative\": -1, \"ok\": 4}",
    )?;
    let preview = precheck(Some(&bad_since));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldRangeInvalid,
        "$.founder.since[\"\"]"
    ));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldTypeInvalid,
        "$.founder.since.bad"
    ));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldRangeInvalid,
        "$.founder.since.negative"
    ));
    assert_eq!(
        preview
            .founder()
            .ok_or("missing founder")?
            .since()
            .get("ok"),
        Some(&4)
    );

    let bad_ban = replace_once(&complete(), "\"ban\": {\"energy\": 9}", "\"ban\": []")?;
    let preview = precheck(Some(&bad_ban));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldTypeInvalid,
        "$.founder.ban"
    ));

    let duplicate_pending = replace_once(
        &multiple_pending_offers()?,
        "\"key\":\"company:helios\"",
        "\"key\":\"company:aurora\"",
    )?;
    let preview = precheck(Some(&duplicate_pending));
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::DuplicateIdentity,
        "$.founder.pending[1].key"
    ));
    Ok(())
}

#[test]
fn validates_market_instrument_rows_and_warnings() -> TestResult {
    let source = replace_once(
        &complete(),
        "\"markets\": {}",
        "\"markets\": {\"futureMarketField\": true, \"instruments\": [{}, null]}",
    )?;
    let preview = precheck(Some(&source));
    assert!(preview.is_blocked());
    assert!(has_finding(
        preview.blockers(),
        LegacyReasonCode::FieldTypeInvalid,
        "$.markets.instruments[1]"
    ));
    assert!(has_finding(
        preview.warnings(),
        LegacyReasonCode::FieldUnrecognized,
        "$.markets.futureMarketField"
    ));
    assert!(has_finding(
        preview.warnings(),
        LegacyReasonCode::MarketStateRequiresConfirmation,
        "$.markets"
    ));
    assert!(has_item(
        &preview,
        "$.markets",
        LegacyReasonCode::MarketStateRequiresConfirmation
    ));
    Ok(())
}

#[test]
fn normalizes_exact_exponents_and_strips_fractional_zeros() -> TestResult {
    let source = replace_once(&complete(), "\"cost\": 12.2500", "\"cost\": 1225e-2")?;
    let source = replace_once(&source, "\"cash\": 1234.50", "\"cash\": 12345e-1")?;
    let source = replace_once(&source, "\"startFrac\": 0.25", "\"startFrac\": 2.5e-1")?;
    let preview = precheck(Some(&source));
    assert!(!preview.is_blocked(), "{:?}", preview.blockers());
    assert_eq!(preview.account().ok_or("missing account")?.cash(), "1234.5");
    assert_eq!(
        preview
            .positions()
            .first()
            .ok_or("missing position")?
            .cost(),
        "12.25"
    );
    assert_eq!(
        preview
            .root_summary()
            .ok_or("missing root")?
            .start_day_fraction(),
        "0.25"
    );
    Ok(())
}

#[test]
fn sorts_companies_and_findings_by_utf16_code_unit_order() -> TestResult {
    let source = replace_once(
        &complete(),
        "  ],\n  \"delisted\": [],",
        concat!(
            "    ,{\n",
            "      \"key\": \"company:\u{10000}\",\n",
            "      \"code\": \"SUP\",\n",
            "      \"listed\": 3,\n",
            "      \"shares\": 10,\n",
            "      \"price\": 1,\n",
            "      \"fair\": 1,\n",
            "      \"prev\": 1,\n",
            "      \"ipo\": 1\n",
            "    },{\n",
            "      \"key\": \"company:\u{e000}\",\n",
            "      \"code\": \"BMP\",\n",
            "      \"listed\": 3,\n",
            "      \"shares\": 10,\n",
            "      \"price\": 1,\n",
            "      \"fair\": 1,\n",
            "      \"prev\": 1,\n",
            "      \"ipo\": 1\n",
            "    }\n",
            "  ],\n  \"delisted\": [],"
        ),
    )?;
    let preview = precheck(Some(&source));
    let supplementary = preview
        .companies()
        .iter()
        .position(|company| company.key() == "company:\u{10000}")
        .ok_or("missing supplementary company")?;
    let bmp = preview
        .companies()
        .iter()
        .position(|company| company.key() == "company:\u{e000}")
        .ok_or("missing BMP company")?;
    assert!(supplementary < bmp);

    let source = replace_once(
        &complete(),
        "\"version\": 3,",
        "\"version\": 3,\n  \"future\u{10000}\": true,\n  \"future\u{e000}\": true,",
    )?;
    let preview = precheck(Some(&source));
    let finding_order = |path: &str| {
        preview
            .warnings()
            .iter()
            .position(|finding| finding.path() == path)
            .ok_or_else(|| format!("missing finding {path}"))
    };
    let supplementary = finding_order("$[\"future\u{10000}\"]")?;
    let bmp = finding_order("$[\"future\u{e000}\"]")?;
    assert!(supplementary < bmp);
    Ok(())
}

#[test]
fn repeated_precheck_is_deterministic_and_preview_is_immutable() {
    let source = complete();
    let first = precheck(Some(&source));
    let second = precheck(Some(&source));
    assert_eq!(first, second);
    assert_eq!(
        first
            .source_evidence()
            .map(|evidence| evidence.sha256_utf8()),
        second
            .source_evidence()
            .map(|evidence| evidence.sha256_utf8())
    );
}
