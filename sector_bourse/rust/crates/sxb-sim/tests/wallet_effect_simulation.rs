//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/tests/wallet_effect_simulation.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   通过公开仿真 API 驱动生产 `WalletEffectSpineV1`，验证宿主动作与补偿一次性请求、候选确认后
//!   单次提交、Failed/Unknown 不伪造副作用、重复/乱序/矛盾回调、提交成功/失败/panic、补偿成功/
//!   失败、崩溃恢复边界以及独立 oracle 对生产 spine 的约束和固定 seed 长序列确定性重放。
//!
//! 边界与不变量：
//!   所有测试只在内存中构造冻结候选、固定逻辑时钟和显式故障计划，不访问文件、系统时间、系统
//!   随机源、游戏、JNI 或 Java；任何业务状态推进都只通过生产 `WalletEffectSpineV1`。
//!
//! 失败语义：
//!   生产拒绝必须保持状态和计数不变；提交失败或 panic 必须进入 `RECOVERY_REQUIRED` 且不可重试；
//!   崩溃边界触发后必须显式恢复，未恢复前普通命令一律 fail closed。
//!
//! 已知风险：
//!   SXB-LIMITATION：测试证明进程内状态机、故障计划和恢复决策的确定性，不证明真实进程崩溃后
//!   的外部持久化日志、宿主钱包 API 或跨线程回调时序。
//!
//! 最近修改：2026-12-20 16:17:21 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use sxb_application::{
    WalletEffectCallbackDispositionV1, WalletEffectCallbackOutcomeV1, WalletEffectDirectionV1,
    WalletEffectErrorCodeV1, WalletEffectKindV1, WalletEffectRequestV1, WalletEffectSpineV1,
    WalletEffectStateV1,
};
use sxb_sim::{
    ControlledClock, HashDigest, Seed, SimError, SplitMix64, TrajectoryHash,
    WalletEffectCallbackResultV1, WalletEffectCommandGeneratorV1, WalletEffectCommitModeV1,
    WalletEffectFaultPlanV1, WalletEffectFaultPointV1, WalletEffectOracleV1,
    WalletEffectSimulationCommandV1, WalletEffectSimulatorV1, WalletEffectStepOutcomeV1,
    WalletEffectStepReceiptV1,
};
use sxb_types::Money;

const BUSINESS_KEY: &str = "wallet-sim-deposit-0001";
const ACCOUNT_ID: &str = "player-wallet";
const AMOUNT_MINOR_UNITS: i64 = 125_000;

#[derive(Clone, Debug, Eq, PartialEq)]
struct SimCapacityV1 {
    amount_minor_units: i64,
}

#[derive(Debug, Eq, PartialEq)]
struct RunSummaryV1 {
    receipts: Vec<WalletEffectStepReceiptV1>,
    state: WalletEffectStateV1,
    state_hash: HashDigest,
    trajectory_hash: TrajectoryHash,
    oracle: WalletEffectOracleV1,
    capacity_commit_attempted: bool,
    capacity_committed: bool,
    compensation_requested: bool,
}

fn prepare_spine(
    attempt_number: u32,
) -> Result<WalletEffectSpineV1<SimCapacityV1>, Box<dyn Error>> {
    let request = WalletEffectRequestV1::new(
        BUSINESS_KEY.to_owned(),
        WalletEffectKindV1::Deposit,
        WalletEffectDirectionV1::DebitWallet,
        attempt_number,
        ACCOUNT_ID.to_owned(),
        Money::from_minor_units(AMOUNT_MINOR_UNITS),
    )?;
    Ok(WalletEffectSpineV1::prepare(
        request,
        SimCapacityV1 {
            amount_minor_units: AMOUNT_MINOR_UNITS,
        },
    )?)
}

fn simulator(
    seed: u64,
    start_clock: u64,
    faults: WalletEffectFaultPlanV1,
) -> Result<WalletEffectSimulatorV1<SimCapacityV1>, Box<dyn Error>> {
    Ok(WalletEffectSimulatorV1::new(
        prepare_spine(1)?,
        Seed::new(seed),
        ControlledClock::new(start_clock),
        faults,
    )?)
}

fn callbacks(outcomes: &[WalletEffectCallbackOutcomeV1]) -> WalletEffectSimulationCommandV1 {
    WalletEffectSimulationCommandV1::DeliverCallbacks {
        outcomes: outcomes.to_vec(),
    }
}

fn step_for_index(index: usize) -> Result<u64, Box<dyn Error>> {
    let index = u64::try_from(index)?;
    Ok(index.checked_add(1).ok_or("step overflow")?)
}

fn require_callback(
    receipt: &WalletEffectStepReceiptV1,
    index: usize,
) -> Result<&sxb_sim::WalletEffectCallbackReceiptV1, Box<dyn Error>> {
    receipt
        .callbacks
        .get(index)
        .ok_or_else(|| "missing callback receipt".into())
}

