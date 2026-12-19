//! 市场周期收益的参考价选择。
//!
//! 职责：从已提交价格样本选择回看窗口内最后一个样本，并在历史不足或窗口过旧时
//! 退回最早样本，让短历史仍能显示已有区间变化。
//!
//! 边界：只读取带日/tick 身份的正价格样本，不读取市场、账户、UI 或持久化。

use sxb_types::MAX_PRICE_RAW;

/// 距目标日最多允许向前寻找样本的自然日数。
pub const MARKET_PERIOD_MAX_REFERENCE_STALENESS_DAYS: i64 = 7;

/// 周期参考价输入错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum MarketPeriodReturnErrorV1 {
    /// 当前日为负。
    InvalidCurrentDay,
    /// 回看天数不为正。
    InvalidLookbackDays,
    /// 样本日或 tick 为负。
    InvalidSampleIdentity,
    /// 样本价格不在规范正价格范围。
    InvalidSamplePrice,
}

impl MarketPeriodReturnErrorV1 {
    /// 返回稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InvalidCurrentDay => "SXB-RETURN-CURRENT-DAY",
            Self::InvalidLookbackDays => "SXB-RETURN-LOOKBACK",
            Self::InvalidSampleIdentity => "SXB-RETURN-SAMPLE-IDENTITY",
            Self::InvalidSamplePrice => "SXB-RETURN-SAMPLE-PRICE",
        }
    }
}

/// 带日/tick 排序身份的已提交价格样本。
#[derive(Clone, Copy, Debug, Eq, Ord, PartialEq, PartialOrd)]
pub struct MarketPeriodPriceSampleV1 {
    day_id: i64,
    tick: i64,
    price_raw: i64,
}

impl MarketPeriodPriceSampleV1 {
    /// 创建经非负身份和正价格校验的样本。
    pub fn new(day_id: i64, tick: i64, price_raw: i64) -> Result<Self, MarketPeriodReturnErrorV1> {
        if day_id < 0 || tick < 0 {
            return Err(MarketPeriodReturnErrorV1::InvalidSampleIdentity);
        }
        if !(1..=MAX_PRICE_RAW).contains(&price_raw) {
            return Err(MarketPeriodReturnErrorV1::InvalidSamplePrice);
        }
        Ok(Self {
            day_id,
            tick,
            price_raw,
        })
    }

    /// 返回市场日。
    #[must_use]
    pub const fn day_id(self) -> i64 {
        self.day_id
    }

    /// 返回日内 tick。
    #[must_use]
    pub const fn tick(self) -> i64 {
        self.tick
    }

    /// 返回规范价格原始值。
    #[must_use]
    pub const fn price_raw(self) -> i64 {
        self.price_raw
    }
}

/// 选择指定回看周期使用的参考价。
pub fn market_period_reference_price_raw(
    samples: &[MarketPeriodPriceSampleV1],
    current_day_id: i64,
    lookback_days: i64,
) -> Result<Option<i64>, MarketPeriodReturnErrorV1> {
    if current_day_id < 0 {
        return Err(MarketPeriodReturnErrorV1::InvalidCurrentDay);
    }
    if lookback_days < 1 {
        return Err(MarketPeriodReturnErrorV1::InvalidLookbackDays);
    }
    let current = i128::from(current_day_id);
    let lookback = i128::from(lookback_days);
    let target_day = current.checked_sub(lookback).unwrap_or(i128::MIN);
    let earliest_day = target_day
        .checked_sub(i128::from(MARKET_PERIOD_MAX_REFERENCE_STALENESS_DAYS))
        .unwrap_or(i128::MIN);
    let mut target_best = None;
    let mut earliest = None;
    for &sample in samples {
        let day = i128::from(sample.day_id);
        if day > current {
            continue;
        }
        if earliest.is_none_or(|value: MarketPeriodPriceSampleV1| sample < value) {
            earliest = Some(sample);
        }
        if current >= lookback
            && day <= target_day
            && day >= earliest_day
            && target_best.is_none_or(|value: MarketPeriodPriceSampleV1| sample > value)
        {
            target_best = Some(sample);
        }
    }
    Ok(target_best
        .or(earliest)
        .map(MarketPeriodPriceSampleV1::price_raw))
}

#[cfg(test)]
mod tests {
    use super::{market_period_reference_price_raw, MarketPeriodPriceSampleV1};

    fn sample(day: i64, tick: i64, price: i64) -> MarketPeriodPriceSampleV1 {
        MarketPeriodPriceSampleV1::new(day, tick, price).expect("sample")
    }

    #[test]
    fn exact_boundary_uses_last_sample_in_window() {
        let samples = [
            sample(69, 1, 690),
            sample(70, 0, 700),
            sample(70, 1, 701),
            sample(71, 0, 710),
            sample(100, 0, 1_000),
        ];
        assert_eq!(
            market_period_reference_price_raw(&samples, 100, 30),
            Ok(Some(701))
        );
    }

    #[test]
    fn stale_or_short_history_falls_back_to_earliest_committed_sample() {
        assert_eq!(
            market_period_reference_price_raw(
                &[sample(61, 0, 610), sample(100, 0, 1_000)],
                100,
                30
            ),
            Ok(Some(610))
        );
        assert_eq!(
            market_period_reference_price_raw(&[sample(1, 0, 100), sample(2, 0, 101)], 2, 365),
            Ok(Some(100))
        );
    }

    #[test]
    fn full_history_keeps_target_anchor_and_empty_returns_none() {
        let samples = [
            sample(0, 0, 50),
            sample(34, 0, 340),
            sample(35, 0, 350),
            sample(36, 0, 360),
            sample(400, 0, 4_000),
        ];
        assert_eq!(
            market_period_reference_price_raw(&samples, 400, 365),
            Ok(Some(350))
        );
        assert_eq!(market_period_reference_price_raw(&[], 10, 30), Ok(None));
        assert!(market_period_reference_price_raw(&[], -1, 7).is_err());
        assert!(market_period_reference_price_raw(&[], 10, 0).is_err());
    }
}
