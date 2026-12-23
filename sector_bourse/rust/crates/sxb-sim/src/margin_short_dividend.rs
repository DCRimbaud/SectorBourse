//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/margin_short_dividend.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   显式组合唯一 `LiveMarketStateV1` 与 `LiveCashStockRuntimeV1`，以两者作为保证金、空头、
//!   借券、费用、强平和结算状态 owner，串联自动月报唯一入账域、月度分红投影、钱包候选冻结、
//!   `WalletEffectSpineV1` 与真实 `WalletShortTransactionOwnerV1`，提供固定 seed、逻辑时钟、
//!   故障计划、规范保存和重载驱动的确定性仿真状态机。
//!
//! 边界与不变量：
//!   所有真实金融状态转换都通过同一市场视图委托生产 runtime、市场推进协调器、月度投影和钱包
//!   副作用 spine；本模块只构造不可变命令、保存动作证据并派生同时绑定两类 owner proven state
//!   的确定性摘要。状态编码完整携带市场快照、运行时快照、分红任务与动作日志，重载时重建并
//!   核对生产候选、跨 owner 闭包和钱包 spine；未知版本、坏摘要、截断或尾随字节必须 fail closed。
//!
//! 失败语义：
//!   业务拒绝沿用生产 runtime/spine 的原子语义；命令或解码失败不发布候选状态。崩溃边界需要
//!   显式的钱包恢复命令，普通命令在崩溃期间拒绝继续写入。
//!
//! 线程与生命周期：
//!   纯内存值对象，无全局可变状态、文件、系统时间、系统随机源、JNI 或游戏生命周期依赖。
//!
//! 已知风险：
//!   自动月报通过 `AutomaticMonthlyReportEffectOwnerV1` 复用生产 `DividendRuntimeOwnerV1` 的
//!   月度域 claim；显式分红公告/支付批次和月报 Java 写入失败恢复协议属于未冻结的 B02 合同，
//!   不在本仿真状态机中补写。真实 Campaign 宿主动作与掉电仍归 B12。
//!
//! 最近修改：2026-12-23 05:51:37 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Debug, Formatter};
use std::sync::OnceLock;

use crate::clock::ControlledClock;
use crate::error::MachineError;
use crate::hash::{digest_parts, HashDigest};
use crate::rng::Seed;
use crate::sim_market::{
    advance_one_market_tick, decode_live_owners, initialize_market, prove_live_owners,
    refresh_market_quotes, validate_clean_mark as validate_market_clean_mark, MAX_SIM_PRICE_RAW,
    MIN_SIM_PRICE_RAW,
};
use crate::simulation::{DeterministicCommand, DeterministicMachine};
use crate::wallet_effect::{
    WalletEffectCommitModeV1, WalletEffectCrashRecordV1, WalletEffectFaultPlanV1,
    WalletEffectFaultPointV1, WalletEffectSimulationCommandV1, WalletEffectSimulatorV1,
};
use sxb_application::{
    encode_live_cash_stock_snapshot, encode_live_market_state, AutomaticMonthlyReportEffectErrorV1,
    AutomaticMonthlyReportEffectOwnerV1, AutomaticMonthlyReportHostPlanV1,
    AutomaticMonthlyReportOutcomeV1, LiveAccountBootstrapV1, LiveCashStockConfigV1,
    LiveCashStockRuntimeV1, LiveCashStockSnapshotV1, LiveMarketStateV1, LiveRuntimeError,
    MonthlyDividendMarkInputV1, MonthlyDividendPositionInputV1, WalletEffectCallbackOutcomeV1,
    WalletEffectCallbackV1, WalletEffectCandidateSourceV1, WalletEffectCandidateV1,
    WalletEffectDirectionV1, WalletEffectKindV1, WalletEffectRequestV1, WalletEffectSpineV1,
    WalletEffectStateV1, WalletShortTransactionCommitErrorV1,
    WalletShortTransactionCompensationOutcomeV1, WalletShortTransactionCompleteOutcomeV1,
    WalletShortTransactionFenceV1, WalletShortTransactionModeV1, WalletShortTransactionOwnerV1,
    WalletShortTransactionPreparationV1, WalletShortTransactionRequestV1,
    WalletShortTransactionStatusKindV1, WalletShortTransactionStatusV1,
};
use sxb_ledger::CommitResult;
use sxb_orders::{
    OrderCancelCommandV1, OrderReservationPolicyV1, OrderSide, OrderStatus,
    OrderSubmissionCommandV1, OrderType, PositionLotV1, TimeInForce,
};
use sxb_types::{GenerationId, MarginLeverageV1, Money, Price, Quantity, RateBps};

const FINANCING_COMMAND_VERSION: u8 = 1;
const FINANCING_AUX_VERSION: u8 = 2;
const FINANCING_STATE_VERSION: u8 = 3;
const FINANCING_STATE_HASH_DOMAIN: &[u8] = b"SXB_SIM_FINANCING_STATE_V1";
const FINANCING_AUX_HASH_DOMAIN: &[u8] = b"SXB_SIM_FINANCING_AUX_V1";
const WALLET_SHORT_FENCE_HASH_DOMAIN: &[u8] = b"SXB_SIM_WALLET_SHORT_FENCE_STATE_V1";
const ACCOUNT_COUNT: usize = 2;
const INSTRUMENT_COUNT: usize = 2;
const DEFAULT_INITIAL_DAY: u64 = 1;
const DEFAULT_TICKS_PER_DAY: u32 = 1;
const DEFAULT_MAX_ACTIVE_ORDERS: u64 = 16;
const DEFAULT_INITIAL_CASH_MINOR: i64 = 100_000_000_000;
const DEFAULT_INITIAL_LOT_UNITS: u64 = 0;
const MAX_BATCH_DAYS: u16 = 64;
const MAX_TEXT_BYTES: usize = 4_096;

/// 保证金、空头与分红确定性仿真的初始化配置。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FinancingSimulationConfigV1 {
    seed: Seed,
    generation_id: GenerationId,
    initial_day: u64,
    tick: u64,
    ticks_per_day: u32,
    max_active_orders: u64,
    base_clean_marks: [i64; INSTRUMENT_COUNT],
    initial_cash: Money,
    initial_lot_units: u64,
    reservation_policy: OrderReservationPolicyV1,
    dividend_fault_template: Vec<DividendWalletFaultDirectiveV1>,
}

impl FinancingSimulationConfigV1 {
    /// 从固定 seed 构造两账户、两标的的确定性融资仿真配置。
    pub fn deterministic(seed: Seed) -> Result<Self, MachineError> {
        let generation_id =
            GenerationId::parse("0000000001").map_err(|error| config_error(error.to_string()))?;
        let first_variation = seed
            .get()
            .checked_rem(1_001)
            .ok_or_else(|| config_error("first price variation remainder failed"))?;
        let second_variation = seed
            .get()
            .rotate_right(17)
            .checked_rem(1_001)
            .ok_or_else(|| config_error("second price variation remainder failed"))?;
        let first_variation = i64::try_from(first_variation)
            .map_err(|_| config_error("first price variation exceeds i64"))?;
        let second_variation = i64::try_from(second_variation)
            .map_err(|_| config_error("second price variation exceeds i64"))?;
        let first_base = 100_000_i64
            .checked_add(first_variation)
            .ok_or_else(|| config_error("first base price overflow"))?;
        let second_base = 200_000_i64
            .checked_add(second_variation)
            .ok_or_else(|| config_error("second base price overflow"))?;
        let zero_rate =
            RateBps::from_minor_units(0).map_err(|error| config_error(error.to_string()))?;
        let fee_rate = RateBps::from_bps(5).map_err(|error| config_error(error.to_string()))?;
        let reservation_policy = OrderReservationPolicyV1::new(
            "financing-sim-standard".to_owned(),
            zero_rate,
            zero_rate,
            fee_rate,
            Money::from_minor_units(1),
        )
        .map_err(|error| config_error(error.to_string()))?;
        Ok(Self {
            seed,
            generation_id,
            initial_day: DEFAULT_INITIAL_DAY,
            tick: 0,
            ticks_per_day: DEFAULT_TICKS_PER_DAY,
            max_active_orders: DEFAULT_MAX_ACTIVE_ORDERS,
            base_clean_marks: [first_base, second_base],
            initial_cash: Money::from_minor_units(DEFAULT_INITIAL_CASH_MINOR),
            initial_lot_units: DEFAULT_INITIAL_LOT_UNITS,
            reservation_policy,
            dividend_fault_template: Vec::new(),
        })
    }

    /// 返回固定 seed。
    #[must_use]
    pub const fn seed(&self) -> Seed {
        self.seed
    }

    /// 返回固定保存代。
    #[must_use]
    pub const fn generation_id(&self) -> GenerationId {
        self.generation_id
    }

    /// 返回每周期的 tick 数。
    #[must_use]
    pub const fn ticks_per_day(&self) -> u32 {
        self.ticks_per_day
    }

    /// 返回初始干净标记价格。
    #[must_use]
    pub const fn base_clean_marks(&self) -> [i64; INSTRUMENT_COUNT] {
        self.base_clean_marks
    }

    /// 返回每日 tick 数并校验范围。
    pub fn with_ticks_per_day(mut self, ticks_per_day: u32) -> Result<Self, MachineError> {
        if !(1..=64).contains(&ticks_per_day) {
            return Err(config_error("ticks per day must be between one and 64"));
        }
        self.ticks_per_day = ticks_per_day;
        Ok(self)
    }

    /// 返回初始现金。
    #[must_use]
    pub const fn initial_cash(&self) -> Money {
        self.initial_cash
    }

    /// 设置初始现金。
    pub fn with_initial_cash(mut self, initial_cash: Money) -> Result<Self, MachineError> {
        if initial_cash.is_negative() {
            return Err(config_error("initial cash must be non-negative"));
        }
        self.initial_cash = initial_cash;
        Ok(self)
    }

    /// 设置每个账户每个标的的初始多头批次数量。
    pub fn with_initial_lot_units(mut self, initial_lot_units: u64) -> Self {
        self.initial_lot_units = initial_lot_units;
        self
    }

    /// 设置每个分红钱包任务共用的相对动作步故障模板。
    pub fn with_dividend_fault_template(
        mut self,
        faults: Vec<DividendWalletFaultDirectiveV1>,
    ) -> Result<Self, MachineError> {
        self.dividend_fault_template = normalize_fault_directives(faults)?;
        Ok(self)
    }
}

/// 分红钱包 effect 在任务局部动作步上的确定性故障指令。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub struct DividendWalletFaultDirectiveV1 {
    /// 从 1 开始的钱包任务局部动作步。
    pub step: u64,
    /// 在该动作步注入的钱包副作用检查点。
    pub point: WalletEffectFaultPointV1,
}

/// 钱包短事务在宿主确认后提交 Rust 账本候选时的确定性模式。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum WalletShortCommitModeV1 {
    /// 由生产 `WalletShortTransactionOwnerV1` 原子提交冻结候选。
    RuntimeCommit,
    /// 宿主已确认，但账本候选提交显式失败并进入恢复锁。
    RejectAfterConfirmation,
    /// 宿主已确认，但候选提交发生 panic 并由生产状态机捕获为恢复锁。
    PanicAfterConfirmation,
}

impl WalletShortCommitModeV1 {
    /// 返回稳定持久化名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::RuntimeCommit => "RUNTIME_COMMIT",
            Self::RejectAfterConfirmation => "REJECT_AFTER_CONFIRMATION",
            Self::PanicAfterConfirmation => "PANIC_AFTER_CONFIRMATION",
        }
    }
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct WalletShortCompensationIdentityV1 {
    pub(crate) compensation_id: String,
    pub(crate) compensation_token: String,
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) enum WalletShortTraceActionV1 {
    Prepare {
        sequence: u64,
        request: WalletShortTransactionRequestV1,
        base_fence: WalletShortTransactionFenceV1,
    },
    CompleteEffect {
        current_fence: WalletShortTransactionFenceV1,
        callback: WalletEffectCallbackV1,
        host_diagnostic_code: Option<String>,
        commit_mode: WalletShortCommitModeV1,
    },
    RequestCompensation,
    CompleteCompensation {
        compensation_id: String,
        compensation_token: String,
        callback: WalletEffectCallbackV1,
        host_diagnostic_code: Option<String>,
    },
}

#[derive(Clone, Debug, Eq, PartialEq)]
pub(crate) struct WalletShortTraceV1 {
    pub(crate) actions: Vec<WalletShortTraceActionV1>,
    pub(crate) last_compensation: Option<WalletShortCompensationIdentityV1>,
}

/// 保证金、空头、借券、强平与分红仿真的确定性命令。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum FinancingCommandV1 {
    /// 在当前 runtime tick 替换两个标的的报价。
    RefreshQuotes {
        /// 稳定命令序号。
        sequence: u64,
        /// 两个标的最新干净标记价格。
        clean_marks: [i64; INSTRUMENT_COUNT],
    },
    /// 使用当前报价推进一格 tick。
    AdvanceTick {
        /// 稳定 tick 请求序号。
        sequence: u64,
    },
    /// 自动生成稳定价格路径并推进完整游戏日。
    AdvanceDays {
        /// 稳定日批请求序号。
        sequence: u64,
        /// 推进的游戏日数。
        days: u16,
    },
    /// 提交保证金多头限价日单。
    SubmitMarginLong {
        /// 稳定提交序号。
        sequence: u64,
        /// 账户索引。
        account_index: u8,
        /// 标的索引。
        instrument_index: u8,
        /// 限价原文。
        limit_price_raw: i64,
        /// 正数量。
        quantity_units: i64,
        /// 以半倍为单位的逐单杠杆。
        leverage_half_units: u8,
    },
    /// 提交开空限价日单。
    SubmitOpenShort {
        /// 稳定提交序号。
        sequence: u64,
        /// 账户索引。
        account_index: u8,
        /// 标的索引。
        instrument_index: u8,
        /// 限价原文。
        limit_price_raw: i64,
        /// 正数量。
        quantity_units: i64,
    },
    /// 提交买入回补限价日单。
    SubmitCloseShort {
        /// 稳定提交序号。
        sequence: u64,
        /// 账户索引。
        account_index: u8,
        /// 标的索引。
        instrument_index: u8,
        /// 限价原文。
        limit_price_raw: i64,
        /// 正数量。
        quantity_units: i64,
    },
    /// 撤销指定账户内的活动订单。
    CancelOrder {
        /// 稳定撤单序号。
        sequence: u64,
        /// 账户索引。
        account_index: u8,
        /// 账户内从 1 开始的订单号。
        order_number: u64,
        /// 客户端观察到的预期订单版本。
        expected_version: u64,
    },
    /// 手工按当前日计提指定空头合同的借券费。
    AccrueBorrowFee {
        /// 稳定命令序号。
        sequence: u64,
        /// 账户索引。
        account_index: u8,
        /// 标的索引。
        instrument_index: u8,
        /// 按借券身份稳定排序后的合同序号。
        borrow_ordinal: u32,
    },
    /// 在当前 tick 召回指定借券合同。
    RecallBorrow {
        /// 稳定命令序号。
        sequence: u64,
        /// 账户索引。
        account_index: u8,
        /// 标的索引。
        instrument_index: u8,
        /// 按借券身份稳定排序后的合同序号。
        borrow_ordinal: u32,
        /// 强制买券宽限 tick 数。
        buy_in_window_ticks: i64,
    },
    /// 在当前 tick 对已到期召回合同执行强制买券。
    ExecuteBuyIn {
        /// 稳定命令序号。
        sequence: u64,
        /// 账户索引。
        account_index: u8,
        /// 标的索引。
        instrument_index: u8,
        /// 按借券身份稳定排序后的合同序号。
        borrow_ordinal: u32,
        /// 外部强平证据 SHA-256。
        evidence_hash: String,
    },
    /// 用生产月度分红投影冻结一个账户的钱包候选批次并入队。
    QueueDividends {
        /// 稳定命令序号。
        sequence: u64,
        /// 账户索引。
        account_index: u8,
        /// 稳定月报周期序号。
        period_index: u64,
        /// 钱包效果尝试序号。
        attempt_number: u32,
    },
    /// 请求一次钱包宿主动作。
    WalletRequestHostEffect {
        /// 稳定命令序号。
        sequence: u64,
        /// 分红任务身份。
        job_id: u64,
    },
    /// 向生产钱包 spine 交付一批宿主回调结果。
    WalletDeliverCallbacks {
        /// 稳定命令序号。
        sequence: u64,
        /// 分红任务身份。
        job_id: u64,
        /// 非空回调结果顺序。
        outcomes: Vec<WalletEffectCallbackOutcomeV1>,
    },
    /// 尝试提交已确认的钱包容量候选。
    WalletCommitCapacity {
        /// 稳定命令序号。
        sequence: u64,
        /// 分红任务身份。
        job_id: u64,
        /// 提交成功、显式失败或 panic 注入模式。
        mode: WalletEffectCommitModeV1,
    },
    /// 请求一次显式钱包补偿。
    WalletRequestCompensation {
        /// 稳定命令序号。
        sequence: u64,
        /// 分红任务身份。
        job_id: u64,
    },
    /// 将未知宿主结果写入生产钱包 spine。
    WalletMarkResultUnknown {
        /// 稳定命令序号。
        sequence: u64,
        /// 分红任务身份。
        job_id: u64,
    },
    /// 解除钱包崩溃边界并执行生产确定性恢复。
    WalletRecoverCrash {
        /// 稳定命令序号。
        sequence: u64,
        /// 分红任务身份。
        job_id: u64,
    },
    /// 按宿主真实月界事实领取自动月报域并冻结钱包候选。
    QueueMonthlyReport {
        /// 稳定命令序号。
        sequence: u64,
        /// 账户索引。
        account_index: u8,
        /// 宿主报告的回调游戏日。
        reporting_day: u64,
        /// 是否首次观察到进入新月份。
        month_boundary_observed: bool,
        /// 钱包效果尝试序号。
        attempt_number: u32,
    },
    /// 通过生产钱包短事务 owner 规划一次宿主动作。
    WalletShortPrepare {
        /// 稳定命令与仿真规划 fence 序号。
        sequence: u64,
        /// 请求稳定身份。
        request_id: String,
        /// 账户索引。
        account_index: u8,
        /// 钱包短事务模式。
        mode: WalletShortTransactionModeV1,
        /// 请求金额最小货币单位。
        requested_minor_units: i64,
        /// 宿主钱包观察余额最小货币单位。
        observed_wallet_balance_minor_units: i64,
    },
    /// 向生产钱包短事务 owner 交付一次显式宿主结果。
    WalletShortCompleteEffect {
        /// 稳定命令序号。
        sequence: u64,
        /// 携带精确操作、尝试、幂等令牌和载荷指纹的回调。
        callback: WalletEffectCallbackV1,
        /// 可选宿主诊断码。
        host_diagnostic_code: Option<String>,
        /// 宿主确认后的候选提交模式。
        commit_mode: WalletShortCommitModeV1,
    },
    /// 为已确认但未提交的钱包候选请求唯一一次显式补偿。
    WalletShortRequestCompensation {
        /// 稳定命令序号。
        sequence: u64,
    },
    /// 记录生产钱包短事务 owner 发出的唯一一次补偿宿主结果。
    WalletShortCompleteCompensation {
        /// 稳定命令序号。
        sequence: u64,
        /// 生产 owner 发出的补偿身份。
        compensation_id: String,
        /// 生产 owner 发出的补偿幂等令牌。
        compensation_token: String,
        /// 补偿回调的精确身份与结果。
        callback: WalletEffectCallbackV1,
        /// 可选宿主诊断码。
        host_diagnostic_code: Option<String>,
    },
}

