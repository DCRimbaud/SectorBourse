//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/tests/host_effect_runtime_closure.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   以生产 `LiveMarketStateV1`/`LiveCashStockRuntimeV1` 双 owner、真实
//!   `WalletShortTransactionOwnerV1`、自动月报生产入账域与钱包候选冻结为唯一业务路径，驱动固定
//!   seed 的回调顺序、失败绑定、显式补偿、恢复锁、真实临时磁盘检查点重开和千日增长回归。
//!
//! 边界与不变量：
//!   回调结果由测试脚本显式给出，只属于离线确定性证据，不代表真实 Campaign/Java 宿主执行；
//!   每个真实磁盘检查点都写入独立临时目录，绝不访问正式存档、安装目录、JNI 或游戏进程。
//!   只有生产 `WalletShortTransactionOwnerV1` 与 `WalletEffectSpineV1` 可改变钱包/月报副作用
//!   状态，oracle 独立检查入账域、账本闭包、身份一次性、恢复锁和重载后的同状态重放。
//!
//! 失败语义：
//!   身份不匹配回调必须拒绝且不修改状态；未知/矛盾回调进入恢复锁；宿主已确认但候选被拒只
//!   允许一次显式补偿并保留恢复锁；读档后已提交请求只重放、不再请求宿主动作。
//!
//! 已知风险：
//!   SXB-LIMITATION：离线回调脚本和临时磁盘故障不能替代 B12 的真实 Campaign 月结、原版
//!   `MonthlyReport` 物理写入失败恢复协议或宿主整机掉电证据；B02 未冻结合同保持阻塞。
//!
//! 最近修改：2026-12-23 05:51:37 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use sxb_application::{
    LiveCashStockSnapshotV1, WalletEffectCallbackOutcomeV1, WalletEffectCallbackV1,
    WalletShortTransactionModeV1, WalletShortTransactionStatusKindV1,
};
use sxb_ledger::LedgerTransactionKind;
use sxb_sim::{
    ControlledClock, FinancingCommandV1, FinancingDomainMetrics, FinancingDomainState,
    FinancingSimulationConfigV1, HashDigest, HostEffectDiskStoreV1, MarginShortDividendOracle,
    Seed, SimError, Simulator, StepReceipt, WalletShortCommitModeV1,
};

type TestResult<T> = Result<T, Box<dyn Error>>;

static NEXT_DIRECTORY: AtomicU64 = AtomicU64::new(1);

struct TemporaryDirectory {
    path: PathBuf,
}

impl TemporaryDirectory {
    fn new() -> TestResult<Self> {
        let base = std::env::temp_dir();
        loop {
            let sequence = NEXT_DIRECTORY.fetch_add(1, Ordering::Relaxed);
            let path = base.join(format!(
                "sxb-host-effect-closure-{}-{sequence}",
                std::process::id()
            ));
            match fs::create_dir(&path) {
                Ok(()) => return Ok(Self { path }),
                Err(error) if error.kind() == std::io::ErrorKind::AlreadyExists => continue,
                Err(error) => return Err(error.into()),
            }
        }
    }

    fn path(&self) -> &Path {
        &self.path
    }
}

impl Drop for TemporaryDirectory {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.path);
    }
}

fn new_state(seed: u64, ticks_per_day: u32) -> TestResult<FinancingDomainState> {
    let config = FinancingSimulationConfigV1::deterministic(Seed::new(seed))?
        .with_ticks_per_day(ticks_per_day)?;
    Ok(FinancingDomainState::initialize(config)?)
}

fn new_simulator(
    seed: u64,
    state: FinancingDomainState,
) -> TestResult<Simulator<FinancingDomainState>> {
    Ok(Simulator::new(
        Seed::new(seed),
        ControlledClock::new(0),
        state,
        sxb_sim::FaultPlan::new(),
    )?)
}

fn execute_checked(
    simulator: &mut Simulator<FinancingDomainState>,
    logical_clock: &mut u64,
    oracle: &MarginShortDividendOracle,
    command: FinancingCommandV1,
) -> Result<StepReceipt, SimError> {
    let next = logical_clock
        .checked_add(1)
        .ok_or(SimError::ClockOverflow)?;
    let _ = simulator.advance_clock(1)?;
    *logical_clock = next;
    simulator.execute_checked(command, oracle)
}

fn wallet_short_prepare(
    sequence: u64,
    request_id: &str,
    mode: WalletShortTransactionModeV1,
    requested_minor_units: i64,
    observed_wallet_balance_minor_units: i64,
) -> FinancingCommandV1 {
    FinancingCommandV1::WalletShortPrepare {
        sequence,
        request_id: request_id.to_owned(),
        account_index: 0,
        mode,
        requested_minor_units,
        observed_wallet_balance_minor_units,
    }
}

fn wallet_short_callback(
    simulator: &Simulator<FinancingDomainState>,
    outcome: WalletEffectCallbackOutcomeV1,
) -> TestResult<WalletEffectCallbackV1> {
    let status = simulator
        .state()
        .wallet_short_status()
        .ok_or("wallet short transaction status is missing")?;
    Ok(WalletEffectCallbackV1::new(
        status.operation_id().to_owned(),
        status.attempt_id().to_owned(),
        status.idempotency_token().to_owned(),
        status.request_fingerprint().to_owned(),
        outcome,
    )?)
}

