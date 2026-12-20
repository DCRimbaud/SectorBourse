//! 真实金融领域组合、固定事件命令与独立 oracle。
//!
//! 本模块把 `LiveCashStockRuntimeV1` 作为唯一运行时 owner，覆盖市场报价、
//! 账本现金与多头持仓、现金订单预占/成交/撤单、日切过期以及股票风险投影。
//! 仿真层只构造领域命令并委托给现有 owner，不复制订单撮合、账本记账或风险规则。
//!
//! 边界：
//!   本切片只使用现金订单、二元标的和两个模拟账户；不覆盖保证金、空头、
//!   公司行动或外部钱包副作用。状态规范字节直接复用 live runtime 的规范快照编码，
//!   规范摘要由该快照已验证的状态 hash 派生。

use crate::error::MachineError;
use crate::hash::{digest_parts, HashDigest};
use crate::oracle::{IndependentOracle, OracleContext, OracleViolation};
use crate::rng::Seed;
use crate::simulation::{DeterministicCommand, DeterministicMachine};
use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Debug, Formatter};
use std::sync::OnceLock;
use sxb_application::{
    decode_live_cash_stock_snapshot, encode_live_cash_stock_snapshot,
    evaluate_committed_stock_risk, CommittedStockRiskLotV1, CommittedStockRiskMarketV1,
    LiveAccountBootstrapV1, LiveCashStockConfigV1, LiveCashStockRuntimeV1, LiveCashStockSnapshotV1,
    LiveRuntimeError, LiveTickAdvanceCommandV1,
};
use sxb_ledger::{
    AccountCode, LedgerPosting, LedgerStatus, LedgerTransaction, LedgerTransactionKind,
};
use sxb_market::{
    InstrumentAvailability, InstrumentStatus, LiquiditySnapshot, MARKET_CANONICAL_ENCODING_VERSION,
    MARKET_SCHEMA_VERSION,
};
use sxb_orders::{
    OrderCancelCommandV1, OrderFillPolicy, OrderReasonCode, OrderReservationPolicyV1, OrderStatus,
    OrderSubmissionCommandV1, OrderType, OrderV2, PositionLotV1, ReservationKind, ReservationState,
    RuntimeOrderFillEvidenceV1, TimeInForce,
};
use sxb_risk::{StockRiskResultV1, StockRiskSnapshotV1};
use sxb_types::{GenerationId, Money, OrderSide, Price, Quantity, RateBps};

const DOMAIN_COMMAND_VERSION: u8 = 1;
const DOMAIN_SNAPSHOT_HASH_DOMAIN: &[u8] = b"SXB_SIM_LIVE_DOMAIN_SNAPSHOT_V1";
const ACCOUNT_COUNT: usize = 2;
const INSTRUMENT_COUNT: usize = 2;
const DEFAULT_TICKS_PER_DAY: u32 = 1;
const DEFAULT_MAX_ACTIVE_ORDERS: u64 = 16;
const DEFAULT_INITIAL_DAY: u64 = 1;
const DEFAULT_INITIAL_LOT_UNITS: u64 = 4_000;
const DEFAULT_INITIAL_CASH_MINOR: i64 = 1_000_000_000;
const SIM_TICK_BUDGET_UNITS: i64 = 10_000;
const SIM_DAILY_BUDGET_UNITS: i64 = 100_000;
const MIN_SIM_PRICE_RAW: i64 = 10_000;
const MAX_SIM_PRICE_RAW: i64 = 10_000_000_000;
const QUOTE_HALF_SPREAD_RAW: i64 = 100;

/// 模拟领域固定的账户身份顺序。
pub const DOMAIN_ACCOUNT_IDS: [&str; ACCOUNT_COUNT] = ["acct-sim-alpha", "acct-sim-beta"];

/// 模拟领域固定的标的身份顺序。
pub const DOMAIN_INSTRUMENT_IDS: [&str; INSTRUMENT_COUNT] = ["equity:sim-a", "equity:sim-b"];

/// 真实领域确定性仿真的初始化配置。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DomainSimulationConfig {
    generation_id: GenerationId,
    initial_day: u64,
    ticks_per_day: u32,
    max_active_orders: u64,
    base_clean_marks: [i64; INSTRUMENT_COUNT],
    initial_cash: Money,
    initial_lot_units: u64,
    reservation_policy: OrderReservationPolicyV1,
}

impl DomainSimulationConfig {
    /// 从固定 seed 构造确定性的两账户、两标的现金股票配置。
    pub fn deterministic(seed: Seed) -> Result<Self, MachineError> {
        let generation_id =
            GenerationId::parse("0000000001").map_err(|error| domain_error(error.to_string()))?;
        let first_variation = seed.get().checked_rem(1_001).unwrap_or(0);
        let second_variation = seed.get().rotate_right(17).checked_rem(1_001).unwrap_or(0);
        let first_variation = i64::try_from(first_variation)
            .map_err(|_| domain_error("first price variation exceeds i64"))?;
        let second_variation = i64::try_from(second_variation)
            .map_err(|_| domain_error("second price variation exceeds i64"))?;
        let first_base = 100_000_i64
            .checked_add(first_variation)
            .ok_or_else(|| domain_error("first base price overflow"))?;
        let second_base = 200_000_i64
            .checked_add(second_variation)
            .ok_or_else(|| domain_error("second base price overflow"))?;
        let zero_rate =
            RateBps::from_minor_units(0).map_err(|error| domain_error(error.to_string()))?;
        let fee_rate = RateBps::from_bps(5).map_err(|error| domain_error(error.to_string()))?;
        let reservation_policy = OrderReservationPolicyV1::new(
            "sim-cash-standard".to_owned(),
            zero_rate,
            zero_rate,
            fee_rate,
            Money::from_minor_units(1),
        )
        .map_err(|error| domain_error(error.to_string()))?;
        Ok(Self {
            generation_id,
            initial_day: DEFAULT_INITIAL_DAY,
            ticks_per_day: DEFAULT_TICKS_PER_DAY,
            max_active_orders: DEFAULT_MAX_ACTIVE_ORDERS,
            base_clean_marks: [first_base, second_base],
            initial_cash: Money::from_minor_units(DEFAULT_INITIAL_CASH_MINOR),
            initial_lot_units: DEFAULT_INITIAL_LOT_UNITS,
            reservation_policy,
        })
    }

    /// 返回保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回初始交易日。
    #[must_use]
    pub const fn initial_day(&self) -> u64 {
        self.initial_day
    }

    /// 返回每个交易日的 tick 数。
    #[must_use]
    pub const fn ticks_per_day(&self) -> u32 {
        self.ticks_per_day
    }

    /// 返回单账户活动订单上限。
    #[must_use]
    pub const fn max_active_orders(&self) -> u64 {
        self.max_active_orders
    }

    /// 按固定标的顺序返回初始干净标记价格原文。
    #[must_use]
    pub const fn base_clean_marks(&self) -> [i64; INSTRUMENT_COUNT] {
        self.base_clean_marks
    }

    /// 返回初始现金。
    #[must_use]
    pub const fn initial_cash(&self) -> Money {
        self.initial_cash
    }

    /// 返回每个账户每个标的的初始多头单位数。
    #[must_use]
    pub const fn initial_lot_units(&self) -> u64 {
        self.initial_lot_units
    }

    /// 返回现金订单预占策略。
    #[must_use]
    pub const fn reservation_policy(&self) -> &OrderReservationPolicyV1 {
        &self.reservation_policy
    }
}

/// 真实领域仿真可重放且有界的命令集合。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum DomainCommand {
    /// 在当前日和局部 tick 冻结两个标的的新报价。
    RefreshQuotes {
        /// 稳定命令序号。
        sequence: u64,
        /// 标的 `equity:sim-a` 的干净标记价格原文。
        clean_a: i64,
        /// 标的 `equity:sim-b` 的干净标记价格原文。
        clean_b: i64,
    },
    /// 将运行时全局 tick 推进一格；每个交易日只有一格时同时完成日切。
    AdvanceTick {
        /// 稳定命令序号，同时形成 tick 幂等请求身份。
        sequence: u64,
    },
    /// 连续推进指定游戏日；每个内部日仍逐次调用真实报价刷新与 tick 推进。
    AdvanceDays {
        /// 稳定命令序号，用于派生每日 tick 请求身份与确定性报价噪声。
        sequence: u64,
        /// 本次连续推进的游戏日数，范围为 `1..=64`。
        days: u16,
    },
    /// 提交一张 LIMIT/DAY 现金订单。
    SubmitCash {
        /// 稳定命令序号，同时形成提交幂等键。
        sequence: u64,
        /// 账户索引，范围为 `0..2`。
        account_index: u8,
        /// 标的索引，范围为 `0..2`。
        instrument_index: u8,
        /// 买入或卖出。
        side: OrderSide,
        /// 限价原文。
        limit_price_raw: i64,
        /// 正整数数量。
        quantity_units: i64,
    },
    /// 撤销或终止指定账户的已分配订单。
    CancelOrder {
        /// 稳定命令序号，同时形成撤单幂等键。
        sequence: u64,
        /// 账户索引，范围为 `0..2`。
        account_index: u8,
        /// 账户内从 1 开始的订单号。
        order_number: u64,
        /// 客户端观察到的预期订单版本。
        expected_version: u64,
    },
    /// 提交一笔外部现金充值或提现交易。
    CashAdjustment {
        /// 稳定命令序号，同时形成交易身份和幂等键。
        sequence: u64,
        /// 账户索引，范围为 `0..2`。
        account_index: u8,
        /// 为真表示充值，为假表示提现。
        deposit: bool,
        /// 正数现金金额，单位为 minor units。
        amount_minor: i64,
    },
}

impl DeterministicCommand for DomainCommand {
    fn encode(&self, output: &mut Vec<u8>) {
        output.push(DOMAIN_COMMAND_VERSION);
        match self {
            Self::RefreshQuotes {
                sequence,
                clean_a,
                clean_b,
            } => {
                output.push(0);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.extend_from_slice(&clean_a.to_be_bytes());
                output.extend_from_slice(&clean_b.to_be_bytes());
            }
            Self::AdvanceTick { sequence } => {
                output.push(1);
                output.extend_from_slice(&sequence.to_be_bytes());
            }
            Self::AdvanceDays { sequence, days } => {
                output.push(5);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.extend_from_slice(&days.to_be_bytes());
            }
            Self::SubmitCash {
                sequence,
                account_index,
                instrument_index,
                side,
                limit_price_raw,
                quantity_units,
            } => {
                output.push(2);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.push(*account_index);
                output.push(*instrument_index);
                output.push(side_to_byte(*side));
                output.extend_from_slice(&limit_price_raw.to_be_bytes());
                output.extend_from_slice(&quantity_units.to_be_bytes());
            }
            Self::CancelOrder {
                sequence,
                account_index,
                order_number,
                expected_version,
            } => {
                output.push(3);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.push(*account_index);
                output.extend_from_slice(&order_number.to_be_bytes());
                output.extend_from_slice(&expected_version.to_be_bytes());
            }
            Self::CashAdjustment {
                sequence,
                account_index,
                deposit,
                amount_minor,
            } => {
                output.push(4);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.push(*account_index);
                output.push(u8::from(*deposit));
                output.extend_from_slice(&amount_minor.to_be_bytes());
            }
        }
    }

