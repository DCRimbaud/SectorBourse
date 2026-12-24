//! 订单票据整数数量规则、现金买入预占与最大可买数量的无状态 ABI143。
//!
//! 职责：严格解析订单方向、数量、整手、最大可买上限和现金预占参数，调用 Rust 领域单源并返回
//! 闭合只读投影。
//! 边界：不读取 live handle、账户、市场 owner、UI 或存档；所有算术和规则只在 Rust 领域 crate。

use serde::{Deserialize, Serialize};
use sxb_application::{estimate_cash_buy_reservation, maximum_affordable_cash_buy_quantity};
use sxb_orders::{
    bounded_maximum_buy_quantity, is_valid_quantity, minimum_quantity,
    normalize_requested_quantity, quantity_step, OrderReservationPolicyV1,
};
use sxb_types::{Money, OrderSide, Price, Quantity, RateBps};

const SCHEMA_VERSION: u32 = 1;
#[cfg(test)]
const FALLBACK_INVALID: &str = "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"minimumQuantityUnits\":null,\"quantityStepUnits\":null,\"requestedQuantityValid\":null,\"normalizedQuantityUnits\":null,\"boundedMaximumBuyQuantityUnits\":null,\"cashReservation\":null,\"maximumAffordableCashBuyQuantityUnits\":null,\"diagnosticCode\":\"SXB-ORDER-TICKET-SERIALIZE\"}";

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct OrderTicketQuantityRequest {
    schema_version: u32,
    side: String,
    lot_size_units: i64,
    quantity_units: i64,
    #[serde(default)]
    raw_maximum_units: Option<i64>,
    #[serde(default)]
    cash_reservation: Option<CashReservationRequest>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct CashReservationRequest {
    policy_id: String,
    base_price_raw: i64,
    base_volume_at_open_units: i64,
    inventory_pressure_bps_minor_units: i64,
    impact_amplitude_bps_minor_units: i64,
    impact_buffer_bps_minor_units: i64,
    price_buffer_bps_minor_units: i64,
    fee_rate_bps_minor_units: i64,
    minimum_fee_minor_units: i64,
    #[serde(default)]
    spendable_cash_minor_units: Option<i64>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct OrderTicketQuantityResponse {
    schema_version: u32,
    status: &'static str,
    minimum_quantity_units: Option<i64>,
    quantity_step_units: Option<i64>,
    requested_quantity_valid: Option<bool>,
    normalized_quantity_units: Option<i64>,
    bounded_maximum_buy_quantity_units: Option<i64>,
    cash_reservation: Option<CashReservationOutput>,
    maximum_affordable_cash_buy_quantity_units: Option<i64>,
    diagnostic_code: Option<&'static str>,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CashReservationOutput {
    principal_minor_units: i64,
    fee_minor_units: i64,
    impact_minor_units: i64,
    total_minor_units: i64,
}

impl OrderTicketQuantityResponse {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            minimum_quantity_units: None,
            quantity_step_units: None,
            requested_quantity_valid: None,
            normalized_quantity_units: None,
            bounded_maximum_buy_quantity_units: None,
            cash_reservation: None,
            maximum_affordable_cash_buy_quantity_units: None,
            diagnostic_code: Some(diagnostic_code),
        }
    }
}

fn project_typed(request: OrderTicketQuantityRequest) -> OrderTicketQuantityResponse {
    let serialize = |value: OrderTicketQuantityResponse| value;
    match project(&request) {
        Ok(response) => serialize(response),
        Err(diagnostic_code) => serialize(OrderTicketQuantityResponse::invalid(diagnostic_code)),
    }
}

#[cfg(test)]
pub(crate) fn project_json(source: &str) -> String {
    if source.len() > super::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(OrderTicketQuantityResponse::invalid(
            "SXB-ORDER-TICKET-CAPACITY",
        ));
    }
    let request: OrderTicketQuantityRequest = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => {
            return serialize(OrderTicketQuantityResponse::invalid(
                "SXB-ORDER-TICKET-REQUEST",
            ))
        }
    };
    match project(&request) {
        Ok(response) => serialize(response),
        Err(diagnostic_code) => serialize(OrderTicketQuantityResponse::invalid(diagnostic_code)),
    }
}

