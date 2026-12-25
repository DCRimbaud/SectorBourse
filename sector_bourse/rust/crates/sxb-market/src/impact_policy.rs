//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-market/src/impact_policy.rs
//! Crate：sxb-market
//!
//! 职责：
//!   定义版本化成交冲击迁移策略，校验策略哈希并计算成交前后冲击状态。
//!
//! 边界与不变量：
//!   只处理不可变策略和状态值，不生成报价、不持久化，也不访问游戏 API。
//!
//! 已知风险：
//!   策略字段、取整方向和可选值编码必须与冻结冲击合同一致。
//!
//! 最近修改：2026-12-19 15:26:51 +08:00
//! SXB-RUST-FILE-HEADER:END
use super::{
    error, map_canonical, require_hash_reference, require_visible_identifier, ImpactState,
    MarketError, MarketErrorCode, MARKET_CANONICAL_ENCODING_VERSION, MARKET_SCHEMA_VERSION,
};
use sxb_canonical::CanonicalWriter;
use sxb_math::{checked_add, checked_subtract, mul_div_half_away};
use sxb_types::{OrderSide, Quantity, RateBps, RatePpm};

const DOMAIN: &str = "FILL_IMPACT_TRANSITION_POLICY_V1";
const RATE_PPM_DENOMINATOR: i64 = 1_000_000;
const ZERO_HASH: &str = "0000000000000000000000000000000000000000000000000000000000000000";
const LIQUIDITY_MATH_VERSION: &str = "market-math-liquidity-v2";

/// 一次成交影响投影，同时给出成交后状态和该笔成交使用的有效临时冲击。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FillImpactProjectionV1 {
    after_state: ImpactState,
    execution_impact: RateBps,
}

impl FillImpactProjectionV1 {
    /// 返回应用成交后的完整冲击状态。
    #[must_use]
    pub const fn after_state(&self) -> &ImpactState {
        &self.after_state
    }

    /// 消费投影并返回成交后的完整冲击状态。
    #[must_use]
    pub fn into_after_state(self) -> ImpactState {
        self.after_state
    }

    /// 返回用于计算本笔成交价格的有效临时冲击。
    #[must_use]
    pub const fn execution_impact(&self) -> RateBps {
        self.execution_impact
    }
}

/// 单次已实现成交冲击迁移的版本化数学策略。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct FillImpactTransitionPolicyV1 {
    pressure_retention_ppm: RatePpm,
    pressure_per_turnover_bps: RateBps,
    player_pressure_cap_bps: RateBps,
    regime_pressure_target_bps: RateBps,
    math_algorithm_version: String,
    policy_hash: String,
}

impl FillImpactTransitionPolicyV1 {
    /// 从声明的规范哈希创建策略，并验证该哈希。
    pub fn with_declared_hash(
        pressure_retention_ppm: RatePpm,
        pressure_per_turnover_bps: RateBps,
        player_pressure_cap_bps: RateBps,
        regime_pressure_target_bps: RateBps,
        math_algorithm_version: String,
        policy_hash: String,
    ) -> Result<Self, MarketError> {
        let policy = Self::unchecked(
            pressure_retention_ppm,
            pressure_per_turnover_bps,
            player_pressure_cap_bps,
            regime_pressure_target_bps,
            math_algorithm_version,
            require_hash_reference(policy_hash, "policyHash")?,
        )?;
        if policy.policy_hash != policy.compute_hash()? {
            return Err(error(
                MarketErrorCode::InvalidHash,
                "policyHash does not match canonical policy fields",
            ));
        }
        Ok(policy)
    }

    /// 创建策略并派生其规范哈希。
    pub fn create(
        pressure_retention_ppm: RatePpm,
        pressure_per_turnover_bps: RateBps,
        player_pressure_cap_bps: RateBps,
        regime_pressure_target_bps: RateBps,
        math_algorithm_version: String,
    ) -> Result<Self, MarketError> {
        let mut unchecked = Self::unchecked(
            pressure_retention_ppm,
            pressure_per_turnover_bps,
            player_pressure_cap_bps,
            regime_pressure_target_bps,
            math_algorithm_version,
            ZERO_HASH.to_owned(),
        )?;
        unchecked.policy_hash = unchecked.compute_hash()?;
        Ok(unchecked)
    }

