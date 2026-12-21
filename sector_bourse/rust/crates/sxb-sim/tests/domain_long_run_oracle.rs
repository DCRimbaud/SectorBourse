//! 真实领域长稳、独立 oracle 与故障恢复集成测试。
//!
//! 测试通过公开 API 驱动生产 `LiveCashStockRuntimeV1`，不直接改写账本、订单或
//! 持仓索引；所有随机数据由固定 seed 生成，所有逻辑时间由受控时钟推进。

use sxb_sim::{
    hash_command, ControlledClock, DeterministicCommand, DeterministicMachine, DomainCommand,
    DomainSimulationConfig, FaultPlan, FaultPoint, HashDigest, IndependentOracle, LiveDomainOracle,
    LiveDomainState, OracleContext, Seed, SimError, Simulator, SplitMix64, TrajectoryHash,
};
use sxb_types::OrderSide;

const CHECKPOINT_INTERVAL: u64 = 128;
const MATRIX_CHECKPOINT_INTERVAL: u64 = 16;
const MAX_ACTIVE_ORDERS_TOTAL: usize = 32;
const MAX_WORKING_SET: usize = 40;

#[derive(Clone, Copy)]
struct Baseline {
    state_hash: HashDigest,
    trajectory_hash: TrajectoryHash,
    day_id: u64,
    tick: u64,
    fills: usize,
}

struct Sequence(u64);

impl Sequence {
    const fn new() -> Self {
        Self(1)
    }

    fn take(&mut self) -> Result<u64, Box<dyn std::error::Error>> {
        let value = self.0;
        self.0 = value.checked_add(1).ok_or_else(|| {
            std::io::Error::new(std::io::ErrorKind::InvalidData, "sequence overflow")
        })?;
        Ok(value)
    }
}

fn bounded_i64(rng: &mut SplitMix64, bound: u64) -> Result<i64, Box<dyn std::error::Error>> {
    Ok(i64::try_from(rng.next_bounded(bound)?)?)
}

fn index_from_rng(rng: &mut SplitMix64, bound: u64) -> Result<usize, Box<dyn std::error::Error>> {
    Ok(usize::try_from(rng.next_bounded(bound)?)?)
}

fn make_script(seed: u64, days: u64) -> Result<Vec<DomainCommand>, Box<dyn std::error::Error>> {
    let mut rng = SplitMix64::from_seed(Seed::new(seed ^ 0xa5a5_5a5a_0123_4567));
    let mut sequence = Sequence::new();
    let mut order_numbers = [1_u64; 2];
    let mut commands = Vec::new();
    let mut last_trade_submit = None;
    let mut remaining = days;
    let mut batch_number = 0_u64;
    while remaining > 0 {
        batch_number = batch_number.checked_add(1).ok_or("batch overflow")?;
        let batch_days = remaining.min(20);
        if batch_number.checked_rem(3) == Some(0) {
            let account_index = u8::try_from(index_from_rng(&mut rng, 2)?)?;
            let deposit = batch_number
                .checked_div(3)
                .is_some_and(|value| value % 2 == 1);
            commands.push(DomainCommand::CashAdjustment {
                sequence: sequence.take()?,
                account_index,
                deposit,
                amount_minor: 5_000,
            });
        }
        if batch_number.checked_rem(5) == Some(0) {
            if let Some(command) = last_trade_submit.clone() {
                commands.push(command);
            }
        }
        for _ in 0..2 {
            let side = if rng.next_bounded(2)? == 0 {
                OrderSide::Buy
            } else {
                OrderSide::Sell
            };
            let account = index_from_rng(&mut rng, 2)?;
            let instrument = index_from_rng(&mut rng, 2)?;
            let quantity = bounded_i64(&mut rng, 3)?
                .checked_add(1)
                .ok_or("quantity overflow")?;
            let limit_price = match side {
                OrderSide::Buy => 500_000,
                OrderSide::Sell => 20_000,
            };
            let command = DomainCommand::SubmitCash {
                sequence: sequence.take()?,
                account_index: u8::try_from(account)?,
                instrument_index: u8::try_from(instrument)?,
                side,
                limit_price_raw: limit_price,
                quantity_units: quantity,
            };
            commands.push(command.clone());
            last_trade_submit = Some(command);
            let slot = order_numbers
                .get_mut(account)
                .ok_or("trade account slot missing")?;
            *slot = slot.checked_add(1).ok_or("trade order counter overflow")?;
        }

        if batch_number.checked_rem(2) == Some(0) {
            let extra_account = index_from_rng(&mut rng, 2)?;
            let extra_instrument = index_from_rng(&mut rng, 2)?;
            let extra_number = *order_numbers
                .get(extra_account)
                .ok_or("extra account slot missing")?;
            let extra_slot = order_numbers
                .get_mut(extra_account)
                .ok_or("extra order slot missing")?;
            *extra_slot = extra_slot
                .checked_add(1)
                .ok_or("extra order counter overflow")?;
            commands.push(DomainCommand::SubmitCash {
                sequence: sequence.take()?,
                account_index: u8::try_from(extra_account)?,
                instrument_index: u8::try_from(extra_instrument)?,
                side: OrderSide::Buy,
                limit_price_raw: 10_000,
                quantity_units: 1,
            });
            if batch_number.checked_rem(4) == Some(0) {
                commands.push(DomainCommand::CancelOrder {
                    sequence: sequence.take()?,
                    account_index: u8::try_from(extra_account)?,
                    order_number: extra_number,
                    expected_version: 1,
                });
            }
        }
        commands.push(DomainCommand::AdvanceDays {
            sequence: sequence.take()?,
            days: u16::try_from(batch_days)?,
        });
        remaining = remaining
            .checked_sub(batch_days)
            .ok_or("remaining day underflow")?;
    }
    Ok(commands)
}

