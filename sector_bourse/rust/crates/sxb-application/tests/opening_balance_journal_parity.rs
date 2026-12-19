//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/opening_balance_journal_parity.rs
//! Crate：sxb-application
//!
//! 职责：
//!   校验期初余额账本的声明、意图、快照、规范 JSON 和哈希兼容向量。
//!
//! 边界与不变量：
//!   只使用离线不可变值，不访问钱包、账本提交、存档、游戏或 UI。
//!
//! 已知风险：
//!   生命周期或字段顺序变化必须同步更新冻结 fixture 和篡改拒绝用例。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use sxb_application::{
    decode_opening_journal, encode_opening_journal, OpeningBalanceClaimRequestV1,
    OpeningBalanceClaimV1, OpeningBalanceIntentJournalSnapshotV1, OpeningBalanceIntentV1,
};
use sxb_types::Money;

const FIXTURE: &str =
    include_str!("../../../fixtures/journal/opening-balance-journal-v1.properties");
const CANONICAL: &str = include_str!("../../../fixtures/journal/opening-balance-journal-v1.json");

fn request(
    account_id: &str,
    amount: i64,
) -> Result<OpeningBalanceClaimRequestV1, Box<dyn std::error::Error>> {
    Ok(OpeningBalanceClaimRequestV1::new(
        "lineage-a".to_owned(),
        "basis-a".to_owned(),
        account_id.to_owned(),
        Money::from_whole_credits(amount)?,
        "fleet-wallet".to_owned(),
        "v1".to_owned(),
        "a".repeat(64),
        "opening-policy-v1".to_owned(),
        10,
    )?)
}

fn snapshot() -> Result<OpeningBalanceIntentJournalSnapshotV1, Box<dyn std::error::Error>> {
    let positive = request("account-a", 100)?;
    let applied = OpeningBalanceIntentV1::prepared(positive.clone())?
        .applied(OpeningBalanceClaimV1::posted(positive)?)?;
    let zero = request("account-b", 0)?;
    let abandoned = OpeningBalanceIntentV1::prepared(zero)?.abandoned()?;
    Ok(OpeningBalanceIntentJournalSnapshotV1::new(
        "basis-a".to_owned(),
        vec![abandoned, applied],
    )?)
}

#[test]
fn opening_journal_matches_java_hashes_and_canonical_json() -> Result<(), Box<dyn std::error::Error>>
{
    let snapshot = snapshot()?;
    let applied = snapshot
        .intents()
        .iter()
        .find(|intent| intent.request().account_id() == "account-a")
        .ok_or("missing applied intent")?;
    let abandoned = snapshot
        .intents()
        .iter()
        .find(|intent| intent.request().account_id() == "account-b")
        .ok_or("missing abandoned intent")?;
    assert_eq!(value("SnapshotHash")?, snapshot.snapshot_hash());
    assert_eq!(value("AppliedClaimKey")?, applied.request().claim_key());
    assert_eq!(
        value("AppliedPayloadHash")?,
        applied.request().payload_hash()
    );
    assert_eq!(
        value("AppliedFrozenEvidenceHash")?,
        applied.frozen_evidence_hash()
    );
    assert_eq!(value("AppliedIntentHash")?, applied.intent_hash());
    assert_eq!(
        value("AppliedClaimHash")?,
        applied.claim().ok_or("missing claim")?.claim_hash()
    );
    assert_eq!(value("ZeroIntentHash")?, abandoned.intent_hash());
    assert_eq!(
        encode_opening_journal(&snapshot)?,
        CANONICAL.trim_end_matches(['\r', '\n'])
    );
    assert_eq!(
        decode_opening_journal(CANONICAL.trim_end_matches(['\r', '\n']))?,
        snapshot
    );
    Ok(())
}

#[test]
fn opening_journal_rejects_tampered_amount() -> Result<(), Box<dyn std::error::Error>> {
    let changed = CANONICAL.replace(
        "\"amount_minor_units\":1000000",
        "\"amount_minor_units\":999999",
    );
    let failure = match decode_opening_journal(&changed) {
        Ok(_) => return Err("tampered opening amount unexpectedly decoded".into()),
        Err(failure) => failure,
    };
    assert_eq!(
        failure.code(),
        sxb_application::ApplicationErrorCode::StateStore
    );
    Ok(())
}

fn value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
    FIXTURE
        .lines()
        .find_map(|line| line.strip_prefix(&format!("{key}=")))
        .ok_or_else(|| format!("missing fixture key {key}").into())
}
