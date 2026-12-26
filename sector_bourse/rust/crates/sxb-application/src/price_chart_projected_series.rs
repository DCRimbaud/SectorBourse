//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/price_chart_projected_series.rs
//! Crate：sxb-application
//!
//! 职责：
//!   把带日/tick 身份的已提交价格样本聚合为指定周期 OHLC，并把真实极值并入对应高低点。
//!
//! 边界与不变量：
//!   只使用输入样本与极值，不生成缺失桶；样本必须按 (dayId, tick) 非降序排列；连续周期以
//!   上一提交价作为本期开盘；活动量按桶饱和累加，不把零活动量解释为真实零成交。
//!
//! 失败语义：
//!   非法样本、非法极值、乱序输入与非正输出上限返回稳定错误，调用方不得发布部分结果。
//!
//! 最近修改：2026-12-27
//! SXB-RUST-FILE-HEADER:END

use std::collections::HashMap;

/// 图表周期。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartPeriodV1 {
    /// 每个提交 tick 一个周期。
    Tick,
    /// 每五个游戏日一个周期。
    FiveDay,
    /// 每个游戏日一个周期。
    Day,
    /// 每七个游戏日一个周期。
    Week,
    /// 每三十个游戏日一个周期。
    Month,
    /// 每九十个游戏日一个周期。
    Quarter,
    /// 每一百八十个游戏日一个周期。
    HalfYear,
    /// 每三百六十个游戏日一个周期。
    Year,
}

impl PriceChartPeriodV1 {
    /// 从稳定协议名解析周期。
    #[must_use]
    pub fn from_name(value: &str) -> Option<Self> {
        match value {
            "TICK" => Some(Self::Tick),
            "FIVE_DAY" => Some(Self::FiveDay),
            "DAY" => Some(Self::Day),
            "WEEK" => Some(Self::Week),
            "MONTH" => Some(Self::Month),
            "QUARTER" => Some(Self::Quarter),
            "HALF_YEAR" => Some(Self::HalfYear),
            "YEAR" => Some(Self::Year),
            _ => None,
        }
    }
}

/// 带活动量的已提交价格样本。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PriceChartSampleV1 {
    /// 游戏日。
    pub day_id: i64,
    /// 当日 tick。
    pub tick: i64,
    /// 价格原始定点值。
    pub price_raw: i64,
    /// 模型市场活动量；零表示来源不可用。
    pub market_activity_volume_units: i64,
    /// 真实交易日开盘价；`None` 表示旧样本或没有路径证据。
    pub session_open_raw: Option<i64>,
}

/// 不改变开收盘的真实价格极值观测。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PriceChartExtremumV1 {
    /// 游戏日。
    pub day_id: i64,
    /// 当日 tick。
    pub tick: i64,
    /// 极值价格原始定点值。
    pub price_raw: i64,
}

/// 周期 OHLC 蜡烛。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PriceChartCandleV1 {
    /// 桶起始游戏日。
    pub start_day_id: i64,
    /// 桶起始 tick。
    pub start_tick: i64,
    /// 桶结束游戏日。
    pub end_day_id: i64,
    /// 桶结束 tick。
    pub end_tick: i64,
    /// 开盘原始定点值。
    pub open: i64,
    /// 最高原始定点值。
    pub high: i64,
    /// 最低原始定点值。
    pub low: i64,
    /// 收盘原始定点值。
    pub close: i64,
    /// 聚合窗口的模型市场活动量；零表示来源不可用。
    pub volume_units: i64,
}

/// 周期投影的稳定错误契约。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartProjectedSeriesErrorV1 {
    /// 输出点数上限不是正数。
    MaximumPoints,
    /// 样本数组包含空元素。
    SampleNull,
    /// 样本日、tick 或价格非法。
    SampleInvalid,
    /// 样本活动量为负。
    VolumeNegative,
    /// 极值数组包含空元素。
    ExtremumNull,
    /// 极值日、tick 或价格非法。
    ExtremumInvalid,
    /// 样本未按时间和 tick 非降序排列。
    SamplesUnordered,
}

