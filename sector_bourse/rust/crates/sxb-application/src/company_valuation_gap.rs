//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/company_valuation_gap.rs
//! Crate：sxb-application
//!
//! 职责：
//!   定义公司估值共享原始输入，并按冻结估值政策计算基本面参考价、估值缺口和单日收敛。
//!
//! 边界与不变量：
//!   纯定点计算，不读取游戏、存档、UI 或 JNI；缺失收入证据与超出可表示价格时显式返回不可用。
//!
//! 已知风险：
//!   产业经营投影与停产投影仍由上游观察/投影链提供；本模块只拥有依赖这些原始投影的估值与财务计算输入边界。
//!
//! 最近修改：2026-12-19
//! SXB-RUST-FILE-HEADER:END

const PPM_DENOMINATOR: i128 = 1_000_000;
const MAX_PRICE_RAW: i128 = 1_000_000_000_000;

use crate::fundamental_price_anchor::{converge_fundamental_price, daily_anchor_convergence_ppm};
use crate::npc_equity_bootstrap_valuation::{
    market_cap_credits as bootstrap_market_cap_credits,
    reference_price as bootstrap_reference_price,
    reprice_disruption as bootstrap_reprice_disruption,
};

/// 估值输入校验或定点算术失败。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyValuationGapErrorV1 {
    /// 输入字段不在本策略允许的范围。
    InvalidInput(&'static str),
    /// 展示给玩家的 ppm 结果超出规范有符号长整数范围。
    ArithmeticOverflow(&'static str),
}

impl CompanyValuationGapErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidInput(_) => "SXB-VALUATION-GAP-INVALID-INPUT",
            Self::ArithmeticOverflow(_) => "SXB-VALUATION-GAP-OVERFLOW",
        }
    }
}

/// 经济行业角色；角色倍数属于冻结的估值策略。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyValuationSectorRoleV1 {
    /// 初级生产。
    Productive,
    /// 加工。
    Processing,
    /// 制造。
    Manufacturing,
    /// 物流。
    Logistics,
    /// 服务。
    Services,
    /// 防务。
    Defense,
    /// 治理。
    Governance,
    /// 社会活动。
    Social,
    /// 长期资本项目。
    CapitalProject,
    /// 研究。
    Research,
    /// 金融。
    Finance,
    /// 未分类。
    Unclassified,
}

impl CompanyValuationSectorRoleV1 {
    pub(crate) const fn multiplier_ppm(self) -> i128 {
        match self {
            Self::Productive => 900_000,
            Self::Processing => 1_000_000,
            Self::Manufacturing => 1_100_000,
            Self::Logistics => 1_050_000,
            Self::Services => 950_000,
            Self::Defense => 1_200_000,
            Self::Governance => 850_000,
            Self::Social => 800_000,
            Self::CapitalProject => 1_300_000,
            Self::Research => 1_250_000,
            Self::Finance => 1_150_000,
            Self::Unclassified => 1_000_000,
        }
    }
}

/// 带覆盖计数的经济指标聚合。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CompanyValuationMetricV1 {
    known_sum_minor_units: i64,
    source_count: u32,
    present_source_count: u32,
}

impl CompanyValuationMetricV1 {
    /// 创建经范围校验的指标聚合输入。
    pub fn new(
        known_sum_minor_units: i64,
        source_count: u32,
        present_source_count: u32,
    ) -> Result<Self, CompanyValuationGapErrorV1> {
        if present_source_count > source_count {
            return Err(CompanyValuationGapErrorV1::InvalidInput(
                "presentSourceCount",
            ));
        }
        Ok(Self {
            known_sum_minor_units,
            source_count,
            present_source_count,
        })
    }

    /// 返回已知来源的定点合计。
    #[must_use]
    pub const fn known_sum_minor_units(self) -> i64 {
        self.known_sum_minor_units
    }

    /// 返回来源总数。
    #[must_use]
    pub const fn source_count(self) -> u32 {
        self.source_count
    }

