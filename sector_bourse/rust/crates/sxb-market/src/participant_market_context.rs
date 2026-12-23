//! 参与者市场上下文、规范哈希与 `SXB-PMC-1:` 持久化编解码。
//!
//! 职责：保存开盘输入、流状态、流策略、冲突适应状态和按来源哈希排序的公开信号，并派生
//! 子哈希、上下文哈希与唯一规范载荷。
//! 边界：只接受规范 Base64、大端整数、modified UTF-8、可选值和固定字段顺序；信号与损伤
//! 来源身份必须严格排序唯一。计数只受实际输入长度、剩余字节和有符号 32 位计数范围约束。
//! 失败语义：前缀、版本、截断、尾随字节、坏 Base64、UTF、范围、身份、关系、重复、哈希或
//! 非规范重编码任一不一致都拒绝，不丢字段、不宽松修复。

use crate::{DataQuality, ParticipantOpenInput};
use serde::Serialize;
use std::error::Error;
use std::fmt::{Display, Formatter};
use sxb_canonical::CanonicalWriter;
use sxb_types::{Quantity, RateBps, RatePpm};

const PREFIX: &str = "SXB-PMC-1:";
const MAGIC: i32 = 0x5342_5850;
const VERSION: i32 = 1;
const RATE_PPM_MIN: i64 = -100_000_000;
const RATE_PPM_MAX: i64 = 100_000_000;
const UNIT_INTERVAL_MAX: i64 = 1_000_000;
const RATE_BPS_MIN: i64 = -100_000_000;
const RATE_BPS_MAX: i64 = 100_000_000;
const QUANTITY_MAX: i64 = 1_000_000_000_000;
const MAX_ECONOMIC_DAYS: i32 = 30;

const FLOW_STATE_HASH_DOMAIN: &str = "PARTICIPANT_FLOW_STATE_V1";
const FLOW_POLICY_HASH_DOMAIN: &str = "PARTICIPANT_FLOW_POLICY_V1";
const PUBLIC_SIGNAL_HASH_DOMAIN: &str = "PUBLIC_MARKET_SIGNAL_V1";
const CONFLICT_STATE_HASH_DOMAIN: &str = "CONFLICT_ADAPTATION_STATE_V1";
const MARKET_CONTEXT_HASH_DOMAIN: &str = "PARTICIPANT_MARKET_CONTEXT_V1";

const BASE64_ALPHABET: &[u8; 64] =
    b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

/// 参与者市场上下文构造或编解码失败。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantMarketContextErrorV1 {
    message: String,
}

impl ParticipantMarketContextErrorV1 {
    fn new(message: impl Into<String>) -> Self {
        Self {
            message: message.into(),
        }
    }

    /// 返回稳定诊断说明。
    #[must_use]
    pub fn message(&self) -> &str {
        &self.message
    }
}

impl Display for ParticipantMarketContextErrorV1 {
    fn fmt(&self, formatter: &mut Formatter<'_>) -> std::fmt::Result {
        formatter.write_str(&self.message)
    }
}

impl Error for ParticipantMarketContextErrorV1 {}

/// 参与者开盘输入的数据质量分类。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ParticipantDataQualityV1 {
    /// 完整正常输入。
    Valid,
    /// 保守降级输入。
    Degraded,
    /// 不允许正常执行的无效输入。
    Invalid,
}

impl ParticipantDataQualityV1 {
    fn parse(value: &str) -> Result<Self, String> {
        match value {
            "VALID" => Ok(Self::Valid),
            "DEGRADED" => Ok(Self::Degraded),
            "INVALID" => Ok(Self::Invalid),
            _ => Err("participant open dataQuality is invalid".to_owned()),
        }
    }

    /// 返回精确的持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::Valid => "VALID",
            Self::Degraded => "DEGRADED",
            Self::Invalid => "INVALID",
        }
    }

    const fn into_current(self) -> DataQuality {
        match self {
            Self::Valid => DataQuality::Valid,
            Self::Degraded => DataQuality::Degraded,
            Self::Invalid => DataQuality::Invalid,
        }
    }
}

/// 参与者上下文中的冻结开盘输入。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ParticipantMarketOpenInputV1 {
    /// 固定 schema 版本。
    pub schema_version: u32,
    /// 稳定输入身份。
    pub input_id: String,
    /// 标的身份。
    pub instrument_id: String,
    /// 标的规格哈希。
    pub instrument_spec_hash: String,
    /// 游戏日。
    pub day_id: u64,
    /// 十位数字 generation。
    pub generation_id: String,
    /// 调用方确定性种子。
    pub seed: i64,
    /// 配置哈希。
    pub config_hash: String,
    /// 参与者策略版本。
    pub participant_policy_version: u64,
    /// 标的物状态版本。
    pub instrument_state_version: u64,
    /// 参与者状态哈希。
    pub participant_state_hash: String,
    /// 可选前一日汇总哈希。
    pub previous_day_summary_hash: Option<String>,
    /// 开盘市场基准快照哈希。
    pub market_open_base_snapshot_hash: String,
    /// 固定规范编码版本。
    pub canonical_encoding_version: u32,
    /// 散户活动增量，单位 ppm。
    pub retail_activity_delta_ppm: i64,
    /// 机构活动增量，单位 ppm。
    pub institution_activity_delta_ppm: i64,
    /// 势力活动增量，单位 ppm。
    pub faction_activity_delta_ppm: i64,
    /// 散户参与度，单位 ppm。
    pub retail_participation_ppm: i64,
    /// 机构参与度，单位 ppm。
    pub institution_participation_ppm: i64,
    /// 势力参与度，单位 ppm。
    pub faction_participation_ppm: i64,
    /// 外部资金流压力，单位 bps 原始单位。
    pub external_flow_pressure_bps: i64,
    /// 关注度，单位 ppm。
    pub attention_ppm: i64,
    /// 流动性压力，单位 ppm。
    pub liquidity_stress_ppm: i64,
    /// 借券供给提示数量。
    pub borrow_supply_hint_units: i64,
    /// 输入质量分类。
    pub data_quality: ParticipantDataQualityV1,
    /// 由开盘输入字段重新派生的规范哈希。
    pub input_hash: String,
}

impl ParticipantMarketOpenInputV1 {
    /// 从当前市场开盘输入建立上下文快照。
    pub fn from_current(
        value: &ParticipantOpenInput,
    ) -> Result<Self, ParticipantMarketContextErrorV1> {
        ParticipantMarketContextV1::open_input_from_current(value)
    }

    /// 重新计算开盘输入的规范哈希。
    pub fn recompute_hash(&self) -> Result<String, ParticipantMarketContextErrorV1> {
        Ok(build_current_open_input(self)?.input_hash().to_owned())
    }
}

/// 参与者流状态。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ParticipantFlowStateV1 {
    /// 固定 schema 版本。
    pub schema_version: u32,
    /// 固定规范编码版本。
    pub canonical_encoding_version: u32,
    /// 标的身份。
    pub instrument_id: String,
    /// 游戏日。
    pub day_id: u64,
    /// 状态版本。
    pub state_version: u64,
    /// 参与者模型身份。
    pub participant_model_version: String,
    /// 来源 generation。
    pub source_generation: String,
    /// 散户关注度。
    pub retail_attention_ppm: i64,
    /// 散户情绪。
    pub retail_sentiment_ppm: i64,
    /// 机构估值缺口。
    pub institution_valuation_gap_ppm: i64,
    /// 机构目标敞口。
    pub institution_target_exposure_ppm: i64,
    /// 机构再平衡速率。
    pub institution_rebalance_rate_ppm: i64,
    /// 势力策略活动上限。
    pub faction_budget_units: i64,
    /// 势力战略目标。
    pub faction_strategic_target_ppm: i64,
    /// 势力战略压力。
    pub faction_strategic_pressure_bps: i64,
    /// 外部储蓄率。
    pub external_savings_rate_ppm: i64,
    /// 外部提现率。
    pub external_withdrawal_rate_ppm: i64,
    /// 最后应用的策略哈希。
    pub last_policy_hash: String,
    /// 由状态字段重新派生的规范哈希。
    pub state_hash: String,
}

impl ParticipantFlowStateV1 {
    /// 重新计算流状态的规范哈希。
    pub fn recompute_hash(&self) -> Result<String, ParticipantMarketContextErrorV1> {
        compute_flow_state_hash(self).map_err(ParticipantMarketContextErrorV1::new)
    }
}

/// 参与者流策略。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ParticipantFlowPolicyV1 {
    /// 固定 schema 版本。
    pub schema_version: u32,
    /// 固定规范编码版本。
    pub canonical_encoding_version: u32,
    /// 策略版本。
    pub participant_policy_version: u64,
    /// 模型身份。
    pub model_version: String,
    /// 散户情绪权重。
    pub retail_sentiment_weight_ppm: i64,
    /// 机构再平衡权重。
    pub institution_rebalance_weight_ppm: i64,
    /// 势力激活权重。
    pub faction_activation_weight_ppm: i64,
    /// 散户压力权重。
    pub retail_pressure_weight_bps: i64,
    /// 机构压力权重。
    pub institution_pressure_weight_bps: i64,
    /// 势力压力权重。
    pub faction_pressure_weight_bps: i64,
    /// 绝对压力上限。
    pub pressure_cap_bps: i64,
    /// 基础流动性压力。
    pub base_liquidity_stress_ppm: i64,
    /// 散户流动性压力权重。
    pub retail_stress_weight_ppm: i64,
    /// 机构流动性压力权重。
    pub institution_stress_weight_ppm: i64,
    /// 势力流动性压力权重。
    pub faction_stress_weight_ppm: i64,
    /// 流动性压力上限。
    pub stress_cap_ppm: i64,
    /// 机构再平衡速率上限。
    pub institution_rebalance_rate_cap_ppm: i64,
    /// 势力策略活动上限。
    pub faction_budget_cap_units: i64,
    /// 次日外部资金流影响。
    pub external_flow_influence_ppm: i64,
    /// 由策略字段重新派生的规范哈希。
    pub policy_hash: String,
}

impl ParticipantFlowPolicyV1 {
    /// 重新计算流策略的规范哈希。
    pub fn recompute_hash(&self) -> Result<String, ParticipantMarketContextErrorV1> {
        compute_flow_policy_hash(self).map_err(ParticipantMarketContextErrorV1::new)
    }
}

/// 参与者冲突适应状态。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ConflictAdaptationStateV1 {
    /// 固定 schema 版本。
    pub schema_version: u32,
    /// 固定规范编码版本。
    pub canonical_encoding_version: u32,
    /// 标的身份。
    pub instrument_id: String,
    /// 游戏日。
    pub day_id: u64,
    /// 状态版本。
    pub state_version: u64,
    /// 绑定策略哈希。
    pub policy_hash: String,
    /// 战争强度。
    pub war_intensity_ppm: i64,
    /// 预期战争风险。
    pub expected_war_risk_bps: i64,
    /// 战争适应。
    pub war_adaptation_ppm: i64,
    /// 战争疲劳。
    pub war_fatigue_ppm: i64,
    /// 实体损伤 surprise。
    pub material_damage_surprise_bps: i64,
    /// 已消费损伤来源哈希，严格升序且唯一。
    pub applied_damage_source_hashes: Vec<String>,
    /// 由冲突状态字段重新派生的规范哈希。
    pub state_hash: String,
}

impl ConflictAdaptationStateV1 {
    /// 重新计算冲突适应状态的规范哈希。
    pub fn recompute_hash(&self) -> Result<String, ParticipantMarketContextErrorV1> {
        compute_conflict_state_hash(self).map_err(ParticipantMarketContextErrorV1::new)
    }
}

/// 参与者公开市场信号类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ParticipantPublicSignalKindV1 {
    /// 市场压力。
    MarketStress,
    /// 市场恢复。
    MarketRecovery,
    /// 产业中断。
    IndustryDisruption,
    /// 产业上线。
    IndustryOnline,
    /// 产业升级。
    IndustryUpgraded,
    /// 产业离线。
    IndustryOffline,
    /// 商品短缺。
    CommodityDeficit,
    /// 商品过剩。
    CommodityExcess,
    /// Campaign 事件。
    CampaignEvent,
    /// 势力敌对。
    FactionHostility,
    /// 殖民地建立。
    ColonyEstablished,
    /// 殖民地失去。
    ColonyLost,
    /// 市场升级。
    MarketUpgraded,
    /// 市场降级。
    MarketDowngraded,
    /// 设施增加。
    StationAdded,
    /// 设施移除。
    StationRemoved,
    /// 星门开启。
    GatewayOpened,
    /// 地貌改造完成。
    TerraformingCompleted,
}

impl ParticipantPublicSignalKindV1 {
    /// 解析一个精确的持久化枚举名称。
    pub fn from_persisted_name(value: &str) -> Option<Self> {
        match value {
            "MARKET_STRESS" => Some(Self::MarketStress),
            "MARKET_RECOVERY" => Some(Self::MarketRecovery),
            "INDUSTRY_DISRUPTION" => Some(Self::IndustryDisruption),
            "INDUSTRY_ONLINE" => Some(Self::IndustryOnline),
            "INDUSTRY_UPGRADED" => Some(Self::IndustryUpgraded),
            "INDUSTRY_OFFLINE" => Some(Self::IndustryOffline),
            "COMMODITY_DEFICIT" => Some(Self::CommodityDeficit),
            "COMMODITY_EXCESS" => Some(Self::CommodityExcess),
            "CAMPAIGN_EVENT" => Some(Self::CampaignEvent),
            "FACTION_HOSTILITY" => Some(Self::FactionHostility),
            "COLONY_ESTABLISHED" => Some(Self::ColonyEstablished),
            "COLONY_LOST" => Some(Self::ColonyLost),
            "MARKET_UPGRADED" => Some(Self::MarketUpgraded),
            "MARKET_DOWNGRADED" => Some(Self::MarketDowngraded),
            "STATION_ADDED" => Some(Self::StationAdded),
            "STATION_REMOVED" => Some(Self::StationRemoved),
            "GATEWAY_OPENED" => Some(Self::GatewayOpened),
            "TERRAFORMING_COMPLETED" => Some(Self::TerraformingCompleted),
            _ => None,
        }
    }

    fn parse(value: &str) -> Result<Self, String> {
        match value {
            "MARKET_STRESS" => Ok(Self::MarketStress),
            "MARKET_RECOVERY" => Ok(Self::MarketRecovery),
            "INDUSTRY_DISRUPTION" => Ok(Self::IndustryDisruption),
            "INDUSTRY_ONLINE" => Ok(Self::IndustryOnline),
            "INDUSTRY_UPGRADED" => Ok(Self::IndustryUpgraded),
            "INDUSTRY_OFFLINE" => Ok(Self::IndustryOffline),
            "COMMODITY_DEFICIT" => Ok(Self::CommodityDeficit),
            "COMMODITY_EXCESS" => Ok(Self::CommodityExcess),
            "CAMPAIGN_EVENT" => Ok(Self::CampaignEvent),
            "FACTION_HOSTILITY" => Ok(Self::FactionHostility),
            "COLONY_ESTABLISHED" => Ok(Self::ColonyEstablished),
            "COLONY_LOST" => Ok(Self::ColonyLost),
            "MARKET_UPGRADED" => Ok(Self::MarketUpgraded),
            "MARKET_DOWNGRADED" => Ok(Self::MarketDowngraded),
            "STATION_ADDED" => Ok(Self::StationAdded),
            "STATION_REMOVED" => Ok(Self::StationRemoved),
            "GATEWAY_OPENED" => Ok(Self::GatewayOpened),
            "TERRAFORMING_COMPLETED" => Ok(Self::TerraformingCompleted),
            _ => Err("public market signal kind is invalid".to_owned()),
        }
    }

