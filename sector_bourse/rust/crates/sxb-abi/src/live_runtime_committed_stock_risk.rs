//! 已提交股票风险投影的无状态 ABI。
//!
//! 职责：严格解析账户现金、持仓批次、市场状态与风险策略，调用 `sxb-application` 生成闭合风险结果。
//! 边界：不读取文件、运行时句柄、游戏 API 或存档，也不修改任何账本、订单、持仓或市场状态。

use std::collections::BTreeSet;

use serde::{Deserialize, Serialize};
use sxb_application::{
    evaluate_committed_stock_risk, CommittedStockRiskLotV1, CommittedStockRiskMarketV1,
};
use sxb_market::{InstrumentAvailability, InstrumentStatus};
use sxb_risk::{
    StockRiskError, StockRiskErrorCode, StockRiskPolicyV1, StockRiskResultV1, StockRiskSnapshotV1,
};
use sxb_types::{Money, Price, RatePpm};

const SCHEMA_VERSION: u32 = 1;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct EvaluationRequest {
    account_id: String,
    cash_free_minor_units: i64,
    order_reserved_minor_units: i64,
    lots: Vec<LotRequest>,
    markets: Vec<MarketRequest>,
    policy: PolicyRequest,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct LotRequest {
    instrument_id: String,
    signed_units: i64,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct MarketRequest {
    instrument_id: String,
    instrument_status: String,
    availability: String,
    bid_raw: i64,
    tick: i64,
    snapshot_hash: String,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PolicyRequest {
    policy_id: String,
    initial_margin_rate_ppm: i64,
    maintenance_margin_rate_ppm: i64,
    warning_margin_rate_ppm: i64,
    liquidation_margin_rate_ppm: i64,
    liquidation_target_margin_rate_ppm: i64,
    maximum_mark_age_ticks: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct EvaluationResponse {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    reason_code: Option<&'static str>,
    account_id: Option<String>,
    risk_policy_id: Option<String>,
    risk_policy_hash: Option<String>,
    snapshot: Option<RiskSnapshotView>,
}

impl EvaluationResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            reason_code: None,
            account_id: None,
            risk_policy_id: None,
            risk_policy_hash: None,
            snapshot: None,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RiskSnapshotView {
    risk_status: &'static str,
    as_of_tick: i64,
    cash_minor_units: i64,
    cash_free_minor_units: i64,
    cash_reserved_order_minor_units: i64,
    cash_restricted_short_minor_units: i64,
    cash_settlement_holdback_minor_units: i64,
    cash_payable_reserve_minor_units: i64,
    loan_minor_units: i64,
    debt_minor_units: i64,
    payable_minor_units: i64,
    long_risk_value_minor_units: i64,
    short_risk_value_minor_units: i64,
    gross_exposure_minor_units: i64,
    net_exposure_minor_units: i64,
    margin_equity_minor_units: i64,
    initial_margin_minor_units: i64,
    maintenance_margin_minor_units: i64,
    warning_margin_minor_units: i64,
    liquidation_margin_minor_units: i64,
    explicit_margin_amounts: bool,
    reserved_margin_capacity_minor_units: i64,
    available_margin_minor_units: i64,
    risk_buffer_minor_units: i64,
    margin_ratio_ppm: Option<i64>,
    can_open_risk: bool,
    requires_liquidation: bool,
    positions: Vec<RiskPositionView>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RiskPositionView {
    instrument_id: String,
    signed_units: i64,
    risk_notional_minor_units: i64,
    initial_margin_minor_units: i64,
    maintenance_margin_minor_units: i64,
    warning_margin_minor_units: i64,
    liquidation_margin_minor_units: i64,
    mark_price_raw: i64,
    mark_tick: i64,
    mark_evidence_hash: String,
}

struct PreparedEvaluation {
    account_id: String,
    cash_free: Money,
    order_reserved: Money,
    lots: Vec<CommittedStockRiskLotV1>,
    markets: Vec<CommittedStockRiskMarketV1>,
    policy: StockRiskPolicyV1,
}

fn evaluate_committed_stock_risk_typed(request: EvaluationRequest) -> EvaluationResponse {
    let serialize = |value: EvaluationResponse| value;
    let prepared = match prepare(request) {
        Ok(prepared) => prepared,
        Err(diagnostic_code) => return serialize(EvaluationResponse::invalid(diagnostic_code)),
    };
    let policy_id = prepared.policy.policy_id().to_owned();
    let policy_hash = prepared.policy.policy_hash().to_owned();
    let result = match evaluate_committed_stock_risk(
        &prepared.account_id,
        prepared.cash_free,
        prepared.order_reserved,
        &prepared.lots,
        &prepared.markets,
        prepared.policy,
    ) {
        Ok(result) => result,
        Err(error) => return serialize(EvaluationResponse::invalid(diagnostic_code(error))),
    };
    let response = match result {
        StockRiskResultV1::Available(snapshot) => {
            let view = match snapshot_view(&snapshot) {
                Ok(view) => view,
                Err(()) => {
                    return serialize(EvaluationResponse::invalid("SXB-STOCK-RISK-CONTRACT"))
                }
            };
            EvaluationResponse {
                schema_version: SCHEMA_VERSION,
                status: "AVAILABLE",
                diagnostic_code: None,
                reason_code: None,
                account_id: Some(prepared.account_id),
                risk_policy_id: Some(policy_id),
                risk_policy_hash: Some(policy_hash),
                snapshot: Some(view),
            }
        }
        StockRiskResultV1::Unavailable(reason) => EvaluationResponse {
            schema_version: SCHEMA_VERSION,
            status: "UNAVAILABLE",
            diagnostic_code: None,
            reason_code: Some(reason.as_str()),
            account_id: Some(prepared.account_id),
            risk_policy_id: Some(policy_id),
            risk_policy_hash: Some(policy_hash),
            snapshot: None,
        },
    };
    serialize(response)
}

#[cfg(test)]
pub(crate) fn evaluate_committed_stock_risk_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(EvaluationResponse::invalid("SXB-STOCK-RISK-CAPACITY"));
    }
    let request: EvaluationRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(EvaluationResponse::invalid("SXB-STOCK-RISK-REQUEST")),
    };
    let prepared = match prepare(request) {
        Ok(prepared) => prepared,
        Err(diagnostic_code) => return serialize(EvaluationResponse::invalid(diagnostic_code)),
    };
    let policy_id = prepared.policy.policy_id().to_owned();
    let policy_hash = prepared.policy.policy_hash().to_owned();
    let result = match evaluate_committed_stock_risk(
        &prepared.account_id,
        prepared.cash_free,
        prepared.order_reserved,
        &prepared.lots,
        &prepared.markets,
        prepared.policy,
    ) {
        Ok(result) => result,
        Err(error) => return serialize(EvaluationResponse::invalid(diagnostic_code(error))),
    };
    let response = match result {
        StockRiskResultV1::Available(snapshot) => {
            let view = match snapshot_view(&snapshot) {
                Ok(view) => view,
                Err(()) => {
                    return serialize(EvaluationResponse::invalid("SXB-STOCK-RISK-CONTRACT"))
                }
            };
            EvaluationResponse {
                schema_version: SCHEMA_VERSION,
                status: "AVAILABLE",
                diagnostic_code: None,
                reason_code: None,
                account_id: Some(prepared.account_id),
                risk_policy_id: Some(policy_id),
                risk_policy_hash: Some(policy_hash),
                snapshot: Some(view),
            }
        }
        StockRiskResultV1::Unavailable(reason) => EvaluationResponse {
            schema_version: SCHEMA_VERSION,
            status: "UNAVAILABLE",
            diagnostic_code: None,
            reason_code: Some(reason.as_str()),
            account_id: Some(prepared.account_id),
            risk_policy_id: Some(policy_id),
            risk_policy_hash: Some(policy_hash),
            snapshot: None,
        },
    };
    serialize(response)
}

fn prepare(request: EvaluationRequest) -> Result<PreparedEvaluation, &'static str> {
    let mut seen_markets = BTreeSet::new();
    let mut markets = Vec::with_capacity(request.markets.len());
    for market in request.markets {
        if !seen_markets.insert(market.instrument_id.clone()) {
            return Err("SXB-STOCK-RISK-DUPLICATE-MARKET");
        }
        let status = InstrumentStatus::from_persisted_name(&market.instrument_status)
            .ok_or("SXB-STOCK-RISK-MARKET-STATE")?;
        let availability = InstrumentAvailability::from_persisted_name(&market.availability)
            .ok_or("SXB-STOCK-RISK-MARKET-STATE")?;
        let bid = Price::from_raw(market.bid_raw).map_err(|_| "SXB-STOCK-RISK-MARK")?;
        markets.push(CommittedStockRiskMarketV1 {
            instrument_id: market.instrument_id,
            status,
            availability,
            bid,
            tick: market.tick,
            snapshot_hash: market.snapshot_hash,
        });
    }
    let lots = request
        .lots
        .into_iter()
        .map(|lot| CommittedStockRiskLotV1 {
            instrument_id: lot.instrument_id,
            signed_units: lot.signed_units,
        })
        .collect();
    let policy = StockRiskPolicyV1::new(
        request.policy.policy_id,
        unit_rate(request.policy.initial_margin_rate_ppm)?,
        unit_rate(request.policy.maintenance_margin_rate_ppm)?,
        unit_rate(request.policy.warning_margin_rate_ppm)?,
        unit_rate(request.policy.liquidation_margin_rate_ppm)?,
        unit_rate(request.policy.liquidation_target_margin_rate_ppm)?,
        request.policy.maximum_mark_age_ticks,
    )
    .map_err(diagnostic_code)?;
    Ok(PreparedEvaluation {
        account_id: request.account_id,
        cash_free: Money::from_minor_units(request.cash_free_minor_units),
        order_reserved: Money::from_minor_units(request.order_reserved_minor_units),
        lots,
        markets,
        policy,
    })
}

fn unit_rate(ppm: i64) -> Result<RatePpm, &'static str> {
    RatePpm::from_unit_interval(ppm).map_err(|_| "SXB-STOCK-RISK-POLICY")
}

