//! NPC 运营公司 bootstrap 市值锚与行业停产重定价。
//!
//! 职责：按版本化政策把经营收入、维护成本和行业角色转换为有界模型市值，再量化参考价，
//! 并按完整停产暴露扣减模型市值。
//!
//! 边界：不读取势力身份、UI、游戏 API 或持久化；相同输入必须得到相同市值、价格和策略哈希。
//! 最近修改：2026-12-21。

use crate::company_valuation_gap::{CompanyValuationMetricV1, CompanyValuationSectorRoleV1};
use sha2::{Digest, Sha256};
use sxb_types::{Price, MAX_PRICE_RAW, PRICE_SCALE, RATE_PPM_UNIT_DENOMINATOR};

/// 当前 bootstrap 估值政策版本。
pub const NPC_EQUITY_BOOTSTRAP_POLICY_VERSION: &str = "npc-equity-market-cap-anchor-v4";
/// 当前产业停产重定价政策版本。
pub const INDUSTRY_DISRUPTION_REPRICING_POLICY_VERSION: &str = "industry-disruption-repricing-v1";
/// 默认模型市值下限，单位为整信用点。
pub const DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS: i64 = 6_300_000_000;
/// 默认模型市值上限，单位为整信用点。
pub const DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS: i64 = 20_000_000_000;

const CURVE_SCALE_CREDITS: f64 = 3_600_000.0;
const MONTHS_PER_YEAR: i128 = 12;
const SURPLUS_EMPHASIS: i128 = 2;
const MINIMUM_COVERAGE_FACTOR_PPM: i128 = 850_000;
const COVERAGE_FACTOR_RANGE_PPM: i128 = 150_000;
const POLICY_HASH_DOMAIN: &str = "SECTOR_BOURSE_NPC_EQUITY_BOOTSTRAP_VALUATION_POLICY_V1";

/// bootstrap 估值政策参数或重定价输入无效。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum NpcEquityBootstrapValuationErrorV1 {
    /// 市值范围无效。
    InvalidMarketCapRange,
    /// 停产重定价的基础市值无效。
    InvalidBaseMarketCap,
    /// 股本无效。
    InvalidShares,
    /// tick 大小无效。
    InvalidTick,
}

impl NpcEquityBootstrapValuationErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidMarketCapRange => "SXB-BOOTSTRAP-POLICY-RANGE",
            Self::InvalidBaseMarketCap => "SXB-BOOTSTRAP-BASE-MARKET-CAP",
            Self::InvalidShares => "SXB-BOOTSTRAP-SHARES",
            Self::InvalidTick => "SXB-BOOTSTRAP-TICK",
        }
    }
}

/// 经范围校验的版本化 bootstrap 估值政策。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct NpcEquityBootstrapValuationPolicyV1 {
    minimum_market_cap_credits: i64,
    maximum_market_cap_credits: i64,
    policy_hash: [u8; 64],
}

impl NpcEquityBootstrapValuationPolicyV1 {
    /// 创建政策并计算规范哈希。
    pub fn new(
        minimum_market_cap_credits: i64,
        maximum_market_cap_credits: i64,
    ) -> Result<Self, NpcEquityBootstrapValuationErrorV1> {
        if minimum_market_cap_credits <= 0
            || maximum_market_cap_credits < minimum_market_cap_credits
        {
            return Err(NpcEquityBootstrapValuationErrorV1::InvalidMarketCapRange);
        }
        let hash = policy_hash(minimum_market_cap_credits, maximum_market_cap_credits);
        let mut policy_hash = [0_u8; 64];
        policy_hash.copy_from_slice(hash.as_bytes());
        Ok(Self {
            minimum_market_cap_credits,
            maximum_market_cap_credits,
            policy_hash,
        })
    }

    /// 返回模型市值下限。
    #[must_use]
    pub const fn minimum_market_cap_credits(self) -> i64 {
        self.minimum_market_cap_credits
    }

    /// 返回当前冻结政策版本。
    #[must_use]
    pub const fn policy_version(self) -> &'static str {
        NPC_EQUITY_BOOTSTRAP_POLICY_VERSION
    }

    /// 返回模型市值上限。
    #[must_use]
    pub const fn maximum_market_cap_credits(self) -> i64 {
        self.maximum_market_cap_credits
    }

    /// 返回规范政策哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        std::str::from_utf8(&self.policy_hash).unwrap_or("")
    }

    /// 计算单个运营公司的模型市值；缺失或非正收入证据返回空。
    #[must_use]
    pub fn market_cap_credits(
        self,
        role: CompanyValuationSectorRoleV1,
        income: CompanyValuationMetricV1,
        upkeep: CompanyValuationMetricV1,
    ) -> Option<i64> {
        market_cap_credits(
            role,
            income,
            upkeep,
            self.minimum_market_cap_credits,
            self.maximum_market_cap_credits,
        )
    }
}

