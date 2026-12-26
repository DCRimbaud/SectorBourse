//! 月度模拟股息收入与空头应付投影。
//!
//! 职责：按已提交净持仓、正收盘价和显式月度收益率计算逐标的金额与多空合计。
//! 边界：只生成展示/月报投影，不读取游戏 API、不写账本或现金，也不伪造公司利润。

use std::collections::BTreeMap;
use sxb_types::{Money, Price, RatePpm};

/// 当前月度股息收益模型版本。
pub const MONTHLY_DIVIDEND_INCOME_POLICY_VERSION: &str = "monthly-dividend-value-yield-v1";

/// 默认每月 0.10% 模拟股息率（百万分率）。
pub const DEFAULT_MONTHLY_DIVIDEND_YIELD_PPM: i64 = 1_000;

/// 按公司月经营利润分红的策略版本。
pub const MONTHLY_DIVIDEND_OPERATING_INCOME_POLICY_VERSION: &str =
    "monthly-dividend-operating-income-v2";

/// 公司月经营利润中用于分红的比例：30%。
pub const MONTHLY_DIVIDEND_PAYOUT_RATIO_PPM: i64 = 300_000;

/// 单月股息相对持仓市值的收益上限：0.25%（年化约 3%）。
pub const MAX_MONTHLY_DIVIDEND_YIELD_PPM: i64 = 2_500;

/// 一条带符号净持仓输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MonthlyDividendPositionInputV1 {
    /// 标的稳定标识。
    pub instrument_id: String,
    /// 带符号净持仓数量。
    pub signed_units: i64,
}

/// 一条已提交收盘价输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MonthlyDividendMarkInputV1 {
    /// 标的稳定标识。
    pub instrument_id: String,
    /// 固定点价格原始单位。
    pub price_raw: i64,
}

/// 一家公司的月经营利润与总股本输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MonthlyDividendCompanyInputV1 {
    /// 标的稳定标识。
    pub instrument_id: String,
    /// 已提交的月经营利润原始最小货币单位。
    pub monthly_operating_income_minor_units: i64,
    /// 公司总股本。
    pub shares_outstanding_units: i64,
}

/// 一条非零金额的月度股息投影行。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MonthlyDividendIncomeLineV1 {
    /// 标的稳定标识。
    pub instrument_id: String,
    /// 带符号净持仓数量。
    pub signed_units: i64,
    /// 已提交收盘价原始单位。
    pub clean_mark_raw: i64,
    /// 正数金额最小货币单位；方向由 `payable` 表达。
    pub amount_minor_units: i64,
    /// 空头持仓对应应付时为真。
    pub payable: bool,
}

/// 月度模拟股息完整投影。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MonthlyDividendIncomeProjectionV1 {
    /// 冻结的月度收益模型版本。
    pub policy_version: String,
    /// 本次使用的月度收益率 ppm。
    pub monthly_yield_ppm: i64,
    /// 按标的稳定排序的非零金额行。
    pub lines: Vec<MonthlyDividendIncomeLineV1>,
    /// 所有多头应收总额最小货币单位。
    pub total_income_minor_units: i64,
    /// 所有空头应付总额最小货币单位。
    pub total_upkeep_minor_units: i64,
    /// 多头收入减空头应付的净额最小货币单位。
    pub net_minor_units: i64,
}

/// 月度股息投影的稳定拒绝原因。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MonthlyDividendIncomeProjectionErrorV1 {
    /// 月度收益率不在 `(0, 1_000_000]`。
    InvalidYield,
    /// 标的标识为空、过长或含不可见字符。
    InvalidInstrumentId,
    /// 同一规范化标的重复出现在持仓输入中。
    DuplicatePosition,
    /// 同一标的重复出现在价格输入中。
    DuplicateMark,
    /// 同一标的重复出现在公司经营输入中。
    DuplicateCompany,
    /// 公司月经营利润为负数或超出规范范围。
    InvalidOperatingIncome,
    /// 公司总股本不是正数。
    InvalidSharesOutstanding,
    /// 持有仓位没有已提交收盘价。
    MissingMark,
    /// 收盘价为零、负数或超过规范价格上限。
    InvalidMark,
    /// 单标的金额超出 `i64` 最小货币单位范围。
    AmountOverflow,
    /// 多空合计或净额超出 `i64` 最小货币单位范围。
    TotalOverflow,
}