    /// 返回实际提供指标值的来源数。
    #[must_use]
    pub const fn present_source_count(self) -> u32 {
        self.present_source_count
    }

    /// 覆盖完整时返回已知合计，否则为空。
    #[must_use]
    pub const fn complete_sum_minor_units(self) -> Option<i64> {
        if self.present_source_count == self.source_count {
            Some(self.known_sum_minor_units)
        } else {
            None
        }
    }
}

/// 单次公司查询携带的停产暴露原始投影。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CompanyValuationDisruptionV1 {
    fully_complete: bool,
    known_total_exposure_minor_units: Option<i64>,
    known_current_remaining_loss_minor_units: Option<i64>,
    known_one_day_income_loss_minor_units: Option<i64>,
    known_sixty_day_income_loss_minor_units: Option<i64>,
    known_one_hundred_twenty_day_income_loss_minor_units: Option<i64>,
    known_permanent_damage_minor_units: Option<i64>,
    known_restart_cost_minor_units: Option<i64>,
}

impl CompanyValuationDisruptionV1 {
    /// 返回没有任何停产暴露的空事实，供不涉及停产的纯财务投影复用同一缩放公式。
    #[must_use]
    pub const fn empty() -> Self {
        Self {
            fully_complete: false,
            known_total_exposure_minor_units: None,
            known_current_remaining_loss_minor_units: None,
            known_one_day_income_loss_minor_units: None,
            known_sixty_day_income_loss_minor_units: None,
            known_one_hundred_twenty_day_income_loss_minor_units: None,
            known_permanent_damage_minor_units: None,
            known_restart_cost_minor_units: None,
        }
    }

    /// 创建经非负范围校验的停产原始投影。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        fully_complete: bool,
        known_total_exposure_minor_units: Option<i64>,
        known_current_remaining_loss_minor_units: Option<i64>,
        known_one_day_income_loss_minor_units: Option<i64>,
        known_sixty_day_income_loss_minor_units: Option<i64>,
        known_one_hundred_twenty_day_income_loss_minor_units: Option<i64>,
        known_permanent_damage_minor_units: Option<i64>,
        known_restart_cost_minor_units: Option<i64>,
    ) -> Result<Self, CompanyValuationGapErrorV1> {
        validate_optional_non_negative(
            known_total_exposure_minor_units,
            "knownTotalExposureMinorUnits",
        )?;
        validate_optional_non_negative(
            known_current_remaining_loss_minor_units,
            "knownCurrentRemainingLossMinorUnits",
        )?;
        validate_optional_non_negative(
            known_one_day_income_loss_minor_units,
            "knownOneDayIncomeLossMinorUnits",
        )?;
        validate_optional_non_negative(
            known_sixty_day_income_loss_minor_units,
            "knownSixtyDayIncomeLossMinorUnits",
        )?;
        validate_optional_non_negative(
            known_one_hundred_twenty_day_income_loss_minor_units,
            "knownOneHundredTwentyDayIncomeLossMinorUnits",
        )?;
        validate_optional_non_negative(
            known_permanent_damage_minor_units,
            "knownPermanentDamageMinorUnits",
        )?;
        validate_optional_non_negative(
            known_restart_cost_minor_units,
            "knownRestartCostMinorUnits",
        )?;
        Ok(Self {
            fully_complete,
            known_total_exposure_minor_units,
            known_current_remaining_loss_minor_units,
            known_one_day_income_loss_minor_units,
            known_sixty_day_income_loss_minor_units,
            known_one_hundred_twenty_day_income_loss_minor_units,
            known_permanent_damage_minor_units,
            known_restart_cost_minor_units,
        })
    }

    /// 返回停产证据是否完整覆盖全部设施。
    #[must_use]
    pub const fn fully_complete(self) -> bool {
        self.fully_complete
    }

    /// 返回全部已知停产暴露合计。
    #[must_use]
    pub const fn known_total_exposure_minor_units(self) -> Option<i64> {
        self.known_total_exposure_minor_units
    }

    /// 返回当前剩余停产收入损失。
    #[must_use]
    pub const fn known_current_remaining_loss_minor_units(self) -> Option<i64> {
        self.known_current_remaining_loss_minor_units
    }

    /// 返回 1 日停产收入损失。
    #[must_use]
    pub const fn known_one_day_income_loss_minor_units(self) -> Option<i64> {
        self.known_one_day_income_loss_minor_units
    }

    /// 返回 60 日停产收入损失。
    #[must_use]
    pub const fn known_sixty_day_income_loss_minor_units(self) -> Option<i64> {
        self.known_sixty_day_income_loss_minor_units
    }

    /// 返回 120 日停产收入损失。
    #[must_use]
    pub const fn known_one_hundred_twenty_day_income_loss_minor_units(self) -> Option<i64> {
        self.known_one_hundred_twenty_day_income_loss_minor_units
    }

    /// 返回已知永久损伤。
    #[must_use]
    pub const fn known_permanent_damage_minor_units(self) -> Option<i64> {
        self.known_permanent_damage_minor_units
    }

    /// 返回已知重启成本。
    #[must_use]
    pub const fn known_restart_cost_minor_units(self) -> Option<i64> {
        self.known_restart_cost_minor_units
    }
}

