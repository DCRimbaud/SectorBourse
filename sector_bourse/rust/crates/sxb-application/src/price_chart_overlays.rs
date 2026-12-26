//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-application/src/price_chart_overlays.rs
//! Crate：sxb-application
//!
//! 职责：
//!   把图表覆盖层候选输入过滤为当前标的可见窗口并稳定排序，同时把公开事件按游戏日聚合到
//!   可见蜡烛桶。
//!
//! 边界与不变量：
//!   覆盖层线与时间标记的结构约束、时间窗口、稳定排序和事件计数/压力饱和规则都由本模块持有；
//!   字符串规范化按 Java `String.trim()` 的 ASCII 控制字符边界执行，排序使用 UTF-16 代码单元顺序。
//!
//! 失败语义：
//!   空身份、非法时间、线型携带日期、标记缺少时间或空数组元素均返回稳定错误，不返回部分结果。
//!
//! 最近修改：2026-12-23
//! SXB-RUST-FILE-HEADER:END

/// 图表覆盖层类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartOverlayKindV1 {
    /// 当前价水平线。
    CurrentPrice,
    /// 持仓成本水平线。
    PositionCost,
    /// 强平估算水平线。
    Liquidation,
    /// 限价买入单线。
    LimitBuy,
    /// 限价卖出单线。
    LimitSell,
    /// 止损触发线。
    StopTrigger,
    /// 止盈线。
    TakeProfit,
    /// 买入成交标记。
    BuyFill,
    /// 卖出成交标记。
    SellFill,
    /// 风险处理成交标记。
    RiskFill,
    /// 同日底仓做T的完成成交标记。
    DoT,
}

impl PriceChartOverlayKindV1 {
    /// 从稳定协议名解析覆盖层类别。
    #[must_use]
    pub fn from_name(value: &str) -> Option<Self> {
        match value {
            "CURRENT_PRICE" => Some(Self::CurrentPrice),
            "POSITION_COST" => Some(Self::PositionCost),
            "LIQUIDATION" => Some(Self::Liquidation),
            "LIMIT_BUY" => Some(Self::LimitBuy),
            "LIMIT_SELL" => Some(Self::LimitSell),
            "STOP_TRIGGER" => Some(Self::StopTrigger),
            "TAKE_PROFIT" => Some(Self::TakeProfit),
            "BUY_FILL" => Some(Self::BuyFill),
            "SELL_FILL" => Some(Self::SellFill),
            "RISK_FILL" => Some(Self::RiskFill),
            "DO_T" => Some(Self::DoT),
            _ => None,
        }
    }

    /// 返回协议稳定名称。
    #[must_use]
    pub const fn as_str(self) -> &'static str {
        match self {
            Self::CurrentPrice => "CURRENT_PRICE",
            Self::PositionCost => "POSITION_COST",
            Self::Liquidation => "LIQUIDATION",
            Self::LimitBuy => "LIMIT_BUY",
            Self::LimitSell => "LIMIT_SELL",
            Self::StopTrigger => "STOP_TRIGGER",
            Self::TakeProfit => "TAKE_PROFIT",
            Self::BuyFill => "BUY_FILL",
            Self::SellFill => "SELL_FILL",
            Self::RiskFill => "RISK_FILL",
            Self::DoT => "DO_T",
        }
    }

    /// 返回类别排序序号。
    #[must_use]
    pub const fn ordinal(self) -> u8 {
        match self {
            Self::CurrentPrice => 0,
            Self::PositionCost => 1,
            Self::Liquidation => 2,
            Self::LimitBuy => 3,
            Self::LimitSell => 4,
            Self::StopTrigger => 5,
            Self::TakeProfit => 6,
            Self::BuyFill => 7,
            Self::SellFill => 8,
            Self::RiskFill => 9,
            Self::DoT => 10,
        }
    }

    /// 返回该类别是否为时间点标记。
    #[must_use]
    pub const fn marker(self) -> bool {
        matches!(
            self,
            Self::BuyFill | Self::SellFill | Self::RiskFill | Self::DoT
        )
    }
}

