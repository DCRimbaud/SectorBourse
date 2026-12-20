//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/margin_short_dividend.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   以生产 `LiveCashStockRuntimeV1` 作为保证金、空头、借券、费用、强平和结算状态 owner，
//!   串联月度分红投影、钱包候选冻结与 `WalletEffectSpineV1` 短事务，提供固定 seed、逻辑时钟、
//!   故障计划、规范保存和重载驱动的确定性仿真状态机。
//!
//! 边界与不变量：
//!   所有真实金融状态转换都委托生产 runtime、月度投影和钱包副作用 spine；本模块只构造不可变
//!   命令、保存动作证据并派生确定性摘要。状态编码完整携带生产 live 快照、分红任务与动作日志，
//!   重载时重建并核对生产候选和钱包 spine；未知版本、坏摘要、截断或尾随字节必须 fail closed。
//!
//! 失败语义：
//!   业务拒绝沿用生产 runtime/spine 的原子语义；命令或解码失败不发布候选状态。崩溃边界需要
//!   显式的钱包恢复命令，普通命令在崩溃期间拒绝继续写入。
//!
//! 线程与生命周期：
//!   纯内存值对象，无全局可变状态、文件、系统时间、系统随机源、JNI 或游戏生命周期依赖。
//!
//! 已知风险：
//!   受依赖写集限制，本模块直接依赖的生产组合为现金股票 live runtime、月度分红投影和钱包
//!   effect spine；`sxb-corporate::DividendRuntimeOwnerV1` 的 NPC claim/支付账本 owner 未直接
//!   接入，相关生产接线仍需由后续允许扩展依赖的切片验证。
//!
//! 最近修改：2026-12-20 18:20:00 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::{Debug, Formatter};
use std::sync::OnceLock;

use crate::clock::ControlledClock;
use crate::error::MachineError;
use crate::hash::{digest_parts, HashDigest};
use crate::rng::Seed;
use crate::simulation::{DeterministicCommand, DeterministicMachine};
use crate::wallet_effect::{
    WalletEffectCommitModeV1, WalletEffectCrashRecordV1, WalletEffectFaultPlanV1,
    WalletEffectFaultPointV1, WalletEffectSimulationCommandV1, WalletEffectSimulatorV1,
};
use sxb_application::{
    decode_live_cash_stock_snapshot, encode_live_cash_stock_snapshot,
    freeze_monthly_dividend_wallet_candidates, project_monthly_dividend_income,
    LiveAccountBootstrapV1, LiveCashStockConfigV1, LiveCashStockRuntimeV1, LiveCashStockSnapshotV1,
    LiveRuntimeError, LiveTickAdvanceCommandV1, MonthlyDividendMarkInputV1,
    MonthlyDividendPositionInputV1, WalletEffectCallbackOutcomeV1, WalletEffectCandidateSourceV1,
    WalletEffectCandidateV1, WalletEffectDirectionV1, WalletEffectKindV1, WalletEffectRequestV1,
    WalletEffectSpineV1, WalletEffectStateV1, DEFAULT_MONTHLY_DIVIDEND_YIELD_PPM,
};
use sxb_market::{LiquiditySnapshot, MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION};
use sxb_orders::{
    OrderCancelCommandV1, OrderReservationPolicyV1, OrderSide, OrderStatus,
    OrderSubmissionCommandV1, OrderType, PositionLotV1, TimeInForce,
};
use sxb_types::{GenerationId, MarginLeverageV1, Money, Price, Quantity, RateBps};