#[test]
fn confirmed_path_commits_once_and_blocks_second_request_or_compensation(
) -> Result<(), Box<dyn Error>> {
    let mut sim = simulator(101, 10, WalletEffectFaultPlanV1::new())?;

    let attempted = sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    assert_eq!(
        attempted.outcome,
        WalletEffectStepOutcomeV1::HostEffectRequested
    );
    assert_eq!(attempted.before_state, WalletEffectStateV1::Pending);
    assert_eq!(attempted.after_state, WalletEffectStateV1::Requested);
    assert_eq!(sim.oracle().external_wallet_effect_count(), 1);
    assert_eq!(sim.oracle().external_compensation_count(), 0);

    let repeated = sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    assert_eq!(
        repeated.outcome,
        WalletEffectStepOutcomeV1::HostEffectRejected(
            WalletEffectErrorCodeV1::HostEffectAlreadyRequested
        )
    );
    assert_eq!(sim.oracle().external_wallet_effect_count(), 1);

    let confirmed = sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Confirmed]))?;
    assert_eq!(
        confirmed.outcome,
        WalletEffectStepOutcomeV1::CallbacksDelivered
    );
    assert_eq!(confirmed.after_state, WalletEffectStateV1::Confirmed);
    let callback = require_callback(&confirmed, 0)?;
    assert_eq!(callback.result, WalletEffectCallbackResultV1::Applied);
    assert!(!callback.duplicate_delivery);
    assert_eq!(sim.oracle().confirmed_callback_count(), 1);

    let committed = sim.execute(WalletEffectSimulationCommandV1::CommitCapacity(
        WalletEffectCommitModeV1::Success,
    ))?;
    assert_eq!(
        committed.outcome,
        WalletEffectStepOutcomeV1::CapacityCommitted
    );
    assert_eq!(committed.after_state, WalletEffectStateV1::Confirmed);
    assert!(sim.spine().capacity_commit_attempted());
    assert!(sim.spine().capacity_committed());
    assert!(sim.spine().frozen_candidate().is_none());
    assert_eq!(sim.oracle().capacity_commit_attempt_count(), 1);
    assert_eq!(sim.oracle().capacity_commit_success_count(), 1);

    let repeated_commit = sim.execute(WalletEffectSimulationCommandV1::CommitCapacity(
        WalletEffectCommitModeV1::Success,
    ))?;
    assert_eq!(
        repeated_commit.outcome,
        WalletEffectStepOutcomeV1::CapacityCommitRejected(
            WalletEffectErrorCodeV1::CapacityAlreadyCommitted
        )
    );
    assert_eq!(sim.oracle().capacity_commit_attempt_count(), 1);
    assert_eq!(sim.oracle().capacity_commit_success_count(), 1);

    let compensation = sim.execute(WalletEffectSimulationCommandV1::RequestCompensation)?;
    assert_eq!(
        compensation.outcome,
        WalletEffectStepOutcomeV1::CompensationRejected(
            WalletEffectErrorCodeV1::CompensationNotAllowed
        )
    );
    assert_eq!(sim.oracle().external_compensation_count(), 0);
    sim.oracle().verify_spine(sim.spine())?;
    Ok(())
}

#[test]
fn explicit_failure_does_not_fabricate_commit_or_compensation_and_conflict_locks_restart(
) -> Result<(), Box<dyn Error>> {
    let mut sim = simulator(102, 20, WalletEffectFaultPlanV1::new())?;
    let _ = sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;

    let failed = sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Failed]))?;
    assert_eq!(failed.after_state, WalletEffectStateV1::Failed);
    assert_eq!(
        require_callback(&failed, 0)?.result,
        WalletEffectCallbackResultV1::Applied
    );
    assert_eq!(sim.oracle().failed_callback_count(), 1);
    assert_eq!(sim.oracle().external_compensation_count(), 0);
    assert_eq!(sim.oracle().capacity_commit_attempt_count(), 0);

    let rejected_commit = sim.execute(WalletEffectSimulationCommandV1::CommitCapacity(
        WalletEffectCommitModeV1::Success,
    ))?;
    assert_eq!(
        rejected_commit.outcome,
        WalletEffectStepOutcomeV1::CapacityCommitRejected(
            WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
        )
    );
    assert_eq!(sim.oracle().capacity_commit_attempt_count(), 0);

    let rejected_compensation =
        sim.execute(WalletEffectSimulationCommandV1::RequestCompensation)?;
    assert_eq!(
        rejected_compensation.outcome,
        WalletEffectStepOutcomeV1::CompensationRejected(WalletEffectErrorCodeV1::InvalidTransition)
    );
    assert_eq!(sim.oracle().external_compensation_count(), 0);

    let contradictory = sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Compensated]))?;
    assert_eq!(
        require_callback(&contradictory, 0)?.result,
        WalletEffectCallbackResultV1::Applied
    );
    assert_eq!(
        contradictory.after_state,
        WalletEffectStateV1::RecoveryRequired
    );
    assert_eq!(sim.oracle().compensated_callback_count(), 1);
    assert_eq!(sim.oracle().external_compensation_count(), 0);
    assert_eq!(sim.oracle().capacity_commit_attempt_count(), 0);

    let restart = sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    assert_eq!(
        restart.outcome,
        WalletEffectStepOutcomeV1::HostEffectRejected(WalletEffectErrorCodeV1::InvalidTransition)
    );
    assert_eq!(sim.oracle().external_wallet_effect_count(), 1);
    sim.oracle().verify_spine(sim.spine())?;
    Ok(())
}