    fn decode(bytes: &[u8]) -> Result<Self, MachineError> {
        let version = bytes
            .first()
            .copied()
            .ok_or_else(|| domain_decode_error("missing domain command version"))?;
        if version != DOMAIN_COMMAND_VERSION {
            return Err(domain_decode_error("unsupported domain command version"));
        }
        let kind = bytes
            .get(1)
            .copied()
            .ok_or_else(|| domain_decode_error("missing domain command kind"))?;
        match kind {
            0 => {
                require_exact_length(bytes, 1 + 1 + 8 + 8 + 8)?;
                let sequence = read_u64(bytes, 2, 10)?;
                let clean_a = read_i64(bytes, 10, 18)?;
                let clean_b = read_i64(bytes, 18, 26)?;
                validate_clean_price(clean_a)?;
                validate_clean_price(clean_b)?;
                Ok(Self::RefreshQuotes {
                    sequence,
                    clean_a,
                    clean_b,
                })
            }
            1 => {
                require_exact_length(bytes, 1 + 1 + 8)?;
                Ok(Self::AdvanceTick {
                    sequence: read_u64(bytes, 2, 10)?,
                })
            }
            5 => {
                require_exact_length(bytes, 1 + 1 + 8 + 2)?;
                let sequence = read_u64(bytes, 2, 10)?;
                let days = read_u16(bytes, 10, 12)?;
                if !(1..=64).contains(&days) {
                    return Err(domain_decode_error(
                        "advance-days batch must be between one and 64 days",
                    ));
                }
                Ok(Self::AdvanceDays { sequence, days })
            }
            2 => {
                require_exact_length(bytes, 1 + 1 + 8 + 1 + 1 + 1 + 8 + 8)?;
                let sequence = read_u64(bytes, 2, 10)?;
                let account_index = read_u8(bytes, 10)?;
                let instrument_index = read_u8(bytes, 11)?;
                validate_account_index(account_index)?;
                validate_instrument_index(instrument_index)?;
                let side = side_from_byte(read_u8(bytes, 12)?)?;
                let limit_price_raw = read_i64(bytes, 13, 21)?;
                let quantity_units = read_i64(bytes, 21, 29)?;
                if limit_price_raw <= 0 || quantity_units <= 0 {
                    return Err(domain_decode_error(
                        "cash order price and quantity must be positive",
                    ));
                }
                Ok(Self::SubmitCash {
                    sequence,
                    account_index,
                    instrument_index,
                    side,
                    limit_price_raw,
                    quantity_units,
                })
            }
            3 => {
                require_exact_length(bytes, 1 + 1 + 8 + 1 + 8 + 8)?;
                let sequence = read_u64(bytes, 2, 10)?;
                let account_index = read_u8(bytes, 10)?;
                validate_account_index(account_index)?;
                let order_number = read_u64(bytes, 11, 19)?;
                let expected_version = read_u64(bytes, 19, 27)?;
                if order_number == 0 || expected_version == 0 {
                    return Err(domain_decode_error(
                        "cancel order number and version must be positive",
                    ));
                }
                Ok(Self::CancelOrder {
                    sequence,
                    account_index,
                    order_number,
                    expected_version,
                })
            }
            4 => {
                require_exact_length(bytes, 1 + 1 + 8 + 1 + 1 + 8)?;
                let sequence = read_u64(bytes, 2, 10)?;
                let account_index = read_u8(bytes, 10)?;
                validate_account_index(account_index)?;
                let deposit = match read_u8(bytes, 11)? {
                    0 => false,
                    1 => true,
                    _ => return Err(domain_decode_error("invalid cash adjustment direction")),
                };
                let amount_minor = read_i64(bytes, 12, 20)?;
                if amount_minor <= 0 {
                    return Err(domain_decode_error(
                        "cash adjustment amount must be positive",
                    ));
                }
                Ok(Self::CashAdjustment {
                    sequence,
                    account_index,
                    deposit,
                    amount_minor,
                })
            }
            _ => Err(domain_decode_error("unknown domain command kind")),
        }
    }
}

/// 真实领域运行时与缓存快照的组合状态。
pub struct LiveDomainState {
    runtime: LiveCashStockRuntimeV1,
    snapshot: LiveCashStockSnapshotV1,
    domain_hash: HashDigest,
    encoded_state: OnceLock<String>,
}

impl Clone for LiveDomainState {
    fn clone(&self) -> Self {
        Self {
            runtime: self.runtime.clone(),
            snapshot: self.snapshot.clone(),
            domain_hash: self.domain_hash,
            encoded_state: self.encoded_state.clone(),
        }
    }
}

impl Debug for LiveDomainState {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("LiveDomainState")
            .field("day_id", &self.snapshot.day_id())
            .field("tick", &self.snapshot.tick())
            .field("domain_hash", &self.domain_hash)
            .finish_non_exhaustive()
    }
}

impl LiveDomainState {
    /// 从配置建立初始领域运行时。
    pub fn initialize(config: DomainSimulationConfig) -> Result<Self, MachineError> {
        let mut quotes = Vec::with_capacity(INSTRUMENT_COUNT);
        for index in 0..INSTRUMENT_COUNT {
            let instrument_id = DOMAIN_INSTRUMENT_IDS[index];
            let clean_mark = config.base_clean_marks[index];
            quotes.push(make_quote(
                instrument_id,
                config.generation_id,
                config.initial_day,
                0,
                0,
                clean_mark,
            )?);
        }
        let mut accounts = Vec::with_capacity(ACCOUNT_COUNT);
        for (account_index, account_id) in DOMAIN_ACCOUNT_IDS.iter().copied().enumerate() {
            let mut lots = Vec::with_capacity(INSTRUMENT_COUNT);
            for instrument_index in 0..INSTRUMENT_COUNT {
                let instrument_id = DOMAIN_INSTRUMENT_IDS[instrument_index];
                let lot_id = format!("lot-{account_index}-{instrument_index}-seed");
                let source_fill_id = format!("seed-{account_index}-{instrument_index}");
                lots.push(
                    PositionLotV1::new(
                        lot_id,
                        instrument_id.to_owned(),
                        config.initial_lot_units,
                        0,
                        Money::from_minor_units(config.base_clean_marks[instrument_index]),
                        source_fill_id,
                    )
                    .map_err(|error| domain_error(error.to_string()))?,
                );
            }
            accounts.push(
                LiveAccountBootstrapV1::new(account_id.to_owned(), config.initial_cash, lots)
                    .map_err(|error| domain_error(error.to_string()))?,
            );
        }
        let live_config = LiveCashStockConfigV1::new(
            config.generation_id,
            config.initial_day,
            0,
            config.ticks_per_day,
            config.max_active_orders,
            config.reservation_policy,
            quotes,
            accounts,
        )
        .map_err(|error| domain_error(error.to_string()))?;
        let runtime = LiveCashStockRuntimeV1::initialize(live_config)
            .map_err(|error| domain_error(error.to_string()))?;
        Self::from_runtime(runtime)
    }

    /// 返回底层真实领域运行时引用。
    #[must_use]
    pub const fn runtime(&self) -> &LiveCashStockRuntimeV1 {
        &self.runtime
    }

    /// 返回与运行时同步的不可变规范快照引用。
    #[must_use]
    pub const fn snapshot(&self) -> &LiveCashStockSnapshotV1 {
        &self.snapshot
    }

    /// 返回仿真器使用的完整领域状态摘要。
    #[must_use]
    pub const fn domain_state_hash(&self) -> HashDigest {
        self.domain_hash
    }

    /// 返回用于有界工作集、活动订单和历史证据观测的指标。
    #[must_use]
    pub fn metrics(&self) -> DomainStateMetrics {
        let orders = self.snapshot.orders().orders();
        let active_orders = orders
            .iter()
            .filter(|order| !order.status().is_terminal())
            .count();
        let held_reservations = self
            .snapshot
            .orders()
            .reservations()
            .iter()
            .filter(|reservation| reservation.state() == ReservationState::Held)
            .count();
        let ledger_transactions = self
            .snapshot
            .ledger()
            .transactions_by_account()
            .values()
            .fold(0_usize, |total, transactions| {
                total.saturating_add(transactions.len())
            });
        let position_lots = self
            .snapshot
            .positions()
            .accounts()
            .values()
            .fold(0_usize, |total, account| {
                total.saturating_add(account.lots().len())
            });
        DomainStateMetrics {
            instrument_count: self.snapshot.quotes().len(),
            account_count: self.snapshot.account_ids().len(),
            tick_consumed_entries: self.snapshot.tick_consumed().len(),
            day_consumed_entries: self.snapshot.day_consumed().len(),
            total_orders: orders.len(),
            active_orders,
            held_reservations,
            ledger_transactions,
            fills: self.snapshot.orders().fills().len(),
            position_lots,
            tick_receipts: self.snapshot.tick_receipts().len(),
        }
    }

    fn from_runtime(runtime: LiveCashStockRuntimeV1) -> Result<Self, MachineError> {
        let snapshot = runtime
            .capture_snapshot()
            .map_err(|error| domain_error(error.to_string()))?;
        let domain_hash = snapshot_domain_hash(&snapshot)?;
        Ok(Self {
            runtime,
            snapshot,
            domain_hash,
            encoded_state: OnceLock::new(),
        })
    }
}

impl DeterministicMachine for LiveDomainState {
    type Command = DomainCommand;

    fn transition(&self, command: &Self::Command) -> Result<Self, MachineError> {
        let mut candidate = self.runtime.clone();
        apply_domain_command(&mut candidate, command)?;
        Self::from_runtime(candidate)
    }

    fn encode_state(&self, output: &mut Vec<u8>) {
        let encoded = self.encoded_state.get_or_init(|| {
            encode_live_cash_stock_snapshot(&self.snapshot)
                .unwrap_or_else(|error| format!("SXB_SIM_LIVE_DOMAIN_ENCODE_ERROR:{error}"))
        });
        output.extend_from_slice(encoded.as_bytes());
    }

    fn decode_state(bytes: &[u8]) -> Result<Self, MachineError> {
        let source = std::str::from_utf8(bytes)
            .map_err(|_| domain_decode_error("domain state must be valid UTF-8 JSON"))?;
        let snapshot = decode_live_cash_stock_snapshot(source).map_err(|error| {
            domain_decode_error(format!("domain snapshot decode failed: {error}"))
        })?;
        let runtime = LiveCashStockRuntimeV1::restore(snapshot.clone()).map_err(|error| {
            domain_decode_error(format!("domain runtime restore failed: {error}"))
        })?;
        let domain_hash = snapshot_domain_hash(&snapshot)?;
        let cache = OnceLock::new();
        let _ = cache.set(source.to_owned());
        Ok(Self {
            runtime,
            snapshot,
            domain_hash,
            encoded_state: cache,
        })
    }

    fn canonical_state_hash(&self) -> Result<Option<HashDigest>, MachineError> {
        Ok(Some(self.domain_hash))
    }
}

/// 领域状态的可观测增长指标。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct DomainStateMetrics {
    /// 当前报价标的数。
    pub instrument_count: usize,
    /// 当前账户数。
    pub account_count: usize,
    /// 当前 tick 消耗槽位数。
    pub tick_consumed_entries: usize,
    /// 当前日消耗槽位数。
    pub day_consumed_entries: usize,
    /// 累计订单历史数。
    pub total_orders: usize,
    /// 当前尚未终态的订单数。
    pub active_orders: usize,
    /// 当前仍处于 `Held` 的预占数。
    pub held_reservations: usize,
    /// 累计账本交易数。
    pub ledger_transactions: usize,
    /// 累计成交证据数。
    pub fills: usize,
    /// 当前持仓批次数。
    pub position_lots: usize,
    /// 累计 tick 回执数。
    pub tick_receipts: usize,
}

impl DomainStateMetrics {
    /// 返回应保持有界的当前工作集条目总数。
    #[must_use]
    pub fn working_set_len(self) -> usize {
        self.instrument_count
            .saturating_add(self.account_count)
            .saturating_add(self.tick_consumed_entries)
            .saturating_add(self.day_consumed_entries)
            .saturating_add(self.active_orders)
            .saturating_add(self.held_reservations)
    }

    /// 返回按设计随持久化历史增长的证据条目总数。
    #[must_use]
    pub fn historical_evidence_len(self) -> usize {
        self.total_orders
            .saturating_add(self.ledger_transactions)
            .saturating_add(self.fills)
            .saturating_add(self.tick_receipts)
    }
}

/// 与领域运行时分离的现金股票独立 oracle。
///
/// 该 oracle 从规范快照重新聚合账本、订单、持仓和报价事实，调用共享
/// `sxb-risk` 投影验证风险结果，并逐命令核对可观察转换；不调用 live runtime
/// 的内部校验函数。
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct LiveDomainOracle;

impl LiveDomainOracle {
    /// 创建无状态独立 oracle。
    #[must_use]
    pub const fn new() -> Self {
        Self
    }