/// 覆盖层候选输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PriceChartOverlayInputV1 {
    /// 原始所属标的；`None` 表示协议空值。
    pub instrument_id: Option<String>,
    /// 覆盖层类别；`None` 表示协议空值。
    pub kind: Option<PriceChartOverlayKindV1>,
    /// 覆盖价格 raw。
    pub price_raw: i64,
    /// 游戏日；线型输入为 `-1`。
    pub day_id: i64,
    /// 成交 tick；线型输入为 `-1`。
    pub tick: i64,
    /// 原始来源身份；`None` 表示协议空值。
    pub source_id: Option<String>,
}

/// 过滤、排序后的覆盖层。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PriceChartOverlayV1 {
    /// 覆盖层类别。
    pub kind: PriceChartOverlayKindV1,
    /// 覆盖价格 raw。
    pub price_raw: i64,
    /// 游戏日；线型为 `-1`。
    pub day_id: i64,
    /// 成交 tick；线型为 `-1`。
    pub tick: i64,
    /// 规范化来源身份。
    pub source_id: String,
    /// 标记相对当前 tick 的年龄；线型为 `None`。
    pub age_ticks: Option<i64>,
}

/// 覆盖层投影错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartOverlayProjectionErrorV1 {
    /// 当前标的为空指针。
    InstrumentNull,
    /// 当前标的规范化后为空。
    InstrumentBlank,
    /// 输入集合为空指针。
    InputsNull,
    /// 当前游戏日或 tick 为负。
    CurrentTime,
    /// 输入集合包含空元素。
    InputNull,
    /// 输入标的为空指针。
    InputInstrumentNull,
    /// 输入标的规范化后为空。
    InputInstrumentBlank,
    /// 输入类别为空指针。
    KindNull,
    /// 输入价格非正。
    Price,
    /// 输入 day/tick 小于 `-1`。
    InputTime,
    /// 标记输入缺少有效 day/tick。
    MarkerTime,
    /// 线型输入错误携带 day/tick。
    LineTime,
    /// 输入来源为空指针。
    SourceNull,
    /// 输入来源规范化后为空。
    SourceBlank,
}

impl PriceChartOverlayProjectionErrorV1 {
    /// 返回跨 ABI 稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::InstrumentNull => "SXB-PRICE-CHART-PROJECTION-OVERLAY-INSTRUMENT-NULL",
            Self::InstrumentBlank => "SXB-PRICE-CHART-PROJECTION-OVERLAY-INSTRUMENT",
            Self::InputsNull => "SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUTS-NULL",
            Self::CurrentTime => "SXB-PRICE-CHART-PROJECTION-OVERLAY-TIME",
            Self::InputNull => "SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-NULL",
            Self::InputInstrumentNull => "SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-INSTRUMENT-NULL",
            Self::InputInstrumentBlank => "SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-INSTRUMENT",
            Self::KindNull => "SXB-PRICE-CHART-PROJECTION-OVERLAY-KIND-NULL",
            Self::Price => "SXB-PRICE-CHART-PROJECTION-OVERLAY-PRICE",
            Self::InputTime => "SXB-PRICE-CHART-PROJECTION-OVERLAY-INPUT-TIME",
            Self::MarkerTime => "SXB-PRICE-CHART-PROJECTION-OVERLAY-MARKER-TIME",
            Self::LineTime => "SXB-PRICE-CHART-PROJECTION-OVERLAY-LINE-TIME",
            Self::SourceNull => "SXB-PRICE-CHART-PROJECTION-OVERLAY-SOURCE-NULL",
            Self::SourceBlank => "SXB-PRICE-CHART-PROJECTION-OVERLAY-SOURCE",
        }
    }
}

