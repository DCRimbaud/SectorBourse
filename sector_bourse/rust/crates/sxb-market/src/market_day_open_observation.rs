//! 宿主提交给市场开日派生器的原始观察值。
//!
//! 职责：保存外部参考价、冻结策略、上游证据哈希和参与者原始字段；不承载最终报价、tick 预算、
//! 策略/曲线/参与者输入哈希或 lane 状态。Rust 应用层根据已提交时钟现场派生全部结果。

use crate::{error, DataQuality, MarketError, MarketErrorCode, ParticipantMarketContextV1};
use std::collections::BTreeMap;
use sxb_types::{Price, Quantity, RateBps, RatePpm};

/// 单只股票的原始流动性策略输入。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MarketDayOpenLiquidityPolicyV1 {
    daily_liquidity_rate: RatePpm,
    total_spread_rate: RatePpm,
    maximum_daily_volume_units: i64,
}

impl MarketDayOpenLiquidityPolicyV1 {
    /// 创建经过范围校验的流动性策略输入。
    pub fn new(
        daily_liquidity_rate: RatePpm,
        total_spread_rate: RatePpm,
        maximum_daily_volume_units: i64,
    ) -> Result<Self, MarketError> {
        if daily_liquidity_rate.ppm() <= 0 || daily_liquidity_rate.ppm() > 1_000_000 {
            return Err(error(
                MarketErrorCode::InvalidRate,
                "dailyLiquidityRate must be in (0, 1]",
            ));
        }
        if total_spread_rate.ppm() <= 0 || total_spread_rate.ppm() > 1_000_000 {
            return Err(error(
                MarketErrorCode::InvalidRate,
                "totalSpreadRate must be in (0, 1]",
            ));
        }
        if maximum_daily_volume_units <= 0 {
            return Err(error(
                MarketErrorCode::InvalidState,
                "maximumDailyVolumeUnits must be positive",
            ));
        }
        Ok(Self {
            daily_liquidity_rate,
            total_spread_rate,
            maximum_daily_volume_units,
        })
    }

    /// 返回每日换手率策略。
    #[must_use]
    pub const fn daily_liquidity_rate(self) -> RatePpm {
        self.daily_liquidity_rate
    }

    /// 返回完整价差率策略。
    #[must_use]
    pub const fn total_spread_rate(self) -> RatePpm {
        self.total_spread_rate
    }

    /// 返回每日数量上限。
    #[must_use]
    pub const fn maximum_daily_volume_units(self) -> i64 {
        self.maximum_daily_volume_units
    }
}

/// tick 分配策略的冻结输入；策略哈希和曲线由 Rust 派生。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MarketDayOpenTickPolicyV1 {
    policy_version: u64,
    tick_share_factor: RatePpm,
}

impl MarketDayOpenTickPolicyV1 {
    /// 创建经过范围校验的 tick 分配策略输入。
    pub fn new(policy_version: u64, tick_share_factor: RatePpm) -> Result<Self, MarketError> {
        if i64::try_from(policy_version).is_err() {
            return Err(error(
                MarketErrorCode::InvalidState,
                "tickAllocationPolicyVersion exceeds signed long range",
            ));
        }
        if tick_share_factor.ppm() < 0 || tick_share_factor.ppm() > 1_000_000 {
            return Err(error(
                MarketErrorCode::InvalidRate,
                "tickShareFactorPpm must be in the unit interval",
            ));
        }
        Ok(Self {
            policy_version,
            tick_share_factor,
        })
    }

    /// 返回策略版本。
    #[must_use]
    pub const fn policy_version(self) -> u64 {
        self.policy_version
    }

    /// 返回线性份额因子。
    #[must_use]
    pub const fn tick_share_factor(self) -> RatePpm {
        self.tick_share_factor
    }
}

/// 参与者开日输入的原始字段；输入哈希由 Rust 派生。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketDayOpenParticipantOpenV1 {
    /// 稳定开日输入身份。
    pub input_id: String,
    /// 上游参与者策略哈希。
    pub config_hash: String,
    /// 参与者策略版本。
    pub participant_policy_version: u64,
    /// 标的状态版本。
    pub instrument_state_version: u64,
    /// 上游参与者状态哈希。
    pub participant_state_hash: String,
    /// 可选前日摘要哈希。
    pub previous_day_summary_hash: Option<String>,
    /// 散户活动增量。
    pub retail_activity_delta_ppm: RatePpm,
    /// 机构活动增量。
    pub institution_activity_delta_ppm: RatePpm,
    /// 势力活动增量。
    pub faction_activity_delta_ppm: RatePpm,
    /// 散户参与率。
    pub retail_participation_ppm: RatePpm,
    /// 机构参与率。
    pub institution_participation_ppm: RatePpm,
    /// 势力参与率。
    pub faction_participation_ppm: RatePpm,
    /// 外部流量压力。
    pub external_flow_pressure_bps: RateBps,
    /// 关注度。
    pub attention_ppm: RatePpm,
    /// 流动性压力。
    pub liquidity_stress_ppm: RatePpm,
    /// 借券供给提示。
    pub borrow_supply_hint_units: Quantity,
    /// 输入质量。
    pub data_quality: DataQuality,
}