impl MonthlyDividendIncomeProjectionErrorV1 {
    /// 返回稳定 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidYield => "SXB-DIVIDEND-INCOME-YIELD",
            Self::InvalidInstrumentId => "SXB-DIVIDEND-INCOME-INSTRUMENT",
            Self::DuplicatePosition => "SXB-DIVIDEND-INCOME-DUPLICATE-POSITION",
            Self::DuplicateMark => "SXB-DIVIDEND-INCOME-DUPLICATE-MARK",
            Self::DuplicateCompany => "SXB-DIVIDEND-INCOME-DUPLICATE-COMPANY",
            Self::InvalidOperatingIncome => "SXB-DIVIDEND-INCOME-OPERATING-INCOME",
            Self::InvalidSharesOutstanding => "SXB-DIVIDEND-INCOME-SHARES",
            Self::MissingMark => "SXB-DIVIDEND-INCOME-MARK-MISSING",
            Self::InvalidMark => "SXB-DIVIDEND-INCOME-MARK",
            Self::AmountOverflow => "SXB-DIVIDEND-INCOME-AMOUNT",
            Self::TotalOverflow => "SXB-DIVIDEND-INCOME-TOTAL",
        }
    }
}

/// 使用冻结默认收益率投影持仓。
pub fn default_monthly_dividend_income_projection(
    positions: &[MonthlyDividendPositionInputV1],
    marks: &[MonthlyDividendMarkInputV1],
) -> Result<MonthlyDividendIncomeProjectionV1, MonthlyDividendIncomeProjectionErrorV1> {
    project_monthly_dividend_income(positions, marks, DEFAULT_MONTHLY_DIVIDEND_YIELD_PPM)
}

/// 使用显式收益率投影持仓，任一缺失或溢出均整体 fail closed。
pub fn project_monthly_dividend_income(
    positions: &[MonthlyDividendPositionInputV1],
    marks: &[MonthlyDividendMarkInputV1],
    monthly_yield_ppm: i64,
) -> Result<MonthlyDividendIncomeProjectionV1, MonthlyDividendIncomeProjectionErrorV1> {
    if monthly_yield_ppm <= 0 {
        return Err(MonthlyDividendIncomeProjectionErrorV1::InvalidYield);
    }
    RatePpm::from_unit_interval(monthly_yield_ppm)
        .map_err(|_| MonthlyDividendIncomeProjectionErrorV1::InvalidYield)?;

    let mut positions_by_id = BTreeMap::new();
    for position in positions {
        let instrument_id = normalize_instrument_id(&position.instrument_id)?;
        if position.signed_units == 0 {
            continue;
        }
        if positions_by_id
            .insert(instrument_id, position.signed_units)
            .is_some()
        {
            return Err(MonthlyDividendIncomeProjectionErrorV1::DuplicatePosition);
        }
    }

    let mut marks_by_id = BTreeMap::new();
    for mark in marks {
        let price = Price::from_raw(mark.price_raw)
            .map_err(|_| MonthlyDividendIncomeProjectionErrorV1::InvalidMark)?;
        if marks_by_id
            .insert(mark.instrument_id.clone(), price)
            .is_some()
        {
            return Err(MonthlyDividendIncomeProjectionErrorV1::DuplicateMark);
        }
    }

    let mut lines = Vec::new();
    let mut total_income = Money::zero();
    let mut total_upkeep = Money::zero();
    for (instrument_id, signed_units) in positions_by_id {
        let mark = marks_by_id
            .get(&instrument_id)
            .copied()
            .ok_or(MonthlyDividendIncomeProjectionErrorV1::MissingMark)?;
        let amount_minor_units = dividend_minor_units(signed_units, mark, monthly_yield_ppm)?;
        if amount_minor_units == 0 {
            continue;
        }
        let amount = Money::from_minor_units(amount_minor_units);
        if signed_units > 0 {
            total_income = total_income
                .checked_add(amount)
                .map_err(|_| MonthlyDividendIncomeProjectionErrorV1::TotalOverflow)?;
        } else {
            total_upkeep = total_upkeep
                .checked_add(amount)
                .map_err(|_| MonthlyDividendIncomeProjectionErrorV1::TotalOverflow)?;
        }
        lines.push(MonthlyDividendIncomeLineV1 {
            instrument_id,
            signed_units,
            clean_mark_raw: mark.raw(),
            amount_minor_units,
            payable: signed_units < 0,
        });
    }
    let net = total_income
        .checked_sub(total_upkeep)
        .map_err(|_| MonthlyDividendIncomeProjectionErrorV1::TotalOverflow)?;
    Ok(MonthlyDividendIncomeProjectionV1 {
        policy_version: MONTHLY_DIVIDEND_INCOME_POLICY_VERSION.to_owned(),
        monthly_yield_ppm,
        lines,
        total_income_minor_units: total_income.minor_units(),
        total_upkeep_minor_units: total_upkeep.minor_units(),
        net_minor_units: net.minor_units(),
    })
}