    /// 独立校验一份已提交 live 领域快照的全部跨 owner 不变量。
    pub fn verify_committed_snapshot(
        snapshot: &LiveCashStockSnapshotV1,
    ) -> Result<(), OracleViolation> {
        verify_snapshot_invariants(snapshot)
    }
}

impl IndependentOracle<LiveDomainState, DomainCommand> for LiveDomainOracle {
    fn verify_invariants(
        &self,
        context: &OracleContext,
        state: &LiveDomainState,
    ) -> Result<(), OracleViolation> {
        if context.state_hash != state.domain_state_hash() {
            return Err(oracle_error(
                "domain_state_hash_mismatch",
                "oracle context state hash differs from cached domain digest",
            ));
        }
        verify_snapshot_invariants(state.snapshot())
    }

    fn verify_transition(
        &self,
        context: &OracleContext,
        before: &LiveDomainState,
        command: &DomainCommand,
        after: &LiveDomainState,
    ) -> Result<(), OracleViolation> {
        if context.state_hash != after.domain_state_hash() {
            return Err(oracle_error(
                "domain_candidate_hash_mismatch",
                "oracle context candidate hash differs from candidate domain digest",
            ));
        }
        if context.step == 0 {
            return Err(oracle_error(
                "domain_step_invalid",
                "committed command step must be nonzero",
            ));
        }
        verify_transition_by_command(before.snapshot(), command, after.snapshot())
    }
}

fn apply_domain_command(
    runtime: &mut LiveCashStockRuntimeV1,
    command: &DomainCommand,
) -> Result<(), MachineError> {
    match command {
        DomainCommand::RefreshQuotes {
            clean_a, clean_b, ..
        } => {
            validate_clean_price(*clean_a)?;
            validate_clean_price(*clean_b)?;
            let day_id = runtime.day_id();
            let local_tick = runtime.local_tick();
            let generation_id = runtime.generation_id();
            let first_consumed = runtime
                .day_consumed()
                .get(DOMAIN_INSTRUMENT_IDS[0])
                .copied()
                .unwrap_or(0);
            let second_consumed = runtime
                .day_consumed()
                .get(DOMAIN_INSTRUMENT_IDS[1])
                .copied()
                .unwrap_or(0);
            let quotes = vec![
                make_quote(
                    DOMAIN_INSTRUMENT_IDS[0],
                    generation_id,
                    day_id,
                    local_tick,
                    first_consumed,
                    *clean_a,
                )?,
                make_quote(
                    DOMAIN_INSTRUMENT_IDS[1],
                    generation_id,
                    day_id,
                    local_tick,
                    second_consumed,
                    *clean_b,
                )?,
            ];
            runtime
                .set_quotes(quotes)
                .map_err(|error| live_error("set_quotes", error))
        }
        DomainCommand::AdvanceTick { sequence } => {
            let request_id = format!("dom-tick-{sequence}");
            let command = LiveTickAdvanceCommandV1::new(request_id)
                .map_err(|error| domain_error(error.to_string()))?;
            let _result = runtime
                .advance_tick(&command)
                .map_err(|error| live_error("advance_tick", error))?;
            Ok(())
        }
        DomainCommand::AdvanceDays { sequence, days } => {
            for offset in 0..*days {
                let from_tick = runtime.tick();
                if !quotes_match_runtime_clock(runtime)? {
                    set_batch_quotes(runtime, *sequence, offset)?;
                }
                let request_id = format!("dom-batch-{sequence}-{from_tick}");
                let command = LiveTickAdvanceCommandV1::new(request_id)
                    .map_err(|error| domain_error(error.to_string()))?;
                let _result = runtime
                    .advance_tick(&command)
                    .map_err(|error| live_error("batch_advance_tick", error))?;
            }
            if !quotes_match_runtime_clock(runtime)? {
                set_batch_quotes(runtime, *sequence, *days)?;
            }
            Ok(())
        }
        DomainCommand::SubmitCash {
            sequence,
            account_index,
            instrument_index,
            side,
            limit_price_raw,
            quantity_units,
        } => {
            let account_id = account_id(*account_index)?;
            let instrument_id = instrument_id(*instrument_index)?;
            if *limit_price_raw <= 0 || *quantity_units <= 0 {
                return Err(domain_error(
                    "cash order limit price and quantity must be positive",
                ));
            }
            let limit_price = Price::from_raw(*limit_price_raw)
                .map_err(|error| domain_error(error.to_string()))?;
            let quantity = Quantity::from_units(*quantity_units)
                .map_err(|error| domain_error(error.to_string()))?;
            let command = OrderSubmissionCommandV1::new(
                account_id.to_owned(),
                instrument_id.to_owned(),
                OrderType::Limit,
                *side,
                quantity,
                Some(limit_price),
                None,
                None,
                TimeInForce::Day,
                runtime.generation_id(),
                format!("dom-sub-{sequence}"),
                runtime.tick(),
                0,
            )
            .map_err(|error| domain_error(error.to_string()))?;
            let _result = runtime
                .submit(&command)
                .map_err(|error| live_error("submit", error))?;
            Ok(())
        }
        DomainCommand::CancelOrder {
            sequence,
            account_index,
            order_number,
            expected_version,
        } => {
            let account_id = account_id(*account_index)?;
            if *order_number == 0 || *expected_version == 0 {
                return Err(domain_error(
                    "cancel order number and expected version must be positive",
                ));
            }
            let order_id = format!("ord-{account_id}-{order_number}");
            let command = OrderCancelCommandV1::new(
                account_id.to_owned(),
                order_id,
                *expected_version,
                OrderStatus::Cancelled,
                OrderReasonCode::UserCancelled,
                runtime.tick(),
                runtime.generation_id(),
                format!("dom-cancel-{sequence}"),
                0,
            )
            .map_err(|error| domain_error(error.to_string()))?;
            let _result = runtime
                .cancel(&command)
                .map_err(|error| live_error("cancel", error))?;
            Ok(())
        }
        DomainCommand::CashAdjustment {
            sequence,
            account_index,
            deposit,
            amount_minor,
        } => {
            let account_id = account_id(*account_index)?;
            if *amount_minor <= 0 {
                return Err(domain_error("cash adjustment amount must be positive"));
            }
            let amount = Money::from_minor_units(*amount_minor);
            let (kind, postings) = if *deposit {
                (
                    LedgerTransactionKind::Deposit,
                    vec![
                        LedgerPosting::debit_posting(AccountCode::CashFree, amount)
                            .map_err(|error| domain_error(error.to_string()))?,
                        LedgerPosting::credit_posting(AccountCode::ExternalFleet, amount)
                            .map_err(|error| domain_error(error.to_string()))?,
                    ],
                )
            } else {
                (
                    LedgerTransactionKind::Withdrawal,
                    vec![
                        LedgerPosting::debit_posting(AccountCode::ExternalFleet, amount)
                            .map_err(|error| domain_error(error.to_string()))?,
                        LedgerPosting::credit_posting(AccountCode::CashFree, amount)
                            .map_err(|error| domain_error(error.to_string()))?,
                    ],
                )
            };
            let transaction = LedgerTransaction::new(
                format!("dom-cash-{sequence}"),
                account_id.to_owned(),
                format!("dom-cash-idem-{sequence}"),
                runtime.tick(),
                kind,
                LedgerStatus::Committed,
                None,
                None,
                None,
                None,
                postings,
            )
            .map_err(|error| domain_error(error.to_string()))?;
            let _result = runtime
                .commit_ledger_transaction(transaction)
                .map_err(|error| live_error("cash_adjustment", error))?;
            Ok(())
        }
    }
}

fn snapshot_domain_hash(snapshot: &LiveCashStockSnapshotV1) -> Result<HashDigest, MachineError> {
    let state_hash = snapshot.state_hash();
    if !is_sha256_hex(state_hash) {
        return Err(domain_error(
            "live domain snapshot state hash is not canonical SHA-256",
        ));
    }
    Ok(digest_parts(
        DOMAIN_SNAPSHOT_HASH_DOMAIN,
        &[state_hash.as_bytes()],
    ))
}

fn quotes_match_runtime_clock(runtime: &LiveCashStockRuntimeV1) -> Result<bool, MachineError> {
    let day_id = runtime.day_id();
    let local_tick = runtime.local_tick();
    for instrument_id in DOMAIN_INSTRUMENT_IDS {
        let quote = runtime
            .quotes()
            .get(instrument_id)
            .ok_or_else(|| domain_error("simulated quote is missing"))?;
        let expected_consumed = runtime
            .day_consumed()
            .get(instrument_id)
            .copied()
            .unwrap_or(0);
        let actual_consumed = u64::try_from(quote.daily_player_consumed().units())
            .map_err(|_| domain_error("quote daily consumed is negative"))?;
        if quote.day_id() != day_id
            || quote.tick() != local_tick
            || actual_consumed != expected_consumed
        {
            return Ok(false);
        }
    }
    Ok(true)
}

fn set_batch_quotes(
    runtime: &mut LiveCashStockRuntimeV1,
    sequence: u64,
    offset: u16,
) -> Result<(), MachineError> {
    let day_id = runtime.day_id();
    let local_tick = runtime.local_tick();
    let generation_id = runtime.generation_id();
    let first_consumed = runtime
        .day_consumed()
        .get(DOMAIN_INSTRUMENT_IDS[0])
        .copied()
        .unwrap_or(0);
    let second_consumed = runtime
        .day_consumed()
        .get(DOMAIN_INSTRUMENT_IDS[1])
        .copied()
        .unwrap_or(0);
    let first_current = runtime
        .quotes()
        .get(DOMAIN_INSTRUMENT_IDS[0])
        .map(|quote| quote.clean_mark().raw())
        .ok_or_else(|| domain_error("first simulated quote is missing"))?;
    let second_current = runtime
        .quotes()
        .get(DOMAIN_INSTRUMENT_IDS[1])
        .map(|quote| quote.clean_mark().raw())
        .ok_or_else(|| domain_error("second simulated quote is missing"))?;
    let clean_a = batch_clean_mark(first_current, sequence, offset, 0)?;
    let clean_b = batch_clean_mark(second_current, sequence, offset, 1)?;
    runtime
        .set_quotes(vec![
            make_quote(
                DOMAIN_INSTRUMENT_IDS[0],
                generation_id,
                day_id,
                local_tick,
                first_consumed,
                clean_a,
            )?,
            make_quote(
                DOMAIN_INSTRUMENT_IDS[1],
                generation_id,
                day_id,
                local_tick,
                second_consumed,
                clean_b,
            )?,
        ])
        .map_err(|error| live_error("batch_quotes", error))
}