impl PriceChartProjectedSeriesErrorV1 {
    /// 返回跨 ABI 稳定的诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::MaximumPoints => "SXB-PRICE-CHART-PROJECTION-MAXIMUM-POINTS",
            Self::SampleNull => "SXB-PRICE-CHART-PROJECTION-SAMPLE-NULL",
            Self::SampleInvalid => "SXB-PRICE-CHART-PROJECTION-SAMPLE",
            Self::VolumeNegative => "SXB-PRICE-CHART-PROJECTION-VOLUME",
            Self::ExtremumNull => "SXB-PRICE-CHART-PROJECTION-EXTREMUM-NULL",
            Self::ExtremumInvalid => "SXB-PRICE-CHART-PROJECTION-EXTREMUM",
            Self::SamplesUnordered => "SXB-PRICE-CHART-PROJECTION-ORDER",
        }
    }
}

/// 把样本聚合为周期蜡烛，并把同桶极值并入高低点。
///
/// `samples` 和 `extremes` 中的 `None` 表示协议显式空元素；校验顺序保持先极值、后样本，
/// 与不可变输入对象构造后的消费顺序一致。
#[allow(clippy::arithmetic_side_effects)] // bucket 的 tick 乘法按 64 位回绕契约执行，其余索引与长度均由输入约束。
pub fn project_price_chart_series(
    samples: &[Option<PriceChartSampleV1>],
    extremes: &[Option<PriceChartExtremumV1>],
    period: PriceChartPeriodV1,
    maximum_points: i32,
) -> Result<Vec<PriceChartCandleV1>, PriceChartProjectedSeriesErrorV1> {
    if maximum_points <= 0 {
        return Err(PriceChartProjectedSeriesErrorV1::MaximumPoints);
    }
    if samples.is_empty() {
        return Ok(Vec::new());
    }
    let mut extreme_ranges: HashMap<i64, (i64, i64)> = HashMap::new();
    for maybe_extreme in extremes {
        let extreme = maybe_extreme.ok_or(PriceChartProjectedSeriesErrorV1::ExtremumNull)?;
        if extreme.day_id < 0 || extreme.tick < 0 || extreme.price_raw <= 0 {
            return Err(PriceChartProjectedSeriesErrorV1::ExtremumInvalid);
        }
        let bucket = period_bucket(extreme.day_id, extreme.tick, period);
        extreme_ranges
            .entry(bucket)
            .and_modify(|range| {
                range.0 = range.0.max(extreme.price_raw);
                range.1 = range.1.min(extreme.price_raw);
            })
            .or_insert((extreme.price_raw, extreme.price_raw));
    }

    let mut result = Vec::new();
    let mut first: Option<PriceChartSampleV1> = None;
    let mut previous: Option<PriceChartSampleV1> = None;
    let mut previous_bucket = i64::MIN;
    let mut open = 0_i64;
    let mut high = 0_i64;
    let mut low = 0_i64;
    let mut close = 0_i64;
    let mut volume_units = 0_i64;

    for maybe_sample in samples {
        let sample = maybe_sample.ok_or(PriceChartProjectedSeriesErrorV1::SampleNull)?;
        if sample.day_id < 0 || sample.tick < 0 || sample.price_raw <= 0 {
            return Err(PriceChartProjectedSeriesErrorV1::SampleInvalid);
        }
        if sample.market_activity_volume_units < 0 {
            return Err(PriceChartProjectedSeriesErrorV1::VolumeNegative);
        }
        if sample.session_open_raw.is_some_and(|open| open <= 0) {
            return Err(PriceChartProjectedSeriesErrorV1::SampleInvalid);
        }
        if let Some(prior) = previous {
            if sample.day_id < prior.day_id
                || sample.day_id == prior.day_id && sample.tick < prior.tick
            {
                return Err(PriceChartProjectedSeriesErrorV1::SamplesUnordered);
            }
        }
        let bucket = period_bucket(sample.day_id, sample.tick, period);
        if first.is_none() || bucket != previous_bucket {
            if let (Some(bucket_first), Some(bucket_last)) = (first, previous) {
                let (bounded_high, bounded_low) =
                    apply_extremes(&extreme_ranges, previous_bucket, high, low);
                result.push(candle_from_parts(
                    bucket_first,
                    bucket_last,
                    open,
                    bounded_high,
                    bounded_low,
                    close,
                    volume_units,
                ));
            }
            first = Some(sample);
            // 周期实体必须以上一已提交价作为开盘，保证上一根收盘与下一根开盘共享同一价格水平。
            // session_open_raw 已包含开日波形与参与者偏移，只用于校验和影线极值，不能替换周期开盘，
            // 否则相邻蜡烛实体会在纵轴上完全错开。
            open = previous.map_or(sample.price_raw, |prior| prior.price_raw);
            high = open.max(sample.price_raw);
            low = open.min(sample.price_raw);
            previous_bucket = bucket;
            volume_units = sample.market_activity_volume_units;
        } else {
            volume_units = volume_units.saturating_add(sample.market_activity_volume_units);
        }
        high = high.max(sample.price_raw);
        low = low.min(sample.price_raw);
        close = sample.price_raw;
        previous = Some(sample);
    }

    if let (Some(bucket_first), Some(bucket_last)) = (first, previous) {
        let (bounded_high, bounded_low) =
            apply_extremes(&extreme_ranges, previous_bucket, high, low);
        result.push(candle_from_parts(
            bucket_first,
            bucket_last,
            open,
            bounded_high,
            bounded_low,
            close,
            volume_units,
        ));
    }
    let keep = usize::try_from(maximum_points).unwrap_or(usize::MAX);
    let from = result.len().saturating_sub(keep);
    Ok(result[from..].to_vec())
}

