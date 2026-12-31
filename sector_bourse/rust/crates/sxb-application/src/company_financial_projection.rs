//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/company_financial_projection.rs
//! Crate：sxb-application
//!
//! 职责：
//!   把公司收入、维护、停产暴露与当前市值转换成玩家可见的公司财务只读投影。
//!
//! 边界与不变量：
//!   只处理传入的原始聚合，不读取游戏、存档、UI 或 JNI；缩放只改变金额尺度，不补造缺失来源或完整结果。
//!
//! 已知风险：
//!   公司经营与停产聚合仍由 WP1 上游投影提供；本模块只拥有市值尺度财务估算与停产暴露缩放。
//!
//! 最近修改：2026-12-18
//! SXB-RUST-FILE-HEADER:END

use crate::company_valuation_gap::{
    CompanyValuationDisruptionV1, CompanyValuationGapInputV1, CompanyValuationMetricV1,
};
use sxb_corporate::{
    is_quarter_close_game_day, quarter_index_for_game_day, InstrumentQuarterlyFinancialHistoryV1,
};

const RATE_DENOMINATOR: i128 = 1_000_000;
const ASSET_BASE_TO_MARKET_CAP_PPM: i128 = 600_000;
const MONTHLY_REVENUE_TO_MARKET_CAP_PPM: i128 = 37_500;

/// 单个财务指标的完整值、覆盖计数与完整合计。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CompanyFinancialMetricV1 {
    known_sum_minor_units: i64,
    source_count: u32,
    present_source_count: u32,
    complete_sum_minor_units: Option<i64>,
}

impl CompanyFinancialMetricV1 {
    fn from_input(metric: CompanyValuationMetricV1) -> Self {
        Self {
            known_sum_minor_units: metric.known_sum_minor_units(),
            source_count: metric.source_count(),
            present_source_count: metric.present_source_count(),
            complete_sum_minor_units: metric.complete_sum_minor_units(),
        }
    }

    fn scaled_from(metric: CompanyValuationMetricV1, scaled_known_sum_minor_units: i64) -> Self {
        Self {
            known_sum_minor_units: scaled_known_sum_minor_units,
            source_count: metric.source_count(),
            present_source_count: metric.present_source_count(),
            complete_sum_minor_units: metric
                .complete_sum_minor_units()
                .map(|_| scaled_known_sum_minor_units),
        }
    }

    /// 返回已知来源的规范合计。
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

    /// 覆盖完整时返回合计，否则为空。
    #[must_use]
    pub const fn complete_sum_minor_units(self) -> Option<i64> {
        self.complete_sum_minor_units
    }

    /// 返回该指标是否覆盖全部来源。
    #[must_use]
    pub const fn is_complete(self) -> bool {
        self.complete_sum_minor_units.is_some()
    }
}

/// 当前公司市值尺度下的财务与停产暴露只读投影。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CompanyFinancialProjectionV1 {
    income: CompanyFinancialMetricV1,
    upkeep: CompanyFinancialMetricV1,
    operating_result_minor_units: Option<i64>,
    market_cap_minor_units: Option<i64>,
    asset_base_minor_units: Option<i64>,
    shares_outstanding_units: Option<i64>,
    market_cap_scaled: bool,
    scaled_current_remaining_loss_minor_units: Option<i64>,
    scaled_one_day_income_loss_minor_units: Option<i64>,
    scaled_sixty_day_income_loss_minor_units: Option<i64>,
    scaled_one_hundred_twenty_day_income_loss_minor_units: Option<i64>,
    scaled_permanent_damage_minor_units: Option<i64>,
    scaled_restart_cost_minor_units: Option<i64>,
}

/// 单个已完成季度的财务趋势柱事实。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CompanyFinancialQuarterBarV1 {
    quarter_index: u64,
    as_of_game_day: u64,
    income_complete_sum_minor_units: i64,
    upkeep_complete_sum_minor_units: i64,
    operating_result_minor_units: i64,
}

impl CompanyFinancialQuarterBarV1 {
    /// 返回 0-based 季度序号。
    #[must_use]
    pub const fn quarter_index(self) -> u64 {
        self.quarter_index
    }