    /// 返回精确的持久化枚举名称。
    #[must_use]
    pub const fn persisted_name(self) -> &'static str {
        match self {
            Self::MarketStress => "MARKET_STRESS",
            Self::MarketRecovery => "MARKET_RECOVERY",
            Self::IndustryDisruption => "INDUSTRY_DISRUPTION",
            Self::IndustryOnline => "INDUSTRY_ONLINE",
            Self::IndustryUpgraded => "INDUSTRY_UPGRADED",
            Self::IndustryOffline => "INDUSTRY_OFFLINE",
            Self::CommodityDeficit => "COMMODITY_DEFICIT",
            Self::CommodityExcess => "COMMODITY_EXCESS",
            Self::CampaignEvent => "CAMPAIGN_EVENT",
            Self::FactionHostility => "FACTION_HOSTILITY",
            Self::ColonyEstablished => "COLONY_ESTABLISHED",
            Self::ColonyLost => "COLONY_LOST",
            Self::MarketUpgraded => "MARKET_UPGRADED",
            Self::MarketDowngraded => "MARKET_DOWNGRADED",
            Self::StationAdded => "STATION_ADDED",
            Self::StationRemoved => "STATION_REMOVED",
            Self::GatewayOpened => "GATEWAY_OPENED",
            Self::TerraformingCompleted => "TERRAFORMING_COMPLETED",
        }
    }
}

/// 参与者公开市场信号。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PublicMarketSignalV1 {
    /// 固定 schema 版本。
    pub schema_version: u32,
    /// 固定规范编码版本。
    pub canonical_encoding_version: u32,
    /// 信号类别。
    pub kind: ParticipantPublicSignalKindV1,
    /// 稳定来源身份。
    pub source_id: String,
    /// 来源首次可观察游戏日。
    pub source_day: u64,
    /// 影响市场身份。
    pub market_id: String,
    /// 势力身份。
    pub faction_id: String,
    /// 可选相关商品。
    pub related_commodity_id: Option<String>,
    /// 注意力增量，单位 ppm。
    pub attention_delta_ppm: i64,
    /// 方向压力增量，单位 bps 原始单位。
    pub pressure_delta_bps: i64,
    /// 势力激活度。
    pub faction_activation_ppm: i64,
    /// 流动性削减。
    pub liquidity_reduction_ppm: i64,
    /// 历史字段名 `confidencePpm` 对应的来源贡献权重。
    pub source_weight_ppm: i64,
    /// 可选产能损失。
    pub capacity_loss_ppm: Option<i64>,
    /// 可选产出损失。
    pub output_loss_ppm: Option<i64>,
    /// 可选航线中断。
    pub route_disruption_ppm: Option<i64>,
    /// 可选市场可达性损失。
    pub market_access_loss_ppm: Option<i64>,
    /// 可选预期直接经济损失。
    pub expected_damage_bps: Option<i64>,
    /// 可选战争强度。
    pub war_intensity_ppm: Option<i64>,
    /// 有效天数。
    pub expires_after_days: i32,
    /// 由信号字段重新派生的规范来源哈希。
    pub source_hash: String,
}

impl PublicMarketSignalV1 {
    /// 重新计算公开信号的规范哈希。
    pub fn recompute_hash(&self) -> Result<String, ParticipantMarketContextErrorV1> {
        compute_signal_hash(self).map_err(ParticipantMarketContextErrorV1::new)
    }
}

/// 完整参与者市场上下文。
#[derive(Clone, Debug, Eq, PartialEq, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ParticipantMarketContextV1 {
    open_input: ParticipantMarketOpenInputV1,
    flow_state: ParticipantFlowStateV1,
    flow_policy: ParticipantFlowPolicyV1,
    conflict_state: ConflictAdaptationStateV1,
    source_signals: Vec<PublicMarketSignalV1>,
    context_hash: String,
    canonical_payload: String,
}

impl ParticipantMarketContextV1 {
    /// 从已解析字段创建上下文，复核全部子哈希、关系和规范载荷。
    pub fn from_parts(
        mut open_input: ParticipantMarketOpenInputV1,
        mut flow_state: ParticipantFlowStateV1,
        mut flow_policy: ParticipantFlowPolicyV1,
        mut conflict_state: ConflictAdaptationStateV1,
        mut source_signals: Vec<PublicMarketSignalV1>,
    ) -> Result<Self, ParticipantMarketContextErrorV1> {
        validate_component_fields(
            &open_input,
            &flow_state,
            &flow_policy,
            &conflict_state,
            &source_signals,
        )
        .map_err(ParticipantMarketContextErrorV1::new)?;
        open_input.input_hash = build_current_open_input(&open_input)?
            .input_hash()
            .to_owned();
        flow_state.state_hash =
            compute_flow_state_hash(&flow_state).map_err(ParticipantMarketContextErrorV1::new)?;
        flow_policy.policy_hash =
            compute_flow_policy_hash(&flow_policy).map_err(ParticipantMarketContextErrorV1::new)?;
        conflict_state.state_hash = compute_conflict_state_hash(&conflict_state)
            .map_err(ParticipantMarketContextErrorV1::new)?;
        for signal in &mut source_signals {
            signal.source_hash =
                compute_signal_hash(signal).map_err(ParticipantMarketContextErrorV1::new)?;
        }
        source_signals.sort_by(|left, right| left.source_hash.cmp(&right.source_hash));
        validate_context_relations(
            &open_input,
            &flow_state,
            &flow_policy,
            &conflict_state,
            &source_signals,
        )
        .map_err(ParticipantMarketContextErrorV1::new)?;
        let context_hash = compute_context_hash(
            &open_input,
            &flow_state,
            &flow_policy,
            &conflict_state,
            &source_signals,
        )
        .map_err(ParticipantMarketContextErrorV1::new)?;
        let mut value = Self {
            open_input,
            flow_state,
            flow_policy,
            conflict_state,
            source_signals,
            context_hash,
            canonical_payload: String::new(),
        };
        let binary = encode_context_binary(&value).map_err(ParticipantMarketContextErrorV1::new)?;
        value.canonical_payload = format!("{PREFIX}{}", encode_base64(&binary));
        Ok(value)
    }

    /// 从当前市场开盘输入生成参与者上下文使用的开盘快照。
    pub fn open_input_from_current(
        open_input: &ParticipantOpenInput,
    ) -> Result<ParticipantMarketOpenInputV1, ParticipantMarketContextErrorV1> {
        Ok(ParticipantMarketOpenInputV1 {
            schema_version: open_input.schema_version(),
            input_id: open_input.input_id().to_owned(),
            instrument_id: open_input.instrument_id().to_owned(),
            instrument_spec_hash: open_input.instrument_spec_hash().to_owned(),
            day_id: open_input.day_id(),
            generation_id: open_input.generation_id().to_owned(),
            seed: open_input.seed(),
            config_hash: open_input.config_hash().to_owned(),
            participant_policy_version: open_input.participant_policy_version(),
            instrument_state_version: open_input.instrument_state_version(),
            participant_state_hash: open_input.participant_state_hash().to_owned(),
            previous_day_summary_hash: open_input.previous_day_summary_hash().map(str::to_owned),
            market_open_base_snapshot_hash: open_input.market_open_base_snapshot_hash().to_owned(),
            canonical_encoding_version: open_input.canonical_encoding_version(),
            retail_activity_delta_ppm: open_input.retail_activity_delta_ppm().ppm(),
            institution_activity_delta_ppm: open_input.institution_activity_delta_ppm().ppm(),
            faction_activity_delta_ppm: open_input.faction_activity_delta_ppm().ppm(),
            retail_participation_ppm: open_input.retail_participation_ppm().ppm(),
            institution_participation_ppm: open_input.institution_participation_ppm().ppm(),
            faction_participation_ppm: open_input.faction_participation_ppm().ppm(),
            external_flow_pressure_bps: open_input.external_flow_pressure_bps().minor_units(),
            attention_ppm: open_input.attention_ppm().ppm(),
            liquidity_stress_ppm: open_input.liquidity_stress_ppm().ppm(),
            borrow_supply_hint_units: open_input.borrow_supply_hint_units().units(),
            data_quality: match open_input.data_quality() {
                crate::DataQuality::Valid => ParticipantDataQualityV1::Valid,
                crate::DataQuality::Degraded => ParticipantDataQualityV1::Degraded,
                crate::DataQuality::Invalid => ParticipantDataQualityV1::Invalid,
            },
            input_hash: open_input.input_hash().to_owned(),
        })
    }

    /// 返回与当前参与者开盘输入等价的生产市场输入。
    pub fn to_current_open_input(
        &self,
    ) -> Result<ParticipantOpenInput, ParticipantMarketContextErrorV1> {
        build_current_open_input(&self.open_input)
    }

    /// 校验当前上下文是否与快照参与字段闭合。
    pub fn validate_snapshot_binding(
        &self,
        instrument_id: &str,
        day_id: u64,
        generation_id: &str,
        participant_open_input_id: &str,
        participant_open_input_hash: &str,
    ) -> Result<(), ParticipantMarketContextErrorV1> {
        if self.open_input.input_id != participant_open_input_id
            || self.open_input.input_hash != participant_open_input_hash
            || self.open_input.instrument_id != instrument_id
            || self.open_input.day_id != day_id
            || self.open_input.generation_id != generation_id
        {
            return Err(ParticipantMarketContextErrorV1::new(
                "participant context does not match the market snapshot binding",
            ));
        }
        self.to_current_open_input()?;
        Ok(())
    }

    /// 返回已验证的开盘输入。
    #[must_use]
    pub const fn open_input(&self) -> &ParticipantMarketOpenInputV1 {
        &self.open_input
    }

    /// 返回已验证的参与者流状态。
    #[must_use]
    pub const fn flow_state(&self) -> &ParticipantFlowStateV1 {
        &self.flow_state
    }

    /// 返回已验证的参与者流策略。
    #[must_use]
    pub const fn flow_policy(&self) -> &ParticipantFlowPolicyV1 {
        &self.flow_policy
    }

    /// 返回已验证的冲突适应状态。
    #[must_use]
    pub const fn conflict_state(&self) -> &ConflictAdaptationStateV1 {
        &self.conflict_state
    }

    /// 返回按来源哈希严格升序排列的公开信号。
    #[must_use]
    pub fn source_signals(&self) -> &[PublicMarketSignalV1] {
        &self.source_signals
    }

    /// 返回重新派生的上下文规范哈希。
    #[must_use]
    pub fn context_hash(&self) -> &str {
        &self.context_hash
    }

    /// 返回重新编码后的唯一规范 `SXB-PMC-1:` 载荷。
    #[must_use]
    pub fn canonical_payload(&self) -> &str {
        &self.canonical_payload
    }
}