fn diagnostic_code(error: StockRiskError) -> &'static str {
    match error.code() {
        StockRiskErrorCode::InvalidIdentifier => "SXB-STOCK-RISK-IDENTIFIER",
        StockRiskErrorCode::InvalidPolicy => "SXB-STOCK-RISK-POLICY",
        StockRiskErrorCode::InvalidMark => "SXB-STOCK-RISK-MARK",
        StockRiskErrorCode::InvalidAmount => "SXB-STOCK-RISK-AMOUNT",
        StockRiskErrorCode::InvalidTick => "SXB-STOCK-RISK-TICK",
        StockRiskErrorCode::DuplicateInstrument => "SXB-STOCK-RISK-DUPLICATE",
        StockRiskErrorCode::Overflow => "SXB-STOCK-RISK-OVERFLOW",
        StockRiskErrorCode::ContractMismatch => "SXB-STOCK-RISK-CONTRACT",
    }
}

fn snapshot_view(snapshot: &StockRiskSnapshotV1) -> Result<RiskSnapshotView, ()> {
    let positions = snapshot
        .positions()
        .iter()
        .map(|position| {
            let mark = position.mark();
            Ok(RiskPositionView {
                instrument_id: position.instrument_id().to_owned(),
                signed_units: position.signed_units(),
                risk_notional_minor_units: position.risk_notional().minor_units(),
                initial_margin_minor_units: position.initial_margin().minor_units(),
                maintenance_margin_minor_units: position.maintenance_margin().minor_units(),
                warning_margin_minor_units: position.warning_margin().minor_units(),
                liquidation_margin_minor_units: position.liquidation_margin().minor_units(),
                mark_price_raw: mark.risk_exit_price().ok_or(())?.raw(),
                mark_tick: mark.tick().ok_or(())?,
                mark_evidence_hash: mark.evidence_hash().ok_or(())?.to_owned(),
            })
        })
        .collect::<Result<Vec<_>, ()>>()?;
    Ok(RiskSnapshotView {
        risk_status: snapshot.status().as_str(),
        as_of_tick: snapshot.as_of_tick(),
        cash_minor_units: snapshot.cash().minor_units(),
        cash_free_minor_units: snapshot.cash_free().minor_units(),
        cash_reserved_order_minor_units: snapshot.cash_reserved_order().minor_units(),
        cash_restricted_short_minor_units: snapshot.cash_restricted_short().minor_units(),
        cash_settlement_holdback_minor_units: snapshot.cash_settlement_holdback().minor_units(),
        cash_payable_reserve_minor_units: snapshot.cash_payable_reserve().minor_units(),
        loan_minor_units: snapshot.loan().minor_units(),
        debt_minor_units: snapshot.debt().minor_units(),
        payable_minor_units: snapshot.payable().minor_units(),
        long_risk_value_minor_units: snapshot.long_risk_value().minor_units(),
        short_risk_value_minor_units: snapshot.short_risk_value().minor_units(),
        gross_exposure_minor_units: snapshot.gross_exposure().minor_units(),
        net_exposure_minor_units: snapshot.net_exposure().minor_units(),
        margin_equity_minor_units: snapshot.margin_equity().minor_units(),
        initial_margin_minor_units: snapshot.initial_margin().minor_units(),
        maintenance_margin_minor_units: snapshot.maintenance_margin().minor_units(),
        warning_margin_minor_units: snapshot.warning_margin().minor_units(),
        liquidation_margin_minor_units: snapshot.liquidation_margin().minor_units(),
        explicit_margin_amounts: snapshot.explicit_margin_amounts(),
        reserved_margin_capacity_minor_units: snapshot.reserved_margin_capacity().minor_units(),
        available_margin_minor_units: snapshot.available_margin().minor_units(),
        risk_buffer_minor_units: snapshot.risk_buffer().minor_units(),
        margin_ratio_ppm: snapshot.margin_ratio_ppm(),
        can_open_risk: snapshot.can_open_risk(),
        requires_liquidation: snapshot.requires_liquidation(),
        positions,
    })
}