/// 按公司月经营利润的 30% 与持股比例投影月报股息，并以持仓市值每月 0.25% 封顶。
///
/// 输入公司存在月经营利润时使用利润口径；缺失公司输入或请求显式指定收益率时，
/// 保留旧市值收益率口径，以兼容历史快照与无公司映射的测试标的。
pub fn project_monthly_operating_dividend_income(
    positions: &[MonthlyDividendPositionInputV1],
    marks: &[MonthlyDividendMarkInputV1],
    companies: &[MonthlyDividendCompanyInputV1],
) -> Result<MonthlyDividendIncomeProjectionV1, MonthlyDividendIncomeProjectionErrorV1> {
    RatePpm::from_unit_interval(MONTHLY_DIVIDEND_PAYOUT_RATIO_PPM)
        .map_err(|_| MonthlyDividendIncomeProjectionErrorV1::InvalidYield)?;

    let mut positions_by_id = BTreeMap::new();
    for position in positions {
        let instrument_id = normalize_instrument_id(&position.instrument_id)?;
        if position.signed_units == 0 {
            continue;
        }
        if positions_by_id
            .insert(instrument_id, position.signed_units)
            .is_some()
        {
            return Err(MonthlyDividendIncomeProjectionErrorV1::DuplicatePosition);
        }
    }

    let mut marks_by_id = BTreeMap::new();
    for mark in marks {
        let price = Price::from_raw(mark.price_raw)
            .map_err(|_| MonthlyDividendIncomeProjectionErrorV1::InvalidMark)?;
        if marks_by_id
            .insert(mark.instrument_id.clone(), price)
            .is_some()
        {
            return Err(MonthlyDividendIncomeProjectionErrorV1::DuplicateMark);
        }
    }

    let mut companies_by_id = BTreeMap::new();
    for company in companies {
        let instrument_id = normalize_instrument_id(&company.instrument_id)?;
        if company.monthly_operating_income_minor_units < 0 {
            return Err(MonthlyDividendIncomeProjectionErrorV1::InvalidOperatingIncome);
        }
        if company.shares_outstanding_units <= 0 {
            return Err(MonthlyDividendIncomeProjectionErrorV1::InvalidSharesOutstanding);
        }
        if companies_by_id.insert(instrument_id, company).is_some() {
            return Err(MonthlyDividendIncomeProjectionErrorV1::DuplicateCompany);
        }
    }

    let mut lines = Vec::new();
    let mut total_income = Money::zero();
    let mut total_upkeep = Money::zero();
    let mut used_operating_income = false;
    for (instrument_id, signed_units) in positions_by_id {
        let mark = marks_by_id
            .get(&instrument_id)
            .copied()
            .ok_or(MonthlyDividendIncomeProjectionErrorV1::MissingMark)?;
        let amount_minor_units = if let Some(company) = companies_by_id.get(&instrument_id) {
            used_operating_income = true;
            operating_dividend_minor_units(
                signed_units,
                company.monthly_operating_income_minor_units,
                company.shares_outstanding_units,
                mark,
            )?
        } else {
            dividend_minor_units(signed_units, mark, DEFAULT_MONTHLY_DIVIDEND_YIELD_PPM)?
        };
        if amount_minor_units == 0 {
            continue;
        }
        let amount = Money::from_minor_units(amount_minor_units);
        if signed_units > 0 {
            total_income = total_income
                .checked_add(amount)
                .map_err(|_| MonthlyDividendIncomeProjectionErrorV1::TotalOverflow)?;
        } else {
            total_upkeep = total_upkeep
                .checked_add(amount)
                .map_err(|_| MonthlyDividendIncomeProjectionErrorV1::TotalOverflow)?;
        }
        lines.push(MonthlyDividendIncomeLineV1 {
            instrument_id,
            signed_units,
            clean_mark_raw: mark.raw(),
            amount_minor_units,
            payable: signed_units < 0,
        });
    }
    let net = total_income
        .checked_sub(total_upkeep)
        .map_err(|_| MonthlyDividendIncomeProjectionErrorV1::TotalOverflow)?;
    Ok(MonthlyDividendIncomeProjectionV1 {
        policy_version: if used_operating_income {
            MONTHLY_DIVIDEND_OPERATING_INCOME_POLICY_VERSION.to_owned()
        } else {
            MONTHLY_DIVIDEND_INCOME_POLICY_VERSION.to_owned()
        },
        monthly_yield_ppm: if used_operating_income {
            MONTHLY_DIVIDEND_PAYOUT_RATIO_PPM
        } else {
            DEFAULT_MONTHLY_DIVIDEND_YIELD_PPM
        },
        lines,
        total_income_minor_units: total_income.minor_units(),
        total_upkeep_minor_units: total_upkeep.minor_units(),
        net_minor_units: net.minor_units(),
    })
}