#[test]
fn unknown_result_enters_recovery_lock_and_requires_explicit_compensation(
) -> Result<(), Box<dyn Error>> {
    let mut sim = simulator(103, 30, WalletEffectFaultPlanV1::new())?;
    let _ = sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;

    let unknown = sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Unknown]))?;
    assert_eq!(unknown.after_state, WalletEffectStateV1::RecoveryRequired);
    assert_eq!(
        require_callback(&unknown, 0)?.result,
        WalletEffectCallbackResultV1::Applied
    );
    assert_eq!(sim.oracle().unknown_result_count(), 1);
    assert_eq!(sim.oracle().external_compensation_count(), 0);
    assert_eq!(sim.oracle().capacity_commit_attempt_count(), 0);
    assert!(sim.spine().frozen_candidate().is_some());

    let restart = sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    assert_eq!(
        restart.outcome,
        WalletEffectStepOutcomeV1::HostEffectRejected(WalletEffectErrorCodeV1::InvalidTransition)
    );
    let blocked_commit = sim.execute(WalletEffectSimulationCommandV1::CommitCapacity(
        WalletEffectCommitModeV1::Success,
    ))?;
    assert_eq!(
        blocked_commit.outcome,
        WalletEffectStepOutcomeV1::CapacityCommitRejected(
            WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
        )
    );
    assert_eq!(sim.oracle().capacity_commit_attempt_count(), 0);

    let compensation = sim.execute(WalletEffectSimulationCommandV1::RequestCompensation)?;
    assert_eq!(
        compensation.outcome,
        WalletEffectStepOutcomeV1::CompensationRequested
    );
    assert_eq!(
        compensation.after_state,
        WalletEffectStateV1::CompensationRequested
    );
    let compensation_id = compensation
        .compensation_id
        .as_deref()
        .ok_or("missing compensation id")?;
    let compensation_token = compensation
        .compensation_token
        .as_deref()
        .ok_or("missing compensation token")?;
    assert!(compensation_id.starts_with("wallet-comp-v1-"));
    assert!(compensation_token.starts_with("wallet-comp-idem-v1-"));
    assert_eq!(sim.oracle().external_compensation_count(), 1);

    let compensated = sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Compensated]))?;
    assert_eq!(compensated.after_state, WalletEffectStateV1::Compensated);
    assert_eq!(
        require_callback(&compensated, 0)?.result,
        WalletEffectCallbackResultV1::Applied
    );
    assert!(sim.spine().frozen_candidate().is_none());
    assert_eq!(sim.oracle().compensated_callback_count(), 1);
    assert_eq!(sim.oracle().external_compensation_count(), 1);

    let repeated_compensation =
        sim.execute(WalletEffectSimulationCommandV1::RequestCompensation)?;
    assert_eq!(
        repeated_compensation.outcome,
        WalletEffectStepOutcomeV1::CompensationRejected(
            WalletEffectErrorCodeV1::CompensationAlreadyRequested
        )
    );
    assert_eq!(sim.oracle().external_compensation_count(), 1);
    sim.oracle().verify_spine(sim.spine())?;
    Ok(())
}

#[test]
fn compensation_failure_stays_locked_without_duplicate_dispatch() -> Result<(), Box<dyn Error>> {
    let mut sim = simulator(104, 40, WalletEffectFaultPlanV1::new())?;
    let _ = sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    let _ = sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Confirmed]))?;

    let requested = sim.execute(WalletEffectSimulationCommandV1::RequestCompensation)?;
    assert_eq!(
        requested.outcome,
        WalletEffectStepOutcomeV1::CompensationRequested
    );
    assert_eq!(sim.oracle().external_compensation_count(), 1);

    let duplicate = sim.execute(WalletEffectSimulationCommandV1::RequestCompensation)?;
    assert_eq!(
        duplicate.outcome,
        WalletEffectStepOutcomeV1::CompensationRejected(
            WalletEffectErrorCodeV1::CompensationAlreadyRequested
        )
    );
    assert_eq!(sim.oracle().external_compensation_count(), 1);

    let failed = sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Failed]))?;
    assert_eq!(failed.after_state, WalletEffectStateV1::RecoveryRequired);
    assert!(sim.spine().compensation_requested());

    let blocked_compensation = sim.execute(WalletEffectSimulationCommandV1::RequestCompensation)?;
    assert_eq!(
        blocked_compensation.outcome,
        WalletEffectStepOutcomeV1::CompensationRejected(
            WalletEffectErrorCodeV1::CompensationAlreadyRequested
        )
    );
    let blocked_restart = sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    assert_eq!(
        blocked_restart.outcome,
        WalletEffectStepOutcomeV1::HostEffectRejected(WalletEffectErrorCodeV1::InvalidTransition)
    );
    let blocked_commit = sim.execute(WalletEffectSimulationCommandV1::CommitCapacity(
        WalletEffectCommitModeV1::Success,
    ))?;
    assert_eq!(
        blocked_commit.outcome,
        WalletEffectStepOutcomeV1::CapacityCommitRejected(
            WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
        )
    );
    assert_eq!(sim.oracle().external_compensation_count(), 1);
    assert_eq!(sim.oracle().capacity_commit_attempt_count(), 0);
    sim.oracle().verify_spine(sim.spine())?;
    Ok(())
}

#[test]
fn duplicate_and_out_of_order_callbacks_follow_fault_plan_and_expose_conflicts(
) -> Result<(), Box<dyn Error>> {
    let mut duplicate_plan = WalletEffectFaultPlanV1::new();
    duplicate_plan.schedule(2, WalletEffectFaultPointV1::CallbackDuplicate)?;
    let mut duplicate_sim = simulator(105, 50, duplicate_plan)?;
    let _ = duplicate_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    let duplicated =
        duplicate_sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Confirmed]))?;
    assert_eq!(duplicated.callbacks.len(), 2);
    let first = require_callback(&duplicated, 0)?;
    let second = require_callback(&duplicated, 1)?;
    assert_eq!(first.result, WalletEffectCallbackResultV1::Applied);
    assert!(!first.duplicate_delivery);
    assert_eq!(
        second.result,
        WalletEffectCallbackResultV1::DuplicateIgnored
    );
    assert!(second.duplicate_delivery);
    assert_eq!(first.callback_id, second.callback_id);
    assert_eq!(duplicate_sim.oracle().duplicate_delivery_count(), 1);
    assert_eq!(duplicate_sim.oracle().duplicate_callback_count(), 1);
    assert_eq!(duplicated.after_state, WalletEffectStateV1::Confirmed);

    let mut reorder_plan = WalletEffectFaultPlanV1::new();
    reorder_plan.schedule(2, WalletEffectFaultPointV1::CallbackOutOfOrder)?;
    let mut reorder_sim = simulator(106, 60, reorder_plan)?;
    let _ = reorder_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    let reordered = reorder_sim.execute(callbacks(&[
        WalletEffectCallbackOutcomeV1::Failed,
        WalletEffectCallbackOutcomeV1::Compensated,
    ]))?;
    assert_eq!(reordered.callbacks.len(), 2);
    let first_reordered = require_callback(&reordered, 0)?;
    let second_reordered = require_callback(&reordered, 1)?;
    assert_eq!(
        first_reordered.outcome,
        WalletEffectCallbackOutcomeV1::Compensated
    );
    assert_eq!(
        first_reordered.result,
        WalletEffectCallbackResultV1::Applied
    );
    assert!(first_reordered.reordered_delivery);
    assert_eq!(
        second_reordered.outcome,
        WalletEffectCallbackOutcomeV1::Failed
    );
    assert_eq!(
        second_reordered.result,
        WalletEffectCallbackResultV1::DuplicateIgnored
    );
    assert!(second_reordered.reordered_delivery);
    assert_eq!(reordered.after_state, WalletEffectStateV1::RecoveryRequired);
    assert!(reorder_sim.spine().frozen_candidate().is_some());
    assert_eq!(reorder_sim.oracle().reordered_delivery_count(), 2);
    assert_eq!(reorder_sim.oracle().contradictory_callback_count(), 0);
    assert_eq!(reorder_sim.oracle().compensated_callback_count(), 1);
    assert_eq!(reorder_sim.oracle().external_compensation_count(), 0);
    reorder_sim.oracle().verify_spine(reorder_sim.spine())?;
    Ok(())
}