    fn unchecked(
        pressure_retention_ppm: RatePpm,
        pressure_per_turnover_bps: RateBps,
        player_pressure_cap_bps: RateBps,
        regime_pressure_target_bps: RateBps,
        math_algorithm_version: String,
        policy_hash: String,
    ) -> Result<Self, MarketError> {
        if !(0..=RATE_PPM_DENOMINATOR).contains(&pressure_retention_ppm.ppm()) {
            return Err(error(
                MarketErrorCode::InvalidRate,
                "pressureRetentionPpm must be in [0, 1000000]",
            ));
        }
        if player_pressure_cap_bps.minor_units() < 0 {
            return Err(error(
                MarketErrorCode::InvalidRate,
                "playerPressureCapBps must be non-negative",
            ));
        }
        Ok(Self {
            pressure_retention_ppm,
            pressure_per_turnover_bps,
            player_pressure_cap_bps,
            regime_pressure_target_bps,
            math_algorithm_version: require_visible_identifier(
                math_algorithm_version,
                "mathAlgorithmVersion",
                64,
            )?,
            policy_hash,
        })
    }

    /// 把此策略应用到一次成交前状态和已实现成交。
    #[allow(clippy::too_many_arguments)]
    pub fn transition(
        &self,
        before_state: &ImpactState,
        side: OrderSide,
        fill_quantity: Quantity,
        base_volume_at_open: Quantity,
        participant_input_hash: String,
        fill_id: String,
        tick: u64,
        fill_sequence: u64,
        realized_permanent_impact: RateBps,
        next_state_version: u64,
    ) -> Result<ImpactState, MarketError> {
        self.project(
            before_state,
            side,
            fill_quantity,
            base_volume_at_open,
            participant_input_hash,
            fill_id,
            tick,
            fill_sequence,
            realized_permanent_impact,
            next_state_version,
        )
        .map(FillImpactProjectionV1::into_after_state)
    }