fn advance_clock_to(
    simulator: &mut Simulator<LiveDomainState>,
    target: u64,
) -> Result<(), Box<dyn std::error::Error>> {
    if target < simulator.clock_now() {
        return Err("controlled clock target regressed".into());
    }
    let delta = target
        .checked_sub(simulator.clock_now())
        .ok_or("controlled clock delta underflow")?;
    if delta > 0 {
        let _ = simulator.advance_clock(delta)?;
    }
    Ok(())
}

fn target_clock(index: usize) -> Result<u64, Box<dyn std::error::Error>> {
    u64::try_from(index.checked_add(1).ok_or("command index overflow")?).map_err(Into::into)
}

fn run_baseline(
    seed: u64,
    commands: &[DomainCommand],
    checkpoint_interval: u64,
) -> Result<Baseline, Box<dyn std::error::Error>> {
    let config = DomainSimulationConfig::deterministic(Seed::new(seed))?;
    let state = LiveDomainState::initialize(config)?;
    let mut simulator = Simulator::new(
        Seed::new(seed),
        ControlledClock::new(0),
        state,
        FaultPlan::new(),
    )?;
    let oracle = LiveDomainOracle::new();
    for (index, command) in commands.iter().enumerate() {
        advance_clock_to(&mut simulator, target_clock(index)?)?;
        let receipt = simulator.execute_checked(command.clone(), &oracle)?;
        if checkpoint_interval > 0 && receipt.step.checked_rem(checkpoint_interval) == Some(0) {
            simulator.checkpoint()?;
        }
    }
    let metrics = simulator.state().metrics();
    Ok(Baseline {
        state_hash: simulator.state_hash(),
        trajectory_hash: simulator.trajectory_hash(),
        day_id: simulator.state().market().clock().day_id(),
        tick: simulator.state().market().ledger_tick(),
        fills: metrics.fills,
    })
}