/// 参与者零号 tick 的原始流量字段。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketDayOpenParticipantLiquidityV1 {
    /// 零号 tick 输入身份。
    pub input_id: String,
    /// 散户流量。
    pub retail_flow_ppm: RatePpm,
    /// 机构流量。
    pub institution_flow_ppm: RatePpm,
    /// 势力流量。
    pub faction_flow_ppm: RatePpm,
    /// 散户参与率。
    pub retail_participation_ppm: RatePpm,
    /// 机构参与率。
    pub institution_participation_ppm: RatePpm,
    /// 势力参与率。
    pub faction_participation_ppm: RatePpm,
    /// 聚合流量压力。
    pub flow_pressure_bps: RateBps,
}

/// 参与者开日原始观察。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketDayOpenParticipantObservationV1 {
    /// 冲突适应状态给出的预期战争风险。
    pub expected_war_risk_bps: RateBps,
    /// 参与者流计算使用的上一流动性快照身份。
    pub previous_liquidity_snapshot_hash: String,
    /// 开日输入原始字段。
    pub open: MarketDayOpenParticipantOpenV1,
    /// 零号 tick 原始流量字段。
    pub liquidity: MarketDayOpenParticipantLiquidityV1,
    /// 可选的完整参与者上下文；有值时由应用层校验与原始字段闭合。
    pub participant_context: Option<ParticipantMarketContextV1>,
}

/// 观察到外部基本面参考的活跃 lane。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketDayOpenObservedLaneV1 {
    /// 规范标的身份。
    pub instrument_id: String,
    /// 外部基本面观察价，不是最终报价。
    pub external_reference_price: Price,
    /// 总股本数量。
    pub shares_outstanding_units: i64,
    /// 流动性策略输入。
    pub liquidity_policy: MarketDayOpenLiquidityPolicyV1,
    /// tick 分配策略输入。
    pub tick_policy: MarketDayOpenTickPolicyV1,
    /// 公司生命周期证据哈希。
    pub company_evidence_hash: String,
    /// 基本面估值证据哈希。
    pub valuation_evidence_hash: String,
    /// 参与者原始观察。
    pub participant: MarketDayOpenParticipantObservationV1,
}

/// 未观察到市场选择时保留既有价格的停牌 lane。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketDayOpenFrozenLaneV1 {
    /// 规范标的身份。
    pub instrument_id: String,
    /// 用于派生冻结日流动性的股本数量。
    pub shares_outstanding_units: i64,
    /// 冻结日流动性策略输入。
    pub liquidity_policy: MarketDayOpenLiquidityPolicyV1,
    /// tick 分配策略输入。
    pub tick_policy: MarketDayOpenTickPolicyV1,
}

/// 单个 lane 的原始日开观察。
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum MarketDayOpenLaneObservationV1 {
    /// 有新市场观察。
    Observed(Box<MarketDayOpenObservedLaneV1>),
    /// 缺少当日选择，保留既有价格并停牌。
    Frozen(MarketDayOpenFrozenLaneV1),
}

impl MarketDayOpenLaneObservationV1 {
    /// 返回 lane 的规范标的身份。
    #[must_use]
    pub fn instrument_id(&self) -> &str {
        match self {
            Self::Observed(value) => &value.instrument_id,
            Self::Frozen(value) => &value.instrument_id,
        }
    }

    /// 返回总股本数量。
    #[must_use]
    pub const fn shares_outstanding_units(&self) -> i64 {
        match self {
            Self::Observed(value) => value.shares_outstanding_units,
            Self::Frozen(value) => value.shares_outstanding_units,
        }
    }
}

/// 单个目标市场日的全部原始 lane 观察。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MarketDayOpenObservationV1 {
    day_id: u64,
    lanes: BTreeMap<String, MarketDayOpenLaneObservationV1>,
}

impl MarketDayOpenObservationV1 {
    /// 创建经过身份和基础范围校验的日开原始观察。
    pub fn new(
        day_id: u64,
        lanes: BTreeMap<String, MarketDayOpenLaneObservationV1>,
    ) -> Result<Self, MarketError> {
        if i64::try_from(day_id).is_err() {
            return Err(error(
                MarketErrorCode::InvalidState,
                "dayId exceeds signed long range",
            ));
        }
        if lanes.is_empty() {
            return Err(error(
                MarketErrorCode::InvalidState,
                "day-open observation must contain at least one lane",
            ));
        }
        for (instrument_id, lane) in &lanes {
            if instrument_id != lane.instrument_id() {
                return Err(error(
                    MarketErrorCode::InvalidState,
                    "day-open observation lane key differs from instrumentId",
                ));
            }
            if lane.shares_outstanding_units() <= 0 {
                return Err(error(
                    MarketErrorCode::InvalidState,
                    "sharesOutstandingUnits must be positive",
                ));
            }
            if let MarketDayOpenLaneObservationV1::Observed(observed) = lane {
                if observed.participant.expected_war_risk_bps.minor_units() < 0 {
                    return Err(error(
                        MarketErrorCode::InvalidRate,
                        "expectedWarRiskBps must be non-negative",
                    ));
                }
            }
        }
        Ok(Self { day_id, lanes })
    }

    /// 返回目标市场日。
    #[must_use]
    pub const fn day_id(&self) -> u64 {
        self.day_id
    }

    /// 返回按标的身份排序的原始 lane 观察。
    #[must_use]
    pub const fn lanes(&self) -> &BTreeMap<String, MarketDayOpenLaneObservationV1> {
        &self.lanes
    }

    /// 消耗观察并返回 lane 映射。
    #[must_use]
    pub fn into_lanes(self) -> BTreeMap<String, MarketDayOpenLaneObservationV1> {
        self.lanes
    }
}