impl DeterministicCommand for FinancingCommandV1 {
    fn encode(&self, output: &mut Vec<u8>) {
        output.push(FINANCING_COMMAND_VERSION);
        match self {
            Self::RefreshQuotes {
                sequence,
                clean_marks,
            } => {
                output.push(0);
                output.extend_from_slice(&sequence.to_be_bytes());
                for mark in clean_marks {
                    output.extend_from_slice(&mark.to_be_bytes());
                }
            }
            Self::AdvanceTick { sequence } => {
                output.push(1);
                output.extend_from_slice(&sequence.to_be_bytes());
            }
            Self::AdvanceDays { sequence, days } => {
                output.push(2);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.extend_from_slice(&days.to_be_bytes());
            }
            Self::SubmitMarginLong {
                sequence,
                account_index,
                instrument_index,
                limit_price_raw,
                quantity_units,
                leverage_half_units,
            } => {
                output.push(3);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.push(*account_index);
                output.push(*instrument_index);
                output.extend_from_slice(&limit_price_raw.to_be_bytes());
                output.extend_from_slice(&quantity_units.to_be_bytes());
                output.push(*leverage_half_units);
            }
            Self::SubmitOpenShort {
                sequence,
                account_index,
                instrument_index,
                limit_price_raw,
                quantity_units,
            }
            | Self::SubmitCloseShort {
                sequence,
                account_index,
                instrument_index,
                limit_price_raw,
                quantity_units,
            } => {
                output.push(match self {
                    Self::SubmitOpenShort { .. } => 4,
                    Self::SubmitCloseShort { .. } => 5,
                    _ => 0,
                });
                output.extend_from_slice(&sequence.to_be_bytes());
                output.push(*account_index);
                output.push(*instrument_index);
                output.extend_from_slice(&limit_price_raw.to_be_bytes());
                output.extend_from_slice(&quantity_units.to_be_bytes());
            }
            Self::CancelOrder {
                sequence,
                account_index,
                order_number,
                expected_version,
            } => {
                output.push(6);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.push(*account_index);
                output.extend_from_slice(&order_number.to_be_bytes());
                output.extend_from_slice(&expected_version.to_be_bytes());
            }
            Self::AccrueBorrowFee {
                sequence,
                account_index,
                instrument_index,
                borrow_ordinal,
            } => {
                output.push(7);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.push(*account_index);
                output.push(*instrument_index);
                output.extend_from_slice(&borrow_ordinal.to_be_bytes());
            }
            Self::RecallBorrow {
                sequence,
                account_index,
                instrument_index,
                borrow_ordinal,
                buy_in_window_ticks,
            } => {
                output.push(8);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.push(*account_index);
                output.push(*instrument_index);
                output.extend_from_slice(&borrow_ordinal.to_be_bytes());
                output.extend_from_slice(&buy_in_window_ticks.to_be_bytes());
            }
            Self::ExecuteBuyIn {
                sequence,
                account_index,
                instrument_index,
                borrow_ordinal,
                evidence_hash,
            } => {
                output.push(9);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.push(*account_index);
                output.push(*instrument_index);
                output.extend_from_slice(&borrow_ordinal.to_be_bytes());
                let length = u32::try_from(evidence_hash.len()).unwrap_or(u32::MAX);
                output.extend_from_slice(&length.to_be_bytes());
                output.extend_from_slice(evidence_hash.as_bytes());
            }
            Self::QueueDividends {
                sequence,
                account_index,
                period_index,
                attempt_number,
            } => {
                output.push(10);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.push(*account_index);
                output.extend_from_slice(&period_index.to_be_bytes());
                output.extend_from_slice(&attempt_number.to_be_bytes());
            }
            Self::WalletRequestHostEffect { sequence, job_id } => {
                encode_wallet_command(output, 11, *sequence, *job_id);
            }
            Self::WalletDeliverCallbacks {
                sequence,
                job_id,
                outcomes,
            } => {
                encode_wallet_command(output, 12, *sequence, *job_id);
                let count = u32::try_from(outcomes.len()).unwrap_or(u32::MAX);
                output.extend_from_slice(&count.to_be_bytes());
                for outcome in outcomes {
                    output.push(callback_outcome_tag(*outcome));
                }
            }
            Self::WalletCommitCapacity {
                sequence,
                job_id,
                mode,
            } => {
                encode_wallet_command(output, 13, *sequence, *job_id);
                output.push(commit_mode_tag(*mode));
            }
            Self::WalletRequestCompensation { sequence, job_id } => {
                encode_wallet_command(output, 14, *sequence, *job_id);
            }
            Self::WalletMarkResultUnknown { sequence, job_id } => {
                encode_wallet_command(output, 15, *sequence, *job_id);
            }
            Self::WalletRecoverCrash { sequence, job_id } => {
                encode_wallet_command(output, 16, *sequence, *job_id);
            }
            Self::QueueMonthlyReport {
                sequence,
                account_index,
                reporting_day,
                month_boundary_observed,
                attempt_number,
            } => {
                output.push(17);
                output.extend_from_slice(&sequence.to_be_bytes());
                output.push(*account_index);
                output.extend_from_slice(&reporting_day.to_be_bytes());
                output.push(u8::from(*month_boundary_observed));
                output.extend_from_slice(&attempt_number.to_be_bytes());
            }
            Self::WalletShortPrepare {
                sequence,
                request_id,
                account_index,
                mode,
                requested_minor_units,
                observed_wallet_balance_minor_units,
            } => {
                output.push(18);
                output.extend_from_slice(&sequence.to_be_bytes());
                encode_text(output, request_id);
                output.push(*account_index);
                output.push(wallet_short_mode_tag(*mode));
                output.extend_from_slice(&requested_minor_units.to_be_bytes());
                output.extend_from_slice(&observed_wallet_balance_minor_units.to_be_bytes());
            }
            Self::WalletShortCompleteEffect {
                sequence,
                callback,
                host_diagnostic_code,
                commit_mode,
            } => {
                output.push(19);
                output.extend_from_slice(&sequence.to_be_bytes());
                encode_callback(output, callback);
                encode_optional_text(output, host_diagnostic_code.as_deref());
                output.push(wallet_short_commit_mode_tag(*commit_mode));
            }
            Self::WalletShortRequestCompensation { sequence } => {
                output.push(20);
                output.extend_from_slice(&sequence.to_be_bytes());
            }
            Self::WalletShortCompleteCompensation {
                sequence,
                compensation_id,
                compensation_token,
                callback,
                host_diagnostic_code,
            } => {
                output.push(21);
                output.extend_from_slice(&sequence.to_be_bytes());
                encode_text(output, compensation_id);
                encode_text(output, compensation_token);
                encode_callback(output, callback);
                encode_optional_text(output, host_diagnostic_code.as_deref());
            }
        }
    }

    fn decode(bytes: &[u8]) -> Result<Self, MachineError> {
        let mut cursor = Cursor::new(bytes);
        let version = cursor.read_u8()?;
        if version != FINANCING_COMMAND_VERSION {
            return Err(command_decode_error(
                "unsupported financing command version",
            ));
        }
        let kind = cursor.read_u8()?;
        let command = match kind {
            0 => {
                let sequence = cursor.read_u64()?;
                let clean_marks = [cursor.read_i64()?, cursor.read_i64()?];
                validate_clean_mark(clean_marks[0])?;
                validate_clean_mark(clean_marks[1])?;
                Self::RefreshQuotes {
                    sequence,
                    clean_marks,
                }
            }
            1 => Self::AdvanceTick {
                sequence: cursor.read_u64()?,
            },
            2 => {
                let sequence = cursor.read_u64()?;
                let days = cursor.read_u16()?;
                if days == 0 || days > MAX_BATCH_DAYS {
                    return Err(command_decode_error(
                        "advance-days batch must be between one and 64 days",
                    ));
                }
                Self::AdvanceDays { sequence, days }
            }
            3 => {
                let sequence = cursor.read_u64()?;
                let account_index = cursor.read_u8()?;
                let instrument_index = cursor.read_u8()?;
                validate_indices(account_index, instrument_index)?;
                let limit_price_raw = cursor.read_i64()?;
                let quantity_units = cursor.read_i64()?;
                validate_positive_order(limit_price_raw, quantity_units)?;
                let leverage_half_units = cursor.read_u8()?;
                MarginLeverageV1::from_half_units(i64::from(leverage_half_units))
                    .map_err(|error| command_decode_error(error.to_string()))?;
                Self::SubmitMarginLong {
                    sequence,
                    account_index,
                    instrument_index,
                    limit_price_raw,
                    quantity_units,
                    leverage_half_units,
                }
            }
            4 | 5 => {
                let sequence = cursor.read_u64()?;
                let account_index = cursor.read_u8()?;
                let instrument_index = cursor.read_u8()?;
                validate_indices(account_index, instrument_index)?;
                let limit_price_raw = cursor.read_i64()?;
                let quantity_units = cursor.read_i64()?;
                validate_positive_order(limit_price_raw, quantity_units)?;
                if kind == 4 {
                    Self::SubmitOpenShort {
                        sequence,
                        account_index,
                        instrument_index,
                        limit_price_raw,
                        quantity_units,
                    }
                } else {
                    Self::SubmitCloseShort {
                        sequence,
                        account_index,
                        instrument_index,
                        limit_price_raw,
                        quantity_units,
                    }
                }
            }
            6 => {
                let sequence = cursor.read_u64()?;
                let account_index = cursor.read_u8()?;
                let instrument_index = 0;
                validate_indices(account_index, instrument_index)?;
                let order_number = cursor.read_u64()?;
                let expected_version = cursor.read_u64()?;
                if order_number == 0 || expected_version == 0 {
                    return Err(command_decode_error(
                        "cancel order number and expected version must be positive",
                    ));
                }
                Self::CancelOrder {
                    sequence,
                    account_index,
                    order_number,
                    expected_version,
                }
            }
            7 => {
                let sequence = cursor.read_u64()?;
                let account_index = cursor.read_u8()?;
                let instrument_index = cursor.read_u8()?;
                validate_indices(account_index, instrument_index)?;
                let borrow_ordinal = cursor.read_u32()?;
                Self::AccrueBorrowFee {
                    sequence,
                    account_index,
                    instrument_index,
                    borrow_ordinal,
                }
            }
            8 => {
                let sequence = cursor.read_u64()?;
                let account_index = cursor.read_u8()?;
                let instrument_index = cursor.read_u8()?;
                validate_indices(account_index, instrument_index)?;
                let borrow_ordinal = cursor.read_u32()?;
                let buy_in_window_ticks = cursor.read_i64()?;
                if buy_in_window_ticks <= 0 {
                    return Err(command_decode_error(
                        "borrow recall window must be positive",
                    ));
                }
                Self::RecallBorrow {
                    sequence,
                    account_index,
                    instrument_index,
                    borrow_ordinal,
                    buy_in_window_ticks,
                }
            }
            9 => {
                let sequence = cursor.read_u64()?;
                let account_index = cursor.read_u8()?;
                let instrument_index = cursor.read_u8()?;
                validate_indices(account_index, instrument_index)?;
                let borrow_ordinal = cursor.read_u32()?;
                let length = cursor.read_u32()?;
                let length = usize::try_from(length)
                    .map_err(|_| command_decode_error("evidence length exceeds usize"))?;
                let evidence_hash = cursor.read_text_body(length)?;
                if !is_sha256_hex(&evidence_hash) {
                    return Err(command_decode_error(
                        "buy-in evidence hash must be lower-case SHA-256",
                    ));
                }
                Self::ExecuteBuyIn {
                    sequence,
                    account_index,
                    instrument_index,
                    borrow_ordinal,
                    evidence_hash,
                }
            }
            10 => {
                let sequence = cursor.read_u64()?;
                let account_index = cursor.read_u8()?;
                validate_indices(account_index, 0)?;
                let period_index = cursor.read_u64()?;
                let attempt_number = cursor.read_u32()?;
                if attempt_number == 0 {
                    return Err(command_decode_error(
                        "dividend wallet attempt number must be positive",
                    ));
                }
                Self::QueueDividends {
                    sequence,
                    account_index,
                    period_index,
                    attempt_number,
                }
            }
            11 => {
                let (sequence, job_id) = decode_wallet_command_header(&mut cursor)?;
                Self::WalletRequestHostEffect { sequence, job_id }
            }
            12 => {
                let (sequence, job_id) = decode_wallet_command_header(&mut cursor)?;
                let count = cursor.read_u32()?;
                if count == 0 {
                    return Err(command_decode_error(
                        "wallet callback batch must be nonempty",
                    ));
                }
                let capacity = usize::try_from(count)
                    .map_err(|_| command_decode_error("callback count exceeds usize"))?;
                let mut outcomes = Vec::with_capacity(capacity);
                for _ in 0..count {
                    outcomes.push(callback_outcome_from_tag(cursor.read_u8()?)?);
                }
                Self::WalletDeliverCallbacks {
                    sequence,
                    job_id,
                    outcomes,
                }
            }
            13 => {
                let (sequence, job_id) = decode_wallet_command_header(&mut cursor)?;
                let mode = commit_mode_from_tag(cursor.read_u8()?)?;
                Self::WalletCommitCapacity {
                    sequence,
                    job_id,
                    mode,
                }
            }
            14 => {
                let (sequence, job_id) = decode_wallet_command_header(&mut cursor)?;
                Self::WalletRequestCompensation { sequence, job_id }
            }
            15 => {
                let (sequence, job_id) = decode_wallet_command_header(&mut cursor)?;
                Self::WalletMarkResultUnknown { sequence, job_id }
            }
            16 => {
                let (sequence, job_id) = decode_wallet_command_header(&mut cursor)?;
                Self::WalletRecoverCrash { sequence, job_id }
            }
            17 => {
                let sequence = cursor.read_u64()?;
                let account_index = cursor.read_u8()?;
                validate_indices(account_index, 0)?;
                let reporting_day = cursor.read_u64()?;
                let month_boundary_observed = match cursor.read_u8()? {
                    0 => false,
                    1 => true,
                    _ => {
                        return Err(command_decode_error(
                            "monthly report boundary flag must be zero or one",
                        ))
                    }
                };
                let attempt_number = cursor.read_u32()?;
                if attempt_number == 0 {
                    return Err(command_decode_error(
                        "monthly report wallet attempt number must be positive",
                    ));
                }
                Self::QueueMonthlyReport {
                    sequence,
                    account_index,
                    reporting_day,
                    month_boundary_observed,
                    attempt_number,
                }
            }
            18 => {
                let sequence = cursor.read_u64()?;
                let request_id = cursor.read_text()?;
                let account_index = cursor.read_u8()?;
                validate_indices(account_index, 0)?;
                let mode = wallet_short_mode_from_tag(cursor.read_u8()?)?;
                let requested_minor_units = cursor.read_i64()?;
                let observed_wallet_balance_minor_units = cursor.read_i64()?;
                Self::WalletShortPrepare {
                    sequence,
                    request_id,
                    account_index,
                    mode,
                    requested_minor_units,
                    observed_wallet_balance_minor_units,
                }
            }
            19 => {
                let sequence = cursor.read_u64()?;
                let callback = decode_callback(&mut cursor)?;
                let host_diagnostic_code = decode_optional_text(&mut cursor)?;
                let commit_mode = wallet_short_commit_mode_from_tag(cursor.read_u8()?)?;
                Self::WalletShortCompleteEffect {
                    sequence,
                    callback,
                    host_diagnostic_code,
                    commit_mode,
                }
            }
            20 => Self::WalletShortRequestCompensation {
                sequence: cursor.read_u64()?,
            },
            21 => {
                let sequence = cursor.read_u64()?;
                let compensation_id = cursor.read_text()?;
                let compensation_token = cursor.read_text()?;
                let callback = decode_callback(&mut cursor)?;
                let host_diagnostic_code = decode_optional_text(&mut cursor)?;
                Self::WalletShortCompleteCompensation {
                    sequence,
                    compensation_id,
                    compensation_token,
                    callback,
                    host_diagnostic_code,
                }
            }
            _ => return Err(command_decode_error("unknown financing command kind")),
        };
        cursor.require_finished()?;
        Ok(command)
    }
}