fn make_quote(
    instrument_id: &str,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    daily_consumed: u64,
    clean_mark: i64,
) -> Result<LiquiditySnapshot, MachineError> {
    validate_clean_price(clean_mark)?;
    let bid_raw = clean_mark
        .checked_sub(QUOTE_HALF_SPREAD_RAW)
        .ok_or_else(|| domain_error("quote bid underflow"))?;
    let ask_raw = clean_mark
        .checked_add(QUOTE_HALF_SPREAD_RAW)
        .ok_or_else(|| domain_error("quote ask overflow"))?;
    let consumed =
        i64::try_from(daily_consumed).map_err(|_| domain_error("daily consumed exceeds i64"))?;
    let seed_label = format!("{instrument_id}:{generation_id}:{day_id}:{tick}");
    let impact_hash = digest_parts(b"SXB_SIM_IMPACT_HASH_V1", &[seed_label.as_bytes()]).to_hex();
    let base_hash = digest_parts(b"SXB_SIM_MARKET_BASE_HASH_V1", &[seed_label.as_bytes()]).to_hex();
    let liquidity_hash = digest_parts(
        b"SXB_SIM_LIQUIDITY_POLICY_HASH_V1",
        &[instrument_id.as_bytes()],
    )
    .to_hex();
    let open_hash = digest_parts(
        b"SXB_SIM_PARTICIPANT_OPEN_HASH_V1",
        &[instrument_id.as_bytes()],
    )
    .to_hex();
    let liquidity_input_hash = digest_parts(
        b"SXB_SIM_PARTICIPANT_LIQUIDITY_HASH_V1",
        &[instrument_id.as_bytes()],
    )
    .to_hex();
    LiquiditySnapshot::new(
        MARKET_SCHEMA_VERSION,
        MARKET_CANONICAL_ENCODING_VERSION,
        instrument_id.to_owned(),
        tick,
        day_id,
        generation_id.to_string(),
        Price::from_raw(clean_mark).map_err(|error| domain_error(error.to_string()))?,
        Price::from_raw(bid_raw).map_err(|error| domain_error(error.to_string()))?,
        Price::from_raw(ask_raw).map_err(|error| domain_error(error.to_string()))?,
        RateBps::from_minor_units(10).map_err(|error| domain_error(error.to_string()))?,
        RateBps::from_minor_units(10).map_err(|error| domain_error(error.to_string()))?,
        Quantity::from_units(1).map_err(|error| domain_error(error.to_string()))?,
        Quantity::from_units(SIM_DAILY_BUDGET_UNITS)
            .map_err(|error| domain_error(error.to_string()))?,
        Quantity::from_units(SIM_TICK_BUDGET_UNITS)
            .map_err(|error| domain_error(error.to_string()))?,
        Quantity::from_units(SIM_DAILY_BUDGET_UNITS)
            .map_err(|error| domain_error(error.to_string()))?,
        Quantity::from_units(consumed).map_err(|error| domain_error(error.to_string()))?,
        RateBps::from_minor_units(0).map_err(|error| domain_error(error.to_string()))?,
        RateBps::from_minor_units(1_000_000).map_err(|error| domain_error(error.to_string()))?,
        RateBps::from_minor_units(1_000_000).map_err(|error| domain_error(error.to_string()))?,
        RateBps::from_minor_units(0).map_err(|error| domain_error(error.to_string()))?,
        RateBps::from_minor_units(1_000_000).map_err(|error| domain_error(error.to_string()))?,
        1,
        impact_hash,
        1,
        liquidity_hash,
        base_hash,
        "sim-participant-open".to_owned(),
        open_hash,
        "sim-participant-liquidity".to_owned(),
        liquidity_input_hash,
        1,
    )
    .map_err(|error| domain_error(error.to_string()))
}

fn verify_snapshot_invariants(snapshot: &LiveCashStockSnapshotV1) -> Result<(), OracleViolation> {
    if !is_sha256_hex(snapshot.state_hash()) {
        return Err(oracle_error(
            "domain_snapshot_hash_invalid",
            "live snapshot state hash must be lower-case SHA-256",
        ));
    }
    if snapshot.account_ids().len() != ACCOUNT_COUNT || snapshot.quotes().len() != INSTRUMENT_COUNT
    {
        return Err(oracle_error(
            "domain_shape_mismatch",
            "cash stock slice must keep two accounts and two instruments",
        ));
    }
    let ledger_index = verify_ledger_structure(snapshot)?;
    let position_totals =
        verify_position_ledger_closure(snapshot, &ledger_index.quantities, &ledger_index.carrying)?;
    verify_order_and_reservation_closure(snapshot, &position_totals)?;
    verify_fill_and_receipt_closure(snapshot, &ledger_index.transactions)?;
    verify_risk_projection(snapshot, &position_totals)?;
    Ok(())
}

struct LedgerIndex<'a> {
    transactions: BTreeMap<&'a str, &'a LedgerTransaction>,
    carrying: BTreeMap<(&'a str, &'a str), i128>,
    quantities: BTreeMap<(&'a str, &'a str), i128>,
}

fn verify_ledger_structure(
    snapshot: &LiveCashStockSnapshotV1,
) -> Result<LedgerIndex<'_>, OracleViolation> {
    let mut transactions = BTreeMap::new();
    let mut transaction_ids = BTreeSet::new();
    let mut idempotency_keys = BTreeSet::new();
    let mut balances = BTreeMap::new();
    let mut carrying = BTreeMap::new();
    let mut quantities = BTreeMap::new();
    for (bucket_account_id, account_transactions) in snapshot.ledger().transactions_by_account() {
        if !snapshot.account_ids().contains(bucket_account_id) {
            return Err(oracle_error(
                "ledger_unknown_account",
                format!("ledger bucket {bucket_account_id} is outside the account registry"),
            ));
        }
        for transaction in account_transactions {
            if transaction.account_id() != bucket_account_id {
                return Err(oracle_error(
                    "ledger_account_bucket_mismatch",
                    format!(
                        "transaction {} is stored under {}",
                        transaction.transaction_id(),
                        bucket_account_id
                    ),
                ));
            }
            if transaction.status() != LedgerStatus::Committed {
                return Err(oracle_error(
                    "ledger_noncommitted_transaction",
                    format!(
                        "transaction {} is not committed",
                        transaction.transaction_id()
                    ),
                ));
            }
            if !transaction_ids.insert(transaction.transaction_id()) {
                return Err(oracle_error(
                    "ledger_duplicate_transaction_id",
                    format!("duplicate transaction {}", transaction.transaction_id()),
                ));
            }
            if !idempotency_keys.insert(transaction.idempotency_key()) {
                return Err(oracle_error(
                    "ledger_duplicate_idempotency_key",
                    format!(
                        "duplicate idempotency key {}",
                        transaction.idempotency_key()
                    ),
                ));
            }
            if transactions
                .insert(transaction.transaction_id(), transaction)
                .is_some()
            {
                return Err(oracle_error(
                    "ledger_duplicate_transaction_id",
                    "transaction index insertion found a duplicate",
                ));
            }
            let mut debit_total = 0_i128;
            let mut credit_total = 0_i128;
            for posting in transaction.postings() {
                let debit = i128::from(posting.debit_amount().minor_units());
                let credit = i128::from(posting.credit_amount().minor_units());
                if debit < 0 || credit < 0 || (debit == 0) == (credit == 0) {
                    return Err(oracle_error(
                        "ledger_invalid_posting_side",
                        format!(
                            "transaction {} contains an invalid posting side",
                            transaction.transaction_id()
                        ),
                    ));
                }
                debit_total = debit_total.checked_add(debit).ok_or_else(|| {
                    oracle_error("ledger_arithmetic_overflow", "debit total overflow")
                })?;
                credit_total = credit_total.checked_add(credit).ok_or_else(|| {
                    oracle_error("ledger_arithmetic_overflow", "credit total overflow")
                })?;
                let net = debit.checked_sub(credit).ok_or_else(|| {
                    oracle_error("ledger_arithmetic_overflow", "posting net overflow")
                })?;
                let account_balance = balances
                    .entry((bucket_account_id.as_str(), posting.account_code()))
                    .or_insert(0_i128);
                *account_balance = account_balance.checked_add(net).ok_or_else(|| {
                    oracle_error("ledger_arithmetic_overflow", "account balance overflow")
                })?;
                if posting.account_code() == AccountCode::LongPosition {
                    let instrument_id = posting.instrument_id().ok_or_else(|| {
                        oracle_error(
                            "ledger_position_missing_instrument",
                            "long-position posting must carry an instrument",
                        )
                    })?;
                    let quantity = i128::from(posting.quantity().ok_or_else(|| {
                        oracle_error(
                            "ledger_position_missing_quantity",
                            "long-position posting must carry a quantity",
                        )
                    })?);
                    let signed_quantity = if debit > 0 {
                        quantity
                    } else {
                        quantity.checked_neg().ok_or_else(|| {
                            oracle_error("ledger_arithmetic_overflow", "quantity negate overflow")
                        })?
                    };
                    let key = (bucket_account_id.as_str(), instrument_id);
                    let current_quantity = quantities.entry(key).or_insert(0_i128);
                    *current_quantity =
                        current_quantity
                            .checked_add(signed_quantity)
                            .ok_or_else(|| {
                                oracle_error(
                                    "ledger_arithmetic_overflow",
                                    "position quantity overflow",
                                )
                            })?;
                    let current_carrying = carrying.entry(key).or_insert(0_i128);
                    *current_carrying = current_carrying.checked_add(net).ok_or_else(|| {
                        oracle_error("ledger_arithmetic_overflow", "position carrying overflow")
                    })?;
                }
            }
            if debit_total != credit_total {
                return Err(oracle_error(
                    "ledger_unbalanced_transaction",
                    format!(
                        "transaction {} is not balanced",
                        transaction.transaction_id()
                    ),
                ));
            }
        }
    }
    for account_id in snapshot.account_ids() {
        for code in AccountCode::ALL {
            if !code.is_cash_subaccount() {
                continue;
            }
            let balance = balances
                .get(&(account_id.as_str(), code))
                .copied()
                .unwrap_or(0);
            if balance < 0 {
                return Err(oracle_error(
                    "ledger_negative_cash_subaccount",
                    format!(
                        "account {account_id} cash subaccount {} is negative",
                        code.persisted_name()
                    ),
                ));
            }
        }
        for code in [
            AccountCode::MarginLoan,
            AccountCode::Debt,
            AccountCode::ShortPosition,
            AccountCode::BorrowLiability,
        ] {
            let balance = balances
                .get(&(account_id.as_str(), code))
                .copied()
                .unwrap_or(0);
            if balance != 0 {
                return Err(oracle_error(
                    "cash_slice_nonzero_financing_balance",
                    format!(
                        "cash-only slice account {account_id} has nonzero {}",
                        code.persisted_name()
                    ),
                ));
            }
        }
        for code in [
            AccountCode::CashRestrictedShort,
            AccountCode::CashSettlementHoldback,
            AccountCode::CashPayableReserve,
        ] {
            let balance = balances
                .get(&(account_id.as_str(), code))
                .copied()
                .unwrap_or(0);
            if balance != 0 {
                return Err(oracle_error(
                    "cash_slice_nonzero_cash_bucket",
                    format!(
                        "cash-only slice account {account_id} has nonzero {}",
                        code.persisted_name()
                    ),
                ));
            }
        }
    }
    Ok(LedgerIndex {
        transactions,
        carrying,
        quantities,
    })
}

fn verify_position_ledger_closure<'a>(
    snapshot: &'a LiveCashStockSnapshotV1,
    ledger_quantity: &BTreeMap<(&'a str, &'a str), i128>,
    ledger_carrying: &BTreeMap<(&'a str, &'a str), i128>,
) -> Result<BTreeMap<(&'a str, &'a str), i128>, OracleViolation> {
    let mut lot_ids = BTreeSet::new();
    let mut expected_carrying = BTreeMap::new();
    let mut expected_quantity = BTreeMap::new();
    for account in snapshot.positions().accounts().values() {
        if !snapshot.account_ids().contains(account.account_id()) {
            return Err(oracle_error(
                "position_unknown_account",
                format!(
                    "position account {} is outside registry",
                    account.account_id()
                ),
            ));
        }
        for lot in account.lots() {
            if !lot_ids.insert(lot.lot_id()) {
                return Err(oracle_error(
                    "position_duplicate_lot",
                    format!("duplicate position lot {}", lot.lot_id()),
                ));
            }
            if !snapshot.quotes().contains_key(lot.instrument_id()) {
                return Err(oracle_error(
                    "position_unknown_instrument",
                    format!("position lot references {}", lot.instrument_id()),
                ));
            }
            let quantity = i128::from(lot.signed_quantity());
            let carrying = i128::from(lot.cost_per_unit().minor_units())
                .checked_mul(quantity)
                .ok_or_else(|| {
                    oracle_error("position_arithmetic_overflow", "lot carrying overflow")
                })?;
            let key = (account.account_id(), lot.instrument_id());
            let current_quantity = expected_quantity.entry(key).or_insert(0_i128);
            *current_quantity = current_quantity.checked_add(quantity).ok_or_else(|| {
                oracle_error("position_arithmetic_overflow", "lot quantity overflow")
            })?;
            let current_carrying = expected_carrying.entry(key).or_insert(0_i128);
            *current_carrying = current_carrying.checked_add(carrying).ok_or_else(|| {
                oracle_error("position_arithmetic_overflow", "lot carrying overflow")
            })?;
        }
    }
    if !maps_equal_ignoring_zero(ledger_quantity, &expected_quantity) {
        return Err(oracle_error(
            "position_ledger_quantity_mismatch",
            "ledger long-position quantities differ from committed lots",
        ));
    }
    if !maps_equal_ignoring_zero(ledger_carrying, &expected_carrying) {
        return Err(oracle_error(
            "position_ledger_carrying_mismatch",
            "ledger long-position carrying amounts differ from committed lots",
        ));
    }
    Ok(expected_quantity)
}

