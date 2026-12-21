//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/price_chart_calculations.rs
//! Crate：sxb-application
//!
//! 职责：
//!   提供价格图表的纯值计算：移动平均、MACD、KDJ、价格轴整档刻度与轴模型投影。
//!   所有计算只读取调用方传入的已提交数值，不接触游戏 API、UI、文件或持久化状态。
//!
//! 边界与不变量：
//!   窗口不足的位置必须输出空值，不插值也不生成未来数据；整数溢出按既有契约明确失败或
//!   保持 64 位二进制补码回绕；轴刻度固定在闭区间内且位置单调；轴模型只选择已有蜡烛索引。
//!   空值输入在首次被访问的位置失败，未选中且为空的轴蜡烛不参与校验。
//!
//! 失败语义：
//!   每个错误映射为稳定诊断码；失败时不返回部分结果，也不修改输入。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

/// 图表核心计算的稳定错误契约。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartCalculationErrorV1 {
    /// 移动平均窗口不是正整数。
    MovingAveragePeriod,
    /// 移动平均输入包含空值。
    MovingAverageNull,
    /// 移动平均输入包含负值。
    MovingAverageValue,
    /// 移动平均的滚动和发生有符号 64 位溢出。
    MovingAverageOverflow,
    /// 技术指标输入包含空值。
    TechnicalNull,
    /// 技术指标输入包含非正收盘价。
    TechnicalNonPositive,
    /// MACD 柱值乘以 2 时发生有符号 64 位溢出。
    MacdHistogramOverflow,
    /// 价格轴范围非正或未形成递增区间。
    AxisRange,
    /// 价格轴最大刻度数不是正整数。
    AxisMaximumTicks,
    /// 轴模型最大锚点数不是正整数。
    AxisModelMaximumTicks,
    /// 轴模型可见窗口越界或为空。
    AxisModelWindow,
    /// 轴模型选中了空蜡烛。
    AxisModelCandleMissing,
}

impl PriceChartCalculationErrorV1 {
    /// 返回跨 ABI 稳定的诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::MovingAveragePeriod => "SXB-PRICE-CHART-MA-PERIOD",
            Self::MovingAverageNull => "SXB-PRICE-CHART-MA-VALUE-NULL",
            Self::MovingAverageValue => "SXB-PRICE-CHART-MA-VALUE",
            Self::MovingAverageOverflow => "SXB-PRICE-CHART-MA-OVERFLOW",
            Self::TechnicalNull => "SXB-PRICE-CHART-CLOSE-NULL",
            Self::TechnicalNonPositive => "SXB-PRICE-CHART-CLOSE-RANGE",
            Self::MacdHistogramOverflow => "SXB-PRICE-CHART-MACD-HISTOGRAM-OVERFLOW",
            Self::AxisRange => "SXB-PRICE-CHART-AXIS-RANGE",
            Self::AxisMaximumTicks => "SXB-PRICE-CHART-AXIS-MAX-TICKS",
            Self::AxisModelMaximumTicks => "SXB-PRICE-CHART-AXIS-MODEL-MAX-TICKS",
            Self::AxisModelWindow => "SXB-PRICE-CHART-AXIS-MODEL-WINDOW",
            Self::AxisModelCandleMissing => "SXB-PRICE-CHART-AXIS-MODEL-CANDLE",
        }
    }
}

/// MACD 三条可选序列；窗口不足的位置为 `None`。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PriceChartMacdSeriesV1 {
    /// DIF 序列。
    pub dif: Vec<Option<i64>>,
    /// DEA 序列。
    pub dea: Vec<Option<i64>>,
    /// 二倍柱值序列。
    pub histogram: Vec<Option<i64>>,
}

/// KDJ 三条可选序列；窗口不足的位置为 `None`。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PriceChartKdjSeriesV1 {
    /// K 序列，10000 表示 100。
    pub k: Vec<Option<i64>>,
    /// D 序列，10000 表示 100。
    pub d: Vec<Option<i64>>,
    /// J 序列，10000 表示 100。
    pub j: Vec<Option<i64>>,
}