#[allow(clippy::arithmetic_side_effects)] // TICK 桶按规范 64 位回绕公式拼接 day 与 tick，其余周期使用非负整除。
fn period_bucket(day_id: i64, tick: i64, period: PriceChartPeriodV1) -> i64 {
    match period {
        PriceChartPeriodV1::Tick => day_id.wrapping_mul(4_096).wrapping_add(tick),
        PriceChartPeriodV1::FiveDay => day_id / 5,
        PriceChartPeriodV1::Day => day_id,
        PriceChartPeriodV1::Week => day_id / 7,
        PriceChartPeriodV1::Month => day_id / 30,
        PriceChartPeriodV1::Quarter => day_id / 90,
        PriceChartPeriodV1::HalfYear => day_id / 180,
        PriceChartPeriodV1::Year => day_id / 360,
    }
}

fn apply_extremes(
    ranges: &HashMap<i64, (i64, i64)>,
    bucket: i64,
    high: i64,
    low: i64,
) -> (i64, i64) {
    match ranges.get(&bucket) {
        Some((extreme_high, extreme_low)) => (high.max(*extreme_high), low.min(*extreme_low)),
        None => (high, low),
    }
}

fn candle_from_parts(
    first: PriceChartSampleV1,
    last: PriceChartSampleV1,
    open: i64,
    high: i64,
    low: i64,
    close: i64,
    volume_units: i64,
) -> PriceChartCandleV1 {
    PriceChartCandleV1 {
        start_day_id: first.day_id,
        start_tick: first.tick,
        end_day_id: last.day_id,
        end_tick: last.tick,
        open,
        high,
        low,
        close,
        volume_units,
    }
}

#[cfg(test)]
mod tests {
    use super::{
        project_price_chart_series, PriceChartExtremumV1, PriceChartPeriodV1,
        PriceChartProjectedSeriesErrorV1, PriceChartSampleV1,
    };

    fn sample(day: i64, tick: i64, price: i64) -> Option<PriceChartSampleV1> {
        Some(PriceChartSampleV1 {
            day_id: day,
            tick,
            price_raw: price,
            market_activity_volume_units: 0,
            session_open_raw: None,
        })
    }

    #[test]
    fn previous_close_anchors_non_tick_bucket_open_even_with_session_open() {
        let samples = [
            Some(PriceChartSampleV1 {
                day_id: 2,
                tick: 0,
                price_raw: 100,
                market_activity_volume_units: 10,
                session_open_raw: Some(100),
            }),
            Some(PriceChartSampleV1 {
                day_id: 3,
                tick: 0,
                price_raw: 104,
                market_activity_volume_units: 20,
                session_open_raw: Some(95),
            }),
        ];
        let days = project_price_chart_series(&samples, &[], PriceChartPeriodV1::Day, 10)
            .expect("day projection");
        assert_eq!(days.len(), 2);
        assert_eq!(days[0].open, 100);
        assert_eq!(days[0].close, 100);
        assert_eq!(days[1].open, 100);
        assert_eq!(days[1].close, 104);
        let ticks = project_price_chart_series(&samples, &[], PriceChartPeriodV1::Tick, 10)
            .expect("tick projection");
        assert_eq!(ticks[1].open, 100);
    }

