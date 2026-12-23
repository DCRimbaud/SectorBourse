//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/tests/margin_short_dividend_simulation.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   通过公开仿真 API 驱动生产 live runtime、月度分红投影和钱包效果 spine，验证保证金多头、
//!   空头开平仓、借券计费/召回/强制回补、强平结算、分红只入账一次、订单幂等、故障注入、
//!   保存/重载、坏哈希/截断拒绝和 1,000 游戏日多轮重载长稳。
//!
//! 边界与不变量：
//!   测试只使用固定 seed、显式受控时钟、生产领域组合和独立守恒 oracle；长稳重载使用独立系统
//!   临时目录中的双槽真实文件并在结束时清理，不读取系统随机源、游戏进程、JNI 或正式存档，
//!   不使用源码字符串断言，也不以被测同一函数充当期望值。
//!
//! 失败语义：
//!   任一状态哈希、资金/预占/借券/风险方程、分红候选身份、回调幂等、恢复点或损坏拒绝偏差都会
//!   直接失败；故障恢复只能得到旧或新完整状态。
//!
//! 线程与生命周期：
//!   所有仿真器和状态机均在单线程内串行创建、重载并消费，无共享全局状态或后台任务。
//!
//! 已知风险：
//!   测试证明真实临时磁盘检查点重开与确定性状态机；真实 Campaign 保存、宿主钱包 API、
//!   跨进程崩溃和游戏内强平调度仍需宿主接线后的实机验收。
//!
//! 最近修改：2026-12-23 05:51:37 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

use sxb_application::{
    WalletEffectCallbackOutcomeV1, WalletEffectCallbackV1, WalletEffectStateV1,
    WalletShortTransactionModeV1,
};
use sxb_ledger::{AccountCode, LedgerTransactionKind};
use sxb_sim::{
    ControlledClock, DeterministicCommand, DeterministicMachine, DividendWalletFaultDirectiveV1,
    FaultPlan, FaultPoint, FinancingCommandV1, FinancingDomainMetrics, FinancingDomainState,
    FinancingSimulationConfigV1, HashDigest, HostEffectDiskStoreV1, IndependentOracle,
    MarginShortDividendOracle, OracleContext, Seed, SimError, Simulator, SplitMix64, StepReceipt,
    TrajectoryHash, WalletEffectCommitModeV1, WalletEffectFaultPointV1, WalletShortCommitModeV1,
};
use sxb_types::Money;

type TestOutput<T> = Result<T, Box<dyn Error>>;
type TestResult = TestOutput<()>;

static NEXT_TEMPORARY_DIRECTORY: AtomicU64 = AtomicU64::new(1);

struct TemporaryDirectory {
    path: PathBuf,
}