    /// 返回季度事实对应的游戏日。
    #[must_use]
    pub const fn as_of_game_day(self) -> u64 {
        self.as_of_game_day
    }

    /// 返回季度口径的完整收入投影。
    #[must_use]
    pub const fn income_complete_sum_minor_units(self) -> i64 {
        self.income_complete_sum_minor_units
    }

    /// 返回季度口径的完整维护费投影。
    #[must_use]
    pub const fn upkeep_complete_sum_minor_units(self) -> i64 {
        self.upkeep_complete_sum_minor_units
    }

    /// 返回季度经营利润投影。
    #[must_use]
    pub const fn operating_result_minor_units(self) -> i64 {
        self.operating_result_minor_units
    }
}

impl CompanyFinancialProjectionV1 {
    /// 返回收入指标投影。
    #[must_use]
    pub const fn income(self) -> CompanyFinancialMetricV1 {
        self.income
    }

    /// 返回维护指标投影。
    #[must_use]
    pub const fn upkeep(self) -> CompanyFinancialMetricV1 {
        self.upkeep
    }

    /// 返回收入减维护的完整经营结果；任一指标不完整或溢出时为空。
    #[must_use]
    pub const fn operating_result_minor_units(self) -> Option<i64> {
        self.operating_result_minor_units
    }

    /// 返回当前价乘冻结总股本得到的市值。
    #[must_use]
    pub const fn market_cap_minor_units(self) -> Option<i64> {
        self.market_cap_minor_units
    }

    /// 返回按市值固定比例估算的公司资产。
    #[must_use]
    pub const fn asset_base_minor_units(self) -> Option<i64> {
        self.asset_base_minor_units
    }

    /// 返回冻结总股本。
    #[must_use]
    pub const fn shares_outstanding_units(self) -> Option<i64> {
        self.shares_outstanding_units
    }

    /// 返回收入、维护与停产暴露是否已缩放到市值尺度。
    #[must_use]
    pub const fn market_cap_scaled(self) -> bool {
        self.market_cap_scaled
    }

    /// 返回缩放后的当前剩余停产损失。
    #[must_use]
    pub const fn scaled_current_remaining_loss_minor_units(self) -> Option<i64> {
        self.scaled_current_remaining_loss_minor_units
    }

    /// 返回缩放后的 1 日停产暴露。
    #[must_use]
    pub const fn scaled_one_day_income_loss_minor_units(self) -> Option<i64> {
        self.scaled_one_day_income_loss_minor_units
    }

    /// 返回缩放后的 60 日停产暴露。
    #[must_use]
    pub const fn scaled_sixty_day_income_loss_minor_units(self) -> Option<i64> {
        self.scaled_sixty_day_income_loss_minor_units
    }

    /// 返回缩放后的 120 日停产暴露。
    #[must_use]
    pub const fn scaled_one_hundred_twenty_day_income_loss_minor_units(self) -> Option<i64> {
        self.scaled_one_hundred_twenty_day_income_loss_minor_units
    }

    /// 返回缩放后的永久损伤。
    #[must_use]
    pub const fn scaled_permanent_damage_minor_units(self) -> Option<i64> {
        self.scaled_permanent_damage_minor_units
    }

    /// 返回缩放后的重启成本。
    #[must_use]
    pub const fn scaled_restart_cost_minor_units(self) -> Option<i64> {
        self.scaled_restart_cost_minor_units
    }
}

/// 计算公司当前市值尺度下的财务投影、经营结果与停产暴露缩放。
#[must_use]
pub fn company_financial_projection(
    input: &CompanyValuationGapInputV1,
) -> CompanyFinancialProjectionV1 {
    project_company_financials(
        input.income(),
        input.upkeep(),
        input.shares_outstanding_units(),
        input.current_price_raw(),
        input.disruption(),
    )
}