fn validate_component_fields(
    open: &ParticipantMarketOpenInputV1,
    state: &ParticipantFlowStateV1,
    policy: &ParticipantFlowPolicyV1,
    conflict: &ConflictAdaptationStateV1,
    signals: &[PublicMarketSignalV1],
) -> Result<(), String> {
    let _ = build_current_open_input(open).map_err(|error| error.to_string())?;
    require_version(
        i32::try_from(state.schema_version).unwrap_or(i32::MIN),
        "state.schemaVersion",
    )?;
    require_version(
        i32::try_from(state.canonical_encoding_version).unwrap_or(i32::MIN),
        "state.canonicalEncodingVersion",
    )?;
    let _ = require_instrument_id(state.instrument_id.clone())?;
    let _ = to_i64(state.day_id)?;
    let _ = to_i64(state.state_version)?;
    let _ = require_stable_id(state.participant_model_version.clone())?;
    let _ = require_generation_id(state.source_generation.clone())?;
    let _ = require_unit_interval(state.retail_attention_ppm, "state.retailAttentionPpm")?;
    let _ = require_ppm_range(state.retail_sentiment_ppm, "state.retailSentimentPpm")?;
    let _ = require_ppm_range(
        state.institution_valuation_gap_ppm,
        "state.institutionValuationGapPpm",
    )?;
    let _ = require_unit_interval(
        state.institution_target_exposure_ppm,
        "state.institutionTargetExposurePpm",
    )?;
    let _ = require_unit_interval(
        state.institution_rebalance_rate_ppm,
        "state.institutionRebalanceRatePpm",
    )?;
    let _ = require_quantity(state.faction_budget_units, "state.factionBudgetUnits")?;
    let _ = require_unit_interval(
        state.faction_strategic_target_ppm,
        "state.factionStrategicTargetPpm",
    )?;
    let _ = require_bps_range(
        state.faction_strategic_pressure_bps,
        "state.factionStrategicPressureBps",
    )?;
    let _ = require_unit_interval(
        state.external_savings_rate_ppm,
        "state.externalSavingsRatePpm",
    )?;
    let _ = require_unit_interval(
        state.external_withdrawal_rate_ppm,
        "state.externalWithdrawalRatePpm",
    )?;
    let _ = require_hash(state.last_policy_hash.clone(), "state.lastPolicyHash")?;

    require_version(
        i32::try_from(policy.schema_version).unwrap_or(i32::MIN),
        "policy.schemaVersion",
    )?;
    require_version(
        i32::try_from(policy.canonical_encoding_version).unwrap_or(i32::MIN),
        "policy.canonicalEncodingVersion",
    )?;
    let _ = to_i64(policy.participant_policy_version)?;
    let _ = require_stable_id(policy.model_version.clone())?;
    let _ = require_ppm_range(
        policy.retail_sentiment_weight_ppm,
        "policy.retailSentimentWeightPpm",
    )?;
    let _ = require_unit_interval(
        policy.institution_rebalance_weight_ppm,
        "policy.institutionRebalanceWeightPpm",
    )?;
    let _ = require_unit_interval(
        policy.faction_activation_weight_ppm,
        "policy.factionActivationWeightPpm",
    )?;
    let _ = require_bps_range(
        policy.retail_pressure_weight_bps,
        "policy.retailPressureWeightBps",
    )?;
    let _ = require_bps_range(
        policy.institution_pressure_weight_bps,
        "policy.institutionPressureWeightBps",
    )?;
    let _ = require_bps_range(
        policy.faction_pressure_weight_bps,
        "policy.factionPressureWeightBps",
    )?;
    let _ = require_non_negative_bps(policy.pressure_cap_bps, "policy.pressureCapBps")?;
    let _ = require_unit_interval(
        policy.base_liquidity_stress_ppm,
        "policy.baseLiquidityStressPpm",
    )?;
    let _ = require_unit_interval(
        policy.retail_stress_weight_ppm,
        "policy.retailStressWeightPpm",
    )?;
    let _ = require_unit_interval(
        policy.institution_stress_weight_ppm,
        "policy.institutionStressWeightPpm",
    )?;
    let _ = require_unit_interval(
        policy.faction_stress_weight_ppm,
        "policy.factionStressWeightPpm",
    )?;
    let _ = require_unit_interval(policy.stress_cap_ppm, "policy.stressCapPpm")?;
    let _ = require_unit_interval(
        policy.institution_rebalance_rate_cap_ppm,
        "policy.institutionRebalanceRateCapPpm",
    )?;
    let _ = require_quantity(
        policy.faction_budget_cap_units,
        "policy.factionBudgetCapUnits",
    )?;
    let _ = require_unit_interval(
        policy.external_flow_influence_ppm,
        "policy.externalFlowInfluencePpm",
    )?;

    require_version(
        i32::try_from(conflict.schema_version).unwrap_or(i32::MIN),
        "conflict.schemaVersion",
    )?;
    require_version(
        i32::try_from(conflict.canonical_encoding_version).unwrap_or(i32::MIN),
        "conflict.canonicalEncodingVersion",
    )?;
    let _ = require_instrument_id(conflict.instrument_id.clone())?;
    let _ = to_i64(conflict.day_id)?;
    let _ = to_i64(conflict.state_version)?;
    let _ = require_hash(conflict.policy_hash.clone(), "conflict.policyHash")?;
    let _ = require_unit_interval(conflict.war_intensity_ppm, "conflict.warIntensityPpm")?;
    let _ = require_non_negative_bps(
        conflict.expected_war_risk_bps,
        "conflict.expectedWarRiskBps",
    )?;
    let _ = require_unit_interval(conflict.war_adaptation_ppm, "conflict.warAdaptationPpm")?;
    let _ = require_unit_interval(conflict.war_fatigue_ppm, "conflict.warFatiguePpm")?;
    let _ = require_non_negative_bps(
        conflict.material_damage_surprise_bps,
        "conflict.materialDamageSurpriseBps",
    )?;
    if conflict
        .applied_damage_source_hashes
        .windows(2)
        .any(|pair| pair.first() >= pair.get(1))
    {
        return Err(
            "conflict appliedDamageSourceHashes must be unique and strictly sorted".to_owned(),
        );
    }
    for hash in &conflict.applied_damage_source_hashes {
        let _ = require_hash(hash.clone(), "conflict.damageSourceHash")?;
    }
    for signal in signals {
        require_version(
            i32::try_from(signal.schema_version).unwrap_or(i32::MIN),
            "signal.schemaVersion",
        )?;
        require_version(
            i32::try_from(signal.canonical_encoding_version).unwrap_or(i32::MIN),
            "signal.canonicalEncodingVersion",
        )?;
        let _ = require_stable_id(signal.source_id.clone())?;
        let _ = to_i64(signal.source_day)?;
        let _ = require_stable_id(signal.market_id.clone())?;
        let _ = require_stable_id(signal.faction_id.clone())?;
        if let Some(id) = signal.related_commodity_id.clone() {
            let _ = require_stable_id(id)?;
        }
        let _ = require_ppm_range(signal.attention_delta_ppm, "signal.attentionDeltaPpm")?;
        let _ = require_bps_range(signal.pressure_delta_bps, "signal.pressureDeltaBps")?;
        let _ =
            require_unit_interval(signal.faction_activation_ppm, "signal.factionActivationPpm")?;
        let _ = require_unit_interval(
            signal.liquidity_reduction_ppm,
            "signal.liquidityReductionPpm",
        )?;
        let _ = require_unit_interval(signal.source_weight_ppm, "signal.confidencePpm")?;
        for optional in [
            signal.capacity_loss_ppm,
            signal.output_loss_ppm,
            signal.route_disruption_ppm,
            signal.market_access_loss_ppm,
            signal.war_intensity_ppm,
        ]
        .into_iter()
        .flatten()
        {
            let _ = require_unit_interval(optional, "signal optional ppm")?;
        }
        if let Some(damage) = signal.expected_damage_bps {
            let _ = require_non_negative_bps(damage, "signal.expectedDamageBps")?;
        }
        if !(0..=MAX_ECONOMIC_DAYS).contains(&signal.expires_after_days) {
            return Err(format!(
                "signal.expiresAfterDays must be between 0 and {MAX_ECONOMIC_DAYS}"
            ));
        }
    }
    Ok(())
}

fn build_current_open_input(
    open: &ParticipantMarketOpenInputV1,
) -> Result<ParticipantOpenInput, ParticipantMarketContextErrorV1> {
    ParticipantOpenInput::new(
        open.schema_version,
        open.input_id.clone(),
        open.instrument_id.clone(),
        open.instrument_spec_hash.clone(),
        open.day_id,
        open.generation_id.clone(),
        open.seed,
        open.config_hash.clone(),
        open.participant_policy_version,
        open.instrument_state_version,
        open.participant_state_hash.clone(),
        open.previous_day_summary_hash.clone(),
        open.market_open_base_snapshot_hash.clone(),
        open.canonical_encoding_version,
        RatePpm::from_ppm(open.retail_activity_delta_ppm)
            .map_err(|error| ParticipantMarketContextErrorV1::new(error.to_string()))?,
        RatePpm::from_ppm(open.institution_activity_delta_ppm)
            .map_err(|error| ParticipantMarketContextErrorV1::new(error.to_string()))?,
        RatePpm::from_ppm(open.faction_activity_delta_ppm)
            .map_err(|error| ParticipantMarketContextErrorV1::new(error.to_string()))?,
        RatePpm::from_unit_interval(open.retail_participation_ppm)
            .map_err(|error| ParticipantMarketContextErrorV1::new(error.to_string()))?,
        RatePpm::from_unit_interval(open.institution_participation_ppm)
            .map_err(|error| ParticipantMarketContextErrorV1::new(error.to_string()))?,
        RatePpm::from_unit_interval(open.faction_participation_ppm)
            .map_err(|error| ParticipantMarketContextErrorV1::new(error.to_string()))?,
        RateBps::from_minor_units(open.external_flow_pressure_bps)
            .map_err(|error| ParticipantMarketContextErrorV1::new(error.to_string()))?,
        RatePpm::from_unit_interval(open.attention_ppm)
            .map_err(|error| ParticipantMarketContextErrorV1::new(error.to_string()))?,
        RatePpm::from_unit_interval(open.liquidity_stress_ppm)
            .map_err(|error| ParticipantMarketContextErrorV1::new(error.to_string()))?,
        Quantity::from_units(open.borrow_supply_hint_units)
            .map_err(|error| ParticipantMarketContextErrorV1::new(error.to_string()))?,
        open.data_quality.into_current(),
    )
    .map_err(|error| ParticipantMarketContextErrorV1::new(error.to_string()))
}

/// 严格解码一个 `SXB-PMC-1:` 参与者市场上下文。
pub fn decode_participant_market_context_v1(
    source: &str,
) -> Result<ParticipantMarketContextV1, ParticipantMarketContextErrorV1> {
    decode_participant_context(source).map_err(ParticipantMarketContextErrorV1::new)
}

/// 把参与者市场上下文编码为其规范二进制载荷（不含 Base64 与文本前缀）。
pub fn encode_participant_market_context_v1_binary(
    context: &ParticipantMarketContextV1,
) -> Result<Vec<u8>, ParticipantMarketContextErrorV1> {
    encode_context_binary(context).map_err(ParticipantMarketContextErrorV1::new)
}

/// 严格解码参与者市场上下文的规范二进制载荷。
pub fn decode_participant_market_context_v1_binary(
    source: &[u8],
) -> Result<ParticipantMarketContextV1, ParticipantMarketContextErrorV1> {
    decode_binary_context(source).map_err(ParticipantMarketContextErrorV1::new)
}

fn decode_participant_context(source: &str) -> Result<ParticipantMarketContextV1, String> {
    let encoded = source
        .strip_prefix(PREFIX)
        .ok_or_else(|| "participant context prefix is unsupported".to_owned())?;
    let binary = decode_base64_canonical(encoded)?;
    let value = decode_binary_context(&binary)?;
    if value.canonical_payload != source {
        return Err("participant context payload is not canonical Base64".to_owned());
    }
    Ok(value)
}

fn decode_binary_context(binary: &[u8]) -> Result<ParticipantMarketContextV1, String> {
    let mut reader = BinaryReader::new(binary);
    if reader.read_i32("participant context magic")? != MAGIC {
        return Err("participant context magic is invalid".to_owned());
    }
    if reader.read_i32("participant context version")? != VERSION {
        return Err("participant context version is unsupported".to_owned());
    }
    let open_input = read_open_input(&mut reader)?;
    let flow_state = read_flow_state(&mut reader)?;
    let flow_policy = read_flow_policy(&mut reader)?;
    let conflict_state = read_conflict_state(&mut reader)?;
    let source_signals = read_source_signals(&mut reader)?;
    reader.finish("participant context contains trailing bytes")?;

    validate_context_relations(
        &open_input,
        &flow_state,
        &flow_policy,
        &conflict_state,
        &source_signals,
    )?;
    let context_hash = compute_context_hash(
        &open_input,
        &flow_state,
        &flow_policy,
        &conflict_state,
        &source_signals,
    )?;
    let mut value = ParticipantMarketContextV1 {
        open_input,
        flow_state,
        flow_policy,
        conflict_state,
        source_signals,
        context_hash,
        canonical_payload: String::new(),
    };
    let reencoded = encode_context_binary(&value)?;
    if reencoded != binary {
        return Err("participant context binary payload is not canonical".to_owned());
    }
    value.canonical_payload = format!("{PREFIX}{}", encode_base64(binary));
    Ok(value)
}

fn read_open_input(reader: &mut BinaryReader<'_>) -> Result<ParticipantMarketOpenInputV1, String> {
    let schema_version =
        non_negative_u32(reader.read_i32("open.schemaVersion")?, "open.schemaVersion")?;
    let input_id = reader.read_modified_utf8("open.inputId")?;
    let instrument_id = reader.read_modified_utf8("open.instrumentId")?;
    let instrument_spec_hash = reader.read_modified_utf8("open.instrumentSpecHash")?;
    let day_id = non_negative_u64(reader.read_i64("open.dayId")?, "open.dayId")?;
    let generation_id = reader.read_modified_utf8("open.generationId")?;
    let seed = reader.read_i64("open.seed")?;
    let config_hash = reader.read_modified_utf8("open.configHash")?;
    let participant_policy_version = non_negative_u64(
        reader.read_i64("open.participantPolicyVersion")?,
        "open.participantPolicyVersion",
    )?;
    let instrument_state_version = non_negative_u64(
        reader.read_i64("open.instrumentStateVersion")?,
        "open.instrumentStateVersion",
    )?;
    let participant_state_hash = reader.read_modified_utf8("open.participantStateHash")?;
    let previous_day_summary_hash =
        reader.read_optional_modified_utf8("open.previousDaySummaryHash")?;
    let market_open_base_snapshot_hash =
        reader.read_modified_utf8("open.marketOpenBaseSnapshotHash")?;
    let canonical_encoding_version = non_negative_u32(
        reader.read_i32("open.canonicalEncodingVersion")?,
        "open.canonicalEncodingVersion",
    )?;
    let retail_activity_delta_ppm = reader.read_i64("open.retailActivityDeltaPpm")?;
    let institution_activity_delta_ppm = reader.read_i64("open.institutionActivityDeltaPpm")?;
    let faction_activity_delta_ppm = reader.read_i64("open.factionActivityDeltaPpm")?;
    let retail_participation_ppm = reader.read_i64("open.retailParticipationPpm")?;
    let institution_participation_ppm = reader.read_i64("open.institutionParticipationPpm")?;
    let faction_participation_ppm = reader.read_i64("open.factionParticipationPpm")?;
    let external_flow_pressure_bps = reader.read_i64("open.externalFlowPressureBps")?;
    let attention_ppm = reader.read_i64("open.attentionPpm")?;
    let liquidity_stress_ppm = reader.read_i64("open.liquidityStressPpm")?;
    let borrow_supply_hint_units = reader.read_i64("open.borrowSupplyHintUnits")?;
    let data_quality =
        ParticipantDataQualityV1::parse(&reader.read_modified_utf8("open.dataQuality")?)?;

    let current = ParticipantOpenInput::new(
        schema_version,
        input_id.clone(),
        instrument_id.clone(),
        instrument_spec_hash.clone(),
        day_id,
        generation_id.clone(),
        seed,
        config_hash.clone(),
        participant_policy_version,
        instrument_state_version,
        participant_state_hash.clone(),
        previous_day_summary_hash.clone(),
        market_open_base_snapshot_hash.clone(),
        canonical_encoding_version,
        RatePpm::from_ppm(retail_activity_delta_ppm).map_err(|error| error.to_string())?,
        RatePpm::from_ppm(institution_activity_delta_ppm).map_err(|error| error.to_string())?,
        RatePpm::from_ppm(faction_activity_delta_ppm).map_err(|error| error.to_string())?,
        RatePpm::from_unit_interval(retail_participation_ppm).map_err(|error| error.to_string())?,
        RatePpm::from_unit_interval(institution_participation_ppm)
            .map_err(|error| error.to_string())?,
        RatePpm::from_unit_interval(faction_participation_ppm)
            .map_err(|error| error.to_string())?,
        RateBps::from_minor_units(external_flow_pressure_bps).map_err(|error| error.to_string())?,
        RatePpm::from_unit_interval(attention_ppm).map_err(|error| error.to_string())?,
        RatePpm::from_unit_interval(liquidity_stress_ppm).map_err(|error| error.to_string())?,
        Quantity::from_units(borrow_supply_hint_units).map_err(|error| error.to_string())?,
        data_quality.into_current(),
    )
    .map_err(|error| format!("participant open input is invalid: {error}"))?;

    Ok(ParticipantMarketOpenInputV1 {
        schema_version: current.schema_version(),
        input_id: current.input_id().to_owned(),
        instrument_id: current.instrument_id().to_owned(),
        instrument_spec_hash: current.instrument_spec_hash().to_owned(),
        day_id: current.day_id(),
        generation_id: current.generation_id().to_owned(),
        seed: current.seed(),
        config_hash: current.config_hash().to_owned(),
        participant_policy_version: current.participant_policy_version(),
        instrument_state_version: current.instrument_state_version(),
        participant_state_hash: current.participant_state_hash().to_owned(),
        previous_day_summary_hash: current.previous_day_summary_hash().map(str::to_owned),
        market_open_base_snapshot_hash: current.market_open_base_snapshot_hash().to_owned(),
        canonical_encoding_version: current.canonical_encoding_version(),
        retail_activity_delta_ppm: current.retail_activity_delta_ppm().ppm(),
        institution_activity_delta_ppm: current.institution_activity_delta_ppm().ppm(),
        faction_activity_delta_ppm: current.faction_activity_delta_ppm().ppm(),
        retail_participation_ppm: current.retail_participation_ppm().ppm(),
        institution_participation_ppm: current.institution_participation_ppm().ppm(),
        faction_participation_ppm: current.faction_participation_ppm().ppm(),
        external_flow_pressure_bps: current.external_flow_pressure_bps().minor_units(),
        attention_ppm: current.attention_ppm().ppm(),
        liquidity_stress_ppm: current.liquidity_stress_ppm().ppm(),
        borrow_supply_hint_units: current.borrow_supply_hint_units().units(),
        data_quality,
        input_hash: current.input_hash().to_owned(),
    })
}

