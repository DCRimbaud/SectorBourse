//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/tests/domain_long_run_oracle.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   通过公开仿真接口驱动唯一 `LiveMarketStateV1` 与 `LiveCashStockRuntimeV1`，验证现金订单、
//!   预占、成交、撤单、充提、风险投影、跨日推进、故障恢复和固定 seed 高密度事件洪峰。
//!
//! 边界与不变量：
//!   测试只读取公开快照和指标，不直接改写账本、订单或持仓索引；重复事件和同 tick 刷新不得
//!   重复扩张持久历史，活动订单、预占、工作集与未检查点日志必须保持当前有界语义。
//!
//! 失败语义：
//!   任一跨 owner 闭包、资金/持仓/预占/风险方程、状态 hash、逐字节重载或拒绝原子性偏差都会
//!   直接失败；被拒绝命令不得推进仿真步、轨迹 hash 或已提交快照。
//!
//! 最近修改：2026-12-21 21:28:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use sxb_orders::{OrderCancelCommandV1, OrderCommandStatus, OrderReasonCode, OrderStatus};
use sxb_risk::StockRiskResultV1;
use sxb_sim::{
    hash_command, ControlledClock, DeterministicCommand, DeterministicMachine, DomainCommand,
    DomainSimulationConfig, DomainStateMetrics, FaultPlan, FaultPoint, HashDigest,
    IndependentOracle, LiveDomainOracle, LiveDomainState, OracleContext, Seed, SimError, Simulator,
    SplitMix64, TrajectoryHash, DOMAIN_ACCOUNT_IDS,
};
use sxb_types::{Money, OrderSide};

const CHECKPOINT_INTERVAL: u64 = 128;
const MATRIX_CHECKPOINT_INTERVAL: u64 = 16;
const MAX_ACTIVE_ORDERS_TOTAL: usize = 32;
const MAX_WORKING_SET: usize = 40;
const FLOOD_MARKET_DAYS: usize = 3;
const FLOOD_TICKS_PER_DAY: u32 = 4;
const FLOOD_HIGH_DENSITY_TICKS: u32 = 3;
const FLOOD_CHECKPOINT_INTERVAL: u64 = 48;
const FLOOD_BUY_LIMIT_RAW: i64 = 2_000_000;
const FLOOD_SELL_LIMIT_RAW: i64 = 10_000;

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

fn flood_price_shift(
    rng: &mut SplitMix64,
    bound: u64,
    bias: i64,
    step: i64,
) -> Result<i64, Box<dyn std::error::Error>> {
    i64::try_from(rng.next_bounded(bound)?)?
        .checked_sub(bias)
        .ok_or("flood price shift bias overflow")?
        .checked_mul(step)
        .ok_or_else(|| "flood price shift multiplication overflow".into())
}

