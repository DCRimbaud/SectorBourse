//! 流动性快照、日状态和冲击状态组成的成交前后不可变市场状态。
//!
//! 组合要求收盘标记、标的、日、generation、可执行价格、冲击版本和冲击哈希在三个子值间一致。
//! 可执行价格显式提供，或按明确规则使用 clean mark；生命周期和可用性枚举必须保持冻结持久化
//! 名称。
//!
//! 本模块不生成报价、不排序市场历史、不写成交 journal、不持久化，也不访问 UI 或游戏 API。
//! 暂存成交和重建路径必须用同一组合校验证明前后状态边界。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00

use super::{
    ImpactState, LiquidityDayState, LiquiditySnapshot, MarketError, MarketErrorCode,
    ParticipantMarketContextV1,
};
use std::sync::Arc;
use sxb_types::Price;

/// 标的的长期生命周期状态。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum InstrumentStatus {
    /// 标的正常活动。
    Active,
    /// 标的临时暂停。
    Suspended,
    /// 标的等待退市。
    DelistPending,
    /// 标的等待终止。
    TerminationPending,
    /// 标的已经结算。
    Settled,
    /// 仅可读取的旧版价格契约状态。
    LegacyPriceContract,
}

impl InstrumentStatus {
    /// 返回持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Active => "ACTIVE",
            Self::Suspended => "SUSPENDED",
            Self::DelistPending => "DELIST_PENDING",
            Self::TerminationPending => "TERMINATION_PENDING",
            Self::Settled => "SETTLED",
            Self::LegacyPriceContract => "LEGACY_PRICE_CONTRACT",
        }
    }

    /// 解析一个精确持久化名称。
    #[must_use]
    pub fn from_persisted_name(value: &str) -> Option<Self> {
        match value {
            "ACTIVE" => Some(Self::Active),
            "SUSPENDED" => Some(Self::Suspended),
            "DELIST_PENDING" => Some(Self::DelistPending),
            "TERMINATION_PENDING" => Some(Self::TerminationPending),
            "SETTLED" => Some(Self::Settled),
            "LEGACY_PRICE_CONTRACT" => Some(Self::LegacyPriceContract),
            _ => None,
        }
    }
}

/// 执行可用性用于当前市场 tick。
#[derive(Clone, Copy, Debug, Eq, Hash, Ord, PartialEq, PartialOrd)]
pub enum InstrumentAvailability {
    /// 正常交易是 可用。
    Tradable,
    /// 仅 risk-reducing 执行是可用。
    RiskReductionOnly,
    /// 执行是 halted 用于当前 tick。
    Halted,
    /// 当前 session 或执行条目 point 是关闭。
    Closed,
}

impl InstrumentAvailability {
    /// 返回持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Tradable => "TRADABLE",
            Self::RiskReductionOnly => "RISK_REDUCTION_ONLY",
            Self::Halted => "HALTED",
            Self::Closed => "CLOSED",
        }
    }

    /// 解析一个精确持久化名称。
    #[must_use]
    pub fn from_persisted_name(value: &str) -> Option<Self> {
        match value {
            "TRADABLE" => Some(Self::Tradable),
            "RISK_REDUCTION_ONLY" => Some(Self::RiskReductionOnly),
            "HALTED" => Some(Self::Halted),
            "CLOSED" => Some(Self::Closed),
            _ => None,
        }
    }
}

/// 不可变复合的 three 市场 states participating 在暂存成交。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FillStagedCommitMarketStateV1 {
    snapshot: LiquiditySnapshot,
    day_state: LiquidityDayState,
    impact_state: ImpactState,
    instrument_status: InstrumentStatus,
    availability: InstrumentAvailability,
    executable_price: Price,
    participant_context: Option<Arc<ParticipantMarketContextV1>>,
}

impl FillStagedCommitMarketStateV1 {
    /// 创建正常活动/tradable 复合使用快照 clean 标记。
    pub fn new(
        snapshot: LiquiditySnapshot,
        day_state: LiquidityDayState,
        impact_state: ImpactState,
    ) -> Result<Self, MarketError> {
        let executable_price = snapshot.clean_mark();
        Self::with_execution(
            snapshot,
            day_state,
            impact_state,
            InstrumentStatus::Active,
            InstrumentAvailability::Tradable,
            executable_price,
        )
    }