/// 公开事件标记输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PriceChartEventMarkerInputV1 {
    /// 来源游戏日。
    pub source_day: i64,
    /// 已按来源权重缩放的压力变化基点。
    pub pressure_delta_bps: i64,
    /// 原始来源身份；`None` 表示协议空值。
    pub source_id: Option<String>,
}

/// 事件投影只需要蜡烛起止游戏日。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct PriceChartEventMarkerCandleV1 {
    /// 蜡烛起始游戏日。
    pub start_day_id: i64,
    /// 蜡烛结束游戏日。
    pub end_day_id: i64,
}

/// 同一蜡烛上的聚合事件标记。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PriceChartEventMarkerV1 {
    /// 可见蜡烛索引。
    pub candle_index: i32,
    /// 该桶首个事件的来源游戏日。
    pub source_day: i64,
    /// 聚合事件数量。
    pub count: i32,
    /// 饱和累加后的净压力。
    pub net_pressure_bps: i64,
    /// 该桶首个事件的规范化来源身份。
    pub source_id: String,
}

/// 事件标记投影错误。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum PriceChartEventMarkerErrorV1 {
    /// 蜡烛集合为空指针。
    CandlesNull,
    /// 输入集合为空指针。
    InputsNull,
    /// 输入集合包含空元素。
    InputNull,
    /// 来源游戏日为负。
    SourceDay,
    /// 来源身份为空指针。
    SourceNull,
    /// 来源身份规范化后为空。
    SourceBlank,
    /// 扫描范围内蜡烛为空指针。
    CandleNull,
}

impl PriceChartEventMarkerErrorV1 {
    /// 返回跨 ABI 稳定诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::CandlesNull => "SXB-PRICE-CHART-PROJECTION-MARKER-CANDLES-NULL",
            Self::InputsNull => "SXB-PRICE-CHART-PROJECTION-MARKER-INPUTS-NULL",
            Self::InputNull => "SXB-PRICE-CHART-PROJECTION-MARKER-INPUT-NULL",
            Self::SourceDay => "SXB-PRICE-CHART-PROJECTION-MARKER-DAY",
            Self::SourceNull => "SXB-PRICE-CHART-PROJECTION-MARKER-SOURCE-NULL",
            Self::SourceBlank => "SXB-PRICE-CHART-PROJECTION-MARKER-SOURCE",
            Self::CandleNull => "SXB-PRICE-CHART-PROJECTION-MARKER-CANDLE",
        }
    }
}