fn make_event_flood_script(seed: u64) -> Result<Vec<DomainCommand>, Box<dyn std::error::Error>> {
    let config = DomainSimulationConfig::deterministic(Seed::new(seed))?
        .with_ticks_per_day(FLOOD_TICKS_PER_DAY)?;
    let base_marks = config.base_clean_marks();
    let mut rng = SplitMix64::from_seed(Seed::new(seed ^ 0x51a7_f100_d002_7c41));
    let mut sequence = Sequence::new();
    let mut order_numbers = [1_u64; 2];
    let mut commands = Vec::new();

    for day in 0..FLOOD_MARKET_DAYS {
        for local_tick in 0..FLOOD_TICKS_PER_DAY {
            let day_offset = day
                .checked_mul(
                    usize::try_from(FLOOD_TICKS_PER_DAY)
                        .map_err(|_| "flood ticks per day exceeds usize")?,
                )
                .ok_or("flood market-day index overflow")?;
            let local_offset = usize::try_from(local_tick)?;
            let batch_index = day_offset
                .checked_add(local_offset)
                .ok_or("flood batch index overflow")?;
            let first_shift = (
                flood_price_shift(&mut rng, 7, 3, 250)?,
                flood_price_shift(&mut rng, 7, 3, 250)?,
            );
            let marks_first = [
                base_marks[0]
                    .checked_add(first_shift.0)
                    .ok_or("flood first mark overflow")?,
                base_marks[1]
                    .checked_add(first_shift.1)
                    .ok_or("flood second mark overflow")?,
            ];
            let second_shift = (
                flood_price_shift(&mut rng, 5, 2, 125)?,
                flood_price_shift(&mut rng, 5, 2, 125)?,
            );
            let marks_second = [
                marks_first[0]
                    .checked_add(second_shift.0)
                    .ok_or("flood second-phase mark overflow")?,
                marks_first[1]
                    .checked_add(second_shift.1)
                    .ok_or("flood second-phase mark overflow")?,
            ];

            commands.push(DomainCommand::RefreshQuotes {
                sequence: sequence.take()?,
                clean_a: marks_first[0],
                clean_b: marks_first[1],
            });

            if local_tick < FLOOD_HIGH_DENSITY_TICKS {
                let mut submissions = Vec::new();
                for account_index in 0_u8..2 {
                    for slot in 0_u8..6 {
                        let quantity_basis = match slot {
                            0 | 2 => 4,
                            1 | 3 => 3,
                            _ => 2,
                        };
                        let quantity_units = i64::try_from(rng.next_bounded(quantity_basis)?)?
                            .checked_add(1)
                            .ok_or("flood quantity overflow")?;
                        let (side, instrument_index) = match slot {
                            0 => (OrderSide::Buy, 0),
                            1 => (OrderSide::Sell, 0),
                            2 => (OrderSide::Buy, 1),
                            3 => (OrderSide::Sell, 1),
                            4 => (
                                OrderSide::Buy,
                                u8::try_from(
                                    batch_index
                                        .checked_add(usize::from(account_index))
                                        .ok_or("flood instrument index overflow")?
                                        .checked_rem(2)
                                        .ok_or("flood instrument remainder is unavailable")?,
                                )?,
                            ),
                            _ => (
                                OrderSide::Sell,
                                u8::try_from(
                                    batch_index
                                        .checked_add(usize::from(account_index))
                                        .and_then(|value| value.checked_add(1))
                                        .ok_or("flood sell instrument index overflow")?
                                        .checked_rem(2)
                                        .ok_or("flood sell instrument remainder is unavailable")?,
                                )?,
                            ),
                        };
                        let order_number = order_numbers[usize::from(account_index)];
                        order_numbers[usize::from(account_index)] = order_number
                            .checked_add(1)
                            .ok_or("flood order number overflow")?;
                        let command = DomainCommand::SubmitCash {
                            sequence: sequence.take()?,
                            account_index,
                            instrument_index,
                            side,
                            limit_price_raw: match side {
                                OrderSide::Buy => FLOOD_BUY_LIMIT_RAW,
                                OrderSide::Sell => FLOOD_SELL_LIMIT_RAW,
                            },
                            quantity_units,
                        };
                        submissions.push((account_index, slot, order_number, command));
                    }
                }

                for (_, _, _, command) in submissions.iter().take(4) {
                    commands.push(command.clone());
                }
                // 同一 tick 的重复报价不得扩张价格历史样本。
                commands.push(DomainCommand::RefreshQuotes {
                    sequence: sequence.take()?,
                    clean_a: marks_first[0],
                    clean_b: marks_first[1],
                });
                for (_, _, _, command) in submissions.iter().skip(4) {
                    commands.push(command.clone());
                }
                let replayed_submission = submissions
                    .first()
                    .map(|(_, _, _, command)| command.clone())
                    .ok_or("flood submission list is empty")?;
                commands.push(replayed_submission);

                let account_index =
                    u8::try_from(batch_index.checked_rem(2).ok_or("flood cash account")?)?;
                let cash_adjustment = DomainCommand::CashAdjustment {
                    sequence: sequence.take()?,
                    account_index,
                    deposit: batch_index.checked_rem(2) == Some(0),
                    amount_minor: i64::try_from(rng.next_bounded(4)?)?
                        .checked_mul(125_000)
                        .and_then(|value| value.checked_add(350_000))
                        .ok_or("flood cash adjustment overflow")?,
                };
                commands.push(cash_adjustment.clone());
                if batch_index.checked_rem(3) == Some(0) {
                    commands.push(cash_adjustment);
                }

                if batch_index == 0 {
                    for (account_index, slot, order_number, _) in &submissions {
                        if (*account_index == 0 && *slot != 0)
                            || (*account_index == 1 && *slot != 3)
                        {
                            continue;
                        }
                        let cancel = DomainCommand::CancelOrder {
                            sequence: sequence.take()?,
                            account_index: *account_index,
                            order_number: *order_number,
                            expected_version: 1,
                        };
                        commands.push(cancel.clone());
                        commands.push(cancel);
                    }
                }
            }

            commands.push(DomainCommand::RefreshQuotes {
                sequence: sequence.take()?,
                clean_a: marks_second[0],
                clean_b: marks_second[1],
            });
            let advance = DomainCommand::AdvanceTick {
                sequence: sequence.take()?,
            };
            commands.push(advance.clone());
            commands.push(advance);
        }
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

fn encode_domain_state(state: &LiveDomainState) -> Vec<u8> {
    let mut output = Vec::new();
    state.encode_state(&mut output);
    output
}

fn assert_risk_closures(state: &LiveDomainState) -> Result<(), Box<dyn std::error::Error>> {
    for account_id in DOMAIN_ACCOUNT_IDS {
        let result = state
            .runtime()
            .stock_risk_result(account_id, state.market().view())?;
        let StockRiskResultV1::Available(risk) = result else {
            return Err(format!("risk projection is unavailable for {account_id}").into());
        };
        let (cash_free, cash_reserved_order) =
            state.runtime().cash_free_and_reserved(account_id)?;
        assert_eq!(risk.cash_free(), cash_free);
        assert_eq!(risk.cash_reserved_order(), cash_reserved_order);
        assert_eq!(risk.cash(), cash_free.checked_add(cash_reserved_order)?);
        assert_eq!(
            risk.gross_exposure(),
            risk.long_risk_value()
                .checked_add(risk.short_risk_value())?
        );
        assert_eq!(
            risk.net_exposure(),
            risk.long_risk_value()
                .checked_sub(risk.short_risk_value())?
        );
        assert_eq!(
            risk.risk_buffer(),
            risk.margin_equity()
                .checked_sub(risk.maintenance_margin())?
        );
        let expected_available = risk
            .margin_equity()
            .checked_sub(risk.initial_margin())?
            .checked_sub(risk.reserved_margin_capacity())?
            .checked_sub(risk.cash_reserved_order())?;
        // 浮盈不能增加新开仓购买力；只有成本权益低于市值权益时产生的未实现收益
        // 需要从市场口径可用保证金中扣除，浮亏仍自然削减额度。
        let cost_basis_equity = state.runtime().stock_risk_cost_basis_equity(account_id)?;
        let unrealized_gain = if cost_basis_equity < risk.margin_equity() {
            risk.margin_equity().checked_sub(cost_basis_equity)?
        } else {
            Money::zero()
        };
        let expected_available = expected_available
            .checked_sub(unrealized_gain)?
            .minor_units()
            .max(0);
        assert_eq!(risk.available_margin().minor_units(), expected_available);
    }
    Ok(())
}

fn assert_stale_cancel_rejected_without_mutation(
    state: &LiveDomainState,
) -> Result<(), Box<dyn std::error::Error>> {
    let order = state
        .snapshot()
        .orders()
        .orders()
        .iter()
        .find(|order| order.status() == OrderStatus::Active)
        .ok_or("flood has no active order for stale-cancel rejection")?;
    let market = state.market();
    let mut runtime = state.runtime().clone();
    let before = runtime.capture_snapshot()?;
    let stale_tick = market
        .ledger_tick()
        .checked_add(1)
        .ok_or("stale-cancel tick overflow")?;
    let command = OrderCancelCommandV1::new(
        order.account_id().to_owned(),
        order.order_id().to_owned(),
        order.version(),
        OrderStatus::Cancelled,
        OrderReasonCode::UserCancelled,
        stale_tick,
        runtime.generation_id(),
        format!("flood-stale-cancel-{}", order.order_id()),
        0,
    )?;
    let result = runtime.cancel(&command, market.view())?;
    assert_eq!(result.status(), OrderCommandStatus::Rejected);
    assert_eq!(result.reason_code(), Some(OrderReasonCode::StaleVersion));
    assert_eq!(runtime.capture_snapshot()?, before);
    Ok(())
}

fn checkpoint_and_verify_flood(
    simulator: &mut Simulator<LiveDomainState>,
    reload: bool,
) -> Result<(Vec<u8>, bool), Box<dyn std::error::Error>> {
    simulator.checkpoint()?;
    assert_eq!(simulator.journal_len(), 0);
    let expected_hash = simulator.state_hash();
    let expected_clock = simulator.clock_now();
    let seed = simulator.seed();
    let encoded = encode_domain_state(simulator.state());
    let decoded = LiveDomainState::decode_state(&encoded)?;
    assert_eq!(decoded.domain_state_hash(), expected_hash);
    assert_eq!(encode_domain_state(&decoded), encoded);
    LiveDomainOracle::verify_committed_snapshot(decoded.snapshot(), decoded.market())?;
    let mut reloaded = false;
    if reload {
        *simulator = Simulator::new(
            seed,
            ControlledClock::new(expected_clock),
            decoded,
            FaultPlan::new(),
        )?;
        assert_eq!(simulator.state_hash(), expected_hash);
        assert_eq!(encode_domain_state(simulator.state()), encoded);
        reloaded = true;
    }
    Ok((encoded, reloaded))
}

#[derive(Debug, Eq, PartialEq)]
struct FloodOutcome {
    state_hash: HashDigest,
    encoded_state: Vec<u8>,
    metrics: DomainStateMetrics,
    max_active_orders: usize,
    max_held_reservations: usize,
    max_working_set: usize,
    max_journal_len: usize,
    changed_steps: usize,
    unchanged_steps: usize,
    price_history_samples: usize,
    receipt_count: usize,
}

fn run_fixed_seed_event_flood(
    seed: u64,
    reload: bool,
) -> Result<(FloodOutcome, u32), Box<dyn std::error::Error>> {
    let commands = make_event_flood_script(seed)?;
    let config = DomainSimulationConfig::deterministic(Seed::new(seed))?
        .with_ticks_per_day(FLOOD_TICKS_PER_DAY)?;
    let state = LiveDomainState::initialize(config)?;
    let mut simulator = Simulator::new(
        Seed::new(seed),
        ControlledClock::new(0),
        state,
        FaultPlan::new(),
    )?;
    let oracle = LiveDomainOracle::new();
    let mut reload_count = 0_u32;
    let mut stale_cancel_probed = false;
    let mut changed_steps = 0_usize;
    let mut unchanged_steps = 0_usize;
    let mut max_active_orders = 0_usize;
    let mut max_held_reservations = 0_usize;
    let mut max_working_set = 0_usize;
    let mut max_journal_len = 0_usize;
    let mut previous_metrics = simulator.state().metrics();

    for (index, command) in commands.iter().cloned().enumerate() {
        advance_clock_to(&mut simulator, target_clock(index)?)?;
        let receipt = simulator.execute_checked(command.clone(), &oracle)?;
        let metrics = simulator.state().metrics();
        assert_eq!(metrics.instrument_count, 2);
        assert_eq!(metrics.account_count, 2);
        assert!(metrics.tick_consumed_entries <= 2);
        assert!(metrics.day_consumed_entries <= 2);
        assert!(metrics.active_orders <= MAX_ACTIVE_ORDERS_TOTAL);
        assert!(metrics.held_reservations <= MAX_ACTIVE_ORDERS_TOTAL);
        assert_eq!(metrics.active_orders, metrics.held_reservations);
        assert!(metrics.working_set_len() <= MAX_WORKING_SET);
        assert!(metrics.total_orders >= previous_metrics.total_orders);
        assert!(metrics.ledger_transactions >= previous_metrics.ledger_transactions);
        assert!(metrics.fills >= previous_metrics.fills);
        assert!(metrics.tick_receipts >= previous_metrics.tick_receipts);
        previous_metrics = metrics;
        max_active_orders = max_active_orders.max(metrics.active_orders);
        max_held_reservations = max_held_reservations.max(metrics.held_reservations);
        max_working_set = max_working_set.max(metrics.working_set_len());

        if receipt.state_hash == receipt.previous_state_hash {
            unchanged_steps = unchanged_steps
                .checked_add(1)
                .ok_or("unchanged flood step overflow")?;
            assert_eq!(simulator.state_hash(), receipt.previous_state_hash);
        } else {
            changed_steps = changed_steps
                .checked_add(1)
                .ok_or("changed flood step overflow")?;
        }

        if !stale_cancel_probed && metrics.active_orders >= 12 {
            assert_stale_cancel_rejected_without_mutation(simulator.state())?;
            stale_cancel_probed = true;
        }
        if matches!(&command, DomainCommand::CashAdjustment { .. })
            || matches!(&command, DomainCommand::AdvanceTick { .. })
        {
            assert_risk_closures(simulator.state())?;
        }

        let command_index = index.checked_add(1).ok_or("flood command index overflow")?;
        let command_index_u64 = u64::try_from(command_index)?;
        if command_index_u64.checked_rem(FLOOD_CHECKPOINT_INTERVAL) == Some(0) {
            let (_, reloaded) = checkpoint_and_verify_flood(&mut simulator, reload)?;
            if reloaded {
                reload_count = reload_count
                    .checked_add(1)
                    .ok_or("flood reload count overflow")?;
            }
            assert_eq!(simulator.journal_len(), 0);
        } else {
            let journal_len = simulator.journal_len();
            max_journal_len = max_journal_len.max(journal_len);
            assert!(
                journal_len
                    < usize::try_from(FLOOD_CHECKPOINT_INTERVAL)
                        .map_err(|_| "flood checkpoint interval exceeds usize")?
            );
        }
    }
    assert!(stale_cancel_probed);

    let before_rejection_hash = simulator.state_hash();
    let before_rejection_trajectory = simulator.trajectory_hash();
    let before_rejection_step = simulator.current_step();
    let before_rejection_journal = simulator.journal_len();
    let before_rejection_state = encode_domain_state(simulator.state());
    let before_rejection_metrics = simulator.state().metrics();
    let (free_cash, _) = simulator
        .state()
        .runtime()
        .cash_free_and_reserved(DOMAIN_ACCOUNT_IDS[0])?;
    let excessive_withdrawal = free_cash
        .minor_units()
        .checked_add(1)
        .ok_or("flood rejection withdrawal overflow")?;
    let rejected = simulator.execute_checked(
        DomainCommand::CashAdjustment {
            sequence: u64::try_from(commands.len())?
                .checked_add(1)
                .ok_or("flood rejection sequence overflow")?,
            account_index: 0,
            deposit: false,
            amount_minor: excessive_withdrawal,
        },
        &oracle,
    );
    assert!(rejected.is_err());
    assert_eq!(simulator.state_hash(), before_rejection_hash);
    assert_eq!(simulator.trajectory_hash(), before_rejection_trajectory);
    assert_eq!(simulator.current_step(), before_rejection_step);
    assert_eq!(simulator.journal_len(), before_rejection_journal);
    assert_eq!(
        encode_domain_state(simulator.state()),
        before_rejection_state
    );
    assert_eq!(simulator.state().metrics(), before_rejection_metrics);

    let (encoded_state, reloaded) = checkpoint_and_verify_flood(&mut simulator, reload)?;
    if reloaded {
        reload_count = reload_count
            .checked_add(1)
            .ok_or("final flood reload count overflow")?;
    }
    assert_risk_closures(simulator.state())?;
    let state = simulator.state();
    let market = state.market();
    let metrics = state.metrics();
    let price_history_samples = market
        .price_history()
        .samples(sxb_sim::DOMAIN_INSTRUMENT_IDS[0])
        .len();
    let receipt_count = market.receipts().len();
    assert_eq!(market.clock().day_id(), 4);
    assert_eq!(market.ledger_tick(), 12);
    assert_eq!(state.domain_state_hash(), before_rejection_hash);
    assert_eq!(encoded_state, before_rejection_state);
    Ok((
        FloodOutcome {
            state_hash: simulator.state_hash(),
            encoded_state,
            metrics,
            max_active_orders,
            max_held_reservations,
            max_working_set,
            max_journal_len,
            changed_steps,
            unchanged_steps,
            price_history_samples,
            receipt_count,
        },
        reload_count,
    ))
}

#[test]
fn fixed_seed_event_flood_keeps_dense_lifecycle_and_bounded_state_closed(
) -> Result<(), Box<dyn std::error::Error>> {
    let seed = 0x7e1e_a0d7_2026_1221_u64;
    let base_config = DomainSimulationConfig::deterministic(Seed::new(seed))?;
    assert!(base_config.clone().with_ticks_per_day(0).is_err());
    assert!(base_config.clone().with_ticks_per_day(u32::MAX).is_err());
    assert_eq!(
        base_config
            .with_ticks_per_day(FLOOD_TICKS_PER_DAY)?
            .ticks_per_day(),
        FLOOD_TICKS_PER_DAY
    );
    let first_commands = make_event_flood_script(seed)?;
    let replay_commands = make_event_flood_script(seed)?;
    assert_eq!(first_commands, replay_commands);
    assert_eq!(first_commands.len(), 190);
    assert_ne!(
        first_commands,
        make_event_flood_script(seed.saturating_add(1))?
    );

    let (continuous, continuous_reloads) = run_fixed_seed_event_flood(seed, false)?;
    let (reloaded, reloaded_count) = run_fixed_seed_event_flood(seed, true)?;
    assert_eq!(continuous_reloads, 0);
    assert_eq!(reloaded_count, 4);
    assert_eq!(continuous, reloaded);
    assert_eq!(continuous.metrics.total_orders, 108);
    assert_eq!(continuous.metrics.fills, 106);
    assert_eq!(continuous.metrics.ledger_transactions, 172);
    assert_eq!(continuous.metrics.tick_receipts, 12);
    assert_eq!(continuous.metrics.historical_evidence_len(), 398);
    assert_eq!(continuous.metrics.active_orders, 0);
    assert_eq!(continuous.metrics.held_reservations, 0);
    assert_eq!(continuous.max_active_orders, 12);
    assert_eq!(continuous.max_held_reservations, 12);
    assert_eq!(continuous.max_working_set, 30);
    assert!(continuous.max_working_set <= MAX_WORKING_SET);
    assert!(
        continuous.max_journal_len
            < usize::try_from(FLOOD_CHECKPOINT_INTERVAL)
                .map_err(|_| "flood checkpoint interval exceeds usize")?
    );
    assert_eq!(continuous.price_history_samples, 13);
    assert_eq!(continuous.receipt_count, 12);
    assert!(continuous.changed_steps >= 145);
    assert!(continuous.unchanged_steps >= 35);
    assert!(continuous.encoded_state.len() > 10_000);
    assert_eq!(continuous.state_hash, reloaded.state_hash);
    Ok(())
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