fn read_flow_state(reader: &mut BinaryReader<'_>) -> Result<ParticipantFlowStateV1, String> {
    let schema_version = require_version(
        reader.read_i32("state.schemaVersion")?,
        "state.schemaVersion",
    )?;
    let canonical_encoding_version = require_version(
        reader.read_i32("state.canonicalEncodingVersion")?,
        "state.canonicalEncodingVersion",
    )?;
    let instrument_id = require_instrument_id(reader.read_modified_utf8("state.instrumentId")?)?;
    let day_id = non_negative_u64(reader.read_i64("state.dayId")?, "state.dayId")?;
    let state_version =
        non_negative_u64(reader.read_i64("state.stateVersion")?, "state.stateVersion")?;
    let participant_model_version =
        require_stable_id(reader.read_modified_utf8("state.participantModelVersion")?)?;
    let source_generation =
        require_generation_id(reader.read_modified_utf8("state.sourceGeneration")?)?;
    let retail_attention_ppm = require_unit_interval(
        reader.read_i64("state.retailAttentionPpm")?,
        "state.retailAttentionPpm",
    )?;
    let retail_sentiment_ppm = require_ppm_range(
        reader.read_i64("state.retailSentimentPpm")?,
        "state.retailSentimentPpm",
    )?;
    let institution_valuation_gap_ppm = require_ppm_range(
        reader.read_i64("state.institutionValuationGapPpm")?,
        "state.institutionValuationGapPpm",
    )?;
    let institution_target_exposure_ppm = require_unit_interval(
        reader.read_i64("state.institutionTargetExposurePpm")?,
        "state.institutionTargetExposurePpm",
    )?;
    let institution_rebalance_rate_ppm = require_unit_interval(
        reader.read_i64("state.institutionRebalanceRatePpm")?,
        "state.institutionRebalanceRatePpm",
    )?;
    let faction_budget_units = require_quantity(
        reader.read_i64("state.factionBudgetUnits")?,
        "state.factionBudgetUnits",
    )?;
    let faction_strategic_target_ppm = require_unit_interval(
        reader.read_i64("state.factionStrategicTargetPpm")?,
        "state.factionStrategicTargetPpm",
    )?;
    let faction_strategic_pressure_bps = require_bps_range(
        reader.read_i64("state.factionStrategicPressureBps")?,
        "state.factionStrategicPressureBps",
    )?;
    let external_savings_rate_ppm = require_unit_interval(
        reader.read_i64("state.externalSavingsRatePpm")?,
        "state.externalSavingsRatePpm",
    )?;
    let external_withdrawal_rate_ppm = require_unit_interval(
        reader.read_i64("state.externalWithdrawalRatePpm")?,
        "state.externalWithdrawalRatePpm",
    )?;
    let last_policy_hash = require_hash(
        reader.read_modified_utf8("state.lastPolicyHash")?,
        "state.lastPolicyHash",
    )?;
    let mut value = ParticipantFlowStateV1 {
        schema_version,
        canonical_encoding_version,
        instrument_id,
        day_id,
        state_version,
        participant_model_version,
        source_generation,
        retail_attention_ppm,
        retail_sentiment_ppm,
        institution_valuation_gap_ppm,
        institution_target_exposure_ppm,
        institution_rebalance_rate_ppm,
        faction_budget_units,
        faction_strategic_target_ppm,
        faction_strategic_pressure_bps,
        external_savings_rate_ppm,
        external_withdrawal_rate_ppm,
        last_policy_hash,
        state_hash: String::new(),
    };
    value.state_hash = compute_flow_state_hash(&value)?;
    Ok(value)
}

fn read_flow_policy(reader: &mut BinaryReader<'_>) -> Result<ParticipantFlowPolicyV1, String> {
    let schema_version = require_version(
        reader.read_i32("policy.schemaVersion")?,
        "policy.schemaVersion",
    )?;
    let canonical_encoding_version = require_version(
        reader.read_i32("policy.canonicalEncodingVersion")?,
        "policy.canonicalEncodingVersion",
    )?;
    let participant_policy_version = non_negative_u64(
        reader.read_i64("policy.participantPolicyVersion")?,
        "policy.participantPolicyVersion",
    )?;
    let model_version = require_stable_id(reader.read_modified_utf8("policy.modelVersion")?)?;
    let retail_sentiment_weight_ppm = require_ppm_range(
        reader.read_i64("policy.retailSentimentWeightPpm")?,
        "policy.retailSentimentWeightPpm",
    )?;
    let institution_rebalance_weight_ppm = require_unit_interval(
        reader.read_i64("policy.institutionRebalanceWeightPpm")?,
        "policy.institutionRebalanceWeightPpm",
    )?;
    let faction_activation_weight_ppm = require_unit_interval(
        reader.read_i64("policy.factionActivationWeightPpm")?,
        "policy.factionActivationWeightPpm",
    )?;
    let retail_pressure_weight_bps = require_bps_range(
        reader.read_i64("policy.retailPressureWeightBps")?,
        "policy.retailPressureWeightBps",
    )?;
    let institution_pressure_weight_bps = require_bps_range(
        reader.read_i64("policy.institutionPressureWeightBps")?,
        "policy.institutionPressureWeightBps",
    )?;
    let faction_pressure_weight_bps = require_bps_range(
        reader.read_i64("policy.factionPressureWeightBps")?,
        "policy.factionPressureWeightBps",
    )?;
    let pressure_cap_bps = require_non_negative_bps(
        reader.read_i64("policy.pressureCapBps")?,
        "policy.pressureCapBps",
    )?;
    let base_liquidity_stress_ppm = require_unit_interval(
        reader.read_i64("policy.baseLiquidityStressPpm")?,
        "policy.baseLiquidityStressPpm",
    )?;
    let retail_stress_weight_ppm = require_unit_interval(
        reader.read_i64("policy.retailStressWeightPpm")?,
        "policy.retailStressWeightPpm",
    )?;
    let institution_stress_weight_ppm = require_unit_interval(
        reader.read_i64("policy.institutionStressWeightPpm")?,
        "policy.institutionStressWeightPpm",
    )?;
    let faction_stress_weight_ppm = require_unit_interval(
        reader.read_i64("policy.factionStressWeightPpm")?,
        "policy.factionStressWeightPpm",
    )?;
    let stress_cap_ppm = require_unit_interval(
        reader.read_i64("policy.stressCapPpm")?,
        "policy.stressCapPpm",
    )?;
    let institution_rebalance_rate_cap_ppm = require_unit_interval(
        reader.read_i64("policy.institutionRebalanceRateCapPpm")?,
        "policy.institutionRebalanceRateCapPpm",
    )?;
    let faction_budget_cap_units = require_quantity(
        reader.read_i64("policy.factionBudgetCapUnits")?,
        "policy.factionBudgetCapUnits",
    )?;
    let external_flow_influence_ppm = require_unit_interval(
        reader.read_i64("policy.externalFlowInfluencePpm")?,
        "policy.externalFlowInfluencePpm",
    )?;
    let mut value = ParticipantFlowPolicyV1 {
        schema_version,
        canonical_encoding_version,
        participant_policy_version,
        model_version,
        retail_sentiment_weight_ppm,
        institution_rebalance_weight_ppm,
        faction_activation_weight_ppm,
        retail_pressure_weight_bps,
        institution_pressure_weight_bps,
        faction_pressure_weight_bps,
        pressure_cap_bps,
        base_liquidity_stress_ppm,
        retail_stress_weight_ppm,
        institution_stress_weight_ppm,
        faction_stress_weight_ppm,
        stress_cap_ppm,
        institution_rebalance_rate_cap_ppm,
        faction_budget_cap_units,
        external_flow_influence_ppm,
        policy_hash: String::new(),
    };
    value.policy_hash = compute_flow_policy_hash(&value)?;
    Ok(value)
}

fn read_conflict_state(reader: &mut BinaryReader<'_>) -> Result<ConflictAdaptationStateV1, String> {
    let schema_version = require_version(
        reader.read_i32("conflict.schemaVersion")?,
        "conflict.schemaVersion",
    )?;
    let canonical_encoding_version = require_version(
        reader.read_i32("conflict.canonicalEncodingVersion")?,
        "conflict.canonicalEncodingVersion",
    )?;
    let instrument_id = require_instrument_id(reader.read_modified_utf8("conflict.instrumentId")?)?;
    let day_id = non_negative_u64(reader.read_i64("conflict.dayId")?, "conflict.dayId")?;
    let state_version = non_negative_u64(
        reader.read_i64("conflict.stateVersion")?,
        "conflict.stateVersion",
    )?;
    let policy_hash = require_hash(
        reader.read_modified_utf8("conflict.policyHash")?,
        "conflict.policyHash",
    )?;
    let war_intensity_ppm = require_unit_interval(
        reader.read_i64("conflict.warIntensityPpm")?,
        "conflict.warIntensityPpm",
    )?;
    let expected_war_risk_bps = require_non_negative_bps(
        reader.read_i64("conflict.expectedWarRiskBps")?,
        "conflict.expectedWarRiskBps",
    )?;
    let war_adaptation_ppm = require_unit_interval(
        reader.read_i64("conflict.warAdaptationPpm")?,
        "conflict.warAdaptationPpm",
    )?;
    let war_fatigue_ppm = require_unit_interval(
        reader.read_i64("conflict.warFatiguePpm")?,
        "conflict.warFatiguePpm",
    )?;
    let material_damage_surprise_bps = require_non_negative_bps(
        reader.read_i64("conflict.materialDamageSurpriseBps")?,
        "conflict.materialDamageSurpriseBps",
    )?;
    let count = reader.read_count("conflict.appliedDamageSourceHashes", 2)?;
    let mut applied_damage_source_hashes = Vec::new();
    applied_damage_source_hashes
        .try_reserve_exact(count)
        .map_err(|_| "conflict damage source list allocation failed".to_owned())?;
    for _ in 0..count {
        applied_damage_source_hashes.push(require_hash(
            reader.read_modified_utf8("conflict.damageSourceHash")?,
            "conflict.damageSourceHash",
        )?);
    }
    for pair in applied_damage_source_hashes.windows(2) {
        if pair.first() >= pair.get(1) {
            return Err(
                "conflict appliedDamageSourceHashes must be unique and strictly sorted".to_owned(),
            );
        }
    }
    let mut value = ConflictAdaptationStateV1 {
        schema_version,
        canonical_encoding_version,
        instrument_id,
        day_id,
        state_version,
        policy_hash,
        war_intensity_ppm,
        expected_war_risk_bps,
        war_adaptation_ppm,
        war_fatigue_ppm,
        material_damage_surprise_bps,
        applied_damage_source_hashes,
        state_hash: String::new(),
    };
    value.state_hash = compute_conflict_state_hash(&value)?;
    Ok(value)
}

fn read_source_signals(reader: &mut BinaryReader<'_>) -> Result<Vec<PublicMarketSignalV1>, String> {
    let count = reader.read_count("participant.sourceSignalCount", 1)?;
    let mut signals = Vec::new();
    signals
        .try_reserve_exact(count)
        .map_err(|_| "participant source signal list allocation failed".to_owned())?;
    for _ in 0..count {
        signals.push(read_signal(reader)?);
    }
    for pair in signals.windows(2) {
        let Some(left) = pair.first() else {
            continue;
        };
        let Some(right) = pair.get(1) else {
            continue;
        };
        if left.source_hash >= right.source_hash {
            return Err(
                "participant source signals must be unique and sorted by sourceHash".to_owned(),
            );
        }
    }
    Ok(signals)
}

fn read_signal(reader: &mut BinaryReader<'_>) -> Result<PublicMarketSignalV1, String> {
    let schema_version = require_version(
        reader.read_i32("signal.schemaVersion")?,
        "signal.schemaVersion",
    )?;
    let canonical_encoding_version = require_version(
        reader.read_i32("signal.canonicalEncodingVersion")?,
        "signal.canonicalEncodingVersion",
    )?;
    let kind = ParticipantPublicSignalKindV1::parse(&reader.read_modified_utf8("signal.kind")?)?;
    let source_id = require_stable_id(reader.read_modified_utf8("signal.sourceId")?)?;
    let source_day = non_negative_u64(reader.read_i64("signal.sourceDay")?, "signal.sourceDay")?;
    let market_id = require_stable_id(reader.read_modified_utf8("signal.marketId")?)?;
    let faction_id = require_stable_id(reader.read_modified_utf8("signal.factionId")?)?;
    let related_commodity_id = reader
        .read_optional_modified_utf8("signal.relatedCommodityId")?
        .map(require_stable_id)
        .transpose()?;
    let attention_delta_ppm = require_ppm_range(
        reader.read_i64("signal.attentionDeltaPpm")?,
        "signal.attentionDeltaPpm",
    )?;
    let pressure_delta_bps = require_bps_range(
        reader.read_i64("signal.pressureDeltaBps")?,
        "signal.pressureDeltaBps",
    )?;
    let faction_activation_ppm = require_unit_interval(
        reader.read_i64("signal.factionActivationPpm")?,
        "signal.factionActivationPpm",
    )?;
    let liquidity_reduction_ppm = require_unit_interval(
        reader.read_i64("signal.liquidityReductionPpm")?,
        "signal.liquidityReductionPpm",
    )?;
    let source_weight_ppm = require_unit_interval(
        reader.read_i64("signal.confidencePpm")?,
        "signal.confidencePpm",
    )?;
    let capacity_loss_ppm = read_optional_unit_interval(reader, "signal.capacityLossPpm")?;
    let output_loss_ppm = read_optional_unit_interval(reader, "signal.outputLossPpm")?;
    let route_disruption_ppm = read_optional_unit_interval(reader, "signal.routeDisruptionPpm")?;
    let market_access_loss_ppm = read_optional_unit_interval(reader, "signal.marketAccessLossPpm")?;
    let expected_damage_bps = read_optional_non_negative_bps(reader, "signal.expectedDamageBps")?;
    let war_intensity_ppm = read_optional_unit_interval(reader, "signal.warIntensityPpm")?;
    let expires_after_days = reader.read_i32("signal.expiresAfterDays")?;
    if !(0..=MAX_ECONOMIC_DAYS).contains(&expires_after_days) {
        return Err(format!(
            "signal.expiresAfterDays must be between 0 and {MAX_ECONOMIC_DAYS}"
        ));
    }
    let mut value = PublicMarketSignalV1 {
        schema_version,
        canonical_encoding_version,
        kind,
        source_id,
        source_day,
        market_id,
        faction_id,
        related_commodity_id,
        attention_delta_ppm,
        pressure_delta_bps,
        faction_activation_ppm,
        liquidity_reduction_ppm,
        source_weight_ppm,
        capacity_loss_ppm,
        output_loss_ppm,
        route_disruption_ppm,
        market_access_loss_ppm,
        expected_damage_bps,
        war_intensity_ppm,
        expires_after_days,
        source_hash: String::new(),
    };
    value.source_hash = compute_signal_hash(&value)?;
    Ok(value)
}