#[test]
fn live_domain_runs_1000_days_with_bounded_sets_and_recovery(
) -> Result<(), Box<dyn std::error::Error>> {
    let seed = 7_777_001_u64;
    let commands = make_script(seed, 1_000)?;
    let final_step = u64::try_from(commands.len())?;
    let final_index = commands
        .len()
        .checked_sub(1)
        .ok_or("long-run script is empty")?;
    let mut faults = FaultPlan::new();
    faults.schedule(final_step, FaultPoint::AfterPersistence)?;
    let config = DomainSimulationConfig::deterministic(Seed::new(seed))?;
    let state = LiveDomainState::initialize(config)?;
    let mut simulator = Simulator::new(Seed::new(seed), ControlledClock::new(0), state, faults)?;
    let oracle = LiveDomainOracle::new();
    let mut max_working_set = 0_usize;
    let mut max_journal_len = 0_usize;
    for (index, command) in commands.iter().enumerate() {
        let old_clock = simulator.clock_now();
        advance_clock_to(&mut simulator, target_clock(index)?)?;
        if index == final_index {
            let committed_clock = simulator.clock_now();
            let before_state = simulator.state().clone();
            let before_trajectory = simulator.trajectory_hash();
            let expected_after = before_state.transition(command)?;
            let mut command_bytes = Vec::new();
            command.encode(&mut command_bytes);
            let expected_trajectory = before_trajectory.advance(
                final_step,
                committed_clock,
                hash_command(&command_bytes),
                expected_after.domain_state_hash(),
            );
            assert!(matches!(
                simulator.execute_checked(command.clone(), &oracle),
                Err(SimError::FaultTriggered {
                    step,
                    point: FaultPoint::AfterPersistence
                }) if step == final_step
            ));
            let report = simulator.recover()?;
            assert_eq!(report.recovered_step, final_step);
            assert_eq!(report.recovered_clock_now, committed_clock);
            assert_eq!(
                report.recovered_state_hash,
                expected_after.domain_state_hash()
            );
            assert_eq!(report.recovered_trajectory_hash, expected_trajectory);
            assert!(report.replayed_entries > 0);
            assert_eq!(simulator.journal_len(), report.replayed_entries);
            assert_eq!(simulator.state().snapshot(), expected_after.snapshot());
            let context = OracleContext {
                seed: Seed::new(seed),
                step: final_step,
                clock_now: committed_clock,
                state_hash: simulator.state_hash(),
                trajectory_hash: simulator.trajectory_hash(),
            };
            oracle.verify_invariants(&context, simulator.state())?;
            assert!(
                report.recovered_step.checked_sub(simulator.snapshot_step())
                    == Some(
                        u64::try_from(report.replayed_entries)
                            .map_err(|_| "replayed entries exceed u64")?
                    )
            );
            assert_ne!(
                simulator.state_hash(),
                HashDigest::ZERO,
                "recovered long-run state hash must be live"
            );
            assert!(
                old_clock < committed_clock,
                "controlled logical clock must advance before the final command"
            );
        } else {
            let receipt = simulator.execute_checked(command.clone(), &oracle)?;
            if receipt.step.checked_rem(CHECKPOINT_INTERVAL) == Some(0) {
                simulator.checkpoint()?;
                assert_eq!(simulator.journal_len(), 0);
            } else {
                max_journal_len = max_journal_len.max(simulator.journal_len());
                assert!(simulator.journal_len() < usize::try_from(CHECKPOINT_INTERVAL)?);
            }
            let metrics = simulator.state().metrics();
            max_working_set = max_working_set.max(metrics.working_set_len());
            assert!(metrics.active_orders <= MAX_ACTIVE_ORDERS_TOTAL);
            assert!(metrics.held_reservations <= MAX_ACTIVE_ORDERS_TOTAL);
            assert!(metrics.working_set_len() <= MAX_WORKING_SET);
            assert_eq!(metrics.instrument_count, 2);
            assert_eq!(metrics.account_count, 2);
            assert!(metrics.tick_consumed_entries <= 2);
            assert!(metrics.day_consumed_entries <= 2);
        }
    }
    let snapshot = simulator.state().snapshot();
    let market = simulator.state().market();
    let metrics = simulator.state().metrics();
    assert_eq!(market.clock().day_id(), 1_001);
    assert_eq!(market.ledger_tick(), 1_000);
    assert_eq!(metrics.fills, 100);
    assert!(metrics.historical_evidence_len() > metrics.fills);
    assert!(max_working_set <= MAX_WORKING_SET);
    assert!(max_journal_len < usize::try_from(CHECKPOINT_INTERVAL)?);
    LiveDomainOracle::verify_committed_snapshot(snapshot, market)?;
    assert_eq!(simulator.current_step(), final_step);
    Ok(())
}