/// 一条已冻结月度模拟分红钱包任务的不可变条款。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendJobSpecV1 {
    pub(crate) period_key: String,
    pub(crate) reporting_day: u64,
    pub(crate) account_id: String,
    pub(crate) instrument_id: String,
    pub(crate) signed_units: i64,
    pub(crate) clean_mark_raw: i64,
    pub(crate) direction: WalletEffectDirectionV1,
    pub(crate) amount: Money,
    pub(crate) attempt_number: u32,
    pub(crate) policy_version: String,
    pub(crate) yield_ppm: i64,
}

impl DividendJobSpecV1 {
    /// 返回稳定月报周期键。
    #[must_use]
    pub fn period_key(&self) -> &str {
        &self.period_key
    }

    /// 返回冻结时归属该周期的宿主报告日；时间加速下可迟于自然月末。
    #[must_use]
    pub const fn reporting_day(&self) -> u64 {
        self.reporting_day
    }

    /// 返回外部钱包/仿真账户身份。
    #[must_use]
    pub fn account_id(&self) -> &str {
        &self.account_id
    }

    /// 返回持仓标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        &self.instrument_id
    }

    /// 返回冻结时的带符号净持仓数量。
    #[must_use]
    pub const fn signed_units(&self) -> i64 {
        self.signed_units
    }

    /// 返回冻结时的干净标记价格原文。
    #[must_use]
    pub const fn clean_mark_raw(&self) -> i64 {
        self.clean_mark_raw
    }

    /// 返回钱包资金方向。
    #[must_use]
    pub const fn direction(&self) -> WalletEffectDirectionV1 {
        self.direction
    }

    /// 返回严格正的分红金额。
    #[must_use]
    pub const fn amount(&self) -> Money {
        self.amount
    }

    /// 返回钱包副作用尝试序号。
    #[must_use]
    pub const fn attempt_number(&self) -> u32 {
        self.attempt_number
    }

    /// 返回冻结的月度分红模型版本。
    #[must_use]
    pub fn policy_version(&self) -> &str {
        &self.policy_version
    }

    /// 返回冻结的月度收益率 ppm。
    #[must_use]
    pub const fn yield_ppm(&self) -> i64 {
        self.yield_ppm
    }

    fn request(&self) -> Result<WalletEffectRequestV1, MachineError> {
        WalletEffectCandidateSourceV1::MonthlyReportDividend {
            period_key: self.period_key.clone(),
            instrument_id: self.instrument_id.clone(),
            account_id: self.account_id.clone(),
            direction: self.direction,
            amount: self.amount,
            attempt_number: self.attempt_number,
        }
        .into_request()
        .map_err(|error| wallet_error("freeze dividend request", error))
    }

    fn candidate(&self) -> Result<WalletEffectCandidateV1, MachineError> {
        self.request()?
            .freeze()
            .map_err(|error| wallet_error("freeze dividend candidate", error))
    }
}

/// 一个确定性分红钱包任务及其已应用动作证据。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct DividendJobRecordV1 {
    spec: DividendJobSpecV1,
    candidate: WalletEffectCandidateV1,
    faults: Vec<DividendWalletFaultDirectiveV1>,
    actions: Vec<WalletEffectSimulationCommandV1>,
}

impl DividendJobRecordV1 {
    /// 返回任务冻结条款。
    #[must_use]
    pub const fn spec(&self) -> &DividendJobSpecV1 {
        &self.spec
    }

    /// 返回生产钱包候选身份与载荷。
    #[must_use]
    pub const fn candidate(&self) -> &WalletEffectCandidateV1 {
        &self.candidate
    }

    /// 返回任务相对动作步故障计划。
    #[must_use]
    pub fn faults(&self) -> &[DividendWalletFaultDirectiveV1] {
        &self.faults
    }

    /// 返回已成功应用的钱包动作日志。
    #[must_use]
    pub fn actions(&self) -> &[WalletEffectSimulationCommandV1] {
        &self.actions
    }
}

/// 单个分红钱包任务经生产 spine/oracle 重放后的可观测状态。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct WalletEffectJobObservationV1 {
    /// 当前生产钱包 spine 状态。
    pub state: WalletEffectStateV1,
    /// 是否仍冻结着待提交容量候选。
    pub candidate_present: bool,
    /// 候选提交回调是否已经尝试。
    pub capacity_commit_attempted: bool,
    /// 候选容量是否已经成功提交。
    pub capacity_committed: bool,
    /// 是否已经发出过显式补偿请求。
    pub compensation_requested: bool,
    /// 已接受宿主动作请求次数。
    pub external_wallet_effect_count: u32,
    /// 已接受显式补偿请求次数。
    pub external_compensation_count: u32,
    /// 已进入容量提交回调的次数。
    pub capacity_commit_attempt_count: u32,
    /// 容量提交成功次数。
    pub capacity_commit_success_count: u32,
    /// 已应用 Confirmed 回调次数。
    pub confirmed_callback_count: u32,
    /// 已应用 Failed 回调次数。
    pub failed_callback_count: u32,
    /// 已应用 Unknown 回调或未知结果标记次数。
    pub unknown_result_count: u32,
    /// 已应用 Compensated 回调次数。
    pub compensated_callback_count: u32,
    /// 与终态或既有状态冲突的回调次数。
    pub contradictory_callback_count: u32,
    /// 首次进入恢复锁次数。
    pub recovery_entry_count: u32,
    /// 重复回调被忽略次数。
    pub duplicate_callback_count: u32,
    /// 故障计划产生的重复交付条数。
    pub duplicate_delivery_count: u32,
    /// 故障计划逆序交付条数。
    pub reordered_delivery_count: u32,
    /// 当前尚未解除的崩溃记录。
    pub crash: Option<WalletEffectCrashRecordV1>,
}

/// 融资/空头/分红领域状态的可观测增长指标。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct FinancingDomainMetrics {
    /// 当前报价标的数。
    pub instrument_count: usize,
    /// 当前账户数。
    pub account_count: usize,
    /// 累计订单数。
    pub total_orders: usize,
    /// 当前非终态订单数。
    pub active_orders: usize,
    /// 当前 Held 预占数。
    pub held_reservations: usize,
    /// 累计账本交易数。
    pub ledger_transactions: usize,
    /// 累计成交证据数。
    pub fills: usize,
    /// 当前多头持仓批次数。
    pub long_lots: usize,
    /// 当前空头持仓批次数。
    pub short_lots: usize,
    /// 保证金容量 journal 全部条目数。
    pub margin_entries: usize,
    /// 当前仍占用的保证金容量条目数。
    pub held_margin_entries: usize,
    /// 当前借券池活动预占数。
    pub active_borrow_reservations: usize,
    /// 借券合同总数。
    pub borrow_contracts: usize,
    /// 当前强平计划数。
    pub liquidation_plans: usize,
    /// 分红钱包任务数。
    pub dividend_jobs: usize,
    /// 钱包动作证据总数。
    pub wallet_action_entries: usize,
    /// 最近一次规范状态编码字节数。
    pub encoded_state_bytes: usize,
}

impl FinancingDomainMetrics {
    /// 返回应保持有界的当前工作集条目数。
    #[must_use]
    pub fn working_set_len(self) -> usize {
        self.instrument_count
            .saturating_add(self.account_count)
            .saturating_add(self.active_orders)
            .saturating_add(self.held_reservations)
            .saturating_add(self.held_margin_entries)
            .saturating_add(self.active_borrow_reservations)
            .saturating_add(self.short_lots)
            .saturating_add(self.liquidation_plans)
    }

    /// 返回随真实已提交业务证据增长的历史条目数。
    #[must_use]
    pub fn historical_evidence_len(self) -> usize {
        self.total_orders
            .saturating_add(self.ledger_transactions)
            .saturating_add(self.fills)
            .saturating_add(self.long_lots)
            .saturating_add(self.margin_entries)
            .saturating_add(self.borrow_contracts)
            .saturating_add(self.dividend_jobs)
            .saturating_add(self.wallet_action_entries)
    }
}

/// 由唯一市场 owner、生产 live runtime 与分红钱包任务组成的确定性融资领域状态。
#[derive(Clone)]
pub struct FinancingDomainState {
    seed: Seed,
    runtime: LiveCashStockRuntimeV1,
    market: LiveMarketStateV1,
    snapshot: LiveCashStockSnapshotV1,
    next_job_id: u64,
    jobs: BTreeMap<u64, DividendJobRecordV1>,
    dividend_fault_template: Vec<DividendWalletFaultDirectiveV1>,
    automatic_monthly_reports: AutomaticMonthlyReportEffectOwnerV1,
    wallet_short_transactions: WalletShortTransactionOwnerV1,
    wallet_short_trace: Option<WalletShortTraceV1>,
    domain_hash: HashDigest,
    encoded_state: OnceLock<Vec<u8>>,
}

impl Debug for FinancingDomainState {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("FinancingDomainState")
            .field("day_id", &self.market.clock().day_id())
            .field("local_tick", &self.market.view().local_tick())
            .field("ledger_tick", &self.market.ledger_tick())
            .field("job_count", &self.jobs.len())
            .field("domain_hash", &self.domain_hash)
            .finish_non_exhaustive()
    }
}

impl FinancingDomainState {
    /// 从固定配置初始化生产 live runtime 与空分红任务集合。
    pub fn initialize(config: FinancingSimulationConfigV1) -> Result<Self, MachineError> {
        let (runtime, market) = initialize_runtime(&config)?;
        let snapshot = prove_live_owners(&runtime, &market)?;
        let automatic_monthly_reports = AutomaticMonthlyReportEffectOwnerV1::new(format!(
            "financing-sim-dividend-{}",
            config.seed.get()
        ))
        .map_err(|error| automatic_monthly_error("initialize monthly report owner", &error))?;
        let mut state = Self {
            seed: config.seed,
            runtime,
            market,
            snapshot,
            next_job_id: 1,
            jobs: BTreeMap::new(),
            dividend_fault_template: normalize_fault_directives(config.dividend_fault_template)?,
            automatic_monthly_reports,
            wallet_short_transactions: WalletShortTransactionOwnerV1::default(),
            wallet_short_trace: None,
            domain_hash: HashDigest::ZERO,
            encoded_state: OnceLock::new(),
        };
        state.refresh()?;
        Ok(state)
    }

    /// 返回底层生产 live runtime。
    #[must_use]
    pub const fn runtime(&self) -> &LiveCashStockRuntimeV1 {
        &self.runtime
    }

    /// 返回唯一已提交市场 owner。
    #[must_use]
    pub const fn market(&self) -> &LiveMarketStateV1 {
        &self.market
    }

    /// 返回与 runtime 同步的生产规范快照。
    #[must_use]
    pub const fn snapshot(&self) -> &LiveCashStockSnapshotV1 {
        &self.snapshot
    }

    /// 返回完整领域状态摘要。
    #[must_use]
    pub const fn domain_state_hash(&self) -> HashDigest {
        self.domain_hash
    }

    /// 返回下一个分红任务身份。
    #[must_use]
    pub const fn next_job_id(&self) -> u64 {
        self.next_job_id
    }

    /// 返回全部分红钱包任务。
    #[must_use]
    pub const fn jobs(&self) -> &BTreeMap<u64, DividendJobRecordV1> {
        &self.jobs
    }

    /// 返回指定分红任务。
    #[must_use]
    pub fn job(&self, job_id: u64) -> Option<&DividendJobRecordV1> {
        self.jobs.get(&job_id)
    }

    /// 返回分红任务共用故障模板。
    #[must_use]
    pub fn dividend_fault_template(&self) -> &[DividendWalletFaultDirectiveV1] {
        &self.dividend_fault_template
    }

    /// 返回自动月报唯一入账域 owner。
    #[must_use]
    pub const fn automatic_monthly_reports(&self) -> &AutomaticMonthlyReportEffectOwnerV1 {
        &self.automatic_monthly_reports
    }

    /// 返回当前生产钱包短事务 owner 的只读状态。
    #[must_use]
    pub fn wallet_short_status(&self) -> Option<WalletShortTransactionStatusV1> {
        self.wallet_short_transactions.status()
    }

    /// 返回当前钱包短事务恢复轨迹动作数；无在途或恢复记录时为零。
    #[must_use]
    pub fn wallet_short_trace_len(&self) -> usize {
        self.wallet_short_trace
            .as_ref()
            .map_or(0, |trace| trace.actions.len())
    }

    pub(crate) fn wallet_short_trace(&self) -> Option<&WalletShortTraceV1> {
        self.wallet_short_trace.as_ref()
    }

    /// 返回最近一次生产 owner 发出的显式补偿身份。
    #[must_use]
    pub fn wallet_short_compensation_identity(&self) -> Option<(&str, &str)> {
        self.wallet_short_trace
            .as_ref()
            .and_then(|trace| trace.last_compensation.as_ref())
            .map(|identity| {
                (
                    identity.compensation_id.as_str(),
                    identity.compensation_token.as_str(),
                )
            })
    }

    /// 返回当前状态规范编码字节数。
    #[must_use]
    pub fn encoded_state_len(&self) -> usize {
        self.encoded_state.get().map_or(0, Vec::len)
    }

    /// 返回当前增长的定量指标。
    #[must_use]
    pub fn metrics(&self) -> FinancingDomainMetrics {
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
            .filter(|reservation| reservation.state() == sxb_orders::ReservationState::Held)
            .count();
        let ledger_transactions = self
            .snapshot
            .ledger()
            .transactions_by_account()
            .values()
            .fold(0_usize, |total, transactions| {
                total.saturating_add(transactions.len())
            });
        let long_lots = self
            .snapshot
            .positions()
            .accounts()
            .values()
            .fold(0_usize, |total, account| {
                total.saturating_add(account.lots().len())
            });
        let short_lots = self
            .snapshot
            .short_position_books()
            .values()
            .fold(0_usize, |total, book| {
                total.saturating_add(book.lots().len())
            });
        let margin_entries = self
            .snapshot
            .margin_capacity()
            .journals()
            .values()
            .fold(0_usize, |total, journal| {
                total.saturating_add(journal.entries().len())
            });
        let held_margin_entries = self
            .snapshot
            .margin_capacity()
            .journals()
            .values()
            .flat_map(|journal| journal.entries())
            .filter(|entry| entry.is_held())
            .count();
        let active_borrow_reservations = self
            .snapshot
            .stock_borrow_pools()
            .values()
            .fold(0_usize, |total, pool| {
                total.saturating_add(pool.reservation_count())
            });
        let borrow_contracts = self
            .snapshot
            .stock_borrow_pools()
            .values()
            .fold(0_usize, |total, pool| {
                total.saturating_add(pool.contract_count())
            });
        let wallet_action_entries = self.jobs.values().fold(0_usize, |total, job| {
            total.saturating_add(job.actions.len())
        });
        FinancingDomainMetrics {
            instrument_count: self.market.clock().lanes().markets().len(),
            account_count: self.snapshot.account_ids().len(),
            total_orders: orders.len(),
            active_orders,
            held_reservations,
            ledger_transactions,
            fills: self.snapshot.orders().fills().len(),
            long_lots,
            short_lots,
            margin_entries,
            held_margin_entries,
            active_borrow_reservations,
            borrow_contracts,
            liquidation_plans: self.snapshot.liquidation_plans().len(),
            dividend_jobs: self.jobs.len(),
            wallet_action_entries,
            encoded_state_bytes: self.encoded_state_len(),
        }
    }

    /// 重放一个分红任务并返回生产钱包 spine/oracle 的可观测结果。
    pub fn wallet_job_observation(
        &self,
        job_id: u64,
    ) -> Result<WalletEffectJobObservationV1, MachineError> {
        let job = self
            .jobs
            .get(&job_id)
            .ok_or_else(|| state_error(format!("dividend job {job_id} does not exist")))?;
        let sim = build_job_wallet_simulator(self.seed, job)?;
        let oracle = sim.oracle();
        Ok(WalletEffectJobObservationV1 {
            state: sim.state(),
            candidate_present: sim.spine().frozen_candidate().is_some(),
            capacity_commit_attempted: sim.spine().capacity_commit_attempted(),
            capacity_committed: sim.spine().capacity_committed(),
            compensation_requested: sim.spine().compensation_requested(),
            external_wallet_effect_count: oracle.external_wallet_effect_count(),
            external_compensation_count: oracle.external_compensation_count(),
            capacity_commit_attempt_count: oracle.capacity_commit_attempt_count(),
            capacity_commit_success_count: oracle.capacity_commit_success_count(),
            confirmed_callback_count: oracle.confirmed_callback_count(),
            failed_callback_count: oracle.failed_callback_count(),
            unknown_result_count: oracle.unknown_result_count(),
            compensated_callback_count: oracle.compensated_callback_count(),
            contradictory_callback_count: oracle.contradictory_callback_count(),
            recovery_entry_count: oracle.recovery_entry_count(),
            duplicate_callback_count: oracle.duplicate_callback_count(),
            duplicate_delivery_count: oracle.duplicate_delivery_count(),
            reordered_delivery_count: oracle.reordered_delivery_count(),
            crash: sim.crash_record(),
        })
    }