fn verify_order_and_reservation_closure(
    snapshot: &LiveCashStockSnapshotV1,
    position_totals: &BTreeMap<(&str, &str), i128>,
) -> Result<(), OracleViolation> {
    let mut reservation_index = BTreeMap::new();
    let mut held_cash = BTreeMap::<&str, i128>::new();
    let mut held_sell = BTreeMap::<(&str, &str), i128>::new();
    for reservation in snapshot.orders().reservations() {
        if !snapshot.account_ids().contains(reservation.account_id()) {
            return Err(oracle_error(
                "reservation_unknown_account",
                format!(
                    "reservation {} references unknown account",
                    reservation.reservation_id()
                ),
            ));
        }
        if !snapshot.quotes().contains_key(reservation.instrument_id()) {
            return Err(oracle_error(
                "reservation_unknown_instrument",
                format!(
                    "reservation {} references unknown instrument",
                    reservation.reservation_id()
                ),
            ));
        }
        if reservation_index
            .insert(reservation.reservation_id(), reservation)
            .is_some()
        {
            return Err(oracle_error(
                "reservation_duplicate_identity",
                format!("duplicate reservation {}", reservation.reservation_id()),
            ));
        }
        if reservation.state() != ReservationState::Held {
            continue;
        }
        match reservation.kind() {
            ReservationKind::OpenCashBuy => {
                let total = reservation
                    .total_cash_reservation()
                    .map_err(|error| oracle_error("reservation_invalid_cash", error.to_string()))?;
                let entry = held_cash.entry(reservation.account_id()).or_insert(0_i128);
                *entry = entry
                    .checked_add(i128::from(total.minor_units()))
                    .ok_or_else(|| {
                        oracle_error("reservation_arithmetic_overflow", "held cash overflow")
                    })?;
            }
            ReservationKind::CloseLong => {
                let key = (reservation.account_id(), reservation.instrument_id());
                let entry = held_sell.entry(key).or_insert(0_i128);
                *entry = entry
                    .checked_add(i128::from(reservation.reserved_quantity().units()))
                    .ok_or_else(|| {
                        oracle_error("reservation_arithmetic_overflow", "held sell overflow")
                    })?;
            }
            _ => {
                return Err(oracle_error(
                    "cash_slice_unexpected_reservation_kind",
                    format!(
                        "cash slice contains reservation kind {:?}",
                        reservation.kind()
                    ),
                ));
            }
        }
    }
    let mut order_index = BTreeMap::new();
    let mut order_idempotency = BTreeSet::new();
    let mut active_counts = BTreeMap::<&str, u64>::new();
    for order in snapshot.orders().orders() {
        if !snapshot.account_ids().contains(order.account_id()) {
            return Err(oracle_error(
                "order_unknown_account",
                format!("order {} references unknown account", order.order_id()),
            ));
        }
        if !snapshot.quotes().contains_key(order.instrument_id()) {
            return Err(oracle_error(
                "order_unknown_instrument",
                format!("order {} references unknown instrument", order.order_id()),
            ));
        }
        if order.generation_id() != snapshot.generation_id() {
            return Err(oracle_error(
                "order_generation_mismatch",
                format!(
                    "order {} generation differs from snapshot",
                    order.order_id()
                ),
            ));
        }
        if order.remaining_quantity().units() > order.requested_quantity().units() {
            return Err(oracle_error(
                "order_quantity_invalid",
                format!("order {} remaining exceeds requested", order.order_id()),
            ));
        }
        if !order_idempotency.insert((order.account_id(), order.idempotency_key())) {
            return Err(oracle_error(
                "order_duplicate_idempotency_key",
                format!(
                    "duplicate order idempotency key {}",
                    order.idempotency_key()
                ),
            ));
        }
        if order_index
            .insert((order.account_id(), order.order_id()), order)
            .is_some()
        {
            return Err(oracle_error(
                "order_duplicate_identity",
                format!("duplicate order {}", order.order_id()),
            ));
        }
        if !order.status().is_terminal() {
            let count = active_counts.entry(order.account_id()).or_insert(0_u64);
            *count = count.checked_add(1).ok_or_else(|| {
                oracle_error("order_arithmetic_overflow", "active order count overflow")
            })?;
        }
        let reservation_id = order.reservation_id();
        match reservation_id {
            Some(reservation_id) => {
                let reservation = reservation_index.get(reservation_id).ok_or_else(|| {
                    oracle_error(
                        "order_missing_reservation",
                        format!("order {} references missing reservation", order.order_id()),
                    )
                })?;
                if reservation.account_id() != order.account_id()
                    || reservation.order_id() != order.order_id()
                    || reservation.instrument_id() != order.instrument_id()
                    || reservation.generation_id() != snapshot.generation_id()
                {
                    return Err(oracle_error(
                        "order_reservation_identity_mismatch",
                        format!("order {} reservation identity differs", order.order_id()),
                    ));
                }
                let expected_state = match order.status() {
                    OrderStatus::Completed => ReservationState::Consumed,
                    OrderStatus::Cancelled
                    | OrderStatus::PartiallyFilledCancelled
                    | OrderStatus::Expired => ReservationState::Released,
                    OrderStatus::PendingTrigger
                    | OrderStatus::Active
                    | OrderStatus::PartiallyFilled
                    | OrderStatus::PendingProtection
                    | OrderStatus::Suspended => ReservationState::Held,
                    OrderStatus::Rejected => {
                        return Err(oracle_error(
                            "order_rejected_has_reservation",
                            "rejected order must not retain a reservation",
                        ));
                    }
                };
                if reservation.state() != expected_state {
                    return Err(oracle_error(
                        "order_reservation_state_mismatch",
                        format!(
                            "order {} status {:?} requires reservation {:?}",
                            order.order_id(),
                            order.status(),
                            expected_state
                        ),
                    ));
                }
            }
            None => {
                if !order.status().is_terminal() || order.status() == OrderStatus::Completed {
                    return Err(oracle_error(
                        "order_missing_required_reservation",
                        format!("order {} requires a reservation", order.order_id()),
                    ));
                }
            }
        }
    }
    for reservation in snapshot.orders().reservations() {
        let order = order_index
            .get(&(reservation.account_id(), reservation.order_id()))
            .ok_or_else(|| {
                oracle_error(
                    "reservation_missing_order",
                    format!("reservation {} has no order", reservation.reservation_id()),
                )
            })?;
        if order.reservation_id() != Some(reservation.reservation_id()) {
            return Err(oracle_error(
                "reservation_order_reference_mismatch",
                format!(
                    "reservation {} is not referenced by its order",
                    reservation.reservation_id()
                ),
            ));
        }
    }
    for (account_id, count) in active_counts {
        if count > snapshot.max_active_orders() {
            return Err(oracle_error(
                "order_active_limit_exceeded",
                format!("account {account_id} exceeds max active orders"),
            ));
        }
    }
    for account_id in snapshot.account_ids() {
        let expected = held_cash.get(account_id.as_str()).copied().unwrap_or(0);
        let actual = net_ledger_balance(snapshot, account_id, AccountCode::CashReservedOrder)?;
        if actual != expected {
            return Err(oracle_error(
                "cash_reservation_closure_mismatch",
                format!(
                    "account {account_id} reserved ledger {actual} differs from held orders {expected}"
                ),
            ));
        }
    }
    for ((account_id, instrument_id), reserved_quantity) in held_sell {
        let total = position_totals
            .get(&(account_id, instrument_id))
            .copied()
            .unwrap_or(0);
        if total < 0 || reserved_quantity > total {
            return Err(oracle_error(
                "position_reservation_exceeds_holdings",
                format!(
                    "account {account_id} instrument {instrument_id} reserves {reserved_quantity} but holds {total}"
                ),
            ));
        }
    }
    let mut submission_keys = BTreeSet::new();
    for evidence in snapshot.orders().submissions() {
        if !snapshot.account_ids().contains(evidence.account_id()) {
            return Err(oracle_error(
                "submission_unknown_account",
                "submission evidence references unknown account",
            ));
        }
        if !submission_keys.insert((evidence.account_id(), evidence.command().idempotency_key())) {
            return Err(oracle_error(
                "submission_duplicate_evidence",
                format!(
                    "duplicate submission evidence {}",
                    evidence.command().idempotency_key()
                ),
            ));
        }
        let order = order_index
            .get(&(evidence.account_id(), evidence.order_id()))
            .ok_or_else(|| {
                oracle_error(
                    "submission_missing_order",
                    format!(
                        "submission {} references missing order {}",
                        evidence.command().idempotency_key(),
                        evidence.order_id()
                    ),
                )
            })?;
        if order.idempotency_key() != evidence.command().idempotency_key() {
            return Err(oracle_error(
                "submission_order_mismatch",
                "submission evidence differs from order idempotency key",
            ));
        }
    }
    Ok(())
}

fn verify_fill_and_receipt_closure<'a>(
    snapshot: &'a LiveCashStockSnapshotV1,
    ledger_transactions: &BTreeMap<&'a str, &'a LedgerTransaction>,
) -> Result<(), OracleViolation> {
    let mut fill_ids = BTreeSet::new();
    let mut fill_idempotency = BTreeSet::new();
    let mut orders = BTreeMap::new();
    for order in snapshot.orders().orders() {
        orders.insert((order.account_id(), order.order_id()), order);
    }
    for fill in snapshot.orders().fills() {
        verify_fill(
            snapshot,
            ledger_transactions,
            &orders,
            fill,
            &mut fill_ids,
            &mut fill_idempotency,
        )?;
    }
    let mut ledger_fill_ids = BTreeSet::new();
    for transaction in ledger_transactions.values() {
        if transaction.kind() != LedgerTransactionKind::TradeSettlement {
            continue;
        }
        let fill_id = transaction.source_event_id().ok_or_else(|| {
            oracle_error(
                "fill_ledger_missing_fill_id",
                format!(
                    "trade settlement {} has no fill source event",
                    transaction.transaction_id()
                ),
            )
        })?;
        if !ledger_fill_ids.insert(fill_id) {
            return Err(oracle_error(
                "fill_duplicate_ledger_settlement",
                format!("duplicate trade settlement for fill {fill_id}"),
            ));
        }
    }
    if fill_ids != ledger_fill_ids {
        return Err(oracle_error(
            "fill_ledger_closure_mismatch",
            "fill evidence identities differ from ledger trade settlements",
        ));
    }
    let mut receipt_fill_ids = BTreeSet::new();
    for receipt in snapshot.tick_receipts().values() {
        for fill_id in receipt.fill_ids() {
            if !fill_ids.contains(fill_id.as_str()) {
                return Err(oracle_error(
                    "tick_receipt_missing_fill",
                    format!("tick receipt references unknown fill {fill_id}"),
                ));
            }
            if !receipt_fill_ids.insert(fill_id.as_str()) {
                return Err(oracle_error(
                    "tick_receipt_duplicate_fill",
                    format!("fill {fill_id} appears in multiple tick receipts"),
                ));
            }
        }
        for order_id in receipt.expired_order_ids() {
            if !orders.keys().any(|(_, candidate)| *candidate == order_id) {
                return Err(oracle_error(
                    "tick_receipt_missing_expired_order",
                    format!("tick receipt references unknown expired order {order_id}"),
                ));
            }
        }
    }
    if receipt_fill_ids != fill_ids {
        return Err(oracle_error(
            "fill_receipt_closure_mismatch",
            "committed fills are not uniquely covered by tick receipts",
        ));
    }
    Ok(())
}