#[test]
fn domain_fault_matrix_recovers_old_or_new_complete_state_and_replays(
) -> Result<(), Box<dyn std::error::Error>> {
    let seed = 9_001_u64;
    let commands = make_script(seed, 32)?;
    let baseline = run_baseline(seed, &commands, MATRIX_CHECKPOINT_INTERVAL)?;
    let fault_step = u64::try_from(
        commands
            .len()
            .checked_sub(2)
            .ok_or("fault script too short")?,
    )?;
    let fault_index = usize::try_from(fault_step.checked_sub(1).ok_or("fault step underflow")?)?;
    assert_ne!(fault_step.checked_rem(MATRIX_CHECKPOINT_INTERVAL), Some(0));
    for point in [
        FaultPoint::BeforeCommit,
        FaultPoint::AfterCommit,
        FaultPoint::BeforePersistence,
        FaultPoint::AfterPersistence,
    ] {
        let mut plan = FaultPlan::new();
        plan.schedule(fault_step, point)?;
        let config = DomainSimulationConfig::deterministic(Seed::new(seed))?;
        let state = LiveDomainState::initialize(config)?;
        let mut simulator = Simulator::new(Seed::new(seed), ControlledClock::new(0), state, plan)?;
        let oracle = LiveDomainOracle::new();
        let mut resumed = None;
        for (index, command) in commands.iter().enumerate() {
            advance_clock_to(&mut simulator, target_clock(index)?)?;
            if index == fault_index {
                let old_snapshot = simulator.state().snapshot().clone();
                let old_hash = simulator.state_hash();
                let old_trajectory = simulator.trajectory_hash();
                let old_clock = target_clock(fault_index)?
                    .checked_sub(1)
                    .ok_or("old clock underflow")?;
                let committed_clock = simulator.clock_now();
                let before_state = simulator.state().clone();
                let expected_after = before_state.transition(command)?;
                let mut command_bytes = Vec::new();
                command.encode(&mut command_bytes);
                let expected_trajectory = old_trajectory.advance(
                    fault_step,
                    committed_clock,
                    hash_command(&command_bytes),
                    expected_after.domain_state_hash(),
                );
                assert!(matches!(
                    simulator.execute_checked(command.clone(), &oracle),
                    Err(SimError::FaultTriggered { step, point: hit })
                        if step == fault_step && hit == point
                ));
                let report = simulator.recover()?;
                assert_eq!(report.crash.point, point);
                if point == FaultPoint::AfterPersistence {
                    assert_eq!(report.recovered_step, fault_step);
                    assert_eq!(report.recovered_clock_now, committed_clock);
                    assert_eq!(
                        report.recovered_state_hash,
                        expected_after.domain_state_hash()
                    );
                    assert_eq!(report.recovered_trajectory_hash, expected_trajectory);
                    assert_eq!(simulator.state().snapshot(), expected_after.snapshot());
                    resumed = Some(fault_index.checked_add(1).ok_or("resume index overflow")?);
                } else {
                    let prior_step = fault_step.checked_sub(1).ok_or("prior step underflow")?;
                    assert_eq!(report.recovered_step, prior_step);
                    assert_eq!(report.recovered_clock_now, old_clock);
                    assert_eq!(report.recovered_state_hash, old_hash);
                    assert_eq!(report.recovered_trajectory_hash, old_trajectory);
                    assert_eq!(simulator.state().snapshot(), &old_snapshot);
                    resumed = Some(fault_index);
                }
                assert!(report.replayed_entries > 0);
                let context = OracleContext {
                    seed: Seed::new(seed),
                    step: report.recovered_step,
                    clock_now: report.recovered_clock_now,
                    state_hash: report.recovered_state_hash,
                    trajectory_hash: report.recovered_trajectory_hash,
                };
                oracle.verify_invariants(&context, simulator.state())?;
                break;
            }
            let receipt = simulator.execute_checked(command.clone(), &oracle)?;
            if receipt.step.checked_rem(MATRIX_CHECKPOINT_INTERVAL) == Some(0) {
                simulator.checkpoint()?;
            }
        }
        let resume_index = resumed.ok_or("fault point did not trigger")?;
        for (index, command) in commands.iter().enumerate().skip(resume_index) {
            advance_clock_to(&mut simulator, target_clock(index)?)?;
            let receipt = simulator.execute_checked(command.clone(), &oracle)?;
            if receipt.step.checked_rem(MATRIX_CHECKPOINT_INTERVAL) == Some(0) {
                simulator.checkpoint()?;
            }
        }
        assert_eq!(simulator.state_hash(), baseline.state_hash);
        assert_eq!(simulator.trajectory_hash(), baseline.trajectory_hash);
        assert_eq!(simulator.state().market().clock().day_id(), baseline.day_id);
        assert_eq!(simulator.state().market().ledger_tick(), baseline.tick);
        assert_eq!(simulator.state().metrics().fills, baseline.fills);
        LiveDomainOracle::verify_committed_snapshot(
            simulator.state().snapshot(),
            simulator.state().market(),
        )?;
    }
    Ok(())
}

