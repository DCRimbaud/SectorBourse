//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/wallet_journal_parity.rs
//! Crate：sxb-application
//!
//! 职责：
//!   校验钱包 saga 账本的规范快照、状态排序、外层哈希和金额篡改拒绝。
//!
//! 边界与不变量：
//!   只使用离线值，不调用钱包、不提交账本，也不访问游戏、UI 或存档。
//!
//! 已知风险：
//!   状态集合和字段顺序必须继续与冻结兼容 fixture 一致。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use sxb_application::{decode_wallet_journal, encode_wallet_journal};

const FIXTURE: &str = include_str!("../../../fixtures/journal/wallet-journal-v1.properties");
const CANONICAL: &str = include_str!("../../../fixtures/journal/wallet-journal-v1.json");

#[test]
fn wallet_journal_matches_java_snapshot_and_canonical_json(
) -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = decode_wallet_journal(CANONICAL.trim_end_matches(['\r', '\n']))?;
    assert_eq!(value("SnapshotDomainHash")?, snapshot.snapshot_hash());
    assert_eq!(
        value("IntentCount")?.parse::<usize>()?,
        snapshot.intents().len()
    );
    assert_eq!(
        value("FirstIntentId")?,
        snapshot.intents()[0].wallet_intent_id()
    );
    assert_eq!(
        encode_wallet_journal(&snapshot)?,
        CANONICAL.trim_end_matches(['\r', '\n'])
    );
    Ok(())
}

#[test]
fn wallet_journal_rejects_tampered_transfer() -> Result<(), Box<dyn std::error::Error>> {
    let changed = CANONICAL.replace(
        "\"expected_deposit_minor_units\":200000",
        "\"expected_deposit_minor_units\":200001",
    );
    let failure = match decode_wallet_journal(&changed) {
        Ok(_) => return Err("tampered wallet transfer unexpectedly decoded".into()),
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