#[test]
fn capacity_commit_failure_and_panic_enter_recovery_lock_without_retry(
) -> Result<(), Box<dyn Error>> {
    let cases = [
        (
            WalletEffectCommitModeV1::Failure,
            WalletEffectStepOutcomeV1::CapacityCommitFailed,
        ),
        (
            WalletEffectCommitModeV1::Panic,
            WalletEffectStepOutcomeV1::CapacityCommitPanicked,
        ),
    ];
    for (mode, expected_outcome) in cases {
        let mut sim = simulator(107, 70, WalletEffectFaultPlanV1::new())?;
        let _ = sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
        let _ = sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Confirmed]))?;

        let failed = sim.execute(WalletEffectSimulationCommandV1::CommitCapacity(mode))?;
        assert_eq!(failed.outcome, expected_outcome);
        assert_eq!(failed.after_state, WalletEffectStateV1::RecoveryRequired);
        assert!(sim.spine().capacity_commit_attempted());
        assert!(!sim.spine().capacity_committed());
        assert!(sim.spine().frozen_candidate().is_none());
        assert_eq!(sim.oracle().capacity_commit_attempt_count(), 1);
        assert_eq!(sim.oracle().capacity_commit_success_count(), 0);

        let retry = sim.execute(WalletEffectSimulationCommandV1::CommitCapacity(
            WalletEffectCommitModeV1::Success,
        ))?;
        assert_eq!(
            retry.outcome,
            WalletEffectStepOutcomeV1::CapacityCommitRejected(
                WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
            )
        );
        assert_eq!(sim.oracle().capacity_commit_attempt_count(), 1);
        assert_eq!(sim.oracle().capacity_commit_success_count(), 0);

        let restart = sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
        assert_eq!(
            restart.outcome,
            WalletEffectStepOutcomeV1::HostEffectRejected(
                WalletEffectErrorCodeV1::InvalidTransition
            )
        );
        assert_eq!(sim.oracle().external_wallet_effect_count(), 1);
        sim.oracle().verify_spine(sim.spine())?;
    }
    Ok(())
}

#[test]
fn host_effect_crashes_block_execution_and_recover_fail_closed() -> Result<(), Box<dyn Error>> {
    let mut before_plan = WalletEffectFaultPlanV1::new();
    before_plan.schedule(1, WalletEffectFaultPointV1::BeforeHostEffect)?;
    let mut before_sim = simulator(108, 80, before_plan)?;
    let before = before_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    assert_eq!(before.outcome, WalletEffectStepOutcomeV1::NotApplied);
    assert_eq!(before.after_state, WalletEffectStateV1::Pending);
    assert_eq!(
        before.crash.map(|item| item.point),
        Some(WalletEffectFaultPointV1::BeforeHostEffect)
    );
    assert_eq!(before_sim.oracle().external_wallet_effect_count(), 0);
    assert!(matches!(
        before_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect),
        Err(SimError::SimulatorCrashed)
    ));
    assert!(matches!(
        before_sim.advance_clock(1),
        Err(SimError::SimulatorCrashed)
    ));
    let recovered_before = before_sim.execute(WalletEffectSimulationCommandV1::RecoverFromCrash)?;
    assert_eq!(
        recovered_before.outcome,
        WalletEffectStepOutcomeV1::Recovered {
            unknown_recorded: false
        }
    );
    assert!(recovered_before.recovered_crash.is_some());
    assert_eq!(recovered_before.after_state, WalletEffectStateV1::Pending);
    let after_recovery = before_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    assert_eq!(
        after_recovery.outcome,
        WalletEffectStepOutcomeV1::HostEffectRequested
    );
    assert_eq!(before_sim.oracle().external_wallet_effect_count(), 1);

    let mut after_plan = WalletEffectFaultPlanV1::new();
    after_plan.schedule(1, WalletEffectFaultPointV1::AfterHostEffect)?;
    let mut after_sim = simulator(109, 90, after_plan)?;
    let after = after_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    assert_eq!(
        after.outcome,
        WalletEffectStepOutcomeV1::HostEffectRequested
    );
    assert_eq!(after.after_state, WalletEffectStateV1::Requested);
    assert_eq!(
        after.crash.map(|item| item.point),
        Some(WalletEffectFaultPointV1::AfterHostEffect)
    );
    assert_eq!(after_sim.oracle().external_wallet_effect_count(), 1);

    let recovered_after = after_sim.execute(WalletEffectSimulationCommandV1::RecoverFromCrash)?;
    assert_eq!(
        recovered_after.outcome,
        WalletEffectStepOutcomeV1::Recovered {
            unknown_recorded: true
        }
    );
    assert_eq!(
        recovered_after.after_state,
        WalletEffectStateV1::RecoveryRequired
    );
    assert_eq!(after_sim.oracle().unknown_result_count(), 1);
    assert_eq!(after_sim.oracle().external_wallet_effect_count(), 1);

    let restart = after_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    assert_eq!(
        restart.outcome,
        WalletEffectStepOutcomeV1::HostEffectRejected(WalletEffectErrorCodeV1::InvalidTransition)
    );
    assert_eq!(after_sim.oracle().external_wallet_effect_count(), 1);
    after_sim.oracle().verify_spine(after_sim.spine())?;
    Ok(())
}