#[test]
fn domain_oracle_rejects_mismatched_transition_and_accepts_idempotent_replay(
) -> Result<(), Box<dyn std::error::Error>> {
    let seed = 12_345_u64;
    let config = DomainSimulationConfig::deterministic(Seed::new(seed))?;
    let bases = config.base_clean_marks();
    let initial = LiveDomainState::initialize(config)?;
    let refresh = DomainCommand::RefreshQuotes {
        sequence: 1,
        clean_a: bases[0],
        clean_b: bases[1],
    };
    let submit = DomainCommand::SubmitCash {
        sequence: 2,
        account_index: 0,
        instrument_index: 0,
        side: OrderSide::Buy,
        limit_price_raw: bases[0].checked_add(500).ok_or("limit overflow")?,
        quantity_units: 2,
    };
    let advance = DomainCommand::AdvanceTick { sequence: 3 };
    let oracle = LiveDomainOracle::new();
    let before_context = OracleContext {
        seed: Seed::new(seed),
        step: 0,
        clock_now: 0,
        state_hash: initial.domain_state_hash(),
        trajectory_hash: TrajectoryHash::genesis(Seed::new(seed), initial.domain_state_hash()),
    };
    oracle.verify_invariants(&before_context, &initial)?;
    let after_refresh = initial.transition(&refresh)?;
    let mut refresh_bytes = Vec::new();
    refresh.encode(&mut refresh_bytes);
    let refresh_context = OracleContext {
        seed: Seed::new(seed),
        step: 1,
        clock_now: 1,
        state_hash: after_refresh.domain_state_hash(),
        trajectory_hash: before_context.trajectory_hash.advance(
            1,
            1,
            hash_command(&refresh_bytes),
            after_refresh.domain_state_hash(),
        ),
    };
    let wrong = oracle.verify_transition(&refresh_context, &initial, &submit, &after_refresh);
    assert!(wrong.is_err(), "oracle must reject a mismatched command");
    oracle.verify_transition(&refresh_context, &initial, &refresh, &after_refresh)?;

    let mut simulator = Simulator::new(
        Seed::new(seed),
        ControlledClock::new(0),
        initial,
        FaultPlan::new(),
    )?;
    advance_clock_to(&mut simulator, 1)?;
    let _ = simulator.execute_checked(refresh, &oracle)?;
    advance_clock_to(&mut simulator, 2)?;
    let first = simulator.execute_checked(submit.clone(), &oracle)?;
    let after_submit = simulator.state().snapshot().clone();
    advance_clock_to(&mut simulator, 3)?;
    let replay = simulator.execute_checked(submit, &oracle)?;
    assert_eq!(replay.previous_state_hash, first.state_hash);
    assert_eq!(replay.state_hash, first.state_hash);
    assert_ne!(replay.trajectory_hash, first.trajectory_hash);
    assert_eq!(simulator.state().snapshot(), &after_submit);
    advance_clock_to(&mut simulator, 4)?;
    let _ = simulator.execute_checked(advance, &oracle)?;
    let metrics = simulator.state().metrics();
    assert_eq!(metrics.fills, 1);
    assert_eq!(metrics.active_orders, 0);
    assert_eq!(metrics.held_reservations, 0);
    Ok(())
}