fn read_optional_unit_interval(
    reader: &mut BinaryReader<'_>,
    label: &str,
) -> Result<Option<i64>, String> {
    if !reader.read_bool(label)? {
        return Ok(None);
    }
    require_unit_interval(reader.read_i64(label)?, label).map(Some)
}

fn read_optional_non_negative_bps(
    reader: &mut BinaryReader<'_>,
    label: &str,
) -> Result<Option<i64>, String> {
    if !reader.read_bool(label)? {
        return Ok(None);
    }
    require_non_negative_bps(reader.read_i64(label)?, label).map(Some)
}

fn validate_context_relations(
    open: &ParticipantMarketOpenInputV1,
    state: &ParticipantFlowStateV1,
    policy: &ParticipantFlowPolicyV1,
    conflict: &ConflictAdaptationStateV1,
    signals: &[PublicMarketSignalV1],
) -> Result<(), String> {
    if open.instrument_id != state.instrument_id
        || open.instrument_id != conflict.instrument_id
        || open.day_id != state.day_id
        || open.day_id != conflict.day_id
        || open.generation_id != state.source_generation
        || open.participant_state_hash != state.state_hash
        || open.participant_policy_version != policy.participant_policy_version
        || state.participant_model_version != policy.model_version
        || state.last_policy_hash != policy.policy_hash
    {
        return Err("participant context identities or hashes disagree".to_owned());
    }
    if signals.windows(2).any(|pair| {
        pair.first().map(|value| value.source_hash.as_str())
            >= pair.get(1).map(|value| value.source_hash.as_str())
    }) {
        return Err("participant source signals contain a duplicate or unsorted source".to_owned());
    }
    Ok(())
}

fn compute_flow_state_hash(value: &ParticipantFlowStateV1) -> Result<String, String> {
    let mut writer = hash_writer(FLOW_STATE_HASH_DOMAIN)?;
    write(
        writer.unsigned_int("schemaVersion", value.schema_version),
        "participant flow state hash failed",
    )?;
    write(
        writer.unsigned_int("canonicalEncodingVersion", value.canonical_encoding_version),
        "participant flow state hash failed",
    )?;
    write(
        writer.text("instrumentId"),
        "participant flow state hash failed",
    )?;
    write(
        writer.text(&value.instrument_id),
        "participant flow state hash failed",
    )?;
    write(
        writer.signed_long("dayId", to_i64(value.day_id)?),
        "participant flow state hash failed",
    )?;
    write(
        writer.signed_long("stateVersion", to_i64(value.state_version)?),
        "participant flow state hash failed",
    )?;
    write(
        writer.text("participantModelVersion"),
        "participant flow state hash failed",
    )?;
    write(
        writer.text(&value.participant_model_version),
        "participant flow state hash failed",
    )?;
    write(
        writer.text("sourceGeneration"),
        "participant flow state hash failed",
    )?;
    write(
        writer.text(&value.source_generation),
        "participant flow state hash failed",
    )?;
    for (tag, field) in [
        ("retailAttentionPpm", value.retail_attention_ppm),
        ("retailSentimentPpm", value.retail_sentiment_ppm),
        (
            "institutionValuationGapPpm",
            value.institution_valuation_gap_ppm,
        ),
        (
            "institutionTargetExposurePpm",
            value.institution_target_exposure_ppm,
        ),
        (
            "institutionRebalanceRatePpm",
            value.institution_rebalance_rate_ppm,
        ),
        ("factionBudgetUnits", value.faction_budget_units),
        (
            "factionStrategicTargetPpm",
            value.faction_strategic_target_ppm,
        ),
        (
            "factionStrategicPressureBps",
            value.faction_strategic_pressure_bps,
        ),
        ("externalSavingsRatePpm", value.external_savings_rate_ppm),
        (
            "externalWithdrawalRatePpm",
            value.external_withdrawal_rate_ppm,
        ),
    ] {
        write(
            writer.signed_long(tag, field),
            "participant flow state hash failed",
        )?;
    }
    write(
        writer.hash_reference("lastPolicyHash", &value.last_policy_hash),
        "participant flow state hash failed",
    )?;
    Ok(writer.finish_hex())
}

fn compute_flow_policy_hash(value: &ParticipantFlowPolicyV1) -> Result<String, String> {
    let mut writer = hash_writer(FLOW_POLICY_HASH_DOMAIN)?;
    write(
        writer.unsigned_int("schemaVersion", value.schema_version),
        "participant flow policy hash failed",
    )?;
    write(
        writer.unsigned_int("canonicalEncodingVersion", value.canonical_encoding_version),
        "participant flow policy hash failed",
    )?;
    write(
        writer.signed_long(
            "participantPolicyVersion",
            to_i64(value.participant_policy_version)?,
        ),
        "participant flow policy hash failed",
    )?;
    write(
        writer.text("modelVersion"),
        "participant flow policy hash failed",
    )?;
    write(
        writer.text(&value.model_version),
        "participant flow policy hash failed",
    )?;
    for (tag, field) in [
        (
            "retailSentimentWeightPpm",
            value.retail_sentiment_weight_ppm,
        ),
        (
            "institutionRebalanceWeightPpm",
            value.institution_rebalance_weight_ppm,
        ),
        (
            "factionActivationWeightPpm",
            value.faction_activation_weight_ppm,
        ),
        ("retailPressureWeightBps", value.retail_pressure_weight_bps),
        (
            "institutionPressureWeightBps",
            value.institution_pressure_weight_bps,
        ),
        (
            "factionPressureWeightBps",
            value.faction_pressure_weight_bps,
        ),
        ("pressureCapBps", value.pressure_cap_bps),
        ("baseLiquidityStressPpm", value.base_liquidity_stress_ppm),
        ("retailStressWeightPpm", value.retail_stress_weight_ppm),
        (
            "institutionStressWeightPpm",
            value.institution_stress_weight_ppm,
        ),
        ("factionStressWeightPpm", value.faction_stress_weight_ppm),
        ("stressCapPpm", value.stress_cap_ppm),
        (
            "institutionRebalanceRateCapPpm",
            value.institution_rebalance_rate_cap_ppm,
        ),
        ("factionBudgetCapUnits", value.faction_budget_cap_units),
        (
            "externalFlowInfluencePpm",
            value.external_flow_influence_ppm,
        ),
    ] {
        write(
            writer.signed_long(tag, field),
            "participant flow policy hash failed",
        )?;
    }
    Ok(writer.finish_hex())
}

fn compute_signal_hash(value: &PublicMarketSignalV1) -> Result<String, String> {
    let mut writer = hash_writer(PUBLIC_SIGNAL_HASH_DOMAIN)?;
    write(
        writer.unsigned_int("schemaVersion", value.schema_version),
        "public market signal hash failed",
    )?;
    write(
        writer.unsigned_int("canonicalEncodingVersion", value.canonical_encoding_version),
        "public market signal hash failed",
    )?;
    write(writer.text("kind"), "public market signal hash failed")?;
    write(
        writer.text(value.kind.persisted_name()),
        "public market signal hash failed",
    )?;
    write(writer.text("sourceId"), "public market signal hash failed")?;
    write(
        writer.text(&value.source_id),
        "public market signal hash failed",
    )?;
    write(
        writer.signed_long("sourceDay", to_i64(value.source_day)?),
        "public market signal hash failed",
    )?;
    write(writer.text("marketId"), "public market signal hash failed")?;
    write(
        writer.text(&value.market_id),
        "public market signal hash failed",
    )?;
    write(writer.text("factionId"), "public market signal hash failed")?;
    write(
        writer.text(&value.faction_id),
        "public market signal hash failed",
    )?;
    write(
        writer.optional_text("relatedCommodityId", value.related_commodity_id.as_deref()),
        "public market signal hash failed",
    )?;
    for (tag, field) in [
        ("attentionDeltaPpm", value.attention_delta_ppm),
        ("pressureDeltaBps", value.pressure_delta_bps),
        ("factionActivationPpm", value.faction_activation_ppm),
        ("liquidityReductionPpm", value.liquidity_reduction_ppm),
        ("confidencePpm", value.source_weight_ppm),
    ] {
        write(
            writer.signed_long(tag, field),
            "public market signal hash failed",
        )?;
    }
    for (tag, field) in [
        ("capacityLossPpm", value.capacity_loss_ppm),
        ("outputLossPpm", value.output_loss_ppm),
        ("routeDisruptionPpm", value.route_disruption_ppm),
        ("marketAccessLossPpm", value.market_access_loss_ppm),
        ("expectedDamageBps", value.expected_damage_bps),
        ("warIntensityPpm", value.war_intensity_ppm),
    ] {
        write(
            writer.optional_signed_long(tag, field),
            "public market signal hash failed",
        )?;
    }
    write(
        writer.unsigned_int(
            "expiresAfterDays",
            u32::try_from(value.expires_after_days)
                .map_err(|_| "signal expiresAfterDays must be non-negative".to_owned())?,
        ),
        "public market signal hash failed",
    )?;
    Ok(writer.finish_hex())
}

fn compute_conflict_state_hash(value: &ConflictAdaptationStateV1) -> Result<String, String> {
    let count = u32::try_from(value.applied_damage_source_hashes.len())
        .map_err(|_| "conflict damage source count exceeds u32".to_owned())?;
    let mut writer = hash_writer(CONFLICT_STATE_HASH_DOMAIN)?;
    write(
        writer.unsigned_int("schemaVersion", value.schema_version),
        "conflict adaptation state hash failed",
    )?;
    write(
        writer.unsigned_int("canonicalEncodingVersion", value.canonical_encoding_version),
        "conflict adaptation state hash failed",
    )?;
    write(
        writer.text("instrumentId"),
        "conflict adaptation state hash failed",
    )?;
    write(
        writer.text(&value.instrument_id),
        "conflict adaptation state hash failed",
    )?;
    write(
        writer.signed_long("dayId", to_i64(value.day_id)?),
        "conflict adaptation state hash failed",
    )?;
    write(
        writer.signed_long("stateVersion", to_i64(value.state_version)?),
        "conflict adaptation state hash failed",
    )?;
    write(
        writer.hash_reference("policyHash", &value.policy_hash),
        "conflict adaptation state hash failed",
    )?;
    for (tag, field) in [
        ("warIntensityPpm", value.war_intensity_ppm),
        ("expectedWarRiskBps", value.expected_war_risk_bps),
        ("warAdaptationPpm", value.war_adaptation_ppm),
        ("warFatiguePpm", value.war_fatigue_ppm),
        (
            "materialDamageSurpriseBps",
            value.material_damage_surprise_bps,
        ),
    ] {
        write(
            writer.signed_long(tag, field),
            "conflict adaptation state hash failed",
        )?;
    }
    write(
        writer.unsigned_int("appliedDamageSourceCount", count),
        "conflict adaptation state hash failed",
    )?;
    for hash in &value.applied_damage_source_hashes {
        write(
            writer.hash_reference("damageSourceHash", hash),
            "conflict adaptation state hash failed",
        )?;
    }
    Ok(writer.finish_hex())
}

fn compute_context_hash(
    open: &ParticipantMarketOpenInputV1,
    state: &ParticipantFlowStateV1,
    policy: &ParticipantFlowPolicyV1,
    conflict: &ConflictAdaptationStateV1,
    signals: &[PublicMarketSignalV1],
) -> Result<String, String> {
    let count = u32::try_from(signals.len())
        .map_err(|_| "participant source signal count exceeds u32".to_owned())?;
    let mut writer = hash_writer(MARKET_CONTEXT_HASH_DOMAIN)?;
    write(
        writer.hash_reference("openInputHash", &open.input_hash),
        "participant market context hash failed",
    )?;
    write(
        writer.hash_reference("flowStateHash", &state.state_hash),
        "participant market context hash failed",
    )?;
    write(
        writer.hash_reference("flowPolicyHash", &policy.policy_hash),
        "participant market context hash failed",
    )?;
    write(
        writer.hash_reference("conflictStateHash", &conflict.state_hash),
        "participant market context hash failed",
    )?;
    write(
        writer.unsigned_int("sourceSignalCount", count),
        "participant market context hash failed",
    )?;
    for signal in signals {
        write(
            writer.hash_reference("sourceSignalHash", &signal.source_hash),
            "participant market context hash failed",
        )?;
    }
    Ok(writer.finish_hex())
}

fn write(result: Result<(), sxb_canonical::CanonicalError>, label: &str) -> Result<(), String> {
    result.map_err(|error| format!("{label}: {error}"))
}

fn hash_writer(domain: &str) -> Result<CanonicalWriter, String> {
    CanonicalWriter::new(domain).map_err(|error| format!("participant hash writer failed: {error}"))
}

fn encode_context_binary(value: &ParticipantMarketContextV1) -> Result<Vec<u8>, String> {
    let mut writer = BinaryWriter::default();
    writer.write_i32(MAGIC);
    writer.write_i32(VERSION);
    write_open_input(&mut writer, &value.open_input)?;
    write_flow_state(&mut writer, &value.flow_state)?;
    write_flow_policy(&mut writer, &value.flow_policy)?;
    write_conflict_state(&mut writer, &value.conflict_state)?;
    let count = i32::try_from(value.source_signals.len())
        .map_err(|_| "participant source signal count exceeds i32".to_owned())?;
    writer.write_i32(count);
    for signal in &value.source_signals {
        write_signal(&mut writer, signal)?;
    }
    Ok(writer.bytes)
}

fn write_open_input(
    output: &mut BinaryWriter,
    value: &ParticipantMarketOpenInputV1,
) -> Result<(), String> {
    output.write_i32(
        i32::try_from(value.schema_version)
            .map_err(|_| "open schemaVersion overflow".to_owned())?,
    );
    output.write_utf(&value.input_id)?;
    output.write_utf(&value.instrument_id)?;
    output.write_utf(&value.instrument_spec_hash)?;
    output.write_i64(to_i64(value.day_id)?);
    output.write_utf(&value.generation_id)?;
    output.write_i64(value.seed);
    output.write_utf(&value.config_hash)?;
    output.write_i64(to_i64(value.participant_policy_version)?);
    output.write_i64(to_i64(value.instrument_state_version)?);
    output.write_utf(&value.participant_state_hash)?;
    output.write_optional_utf(value.previous_day_summary_hash.as_deref())?;
    output.write_utf(&value.market_open_base_snapshot_hash)?;
    output.write_i32(
        i32::try_from(value.canonical_encoding_version)
            .map_err(|_| "open canonicalEncodingVersion overflow".to_owned())?,
    );
    output.write_i64(value.retail_activity_delta_ppm);
    output.write_i64(value.institution_activity_delta_ppm);
    output.write_i64(value.faction_activity_delta_ppm);
    output.write_i64(value.retail_participation_ppm);
    output.write_i64(value.institution_participation_ppm);
    output.write_i64(value.faction_participation_ppm);
    output.write_i64(value.external_flow_pressure_bps);
    output.write_i64(value.attention_ppm);
    output.write_i64(value.liquidity_stress_ppm);
    output.write_i64(value.borrow_supply_hint_units);
    output.write_utf(value.data_quality.persisted_name())
}