    fn refresh(&mut self) -> Result<(), MachineError> {
        let snapshot = prove_live_owners(&self.runtime, &self.market)?;
        let monthly_state_json = self.automatic_monthly_reports.encode().map_err(|error| {
            automatic_monthly_error("encode automatic monthly report owner", &error)
        })?;
        let aux = encode_aux(
            self.seed,
            self.next_job_id,
            &self.dividend_fault_template,
            &self.jobs,
            &monthly_state_json,
            self.wallet_short_trace.as_ref(),
        )?;
        let aux_hash = digest_parts(FINANCING_AUX_HASH_DOMAIN, &[&aux]);
        let snapshot_hash = snapshot.state_hash();
        let market_hash = self.market.state_hash();
        if !is_sha256_hex(snapshot_hash) || !is_sha256_hex(market_hash) {
            return Err(state_error(
                "live runtime or market state hash is not SHA-256",
            ));
        }
        let domain_hash = digest_parts(
            FINANCING_STATE_HASH_DOMAIN,
            &[
                snapshot_hash.as_bytes(),
                market_hash.as_bytes(),
                aux_hash.as_bytes(),
            ],
        );
        self.snapshot = snapshot;
        self.domain_hash = domain_hash;
        self.encoded_state = OnceLock::new();
        Ok(())
    }

    fn encode_state_bytes(&self) -> Result<Vec<u8>, MachineError> {
        let monthly_state_json = self.automatic_monthly_reports.encode().map_err(|error| {
            automatic_monthly_error("encode automatic monthly report owner", &error)
        })?;
        let aux = encode_aux(
            self.seed,
            self.next_job_id,
            &self.dividend_fault_template,
            &self.jobs,
            &monthly_state_json,
            self.wallet_short_trace.as_ref(),
        )?;
        let market_json = encode_live_market_state(&self.market)
            .map_err(|error| state_error(format!("encode live market state failed: {error}")))?;
        let runtime_json = encode_live_cash_stock_snapshot(&self.snapshot)
            .map_err(|error| live_error("encode live snapshot", error))?;
        encode_state_envelope(&market_json, &runtime_json, &aux, self.domain_hash)
    }

    fn apply_command(&mut self, command: &FinancingCommandV1) -> Result<(), MachineError> {
        match command {
            FinancingCommandV1::RefreshQuotes {
                sequence: _,
                clean_marks,
            } => {
                self.market = refresh_market_quotes(&self.market, *clean_marks)?;
            }
            FinancingCommandV1::AdvanceTick { sequence } => {
                let request_id = format!("fin-tick-{sequence}");
                apply_market_tick(&mut self.runtime, &mut self.market, request_id)?;
            }
            FinancingCommandV1::AdvanceDays { sequence, days } => {
                advance_runtime_days(&mut self.runtime, &mut self.market, *sequence, *days)?;
            }
            FinancingCommandV1::SubmitMarginLong {
                sequence,
                account_index,
                instrument_index,
                limit_price_raw,
                quantity_units,
                leverage_half_units,
            } => {
                let command = margin_long_command(
                    &self.runtime,
                    &self.market,
                    *sequence,
                    *account_index,
                    *instrument_index,
                    *limit_price_raw,
                    *quantity_units,
                    *leverage_half_units,
                )?;
                let _ = self
                    .runtime
                    .submit_margin_long(&command, self.market.view())
                    .map_err(|error| live_error("submit margin long", error))?;
            }
            FinancingCommandV1::SubmitOpenShort {
                sequence,
                account_index,
                instrument_index,
                limit_price_raw,
                quantity_units,
            } => {
                let command = short_order_command(
                    &self.runtime,
                    &self.market,
                    *sequence,
                    *account_index,
                    *instrument_index,
                    OrderSide::Sell,
                    *limit_price_raw,
                    *quantity_units,
                    "fin-short",
                )?;
                let _ = self
                    .runtime
                    .submit_open_short(&command, self.market.view())
                    .map_err(|error| live_error("submit open short", error))?;
            }
            FinancingCommandV1::SubmitCloseShort {
                sequence,
                account_index,
                instrument_index,
                limit_price_raw,
                quantity_units,
            } => {
                let command = short_order_command(
                    &self.runtime,
                    &self.market,
                    *sequence,
                    *account_index,
                    *instrument_index,
                    OrderSide::Buy,
                    *limit_price_raw,
                    *quantity_units,
                    "fin-cover",
                )?;
                let _ = self
                    .runtime
                    .submit_close_short(&command, self.market.view())
                    .map_err(|error| live_error("submit close short", error))?;
            }
            FinancingCommandV1::CancelOrder {
                sequence,
                account_index,
                order_number,
                expected_version,
            } => {
                let account_id = account_id(*account_index)?;
                let order_id = format!("ord-{account_id}-{order_number}");
                let command = OrderCancelCommandV1::new(
                    account_id.to_owned(),
                    order_id,
                    *expected_version,
                    OrderStatus::Cancelled,
                    sxb_orders::OrderReasonCode::UserCancelled,
                    self.market.ledger_tick(),
                    self.runtime.generation_id(),
                    format!("fin-cancel-{sequence}"),
                    0,
                )
                .map_err(|error| live_error_text("build cancel command", error))?;
                let _ = self
                    .runtime
                    .cancel(&command, self.market.view())
                    .map_err(|error| live_error("cancel order", error))?;
            }
            FinancingCommandV1::AccrueBorrowFee {
                sequence: _,
                account_index,
                instrument_index,
                borrow_ordinal,
            } => {
                let account_id = account_id(*account_index)?;
                let instrument_id = instrument_id(*instrument_index)?;
                let borrow_id =
                    resolve_borrow_id(&self.runtime, account_id, instrument_id, *borrow_ordinal)?;
                let _ = self
                    .runtime
                    .accrue_borrow_fee(
                        account_id,
                        &borrow_id,
                        self.market.clock().day_id(),
                        self.market.view(),
                    )
                    .map_err(|error| live_error("accrue borrow fee", error))?;
            }
            FinancingCommandV1::RecallBorrow {
                sequence: _,
                account_index,
                instrument_index,
                borrow_ordinal,
                buy_in_window_ticks,
            } => {
                if *buy_in_window_ticks <= 0 {
                    return Err(command_error("borrow recall window must be positive"));
                }
                let account_id = account_id(*account_index)?;
                let instrument_id = instrument_id(*instrument_index)?;
                let borrow_id =
                    resolve_borrow_id(&self.runtime, account_id, instrument_id, *borrow_ordinal)?;
                let recall_tick = i64::try_from(self.market.ledger_tick())
                    .map_err(|_| command_error("runtime tick exceeds i64"))?;
                let _ = self
                    .runtime
                    .recall_borrow(
                        account_id,
                        &borrow_id,
                        recall_tick,
                        *buy_in_window_ticks,
                        self.market.view(),
                    )
                    .map_err(|error| live_error("recall borrow", error))?;
            }
            FinancingCommandV1::ExecuteBuyIn {
                sequence: _,
                account_index,
                instrument_index,
                borrow_ordinal,
                evidence_hash,
            } => {
                if !is_sha256_hex(evidence_hash) {
                    return Err(command_error(
                        "buy-in evidence hash must be lower-case SHA-256",
                    ));
                }
                let account_id = account_id(*account_index)?;
                let instrument_id = instrument_id(*instrument_index)?;
                let borrow_id =
                    resolve_borrow_id(&self.runtime, account_id, instrument_id, *borrow_ordinal)?;
                let _ = self
                    .runtime
                    .execute_buy_in(
                        account_id,
                        &borrow_id,
                        evidence_hash.clone(),
                        self.market.ledger_tick(),
                        self.market.view(),
                    )
                    .map_err(|error| live_error("execute buy-in", error))?;
            }
            FinancingCommandV1::QueueDividends {
                sequence: _,
                account_index,
                period_index,
                attempt_number,
            } => {
                let account_id = account_id(*account_index)?;
                let reporting_day = period_index
                    .checked_add(1)
                    .and_then(|value| value.checked_mul(30))
                    .ok_or_else(|| command_error("monthly report boundary day overflow"))?;
                let plan = self.claim_automatic_monthly_report(
                    account_id,
                    reporting_day,
                    true,
                    *attempt_number,
                )?;
                self.enqueue_monthly_report_jobs(&plan, *attempt_number)?;
            }
            FinancingCommandV1::WalletRequestHostEffect {
                sequence: _,
                job_id,
            } => {
                self.apply_wallet_action(
                    *job_id,
                    WalletEffectSimulationCommandV1::RequestHostEffect,
                )?;
            }
            FinancingCommandV1::WalletDeliverCallbacks {
                sequence: _,
                job_id,
                outcomes,
            } => {
                if outcomes.is_empty() {
                    return Err(command_error("wallet callback batch must be nonempty"));
                }
                self.apply_wallet_action(
                    *job_id,
                    WalletEffectSimulationCommandV1::DeliverCallbacks {
                        outcomes: outcomes.clone(),
                    },
                )?;
            }
            FinancingCommandV1::WalletCommitCapacity {
                sequence: _,
                job_id,
                mode,
            } => {
                self.apply_wallet_action(
                    *job_id,
                    WalletEffectSimulationCommandV1::CommitCapacity(*mode),
                )?;
            }
            FinancingCommandV1::WalletRequestCompensation {
                sequence: _,
                job_id,
            } => {
                self.apply_wallet_action(
                    *job_id,
                    WalletEffectSimulationCommandV1::RequestCompensation,
                )?;
            }
            FinancingCommandV1::WalletMarkResultUnknown {
                sequence: _,
                job_id,
            } => {
                self.apply_wallet_action(
                    *job_id,
                    WalletEffectSimulationCommandV1::MarkResultUnknown,
                )?;
            }
            FinancingCommandV1::WalletRecoverCrash {
                sequence: _,
                job_id,
            } => {
                let action = WalletEffectSimulationCommandV1::RecoverFromCrash;
                self.apply_wallet_action(*job_id, action)?;
            }
            FinancingCommandV1::QueueMonthlyReport {
                sequence: _,
                account_index,
                reporting_day,
                month_boundary_observed,
                attempt_number,
            } => {
                let account_id = account_id(*account_index)?;
                let plan = self.claim_automatic_monthly_report(
                    account_id,
                    *reporting_day,
                    *month_boundary_observed,
                    *attempt_number,
                )?;
                self.enqueue_monthly_report_jobs(&plan, *attempt_number)?;
            }
            FinancingCommandV1::WalletShortPrepare {
                sequence,
                request_id,
                account_index,
                mode,
                requested_minor_units,
                observed_wallet_balance_minor_units,
            } => {
                let account_id = account_id(*account_index)?;
                self.prepare_wallet_short_transaction(
                    *sequence,
                    request_id,
                    account_id,
                    *mode,
                    *requested_minor_units,
                    *observed_wallet_balance_minor_units,
                )?;
            }
            FinancingCommandV1::WalletShortCompleteEffect {
                sequence: _,
                callback,
                host_diagnostic_code,
                commit_mode,
            } => {
                self.complete_wallet_short_effect(
                    callback,
                    host_diagnostic_code.as_deref(),
                    *commit_mode,
                )?;
            }
            FinancingCommandV1::WalletShortRequestCompensation { sequence: _ } => {
                self.request_wallet_short_compensation()?;
            }
            FinancingCommandV1::WalletShortCompleteCompensation {
                sequence: _,
                compensation_id,
                compensation_token,
                callback,
                host_diagnostic_code,
            } => {
                self.complete_wallet_short_compensation(
                    compensation_id,
                    compensation_token,
                    callback,
                    host_diagnostic_code.as_deref(),
                )?;
            }
        }
        Ok(())
    }

    fn apply_wallet_action(
        &mut self,
        job_id: u64,
        action: WalletEffectSimulationCommandV1,
    ) -> Result<(), MachineError> {
        let job = self
            .jobs
            .get_mut(&job_id)
            .ok_or_else(|| state_error(format!("dividend job {job_id} does not exist")))?;
        let mut simulator = build_job_wallet_simulator(self.seed, job)?;
        simulator
            .execute(action.clone())
            .map_err(|error| wallet_sim_error("execute dividend wallet action", error))?;
        job.actions.push(action);
        Ok(())
    }

    fn claim_automatic_monthly_report(
        &mut self,
        account_id: &str,
        reporting_day: u64,
        month_boundary_observed: bool,
        attempt_number: u32,
    ) -> Result<AutomaticMonthlyReportHostPlanV1, MachineError> {
        if attempt_number == 0 {
            return Err(command_error(
                "dividend wallet attempt number must be positive",
            ));
        }
        let (positions, marks) =
            monthly_projection_inputs(&self.snapshot, &self.market, account_id)?;
        self.automatic_monthly_reports
            .claim_and_freeze(
                account_id,
                reporting_day,
                month_boundary_observed,
                &positions,
                &marks,
                attempt_number,
            )
            .map_err(|error| automatic_monthly_error("claim automatic monthly report", &error))
    }

    fn enqueue_monthly_report_jobs(
        &mut self,
        plan: &AutomaticMonthlyReportHostPlanV1,
        attempt_number: u32,
    ) -> Result<(), MachineError> {
        if !plan.host_write_required() {
            return Ok(());
        }
        let jobs = dividend_jobs_from_plan(plan, attempt_number)?;
        for (spec, candidate) in jobs {
            let existing = self.jobs.values().find(|job| {
                job.candidate.operation_id() == candidate.operation_id()
                    || job.candidate.business_key() == candidate.business_key()
            });
            if let Some(existing) = existing {
                if existing.spec == spec && existing.candidate == candidate {
                    continue;
                }
                return Err(state_error(format!(
                    "dividend identity {} conflicts with an existing job",
                    candidate.business_key()
                )));
            }
            let job_id = self.next_job_id;
            self.next_job_id = self
                .next_job_id
                .checked_add(1)
                .ok_or_else(|| state_error("dividend job identity overflow"))?;
            self.jobs.insert(
                job_id,
                DividendJobRecordV1 {
                    spec,
                    candidate,
                    faults: self.dividend_fault_template.clone(),
                    actions: Vec::new(),
                },
            );
        }
        Ok(())
    }

    fn prepare_wallet_short_transaction(
        &mut self,
        sequence: u64,
        request_id: &str,
        account_id: &str,
        mode: WalletShortTransactionModeV1,
        requested_minor_units: i64,
        observed_wallet_balance_minor_units: i64,
    ) -> Result<(), MachineError> {
        let request = WalletShortTransactionRequestV1::new(
            request_id.to_owned(),
            account_id.to_owned(),
            mode,
            Money::from_minor_units(requested_minor_units),
            Money::from_minor_units(observed_wallet_balance_minor_units),
        )
        .map_err(|error| wallet_short_error("create wallet short transaction request", &error))?;
        let runtime_snapshot = self.runtime.capture_snapshot().map_err(|error| {
            live_error_text("capture runtime snapshot for wallet short fence", error)
        })?;
        let fence_state_hash = digest_parts(
            WALLET_SHORT_FENCE_HASH_DOMAIN,
            &[
                runtime_snapshot.state_hash().as_bytes(),
                self.market.state_hash().as_bytes(),
            ],
        )
        .to_hex();
        let fence = WalletShortTransactionFenceV1::new(
            self.runtime.generation_id().to_string(),
            sequence,
            self.market.clock().day_id(),
            self.market.view().local_tick(),
            self.market.ledger_tick(),
            fence_state_hash,
        )
        .map_err(|error| wallet_short_error("create wallet short transaction fence", &error))?;
        let outcome = self
            .wallet_short_transactions
            .prepare(
                &self.runtime,
                self.market.view(),
                request.clone(),
                fence.clone(),
            )
            .map_err(|error| wallet_short_error("prepare wallet short transaction", &error))?;
        if matches!(outcome, WalletShortTransactionPreparationV1::Plan(_)) {
            if self.wallet_short_trace.is_some() {
                return Err(state_error(
                    "wallet short transaction planned while an older recovery trace exists",
                ));
            }
            self.wallet_short_trace = Some(WalletShortTraceV1 {
                actions: vec![WalletShortTraceActionV1::Prepare {
                    sequence,
                    request,
                    base_fence: fence,
                }],
                last_compensation: None,
            });
        }
        Ok(())
    }

