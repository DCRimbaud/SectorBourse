//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-risk/tests/margin_capacity_book.rs
//! Crate：sxb-risk
//!
//! 职责：
//!   验证多账户保证金容量 registry 的账户隔离、命令作用域、策略/generation 绑定、恢复唯一性和
//!   失败不发布语义。
//!
//! 边界与不变量：
//!   测试只使用离线风险快照和不可变 journal 值，不执行订单、账本、游戏或物理持久化。
//!
//! 最近修改：2026-12-07 21:48:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use sxb_risk::{
    MarginCapacityBookV1, MarginCapacityEntryStatusV1, MarginCapacityJournalErrorCode,
    MarginCapacityJournalV1, MarginCapacityReserveStatusV1, ReserveRequestV1, SettleCommandV1,
    StockRiskCalculator, StockRiskInputV1, StockRiskPolicyV1, StockRiskResultV1,
    StockRiskSnapshotV1,
};
use sxb_types::{GenerationId, Money, RatePpm};

fn generation() -> Result<GenerationId, Box<dyn std::error::Error>> {
    Ok(GenerationId::parse("0000000042")?)
}

fn policy() -> Result<StockRiskPolicyV1, Box<dyn std::error::Error>> {
    Ok(StockRiskPolicyV1::current_retail_default()?)
}

fn alternate_policy() -> Result<StockRiskPolicyV1, Box<dyn std::error::Error>> {
    let current = policy()?;
    Ok(StockRiskPolicyV1::new(
        current.policy_id().to_owned(),
        RatePpm::from_unit_interval(current.initial_margin_rate().ppm())?,
        RatePpm::from_unit_interval(current.maintenance_margin_rate().ppm())?,
        RatePpm::from_unit_interval(
            current
                .warning_margin_rate()
                .ppm()
                .checked_add(10_000)
                .ok_or("warning rate overflow")?,
        )?,
        RatePpm::from_unit_interval(current.liquidation_margin_rate().ppm())?,
        RatePpm::from_unit_interval(current.liquidation_target_margin_rate().ppm())?,
        current.maximum_mark_age_ticks(),
    )?)
}

fn book() -> Result<MarginCapacityBookV1, Box<dyn std::error::Error>> {
    Ok(MarginCapacityBookV1::new(generation()?, policy()?)?)
}

fn risk_snapshot(
    account_id: &str,
    reserved: i64,
) -> Result<StockRiskSnapshotV1, Box<dyn std::error::Error>> {
    let input = StockRiskInputV1::new(
        account_id.to_owned(),
        policy()?,
        7,
        Money::from_minor_units(1_000_000),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::from_minor_units(reserved),
        Vec::new(),
    )?;
    match StockRiskCalculator.evaluate(&input) {
        StockRiskResultV1::Available(snapshot) => Ok(*snapshot),
        StockRiskResultV1::Unavailable(reason) => {
            Err(format!("unexpected unavailable risk: {}", reason.as_str()).into())
        }
    }
}

fn request(
    reservation_id: &str,
    order_id: &str,
    amount: i64,
    command_id: &str,
) -> Result<ReserveRequestV1, Box<dyn std::error::Error>> {
    Ok(ReserveRequestV1::new(
        reservation_id.to_owned(),
        order_id.to_owned(),
        "eq.margin".to_owned(),
        Money::from_minor_units(amount),
        4,
        7,
        command_id.to_owned(),
    )?)
}

fn settle(
    reservation_id: &str,
    consumed: i64,
    command_id: &str,
) -> Result<SettleCommandV1, Box<dyn std::error::Error>> {
    Ok(SettleCommandV1::new(
        reservation_id.to_owned(),
        Money::from_minor_units(consumed),
        8,
        command_id.to_owned(),
    )?)
}

#[test]
fn accounts_reserve_independently_and_command_ids_are_account_scoped(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book()?;
    let account_a = request("res-a", "order-a", 1_000, "same-command")?;
    let account_b = request("res-b", "order-b", 2_000, "same-command")?;

    let first = book.reserve("acct-a", &account_a, &risk_snapshot("acct-a", 0)?)?;
    let second = book.reserve("acct-b", &account_b, &risk_snapshot("acct-b", 0)?)?;

    assert_eq!(first.status(), MarginCapacityReserveStatusV1::Reserved);
    assert_eq!(second.status(), MarginCapacityReserveStatusV1::Reserved);
    assert_eq!(book.total_held("acct-a"), Money::from_minor_units(1_000));
    assert_eq!(book.total_held("acct-b"), Money::from_minor_units(2_000));
    assert_eq!(book.journals().len(), 2);
    assert_eq!(book.held_entries("acct-a").len(), 1);
    assert_eq!(
        book.held_entries("acct-a")[0].status(),
        MarginCapacityEntryStatusV1::Held
    );
    Ok(())
}

#[test]
fn settle_only_changes_the_requested_account() -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book()?;
    book.reserve(
        "acct-a",
        &request("res-a", "order-a", 1_000, "reserve-a")?,
        &risk_snapshot("acct-a", 0)?,
    )?;
    book.reserve(
        "acct-b",
        &request("res-b", "order-b", 2_000, "reserve-b")?,
        &risk_snapshot("acct-b", 0)?,
    )?;

    book.settle("acct-a", &settle("res-a", 250, "settle-a")?)?;

    assert_eq!(book.total_held("acct-a"), Money::zero());
    assert_eq!(book.total_held("acct-b"), Money::from_minor_units(2_000));
    assert_eq!(
        book.journal("acct-a")
            .and_then(|journal| journal.entry("res-a"))
            .map(|entry| entry.status()),
        Some(MarginCapacityEntryStatusV1::Consumed)
    );
    Ok(())
}