/// 一条整档价格刻度。
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct PriceChartAxisTickV1 {
    /// 落在价格范围内的刻度原始值。
    pub price_raw: i64,
    /// `[0, 1]` 内的纵向比例，使用二进制 `f32` 精度。
    pub ratio: f32,
}

/// 轴模型选择所需的蜡烛时间身份。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PriceChartAxisModelCandleV1 {
    /// 蜡烛结束游戏日。
    pub day_id: i64,
    /// 蜡烛结束 tick。
    pub tick: i64,
}

/// 轴模型选中的一个时间锚点。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PriceChartAxisModelTickV1 {
    /// 完整蜡烛列表中的索引。
    pub candle_index: i32,
    /// 被选中蜡烛的结束游戏日。
    pub day_id: i64,
    /// 被选中蜡烛的结束 tick。
    pub tick: i64,
}

/// 计算完整窗口简单移动平均，窗口不足处输出 `None`。
///
/// 滚动和按输入顺序使用 `checked_add`，并在新增当前值之后移除窗口左端旧值，
/// 因此窗口内总和可容纳但瞬时累加溢出时仍然显式失败。
#[allow(clippy::arithmetic_side_effects)] // 窗口和 period 已校验为正，索引受当前元素位置约束且总和使用 checked 运算。
pub fn calculate_price_chart_moving_average(
    values: &[Option<i64>],
    period: i32,
) -> Result<Vec<Option<i64>>, PriceChartCalculationErrorV1> {
    if period < 1 {
        return Err(PriceChartCalculationErrorV1::MovingAveragePeriod);
    }
    let window =
        usize::try_from(period).map_err(|_| PriceChartCalculationErrorV1::MovingAveragePeriod)?;
    let mut result = Vec::with_capacity(values.len());
    let mut sum = 0_i64;
    for (index, maybe_value) in values.iter().enumerate() {
        let value = maybe_value.ok_or(PriceChartCalculationErrorV1::MovingAverageNull)?;
        if value < 0 {
            return Err(PriceChartCalculationErrorV1::MovingAverageValue);
        }
        sum = sum
            .checked_add(value)
            .ok_or(PriceChartCalculationErrorV1::MovingAverageOverflow)?;
        if index >= window {
            let old =
                values[index - window].ok_or(PriceChartCalculationErrorV1::MovingAverageNull)?;
            sum = sum
                .checked_sub(old)
                .ok_or(PriceChartCalculationErrorV1::MovingAverageOverflow)?;
        }
        if index + 1 >= window {
            result.push(Some(sum / i64::from(period)));
        } else {
            result.push(None);
        }
    }
    Ok(result)
}

/// 计算 12/26/9 MACD，并按既有契约保留 64 位回绕和柱值溢出边界。
pub fn calculate_price_chart_macd(
    closes: &[Option<i64>],
) -> Result<PriceChartMacdSeriesV1, PriceChartCalculationErrorV1> {
    let values = validate_chart_closes(closes)?;
    let ema12 = ema(&values, 12);
    let ema26 = ema(&values, 26);
    let dif = ema12
        .iter()
        .zip(&ema26)
        .map(|(fast, slow)| fast.wrapping_sub(*slow))
        .collect::<Vec<_>>();
    let dea = ema(&dif, 9);
    let mut dif_result = Vec::with_capacity(values.len());
    let mut dea_result = Vec::with_capacity(values.len());
    let mut histogram_result = Vec::with_capacity(values.len());
    for index in 0..values.len() {
        if index < 25 {
            dif_result.push(None);
            dea_result.push(None);
            histogram_result.push(None);
            continue;
        }
        let checked_dif = dif[index];
        let checked_dea = dea[index];
        let histogram = checked_macd_histogram(checked_dif, checked_dea)?;
        dif_result.push(Some(checked_dif));
        dea_result.push(Some(checked_dea));
        histogram_result.push(Some(histogram));
    }
    Ok(PriceChartMacdSeriesV1 {
        dif: dif_result,
        dea: dea_result,
        histogram: histogram_result,
    })
}

