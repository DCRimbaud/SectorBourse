//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-operation-context/src/error.rs
//! Crate：sxb-operation-context
//!
//! 职责：
//!   定义操作上下文校验、尝试号边界和规范编码失败的稳定错误码与诊断值。
//!
//! 边界与不变量：
//!   错误只携带静态类别和静态说明，不包含原始输入，避免把控制字符或敏感载荷写入日志。
//!
//! 最近修改：2026-12-19 21:38:16 +08:00
//! SXB-RUST-FILE-HEADER:END

use std::error::Error;
use std::fmt::{Display, Formatter};

/// 操作上下文失败的稳定类别。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum OperationContextErrorCode {
    /// OperationId 为空、超长或包含不可见 ASCII。
    InvalidOperationId,
    /// AttemptId 为空、超长或包含不可见 ASCII。
    InvalidAttemptId,
    /// IncidentId 为空、超长或包含不可见 ASCII。
    InvalidIncidentId,
    /// 来源文本不在稳定 Origin 表中。
    InvalidOrigin,
    /// 逻辑操作键为空、超长或包含不可见 ASCII。
    InvalidLogicalKey,
    /// incident 失败码为空、超长或包含不可见 ASCII。
    InvalidFailureCode,
    /// 尝试号为零，无法表示首次或后续尝试。
    InvalidAttemptNumber,
    /// 当前尝试号已是 u32 最大值，不能继续递增。
    AttemptNumberOverflow,
    /// 已校验字段在规范编码阶段意外失败。
    CanonicalEncoding,
}

impl OperationContextErrorCode {
    /// 全部稳定错误类别，供协议映射与穷举审计使用。
    pub const ALL: [Self; 9] = [
        Self::InvalidOperationId,
        Self::InvalidAttemptId,
        Self::InvalidIncidentId,
        Self::InvalidOrigin,
        Self::InvalidLogicalKey,
        Self::InvalidFailureCode,
        Self::InvalidAttemptNumber,
        Self::AttemptNumberOverflow,
        Self::CanonicalEncoding,
    ];

    /// 返回跨边界稳定的 SXB 诊断码。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::InvalidOperationId => "SXB-OPERATION-CONTEXT-OPERATION-ID",
            Self::InvalidAttemptId => "SXB-OPERATION-CONTEXT-ATTEMPT-ID",
            Self::InvalidIncidentId => "SXB-OPERATION-CONTEXT-INCIDENT-ID",
            Self::InvalidOrigin => "SXB-OPERATION-CONTEXT-ORIGIN",
            Self::InvalidLogicalKey => "SXB-OPERATION-CONTEXT-LOGICAL-KEY",
            Self::InvalidFailureCode => "SXB-OPERATION-CONTEXT-FAILURE-CODE",
            Self::InvalidAttemptNumber => "SXB-OPERATION-CONTEXT-ATTEMPT-NUMBER",
            Self::AttemptNumberOverflow => "SXB-OPERATION-CONTEXT-ATTEMPT-OVERFLOW",
            Self::CanonicalEncoding => "SXB-OPERATION-CONTEXT-CANONICAL",
        }
    }
}

/// 操作上下文 API 返回的稳定错误。
#[derive(Clone, Copy, Debug, Eq, Hash, PartialEq)]
pub struct OperationContextError {
    code: OperationContextErrorCode,
    detail: &'static str,
}

impl OperationContextError {
    pub(crate) const fn new(code: OperationContextErrorCode, detail: &'static str) -> Self {
        Self { code, detail }
    }

    pub(crate) const fn canonical_encoding() -> Self {
        Self::new(
            OperationContextErrorCode::CanonicalEncoding,
            "validated operation context could not be canonically encoded",
        )
    }

    /// 返回稳定错误类别。
    #[must_use]
    pub const fn code(&self) -> OperationContextErrorCode {
        self.code
    }

    /// 返回与错误类别对应的稳定 SXB 诊断码。
    #[must_use]
    pub const fn diagnostic_code(&self) -> &'static str {
        self.code.as_str()
    }

    /// 返回不含原始输入的静态说明。
    #[must_use]
    pub const fn detail(&self) -> &'static str {
        self.detail
    }
}

impl Display for OperationContextError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(formatter, "{}: {}", self.detail, self.code.as_str())
    }
}

impl Error for OperationContextError {}