/// 过滤当前标的可见覆盖层并稳定排序。
#[allow(clippy::arithmetic_side_effects)] // 当前与标记 tick 均非负，差值不会越过 i64 范围。
pub fn project_price_chart_overlays(
    instrument_id: Option<&str>,
    current_day_id: i64,
    current_tick: i64,
    inputs: Option<&[Option<PriceChartOverlayInputV1>]>,
) -> Result<Vec<PriceChartOverlayV1>, PriceChartOverlayProjectionErrorV1> {
    let raw_instrument_id =
        instrument_id.ok_or(PriceChartOverlayProjectionErrorV1::InstrumentNull)?;
    if java_trim(raw_instrument_id).is_none() {
        return Err(PriceChartOverlayProjectionErrorV1::InstrumentBlank);
    }
    let inputs = inputs.ok_or(PriceChartOverlayProjectionErrorV1::InputsNull)?;
    if current_day_id < 0 || current_tick < 0 {
        return Err(PriceChartOverlayProjectionErrorV1::CurrentTime);
    }
    let mut result = Vec::new();
    for maybe_input in inputs {
        let input = maybe_input
            .as_ref()
            .ok_or(PriceChartOverlayProjectionErrorV1::InputNull)?;
        let input_instrument = input
            .instrument_id
            .as_deref()
            .and_then(java_trim)
            .filter(|value| !value.is_empty())
            .ok_or_else(|| {
                if input.instrument_id.is_none() {
                    PriceChartOverlayProjectionErrorV1::InputInstrumentNull
                } else {
                    PriceChartOverlayProjectionErrorV1::InputInstrumentBlank
                }
            })?;
        let kind = input
            .kind
            .ok_or(PriceChartOverlayProjectionErrorV1::KindNull)?;
        if input.price_raw <= 0 {
            return Err(PriceChartOverlayProjectionErrorV1::Price);
        }
        if input.day_id < -1 || input.tick < -1 {
            return Err(PriceChartOverlayProjectionErrorV1::InputTime);
        }
        if kind.marker() {
            if input.day_id < 0 || input.tick < 0 {
                return Err(PriceChartOverlayProjectionErrorV1::MarkerTime);
            }
        } else if input.day_id != -1 || input.tick != -1 {
            return Err(PriceChartOverlayProjectionErrorV1::LineTime);
        }
        let source_id = input
            .source_id
            .as_deref()
            .and_then(java_trim)
            .filter(|value| !value.is_empty())
            .ok_or_else(|| {
                if input.source_id.is_none() {
                    PriceChartOverlayProjectionErrorV1::SourceNull
                } else {
                    PriceChartOverlayProjectionErrorV1::SourceBlank
                }
            })?;
        if raw_instrument_id != input_instrument {
            continue;
        }
        if kind.marker()
            && (input.day_id > current_day_id
                || input.day_id == current_day_id && input.tick > current_tick)
        {
            continue;
        }
        let age_ticks = if kind.marker() {
            Some(current_tick - input.tick)
        } else {
            None
        };
        result.push(PriceChartOverlayV1 {
            kind,
            price_raw: input.price_raw,
            day_id: input.day_id,
            tick: input.tick,
            source_id,
            age_ticks,
        });
    }
    result.sort_by(compare_overlays);
    Ok(result)
}

/// 将事件按首个匹配的可见蜡烛桶聚合。
pub fn project_price_chart_event_markers(
    candles: Option<&[Option<PriceChartEventMarkerCandleV1>]>,
    inputs: Option<&[Option<PriceChartEventMarkerInputV1>]>,
) -> Result<Vec<PriceChartEventMarkerV1>, PriceChartEventMarkerErrorV1> {
    let candles = candles.ok_or(PriceChartEventMarkerErrorV1::CandlesNull)?;
    let inputs = inputs.ok_or(PriceChartEventMarkerErrorV1::InputsNull)?;
    if candles.is_empty() || inputs.is_empty() {
        return Ok(Vec::new());
    }
    let mut accumulators: Vec<Option<EventAccumulator>> =
        (0..candles.len()).map(|_| None).collect();
    for maybe_input in inputs {
        let input = maybe_input
            .as_ref()
            .ok_or(PriceChartEventMarkerErrorV1::InputNull)?;
        if input.source_day < 0 {
            return Err(PriceChartEventMarkerErrorV1::SourceDay);
        }
        let source_id = input
            .source_id
            .as_deref()
            .and_then(java_trim)
            .filter(|value| !value.is_empty())
            .ok_or_else(|| {
                if input.source_id.is_none() {
                    PriceChartEventMarkerErrorV1::SourceNull
                } else {
                    PriceChartEventMarkerErrorV1::SourceBlank
                }
            })?;
        let mut matched_index = None;
        for (index, maybe_candle) in candles.iter().enumerate() {
            let candle = maybe_candle.ok_or(PriceChartEventMarkerErrorV1::CandleNull)?;
            if input.source_day >= candle.start_day_id && input.source_day <= candle.end_day_id {
                matched_index = Some(index);
                break;
            }
        }
        let Some(index) = matched_index else {
            continue;
        };
        let accumulator = accumulators[index].get_or_insert_with(|| EventAccumulator {
            source_day: input.source_day,
            source_id: source_id.to_owned(),
            count: 0,
            net_pressure_bps: 0,
        });
        accumulator.count = accumulator.count.saturating_add(1);
        accumulator.net_pressure_bps = accumulator
            .net_pressure_bps
            .saturating_add(input.pressure_delta_bps);
    }
    Ok(accumulators
        .into_iter()
        .enumerate()
        .filter_map(|(index, accumulator)| {
            accumulator.map(|value| PriceChartEventMarkerV1 {
                candle_index: i32::try_from(index).unwrap_or(i32::MAX),
                source_day: value.source_day,
                count: value.count,
                net_pressure_bps: value.net_pressure_bps,
                source_id: value.source_id,
            })
        })
        .collect())
}