/// 计算 9/3/3 KDJ，K/D 以 10000 表示 100，并按既有契约保留 64 位回绕。
#[allow(clippy::arithmetic_side_effects)] // 9 日窗口和固定除数由契约保证，差值非负，乘加与 J 值按明确回绕语义执行。
pub fn calculate_price_chart_kdj(
    closes: &[Option<i64>],
) -> Result<PriceChartKdjSeriesV1, PriceChartCalculationErrorV1> {
    let values = validate_chart_closes(closes)?;
    let mut k_values = Vec::with_capacity(values.len());
    let mut d_values = Vec::with_capacity(values.len());
    let mut j_values = Vec::with_capacity(values.len());
    let mut previous_k = 5_000_i64;
    let mut previous_d = 5_000_i64;
    for index in 0..values.len() {
        if index < 8 {
            k_values.push(None);
            d_values.push(None);
            j_values.push(None);
            continue;
        }
        let mut highest = values[index];
        let mut lowest = values[index];
        for value in &values[index - 8..=index] {
            highest = highest.max(*value);
            lowest = lowest.min(*value);
        }
        let spread = highest - lowest;
        let rsv = if spread == 0 {
            5_000_i64
        } else {
            let delta = values[index] - lowest;
            let numerator = delta.wrapping_mul(10_000_i64).wrapping_add(spread / 2_i64);
            numerator / spread
        };
        let k = previous_k.wrapping_mul(2_i64).wrapping_add(rsv) / 3_i64;
        let d = previous_d.wrapping_mul(2_i64).wrapping_add(k) / 3_i64;
        let j = 3_i64.wrapping_mul(k).wrapping_sub(2_i64.wrapping_mul(d));
        k_values.push(Some(k));
        d_values.push(Some(d));
        j_values.push(Some(j));
        previous_k = k;
        previous_d = d;
    }
    Ok(PriceChartKdjSeriesV1 {
        k: k_values,
        d: d_values,
        j: j_values,
    })
}

/// 返回不小于价格跨度的最小 1/2/5 整档步长。
pub fn price_chart_nice_step(
    minimum_raw: i64,
    maximum_raw: i64,
    maximum_ticks: i32,
) -> Result<i64, PriceChartCalculationErrorV1> {
    require_axis_range(minimum_raw, maximum_raw, maximum_ticks)?;
    let mut best = 1_i64;
    let mut fallback = 1_i64;
    for candidate in candidate_steps() {
        let count = axis_tick_count(minimum_raw, maximum_raw, candidate);
        if count >= 1 {
            fallback = candidate;
        }
        if count >= 2 && count <= i64::from(maximum_ticks) {
            return Ok(candidate);
        }
        best = candidate;
    }
    Ok(if best <= maximum_raw { best } else { fallback })
}

/// 生成落在闭区间内的 1/2/5 整档价格刻度；超过 32 条时返回空集合。
#[allow(clippy::arithmetic_side_effects)] // nice_step 保证步长为正，循环在末个倍数处显式终止，比例限定在有限区间。
pub fn calculate_price_chart_axis_ticks(
    minimum_raw: i64,
    maximum_raw: i64,
    maximum_ticks: i32,
) -> Result<Vec<PriceChartAxisTickV1>, PriceChartCalculationErrorV1> {
    require_axis_range(minimum_raw, maximum_raw, maximum_ticks)?;
    let step = price_chart_nice_step(minimum_raw, maximum_raw, maximum_ticks)?;
    let first_multiple = first_multiple(minimum_raw, step);
    let last_multiple = maximum_raw / step;
    if last_multiple < first_multiple {
        return Ok(Vec::new());
    }
    let count = last_multiple - first_multiple + 1;
    if count > 32 {
        return Ok(Vec::new());
    }
    let mut result = Vec::with_capacity(usize::try_from(count).unwrap_or(0));
    let span = 1.0_f64.max(maximum_raw as f64 - minimum_raw as f64);
    let mut multiple = first_multiple;
    while multiple <= last_multiple {
        if multiple > i64::MAX / step {
            break;
        }
        let raw = multiple * step;
        let ratio = (raw as f64 - minimum_raw as f64) / span;
        let clamped = ratio.clamp(0.0, 1.0);
        result.push(PriceChartAxisTickV1 {
            price_raw: raw,
            ratio: clamped as f32,
        });
        if multiple == last_multiple {
            break;
        }
        multiple += 1;
    }
    Ok(result)
}