fn ledger_transaction_count(snapshot: &LiveCashStockSnapshotV1) -> TestResult<usize> {
    snapshot
        .ledger()
        .transactions_by_account()
        .values()
        .try_fold(0_usize, |total, transactions| {
            total
                .checked_add(transactions.len())
                .ok_or_else(|| "ledger transaction count overflow".into())
        })
}

fn deposit_transaction_count(snapshot: &LiveCashStockSnapshotV1) -> usize {
    snapshot
        .ledger()
        .transactions_by_account()
        .values()
        .flatten()
        .filter(|transaction| transaction.kind() == LedgerTransactionKind::Deposit)
        .count()
}

fn persist_checkpoint_and_reopen(
    simulator: &mut Simulator<FinancingDomainState>,
    root: &Path,
) -> TestResult<Simulator<FinancingDomainState>> {
    simulator.checkpoint()?;
    let checkpoint = simulator.encode_checkpoint()?;
    let mut store = HostEffectDiskStoreV1::open(root)?;
    let _ = store.commit(&checkpoint)?;
    let loaded = store
        .load()?
        .ok_or("persisted host effect checkpoint is missing")?;
    drop(store);
    Ok(Simulator::restore_checkpoint(
        &loaded,
        sxb_sim::FaultPlan::new(),
    )?)
}