fn compare_overlays(left: &PriceChartOverlayV1, right: &PriceChartOverlayV1) -> std::cmp::Ordering {
    left.kind
        .ordinal()
        .cmp(&right.kind.ordinal())
        .then_with(|| {
            let left_day = if left.kind.marker() {
                left.day_id
            } else {
                i64::MAX
            };
            let right_day = if right.kind.marker() {
                right.day_id
            } else {
                i64::MAX
            };
            left_day.cmp(&right_day)
        })
        .then_with(|| {
            let left_tick = if left.kind.marker() {
                left.tick
            } else {
                i64::MAX
            };
            let right_tick = if right.kind.marker() {
                right.tick
            } else {
                i64::MAX
            };
            left_tick.cmp(&right_tick)
        })
        .then_with(|| left.price_raw.cmp(&right.price_raw))
        .then_with(|| compare_java_string(&left.source_id, &right.source_id))
}

fn compare_java_string(left: &str, right: &str) -> std::cmp::Ordering {
    left.encode_utf16().cmp(right.encode_utf16())
}

fn java_trim(value: &str) -> Option<String> {
    let trimmed = value.trim_matches(|character: char| character <= '\u{0020}');
    if trimmed.is_empty() {
        None
    } else {
        Some(trimmed.to_owned())
    }
}

struct EventAccumulator {
    source_day: i64,
    source_id: String,
    count: i32,
    net_pressure_bps: i64,
}

#[cfg(test)]
mod tests {
    use super::{
        project_price_chart_event_markers, project_price_chart_overlays,
        PriceChartEventMarkerCandleV1, PriceChartEventMarkerErrorV1, PriceChartEventMarkerInputV1,
        PriceChartOverlayInputV1, PriceChartOverlayKindV1, PriceChartOverlayProjectionErrorV1,
    };

    fn overlay(
        instrument: &str,
        kind: PriceChartOverlayKindV1,
        price: i64,
        day: i64,
        tick: i64,
        source: &str,
    ) -> Option<PriceChartOverlayInputV1> {
        Some(PriceChartOverlayInputV1 {
            instrument_id: Some(instrument.to_owned()),
            kind: Some(kind),
            price_raw: price,
            day_id: day,
            tick,
            source_id: Some(source.to_owned()),
        })
    }

    #[test]
    fn dot_overlay_is_a_stable_time_marker_after_risk_fill() {
        let inputs = [overlay(
            "eq.current",
            PriceChartOverlayKindV1::DoT,
            101,
            1,
            20,
            "fill-t",
        )];
        let overlays = project_price_chart_overlays(Some("eq.current"), 1, 20, Some(&inputs))
            .expect("dot overlay projection");
        assert_eq!(overlays.len(), 1);
        assert_eq!(overlays[0].kind, PriceChartOverlayKindV1::DoT);
        assert_eq!(overlays[0].kind.as_str(), "DO_T");
        assert!(overlays[0].kind.marker());
        assert!(overlays[0].kind.ordinal() > PriceChartOverlayKindV1::RiskFill.ordinal());
    }