/// 从完整蜡烛列表选择稳定、递增且覆盖可见窗口两端的时间锚点。
#[allow(clippy::arithmetic_side_effects)] // 窗口已转换并校验为 i32 范围内的非负跨度，乘加不会超过可见长度平方。
pub fn project_price_chart_axis_model(
    candles: &[Option<PriceChartAxisModelCandleV1>],
    start_index: i32,
    end_exclusive: i32,
    maximum_ticks: i32,
) -> Result<Vec<PriceChartAxisModelTickV1>, PriceChartCalculationErrorV1> {
    if maximum_ticks <= 0 {
        return Err(PriceChartCalculationErrorV1::AxisModelMaximumTicks);
    }
    if start_index < 0
        || end_exclusive < 0
        || end_exclusive as usize > candles.len()
        || start_index >= end_exclusive
    {
        return Err(PriceChartCalculationErrorV1::AxisModelWindow);
    }
    let visible_count = i64::from(end_exclusive) - i64::from(start_index);
    let tick_count = i64::min(i64::from(maximum_ticks), visible_count);
    if tick_count == 1 {
        return Ok(vec![axis_model_tick(candles, start_index)?]);
    }
    let mut result = Vec::with_capacity(usize::try_from(tick_count).unwrap_or(0));
    let mut previous_index = None;
    for tick in 0..tick_count {
        let numerator = tick * (visible_count - 1);
        let rounded = (numerator + (tick_count - 1) / 2) / (tick_count - 1);
        let raw_index = i64::from(start_index) + rounded;
        if previous_index == Some(raw_index) {
            continue;
        }
        let candle_index =
            i32::try_from(raw_index).map_err(|_| PriceChartCalculationErrorV1::AxisModelWindow)?;
        result.push(axis_model_tick(candles, candle_index)?);
        previous_index = Some(raw_index);
    }
    Ok(result)
}

fn validate_chart_closes(closes: &[Option<i64>]) -> Result<Vec<i64>, PriceChartCalculationErrorV1> {
    let mut values = Vec::with_capacity(closes.len());
    for maybe_close in closes {
        let close = maybe_close.ok_or(PriceChartCalculationErrorV1::TechnicalNull)?;
        if close <= 0 {
            return Err(PriceChartCalculationErrorV1::TechnicalNonPositive);
        }
        values.push(close);
    }
    Ok(values)
}

#[allow(clippy::arithmetic_side_effects)] // period 固定为 12、26 或 9，除数恒正；乘加使用显式 wrapping 运算。
fn ema(values: &[i64], period: i64) -> Vec<i64> {
    if values.is_empty() {
        return Vec::new();
    }
    let mut result = Vec::with_capacity(values.len());
    let mut current = values[0];
    result.push(current);
    for value in &values[1..] {
        current = value
            .wrapping_mul(2_i64)
            .wrapping_add(current.wrapping_mul(period - 1_i64))
            / (period + 1_i64);
        result.push(current);
    }
    result
}

fn checked_macd_histogram(dif: i64, dea: i64) -> Result<i64, PriceChartCalculationErrorV1> {
    dif.wrapping_sub(dea)
        .checked_mul(2_i64)
        .ok_or(PriceChartCalculationErrorV1::MacdHistogramOverflow)
}