/// 单次公司估值缺口查询的全部原始输入。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CompanyValuationGapInputV1 {
    role: CompanyValuationSectorRoleV1,
    income: CompanyValuationMetricV1,
    upkeep: CompanyValuationMetricV1,
    shares_outstanding_units: i64,
    minimum_market_cap_credits: i64,
    maximum_market_cap_credits: i64,
    tick_size_raw: i64,
    current_price_raw: i64,
    disruption: CompanyValuationDisruptionV1,
}

impl CompanyValuationGapInputV1 {
    /// 创建经范围校验的估值查询输入。
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        role: CompanyValuationSectorRoleV1,
        income: CompanyValuationMetricV1,
        upkeep: CompanyValuationMetricV1,
        shares_outstanding_units: i64,
        minimum_market_cap_credits: i64,
        maximum_market_cap_credits: i64,
        tick_size_raw: i64,
        current_price_raw: i64,
        disruption: CompanyValuationDisruptionV1,
    ) -> Result<Self, CompanyValuationGapErrorV1> {
        if shares_outstanding_units <= 0 {
            return Err(CompanyValuationGapErrorV1::InvalidInput(
                "sharesOutstandingUnits",
            ));
        }
        if minimum_market_cap_credits <= 0
            || maximum_market_cap_credits < minimum_market_cap_credits
        {
            return Err(CompanyValuationGapErrorV1::InvalidInput("marketCapPolicy"));
        }
        if tick_size_raw <= 0 || i128::from(tick_size_raw) > MAX_PRICE_RAW {
            return Err(CompanyValuationGapErrorV1::InvalidInput("tickSizeRaw"));
        }
        if current_price_raw <= 0 || i128::from(current_price_raw) > MAX_PRICE_RAW {
            return Err(CompanyValuationGapErrorV1::InvalidInput("currentPriceRaw"));
        }
        if income.source_count != upkeep.source_count {
            return Err(CompanyValuationGapErrorV1::InvalidInput("sourceCount"));
        }
        Ok(Self {
            role,
            income,
            upkeep,
            shares_outstanding_units,
            minimum_market_cap_credits,
            maximum_market_cap_credits,
            tick_size_raw,
            current_price_raw,
            disruption,
        })
    }

    /// 返回收入聚合输入。
    #[must_use]
    pub const fn income(self) -> CompanyValuationMetricV1 {
        self.income
    }

    /// 返回维护聚合输入。
    #[must_use]
    pub const fn upkeep(self) -> CompanyValuationMetricV1 {
        self.upkeep
    }

    /// 返回冻结总股本。
    #[must_use]
    pub const fn shares_outstanding_units(self) -> i64 {
        self.shares_outstanding_units
    }

    /// 返回当前正价格原始值。
    #[must_use]
    pub const fn current_price_raw(self) -> i64 {
        self.current_price_raw
    }

    /// 返回停产暴露原始投影。
    #[must_use]
    pub const fn disruption(self) -> CompanyValuationDisruptionV1 {
        self.disruption
    }
}