fn normalize_instrument_id(value: &str) -> Result<String, MonthlyDividendIncomeProjectionErrorV1> {
    let checked = value.trim_matches(|character: char| character <= '\u{20}');
    if checked.is_empty()
        || checked.len() > 128
        || checked.bytes().any(|byte| !(0x21..=0x7e).contains(&byte))
    {
        return Err(MonthlyDividendIncomeProjectionErrorV1::InvalidInstrumentId);
    }
    Ok(checked.to_owned())
}

fn dividend_minor_units(
    signed_units: i64,
    mark: Price,
    monthly_yield_ppm: i64,
) -> Result<i64, MonthlyDividendIncomeProjectionErrorV1> {
    let numerator = i128::from(signed_units)
        .checked_abs()
        .and_then(|units| units.checked_mul(i128::from(mark.raw())))
        .and_then(|value| value.checked_mul(i128::from(monthly_yield_ppm)))
        .ok_or(MonthlyDividendIncomeProjectionErrorV1::AmountOverflow)?;
    let amount = numerator
        .checked_div(i128::from(sxb_types::RATE_PPM_UNIT_DENOMINATOR))
        .ok_or(MonthlyDividendIncomeProjectionErrorV1::AmountOverflow)?;
    i64::try_from(amount).map_err(|_| MonthlyDividendIncomeProjectionErrorV1::AmountOverflow)
}

fn operating_dividend_minor_units(
    signed_units: i64,
    monthly_operating_income_minor_units: i64,
    shares_outstanding_units: i64,
    mark: Price,
) -> Result<i64, MonthlyDividendIncomeProjectionErrorV1> {
    if monthly_operating_income_minor_units < 0 {
        return Err(MonthlyDividendIncomeProjectionErrorV1::InvalidOperatingIncome);
    }
    if shares_outstanding_units <= 0 {
        return Err(MonthlyDividendIncomeProjectionErrorV1::InvalidSharesOutstanding);
    }
    if monthly_operating_income_minor_units == 0 || signed_units == 0 {
        return Ok(0);
    }
    let numerator = i128::from(signed_units)
        .checked_abs()
        .and_then(|units| units.checked_mul(i128::from(monthly_operating_income_minor_units)))
        .and_then(|value| value.checked_mul(i128::from(MONTHLY_DIVIDEND_PAYOUT_RATIO_PPM)))
        .ok_or(MonthlyDividendIncomeProjectionErrorV1::AmountOverflow)?;
    let denominator = i128::from(sxb_types::RATE_PPM_UNIT_DENOMINATOR)
        .checked_mul(i128::from(shares_outstanding_units))
        .ok_or(MonthlyDividendIncomeProjectionErrorV1::AmountOverflow)?;
    let amount = numerator
        .checked_div(denominator)
        .ok_or(MonthlyDividendIncomeProjectionErrorV1::AmountOverflow)?;
    let capped_amount = dividend_minor_units(signed_units, mark, MAX_MONTHLY_DIVIDEND_YIELD_PPM)?;
    let distributed = i64::try_from(amount)
        .map_err(|_| MonthlyDividendIncomeProjectionErrorV1::AmountOverflow)?
        .min(capped_amount);
    Ok(distributed)
}

