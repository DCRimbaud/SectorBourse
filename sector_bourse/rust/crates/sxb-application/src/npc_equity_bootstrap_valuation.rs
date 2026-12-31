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
pub const NPC_EQUITY_BOOTSTRAP_POLICY_VERSION: &str = "npc-equity-market-cap-anchor-v5";
/// 当前产业停产重定价政策版本。
pub const INDUSTRY_DISRUPTION_REPRICING_POLICY_VERSION: &str = "industry-disruption-repricing-v1";
/// 默认模型市值下限，单位为整信用点。
pub const DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS: i64 = 6_300_000_000;
/// 默认模型市值技术安全上限，单位为整信用点。
///
/// <p>它不是经济意义上的“公司最多值这么多”，而是与价格原始单位上限配套的溢出保护。
/// 正常运行中几十座殖民地公司的经营规模会沿幂函数自然增长到远高于旧 200 亿封顶，
/// 但不应接近该绝对边界。
pub const DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS: i64 = 1_000_000_000_000_000;

const CURVE_REFERENCE_ECONOMIC_MASS_CREDITS: i128 = 1_000_000;
const CURVE_REFERENCE_MARKET_CAP_MULTIPLIER_PPM: i128 = 2_000_000;
const PPM_DENOMINATOR: i128 = 1_000_000;
const CURVE_ROOT_SCALE: u128 = 512;
const MAX_SCALE_RATIO: i128 = 1_000_000_000;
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

/// 从收入、维护与行业角色计算模型市值。
///
/// <p>基础经济规模直接来自真实经营证据：年化收入加上非负经营盈余的两倍强调，再乘行业角色
/// 和覆盖因子。规模到市值的映射使用 `0.9` 次幂的平滑曲线，使十家规模的公司约为一家规模
/// 的八倍，而不是被固定上限压成同价；最低市值只作为上市底价，最大市值只作为配置的技术保险。
#[must_use]
pub fn market_cap_credits(
    role: CompanyValuationSectorRoleV1,
    income: CompanyValuationMetricV1,
    upkeep: CompanyValuationMetricV1,
    minimum_market_cap_credits: i64,
    maximum_market_cap_credits: i64,
) -> Option<i64> {
    if minimum_market_cap_credits <= 0 || maximum_market_cap_credits < minimum_market_cap_credits {
        return None;
    }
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
    let economic_mass_credits = i128::from(clamp_i64(ceiling_divide(
        adjusted_minor,
        PRICE_SCALE.into(),
    )?));
    if economic_mass_credits <= 0 {
        return None;
    }
    let modeled = power_law_market_cap_credits(economic_mass_credits, minimum_market_cap_credits);
    let coverage_ppm = coverage_factor_ppm(income, upkeep);
    let covered = i128::from(modeled)
        .saturating_mul(coverage_ppm)
        .checked_div(i128::from(RATE_PPM_UNIT_DENOMINATOR))?;
    let floored = covered.max(i128::from(minimum_market_cap_credits));
    let bounded = floored.min(i128::from(maximum_market_cap_credits));
    i64::try_from(bounded).ok()
}

/// 将归一化经营规模映射为市值，使用确定性的 `x^0.9` 定点曲线。
///
/// <p>`x^0.9 = x / x^0.1`：先按 1,000,000 信用点的参考规模求线性基准，再用 512 倍定标
/// 的十次整数根计算 `x^0.1`。512 的十次方乘最大规模比仍落在 `u128` 内，因而不依赖跨平台
/// `powf` 浮点实现，也不存在 200 亿这类经济硬封顶。参考市值取最低市值的两倍，使默认最小锚
/// `63 亿` 附近的普通公司落在约 `1,000–1,260` 信用点，而持续扩产的公司沿同一光滑曲线增长。
fn power_law_market_cap_credits(
    economic_mass_credits: i128,
    minimum_market_cap_credits: i64,
) -> i64 {
    let reference_cap = i128::from(minimum_market_cap_credits)
        .saturating_mul(CURVE_REFERENCE_MARKET_CAP_MULTIPLIER_PPM)
        .saturating_div(PPM_DENOMINATOR);
    let maximum_mass = CURVE_REFERENCE_ECONOMIC_MASS_CREDITS.saturating_mul(MAX_SCALE_RATIO);
    let clamped_mass = economic_mass_credits.clamp(1, maximum_mass);
    let root_power = CURVE_ROOT_SCALE.pow(10);
    // 先把参考规模拆成整数商和余数，避免先做 `1e15 × 512^10` 的中间乘积时超过
    // u128 上限。拆分后的商最多 10^9、余数小于参考规模，两项都能安全进入 u128；
    // 这样高位区间仍保持 `x^0.9` 单调，不会因饱和除法在接近技术阀值时突然跌价。
    let reference = CURVE_REFERENCE_ECONOMIC_MASS_CREDITS as u128;
    let mass = clamped_mass as u128;
    let whole_reference_units = mass.checked_div(reference).unwrap_or(0);
    let remaining_reference_units = mass.checked_rem(reference).unwrap_or(0);
    let scaled = whole_reference_units
        .saturating_mul(root_power)
        .saturating_add(
            remaining_reference_units
                .saturating_mul(root_power)
                .checked_div(reference)
                .unwrap_or(0),
        );
    let root = floor_nth_root(scaled, 10);
    if root == 0 {
        return 0;
    }
    let linear = reference_cap
        .saturating_mul(clamped_mass)
        .checked_div(CURVE_REFERENCE_ECONOMIC_MASS_CREDITS)
        .unwrap_or(i128::MAX);
    let curved = linear
        .saturating_mul(CURVE_ROOT_SCALE as i128)
        .saturating_add(root.checked_div(2).unwrap_or(0) as i128)
        .checked_div(root as i128)
        .unwrap_or(i128::MAX);
    clamp_i64(curved)
}

