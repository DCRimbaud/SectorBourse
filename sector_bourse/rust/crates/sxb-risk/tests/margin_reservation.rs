//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-risk/tests/margin_reservation.rs
//! Crate：sxb-risk
//!
//! 职责：
//!   验证影子保证金容量 journal 的风险快照同源、命令幂等与冲突、部分消费结算、跨条目时钟回退、
//!   快照重建、规范哈希和有符号 64 位整数边界。
//!
//! 边界与不变量：
//!   测试只使用离线风险快照，不执行订单、不修改现金或账本，也不访问游戏、UI、持久化或 JNI。
//!
//! 已知风险：
//!   尚未接入生产订单和物理存档；测试证明组件行为，不证明 Java/ABI 映射或真实 Save 恢复。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
//! 账户级影子保证金容量 journal 的离线行为测试。
//!
//! 测试保护风险快照同源、命令幂等、身份冲突、容量释放/消费、稳定排序、规范哈希重建和
//! 有符号 64 位整数边界；不访问订单执行、现金账本、游戏、UI、持久化或 JNI。

use sxb_risk::{
    MarginCapacityEntryStatusV1, MarginCapacityJournalErrorCode, MarginCapacityJournalV1,
    MarginCapacityReserveStatusV1, MarginCapacitySettleStatusV1, ReserveRequestV1, SettleCommandV1,
    StockRiskCalculator, StockRiskInputV1, StockRiskPolicyV1, StockRiskResultV1,
    StockRiskSnapshotV1,
};
use sxb_types::{GenerationId, Money, RatePpm};

const ACCOUNT: &str = "acct-margin";
const OTHER_ACCOUNT: &str = "acct-other";
const INSTRUMENT: &str = "eq.margin";

fn generation() -> Result<GenerationId, Box<dyn std::error::Error>> {
    Ok(GenerationId::parse("0000000042")?)
}

fn policy() -> Result<StockRiskPolicyV1, Box<dyn std::error::Error>> {
    Ok(StockRiskPolicyV1::current_retail_default()?)
}

