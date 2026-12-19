//! 基础领域类型共享的稳定错误值。

use std::error::Error;
use std::fmt::{Display, Formatter};

/// 基础类型校验或定点金额运算返回的失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DomainError {
    /// 字段超出文档声明的闭区间。
    OutOfRange {
        /// 稳定字段名。
        field: &'static str,
    },
    /// 受检整数运算发生溢出。
    Overflow {
        /// 稳定操作名。
        operation: &'static str,
    },
}

impl Display for DomainError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::OutOfRange { field } => {
                write!(formatter, "{field} is outside its supported range")
            }
            Self::Overflow { operation } => write!(formatter, "{operation} overflowed"),
        }
    }
}

impl Error for DomainError {}

/// 基础契约定义的统一结果类型。
pub type DomainResult<T> = Result<T, DomainError>;