fn project_company_financials(
    raw_income: CompanyValuationMetricV1,
    raw_upkeep: CompanyValuationMetricV1,
    shares_outstanding_units: i64,
    current_price_raw: i64,
    disturbance: CompanyValuationDisruptionV1,
) -> CompanyFinancialProjectionV1 {
    let income = CompanyFinancialMetricV1::from_input(raw_income);
    let upkeep = CompanyFinancialMetricV1::from_input(raw_upkeep);
    let original_operating_result = operating_result(income, upkeep);
    let market_cap = market_cap_minor_units(current_price_raw, shares_outstanding_units);
    let Some(market_cap_minor_units) = market_cap else {
        return unscaled_projection(
            income,
            upkeep,
            original_operating_result,
            None,
            None,
            shares_outstanding_units,
            disturbance,
        );
    };
    let asset_base = proportional_minor_units(market_cap_minor_units, ASSET_BASE_TO_MARKET_CAP_PPM);
    let target_monthly_income =
        proportional_minor_units(market_cap_minor_units, MONTHLY_REVENUE_TO_MARKET_CAP_PPM);
    let raw_income_basis = coverage_adjusted_raw_income(raw_income);
    let (Some(asset_base_minor_units), Some(target), Some(basis)) =
        (asset_base, target_monthly_income, raw_income_basis)
    else {
        return unscaled_projection(
            income,
            upkeep,
            original_operating_result,
            Some(market_cap_minor_units),
            asset_base,
            shares_outstanding_units,
            disturbance,
        );
    };
    let scaled_income_known = scale_minor_units(raw_income.known_sum_minor_units(), target, basis);
    let scaled_upkeep_known = scale_minor_units(raw_upkeep.known_sum_minor_units(), target, basis);
    let (Some(scaled_income_known), Some(scaled_upkeep_known)) =
        (scaled_income_known, scaled_upkeep_known)
    else {
        return unscaled_projection(
            income,
            upkeep,
            original_operating_result,
            Some(market_cap_minor_units),
            Some(asset_base_minor_units),
            shares_outstanding_units,
            disturbance,
        );
    };
    let scaled_income = CompanyFinancialMetricV1::scaled_from(raw_income, scaled_income_known);
    let scaled_upkeep = CompanyFinancialMetricV1::scaled_from(raw_upkeep, scaled_upkeep_known);
    CompanyFinancialProjectionV1 {
        income: scaled_income,
        upkeep: scaled_upkeep,
        operating_result_minor_units: operating_result(scaled_income, scaled_upkeep),
        market_cap_minor_units: Some(market_cap_minor_units),
        asset_base_minor_units: Some(asset_base_minor_units),
        shares_outstanding_units: Some(shares_outstanding_units),
        market_cap_scaled: true,
        scaled_current_remaining_loss_minor_units: scale_optional(
            disturbance.known_current_remaining_loss_minor_units(),
            target,
            basis,
        ),
        scaled_one_day_income_loss_minor_units: scale_optional(
            disturbance.known_one_day_income_loss_minor_units(),
            target,
            basis,
        ),
        scaled_sixty_day_income_loss_minor_units: scale_optional(
            disturbance.known_sixty_day_income_loss_minor_units(),
            target,
            basis,
        ),
        scaled_one_hundred_twenty_day_income_loss_minor_units: scale_optional(
            disturbance.known_one_hundred_twenty_day_income_loss_minor_units(),
            target,
            basis,
        ),
        scaled_permanent_damage_minor_units: scale_optional(
            disturbance.known_permanent_damage_minor_units(),
            target,
            basis,
        ),
        scaled_restart_cost_minor_units: scale_optional(
            disturbance.known_restart_cost_minor_units(),
            target,
            basis,
        ),
    }
}