#[cfg(test)]
mod tests {
    use super::{
        project_monthly_dividend_income, project_monthly_operating_dividend_income,
        MonthlyDividendCompanyInputV1, MonthlyDividendIncomeProjectionErrorV1,
        MonthlyDividendMarkInputV1, MonthlyDividendPositionInputV1,
        MONTHLY_DIVIDEND_OPERATING_INCOME_POLICY_VERSION,
    };

    fn position(instrument_id: &str, signed_units: i64) -> MonthlyDividendPositionInputV1 {
        MonthlyDividendPositionInputV1 {
            instrument_id: instrument_id.to_owned(),
            signed_units,
        }
    }

    fn mark(instrument_id: &str, price_raw: i64) -> MonthlyDividendMarkInputV1 {
        MonthlyDividendMarkInputV1 {
            instrument_id: instrument_id.to_owned(),
            price_raw,
        }
    }

    fn company(
        instrument_id: &str,
        monthly_operating_income_minor_units: i64,
        shares_outstanding_units: i64,
    ) -> MonthlyDividendCompanyInputV1 {
        MonthlyDividendCompanyInputV1 {
            instrument_id: instrument_id.to_owned(),
            monthly_operating_income_minor_units,
            shares_outstanding_units,
        }
    }

    #[test]
    fn ten_million_credits_of_holdings_yield_ten_thousand_credits_per_month() {
        let result = super::default_monthly_dividend_income_projection(
            &[position("eq.a", 10_000)],
            &[mark("eq.a", 10_000_000)],
        )
        .expect("projection");
        assert_eq!(result.total_income_minor_units, 100_000_000);
        assert_eq!(result.total_upkeep_minor_units, 0);
        assert_eq!(result.net_minor_units, 100_000_000);
        assert_eq!(result.lines.len(), 1);
        assert!(!result.lines[0].payable);
    }

    #[test]
    fn short_position_produces_payable_rather_than_negative_income() {
        let result = project_monthly_dividend_income(
            &[
                position("eq.long", 10_000),
                position("eq.short", -2_500),
                position("eq.zero", 0),
            ],
            &[mark("eq.long", 10_000_000), mark("eq.short", 8_000_000)],
            1_000,
        )
        .expect("projection");
        assert_eq!(result.total_income_minor_units, 100_000_000);
        assert_eq!(result.total_upkeep_minor_units, 20_000_000);
        assert_eq!(result.net_minor_units, 80_000_000);
        assert_eq!(result.lines.len(), 2);
        assert!(result.lines[1].payable);
    }

    #[test]
    fn missing_mark_invalid_yield_and_invalid_identifier_fail_closed() {
        assert_eq!(
            super::default_monthly_dividend_income_projection(&[position("eq.missing", 10)], &[]),
            Err(MonthlyDividendIncomeProjectionErrorV1::MissingMark)
        );
        assert_eq!(
            project_monthly_dividend_income(&[], &[], 0),
            Err(MonthlyDividendIncomeProjectionErrorV1::InvalidYield)
        );
        assert_eq!(
            project_monthly_dividend_income(
                &[position("bad id", 1)],
                &[mark("bad id", 10_000)],
                1_000
            ),
            Err(MonthlyDividendIncomeProjectionErrorV1::InvalidInstrumentId)
        );
        assert_eq!(
            project_monthly_dividend_income(
                &[position("\u{00a0}eq.a", 1)],
                &[mark("\u{00a0}eq.a", 10_000)],
                1_000
            ),
            Err(MonthlyDividendIncomeProjectionErrorV1::InvalidInstrumentId)
        );
    }