/// 公司参考价与当前价的只读估值空间结果。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CompanyValuationGapOutcomeV1 {
    /// 参考价、缺口和单日收敛均可用。
    Available {
        /// 经 tick 量化的正基本面参考价。
        fundamental_reference_price_raw: i64,
        /// （参考价 - 当前价）/ 当前价，单位为 ppm。
        valuation_gap_ppm: i64,
        /// 按慢速估值引力得到的一日价格变化，单位为 ppm。
        one_day_convergence_move_ppm: i64,
    },
    /// 证据不足或参考价超出可表示范围。
    Unavailable {
        /// 稳定不可用原因。
        reason: &'static str,
    },
}

/// 按冻结政策计算公司基本面参考价、估值缺口和慢速单日估值修正。
pub fn company_valuation_gap(
    input: &CompanyValuationGapInputV1,
) -> Result<CompanyValuationGapOutcomeV1, CompanyValuationGapErrorV1> {
    let base_market_cap = match market_cap_credits(input) {
        Some(value) => value,
        None => {
            return Ok(CompanyValuationGapOutcomeV1::Unavailable {
                reason: "INSUFFICIENT_OPERATING_EVIDENCE",
            });
        }
    };
    let adjusted_market_cap = reprice_disruption(input, base_market_cap);
    let base_reference_price = match reference_price(
        adjusted_market_cap,
        input.shares_outstanding_units,
        input.tick_size_raw,
    ) {
        Some(value) => value,
        None => {
            return Ok(CompanyValuationGapOutcomeV1::Unavailable {
                reason: "REFERENCE_PRICE_OUT_OF_RANGE",
            });
        }
    };
    let reference_price = base_reference_price;
    let reference_price_i128 = i128::from(reference_price);
    let current_price_i128 = i128::from(input.current_price_raw);
    let valuation_difference = reference_price_i128.checked_sub(current_price_i128).ok_or(
        CompanyValuationGapErrorV1::ArithmeticOverflow("valuationGapPpm"),
    )?;
    let valuation_gap_ppm = ratio_ppm(valuation_difference, current_price_i128, "valuationGapPpm")?;
    let moved = i128::from(
        converge_fundamental_price(
            input.current_price_raw,
            reference_price,
            daily_anchor_convergence_ppm(input.current_price_raw, reference_price),
        )
        .map_err(|_| CompanyValuationGapErrorV1::ArithmeticOverflow("oneDayConvergenceMovePpm"))?,
    );
    let moved_difference = moved.checked_sub(current_price_i128).ok_or(
        CompanyValuationGapErrorV1::ArithmeticOverflow("oneDayConvergenceMovePpm"),
    )?;
    let one_day_convergence_move_ppm = ratio_ppm(
        moved_difference,
        current_price_i128,
        "oneDayConvergenceMovePpm",
    )?;
    Ok(CompanyValuationGapOutcomeV1::Available {
        fundamental_reference_price_raw: reference_price,
        valuation_gap_ppm,
        one_day_convergence_move_ppm,
    })
}

fn market_cap_credits(input: &CompanyValuationGapInputV1) -> Option<i64> {
    bootstrap_market_cap_credits(
        input.role,
        input.income,
        input.upkeep,
        input.minimum_market_cap_credits,
        input.maximum_market_cap_credits,
    )
}

fn reprice_disruption(input: &CompanyValuationGapInputV1, base_market_cap_credits: i64) -> i64 {
    bootstrap_reprice_disruption(
        base_market_cap_credits,
        input.disruption.fully_complete,
        input.disruption.known_total_exposure_minor_units,
    )
    .map(|result| result.adjusted_market_cap_credits())
    .unwrap_or(1)
}