fn require_axis_range(
    minimum_raw: i64,
    maximum_raw: i64,
    maximum_ticks: i32,
) -> Result<(), PriceChartCalculationErrorV1> {
    if minimum_raw <= 0 || maximum_raw <= minimum_raw {
        return Err(PriceChartCalculationErrorV1::AxisRange);
    }
    if maximum_ticks <= 0 {
        return Err(PriceChartCalculationErrorV1::AxisMaximumTicks);
    }
    Ok(())
}

#[allow(clippy::arithmetic_side_effects)] // 循环前置条件保证 power * 5 与下一次十分之一放大均不超过 i64 上界。
fn candidate_steps() -> Vec<i64> {
    let mut result = Vec::with_capacity(64);
    let mut power = 1_i64;
    while power <= i64::MAX / 5_i64 {
        for factor in [1_i64, 2_i64, 5_i64] {
            let candidate = power * factor;
            if candidate > 0 {
                result.push(candidate);
            }
        }
        if power > i64::MAX / 10_i64 {
            break;
        }
        power *= 10_i64;
    }
    result
}

#[allow(clippy::arithmetic_side_effects)] // 调用方保证 minimum 与 step 为正，商加一不会超过原始最小值。
fn first_multiple(minimum_raw: i64, step: i64) -> i64 {
    let quotient = minimum_raw / step;
    let remainder = minimum_raw % step;
    quotient + i64::from(remainder != 0)
}

#[allow(clippy::arithmetic_side_effects)] // step 为正，且 first/last 都位于正 i64 范围内，差值加一不溢出。
fn axis_tick_count(minimum_raw: i64, maximum_raw: i64, step: i64) -> i64 {
    let first = first_multiple(minimum_raw, step);
    let last = maximum_raw / step;
    if last < first {
        0
    } else {
        last - first + 1
    }
}

fn axis_model_tick(
    candles: &[Option<PriceChartAxisModelCandleV1>],
    candle_index: i32,
) -> Result<PriceChartAxisModelTickV1, PriceChartCalculationErrorV1> {
    let candle = candles
        .get(candle_index as usize)
        .and_then(|value| *value)
        .ok_or(PriceChartCalculationErrorV1::AxisModelCandleMissing)?;
    Ok(PriceChartAxisModelTickV1 {
        candle_index,
        day_id: candle.day_id,
        tick: candle.tick,
    })
}

#[cfg(test)]
mod tests {
    use super::{
        calculate_price_chart_axis_ticks, calculate_price_chart_kdj, calculate_price_chart_macd,
        calculate_price_chart_moving_average, checked_macd_histogram, price_chart_nice_step,
        project_price_chart_axis_model, PriceChartAxisModelCandleV1, PriceChartCalculationErrorV1,
    };

    fn values(raw: &[i64]) -> Vec<Option<i64>> {
        raw.iter().copied().map(Some).collect()
    }

    fn increasing(count: usize) -> Vec<Option<i64>> {
        (1..=count)
            .map(|index| Some(index as i64 * 100_i64))
            .collect()
    }

    #[test]
    fn moving_average_preserves_frozen_vectors_and_add_exact_overflow() {
        assert_eq!(
            calculate_price_chart_moving_average(&values(&[10, 20, 30, 40]), 3)
                .expect("moving average"),
            vec![None, None, Some(20), Some(30)]
        );
        assert_eq!(
            calculate_price_chart_moving_average(&values(&[1, 2, 2]), 3)
                .expect("rounded moving average"),
            vec![None, None, Some(1)]
        );
        assert_eq!(
            calculate_price_chart_moving_average(&values(&[i64::MAX - 1, 1]), 2)
                .expect("exact boundary sum"),
            vec![None, Some(i64::MAX / 2)]
        );
        assert_eq!(
            calculate_price_chart_moving_average(&values(&[i64::MAX, 1, 0]), 2),
            Err(PriceChartCalculationErrorV1::MovingAverageOverflow)
        );
        assert_eq!(
            calculate_price_chart_moving_average(&[Some(1), None], 2),
            Err(PriceChartCalculationErrorV1::MovingAverageNull)
        );
        assert_eq!(
            calculate_price_chart_moving_average(&values(&[1, -1]), 1),
            Err(PriceChartCalculationErrorV1::MovingAverageValue)
        );
        assert_eq!(
            calculate_price_chart_moving_average(&values(&[1]), 0),
            Err(PriceChartCalculationErrorV1::MovingAveragePeriod)
        );
        assert_eq!(
            calculate_price_chart_moving_average(&[], 3).expect("empty input"),
            Vec::<Option<i64>>::new()
        );
    }

