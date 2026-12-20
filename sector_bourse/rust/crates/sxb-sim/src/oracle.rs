//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-sim/src/oracle.rs
//! Crate：sxb-sim
//!
//! 职责：
//!   定义与仿真状态机实现分离的 oracle 接口，在每步提交前核对不变量和状态转换结果。
//!
//! 边界与不变量：
//!   oracle 只读取步上下文、前后状态和命令，不得修改仿真状态；拒绝时整步不得提交。
//!
//! 最近修改：2026-12-19 21:23:45 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::hash::{HashDigest, TrajectoryHash};
use crate::rng::Seed;
use std::error::Error;
use std::fmt::{Display, Formatter};

/// 单步校验时可观察的确定性上下文。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct OracleContext {
    /// 仿真固定种子。
    pub seed: Seed,
    /// 当前仿真步号。
    pub step: u64,
    /// 当前受控逻辑 tick。
    pub clock_now: u64,
    /// 当前状态摘要。
    pub state_hash: HashDigest,
    /// 当前累积轨迹摘要。
    pub trajectory_hash: TrajectoryHash,
}

/// oracle 发现的不变量或转换违例。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OracleViolation {
    code: &'static str,
    detail: String,
}

impl OracleViolation {
    /// 构造一个稳定错误码和诊断文本。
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

impl Display for OracleViolation {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.code, self.detail)
    }
}

impl Error for OracleViolation {}

/// 与状态机实现分离的行为 oracle 契约。
pub trait IndependentOracle<State, Command> {
    /// 在状态或候选状态提交前核对全局不变量。
    fn verify_invariants(
        &self,
        context: &OracleContext,
        state: &State,
    ) -> Result<(), OracleViolation>;

    /// 根据转换前状态、命令和候选状态推导并核对本步结果。
    fn verify_transition(
        &self,
        context: &OracleContext,
        before: &State,
        command: &Command,
        after: &State,
    ) -> Result<(), OracleViolation>;
}