fn reference_price(
    market_cap_credits: i64,
    shares_outstanding_units: i64,
    tick_size_raw: i64,
) -> Option<i64> {
    bootstrap_reference_price(market_cap_credits, shares_outstanding_units, tick_size_raw)
        .ok()
        .flatten()
}

fn ratio_ppm(
    numerator: i128,
    denominator: i128,
    field: &'static str,
) -> Result<i64, CompanyValuationGapErrorV1> {
    if denominator <= 0 {
        return Err(CompanyValuationGapErrorV1::InvalidInput(field));
    }
    let scaled = numerator
        .checked_mul(PPM_DENOMINATOR)
        .ok_or(CompanyValuationGapErrorV1::ArithmeticOverflow(field))?;
    let rounded = half_away_from_zero_divide(scaled, denominator)
        .ok_or(CompanyValuationGapErrorV1::ArithmeticOverflow(field))?;
    i64::try_from(rounded).map_err(|_| CompanyValuationGapErrorV1::ArithmeticOverflow(field))
}

fn half_away_from_zero_divide(numerator: i128, denominator: i128) -> Option<i128> {
    if denominator <= 0 {
        return None;
    }
    let negative = numerator < 0;
    let absolute = numerator.checked_abs()?;
    let mut quotient = absolute.checked_div(denominator)?;
    let remainder = absolute.checked_rem(denominator)?;
    if remainder
        .checked_mul(2)
        .is_some_and(|twice| twice >= denominator)
    {
        quotient = quotient.checked_add(1)?;
    }
    if negative {
        quotient.checked_neg()
    } else {
        Some(quotient)
    }
}

fn validate_optional_non_negative(
    value: Option<i64>,
    field: &'static str,
) -> Result<(), CompanyValuationGapErrorV1> {
    if value.is_some_and(|number| number < 0) {
        Err(CompanyValuationGapErrorV1::InvalidInput(field))
    } else {
        Ok(())
    }
}

#[cfg(test)]
#[allow(clippy::arithmetic_side_effects, clippy::expect_used)]
mod tests {
    use super::{
        company_valuation_gap, CompanyValuationDisruptionV1, CompanyValuationGapErrorV1,
        CompanyValuationGapInputV1, CompanyValuationGapOutcomeV1, CompanyValuationMetricV1,
        CompanyValuationSectorRoleV1,
    };

    fn metric(known_sum: i64, sources: u32) -> CompanyValuationMetricV1 {
        CompanyValuationMetricV1::new(known_sum, sources, sources).expect("metric")
    }

    fn disruption(
        fully_complete: bool,
        known_total_exposure: Option<i64>,
    ) -> CompanyValuationDisruptionV1 {
        CompanyValuationDisruptionV1::new(
            fully_complete,
            known_total_exposure,
            None,
            None,
            None,
            None,
            None,
            None,
        )
        .expect("disruption")
    }

    fn saturated_policy_input(
        current_price: i64,
        disruption_complete: bool,
        exposure: Option<i64>,
    ) -> CompanyValuationGapInputV1 {
        CompanyValuationGapInputV1::new(
            CompanyValuationSectorRoleV1::Unclassified,
            metric(50_000_000_000, 1),
            metric(0, 1),
            10_000_000,
            6_300_000_000,
            20_000_000_000,
            100,
            current_price,
            disruption(disruption_complete, exposure),
        )
        .expect("input")
    }

    #[test]
    fn computes_reference_gap_and_asymmetric_convergence_from_fixed_policy() {
        let outcome = company_valuation_gap(&saturated_policy_input(19_000_000, false, None))
            .expect("outcome");
        assert_eq!(
            outcome,
            CompanyValuationGapOutcomeV1::Available {
                fundamental_reference_price_raw: 20_000_000,
                valuation_gap_ppm: 52_632,
                one_day_convergence_move_ppm: 116,
            }
        );
    }