fn write_flow_state(
    output: &mut BinaryWriter,
    value: &ParticipantFlowStateV1,
) -> Result<(), String> {
    output.write_i32(
        i32::try_from(value.schema_version)
            .map_err(|_| "state schemaVersion overflow".to_owned())?,
    );
    output.write_i32(
        i32::try_from(value.canonical_encoding_version)
            .map_err(|_| "state canonicalEncodingVersion overflow".to_owned())?,
    );
    output.write_utf(&value.instrument_id)?;
    output.write_i64(to_i64(value.day_id)?);
    output.write_i64(to_i64(value.state_version)?);
    output.write_utf(&value.participant_model_version)?;
    output.write_utf(&value.source_generation)?;
    output.write_i64(value.retail_attention_ppm);
    output.write_i64(value.retail_sentiment_ppm);
    output.write_i64(value.institution_valuation_gap_ppm);
    output.write_i64(value.institution_target_exposure_ppm);
    output.write_i64(value.institution_rebalance_rate_ppm);
    output.write_i64(value.faction_budget_units);
    output.write_i64(value.faction_strategic_target_ppm);
    output.write_i64(value.faction_strategic_pressure_bps);
    output.write_i64(value.external_savings_rate_ppm);
    output.write_i64(value.external_withdrawal_rate_ppm);
    output.write_utf(&value.last_policy_hash)
}

fn write_flow_policy(
    output: &mut BinaryWriter,
    value: &ParticipantFlowPolicyV1,
) -> Result<(), String> {
    output.write_i32(
        i32::try_from(value.schema_version)
            .map_err(|_| "policy schemaVersion overflow".to_owned())?,
    );
    output.write_i32(
        i32::try_from(value.canonical_encoding_version)
            .map_err(|_| "policy canonicalEncodingVersion overflow".to_owned())?,
    );
    output.write_i64(to_i64(value.participant_policy_version)?);
    output.write_utf(&value.model_version)?;
    output.write_i64(value.retail_sentiment_weight_ppm);
    output.write_i64(value.institution_rebalance_weight_ppm);
    output.write_i64(value.faction_activation_weight_ppm);
    output.write_i64(value.retail_pressure_weight_bps);
    output.write_i64(value.institution_pressure_weight_bps);
    output.write_i64(value.faction_pressure_weight_bps);
    output.write_i64(value.pressure_cap_bps);
    output.write_i64(value.base_liquidity_stress_ppm);
    output.write_i64(value.retail_stress_weight_ppm);
    output.write_i64(value.institution_stress_weight_ppm);
    output.write_i64(value.faction_stress_weight_ppm);
    output.write_i64(value.stress_cap_ppm);
    output.write_i64(value.institution_rebalance_rate_cap_ppm);
    output.write_i64(value.faction_budget_cap_units);
    output.write_i64(value.external_flow_influence_ppm);
    Ok(())
}

fn write_conflict_state(
    output: &mut BinaryWriter,
    value: &ConflictAdaptationStateV1,
) -> Result<(), String> {
    output.write_i32(
        i32::try_from(value.schema_version)
            .map_err(|_| "conflict schemaVersion overflow".to_owned())?,
    );
    output.write_i32(
        i32::try_from(value.canonical_encoding_version)
            .map_err(|_| "conflict canonicalEncodingVersion overflow".to_owned())?,
    );
    output.write_utf(&value.instrument_id)?;
    output.write_i64(to_i64(value.day_id)?);
    output.write_i64(to_i64(value.state_version)?);
    output.write_utf(&value.policy_hash)?;
    output.write_i64(value.war_intensity_ppm);
    output.write_i64(value.expected_war_risk_bps);
    output.write_i64(value.war_adaptation_ppm);
    output.write_i64(value.war_fatigue_ppm);
    output.write_i64(value.material_damage_surprise_bps);
    output.write_i32(
        i32::try_from(value.applied_damage_source_hashes.len())
            .map_err(|_| "conflict damage source count exceeds i32".to_owned())?,
    );
    for hash in &value.applied_damage_source_hashes {
        output.write_utf(hash)?;
    }
    Ok(())
}

fn write_signal(output: &mut BinaryWriter, value: &PublicMarketSignalV1) -> Result<(), String> {
    output.write_i32(
        i32::try_from(value.schema_version)
            .map_err(|_| "signal schemaVersion overflow".to_owned())?,
    );
    output.write_i32(
        i32::try_from(value.canonical_encoding_version)
            .map_err(|_| "signal canonicalEncodingVersion overflow".to_owned())?,
    );
    output.write_utf(value.kind.persisted_name())?;
    output.write_utf(&value.source_id)?;
    output.write_i64(to_i64(value.source_day)?);
    output.write_utf(&value.market_id)?;
    output.write_utf(&value.faction_id)?;
    output.write_optional_utf(value.related_commodity_id.as_deref())?;
    output.write_i64(value.attention_delta_ppm);
    output.write_i64(value.pressure_delta_bps);
    output.write_i64(value.faction_activation_ppm);
    output.write_i64(value.liquidity_reduction_ppm);
    output.write_i64(value.source_weight_ppm);
    output.write_optional_i64(value.capacity_loss_ppm);
    output.write_optional_i64(value.output_loss_ppm);
    output.write_optional_i64(value.route_disruption_ppm);
    output.write_optional_i64(value.market_access_loss_ppm);
    output.write_optional_i64(value.expected_damage_bps);
    output.write_optional_i64(value.war_intensity_ppm);
    output.write_i32(value.expires_after_days);
    Ok(())
}

#[derive(Default)]
struct BinaryWriter {
    bytes: Vec<u8>,
}

impl BinaryWriter {
    fn write_i32(&mut self, value: i32) {
        self.bytes.extend_from_slice(&value.to_be_bytes());
    }

    fn write_i64(&mut self, value: i64) {
        self.bytes.extend_from_slice(&value.to_be_bytes());
    }

    fn write_bool(&mut self, value: bool) {
        self.bytes.push(u8::from(value));
    }

    fn write_optional_utf(&mut self, value: Option<&str>) -> Result<(), String> {
        self.write_bool(value.is_some());
        if let Some(value) = value {
            self.write_utf(value)?;
        }
        Ok(())
    }

    fn write_optional_i64(&mut self, value: Option<i64>) {
        self.write_bool(value.is_some());
        if let Some(value) = value {
            self.write_i64(value);
        }
    }

    fn write_utf(&mut self, value: &str) -> Result<(), String> {
        let units: Vec<u16> = value.encode_utf16().collect();
        let encoded_len = units.iter().try_fold(0_usize, |total, unit| {
            let bytes = if *unit == 0 {
                2
            } else if *unit <= 0x7f {
                1
            } else if *unit <= 0x7ff {
                2
            } else {
                3
            };
            total
                .checked_add(bytes)
                .ok_or("participant UTF length overflow")
        })?;
        let length = u16::try_from(encoded_len)
            .map_err(|_| "participant UTF value is too long".to_owned())?;
        self.bytes.extend_from_slice(&length.to_be_bytes());
        for unit in units {
            if unit == 0 {
                self.bytes.extend_from_slice(&[0xc0, 0x80]);
            } else if unit <= 0x7f {
                self.bytes.push(u8::try_from(unit).unwrap_or(0));
            } else if unit <= 0x7ff {
                self.bytes
                    .push(0xc0 | u8::try_from((unit >> 6) & 0x1f).unwrap_or(0));
                self.bytes
                    .push(0x80 | u8::try_from(unit & 0x3f).unwrap_or(0));
            } else {
                self.bytes
                    .push(0xe0 | u8::try_from((unit >> 12) & 0x0f).unwrap_or(0));
                self.bytes
                    .push(0x80 | u8::try_from((unit >> 6) & 0x3f).unwrap_or(0));
                self.bytes
                    .push(0x80 | u8::try_from(unit & 0x3f).unwrap_or(0));
            }
        }
        Ok(())
    }
}

struct BinaryReader<'a> {
    bytes: &'a [u8],
    offset: usize,
}

impl<'a> BinaryReader<'a> {
    const fn new(bytes: &'a [u8]) -> Self {
        Self { bytes, offset: 0 }
    }

    fn remaining(&self) -> usize {
        self.bytes.len().saturating_sub(self.offset)
    }

    fn read_exact(&mut self, length: usize, label: &str) -> Result<&'a [u8], String> {
        let end = self
            .offset
            .checked_add(length)
            .ok_or_else(|| format!("{label} length overflow"))?;
        let value = self
            .bytes
            .get(self.offset..end)
            .ok_or_else(|| format!("{label} is truncated"))?;
        self.offset = end;
        Ok(value)
    }

    fn read_i32(&mut self, label: &str) -> Result<i32, String> {
        let bytes = self.read_exact(4, label)?;
        let array: [u8; 4] = bytes
            .try_into()
            .map_err(|_| format!("{label} integer decode failed"))?;
        Ok(i32::from_be_bytes(array))
    }

    fn read_i64(&mut self, label: &str) -> Result<i64, String> {
        let bytes = self.read_exact(8, label)?;
        let array: [u8; 8] = bytes
            .try_into()
            .map_err(|_| format!("{label} long decode failed"))?;
        Ok(i64::from_be_bytes(array))
    }

    fn read_bool(&mut self, label: &str) -> Result<bool, String> {
        let value = *self
            .read_exact(1, label)?
            .first()
            .ok_or_else(|| format!("{label} boolean is missing"))?;
        match value {
            0 => Ok(false),
            1 => Ok(true),
            _ => Err(format!("{label} boolean marker is invalid")),
        }
    }

    fn read_count(&mut self, label: &str, minimum_bytes_per_item: usize) -> Result<usize, String> {
        let count = self.read_i32(label)?;
        let count = usize::try_from(count).map_err(|_| format!("{label} is negative"))?;
        let minimum_bytes = minimum_bytes_per_item.max(1);
        let maximum = self
            .remaining()
            .checked_div(minimum_bytes)
            .ok_or_else(|| format!("{label} capacity check failed"))?;
        if count > maximum {
            return Err(format!("{label} exceeds remaining payload capacity"));
        }
        Ok(count)
    }

    fn read_optional_modified_utf8(&mut self, label: &str) -> Result<Option<String>, String> {
        if !self.read_bool(label)? {
            return Ok(None);
        }
        self.read_modified_utf8(label).map(Some)
    }

    fn read_modified_utf8(&mut self, label: &str) -> Result<String, String> {
        let length_bytes = self.read_exact(2, label)?;
        let length_array: [u8; 2] = length_bytes
            .try_into()
            .map_err(|_| format!("{label} UTF length decode failed"))?;
        let length = usize::from(u16::from_be_bytes(length_array));
        let bytes = self.read_exact(length, label)?;
        let mut units = Vec::new();
        let mut index = 0_usize;
        while index < bytes.len() {
            let first = *bytes
                .get(index)
                .ok_or_else(|| format!("{label} UTF byte is missing"))?;
            index = index.saturating_add(1);
            if (0x01..=0x7f).contains(&first) {
                units.push(u16::from(first));
            } else if first & 0xe0 == 0xc0 {
                let second = utf_continuation(bytes, &mut index, label)?;
                let decoded = (u16::from(first & 0x1f) << 6) | u16::from(second);
                if decoded != 0 && decoded < 0x80 {
                    return Err(format!("{label} UTF encoding is overlong"));
                }
                units.push(decoded);
            } else if first & 0xf0 == 0xe0 {
                let second = utf_continuation(bytes, &mut index, label)?;
                let third = utf_continuation(bytes, &mut index, label)?;
                let decoded =
                    (u16::from(first & 0x0f) << 12) | (u16::from(second) << 6) | u16::from(third);
                if decoded < 0x0800 {
                    return Err(format!("{label} UTF encoding is overlong"));
                }
                units.push(decoded);
            } else {
                return Err(format!("{label} UTF encoding is invalid"));
            }
        }
        String::from_utf16(&units).map_err(|_| format!("{label} contains an unpaired surrogate"))
    }

    fn finish(&self, message: &str) -> Result<(), String> {
        if self.remaining() == 0 {
            Ok(())
        } else {
            Err(message.to_owned())
        }
    }
}

fn utf_continuation(bytes: &[u8], index: &mut usize, label: &str) -> Result<u8, String> {
    let value = *bytes
        .get(*index)
        .ok_or_else(|| format!("{label} UTF encoding is truncated"))?;
    *index = index.saturating_add(1);
    if value & 0xc0 != 0x80 {
        return Err(format!("{label} UTF continuation is invalid"));
    }
    Ok(value & 0x3f)
}

fn decode_base64_canonical(source: &str) -> Result<Vec<u8>, String> {
    let bytes = source.as_bytes();
    if bytes.is_empty() {
        return Ok(Vec::new());
    }
    if bytes.len() % 4 != 0 {
        return Err("participant context Base64 length is invalid".to_owned());
    }
    let padding = if bytes.ends_with(b"==") {
        2
    } else if bytes.ends_with(b"=") {
        1
    } else {
        0
    };
    let decoded_len = bytes
        .len()
        .checked_div(4)
        .and_then(|groups| groups.checked_mul(3))
        .and_then(|length| length.checked_sub(padding))
        .ok_or_else(|| "participant context Base64 length overflow".to_owned())?;
    let mut output = Vec::new();
    output
        .try_reserve_exact(decoded_len)
        .map_err(|_| "participant context Base64 allocation failed".to_owned())?;
    for (quartet_index, quartet) in bytes.chunks_exact(4).enumerate() {
        let final_quartet = quartet_index.saturating_add(1) == bytes.len() / 4;
        let third_padding = quartet.get(2) == Some(&b'=');
        let fourth_padding = quartet.get(3) == Some(&b'=');
        let valid_padding = if !final_quartet {
            !third_padding && !fourth_padding
        } else {
            match padding {
                0 => !third_padding && !fourth_padding,
                1 => !third_padding && fourth_padding,
                2 => third_padding && fourth_padding,
                _ => false,
            }
        };
        if !valid_padding {
            return Err("participant context Base64 padding is invalid".to_owned());
        }
        let first = base64_value(*quartet.first().unwrap_or(&0))?;
        let second = base64_value(*quartet.get(1).unwrap_or(&0))?;
        let third = if third_padding {
            0
        } else {
            base64_value(*quartet.get(2).unwrap_or(&0))?
        };
        let fourth = if fourth_padding {
            0
        } else {
            base64_value(*quartet.get(3).unwrap_or(&0))?
        };
        if fourth_padding && third & 0x03 != 0 {
            return Err("participant context Base64 has non-zero padding bits".to_owned());
        }
        if third_padding && second & 0x0f != 0 {
            return Err("participant context Base64 has non-zero padding bits".to_owned());
        }
        let combined = (u32::from(first) << 18)
            | (u32::from(second) << 12)
            | (u32::from(third) << 6)
            | u32::from(fourth);
        output.push(u8::try_from((combined >> 16) & 0xff).map_err(|_| "Base64 byte overflow")?);
        if !third_padding {
            output.push(u8::try_from((combined >> 8) & 0xff).map_err(|_| "Base64 byte overflow")?);
        }
        if !fourth_padding {
            output.push(u8::try_from(combined & 0xff).map_err(|_| "Base64 byte overflow")?);
        }
    }
    Ok(output)
}