/// 单家公司 bootstrap 市值、停产重定价与可用基本面参考价的闭合结果。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct NpcEquityBootstrapValuationEvaluationV1 {
    policy_hash: String,
    market_cap_credits: Option<i64>,
    adjusted_market_cap_credits: Option<i64>,
    repricing: Option<NpcEquityDisruptionRepricingV1>,
    fundamental_reference_price: Option<Price>,
}

impl NpcEquityBootstrapValuationEvaluationV1 {
    /// 返回评估所用政策哈希。
    #[must_use]
    pub fn policy_hash(&self) -> &str {
        &self.policy_hash
    }

    /// 返回停产重定价前模型市值。
    #[must_use]
    pub const fn market_cap_credits(&self) -> Option<i64> {
        self.market_cap_credits
    }

    /// 返回停产重定价后模型市值。
    #[must_use]
    pub const fn adjusted_market_cap_credits(&self) -> Option<i64> {
        self.adjusted_market_cap_credits
    }

    /// 判断是否实际应用停产重定价。
    #[must_use]
    pub fn repricing_applied(&self) -> bool {
        self.repricing.is_some_and(|value| value.applied())
    }

    /// 返回停产重定价扣减整信用点。
    #[must_use]
    pub fn repricing_deduction_credits(&self) -> Option<i64> {
        self.repricing.and_then(|value| value.deduction_credits())
    }

    /// 判断停产重定价扣减是否触底。
    #[must_use]
    pub fn repricing_floored_at_minimum(&self) -> bool {
        self.repricing
            .is_some_and(|value| value.floored_at_minimum())
    }

    /// 返回可选基本面参考价。
    #[must_use]
    pub const fn fundamental_reference_price(&self) -> Option<Price> {
        self.fundamental_reference_price
    }
}

/// 计算单家公司 bootstrap 市值、停产重定价与可选参考价。
#[allow(clippy::too_many_arguments)]
pub fn evaluate_npc_equity_bootstrap_valuation_v1(
    policy: NpcEquityBootstrapValuationPolicyV1,
    role: CompanyValuationSectorRoleV1,
    income: CompanyValuationMetricV1,
    upkeep: CompanyValuationMetricV1,
    tick_size: Price,
    disruption_fully_complete: bool,
    disruption_total_exposure_minor_units: Option<i64>,
    shares_outstanding_units: i64,
    candidate_mark_available: bool,
) -> Result<NpcEquityBootstrapValuationEvaluationV1, NpcEquityBootstrapValuationErrorV1> {
    let Some(market_cap) = policy.market_cap_credits(role, income, upkeep) else {
        return Ok(NpcEquityBootstrapValuationEvaluationV1 {
            policy_hash: policy.policy_hash().to_owned(),
            market_cap_credits: None,
            adjusted_market_cap_credits: None,
            repricing: None,
            fundamental_reference_price: None,
        });
    };
    let repricing = reprice_disruption(
        market_cap,
        disruption_fully_complete,
        disruption_total_exposure_minor_units,
    )?;
    let adjusted_market_cap = repricing.adjusted_market_cap_credits();
    let fundamental_reference_price = if candidate_mark_available {
        reference_price(
            adjusted_market_cap,
            shares_outstanding_units,
            tick_size.raw(),
        )?
        .map(Price::from_raw)
        .transpose()
        .map_err(|_| NpcEquityBootstrapValuationErrorV1::InvalidTick)?
    } else {
        None
    };
    Ok(NpcEquityBootstrapValuationEvaluationV1 {
        policy_hash: policy.policy_hash().to_owned(),
        market_cap_credits: Some(market_cap),
        adjusted_market_cap_credits: Some(adjusted_market_cap),
        repricing: Some(repricing),
        fundamental_reference_price,
    })
}

/// 停产完整暴露对基础模型市值的扣减结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct NpcEquityDisruptionRepricingV1 {
    adjusted_market_cap_credits: i64,
    deduction_credits: Option<i64>,
    applied: bool,
    floored_at_minimum: bool,
}