    #[test]
    fn upside_convergence_is_slower_than_undervaluation_recovery() {
        let outcome = company_valuation_gap(&saturated_policy_input(21_000_000, false, None))
            .expect("outcome");
        assert_eq!(
            outcome,
            CompanyValuationGapOutcomeV1::Available {
                fundamental_reference_price_raw: 20_000_000,
                valuation_gap_ppm: -47_619,
                one_day_convergence_move_ppm: -52,
            }
        );
    }

    #[test]
    fn complete_disruption_exposure_reduces_reference_price() {
        let base =
            company_valuation_gap(&saturated_policy_input(1_000_000, false, None)).expect("base");
        let repriced = company_valuation_gap(&saturated_policy_input(
            1_000_000,
            true,
            Some(60_000_000_000_000),
        ))
        .expect("repriced");
        assert!(matches!(
            base,
            CompanyValuationGapOutcomeV1::Available {
                fundamental_reference_price_raw: 20_000_000,
                ..
            }
        ));
        assert!(matches!(
            repriced,
            CompanyValuationGapOutcomeV1::Available {
                fundamental_reference_price_raw: 14_000_000,
                ..
            }
        ));
    }

    #[test]
    fn explicit_legacy_max_cap_still_bounds_reference_and_convergence_vector() {
        let input = CompanyValuationGapInputV1::new(
            CompanyValuationSectorRoleV1::Manufacturing,
            metric(3_600_000_000, 1),
            metric(1_200_000_000, 1),
            10_000_000,
            6_300_000_000,
            20_000_000_000,
            100,
            18_277_500,
            disruption(false, None),
        )
        .expect("input");
        assert_eq!(
            company_valuation_gap(&input).expect("outcome"),
            CompanyValuationGapOutcomeV1::Available {
                fundamental_reference_price_raw: 20_000_000,
                valuation_gap_ppm: 94_242,
                one_day_convergence_move_ppm: 207,
            }
        );
    }

    #[test]
    fn missing_income_evidence_is_explicitly_unavailable() {
        let input = CompanyValuationGapInputV1::new(
            CompanyValuationSectorRoleV1::Services,
            CompanyValuationMetricV1::new(10_000, 2, 0).expect("metric"),
            metric(1_000, 2),
            10_000_000,
            1_000,
            2_000,
            100,
            1_000,
            disruption(false, None),
        )
        .expect("input");
        assert_eq!(
            company_valuation_gap(&input).expect("outcome"),
            CompanyValuationGapOutcomeV1::Unavailable {
                reason: "INSUFFICIENT_OPERATING_EVIDENCE",
            }
        );
    }

    #[test]
    fn invalid_ranges_fail_closed() {
        assert!(matches!(
            CompanyValuationMetricV1::new(1, 1, 2),
            Err(CompanyValuationGapErrorV1::InvalidInput(
                "presentSourceCount"
            ))
        ));
        assert!(matches!(
            CompanyValuationGapInputV1::new(
                CompanyValuationSectorRoleV1::Productive,
                metric(1, 1),
                metric(0, 1),
                0,
                1_000,
                2_000,
                100,
                1_000,
                disruption(false, None),
            ),
            Err(CompanyValuationGapErrorV1::InvalidInput(
                "sharesOutstandingUnits"
            ))
        ));
        assert!(matches!(
            CompanyValuationGapInputV1::new(
                CompanyValuationSectorRoleV1::Productive,
                metric(1, 1),
                metric(0, 1),
                10,
                2_000,
                1_000,
                100,
                1_000,
                disruption(false, None),
            ),
            Err(CompanyValuationGapErrorV1::InvalidInput("marketCapPolicy"))
        ));
        assert!(matches!(
            CompanyValuationGapInputV1::new(
                CompanyValuationSectorRoleV1::Productive,
                metric(100, 1),
                CompanyValuationMetricV1::new(50, 2, 2).expect("upkeep"),
                10,
                1_000,
                2_000,
                100,
                1_000,
                disruption(false, None),
            ),
            Err(CompanyValuationGapErrorV1::InvalidInput("sourceCount"))
        ));
    }
}