fn base64_value(value: u8) -> Result<u8, String> {
    match value {
        b'A'..=b'Z' => value
            .checked_sub(b'A')
            .ok_or_else(|| "participant context Base64 character is invalid".to_owned()),
        b'a'..=b'z' => value
            .checked_sub(b'a')
            .and_then(|offset| offset.checked_add(26))
            .ok_or_else(|| "participant context Base64 character is invalid".to_owned()),
        b'0'..=b'9' => value
            .checked_sub(b'0')
            .and_then(|offset| offset.checked_add(52))
            .ok_or_else(|| "participant context Base64 character is invalid".to_owned()),
        b'+' => Ok(62),
        b'/' => Ok(63),
        _ => Err("participant context Base64 character is invalid".to_owned()),
    }
}

fn encode_base64(source: &[u8]) -> String {
    let mut output = String::with_capacity(
        source
            .len()
            .saturating_add(2)
            .saturating_div(3)
            .saturating_mul(4),
    );
    for chunk in source.chunks(3) {
        let first = chunk.first().copied().unwrap_or(0);
        let second = chunk.get(1).copied().unwrap_or(0);
        let third = chunk.get(2).copied().unwrap_or(0);
        push_base64(&mut output, first >> 2);
        push_base64(&mut output, ((first & 0x03) << 4) | (second >> 4));
        if chunk.len() > 1 {
            push_base64(&mut output, ((second & 0x0f) << 2) | (third >> 6));
        } else {
            output.push('=');
        }
        if chunk.len() > 2 {
            push_base64(&mut output, third & 0x3f);
        } else {
            output.push('=');
        }
    }
    output
}

fn push_base64(output: &mut String, value: u8) {
    if let Some(character) = BASE64_ALPHABET.get(usize::from(value & 0x3f)).copied() {
        output.push(char::from(character));
    }
}

fn require_version(value: i32, label: &str) -> Result<u32, String> {
    if value != VERSION {
        return Err(format!("{label} must be 1"));
    }
    u32::try_from(value).map_err(|_| format!("{label} is invalid"))
}

fn non_negative_u32(value: i32, label: &str) -> Result<u32, String> {
    u32::try_from(value).map_err(|_| format!("{label} must be non-negative"))
}

fn non_negative_u64(value: i64, label: &str) -> Result<u64, String> {
    u64::try_from(value).map_err(|_| format!("{label} must be non-negative"))
}

fn to_i64(value: u64) -> Result<i64, String> {
    i64::try_from(value).map_err(|_| "participant integer exceeds signed long".to_owned())
}

fn require_instrument_id(value: String) -> Result<String, String> {
    require_lower_identifier(value, "instrument ID", 64)
}

fn require_stable_id(value: String) -> Result<String, String> {
    require_lower_identifier(value, "stable ID", 96)
}

fn require_lower_identifier(value: String, label: &str, maximum: usize) -> Result<String, String> {
    let bytes = value.as_bytes();
    let Some(first) = bytes.first() else {
        return Err(format!("{label} must not be empty"));
    };
    if bytes.len() > maximum
        || !first.is_ascii_lowercase()
        || !bytes.get(1..).unwrap_or(&[]).iter().all(|byte| {
            byte.is_ascii_lowercase()
                || byte.is_ascii_digit()
                || matches!(*byte, b'_' | b'.' | b':' | b'-')
        })
    {
        return Err(format!("{label} is not canonical"));
    }
    Ok(value)
}

fn require_generation_id(value: String) -> Result<String, String> {
    if value.len() != 10 || !value.bytes().all(|byte| byte.is_ascii_digit()) {
        return Err("generation ID must be ten digits".to_owned());
    }
    Ok(value)
}

fn require_hash(value: String, label: &str) -> Result<String, String> {
    if value.len() != 64
        || !value
            .bytes()
            .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
    {
        return Err(format!("{label} must be a lower-case SHA-256 value"));
    }
    Ok(value)
}

fn require_ppm_range(value: i64, label: &str) -> Result<i64, String> {
    if !(RATE_PPM_MIN..=RATE_PPM_MAX).contains(&value) {
        return Err(format!("{label} is outside ppm range"));
    }
    Ok(value)
}

fn require_unit_interval(value: i64, label: &str) -> Result<i64, String> {
    if !(0..=UNIT_INTERVAL_MAX).contains(&value) {
        return Err(format!("{label} must be in [0, 1000000]"));
    }
    Ok(value)
}

fn require_bps_range(value: i64, label: &str) -> Result<i64, String> {
    if !(RATE_BPS_MIN..=RATE_BPS_MAX).contains(&value) {
        return Err(format!("{label} is outside bps range"));
    }
    Ok(value)
}

fn require_non_negative_bps(value: i64, label: &str) -> Result<i64, String> {
    if !(0..=RATE_BPS_MAX).contains(&value) {
        return Err(format!("{label} must be non-negative bps"));
    }
    Ok(value)
}