/// 从已提交季度历史和当前投影生成最近若干季度的经营趋势柱。
///
/// 历史事实只在季末日存在；这里逐条复用当前财务缩放公式。缺失完整覆盖、负参考价结果
/// 或溢出的季度直接跳过，绝不补零或把当前季度误标为已结算季度。返回值按季度升序，
/// 最多保留 `limit` 条，并始终包含当前进行中季度的真实快照（若完整）。
#[must_use]
pub fn company_financial_quarter_bars(
    history: Option<&InstrumentQuarterlyFinancialHistoryV1>,
    shares_outstanding_units: i64,
    current_game_day: u64,
    current_projection: CompanyFinancialProjectionV1,
    limit: usize,
) -> Vec<CompanyFinancialQuarterBarV1> {
    if limit == 0 {
        return Vec::new();
    }
    let current_quarter = quarter_index_for_game_day(current_game_day);
    let mut bars = Vec::new();
    if let Some(history) = history {
        for fact in history.quarters() {
            if fact.quarter_index() >= current_quarter
                || !is_quarter_close_game_day(fact.game_day())
            {
                continue;
            }
            let Ok(income) = CompanyValuationMetricV1::new(
                fact.income_known_sum_minor_units(),
                fact.income_source_count(),
                fact.income_present_source_count(),
            ) else {
                continue;
            };
            let Ok(upkeep) = CompanyValuationMetricV1::new(
                fact.upkeep_known_sum_minor_units(),
                fact.upkeep_source_count(),
                fact.upkeep_present_source_count(),
            ) else {
                continue;
            };
            let projection = project_company_financials(
                income,
                upkeep,
                shares_outstanding_units,
                fact.reference_price_raw().unwrap_or(0),
                CompanyValuationDisruptionV1::empty(),
            );
            if let Some(bar) = quarter_bar(fact.quarter_index(), fact.game_day(), projection) {
                bars.push(bar);
            }
        }
    }
    if let Some(bar) = quarter_bar(current_quarter, current_game_day, current_projection) {
        if bars
            .last()
            .is_some_and(|last| last.quarter_index == current_quarter)
        {
            bars.pop();
        }
        bars.push(bar);
    }
    bars.sort_by_key(|bar| bar.quarter_index);
    bars.dedup_by_key(|bar| bar.quarter_index);
    if bars.len() > limit {
        // 前一行已确认长度超过上限；饱和减法保证严格 Clippy 下不会引入潜在算术副作用。
        bars.drain(0..bars.len().saturating_sub(limit));
    }
    bars
}

fn quarter_bar(
    quarter_index: u64,
    as_of_game_day: u64,
    projection: CompanyFinancialProjectionV1,
) -> Option<CompanyFinancialQuarterBarV1> {
    Some(CompanyFinancialQuarterBarV1 {
        quarter_index,
        as_of_game_day,
        income_complete_sum_minor_units: projection.income().complete_sum_minor_units()?,
        upkeep_complete_sum_minor_units: projection.upkeep().complete_sum_minor_units()?,
        operating_result_minor_units: projection.operating_result_minor_units()?,
    })
}

#[allow(clippy::too_many_arguments)]
fn unscaled_projection(
    income: CompanyFinancialMetricV1,
    upkeep: CompanyFinancialMetricV1,
    operating_result_minor_units: Option<i64>,
    market_cap_minor_units: Option<i64>,
    asset_base_minor_units: Option<i64>,
    shares_outstanding_units: i64,
    disturbance: CompanyValuationDisruptionV1,
) -> CompanyFinancialProjectionV1 {
    CompanyFinancialProjectionV1 {
        income,
        upkeep,
        operating_result_minor_units,
        market_cap_minor_units,
        asset_base_minor_units,
        shares_outstanding_units: Some(shares_outstanding_units),
        market_cap_scaled: false,
        scaled_current_remaining_loss_minor_units: disturbance
            .known_current_remaining_loss_minor_units(),
        scaled_one_day_income_loss_minor_units: disturbance.known_one_day_income_loss_minor_units(),
        scaled_sixty_day_income_loss_minor_units: disturbance
            .known_sixty_day_income_loss_minor_units(),
        scaled_one_hundred_twenty_day_income_loss_minor_units: disturbance
            .known_one_hundred_twenty_day_income_loss_minor_units(),
        scaled_permanent_damage_minor_units: disturbance.known_permanent_damage_minor_units(),
        scaled_restart_cost_minor_units: disturbance.known_restart_cost_minor_units(),
    }
}

fn operating_result(
    income: CompanyFinancialMetricV1,
    upkeep: CompanyFinancialMetricV1,
) -> Option<i64> {
    let complete_income = income.complete_sum_minor_units()?;
    let complete_upkeep = upkeep.complete_sum_minor_units()?;
    i64::try_from(i128::from(complete_income).checked_sub(i128::from(complete_upkeep))?).ok()
}

fn market_cap_minor_units(current_price_raw: i64, shares_outstanding_units: i64) -> Option<i64> {
    let product =
        i128::from(current_price_raw).checked_mul(i128::from(shares_outstanding_units))?;
    i64::try_from(product).ok()
}