impl NpcEquityDisruptionRepricingV1 {
    /// 返回重定价后市值。
    #[must_use]
    pub const fn adjusted_market_cap_credits(self) -> i64 {
        self.adjusted_market_cap_credits
    }

    /// 返回实际扣减的整信用点。
    #[must_use]
    pub const fn deduction_credits(self) -> Option<i64> {
        self.deduction_credits
    }

    /// 返回是否应用了停产扣减。
    #[must_use]
    pub const fn applied(self) -> bool {
        self.applied
    }

    /// 返回扣减是否被钳制到至少保留一信用点。
    #[must_use]
    pub const fn floored_at_minimum(self) -> bool {
        self.floored_at_minimum
    }
}

/// 从收入、维护与行业角色计算有界模型市值。
#[must_use]
pub fn market_cap_credits(
    role: CompanyValuationSectorRoleV1,
    income: CompanyValuationMetricV1,
    upkeep: CompanyValuationMetricV1,
    minimum_market_cap_credits: i64,
    maximum_market_cap_credits: i64,
) -> Option<i64> {
    let annual_revenue = annualized(income)?;
    if annual_revenue <= 0 {
        return None;
    }
    let mut economic_mass = i128::from(annual_revenue);
    if let Some(annual_surplus) = annualized_positive_difference(income, upkeep) {
        if annual_surplus > 0 {
            let emphasized = i128::from(annual_surplus)
                .checked_mul(SURPLUS_EMPHASIS)
                .map(clamp_i64)
                .unwrap_or(i64::MAX);
            economic_mass = i128::from(saturating_add_i64(annual_revenue, emphasized));
        }
    }
    let adjusted_minor = economic_mass
        .checked_mul(role.multiplier_ppm())
        .and_then(|value| value.checked_div(RATE_PPM_UNIT_DENOMINATOR.into()))?;
    let whole_credits = i128::from(clamp_i64(ceiling_divide(
        adjusted_minor,
        PRICE_SCALE.into(),
    )?));
    if whole_credits <= 0 {
        return None;
    }
    let curve =
        (whole_credits as f64).sqrt() * CURVE_SCALE_CREDITS * coverage_factor(income, upkeep);
    let modeled_market_cap = saturated_double_to_long(curve);
    let offset = saturating_add_i64(minimum_market_cap_credits, modeled_market_cap);
    Some(minimum_market_cap_credits.max(maximum_market_cap_credits.min(offset)))
}

/// 按完整停产总暴露向上取整到整信用点后扣减，至少保留一信用点。
pub fn reprice_disruption(
    base_market_cap_credits: i64,
    fully_complete: bool,
    known_total_exposure_minor_units: Option<i64>,
) -> Result<NpcEquityDisruptionRepricingV1, NpcEquityBootstrapValuationErrorV1> {
    if base_market_cap_credits <= 0 {
        return Err(NpcEquityBootstrapValuationErrorV1::InvalidBaseMarketCap);
    }
    let exposure = match known_total_exposure_minor_units {
        Some(value) if fully_complete && value > 0 => value,
        _ => {
            return Ok(NpcEquityDisruptionRepricingV1 {
                adjusted_market_cap_credits: base_market_cap_credits,
                deduction_credits: None,
                applied: false,
                floored_at_minimum: false,
            });
        }
    };
    let whole_credits =
        ceiling_divide(i128::from(exposure), PRICE_SCALE.into()).unwrap_or(i128::from(i64::MAX));
    let maximum_deduction = i128::from(base_market_cap_credits).saturating_sub(1);
    let floored_at_minimum = whole_credits > maximum_deduction;
    let deduction = whole_credits.min(maximum_deduction);
    Ok(NpcEquityDisruptionRepricingV1 {
        adjusted_market_cap_credits: clamp_i64(
            i128::from(base_market_cap_credits)
                .checked_sub(deduction)
                .unwrap_or(1),
        ),
        deduction_credits: Some(clamp_i64(deduction)),
        applied: true,
        floored_at_minimum,
    })
}