#[test]
fn callback_and_commit_crashes_preserve_only_explicit_production_outcomes(
) -> Result<(), Box<dyn Error>> {
    let mut callback_plan = WalletEffectFaultPlanV1::new();
    callback_plan.schedule(2, WalletEffectFaultPointV1::AfterCallbacks)?;
    let mut callback_sim = simulator(110, 100, callback_plan)?;
    let _ = callback_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    let confirmed = callback_sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Confirmed]))?;
    assert_eq!(
        confirmed.outcome,
        WalletEffectStepOutcomeV1::CallbacksDelivered
    );
    assert_eq!(confirmed.after_state, WalletEffectStateV1::Confirmed);
    assert!(confirmed.crash.is_some());
    let recovered_callback =
        callback_sim.execute(WalletEffectSimulationCommandV1::RecoverFromCrash)?;
    assert_eq!(
        recovered_callback.outcome,
        WalletEffectStepOutcomeV1::Recovered {
            unknown_recorded: false
        }
    );
    assert_eq!(
        recovered_callback.after_state,
        WalletEffectStateV1::Confirmed
    );
    let committed = callback_sim.execute(WalletEffectSimulationCommandV1::CommitCapacity(
        WalletEffectCommitModeV1::Success,
    ))?;
    assert_eq!(
        committed.outcome,
        WalletEffectStepOutcomeV1::CapacityCommitted
    );
    assert_eq!(callback_sim.oracle().capacity_commit_success_count(), 1);

    let mut before_commit_plan = WalletEffectFaultPlanV1::new();
    before_commit_plan.schedule(3, WalletEffectFaultPointV1::BeforeCapacityCommit)?;
    let mut before_commit_sim = simulator(111, 110, before_commit_plan)?;
    let _ = before_commit_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    let _ = before_commit_sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Confirmed]))?;
    let before_commit = before_commit_sim.execute(
        WalletEffectSimulationCommandV1::CommitCapacity(WalletEffectCommitModeV1::Failure),
    )?;
    assert_eq!(before_commit.outcome, WalletEffectStepOutcomeV1::NotApplied);
    assert_eq!(before_commit.after_state, WalletEffectStateV1::Confirmed);
    assert!(!before_commit_sim.spine().capacity_commit_attempted());
    let recovered_before_commit =
        before_commit_sim.execute(WalletEffectSimulationCommandV1::RecoverFromCrash)?;
    assert_eq!(
        recovered_before_commit.outcome,
        WalletEffectStepOutcomeV1::Recovered {
            unknown_recorded: false
        }
    );
    let committed_after_recovery = before_commit_sim.execute(
        WalletEffectSimulationCommandV1::CommitCapacity(WalletEffectCommitModeV1::Success),
    )?;
    assert_eq!(
        committed_after_recovery.outcome,
        WalletEffectStepOutcomeV1::CapacityCommitted
    );

    let mut after_commit_plan = WalletEffectFaultPlanV1::new();
    after_commit_plan.schedule(3, WalletEffectFaultPointV1::AfterCapacityCommit)?;
    let mut after_commit_sim = simulator(112, 120, after_commit_plan)?;
    let _ = after_commit_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    let _ = after_commit_sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Confirmed]))?;
    let after_commit = after_commit_sim.execute(
        WalletEffectSimulationCommandV1::CommitCapacity(WalletEffectCommitModeV1::Failure),
    )?;
    assert_eq!(
        after_commit.outcome,
        WalletEffectStepOutcomeV1::CapacityCommitFailed
    );
    assert_eq!(
        after_commit.after_state,
        WalletEffectStateV1::RecoveryRequired
    );
    assert!(after_commit.crash.is_some());
    assert!(after_commit_sim.spine().capacity_commit_attempted());
    assert!(!after_commit_sim.spine().capacity_committed());
    let recovered_after_commit =
        after_commit_sim.execute(WalletEffectSimulationCommandV1::RecoverFromCrash)?;
    assert_eq!(
        recovered_after_commit.outcome,
        WalletEffectStepOutcomeV1::Recovered {
            unknown_recorded: false
        }
    );
    assert_eq!(
        recovered_after_commit.after_state,
        WalletEffectStateV1::RecoveryRequired
    );
    let retry = after_commit_sim.execute(WalletEffectSimulationCommandV1::CommitCapacity(
        WalletEffectCommitModeV1::Success,
    ))?;
    assert_eq!(
        retry.outcome,
        WalletEffectStepOutcomeV1::CapacityCommitRejected(
            WalletEffectErrorCodeV1::CapacityCommitNotConfirmed
        )
    );
    assert_eq!(after_commit_sim.oracle().capacity_commit_attempt_count(), 1);
    assert_eq!(after_commit_sim.oracle().capacity_commit_success_count(), 0);
    after_commit_sim
        .oracle()
        .verify_spine(after_commit_sim.spine())?;
    Ok(())
}