impl TemporaryDirectory {
    fn new() -> TestOutput<Self> {
        let base = std::env::temp_dir();
        loop {
            let sequence = NEXT_TEMPORARY_DIRECTORY.fetch_add(1, Ordering::Relaxed);
            let path = base.join(format!(
                "sxb-financing-long-run-{}-{sequence}",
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

#[derive(Debug, Eq, PartialEq)]
struct MatrixOutcome {
    state_hash: HashDigest,
    trajectory_hash: TrajectoryHash,
    metrics: FinancingDomainMetrics,
}

fn financing_state(seed: u64, ticks_per_day: u32) -> TestOutput<FinancingDomainState> {
    let config = FinancingSimulationConfigV1::deterministic(Seed::new(seed))?
        .with_ticks_per_day(ticks_per_day)?;
    Ok(FinancingDomainState::initialize(config)?)
}

fn financing_simulator(
    seed: u64,
    state: FinancingDomainState,
    clock: ControlledClock,
    faults: FaultPlan,
) -> TestOutput<Simulator<FinancingDomainState>> {
    Ok(Simulator::new(Seed::new(seed), clock, state, faults)?)
}

fn execute_at_clock(
    simulator: &mut Simulator<FinancingDomainState>,
    logical_clock: &mut u64,
    oracle: &MarginShortDividendOracle,
    command: FinancingCommandV1,
) -> Result<StepReceipt, SimError> {
    *logical_clock = logical_clock
        .checked_add(1)
        .ok_or(SimError::ArithmeticOverflow("logical clock"))?;
    let current_clock = simulator.clock_now();
    let delta = logical_clock
        .checked_sub(current_clock)
        .ok_or(SimError::ClockRegression {
            current: current_clock,
            target: *logical_clock,
        })?;
    let _ = simulator.advance_clock(delta)?;
    simulator.execute_checked(command, oracle)
}

fn encode_state(state: &FinancingDomainState) -> Vec<u8> {
    let mut bytes = Vec::new();
    state.encode_state(&mut bytes);
    bytes
}

fn refresh_quotes(sequence: u64, clean_marks: [i64; 2]) -> FinancingCommandV1 {
    FinancingCommandV1::RefreshQuotes {
        sequence,
        clean_marks,
    }
}

fn advance_tick(sequence: u64) -> FinancingCommandV1 {
    FinancingCommandV1::AdvanceTick { sequence }
}

fn advance_days(sequence: u64, days: u16) -> FinancingCommandV1 {
    FinancingCommandV1::AdvanceDays { sequence, days }
}

fn submit_margin_long(
    sequence: u64,
    account_index: u8,
    instrument_index: u8,
    limit_price_raw: i64,
    quantity_units: i64,
    leverage_half_units: u8,
) -> FinancingCommandV1 {
    FinancingCommandV1::SubmitMarginLong {
        sequence,
        account_index,
        instrument_index,
        limit_price_raw,
        quantity_units,
        leverage_half_units,
    }
}

fn submit_open_short(
    sequence: u64,
    account_index: u8,
    instrument_index: u8,
    limit_price_raw: i64,
    quantity_units: i64,
) -> FinancingCommandV1 {
    FinancingCommandV1::SubmitOpenShort {
        sequence,
        account_index,
        instrument_index,
        limit_price_raw,
        quantity_units,
    }
}

fn submit_close_short(
    sequence: u64,
    account_index: u8,
    instrument_index: u8,
    limit_price_raw: i64,
    quantity_units: i64,
) -> FinancingCommandV1 {
    FinancingCommandV1::SubmitCloseShort {
        sequence,
        account_index,
        instrument_index,
        limit_price_raw,
        quantity_units,
    }
}

fn queue_dividends(
    sequence: u64,
    account_index: u8,
    period_index: u64,
    attempt_number: u32,
) -> FinancingCommandV1 {
    FinancingCommandV1::QueueDividends {
        sequence,
        account_index,
        period_index,
        attempt_number,
    }
}

fn wallet_request(sequence: u64, job_id: u64) -> FinancingCommandV1 {
    FinancingCommandV1::WalletRequestHostEffect { sequence, job_id }
}

fn wallet_callbacks(
    sequence: u64,
    job_id: u64,
    outcomes: Vec<WalletEffectCallbackOutcomeV1>,
) -> FinancingCommandV1 {
    FinancingCommandV1::WalletDeliverCallbacks {
        sequence,
        job_id,
        outcomes,
    }
}

fn wallet_commit(sequence: u64, job_id: u64, mode: WalletEffectCommitModeV1) -> FinancingCommandV1 {
    FinancingCommandV1::WalletCommitCapacity {
        sequence,
        job_id,
        mode,
    }
}

fn wallet_compensate(sequence: u64, job_id: u64) -> FinancingCommandV1 {
    FinancingCommandV1::WalletRequestCompensation { sequence, job_id }
}

fn wallet_recover(sequence: u64, job_id: u64) -> FinancingCommandV1 {
    FinancingCommandV1::WalletRecoverCrash { sequence, job_id }
}

fn run_financing_matrix(seed: u64) -> TestOutput<MatrixOutcome> {
    let state = financing_state(seed, 4)?;
    let mut simulator =
        financing_simulator(seed, state, ControlledClock::new(1), FaultPlan::new())?;
    let oracle = MarginShortDividendOracle::new();
    let mut logical_clock = 1_u64;
    let evidence_hash = "a".repeat(64);
    let commands = vec![
        submit_margin_long(1, 0, 0, 2_000_000, 10, 10),
        submit_margin_long(1, 0, 0, 2_000_000, 10, 10),
        advance_tick(3),
        refresh_quotes(4, [104_000, 204_000]),
        queue_dividends(5, 0, 1, 1),
        queue_dividends(5, 0, 1, 1),
        wallet_request(6, 1),
        wallet_callbacks(7, 1, vec![WalletEffectCallbackOutcomeV1::Confirmed]),
        wallet_commit(8, 1, WalletEffectCommitModeV1::Success),
        wallet_commit(9, 1, WalletEffectCommitModeV1::Success),
        submit_open_short(10, 1, 1, 10_000, 5),
        advance_tick(11),
        refresh_quotes(12, [106_000, 208_000]),
        FinancingCommandV1::AccrueBorrowFee {
            sequence: 13,
            account_index: 1,
            instrument_index: 1,
            borrow_ordinal: 0,
        },
        FinancingCommandV1::AccrueBorrowFee {
            sequence: 13,
            account_index: 1,
            instrument_index: 1,
            borrow_ordinal: 0,
        },
        FinancingCommandV1::RecallBorrow {
            sequence: 15,
            account_index: 1,
            instrument_index: 1,
            borrow_ordinal: 0,
            buy_in_window_ticks: 2,
        },
        advance_tick(16),
        refresh_quotes(17, [106_000, 208_000]),
        advance_tick(18),
        refresh_quotes(19, [106_000, 208_000]),
        FinancingCommandV1::ExecuteBuyIn {
            sequence: 20,
            account_index: 1,
            instrument_index: 1,
            borrow_ordinal: 0,
            evidence_hash: evidence_hash.clone(),
        },
        FinancingCommandV1::ExecuteBuyIn {
            sequence: 20,
            account_index: 1,
            instrument_index: 1,
            borrow_ordinal: 0,
            evidence_hash: evidence_hash.clone(),
        },
        submit_margin_long(21, 0, 0, 10_000, 2, 10),
        FinancingCommandV1::CancelOrder {
            sequence: 22,
            account_index: 0,
            order_number: 2,
            expected_version: 1,
        },
        FinancingCommandV1::CancelOrder {
            sequence: 22,
            account_index: 0,
            order_number: 2,
            expected_version: 1,
        },
        advance_tick(23),
        submit_open_short(24, 0, 1, 10_000, 2),
        advance_tick(25),
        refresh_quotes(26, [106_000, 208_000]),
        submit_close_short(27, 0, 1, 2_000_000, 2),
        advance_tick(28),
    ];
    for (index, command) in commands.into_iter().enumerate() {
        let command_context = format!("{command:?}");
        let _ = execute_at_clock(&mut simulator, &mut logical_clock, &oracle, command).map_err(
            |error| format!("financing command {index} {command_context} failed: {error}"),
        )?;
        if index == 11 {
            let submission = simulator
                .state()
                .snapshot()
                .orders()
                .submissions()
                .iter()
                .find(|evidence| evidence.command().idempotency_key() == "fin-short-10");
            assert!(
                submission.is_some(),
                "short submission fin-short-10 was not accepted"
            );
            let submission = submission.ok_or("short submission missing")?;
            let order = simulator
                .state()
                .snapshot()
                .orders()
                .orders()
                .iter()
                .find(|order| order.order_id() == submission.order_id())
                .ok_or("short order missing")?;
            assert_eq!(order.status(), sxb_orders::OrderStatus::Completed);
            assert!(simulator
                .state()
                .snapshot()
                .short_position_books()
                .get("acct-sim-beta")
                .is_some_and(|book| !book.lots().is_empty()));
        }
    }
    oracle.verify_committed_state(simulator.state())?;
    let observation = simulator.state().wallet_job_observation(1)?;
    assert_eq!(observation.state, WalletEffectStateV1::Confirmed);
    assert!(observation.capacity_committed);
    assert_eq!(observation.external_wallet_effect_count, 1);
    assert_eq!(observation.capacity_commit_attempt_count, 1);
    assert_eq!(observation.capacity_commit_success_count, 1);
    assert_eq!(observation.duplicate_callback_count, 0);
    let account_alpha = "acct-sim-alpha";
    let alpha_projection = simulator
        .state()
        .runtime()
        .ledger()
        .account_projection(account_alpha);
    let loan_balance = alpha_projection.balance_of(AccountCode::MarginLoan);
    assert!(loan_balance.credit() > loan_balance.debit());
    assert!(
        simulator.state().runtime().position_quantity(
            account_alpha,
            "equity:sim-a",
            simulator.state().market().view(),
        )? >= 10
    );
    assert!(simulator
        .state()
        .snapshot()
        .short_position_books()
        .get("acct-sim-beta")
        .is_none_or(|book| book.lots().is_empty()));
    assert!(simulator
        .state()
        .snapshot()
        .short_position_books()
        .get(account_alpha)
        .is_none_or(|book| book.lots().is_empty()));
    let metrics = simulator.state().metrics();
    assert!(metrics.fills >= 4);
    assert!(metrics.borrow_contracts >= 2);
    assert!(metrics.ledger_transactions >= 10);
    assert!(metrics.dividend_jobs >= 1);
    assert_eq!(metrics.active_orders, 0);
    assert_eq!(metrics.held_reservations, 0);
    assert_eq!(metrics.held_margin_entries, 0);
    let buy_in_settlements = simulator
        .state()
        .snapshot()
        .ledger()
        .transactions_by_account()
        .values()
        .flatten()
        .filter(|transaction| {
            transaction.kind() == LedgerTransactionKind::TradeSettlement
                && transaction
                    .source_event_id()
                    .is_some_and(|fill_id| fill_id.starts_with("buy-in-fill-"))
        })
        .count();
    assert!(buy_in_settlements >= 1);

    let encoded = encode_state(simulator.state());
    let restored = FinancingDomainState::decode_state(&encoded)?;
    assert_eq!(
        restored.domain_state_hash(),
        simulator.state().domain_state_hash()
    );
    oracle.verify_committed_state(&restored)?;
    assert_eq!(
        restored.wallet_job_observation(1)?,
        simulator.state().wallet_job_observation(1)?
    );

    Ok(MatrixOutcome {
        state_hash: simulator.state_hash(),
        trajectory_hash: simulator.trajectory_hash(),
        metrics,
    })
}

#[test]
fn fixed_seed_financing_matrix_replays_and_closes_all_owners() -> TestResult {
    let seed = 9_810_221_u64;
    let first = run_financing_matrix(seed)?;
    let replay = run_financing_matrix(seed)?;
    assert_eq!(first, replay);
    let other = run_financing_matrix(seed.saturating_add(1))?;
    assert_ne!(first.state_hash, other.state_hash);
    assert_ne!(first.trajectory_hash, other.trajectory_hash);
    Ok(())
}

#[test]
fn forced_liquidation_settles_margin_and_restores() -> TestResult {
    let seed = 4_404_001_u64;
    let config = FinancingSimulationConfigV1::deterministic(Seed::new(seed))?
        .with_ticks_per_day(8)?
        .with_initial_cash(Money::from_minor_units(3_000_000))?;
    let state = FinancingDomainState::initialize(config)?;
    let mut simulator =
        financing_simulator(seed, state, ControlledClock::new(1), FaultPlan::new())?;
    let oracle = MarginShortDividendOracle::new();
    let mut logical_clock = 1_u64;
    let _ = execute_at_clock(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        submit_margin_long(1, 0, 0, 110_000, 100, 10),
    )?;
    let _ = execute_at_clock(&mut simulator, &mut logical_clock, &oracle, advance_tick(2))?;
    let account_id = "acct-sim-alpha";
    let initial_position = simulator.state().runtime().position_quantity(
        account_id,
        "equity:sim-a",
        simulator.state().market().view(),
    )?;
    let initial_loan = {
        let balance = simulator
            .state()
            .runtime()
            .ledger()
            .account_projection(account_id)
            .balance_of(AccountCode::MarginLoan);
        balance.credit().checked_sub(balance.debit())?
    };
    assert_eq!(initial_position, 100);
    assert!(initial_loan.minor_units() > 0);

    let mut sequence = 3_u64;
    let mut liquidation_settled = false;
    for step in 1_u64..=32 {
        let drop = step.checked_mul(3_000).ok_or("price drop overflow")?;
        let drop = i64::try_from(drop).map_err(|_| "price drop exceeds i64")?;
        let price = 100_000_i64.saturating_sub(drop).max(10_000);
        let _ = execute_at_clock(
            &mut simulator,
            &mut logical_clock,
            &oracle,
            refresh_quotes(sequence, [price, 200_000]),
        )?;
        sequence = sequence.checked_add(1).ok_or("sequence overflow")?;
        let requires_liquidation = simulator
            .state()
            .runtime()
            .stock_risk_result(account_id, simulator.state().market().view())?
            .snapshot()
            .is_some_and(|risk| risk.requires_liquidation());
        let _ = execute_at_clock(
            &mut simulator,
            &mut logical_clock,
            &oracle,
            advance_tick(sequence),
        )?;
        sequence = sequence.checked_add(1).ok_or("sequence overflow")?;
        let snapshot = simulator.state().snapshot();
        let plan = snapshot.liquidation_plans().get(account_id);
        let any_plan_fill = plan.is_some_and(|plan| {
            snapshot
                .orders()
                .fills()
                .iter()
                .any(|fill| plan.has_applied_fill(fill.command().fill_id()))
        });
        if any_plan_fill {
            liquidation_settled = true;
            break;
        }
        if !requires_liquidation && step > 16 {
            return Err("risk never reached liquidation threshold".into());
        }
    }
    assert!(
        liquidation_settled,
        "forced liquidation did not settle a completed fill"
    );
    let final_position = simulator.state().runtime().position_quantity(
        account_id,
        "equity:sim-a",
        simulator.state().market().view(),
    )?;
    assert!(final_position < initial_position);
    let final_loan = {
        let balance = simulator
            .state()
            .runtime()
            .ledger()
            .account_projection(account_id)
            .balance_of(AccountCode::MarginLoan);
        balance.credit().checked_sub(balance.debit())?
    };
    assert!(final_loan < initial_loan);
    assert!(simulator
        .state()
        .snapshot()
        .orders()
        .submissions()
        .iter()
        .any(|submission| submission
            .command()
            .idempotency_key()
            .starts_with("liquidation-order-")));
    oracle.verify_committed_state(simulator.state())?;

    let encoded = encode_state(simulator.state());
    let restored = FinancingDomainState::decode_state(&encoded)?;
    let restored_simulator = financing_simulator(
        seed,
        restored,
        ControlledClock::new(logical_clock),
        FaultPlan::new(),
    )?;
    assert_eq!(
        restored_simulator.state_hash(),
        simulator.state().domain_state_hash()
    );
    oracle.verify_committed_state(restored_simulator.state())?;
    Ok(())
}

fn one_dividend_job_fixture(
    seed: u64,
    faults: Vec<DividendWalletFaultDirectiveV1>,
) -> TestOutput<(Simulator<FinancingDomainState>, u64)> {
    let config = FinancingSimulationConfigV1::deterministic(Seed::new(seed))?
        .with_ticks_per_day(4)?
        .with_dividend_fault_template(faults)?;
    let state = FinancingDomainState::initialize(config)?;
    let mut simulator =
        financing_simulator(seed, state, ControlledClock::new(1), FaultPlan::new())?;
    let oracle = MarginShortDividendOracle::new();
    let mut logical_clock = 1_u64;
    let _ = execute_at_clock(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        submit_margin_long(1, 0, 0, 2_000_000, 10, 10),
    )?;
    let _ = execute_at_clock(&mut simulator, &mut logical_clock, &oracle, advance_tick(2))?;
    let _ = execute_at_clock(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        refresh_quotes(3, [110_000, 205_000]),
    )?;
    let _ = execute_at_clock(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        queue_dividends(4, 0, 1, 1),
    )?;
    assert_eq!(simulator.state().jobs().len(), 1);
    Ok((simulator, logical_clock))
}

#[test]
fn wallet_duplicate_and_out_of_order_callbacks_commit_once() -> TestResult {
    let seed = 7_700_101_u64;
    let (mut simulator, mut logical_clock) = one_dividend_job_fixture(
        seed,
        vec![
            DividendWalletFaultDirectiveV1 {
                step: 2,
                point: WalletEffectFaultPointV1::CallbackOutOfOrder,
            },
            DividendWalletFaultDirectiveV1 {
                step: 2,
                point: WalletEffectFaultPointV1::CallbackDuplicate,
            },
        ],
    )?;
    let oracle = MarginShortDividendOracle::new();
    let _ = execute_at_clock(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        wallet_request(5, 1),
    )?;
    let _ = execute_at_clock(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        wallet_callbacks(6, 1, vec![WalletEffectCallbackOutcomeV1::Confirmed]),
    )?;
    let after_callbacks = simulator.state().wallet_job_observation(1)?;
    assert_eq!(after_callbacks.state, WalletEffectStateV1::Confirmed);
    assert_eq!(after_callbacks.confirmed_callback_count, 1);
    assert_eq!(after_callbacks.duplicate_callback_count, 1);
    assert_eq!(after_callbacks.duplicate_delivery_count, 1);
    assert_eq!(after_callbacks.reordered_delivery_count, 2);

    let _ = execute_at_clock(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        wallet_commit(7, 1, WalletEffectCommitModeV1::Success),
    )?;
    let committed = simulator.state().wallet_job_observation(1)?;
    assert!(committed.capacity_committed);
    assert_eq!(committed.capacity_commit_attempt_count, 1);
    assert_eq!(committed.capacity_commit_success_count, 1);
    let committed_state_hash = simulator.state_hash();

    let _ = execute_at_clock(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        wallet_commit(8, 1, WalletEffectCommitModeV1::Success),
    )?;
    let _ = execute_at_clock(
        &mut simulator,
        &mut logical_clock,
        &oracle,
        wallet_callbacks(9, 1, vec![WalletEffectCallbackOutcomeV1::Confirmed]),
    )?;
    let replayed = simulator.state().wallet_job_observation(1)?;
    assert_eq!(replayed.capacity_commit_attempt_count, 1);
    assert_eq!(replayed.capacity_commit_success_count, 1);
    assert_eq!(replayed.confirmed_callback_count, 1);
    assert_eq!(replayed.duplicate_callback_count, 2);
    assert_eq!(replayed.external_wallet_effect_count, 1);
    assert_ne!(simulator.state_hash(), committed_state_hash);

    let encoded = encode_state(simulator.state());
    let restored = FinancingDomainState::decode_state(&encoded)?;
    oracle.verify_committed_state(&restored)?;
    assert_eq!(restored.wallet_job_observation(1)?, replayed);
    Ok(())
}

#[test]
fn wallet_crash_failure_and_panic_recover_without_retry() -> TestResult {
    let oracle = MarginShortDividendOracle::new();

    let (mut crashed, mut clock) = one_dividend_job_fixture(
        7_700_102,
        vec![DividendWalletFaultDirectiveV1 {
            step: 1,
            point: WalletEffectFaultPointV1::AfterHostEffect,
        }],
    )?;
    let _ = execute_at_clock(&mut crashed, &mut clock, &oracle, wallet_request(5, 1))?;
    let crashed_observation = crashed.state().wallet_job_observation(1)?;
    assert_eq!(crashed_observation.state, WalletEffectStateV1::Requested);
    assert_eq!(crashed_observation.external_wallet_effect_count, 1);
    assert_eq!(
        crashed_observation.crash.map(|record| record.point),
        Some(WalletEffectFaultPointV1::AfterHostEffect)
    );
    clock = clock.checked_add(1).ok_or("clock overflow")?;
    let current_clock = crashed.clock_now();
    let delta = clock.checked_sub(current_clock).ok_or("clock regression")?;
    let _ = crashed.advance_clock(delta)?;
    let rejected = crashed.execute_checked(
        wallet_commit(
            clock.checked_add(1).ok_or("sequence overflow")?,
            1,
            WalletEffectCommitModeV1::Success,
        ),
        &oracle,
    );
    assert!(matches!(
        rejected,
        Err(SimError::Machine(ref error)) if error.code() == "financing_wallet_crashed"
    ));
    assert_eq!(
        crashed.state().wallet_job_observation(1)?,
        crashed_observation
    );
    let _ = execute_at_clock(&mut crashed, &mut clock, &oracle, wallet_recover(6, 1))?;
    let recovered = crashed.state().wallet_job_observation(1)?;
    assert_eq!(recovered.state, WalletEffectStateV1::RecoveryRequired);
    assert_eq!(recovered.crash, None);
    assert_eq!(recovered.unknown_result_count, 1);
    assert_eq!(recovered.recovery_entry_count, 1);
    let restored = FinancingDomainState::decode_state(&encode_state(crashed.state()))?;
    oracle.verify_committed_state(&restored)?;
    assert_eq!(restored.wallet_job_observation(1)?, recovered);

    let _ = execute_at_clock(&mut crashed, &mut clock, &oracle, wallet_compensate(7, 1))?;
    let _ = execute_at_clock(
        &mut crashed,
        &mut clock,
        &oracle,
        wallet_callbacks(8, 1, vec![WalletEffectCallbackOutcomeV1::Compensated]),
    )?;
    let compensated = crashed.state().wallet_job_observation(1)?;
    assert_eq!(compensated.state, WalletEffectStateV1::Compensated);
    assert!(!compensated.candidate_present);
    assert_eq!(compensated.external_compensation_count, 1);
    let _ = execute_at_clock(
        &mut crashed,
        &mut clock,
        &oracle,
        wallet_commit(9, 1, WalletEffectCommitModeV1::Success),
    )?;
    let after_rejected_commit = crashed.state().wallet_job_observation(1)?;
    assert_eq!(after_rejected_commit.capacity_commit_attempt_count, 0);
    assert!(!after_rejected_commit.capacity_committed);

    let (mut failed_commit, mut failure_clock) = one_dividend_job_fixture(
        7_700_103,
        vec![DividendWalletFaultDirectiveV1 {
            step: 3,
            point: WalletEffectFaultPointV1::AfterCapacityCommit,
        }],
    )?;
    let _ = execute_at_clock(
        &mut failed_commit,
        &mut failure_clock,
        &oracle,
        wallet_request(5, 1),
    )?;
    let _ = execute_at_clock(
        &mut failed_commit,
        &mut failure_clock,
        &oracle,
        wallet_callbacks(6, 1, vec![WalletEffectCallbackOutcomeV1::Confirmed]),
    )?;
    let _ = execute_at_clock(
        &mut failed_commit,
        &mut failure_clock,
        &oracle,
        wallet_commit(7, 1, WalletEffectCommitModeV1::Failure),
    )?;
    let failed_observation = failed_commit.state().wallet_job_observation(1)?;
    assert_eq!(
        failed_observation.state,
        WalletEffectStateV1::RecoveryRequired
    );
    assert_eq!(failed_observation.capacity_commit_attempt_count, 1);
    assert_eq!(failed_observation.capacity_commit_success_count, 0);
    assert!(!failed_observation.capacity_committed);
    assert_eq!(
        failed_observation.crash.map(|record| record.point),
        Some(WalletEffectFaultPointV1::AfterCapacityCommit)
    );
    let _ = execute_at_clock(
        &mut failed_commit,
        &mut failure_clock,
        &oracle,
        wallet_recover(8, 1),
    )?;
    let _ = execute_at_clock(
        &mut failed_commit,
        &mut failure_clock,
        &oracle,
        wallet_commit(9, 1, WalletEffectCommitModeV1::Success),
    )?;
    let no_retry = failed_commit.state().wallet_job_observation(1)?;
    assert_eq!(no_retry.capacity_commit_attempt_count, 1);
    assert_eq!(no_retry.capacity_commit_success_count, 0);
    oracle.verify_committed_state(failed_commit.state())?;

    let (mut panicked, mut panic_clock) = one_dividend_job_fixture(7_700_104, Vec::new())?;
    let _ = execute_at_clock(
        &mut panicked,
        &mut panic_clock,
        &oracle,
        wallet_request(5, 1),
    )?;
    let _ = execute_at_clock(
        &mut panicked,
        &mut panic_clock,
        &oracle,
        wallet_callbacks(6, 1, vec![WalletEffectCallbackOutcomeV1::Confirmed]),
    )?;
    let _ = execute_at_clock(
        &mut panicked,
        &mut panic_clock,
        &oracle,
        wallet_commit(7, 1, WalletEffectCommitModeV1::Panic),
    )?;
    let panic_observation = panicked.state().wallet_job_observation(1)?;
    assert_eq!(
        panic_observation.state,
        WalletEffectStateV1::RecoveryRequired
    );
    assert_eq!(panic_observation.capacity_commit_attempt_count, 1);
    assert_eq!(panic_observation.capacity_commit_success_count, 0);
    assert!(!panic_observation.candidate_present);
    oracle.verify_committed_state(panicked.state())?;
    Ok(())
}

fn persistence_script() -> Vec<FinancingCommandV1> {
    vec![
        submit_margin_long(1, 0, 0, 2_000_000, 10, 10),
        advance_tick(2),
        refresh_quotes(3, [110_000, 205_000]),
        queue_dividends(4, 0, 1, 1),
        wallet_request(5, 1),
        wallet_callbacks(6, 1, vec![WalletEffectCallbackOutcomeV1::Confirmed]),
        wallet_commit(7, 1, WalletEffectCommitModeV1::Success),
        submit_open_short(8, 1, 1, 10_000, 3),
        advance_tick(9),
    ]
}

struct PersistenceRun {
    simulator: Simulator<FinancingDomainState>,
    receipts: Vec<StepReceipt>,
}

fn run_persistence_script(
    seed: u64,
    commands: &[FinancingCommandV1],
    fault: Option<(u64, FaultPoint)>,
) -> TestOutput<PersistenceRun> {
    let mut plan = FaultPlan::new();
    if let Some((step, point)) = fault {
        plan.schedule(step, point)?;
    }
    let state = financing_state(seed, 4)?;
    let mut simulator = financing_simulator(seed, state, ControlledClock::new(1), plan)?;
    let oracle = MarginShortDividendOracle::new();
    let mut logical_clock = 1_u64;
    let mut receipts = Vec::new();
    for command in commands.iter().cloned() {
        let receipt = execute_at_clock(&mut simulator, &mut logical_clock, &oracle, command)?;
        receipts.push(receipt);
        if receipt.step.checked_rem(4) == Some(0) {
            simulator.checkpoint()?;
        }
    }
    Ok(PersistenceRun {
        simulator,
        receipts,
    })
}

#[test]
fn persistence_fault_matrix_and_corrupt_saves_fail_closed() -> TestResult {
    let seed = 8_800_201_u64;
    let commands = persistence_script();
    let baseline = run_persistence_script(seed, &commands, None)?;
    let fault_step = 7_u64;
    let fault_index = usize::try_from(fault_step.checked_sub(1).ok_or("fault index underflow")?)?;
    let resume_new_index = fault_index.checked_add(1).ok_or("resume index overflow")?;
    for point in [
        FaultPoint::BeforeCommit,
        FaultPoint::AfterCommit,
        FaultPoint::BeforePersistence,
        FaultPoint::AfterPersistence,
    ] {
        let state = financing_state(seed, 4)?;
        let mut plan = FaultPlan::new();
        plan.schedule(fault_step, point)?;
        let mut simulator = financing_simulator(seed, state, ControlledClock::new(1), plan)?;
        let oracle = MarginShortDividendOracle::new();
        let mut logical_clock = 1_u64;
        for command in commands.iter().take(fault_index).cloned() {
            let receipt = execute_at_clock(&mut simulator, &mut logical_clock, &oracle, command)?;
            if receipt.step.checked_rem(4) == Some(0) {
                simulator.checkpoint()?;
            }
        }
        let fault_command = commands
            .get(fault_index)
            .cloned()
            .ok_or("fault command is missing")?;
        assert!(matches!(
            execute_at_clock(&mut simulator, &mut logical_clock, &oracle, fault_command),
            Err(SimError::FaultTriggered { step, point: hit })
                if step == fault_step && hit == point
        ));
        let report = simulator.recover()?;
        let expected_receipt = if point == FaultPoint::AfterPersistence {
            baseline
                .receipts
                .get(fault_index)
                .ok_or("baseline fault receipt missing")?
        } else {
            let prior_index = fault_index.checked_sub(1).ok_or("prior index underflow")?;
            baseline
                .receipts
                .get(prior_index)
                .ok_or("baseline prior receipt missing")?
        };
        assert_eq!(report.recovered_step, expected_receipt.step);
        assert_eq!(report.recovered_clock_now, expected_receipt.clock_now);
        assert_eq!(report.recovered_state_hash, expected_receipt.state_hash);
        assert_eq!(
            report.recovered_trajectory_hash,
            expected_receipt.trajectory_hash
        );
        assert_eq!(
            report.replayed_entries,
            if point == FaultPoint::AfterPersistence {
                3
            } else {
                2
            }
        );
        oracle.verify_committed_state(simulator.state())?;
        if point != FaultPoint::AfterPersistence {
            logical_clock = report.recovered_clock_now;
        }
        let resume_index = if point == FaultPoint::AfterPersistence {
            resume_new_index
        } else {
            fault_index
        };
        for command in commands.iter().skip(resume_index).cloned() {
            let receipt = execute_at_clock(&mut simulator, &mut logical_clock, &oracle, command)?;
            if receipt.step.checked_rem(4) == Some(0) {
                simulator.checkpoint()?;
            }
        }
        assert_eq!(simulator.state_hash(), baseline.simulator.state_hash());
        assert_eq!(
            simulator.trajectory_hash(),
            baseline.simulator.trajectory_hash()
        );
        oracle.verify_committed_state(simulator.state())?;
        assert_eq!(
            simulator.state().domain_state_hash(),
            baseline.simulator.state_hash()
        );
    }

    let encoded = encode_state(baseline.simulator.state());
    let decoded = FinancingDomainState::decode_state(&encoded)?;
    assert_eq!(
        decoded.domain_state_hash(),
        baseline.simulator.state().domain_state_hash()
    );
    let oracle = MarginShortDividendOracle::new();
    oracle.verify_committed_state(&decoded)?;

    let mut variants = Vec::new();
    variants.push(encoded[..encoded.len().saturating_sub(1)].to_vec());
    variants.push(encoded[..20.min(encoded.len())].to_vec());
    variants.push({
        let mut value = encoded.clone();
        value.push(0);
        value
    });
    variants.push({
        let mut value = encoded.clone();
        if let Some(first) = value.first_mut() {
            *first = 99;
        }
        value
    });
    variants.push({
        let mut value = encoded.clone();
        if let Some(last) = value.last_mut() {
            *last ^= 0x40;
        }
        value
    });
    variants.push({
        let mut value = encoded.clone();
        let middle = value.len().checked_div(2).ok_or("middle index overflow")?;
        if let Some(byte) = value.get_mut(middle) {
            *byte ^= 0x80;
        }
        value
    });
    for damaged in variants {
        assert!(FinancingDomainState::decode_state(&damaged).is_err());
    }

    let original_bytes = encode_state(baseline.simulator.state());
    let decoded_original = FinancingDomainState::decode_state(&original_bytes)?;
    let mut first = financing_simulator(
        seed,
        baseline.simulator.state().clone(),
        ControlledClock::new(100),
        FaultPlan::new(),
    )?;
    let mut second = financing_simulator(
        seed,
        decoded_original,
        ControlledClock::new(100),
        FaultPlan::new(),
    )?;
    let command = advance_days(100, 1);
    let first_receipt = first.execute_checked(command.clone(), &oracle)?;
    let second_receipt = second.execute_checked(command, &oracle)?;
    assert_eq!(first_receipt.state_hash, second_receipt.state_hash);
    assert_eq!(first.state_hash(), second.state_hash());
    assert_eq!(first.state().metrics(), second.state().metrics());
    Ok(())
}

struct LongRunOutcome {
    state_hash: HashDigest,
    metrics: FinancingDomainMetrics,
    reload_count: u32,
    max_state_bytes: usize,
    max_disk_files: usize,
    max_disk_bytes: u64,
    committed_jobs: usize,
}

fn next_sequence(sequence: &mut u64) -> TestOutput<u64> {
    let value = *sequence;
    *sequence = sequence.checked_add(1).ok_or("sequence overflow")?;
    Ok(value)
}

fn run_long_run(seed: u64, reload: bool) -> TestOutput<LongRunOutcome> {
    let state = financing_state(seed, 1)?;
    let mut simulator =
        financing_simulator(seed, state, ControlledClock::new(0), FaultPlan::new())?;
    let temporary_directory = TemporaryDirectory::new()?;
    let store_root = temporary_directory.path().join("host-effect-store");
    let oracle = MarginShortDividendOracle::new();
    let mut logical_clock = 0_u64;
    let mut rng = SplitMix64::from_seed(Seed::new(seed ^ 0xa5a5_5a5a_1357_9bdf));
    let mut sequence = 1_u64;
    let reload_thresholds = [250_u64, 500, 750, 1_000];
    let mut next_reload_threshold = 0_usize;
    let mut reload_count = 0_u32;
    let mut max_state_bytes = encode_state(simulator.state()).len();
    let mut max_disk_files = 0_usize;
    let mut max_disk_bytes = 0_u64;
    let mut elapsed_days = 0_u64;
    let mut block_index = 0_u64;
    while elapsed_days < 1_000 {
        let remaining = 1_000_u64
            .checked_sub(elapsed_days)
            .ok_or("remaining days underflow")?;
        let block_days = remaining.min(30);
        let long_instrument =
            u8::try_from(block_index.checked_rem(2).ok_or("instrument remainder")?)?;
        let short_instrument = 1_u8
            .checked_sub(long_instrument)
            .ok_or("short instrument underflow")?;
        let long_quantity = i64::try_from(rng.next_bounded(5)?.checked_add(1).ok_or("quantity")?)?;
        let short_quantity = i64::try_from(rng.next_bounded(5)?.checked_add(1).ok_or("quantity")?)?;
        let _ = execute_at_clock(
            &mut simulator,
            &mut logical_clock,
            &oracle,
            submit_margin_long(
                next_sequence(&mut sequence)?,
                0,
                long_instrument,
                1_000_000,
                long_quantity,
                4,
            ),
        )?;
        let _ = execute_at_clock(
            &mut simulator,
            &mut logical_clock,
            &oracle,
            submit_open_short(
                next_sequence(&mut sequence)?,
                1,
                short_instrument,
                10_000,
                short_quantity,
            ),
        )
        .map_err(|error| format!("block {block_index} submit open short failed: {error}"))?;
        let _ = execute_at_clock(
            &mut simulator,
            &mut logical_clock,
            &oracle,
            advance_days(next_sequence(&mut sequence)?, 1),
        )
        .map_err(|error| format!("block {block_index} first advance day failed: {error}"))?;
        let first_job_id = simulator.state().next_job_id();
        let period = block_index.checked_add(1).ok_or("period overflow")?;
        let _ = execute_at_clock(
            &mut simulator,
            &mut logical_clock,
            &oracle,
            queue_dividends(next_sequence(&mut sequence)?, 0, period, 1),
        )?;
        let _ = execute_at_clock(
            &mut simulator,
            &mut logical_clock,
            &oracle,
            queue_dividends(next_sequence(&mut sequence)?, 1, period, 1),
        )?;
        let next_job_id = simulator.state().next_job_id();
        for job_id in first_job_id..next_job_id {
            let _ = execute_at_clock(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                wallet_request(next_sequence(&mut sequence)?, job_id),
            )?;
            let _ = execute_at_clock(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                wallet_callbacks(
                    next_sequence(&mut sequence)?,
                    job_id,
                    vec![WalletEffectCallbackOutcomeV1::Confirmed],
                ),
            )?;
            let _ = execute_at_clock(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                wallet_commit(
                    next_sequence(&mut sequence)?,
                    job_id,
                    WalletEffectCommitModeV1::Success,
                ),
            )?;
        }
        if block_index.checked_rem(8) == Some(0) {
            let request_id = format!("long-run-wallet-deposit-{block_index}");
            let _ = execute_at_clock(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::WalletShortPrepare {
                    sequence: next_sequence(&mut sequence)?,
                    request_id,
                    account_index: 0,
                    mode: WalletShortTransactionModeV1::Deposit,
                    requested_minor_units: 1_000,
                    observed_wallet_balance_minor_units: 10_000_000,
                },
            )?;
            let status = simulator
                .state()
                .wallet_short_status()
                .ok_or("long-run wallet short plan is missing")?;
            let callback = WalletEffectCallbackV1::new(
                status.operation_id().to_owned(),
                status.attempt_id().to_owned(),
                status.idempotency_token().to_owned(),
                status.request_fingerprint().to_owned(),
                WalletEffectCallbackOutcomeV1::Confirmed,
            )?;
            let _ = execute_at_clock(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                FinancingCommandV1::WalletShortCompleteEffect {
                    sequence: next_sequence(&mut sequence)?,
                    callback,
                    host_diagnostic_code: None,
                    commit_mode: WalletShortCommitModeV1::RuntimeCommit,
                },
            )?;
            assert!(simulator.state().wallet_short_status().is_none());
        }
        if block_index.checked_rem(4) == Some(0) {
            let _ = execute_at_clock(
                &mut simulator,
                &mut logical_clock,
                &oracle,
                queue_dividends(next_sequence(&mut sequence)?, 0, period, 1),
            )?;
        }
        if let Some(remaining_days) = block_days.checked_sub(1) {
            if remaining_days > 0 {
                let remaining_days = u16::try_from(remaining_days)?;
                let _ = execute_at_clock(
                    &mut simulator,
                    &mut logical_clock,
                    &oracle,
                    advance_days(next_sequence(&mut sequence)?, remaining_days),
                )?;
            }
        }
        elapsed_days = elapsed_days
            .checked_add(block_days)
            .ok_or("elapsed day overflow")?;
        block_index = block_index.checked_add(1).ok_or("block index overflow")?;
        while next_reload_threshold < reload_thresholds.len()
            && reload_thresholds
                .get(next_reload_threshold)
                .copied()
                .is_some_and(|threshold| elapsed_days >= threshold)
        {
            simulator.checkpoint()?;
            let encoded = encode_state(simulator.state());
            max_state_bytes = max_state_bytes.max(encoded.len());
            let restored = FinancingDomainState::decode_state(&encoded)?;
            assert_eq!(
                restored.domain_state_hash(),
                simulator.state().domain_state_hash()
            );
            oracle.verify_committed_state(&restored)?;
            if reload {
                let checkpoint = simulator.encode_checkpoint()?;
                let mut store = HostEffectDiskStoreV1::open(store_root.as_path())?;
                let _ = store.commit(&checkpoint)?;
                let (files, bytes) = store.physical_stats()?;
                max_disk_files = max_disk_files.max(files);
                max_disk_bytes = max_disk_bytes.max(bytes);
                let loaded = store
                    .load()?
                    .ok_or("long-run real-disk checkpoint is missing")?;
                drop(store);
                simulator = Simulator::restore_checkpoint(&loaded, FaultPlan::new())?;
                assert_eq!(
                    simulator.state().domain_state_hash(),
                    restored.domain_state_hash()
                );
                reload_count = reload_count.checked_add(1).ok_or("reload count overflow")?;
            }
            next_reload_threshold = next_reload_threshold
                .checked_add(1)
                .ok_or("reload threshold overflow")?;
        }
    }

    oracle.verify_committed_state(simulator.state())?;
    let market = simulator.state().market();
    assert_eq!(market.clock().day_id(), 1_001);
    assert_eq!(market.ledger_tick(), 1_000);
    let metrics = simulator.state().metrics();
    assert!(metrics.dividend_jobs >= 60);
    assert!(metrics.fills >= 60);
    assert!(metrics.ledger_transactions >= 150);
    assert!(metrics.historical_evidence_len() >= 250);
    assert!(metrics.working_set_len() <= 32);
    assert_eq!(metrics.active_orders, 0);
    assert_eq!(metrics.held_reservations, 0);
    assert_eq!(metrics.held_margin_entries, 0);
    assert_eq!(metrics.active_borrow_reservations, 0);
    assert_eq!(metrics.short_lots, 0);
    assert!(simulator.state().wallet_short_status().is_none());
    assert_eq!(simulator.state().wallet_short_trace_len(), 0);

    let mut committed_jobs = 0_usize;
    for job_id in simulator.state().jobs().keys() {
        let observation = simulator.state().wallet_job_observation(*job_id)?;
        assert!(observation.capacity_committed);
        assert_eq!(observation.external_wallet_effect_count, 1);
        assert_eq!(observation.capacity_commit_attempt_count, 1);
        assert_eq!(observation.capacity_commit_success_count, 1);
        committed_jobs = committed_jobs
            .checked_add(1)
            .ok_or("committed job count overflow")?;
    }
    assert_eq!(committed_jobs, metrics.dividend_jobs);
    assert_eq!(
        reload_count,
        if reload {
            u32::try_from(reload_thresholds.len())?
        } else {
            0
        }
    );
    Ok(LongRunOutcome {
        state_hash: simulator.state().domain_state_hash(),
        metrics,
        reload_count,
        max_state_bytes,
        max_disk_files,
        max_disk_bytes,
        committed_jobs,
    })
}

#[test]
fn thousand_day_multi_reload_preserves_state_and_growth() -> TestResult {
    let seed = 10_001_337_u64;
    let outcome = run_long_run(seed, true)?;
    assert_eq!(outcome.reload_count, 4);
    assert!(outcome.max_state_bytes > 10_000);
    assert_eq!(outcome.max_disk_files, 4);
    assert!(outcome.max_disk_bytes > 10_000);
    assert_eq!(outcome.committed_jobs, outcome.metrics.dividend_jobs);
    assert_ne!(outcome.state_hash, HashDigest::ZERO);
    Ok(())
}

#[test]
fn oracle_rejects_mismatched_command_and_context_hash() -> TestResult {
    let seed = 11_002_009_u64;
    let before = financing_state(seed, 4)?;
    let command = advance_tick(1);
    let mut encoded = Vec::new();
    command.encode(&mut encoded);
    assert_eq!(FinancingCommandV1::decode(&encoded)?, command);
    let truncated = encoded
        .get(..encoded.len().saturating_sub(1))
        .ok_or("encoded command is empty")?;
    assert!(FinancingCommandV1::decode(truncated).is_err());
    let mut wrong_version = encoded;
    if let Some(version) = wrong_version.first_mut() {
        *version = 99;
    }
    assert!(FinancingCommandV1::decode(&wrong_version).is_err());

    let after = before.transition(&command)?;
    let context = OracleContext {
        seed: Seed::new(seed),
        step: 1,
        clock_now: 1,
        state_hash: after.domain_state_hash(),
        trajectory_hash: TrajectoryHash::genesis(Seed::new(seed), before.domain_state_hash()),
    };
    let oracle = MarginShortDividendOracle::new();
    oracle.verify_transition(&context, &before, &command, &after)?;
    assert!(oracle
        .verify_transition(
            &context,
            &before,
            &refresh_quotes(1, [111_000, 206_000]),
            &after,
        )
        .is_err());
    let wrong_context = OracleContext {
        state_hash: HashDigest::ZERO,
        ..context
    };
    assert!(oracle.verify_invariants(&wrong_context, &after).is_err());
    Ok(())
}