#[cfg(test)]
fn serialize(response: EvaluationResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"SXB-STOCK-RISK-SERIALIZE\",\"reasonCode\":null,\"accountId\":null,\"riskPolicyId\":null,\"riskPolicyHash\":null,\"snapshot\":null}".to_owned()
    })
}

// @sxb-wire-bindings-begin live_runtime_committed_stock_risk.rs
#[path = "wire_generated/live_runtime_committed_stock_risk.rs"]
mod _sxb_wire_generated_live_runtime_committed_stock_risk;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_committed_stock_risk::*;
// @sxb-wire-bindings-end live_runtime_committed_stock_risk.rs

#[cfg(test)]
mod tests {
    use super::evaluate_committed_stock_risk_json;
    use serde_json::Value;

    const HASH: &str = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("JSON")
    }

    #[test]
    fn projects_available_snapshot_with_policy_and_mark_evidence() {
        let response = parse(&evaluate_committed_stock_risk_json(&request(
            "ACTIVE", "TRADABLE",
        )));
        assert_eq!(response["status"], "AVAILABLE");
        assert_eq!(response["accountId"], "account-a");
        assert_eq!(response["riskPolicyId"], "stock-risk-retail-2x-v1");
        assert_eq!(response["snapshot"]["asOfTick"], 7);
        assert_eq!(response["snapshot"]["riskStatus"], "HEALTHY");
        assert_eq!(response["snapshot"]["positions"][0]["signedUnits"], 5);
        assert_eq!(
            response["snapshot"]["positions"][0]["markEvidenceHash"],
            HASH
        );
    }

    #[test]
    fn non_tradable_market_returns_closed_unavailable_reason() {
        let response = parse(&evaluate_committed_stock_risk_json(&request(
            "ACTIVE", "CLOSED",
        )));
        assert_eq!(response["status"], "UNAVAILABLE");
        assert_eq!(response["reasonCode"], "MISSING_MARK");
        assert!(response["snapshot"].is_null());
        assert!(response["diagnosticCode"].is_null());
    }

    #[test]
    fn duplicate_market_unknown_fields_and_states_fail_closed() {
        let duplicate = request("ACTIVE", "TRADABLE").replace(
            "\"markets\":[",
            &format!(
                "\"markets\":[{{\"instrumentId\":\"equity:a\",\"instrumentStatus\":\"ACTIVE\",\"availability\":\"TRADABLE\",\"bidRaw\":10,\"tick\":7,\"snapshotHash\":\"{HASH}\"}},"
            ),
        );
        let duplicate = parse(&evaluate_committed_stock_risk_json(&duplicate));
        assert_eq!(
            duplicate["diagnosticCode"],
            "SXB-STOCK-RISK-DUPLICATE-MARKET"
        );
        let unknown = parse(&evaluate_committed_stock_risk_json(
            &request("ACTIVE", "TRADABLE").replace("\"accountId\"", "\"extra\":true,\"accountId\""),
        ));
        assert_eq!(unknown["diagnosticCode"], "SXB-STOCK-RISK-REQUEST");
        let state = parse(&evaluate_committed_stock_risk_json(&request(
            "ACTIVE", "UNKNOWN",
        )));
        assert_eq!(state["diagnosticCode"], "SXB-STOCK-RISK-MARKET-STATE");
    }

    #[test]
    fn quantity_overflow_remains_an_explicit_unavailable_result() {
        let source = request("ACTIVE", "TRADABLE").replace(
            "\"lots\":[{\"instrumentId\":\"equity:a\",\"signedUnits\":2},{\"instrumentId\":\"equity:a\",\"signedUnits\":3}]",
            "\"lots\":[{\"instrumentId\":\"equity:a\",\"signedUnits\":9223372036854775807},{\"instrumentId\":\"equity:a\",\"signedUnits\":1}]",
        );
        let response = parse(&evaluate_committed_stock_risk_json(&source));
        assert_eq!(response["status"], "UNAVAILABLE");
        assert_eq!(response["reasonCode"], "OVERFLOW");
        assert!(response["snapshot"].is_null());
    }

    fn request(status: &str, availability: &str) -> String {
        let lots = "[{\"instrumentId\":\"equity:a\",\"signedUnits\":2},{\"instrumentId\":\"equity:a\",\"signedUnits\":3}]";
        format!(
            "{{\"accountId\":\"account-a\",\"cashFreeMinorUnits\":1000000,\"orderReservedMinorUnits\":0,\"lots\":{lots},\"markets\":[{{\"instrumentId\":\"equity:a\",\"instrumentStatus\":\"{status}\",\"availability\":\"{availability}\",\"bidRaw\":100000,\"tick\":7,\"snapshotHash\":\"{HASH}\"}}],\"policy\":{{\"policyId\":\"stock-risk-retail-2x-v1\",\"initialMarginRatePpm\":500000,\"maintenanceMarginRatePpm\":300000,\"warningMarginRatePpm\":350000,\"liquidationMarginRatePpm\":230000,\"liquidationTargetMarginRatePpm\":400000,\"maximumMarkAgeTicks\":2}}}}"
        )
    }
}
