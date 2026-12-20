//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/error.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   定义仿真基础设施的显式失败类型，区分配置错误、序列耗尽、故障注入、oracle 拒绝和日志损坏。
//!
//! 边界与不变量：
//!   所有失败都通过返回值传播，不依赖 panic；损坏日志必须 fail closed，不能猜测缺失状态。
//!
//! 最近修改：2026-12-20 07:34:11 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::fault::FaultPoint;
use crate::oracle::OracleViolation;
use std::error::Error;
use std::fmt::{Display, Formatter};

/// 被仿真状态机返回的确定性转换或编码失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MachineError {
    code: &'static str,
    detail: String,
}

impl MachineError {
    /// 构造一个带稳定错误码和诊断文本的失败。
    #[must_use]
    pub fn new(code: &'static str, detail: impl Into<String>) -> Self {
        Self {
            code,
            detail: detail.into(),
        }
    }

    /// 返回稳定错误码。
    #[must_use]
    pub const fn code(&self) -> &'static str {
        self.code
    }

    /// 返回诊断文本。
    #[must_use]
    pub fn detail(&self) -> &str {
        &self.detail
    }
}

impl Display for MachineError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.code, self.detail)
    }
}

impl Error for MachineError {}

/// 仿真基础设施对外返回的统一错误。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum SimError {
    /// 构造参数或边界配置无效。
    InvalidConfiguration(&'static str),
    /// 单调序列已经耗尽，不能静默回绕。
    SequenceExhausted(&'static str),
    /// 受控时钟推进将越过 `u64` 上界。
    ClockOverflow,
    /// 受控时钟不接受向过去回退。
    ClockRegression {
        /// 当前逻辑时间。
        current: u64,
        /// 请求的目标逻辑时间。
        target: u64,
    },
    /// 仿真步号已经耗尽。
    StepOverflow,
    /// 有界随机数上界为零。
    InvalidBound(u64),
    /// 数值范围换算失败。
    ArithmeticOverflow(&'static str),
    /// 同一仿真步和检查点被重复登记。
    DuplicateFaultDirective {
        /// 故障所属的仿真步。
        step: u64,
        /// 重复的故障检查点。
        point: FaultPoint,
    },
    /// 已命中的故障检查点，调用方必须恢复模拟器后才能继续。
    FaultTriggered {
        /// 故障所属的仿真步。
        step: u64,
        /// 命中的故障检查点。
        point: FaultPoint,
    },
    /// 模拟器处于崩溃状态，必须先执行恢复。
    SimulatorCrashed,
    /// 模拟器未处于崩溃状态，不能执行崩溃恢复。
    NotCrashed,
    /// 仿真状态机转换、编码或解码失败。
    Machine(MachineError),
    /// 独立 oracle 拒绝当前状态或转换。
    Oracle(OracleViolation),
    /// 持久化快照缺失、截断、校验失败或内部引用不一致。
    SnapshotCorrupt {
        /// 具体失败原因。
        reason: String,
    },
    /// 持久化日志记录被截断、篡改或与链式引用不一致。
    JournalCorrupt {
        /// 解析到或期望的仿真步。
        step: u64,
        /// 具体失败原因。
        reason: String,
    },
}

impl Display for SimError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::InvalidConfiguration(reason) => {
                write!(formatter, "invalid simulation configuration: {reason}")
            }
            Self::SequenceExhausted(source) => {
                write!(formatter, "{source} sequence exhausted")
            }
            Self::ClockOverflow => formatter.write_str("logical clock overflow"),
            Self::ClockRegression { current, target } => {
                write!(
                    formatter,
                    "logical clock cannot move from {current} back to {target}"
                )
            }
            Self::StepOverflow => formatter.write_str("simulation step overflow"),
            Self::InvalidBound(bound) => write!(formatter, "invalid random bound {bound}"),
            Self::ArithmeticOverflow(source) => {
                write!(formatter, "arithmetic overflow in {source}")
            }
            Self::DuplicateFaultDirective { step, point } => {
                write!(formatter, "duplicate fault {point:?} at step {step}")
            }
            Self::FaultTriggered { step, point } => {
                write!(formatter, "fault {point:?} triggered at step {step}")
            }
            Self::SimulatorCrashed => formatter.write_str("simulator is crashed and must recover"),
            Self::NotCrashed => formatter.write_str("simulator is not crashed"),
            Self::Machine(error) => write!(formatter, "state machine failed: {error}"),
            Self::Oracle(violation) => write!(formatter, "oracle rejected: {violation}"),
            Self::SnapshotCorrupt { reason } => {
                write!(formatter, "snapshot is corrupt: {reason}")
            }
            Self::JournalCorrupt { step, reason } => {
                write!(formatter, "journal at step {step} is corrupt: {reason}")
            }
        }
    }
}

impl Error for SimError {
    fn source(&self) -> Option<&(dyn Error + 'static)> {
        match self {
            Self::Machine(error) => Some(error),
            Self::Oracle(error) => Some(error),
            _ => None,
        }
    }
}

impl From<MachineError> for SimError {
    fn from(value: MachineError) -> Self {
        Self::Machine(value)
    }
}

impl From<OracleViolation> for SimError {
    fn from(value: OracleViolation) -> Self {
        Self::Oracle(value)
    }
}
