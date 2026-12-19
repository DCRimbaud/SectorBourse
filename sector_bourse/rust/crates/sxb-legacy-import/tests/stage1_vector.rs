//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-legacy-import/tests/stage1_vector.rs
//! Crate：sxb-legacy-import
//!
//! 职责：
//!   校验 Stage1 集成测试使用的 v3 输入和预检结果属性向量与 Rust 预检器完全一致。
//!
//! 边界与不变量：
//!   只读取离线冻结文本，不访问持久化、钱包、账本、游戏或终端。
//!
//! 已知风险：
//!   属性向量变化会同时影响 Stage1 集成测试，任何字段更新必须由本测试和 Rust 输出共同证明。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

use sxb_legacy_import::precheck;

const STATE: &str = include_str!("../../../fixtures/legacy/legacy-v3-stage1-state-v1.json");
const PREVIEW: &str =
    include_str!("../../../fixtures/legacy/legacy-v3-stage1-preview-v1.properties");

type TestResult = Result<(), Box<dyn std::error::Error>>;

fn value(key: &str) -> Result<&'static str, String> {
    PREVIEW
        .lines()
        .find_map(|line| line.strip_prefix(&format!("{key}=")))
        .ok_or_else(|| format!("missing property {key}"))
}

fn number<T>(key: &str) -> Result<T, String>
where
    T: std::str::FromStr,
    T::Err: std::fmt::Display,
{
    value(key)?
        .parse::<T>()
        .map_err(|error| format!("invalid {key}: {error}"))
}

#[test]
fn stage1_properties_are_exact_rust_preview_output() -> TestResult {
    assert_eq!(value("schemaVersion")?, "1");
    assert_eq!(value("fixture")?, "legacy-v3-stage1-state-v1");

    let preview = precheck(Some(STATE));
    assert_eq!(value("status")?, preview.status().as_str());
    assert_eq!(
        value("sourceVersion")?,
        preview
            .source_version()
            .map_or_else(|| "none".to_owned(), |value| value.to_string())
    );
    let evidence = preview.source_evidence().ok_or("missing source evidence")?;
    assert_eq!(value("sourceKey")?, evidence.source_key());
    assert_eq!(value("sourceHash")?, evidence.sha256_utf8());
    assert_eq!(number::<u64>("sourceJavaChars")?, evidence.java_chars());
    assert_eq!(number::<u64>("sourceUtf8Bytes")?, evidence.utf8_bytes());
    assert_eq!(number::<usize>("blockerCount")?, preview.blockers().len());
    assert_eq!(
        number::<usize>("warningCount")?,
        preview.warnings().len(),
        "{:?}",
        preview.warnings()
    );
    assert_eq!(
        number::<usize>("itemCount")?,
        preview.migratable_items().len()
    );
    assert_eq!(
        number::<usize>("differenceCount")?,
        preview.differences().len()
    );

    let root = preview.root_summary().ok_or("missing root summary")?;
    assert_eq!(number::<i64>("seed")?, root.seed());
    assert_eq!(number::<i32>("day")?, root.day());
    assert_eq!(number::<i64>("moment")?, root.moment());
    assert_eq!(number::<usize>("listedCount")?, root.listed_count());
    assert_eq!(number::<usize>("delistedCount")?, root.delisted_count());
    assert_eq!(number::<usize>("newsCount")?, root.news_count());
    assert_eq!(number::<usize>("companyCount")?, preview.companies().len());

    let account = preview.account().ok_or("missing account")?;
    assert_eq!(number::<usize>("positionCount")?, account.position_count());
    assert_eq!(number::<usize>("orderCount")?, account.order_count());
    assert_eq!(number::<usize>("tradeCount")?, account.trade_count());
    assert_eq!(
        number::<usize>("historyPointCount")?,
        account.history_point_count()
    );
    assert_eq!(
        number::<usize>("founderPendingCount")?,
        preview.founder().ok_or("missing founder")?.pending().len()
    );
    assert_eq!(value("accountCash")?, account.cash());
    assert_eq!(value("accountDebt")?, account.debt());
    assert_eq!(value("accountFees")?, account.fees());
    Ok(())
}
