//! 订单值、状态迁移和 owner 操作的稳定失败码。
//! 边界：只提供机器可读错误类别和诊断，不访问外部状态。
//! 风险：错误码重命名会破坏 Java 适配器和诊断兼容。

use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_types::DomainError;

/// 稳定且可机器读取的订单契约失败。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum OrderErrorCode {
    /// 必需标识符格式错误。
    InvalidIdentifier,
    /// SHA-256 引用是格式错误。
    InvalidHash,
    /// 策略值为负或超出范围。
    InvalidPolicy,
    /// 必需字段与所选订单类型不匹配。
    InvalidOrderShape,
    /// 命令在当前订单类型或高级条件路径上不允许。
    InvalidCommand,
    /// 游戏时间或调度观测发生回退。
    TimeRegression,
    /// 请求的或 剩余数量是 无效。
    InvalidQuantity,
    /// 不受支持成交策略曾 请求的。
    UnsupportedFillPolicy,
    /// 命令或生命周期状态在当前上下文中无效。
    InvalidStatus,
    /// 请求的订单状态迁移是 illegal。
    IllegalStatusTransition,
    /// 终态订单不可迁移或 为已观察。
    TerminalOrder,
    /// 请求的预占-状态迁移是 illegal。
    IllegalReservationTransition,
    /// 当前恢复 slice 不可 safely reconstruct 此已提交状态。
    UnsupportedRestoreState,
    /// 现金金额或利率为负，但该字段要求非负。
    NegativeValue,
    /// 版本或 序列操作溢出。
    Overflow,
}

/// 结构化订单-契约拒绝。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OrderError {
    code: OrderErrorCode,
    diagnostic: Option<String>,
}

impl OrderError {
    /// 创建一个结构化拒绝。
    #[must_use]
    pub fn new(code: OrderErrorCode, diagnostic: Option<String>) -> Self {
        Self { code, diagnostic }
    }

    /// 返回稳定错误代码。
    #[must_use]
    pub const fn code(&self) -> OrderErrorCode {
        self.code
    }

    /// 返回可选 human-readable diagnostics。
    #[must_use]
    pub fn diagnostic(&self) -> Option<&str> {
        self.diagnostic.as_deref()
    }
}

impl Display for OrderError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{:?}", self.code)?;
        if let Some(value) = &self.diagnostic {
            write!(formatter, ": {value}")?;
        }
        Ok(())
    }
}

impl Error for OrderError {}

impl From<DomainError> for OrderError {
    fn from(value: DomainError) -> Self {
        Self::new(
            OrderErrorCode::InvalidQuantity,
            Some(format!("shared domain value rejected: {value}")),
        )
    }
}

pub(crate) fn error(code: OrderErrorCode, message: &str) -> OrderError {
    OrderError::new(code, Some(message.to_owned()))
}