    fn extreme(day: i64, tick: i64, price: i64) -> Option<PriceChartExtremumV1> {
        Some(PriceChartExtremumV1 {
            day_id: day,
            tick,
            price_raw: price,
        })
    }

    #[test]
    fn tick_and_day_periods_preserve_committed_ohlc() {
        let samples = [
            sample(1, 0, 10),
            sample(1, 1, 12),
            sample(1, 2, 9),
            sample(2, 0, 13),
        ];
        let ticks = project_price_chart_series(&samples, &[], PriceChartPeriodV1::Tick, 10)
            .expect("tick projection");
        assert_eq!(ticks.len(), 4);
        assert_eq!(ticks[1].open, 10);
        assert_eq!(ticks[1].high, 12);
        assert_eq!(ticks[1].low, 10);
        assert_eq!(ticks[1].close, 12);

        let days = project_price_chart_series(&samples, &[], PriceChartPeriodV1::Day, 10)
            .expect("day projection");
        assert_eq!(days.len(), 2);
        assert_eq!(
            [days[0].open, days[0].high, days[0].low, days[0].close],
            [10, 12, 9, 9]
        );
        assert_eq!(
            [days[1].open, days[1].high, days[1].low, days[1].close],
            [9, 13, 9, 13]
        );
    }

    #[test]
    fn single_sample_days_use_previous_committed_close_and_bucket_identities() {
        let samples = [sample(10, 0, 100), sample(11, 0, 103), sample(12, 0, 99)];
        let days = project_price_chart_series(&samples, &[], PriceChartPeriodV1::Day, 10)
            .expect("day projection");
        assert_eq!(days[0].open, 100);
        assert_eq!(days[1].open, 100);
        assert_eq!(days[1].close, 103);
        assert_eq!(days[1].high, 103);
        assert_eq!(days[1].low, 100);
        assert_eq!(days[2].open, 103);
        assert_eq!(days[2].close, 99);
        assert_eq!(days[2].high, 103);
        assert_eq!(days[2].low, 99);
        assert_eq!((days[0].start_day_id, days[0].end_day_id), (10, 10));
        assert_eq!((days[1].start_day_id, days[1].end_day_id), (11, 11));
    }

    #[test]
    fn committed_extremes_extend_high_low_without_changing_open_close() {
        let samples = [sample(10, 0, 100), sample(11, 0, 103), sample(12, 0, 99)];
        let extremes = [
            extreme(11, 0, 110),
            extreme(11, 0, 95),
            extreme(12, 0, 104),
            extreme(99, 0, 999),
        ];
        let days = project_price_chart_series(&samples, &extremes, PriceChartPeriodV1::Day, 10)
            .expect("day projection");
        assert_eq!(days.len(), 3);
        assert_eq!(days[0].high, 100);
        assert_eq!(days[0].low, 100);
        assert_eq!((days[1].open, days[1].close), (100, 103));
        assert_eq!((days[1].high, days[1].low), (110, 95));
        assert_eq!((days[2].open, days[2].close), (103, 99));
        assert_eq!((days[2].high, days[2].low), (104, 99));

        let week = project_price_chart_series(&samples, &extremes, PriceChartPeriodV1::Week, 10)
            .expect("week projection");
        assert_eq!(week.len(), 1);
        assert_eq!((week[0].open, week[0].close), (100, 99));
        assert_eq!((week[0].high, week[0].low), (110, 95));
    }

    #[test]
    fn week_month_quarter_half_year_and_year_buckets_follow_game_days() {
        let samples = [
            sample(0, 0, 10),
            sample(5, 1, 11),
            sample(6, 1, 12),
            sample(7, 0, 13),
            sample(30, 0, 20),
        ];
        assert_eq!(
            project_price_chart_series(&samples, &[], PriceChartPeriodV1::FiveDay, 10)
                .expect("five day")
                .len(),
            3
        );
        assert_eq!(
            project_price_chart_series(&samples, &[], PriceChartPeriodV1::Week, 10)
                .expect("week")
                .len(),
            3
        );
        assert_eq!(
            project_price_chart_series(&samples, &[], PriceChartPeriodV1::Month, 10)
                .expect("month")
                .len(),
            2
        );
        assert_eq!(
            project_price_chart_series(&samples, &[], PriceChartPeriodV1::Quarter, 10)
                .expect("quarter")
                .len(),
            1
        );
        assert_eq!(
            project_price_chart_series(&samples, &[], PriceChartPeriodV1::HalfYear, 10)
                .expect("half year")
                .len(),
            1
        );
        assert_eq!(
            project_price_chart_series(&samples, &[], PriceChartPeriodV1::Year, 10)
                .expect("year")
                .len(),
            1
        );
    }