/// 按当前公司市值模型返回月度经营收入原始最小单位。
///
/// 该函数与公司页财务投影共用同一条 `3.75% × 市值` 规则，供月度股息等需要与展示口径
/// 保持一致的 Rust 业务路径复用；价格、股本或结果越界时返回空值并由调用方拒绝。
#[must_use]
pub fn model_monthly_income_minor_units(
    current_price_raw: i64,
    shares_outstanding_units: i64,
) -> Option<i64> {
    if current_price_raw <= 0 || shares_outstanding_units <= 0 {
        return None;
    }
    let market_cap = market_cap_minor_units(current_price_raw, shares_outstanding_units)?;
    proportional_minor_units(market_cap, MONTHLY_REVENUE_TO_MARKET_CAP_PPM)
}

fn proportional_minor_units(value: i64, rate_ppm: i128) -> Option<i64> {
    if value < 0 || rate_ppm < 0 {
        return None;
    }
    let numerator = i128::from(value).checked_mul(rate_ppm)?;
    let rounded = numerator
        .checked_add(RATE_DENOMINATOR.checked_div(2)?)?
        .checked_div(RATE_DENOMINATOR)?;
    i64::try_from(rounded).ok()
}

fn coverage_adjusted_raw_income(income: CompanyValuationMetricV1) -> Option<i64> {
    if income.source_count() == 0
        || income.present_source_count() == 0
        || income.known_sum_minor_units() <= 0
    {
        return None;
    }
    let numerator = i128::from(income.known_sum_minor_units())
        .checked_mul(i128::from(income.source_count()))?
        .checked_add(i128::from(income.present_source_count().checked_div(2)?))?;
    let value = numerator.checked_div(i128::from(income.present_source_count()))?;
    i64::try_from(value).ok()
}

fn scale_minor_units(value: i64, numerator: i64, denominator: i64) -> Option<i64> {
    if value < 0 {
        return None;
    }
    if value == 0 {
        return Some(0);
    }
    if numerator <= 0 || denominator <= 0 {
        return None;
    }
    let scaled = i128::from(value)
        .checked_mul(i128::from(numerator))?
        .checked_add(i128::from(denominator).checked_div(2)?)?
        .checked_div(i128::from(denominator))?;
    i64::try_from(scaled).ok()
}

fn scale_optional(value: Option<i64>, numerator: i64, denominator: i64) -> Option<i64> {
    value.and_then(|amount| scale_minor_units(amount, numerator, denominator))
}

#[cfg(test)]
#[allow(clippy::arithmetic_side_effects, clippy::expect_used)]
mod tests {
    use super::{company_financial_projection, company_financial_quarter_bars};
    use crate::company_valuation_gap::{
        CompanyValuationDisruptionV1, CompanyValuationGapInputV1, CompanyValuationMetricV1,
        CompanyValuationSectorRoleV1,
    };
    use sxb_corporate::{CompanyQuarterlyFinancialObservationV1, QuarterlyFinancialHistoryV1};

    fn metric(
        known_sum: i64,
        source_count: u32,
        present_source_count: u32,
    ) -> CompanyValuationMetricV1 {
        CompanyValuationMetricV1::new(known_sum, source_count, present_source_count)
            .expect("metric")
    }

    fn disruption(
        current_remaining: Option<i64>,
        one_day: Option<i64>,
        sixty_day: Option<i64>,
        one_twenty_day: Option<i64>,
        permanent_damage: Option<i64>,
        restart_cost: Option<i64>,
    ) -> CompanyValuationDisruptionV1 {
        CompanyValuationDisruptionV1::new(
            false,
            None,
            current_remaining,
            one_day,
            sixty_day,
            one_twenty_day,
            permanent_damage,
            restart_cost,
        )
        .expect("disruption")
    }

    fn input(
        income: CompanyValuationMetricV1,
        upkeep: CompanyValuationMetricV1,
        current_price_raw: i64,
        shares_outstanding_units: i64,
        disruption: CompanyValuationDisruptionV1,
    ) -> CompanyValuationGapInputV1 {
        CompanyValuationGapInputV1::new(
            CompanyValuationSectorRoleV1::Unclassified,
            income,
            upkeep,
            shares_outstanding_units,
            6_300_000_000,
            20_000_000_000,
            100,
            current_price_raw,
            disruption,
        )
        .expect("input")
    }