fn verify_fill<'a>(
    snapshot: &'a LiveCashStockSnapshotV1,
    ledger_transactions: &BTreeMap<&'a str, &'a LedgerTransaction>,
    orders: &BTreeMap<(&'a str, &'a str), &'a OrderV2>,
    fill: &'a RuntimeOrderFillEvidenceV1,
    fill_ids: &mut BTreeSet<&'a str>,
    fill_idempotency: &mut BTreeSet<&'a str>,
) -> Result<(), OracleViolation> {
    let fill_id = fill.command().fill_id();
    if !fill_ids.insert(fill_id) {
        return Err(oracle_error(
            "fill_duplicate_identity",
            format!("duplicate fill {fill_id}"),
        ));
    }
    if !fill_idempotency.insert(fill.command().transaction_idempotency_key()) {
        return Err(oracle_error(
            "fill_duplicate_idempotency_key",
            format!(
                "duplicate fill transaction idempotency key {}",
                fill.command().transaction_idempotency_key()
            ),
        ));
    }
    if fill.command().account_id() != fill.transaction().account_id() {
        return Err(oracle_error(
            "fill_account_mismatch",
            format!("fill {fill_id} command and transaction accounts differ"),
        ));
    }
    if fill.command().generation_id() != snapshot.generation_id() {
        return Err(oracle_error(
            "fill_generation_mismatch",
            format!("fill {fill_id} generation differs from snapshot"),
        ));
    }
    let order = orders
        .get(&(fill.command().account_id(), fill.command().order_id()))
        .ok_or_else(|| {
            oracle_error(
                "fill_missing_order",
                format!("fill {fill_id} references a missing order"),
            )
        })?;
    let transaction = fill.transaction();
    if transaction.transaction_id() != fill.command().transaction_id()
        || transaction.idempotency_key() != fill.command().transaction_idempotency_key()
        || transaction.kind() != LedgerTransactionKind::TradeSettlement
        || transaction.source_event_id() != Some(fill_id)
    {
        return Err(oracle_error(
            "fill_transaction_identity_mismatch",
            format!("fill {fill_id} transaction identity is inconsistent"),
        ));
    }
    let committed = ledger_transactions
        .get(transaction.transaction_id())
        .ok_or_else(|| {
            oracle_error(
                "fill_transaction_missing_from_ledger",
                format!("fill {fill_id} transaction is absent from ledger"),
            )
        })?;
    if *committed != transaction {
        return Err(oracle_error(
            "fill_transaction_payload_mismatch",
            format!("fill {fill_id} transaction differs from ledger payload"),
        ));
    }
    let fill_price = fill.command().proposal().fill_price();
    let limit_price = order.limit_price().ok_or_else(|| {
        oracle_error(
            "fill_limit_missing",
            format!("fill {fill_id} order has no limit price"),
        )
    })?;
    let limit_satisfied = match order.side() {
        OrderSide::Buy => fill_price <= limit_price,
        OrderSide::Sell => fill_price >= limit_price,
    };
    if fill_price.raw() <= 0 || !limit_satisfied {
        return Err(oracle_error(
            "fill_price_invalid",
            format!("fill {fill_id} price violates the order limit"),
        ));
    }
    Ok(())
}

fn verify_risk_projection(
    snapshot: &LiveCashStockSnapshotV1,
    position_totals: &BTreeMap<(&str, &str), i128>,
) -> Result<(), OracleViolation> {
    let policy = snapshot.margin_capacity().policy().clone();
    let mut markets = Vec::with_capacity(snapshot.quotes().len());
    let as_of_tick = i64::try_from(snapshot.tick())
        .map_err(|_| oracle_error("risk_tick_overflow", "snapshot tick exceeds signed range"))?;
    for quote in snapshot.quotes().values() {
        markets.push(CommittedStockRiskMarketV1 {
            instrument_id: quote.instrument_id().to_owned(),
            status: InstrumentStatus::Active,
            availability: InstrumentAvailability::Tradable,
            bid: quote.bid(),
            tick: as_of_tick,
            snapshot_hash: quote.snapshot_hash().to_owned(),
        });
    }
    for account_id in snapshot.account_ids() {
        let cash_free = money_from_i128(net_ledger_balance(
            snapshot,
            account_id,
            AccountCode::CashFree,
        )?)?;
        let order_reserved = money_from_i128(net_ledger_balance(
            snapshot,
            account_id,
            AccountCode::CashReservedOrder,
        )?)?;
        let mut lots = Vec::new();
        for ((candidate_account, instrument_id), quantity) in position_totals {
            if *candidate_account != account_id.as_str() || *quantity == 0 {
                continue;
            }
            let signed_units = i64::try_from(*quantity).map_err(|_| {
                oracle_error("risk_position_overflow", "aggregated position exceeds i64")
            })?;
            lots.push(CommittedStockRiskLotV1 {
                instrument_id: (*instrument_id).to_owned(),
                signed_units,
            });
        }
        let result = evaluate_committed_stock_risk(
            account_id,
            cash_free,
            order_reserved,
            &lots,
            &markets,
            policy.clone(),
        )
        .map_err(|error| oracle_error("risk_projection_error", error.to_string()))?;
        let risk = match result {
            StockRiskResultV1::Available(snapshot) => snapshot,
            StockRiskResultV1::Unavailable(reason) => {
                return Err(oracle_error(
                    "risk_projection_unavailable",
                    format!("risk projection unavailable: {}", reason.as_str()),
                ));
            }
        };
        verify_risk_equations(
            &risk,
            cash_free,
            order_reserved,
            snapshot.margin_capacity().total_held(account_id),
        )?;
    }
    Ok(())
}

fn verify_risk_equations(
    risk: &StockRiskSnapshotV1,
    cash_free: Money,
    order_reserved: Money,
    reserved_margin_capacity: Money,
) -> Result<(), OracleViolation> {
    let expected_cash = cash_free
        .checked_add(order_reserved)
        .map_err(|error| oracle_error("risk_cash_overflow", error.to_string()))?;
    if risk.cash() != expected_cash
        || risk.cash_free() != cash_free
        || risk.cash_reserved_order() != order_reserved
    {
        return Err(oracle_error(
            "risk_cash_equation_mismatch",
            "risk snapshot cash components do not sum to total cash",
        ));
    }
    let expected_gross = risk
        .long_risk_value()
        .checked_add(risk.short_risk_value())
        .map_err(|error| oracle_error("risk_exposure_overflow", error.to_string()))?;
    let expected_net = risk
        .long_risk_value()
        .checked_sub(risk.short_risk_value())
        .map_err(|error| oracle_error("risk_exposure_overflow", error.to_string()))?;
    if risk.gross_exposure() != expected_gross || risk.net_exposure() != expected_net {
        return Err(oracle_error(
            "risk_exposure_equation_mismatch",
            "risk gross/net exposure differs from long/short values",
        ));
    }
    let expected_buffer = risk
        .margin_equity()
        .checked_sub(risk.maintenance_margin())
        .map_err(|error| oracle_error("risk_buffer_overflow", error.to_string()))?;
    if risk.risk_buffer() != expected_buffer {
        return Err(oracle_error(
            "risk_buffer_equation_mismatch",
            "risk buffer differs from equity minus maintenance margin",
        ));
    }
    let expected_available = risk
        .margin_equity()
        .checked_sub(risk.initial_margin())
        .and_then(|value| value.checked_sub(reserved_margin_capacity))
        .and_then(|value| value.checked_sub(order_reserved))
        .map_err(|error| oracle_error("risk_available_overflow", error.to_string()))?;
    if risk.available_margin() != expected_available {
        return Err(oracle_error(
            "risk_available_equation_mismatch",
            "available margin differs from equity less initial and reserved capacity",
        ));
    }
    Ok(())
}

fn verify_transition_by_command(
    before: &LiveCashStockSnapshotV1,
    command: &DomainCommand,
    after: &LiveCashStockSnapshotV1,
) -> Result<(), OracleViolation> {
    match command {
        DomainCommand::RefreshQuotes {
            clean_a, clean_b, ..
        } => verify_refresh_quotes(before, *clean_a, *clean_b, after),
        DomainCommand::AdvanceTick { sequence } => verify_advance_tick(before, *sequence, after),
        DomainCommand::AdvanceDays { sequence: _, days } => {
            verify_advance_days(before, u64::from(*days), after)
        }
        DomainCommand::SubmitCash {
            sequence,
            account_index,
            instrument_index,
            side,
            limit_price_raw,
            quantity_units,
        } => verify_submit(
            before,
            *sequence,
            *account_index,
            *instrument_index,
            *side,
            *limit_price_raw,
            *quantity_units,
            after,
        ),
        DomainCommand::CancelOrder {
            sequence,
            account_index,
            order_number,
            expected_version,
        } => verify_cancel(
            before,
            *sequence,
            *account_index,
            *order_number,
            *expected_version,
            after,
        ),
        DomainCommand::CashAdjustment {
            sequence,
            account_index,
            deposit,
            amount_minor,
        } => verify_cash_adjustment(
            before,
            *sequence,
            *account_index,
            *deposit,
            *amount_minor,
            after,
        ),
    }
}

fn verify_refresh_quotes(
    before: &LiveCashStockSnapshotV1,
    clean_a: i64,
    clean_b: i64,
    after: &LiveCashStockSnapshotV1,
) -> Result<(), OracleViolation> {
    if before.day_id() != after.day_id()
        || before.tick() != after.tick()
        || before.ledger() != after.ledger()
        || before.positions() != after.positions()
        || before.orders() != after.orders()
        || before.tick_receipts() != after.tick_receipts()
        || before.day_consumed() != after.day_consumed()
        || before.tick_consumed() != after.tick_consumed()
    {
        return Err(oracle_error(
            "refresh_quotes_unexpected_mutation",
            "quote refresh changed non-market state",
        ));
    }
    let first = after
        .quotes()
        .get(DOMAIN_INSTRUMENT_IDS[0])
        .ok_or_else(|| oracle_error("quote_missing", "first simulated quote is missing"))?;
    let second = after
        .quotes()
        .get(DOMAIN_INSTRUMENT_IDS[1])
        .ok_or_else(|| oracle_error("quote_missing", "second simulated quote is missing"))?;
    if first.clean_mark().raw() != clean_a || second.clean_mark().raw() != clean_b {
        return Err(oracle_error(
            "quote_price_mismatch",
            "committed quote clean marks differ from refresh command",
        ));
    }
    if first.tick() != after.local_tick()
        || second.tick() != after.local_tick()
        || first.day_id() != after.day_id()
        || second.day_id() != after.day_id()
    {
        return Err(oracle_error(
            "quote_fence_mismatch",
            "committed quote fence differs from runtime clock",
        ));
    }
    Ok(())
}