const FINANCING_COMMAND_VERSION: u8 = 1;
const FINANCING_AUX_VERSION: u8 = 1;
const FINANCING_STATE_VERSION: u8 = 1;
const FINANCING_STATE_HASH_DOMAIN: &[u8] = b"SXB_SIM_FINANCING_STATE_V1";
const FINANCING_AUX_HASH_DOMAIN: &[u8] = b"SXB_SIM_FINANCING_AUX_V1";
const ACCOUNT_COUNT: usize = 2;
const INSTRUMENT_COUNT: usize = 2;
const DEFAULT_INITIAL_DAY: u64 = 1;
const DEFAULT_TICKS_PER_DAY: u32 = 1;
const DEFAULT_MAX_ACTIVE_ORDERS: u64 = 16;
const DEFAULT_INITIAL_CASH_MINOR: i64 = 100_000_000_000;
const DEFAULT_INITIAL_LOT_UNITS: u64 = 0;
const MIN_SIM_PRICE_RAW: i64 = 10_000;
const MAX_SIM_PRICE_RAW: i64 = 10_000_000_000;
const QUOTE_HALF_SPREAD_RAW: i64 = 100;
const SIM_TICK_BUDGET_UNITS: i64 = 10_000;
const SIM_DAILY_BUDGET_UNITS: i64 = 100_000;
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

/// 由生产 live runtime 与分红钱包任务组成的确定性融资领域状态。
#[derive(Clone)]
pub struct FinancingDomainState {
    seed: Seed,
    runtime: LiveCashStockRuntimeV1,
    snapshot: LiveCashStockSnapshotV1,
    next_job_id: u64,
    jobs: BTreeMap<u64, DividendJobRecordV1>,
    dividend_fault_template: Vec<DividendWalletFaultDirectiveV1>,
    domain_hash: HashDigest,
    encoded_state: OnceLock<Vec<u8>>,
}

impl Debug for FinancingDomainState {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("FinancingDomainState")
            .field("day_id", &self.snapshot.day_id())
            .field("tick", &self.snapshot.tick())
            .field("job_count", &self.jobs.len())
            .field("domain_hash", &self.domain_hash)
            .finish_non_exhaustive()
    }
}