// 固定 seed 的随机订单与现金调整序列必须在受控时钟下逐步保持现金/预占守恒，并在回放后完全一致。
#[test]
fn fixed_seed_order_and_cash_property_preserves_conservation_on_replay(
) -> Result<(), Box<dyn std::error::Error>> {
    let seeds = [
        0x6f72_6465_7200_0001_u64,
        0x6f72_6465_7200_0002,
        0x6f72_6465_7200_0003,
        0x6f72_6465_7200_0004,
    ];
    for seed in seeds {
        let commands = make_script(seed, 48)?;
        let replay_commands = make_script(seed, 48)?;
        assert_eq!(commands, replay_commands);

        let baseline = run_baseline(seed, &commands, MATRIX_CHECKPOINT_INTERVAL)?;
        let replay = run_baseline(seed, &replay_commands, MATRIX_CHECKPOINT_INTERVAL)?;
        assert_eq!(baseline.state_hash, replay.state_hash);
        assert_eq!(baseline.trajectory_hash, replay.trajectory_hash);
        assert_eq!(baseline.fills, replay.fills);

        let config = DomainSimulationConfig::deterministic(Seed::new(seed))?;
        let state = LiveDomainState::initialize(config)?;
        let mut simulator = Simulator::new(
            Seed::new(seed),
            ControlledClock::new(0),
            state,
            FaultPlan::new(),
        )?;
        let oracle = LiveDomainOracle::new();
        for (index, command) in commands.iter().enumerate() {
            advance_clock_to(&mut simulator, target_clock(index)?)?;
            let _receipt = simulator.execute_checked(command.clone(), &oracle)?;
            LiveDomainOracle::verify_committed_snapshot(
                simulator.state().snapshot(),
                simulator.state().market(),
            )?;
        }

        let metrics = simulator.state().metrics();
        assert_eq!(metrics.active_orders, 0);
        assert_eq!(metrics.held_reservations, 0);
        assert_eq!(simulator.state_hash(), baseline.state_hash);
        assert_eq!(simulator.trajectory_hash(), baseline.trajectory_hash);
        assert_eq!(metrics.fills, baseline.fills);
        assert!(metrics.fills > 0);
    }
    Ok(())
}

#[test]
fn domain_commands_are_canonical_and_fixed_seed_replays_identically(
) -> Result<(), Box<dyn std::error::Error>> {
    let variants = vec![
        DomainCommand::RefreshQuotes {
            sequence: 1,
            clean_a: 100_000,
            clean_b: 200_000,
        },
        DomainCommand::AdvanceTick { sequence: 2 },
        DomainCommand::AdvanceDays {
            sequence: 6,
            days: 10,
        },
        DomainCommand::SubmitCash {
            sequence: 3,
            account_index: 1,
            instrument_index: 0,
            side: OrderSide::Sell,
            limit_price_raw: 99_000,
            quantity_units: 4,
        },
        DomainCommand::CancelOrder {
            sequence: 4,
            account_index: 0,
            order_number: 7,
            expected_version: 2,
        },
        DomainCommand::CashAdjustment {
            sequence: 5,
            account_index: 1,
            deposit: true,
            amount_minor: 50_000,
        },
    ];
    for command in &variants {
        let mut bytes = Vec::new();
        command.encode(&mut bytes);
        assert_eq!(DomainCommand::decode(&bytes)?, *command);
        let mut trailing = bytes.clone();
        trailing.push(0);
        assert!(DomainCommand::decode(&trailing).is_err());
        let last = bytes.len().checked_sub(1).ok_or("empty command bytes")?;
        assert!(DomainCommand::decode(&bytes[..last]).is_err());
        if let Some(version) = bytes.first_mut() {
            *version = 99;
        }
        assert!(DomainCommand::decode(&bytes).is_err());
    }
    let mut submit_bytes = Vec::new();
    variants
        .get(3)
        .ok_or("submit variant missing")?
        .encode(&mut submit_bytes);
    let mut invalid_account = submit_bytes.clone();
    if let Some(byte) = invalid_account.get_mut(10) {
        *byte = 2;
    }
    assert!(DomainCommand::decode(&invalid_account).is_err());
    let mut invalid_instrument = submit_bytes;
    if let Some(byte) = invalid_instrument.get_mut(11) {
        *byte = 2;
    }
    assert!(DomainCommand::decode(&invalid_instrument).is_err());

    let first_commands = make_script(41, 12)?;
    let replay_commands = make_script(41, 12)?;
    assert_eq!(first_commands, replay_commands);
    let first = run_baseline(41, &first_commands, 0)?;
    let replay = run_baseline(41, &replay_commands, 0)?;
    assert_eq!(first.state_hash, replay.state_hash);
    assert_eq!(first.trajectory_hash, replay.trajectory_hash);
    assert_eq!(first.day_id, replay.day_id);
    assert_eq!(first.tick, replay.tick);
    assert_eq!(first.fills, replay.fills);
    let other_commands = make_script(42, 12)?;
    let other = run_baseline(42, &other_commands, 0)?;
    assert_ne!(first.state_hash, other.state_hash);
    assert_ne!(first.trajectory_hash, other.trajectory_hash);
    Ok(())
}