#[test]
fn compensation_and_unknown_crashes_block_until_explicit_recovery() -> Result<(), Box<dyn Error>> {
    let mut after_compensation_plan = WalletEffectFaultPlanV1::new();
    after_compensation_plan.schedule(3, WalletEffectFaultPointV1::AfterCompensation)?;
    let mut after_compensation_sim = simulator(113, 130, after_compensation_plan)?;
    let _ = after_compensation_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    let _ =
        after_compensation_sim.execute(callbacks(&[WalletEffectCallbackOutcomeV1::Confirmed]))?;
    let requested =
        after_compensation_sim.execute(WalletEffectSimulationCommandV1::RequestCompensation)?;
    assert_eq!(
        requested.outcome,
        WalletEffectStepOutcomeV1::CompensationRequested
    );
    assert_eq!(
        requested.after_state,
        WalletEffectStateV1::CompensationRequested
    );
    assert!(requested.crash.is_some());
    assert_eq!(
        after_compensation_sim
            .oracle()
            .external_compensation_count(),
        1
    );
    let recovered =
        after_compensation_sim.execute(WalletEffectSimulationCommandV1::RecoverFromCrash)?;
    assert_eq!(
        recovered.outcome,
        WalletEffectStepOutcomeV1::Recovered {
            unknown_recorded: true
        }
    );
    assert_eq!(recovered.after_state, WalletEffectStateV1::RecoveryRequired);
    let duplicate =
        after_compensation_sim.execute(WalletEffectSimulationCommandV1::RequestCompensation)?;
    assert_eq!(
        duplicate.outcome,
        WalletEffectStepOutcomeV1::CompensationRejected(
            WalletEffectErrorCodeV1::CompensationAlreadyRequested
        )
    );
    assert_eq!(
        after_compensation_sim
            .oracle()
            .external_compensation_count(),
        1
    );

    let mut before_unknown_plan = WalletEffectFaultPlanV1::new();
    before_unknown_plan.schedule(2, WalletEffectFaultPointV1::BeforeUnknownResult)?;
    let mut before_unknown_sim = simulator(114, 140, before_unknown_plan)?;
    let _ = before_unknown_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    let before_unknown =
        before_unknown_sim.execute(WalletEffectSimulationCommandV1::MarkResultUnknown)?;
    assert_eq!(
        before_unknown.outcome,
        WalletEffectStepOutcomeV1::NotApplied
    );
    assert_eq!(before_unknown.after_state, WalletEffectStateV1::Requested);
    let recovered_unknown =
        before_unknown_sim.execute(WalletEffectSimulationCommandV1::RecoverFromCrash)?;
    assert_eq!(
        recovered_unknown.outcome,
        WalletEffectStepOutcomeV1::Recovered {
            unknown_recorded: true
        }
    );
    assert_eq!(
        recovered_unknown.after_state,
        WalletEffectStateV1::RecoveryRequired
    );

    let mut after_unknown_plan = WalletEffectFaultPlanV1::new();
    after_unknown_plan.schedule(2, WalletEffectFaultPointV1::AfterUnknownResult)?;
    let mut after_unknown_sim = simulator(115, 150, after_unknown_plan)?;
    let _ = after_unknown_sim.execute(WalletEffectSimulationCommandV1::RequestHostEffect)?;
    let after_unknown =
        after_unknown_sim.execute(WalletEffectSimulationCommandV1::MarkResultUnknown)?;
    assert_eq!(
        after_unknown.outcome,
        WalletEffectStepOutcomeV1::UnknownMarked(WalletEffectCallbackDispositionV1::Applied)
    );
    assert_eq!(
        after_unknown.after_state,
        WalletEffectStateV1::RecoveryRequired
    );
    assert!(after_unknown.crash.is_some());
    let recovered = after_unknown_sim.execute(WalletEffectSimulationCommandV1::RecoverFromCrash)?;
    assert_eq!(
        recovered.outcome,
        WalletEffectStepOutcomeV1::Recovered {
            unknown_recorded: false
        }
    );
    assert_eq!(recovered.after_state, WalletEffectStateV1::RecoveryRequired);
    before_unknown_sim
        .oracle()
        .verify_spine(before_unknown_sim.spine())?;
    after_unknown_sim
        .oracle()
        .verify_spine(after_unknown_sim.spine())?;
    Ok(())
}

#[test]
fn oracle_detects_unreported_external_action_without_rederiving_identity(
) -> Result<(), Box<dyn Error>> {
    let mut spine = prepare_spine(1)?;
    let oracle = WalletEffectOracleV1::new(&spine);
    oracle.verify_spine(&spine)?;
    assert_eq!(oracle.operation_id(), spine.effect().operation_id());
    assert_eq!(
        oracle.idempotency_token(),
        spine.effect().idempotency_token()
    );

    let _dispatch = spine.begin_host_effect_once()?;
    let violation = oracle
        .verify_spine(&spine)
        .err()
        .ok_or("oracle accepted an unreported host effect")?;
    assert_eq!(violation.code(), "wallet_effect_host_request_mismatch");
    Ok(())
}

#[test]
fn fixed_seed_clock_and_fault_plan_replay_many_sequences_identically() -> Result<(), Box<dyn Error>>
{
    let generator = WalletEffectCommandGeneratorV1::new(Seed::new(0x7a11_ef00));
    let sample = generator.generate(64)?;
    for index in [0_usize, 7, 31, 63] {
        let sequence = u64::try_from(index)?;
        assert_eq!(generator.command_at(sequence)?, sample[index]);
    }

    let mut baseline_trajectory = None;
    for seed in 0_u64..16 {
        let script = WalletEffectCommandGeneratorV1::new(Seed::new(seed)).generate(512)?;
        let plan = fault_plan_for_script(seed, &script)?;
        assert!(
            plan.len() >= 6,
            "generator did not produce required fault targets"
        );

        let first = run_script(seed, &script, plan.clone())?;
        let second = run_script(seed, &script, plan)?;
        assert_eq!(first, second);
        assert!(first.receipts.len() >= script.len());
        assert!(first.receipts.iter().all(|receipt| receipt.step > 0));
        assert_eq!(
            first
                .receipts
                .iter()
                .filter(|receipt| receipt.crash.is_some())
                .count(),
            first
                .receipts
                .iter()
                .filter(|receipt| receipt.recovered_crash.is_some())
                .count()
        );
        assert!(first.oracle.external_wallet_effect_count() <= 1);
        assert!(first.oracle.external_compensation_count() <= 1);
        assert!(first.oracle.capacity_commit_attempt_count() <= 1);
        assert!(first.oracle.capacity_commit_success_count() <= 1);

        if let Some(baseline) = baseline_trajectory {
            assert_ne!(first.trajectory_hash, baseline);
        } else {
            baseline_trajectory = Some(first.trajectory_hash);
        }
    }
    Ok(())
}