/// 把目标市值换算为按 tick 量化的规范参考价。
pub fn reference_price(
    market_cap_credits: i64,
    shares_outstanding_units: i64,
    tick_size_raw: i64,
) -> Result<Option<i64>, NpcEquityBootstrapValuationErrorV1> {
    if market_cap_credits <= 0 {
        return Err(NpcEquityBootstrapValuationErrorV1::InvalidBaseMarketCap);
    }
    if shares_outstanding_units <= 0 {
        return Err(NpcEquityBootstrapValuationErrorV1::InvalidShares);
    }
    if tick_size_raw <= 0 {
        return Err(NpcEquityBootstrapValuationErrorV1::InvalidTick);
    }
    let numerator = i128::from(market_cap_credits)
        .checked_mul(PRICE_SCALE.into())
        .ok_or(NpcEquityBootstrapValuationErrorV1::InvalidBaseMarketCap)?;
    let raw = rounded_divide_nonnegative(numerator, i128::from(shares_outstanding_units))
        .ok_or(NpcEquityBootstrapValuationErrorV1::InvalidShares)?
        .min(i128::from(i64::MAX));
    let ticks = rounded_divide_nonnegative(raw, i128::from(tick_size_raw))
        .ok_or(NpcEquityBootstrapValuationErrorV1::InvalidTick)?;
    let quantized = ticks
        .checked_mul(i128::from(tick_size_raw))
        .ok_or(NpcEquityBootstrapValuationErrorV1::InvalidTick)?;
    if quantized <= 0 || quantized > i128::from(MAX_PRICE_RAW) {
        Ok(None)
    } else {
        i64::try_from(quantized)
            .map(Some)
            .map_err(|_| NpcEquityBootstrapValuationErrorV1::InvalidTick)
    }
}

fn policy_hash(minimum_market_cap_credits: i64, maximum_market_cap_credits: i64) -> String {
    let mut digest = Sha256::new();
    update_digest(&mut digest, POLICY_HASH_DOMAIN);
    update_digest(&mut digest, NPC_EQUITY_BOOTSTRAP_POLICY_VERSION);
    update_digest(&mut digest, &minimum_market_cap_credits.to_string());
    update_digest(&mut digest, &maximum_market_cap_credits.to_string());
    update_digest(&mut digest, "3600000");
    update_digest(
        &mut digest,
        "PRODUCTIVE=900000|PROCESSING=1000000|MANUFACTURING=1100000|LOGISTICS=1050000|SERVICES=950000|DEFENSE=1200000|GOVERNANCE=850000|SOCIAL=800000|CAPITAL_PROJECT=1300000|RESEARCH=1250000|FINANCE=1150000|UNCLASSIFIED=1000000",
    );
    lower_hex_32(&digest.finalize())
}

fn update_digest(digest: &mut Sha256, value: &str) {
    let bytes = value.as_bytes();
    let length = u32::try_from(bytes.len()).unwrap_or(u32::MAX);
    digest.update(length.to_be_bytes());
    digest.update(bytes);
}

fn lower_hex_32(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut output = String::with_capacity(bytes.len().saturating_mul(2));
    for byte in bytes {
        output.push(char::from(HEX[usize::from(byte >> 4)]));
        output.push(char::from(HEX[usize::from(byte & 0x0f)]));
    }
    output
}

fn annualized(metric: CompanyValuationMetricV1) -> Option<i64> {
    let adjusted = coverage_adjusted(metric)?;
    Some(
        i128::from(adjusted)
            .checked_mul(MONTHS_PER_YEAR)
            .map(clamp_i64)
            .unwrap_or(i64::MAX),
    )
}

fn annualized_positive_difference(
    income: CompanyValuationMetricV1,
    upkeep: CompanyValuationMetricV1,
) -> Option<i64> {
    let adjusted_income = i128::from(coverage_adjusted(income)?);
    let adjusted_upkeep = i128::from(coverage_adjusted(upkeep)?);
    let monthly = adjusted_income.checked_sub(adjusted_upkeep).unwrap_or(
        if adjusted_income >= adjusted_upkeep {
            i128::from(i64::MAX)
        } else {
            0
        },
    );
    if monthly <= 0 {
        return Some(0);
    }
    Some(
        monthly
            .checked_mul(MONTHS_PER_YEAR)
            .map(clamp_i64)
            .unwrap_or(i64::MAX),
    )
}

fn coverage_adjusted(metric: CompanyValuationMetricV1) -> Option<i64> {
    if metric.source_count() == 0 || metric.present_source_count() == 0 {
        return None;
    }
    if metric.known_sum_minor_units() <= 0 {
        return Some(0);
    }
    let numerator = i128::from(metric.known_sum_minor_units())
        .checked_mul(i128::from(metric.source_count()))?;
    let rounded = rounded_divide_nonnegative(numerator, i128::from(metric.present_source_count()))?;
    Some(clamp_i64(rounded))
}