fn require_quantity(value: i64, label: &str) -> Result<i64, String> {
    if !(0..=QUANTITY_MAX).contains(&value) {
        return Err(format!("{label} is outside quantity range"));
    }
    Ok(value)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hash64(character: char) -> String {
        character.to_string().repeat(64)
    }

    fn fixture_policy() -> Result<ParticipantFlowPolicyV1, String> {
        let mut policy = ParticipantFlowPolicyV1 {
            schema_version: 1,
            canonical_encoding_version: 1,
            participant_policy_version: 2,
            model_version: "participant-flow-v2".to_owned(),
            retail_sentiment_weight_ppm: 500_000,
            institution_rebalance_weight_ppm: 800_000,
            faction_activation_weight_ppm: 700_000,
            retail_pressure_weight_bps: 5_000,
            institution_pressure_weight_bps: 4_000,
            faction_pressure_weight_bps: 3_000,
            pressure_cap_bps: 100_000,
            base_liquidity_stress_ppm: 50_000,
            retail_stress_weight_ppm: 200_000,
            institution_stress_weight_ppm: 250_000,
            faction_stress_weight_ppm: 150_000,
            stress_cap_ppm: 900_000,
            institution_rebalance_rate_cap_ppm: 100_000,
            faction_budget_cap_units: 10_000,
            external_flow_influence_ppm: 100_000,
            policy_hash: String::new(),
        };
        policy.policy_hash = compute_flow_policy_hash(&policy)?;
        Ok(policy)
    }

    fn fixture_state(
        policy: Option<&ParticipantFlowPolicyV1>,
    ) -> Result<ParticipantFlowStateV1, String> {
        let default_policy = policy.is_none().then(fixture_policy).transpose()?;
        let policy = policy
            .or(default_policy.as_ref())
            .ok_or("fixture policy missing")?;
        let mut state = ParticipantFlowStateV1 {
            schema_version: 1,
            canonical_encoding_version: 1,
            instrument_id: "equity:a".to_owned(),
            day_id: 42,
            state_version: 7,
            participant_model_version: policy.model_version.clone(),
            source_generation: "0000000001".to_owned(),
            retail_attention_ppm: 600_000,
            retail_sentiment_ppm: 400_000,
            institution_valuation_gap_ppm: -200_000,
            institution_target_exposure_ppm: 800_000,
            institution_rebalance_rate_ppm: 0,
            faction_budget_units: 5_000,
            faction_strategic_target_ppm: 750_000,
            faction_strategic_pressure_bps: 25_000,
            external_savings_rate_ppm: 100_000,
            external_withdrawal_rate_ppm: 50_000,
            last_policy_hash: policy.policy_hash.clone(),
            state_hash: String::new(),
        };
        state.state_hash = compute_flow_state_hash(&state)?;
        Ok(state)
    }

    fn fixture_open(
        state: &ParticipantFlowStateV1,
    ) -> Result<ParticipantMarketOpenInputV1, String> {
        let current = ParticipantOpenInput::new(
            1,
            "participant.open.0001".to_owned(),
            state.instrument_id.clone(),
            hash64('b'),
            state.day_id,
            state.source_generation.clone(),
            -20_261_201,
            hash64('c'),
            2,
            9,
            state.state_hash.clone(),
            None,
            hash64('f'),
            1,
            RatePpm::from_ppm(-250_000).map_err(|error| error.to_string())?,
            RatePpm::from_ppm(100_000).map_err(|error| error.to_string())?,
            RatePpm::from_ppm(0).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(500_000).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(300_000).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(200_000).map_err(|error| error.to_string())?,
            RateBps::from_minor_units(-12_345).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(750_000).map_err(|error| error.to_string())?,
            RatePpm::from_unit_interval(250_000).map_err(|error| error.to_string())?,
            Quantity::from_units(1_000).map_err(|error| error.to_string())?,
            DataQuality::Valid,
        )
        .map_err(|error| error.to_string())?;
        Ok(ParticipantMarketOpenInputV1 {
            schema_version: current.schema_version(),
            input_id: current.input_id().to_owned(),
            instrument_id: current.instrument_id().to_owned(),
            instrument_spec_hash: current.instrument_spec_hash().to_owned(),
            day_id: current.day_id(),
            generation_id: current.generation_id().to_owned(),
            seed: current.seed(),
            config_hash: current.config_hash().to_owned(),
            participant_policy_version: current.participant_policy_version(),
            instrument_state_version: current.instrument_state_version(),
            participant_state_hash: current.participant_state_hash().to_owned(),
            previous_day_summary_hash: current.previous_day_summary_hash().map(str::to_owned),
            market_open_base_snapshot_hash: current.market_open_base_snapshot_hash().to_owned(),
            canonical_encoding_version: current.canonical_encoding_version(),
            retail_activity_delta_ppm: current.retail_activity_delta_ppm().ppm(),
            institution_activity_delta_ppm: current.institution_activity_delta_ppm().ppm(),
            faction_activity_delta_ppm: current.faction_activity_delta_ppm().ppm(),
            retail_participation_ppm: current.retail_participation_ppm().ppm(),
            institution_participation_ppm: current.institution_participation_ppm().ppm(),
            faction_participation_ppm: current.faction_participation_ppm().ppm(),
            external_flow_pressure_bps: current.external_flow_pressure_bps().minor_units(),
            attention_ppm: current.attention_ppm().ppm(),
            liquidity_stress_ppm: current.liquidity_stress_ppm().ppm(),
            borrow_supply_hint_units: current.borrow_supply_hint_units().units(),
            data_quality: ParticipantDataQualityV1::Valid,
            input_hash: current.input_hash().to_owned(),
        })
    }

    fn fixture_conflict(
        policy: &ParticipantFlowPolicyV1,
    ) -> Result<ConflictAdaptationStateV1, String> {
        let mut conflict = ConflictAdaptationStateV1 {
            schema_version: 1,
            canonical_encoding_version: 1,
            instrument_id: "equity:a".to_owned(),
            day_id: 42,
            state_version: 7,
            policy_hash: policy.policy_hash.clone(),
            war_intensity_ppm: 800_000,
            expected_war_risk_bps: 15_000_000,
            war_adaptation_ppm: 10_000,
            war_fatigue_ppm: 5_000,
            material_damage_surprise_bps: 15_014_000,
            applied_damage_source_hashes: vec![hash64('1'), hash64('2')],
            state_hash: String::new(),
        };
        conflict.state_hash = compute_conflict_state_hash(&conflict)?;
        Ok(conflict)
    }

    fn fixture_signal(suffix: &str) -> Result<PublicMarketSignalV1, String> {
        let mut signal = PublicMarketSignalV1 {
            schema_version: 1,
            canonical_encoding_version: 1,
            kind: ParticipantPublicSignalKindV1::CommodityDeficit,
            source_id: format!("signal-{suffix}"),
            source_day: 42,
            market_id: "market-placeholder".to_owned(),
            faction_id: "faction-placeholder".to_owned(),
            related_commodity_id: Some("commodity-placeholder".to_owned()),
            attention_delta_ppm: 10_000,
            pressure_delta_bps: -100_000,
            faction_activation_ppm: 100_000,
            liquidity_reduction_ppm: 20_000,
            source_weight_ppm: 500_000,
            capacity_loss_ppm: Some(300_000),
            output_loss_ppm: Some(400_000),
            route_disruption_ppm: Some(100_000),
            market_access_loss_ppm: None,
            expected_damage_bps: Some(5_000_000),
            war_intensity_ppm: Some(600_000),
            expires_after_days: 2,
            source_hash: String::new(),
        };
        signal.source_hash = compute_signal_hash(&signal)?;
        Ok(signal)
    }

    fn fixture_context() -> Result<ParticipantMarketContextV1, String> {
        let policy = fixture_policy()?;
        let state = fixture_state(Some(&policy))?;
        let open = fixture_open(&state)?;
        let conflict = fixture_conflict(&policy)?;
        let mut signals = vec![fixture_signal("b")?, fixture_signal("a")?];
        signals.sort_by(|left, right| left.source_hash.cmp(&right.source_hash));
        finalize_fixture(open, state, policy, conflict, signals)
    }

    fn finalize_fixture(
        open: ParticipantMarketOpenInputV1,
        state: ParticipantFlowStateV1,
        policy: ParticipantFlowPolicyV1,
        conflict: ConflictAdaptationStateV1,
        signals: Vec<PublicMarketSignalV1>,
    ) -> Result<ParticipantMarketContextV1, String> {
        let context_hash = compute_context_hash(&open, &state, &policy, &conflict, &signals)?;
        let mut context = ParticipantMarketContextV1 {
            open_input: open,
            flow_state: state,
            flow_policy: policy,
            conflict_state: conflict,
            source_signals: signals,
            context_hash,
            canonical_payload: String::new(),
        };
        context.canonical_payload = format!(
            "{PREFIX}{}",
            encode_base64(&encode_context_binary(&context)?)
        );
        Ok(context)
    }

    fn encode_mutated_context(context: &ParticipantMarketContextV1) -> Result<String, String> {
        Ok(format!(
            "{PREFIX}{}",
            encode_base64(&encode_context_binary(context)?)
        ))
    }

    fn decode_binary_payload(payload: &str) -> Vec<u8> {
        decode_base64_canonical(payload.strip_prefix(PREFIX).unwrap_or(payload)).unwrap_or_default()
    }

    fn payload_from_binary(binary: &[u8]) -> String {
        format!("{PREFIX}{}", encode_base64(binary))
    }

    fn find_subslice(haystack: &[u8], needle: &[u8]) -> Option<usize> {
        haystack
            .windows(needle.len())
            .position(|window| window == needle)
    }

    #[test]
    fn canonical_fixture_round_trips_and_matches_frozen_hashes(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let context = fixture_context().map_err(std::io::Error::other)?;
        let decoded = decode_participant_market_context_v1(&context.canonical_payload)
            .map_err(|error| error.to_string())?;
        assert_eq!(decoded, context);
        assert_eq!(
            context.flow_policy.policy_hash,
            "004d8e075ac1304c2aae5c32144acf2dbc32917a178dede5e6a1db45c178cd8d"
        );
        assert_eq!(
            context.flow_state.state_hash,
            "1728e2572c151dbff09807e2ef318d3950204ac16d7d7da6ae78a10a29ebe7fd"
        );
        assert_eq!(
            context.open_input.input_hash,
            "0334c733758098d6f0f519db24523804b48c1906d443dff07cbb90cbdbcd9ae5"
        );
        assert_eq!(
            context.conflict_state.state_hash,
            "f7d2b964e2f2f9a7fa693eb16f84713bd0f21ac269e0533332efeb84314c06a5"
        );
        assert_eq!(
            context.source_signals[0].source_hash,
            "afa3f058b2c487bb7e4e568d3ce7f87c059b2db42b8e5e185f650deaaf9fd2bb"
        );
        assert_eq!(
            context.source_signals[1].source_hash,
            "fd387562bcba65492e0f2647dff630ff98bca5a6acca2922b7a678f0f4d1308b"
        );
        assert_eq!(
            context.context_hash,
            "c2e1d1770230406a532f250e84301e24f73e40ca09bae0320ed1f9abec1abef9"
        );
        assert_eq!(context.canonical_payload, FROZEN_PAYLOAD);
        Ok(())
    }

    #[test]
    fn fixture_payload_prefix_is_pinned() -> Result<(), Box<dyn std::error::Error>> {
        let context = fixture_context().map_err(std::io::Error::other)?;
        assert!(context.canonical_payload.starts_with("SXB-PMC-1:U0JYUA"));
        Ok(())
    }

    #[test]
    fn rejects_prefix_magic_version_trailing_and_truncation() -> Result<(), String> {
        let context = fixture_context()?;
        let binary = decode_binary_payload(&context.canonical_payload);

        assert!(decode_participant_market_context_v1(&format!(
            "SXB-PMC-2:{}",
            context.canonical_payload.trim_start_matches(PREFIX)
        ))
        .is_err());
        assert!(decode_participant_market_context_v1("not-a-payload").is_err());

        let mut bad_magic = binary.clone();
        bad_magic[0] ^= 0x01;
        assert!(decode_participant_market_context_v1(&payload_from_binary(&bad_magic)).is_err());

        let mut bad_version = binary.clone();
        bad_version[7] = 2;
        assert!(decode_participant_market_context_v1(&payload_from_binary(&bad_version)).is_err());

        let mut trailing = binary.clone();
        trailing.push(0);
        assert!(decode_participant_market_context_v1(&payload_from_binary(&trailing)).is_err());

        for length in 0..binary.len() {
            assert!(
                decode_participant_market_context_v1(&payload_from_binary(&binary[..length]))
                    .is_err(),
                "truncated payload length {length} unexpectedly accepted"
            );
        }
        Ok(())
    }

    #[test]
    fn rejects_bad_base64_characters_length_padding_and_bits() -> Result<(), String> {
        let context = fixture_context()?;
        let encoded = context.canonical_payload.trim_start_matches(PREFIX);
        for bad in [
            format!("{PREFIX}{encoded}A"),
            format!("{PREFIX}U0JY$A=="),
            format!("{PREFIX}U0JY==U0"),
            format!("{PREFIX}U0JYUB=="),
            format!("{PREFIX}U0JY===="),
        ] {
            assert!(
                decode_participant_market_context_v1(&bad).is_err(),
                "bad base64 unexpectedly accepted: {bad}"
            );
        }
        Ok(())
    }

    #[test]
    fn base64_round_trips_all_padding_lengths_and_rejects_nonzero_bits() -> Result<(), String> {
        for bytes in [
            Vec::new(),
            vec![0],
            vec![0, 1],
            vec![0, 1, 2],
            vec![0, 1, 2, 255],
        ] {
            let encoded = encode_base64(&bytes);
            assert_eq!(decode_base64_canonical(&encoded)?, bytes);
        }
        assert_eq!(decode_base64_canonical("AA==")?, vec![0]);
        assert_eq!(decode_base64_canonical("AAA=")?, vec![0, 0]);
        assert!(decode_base64_canonical("AB==").is_err());
        assert!(decode_base64_canonical("AAB=").is_err());
        Ok(())
    }

    #[test]
    fn rejects_invalid_counts_relations_ranges_hashes_and_enums() -> Result<(), String> {
        let base = fixture_context()?;
        let mut no_signals = base.clone();
        no_signals.source_signals.clear();
        no_signals.context_hash = compute_context_hash(
            &no_signals.open_input,
            &no_signals.flow_state,
            &no_signals.flow_policy,
            &no_signals.conflict_state,
            &no_signals.source_signals,
        )?;
        let mut binary = decode_binary_payload(&encode_mutated_context(&no_signals)?);
        let count_start = binary.len() - 4;
        binary[count_start..].copy_from_slice(&(-1_i32).to_be_bytes());
        assert!(decode_participant_market_context_v1(&payload_from_binary(&binary)).is_err());
        binary[count_start..].copy_from_slice(&100_i32.to_be_bytes());
        assert!(decode_participant_market_context_v1(&payload_from_binary(&binary)).is_err());

        let mut reversed = base.clone();
        reversed.source_signals.reverse();
        reversed.context_hash = compute_context_hash(
            &reversed.open_input,
            &reversed.flow_state,
            &reversed.flow_policy,
            &reversed.conflict_state,
            &reversed.source_signals,
        )?;
        assert!(decode_participant_market_context_v1(&encode_mutated_context(&reversed)?).is_err());

        let mut duplicate_signal = base.clone();
        duplicate_signal.source_signals[1] = duplicate_signal.source_signals[0].clone();
        assert!(
            decode_participant_market_context_v1(&encode_mutated_context(&duplicate_signal)?)
                .is_err()
        );

        let mut duplicate_damage = base.clone();
        duplicate_damage.conflict_state.applied_damage_source_hashes =
            vec![hash64('1'), hash64('1')];
        duplicate_damage.conflict_state.state_hash =
            compute_conflict_state_hash(&duplicate_damage.conflict_state)?;
        assert!(
            decode_participant_market_context_v1(&encode_mutated_context(&duplicate_damage)?)
                .is_err()
        );

        let mut out_of_range = base.clone();
        out_of_range.flow_state.retail_attention_ppm = 1_000_001;
        out_of_range.flow_state.state_hash = compute_flow_state_hash(&out_of_range.flow_state)?;
        assert!(
            decode_participant_market_context_v1(&encode_mutated_context(&out_of_range)?).is_err()
        );

        let mut bad_hash = base.clone();
        bad_hash.open_input.instrument_spec_hash = "A".repeat(64);
        assert!(decode_participant_market_context_v1(&encode_mutated_context(&bad_hash)?).is_err());

        let mut relation = base;
        relation.open_input.instrument_id = "equity:b".to_owned();
        assert!(decode_participant_market_context_v1(&encode_mutated_context(&relation)?).is_err());
        Ok(())
    }

    #[test]
    fn rejects_invalid_modified_utf8_and_boolean_markers() -> Result<(), String> {
        let context = fixture_context()?;
        let binary = decode_binary_payload(&context.canonical_payload);
        let input_bytes = find_subslice(&binary, b"participant.open.0001")
            .ok_or_else(|| "open input id bytes are missing".to_owned())?;

        let mut invalid_first = binary.clone();
        invalid_first[input_bytes] = 0xff;
        assert!(
            decode_participant_market_context_v1(&payload_from_binary(&invalid_first)).is_err()
        );

        let mut overlong = binary.clone();
        overlong[input_bytes] = 0xc1;
        overlong[input_bytes + 1] = 0xaf;
        assert!(decode_participant_market_context_v1(&payload_from_binary(&overlong)).is_err());

        let mut bad_continuation = binary.clone();
        bad_continuation[input_bytes] = 0xc2;
        bad_continuation[input_bytes + 1] = b'A';
        assert!(
            decode_participant_market_context_v1(&payload_from_binary(&bad_continuation)).is_err()
        );

        let quality_bytes = find_subslice(&binary, b"VALID")
            .ok_or_else(|| "data quality bytes are missing".to_owned())?;
        let mut bad_enum = binary.clone();
        bad_enum[quality_bytes..quality_bytes + 5].copy_from_slice(b"BOGUS");
        assert!(decode_participant_market_context_v1(&payload_from_binary(&bad_enum)).is_err());

        let signal_kind_bytes = find_subslice(&binary, b"COMMODITY_DEFICIT")
            .ok_or_else(|| "signal kind bytes are missing".to_owned())?;
        let mut bad_signal_kind = binary.clone();
        bad_signal_kind[signal_kind_bytes..signal_kind_bytes + 17]
            .copy_from_slice(b"UNKNOWN_SIGNAL_XX");
        assert!(
            decode_participant_market_context_v1(&payload_from_binary(&bad_signal_kind)).is_err()
        );

        let mut reader = BinaryReader::new(&[2]);
        assert!(reader.read_bool("optional").is_err());
        Ok(())
    }

    #[test]
    fn modified_utf8_handles_nul_and_rejects_three_byte_overlong_and_surrogates(
    ) -> Result<(), String> {
        let mut writer = BinaryWriter::default();
        writer.write_utf("\0")?;
        assert_eq!(writer.bytes, [0, 2, 0xc0, 0x80]);
        let mut reader = BinaryReader::new(&writer.bytes);
        assert_eq!(reader.read_modified_utf8("utf")?, "\0");

        for invalid in [
            vec![0, 3, 0xe0, 0x80, 0x80],
            vec![0, 3, 0xed, 0xa0, 0x80],
            vec![0, 2, 0xc2],
            vec![0, 2, 0xc2, 0x41],
        ] {
            let mut reader = BinaryReader::new(&invalid);
            assert!(
                reader.read_modified_utf8("utf").is_err(),
                "invalid modified UTF-8 unexpectedly accepted: {invalid:?}"
            );
        }
        Ok(())
    }

    #[test]
    fn accepts_large_signal_and_damage_counts() -> Result<(), String> {
        let policy = fixture_policy()?;
        let state = fixture_state(Some(&policy))?;
        let open = fixture_open(&state)?;
        let mut conflict = fixture_conflict(&policy)?;
        conflict.applied_damage_source_hashes =
            (0..65).map(|value| format!("{value:064x}")).collect();
        conflict.state_hash = compute_conflict_state_hash(&conflict)?;
        let mut signals = Vec::new();
        for index in 0..129 {
            signals.push(fixture_signal(&format!("{index:03}"))?);
        }
        signals.sort_by(|left, right| left.source_hash.cmp(&right.source_hash));
        let context = finalize_fixture(open, state, policy, conflict, signals)?;
        let decoded = decode_participant_market_context_v1(&context.canonical_payload)
            .map_err(|error| error.to_string())?;
        assert_eq!(decoded.source_signals().len(), 129);
        assert_eq!(
            decoded.conflict_state().applied_damage_source_hashes.len(),
            65
        );
        Ok(())
    }

    const FROZEN_PAYLOAD: &str = "SXB-PMC-1:U0JYUAAAAAEAAAABABVwYXJ0aWNpcGFudC5vcGVuLjAwMDEACGVxdWl0eTphAEBiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiYmJiAAAAAAAAACoACjAwMDAwMDAwMDH//////srWrwBAY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjYwAAAAAAAAACAAAAAAAAAAkAQDE3MjhlMjU3MmMxNTFkYmZmMDk4MDdlMmVmMzE4ZDM5NTAyMDRhYzE2ZDdkN2RhNmFlNzhhMTBhMjllYmU3ZmQAAEBmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmZmAAAAAf///////C9wAAAAAAABhqAAAAAAAAAAAAAAAAAAB6EgAAAAAAAEk+AAAAAAAAMNQP///////8/HAAAAAAALcbAAAAAAAAPQkAAAAAAAAAPoAAVWQUxJRAAAAAEAAAABAAhlcXVpdHk6YQAAAAAAAAAqAAAAAAAAAAcAE3BhcnRpY2lwYW50LWZsb3ctdjIACjAwMDAwMDAwMDEAAAAAAAknwAAAAAAABhqA///////88sAAAAAAAAw1AAAAAAAAAAAAAAAAAAAAE4gAAAAAAAtxsAAAAAAAAGGoAAAAAAABhqAAAAAAAADDUABAMDA0ZDhlMDc1YWMxMzA0YzJhYWU1YzMyMTQ0YWNmMmRiYzMyOTE3YTE3OGRlZGU1ZTZhMWRiNDVjMTc4Y2Q4ZAAAAAEAAAABAAAAAAAAAAIAE3BhcnRpY2lwYW50LWZsb3ctdjIAAAAAAAehIAAAAAAADDUAAAAAAAAKrmAAAAAAAAATiAAAAAAAAA+gAAAAAAAAC7gAAAAAAAGGoAAAAAAAAMNQAAAAAAADDUAAAAAAAAPQkAAAAAAAAknwAAAAAAANu6AAAAAAAAGGoAAAAAAAACcQAAAAAAABhqAAAAABAAAAAQAIZXF1aXR5OmEAAAAAAAAAKgAAAAAAAAAHAEAwMDRkOGUwNzVhYzEzMDRjMmFhZTVjMzIxNDRhY2YyZGJjMzI5MTdhMTc4ZGVkZTVlNmExZGI0NWMxNzhjZDhkAAAAAAAMNQAAAAAAAOThwAAAAAAAACcQAAAAAAAAE4gAAAAAAOUYcAAAAAIAQDExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTExMTEAQDIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIAAAACAAAAAQAAAAEAEUNPTU1PRElUWV9ERUZJQ0lUAAhzaWduYWwtYgAAAAAAAAAqABJtYXJrZXQtcGxhY2Vob2xkZXIAE2ZhY3Rpb24tcGxhY2Vob2xkZXIBABVjb21tb2RpdHktcGxhY2Vob2xkZXIAAAAAAAAnEP///////nlgAAAAAAABhqAAAAAAAABOIAAAAAAAB6EgAQAAAAAABJPgAQAAAAAABhqAAQAAAAAAAYagAAEAAAAAAExLQAEAAAAAAAknwAAAAAIAAAABAAAAAQARQ09NTU9ESVRZX0RFRklDSVQACHNpZ25hbC1hAAAAAAAAACoAEm1hcmtldC1wbGFjZWhvbGRlcgATZmFjdGlvbi1wbGFjZWhvbGRlcgEAFWNvbW1vZGl0eS1wbGFjZWhvbGRlcgAAAAAAACcQ///////+eWAAAAAAAAGGoAAAAAAAAE4gAAAAAAAHoSABAAAAAAAEk+ABAAAAAAAGGoABAAAAAAABhqAAAQAAAAAATEtAAQAAAAAACSfAAAAAAg==";
}