#[test]
fn wallet_short_callback_binding_recovery_lock_and_real_disk_reload() -> TestResult<()> {
    let seed = 0x8201_0001_u64;
    let state = new_state(seed, 1)?;
    let mut simulator = new_simulator(seed, state)?;
    let oracle = MarginShortDividendOracle::new();
    let mut logical_clock = 0_u64;
    let baseline_snapshot = simulator.state().snapshot().clone();

    let _ = execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        wallet_short_prepare(
            1,
            "wallet-short-recovery-1",
            WalletShortTransactionModeV1::Deposit,
            1_000,
            10_000,
        ),
    )?;
    let pending = simulator
        .state()
        .wallet_short_status()
        .ok_or("prepared wallet short status is missing")?;
    assert_eq!(
        pending.kind(),
        WalletShortTransactionStatusKindV1::HostEffectPending
    );
    assert_eq!(simulator.state().snapshot(), &baseline_snapshot);
    assert_eq!(simulator.state().wallet_short_trace_len(), 1);

    let duplicate_prepare = execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        wallet_short_prepare(
            2,
            "wallet-short-recovery-1",
            WalletShortTransactionModeV1::Deposit,
            1_000,
            10_000,
        ),
    )?;
    assert_eq!(
        duplicate_prepare.state_hash,
        simulator.state().domain_state_hash()
    );
    assert_eq!(
        simulator.state().wallet_short_status(),
        Some(pending.clone())
    );

    let before_bad_callback = simulator.state_hash();
    let wrong_callback = WalletEffectCallbackV1::new(
        pending.operation_id().to_owned(),
        pending.attempt_id().to_owned(),
        "wallet-idem-wrong-binding".to_owned(),
        pending.request_fingerprint().to_owned(),
        WalletEffectCallbackOutcomeV1::Confirmed,
    )?;
    let wrong_result = execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletShortCompleteEffect {
            sequence: 3,
            callback: wrong_callback,
            host_diagnostic_code: None,
            commit_mode: WalletShortCommitModeV1::RuntimeCommit,
        },
    );
    assert!(matches!(wrong_result, Err(SimError::Machine(_))));
    assert_eq!(simulator.state_hash(), before_bad_callback);
    assert_eq!(simulator.state().snapshot(), &baseline_snapshot);
    assert_eq!(simulator.state().wallet_short_trace_len(), 1);

    let unknown = wallet_short_callback(&simulator, WalletEffectCallbackOutcomeV1::Unknown)?;
    let _ = execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletShortCompleteEffect {
            sequence: 4,
            callback: unknown,
            host_diagnostic_code: Some("offline-host-result-unknown".to_owned()),
            commit_mode: WalletShortCommitModeV1::RuntimeCommit,
        },
    )?;
    let unknown_status = simulator
        .state()
        .wallet_short_status()
        .ok_or("unknown wallet short status is missing")?;
    assert_eq!(
        unknown_status.kind(),
        WalletShortTransactionStatusKindV1::RecoveryRequired
    );
    assert!(!unknown_status.compensation_allowed());
    assert_eq!(simulator.state().snapshot(), &baseline_snapshot);
    assert_eq!(simulator.state().wallet_short_trace_len(), 2);

    let late_confirmed =
        wallet_short_callback(&simulator, WalletEffectCallbackOutcomeV1::Confirmed)?;
    let _ = execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletShortCompleteEffect {
            sequence: 5,
            callback: late_confirmed,
            host_diagnostic_code: None,
            commit_mode: WalletShortCommitModeV1::RuntimeCommit,
        },
    )?;
    let confirmed_status = simulator
        .state()
        .wallet_short_status()
        .ok_or("late confirmed wallet status is missing")?;
    assert!(confirmed_status.compensation_allowed());
    assert_eq!(simulator.state().wallet_short_trace_len(), 3);
    assert_eq!(simulator.state().snapshot(), &baseline_snapshot);
    let recovered_state_hash = simulator.state_hash();

    let directory = TemporaryDirectory::new()?;
    let store_root = directory.path().join("host-effect-store");
    let mut reopened = persist_checkpoint_and_reopen(&mut simulator, &store_root)?;
    assert_eq!(reopened.state_hash(), recovered_state_hash);
    assert_eq!(
        reopened
            .state()
            .wallet_short_status()
            .ok_or("reloaded wallet status is missing")?
            .kind(),
        WalletShortTransactionStatusKindV1::RecoveryRequired
    );
    assert!(reopened
        .state()
        .wallet_short_status()
        .ok_or("reloaded wallet status is missing")?
        .compensation_allowed());
    assert_eq!(reopened.state().wallet_short_trace_len(), 3);
    oracle.verify_committed_state(reopened.state())?;

    let blocked = execute_checked(
        &mut reopened,
        &mut logical_clock,
        &oracle,
        wallet_short_prepare(
            6,
            "wallet-short-blocked-during-recovery",
            WalletShortTransactionModeV1::Deposit,
            1_000,
            10_000,
        ),
    )?;
    assert_eq!(blocked.state_hash, reopened.state_hash());
    assert_eq!(reopened.state().wallet_short_trace_len(), 3);
    assert_eq!(reopened.state().snapshot(), &baseline_snapshot);

    let _ = execute_checked(
        &mut reopened,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletShortRequestCompensation { sequence: 7 },
    )?;
    let (compensation_id, compensation_token) = reopened
        .state()
        .wallet_short_compensation_identity()
        .map(|(id, token)| (id.to_owned(), token.to_owned()))
        .ok_or("wallet short compensation identity is missing")?;
    assert_eq!(reopened.state().wallet_short_trace_len(), 4);
    let compensated_callback =
        wallet_short_callback(&reopened, WalletEffectCallbackOutcomeV1::Compensated)?;
    let _ = execute_checked(
        &mut reopened,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletShortCompleteCompensation {
            sequence: 8,
            compensation_id: compensation_id.clone(),
            compensation_token: compensation_token.clone(),
            callback: compensated_callback.clone(),
            host_diagnostic_code: Some("offline-host-compensated".to_owned()),
        },
    )?;
    let compensated_status = reopened
        .state()
        .wallet_short_status()
        .ok_or("compensated wallet status is missing")?;
    assert_eq!(
        compensated_status.kind(),
        WalletShortTransactionStatusKindV1::RecoveryRequired
    );
    assert!(compensated_status.compensation_applied());
    assert!(!compensated_status.compensation_allowed());
    assert_eq!(reopened.state().wallet_short_trace_len(), 5);
    assert_eq!(reopened.state().snapshot(), &baseline_snapshot);
    oracle.verify_committed_state(reopened.state())?;

    let duplicate_compensation = execute_checked(
        &mut reopened,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletShortCompleteCompensation {
            sequence: 9,
            compensation_id,
            compensation_token,
            callback: compensated_callback,
            host_diagnostic_code: Some("offline-host-compensated".to_owned()),
        },
    )?;
    assert_eq!(
        duplicate_compensation.state_hash,
        reopened.state().domain_state_hash()
    );
    assert_eq!(reopened.state().wallet_short_trace_len(), 5);

    let mut reloaded_locked = persist_checkpoint_and_reopen(&mut reopened, &store_root)?;
    assert!(reloaded_locked
        .state()
        .wallet_short_status()
        .ok_or("second reload lost recovery lock")?
        .compensation_applied());
    assert_eq!(reloaded_locked.state().wallet_short_trace_len(), 5);
    let blocked_after_compensation = execute_checked(
        &mut reloaded_locked,
        &mut logical_clock,
        &oracle,
        wallet_short_prepare(
            10,
            "wallet-short-still-locked",
            WalletShortTransactionModeV1::Deposit,
            1_000,
            10_000,
        ),
    )?;
    assert_eq!(
        blocked_after_compensation.state_hash,
        reloaded_locked.state().domain_state_hash()
    );
    assert_eq!(reloaded_locked.state().snapshot(), &baseline_snapshot);
    assert_eq!(reloaded_locked.state().wallet_short_trace_len(), 5);
    Ok(())
}