impl FinancingDomainState {
    /// 从固定配置初始化生产 live runtime 与空分红任务集合。
    pub fn initialize(config: FinancingSimulationConfigV1) -> Result<Self, MachineError> {
        let runtime = initialize_runtime(&config)?;
        let snapshot = runtime
            .capture_snapshot()
            .map_err(|error| config_error(error.to_string()))?;
        let mut state = Self {
            seed: config.seed,
            runtime,
            snapshot,
            next_job_id: 1,
            jobs: BTreeMap::new(),
            dividend_fault_template: normalize_fault_directives(config.dividend_fault_template)?,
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
            instrument_count: self.snapshot.quotes().len(),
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
        let snapshot = self
            .runtime
            .capture_snapshot()
            .map_err(|error| live_error("capture snapshot", error))?;
        let aux = encode_aux(
            self.seed,
            self.next_job_id,
            &self.dividend_fault_template,
            &self.jobs,
        )?;
        let aux_hash = digest_parts(FINANCING_AUX_HASH_DOMAIN, &[&aux]);
        let snapshot_hash = snapshot.state_hash();
        if !is_sha256_hex(snapshot_hash) {
            return Err(state_error("live snapshot state hash is not SHA-256"));
        }
        let domain_hash = digest_parts(
            FINANCING_STATE_HASH_DOMAIN,
            &[snapshot_hash.as_bytes(), aux_hash.as_bytes()],
        );
        self.snapshot = snapshot;
        self.domain_hash = domain_hash;
        self.encoded_state = OnceLock::new();
        Ok(())
    }

    fn encode_state_bytes(&self) -> Result<Vec<u8>, MachineError> {
        let aux = encode_aux(
            self.seed,
            self.next_job_id,
            &self.dividend_fault_template,
            &self.jobs,
        )?;
        let runtime_json = encode_live_cash_stock_snapshot(&self.snapshot)
            .map_err(|error| live_error("encode live snapshot", error))?;
        encode_state_envelope(&runtime_json, &aux, self.domain_hash)
    }

    fn apply_command(&mut self, command: &FinancingCommandV1) -> Result<(), MachineError> {
        match command {
            FinancingCommandV1::RefreshQuotes {
                sequence: _,
                clean_marks,
            } => {
                validate_clean_mark(clean_marks[0])?;
                validate_clean_mark(clean_marks[1])?;
                set_runtime_quotes(&mut self.runtime, *clean_marks)?;
            }
            FinancingCommandV1::AdvanceTick { sequence } => {
                let request_id = format!("fin-tick-{sequence}");
                advance_runtime_tick(&mut self.runtime, request_id)?;
            }
            FinancingCommandV1::AdvanceDays { sequence, days } => {
                advance_runtime_days(&mut self.runtime, *sequence, *days)?;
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
                    *sequence,
                    *account_index,
                    *instrument_index,
                    *limit_price_raw,
                    *quantity_units,
                    *leverage_half_units,
                )?;
                let _ = self
                    .runtime
                    .submit_margin_long(&command)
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
                    .submit_open_short(&command)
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
                    .submit_close_short(&command)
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
                    self.runtime.tick(),
                    self.runtime.generation_id(),
                    format!("fin-cancel-{sequence}"),
                    0,
                )
                .map_err(|error| live_error_text("build cancel command", error))?;
                let _ = self
                    .runtime
                    .cancel(&command)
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
                    .accrue_borrow_fee(account_id, &borrow_id, self.runtime.day_id())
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
                let recall_tick = i64::try_from(self.runtime.tick())
                    .map_err(|_| command_error("runtime tick exceeds i64"))?;
                let _ = self
                    .runtime
                    .recall_borrow(account_id, &borrow_id, recall_tick, *buy_in_window_ticks)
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
                        self.runtime.tick(),
                    )
                    .map_err(|error| live_error("execute buy-in", error))?;
            }
            FinancingCommandV1::QueueDividends {
                sequence: _,
                account_index,
                period_index,
                attempt_number,
            } => {
                if *attempt_number == 0 {
                    return Err(command_error(
                        "dividend wallet attempt number must be positive",
                    ));
                }
                let account_id = account_id(*account_index)?;
                let period_key = format!("dividend-period-{period_index:016x}");
                let candidates = build_monthly_dividend_candidates(
                    &self.snapshot,
                    account_id,
                    &period_key,
                    *attempt_number,
                )?;
                for (spec, candidate) in candidates {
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
) -> Result<LiveCashStockRuntimeV1, MachineError> {
    let mut quotes = Vec::with_capacity(INSTRUMENT_COUNT);
    for (index, instrument_id) in crate::domain::DOMAIN_INSTRUMENT_IDS
        .iter()
        .copied()
        .enumerate()
    {
        let clean_mark = config
            .base_clean_marks
            .get(index)
            .copied()
            .ok_or_else(|| config_error("base clean mark slot is missing"))?;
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
    let live_config = LiveCashStockConfigV1::new(
        config.generation_id,
        config.initial_day,
        config.tick,
        config.ticks_per_day,
        config.max_active_orders,
        config.reservation_policy.clone(),
        quotes,
        accounts,
    )
    .map_err(|error| config_error(error.to_string()))?;
    LiveCashStockRuntimeV1::initialize(live_config).map_err(|error| config_error(error.to_string()))
}

fn make_quote(
    instrument_id: &str,
    generation_id: GenerationId,
    day_id: u64,
    tick: u64,
    daily_consumed: u64,
    clean_mark: i64,
) -> Result<LiquiditySnapshot, MachineError> {
    validate_clean_mark(clean_mark)?;
    let bid_raw = clean_mark
        .checked_sub(QUOTE_HALF_SPREAD_RAW)
        .ok_or_else(|| config_error("quote bid underflow"))?;
    let ask_raw = clean_mark
        .checked_add(QUOTE_HALF_SPREAD_RAW)
        .ok_or_else(|| config_error("quote ask overflow"))?;
    let consumed =
        i64::try_from(daily_consumed).map_err(|_| config_error("daily consumed exceeds i64"))?;
    let seed_label = format!("{instrument_id}:{generation_id}:{day_id}:{tick}");
    let impact_hash = digest_parts(
        b"SXB_SIM_FINANCING_IMPACT_HASH_V1",
        &[seed_label.as_bytes()],
    )
    .to_hex();
    let base_hash =
        digest_parts(b"SXB_SIM_FINANCING_BASE_HASH_V1", &[seed_label.as_bytes()]).to_hex();
    let liquidity_hash = digest_parts(
        b"SXB_SIM_FINANCING_LIQUIDITY_HASH_V1",
        &[instrument_id.as_bytes()],
    )
    .to_hex();
    let open_hash = digest_parts(
        b"SXB_SIM_FINANCING_OPEN_HASH_V1",
        &[instrument_id.as_bytes()],
    )
    .to_hex();
    let liquidity_input_hash = digest_parts(
        b"SXB_SIM_FINANCING_LIQUIDITY_INPUT_HASH_V1",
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
        Price::from_raw(clean_mark).map_err(|error| config_error(error.to_string()))?,
        Price::from_raw(bid_raw).map_err(|error| config_error(error.to_string()))?,
        Price::from_raw(ask_raw).map_err(|error| config_error(error.to_string()))?,
        RateBps::from_minor_units(10).map_err(|error| config_error(error.to_string()))?,
        RateBps::from_minor_units(10).map_err(|error| config_error(error.to_string()))?,
        Quantity::from_units(1).map_err(|error| config_error(error.to_string()))?,
        Quantity::from_units(SIM_DAILY_BUDGET_UNITS)
            .map_err(|error| config_error(error.to_string()))?,
        Quantity::from_units(SIM_TICK_BUDGET_UNITS)
            .map_err(|error| config_error(error.to_string()))?,
        Quantity::from_units(SIM_DAILY_BUDGET_UNITS)
            .map_err(|error| config_error(error.to_string()))?,
        Quantity::from_units(consumed).map_err(|error| config_error(error.to_string()))?,
        RateBps::from_minor_units(0).map_err(|error| config_error(error.to_string()))?,
        RateBps::from_minor_units(1_000_000).map_err(|error| config_error(error.to_string()))?,
        RateBps::from_minor_units(1_000_000).map_err(|error| config_error(error.to_string()))?,
        RateBps::from_minor_units(0).map_err(|error| config_error(error.to_string()))?,
        RateBps::from_minor_units(1_000_000).map_err(|error| config_error(error.to_string()))?,
        1,
        impact_hash,
        1,
        liquidity_hash,
        base_hash,
        "financing-sim-open".to_owned(),
        open_hash,
        "financing-sim-liquidity".to_owned(),
        liquidity_input_hash,
        1,
    )
    .map_err(|error| config_error(error.to_string()))
}

fn set_runtime_quotes(
    runtime: &mut LiveCashStockRuntimeV1,
    clean_marks: [i64; INSTRUMENT_COUNT],
) -> Result<(), MachineError> {
    let day_id = runtime.day_id();
    let local_tick = runtime.local_tick();
    let generation_id = runtime.generation_id();
    let mut quotes = Vec::with_capacity(INSTRUMENT_COUNT);
    for (index, instrument_id) in crate::domain::DOMAIN_INSTRUMENT_IDS
        .iter()
        .copied()
        .enumerate()
    {
        let consumed = runtime
            .day_consumed()
            .get(instrument_id)
            .copied()
            .unwrap_or(0);
        let mark = clean_marks
            .get(index)
            .copied()
            .ok_or_else(|| config_error("quote clean mark slot is missing"))?;
        quotes.push(make_quote(
            instrument_id,
            generation_id,
            day_id,
            local_tick,
            consumed,
            mark,
        )?);
    }
    runtime
        .set_quotes(quotes)
        .map_err(|error| live_error("set quotes", error))
}

fn quotes_match_runtime_clock(runtime: &LiveCashStockRuntimeV1) -> Result<bool, MachineError> {
    let day_id = runtime.day_id();
    let local_tick = runtime.local_tick();
    for instrument_id in crate::domain::DOMAIN_INSTRUMENT_IDS {
        let quote = runtime
            .quotes()
            .get(instrument_id)
            .ok_or_else(|| state_error("simulated quote is missing"))?;
        let expected_consumed = runtime
            .day_consumed()
            .get(instrument_id)
            .copied()
            .unwrap_or(0);
        let actual_consumed = u64::try_from(quote.daily_player_consumed().units())
            .map_err(|_| state_error("quote daily consumed is negative"))?;
        if quote.day_id() != day_id
            || quote.tick() != local_tick
            || actual_consumed != expected_consumed
        {
            return Ok(false);
        }
    }
    Ok(true)
}

fn set_generated_quotes(
    runtime: &mut LiveCashStockRuntimeV1,
    sequence: u64,
    offset: u64,
) -> Result<(), MachineError> {
    let mut clean_marks = [0_i64; INSTRUMENT_COUNT];
    for (index, instrument_id) in crate::domain::DOMAIN_INSTRUMENT_IDS
        .iter()
        .copied()
        .enumerate()
    {
        let current = runtime
            .quotes()
            .get(instrument_id)
            .map(|quote| quote.clean_mark().raw())
            .ok_or_else(|| state_error("simulated quote is missing"))?;
        let mark = batch_clean_mark(current, sequence, offset, index)?;
        if let Some(slot) = clean_marks.get_mut(index) {
            *slot = mark;
        }
    }
    set_runtime_quotes(runtime, clean_marks)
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

fn advance_runtime_tick(
    runtime: &mut LiveCashStockRuntimeV1,
    request_id: String,
) -> Result<(), MachineError> {
    let command = LiveTickAdvanceCommandV1::new(request_id)
        .map_err(|error| live_error_text("build tick", error))?;
    let _ = runtime
        .advance_tick(&command)
        .map_err(|error| live_error("advance tick", error))?;
    Ok(())
}

fn advance_runtime_days(
    runtime: &mut LiveCashStockRuntimeV1,
    sequence: u64,
    days: u16,
) -> Result<(), MachineError> {
    if days == 0 || days > MAX_BATCH_DAYS {
        return Err(command_error(
            "advance-days batch must be between one and 64 days",
        ));
    }
    let starting_tick = runtime.tick();
    let first_key = advance_request_id(sequence, days, starting_tick);
    let snapshot = runtime
        .capture_snapshot()
        .map_err(|error| live_error("inspect tick receipts", error))?;
    if snapshot.tick_receipts().contains_key(&first_key) {
        return Ok(());
    }
    let ticks_per_day = u64::from(runtime.ticks_per_day());
    let mut tick_step = 0_u64;
    for _day in 0..days {
        for _tick in 0..ticks_per_day {
            if !quotes_match_runtime_clock(runtime)? {
                set_generated_quotes(runtime, sequence, tick_step)?;
            }
            let from_tick = runtime.tick();
            let request_id = format!("fin-batch-{sequence}-{days}-{from_tick}");
            advance_runtime_tick(runtime, request_id)?;
            tick_step = tick_step
                .checked_add(1)
                .ok_or_else(|| state_error("advance tick step overflow"))?;
        }
    }
    if !quotes_match_runtime_clock(runtime)? {
        set_generated_quotes(runtime, sequence, tick_step)?;
    }
    Ok(())
}

fn advance_request_id(sequence: u64, days: u16, starting_tick: u64) -> String {
    format!("fin-batch-{sequence}-{days}-{starting_tick}")
}

fn margin_long_command(
    runtime: &LiveCashStockRuntimeV1,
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
        runtime.tick(),
        0,
        None,
        leverage,
    )
    .map_err(|error| command_error(error.to_string()))
}

#[allow(clippy::too_many_arguments)]
fn short_order_command(
    runtime: &LiveCashStockRuntimeV1,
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
        runtime.tick(),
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

fn build_monthly_dividend_candidates(
    snapshot: &LiveCashStockSnapshotV1,
    account_id: &str,
    period_key: &str,
    attempt_number: u32,
) -> Result<Vec<(DividendJobSpecV1, WalletEffectCandidateV1)>, MachineError> {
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
        return Ok(Vec::new());
    }
    let mut positions = Vec::with_capacity(signed_positions.len());
    let mut marks = Vec::with_capacity(signed_positions.len());
    for (instrument_id, signed_units) in &signed_positions {
        let quote = snapshot
            .quotes()
            .get(instrument_id)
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
    let projection =
        project_monthly_dividend_income(&positions, &marks, DEFAULT_MONTHLY_DIVIDEND_YIELD_PPM)
            .map_err(|error| {
                state_error(format!(
                    "monthly dividend projection failed: {}",
                    error.diagnostic_code()
                ))
            })?;
    let frozen = freeze_monthly_dividend_wallet_candidates(
        &projection,
        period_key,
        account_id,
        attempt_number,
    )
    .map_err(|error| {
        state_error(format!(
            "monthly dividend wallet freeze failed: {}",
            error.diagnostic_code()
        ))
    })?;
    let mut mapped = Vec::with_capacity(frozen.len());
    for line in &projection.lines {
        let direction = if line.payable {
            WalletEffectDirectionV1::DebitWallet
        } else {
            WalletEffectDirectionV1::CreditWallet
        };
        let source = WalletEffectCandidateSourceV1::MonthlyReportDividend {
            period_key: period_key.to_owned(),
            instrument_id: line.instrument_id.clone(),
            account_id: account_id.to_owned(),
            direction,
            amount: Money::from_minor_units(line.amount_minor_units),
            attempt_number,
        };
        let candidate = source
            .into_request()
            .map_err(|error| wallet_error("map monthly dividend source", error))?
            .freeze()
            .map_err(|error| wallet_error("map monthly dividend candidate", error))?;
        if !frozen.iter().any(|item| item == &candidate) {
            return Err(state_error(
                "frozen monthly dividend batch omitted a projected line",
            ));
        }
        let spec = DividendJobSpecV1 {
            period_key: period_key.to_owned(),
            account_id: account_id.to_owned(),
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
    runtime_json: &str,
    aux: &[u8],
    domain_hash: HashDigest,
) -> Result<Vec<u8>, MachineError> {
    let runtime_len = u32::try_from(runtime_json.len())
        .map_err(|_| state_error("runtime snapshot length exceeds u32"))?;
    let aux_len =
        u32::try_from(aux.len()).map_err(|_| state_error("aux state length exceeds u32"))?;
    let expected_capacity = 1_usize
        .checked_add(4)
        .and_then(|value| value.checked_add(runtime_json.len()))
        .and_then(|value| value.checked_add(4))
        .and_then(|value| value.checked_add(aux.len()))
        .and_then(|value| value.checked_add(32))
        .ok_or_else(|| state_error("state envelope length overflow"))?;
    let mut output = Vec::with_capacity(expected_capacity);
    output.push(FINANCING_STATE_VERSION);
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
    let snapshot = decode_live_cash_stock_snapshot(runtime_json)
        .map_err(|error| state_error(format!("runtime snapshot decode failed: {error}")))?;
    let runtime = LiveCashStockRuntimeV1::restore(snapshot.clone())
        .map_err(|error| state_error(format!("live runtime restore failed: {error}")))?;
    let (seed, next_job_id, fault_template, jobs) = decode_aux(aux_bytes)?;
    let mut state = FinancingDomainState {
        seed,
        runtime,
        snapshot,
        next_job_id,
        jobs,
        dividend_fault_template: fault_template,
        domain_hash: HashDigest::ZERO,
        encoded_state: OnceLock::new(),
    };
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
    Ok(output)
}

type DecodedAux = (
    Seed,
    u64,
    Vec<DividendWalletFaultDirectiveV1>,
    BTreeMap<u64, DividendJobRecordV1>,
);

fn decode_aux(bytes: &[u8]) -> Result<DecodedAux, MachineError> {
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
    Ok((seed, next_job_id, fault_template, jobs))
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

fn validate_clean_mark(value: i64) -> Result<(), MachineError> {
    if !(MIN_SIM_PRICE_RAW..=MAX_SIM_PRICE_RAW).contains(&value) {
        return Err(command_error(
            "clean mark price is outside the simulation range",
        ));
    }
    Ok(())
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
