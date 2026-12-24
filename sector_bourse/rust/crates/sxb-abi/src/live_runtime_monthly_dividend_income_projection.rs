//! 月度模拟股息投影的只读 ABI。
//!
//! 职责：严格解析净持仓、收盘价和收益率，调用 `sxb-application` 单源投影。
//! 边界：不读取 live handle、现金、账本、月报或存档。

use serde::{Deserialize, Serialize};
use sxb_application::{
    default_monthly_dividend_income_projection, project_monthly_dividend_income,
    MonthlyDividendIncomeProjectionV1, MonthlyDividendMarkInputV1, MonthlyDividendPositionInputV1,
};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct DividendRequest {
    signed_units: Vec<PositionRequest>,
    clean_marks: Vec<MarkRequest>,
    monthly_yield_ppm: Option<i64>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PositionRequest {
    instrument_id: String,
    signed_units: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarkRequest {
    instrument_id: String,
    price_raw: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DividendResult {
    schema_version: u32,
    status: &'static str,
    policy_version: Option<String>,
    monthly_yield_ppm: Option<i64>,
    lines: Vec<LineResult>,
    total_income_minor_units: Option<i64>,
    total_upkeep_minor_units: Option<i64>,
    net_minor_units: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct LineResult {
    instrument_id: String,
    signed_units: i64,
    clean_mark_raw: i64,
    amount_minor_units: i64,
    payable: bool,
}

impl DividendResult {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            policy_version: None,
            monthly_yield_ppm: None,
            lines: Vec::new(),
            total_income_minor_units: None,
            total_upkeep_minor_units: None,
            net_minor_units: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_typed(request: DividendRequest) -> DividendResult {
    let serialize = |value: DividendResult| value;
    let positions = request
        .signed_units
        .into_iter()
        .map(|position| MonthlyDividendPositionInputV1 {
            instrument_id: position.instrument_id,
            signed_units: position.signed_units,
        })
        .collect::<Vec<_>>();
    let marks = request
        .clean_marks
        .into_iter()
        .map(|mark| MonthlyDividendMarkInputV1 {
            instrument_id: mark.instrument_id,
            price_raw: mark.price_raw,
        })
        .collect::<Vec<_>>();
    let projection = match request.monthly_yield_ppm {
        Some(monthly_yield_ppm) => {
            project_monthly_dividend_income(&positions, &marks, monthly_yield_ppm)
        }
        None => default_monthly_dividend_income_projection(&positions, &marks),
    };
    match projection {
        Ok(projection) => serialize(project_result(projection)),
        Err(error) => serialize(DividendResult::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(DividendResult::invalid("SXB-DIVIDEND-INCOME-CAPACITY"));
    }
    let request: DividendRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(DividendResult::invalid("SXB-DIVIDEND-INCOME-REQUEST")),
    };
    let positions = request
        .signed_units
        .into_iter()
        .map(|position| MonthlyDividendPositionInputV1 {
            instrument_id: position.instrument_id,
            signed_units: position.signed_units,
        })
        .collect::<Vec<_>>();
    let marks = request
        .clean_marks
        .into_iter()
        .map(|mark| MonthlyDividendMarkInputV1 {
            instrument_id: mark.instrument_id,
            price_raw: mark.price_raw,
        })
        .collect::<Vec<_>>();
    let projection = match request.monthly_yield_ppm {
        Some(monthly_yield_ppm) => {
            project_monthly_dividend_income(&positions, &marks, monthly_yield_ppm)
        }
        None => default_monthly_dividend_income_projection(&positions, &marks),
    };
    match projection {
        Ok(projection) => serialize(project_result(projection)),
        Err(error) => serialize(DividendResult::invalid(error.diagnostic_code())),
    }
}

fn project_result(projection: MonthlyDividendIncomeProjectionV1) -> DividendResult {
    DividendResult {
        schema_version: SCHEMA_VERSION,
        status: "PROJECTED",
        policy_version: Some(projection.policy_version),
        monthly_yield_ppm: Some(projection.monthly_yield_ppm),
        lines: projection
            .lines
            .into_iter()
            .map(|line| LineResult {
                instrument_id: line.instrument_id,
                signed_units: line.signed_units,
                clean_mark_raw: line.clean_mark_raw,
                amount_minor_units: line.amount_minor_units,
                payable: line.payable,
            })
            .collect(),
        total_income_minor_units: Some(projection.total_income_minor_units),
        total_upkeep_minor_units: Some(projection.total_upkeep_minor_units),
        net_minor_units: Some(projection.net_minor_units),
        diagnostic_code: None,
    }
}

#[cfg(test)]
fn serialize(result: DividendResult) -> String {
    serde_json::to_string(&result).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"policyVersion\":null,\"monthlyYieldPpm\":null,\"lines\":[],\"totalIncomeMinorUnits\":null,\"totalUpkeepMinorUnits\":null,\"netMinorUnits\":null,\"diagnosticCode\":\"SXB-DIVIDEND-INCOME-SERIALIZE\"}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_monthly_dividend_income_projection.rs
#[path = "wire_generated/live_runtime_monthly_dividend_income_projection.rs"]
mod _sxb_wire_generated_live_runtime_monthly_dividend_income_projection;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_monthly_dividend_income_projection::*;
// @sxb-wire-bindings-end live_runtime_monthly_dividend_income_projection.rs

#[cfg(test)]
mod tests {
    use super::project_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_long_short_and_skipped_zero_positions() {
        let result = parse(&project_json(
            r#"{"signedUnits":[{"instrumentId":"eq.short","signedUnits":-2500},{"instrumentId":"eq.long","signedUnits":10000},{"instrumentId":"eq.zero","signedUnits":0}],"cleanMarks":[{"instrumentId":"eq.long","priceRaw":10000000},{"instrumentId":"eq.short","priceRaw":8000000}],"monthlyYieldPpm":1000}"#,
        ));
        assert_eq!(result["status"], "PROJECTED");
        assert_eq!(result["policyVersion"], "monthly-dividend-value-yield-v1");
        assert_eq!(result["totalIncomeMinorUnits"], 100_000_000);
        assert_eq!(result["totalUpkeepMinorUnits"], 20_000_000);
        assert_eq!(result["netMinorUnits"], 80_000_000);
        assert_eq!(result["lines"][0]["instrumentId"], "eq.long");
        assert_eq!(result["lines"][1]["payable"], true);

        let defaulted = parse(&project_json(
            r#"{"signedUnits":[{"instrumentId":"eq.a","signedUnits":10000}],"cleanMarks":[{"instrumentId":"eq.a","priceRaw":10000000}],"monthlyYieldPpm":null}"#,
        ));
        assert_eq!(defaulted["monthlyYieldPpm"], 1_000);
        assert_eq!(defaulted["totalIncomeMinorUnits"], 100_000_000);
    }

    #[test]
    fn missing_mark_invalid_yield_and_extra_fields_fail_closed() {
        let missing = parse(&project_json(
            r#"{"signedUnits":[{"instrumentId":"eq.a","signedUnits":10}],"cleanMarks":[],"monthlyYieldPpm":1000}"#,
        ));
        assert_eq!(
            missing["diagnosticCode"],
            "SXB-DIVIDEND-INCOME-MARK-MISSING"
        );

        let invalid = parse(&project_json(
            r#"{"signedUnits":[],"cleanMarks":[],"monthlyYieldPpm":0}"#,
        ));
        assert_eq!(invalid["diagnosticCode"], "SXB-DIVIDEND-INCOME-YIELD");

        let extra = parse(&project_json(
            r#"{"signedUnits":[],"cleanMarks":[],"monthlyYieldPpm":1000,"extra":true}"#,
        ));
        assert_eq!(extra["diagnosticCode"], "SXB-DIVIDEND-INCOME-REQUEST");
    }
}