#[test]
fn confirmed_runtime_commit_survives_disk_reload_and_replays_without_second_host_action(
) -> TestResult<()> {
    let seed = 0x8201_0002_u64;
    let mut simulator = new_simulator(seed, new_state(seed, 1)?)?;
    let oracle = MarginShortDividendOracle::new();
    let mut logical_clock = 0_u64;
    let before_snapshot = simulator.state().snapshot().clone();
    let before_deposits = deposit_transaction_count(&before_snapshot);
    let before_transactions = ledger_transaction_count(&before_snapshot)?;

    let _ = execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        wallet_short_prepare(
            1,
            "wallet-short-commit-1",
            WalletShortTransactionModeV1::Deposit,
            2_500,
            10_000,
        ),
    )?;
    let confirmed = wallet_short_callback(&simulator, WalletEffectCallbackOutcomeV1::Confirmed)?;
    let _ = execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletShortCompleteEffect {
            sequence: 2,
            callback: confirmed,
            host_diagnostic_code: None,
            commit_mode: WalletShortCommitModeV1::RuntimeCommit,
        },
    )?;
    assert!(simulator.state().wallet_short_status().is_none());
    assert_eq!(simulator.state().wallet_short_trace_len(), 0);
    let after_snapshot = simulator.state().snapshot();
    assert_eq!(
        deposit_transaction_count(after_snapshot),
        before_deposits
            .checked_add(1)
            .ok_or("deposit count overflow")?
    );
    assert_eq!(
        ledger_transaction_count(after_snapshot)?,
        before_transactions
            .checked_add(1)
            .ok_or("transaction count overflow")?
    );
    let committed_snapshot = after_snapshot.clone();
    let committed_hash = simulator.state_hash();
    oracle.verify_committed_state(simulator.state())?;

    let directory = TemporaryDirectory::new()?;
    let store_root = directory.path().join("wallet-commit-store");
    let mut reopened = persist_checkpoint_and_reopen(&mut simulator, &store_root)?;
    assert_eq!(reopened.state_hash(), committed_hash);
    assert_eq!(reopened.state().snapshot(), &committed_snapshot);
    oracle.verify_committed_state(reopened.state())?;

    let replay = execute_checked(
        &mut reopened,
        &mut logical_clock,
        &oracle,
        wallet_short_prepare(
            3,
            "wallet-short-commit-1",
            WalletShortTransactionModeV1::Deposit,
            2_500,
            10_000,
        ),
    )?;
    assert_eq!(replay.state_hash, reopened.state().domain_state_hash());
    assert_eq!(reopened.state().snapshot(), &committed_snapshot);
    assert!(reopened.state().wallet_short_status().is_none());
    assert_eq!(reopened.state().wallet_short_trace_len(), 0);
    assert_eq!(
        deposit_transaction_count(reopened.state().snapshot()),
        before_deposits
            .checked_add(1)
            .ok_or("deposit count overflow")?
    );
    Ok(())
}

#[test]
fn automatic_monthly_report_claim_and_frozen_jobs_survive_reload_without_duplicate_write(
) -> TestResult<()> {
    let seed = 0x8201_0005_u64;
    let config = FinancingSimulationConfigV1::deterministic(Seed::new(seed))?
        .with_ticks_per_day(4)?
        .with_initial_lot_units(10);
    let state = FinancingDomainState::initialize(config)?;
    let mut simulator = new_simulator(seed, state)?;
    let oracle = MarginShortDividendOracle::new();
    let mut logical_clock = 0_u64;
    let initial_ledger_hash = simulator.state().snapshot().ledger().clone();

    let _ = execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::QueueMonthlyReport {
            sequence: 1,
            account_index: 0,
            reporting_day: 61,
            month_boundary_observed: true,
            attempt_number: 1,
        },
    )?;
    assert_eq!(simulator.state().jobs().len(), 2);
    assert_eq!(
        simulator.state().automatic_monthly_reports().claim_count(),
        2
    );
    for period_claim in ["equity:sim-a", "equity:sim-b"] {
        let claim = simulator
            .state()
            .automatic_monthly_reports()
            .monthly_claim("acct-sim-alpha", period_claim, 1)
            .ok_or("automatic monthly report claim is missing")?;
        assert_eq!(claim.record_day(), 61);
        assert_eq!(claim.pay_day(), 61);
    }

    let directory = TemporaryDirectory::new()?;
    let store_root = directory.path().join("monthly-report-store");
    let mut reopened = persist_checkpoint_and_reopen(&mut simulator, &store_root)?;
    let claimed_state_hash = reopened
        .state()
        .automatic_monthly_reports()
        .state_hash()
        .to_owned();
    assert_eq!(reopened.state().jobs().len(), 2);
    assert_eq!(
        reopened.state().automatic_monthly_reports().claim_count(),
        2
    );

    let replay = execute_checked(
        &mut reopened,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::QueueMonthlyReport {
            sequence: 2,
            account_index: 0,
            reporting_day: 61,
            month_boundary_observed: true,
            attempt_number: 1,
        },
    )?;
    assert_eq!(replay.state_hash, reopened.state().domain_state_hash());
    assert_eq!(reopened.state().jobs().len(), 2);
    assert_eq!(
        reopened.state().automatic_monthly_reports().state_hash(),
        claimed_state_hash
    );

    let before_invalid = reopened.state_hash();
    let invalid_boundary = execute_checked(
        &mut reopened,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::QueueMonthlyReport {
            sequence: 3,
            account_index: 0,
            reporting_day: 61,
            month_boundary_observed: false,
            attempt_number: 1,
        },
    );
    assert!(matches!(invalid_boundary, Err(SimError::Machine(_))));
    assert_eq!(reopened.state_hash(), before_invalid);

    let _ = execute_checked(
        &mut reopened,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::RefreshQuotes {
            sequence: 4,
            clean_marks: [100_100, 200_100],
        },
    )?;
    let before_conflict = reopened.state_hash();
    let conflict = execute_checked(
        &mut reopened,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::QueueMonthlyReport {
            sequence: 5,
            account_index: 0,
            reporting_day: 61,
            month_boundary_observed: true,
            attempt_number: 1,
        },
    );
    assert!(matches!(conflict, Err(SimError::Machine(_))));
    assert_eq!(reopened.state_hash(), before_conflict);
    assert_eq!(reopened.state().jobs().len(), 2);
    assert_eq!(
        reopened.state().automatic_monthly_reports().claim_count(),
        2
    );

    let _ = execute_checked(
        &mut reopened,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletRequestHostEffect {
            sequence: 6,
            job_id: 1,
        },
    )?;
    let before_unknown = reopened
        .state()
        .wallet_job_observation(1)?
        .external_wallet_effect_count;
    assert_eq!(before_unknown, 1);
    let _ = execute_checked(
        &mut reopened,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletDeliverCallbacks {
            sequence: 7,
            job_id: 1,
            outcomes: vec![WalletEffectCallbackOutcomeV1::Unknown],
        },
    )?;
    let observation = reopened.state().wallet_job_observation(1)?;
    assert_eq!(
        observation.state,
        sxb_application::WalletEffectStateV1::RecoveryRequired
    );
    assert_eq!(observation.external_wallet_effect_count, 1);
    assert_eq!(reopened.state().jobs().len(), 2);
    assert_eq!(reopened.state().snapshot().ledger(), &initial_ledger_hash);
    oracle.verify_committed_state(reopened.state())?;
    Ok(())
}