    fn complete_wallet_short_effect(
        &mut self,
        callback: &WalletEffectCallbackV1,
        host_diagnostic_code: Option<&str>,
        commit_mode: WalletShortCommitModeV1,
    ) -> Result<(), MachineError> {
        let trace = self.wallet_short_trace.as_ref().ok_or_else(|| {
            state_error("wallet short transaction completion requires an active trace")
        })?;
        let (request, base_fence) = wallet_short_trace_request(trace)?;
        let current_fence = current_wallet_short_fence(&base_fence, &self.runtime, &self.market)?;
        let before_status = self.wallet_short_transactions.status();
        let runtime_before = self.runtime.clone();
        let market_before = self.market.clone();
        let outcome = self
            .wallet_short_transactions
            .complete_effect(
                &self.runtime,
                &request,
                &current_fence,
                callback,
                host_diagnostic_code,
                |effect, candidate| match commit_mode {
                    WalletShortCommitModeV1::RuntimeCommit => {
                        if candidate.base_fence() != &current_fence {
                            return Err(WalletShortTransactionCommitErrorV1::new(
                                "SXB-WALLET-STALE-PLAN",
                                "wallet plan fence differs from the current committed observation",
                            ));
                        }
                        if candidate.request() != &request {
                            return Err(WalletShortTransactionCommitErrorV1::new(
                                "SXB-WALLET-REQUEST-MISMATCH",
                                "wallet candidate request changed before completion",
                            ));
                        }
                        let mut candidate_runtime = runtime_before.clone();
                        let ledger_result = candidate_runtime
                            .commit_wallet_short_transactions(
                                candidate.transactions(),
                                market_before.view(),
                            )
                            .map_err(|error| {
                                WalletShortTransactionCommitErrorV1::new(
                                    "SXB-WALLET-LEDGER-COMMIT",
                                    error
                                        .diagnostic()
                                        .unwrap_or("wallet short transaction commit failed"),
                                )
                            })?;
                        if ledger_result != CommitResult::Committed {
                            return Err(WalletShortTransactionCommitErrorV1::new(
                                "SXB-WALLET-COMMIT-REPLAY",
                                "fresh wallet candidate was already committed",
                            ));
                        }
                        let _ = candidate
                            .applied_result(effect, &candidate_runtime)
                            .map_err(|error| {
                                WalletShortTransactionCommitErrorV1::new(
                                    error.code(),
                                    error.diagnostic(),
                                )
                            })?;
                        Ok(candidate_runtime)
                    }
                    WalletShortCommitModeV1::RejectAfterConfirmation => {
                        Err(WalletShortTransactionCommitErrorV1::new(
                            "SXB-WALLET-SIMULATED-REJECT",
                            "simulated post-confirmation wallet ledger rejection",
                        ))
                    }
                    WalletShortCommitModeV1::PanicAfterConfirmation => {
                        simulate_wallet_short_commit_panic()
                    }
                },
            )
            .map_err(|error| {
                wallet_short_error("complete wallet short transaction effect", &error)
            })?;
        match outcome {
            WalletShortTransactionCompleteOutcomeV1::Applied(runtime) => {
                self.runtime = runtime;
                self.wallet_short_trace = None;
            }
            WalletShortTransactionCompleteOutcomeV1::Replayed(_) => {
                self.wallet_short_trace = None;
            }
            WalletShortTransactionCompleteOutcomeV1::FailedNoSideEffect(_) => {
                self.wallet_short_trace = None;
            }
            WalletShortTransactionCompleteOutcomeV1::RecoveryRequired(_) => {
                let after_status = self.wallet_short_transactions.status();
                let should_record = wallet_short_effect_action_changed(
                    before_status.as_ref(),
                    after_status.as_ref(),
                );
                if should_record {
                    let trace = self
                        .wallet_short_trace
                        .as_mut()
                        .ok_or_else(|| state_error("wallet short recovery trace disappeared"))?;
                    trace
                        .actions
                        .push(WalletShortTraceActionV1::CompleteEffect {
                            current_fence,
                            callback: callback.clone(),
                            host_diagnostic_code: host_diagnostic_code.map(str::to_owned),
                            commit_mode,
                        });
                }
            }
        }
        Ok(())
    }

    fn request_wallet_short_compensation(&mut self) -> Result<(), MachineError> {
        let status = self.wallet_short_transactions.status().ok_or_else(|| {
            state_error("wallet short compensation requires an active recovery record")
        })?;
        let outcome = self
            .wallet_short_transactions
            .request_compensation(
                &self.runtime,
                status.operation_id(),
                status.attempt_id(),
                status.idempotency_token(),
                status.request_fingerprint(),
            )
            .map_err(|error| {
                wallet_short_error("request wallet short transaction compensation", &error)
            })?;
        if let WalletShortTransactionCompensationOutcomeV1::Dispatch(dispatch) = outcome {
            let trace = self.wallet_short_trace.as_mut().ok_or_else(|| {
                state_error("wallet short compensation dispatch lacks a recovery trace")
            })?;
            trace.last_compensation = Some(WalletShortCompensationIdentityV1 {
                compensation_id: dispatch.compensation_id().to_owned(),
                compensation_token: dispatch.compensation_token().to_owned(),
            });
            trace
                .actions
                .push(WalletShortTraceActionV1::RequestCompensation);
        }
        Ok(())
    }

    fn complete_wallet_short_compensation(
        &mut self,
        compensation_id: &str,
        compensation_token: &str,
        callback: &WalletEffectCallbackV1,
        host_diagnostic_code: Option<&str>,
    ) -> Result<(), MachineError> {
        let status = self.wallet_short_transactions.status().ok_or_else(|| {
            state_error("wallet short compensation completion requires recovery state")
        })?;
        let before_status = status.clone();
        let result = self
            .wallet_short_transactions
            .complete_compensation(
                &self.runtime,
                status.operation_id(),
                status.attempt_id(),
                status.idempotency_token(),
                status.request_fingerprint(),
                compensation_id,
                compensation_token,
                callback,
                host_diagnostic_code,
            )
            .map_err(|error| {
                wallet_short_error("complete wallet short transaction compensation", &error)
            })?;
        let trace = self.wallet_short_trace.as_mut().ok_or_else(|| {
            state_error("wallet short compensation completion lacks recovery trace")
        })?;
        let already_recorded = trace.actions.iter().any(|action| {
            matches!(
                action,
                WalletShortTraceActionV1::CompleteCompensation { .. }
            )
        });
        if !already_recorded
            || before_status.compensation_applied() != result.compensation_applied()
        {
            trace
                .actions
                .push(WalletShortTraceActionV1::CompleteCompensation {
                    compensation_id: compensation_id.to_owned(),
                    compensation_token: compensation_token.to_owned(),
                    callback: callback.clone(),
                    host_diagnostic_code: host_diagnostic_code.map(str::to_owned),
                });
        }
        Ok(())
    }

    fn restore_wallet_short_owner_from_trace(
        &mut self,
        trace: &WalletShortTraceV1,
    ) -> Result<(), MachineError> {
        let mut owner = WalletShortTransactionOwnerV1::default();
        let mut request_and_fence = None;
        let mut rebuilt_compensation = None;
        for (index, action) in trace.actions.iter().enumerate() {
            match action {
                WalletShortTraceActionV1::Prepare {
                    sequence: _,
                    request,
                    base_fence,
                } => {
                    if index != 0 || request_and_fence.is_some() {
                        return Err(state_error(
                            "wallet short trace prepare action is not the unique first action",
                        ));
                    }
                    let outcome = owner
                        .prepare(
                            &self.runtime,
                            self.market.view(),
                            request.clone(),
                            base_fence.clone(),
                        )
                        .map_err(|error| {
                            wallet_short_error("replay wallet short prepare", &error)
                        })?;
                    if !matches!(outcome, WalletShortTransactionPreparationV1::Plan(_)) {
                        return Err(state_error(
                            "stored wallet short prepare trace did not reproduce a plan",
                        ));
                    }
                    request_and_fence = Some((request.clone(), base_fence.clone()));
                }
                WalletShortTraceActionV1::CompleteEffect {
                    current_fence,
                    callback,
                    host_diagnostic_code,
                    commit_mode: _,
                } => {
                    let (request, _) = request_and_fence.as_ref().ok_or_else(|| {
                        state_error("wallet short completion trace lacks prepared request")
                    })?;
                    let outcome = owner
                        .complete_effect::<LiveCashStockRuntimeV1>(
                            &self.runtime,
                            request,
                            current_fence,
                            callback,
                            host_diagnostic_code.as_deref(),
                            |_, _| {
                                Err(WalletShortTransactionCommitErrorV1::new(
                                    "SXB-WALLET-RECOVERY-REPLAY",
                                    "replayed recovery completion remains fail closed",
                                ))
                            },
                        )
                        .map_err(|error| {
                            wallet_short_error("replay wallet short completion", &error)
                        })?;
                    if !matches!(
                        outcome,
                        WalletShortTransactionCompleteOutcomeV1::RecoveryRequired(_)
                    ) {
                        return Err(state_error(
                            "stored wallet short completion trace did not reproduce recovery lock",
                        ));
                    }
                }
                WalletShortTraceActionV1::RequestCompensation => {
                    let status = owner.status().ok_or_else(|| {
                        state_error("wallet short compensation trace lacks recovery status")
                    })?;
                    let outcome = owner
                        .request_compensation(
                            &self.runtime,
                            status.operation_id(),
                            status.attempt_id(),
                            status.idempotency_token(),
                            status.request_fingerprint(),
                        )
                        .map_err(|error| {
                            wallet_short_error("replay wallet short compensation request", &error)
                        })?;
                    match outcome {
                        WalletShortTransactionCompensationOutcomeV1::Dispatch(dispatch) => {
                            rebuilt_compensation = Some(WalletShortCompensationIdentityV1 {
                                compensation_id: dispatch.compensation_id().to_owned(),
                                compensation_token: dispatch.compensation_token().to_owned(),
                            });
                        }
                        WalletShortTransactionCompensationOutcomeV1::RecoveryRequired(_) => {
                            return Err(state_error(
                                "stored wallet compensation request did not dispatch once",
                            ));
                        }
                    }
                }
                WalletShortTraceActionV1::CompleteCompensation {
                    compensation_id,
                    compensation_token,
                    callback,
                    host_diagnostic_code,
                } => {
                    let status = owner.status().ok_or_else(|| {
                        state_error("wallet short compensation completion lacks recovery status")
                    })?;
                    let _ = owner
                        .complete_compensation(
                            &self.runtime,
                            status.operation_id(),
                            status.attempt_id(),
                            status.idempotency_token(),
                            status.request_fingerprint(),
                            compensation_id,
                            compensation_token,
                            callback,
                            host_diagnostic_code.as_deref(),
                        )
                        .map_err(|error| {
                            wallet_short_error(
                                "replay wallet short compensation completion",
                                &error,
                            )
                        })?;
                }
            }
        }
        let has_compensation_request = trace
            .actions
            .iter()
            .any(|action| matches!(action, WalletShortTraceActionV1::RequestCompensation));
        if has_compensation_request != trace.last_compensation.is_some()
            || rebuilt_compensation != trace.last_compensation
        {
            return Err(state_error(
                "wallet short trace compensation identity does not replay",
            ));
        }
        if owner.status().is_none() {
            return Err(state_error(
                "stored nonempty wallet short trace did not reproduce pending or recovery state",
            ));
        }
        self.wallet_short_transactions = owner;
        Ok(())
    }
}

impl DeterministicMachine for FinancingDomainState {
    type Command = FinancingCommandV1;

    fn transition(&self, command: &Self::Command) -> Result<Self, MachineError> {
        let mut candidate = self.clone();
        candidate.apply_command(command)?;
        candidate.refresh()?;
        Ok(candidate)
    }

    fn encode_state(&self, output: &mut Vec<u8>) {
        let encoded = self.encoded_state.get_or_init(|| {
            self.encode_state_bytes().unwrap_or_else(|error| {
                format!(
                    "SXB_SIM_FINANCING_ENCODE_ERROR:{}:{}",
                    error.code(),
                    error.detail()
                )
                .into_bytes()
            })
        });
        output.extend_from_slice(encoded);
    }

    fn decode_state(bytes: &[u8]) -> Result<Self, MachineError> {
        decode_financing_state(bytes)
    }

    fn canonical_state_hash(&self) -> Result<Option<HashDigest>, MachineError> {
        Ok(Some(self.domain_hash))
    }
}

fn initialize_runtime(
    config: &FinancingSimulationConfigV1,
) -> Result<(LiveCashStockRuntimeV1, LiveMarketStateV1), MachineError> {
    let mut accounts = Vec::with_capacity(ACCOUNT_COUNT);
    for (account_index, account_id) in crate::domain::DOMAIN_ACCOUNT_IDS
        .iter()
        .copied()
        .enumerate()
    {
        let mut lots = Vec::new();
        if config.initial_lot_units > 0 {
            for (instrument_index, instrument_id) in crate::domain::DOMAIN_INSTRUMENT_IDS
                .iter()
                .copied()
                .enumerate()
            {
                let mark = config
                    .base_clean_marks
                    .get(instrument_index)
                    .copied()
                    .ok_or_else(|| config_error("base clean mark slot is missing"))?;
                lots.push(
                    PositionLotV1::new(
                        format!("fin-seed-lot-{account_index}-{instrument_index}"),
                        instrument_id.to_owned(),
                        config.initial_lot_units,
                        0,
                        Money::from_minor_units(mark),
                        format!("fin-seed-fill-{account_index}-{instrument_index}"),
                    )
                    .map_err(|error| config_error(error.to_string()))?,
                );
            }
        }
        accounts.push(
            LiveAccountBootstrapV1::new(account_id.to_owned(), config.initial_cash, lots)
                .map_err(|error| config_error(error.to_string()))?,
        );
    }
    let market = initialize_market(
        config.generation_id,
        config.initial_day,
        config.ticks_per_day,
        config.tick,
        config.base_clean_marks,
    )?;
    let live_config = LiveCashStockConfigV1::new(
        config.generation_id,
        config.max_active_orders,
        config.reservation_policy.clone(),
        accounts,
    )
    .map_err(|error| config_error(error.to_string()))?;
    let runtime = LiveCashStockRuntimeV1::initialize(live_config, market.view())
        .map_err(|error| config_error(error.to_string()))?;
    Ok((runtime, market))
}

fn set_generated_quotes(
    market: &LiveMarketStateV1,
    sequence: u64,
    offset: u64,
) -> Result<LiveMarketStateV1, MachineError> {
    let mut clean_marks = [0_i64; INSTRUMENT_COUNT];
    for (index, instrument_id) in crate::domain::DOMAIN_INSTRUMENT_IDS
        .iter()
        .copied()
        .enumerate()
    {
        let current = market
            .view()
            .quote(instrument_id)
            .map(|quote| quote.clean_mark().raw())
            .ok_or_else(|| state_error("simulated quote is missing"))?;
        let mark = batch_clean_mark(current, sequence, offset, index)?;
        if let Some(slot) = clean_marks.get_mut(index) {
            *slot = mark;
        }
    }
    refresh_market_quotes(market, clean_marks)
}

fn batch_clean_mark(
    current: i64,
    sequence: u64,
    offset: u64,
    instrument_index: usize,
) -> Result<i64, MachineError> {
    let label = format!("{sequence}:{offset}:{instrument_index}");
    let digest = digest_parts(b"SXB_SIM_FINANCING_BATCH_PRICE_V1", &[label.as_bytes()]);
    let raw = digest
        .as_bytes()
        .get(..8)
        .ok_or_else(|| state_error("batch price digest is short"))?;
    let mut bytes = [0_u8; 8];
    bytes.copy_from_slice(raw);
    let variation = i64::try_from(u64::from_be_bytes(bytes).checked_rem(1_001).unwrap_or(0))
        .map_err(|_| state_error("batch price variation exceeds i64"))?
        .checked_sub(500)
        .ok_or_else(|| state_error("batch price variation underflow"))?;
    let candidate = current
        .checked_add(variation)
        .ok_or_else(|| state_error("batch price overflow"))?;
    Ok(candidate.clamp(MIN_SIM_PRICE_RAW, MAX_SIM_PRICE_RAW))
}

fn apply_market_tick(
    runtime: &mut LiveCashStockRuntimeV1,
    market: &mut LiveMarketStateV1,
    request_id: String,
) -> Result<(), MachineError> {
    let outcome = advance_one_market_tick(runtime.clone(), market.clone(), request_id)?;
    *runtime = outcome.runtime;
    *market = outcome.market;
    Ok(())
}

fn advance_runtime_days(
    runtime: &mut LiveCashStockRuntimeV1,
    market: &mut LiveMarketStateV1,
    sequence: u64,
    days: u16,
) -> Result<(), MachineError> {
    if days == 0 || days > MAX_BATCH_DAYS {
        return Err(command_error(
            "advance-days batch must be between one and 64 days",
        ));
    }
    let starting_tick = market.ledger_tick();
    let first_key = advance_request_id(sequence, days, starting_tick);
    if market.receipt(&first_key).is_some() {
        return Ok(());
    }
    let ticks_per_day = u64::from(market.view().ticks_per_day());
    let mut tick_step = 0_u64;
    for _day in 0..days {
        for _tick in 0..ticks_per_day {
            *market = set_generated_quotes(market, sequence, tick_step)?;
            let from_tick = market.ledger_tick();
            let request_id = format!("fin-batch-{sequence}-{days}-{from_tick}");
            apply_market_tick(runtime, market, request_id)?;
            tick_step = tick_step
                .checked_add(1)
                .ok_or_else(|| state_error("advance tick step overflow"))?;
        }
    }
    *market = set_generated_quotes(market, sequence, tick_step)?;
    Ok(())
}