    #[test]
    fn macd_matches_frozen_40_sample_vector_and_wrapping_extreme_vector() {
        let series = calculate_price_chart_macd(&increasing(40)).expect("MACD");
        assert!(series.dif[..25].iter().all(Option::is_none));
        assert!(series.dea[..25].iter().all(Option::is_none));
        assert!(series.histogram[..25].iter().all(Option::is_none));
        assert_eq!(
            series.dif[25..],
            [
                Some(528),
                Some(541),
                Some(553),
                Some(564),
                Some(574),
                Some(583),
                Some(592),
                Some(600),
                Some(608),
                Some(615),
                Some(622),
                Some(628),
                Some(634),
                Some(639),
                Some(644),
            ]
        );
        assert_eq!(
            series.dea[25..],
            [
                Some(459),
                Some(475),
                Some(490),
                Some(504),
                Some(518),
                Some(531),
                Some(543),
                Some(554),
                Some(564),
                Some(574),
                Some(583),
                Some(592),
                Some(600),
                Some(607),
                Some(614),
            ]
        );
        assert_eq!(
            series.histogram[25..],
            [
                Some(138),
                Some(132),
                Some(126),
                Some(120),
                Some(112),
                Some(104),
                Some(98),
                Some(92),
                Some(88),
                Some(82),
                Some(78),
                Some(72),
                Some(68),
                Some(64),
                Some(60),
            ]
        );

        let mut extreme = Vec::new();
        for index in 0..26 {
            extreme.push(Some(if index % 2 == 0 { i64::MAX } else { 1 }));
        }
        let wrapped = calculate_price_chart_macd(&extreme).expect("wrapped MACD");
        assert_eq!(wrapped.dif[25..], [Some(-40_996_598_697_790_331_i64)]);
        assert_eq!(wrapped.dea[25..], [Some(-41_580_975_140_847_700_i64)]);
        assert_eq!(wrapped.histogram[25..], [Some(1_168_752_886_114_738_i64)]);
        assert_eq!(
            checked_macd_histogram(0, i64::MIN),
            Err(PriceChartCalculationErrorV1::MacdHistogramOverflow)
        );
        assert_eq!(
            calculate_price_chart_macd(&[Some(10), Some(0)]),
            Err(PriceChartCalculationErrorV1::TechnicalNonPositive)
        );
        assert_eq!(
            calculate_price_chart_macd(&[None]),
            Err(PriceChartCalculationErrorV1::TechnicalNull)
        );
        assert_eq!(
            calculate_price_chart_macd(&[]).expect("empty MACD"),
            super::PriceChartMacdSeriesV1 {
                dif: Vec::new(),
                dea: Vec::new(),
                histogram: Vec::new(),
            }
        );
    }