#[test]
fn post_confirmation_reject_and_panic_enter_locked_recovery_once() -> TestResult<()> {
    for (case, commit_mode) in [
        ("reject", WalletShortCommitModeV1::RejectAfterConfirmation),
        ("panic", WalletShortCommitModeV1::PanicAfterConfirmation),
    ] {
        let seed = if case == "reject" {
            0x8201_0003_u64
        } else {
            0x8201_0004_u64
        };
        let mut simulator = new_simulator(seed, new_state(seed, 1)?)?;
        let oracle = MarginShortDividendOracle::new();
        let mut logical_clock = 0_u64;
        let before_transactions = ledger_transaction_count(simulator.state().snapshot())?;
        let _ = execute_checked(
            &mut simulator,
            &mut logical_clock,
            &oracle,
            wallet_short_prepare(
                1,
                "wallet-short-commit-failure",
                WalletShortTransactionModeV1::Deposit,
                1_500,
                10_000,
            ),
        )?;
        let confirmed =
            wallet_short_callback(&simulator, WalletEffectCallbackOutcomeV1::Confirmed)?;
        let _ = execute_checked(
            &mut simulator,
            &mut logical_clock,
            &oracle,
            FinancingCommandV1::WalletShortCompleteEffect {
                sequence: 2,
                callback: confirmed,
                host_diagnostic_code: Some(format!("offline-{case}-after-confirmation")),
                commit_mode,
            },
        )?;
        let status = simulator
            .state()
            .wallet_short_status()
            .ok_or("post-confirmation failure did not retain recovery status")?;
        assert_eq!(
            status.kind(),
            WalletShortTransactionStatusKindV1::RecoveryRequired
        );
        assert!(status.compensation_allowed());
        assert!(!status.compensation_applied());
        assert_eq!(simulator.state().wallet_short_trace_len(), 2);
        assert_eq!(
            ledger_transaction_count(simulator.state().snapshot())?,
            before_transactions
        );
        let _ = execute_checked(
            &mut simulator,
            &mut logical_clock,
            &oracle,
            FinancingCommandV1::WalletShortRequestCompensation { sequence: 3 },
        )?;
        assert_eq!(simulator.state().wallet_short_trace_len(), 3);
        assert!(simulator
            .state()
            .wallet_short_compensation_identity()
            .is_some());
        oracle.verify_committed_state(simulator.state())?;
    }
    Ok(())
}

#[test]
fn wallet_short_market_change_invalidates_frozen_fence_binding() -> TestResult<()> {
    let seed = 0x8201_0006_u64;
    let mut simulator = new_simulator(seed, new_state(seed, 1)?)?;
    let oracle = MarginShortDividendOracle::new();
    let mut logical_clock = 0_u64;
    let ledger_before = simulator.state().snapshot().ledger().clone();
    let _ = execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        wallet_short_prepare(
            1,
            "wallet-short-stale-fence",
            WalletShortTransactionModeV1::Deposit,
            1_750,
            12_000,
        ),
    )?;
    let confirmed = wallet_short_callback(&simulator, WalletEffectCallbackOutcomeV1::Confirmed)?;
    let first_mark = simulator
        .state()
        .market()
        .view()
        .quote("equity:sim-a")
        .ok_or("first stale-fence quote is missing")?
        .clean_mark()
        .raw()
        .checked_add(1)
        .ok_or("first stale-fence mark overflow")?;
    let second_mark = simulator
        .state()
        .market()
        .view()
        .quote("equity:sim-b")
        .ok_or("second stale-fence quote is missing")?
        .clean_mark()
        .raw()
        .checked_add(1)
        .ok_or("second stale-fence mark overflow")?;
    let _ = execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::RefreshQuotes {
            sequence: 2,
            clean_marks: [first_mark, second_mark],
        },
    )?;
    let _ = execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletShortCompleteEffect {
            sequence: 3,
            callback: confirmed,
            host_diagnostic_code: Some("offline-stale-fence".to_owned()),
            commit_mode: WalletShortCommitModeV1::RuntimeCommit,
        },
    )?;
    let status = simulator
        .state()
        .wallet_short_status()
        .ok_or("stale fence did not lock wallet short recovery")?;
    assert_eq!(
        status.kind(),
        WalletShortTransactionStatusKindV1::RecoveryRequired
    );
    assert!(status.compensation_allowed());
    assert_eq!(simulator.state().wallet_short_trace_len(), 2);
    assert_eq!(simulator.state().snapshot().ledger(), &ledger_before);
    oracle.verify_committed_state(simulator.state())?;
    Ok(())
}

