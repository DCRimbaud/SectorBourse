//! 参与者资金流默认策略与规范哈希。
//!
//! 职责：集中持有 v3 版本、模型身份、权重、压力上限和外部流影响，并按固定标签
//! 顺序派生 SHA-256。压力上限从旧版 10 bps 提升到 50 bps，用于让情绪反馈能形成
//! 可观察但仍受日开 5% 总护栏约束的多日超调；旧档保留其自身 v2 策略哈希，不重写。
//! 边界：只返回显式不可变策略事实，不读取游戏、市场、账户、订单或持久化状态。

use sxb_canonical::{CanonicalError, CanonicalWriter};

const POLICY_HASH_DOMAIN: &str = "PARTICIPANT_FLOW_POLICY_V1";

/// 默认参与者流策略规范编码失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum ParticipantFlowPolicyErrorV1 {
    /// 固定文本或字段长度无法编码。
    CanonicalEncoding,
}

impl ParticipantFlowPolicyErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::CanonicalEncoding => "SXB-PARTICIPANT-FLOW-POLICY-SERIALIZE",
        }
    }
}

/// 版本化参与者资金流默认策略的完整投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ParticipantFlowPolicyProjectionV1 {
    /// 模式版本。
    pub schema_version: u32,
    /// 规范编码版本。
    pub canonical_encoding_version: u32,
    /// 参与者策略版本。
    pub participant_policy_version: i64,
    /// 参与者模型标识。
    pub model_version: String,
    /// 零售情绪权重。
    pub retail_sentiment_weight_ppm: i64,
    /// 机构再平衡权重。
    pub institution_rebalance_weight_ppm: i64,
    /// 势力资金激活权重。
    pub faction_activation_weight_ppm: i64,
    /// 零售压力权重。
    pub retail_pressure_weight_bps: i64,
    /// 机构压力权重。
    pub institution_pressure_weight_bps: i64,
    /// 势力压力权重。
    pub faction_pressure_weight_bps: i64,
    /// 压力绝对值上限。
    pub pressure_cap_bps: i64,
    /// 基础流动性压力。
    pub base_liquidity_stress_ppm: i64,
    /// 零售流动性压力权重。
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
    /// 次日外部流影响。
    pub external_flow_influence_ppm: i64,
    /// 规范策略哈希。
    pub policy_hash: String,
}

/// 返回当前默认参与者资金流策略及其规范哈希。
pub fn default_participant_flow_policy(
) -> Result<ParticipantFlowPolicyProjectionV1, ParticipantFlowPolicyErrorV1> {
    let mut policy = ParticipantFlowPolicyProjectionV1 {
        schema_version: 1,
        canonical_encoding_version: 1,
        participant_policy_version: 3,
        model_version: "participant-flow-v3".to_owned(),
        retail_sentiment_weight_ppm: 500_000,
        institution_rebalance_weight_ppm: 800_000,
        faction_activation_weight_ppm: 700_000,
        retail_pressure_weight_bps: 5_000,
        institution_pressure_weight_bps: 4_000,
        faction_pressure_weight_bps: 3_000,
        // 50 bps 是单日公开参与者资金压力的玩法边界：足够表达情绪挤兑与超调，
        // 又远低于日开价格 5% 的最终护栏；旧档中的 10 bps 策略继续按其旧哈希解读。
        pressure_cap_bps: 500_000,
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
    policy.policy_hash = policy_hash(&policy)?;
    Ok(policy)
}

fn policy_hash(
    value: &ParticipantFlowPolicyProjectionV1,
) -> Result<String, ParticipantFlowPolicyErrorV1> {
    let mut writer = CanonicalWriter::new(POLICY_HASH_DOMAIN).map_err(map_canonical_error)?;
    writer
        .unsigned_int("schemaVersion", value.schema_version)
        .map_err(map_canonical_error)?;
    writer
        .unsigned_int("canonicalEncodingVersion", value.canonical_encoding_version)
        .map_err(map_canonical_error)?;
    writer
        .signed_long("participantPolicyVersion", value.participant_policy_version)
        .map_err(map_canonical_error)?;
    writer
        .text("modelVersion")
        .and_then(|()| writer.text(value.model_version.as_str()))
        .map_err(map_canonical_error)?;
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
        writer
            .signed_long(tag, field)
            .map_err(map_canonical_error)?;
    }
    Ok(writer.finish_hex())
}

fn map_canonical_error(_error: CanonicalError) -> ParticipantFlowPolicyErrorV1 {
    ParticipantFlowPolicyErrorV1::CanonicalEncoding
}

#[cfg(test)]
mod tests {
    use super::default_participant_flow_policy;

    #[test]
    fn default_policy_matches_java_frozen_hash() {
        let policy = default_participant_flow_policy().expect("default policy");
        assert_eq!(1, policy.schema_version);
        assert_eq!(1, policy.canonical_encoding_version);
        assert_eq!(3, policy.participant_policy_version);
        assert_eq!("participant-flow-v3", policy.model_version);
        assert_eq!(500_000, policy.retail_sentiment_weight_ppm);
        assert_eq!(500_000, policy.pressure_cap_bps);
        assert_eq!(10_000, policy.faction_budget_cap_units);
        assert_eq!(
            "99cb6e1d1af26a5cebfdaf7c85380d8f3189a24b2f62fcfb8f1c1be018205903",
            policy.policy_hash
        );
    }
}