    /// 创建一个复合带有显式状态, 可用性, 且可执行价格。
    pub fn with_execution(
        snapshot: LiquiditySnapshot,
        day_state: LiquidityDayState,
        impact_state: ImpactState,
        instrument_status: InstrumentStatus,
        availability: InstrumentAvailability,
        executable_price: Price,
    ) -> Result<Self, MarketError> {
        if snapshot.instrument_id() != day_state.instrument_id()
            || snapshot.instrument_id() != impact_state.instrument_id()
            || snapshot.day_id() != day_state.day_id()
            || snapshot.generation_id() != day_state.generation_id()
            || snapshot.impact_state_hash() != impact_state.impact_state_hash()
            || snapshot.impact_state_version() != impact_state.state_version()
        {
            return Err(MarketError::new(
                MarketErrorCode::InvalidState,
                "market-state composite identities disagree",
            ));
        }
        Ok(Self {
            snapshot,
            day_state,
            impact_state,
            instrument_status,
            availability,
            executable_price,
            participant_context: None,
        })
    }

    /// 绑定可选参与者上下文，并校验其与当前流动性快照逐字段闭合。
    pub fn with_participant_context(
        mut self,
        participant_context: Option<ParticipantMarketContextV1>,
    ) -> Result<Self, MarketError> {
        if let Some(context) = participant_context.as_ref() {
            context
                .validate_snapshot_binding(
                    self.snapshot.instrument_id(),
                    self.snapshot.day_id(),
                    self.snapshot.generation_id(),
                    self.snapshot.participant_open_input_id(),
                    self.snapshot.participant_open_input_hash(),
                )
                .map_err(|error| {
                    MarketError::new(
                        MarketErrorCode::InvalidState,
                        format!("participant context binding is invalid: {error}"),
                    )
                })?;
        }
        self.participant_context = participant_context.map(Arc::new);
        Ok(self)
    }

    /// 返回最终流动性快照。
    #[must_use]
    pub const fn snapshot(&self) -> &LiquiditySnapshot {
        &self.snapshot
    }

    /// 返回每日流动性状态。
    #[must_use]
    pub const fn day_state(&self) -> &LiquidityDayState {
        &self.day_state
    }

    /// 返回冲击状态。
    #[must_use]
    pub const fn impact_state(&self) -> &ImpactState {
        &self.impact_state
    }

    /// 返回标的状态状态。
    #[must_use]
    pub const fn instrument_status(&self) -> InstrumentStatus {
        self.instrument_status
    }

    /// 返回执行可用性。
    #[must_use]
    pub const fn availability(&self) -> InstrumentAvailability {
        self.availability
    }

    /// 返回已提交可执行价格。
    #[must_use]
    pub const fn executable_price(&self) -> Price {
        self.executable_price
    }

    /// 返回可选的完整参与者市场上下文。
    #[must_use]
    pub fn participant_context(&self) -> Option<&ParticipantMarketContextV1> {
        self.participant_context.as_deref()
    }

    /// 返回可选参与者上下文哈希。
    #[must_use]
    pub fn participant_context_hash(&self) -> Option<&str> {
        self.participant_context
            .as_deref()
            .map(ParticipantMarketContextV1::context_hash)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::test_support::{base_impact, base_snapshot, day_state};

    #[test]
    fn composite_accepts_consistent_java_fixture_components(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let state =
            FillStagedCommitMarketStateV1::new(base_snapshot()?, day_state(2)?, base_impact()?)?;
        assert_eq!(
            state.snapshot().instrument_id(),
            state.day_state().instrument_id()
        );
        assert_eq!(
            state.snapshot().impact_state_hash(),
            state.impact_state().impact_state_hash()
        );
        assert_eq!(state.executable_price(), state.snapshot().clean_mark());
        Ok(())
    }

    #[test]
    fn composite_rejects_mismatched_day_identity() -> Result<(), Box<dyn std::error::Error>> {
        let failure = match FillStagedCommitMarketStateV1::new(
            base_snapshot()?,
            day_state(1)?,
            base_impact()?,
        ) {
            Ok(_) => return Err("mismatched composite unexpectedly accepted".into()),
            Err(failure) => failure,
        };
        assert_eq!(failure.code(), MarketErrorCode::InvalidState);
        Ok(())
    }

    #[test]
    fn persisted_status_names_round_trip() {
        for value in [
            InstrumentStatus::Active,
            InstrumentStatus::Suspended,
            InstrumentStatus::DelistPending,
            InstrumentStatus::TerminationPending,
            InstrumentStatus::Settled,
            InstrumentStatus::LegacyPriceContract,
        ] {
            assert_eq!(
                InstrumentStatus::from_persisted_name(value.persisted_name()),
                Some(value)
            );
        }
        for value in [
            InstrumentAvailability::Tradable,
            InstrumentAvailability::RiskReductionOnly,
            InstrumentAvailability::Halted,
            InstrumentAvailability::Closed,
        ] {
            assert_eq!(
                InstrumentAvailability::from_persisted_name(value.persisted_name()),
                Some(value)
            );
        }
    }
}