    #[test]
    fn kdj_matches_frozen_vectors_and_flat_window_baseline() {
        let series = calculate_price_chart_kdj(&increasing(20)).expect("KDJ");
        assert!(series.k[..8].iter().all(Option::is_none));
        assert_eq!(
            series.k[8..],
            [
                Some(6666),
                Some(7777),
                Some(8518),
                Some(9012),
                Some(9341),
                Some(9560),
                Some(9706),
                Some(9804),
                Some(9869),
                Some(9912),
                Some(9941),
                Some(9960),
            ]
        );
        assert_eq!(
            series.d[8..],
            [
                Some(5555),
                Some(6295),
                Some(7036),
                Some(7694),
                Some(8243),
                Some(8682),
                Some(9023),
                Some(9283),
                Some(9478),
                Some(9622),
                Some(9728),
                Some(9805),
            ]
        );
        assert_eq!(
            series.j[8..],
            [
                Some(8888),
                Some(10741),
                Some(11482),
                Some(11648),
                Some(11537),
                Some(11316),
                Some(11072),
                Some(10846),
                Some(10651),
                Some(10492),
                Some(10367),
                Some(10270),
            ]
        );

        let flat = calculate_price_chart_kdj(&values(&[100; 10])).expect("flat KDJ");
        assert_eq!(flat.k[8..], [Some(5000), Some(5000)]);
        let extreme = calculate_price_chart_kdj(&values(&[
            i64::MAX,
            1,
            i64::MAX,
            1,
            i64::MAX,
            1,
            i64::MAX,
            1,
            i64::MAX,
            1,
        ]))
        .expect("wrapped KDJ");
        assert_eq!(extreme.k[8..], [Some(3333), Some(2222)]);
        assert_eq!(extreme.d[8..], [Some(4444), Some(3703)]);
        assert_eq!(extreme.j[8..], [Some(1111), Some(-740)]);
        assert_eq!(
            calculate_price_chart_kdj(&values(&[10, -1])),
            Err(PriceChartCalculationErrorV1::TechnicalNonPositive)
        );
    }

    #[test]
    fn axis_scale_matches_frozen_steps_ticks_and_f32_bit_patterns() {
        let scale = 10_000_i64;
        assert_eq!(
            price_chart_nice_step(55 * scale, 126 * scale, 5).expect("step"),
            20 * scale
        );
        let ticks = calculate_price_chart_axis_ticks(55 * scale, 126 * scale, 5).expect("ticks");
        assert_eq!(ticks.len(), 4);
        assert_eq!(
            ticks
                .iter()
                .map(|tick| (tick.price_raw, tick.ratio.to_bits()))
                .collect::<Vec<_>>(),
            [
                (600_000, 1_032_862_129),
                (800_000, 1_052_002_333),
                (1_000_000, 1_059_209_447),
                (1_200_000, 1_063_935_423),
            ]
        );
        assert_eq!(
            price_chart_nice_step(100 * scale, 104 * scale, 7).expect("narrow step"),
            scale
        );
        assert_eq!(
            calculate_price_chart_axis_ticks(100 * scale, 104 * scale, 7)
                .expect("narrow ticks")
                .iter()
                .map(|tick| (tick.price_raw, tick.ratio.to_bits()))
                .collect::<Vec<_>>(),
            [
                (1_000_000, 0),
                (1_010_000, 1_048_576_000),
                (1_020_000, 1_056_964_608),
                (1_030_000, 1_061_158_912),
                (1_040_000, 1_065_353_216),
            ]
        );
        let tight = calculate_price_chart_axis_ticks(51 * scale, 149 * scale, 3)
            .expect("tight maximum ticks");
        assert_eq!(
            tight
                .iter()
                .map(|tick| (tick.price_raw, tick.ratio.to_bits()))
                .collect::<Vec<_>>(),
            [(1_000_000, 1_056_964_608)]
        );
        assert!(calculate_price_chart_axis_ticks(1, 100, i32::MAX)
            .expect("over 32 ticks")
            .is_empty());
        let high =
            calculate_price_chart_axis_ticks(i64::MAX / 2, i64::MAX - 1, 5).expect("high range");
        assert_eq!(
            high.iter()
                .map(|tick| (tick.price_raw, tick.ratio.to_bits()))
                .collect::<Vec<_>>(),
            [
                (5_000_000_000_000_000_000, 1_034_711_600),
                (6_000_000_000_000_000_000, 1_050_288_706),
                (7_000_000_000_000_000_000, 1_057_264_636),
                (8_000_000_000_000_000_000, 1_060_902_614),
                (9_000_000_000_000_000_000, 1_064_540_593),
            ]
        );
        let ratio = calculate_price_chart_axis_ticks(1, i64::MAX - 1, 7).expect("ratio range");
        assert_eq!(
            ratio
                .iter()
                .map(|tick| (tick.price_raw, tick.ratio.to_bits()))
                .collect::<Vec<_>>(),
            [
                (2_000_000_000_000_000_000, 1_046_350_699),
                (4_000_000_000_000_000_000, 1_054_739_307),
                (6_000_000_000_000_000_000, 1_059_489_936),
                (8_000_000_000_000_000_000, 1_063_127_915),
            ]
        );
        let safe_max = calculate_price_chart_axis_ticks(i64::MAX - 31, i64::MAX - 1, 32)
            .expect("safe max boundary");
        assert_eq!(safe_max.len(), 31);
        assert_eq!(safe_max[0].price_raw, i64::MAX - 31);
        assert_eq!(safe_max[30].price_raw, i64::MAX - 1);
        assert_eq!(
            price_chart_nice_step(0, 10, 5),
            Err(PriceChartCalculationErrorV1::AxisRange)
        );
        assert_eq!(
            price_chart_nice_step(10, 10, 5),
            Err(PriceChartCalculationErrorV1::AxisRange)
        );
        assert_eq!(
            price_chart_nice_step(1, 2, 0),
            Err(PriceChartCalculationErrorV1::AxisMaximumTicks)
        );
    }