fn advance_request_id(sequence: u64, days: u16, starting_tick: u64) -> String {
    format!("fin-batch-{sequence}-{days}-{starting_tick}")
}

#[allow(clippy::too_many_arguments)]
fn margin_long_command(
    runtime: &LiveCashStockRuntimeV1,
    market: &LiveMarketStateV1,
    sequence: u64,
    account_index: u8,
    instrument_index: u8,
    limit_price_raw: i64,
    quantity_units: i64,
    leverage_half_units: u8,
) -> Result<OrderSubmissionCommandV1, MachineError> {
    validate_positive_order(limit_price_raw, quantity_units)?;
    let account_id = account_id(account_index)?;
    let instrument_id = instrument_id(instrument_index)?;
    let leverage = MarginLeverageV1::from_half_units(i64::from(leverage_half_units))
        .map_err(|error| command_error(error.to_string()))?;
    OrderSubmissionCommandV1::new_with_advanced_spec_and_leverage(
        account_id.to_owned(),
        instrument_id.to_owned(),
        OrderType::Limit,
        OrderSide::Buy,
        Quantity::from_units(quantity_units).map_err(|error| command_error(error.to_string()))?,
        Some(Price::from_raw(limit_price_raw).map_err(|error| command_error(error.to_string()))?),
        None,
        None,
        TimeInForce::Day,
        runtime.generation_id(),
        format!("fin-margin-{sequence}"),
        market.ledger_tick(),
        0,
        None,
        leverage,
    )
    .map_err(|error| command_error(error.to_string()))
}

#[allow(clippy::too_many_arguments)]
fn short_order_command(
    runtime: &LiveCashStockRuntimeV1,
    market: &LiveMarketStateV1,
    sequence: u64,
    account_index: u8,
    instrument_index: u8,
    side: OrderSide,
    limit_price_raw: i64,
    quantity_units: i64,
    prefix: &str,
) -> Result<OrderSubmissionCommandV1, MachineError> {
    validate_positive_order(limit_price_raw, quantity_units)?;
    let account_id = account_id(account_index)?;
    let instrument_id = instrument_id(instrument_index)?;
    OrderSubmissionCommandV1::new(
        account_id.to_owned(),
        instrument_id.to_owned(),
        OrderType::Limit,
        side,
        Quantity::from_units(quantity_units).map_err(|error| command_error(error.to_string()))?,
        Some(Price::from_raw(limit_price_raw).map_err(|error| command_error(error.to_string()))?),
        None,
        None,
        TimeInForce::Day,
        runtime.generation_id(),
        format!("{prefix}-{sequence}"),
        market.ledger_tick(),
        0,
    )
    .map_err(|error| command_error(error.to_string()))
}

fn resolve_borrow_id(
    runtime: &LiveCashStockRuntimeV1,
    account: &str,
    instrument: &str,
    ordinal: u32,
) -> Result<String, MachineError> {
    let mut ids = BTreeSet::new();
    for pool in runtime.stock_borrow_pools().values() {
        for contract in pool.contracts() {
            if contract.account_id() == account && contract.instrument_id() == instrument {
                ids.insert(contract.borrow_id().to_owned());
            }
        }
    }
    let index =
        usize::try_from(ordinal).map_err(|_| command_error("borrow ordinal exceeds usize"))?;
    ids.into_iter()
        .nth(index)
        .ok_or_else(|| command_error("borrow ordinal is outside active short contracts"))
}

fn monthly_projection_inputs(
    snapshot: &LiveCashStockSnapshotV1,
    market: &LiveMarketStateV1,
    account_id: &str,
) -> Result<
    (
        Vec<MonthlyDividendPositionInputV1>,
        Vec<MonthlyDividendMarkInputV1>,
    ),
    MachineError,
> {
    let mut signed_positions = BTreeMap::<String, i64>::new();
    if let Some(account) = snapshot.positions().accounts().get(account_id) {
        for lot in account.lots() {
            let signed = i64::try_from(lot.signed_quantity())
                .map_err(|_| state_error("long dividend quantity exceeds i64"))?;
            let entry = signed_positions
                .entry(lot.instrument_id().to_owned())
                .or_insert(0);
            *entry = entry
                .checked_add(signed)
                .ok_or_else(|| state_error("long dividend position quantity overflow"))?;
        }
    }
    if let Some(book) = snapshot.short_position_books().get(account_id) {
        for lot in book.lots().values() {
            let units = lot.quantity().units();
            let signed = units
                .checked_neg()
                .ok_or_else(|| state_error("short dividend quantity negation overflow"))?;
            let entry = signed_positions
                .entry(lot.instrument_id().to_owned())
                .or_insert(0);
            *entry = entry
                .checked_add(signed)
                .ok_or_else(|| state_error("net dividend position quantity overflow"))?;
        }
    }
    signed_positions.retain(|_, units| *units != 0);
    if signed_positions.is_empty() {
        return Ok((Vec::new(), Vec::new()));
    }
    let mut positions = Vec::with_capacity(signed_positions.len());
    let mut marks = Vec::with_capacity(signed_positions.len());
    for (instrument_id, signed_units) in &signed_positions {
        let quote = market
            .view()
            .quote(instrument_id)
            .ok_or_else(|| state_error(format!("dividend mark for {instrument_id} is missing")))?;
        positions.push(MonthlyDividendPositionInputV1 {
            instrument_id: instrument_id.clone(),
            signed_units: *signed_units,
        });
        marks.push(MonthlyDividendMarkInputV1 {
            instrument_id: instrument_id.clone(),
            price_raw: quote.clean_mark().raw(),
        });
    }
    Ok((positions, marks))
}

fn dividend_jobs_from_plan(
    plan: &AutomaticMonthlyReportHostPlanV1,
    attempt_number: u32,
) -> Result<Vec<(DividendJobSpecV1, WalletEffectCandidateV1)>, MachineError> {
    if plan.outcome() != AutomaticMonthlyReportOutcomeV1::Applied || !plan.host_write_required() {
        return Err(state_error(
            "monthly report host write plan is not a fresh applied effect",
        ));
    }
    let period_key = format!("dividend-period-{:016x}", plan.period());
    let projection = plan.projection();
    let frozen = plan.candidates();
    let mut mapped = Vec::with_capacity(frozen.len());
    for line in &projection.lines {
        let direction = if line.payable {
            WalletEffectDirectionV1::DebitWallet
        } else {
            WalletEffectDirectionV1::CreditWallet
        };
        let source = WalletEffectCandidateSourceV1::MonthlyReportDividend {
            period_key: period_key.clone(),
            instrument_id: line.instrument_id.clone(),
            account_id: plan.account_id().to_owned(),
            direction,
            amount: Money::from_minor_units(line.amount_minor_units),
            attempt_number,
        };
        let candidate = source
            .into_request()
            .map_err(|error| wallet_error("map monthly dividend source", error))?
            .freeze()
            .map_err(|error| wallet_error("map monthly dividend candidate", error))?;
        if !frozen.contains(&candidate) {
            return Err(state_error(
                "frozen monthly dividend batch omitted a projected line",
            ));
        }
        let spec = DividendJobSpecV1 {
            period_key: period_key.clone(),
            reporting_day: plan.reporting_day(),
            account_id: candidate.account_id().to_owned(),
            instrument_id: line.instrument_id.clone(),
            signed_units: line.signed_units,
            clean_mark_raw: line.clean_mark_raw,
            direction,
            amount: Money::from_minor_units(line.amount_minor_units),
            attempt_number,
            policy_version: projection.policy_version.clone(),
            yield_ppm: projection.monthly_yield_ppm,
        };
        mapped.push((spec, candidate));
    }
    if mapped.len() != frozen.len() {
        return Err(state_error(
            "frozen monthly dividend batch contains an unmapped candidate",
        ));
    }
    mapped.sort_by(|left, right| left.1.business_key().cmp(right.1.business_key()));
    Ok(mapped)
}

fn wallet_short_trace_request(
    trace: &WalletShortTraceV1,
) -> Result<
    (
        WalletShortTransactionRequestV1,
        WalletShortTransactionFenceV1,
    ),
    MachineError,
> {
    match trace.actions.first() {
        Some(WalletShortTraceActionV1::Prepare {
            request,
            base_fence,
            ..
        }) => Ok((request.clone(), base_fence.clone())),
        _ => Err(state_error(
            "wallet short trace does not start with a frozen prepare action",
        )),
    }
}

fn current_wallet_short_fence(
    base_fence: &WalletShortTransactionFenceV1,
    runtime: &LiveCashStockRuntimeV1,
    market: &LiveMarketStateV1,
) -> Result<WalletShortTransactionFenceV1, MachineError> {
    let snapshot = runtime
        .capture_snapshot()
        .map_err(|error| live_error_text("capture wallet short current runtime snapshot", error))?;
    let fence_state_hash = digest_parts(
        WALLET_SHORT_FENCE_HASH_DOMAIN,
        &[
            snapshot.state_hash().as_bytes(),
            market.state_hash().as_bytes(),
        ],
    )
    .to_hex();
    WalletShortTransactionFenceV1::new(
        runtime.generation_id().to_string(),
        base_fence.sequence(),
        market.clock().day_id(),
        market.view().local_tick(),
        market.ledger_tick(),
        fence_state_hash,
    )
    .map_err(|error| wallet_short_error("create current wallet short fence", &error))
}

fn wallet_short_effect_action_changed(
    before: Option<&WalletShortTransactionStatusV1>,
    after: Option<&WalletShortTransactionStatusV1>,
) -> bool {
    match (before, after) {
        (Some(before), Some(after))
            if before.kind() == WalletShortTransactionStatusKindV1::HostEffectPending
                && after.kind() == WalletShortTransactionStatusKindV1::RecoveryRequired =>
        {
            true
        }
        (Some(before), Some(after))
            if before.kind() == WalletShortTransactionStatusKindV1::RecoveryRequired
                && after.kind() == WalletShortTransactionStatusKindV1::RecoveryRequired =>
        {
            before.compensation_allowed() != after.compensation_allowed()
        }
        _ => false,
    }
}

#[allow(clippy::panic)]
fn simulate_wallet_short_commit_panic<T>() -> Result<T, WalletShortTransactionCommitErrorV1> {
    panic!("simulated post-confirmation wallet short transaction panic")
}

fn build_job_wallet_simulator(
    seed: Seed,
    job: &DividendJobRecordV1,
) -> Result<WalletEffectSimulatorV1<DividendCapacityV1>, MachineError> {
    let expected = job.spec.candidate()?;
    if expected != job.candidate {
        return Err(state_error(format!(
            "dividend job candidate {} differs from its frozen spec",
            job.candidate.business_key()
        )));
    }
    if job.candidate.posting_domain() != sxb_application::WALLET_EFFECT_POSTING_DOMAIN_V1
        || job.candidate.kind() != WalletEffectKindV1::MonthlyReportDividend
    {
        return Err(state_error(
            "dividend job candidate is outside the unique monthly dividend posting domain",
        ));
    }
    let request = job.spec.request()?;
    let capacity = DividendCapacityV1 {
        amount_minor_units: job.spec.amount.minor_units(),
        direction: job.spec.direction,
    };
    let mut fault_plan = WalletEffectFaultPlanV1::new();
    for directive in &job.faults {
        fault_plan
            .schedule(directive.step, directive.point)
            .map_err(|error| state_error(format!("dividend fault schedule failed: {error}")))?;
    }
    let spine = WalletEffectSpineV1::prepare(request, capacity)
        .map_err(|error| wallet_error("prepare dividend wallet spine", error))?;
    if spine.effect() != &job.candidate {
        return Err(state_error(
            "prepared dividend wallet identity differs from stored candidate",
        ));
    }
    let mut simulator =
        WalletEffectSimulatorV1::new(spine, seed, ControlledClock::new(0), fault_plan).map_err(
            |error| state_error(format!("create dividend wallet simulator failed: {error}")),
        )?;
    for action in &job.actions {
        simulator.execute(action.clone()).map_err(|error| {
            state_error(format!("replay dividend wallet action failed: {error}"))
        })?;
    }
    Ok(simulator)
}

#[derive(Clone, Debug, Eq, PartialEq)]
struct DividendCapacityV1 {
    amount_minor_units: i64,
    direction: WalletEffectDirectionV1,
}

fn normalize_fault_directives(
    mut directives: Vec<DividendWalletFaultDirectiveV1>,
) -> Result<Vec<DividendWalletFaultDirectiveV1>, MachineError> {
    let mut seen = BTreeSet::new();
    for directive in &directives {
        if directive.step == 0 {
            return Err(config_error("dividend fault step must be positive"));
        }
        if !seen.insert((directive.step, directive.point)) {
            return Err(config_error("duplicate dividend fault directive"));
        }
    }
    directives.sort_unstable();
    Ok(directives)
}

fn encode_state_envelope(
    market_json: &str,
    runtime_json: &str,
    aux: &[u8],
    domain_hash: HashDigest,
) -> Result<Vec<u8>, MachineError> {
    let market_len = u32::try_from(market_json.len())
        .map_err(|_| state_error("market snapshot length exceeds u32"))?;
    let runtime_len = u32::try_from(runtime_json.len())
        .map_err(|_| state_error("runtime snapshot length exceeds u32"))?;
    let aux_len =
        u32::try_from(aux.len()).map_err(|_| state_error("aux state length exceeds u32"))?;
    let expected_capacity = 1_usize
        .checked_add(4)
        .and_then(|value| value.checked_add(market_json.len()))
        .and_then(|value| value.checked_add(4))
        .and_then(|value| value.checked_add(runtime_json.len()))
        .and_then(|value| value.checked_add(4))
        .and_then(|value| value.checked_add(aux.len()))
        .and_then(|value| value.checked_add(32))
        .ok_or_else(|| state_error("state envelope length overflow"))?;
    let mut output = Vec::with_capacity(expected_capacity);
    output.push(FINANCING_STATE_VERSION);
    output.extend_from_slice(&market_len.to_be_bytes());
    output.extend_from_slice(market_json.as_bytes());
    output.extend_from_slice(&runtime_len.to_be_bytes());
    output.extend_from_slice(runtime_json.as_bytes());
    output.extend_from_slice(&aux_len.to_be_bytes());
    output.extend_from_slice(aux);
    output.extend_from_slice(domain_hash.as_bytes());
    Ok(output)
}

fn decode_financing_state(bytes: &[u8]) -> Result<FinancingDomainState, MachineError> {
    let mut cursor = Cursor::new(bytes);
    let version = cursor.read_u8()?;
    if version != FINANCING_STATE_VERSION {
        return Err(state_error("unsupported financing state version"));
    }
    let market_len = usize::try_from(cursor.read_u32()?)
        .map_err(|_| state_error("market JSON length exceeds usize"))?;
    let market_json_bytes = cursor.read_bytes(market_len)?;
    let market_json = std::str::from_utf8(market_json_bytes)
        .map_err(|_| state_error("market snapshot is not valid UTF-8"))?;
    let runtime_len = usize::try_from(cursor.read_u32()?)
        .map_err(|_| state_error("runtime JSON length exceeds usize"))?;
    let runtime_json_bytes = cursor.read_bytes(runtime_len)?;
    let runtime_json = std::str::from_utf8(runtime_json_bytes)
        .map_err(|_| state_error("runtime snapshot is not valid UTF-8"))?;
    let aux_len = usize::try_from(cursor.read_u32()?)
        .map_err(|_| state_error("aux state length exceeds usize"))?;
    let aux_bytes = cursor.read_bytes(aux_len)?;
    let stored_hash = cursor.read_hash()?;
    cursor.require_finished()?;
    let (runtime, market, snapshot) = decode_live_owners(market_json, runtime_json)?;
    let aux = decode_aux(aux_bytes)?;
    let automatic_monthly_reports =
        AutomaticMonthlyReportEffectOwnerV1::decode(&aux.monthly_state_json).map_err(|error| {
            automatic_monthly_error("decode automatic monthly report owner", &error)
        })?;
    let mut state = FinancingDomainState {
        seed: aux.seed,
        runtime,
        market,
        snapshot,
        next_job_id: aux.next_job_id,
        jobs: aux.jobs,
        dividend_fault_template: aux.fault_template,
        automatic_monthly_reports,
        wallet_short_transactions: WalletShortTransactionOwnerV1::default(),
        wallet_short_trace: None,
        domain_hash: HashDigest::ZERO,
        encoded_state: OnceLock::new(),
    };
    if let Some(trace) = aux.wallet_short_trace {
        state.restore_wallet_short_owner_from_trace(&trace)?;
        state.wallet_short_trace = Some(trace);
    }
    state.refresh()?;
    if state.domain_hash != stored_hash {
        return Err(state_error("financing state hash mismatch"));
    }
    let canonical = state.encode_state_bytes()?;
    if canonical.as_slice() != bytes {
        return Err(state_error("financing state encoding is not canonical"));
    }
    let _ = state.encoded_state.set(canonical);
    Ok(state)
}

