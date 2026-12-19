//! 基金领域稳定失败类型。
//!
//! 错误只携带稳定类别、字段和诊断，不包含文件、UI、游戏或线程句柄。
//!
//! 最近修改：2026-12-08 23:55:00 +08:00

use std::error::Error;
use std::fmt::{Display, Formatter};

use sxb_canonical::CanonicalError;
use sxb_math::MathError;
use sxb_types::DomainError;

/// 基金领域稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum FundErrorCodeV1 {
    /// 身份、版本或文本字段不满足规范字符集与长度。
    InvalidIdentifier,
    /// 策略参数越界或相互矛盾。
    InvalidPolicy,
    /// tick、游戏日或时间顺序无效。
    InvalidTime,
    /// 官方 NAV 值或来源无效。
    InvalidNav,
    /// 当前生命周期不允许请求。
    InvalidState,
    /// 请求引用了不存在的基金、订单、快照或终止记录。
    NotFound,
    /// 相同业务身份对应不同载荷。
    Conflict,
    /// 订单在确认后小到无法形成至少一个基金份额。
    OrderTooSmall,
    /// 规范化状态超过允许规模。
    LimitExceeded,
    /// 外部账本尚未提交而请求提前标记结算完成。
    LedgerNotCommitted,
    /// 整数运算或定点换算溢出。
    ArithmeticOverflow,
    /// 规范编码失败。
    CanonicalEncoding,
    /// JSON 解码失败或输入不是规范形式。
    NonCanonicalJson,
    /// 持久化外层版本不受当前实现支持。
    UnsupportedVersion,
}

/// 基金领域稳定失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FundError {
    code: FundErrorCodeV1,
    field: &'static str,
    diagnostic: String,
}

impl FundError {
    /// 创建领域错误。
    pub(crate) fn new(
        code: FundErrorCodeV1,
        field: &'static str,
        diagnostic: impl Into<String>,
    ) -> Self {
        Self {
            code,
            field,
            diagnostic: diagnostic.into(),
        }
    }

    /// 返回稳定失败类别。
    #[must_use]
    pub const fn code(&self) -> FundErrorCodeV1 {
        self.code
    }

    /// 返回稳定字段名。
    #[must_use]
    pub const fn field(&self) -> &'static str {
        self.field
    }

    /// 返回面向诊断的说明，不作为玩家文案。
    #[must_use]
    pub fn diagnostic(&self) -> &str {
        &self.diagnostic
    }
}

impl Display for FundError {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        write!(
            formatter,
            "{:?} failure at {}: {}",
            self.code, self.field, self.diagnostic
        )
    }
}

impl Error for FundError {}

impl From<DomainError> for FundError {
    fn from(error: DomainError) -> Self {
        Self::new(
            FundErrorCodeV1::ArithmeticOverflow,
            "domain",
            error.to_string(),
        )
    }
}

impl From<MathError> for FundError {
    fn from(error: MathError) -> Self {
        Self::new(
            FundErrorCodeV1::ArithmeticOverflow,
            "math",
            error.to_string(),
        )
    }
}

impl From<CanonicalError> for FundError {
    fn from(error: CanonicalError) -> Self {
        Self::new(
            FundErrorCodeV1::CanonicalEncoding,
            "canonical",
            error.to_string(),
        )
    }
}