    /// 计算成交后状态及成交价格使用的有效临时冲击。
    #[allow(clippy::too_many_arguments)]
    pub fn project(
        &self,
        before_state: &ImpactState,
        side: OrderSide,
        fill_quantity: Quantity,
        base_volume_at_open: Quantity,
        participant_input_hash: String,
        fill_id: String,
        tick: u64,
        fill_sequence: u64,
        realized_permanent_impact: RateBps,
        next_state_version: u64,
    ) -> Result<FillImpactProjectionV1, MarketError> {
        if fill_quantity.units() <= 0 || base_volume_at_open.units() <= 0 {
            return Err(error(
                MarketErrorCode::InvalidState,
                "fill quantity and base volume must be positive",
            ));
        }
        if realized_permanent_impact.minor_units() < 0 {
            return Err(error(
                MarketErrorCode::InvalidRate,
                "realizedPermanentImpact must be non-negative",
            ));
        }
        if self.math_algorithm_version != before_state.math_algorithm_version() {
            return Err(error(
                MarketErrorCode::InvalidState,
                "mathAlgorithmVersion must match the before state",
            ));
        }
        if tick < before_state.last_decay_tick() {
            return Err(error(
                MarketErrorCode::InvalidState,
                "impact transition tick must not precede the decay tick",
            ));
        }
        let participant_input_hash =
            require_hash_reference(participant_input_hash, "participantInputHash")?;
        let fill_id = require_visible_identifier(fill_id, "fillId", 128)?;

        let pressure_cap = before_state.inventory_pressure_cap_bps().minor_units();
        let clamped_target = clamp(
            self.regime_pressure_target_bps.minor_units(),
            pressure_cap.saturating_neg(),
            pressure_cap,
        );
        let mean_reversion_raw = mul_div_half_away(
            checked_subtract(
                clamped_target,
                before_state.inventory_pressure_bps().minor_units(),
            )
            .map_err(map_math)?,
            checked_subtract(RATE_PPM_DENOMINATOR, self.pressure_retention_ppm.ppm())
                .map_err(map_math)?,
            RATE_PPM_DENOMINATOR,
        )
        .map_err(map_math)?;
        let signed_fill_units = match side {
            OrderSide::Buy => fill_quantity.units(),
            OrderSide::Sell => fill_quantity
                .units()
                .checked_neg()
                .ok_or_else(|| error(MarketErrorCode::InvalidState, "fill quantity overflow"))?,
        };
        let player_pressure_raw = player_pressure_raw(
            self.pressure_per_turnover_bps.minor_units(),
            signed_fill_units,
            base_volume_at_open.units(),
            before_state.inventory_pressure_bps().minor_units(),
            &self.math_algorithm_version,
        )?;
        let player_pressure_raw = clamp(
            player_pressure_raw,
            self.player_pressure_cap_bps.minor_units().saturating_neg(),
            self.player_pressure_cap_bps.minor_units(),
        );
        let after_pressure_raw = clamp(
            checked_add(
                checked_add(
                    before_state.inventory_pressure_bps().minor_units(),
                    mean_reversion_raw,
                )
                .map_err(map_math)?,
                player_pressure_raw,
            )
            .map_err(map_math)?,
            pressure_cap.saturating_neg(),
            pressure_cap,
        );
        let permanent_delta = match side {
            OrderSide::Buy => realized_permanent_impact.minor_units(),
            OrderSide::Sell => realized_permanent_impact
                .minor_units()
                .checked_neg()
                .ok_or_else(|| error(MarketErrorCode::InvalidState, "permanent impact overflow"))?,
        };
        let after_permanent_raw = checked_add(
            before_state.permanent_impact().minor_units(),
            permanent_delta,
        )
        .map_err(map_math)?;
        let after_permanent = RateBps::from_minor_units(after_permanent_raw)
            .map_err(|failure| error(MarketErrorCode::InvalidRate, failure.to_string()))?;
        let after_pressure = RateBps::from_minor_units(after_pressure_raw)
            .map_err(|failure| error(MarketErrorCode::InvalidRate, failure.to_string()))?;
        let before_pressure_abs = before_state
            .inventory_pressure_bps()
            .minor_units()
            .checked_abs()
            .ok_or_else(|| error(MarketErrorCode::InvalidState, "execution impact overflow"))?;
        let after_pressure_abs = after_pressure_raw
            .checked_abs()
            .ok_or_else(|| error(MarketErrorCode::InvalidState, "execution impact overflow"))?;
        let execution_impact_raw = before_pressure_abs
            .checked_add(after_pressure_abs)
            .and_then(|value| value.checked_add(1))
            .and_then(|value| value.checked_div(2))
            .ok_or_else(|| error(MarketErrorCode::InvalidState, "execution impact overflow"))?;
        let execution_impact = RateBps::from_minor_units(execution_impact_raw)
            .map_err(|failure| error(MarketErrorCode::InvalidRate, failure.to_string()))?;
        let after_state = ImpactState::new(
            before_state.schema_version(),
            before_state.canonical_encoding_version(),
            before_state.instrument_id().to_owned(),
            after_permanent,
            before_state.permanent_impact_cap_bps(),
            after_pressure,
            before_state.inventory_pressure_cap_bps(),
            Some(participant_input_hash),
            Some(fill_id),
            tick,
            fill_sequence,
            self.math_algorithm_version.clone(),
            next_state_version,
        )?;
        Ok(FillImpactProjectionV1 {
            after_state,
            execution_impact,
        })
    }

    /// 返回压力保留率。
    #[must_use]
    pub const fn pressure_retention_ppm(&self) -> RatePpm {
        self.pressure_retention_ppm
    }

    /// 返回每单位换手产生的压力。
    #[must_use]
    pub const fn pressure_per_turnover_bps(&self) -> RateBps {
        self.pressure_per_turnover_bps
    }

    /// 返回玩家压力上限。
    #[must_use]
    pub const fn player_pressure_cap_bps(&self) -> RateBps {
        self.player_pressure_cap_bps
    }