fn encode_aux(
    seed: Seed,
    next_job_id: u64,
    fault_template: &[DividendWalletFaultDirectiveV1],
    jobs: &BTreeMap<u64, DividendJobRecordV1>,
    monthly_state_json: &str,
    wallet_short_trace: Option<&WalletShortTraceV1>,
) -> Result<Vec<u8>, MachineError> {
    let mut output = Vec::new();
    output.push(FINANCING_AUX_VERSION);
    output.extend_from_slice(&seed.get().to_be_bytes());
    output.extend_from_slice(&next_job_id.to_be_bytes());
    encode_fault_directives(&mut output, fault_template)?;
    let job_count =
        u32::try_from(jobs.len()).map_err(|_| state_error("dividend job count exceeds u32"))?;
    output.extend_from_slice(&job_count.to_be_bytes());
    for (job_id, job) in jobs {
        output.extend_from_slice(&job_id.to_be_bytes());
        encode_job_spec(&mut output, &job.spec)?;
        encode_candidate(&mut output, &job.candidate)?;
        encode_fault_directives(&mut output, &job.faults)?;
        let action_count = u32::try_from(job.actions.len())
            .map_err(|_| state_error("wallet action count exceeds u32"))?;
        output.extend_from_slice(&action_count.to_be_bytes());
        for action in &job.actions {
            encode_wallet_action(&mut output, action)?;
        }
    }
    write_blob(&mut output, monthly_state_json.as_bytes())?;
    match wallet_short_trace {
        Some(trace) => {
            output.push(1);
            encode_wallet_short_trace(&mut output, trace)?;
        }
        None => output.push(0),
    }
    Ok(output)
}

struct DecodedAuxV1 {
    seed: Seed,
    next_job_id: u64,
    fault_template: Vec<DividendWalletFaultDirectiveV1>,
    jobs: BTreeMap<u64, DividendJobRecordV1>,
    monthly_state_json: String,
    wallet_short_trace: Option<WalletShortTraceV1>,
}

fn decode_aux(bytes: &[u8]) -> Result<DecodedAuxV1, MachineError> {
    let mut cursor = Cursor::new(bytes);
    let version = cursor.read_u8()?;
    if version != FINANCING_AUX_VERSION {
        return Err(state_error("unsupported financing aux state version"));
    }
    let seed = Seed::new(cursor.read_u64()?);
    let next_job_id = cursor.read_u64()?;
    let fault_template = decode_fault_directives(&mut cursor)?;
    let job_count = cursor.read_u32()?;
    let mut jobs = BTreeMap::new();
    let mut previous_job_id = None;
    for _ in 0..job_count {
        let job_id = cursor.read_u64()?;
        if job_id == 0 || previous_job_id.is_some_and(|previous| previous >= job_id) {
            return Err(state_error("dividend job IDs are not strictly sorted"));
        }
        previous_job_id = Some(job_id);
        let spec = decode_job_spec(&mut cursor)?;
        let candidate = decode_candidate(&mut cursor, &spec)?;
        let faults = decode_fault_directives(&mut cursor)?;
        let action_count = usize::try_from(cursor.read_u32()?)
            .map_err(|_| state_error("wallet action count exceeds usize"))?;
        let mut actions = Vec::with_capacity(action_count);
        for _ in 0..action_count {
            actions.push(decode_wallet_action(&mut cursor)?);
        }
        let job = DividendJobRecordV1 {
            spec,
            candidate,
            faults,
            actions,
        };
        let _ = build_job_wallet_simulator(seed, &job)?;
        jobs.insert(job_id, job);
    }
    let monthly_state_json = cursor.read_blob_text()?;
    let wallet_short_trace = match cursor.read_u8()? {
        0 => None,
        1 => Some(decode_wallet_short_trace(&mut cursor)?),
        _ => {
            return Err(state_error(
                "wallet short trace presence flag must be zero or one",
            ))
        }
    };
    cursor.require_finished()?;
    let expected_next = match jobs.keys().next_back().copied() {
        Some(last) => last
            .checked_add(1)
            .ok_or_else(|| state_error("next dividend job ID overflow"))?,
        None => 1,
    };
    if next_job_id != expected_next {
        return Err(state_error(
            "next dividend job ID does not immediately follow existing jobs",
        ));
    }
    Ok(DecodedAuxV1 {
        seed,
        next_job_id,
        fault_template,
        jobs,
        monthly_state_json,
        wallet_short_trace,
    })
}

fn encode_fault_directives(
    output: &mut Vec<u8>,
    directives: &[DividendWalletFaultDirectiveV1],
) -> Result<(), MachineError> {
    let count = u32::try_from(directives.len())
        .map_err(|_| state_error("fault directive count exceeds u32"))?;
    output.extend_from_slice(&count.to_be_bytes());
    for directive in directives {
        output.extend_from_slice(&directive.step.to_be_bytes());
        output.push(wallet_fault_point_tag(directive.point));
    }
    Ok(())
}

fn decode_fault_directives(
    cursor: &mut Cursor<'_>,
) -> Result<Vec<DividendWalletFaultDirectiveV1>, MachineError> {
    let count = usize::try_from(cursor.read_u32()?)
        .map_err(|_| state_error("fault directive count exceeds usize"))?;
    let mut directives = Vec::with_capacity(count);
    for _ in 0..count {
        directives.push(DividendWalletFaultDirectiveV1 {
            step: cursor.read_u64()?,
            point: wallet_fault_point_from_tag(cursor.read_u8()?)?,
        });
    }
    normalize_fault_directives(directives).map_err(|error| {
        state_error(format!(
            "fault directive normalization failed: {}: {}",
            error.code(),
            error.detail()
        ))
    })
}

fn encode_job_spec(output: &mut Vec<u8>, spec: &DividendJobSpecV1) -> Result<(), MachineError> {
    write_text(output, &spec.period_key)?;
    output.extend_from_slice(&spec.reporting_day.to_be_bytes());
    write_text(output, &spec.account_id)?;
    write_text(output, &spec.instrument_id)?;
    output.extend_from_slice(&spec.signed_units.to_be_bytes());
    output.extend_from_slice(&spec.clean_mark_raw.to_be_bytes());
    output.push(direction_tag(spec.direction));
    output.extend_from_slice(&spec.amount.minor_units().to_be_bytes());
    output.extend_from_slice(&spec.attempt_number.to_be_bytes());
    write_text(output, &spec.policy_version)?;
    output.extend_from_slice(&spec.yield_ppm.to_be_bytes());
    Ok(())
}

fn decode_job_spec(cursor: &mut Cursor<'_>) -> Result<DividendJobSpecV1, MachineError> {
    let spec = DividendJobSpecV1 {
        period_key: cursor.read_text()?,
        reporting_day: cursor.read_u64()?,
        account_id: cursor.read_text()?,
        instrument_id: cursor.read_text()?,
        signed_units: cursor.read_i64()?,
        clean_mark_raw: cursor.read_i64()?,
        direction: direction_from_tag(cursor.read_u8()?)?,
        amount: Money::from_minor_units(cursor.read_i64()?),
        attempt_number: cursor.read_u32()?,
        policy_version: cursor.read_text()?,
        yield_ppm: cursor.read_i64()?,
    };
    validate_job_spec(&spec)?;
    Ok(spec)
}

fn validate_job_spec(spec: &DividendJobSpecV1) -> Result<(), MachineError> {
    if !is_visible_ascii(&spec.period_key, 256)
        || !is_visible_ascii(&spec.account_id, 128)
        || !is_visible_ascii(&spec.instrument_id, 128)
        || !is_visible_ascii(&spec.policy_version, 128)
        || spec.signed_units == 0
        || spec.attempt_number == 0
        || spec.reporting_day < 30
        || spec.amount.minor_units() <= 0
        || spec.yield_ppm <= 0
        || !(MIN_SIM_PRICE_RAW..=MAX_SIM_PRICE_RAW).contains(&spec.clean_mark_raw)
    {
        return Err(state_error("dividend job spec is invalid"));
    }
    Ok(())
}

fn encode_candidate(
    output: &mut Vec<u8>,
    candidate: &WalletEffectCandidateV1,
) -> Result<(), MachineError> {
    write_text(output, candidate.operation_id())?;
    write_text(output, candidate.attempt_id())?;
    write_text(output, candidate.idempotency_token())?;
    write_text(output, candidate.request_fingerprint())?;
    write_text(output, candidate.business_key())?;
    output.push(wallet_kind_tag(candidate.kind()));
    output.push(direction_tag(candidate.direction()));
    output.extend_from_slice(&candidate.attempt_number().to_be_bytes());
    write_text(output, candidate.account_id())?;
    output.extend_from_slice(&candidate.amount().minor_units().to_be_bytes());
    Ok(())
}

fn decode_candidate(
    cursor: &mut Cursor<'_>,
    spec: &DividendJobSpecV1,
) -> Result<WalletEffectCandidateV1, MachineError> {
    let operation_id = cursor.read_text()?;
    let attempt_id = cursor.read_text()?;
    let idempotency_token = cursor.read_text()?;
    let request_fingerprint = cursor.read_text()?;
    let business_key = cursor.read_text()?;
    let kind = wallet_kind_from_tag(cursor.read_u8()?)?;
    let direction = direction_from_tag(cursor.read_u8()?)?;
    let attempt_number = cursor.read_u32()?;
    let account_id = cursor.read_text()?;
    let amount = Money::from_minor_units(cursor.read_i64()?);
    let expected = spec.candidate()?;
    if operation_id != expected.operation_id()
        || attempt_id != expected.attempt_id()
        || idempotency_token != expected.idempotency_token()
        || request_fingerprint != expected.request_fingerprint()
        || business_key != expected.business_key()
        || kind != expected.kind()
        || direction != expected.direction()
        || attempt_number != expected.attempt_number()
        || account_id != expected.account_id()
        || amount != expected.amount()
    {
        return Err(state_error(
            "stored dividend candidate identity differs from production freeze",
        ));
    }
    Ok(expected)
}

fn encode_wallet_action(
    output: &mut Vec<u8>,
    action: &WalletEffectSimulationCommandV1,
) -> Result<(), MachineError> {
    match action {
        WalletEffectSimulationCommandV1::RequestHostEffect => output.push(1),
        WalletEffectSimulationCommandV1::DeliverCallbacks { outcomes } => {
            output.push(2);
            let count = u32::try_from(outcomes.len())
                .map_err(|_| state_error("wallet callback count exceeds u32"))?;
            output.extend_from_slice(&count.to_be_bytes());
            for outcome in outcomes {
                output.push(callback_outcome_tag(*outcome));
            }
        }
        WalletEffectSimulationCommandV1::CommitCapacity(mode) => {
            output.push(3);
            output.push(commit_mode_tag(*mode));
        }
        WalletEffectSimulationCommandV1::RequestCompensation => output.push(4),
        WalletEffectSimulationCommandV1::MarkResultUnknown => output.push(5),
        WalletEffectSimulationCommandV1::RecoverFromCrash => output.push(6),
    }
    Ok(())
}

fn decode_wallet_action(
    cursor: &mut Cursor<'_>,
) -> Result<WalletEffectSimulationCommandV1, MachineError> {
    match cursor.read_u8()? {
        1 => Ok(WalletEffectSimulationCommandV1::RequestHostEffect),
        2 => {
            let count = usize::try_from(cursor.read_u32()?)
                .map_err(|_| state_error("wallet callback count exceeds usize"))?;
            if count == 0 {
                return Err(state_error("stored wallet callback batch is empty"));
            }
            let mut outcomes = Vec::with_capacity(count);
            for _ in 0..count {
                outcomes.push(callback_outcome_from_tag(cursor.read_u8()?)?);
            }
            Ok(WalletEffectSimulationCommandV1::DeliverCallbacks { outcomes })
        }
        3 => Ok(WalletEffectSimulationCommandV1::CommitCapacity(
            commit_mode_from_tag(cursor.read_u8()?)?,
        )),
        4 => Ok(WalletEffectSimulationCommandV1::RequestCompensation),
        5 => Ok(WalletEffectSimulationCommandV1::MarkResultUnknown),
        6 => Ok(WalletEffectSimulationCommandV1::RecoverFromCrash),
        _ => Err(state_error("unknown stored wallet action kind")),
    }
}

fn encode_wallet_short_trace(
    output: &mut Vec<u8>,
    trace: &WalletShortTraceV1,
) -> Result<(), MachineError> {
    let action_count = u32::try_from(trace.actions.len())
        .map_err(|_| state_error("wallet short trace action count exceeds u32"))?;
    output.extend_from_slice(&action_count.to_be_bytes());
    for action in &trace.actions {
        match action {
            WalletShortTraceActionV1::Prepare {
                sequence,
                request,
                base_fence,
            } => {
                output.push(1);
                output.extend_from_slice(&sequence.to_be_bytes());
                encode_wallet_short_request(output, request)?;
                encode_wallet_short_fence(output, base_fence)?;
            }
            WalletShortTraceActionV1::CompleteEffect {
                current_fence,
                callback,
                host_diagnostic_code,
                commit_mode,
            } => {
                output.push(2);
                encode_wallet_short_fence(output, current_fence)?;
                encode_callback(output, callback);
                encode_optional_text_state(output, host_diagnostic_code.as_deref())?;
                output.push(wallet_short_commit_mode_tag(*commit_mode));
            }
            WalletShortTraceActionV1::RequestCompensation => output.push(3),
            WalletShortTraceActionV1::CompleteCompensation {
                compensation_id,
                compensation_token,
                callback,
                host_diagnostic_code,
            } => {
                output.push(4);
                write_text(output, compensation_id)?;
                write_text(output, compensation_token)?;
                encode_callback(output, callback);
                encode_optional_text_state(output, host_diagnostic_code.as_deref())?;
            }
        }
    }
    match &trace.last_compensation {
        Some(identity) => {
            output.push(1);
            write_text(output, &identity.compensation_id)?;
            write_text(output, &identity.compensation_token)?;
        }
        None => output.push(0),
    }
    Ok(())
}

fn decode_wallet_short_trace(cursor: &mut Cursor<'_>) -> Result<WalletShortTraceV1, MachineError> {
    let action_count = usize::try_from(cursor.read_u32()?)
        .map_err(|_| state_error("wallet short trace action count exceeds usize"))?;
    let mut actions = Vec::with_capacity(action_count);
    for _ in 0..action_count {
        let action = match cursor.read_u8()? {
            1 => WalletShortTraceActionV1::Prepare {
                sequence: cursor.read_u64()?,
                request: decode_wallet_short_request(cursor)?,
                base_fence: decode_wallet_short_fence(cursor)?,
            },
            2 => WalletShortTraceActionV1::CompleteEffect {
                current_fence: decode_wallet_short_fence(cursor)?,
                callback: decode_callback(cursor)?,
                host_diagnostic_code: decode_optional_text_state(cursor)?,
                commit_mode: wallet_short_commit_mode_from_tag(cursor.read_u8()?)?,
            },
            3 => WalletShortTraceActionV1::RequestCompensation,
            4 => WalletShortTraceActionV1::CompleteCompensation {
                compensation_id: cursor.read_text()?,
                compensation_token: cursor.read_text()?,
                callback: decode_callback(cursor)?,
                host_diagnostic_code: decode_optional_text_state(cursor)?,
            },
            _ => return Err(state_error("unknown wallet short trace action kind")),
        };
        actions.push(action);
    }
    let last_compensation = match cursor.read_u8()? {
        0 => None,
        1 => Some(WalletShortCompensationIdentityV1 {
            compensation_id: cursor.read_text()?,
            compensation_token: cursor.read_text()?,
        }),
        _ => {
            return Err(state_error(
                "wallet short compensation presence flag must be zero or one",
            ))
        }
    };
    Ok(WalletShortTraceV1 {
        actions,
        last_compensation,
    })
}

fn encode_wallet_short_request(
    output: &mut Vec<u8>,
    request: &WalletShortTransactionRequestV1,
) -> Result<(), MachineError> {
    write_text(output, request.request_id())?;
    write_text(output, request.account_id())?;
    output.push(wallet_short_mode_tag(request.mode()));
    output.extend_from_slice(&request.requested_amount().minor_units().to_be_bytes());
    output.extend_from_slice(
        &request
            .observed_wallet_balance()
            .minor_units()
            .to_be_bytes(),
    );
    Ok(())
}

fn decode_wallet_short_request(
    cursor: &mut Cursor<'_>,
) -> Result<WalletShortTransactionRequestV1, MachineError> {
    WalletShortTransactionRequestV1::new(
        cursor.read_text()?,
        cursor.read_text()?,
        wallet_short_mode_from_tag(cursor.read_u8()?)?,
        Money::from_minor_units(cursor.read_i64()?),
        Money::from_minor_units(cursor.read_i64()?),
    )
    .map_err(|error| state_error(format!("stored wallet short request is invalid: {error}")))
}

fn encode_wallet_short_fence(
    output: &mut Vec<u8>,
    fence: &WalletShortTransactionFenceV1,
) -> Result<(), MachineError> {
    write_text(output, fence.generation())?;
    output.extend_from_slice(&fence.sequence().to_be_bytes());
    output.extend_from_slice(&fence.day_id().to_be_bytes());
    output.extend_from_slice(&fence.tick().to_be_bytes());
    output.extend_from_slice(&fence.ledger_tick().to_be_bytes());
    write_text(output, fence.state_hash())
}

fn decode_wallet_short_fence(
    cursor: &mut Cursor<'_>,
) -> Result<WalletShortTransactionFenceV1, MachineError> {
    WalletShortTransactionFenceV1::new(
        cursor.read_text()?,
        cursor.read_u64()?,
        cursor.read_u64()?,
        cursor.read_u64()?,
        cursor.read_u64()?,
        cursor.read_text()?,
    )
    .map_err(|error| state_error(format!("stored wallet short fence is invalid: {error}")))
}