    #[test]
    fn axis_model_matches_frozen_ticks_and_only_validates_selected_candles() {
        let candles = (0..12)
            .map(|index| {
                Some(PriceChartAxisModelCandleV1 {
                    day_id: 7200 + index,
                    tick: index % 3,
                })
            })
            .collect::<Vec<_>>();
        assert_eq!(
            project_price_chart_axis_model(&candles, 2, 11, 5).expect("axis model"),
            [
                super::PriceChartAxisModelTickV1 {
                    candle_index: 2,
                    day_id: 7202,
                    tick: 2,
                },
                super::PriceChartAxisModelTickV1 {
                    candle_index: 4,
                    day_id: 7204,
                    tick: 1,
                },
                super::PriceChartAxisModelTickV1 {
                    candle_index: 6,
                    day_id: 7206,
                    tick: 0,
                },
                super::PriceChartAxisModelTickV1 {
                    candle_index: 8,
                    day_id: 7208,
                    tick: 2,
                },
                super::PriceChartAxisModelTickV1 {
                    candle_index: 10,
                    day_id: 7210,
                    tick: 1,
                },
            ]
        );
        assert_eq!(
            project_price_chart_axis_model(&candles, 4, 5, 8).expect("single tick"),
            [super::PriceChartAxisModelTickV1 {
                candle_index: 4,
                day_id: 7204,
                tick: 1,
            }]
        );
        let sparse = [None, candles[0]];
        assert_eq!(
            project_price_chart_axis_model(&sparse, 1, 2, 1).expect("unselected null skipped")[0]
                .candle_index,
            1
        );
        assert_eq!(
            project_price_chart_axis_model(&sparse, 0, 2, 2),
            Err(PriceChartCalculationErrorV1::AxisModelCandleMissing)
        );
        assert_eq!(
            project_price_chart_axis_model(&candles, 0, 12, 0),
            Err(PriceChartCalculationErrorV1::AxisModelMaximumTicks)
        );
        assert_eq!(
            project_price_chart_axis_model(&candles, 2, 2, 3),
            Err(PriceChartCalculationErrorV1::AxisModelWindow)
        );
        assert_eq!(
            project_price_chart_axis_model(&candles, 0, 13, 3),
            Err(PriceChartCalculationErrorV1::AxisModelWindow)
        );
    }
}
