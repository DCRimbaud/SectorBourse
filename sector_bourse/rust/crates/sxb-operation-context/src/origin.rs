//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-operation-context/src/origin.rs
//! Crate：sxb-operation-context
//!
//! 职责：
//!   枚举所有允许产生操作上下文或写入请求的来源，并提供稳定协议文本与严格解析。
//!
//! 边界与不变量：
//!   `as_str` 输出是持久化与跨层传输的唯一稳定名称；解析区分大小写，不接受未知来源。
//!
//! 最近修改：2026-12-19 21:38:16 +08:00
//! SXB-RUST-FILE-HEADER:END

use crate::{OperationContextError, OperationContextErrorCode};
use std::str::FromStr;

/// 触发逻辑操作的显式来源。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum Origin {
    /// 玩家界面点击。
    UiClick,
    /// 游戏 tick 推进。
    Tick,
    /// 时间倍速或暂停状态变更。
    TimeRateChange,
    /// 保存动作。
    Save,
    /// 读档动作。
    Load,
    /// 重启动作。
    Restart,
    /// 月报处理。
    MonthlyReport,
    /// 外部经济或市场观察。
    Observer,
    /// 钱包副作用。
    Wallet,
    /// 分红处理。
    Dividend,
    /// 费用处理。
    Fee,
    /// 结算处理。
    Settlement,
}

impl Origin {
    /// 全部稳定来源，顺序与协议名称表一致。
    pub const ALL: [Self; 12] = [
        Self::UiClick,
        Self::Tick,
        Self::TimeRateChange,
        Self::Save,
        Self::Load,
        Self::Restart,
        Self::MonthlyReport,
        Self::Observer,
        Self::Wallet,
        Self::Dividend,
        Self::Fee,
        Self::Settlement,
    ];

    /// 返回稳定的大写协议名称。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::UiClick => "UI_CLICK",
            Self::Tick => "TICK",
            Self::TimeRateChange => "TIME_RATE_CHANGE",
            Self::Save => "SAVE",
            Self::Load => "LOAD",
            Self::Restart => "RESTART",
            Self::MonthlyReport => "MONTHLY_REPORT",
            Self::Observer => "OBSERVER",
            Self::Wallet => "WALLET",
            Self::Dividend => "DIVIDEND",
            Self::Fee => "FEE",
            Self::Settlement => "SETTLEMENT",
        }
    }

    /// 按稳定大写协议名称严格解析来源。
    pub fn parse(value: &str) -> Result<Self, OperationContextError> {
        match value {
            "UI_CLICK" => Ok(Self::UiClick),
            "TICK" => Ok(Self::Tick),
            "TIME_RATE_CHANGE" => Ok(Self::TimeRateChange),
            "SAVE" => Ok(Self::Save),
            "LOAD" => Ok(Self::Load),
            "RESTART" => Ok(Self::Restart),
            "MONTHLY_REPORT" => Ok(Self::MonthlyReport),
            "OBSERVER" => Ok(Self::Observer),
            "WALLET" => Ok(Self::Wallet),
            "DIVIDEND" => Ok(Self::Dividend),
            "FEE" => Ok(Self::Fee),
            "SETTLEMENT" => Ok(Self::Settlement),
            _ => Err(OperationContextError::new(
                OperationContextErrorCode::InvalidOrigin,
                "origin must be one of the stable uppercase origin names",
            )),
        }
    }
}

impl FromStr for Origin {
    type Err = OperationContextError;

    fn from_str(value: &str) -> Result<Self, Self::Err> {
        Self::parse(value)
    }
}