    #[test]
    fn market_cap_scale_links_assets_and_operating_metrics() {
        let projection = company_financial_projection(&input(
            metric(4_000_000_000, 2, 2),
            metric(6_000_000_000, 2, 2),
            10_000_000,
            10_000_000,
            disruption(None, None, None, None, None, None),
        ));
        assert!(projection.market_cap_scaled());
        assert_eq!(
            projection.market_cap_minor_units(),
            Some(100_000_000_000_000)
        );
        assert_eq!(
            projection.asset_base_minor_units(),
            Some(60_000_000_000_000)
        );
        assert_eq!(
            projection.income().complete_sum_minor_units(),
            Some(3_750_000_000_000)
        );
        assert_eq!(
            projection.upkeep().complete_sum_minor_units(),
            Some(5_625_000_000_000)
        );
        assert_eq!(
            projection.operating_result_minor_units(),
            Some(-1_875_000_000_000)
        );
    }

    #[test]
    fn partial_coverage_preserves_known_sum_and_withholds_operating_result() {
        let projection = company_financial_projection(&input(
            metric(4_000_000_000, 2, 2),
            metric(6_000_000_000, 2, 1),
            10_000_000,
            10_000_000,
            disruption(None, None, None, None, None, None),
        ));
        assert!(projection.market_cap_scaled());
        assert_eq!(
            projection.income().complete_sum_minor_units(),
            Some(3_750_000_000_000)
        );
        assert_eq!(
            projection.upkeep().known_sum_minor_units(),
            5_625_000_000_000
        );
        assert_eq!(projection.upkeep().present_source_count(), 1);
        assert_eq!(projection.upkeep().complete_sum_minor_units(), None);
        assert_eq!(projection.operating_result_minor_units(), None);
    }

    #[test]
    fn zero_income_falls_back_explicitly_without_market_cap_scaling() {
        let projection = company_financial_projection(&input(
            metric(0, 1, 1),
            metric(500, 1, 1),
            10_000_000,
            10_000_000,
            disruption(None, None, None, None, None, None),
        ));
        assert!(!projection.market_cap_scaled());
        assert_eq!(projection.income().known_sum_minor_units(), 0);
        assert_eq!(projection.upkeep().known_sum_minor_units(), 500);
        assert_eq!(projection.operating_result_minor_units(), Some(-500));
        assert!(projection.market_cap_minor_units().is_some());
        assert!(projection.asset_base_minor_units().is_some());
    }

    #[test]
    fn overflowed_market_cap_stays_unavailable_without_partial_scale() {
        let projection = company_financial_projection(&input(
            metric(4_000_000_000, 1, 1),
            metric(6_000_000_000, 1, 1),
            1_000_000_000_000,
            10_000_000,
            disruption(None, None, None, None, None, None),
        ));
        assert!(!projection.market_cap_scaled());
        assert_eq!(projection.market_cap_minor_units(), None);
        assert_eq!(projection.asset_base_minor_units(), None);
        assert_eq!(projection.shares_outstanding_units(), Some(10_000_000));
        assert_eq!(
            projection.operating_result_minor_units(),
            Some(-2_000_000_000)
        );
    }

    #[test]
    fn disruption_exposures_use_the_same_scale_and_missing_values_stay_missing() {
        let projection = company_financial_projection(&input(
            metric(4_000_000_000, 1, 1),
            metric(6_000_000_000, 1, 1),
            10_000_000,
            10_000_000,
            disruption(
                Some(1_000),
                Some(1_000_000),
                Some(3),
                Some(0),
                None,
                Some(5),
            ),
        ));
        assert_eq!(
            projection.scaled_current_remaining_loss_minor_units(),
            Some(937_500)
        );
        assert_eq!(
            projection.scaled_one_day_income_loss_minor_units(),
            Some(937_500_000)
        );
        assert_eq!(
            projection.scaled_sixty_day_income_loss_minor_units(),
            Some(2_813)
        );
        assert_eq!(
            projection.scaled_one_hundred_twenty_day_income_loss_minor_units(),
            Some(0)
        );
        assert_eq!(projection.scaled_permanent_damage_minor_units(), None);
        assert_eq!(projection.scaled_restart_cost_minor_units(), Some(4_688));
    }