fn encode_callback(output: &mut Vec<u8>, callback: &WalletEffectCallbackV1) {
    encode_text(output, callback.operation_id());
    encode_text(output, callback.attempt_id());
    encode_text(output, callback.idempotency_token());
    encode_text(output, callback.request_fingerprint());
    output.push(callback_outcome_tag(callback.outcome()));
}

fn decode_callback(cursor: &mut Cursor<'_>) -> Result<WalletEffectCallbackV1, MachineError> {
    WalletEffectCallbackV1::new(
        cursor.read_text()?,
        cursor.read_text()?,
        cursor.read_text()?,
        cursor.read_text()?,
        callback_outcome_from_tag(cursor.read_u8()?)?,
    )
    .map_err(|error| {
        state_error(format!(
            "stored wallet callback identity is invalid: {:?}: {}",
            error.code(),
            error.diagnostic()
        ))
    })
}

fn encode_optional_text(output: &mut Vec<u8>, value: Option<&str>) {
    match value {
        Some(text) => {
            output.push(1);
            encode_text(output, text);
        }
        None => output.push(0),
    }
}

fn encode_optional_text_state(
    output: &mut Vec<u8>,
    value: Option<&str>,
) -> Result<(), MachineError> {
    match value {
        Some(text) => {
            output.push(1);
            write_text(output, text)?;
        }
        None => output.push(0),
    }
    Ok(())
}

fn decode_optional_text(cursor: &mut Cursor<'_>) -> Result<Option<String>, MachineError> {
    match cursor.read_u8()? {
        0 => Ok(None),
        1 => Ok(Some(cursor.read_text()?)),
        _ => Err(command_decode_error(
            "optional text presence flag must be zero or one",
        )),
    }
}

fn decode_optional_text_state(cursor: &mut Cursor<'_>) -> Result<Option<String>, MachineError> {
    decode_optional_text(cursor).map_err(|_| state_error("stored optional text flag is invalid"))
}

fn encode_wallet_command(output: &mut Vec<u8>, kind: u8, sequence: u64, job_id: u64) {
    output.push(kind);
    output.extend_from_slice(&sequence.to_be_bytes());
    output.extend_from_slice(&job_id.to_be_bytes());
}

fn decode_wallet_command_header(cursor: &mut Cursor<'_>) -> Result<(u64, u64), MachineError> {
    let sequence = cursor.read_u64()?;
    let job_id = cursor.read_u64()?;
    if job_id == 0 {
        return Err(command_decode_error("wallet job ID must be positive"));
    }
    Ok((sequence, job_id))
}

fn write_text(output: &mut Vec<u8>, value: &str) -> Result<(), MachineError> {
    if value.len() > MAX_TEXT_BYTES {
        return Err(state_error("state text exceeds maximum byte length"));
    }
    let length =
        u32::try_from(value.len()).map_err(|_| state_error("state text length exceeds u32"))?;
    output.extend_from_slice(&length.to_be_bytes());
    output.extend_from_slice(value.as_bytes());
    Ok(())
}

fn write_blob(output: &mut Vec<u8>, value: &[u8]) -> Result<(), MachineError> {
    let length =
        u64::try_from(value.len()).map_err(|_| state_error("state blob length exceeds u64"))?;
    output.extend_from_slice(&length.to_be_bytes());
    output.extend_from_slice(value);
    Ok(())
}

fn encode_text(output: &mut Vec<u8>, value: &str) {
    let length = u32::try_from(value.len()).unwrap_or(u32::MAX);
    output.extend_from_slice(&length.to_be_bytes());
    output.extend_from_slice(value.as_bytes());
}

fn validate_clean_mark(value: i64) -> Result<(), MachineError> {
    validate_market_clean_mark(value)
        .map_err(|_| command_error("clean mark price is outside the simulation range"))
}

fn validate_indices(account_index: u8, instrument_index: u8) -> Result<(), MachineError> {
    let _ = account_id(account_index)?;
    let _ = instrument_id(instrument_index)?;
    Ok(())
}

fn validate_positive_order(limit_price_raw: i64, quantity_units: i64) -> Result<(), MachineError> {
    if limit_price_raw <= 0 || quantity_units <= 0 {
        return Err(command_error("order price and quantity must be positive"));
    }
    Ok(())
}

fn account_id(index: u8) -> Result<&'static str, MachineError> {
    let index = usize::from(index);
    crate::domain::DOMAIN_ACCOUNT_IDS
        .get(index)
        .copied()
        .ok_or_else(|| command_error("account index is out of range"))
}

fn instrument_id(index: u8) -> Result<&'static str, MachineError> {
    let index = usize::from(index);
    crate::domain::DOMAIN_INSTRUMENT_IDS
        .get(index)
        .copied()
        .ok_or_else(|| command_error("instrument index is out of range"))
}

fn is_sha256_hex(value: &str) -> bool {
    value.len() == 64
        && value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
}

fn is_visible_ascii(value: &str, maximum_bytes: usize) -> bool {
    !value.is_empty()
        && value.len() <= maximum_bytes
        && value.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
}

fn callback_outcome_tag(outcome: WalletEffectCallbackOutcomeV1) -> u8 {
    match outcome {
        WalletEffectCallbackOutcomeV1::Confirmed => 0,
        WalletEffectCallbackOutcomeV1::Failed => 1,
        WalletEffectCallbackOutcomeV1::Unknown => 2,
        WalletEffectCallbackOutcomeV1::Compensated => 3,
    }
}

fn callback_outcome_from_tag(value: u8) -> Result<WalletEffectCallbackOutcomeV1, MachineError> {
    match value {
        0 => Ok(WalletEffectCallbackOutcomeV1::Confirmed),
        1 => Ok(WalletEffectCallbackOutcomeV1::Failed),
        2 => Ok(WalletEffectCallbackOutcomeV1::Unknown),
        3 => Ok(WalletEffectCallbackOutcomeV1::Compensated),
        _ => Err(state_error("unknown callback outcome tag")),
    }
}

fn commit_mode_tag(mode: WalletEffectCommitModeV1) -> u8 {
    match mode {
        WalletEffectCommitModeV1::Success => 0,
        WalletEffectCommitModeV1::Failure => 1,
        WalletEffectCommitModeV1::Panic => 2,
    }
}

fn commit_mode_from_tag(value: u8) -> Result<WalletEffectCommitModeV1, MachineError> {
    match value {
        0 => Ok(WalletEffectCommitModeV1::Success),
        1 => Ok(WalletEffectCommitModeV1::Failure),
        2 => Ok(WalletEffectCommitModeV1::Panic),
        _ => Err(state_error("unknown wallet commit mode tag")),
    }
}

fn wallet_short_commit_mode_tag(mode: WalletShortCommitModeV1) -> u8 {
    match mode {
        WalletShortCommitModeV1::RuntimeCommit => 0,
        WalletShortCommitModeV1::RejectAfterConfirmation => 1,
        WalletShortCommitModeV1::PanicAfterConfirmation => 2,
    }
}

fn wallet_short_commit_mode_from_tag(value: u8) -> Result<WalletShortCommitModeV1, MachineError> {
    match value {
        0 => Ok(WalletShortCommitModeV1::RuntimeCommit),
        1 => Ok(WalletShortCommitModeV1::RejectAfterConfirmation),
        2 => Ok(WalletShortCommitModeV1::PanicAfterConfirmation),
        _ => Err(state_error("unknown wallet short commit mode tag")),
    }
}

fn wallet_short_mode_tag(mode: WalletShortTransactionModeV1) -> u8 {
    match mode {
        WalletShortTransactionModeV1::Deposit => 0,
        WalletShortTransactionModeV1::Withdrawal => 1,
        WalletShortTransactionModeV1::Repayment => 2,
    }
}

fn wallet_short_mode_from_tag(value: u8) -> Result<WalletShortTransactionModeV1, MachineError> {
    match value {
        0 => Ok(WalletShortTransactionModeV1::Deposit),
        1 => Ok(WalletShortTransactionModeV1::Withdrawal),
        2 => Ok(WalletShortTransactionModeV1::Repayment),
        _ => Err(state_error("unknown wallet short transaction mode tag")),
    }
}

fn direction_tag(direction: WalletEffectDirectionV1) -> u8 {
    match direction {
        WalletEffectDirectionV1::DebitWallet => 0,
        WalletEffectDirectionV1::CreditWallet => 1,
    }
}

fn direction_from_tag(value: u8) -> Result<WalletEffectDirectionV1, MachineError> {
    match value {
        0 => Ok(WalletEffectDirectionV1::DebitWallet),
        1 => Ok(WalletEffectDirectionV1::CreditWallet),
        _ => Err(state_error("unknown wallet direction tag")),
    }
}

fn wallet_kind_tag(kind: WalletEffectKindV1) -> u8 {
    match kind {
        WalletEffectKindV1::Deposit => 0,
        WalletEffectKindV1::Withdrawal => 1,
        WalletEffectKindV1::Repayment => 2,
        WalletEffectKindV1::MonthlyReportDividend => 3,
        WalletEffectKindV1::Fee => 4,
        WalletEffectKindV1::Dividend => 5,
        WalletEffectKindV1::TerminationSettlement => 6,
    }
}

fn wallet_kind_from_tag(value: u8) -> Result<WalletEffectKindV1, MachineError> {
    match value {
        0 => Ok(WalletEffectKindV1::Deposit),
        1 => Ok(WalletEffectKindV1::Withdrawal),
        2 => Ok(WalletEffectKindV1::Repayment),
        3 => Ok(WalletEffectKindV1::MonthlyReportDividend),
        4 => Ok(WalletEffectKindV1::Fee),
        5 => Ok(WalletEffectKindV1::Dividend),
        6 => Ok(WalletEffectKindV1::TerminationSettlement),
        _ => Err(state_error("unknown wallet effect kind tag")),
    }
}

fn wallet_fault_point_tag(point: WalletEffectFaultPointV1) -> u8 {
    match point {
        WalletEffectFaultPointV1::BeforeHostEffect => 0,
        WalletEffectFaultPointV1::AfterHostEffect => 1,
        WalletEffectFaultPointV1::BeforeCallbacks => 2,
        WalletEffectFaultPointV1::AfterCallbacks => 3,
        WalletEffectFaultPointV1::BeforeCapacityCommit => 4,
        WalletEffectFaultPointV1::AfterCapacityCommit => 5,
        WalletEffectFaultPointV1::BeforeCompensation => 6,
        WalletEffectFaultPointV1::AfterCompensation => 7,
        WalletEffectFaultPointV1::BeforeUnknownResult => 8,
        WalletEffectFaultPointV1::AfterUnknownResult => 9,
        WalletEffectFaultPointV1::CallbackDuplicate => 10,
        WalletEffectFaultPointV1::CallbackOutOfOrder => 11,
    }
}

fn wallet_fault_point_from_tag(value: u8) -> Result<WalletEffectFaultPointV1, MachineError> {
    match value {
        0 => Ok(WalletEffectFaultPointV1::BeforeHostEffect),
        1 => Ok(WalletEffectFaultPointV1::AfterHostEffect),
        2 => Ok(WalletEffectFaultPointV1::BeforeCallbacks),
        3 => Ok(WalletEffectFaultPointV1::AfterCallbacks),
        4 => Ok(WalletEffectFaultPointV1::BeforeCapacityCommit),
        5 => Ok(WalletEffectFaultPointV1::AfterCapacityCommit),
        6 => Ok(WalletEffectFaultPointV1::BeforeCompensation),
        7 => Ok(WalletEffectFaultPointV1::AfterCompensation),
        8 => Ok(WalletEffectFaultPointV1::BeforeUnknownResult),
        9 => Ok(WalletEffectFaultPointV1::AfterUnknownResult),
        10 => Ok(WalletEffectFaultPointV1::CallbackDuplicate),
        11 => Ok(WalletEffectFaultPointV1::CallbackOutOfOrder),
        _ => Err(state_error("unknown wallet fault point tag")),
    }
}

struct Cursor<'a> {
    bytes: &'a [u8],
    offset: usize,
}

impl<'a> Cursor<'a> {
    const fn new(bytes: &'a [u8]) -> Self {
        Self { bytes, offset: 0 }
    }

    fn remaining(&self) -> usize {
        self.bytes
            .get(self.offset..)
            .map_or(0, |remaining| remaining.len())
    }

    fn require_finished(&self) -> Result<(), MachineError> {
        if self.remaining() != 0 {
            return Err(state_error("trailing bytes after canonical record"));
        }
        Ok(())
    }

    fn read_bytes(&mut self, length: usize) -> Result<&'a [u8], MachineError> {
        let end = self
            .offset
            .checked_add(length)
            .ok_or_else(|| state_error("record offset overflow"))?;
        let value = self
            .bytes
            .get(self.offset..end)
            .ok_or_else(|| state_error("record is truncated"))?;
        self.offset = end;
        Ok(value)
    }

    fn read_u8(&mut self) -> Result<u8, MachineError> {
        self.read_bytes(1)?
            .first()
            .copied()
            .ok_or_else(|| state_error("record is truncated"))
    }

    fn read_u16(&mut self) -> Result<u16, MachineError> {
        let bytes: [u8; 2] = self
            .read_bytes(2)?
            .try_into()
            .map_err(|_| state_error("u16 record field is truncated"))?;
        Ok(u16::from_be_bytes(bytes))
    }

    fn read_u32(&mut self) -> Result<u32, MachineError> {
        let bytes: [u8; 4] = self
            .read_bytes(4)?
            .try_into()
            .map_err(|_| state_error("u32 record field is truncated"))?;
        Ok(u32::from_be_bytes(bytes))
    }

    fn read_u64(&mut self) -> Result<u64, MachineError> {
        let bytes: [u8; 8] = self
            .read_bytes(8)?
            .try_into()
            .map_err(|_| state_error("u64 record field is truncated"))?;
        Ok(u64::from_be_bytes(bytes))
    }

    fn read_i64(&mut self) -> Result<i64, MachineError> {
        let bytes: [u8; 8] = self
            .read_bytes(8)?
            .try_into()
            .map_err(|_| state_error("i64 record field is truncated"))?;
        Ok(i64::from_be_bytes(bytes))
    }

    fn read_hash(&mut self) -> Result<HashDigest, MachineError> {
        let bytes: [u8; 32] = self
            .read_bytes(32)?
            .try_into()
            .map_err(|_| state_error("hash record field is truncated"))?;
        Ok(HashDigest::from_bytes(bytes))
    }

    fn read_text(&mut self) -> Result<String, MachineError> {
        let length = usize::try_from(self.read_u32()?)
            .map_err(|_| state_error("text length exceeds usize"))?;
        if length > MAX_TEXT_BYTES {
            return Err(state_error("stored text exceeds maximum byte length"));
        }
        self.read_text_body(length)
    }

    fn read_text_body(&mut self, length: usize) -> Result<String, MachineError> {
        let raw = self.read_bytes(length)?;
        Ok(std::str::from_utf8(raw)
            .map_err(|_| state_error("stored text is not valid UTF-8"))?
            .to_owned())
    }

    fn read_blob_text(&mut self) -> Result<String, MachineError> {
        let length = usize::try_from(self.read_u64()?)
            .map_err(|_| state_error("stored blob length exceeds usize"))?;
        self.read_text_body(length)
    }
}

fn live_error(operation: &'static str, error: LiveRuntimeError) -> MachineError {
    MachineError::new(
        "financing_live_runtime_rejected",
        format!("{operation} failed: {error}"),
    )
}

fn live_error_text(operation: &'static str, error: impl std::fmt::Display) -> MachineError {
    MachineError::new(
        "financing_live_runtime_rejected",
        format!("{operation} failed: {error}"),
    )
}

fn wallet_error(
    operation: &'static str,
    error: sxb_application::WalletEffectErrorV1,
) -> MachineError {
    MachineError::new(
        "financing_wallet_effect_rejected",
        format!("{operation} failed: {:?} ({error})", error.code()),
    )
}

fn automatic_monthly_error(
    operation: &'static str,
    error: &AutomaticMonthlyReportEffectErrorV1,
) -> MachineError {
    MachineError::new(
        "financing_automatic_monthly_report_rejected",
        format!(
            "{operation} failed: {}: {}",
            error.diagnostic_code(),
            error.diagnostic()
        ),
    )
}

fn wallet_short_error(
    operation: &'static str,
    error: &sxb_application::WalletShortTransactionErrorV1,
) -> MachineError {
    MachineError::new(
        "financing_wallet_short_transaction_rejected",
        format!(
            "{operation} failed: {}: {}",
            error.code(),
            error.diagnostic()
        ),
    )
}

fn wallet_sim_error(operation: &'static str, error: crate::error::SimError) -> MachineError {
    let code = match error {
        crate::error::SimError::SimulatorCrashed => "financing_wallet_crashed",
        crate::error::SimError::NotCrashed => "financing_wallet_not_crashed",
        _ => "financing_wallet_effect_rejected",
    };
    MachineError::new(code, format!("{operation} failed: {error}"))
}

fn config_error(detail: impl Into<String>) -> MachineError {
    MachineError::new("financing_invalid_config", detail)
}

fn command_error(detail: impl Into<String>) -> MachineError {
    MachineError::new("financing_invalid_command", detail)
}

fn command_decode_error(detail: impl Into<String>) -> MachineError {
    MachineError::new("financing_decode_command", detail)
}

fn state_error(detail: impl Into<String>) -> MachineError {
    MachineError::new("financing_state_corrupt", detail)
}