fn verify_advance_tick(
    before: &LiveCashStockSnapshotV1,
    sequence: u64,
    after: &LiveCashStockSnapshotV1,
) -> Result<(), OracleViolation> {
    let request_id = format!("dom-tick-{sequence}");
    if before.tick_receipts().contains_key(&request_id) {
        if before != after {
            return Err(oracle_error(
                "advance_replay_mutated_state",
                "replayed tick request changed committed state",
            ));
        }
        return Ok(());
    }
    let receipt = after.tick_receipts().get(&request_id).ok_or_else(|| {
        oracle_error(
            "advance_receipt_missing",
            "fresh advance command did not publish its tick receipt",
        )
    })?;
    if receipt.from_day_id() != before.day_id()
        || receipt.from_tick() != before.tick()
        || receipt.request_id() != request_id
    {
        return Err(oracle_error(
            "advance_receipt_fence_mismatch",
            "tick receipt does not start at the prior committed clock",
        ));
    }
    let expected_next_tick = before
        .tick()
        .checked_add(1)
        .ok_or_else(|| oracle_error("advance_tick_overflow", "next runtime tick overflow"))?;
    let ticks_per_day = u64::from(before.ticks_per_day());
    let rollover = expected_next_tick
        .checked_rem(ticks_per_day)
        .is_some_and(|value| value == 0);
    let expected_next_day = if rollover {
        before
            .day_id()
            .checked_add(1)
            .ok_or_else(|| oracle_error("advance_day_overflow", "next runtime day overflow"))?
    } else {
        before.day_id()
    };
    if after.tick() != expected_next_tick
        || after.day_id() != expected_next_day
        || receipt.to_tick() != expected_next_tick
        || receipt.to_day_id() != expected_next_day
    {
        return Err(oracle_error(
            "advance_clock_mismatch",
            "runtime clock did not advance exactly one tick",
        ));
    }
    let before_fills = fill_id_set(before);
    let after_fills = fill_id_set(after);
    if !after_fills.is_superset(&before_fills) {
        return Err(oracle_error(
            "advance_removed_fill_evidence",
            "advance command removed committed fill evidence",
        ));
    }
    let new_fills = after_fills
        .difference(&before_fills)
        .copied()
        .collect::<BTreeSet<_>>();
    let receipt_fills = receipt
        .fill_ids()
        .iter()
        .map(String::as_str)
        .collect::<BTreeSet<_>>();
    if new_fills != receipt_fills {
        return Err(oracle_error(
            "advance_fill_set_mismatch",
            "new fill evidence differs from the tick receipt",
        ));
    }
    for fill_id in &new_fills {
        let fill = after
            .orders()
            .fills()
            .iter()
            .find(|candidate| candidate.command().fill_id() == *fill_id)
            .ok_or_else(|| {
                oracle_error(
                    "advance_fill_missing_evidence",
                    format!("new fill {fill_id} lacks evidence"),
                )
            })?;
        if fill.command().proposal().tick() != before.tick() {
            return Err(oracle_error(
                "advance_fill_tick_mismatch",
                format!("fill {fill_id} tick differs from the executed tick"),
            ));
        }
    }
    for order_id in receipt.expired_order_ids() {
        let was_active = before
            .orders()
            .orders()
            .iter()
            .find(|order| order.order_id() == order_id)
            .is_some_and(|order| !order.status().is_terminal());
        let is_terminal = after
            .orders()
            .orders()
            .iter()
            .find(|order| order.order_id() == order_id)
            .is_some_and(|order| order.status().is_terminal());
        if !was_active || !is_terminal {
            return Err(oracle_error(
                "advance_expiry_mismatch",
                format!("expired order {order_id} did not transition from active to terminal"),
            ));
        }
    }
    Ok(())
}

fn verify_advance_days(
    before: &LiveCashStockSnapshotV1,
    expected_days: u64,
    after: &LiveCashStockSnapshotV1,
) -> Result<(), OracleViolation> {
    let added_ticks = after
        .tick()
        .checked_sub(before.tick())
        .ok_or_else(|| oracle_error("advance_days_tick_underflow", "batch tick regressed"))?;
    if added_ticks != expected_days {
        return Err(oracle_error(
            "advance_days_tick_mismatch",
            "advance-days batch advanced a different number of ticks than requested",
        ));
    }
    let expected_day = before
        .day_id()
        .checked_add(expected_days)
        .ok_or_else(|| oracle_error("advance_days_day_overflow", "batch day overflow"))?;
    if after.day_id() != expected_day {
        return Err(oracle_error(
            "advance_days_day_mismatch",
            "advance-days batch advanced a different number of game days than requested",
        ));
    }
    let expected_receipts = before
        .tick_receipts()
        .len()
        .checked_add(usize::try_from(added_ticks).map_err(|_| {
            oracle_error("advance_days_receipt_overflow", "tick delta exceeds usize")
        })?)
        .ok_or_else(|| oracle_error("advance_days_receipt_overflow", "receipt count overflow"))?;
    if after.tick_receipts().len() != expected_receipts {
        return Err(oracle_error(
            "advance_days_receipt_count_mismatch",
            "advance-days batch did not add one receipt per internal day",
        ));
    }
    let before_fills = fill_id_set(before);
    let after_fills = fill_id_set(after);
    if !after_fills.is_superset(&before_fills) {
        return Err(oracle_error(
            "advance_days_removed_fill_evidence",
            "advance-days batch removed committed fill evidence",
        ));
    }
    for fill_id in after_fills.difference(&before_fills) {
        let fill = after
            .orders()
            .fills()
            .iter()
            .find(|candidate| candidate.command().fill_id() == *fill_id)
            .ok_or_else(|| {
                oracle_error(
                    "advance_days_fill_missing",
                    format!("batch fill {fill_id} lacks evidence"),
                )
            })?;
        let fill_tick = fill.command().proposal().tick();
        if fill_tick < before.tick() || fill_tick >= after.tick() {
            return Err(oracle_error(
                "advance_days_fill_tick_mismatch",
                format!("batch fill {fill_id} tick is outside the batch interval"),
            ));
        }
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn verify_submit(
    before: &LiveCashStockSnapshotV1,
    sequence: u64,
    account_index: u8,
    instrument_index: u8,
    side: OrderSide,
    limit_price_raw: i64,
    quantity_units: i64,
    after: &LiveCashStockSnapshotV1,
) -> Result<(), OracleViolation> {
    let account_id = account_id(account_index)
        .map_err(|error| oracle_error("submit_invalid_account", error.to_string()))?;
    let instrument_id = instrument_id(instrument_index)
        .map_err(|error| oracle_error("submit_invalid_instrument", error.to_string()))?;
    let idempotency_key = format!("dom-sub-{sequence}");
    let existing = before.orders().submissions().iter().find(|evidence| {
        evidence.account_id() == account_id
            && evidence.command().idempotency_key() == idempotency_key
    });
    if let Some(existing) = existing {
        let expected = expected_submission_command(
            before,
            account_id,
            instrument_id,
            side,
            limit_price_raw,
            quantity_units,
            idempotency_key.as_str(),
            existing.command().created_moment(),
        )?;
        if existing.command() != &expected {
            return Err(oracle_error(
                "submit_replay_payload_mismatch",
                "existing submission evidence differs from replayed command",
            ));
        }
        if before != after {
            return Err(oracle_error(
                "submit_replay_mutated_state",
                "replayed order submission changed committed state",
            ));
        }
        return Ok(());
    }
    let new_evidence = after.orders().submissions().iter().find(|evidence| {
        evidence.account_id() == account_id
            && evidence.command().idempotency_key() == idempotency_key
    });
    let Some(new_evidence) = new_evidence else {
        return Err(oracle_error(
            "submit_missing_evidence",
            "fresh checked order submission did not publish submission evidence",
        ));
    };
    let expected = expected_submission_command(
        before,
        account_id,
        instrument_id,
        side,
        limit_price_raw,
        quantity_units,
        idempotency_key.as_str(),
        before.tick(),
    )?;
    if new_evidence.command() != &expected {
        return Err(oracle_error(
            "submit_evidence_payload_mismatch",
            "new submission evidence differs from command",
        ));
    }
    let before_order_count = before.orders().orders().len();
    let after_order_count = after.orders().orders().len();
    if after_order_count != before_order_count.saturating_add(1) {
        return Err(oracle_error(
            "submit_order_count_mismatch",
            "accepted submission did not add exactly one order",
        ));
    }
    let order = after
        .orders()
        .orders()
        .iter()
        .find(|order| {
            order.account_id() == account_id && order.order_id() == new_evidence.order_id()
        })
        .ok_or_else(|| {
            oracle_error(
                "submit_order_missing",
                "submission evidence references a missing order",
            )
        })?;
    if order.instrument_id() != instrument_id
        || order.side() != side
        || order.order_type() != OrderType::Limit
        || order.limit_price().map(Price::raw) != Some(limit_price_raw)
        || order.requested_quantity().units() != quantity_units
        || order.remaining_quantity().units() != quantity_units
        || order.status() != OrderStatus::Active
        || order.fill_policy() != OrderFillPolicy::PartialCancel
        || order.time_in_force() != TimeInForce::Day
    {
        return Err(oracle_error(
            "submit_order_fields_mismatch",
            "new order fields differ from submission command",
        ));
    }
    let reservation_id = order.reservation_id().ok_or_else(|| {
        oracle_error(
            "submit_missing_reservation",
            "accepted order has no reservation",
        )
    })?;
    let reservation = after
        .orders()
        .reservations()
        .iter()
        .find(|candidate| candidate.reservation_id() == reservation_id)
        .ok_or_else(|| {
            oracle_error("submit_missing_reservation", "order reservation is missing")
        })?;
    let expected_kind = match side {
        OrderSide::Buy => ReservationKind::OpenCashBuy,
        OrderSide::Sell => ReservationKind::CloseLong,
    };
    if reservation.kind() != expected_kind
        || reservation.state() != ReservationState::Held
        || reservation.reserved_quantity().units() != quantity_units
    {
        return Err(oracle_error(
            "submit_reservation_mismatch",
            "new order reservation fields differ from order",
        ));
    }
    let total_cash = reservation
        .total_cash_reservation()
        .map_err(|error| oracle_error("submit_reservation_invalid", error.to_string()))?;
    let before_free = net_ledger_balance(before, account_id, AccountCode::CashFree)?;
    let after_free = net_ledger_balance(after, account_id, AccountCode::CashFree)?;
    let before_reserved = net_ledger_balance(before, account_id, AccountCode::CashReservedOrder)?;
    let after_reserved = net_ledger_balance(after, account_id, AccountCode::CashReservedOrder)?;
    if side == OrderSide::Buy {
        let expected_free = before_free
            .checked_sub(i128::from(total_cash.minor_units()))
            .ok_or_else(|| oracle_error("submit_cash_overflow", "cash free delta overflow"))?;
        let expected_reserved = before_reserved
            .checked_add(i128::from(total_cash.minor_units()))
            .ok_or_else(|| oracle_error("submit_cash_overflow", "reserved cash delta overflow"))?;
        if after_free != expected_free || after_reserved != expected_reserved {
            return Err(oracle_error(
                "submit_cash_reservation_mismatch",
                "buy submission cash movement differs from reservation total",
            ));
        }
    } else if after_free != before_free || after_reserved != before_reserved {
        return Err(oracle_error(
            "submit_sell_cash_mutated",
            "cash sell submission changed cash accounts",
        ));
    }
    Ok(())
}

#[allow(clippy::too_many_arguments)]
fn expected_submission_command(
    snapshot: &LiveCashStockSnapshotV1,
    account_id: &str,
    instrument_id: &str,
    side: OrderSide,
    limit_price_raw: i64,
    quantity_units: i64,
    idempotency_key: &str,
    created_moment: u64,
) -> Result<OrderSubmissionCommandV1, OracleViolation> {
    OrderSubmissionCommandV1::new(
        account_id.to_owned(),
        instrument_id.to_owned(),
        OrderType::Limit,
        side,
        Quantity::from_units(quantity_units)
            .map_err(|error| oracle_error("submit_invalid_quantity", error.to_string()))?,
        Some(
            Price::from_raw(limit_price_raw)
                .map_err(|error| oracle_error("submit_invalid_price", error.to_string()))?,
        ),
        None,
        None,
        TimeInForce::Day,
        snapshot.generation_id(),
        idempotency_key.to_owned(),
        created_moment,
        0,
    )
    .map_err(|error| oracle_error("submit_expected_command_invalid", error.to_string()))
}

fn verify_cancel(
    before: &LiveCashStockSnapshotV1,
    sequence: u64,
    account_index: u8,
    order_number: u64,
    expected_version: u64,
    after: &LiveCashStockSnapshotV1,
) -> Result<(), OracleViolation> {
    let account_id = account_id(account_index)
        .map_err(|error| oracle_error("cancel_invalid_account", error.to_string()))?;
    let order_id = format!("ord-{account_id}-{order_number}");
    let before_order = before
        .orders()
        .orders()
        .iter()
        .find(|order| order.account_id() == account_id && order.order_id() == order_id)
        .ok_or_else(|| {
            oracle_error(
                "cancel_missing_order",
                format!("checked cancel order {order_id} does not exist"),
            )
        })?;
    if before_order.status().is_terminal() || before_order.version() != expected_version {
        let correlation_id = format!("dom-cancel-{sequence}");
        let is_replay = before_order.status() == OrderStatus::Cancelled
            && before
                .orders()
                .event_buckets()
                .iter()
                .filter(|bucket| bucket.account_id() == account_id && bucket.order_id() == order_id)
                .flat_map(|bucket| bucket.events())
                .any(|event| {
                    event.correlation_id() == correlation_id
                        && event.to_status() == OrderStatus::Cancelled
                });
        if is_replay && before == after {
            return Ok(());
        }
        if before != after {
            return Err(oracle_error(
                "cancel_rejected_mutated_state",
                "stale or terminal cancel changed state",
            ));
        }
        return Err(oracle_error(
            "cancel_transition_not_applied",
            "checked cancel did not target an active order at the expected version",
        ));
    }
    let after_order = after
        .orders()
        .orders()
        .iter()
        .find(|order| order.account_id() == account_id && order.order_id() == order_id)
        .ok_or_else(|| oracle_error("cancel_removed_order", "cancel removed order history"))?;
    if after_order.status() != OrderStatus::Cancelled
        || after_order.version() != before_order.version().saturating_add(1)
    {
        return Err(oracle_error(
            "cancel_order_transition_mismatch",
            "cancel did not move order to the next cancelled version",
        ));
    }
    let Some(reservation_id) = before_order.reservation_id() else {
        return Err(oracle_error(
            "cancel_missing_held_reservation",
            "active order lacks reservation",
        ));
    };
    let before_reservation = before
        .orders()
        .reservations()
        .iter()
        .find(|reservation| reservation.reservation_id() == reservation_id)
        .ok_or_else(|| oracle_error("cancel_missing_reservation", "held reservation missing"))?;
    let after_reservation = after
        .orders()
        .reservations()
        .iter()
        .find(|reservation| reservation.reservation_id() == reservation_id)
        .ok_or_else(|| oracle_error("cancel_removed_reservation", "reservation history removed"))?;
    if before_reservation.state() != ReservationState::Held
        || after_reservation.state() != ReservationState::Released
    {
        return Err(oracle_error(
            "cancel_reservation_transition_mismatch",
            "cancel did not release the held reservation",
        ));
    }
    let total_cash = before_reservation
        .total_cash_reservation()
        .map_err(|error| oracle_error("cancel_reservation_invalid", error.to_string()))?;
    let before_free = net_ledger_balance(before, account_id, AccountCode::CashFree)?;
    let after_free = net_ledger_balance(after, account_id, AccountCode::CashFree)?;
    let before_reserved = net_ledger_balance(before, account_id, AccountCode::CashReservedOrder)?;
    let after_reserved = net_ledger_balance(after, account_id, AccountCode::CashReservedOrder)?;
    let expected_free = before_free
        .checked_add(i128::from(total_cash.minor_units()))
        .ok_or_else(|| oracle_error("cancel_cash_overflow", "cash release overflow"))?;
    let expected_reserved = before_reserved
        .checked_sub(i128::from(total_cash.minor_units()))
        .ok_or_else(|| oracle_error("cancel_cash_overflow", "reserved release underflow"))?;
    if after_free != expected_free || after_reserved != expected_reserved {
        return Err(oracle_error(
            "cancel_cash_release_mismatch",
            "cancel cash release differs from the released reservation",
        ));
    }
    Ok(())
}

fn verify_cash_adjustment(
    before: &LiveCashStockSnapshotV1,
    sequence: u64,
    account_index: u8,
    deposit: bool,
    amount_minor: i64,
    after: &LiveCashStockSnapshotV1,
) -> Result<(), OracleViolation> {
    let account_id = account_id(account_index)
        .map_err(|error| oracle_error("cash_adjustment_invalid_account", error.to_string()))?;
    let transaction_id = format!("dom-cash-{sequence}");
    let exists_before = before
        .ledger()
        .transactions_by_account()
        .get(account_id)
        .is_some_and(|transactions| {
            transactions
                .iter()
                .any(|transaction| transaction.transaction_id() == transaction_id)
        });
    if exists_before {
        if before != after {
            return Err(oracle_error(
                "cash_adjustment_replay_mutated_state",
                "replayed cash adjustment changed state",
            ));
        }
        return Ok(());
    }
    let transaction = after
        .ledger()
        .transactions_by_account()
        .get(account_id)
        .and_then(|transactions| {
            transactions
                .iter()
                .find(|transaction| transaction.transaction_id() == transaction_id)
        });
    let Some(transaction) = transaction else {
        return Err(oracle_error(
            "cash_adjustment_missing_transaction",
            "fresh checked cash adjustment did not publish its ledger transaction",
        ));
    };
    let expected_kind = if deposit {
        LedgerTransactionKind::Deposit
    } else {
        LedgerTransactionKind::Withdrawal
    };
    if transaction.kind() != expected_kind
        || transaction.tick() != before.tick()
        || transaction.account_id() != account_id
    {
        return Err(oracle_error(
            "cash_adjustment_transaction_mismatch",
            "cash adjustment transaction kind/tick/account differs",
        ));
    }
    let before_free = net_ledger_balance(before, account_id, AccountCode::CashFree)?;
    let after_free = net_ledger_balance(after, account_id, AccountCode::CashFree)?;
    let expected_free = if deposit {
        before_free
            .checked_add(i128::from(amount_minor))
            .ok_or_else(|| oracle_error("cash_adjustment_overflow", "deposit overflow"))?
    } else {
        before_free
            .checked_sub(i128::from(amount_minor))
            .ok_or_else(|| oracle_error("cash_adjustment_overflow", "withdrawal underflow"))?
    };
    if after_free != expected_free {
        return Err(oracle_error(
            "cash_adjustment_delta_mismatch",
            "cash adjustment free-cash delta differs from command",
        ));
    }
    Ok(())
}

fn net_ledger_balance(
    snapshot: &LiveCashStockSnapshotV1,
    account_id: &str,
    code: AccountCode,
) -> Result<i128, OracleViolation> {
    let mut total = 0_i128;
    if let Some(transactions) = snapshot.ledger().transactions_by_account().get(account_id) {
        for transaction in transactions {
            for posting in transaction.postings() {
                if posting.account_code() != code {
                    continue;
                }
                let debit = i128::from(posting.debit_amount().minor_units());
                let credit = i128::from(posting.credit_amount().minor_units());
                let net = debit.checked_sub(credit).ok_or_else(|| {
                    oracle_error("ledger_arithmetic_overflow", "posting net overflow")
                })?;
                total = total.checked_add(net).ok_or_else(|| {
                    oracle_error("ledger_arithmetic_overflow", "account total overflow")
                })?;
            }
        }
    }
    Ok(total)
}

fn money_from_i128(value: i128) -> Result<Money, OracleViolation> {
    let minor_units = i64::try_from(value).map_err(|_| {
        oracle_error(
            "cash_amount_out_of_range",
            "aggregated cash amount exceeds i64 minor units",
        )
    })?;
    Ok(Money::from_minor_units(minor_units))
}

fn fill_id_set(snapshot: &LiveCashStockSnapshotV1) -> BTreeSet<&str> {
    snapshot
        .orders()
        .fills()
        .iter()
        .map(|fill| fill.command().fill_id())
        .collect()
}

fn maps_equal_ignoring_zero(
    left: &BTreeMap<(&str, &str), i128>,
    right: &BTreeMap<(&str, &str), i128>,
) -> bool {
    let keys = left
        .keys()
        .chain(right.keys())
        .copied()
        .collect::<BTreeSet<_>>();
    keys.into_iter()
        .all(|key| left.get(&key).copied().unwrap_or(0) == right.get(&key).copied().unwrap_or(0))
}

fn account_id(index: u8) -> Result<&'static str, MachineError> {
    validate_account_index(index)?;
    Ok(DOMAIN_ACCOUNT_IDS[usize::from(index)])
}

fn instrument_id(index: u8) -> Result<&'static str, MachineError> {
    validate_instrument_index(index)?;
    Ok(DOMAIN_INSTRUMENT_IDS[usize::from(index)])
}

