//! SXB-RUST-FILE-HEADER:BEGIN
//! 文件：rust/crates/sxb-abi/src/live_runtime_price_chart_calculations.rs
//! Crate：sxb-abi
//!
//! 职责：
//!   提供无状态 ABI135 入口，严格解析图表移动平均、MACD、KDJ、价格轴整档刻度与轴模型请求，
//!   调用 `sxb-application` 的纯值算法，并返回闭合的 camelCase 结果。
//!
//! 边界与不变量：
//!   只接受 handle 0；不读取或修改 live handle、游戏 API、文件或持久化状态。字段使用精确
//!   camelCase，缺失、重复、未知字段、非法类型与空枚举全部拒绝；可空数组元素必须显式写出
//!   `null`；右轴比例以 `ratioBits` 返回 IEEE-754 f32 位模式，避免十进制文本精度漂移。
//!
//! 失败语义：
//!   协议或领域失败返回 `INVALID_INPUT` 与稳定诊断码且 `result` 为 null；任何失败都不返回
//!   半截序列。单次请求字节数只受传输边界约束，不设数组或业务结果容量上限。
//!
//! 最近修改：2026-12-22
//! SXB-RUST-FILE-HEADER:END

use serde::{Deserialize, Serialize};
use sxb_application::{
    calculate_price_chart_axis_ticks, calculate_price_chart_kdj, calculate_price_chart_macd,
    calculate_price_chart_moving_average, price_chart_nice_step, project_price_chart_axis_model,
    PriceChartAxisModelCandleV1, PriceChartMacdSeriesV1,
};

const SCHEMA_VERSION: u32 = 1;
#[cfg(test)]
const REQUEST_DIAGNOSTIC: &str = "SXB-PRICE-CHART-REQUEST";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-PRICE-CHART-CAPACITY";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-PRICE-CHART-SERIALIZE";

#[derive(Debug, Deserialize)]
#[serde(
    tag = "operation",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase",
    deny_unknown_fields
)]
enum Request {
    MovingAverage {
        values: Vec<Option<i64>>,
        period: i32,
    },
    Macd {
        closes: Vec<Option<i64>>,
    },
    Kdj {
        closes: Vec<Option<i64>>,
    },
    AxisNiceStep {
        minimum_raw: i64,
        maximum_raw: i64,
        maximum_ticks: i32,
    },
    AxisTicks {
        minimum_raw: i64,
        maximum_raw: i64,
        maximum_ticks: i32,
    },
    AxisModel {
        candles: Vec<Option<AxisCandleRequest>>,
        start_index: i32,
        end_exclusive: i32,
        maximum_ticks: i32,
    },
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct AxisCandleRequest {
    day_id: i64,
    tick: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    operation: Option<&'static str>,
    diagnostic_code: Option<&'static str>,
    result: Option<ResultView>,
}

impl Response {
    fn invalid(operation: Option<&'static str>, diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            operation,
            diagnostic_code: Some(diagnostic_code),
            result: None,
        }
    }

    fn calculated(operation: &'static str, result: ResultView) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "CALCULATED",
            operation: Some(operation),
            diagnostic_code: None,
            result: Some(result),
        }
    }
}