    /// 返回状态压力目标。
    #[must_use]
    pub const fn regime_pressure_target_bps(&self) -> RateBps {
        self.regime_pressure_target_bps
    }

    /// 返回数学算法身份。
    #[must_use]
    pub fn math_algorithm_version(&self) -> &str {
        &self.math_algorithm_version
    }

    /// 返回规范策略哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 返回固定策略 schema 版本。
    #[must_use]
    pub const fn schema_version(&self) -> u32 {
        MARKET_SCHEMA_VERSION
    }

    /// 返回固定策略规范编码版本。
    #[must_use]
    pub const fn canonical_encoding_version(&self) -> u32 {
        MARKET_CANONICAL_ENCODING_VERSION
    }

    fn compute_hash(&self) -> Result<String, MarketError> {
        let writer = CanonicalWriter::new(DOMAIN).map_err(map_canonical)?;
        let mut writer = writer
            .raw_unsigned_int(self.schema_version())
            .raw_unsigned_int(self.canonical_encoding_version())
            .raw_signed_long(self.pressure_retention_ppm.ppm())
            .raw_signed_long(self.pressure_per_turnover_bps.minor_units())
            .raw_signed_long(self.player_pressure_cap_bps.minor_units())
            .raw_signed_long(self.regime_pressure_target_bps.minor_units());
        writer
            .text(&self.math_algorithm_version)
            .map_err(map_canonical)?;
        Ok(writer.finish_hex())
    }
}

fn player_pressure_raw(
    amplitude_bps: i64,
    signed_fill_units: i64,
    base_volume_units: i64,
    current_pressure_bps: i64,
    math_algorithm_version: &str,
) -> Result<i64, MarketError> {
    if math_algorithm_version != LIQUIDITY_MATH_VERSION {
        return mul_div_half_away(amplitude_bps, signed_fill_units, base_volume_units)
            .map_err(map_math);
    }
    let amplitude = amplitude_bps.max(1);
    let maximum_pressure = amplitude
        .checked_sub(1)
        .ok_or_else(|| error(MarketErrorCode::InvalidState, "pressure bound overflow"))?;
    let minimum_pressure = maximum_pressure
        .checked_neg()
        .ok_or_else(|| error(MarketErrorCode::InvalidState, "pressure bound overflow"))?;
    let bounded_current = current_pressure_bps.clamp(minimum_pressure, maximum_pressure);
    let pressure_denominator = amplitude
        .checked_sub(bounded_current.abs())
        .ok_or_else(|| error(MarketErrorCode::InvalidState, "pressure ratio overflow"))?;
    let current_ratio_ppm = i128::from(bounded_current)
        .checked_mul(i128::from(RATE_PPM_DENOMINATOR))
        .and_then(|value| value.checked_div(i128::from(pressure_denominator)))
        .ok_or_else(|| error(MarketErrorCode::InvalidState, "impact ratio overflow"))?;
    let fill_ratio_ppm = i128::from(signed_fill_units)
        .checked_mul(i128::from(RATE_PPM_DENOMINATOR))
        .and_then(|value| value.checked_div(i128::from(base_volume_units)))
        .ok_or_else(|| error(MarketErrorCode::InvalidState, "fill ratio overflow"))?;
    let next_ratio_ppm = current_ratio_ppm
        .checked_add(fill_ratio_ppm)
        .ok_or_else(|| error(MarketErrorCode::InvalidState, "impact ratio overflow"))?;
    let denominator = i128::from(RATE_PPM_DENOMINATOR)
        .checked_add(next_ratio_ppm.abs())
        .ok_or_else(|| error(MarketErrorCode::InvalidState, "impact denominator overflow"))?;
    let numerator = i128::from(amplitude)
        .checked_mul(next_ratio_ppm.abs())
        .ok_or_else(|| error(MarketErrorCode::InvalidState, "impact numerator overflow"))?;
    let rounded_numerator = numerator
        .checked_add(
            denominator
                .checked_div(2)
                .ok_or_else(|| error(MarketErrorCode::InvalidState, "denominator overflow"))?,
        )
        .ok_or_else(|| error(MarketErrorCode::InvalidState, "impact rounding overflow"))?
        .checked_div(denominator)
        .ok_or_else(|| error(MarketErrorCode::InvalidState, "impact division overflow"))?;
    let next_pressure = if next_ratio_ppm < 0 {
        i64::try_from(rounded_numerator)
            .map_err(|_| error(MarketErrorCode::InvalidState, "impact pressure exceeds i64"))?
            .checked_neg()
            .ok_or_else(|| error(MarketErrorCode::InvalidState, "impact pressure overflow"))?
    } else {
        i64::try_from(rounded_numerator)
            .map_err(|_| error(MarketErrorCode::InvalidState, "impact pressure exceeds i64"))?
    };
    next_pressure
        .checked_sub(current_pressure_bps)
        .ok_or_else(|| error(MarketErrorCode::InvalidState, "impact delta overflow"))
}