fn validate_account_index(index: u8) -> Result<(), MachineError> {
    if usize::from(index) >= ACCOUNT_COUNT {
        return Err(domain_decode_error("domain account index is out of range"));
    }
    Ok(())
}

fn validate_instrument_index(index: u8) -> Result<(), MachineError> {
    if usize::from(index) >= INSTRUMENT_COUNT {
        return Err(domain_decode_error(
            "domain instrument index is out of range",
        ));
    }
    Ok(())
}

fn validate_clean_price(value: i64) -> Result<(), MachineError> {
    if !(MIN_SIM_PRICE_RAW..=MAX_SIM_PRICE_RAW).contains(&value) {
        return Err(domain_decode_error(
            "clean mark price is outside the simulation range",
        ));
    }
    Ok(())
}

fn side_to_byte(side: OrderSide) -> u8 {
    match side {
        OrderSide::Buy => 0,
        OrderSide::Sell => 1,
    }
}

fn side_from_byte(value: u8) -> Result<OrderSide, MachineError> {
    match value {
        0 => Ok(OrderSide::Buy),
        1 => Ok(OrderSide::Sell),
        _ => Err(domain_decode_error("invalid order side")),
    }
}

fn require_exact_length(bytes: &[u8], expected: usize) -> Result<(), MachineError> {
    if bytes.len() != expected {
        return Err(domain_decode_error(
            "domain command has an invalid canonical length",
        ));
    }
    Ok(())
}

fn read_u8(bytes: &[u8], offset: usize) -> Result<u8, MachineError> {
    bytes
        .get(offset)
        .copied()
        .ok_or_else(|| domain_decode_error("domain command is truncated"))
}

fn read_u64(bytes: &[u8], start: usize, end: usize) -> Result<u64, MachineError> {
    let array: [u8; 8] = bytes
        .get(start..end)
        .ok_or_else(|| domain_decode_error("domain command is truncated"))?
        .try_into()
        .map_err(|_| domain_decode_error("domain command u64 field is invalid"))?;
    Ok(u64::from_be_bytes(array))
}

fn read_u16(bytes: &[u8], start: usize, end: usize) -> Result<u16, MachineError> {
    let array: [u8; 2] = bytes
        .get(start..end)
        .ok_or_else(|| domain_decode_error("domain command is truncated"))?
        .try_into()
        .map_err(|_| domain_decode_error("domain command u16 field is invalid"))?;
    Ok(u16::from_be_bytes(array))
}

fn read_i64(bytes: &[u8], start: usize, end: usize) -> Result<i64, MachineError> {
    let array: [u8; 8] = bytes
        .get(start..end)
        .ok_or_else(|| domain_decode_error("domain command is truncated"))?
        .try_into()
        .map_err(|_| domain_decode_error("domain command i64 field is invalid"))?;
    Ok(i64::from_be_bytes(array))
}

fn is_sha256_hex(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn live_error(operation: &'static str, error: LiveRuntimeError) -> MachineError {
    MachineError::new(
        "live_domain_runtime_rejected",
        format!("{operation} failed: {error}"),
    )
}

fn domain_error(detail: impl Into<String>) -> MachineError {
    MachineError::new("live_domain_error", detail)
}

fn domain_decode_error(detail: impl Into<String>) -> MachineError {
    MachineError::new("invalid_domain_command", detail)
}

fn oracle_error(code: &'static str, detail: impl Into<String>) -> OracleViolation {
    OracleViolation::new(code, detail)
}

fn batch_clean_mark(
    current: i64,
    sequence: u64,
    offset: u16,
    instrument_index: usize,
) -> Result<i64, MachineError> {
    let label = format!("{sequence}:{offset}:{instrument_index}");
    let digest = digest_parts(b"SXB_SIM_BATCH_PRICE_V1", &[label.as_bytes()]);
    let raw = digest
        .as_bytes()
        .get(..8)
        .ok_or_else(|| domain_error("batch price digest is unexpectedly short"))?;
    let mut value_bytes = [0_u8; 8];
    value_bytes.copy_from_slice(raw);
    let variation = i64::try_from(u64::from_be_bytes(value_bytes) % 1_001)
        .map_err(|_| domain_error("batch price variation exceeds i64"))?
        .checked_sub(500)
        .ok_or_else(|| domain_error("batch price variation underflow"))?;
    let candidate = current
        .checked_add(variation)
        .ok_or_else(|| domain_error("batch price overflow"))?;
    Ok(candidate.clamp(MIN_SIM_PRICE_RAW, MAX_SIM_PRICE_RAW))
}