#[derive(Serialize)]
#[serde(
    tag = "kind",
    rename_all = "SCREAMING_SNAKE_CASE",
    rename_all_fields = "camelCase"
)]
enum ResultView {
    MovingAverage {
        values: Vec<Option<i64>>,
    },
    Macd {
        dif: Vec<Option<i64>>,
        dea: Vec<Option<i64>>,
        histogram: Vec<Option<i64>>,
    },
    Kdj {
        k: Vec<Option<i64>>,
        d: Vec<Option<i64>>,
        j: Vec<Option<i64>>,
    },
    AxisNiceStep {
        step_raw: i64,
    },
    AxisTicks {
        ticks: Vec<AxisTickView>,
    },
    AxisModel {
        ticks: Vec<AxisModelTickView>,
    },
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AxisTickView {
    price_raw: i64,
    ratio_bits: u32,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AxisModelTickView {
    candle_index: i32,
    day_id: i64,
    tick: i64,
}

/// 执行一次无状态图表核心计算并返回严格 JSON。
fn calculate_typed(request: Request) -> Response {
    let serialize = |value: Response| value;
    let response = match request {
        Request::MovingAverage { values, period } => {
            match calculate_price_chart_moving_average(&values, period) {
                Ok(values) => {
                    Response::calculated("MOVING_AVERAGE", ResultView::MovingAverage { values })
                }
                Err(error) => Response::invalid(Some("MOVING_AVERAGE"), error.diagnostic_code()),
            }
        }
        Request::Macd { closes } => match calculate_price_chart_macd(&closes) {
            Ok(series) => Response::calculated("MACD", macd_view(series)),
            Err(error) => Response::invalid(Some("MACD"), error.diagnostic_code()),
        },
        Request::Kdj { closes } => match calculate_price_chart_kdj(&closes) {
            Ok(series) => Response::calculated(
                "KDJ",
                ResultView::Kdj {
                    k: series.k,
                    d: series.d,
                    j: series.j,
                },
            ),
            Err(error) => Response::invalid(Some("KDJ"), error.diagnostic_code()),
        },
        Request::AxisNiceStep {
            minimum_raw,
            maximum_raw,
            maximum_ticks,
        } => match price_chart_nice_step(minimum_raw, maximum_raw, maximum_ticks) {
            Ok(step_raw) => {
                Response::calculated("AXIS_NICE_STEP", ResultView::AxisNiceStep { step_raw })
            }
            Err(error) => Response::invalid(Some("AXIS_NICE_STEP"), error.diagnostic_code()),
        },
        Request::AxisTicks {
            minimum_raw,
            maximum_raw,
            maximum_ticks,
        } => match calculate_price_chart_axis_ticks(minimum_raw, maximum_raw, maximum_ticks) {
            Ok(ticks) => Response::calculated(
                "AXIS_TICKS",
                ResultView::AxisTicks {
                    ticks: ticks
                        .into_iter()
                        .map(|tick| AxisTickView {
                            price_raw: tick.price_raw,
                            ratio_bits: tick.ratio.to_bits(),
                        })
                        .collect(),
                },
            ),
            Err(error) => Response::invalid(Some("AXIS_TICKS"), error.diagnostic_code()),
        },
        Request::AxisModel {
            candles,
            start_index,
            end_exclusive,
            maximum_ticks,
        } => {
            let candles = candles
                .into_iter()
                .map(|candle| {
                    candle.map(|candle| PriceChartAxisModelCandleV1 {
                        day_id: candle.day_id,
                        tick: candle.tick,
                    })
                })
                .collect::<Vec<_>>();
            match project_price_chart_axis_model(
                &candles,
                start_index,
                end_exclusive,
                maximum_ticks,
            ) {
                Ok(ticks) => Response::calculated(
                    "AXIS_MODEL",
                    ResultView::AxisModel {
                        ticks: ticks
                            .into_iter()
                            .map(|tick| AxisModelTickView {
                                candle_index: tick.candle_index,
                                day_id: tick.day_id,
                                tick: tick.tick,
                            })
                            .collect(),
                    },
                ),
                Err(error) => Response::invalid(Some("AXIS_MODEL"), error.diagnostic_code()),
            }
        }
    };
    serialize(response)
}

#[cfg(test)]
pub(crate) fn calculate_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(None, CAPACITY_DIAGNOSTIC));
    }
    let request: Request = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(None, REQUEST_DIAGNOSTIC)),
    };
    let response = match request {
        Request::MovingAverage { values, period } => {
            match calculate_price_chart_moving_average(&values, period) {
                Ok(values) => {
                    Response::calculated("MOVING_AVERAGE", ResultView::MovingAverage { values })
                }
                Err(error) => Response::invalid(Some("MOVING_AVERAGE"), error.diagnostic_code()),
            }
        }
        Request::Macd { closes } => match calculate_price_chart_macd(&closes) {
            Ok(series) => Response::calculated("MACD", macd_view(series)),
            Err(error) => Response::invalid(Some("MACD"), error.diagnostic_code()),
        },
        Request::Kdj { closes } => match calculate_price_chart_kdj(&closes) {
            Ok(series) => Response::calculated(
                "KDJ",
                ResultView::Kdj {
                    k: series.k,
                    d: series.d,
                    j: series.j,
                },
            ),
            Err(error) => Response::invalid(Some("KDJ"), error.diagnostic_code()),
        },
        Request::AxisNiceStep {
            minimum_raw,
            maximum_raw,
            maximum_ticks,
        } => match price_chart_nice_step(minimum_raw, maximum_raw, maximum_ticks) {
            Ok(step_raw) => {
                Response::calculated("AXIS_NICE_STEP", ResultView::AxisNiceStep { step_raw })
            }
            Err(error) => Response::invalid(Some("AXIS_NICE_STEP"), error.diagnostic_code()),
        },
        Request::AxisTicks {
            minimum_raw,
            maximum_raw,
            maximum_ticks,
        } => match calculate_price_chart_axis_ticks(minimum_raw, maximum_raw, maximum_ticks) {
            Ok(ticks) => Response::calculated(
                "AXIS_TICKS",
                ResultView::AxisTicks {
                    ticks: ticks
                        .into_iter()
                        .map(|tick| AxisTickView {
                            price_raw: tick.price_raw,
                            ratio_bits: tick.ratio.to_bits(),
                        })
                        .collect(),
                },
            ),
            Err(error) => Response::invalid(Some("AXIS_TICKS"), error.diagnostic_code()),
        },
        Request::AxisModel {
            candles,
            start_index,
            end_exclusive,
            maximum_ticks,
        } => {
            let candles = candles
                .into_iter()
                .map(|candle| {
                    candle.map(|candle| PriceChartAxisModelCandleV1 {
                        day_id: candle.day_id,
                        tick: candle.tick,
                    })
                })
                .collect::<Vec<_>>();
            match project_price_chart_axis_model(
                &candles,
                start_index,
                end_exclusive,
                maximum_ticks,
            ) {
                Ok(ticks) => Response::calculated(
                    "AXIS_MODEL",
                    ResultView::AxisModel {
                        ticks: ticks
                            .into_iter()
                            .map(|tick| AxisModelTickView {
                                candle_index: tick.candle_index,
                                day_id: tick.day_id,
                                tick: tick.tick,
                            })
                            .collect(),
                    },
                ),
                Err(error) => Response::invalid(Some("AXIS_MODEL"), error.diagnostic_code()),
            }
        }
    };
    serialize(response)
}