fn clamp(value: i64, minimum: i64, maximum: i64) -> i64 {
    value.max(minimum).min(maximum)
}

fn map_math(failure: sxb_math::MathError) -> MarketError {
    error(MarketErrorCode::InvalidState, failure.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    const FIXTURE: &str = include_str!("../../../fixtures/market/fill-impact-policy-v1.properties");

    fn value(key: &str) -> Result<&'static str, Box<dyn std::error::Error>> {
        FIXTURE
            .lines()
            .find_map(|line| line.strip_prefix(&format!("{key}=")))
            .ok_or_else(|| format!("missing fixture key {key}").into())
    }

    fn policy() -> Result<FillImpactTransitionPolicyV1, Box<dyn std::error::Error>> {
        Ok(FillImpactTransitionPolicyV1::with_declared_hash(
            RatePpm::from_unit_interval(value("PressureRetentionPpm")?.parse()?)?,
            RateBps::from_minor_units(value("PressurePerTurnoverBps")?.parse()?)?,
            RateBps::from_minor_units(value("PlayerPressureCapBps")?.parse()?)?,
            RateBps::from_minor_units(value("RegimePressureTargetBps")?.parse()?)?,
            value("MathAlgorithmVersion")?.to_owned(),
            value("PolicyHash")?.to_owned(),
        )?)
    }

    fn impact() -> Result<ImpactState, Box<dyn std::error::Error>> {
        Ok(ImpactState::new(
            1,
            1,
            "equity:aaa".to_owned(),
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(10)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(100)?,
            None,
            None,
            0,
            0,
            "market-math-v1".to_owned(),
            1,
        )?)
    }

    #[test]
    fn policy_hash_and_buy_transition_match_java() -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        assert_eq!(policy.policy_hash(), value("PolicyHash")?);
        let after = policy.transition(
            &impact()?,
            OrderSide::Buy,
            Quantity::from_units(10)?,
            Quantity::from_units(100)?,
            "a".repeat(64),
            "fill.policy.0001".to_owned(),
            0,
            1,
            RateBps::from_minor_units(5)?,
            2,
        )?;
        assert_eq!(
            after.permanent_impact().minor_units(),
            value("AfterPermanentImpact")?.parse()?
        );
        assert_eq!(
            after.inventory_pressure_bps().minor_units(),
            value("AfterInventoryPressureBps")?.parse()?
        );
        assert_eq!(after.impact_state_hash(), value("AfterImpactStateHash")?);
        Ok(())
    }

    #[test]
    fn policy_hash_tampering_and_bad_retention_fail_closed(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let tampered = FillImpactTransitionPolicyV1::with_declared_hash(
            RatePpm::from_unit_interval(1_000_000)?,
            RateBps::from_minor_units(20)?,
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(0)?,
            "market-math-v1".to_owned(),
            "0".repeat(64),
        );
        assert_eq!(
            tampered.map_err(|failure| failure.code()),
            Err(MarketErrorCode::InvalidHash)
        );
        let bad_retention = FillImpactTransitionPolicyV1::create(
            RatePpm::from_ppm(1_000_001)?,
            RateBps::from_minor_units(20)?,
            RateBps::from_minor_units(100)?,
            RateBps::from_minor_units(0)?,
            "market-math-v1".to_owned(),
        );
        assert_eq!(
            bad_retention.map_err(|failure| failure.code()),
            Err(MarketErrorCode::InvalidRate)
        );
        Ok(())
    }

    #[test]
    fn sell_transition_reverses_pressure_and_rejects_math_mismatch(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let policy = policy()?;
        let sell = policy.transition(
            &impact()?,
            OrderSide::Sell,
            Quantity::from_units(10)?,
            Quantity::from_units(100)?,
            "b".repeat(64),
            "fill.policy.sell".to_owned(),
            0,
            1,
            RateBps::from_minor_units(5)?,
            2,
        )?;
        assert_eq!(sell.permanent_impact().minor_units(), -5);
        assert_eq!(sell.inventory_pressure_bps().minor_units(), -2);

        let before = ImpactState::new(
            1,
            1,
            "equity:aaa".to_owned(),
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(10)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_minor_units(100)?,
            None,
            None,
            0,
            0,
            "other-math".to_owned(),
            1,
        )?;
        assert_eq!(
            policy
                .transition(
                    &before,
                    OrderSide::Buy,
                    Quantity::from_units(1)?,
                    Quantity::from_units(10)?,
                    "c".repeat(64),
                    "fill.math".to_owned(),
                    0,
                    1,
                    RateBps::from_minor_units(1)?,
                    2,
                )
                .map_err(|failure| failure.code()),
            Err(MarketErrorCode::InvalidState)
        );
        Ok(())
    }

    #[test]
    fn host_bootstrap_policy_hash_matches_frozen_contract() -> Result<(), Box<dyn std::error::Error>>
    {
        let policy = FillImpactTransitionPolicyV1::create(
            RatePpm::from_unit_interval(1_000_000)?,
            RateBps::from_bps(800)?,
            RateBps::from_bps(800)?,
            RateBps::from_minor_units(0)?,
            "market-math-liquidity-v2".to_owned(),
        )?;
        assert_eq!(
            policy.policy_hash(),
            "14e37bc18a7b84755ca0d2a38cf925fe9ae09e7e27e7d5ca0927514b76c51292"
        );
        Ok(())
    }

    #[test]
    fn liquidity_model_saturates_and_reverses() -> Result<(), Box<dyn std::error::Error>> {
        let policy = FillImpactTransitionPolicyV1::create(
            RatePpm::from_unit_interval(1_000_000)?,
            RateBps::from_bps(400)?,
            RateBps::from_bps(400)?,
            RateBps::from_minor_units(0)?,
            "market-math-liquidity-v2".to_owned(),
        )?;
        let before = ImpactState::new(
            1,
            1,
            "equity:aaa".to_owned(),
            RateBps::from_minor_units(0)?,
            RateBps::from_bps(400)?,
            RateBps::from_minor_units(0)?,
            RateBps::from_bps(400)?,
            None,
            None,
            0,
            0,
            "market-math-liquidity-v2".to_owned(),
            1,
        )?;
        let bought = policy.transition(
            &before,
            OrderSide::Buy,
            Quantity::from_units(1_000_000)?,
            Quantity::from_units(3_000_000)?,
            "d".repeat(64),
            "fill.liquidity.buy".to_owned(),
            0,
            1,
            RateBps::from_minor_units(0)?,
            2,
        )?;
        assert_eq!(bought.inventory_pressure_bps().minor_units(), 999_999);
        let sold = policy.transition(
            &bought,
            OrderSide::Sell,
            Quantity::from_units(1_000_000)?,
            Quantity::from_units(3_000_000)?,
            "e".repeat(64),
            "fill.liquidity.sell".to_owned(),
            0,
            2,
            RateBps::from_minor_units(0)?,
            3,
        )?;
        assert!(
            sold.inventory_pressure_bps().minor_units().abs() <= 10,
            "reverse pressure should return to approximately zero"
        );
        Ok(())
    }
}