// 固定 seed 与受控时钟下，重复/乱序回调及后续随机命令必须产生完全一致的回执和摘要。
#[test]
fn fixed_seed_clock_random_wallet_callback_sequences_replay_deterministically(
) -> Result<(), Box<dyn Error>> {
    let seeds = [
        0x1a2b_3c4d_0001_u64,
        0x1a2b_3c4d_0002,
        0x1a2b_3c4d_0003,
        0x1a2b_3c4d_0004,
        0x1a2b_3c4d_0005,
        0x1a2b_3c4d_0006,
        0x1a2b_3c4d_0007,
        0x1a2b_3c4d_0008,
    ];
    let mut trajectory_hashes = Vec::with_capacity(seeds.len());
    for seed in seeds {
        let first = run_callback_property_sequence(seed)?;
        let replay = run_callback_property_sequence(seed)?;
        assert_eq!(first, replay);
        assert_eq!(first.receipts.len(), 48);
        assert!(first.oracle.external_wallet_effect_count() <= 1);
        assert!(first.oracle.external_compensation_count() <= 1);
        assert!(first.oracle.capacity_commit_attempt_count() <= 1);
        assert!(
            first.oracle.capacity_commit_success_count()
                <= first.oracle.capacity_commit_attempt_count()
        );
        assert_eq!(first.oracle.duplicate_delivery_count(), 1);
        assert_eq!(first.oracle.reordered_delivery_count(), 3);
        assert_ne!(first.state_hash, HashDigest::ZERO);
        assert!(!trajectory_hashes.contains(&first.trajectory_hash));
        trajectory_hashes.push(first.trajectory_hash);
    }
    Ok(())
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct CallbackPropertyRunV1 {
    receipts: Vec<WalletEffectStepReceiptV1>,
    state: WalletEffectStateV1,
    state_hash: HashDigest,
    trajectory_hash: TrajectoryHash,
    oracle: WalletEffectOracleV1,
}

fn run_callback_property_sequence(seed: u64) -> Result<CallbackPropertyRunV1, Box<dyn Error>> {
    let commands = callback_property_commands(seed)?;
    let mut faults = WalletEffectFaultPlanV1::new();
    faults.schedule(2, WalletEffectFaultPointV1::CallbackOutOfOrder)?;
    faults.schedule(2, WalletEffectFaultPointV1::CallbackDuplicate)?;

    let start_clock = seed
        .checked_rem(4_096)
        .ok_or("fixed clock remainder overflow")?;
    let mut sim = simulator(seed ^ 0x5a17_0c1a_c0de_0001, start_clock, faults)?;
    let mut logical_clock = start_clock;
    let mut receipts = Vec::with_capacity(commands.len());
    for (index, command) in commands.into_iter().enumerate() {
        let index_u64 = u64::try_from(index)?;
        let delta = index_u64
            .checked_rem(5)
            .ok_or("clock delta remainder overflow")?
            .checked_add(1)
            .ok_or("clock delta overflow")?;
        logical_clock = logical_clock
            .checked_add(delta)
            .ok_or("logical clock overflow")?;
        assert_eq!(sim.advance_clock(delta)?, logical_clock);

        let receipt = sim.execute(command)?;
        assert_eq!(
            receipt.step,
            index_u64.checked_add(1).ok_or("receipt step overflow")?
        );
        assert_eq!(receipt.clock_now, logical_clock);
        assert!(receipt.crash.is_none());
        sim.oracle().verify_spine(sim.spine())?;
        receipts.push(receipt);
    }
    Ok(CallbackPropertyRunV1 {
        receipts,
        state: sim.state(),
        state_hash: sim.state_hash(),
        trajectory_hash: sim.trajectory_hash(),
        oracle: sim.oracle().clone(),
    })
}

fn callback_property_commands(
    seed: u64,
) -> Result<Vec<WalletEffectSimulationCommandV1>, Box<dyn Error>> {
    let mut rng = SplitMix64::from_seed(Seed::new(seed ^ 0xc011_bacc_7000_0001));
    let mut commands = Vec::with_capacity(48);
    commands.push(WalletEffectSimulationCommandV1::RequestHostEffect);

    let first_tag = rng.next_bounded(4)?;
    let offset = rng
        .next_bounded(3)?
        .checked_add(1)
        .ok_or("callback outcome offset overflow")?;
    let second_tag = first_tag
        .checked_add(offset)
        .ok_or("callback outcome tag overflow")?
        .checked_rem(4)
        .ok_or("callback outcome remainder overflow")?;
    commands.push(WalletEffectSimulationCommandV1::DeliverCallbacks {
        outcomes: vec![
            callback_property_outcome(first_tag)?,
            callback_property_outcome(second_tag)?,
        ],
    });

    for _ in 2..48 {
        let command = match rng.next_bounded(6)? {
            0 => WalletEffectSimulationCommandV1::RequestHostEffect,
            1 => WalletEffectSimulationCommandV1::RequestCompensation,
            2 => WalletEffectSimulationCommandV1::CommitCapacity(if rng.next_bounded(2)? == 0 {
                WalletEffectCommitModeV1::Success
            } else {
                WalletEffectCommitModeV1::Failure
            }),
            3 => WalletEffectSimulationCommandV1::MarkResultUnknown,
            _ => {
                let count = usize::try_from(
                    rng.next_bounded(3)?
                        .checked_add(1)
                        .ok_or("callback batch count overflow")?,
                )?;
                let mut outcomes = Vec::with_capacity(count);
                for _ in 0..count {
                    outcomes.push(callback_property_outcome(rng.next_bounded(4)?)?);
                }
                WalletEffectSimulationCommandV1::DeliverCallbacks { outcomes }
            }
        };
        commands.push(command);
    }
    Ok(commands)
}

fn callback_property_outcome(tag: u64) -> Result<WalletEffectCallbackOutcomeV1, Box<dyn Error>> {
    match tag {
        0 => Ok(WalletEffectCallbackOutcomeV1::Confirmed),
        1 => Ok(WalletEffectCallbackOutcomeV1::Failed),
        2 => Ok(WalletEffectCallbackOutcomeV1::Unknown),
        3 => Ok(WalletEffectCallbackOutcomeV1::Compensated),
        _ => Err("callback outcome tag out of range".into()),
    }
}

fn fault_plan_for_script(
    seed: u64,
    script: &[WalletEffectSimulationCommandV1],
) -> Result<WalletEffectFaultPlanV1, Box<dyn Error>> {
    let mut plan = WalletEffectFaultPlanV1::new();
    let mut host_points = 0_u8;
    let mut single_callback_scheduled = false;
    let mut paired_callback_scheduled = false;
    let mut commit_scheduled = false;
    let mut compensation_scheduled = false;
    let mut unknown_scheduled = false;
    let mut inserted_recovery_steps = 0_u64;

    for (index, command) in script.iter().enumerate() {
        let step = step_for_index(index)?
            .checked_add(inserted_recovery_steps)
            .ok_or("fault plan step overflow")?;
        let mut crash_scheduled = false;
        match command {
            WalletEffectSimulationCommandV1::RequestHostEffect => {
                if host_points == 0 {
                    let point = if seed.checked_rem(2) == Some(0) {
                        WalletEffectFaultPointV1::BeforeHostEffect
                    } else {
                        WalletEffectFaultPointV1::AfterHostEffect
                    };
                    plan.schedule(step, point)?;
                    host_points = 1;
                    crash_scheduled = true;
                } else if host_points == 1 {
                    let point = if seed.checked_rem(2) == Some(0) {
                        WalletEffectFaultPointV1::AfterHostEffect
                    } else {
                        WalletEffectFaultPointV1::BeforeHostEffect
                    };
                    plan.schedule(step, point)?;
                    host_points = 2;
                    crash_scheduled = true;
                }
            }
            WalletEffectSimulationCommandV1::DeliverCallbacks { outcomes } => {
                if outcomes.len() == 1 && !single_callback_scheduled {
                    plan.schedule(step, WalletEffectFaultPointV1::CallbackDuplicate)?;
                    single_callback_scheduled = true;
                } else if outcomes.len() > 1 && !paired_callback_scheduled {
                    plan.schedule(step, WalletEffectFaultPointV1::CallbackOutOfOrder)?;
                    paired_callback_scheduled = true;
                }
            }
            WalletEffectSimulationCommandV1::CommitCapacity(_) if !commit_scheduled => {
                plan.schedule(step, WalletEffectFaultPointV1::AfterCapacityCommit)?;
                commit_scheduled = true;
                crash_scheduled = true;
            }
            WalletEffectSimulationCommandV1::RequestCompensation if !compensation_scheduled => {
                plan.schedule(step, WalletEffectFaultPointV1::AfterCompensation)?;
                compensation_scheduled = true;
                crash_scheduled = true;
            }
            WalletEffectSimulationCommandV1::MarkResultUnknown if !unknown_scheduled => {
                let point = if seed.checked_rem(2) == Some(0) {
                    WalletEffectFaultPointV1::BeforeUnknownResult
                } else {
                    WalletEffectFaultPointV1::AfterUnknownResult
                };
                plan.schedule(step, point)?;
                unknown_scheduled = true;
                crash_scheduled = true;
            }
            _ => {}
        }
        if crash_scheduled {
            inserted_recovery_steps = inserted_recovery_steps
                .checked_add(1)
                .ok_or("inserted recovery step overflow")?;
        }
    }
    Ok(plan)
}

fn run_script(
    seed: u64,
    script: &[WalletEffectSimulationCommandV1],
    plan: WalletEffectFaultPlanV1,
) -> Result<RunSummaryV1, Box<dyn Error>> {
    let mut sim = simulator(seed.saturating_add(10_000), 10_000, plan)?;
    let mut receipts = Vec::new();
    for (index, command) in script.iter().cloned().enumerate() {
        let tick_modulus = u64::try_from(index.checked_rem(5).ok_or("index remainder")?)?;
        let ticks = tick_modulus.checked_add(1).ok_or("tick overflow")?;
        let _ = sim.advance_clock(ticks)?;
        let receipt = sim.execute(command)?;
        let crashed = receipt.crash.is_some();
        receipts.push(receipt);
        if crashed {
            let recovered = sim.execute(WalletEffectSimulationCommandV1::RecoverFromCrash)?;
            assert!(recovered.recovered_crash.is_some());
            receipts.push(recovered);
        }
    }
    assert_eq!(sim.faults_remaining(), 0);
    sim.oracle().verify_spine(sim.spine())?;
    Ok(RunSummaryV1 {
        receipts,
        state: sim.state(),
        state_hash: sim.state_hash(),
        trajectory_hash: sim.trajectory_hash(),
        oracle: sim.oracle().clone(),
        capacity_commit_attempted: sim.spine().capacity_commit_attempted(),
        capacity_committed: sim.spine().capacity_committed(),
        compensation_requested: sim.spine().compensation_requested(),
    })
}