fn next_sequence(sequence: &mut u64) -> TestResult<u64> {
    let value = *sequence;
    *sequence = sequence.checked_add(1).ok_or("sequence overflow")?;
    Ok(value)
}

#[derive(Debug, Eq, PartialEq)]
struct HostEffectDiskWindowOutcomeV1 {
    trajectory_hash: sxb_sim::TrajectoryHash,
    state_hash: HashDigest,
    metrics: FinancingDomainMetrics,
    reload_count: u32,
    max_disk_files: usize,
    max_disk_bytes: u64,
    max_checkpoint_bytes: usize,
    wallet_short_deposits: usize,
    monthly_claims: usize,
    fee_transactions: usize,
}

fn borrow_fee_transaction_count(snapshot: &LiveCashStockSnapshotV1) -> usize {
    snapshot
        .ledger()
        .transactions_by_account()
        .values()
        .flatten()
        .filter(|transaction| transaction.kind() == LedgerTransactionKind::BorrowFeeAccrual)
        .count()
}

fn run_host_effect_disk_window(seed: u64) -> TestResult<HostEffectDiskWindowOutcomeV1> {
    let config =
        FinancingSimulationConfigV1::deterministic(Seed::new(seed))?.with_ticks_per_day(1)?;
    let mut simulator = new_simulator(seed, FinancingDomainState::initialize(config)?)?;
    let oracle = MarginShortDividendOracle::new();
    let directory = TemporaryDirectory::new()?;
    let store_root = directory.path().join("long-run-store");
    let mut logical_clock = 0_u64;
    let mut sequence = 1_u64;
    let mut elapsed_days = 0_u64;
    let mut block_index = 0_u64;
    let mut reload_count = 0_u32;
    let mut max_disk_files = 0_usize;
    let mut max_disk_bytes = 0_u64;
    let mut max_checkpoint_bytes = 0_usize;
    let mut wallet_short_deposits = 0_usize;
    let mut next_reload_day = 100_u64;

    while elapsed_days < 100 {
        let remaining = 100_u64
            .checked_sub(elapsed_days)
            .ok_or("elapsed day underflow")?;
        let block_days = remaining.min(50);
        if block_index.checked_rem(4) == Some(0) {
            let instrument_index =
                u8::try_from(block_index.checked_rem(2).ok_or("block remainder")?)?;
            let _ = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::SubmitMarginLong {
                    sequence: next_sequence(&mut sequence)?,
                    account_index: 0,
                    instrument_index,
                    limit_price_raw: 1_000_000,
                    quantity_units: 1,
                    leverage_half_units: 4,
                },
            )?;
        }
        if block_index == 0 {
            let _ = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::SubmitOpenShort {
                    sequence: next_sequence(&mut sequence)?,
                    account_index: 1,
                    instrument_index: 1,
                    limit_price_raw: 10_000,
                    quantity_units: 2,
                },
            )?;
        }
        let _ = execute_checked(
            &mut simulator,
            &mut logical_clock,
            &oracle,
            FinancingCommandV1::AdvanceDays {
                sequence: next_sequence(&mut sequence)?,
                days: 1,
            },
        )?;
        elapsed_days = elapsed_days.checked_add(1).ok_or("elapsed day overflow")?;
        let mut consumed_days = 1_u64;

        if block_index == 0 {
            let _ = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::AccrueBorrowFee {
                    sequence: next_sequence(&mut sequence)?,
                    account_index: 1,
                    instrument_index: 1,
                    borrow_ordinal: 0,
                },
            )?;
            let duplicate = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::AccrueBorrowFee {
                    sequence: next_sequence(&mut sequence)?,
                    account_index: 1,
                    instrument_index: 1,
                    borrow_ordinal: 0,
                },
            )?;
            assert_eq!(duplicate.state_hash, simulator.state().domain_state_hash());
        }
        if block_index == 0 {
            let _ = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::RecallBorrow {
                    sequence: next_sequence(&mut sequence)?,
                    account_index: 1,
                    instrument_index: 1,
                    borrow_ordinal: 0,
                    buy_in_window_ticks: 2,
                },
            )?;
            for _ in 0..2 {
                let _ = execute_checked(
                    &mut simulator,
                    &mut logical_clock,
                    &oracle,
                    FinancingCommandV1::AdvanceTick {
                        sequence: next_sequence(&mut sequence)?,
                    },
                )?;
                elapsed_days = elapsed_days.checked_add(1).ok_or("elapsed day overflow")?;
                consumed_days = consumed_days
                    .checked_add(1)
                    .ok_or("consumed day overflow")?;
                let first_mark = simulator
                    .state()
                    .market()
                    .view()
                    .quote("equity:sim-a")
                    .ok_or("long-run first quote is missing")?
                    .clean_mark()
                    .raw();
                let second_mark = simulator
                    .state()
                    .market()
                    .view()
                    .quote("equity:sim-b")
                    .ok_or("long-run second quote is missing")?
                    .clean_mark()
                    .raw();
                let _ = execute_checked(
                    &mut simulator,
                    &mut logical_clock,
                    &oracle,
                    FinancingCommandV1::RefreshQuotes {
                        sequence: next_sequence(&mut sequence)?,
                        clean_marks: [first_mark, second_mark],
                    },
                )?;
            }
            let buy_in_evidence = format!("{block_index:064x}");
            let _ = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::ExecuteBuyIn {
                    sequence: next_sequence(&mut sequence)?,
                    account_index: 1,
                    instrument_index: 1,
                    borrow_ordinal: 0,
                    evidence_hash: buy_in_evidence,
                },
            )?;
        }

        if block_days > consumed_days {
            let remaining_block_days = u16::try_from(
                block_days
                    .checked_sub(consumed_days)
                    .ok_or("block day underflow")?,
            )?;
            let _ = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::AdvanceDays {
                    sequence: next_sequence(&mut sequence)?,
                    days: remaining_block_days,
                },
            )?;
            elapsed_days = elapsed_days
                .checked_add(u64::from(remaining_block_days))
                .ok_or("elapsed day overflow")?;
        }

        let reporting_day = simulator.state().market().clock().day_id();
        let first_job_id = simulator.state().next_job_id();
        for account_index in [0_u8, 1_u8] {
            let _ = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::QueueMonthlyReport {
                    sequence: next_sequence(&mut sequence)?,
                    account_index,
                    reporting_day,
                    month_boundary_observed: true,
                    attempt_number: 1,
                },
            )?;
        }
        let end_job_id = simulator.state().next_job_id();
        for job_id in first_job_id..end_job_id {
            let _ = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::WalletRequestHostEffect {
                    sequence: next_sequence(&mut sequence)?,
                    job_id,
                },
            )?;
            let _ = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::WalletDeliverCallbacks {
                    sequence: next_sequence(&mut sequence)?,
                    job_id,
                    outcomes: vec![WalletEffectCallbackOutcomeV1::Confirmed],
                },
            )?;
            let _ = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::WalletCommitCapacity {
                    sequence: next_sequence(&mut sequence)?,
                    job_id,
                    mode: sxb_sim::WalletEffectCommitModeV1::Success,
                },
            )?;
        }

        if block_index.checked_rem(4) == Some(0) {
            let request_id = format!("long-run-wallet-deposit-{block_index}");
            let _ = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                wallet_short_prepare(
                    next_sequence(&mut sequence)?,
                    &request_id,
                    WalletShortTransactionModeV1::Deposit,
                    1_000,
                    10_000_000,
                ),
            )?;
            let confirmed =
                wallet_short_callback(&simulator, WalletEffectCallbackOutcomeV1::Confirmed)?;
            let _ = execute_checked(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::WalletShortCompleteEffect {
                    sequence: next_sequence(&mut sequence)?,
                    callback: confirmed,
                    host_diagnostic_code: None,
                    commit_mode: WalletShortCommitModeV1::RuntimeCommit,
                },
            )?;
            wallet_short_deposits = wallet_short_deposits
                .checked_add(1)
                .ok_or("wallet deposit count overflow")?;
            if block_index.checked_rem(8) == Some(0) {
                let replay = execute_checked(
                    &mut simulator,
                    &mut logical_clock,
                    &oracle,
                    wallet_short_prepare(
                        next_sequence(&mut sequence)?,
                        &request_id,
                        WalletShortTransactionModeV1::Deposit,
                        1_000,
                        10_000_000,
                    ),
                )?;
                assert_eq!(replay.state_hash, simulator.state().domain_state_hash());
            }
        }

        if elapsed_days >= next_reload_day {
            simulator.checkpoint()?;
            let checkpoint = simulator.encode_checkpoint()?;
            max_checkpoint_bytes = max_checkpoint_bytes.max(checkpoint.len());
            let mut store = HostEffectDiskStoreV1::open(&store_root)?;
            let _ = store.commit(&checkpoint)?;
            let (files, bytes) = store.physical_stats()?;
            let double_checkpoint = checkpoint
                .len()
                .checked_mul(2)
                .and_then(|value| value.checked_add(1_024))
                .ok_or("disk growth bound overflow")?;
            assert!(files <= 4, "reload left {files} physical files");
            assert!(
                bytes <= u64::try_from(double_checkpoint)?,
                "disk bytes {bytes} exceed two checkpoints plus fixed headers"
            );
            max_disk_files = max_disk_files.max(files);
            max_disk_bytes = max_disk_bytes.max(bytes);
            let loaded = store
                .load()?
                .ok_or("long-run checkpoint disappeared after commit")?;
            drop(store);
            let expected_state_hash = simulator.state().domain_state_hash();
            let restored: Simulator<FinancingDomainState> =
                Simulator::restore_checkpoint(&loaded, sxb_sim::FaultPlan::new())?;
            assert_eq!(restored.state().domain_state_hash(), expected_state_hash);
            simulator = restored;
            reload_count = reload_count.checked_add(1).ok_or("reload count overflow")?;
            next_reload_day = next_reload_day
                .checked_add(100)
                .ok_or("reload threshold overflow")?;
        }
        block_index = block_index.checked_add(1).ok_or("block index overflow")?;
    }

    oracle.verify_committed_state(simulator.state())?;
    let metrics = simulator.state().metrics();
    let snapshot = simulator.state().snapshot();
    let monthly_claims = simulator.state().automatic_monthly_reports().claim_count();
    let fee_transactions = borrow_fee_transaction_count(snapshot);
    assert_eq!(reload_count, 1);
    assert!(metrics.dividend_jobs >= 1);
    assert_eq!(monthly_claims, metrics.dividend_jobs);
    assert!(metrics.ledger_transactions >= 8);
    assert!(metrics.fills >= 2);
    assert!(wallet_short_deposits >= 1);
    assert!(deposit_transaction_count(snapshot) >= wallet_short_deposits);
    assert!(fee_transactions >= 1);
    assert_eq!(metrics.active_orders, 0);
    assert_eq!(metrics.held_reservations, 0);
    assert_eq!(metrics.held_margin_entries, 0);
    assert_eq!(metrics.active_borrow_reservations, 0);
    assert!(metrics.working_set_len() <= 32);
    assert!(simulator.state().wallet_short_status().is_none());
    assert_eq!(simulator.state().wallet_short_trace_len(), 0);
    Ok(HostEffectDiskWindowOutcomeV1 {
        trajectory_hash: simulator.trajectory_hash(),
        state_hash: simulator.state().domain_state_hash(),
        metrics,
        reload_count,
        max_disk_files,
        max_disk_bytes,
        max_checkpoint_bytes,
        wallet_short_deposits,
        monthly_claims,
        fee_transactions,
    })
}