fn other_policy() -> Result<StockRiskPolicyV1, Box<dyn std::error::Error>> {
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

fn risk_snapshot_with(
    account: &str,
    policy: StockRiskPolicyV1,
    tick: i64,
    cash_minor: i64,
    loan_minor: i64,
    reserved_minor: i64,
) -> Result<StockRiskSnapshotV1, Box<dyn std::error::Error>> {
    let input = StockRiskInputV1::new(
        account.to_owned(),
        policy,
        tick,
        Money::from_minor_units(cash_minor),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::zero(),
        Money::from_minor_units(loan_minor),
        Money::zero(),
        Money::zero(),
        Money::from_minor_units(reserved_minor),
        Vec::new(),
    )?;
    match StockRiskCalculator.evaluate(&input) {
        StockRiskResultV1::Available(snapshot) => Ok(*snapshot),
        StockRiskResultV1::Unavailable(reason) => {
            Err(format!("unexpected unavailable risk: {}", reason.as_str()).into())
        }
    }
}

fn risk_snapshot(
    tick: i64,
    cash_minor: i64,
    reserved_minor: i64,
) -> Result<StockRiskSnapshotV1, Box<dyn std::error::Error>> {
    risk_snapshot_with(ACCOUNT, policy()?, tick, cash_minor, 0, reserved_minor)
}

fn journal() -> Result<MarginCapacityJournalV1, Box<dyn std::error::Error>> {
    Ok(MarginCapacityJournalV1::new_for_policy(
        ACCOUNT.to_owned(),
        generation()?,
        &policy()?,
    )?)
}

fn request(
    reservation_id: &str,
    order_id: &str,
    amount_minor: i64,
    command_id: &str,
) -> Result<ReserveRequestV1, Box<dyn std::error::Error>> {
    Ok(ReserveRequestV1::new(
        reservation_id.to_owned(),
        order_id.to_owned(),
        INSTRUMENT.to_owned(),
        Money::from_minor_units(amount_minor),
        4,
        7,
        command_id.to_owned(),
    )?)
}

fn settle(
    reservation_id: &str,
    consumed_minor: i64,
    settlement_tick: i64,
    command_id: &str,
) -> Result<SettleCommandV1, Box<dyn std::error::Error>> {
    Ok(SettleCommandV1::new(
        reservation_id.to_owned(),
        Money::from_minor_units(consumed_minor),
        settlement_tick,
        command_id.to_owned(),
    )?)
}

#[test]
fn reserve_holds_capacity_and_replays_without_double_charge(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut journal = journal()?;
    let request = request("reserve-a", "order-a", 1_000, "command-reserve-a")?;
    let snapshot = risk_snapshot(7, 1_000_000, 0)?;

    let reserved = journal.reserve(&request, &snapshot)?;
    assert_eq!(reserved.status(), MarginCapacityReserveStatusV1::Reserved);
    assert_eq!(reserved.entry().status(), MarginCapacityEntryStatusV1::Held);
    assert_eq!(Money::from_minor_units(1_000), journal.total_held());
    let hash_after_reserve = journal.state_hash().to_owned();

    let replayed = journal.reserve(&request, &snapshot)?;
    assert_eq!(replayed.status(), MarginCapacityReserveStatusV1::Replayed);
    assert_eq!(Money::from_minor_units(1_000), journal.total_held());
    assert_eq!(hash_after_reserve, journal.state_hash());
    let replay_without_current_binding =
        risk_snapshot_with(OTHER_ACCOUNT, policy()?, 99, 1, 0, 1_000)?;
    let replayed = journal.reserve(&request, &replay_without_current_binding)?;
    assert_eq!(replayed.status(), MarginCapacityReserveStatusV1::Replayed);
    assert_eq!(hash_after_reserve, journal.state_hash());
    Ok(())
}

#[test]
fn reserve_rejects_snapshot_binding_tick_capacity_and_risk_failures(
) -> Result<(), Box<dyn std::error::Error>> {
    let reserve_a = request("reserve-a", "order-a", 1_000, "command-reserve-a")?;

    let mut account_journal = journal()?;
    let account_mismatch = risk_snapshot_with(OTHER_ACCOUNT, policy()?, 7, 1_000_000, 0, 0)?;
    let account_error = account_journal
        .reserve(&reserve_a, &account_mismatch)
        .err()
        .ok_or("account mismatch was accepted")?;
    assert_eq!(
        account_error.code(),
        MarginCapacityJournalErrorCode::AccountMismatch
    );

    let mut policy_journal = journal()?;
    let policy_mismatch = risk_snapshot_with(ACCOUNT, other_policy()?, 7, 1_000_000, 0, 0)?;
    let policy_error = policy_journal
        .reserve(&reserve_a, &policy_mismatch)
        .err()
        .ok_or("policy mismatch was accepted")?;
    assert_eq!(
        policy_error.code(),
        MarginCapacityJournalErrorCode::PolicyMismatch
    );

    let mut tick_journal = journal()?;
    let tick_mismatch = risk_snapshot(8, 1_000_000, 0)?;
    let tick_error = tick_journal
        .reserve(&reserve_a, &tick_mismatch)
        .err()
        .ok_or("tick mismatch was accepted")?;
    assert_eq!(
        tick_error.code(),
        MarginCapacityJournalErrorCode::TickMismatch
    );

    let mut capacity_journal = journal()?;
    capacity_journal.reserve(&reserve_a, &risk_snapshot(7, 1_000_000, 0)?)?;
    let next = request("reserve-b", "order-b", 500, "command-reserve-b")?;
    let total_mismatch = risk_snapshot(7, 1_000_000, 0)?;
    let total_error = capacity_journal
        .reserve(&next, &total_mismatch)
        .err()
        .ok_or("reserved total mismatch was accepted")?;
    assert_eq!(
        total_error.code(),
        MarginCapacityJournalErrorCode::ReservedCapacityMismatch
    );
    let stale_tick_request = ReserveRequestV1::new(
        "reserve-stale-tick".to_owned(),
        "order-stale-tick".to_owned(),
        INSTRUMENT.to_owned(),
        Money::from_minor_units(500),
        5,
        6,
        "command-stale-tick".to_owned(),
    )?;
    let stale_tick_error = capacity_journal
        .reserve(&stale_tick_request, &risk_snapshot(6, 1_000_000, 1_000)?)
        .err()
        .ok_or("stale reservation tick was accepted")?;
    assert_eq!(
        stale_tick_error.code(),
        MarginCapacityJournalErrorCode::StaleTick
    );
    let stale_ledger_request = ReserveRequestV1::new(
        "reserve-stale-ledger".to_owned(),
        "order-stale-ledger".to_owned(),
        INSTRUMENT.to_owned(),
        Money::from_minor_units(500),
        3,
        7,
        "command-stale-ledger".to_owned(),
    )?;
    let stale_ledger_error = capacity_journal
        .reserve(&stale_ledger_request, &risk_snapshot(7, 1_000_000, 1_000)?)
        .err()
        .ok_or("stale ledger version was accepted")?;
    assert_eq!(
        stale_ledger_error.code(),
        MarginCapacityJournalErrorCode::StaleLedgerVersion
    );

    let mut risk_journal = journal()?;
    let unopenable = risk_snapshot_with(ACCOUNT, policy()?, 7, 0, 1, 0)?;
    let risk_error = risk_journal
        .reserve(&reserve_a, &unopenable)
        .err()
        .ok_or("unopenable risk was accepted")?;
    assert_eq!(
        risk_error.code(),
        MarginCapacityJournalErrorCode::RiskNotOpenable
    );

    let mut available_journal = journal()?;
    let insufficient = risk_snapshot(7, 500, 0)?;
    let available_error = available_journal
        .reserve(&reserve_a, &insufficient)
        .err()
        .ok_or("insufficient available margin was accepted")?;
    assert_eq!(
        available_error.code(),
        MarginCapacityJournalErrorCode::InsufficientAvailableMargin
    );
    Ok(())
}

#[test]
fn reserve_rejects_duplicate_reservation_order_and_command_conflicts(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut journal = journal()?;
    let first = request("reserve-a", "order-a", 1_000, "command-a")?;
    journal.reserve(&first, &risk_snapshot(7, 1_000_000, 0)?)?;
    let stable_hash = journal.state_hash().to_owned();

    let duplicate_reservation = request("reserve-a", "order-b", 500, "command-b")?;
    let reservation_error = journal
        .reserve(&duplicate_reservation, &risk_snapshot(7, 1_000_000, 1_000)?)
        .err()
        .ok_or("duplicate reservation was accepted")?;
    assert_eq!(
        reservation_error.code(),
        MarginCapacityJournalErrorCode::DuplicateReservationId
    );

    let duplicate_order = request("reserve-b", "order-a", 500, "command-c")?;
    let order_error = journal
        .reserve(&duplicate_order, &risk_snapshot(7, 1_000_000, 1_000)?)
        .err()
        .ok_or("duplicate order was accepted")?;
    assert_eq!(
        order_error.code(),
        MarginCapacityJournalErrorCode::DuplicateOrderId
    );

    let command_conflict = request("reserve-b", "order-b", 500, "command-a")?;
    let command_error = journal
        .reserve(&command_conflict, &risk_snapshot(7, 1_000_000, 1_000)?)
        .err()
        .ok_or("conflicting command was accepted")?;
    assert_eq!(
        command_error.code(),
        MarginCapacityJournalErrorCode::CommandConflict
    );
    assert_eq!(stable_hash, journal.state_hash());
    Ok(())
}

#[test]
fn settle_releases_partially_consumes_and_fully_consumes_each_reservation(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut journal = journal()?;
    journal.reserve(
        &request("reserve-a", "order-a", 1_000, "command-a")?,
        &risk_snapshot(7, 1_000_000, 0)?,
    )?;
    journal.reserve(
        &request("reserve-b", "order-b", 2_000, "command-b")?,
        &risk_snapshot(7, 1_000_000, 1_000)?,
    )?;
    journal.reserve(
        &request("reserve-c", "order-c", 1_500, "command-c")?,
        &risk_snapshot(7, 1_000_000, 3_000)?,
    )?;

    let released = journal.settle(&settle("reserve-a", 0, 8, "settle-a")?)?;
    assert_eq!(released.status(), MarginCapacitySettleStatusV1::Released);
    assert_eq!(
        released.entry().released_amount(),
        Money::from_minor_units(1_000)
    );
    assert_eq!(released.entry().version(), 1);
    assert_eq!(Money::from_minor_units(3_500), journal.total_held());

    let partial = journal.settle(&settle("reserve-b", 500, 8, "settle-b")?)?;
    assert_eq!(partial.status(), MarginCapacitySettleStatusV1::Consumed);
    assert_eq!(
        partial.entry().consumed_amount(),
        Money::from_minor_units(500)
    );
    assert_eq!(
        partial.entry().released_amount(),
        Money::from_minor_units(1_500)
    );
    assert_eq!(Money::from_minor_units(1_500), journal.total_held());

    let full = journal.settle(&settle("reserve-c", 1_500, 9, "settle-c")?)?;
    assert_eq!(full.status(), MarginCapacitySettleStatusV1::Consumed);
    assert_eq!(full.entry().released_amount(), Money::from_minor_units(0));
    assert_eq!(Money::zero(), journal.total_held());
    assert_eq!(full.entry().settlement_tick(), Some(9));
    Ok(())
}

#[test]
fn release_held_capacity_tracks_effective_total_and_round_trips(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut journal = journal()?;
    let reserve = request("reserve-a", "order-a", 1_000, "command-a")?;
    journal.reserve(&reserve, &risk_snapshot(7, 1_000_000, 0)?)?;

    let partial = journal.release_held_capacity("reserve-a", Money::from_minor_units(400))?;
    assert_eq!(partial.amount(), Money::from_minor_units(1_000));
    assert_eq!(partial.released_amount(), Money::from_minor_units(400));
    assert!(partial.is_held());
    assert_eq!(journal.total_held(), Money::from_minor_units(600));

    let same = journal.release_held_capacity("reserve-a", Money::from_minor_units(400))?;
    assert_eq!(same, partial);
    let through_original =
        journal.release_held_capacity("reserve-a", Money::from_minor_units(750))?;
    assert_eq!(
        through_original.released_amount(),
        Money::from_minor_units(750)
    );
    assert_eq!(journal.total_held(), Money::from_minor_units(250));

    let before_invalid = journal.state_hash().to_owned();
    assert!(journal
        .release_held_capacity("reserve-a", Money::from_minor_units(700))
        .is_err());
    assert!(journal
        .release_held_capacity("reserve-a", Money::from_minor_units(1_000))
        .is_err());
    assert_eq!(before_invalid, journal.state_hash());

    let rebuilt = MarginCapacityJournalV1::from_snapshot(journal.snapshot())?;
    assert_eq!(rebuilt, journal);
    let replay = journal.reserve(&reserve, &risk_snapshot(7, 1_000_000, 0)?)?;
    assert_eq!(replay.status(), MarginCapacityReserveStatusV1::Replayed);

    let released = journal.settle(&settle("reserve-a", 0, 8, "settle-a")?)?;
    assert_eq!(released.status(), MarginCapacitySettleStatusV1::Released);
    assert_eq!(
        released.entry().released_amount(),
        Money::from_minor_units(1_000)
    );
    assert_eq!(journal.total_held(), Money::zero());
    Ok(())
}

#[test]
fn settle_replay_and_failure_paths_do_not_half_update() -> Result<(), Box<dyn std::error::Error>> {
    let mut settled_journal = journal()?;
    settled_journal.reserve(
        &request("reserve-a", "order-a", 1_000, "command-a")?,
        &risk_snapshot(7, 1_000_000, 0)?,
    )?;
    let command_conflict = settled_journal
        .settle(&settle("reserve-a", 250, 8, "command-a")?)
        .err()
        .ok_or("conflicting settlement command was accepted")?;
    assert_eq!(
        command_conflict.code(),
        MarginCapacityJournalErrorCode::CommandConflict
    );
    let settle_command = settle("reserve-a", 250, 8, "settle-a")?;
    settled_journal.settle(&settle_command)?;
    let settled_hash = settled_journal.state_hash().to_owned();
    let replay_conflict = settled_journal
        .settle(&settle("reserve-a", 249, 8, "settle-a")?)
        .err()
        .ok_or("conflicting settlement replay was accepted")?;
    assert_eq!(
        replay_conflict.code(),
        MarginCapacityJournalErrorCode::CommandConflict
    );
    let rebuilt = MarginCapacityJournalV1::from_snapshot(settled_journal.snapshot())?;
    assert_eq!(settled_journal, rebuilt);

    let replay = settled_journal.settle(&settle_command)?;
    assert_eq!(replay.status(), MarginCapacitySettleStatusV1::Replayed);
    assert_eq!(settled_hash, settled_journal.state_hash());

    let terminal = settled_journal
        .settle(&settle("reserve-a", 250, 8, "settle-b")?)
        .err()
        .ok_or("terminal reservation accepted a new command")?;
    assert_eq!(
        terminal.code(),
        MarginCapacityJournalErrorCode::TerminalEntry
    );

    let missing = settled_journal
        .settle(&settle("reserve-missing", 0, 8, "settle-c")?)
        .err()
        .ok_or("missing reservation was accepted")?;
    assert_eq!(
        missing.code(),
        MarginCapacityJournalErrorCode::EntryNotFound
    );
    assert_eq!(settled_hash, settled_journal.state_hash());

    let mut active = journal()?;
    active.reserve(
        &request("reserve-b", "order-b", 1_000, "command-b")?,
        &risk_snapshot(7, 1_000_000, 0)?,
    )?;
    let active_hash = active.state_hash().to_owned();
    let backdated = active
        .settle(&settle("reserve-b", 0, 6, "settle-d")?)
        .err()
        .ok_or("backdated settlement was accepted")?;
    assert_eq!(backdated.code(), MarginCapacityJournalErrorCode::StaleTick);
    let over_consumed = active
        .settle(&settle("reserve-b", 1_001, 8, "settle-e")?)
        .err()
        .ok_or("over-consumption was accepted")?;
    assert_eq!(
        over_consumed.code(),
        MarginCapacityJournalErrorCode::InvalidConsumption
    );
    assert_eq!(active_hash, active.state_hash());
    Ok(())
}

#[test]
fn settle_rejects_tick_regression_across_entries() -> Result<(), Box<dyn std::error::Error>> {
    let mut journal = journal()?;
    journal.reserve(
        &request("reserve-a", "order-a", 1_000, "command-a")?,
        &risk_snapshot(7, 1_000_000, 0)?,
    )?;
    journal.reserve(
        &request("reserve-b", "order-b", 1_000, "command-b")?,
        &risk_snapshot(7, 1_000_000, 1_000)?,
    )?;
    journal.settle(&settle("reserve-b", 0, 8, "settle-b")?)?;
    let stable_hash = journal.state_hash().to_owned();

    let stale = journal
        .settle(&settle("reserve-a", 0, 7, "settle-a")?)
        .err()
        .ok_or("cross-entry settlement tick regression was accepted")?;
    assert_eq!(stale.code(), MarginCapacityJournalErrorCode::StaleTick);
    assert_eq!(stable_hash, journal.state_hash());
    Ok(())
}

#[test]
fn entries_sort_by_reservation_id_and_equal_states_hash_identically(
) -> Result<(), Box<dyn std::error::Error>> {
    let mut first = journal()?;
    first.reserve(
        &request("reserve-b", "order-b", 100, "command-b")?,
        &risk_snapshot(7, 1_000_000, 0)?,
    )?;
    first.reserve(
        &request("reserve-a", "order-a", 300, "command-a")?,
        &risk_snapshot(7, 1_000_000, 100)?,
    )?;

    let mut second = journal()?;
    second.reserve(
        &request("reserve-a", "order-a", 300, "command-a")?,
        &risk_snapshot(7, 1_000_000, 0)?,
    )?;
    second.reserve(
        &request("reserve-b", "order-b", 100, "command-b")?,
        &risk_snapshot(7, 1_000_000, 300)?,
    )?;

    let ids: Vec<&str> = first
        .entries()
        .iter()
        .map(|entry| entry.reservation_id())
        .collect();
    assert_eq!(vec!["reserve-a", "reserve-b"], ids);
    assert_eq!(first.total_held(), second.total_held());
    assert_eq!(first.state_hash(), second.state_hash());

    let snapshot = first.snapshot();
    assert_eq!(snapshot.state_hash(), first.state_hash());
    assert_eq!(snapshot.entries(), first.entries());
    assert_eq!(snapshot.total_held(), first.total_held());
    let rebuilt = MarginCapacityJournalV1::from_snapshot(snapshot)?;
    assert_eq!(first, rebuilt);
    Ok(())
}

#[test]
fn command_validation_and_java_long_boundaries_fail_closed(
) -> Result<(), Box<dyn std::error::Error>> {
    let invalid_identifier = ReserveRequestV1::new(
        "reserve a".to_owned(),
        "order-a".to_owned(),
        INSTRUMENT.to_owned(),
        Money::from_minor_units(1),
        0,
        0,
        "command-a".to_owned(),
    )
    .err()
    .ok_or("invalid identifier was accepted")?;
    assert_eq!(
        invalid_identifier.code(),
        MarginCapacityJournalErrorCode::InvalidIdentifier
    );

    let zero_amount = ReserveRequestV1::new(
        "reserve-a".to_owned(),
        "order-a".to_owned(),
        INSTRUMENT.to_owned(),
        Money::zero(),
        0,
        0,
        "command-a".to_owned(),
    )
    .err()
    .ok_or("zero amount was accepted")?;
    assert_eq!(
        zero_amount.code(),
        MarginCapacityJournalErrorCode::InvalidAmount
    );

    let negative_tick = SettleCommandV1::new(
        "reserve-a".to_owned(),
        Money::zero(),
        -1,
        "settle-a".to_owned(),
    )
    .err()
    .ok_or("negative settlement tick was accepted")?;
    assert_eq!(
        negative_tick.code(),
        MarginCapacityJournalErrorCode::InvalidTick
    );

    let invalid_hash = MarginCapacityJournalV1::new(
        ACCOUNT.to_owned(),
        generation()?,
        policy()?.policy_id().to_owned(),
        "A".repeat(64),
    )
    .err()
    .ok_or("uppercase hash was accepted")?;
    assert_eq!(
        invalid_hash.code(),
        MarginCapacityJournalErrorCode::InvalidHash
    );

    let mut boundary = journal()?;
    let boundary_request = ReserveRequestV1::new(
        "reserve-max".to_owned(),
        "order-max".to_owned(),
        INSTRUMENT.to_owned(),
        Money::from_minor_units(i64::MAX),
        i64::MAX,
        i64::MAX,
        "command-max".to_owned(),
    )?;
    let max_snapshot = risk_snapshot(i64::MAX, i64::MAX, 0)?;
    boundary.reserve(&boundary_request, &max_snapshot)?;
    assert_eq!(Money::from_minor_units(i64::MAX), boundary.total_held());
    let restored = MarginCapacityJournalV1::from_snapshot(boundary.snapshot())?;
    assert_eq!(boundary, restored);
    let settled = boundary.settle(&SettleCommandV1::new(
        "reserve-max".to_owned(),
        Money::zero(),
        i64::MAX,
        "settle-max".to_owned(),
    )?)?;
    assert_eq!(settled.entry().version(), 1);
    assert_eq!(Money::zero(), boundary.total_held());
    Ok(())
}
