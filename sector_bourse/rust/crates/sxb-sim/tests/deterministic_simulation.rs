//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/tests/deterministic_simulation.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   通过公开 API 验证同 seed 完整复现、不同 seed 可区分、故障点恢复和重复/乱序回调。
//!
//! 边界与不变量：
//!   测试只使用显式 seed、逻辑时钟和内存持久化，不读取 wall clock 或系统随机源。
//!
//! 失败语义：
//!   任何 hash、恢复点或回调顺序偏差都直接使测试失败；oracle 或日志校验失败必须保持旧状态。
//!
//! 线程与生命周期：
//!   测试均在单线程内创建并消费仿真器，不使用共享全局状态或后台任务。
//!
//! 已知风险：
//!   测试状态机仅覆盖余额累积与确定性编码，不代表生产账本、订单或持久化全部语义。
//!
//! 未验证项：
//!   未连接生产 crate、真实磁盘、游戏回调线程或宿主 API。
//!
//! 最近修改：2026-12-20 07:34:11 +08:00
//! SXB-RUST-FILE-HEADER:END

use sxb_sim::{
    CallbackDispatcher, CommandGenerator, CommandGeneratorConfig, ControlledClock,
    DeterministicMachine, EventQueue, FaultPlan, FaultPoint, IndependentOracle, MachineError,
    OracleContext, OracleViolation, RecoveryReport, Seed, SimError, Simulator, StepReceipt,
};

#[derive(Clone, Debug, Eq, PartialEq)]
struct BalanceState {
    total: i64,
}

impl DeterministicMachine for BalanceState {
    type Command = sxb_sim::GeneratedCommand;

    fn transition(&self, command: &Self::Command) -> Result<Self, MachineError> {
        self.total
            .checked_add(command.quantity)
            .map(|total| Self { total })
            .ok_or_else(|| MachineError::new("balance_overflow", "balance overflow"))
    }

    fn encode_state(&self, output: &mut Vec<u8>) {
        output.extend_from_slice(&self.total.to_be_bytes());
    }

    fn decode_state(bytes: &[u8]) -> Result<Self, MachineError> {
        let array: [u8; 8] = bytes.try_into().map_err(|_| {
            MachineError::new("balance_decode", "balance state must be eight bytes")
        })?;
        Ok(Self {
            total: i64::from_be_bytes(array),
        })
    }
}

struct BalanceOracle;

type CallbackTrace = Vec<(u64, bool, bool)>;

impl IndependentOracle<BalanceState, sxb_sim::GeneratedCommand> for BalanceOracle {
    fn verify_invariants(
        &self,
        _context: &OracleContext,
        state: &BalanceState,
    ) -> Result<(), OracleViolation> {
        if state.total < 0 {
            return Err(OracleViolation::new(
                "negative_balance",
                "balance must not be negative",
            ));
        }
        Ok(())
    }

    fn verify_transition(
        &self,
        _context: &OracleContext,
        before: &BalanceState,
        command: &sxb_sim::GeneratedCommand,
        after: &BalanceState,
    ) -> Result<(), OracleViolation> {
        let expected = before
            .total
            .checked_add(command.quantity)
            .ok_or_else(|| OracleViolation::new("overflow", "expected balance overflow"))?;
        if after.total != expected {
            return Err(OracleViolation::new(
                "balance_transition_mismatch",
                "oracle balance differs from committed candidate",
            ));
        }
        Ok(())
    }
}

fn simulator(
    seed: u64,
    faults: FaultPlan,
) -> Result<Simulator<BalanceState>, Box<dyn std::error::Error>> {
    Ok(Simulator::new(
        Seed::new(seed),
        ControlledClock::new(1_000),
        BalanceState { total: 0 },
        faults,
    )?)
}

fn generated_commands(
    seed: u64,
    count: usize,
) -> Result<Vec<sxb_sim::GeneratedCommand>, Box<dyn std::error::Error>> {
    let config = CommandGeneratorConfig::new(4, 30, 10, 250)?;
    Ok(CommandGenerator::new(Seed::new(seed), config).generate(count)?)
}

fn execute_all(
    seed: u64,
    commands: &[sxb_sim::GeneratedCommand],
) -> Result<(Simulator<BalanceState>, Vec<StepReceipt>), Box<dyn std::error::Error>> {
    let mut sim = simulator(seed, FaultPlan::new())?;
    let mut receipts = Vec::with_capacity(commands.len());
    for command in commands {
        receipts.push(sim.execute_checked(command.clone(), &BalanceOracle)?);
    }
    Ok((sim, receipts))
}

#[test]
fn same_seed_is_identical_and_different_seed_is_distinguishable(
) -> Result<(), Box<dyn std::error::Error>> {
    let first_commands = generated_commands(9001, 40)?;
    let replay_commands = generated_commands(9001, 40)?;
    let other_commands = generated_commands(9002, 40)?;
    let (first_sim, first_receipts) = execute_all(9001, &first_commands)?;
    let (replay_sim, replay_receipts) = execute_all(9001, &replay_commands)?;
    let (other_sim, other_receipts) = execute_all(9002, &other_commands)?;

    assert_eq!(first_commands, replay_commands);
    assert_eq!(first_receipts, replay_receipts);
    assert_eq!(first_sim.state_hash(), replay_sim.state_hash());
    assert_eq!(first_sim.trajectory_hash(), replay_sim.trajectory_hash());
    assert_ne!(first_receipts, other_receipts);
    assert_ne!(first_sim.trajectory_hash(), other_sim.trajectory_hash());
    Ok(())
}