    #[test]
    fn filters_other_instruments_and_stale_future_markers_with_trimmed_identity() {
        let inputs = [
            overlay(
                " eq.current ",
                PriceChartOverlayKindV1::CurrentPrice,
                100,
                -1,
                -1,
                "mark",
            ),
            overlay(
                "eq.other",
                PriceChartOverlayKindV1::LimitBuy,
                90,
                -1,
                -1,
                "other",
            ),
            overlay(
                "eq.current",
                PriceChartOverlayKindV1::BuyFill,
                95,
                10,
                99,
                "fill-new",
            ),
            overlay(
                "eq.current",
                PriceChartOverlayKindV1::SellFill,
                96,
                10,
                101,
                "fill-future",
            ),
            overlay(
                "eq.current",
                PriceChartOverlayKindV1::SellFill,
                96,
                9,
                99,
                "fill-old",
            ),
        ];
        let overlays = project_price_chart_overlays(Some("eq.current"), 10, 100, Some(&inputs))
            .expect("overlay projection");
        assert_eq!(overlays.len(), 3);
        assert_eq!(overlays[0].source_id, "mark");
        assert_eq!(overlays[1].source_id, "fill-new");
        assert_eq!(overlays[2].source_id, "fill-old");
        assert_eq!(overlays[1].age_ticks, Some(1));
        assert_eq!(overlays[2].age_ticks, Some(1));
        assert_eq!(overlays[0].age_ticks, None);
    }

    #[test]
    fn current_instrument_match_uses_raw_caller_value_after_blank_validation() {
        let inputs = [overlay(
            "eq.current",
            PriceChartOverlayKindV1::CurrentPrice,
            100,
            -1,
            -1,
            "mark",
        )];
        assert!(
            project_price_chart_overlays(Some(" eq.current "), 0, 0, Some(&inputs))
                .expect("raw current instrument")
                .is_empty()
        );
        assert_eq!(
            project_price_chart_overlays(Some("   "), 0, 0, Some(&inputs)),
            Err(PriceChartOverlayProjectionErrorV1::InstrumentBlank)
        );
    }

    #[test]
    fn overlay_sort_matches_kind_age_price_source_order_and_is_stable() {
        let inputs = [
            overlay(
                "eq.current",
                PriceChartOverlayKindV1::BuyFill,
                101,
                1,
                20,
                "b",
            ),
            overlay(
                "eq.current",
                PriceChartOverlayKindV1::BuyFill,
                100,
                1,
                19,
                "a",
            ),
            overlay(
                "eq.current",
                PriceChartOverlayKindV1::LimitSell,
                120,
                -1,
                -1,
                "sell",
            ),
            overlay(
                "eq.current",
                PriceChartOverlayKindV1::LimitBuy,
                90,
                -1,
                -1,
                "buy",
            ),
            overlay(
                "eq.current",
                PriceChartOverlayKindV1::CurrentPrice,
                105,
                -1,
                -1,
                "mark",
            ),
            overlay(
                "eq.current",
                PriceChartOverlayKindV1::CurrentPrice,
                105,
                -1,
                -1,
                "mark",
            ),
        ];
        let overlays = project_price_chart_overlays(Some("eq.current"), 1, 20, Some(&inputs))
            .expect("overlay projection");
        assert_eq!(
            overlays
                .iter()
                .map(|value| value.source_id.as_str())
                .collect::<Vec<_>>(),
            ["mark", "mark", "buy", "sell", "a", "b"]
        );
    }

    #[test]
    fn overlay_invalid_and_null_inputs_fail_closed() {
        assert_eq!(
            project_price_chart_overlays(None, 0, 0, Some(&[])),
            Err(PriceChartOverlayProjectionErrorV1::InstrumentNull)
        );
        assert_eq!(
            project_price_chart_overlays(Some("  "), 0, 0, Some(&[])),
            Err(PriceChartOverlayProjectionErrorV1::InstrumentBlank)
        );
        assert_eq!(
            project_price_chart_overlays(Some("eq"), 0, 0, None),
            Err(PriceChartOverlayProjectionErrorV1::InputsNull)
        );
        assert_eq!(
            project_price_chart_overlays(Some("eq"), -1, 0, Some(&[])),
            Err(PriceChartOverlayProjectionErrorV1::CurrentTime)
        );
        assert_eq!(
            project_price_chart_overlays(Some("eq"), 1, 1, Some(&[None])),
            Err(PriceChartOverlayProjectionErrorV1::InputNull)
        );
        let bad_line = [overlay(
            "eq",
            PriceChartOverlayKindV1::LimitBuy,
            100,
            1,
            1,
            "bad",
        )];
        assert_eq!(
            project_price_chart_overlays(Some("eq"), 1, 1, Some(&bad_line)),
            Err(PriceChartOverlayProjectionErrorV1::LineTime)
        );
    }