fn project(
    request: &OrderTicketQuantityRequest,
) -> Result<OrderTicketQuantityResponse, &'static str> {
    if request.schema_version != SCHEMA_VERSION {
        return Err("SXB-ORDER-TICKET-SCHEMA");
    }
    let side = match request.side.as_str() {
        "BUY" => OrderSide::Buy,
        "SELL" => OrderSide::Sell,
        _ => return Err("SXB-ORDER-TICKET-SIDE"),
    };
    if request.lot_size_units <= 0 {
        return Err("SXB-ORDER-TICKET-LOT");
    }
    let minimum_quantity_units =
        minimum_quantity(side, request.lot_size_units).map_err(|_| "SXB-ORDER-TICKET-LOT")?;
    let quantity_step_units =
        quantity_step(side, request.lot_size_units).map_err(|_| "SXB-ORDER-TICKET-LOT")?;
    let requested_quantity_valid =
        is_valid_quantity(side, request.quantity_units, request.lot_size_units)
            .map_err(|_| "SXB-ORDER-TICKET-QUANTITY")?;
    let normalized_quantity_units =
        normalize_requested_quantity(side, request.quantity_units, request.lot_size_units)
            .map_err(|_| "SXB-ORDER-TICKET-QUANTITY")?;
    let bounded_maximum_buy_quantity_units = match request.raw_maximum_units {
        Some(raw_maximum_units) => {
            if side != OrderSide::Buy {
                return Err("SXB-ORDER-TICKET-SIDE");
            }
            Some(
                bounded_maximum_buy_quantity(raw_maximum_units, request.lot_size_units)
                    .map_err(|_| "SXB-ORDER-TICKET-QUANTITY")?,
            )
        }
        None => None,
    };
    let mut cash_reservation = None;
    let mut maximum_affordable_cash_buy_quantity_units = None;
    if let Some(financing) = &request.cash_reservation {
        if side != OrderSide::Buy {
            return Err("SXB-ORDER-TICKET-CASH");
        }
        if financing.base_volume_at_open_units < 0
            || financing.minimum_fee_minor_units < 0
            || financing
                .spendable_cash_minor_units
                .is_some_and(|value| value < 0)
        {
            return Err("SXB-ORDER-TICKET-CASH");
        }
        let base_price =
            Price::from_raw(financing.base_price_raw).map_err(|_| "SXB-ORDER-TICKET-CASH")?;
        let inventory_pressure_bps =
            RateBps::from_minor_units(financing.inventory_pressure_bps_minor_units)
                .map_err(|_| "SXB-ORDER-TICKET-CASH")?;
        let impact_amplitude_bps =
            RateBps::from_minor_units(financing.impact_amplitude_bps_minor_units)
                .map_err(|_| "SXB-ORDER-TICKET-CASH")?;
        let impact_buffer_bps = RateBps::from_minor_units(financing.impact_buffer_bps_minor_units)
            .map_err(|_| "SXB-ORDER-TICKET-CASH")?;
        let price_buffer_bps = RateBps::from_minor_units(financing.price_buffer_bps_minor_units)
            .map_err(|_| "SXB-ORDER-TICKET-CASH")?;
        let fee_rate_bps = RateBps::from_minor_units(financing.fee_rate_bps_minor_units)
            .map_err(|_| "SXB-ORDER-TICKET-CASH")?;
        let policy = OrderReservationPolicyV1::new(
            financing.policy_id.clone(),
            price_buffer_bps,
            impact_buffer_bps,
            fee_rate_bps,
            Money::from_minor_units(financing.minimum_fee_minor_units),
        )
        .map_err(|_| "SXB-ORDER-TICKET-CASH")?;
        if request.quantity_units > 0 {
            if let Ok(quantity) = Quantity::from_units(request.quantity_units) {
                if let Ok(estimate) = estimate_cash_buy_reservation(
                    base_price,
                    quantity,
                    financing.base_volume_at_open_units,
                    inventory_pressure_bps,
                    &policy,
                    impact_amplitude_bps,
                ) {
                    cash_reservation = Some(CashReservationOutput {
                        principal_minor_units: estimate.principal().minor_units(),
                        fee_minor_units: estimate.fee().minor_units(),
                        impact_minor_units: estimate.impact().minor_units(),
                        total_minor_units: estimate.total().minor_units(),
                    });
                }
            }
        }
        if let Some(spendable_cash_minor_units) = financing.spendable_cash_minor_units {
            maximum_affordable_cash_buy_quantity_units = Some(
                maximum_affordable_cash_buy_quantity(
                    base_price,
                    request.lot_size_units,
                    financing.base_volume_at_open_units,
                    inventory_pressure_bps,
                    &policy,
                    impact_amplitude_bps,
                    Money::from_minor_units(spendable_cash_minor_units),
                )
                .map_err(|_| "SXB-ORDER-TICKET-CASH")?,
            );
        }
    }
    Ok(OrderTicketQuantityResponse {
        schema_version: SCHEMA_VERSION,
        status: "PROJECTED",
        minimum_quantity_units: Some(minimum_quantity_units),
        quantity_step_units: Some(quantity_step_units),
        requested_quantity_valid: Some(requested_quantity_valid),
        normalized_quantity_units: Some(normalized_quantity_units),
        bounded_maximum_buy_quantity_units,
        cash_reservation,
        maximum_affordable_cash_buy_quantity_units,
        diagnostic_code: None,
    })
}