#[test]
fn fixed_seed_hundred_day_host_effect_disk_run_stays_bounded() -> TestResult<()> {
    let seed = 0x8201_1000_u64;
    let outcome = run_host_effect_disk_window(seed)?;
    assert_eq!(outcome.reload_count, 1);
    assert!(outcome.max_disk_files <= 4);
    assert!(outcome.max_checkpoint_bytes > 10_000);
    assert!(outcome.max_disk_bytes > 10_000);
    assert_eq!(outcome.monthly_claims, outcome.metrics.dividend_jobs);
    assert_ne!(outcome.state_hash, HashDigest::ZERO);
    Ok(())
}

fn run_host_effect_replay_fixture(
    seed: u64,
) -> TestResult<(sxb_sim::TrajectoryHash, HashDigest, Vec<StepReceipt>)> {
    let config = FinancingSimulationConfigV1::deterministic(Seed::new(seed))?
        .with_ticks_per_day(4)?
        .with_initial_lot_units(10);
    let mut simulator = new_simulator(seed, FinancingDomainState::initialize(config)?)?;
    let oracle = MarginShortDividendOracle::new();
    let mut logical_clock = 0_u64;
    let mut sequence = 1_u64;
    let mut receipts = Vec::new();
    let first_job = simulator.state().next_job_id();
    receipts.push(execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::QueueMonthlyReport {
            sequence: next_sequence(&mut sequence)?,
            account_index: 0,
            reporting_day: 60,
            month_boundary_observed: true,
            attempt_number: 1,
        },
    )?);
    let end_job = first_job
        .checked_add(2)
        .ok_or("replay fixture job overflow")?;
    assert_eq!(simulator.state().next_job_id(), end_job);
    let job_id = first_job;
    receipts.push(execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletRequestHostEffect {
            sequence: next_sequence(&mut sequence)?,
            job_id,
        },
    )?);
    receipts.push(execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletDeliverCallbacks {
            sequence: next_sequence(&mut sequence)?,
            job_id,
            outcomes: vec![WalletEffectCallbackOutcomeV1::Confirmed],
        },
    )?);
    receipts.push(execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletCommitCapacity {
            sequence: next_sequence(&mut sequence)?,
            job_id,
            mode: sxb_sim::WalletEffectCommitModeV1::Success,
        },
    )?);
    receipts.push(execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        wallet_short_prepare(
            next_sequence(&mut sequence)?,
            "host-effect-replay-deposit",
            WalletShortTransactionModeV1::Deposit,
            1_250,
            50_000,
        ),
    )?);
    let confirmed = wallet_short_callback(&simulator, WalletEffectCallbackOutcomeV1::Confirmed)?;
    receipts.push(execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::WalletShortCompleteEffect {
            sequence: next_sequence(&mut sequence)?,
            callback: confirmed,
            host_diagnostic_code: None,
            commit_mode: WalletShortCommitModeV1::RuntimeCommit,
        },
    )?);
    receipts.push(execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        wallet_short_prepare(
            next_sequence(&mut sequence)?,
            "host-effect-replay-deposit",
            WalletShortTransactionModeV1::Deposit,
            1_250,
            50_000,
        ),
    )?);
    receipts.push(execute_checked(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        FinancingCommandV1::QueueMonthlyReport {
            sequence: next_sequence(&mut sequence)?,
            account_index: 0,
            reporting_day: 60,
            month_boundary_observed: true,
            attempt_number: 1,
        },
    )?);
    assert_eq!(simulator.state().next_job_id(), end_job);
    oracle.verify_committed_state(simulator.state())?;
    Ok((
        simulator.trajectory_hash(),
        simulator.state_hash(),
        receipts,
    ))
}

#[test]
fn fixed_seed_host_effect_controls_replay_identically() -> TestResult<()> {
    let seed = 0x8201_2000_u64;
    let first = run_host_effect_replay_fixture(seed)?;
    let replay = run_host_effect_replay_fixture(seed)?;
    assert_eq!(first, replay);
    assert_eq!(first.2.len(), 8);
    Ok(())
}