    #[test]
    fn missing_market_cap_keeps_unscaled_raw_disruption_values() {
        let projection = company_financial_projection(&input(
            metric(4_000_000_000, 1, 1),
            metric(6_000_000_000, 1, 1),
            1_000_000_000_000,
            10_000_000,
            disruption(Some(7), Some(11), None, None, None, None),
        ));
        assert!(!projection.market_cap_scaled());
        assert_eq!(
            projection.scaled_current_remaining_loss_minor_units(),
            Some(7)
        );
        assert_eq!(
            projection.scaled_one_day_income_loss_minor_units(),
            Some(11)
        );
    }

    #[test]
    fn quarterly_bars_use_persisted_facts_and_limit_to_recent_quarters(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let history = QuarterlyFinancialHistoryV1::empty()
            .record_quarter_close(
                89,
                &[CompanyQuarterlyFinancialObservationV1::new(
                    "company-a".to_owned(),
                    "equity:a".to_owned(),
                    4_000_000_000,
                    2,
                    2,
                    2_000_000_000,
                    2,
                    2,
                    Some(10_000_000),
                )?],
            )?
            .record_quarter_close(
                179,
                &[CompanyQuarterlyFinancialObservationV1::new(
                    "company-a".to_owned(),
                    "equity:a".to_owned(),
                    8_000_000_000,
                    2,
                    2,
                    6_000_000_000,
                    2,
                    2,
                    Some(20_000_000),
                )?],
            )?;
        let current = company_financial_projection(&input(
            metric(12_000_000_000, 2, 2),
            metric(9_000_000_000, 2, 2),
            30_000_000,
            10_000_000,
            disruption(None, None, None, None, None, None),
        ));
        let bars = company_financial_quarter_bars(
            history.for_instrument("equity:a"),
            10_000_000,
            200,
            current,
            4,
        );
        assert_eq!(bars.len(), 3);
        assert_eq!(bars[0].quarter_index(), 0);
        assert_eq!(bars[0].income_complete_sum_minor_units(), 3_750_000_000_000);
        assert_eq!(bars[0].upkeep_complete_sum_minor_units(), 1_875_000_000_000);
        assert_eq!(bars[0].operating_result_minor_units(), 1_875_000_000_000);
        assert_eq!(bars[1].quarter_index(), 1);
        assert_eq!(bars[1].income_complete_sum_minor_units(), 7_500_000_000_000);
        assert_eq!(bars[1].upkeep_complete_sum_minor_units(), 5_625_000_000_000);
        assert_eq!(bars[2].quarter_index(), 2);
        assert_eq!(bars[2].as_of_game_day(), 200);
        assert_eq!(bars[2].operating_result_minor_units(), 2_812_500_000_000);

        let limited = company_financial_quarter_bars(
            history.for_instrument("equity:a"),
            10_000_000,
            200,
            current,
            2,
        );
        assert_eq!(
            limited
                .iter()
                .map(|bar| bar.quarter_index())
                .collect::<Vec<_>>(),
            vec![1, 2]
        );
        Ok(())
    }

    #[test]
    fn incomplete_historical_quarter_is_omitted_instead_of_fabricated(
    ) -> Result<(), Box<dyn std::error::Error>> {
        let history = QuarterlyFinancialHistoryV1::empty().record_quarter_close(
            89,
            &[CompanyQuarterlyFinancialObservationV1::new(
                "company-a".to_owned(),
                "equity:a".to_owned(),
                4_000_000_000,
                2,
                2,
                2_000_000_000,
                2,
                1,
                Some(10_000_000),
            )?],
        )?;
        let current = company_financial_projection(&input(
            metric(4_000_000_000, 2, 2),
            metric(3_000_000_000, 2, 2),
            10_000_000,
            10_000_000,
            disruption(None, None, None, None, None, None),
        ));
        let bars = company_financial_quarter_bars(
            history.for_instrument("equity:a"),
            10_000_000,
            90,
            current,
            4,
        );
        assert_eq!(bars.len(), 1);
        assert_eq!(bars[0].quarter_index(), 1);
        Ok(())
    }
}