    #[test]
    fn activity_volume_is_per_bucket_and_saturates_at_long_max() {
        let samples = [
            Some(PriceChartSampleV1 {
                day_id: 1,
                tick: 0,
                price_raw: 10,
                market_activity_volume_units: 100,
                session_open_raw: None,
            }),
            Some(PriceChartSampleV1 {
                day_id: 1,
                tick: 1,
                price_raw: 12,
                market_activity_volume_units: 200,
                session_open_raw: None,
            }),
            Some(PriceChartSampleV1 {
                day_id: 2,
                tick: 0,
                price_raw: 13,
                market_activity_volume_units: 0,
                session_open_raw: None,
            }),
        ];
        let days = project_price_chart_series(&samples, &[], PriceChartPeriodV1::Day, 10)
            .expect("day projection");
        assert_eq!(days[0].volume_units, 300);
        assert_eq!(days[1].volume_units, 0);

        let saturated = [
            Some(PriceChartSampleV1 {
                day_id: 1,
                tick: 0,
                price_raw: 10,
                market_activity_volume_units: i64::MAX,
                session_open_raw: None,
            }),
            Some(PriceChartSampleV1 {
                day_id: 1,
                tick: 1,
                price_raw: 11,
                market_activity_volume_units: 1,
                session_open_raw: None,
            }),
        ];
        assert_eq!(
            project_price_chart_series(&saturated, &[], PriceChartPeriodV1::Day, 10)
                .expect("saturated volume")[0]
                .volume_units,
            i64::MAX
        );
    }

    #[test]
    fn maximum_points_keeps_latest_complete_buckets() {
        let samples = [sample(1, 0, 10), sample(2, 0, 11), sample(3, 0, 12)];
        let projected = project_price_chart_series(&samples, &[], PriceChartPeriodV1::Day, 2)
            .expect("trimmed projection");
        assert_eq!(projected.len(), 2);
        assert_eq!(projected[0].end_day_id, 2);
        assert_eq!(projected[1].end_day_id, 3);
        assert_eq!(
            project_price_chart_series(&samples, &[], PriceChartPeriodV1::Day, 0),
            Err(PriceChartProjectedSeriesErrorV1::MaximumPoints)
        );
    }

    #[test]
    fn invalid_null_and_unordered_inputs_fail_closed_in_contract_order() {
        assert_eq!(
            project_price_chart_series(
                &[None],
                &[Some(PriceChartExtremumV1 {
                    day_id: -1,
                    tick: 0,
                    price_raw: 10
                })],
                PriceChartPeriodV1::Day,
                10
            ),
            Err(PriceChartProjectedSeriesErrorV1::ExtremumInvalid)
        );
        assert_eq!(
            project_price_chart_series(
                &[sample(1, 1, 10), sample(1, 0, 11)],
                &[],
                PriceChartPeriodV1::Tick,
                10
            ),
            Err(PriceChartProjectedSeriesErrorV1::SamplesUnordered)
        );
        assert_eq!(
            project_price_chart_series(
                &[
                    sample(1, 0, 10),
                    Some(PriceChartSampleV1 {
                        day_id: 1,
                        tick: 1,
                        price_raw: 11,
                        market_activity_volume_units: -1,
                        session_open_raw: None,
                    })
                ],
                &[],
                PriceChartPeriodV1::Day,
                10
            ),
            Err(PriceChartProjectedSeriesErrorV1::VolumeNegative)
        );
        assert_eq!(
            project_price_chart_series(&[None], &[], PriceChartPeriodV1::Day, 10),
            Err(PriceChartProjectedSeriesErrorV1::SampleNull)
        );
        assert_eq!(
            project_price_chart_series(&[], &[None], PriceChartPeriodV1::Day, 0),
            Err(PriceChartProjectedSeriesErrorV1::MaximumPoints)
        );
        assert_eq!(
            project_price_chart_series(&[], &[None], PriceChartPeriodV1::Day, 10)
                .expect("empty samples return empty before extremes"),
            Vec::new()
        );
    }
}
