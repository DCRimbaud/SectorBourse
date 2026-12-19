//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/tests/sector_bourse_journal_parity.rs
//! Crate：sxb-application
//!
//! 职责：
//!   校验组合期初余额与钱包账本的规范 JSON、嵌套哈希和篡改拒绝。
//!
//! 边界与不变量：
//!   只使用离线值，不写 StateStore、不访问存档、钱包或游戏 API。
//!
//! 已知风险：
//!   空钱包、非空钱包和嵌套 owner 替换都必须保持闭合。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use sxb_application::{
    decode_sector_bourse_journal, encode_sector_bourse_journal, CompanyCatalogBindingV1,
    SectorBourseJournalSnapshotV1,
};

const FIXTURE: &str = include_str!("../../../fixtures/journal/sector-bourse-journal-v1.properties");
const POPULATED: &str = include_str!("../../../fixtures/journal/sector-bourse-journal-v1.json");
const EMPTY_WALLET: &str =
    include_str!("../../../fixtures/journal/sector-bourse-journal-empty-wallet-v1.json");
const BINDINGS_V2: &str =
    include_str!("../../../fixtures/journal/sector-bourse-journal-v2-bindings.json");

#[test]
fn combined_journal_matches_java_hashes_and_canonical_json(
) -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = decode_sector_bourse_journal(POPULATED.trim_end_matches(['\r', '\n']))?;
    assert_eq!(value("CombinedSnapshotHash")?, snapshot.snapshot_hash());
    assert_eq!(
        value("OpeningSnapshotHash")?,
        snapshot.opening_balance().snapshot_hash()
    );
    assert_eq!(
        value("WalletSnapshotHash")?,
        snapshot.wallet_journal().snapshot_hash()
    );
    assert_eq!(
        value("WalletIntentCount")?.parse::<usize>()?,
        snapshot.wallet_journal().intents().len()
    );
    assert_eq!(
        encode_sector_bourse_journal(&snapshot)?,
        POPULATED.trim_end_matches(['\r', '\n'])
    );
    Ok(())
}

#[test]
fn empty_wallet_journal_omits_wallet_field_and_matches_java(
) -> Result<(), Box<dyn std::error::Error>> {
    let snapshot = decode_sector_bourse_journal(EMPTY_WALLET.trim_end_matches(['\r', '\n']))?;
    assert_eq!(
        value("EmptyCombinedSnapshotHash")?,
        snapshot.snapshot_hash()
    );
    assert!(snapshot.wallet_journal().intents().is_empty());
    assert_eq!(
        encode_sector_bourse_journal(&snapshot)?,
        EMPTY_WALLET.trim_end_matches(['\r', '\n'])
    );
    assert!(!EMPTY_WALLET.contains("\"wallet_journal\""));
    Ok(())
}

#[test]
fn combined_journal_rejects_nested_and_outer_tampering() -> Result<(), Box<dyn std::error::Error>> {
    let nested = POPULATED.replace(
        "\"expected_deposit_minor_units\":200000",
        "\"expected_deposit_minor_units\":200001",
    );
    let nested_failure = match decode_sector_bourse_journal(&nested) {
        Ok(_) => return Err("nested wallet tamper unexpectedly decoded".into()),
        Err(failure) => failure,
    };
    assert_eq!(
        nested_failure.code(),
        sxb_application::ApplicationErrorCode::StateStore
    );

    let outer = POPULATED.replace(
        value("CombinedSnapshotHash")?,
        "0000000000000000000000000000000000000000000000000000000000000000",
    );
    let outer_failure = match decode_sector_bourse_journal(&outer) {
        Ok(_) => return Err("outer hash tamper unexpectedly decoded".into()),
        Err(failure) => failure,
    };
    assert_eq!(
        outer_failure.code(),
        sxb_application::ApplicationErrorCode::StateStore
    );
    Ok(())
}

#[test]
fn journal_v2_round_trips_portable_company_bindings() -> Result<(), Box<dyn std::error::Error>> {
    let legacy = decode_sector_bourse_journal(EMPTY_WALLET.trim_end_matches(['\r', '\n']))?;
    let binding = CompanyCatalogBindingV1::new(
        "hegemony|heavy_industry",
        "company.v1.aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
    )?;
    let snapshot = SectorBourseJournalSnapshotV1::with_bindings(
        legacy.opening_balance().clone(),
        legacy.wallet_journal().clone(),
        vec![binding],
    )?;
    let encoded = encode_sector_bourse_journal(&snapshot)?;
    assert!(encoded.starts_with("{\"schema\":\"sector_bourse.journal.v2\""));
    assert_eq!(snapshot.company_catalog_bindings().len(), 1);
    let decoded = decode_sector_bourse_journal(&encoded)?;
    assert_eq!(decoded, snapshot);
    assert_eq!(encode_sector_bourse_journal(&decoded)?, encoded);
    Ok(())
}

#[test]
fn journal_v2_binding_fixture_matches_java_canonical_json() -> Result<(), Box<dyn std::error::Error>>
{
    let snapshot = decode_sector_bourse_journal(BINDINGS_V2.trim_end_matches(['\r', '\n']))?;
    assert_eq!(
        "company.v1.aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        snapshot.company_catalog_bindings()[0].portable_company_id()
    );
    assert_eq!(
        encode_sector_bourse_journal(&snapshot)?,
        BINDINGS_V2.trim_end_matches(['\r', '\n'])
    );
    Ok(())
}

fn value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
    FIXTURE
        .lines()
        .find_map(|line| line.strip_prefix(&format!("{key}=")))
        .ok_or_else(|| format!("missing fixture key {key}").into())
}