#[test]
fn fault_points_replay_old_or_new_complete_state_deterministically(
) -> Result<(), Box<dyn std::error::Error>> {
    let seed = 4242;
    let commands = generated_commands(seed, 6)?;
    let (_baseline, baseline_receipts) = execute_all(seed, &commands)?;
    let fault_command = commands
        .get(5)
        .cloned()
        .ok_or(SimError::InvalidConfiguration("missing fault command"))?;
    let points = [
        FaultPoint::BeforeCommit,
        FaultPoint::AfterCommit,
        FaultPoint::BeforePersistence,
        FaultPoint::AfterPersistence,
    ];

    for point in points {
        let run_once = || -> Result<RecoveryReport, Box<dyn std::error::Error>> {
            let mut plan = FaultPlan::new();
            plan.schedule(6, point)?;
            let mut sim = simulator(seed, plan)?;
            for command in commands.iter().take(5) {
                let _ = sim.execute_checked(command.clone(), &BalanceOracle)?;
            }
            assert!(matches!(
                sim.execute_checked(fault_command.clone(), &BalanceOracle),
                Err(SimError::FaultTriggered { step: 6, .. })
            ));
            assert!(sim.is_crashed());
            assert_eq!(
                sim.execute(fault_command.clone()),
                Err(SimError::SimulatorCrashed)
            );
            Ok(sim.recover()?)
        };

        let first = run_once()?;
        let second = run_once()?;
        assert_eq!(first, second);
        let expected_index = if point == FaultPoint::AfterPersistence {
            5
        } else {
            4
        };
        let expected = baseline_receipts
            .get(expected_index)
            .ok_or(SimError::InvalidConfiguration("missing expected receipt"))?;
        assert_eq!(first.recovered_step, expected.step);
        assert_eq!(first.recovered_state_hash, expected.state_hash);
        assert_eq!(first.recovered_trajectory_hash, expected.trajectory_hash);
    }
    Ok(())
}

#[test]
fn duplicate_and_out_of_order_callbacks_repeat_exactly() -> Result<(), Box<dyn std::error::Error>> {
    let run = || -> Result<CallbackTrace, Box<dyn std::error::Error>> {
        let mut dispatcher = CallbackDispatcher::new(8)?;
        dispatcher.schedule(50, 101, "first")?;
        dispatcher.schedule(50, 102, "second")?;
        dispatcher.schedule(50, 103, "third")?;
        let mut plan = FaultPlan::new();
        plan.schedule(1, FaultPoint::CallbackOutOfOrder)?;
        plan.schedule(1, FaultPoint::CallbackDuplicate)?;
        let mut injector = plan.into_injector();
        let delivered = dispatcher.deliver_due(50, &mut injector, 1)?;
        Ok(delivered
            .into_iter()
            .map(|item| (item.callback_id, item.duplicate, item.reordered))
            .collect())
    };

    let first = run()?;
    let second = run()?;
    assert_eq!(first, second);
    assert_eq!(
        first,
        vec![
            (103, false, true),
            (103, true, true),
            (102, false, true),
            (101, false, true)
        ]
    );
    Ok(())
}

#[test]
fn controlled_clock_and_event_queue_have_stable_order() -> Result<(), Box<dyn std::error::Error>> {
    let mut clock = ControlledClock::new(20);
    let mut queue = EventQueue::new();
    let _ = queue.schedule(20, "first")?;
    let _ = queue.schedule(20, "second")?;
    let _ = queue.schedule(25, "future")?;
    let first_batch = queue.drain_due(&clock, 4);
    assert_eq!(
        first_batch
            .iter()
            .map(|(_, value)| *value)
            .collect::<Vec<_>>(),
        vec!["first", "second"]
    );
    assert_eq!(clock.advance_to(25)?, 25);
    let second_batch = queue.drain_due(&clock, 1);
    assert_eq!(second_batch.len(), 1);
    assert_eq!(
        second_batch.first().map(|(_, value)| *value),
        Some("future")
    );
    Ok(())
}

#[test]
fn thousand_step_run_recovers_from_checkpointed_durable_history(
) -> Result<(), Box<dyn std::error::Error>> {
    let seed = 7_777;
    let commands = generated_commands(seed, 1_000)?;
    let (baseline, baseline_receipts) = execute_all(seed, &commands)?;

    let mut plan = FaultPlan::new();
    plan.schedule(1_000, FaultPoint::AfterPersistence)?;
    let mut sim = simulator(seed, plan)?;
    for command in commands.iter().take(500) {
        let _ = sim.execute_checked(command.clone(), &BalanceOracle)?;
    }
    assert_eq!(sim.journal_len(), 500);
    sim.checkpoint()?;
    assert_eq!(sim.journal_len(), 0);
    assert_eq!(sim.snapshot_step(), 500);

    for command in commands.iter().skip(500).take(499) {
        let _ = sim.execute_checked(command.clone(), &BalanceOracle)?;
    }
    let fault_command = commands
        .get(999)
        .cloned()
        .ok_or(SimError::InvalidConfiguration("missing fault command"))?;
    assert!(matches!(
        sim.execute_checked(fault_command, &BalanceOracle),
        Err(SimError::FaultTriggered {
            step: 1_000,
            point: FaultPoint::AfterPersistence
        })
    ));

    let report = sim.recover()?;
    let expected = baseline_receipts
        .get(999)
        .ok_or(SimError::InvalidConfiguration("missing baseline receipt"))?;
    assert_eq!(report.recovered_step, 1_000);
    assert_eq!(report.replayed_entries, 500);
    assert_eq!(report.recovered_state_hash, expected.state_hash);
    assert_eq!(report.recovered_trajectory_hash, expected.trajectory_hash);
    assert_eq!(sim.state_hash(), baseline.state_hash());
    assert_eq!(sim.trajectory_hash(), baseline.trajectory_hash());
    Ok(())
}