#[cfg(test)]
fn serialize(response: OrderTicketQuantityResponse) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| FALLBACK_INVALID.to_owned())
}

// @sxb-wire-bindings-begin live_runtime_order_ticket_quantity.rs
#[path = "wire_generated/live_runtime_order_ticket_quantity.rs"]
mod _sxb_wire_generated_live_runtime_order_ticket_quantity;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_order_ticket_quantity::*;
// @sxb-wire-bindings-end live_runtime_order_ticket_quantity.rs

#[cfg(test)]
mod tests {
    use super::{project_json, SCHEMA_VERSION};
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).expect("valid response JSON")
    }

    #[test]
    fn projects_quantity_rules_bounded_maximum_and_cash_reservation() {
        let response = parse(&project_json(
            r#"{"schemaVersion":1,"side":"BUY","lotSizeUnits":100,"quantityUnits":250,"rawMaximumUnits":44444,"cashReservation":{"policyId":"cash-reservation-v1","basePriceRaw":100000,"baseVolumeAtOpenUnits":10000,"inventoryPressureBpsMinorUnits":200000,"impactAmplitudeBpsMinorUnits":8000000,"impactBufferBpsMinorUnits":0,"priceBufferBpsMinorUnits":500000,"feeRateBpsMinorUnits":100000,"minimumFeeMinorUnits":10000,"spendableCashMinorUnits":100000000}}"#,
        ));
        assert_eq!(response["schemaVersion"], SCHEMA_VERSION);
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(response["minimumQuantityUnits"], 100);
        assert_eq!(response["quantityStepUnits"], 100);
        assert_eq!(response["requestedQuantityValid"], false);
        assert_eq!(response["normalizedQuantityUnits"], 300);
        assert_eq!(response["boundedMaximumBuyQuantityUnits"], 44_400);
        assert!(response["cashReservation"]["principalMinorUnits"].is_i64());
        assert!(response["cashReservation"]["feeMinorUnits"].is_i64());
        assert!(response["cashReservation"]["impactMinorUnits"].is_i64());
        assert!(
            response["cashReservation"]["totalMinorUnits"]
                .as_i64()
                .expect("total")
                > response["cashReservation"]["principalMinorUnits"]
                    .as_i64()
                    .expect("principal")
        );
        assert!(
            response["maximumAffordableCashBuyQuantityUnits"]
                .as_i64()
                .expect("maximum")
                % 100
                == 0
        );
        assert!(response["diagnosticCode"].is_null());
    }

    #[test]
    fn sell_quantity_rules_accept_odd_lots_and_leave_cash_null() {
        let response = parse(&project_json(
            r#"{"schemaVersion":1,"side":"SELL","lotSizeUnits":100,"quantityUnits":1}"#,
        ));
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(response["minimumQuantityUnits"], 1);
        assert_eq!(response["quantityStepUnits"], 1);
        assert_eq!(response["requestedQuantityValid"], true);
        assert_eq!(response["normalizedQuantityUnits"], 1);
        assert!(response["boundedMaximumBuyQuantityUnits"].is_null());
        assert!(response["cashReservation"].is_null());
        assert!(response["maximumAffordableCashBuyQuantityUnits"].is_null());
    }

    #[test]
    fn zero_quantity_with_spendable_cash_projects_maximum_only() {
        let response = parse(&project_json(
            r#"{"schemaVersion":1,"side":"BUY","lotSizeUnits":100,"quantityUnits":0,"cashReservation":{"policyId":"cash-reservation-v1","basePriceRaw":100000,"baseVolumeAtOpenUnits":0,"inventoryPressureBpsMinorUnits":0,"impactAmplitudeBpsMinorUnits":0,"impactBufferBpsMinorUnits":0,"priceBufferBpsMinorUnits":0,"feeRateBpsMinorUnits":0,"minimumFeeMinorUnits":0,"spendableCashMinorUnits":100000000}}"#,
        ));
        assert_eq!(response["status"], "PROJECTED");
        assert_eq!(response["requestedQuantityValid"], false);
        assert!(response["cashReservation"].is_null());
        assert_eq!(response["maximumAffordableCashBuyQuantityUnits"], 1_000);
    }

    #[test]
    fn rejects_unknown_or_inconsistent_requests() {
        let unknown_side = parse(&project_json(
            r#"{"schemaVersion":1,"side":"HOLD","lotSizeUnits":100,"quantityUnits":100}"#,
        ));
        assert_eq!(unknown_side["diagnosticCode"], "SXB-ORDER-TICKET-SIDE");
        let bad_lot = parse(&project_json(
            r#"{"schemaVersion":1,"side":"BUY","lotSizeUnits":0,"quantityUnits":100}"#,
        ));
        assert_eq!(bad_lot["diagnosticCode"], "SXB-ORDER-TICKET-LOT");
        let unknown_field = parse(&project_json(
            r#"{"schemaVersion":1,"side":"BUY","lotSizeUnits":100,"quantityUnits":100,"extra":true}"#,
        ));
        assert_eq!(unknown_field["diagnosticCode"], "SXB-ORDER-TICKET-REQUEST");
        let schema = parse(&project_json(
            r#"{"schemaVersion":2,"side":"BUY","lotSizeUnits":100,"quantityUnits":100}"#,
        ));
        assert_eq!(schema["diagnosticCode"], "SXB-ORDER-TICKET-SCHEMA");
        let negative_cash = parse(&project_json(
            r#"{"schemaVersion":1,"side":"BUY","lotSizeUnits":100,"quantityUnits":100,"cashReservation":{"policyId":"cash-reservation-v1","basePriceRaw":100000,"baseVolumeAtOpenUnits":0,"inventoryPressureBpsMinorUnits":0,"impactAmplitudeBpsMinorUnits":0,"impactBufferBpsMinorUnits":0,"priceBufferBpsMinorUnits":0,"feeRateBpsMinorUnits":0,"minimumFeeMinorUnits":0,"spendableCashMinorUnits":-1}}"#,
        ));
        assert_eq!(negative_cash["diagnosticCode"], "SXB-ORDER-TICKET-CASH");
    }
}