    #[test]
    fn events_aggregate_into_first_matching_candle_with_saturation() {
        let candles = [
            Some(PriceChartEventMarkerCandleV1 {
                start_day_id: 10,
                end_day_id: 10,
            }),
            Some(PriceChartEventMarkerCandleV1 {
                start_day_id: 11,
                end_day_id: 11,
            }),
            Some(PriceChartEventMarkerCandleV1 {
                start_day_id: 11,
                end_day_id: 12,
            }),
        ];
        let inputs = [
            Some(PriceChartEventMarkerInputV1 {
                source_day: 10,
                pressure_delta_bps: 20,
                source_id: Some("news-a".to_owned()),
            }),
            Some(PriceChartEventMarkerInputV1 {
                source_day: 11,
                pressure_delta_bps: -5,
                source_id: Some("news-b".to_owned()),
            }),
            Some(PriceChartEventMarkerInputV1 {
                source_day: 11,
                pressure_delta_bps: 15,
                source_id: Some("news-c".to_owned()),
            }),
            Some(PriceChartEventMarkerInputV1 {
                source_day: 99,
                pressure_delta_bps: 100,
                source_id: Some("outside".to_owned()),
            }),
        ];
        let markers =
            project_price_chart_event_markers(Some(&candles), Some(&inputs)).expect("markers");
        assert_eq!(markers.len(), 2);
        assert_eq!((markers[0].candle_index, markers[0].count), (0, 1));
        assert_eq!(markers[0].net_pressure_bps, 20);
        assert_eq!((markers[1].candle_index, markers[1].count), (1, 2));
        assert_eq!(markers[1].net_pressure_bps, 10);
        assert_eq!(markers[1].source_id, "news-b");

        let saturated = [
            Some(PriceChartEventMarkerInputV1 {
                source_day: 10,
                pressure_delta_bps: i64::MAX,
                source_id: Some("max".to_owned()),
            }),
            Some(PriceChartEventMarkerInputV1 {
                source_day: 10,
                pressure_delta_bps: 1,
                source_id: Some("more".to_owned()),
            }),
        ];
        let markers = project_price_chart_event_markers(Some(&candles[..1]), Some(&saturated))
            .expect("saturated markers");
        assert_eq!(markers[0].count, 2);
        assert_eq!(markers[0].net_pressure_bps, i64::MAX);
        assert_eq!(markers[0].source_id, "max");
    }

    #[test]
    fn event_early_empty_returns_and_errors_match_order() {
        assert_eq!(
            project_price_chart_event_markers(None, Some(&[])),
            Err(PriceChartEventMarkerErrorV1::CandlesNull)
        );
        assert_eq!(
            project_price_chart_event_markers(Some(&[]), None),
            Err(PriceChartEventMarkerErrorV1::InputsNull)
        );
        assert_eq!(
            project_price_chart_event_markers(Some(&[None]), Some(&[])),
            Ok(Vec::new())
        );
        assert_eq!(
            project_price_chart_event_markers(Some(&[None]), Some(&[None]),),
            Err(PriceChartEventMarkerErrorV1::InputNull)
        );
        let input = [Some(PriceChartEventMarkerInputV1 {
            source_day: 10,
            pressure_delta_bps: 1,
            source_id: Some("news".to_owned()),
        })];
        assert_eq!(
            project_price_chart_event_markers(Some(&[None]), Some(&input)),
            Err(PriceChartEventMarkerErrorV1::CandleNull)
        );
    }
}