fn coverage_factor(income: CompanyValuationMetricV1, upkeep: CompanyValuationMetricV1) -> f64 {
    let income_coverage = coverage_ppm(income);
    let coverage = if upkeep.present_source_count() > 0 {
        income_coverage.min(coverage_ppm(upkeep))
    } else {
        income_coverage
    };
    let range_scaled = COVERAGE_FACTOR_RANGE_PPM
        .checked_mul(coverage)
        .and_then(|value| value.checked_div(RATE_PPM_UNIT_DENOMINATOR.into()))
        .unwrap_or(i128::MAX);
    let scaled = MINIMUM_COVERAGE_FACTOR_PPM.saturating_add(range_scaled);
    scaled as f64 / RATE_PPM_UNIT_DENOMINATOR as f64
}

fn coverage_ppm(metric: CompanyValuationMetricV1) -> i128 {
    if metric.source_count() == 0 {
        return 0;
    }
    let ratio = i128::from(metric.present_source_count())
        .checked_mul(RATE_PPM_UNIT_DENOMINATOR.into())
        .and_then(|value| value.checked_div(i128::from(metric.source_count())))
        .unwrap_or(0);
    ratio.min(RATE_PPM_UNIT_DENOMINATOR.into())
}

fn rounded_divide_nonnegative(numerator: i128, denominator: i128) -> Option<i128> {
    if numerator < 0 || denominator <= 0 {
        return None;
    }
    let quotient = numerator.checked_div(denominator)?;
    let remainder = numerator.checked_rem(denominator)?;
    if remainder
        .checked_mul(2)
        .is_some_and(|twice| twice >= denominator)
    {
        quotient.checked_add(1)
    } else {
        Some(quotient)
    }
}

fn ceiling_divide(numerator: i128, denominator: i128) -> Option<i128> {
    if numerator < 0 || denominator <= 0 {
        return None;
    }
    let quotient = numerator.checked_div(denominator)?;
    let remainder = numerator.checked_rem(denominator)?;
    if remainder == 0 {
        Some(quotient)
    } else {
        quotient.checked_add(1)
    }
}

fn saturating_add_i64(left: i64, right: i64) -> i64 {
    left.saturating_add(right)
}

fn saturated_double_to_long(value: f64) -> i64 {
    if !value.is_finite() || value >= i64::MAX as f64 {
        i64::MAX
    } else {
        value.round().max(0.0) as i64
    }
}

fn clamp_i64(value: i128) -> i64 {
    value.clamp(i128::from(i64::MIN), i128::from(i64::MAX)) as i64
}

#[cfg(test)]
mod tests {
    use super::{
        market_cap_credits, reference_price, reprice_disruption,
        NpcEquityBootstrapValuationErrorV1, NpcEquityBootstrapValuationPolicyV1,
        DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
        DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS,
    };
    use crate::company_valuation_gap::{CompanyValuationMetricV1, CompanyValuationSectorRoleV1};

    #[test]
    fn default_policy_hash_matches_legacy_java_contract_vector() {
        let policy = NpcEquityBootstrapValuationPolicyV1::new(
            DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS,
            DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
        )
        .expect("default policy");
        assert_eq!(
            policy.policy_hash(),
            "3e5d97a1728cfe47935a0441ebc6313c851d7e49a1a50dd2eb50da4d2dfd9ef1"
        );
    }

    #[test]
    fn market_cap_and_reference_price_keep_bounded_policy_scale() {
        let income = CompanyValuationMetricV1::new(36_000_000_000, 1, 1).expect("income");
        let upkeep = CompanyValuationMetricV1::new(12_000_000_000, 1, 1).expect("upkeep");
        let cap = market_cap_credits(
            CompanyValuationSectorRoleV1::Logistics,
            income,
            upkeep,
            DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS,
            DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
        )
        .expect("market cap");
        assert!((DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS
            ..=DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS)
            .contains(&cap));
        let price = reference_price(cap, 10_000_000, 100)
            .expect("valid inputs")
            .expect("price");
        assert_eq!(price % 100, 0);
    }

    #[test]
    fn complete_exposure_floors_market_cap_and_invalid_inputs_fail_closed() {
        let repriced = reprice_disruption(5, true, Some(60_000)).expect("repriced");
        assert!(repriced.applied());
        assert!(repriced.floored_at_minimum());
        assert_eq!(repriced.adjusted_market_cap_credits(), 1);
        assert_eq!(
            reprice_disruption(0, true, Some(1)),
            Err(NpcEquityBootstrapValuationErrorV1::InvalidBaseMarketCap)
        );
    }
}