#[test]
fn restore_preserves_account_order_and_rejects_duplicate_accounts(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut source = book()?;
    source.reserve(
        "acct-b",
        &request("res-b", "order-b", 2_000, "reserve-b")?,
        &risk_snapshot("acct-b", 0)?,
    )?;
    source.reserve(
        "acct-a",
        &request("res-a", "order-a", 1_000, "reserve-a")?,
        &risk_snapshot("acct-a", 0)?,
    )?;
    let restored =
        MarginCapacityBookV1::from_snapshots(generation()?, policy()?, source.snapshots())?;
    assert_eq!(
        restored.journals().keys().cloned().collect::<Vec<_>>(),
        vec!["acct-a".to_owned(), "acct-b".to_owned()]
    );
    assert_eq!(restored.snapshots(), source.snapshots());

    let duplicate = vec![source.snapshots()[0].clone(), source.snapshots()[0].clone()];
    let error = MarginCapacityBookV1::from_snapshots(generation()?, policy()?, duplicate)
        .err()
        .ok_or("duplicate account was accepted")?;
    assert_eq!(
        error.code(),
        MarginCapacityJournalErrorCode::DuplicateAccount
    );
    Ok(())
}

#[test]
fn restore_rejects_policy_hash_and_generation_drift_without_mutation(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut source = MarginCapacityBookV1::new(generation()?, alternate_policy()?)?;
    source.reserve(
        "acct-a",
        &request("res-a", "order-a", 1_000, "reserve-a")?,
        &risk_snapshot_with_policy("acct-a", 0, alternate_policy()?)?,
    )?;
    let snapshots = source.snapshots();

    let policy_error =
        MarginCapacityBookV1::from_snapshots(generation()?, policy()?, snapshots.clone())
            .err()
            .ok_or("policy hash drift was accepted")?;
    assert_eq!(
        policy_error.code(),
        MarginCapacityJournalErrorCode::PolicyMismatch
    );

    let generation_error = MarginCapacityBookV1::from_snapshots(
        GenerationId::parse("0000000043")?,
        alternate_policy()?,
        snapshots,
    )
    .err()
    .ok_or("generation drift was accepted")?;
    assert_eq!(
        generation_error.code(),
        MarginCapacityJournalErrorCode::GenerationMismatch
    );
    Ok(())
}

#[test]
fn reserve_rejects_account_mismatch_and_does_not_create_journal(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book()?;
    let error = book
        .reserve(
            "acct-a",
            &request("res-a", "order-a", 1_000, "reserve-a")?,
            &risk_snapshot("acct-b", 0)?,
        )
        .err()
        .ok_or("account mismatch was accepted")?;
    assert_eq!(
        error.code(),
        MarginCapacityJournalErrorCode::AccountMismatch
    );
    assert!(book.journals().is_empty());
    Ok(())
}

#[test]
fn missing_settle_and_failed_reserve_do_not_publish_or_create_accounts(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut book = book()?;
    let missing = book
        .settle("missing", &settle("res-missing", 0, "settle-missing")?)
        .err()
        .ok_or("missing account settle was accepted")?;
    assert_eq!(
        missing.code(),
        MarginCapacityJournalErrorCode::EntryNotFound
    );
    assert!(book.journals().is_empty());

    let reserve = request("res-a", "order-a", 1_000, "reserve-a")?;
    book.reserve("acct-a", &reserve, &risk_snapshot("acct-a", 0)?)?;
    let before = book.snapshots();
    let conflict = book
        .reserve(
            "acct-a",
            &request("res-other", "order-other", 1_000, "reserve-a")?,
            &risk_snapshot("acct-a", 1_000)?,
        )
        .err()
        .ok_or("command conflict was accepted")?;
    assert_eq!(
        conflict.code(),
        MarginCapacityJournalErrorCode::CommandConflict
    );
    assert_eq!(book.snapshots(), before);
    Ok(())
}

#[test]
fn restore_rejects_account_limit_before_publishing() -> Result<(), Box<dyn std::error::Error>> {
    let policy = policy()?;
    let generation = generation()?;
    let snapshots = (0..=sxb_risk::MAX_MARGIN_CAPACITY_ACCOUNTS_V1)
        .map(|index| {
            MarginCapacityJournalV1::new_for_policy(format!("acct-{index}"), generation, &policy)
                .map(|journal| journal.snapshot())
        })
        .collect::<Result<Vec<_>, _>>()?;
    let error = MarginCapacityBookV1::from_snapshots(generation, policy, snapshots)
        .err()
        .ok_or("account limit was accepted")?;
    assert_eq!(
        error.code(),
        MarginCapacityJournalErrorCode::AccountLimitExceeded
    );
    Ok(())
}

fn risk_snapshot_with_policy(
    account_id: &str,
    reserved: i64,
    policy: StockRiskPolicyV1,
) -> Result<StockRiskSnapshotV1, Box<dyn std::error::Error>> {
    let input = StockRiskInputV1::new(
        account_id.to_owned(),
        policy,
        7,
        Money::from_minor_units(1_000_000),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::from_minor_units(reserved),
        Vec::new(),
    )?;
    match StockRiskCalculator.evaluate(&input) {
        StockRiskResultV1::Available(snapshot) => Ok(*snapshot),
        StockRiskResultV1::Unavailable(reason) => {
            Err(format!("unexpected unavailable risk: {}", reason.as_str()).into())
        }
    }
}