fn macd_view(series: PriceChartMacdSeriesV1) -> ResultView {
    ResultView::Macd {
        dif: series.dif,
        dea: series.dea,
        histogram: series.histogram,
    }
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"operation\":null,\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\",\"result\":null}}"
        )
    })
}

// @sxb-wire-bindings-begin live_runtime_price_chart_calculations.rs
#[path = "wire_generated/live_runtime_price_chart_calculations.rs"]
mod _sxb_wire_generated_live_runtime_price_chart_calculations;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_price_chart_calculations::*;
// @sxb-wire-bindings-end live_runtime_price_chart_calculations.rs

#[cfg(test)]
mod tests {
    use super::calculate_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).unwrap_or(Value::Null)
    }

    fn increasing(count: usize) -> String {
        (1..=count)
            .map(|index| (index * 100).to_string())
            .collect::<Vec<_>>()
            .join(",")
    }

    #[test]
    fn moving_average_and_nice_step_return_closed_results() {
        let moving = parse(&calculate_json(
            r#"{"operation":"MOVING_AVERAGE","values":[10,20,30,40],"period":3}"#,
        ));
        assert_eq!(moving["schemaVersion"], 1);
        assert_eq!(moving["status"], "CALCULATED");
        assert_eq!(moving["operation"], "MOVING_AVERAGE");
        assert!(moving["diagnosticCode"].is_null());
        assert_eq!(
            moving["result"],
            serde_json::json!({
                "kind": "MOVING_AVERAGE",
                "values": [null, null, 20, 30]
            })
        );

        let step = parse(&calculate_json(
            r#"{"operation":"AXIS_NICE_STEP","minimumRaw":550000,"maximumRaw":1260000,"maximumTicks":5}"#,
        ));
        assert_eq!(step["status"], "CALCULATED");
        assert_eq!(step["operation"], "AXIS_NICE_STEP");
        assert_eq!(
            step["result"],
            serde_json::json!({"kind": "AXIS_NICE_STEP", "stepRaw": 200000})
        );
    }

    #[test]
    fn macd_and_kdj_preserve_frozen_vectors_and_exact_null_slots() {
        let macd = parse(&calculate_json(&format!(
            r#"{{"operation":"MACD","closes":[{}]}}"#,
            increasing(40)
        )));
        assert_eq!(macd["status"], "CALCULATED");
        assert_eq!(macd["result"]["kind"], "MACD");
        let dif = macd["result"]["dif"].as_array().expect("dif");
        assert_eq!(dif.len(), 40);
        assert!(dif[..25].iter().all(Value::is_null));
        assert_eq!(dif[25], 528);
        assert_eq!(dif[39], 644);
        assert_eq!(macd["result"]["dea"][25], 459);
        assert_eq!(macd["result"]["histogram"][25], 138);
        assert_eq!(macd["result"]["histogram"][39], 60);

        let kdj = parse(&calculate_json(&format!(
            r#"{{"operation":"KDJ","closes":[{}]}}"#,
            increasing(20)
        )));
        assert_eq!(kdj["status"], "CALCULATED");
        assert_eq!(kdj["result"]["kind"], "KDJ");
        assert!(kdj["result"]["k"][7].is_null());
        assert_eq!(kdj["result"]["k"][8], 6666);
        assert_eq!(kdj["result"]["d"][19], 9805);
        assert_eq!(kdj["result"]["j"][19], 10270);
    }

    #[test]
    fn axis_ticks_emit_f32_bits_and_axis_model_preserves_selected_null_semantics() {
        let ticks = parse(&calculate_json(
            r#"{"operation":"AXIS_TICKS","minimumRaw":550000,"maximumRaw":1260000,"maximumTicks":5}"#,
        ));
        assert_eq!(ticks["status"], "CALCULATED");
        assert_eq!(ticks["result"]["kind"], "AXIS_TICKS");
        assert_eq!(ticks["result"]["ticks"].as_array().map(Vec::len), Some(4));
        assert_eq!(
            ticks["result"]["ticks"][0],
            serde_json::json!({"priceRaw": 600000, "ratioBits": 1_032_862_129_u32})
        );

        let model = parse(&calculate_json(
            r#"{"operation":"AXIS_MODEL","candles":[{"dayId":7202,"tick":2},{"dayId":7204,"tick":1},{"dayId":7206,"tick":0}],"startIndex":0,"endExclusive":3,"maximumTicks":3}"#,
        ));
        assert_eq!(model["status"], "CALCULATED");
        assert_eq!(model["result"]["kind"], "AXIS_MODEL");
        assert_eq!(
            model["result"]["ticks"][0],
            serde_json::json!({"candleIndex": 0, "dayId": 7202, "tick": 2})
        );
        assert_eq!(
            model["result"]["ticks"][2],
            serde_json::json!({"candleIndex": 2, "dayId": 7206, "tick": 0})
        );

        let skipped = parse(&calculate_json(
            r#"{"operation":"AXIS_MODEL","candles":[null,{"dayId":7202,"tick":2}],"startIndex":1,"endExclusive":2,"maximumTicks":1}"#,
        ));
        assert_eq!(skipped["status"], "CALCULATED");
        assert_eq!(skipped["result"]["ticks"][0]["candleIndex"], 1);

        let selected_null = parse(&calculate_json(
            r#"{"operation":"AXIS_MODEL","candles":[null,{"dayId":7202,"tick":2}],"startIndex":0,"endExclusive":2,"maximumTicks":2}"#,
        ));
        assert_eq!(selected_null["status"], "INVALID_INPUT");
        assert_eq!(
            selected_null["diagnosticCode"],
            "SXB-PRICE-CHART-AXIS-MODEL-CANDLE"
        );
    }

    #[test]
    fn malformed_duplicate_missing_and_unknown_fields_fail_closed() {
        for request in [
            r#"{"operation":"MOVING_AVERAGE","values":[1,2],"period":2,"extra":true}"#,
            r#"{"operation":"MOVING_AVERAGE","values":[1,2],"period":2,"period":2}"#,
            r#"{"operation":"MOVING_AVERAGE","values":[1,2]}"#,
            r#"{"operation":"MOVING_AVERAGE","values":[1,"2"],"period":2}"#,
            r#"{"operation":"AXIS_MODEL","candles":[{"dayId":1,"tick":0,"extra":0}],"startIndex":0,"endExclusive":1,"maximumTicks":1}"#,
            r#"{"operation":"UNKNOWN"}"#,
            "{",
        ] {
            let response = parse(&calculate_json(request));
            assert_eq!(response["status"], "INVALID_INPUT", "{request}");
            assert_eq!(
                response["diagnosticCode"], "SXB-PRICE-CHART-REQUEST",
                "{request}"
            );
            assert!(response["result"].is_null(), "{request}");
        }
    }

    #[test]
    fn domain_failures_return_stable_diagnostics_and_no_partial_result() {
        let cases = [
            (
                r#"{"operation":"MOVING_AVERAGE","values":[1,null],"period":2}"#,
                "SXB-PRICE-CHART-MA-VALUE-NULL",
            ),
            (
                r#"{"operation":"MOVING_AVERAGE","values":[1,-1],"period":2}"#,
                "SXB-PRICE-CHART-MA-VALUE",
            ),
            (
                r#"{"operation":"MOVING_AVERAGE","values":[9223372036854775807,1,0],"period":2}"#,
                "SXB-PRICE-CHART-MA-OVERFLOW",
            ),
            (
                r#"{"operation":"MOVING_AVERAGE","values":[1],"period":0}"#,
                "SXB-PRICE-CHART-MA-PERIOD",
            ),
            (
                r#"{"operation":"MACD","closes":[10,0]}"#,
                "SXB-PRICE-CHART-CLOSE-RANGE",
            ),
            (
                r#"{"operation":"KDJ","closes":[10,null]}"#,
                "SXB-PRICE-CHART-CLOSE-NULL",
            ),
            (
                r#"{"operation":"AXIS_TICKS","minimumRaw":0,"maximumRaw":10,"maximumTicks":5}"#,
                "SXB-PRICE-CHART-AXIS-RANGE",
            ),
            (
                r#"{"operation":"AXIS_NICE_STEP","minimumRaw":1,"maximumRaw":2,"maximumTicks":0}"#,
                "SXB-PRICE-CHART-AXIS-MAX-TICKS",
            ),
            (
                r#"{"operation":"AXIS_MODEL","candles":[],"startIndex":0,"endExclusive":1,"maximumTicks":0}"#,
                "SXB-PRICE-CHART-AXIS-MODEL-MAX-TICKS",
            ),
            (
                r#"{"operation":"AXIS_MODEL","candles":[],"startIndex":0,"endExclusive":1,"maximumTicks":1}"#,
                "SXB-PRICE-CHART-AXIS-MODEL-WINDOW",
            ),
        ];
        for (request, diagnostic) in cases {
            let response = parse(&calculate_json(request));
            assert_eq!(response["status"], "INVALID_INPUT", "{request}");
            assert_eq!(response["diagnosticCode"], diagnostic, "{request}");
            assert!(response["result"].is_null(), "{request}");
        }
    }
}