    #[test]
    fn duplicate_positions_and_amount_overflow_fail_closed() {
        assert_eq!(
            project_monthly_dividend_income(
                &[position("eq.a", 1), position(" eq.a ", 2)],
                &[mark("eq.a", 10_000)],
                1_000
            ),
            Err(MonthlyDividendIncomeProjectionErrorV1::DuplicatePosition)
        );
        assert_eq!(
            project_monthly_dividend_income(
                &[position("eq.a", i64::MIN)],
                &[mark("eq.a", 1_000_000_000_000)],
                1_000_000
            ),
            Err(MonthlyDividendIncomeProjectionErrorV1::AmountOverflow)
        );
    }

    #[test]
    fn operating_income_dividend_uses_thirty_percent_pool_and_share_ratio() {
        let result = project_monthly_operating_dividend_income(
            &[position("eq.company", 10_000), position("eq.loss", 5_000)],
            &[mark("eq.company", 10_000_000), mark("eq.loss", 10_000_000)],
            &[
                company("eq.company", 1_000_000_000, 1_000_000),
                company("eq.loss", 0, 1_000_000),
            ],
        )
        .expect("projection");
        assert_eq!(
            result.policy_version,
            MONTHLY_DIVIDEND_OPERATING_INCOME_POLICY_VERSION
        );
        assert_eq!(result.monthly_yield_ppm, 300_000);
        assert_eq!(result.lines.len(), 1);
        assert_eq!(result.lines[0].instrument_id, "eq.company");
        assert_eq!(result.lines[0].amount_minor_units, 3_000_000);
        assert_eq!(result.total_income_minor_units, 3_000_000);
        assert_eq!(result.total_upkeep_minor_units, 0);
        assert_eq!(result.net_minor_units, 3_000_000);
    }

    #[test]
    fn operating_income_dividend_short_is_payable_and_invalid_company_fails_closed() {
        let short = project_monthly_operating_dividend_income(
            &[position("eq.company", -10_000)],
            &[mark("eq.company", 10_000_000)],
            &[company("eq.company", 1_000_000_000, 1_000_000)],
        )
        .expect("short projection");
        assert_eq!(short.total_income_minor_units, 0);
        assert_eq!(short.total_upkeep_minor_units, 3_000_000);
        assert_eq!(short.net_minor_units, -3_000_000);
        assert!(short.lines[0].payable);

        assert_eq!(
            project_monthly_operating_dividend_income(
                &[position("eq.company", 10_000)],
                &[mark("eq.company", 10_000_000)],
                &[company("eq.company", 1_000_000_000, 0)],
            ),
            Err(MonthlyDividendIncomeProjectionErrorV1::InvalidSharesOutstanding)
        );
        assert_eq!(
            project_monthly_operating_dividend_income(
                &[position("eq.company", 10_000)],
                &[mark("eq.company", 10_000_000)],
                &[company("eq.company", -1, 1_000_000)],
            ),
            Err(MonthlyDividendIncomeProjectionErrorV1::InvalidOperatingIncome)
        );
    }

    #[test]
    fn operating_income_dividend_caps_runaway_monthly_yield_at_market_value() {
        let result = project_monthly_operating_dividend_income(
            &[position("eq.company", 10_000)],
            &[mark("eq.company", 10_000_000)],
            &[company("eq.company", 1_000_000_000_000, 1_000_000)],
        )
        .expect("projection");
        assert_eq!(
            result.policy_version,
            MONTHLY_DIVIDEND_OPERATING_INCOME_POLICY_VERSION
        );
        // 持仓市值 1e11 minor units，月收益率上限 0.25% 后为 2.5e8。
        assert_eq!(result.lines[0].amount_minor_units, 250_000_000);
        assert_eq!(result.total_income_minor_units, 250_000_000);
    }
}