/// 二分查找 `floor(value^(1/degree))`，指数固定很小，单次评估只做十次饱和乘法。
fn floor_nth_root(value: u128, degree: u32) -> u128 {
    if value <= 1 || degree <= 1 {
        return value;
    }
    let mut low = 0_u128;
    let mut high = 1_u128;
    while power_at_most(high, degree, value) {
        low = high;
        high = high.saturating_mul(2);
        if high == u128::MAX {
            break;
        }
    }
    while low.saturating_add(1) < high {
        let middle = low.saturating_add(high.saturating_sub(low).checked_div(2).unwrap_or(0));
        if power_at_most(middle, degree, value) {
            low = middle;
        } else {
            high = middle;
        }
    }
    low
}

fn power_at_most(base: u128, exponent: u32, limit: u128) -> bool {
    let mut accumulated = 1_u128;
    for _ in 0..exponent {
        if base != 0 && accumulated > limit.checked_div(base).unwrap_or(u128::MAX) {
            return false;
        }
        accumulated = accumulated.saturating_mul(base);
    }
    accumulated <= limit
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
    update_digest(&mut digest, "1000000");
    update_digest(&mut digest, "2000000");
    update_digest(&mut digest, "9/10");
    update_digest(&mut digest, "512");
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

fn coverage_factor_ppm(income: CompanyValuationMetricV1, upkeep: CompanyValuationMetricV1) -> i128 {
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
    MINIMUM_COVERAGE_FACTOR_PPM.saturating_add(range_scaled)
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

fn clamp_i64(value: i128) -> i64 {
    value.clamp(i128::from(i64::MIN), i128::from(i64::MAX)) as i64
}

#[cfg(test)]
mod tests {
    use super::{
        market_cap_credits, power_law_market_cap_credits, reference_price, reprice_disruption,
        NpcEquityBootstrapValuationErrorV1, NpcEquityBootstrapValuationPolicyV1,
        DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
        DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS,
    };
    use crate::company_valuation_gap::{CompanyValuationMetricV1, CompanyValuationSectorRoleV1};

    #[test]
    fn default_policy_hash_matches_v5_contract_vector() {
        let policy = NpcEquityBootstrapValuationPolicyV1::new(
            DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS,
            DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
        )
        .expect("default policy");
        assert_eq!(
            policy.policy_hash(),
            "c8575671d985d8ffda1f5a7a7b900eacfcf87444636f885470e4c9e273d79881"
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
    fn power_curve_distinguishes_tenfold_scale_without_two_hundred_billion_cap() {
        let small_income = CompanyValuationMetricV1::new(500_000_000, 1, 1).expect("income");
        let small_upkeep = CompanyValuationMetricV1::new(250_000_000, 1, 1).expect("upkeep");
        let large_income = CompanyValuationMetricV1::new(5_000_000_000, 1, 1).expect("income");
        let large_upkeep = CompanyValuationMetricV1::new(2_500_000_000, 1, 1).expect("upkeep");
        let small = market_cap_credits(
            CompanyValuationSectorRoleV1::Unclassified,
            small_income,
            small_upkeep,
            DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS,
            DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
        )
        .expect("small cap");
        let large = market_cap_credits(
            CompanyValuationSectorRoleV1::Unclassified,
            large_income,
            large_upkeep,
            DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS,
            DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS,
        )
        .expect("large cap");
        assert!(small >= DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS);
        assert!(
            large > 20_000_000_000,
            "large company must escape the retired 20B cap: {large}"
        );
        assert!(large < DEFAULT_NPC_BOOTSTRAP_MAXIMUM_MARKET_CAP_CREDITS);
        let ratio_ppm = i128::from(large) * 1_000_000 / i128::from(small);
        assert!(
            (7_700_000..=8_200_000).contains(&ratio_ppm),
            "tenfold economic mass should map near 10^0.9 = 7.94x: {ratio_ppm}ppm"
        );
    }

    #[test]
    fn power_curve_stays_monotonic_after_intermediate_scaling_threshold() {
        let minimum = DEFAULT_NPC_BOOTSTRAP_MINIMUM_MARKET_CAP_CREDITS;
        let previous_threshold = power_law_market_cap_credits(274_000_000_000, minimum);
        let at_threshold = power_law_market_cap_credits(275_000_000_000, minimum);
        let after_threshold = power_law_market_cap_credits(280_000_000_000, minimum);
        let far_above = power_law_market_cap_credits(1_000_000_000_000, minimum);
        assert!(
            at_threshold > previous_threshold,
            "threshold must not introduce a downward step: {previous_threshold} -> {at_threshold}"
        );
        assert!(
            after_threshold > at_threshold,
            "curve must keep growing above old overflow boundary: {at_threshold} -> {after_threshold}"
        );
        assert!(
            after_threshold >= 990_000_000_000_000,
            "high-scale company should approach the configured technical ceiling smoothly: {after_threshold}"
        );
        assert!(
            far_above >= after_threshold,
            "high-scale curve must never reverse as economic mass grows"
        );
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
