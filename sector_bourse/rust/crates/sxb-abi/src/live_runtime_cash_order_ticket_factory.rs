//! 现金订单票据工厂的无状态 ABI。
//!
//! 职责：提供 ABI134 入口，严格解析票据模式、报价或条件字段、杠杆与高级条款，
//! 调用 `sxb-application` 构造完整订单命令，并返回闭合的 camelCase 协议视图。
//!
//! 边界与不变量：不读取或修改 live handle、市场、账户、订单或持久化；所有可空字段
//! 必须显式出现并允许为 null，缺失、重复、未知字段、非法枚举和类型错误全部拒绝。
//! 票据类型映射、字段组合校验、止损舍入、边界钳制和错误语义只来自应用层。
//!
//! 失败语义：协议或领域失败返回 `INVALID_INPUT` 与稳定诊断码，不返回半条命令；
//! 成功响应只包含 Rust 已构造命令的逐字段只读投影。
//!
//! 最近修改：2026-12-22

use serde::{Deserialize, Deserializer, Serialize};
use sxb_application::{
    create_cash_order_ticket, CashOrderTicketAdvancedSpecInputV1, CashOrderTicketFactoryInputV1,
    CashOrderTicketQuoteInputV1, CashOrderTicketTrailingStopInputV1,
};
use sxb_orders::OrderSubmissionCommandV1;

const SCHEMA_VERSION: u32 = 1;
const REQUEST_DIAGNOSTIC: &str = "SXB-ORDER-TICKET-REQUEST";
#[cfg(test)]
const CAPACITY_DIAGNOSTIC: &str = "SXB-ORDER-TICKET-CAPACITY";
#[cfg(test)]
const SERIALIZE_DIAGNOSTIC: &str = "SXB-ORDER-TICKET-SERIALIZE";

/// 区分“显式 null”与“字段缺失”的请求包装值。
#[derive(Clone, Copy, Debug)]
struct PresentNullable<T>(Option<T>);

fn deserialize_present_nullable<'de, D, T>(
    deserializer: D,
) -> Result<Option<PresentNullable<T>>, D::Error>
where
    D: Deserializer<'de>,
    T: Deserialize<'de>,
{
    Option::<T>::deserialize(deserializer).map(|value| Some(PresentNullable(value)))
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct Request {
    mode: String,
    account_id: String,
    instrument_id: String,
    generation_id: String,
    market_tick: i64,
    ticket_type: String,
    quantity_units: i64,
    idempotency_key: String,
    time_in_force: String,
    margin_leverage_half_units: i64,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    quote: Option<PresentNullable<QuoteRequest>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    conditional_price_raw: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    protection_bps: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    advanced_spec: Option<PresentNullable<AdvancedSpecRequest>>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct QuoteRequest {
    bid_raw: i64,
    ask_raw: i64,
    stop_trigger_discount_bps: i64,
    stop_protection_bps: i64,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct AdvancedSpecRequest {
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    kind: Option<PresentNullable<String>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    expires_at_moment: Option<PresentNullable<i64>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    oco_group_id: Option<PresentNullable<String>>,
    #[serde(default, deserialize_with = "deserialize_present_nullable")]
    trailing: Option<PresentNullable<TrailingStopRequest>>,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct TrailingStopRequest {
    activation_price_raw: i64,
    trailing_distance_bps: i64,
    minimum_step_bps: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct Response {
    schema_version: u32,
    status: &'static str,
    diagnostic_code: Option<&'static str>,
    command: Option<CommandView>,
}

impl Response {
    fn invalid(diagnostic_code: &'static str) -> Self {
        Self {
            schema_version: SCHEMA_VERSION,
            status: "INVALID_INPUT",
            diagnostic_code: Some(diagnostic_code),
            command: None,
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct CommandView {
    account_id: String,
    instrument_id: String,
    order_type: &'static str,
    side: &'static str,
    requested_quantity_units: i64,
    limit_price_raw: Option<i64>,
    trigger_price_raw: Option<i64>,
    protection_bps: Option<i64>,
    time_in_force: &'static str,
    generation_id: String,
    idempotency_key: String,
    created_moment: u64,
    global_sequence_no: u64,
    advanced_spec: Option<AdvancedSpecView>,
    margin_leverage_half_units: i64,
    fill_policy: &'static str,
}

impl CommandView {
    fn from_command(command: &OrderSubmissionCommandV1) -> Self {
        Self {
            account_id: command.account_id().to_owned(),
            instrument_id: command.instrument_id().to_owned(),
            order_type: command.order_type().persisted_name(),
            side: command.side().persisted_name(),
            requested_quantity_units: command.requested_quantity().units(),
            limit_price_raw: command.limit_price().map(|price| price.raw()),
            trigger_price_raw: command.trigger_price().map(|price| price.raw()),
            protection_bps: command.protection_bps().map(|rate| rate.minor_units()),
            time_in_force: command.time_in_force().persisted_name(),
            generation_id: command.generation_id().to_string(),
            idempotency_key: command.idempotency_key().to_owned(),
            created_moment: command.created_moment(),
            global_sequence_no: command.global_sequence_no(),
            advanced_spec: command.advanced_spec().map(AdvancedSpecView::from_spec),
            margin_leverage_half_units: command.margin_leverage().half_units(),
            fill_policy: command.fill_policy().persisted_name(),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct AdvancedSpecView {
    kind: Option<&'static str>,
    expires_at_moment: Option<u64>,
    oco_group_id: Option<String>,
    trailing: Option<TrailingStopView>,
}

impl AdvancedSpecView {
    fn from_spec(spec: &sxb_orders::AdvancedOrderSpecV1) -> Self {
        Self {
            kind: spec.kind().map(|kind| kind.persisted_name()),
            expires_at_moment: spec.expires_at_moment(),
            oco_group_id: spec.oco_group_id().map(str::to_owned),
            trailing: spec.trailing().map(|trailing| TrailingStopView {
                activation_price_raw: trailing.activation_price().raw(),
                trailing_distance_bps: trailing.trailing_distance_bps().minor_units(),
                minimum_step_bps: trailing.minimum_step_bps().minor_units(),
            }),
        }
    }
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct TrailingStopView {
    activation_price_raw: i64,
    trailing_distance_bps: i64,
    minimum_step_bps: i64,
}

/// 执行一次无状态现金订单票据构造并返回严格 JSON。
fn create_typed(request: Request) -> Response {
    let serialize = |value: Response| value;
    let input = match into_application_request(request) {
        Ok(input) => input,
        Err(diagnostic) => return serialize(Response::invalid(diagnostic)),
    };
    match create_cash_order_ticket(input) {
        Ok(command) => serialize(Response {
            schema_version: SCHEMA_VERSION,
            status: "CREATED",
            diagnostic_code: None,
            command: Some(CommandView::from_command(&command)),
        }),
        Err(error) => serialize(Response::invalid(error.diagnostic_code())),
    }
}

#[cfg(test)]
pub(crate) fn create_json(source: &str) -> String {
    if source.len() > super::live_runtime_handle::MAX_LIVE_RUNTIME_REQUEST_BYTES {
        return serialize(Response::invalid(CAPACITY_DIAGNOSTIC));
    }
    let request: Request = match serde_json::from_str(source) {
        Ok(request) => request,
        Err(_) => return serialize(Response::invalid(REQUEST_DIAGNOSTIC)),
    };
    let input = match into_application_request(request) {
        Ok(input) => input,
        Err(diagnostic) => return serialize(Response::invalid(diagnostic)),
    };
    match create_cash_order_ticket(input) {
        Ok(command) => serialize(Response {
            schema_version: SCHEMA_VERSION,
            status: "CREATED",
            diagnostic_code: None,
            command: Some(CommandView::from_command(&command)),
        }),
        Err(error) => serialize(Response::invalid(error.diagnostic_code())),
    }
}

fn into_application_request(
    request: Request,
) -> Result<CashOrderTicketFactoryInputV1, &'static str> {
    let quote = require_present(request.quote)?.map(|quote| CashOrderTicketQuoteInputV1 {
        bid_raw: quote.bid_raw,
        ask_raw: quote.ask_raw,
        stop_trigger_discount_bps: quote.stop_trigger_discount_bps,
        stop_protection_bps: quote.stop_protection_bps,
    });
    let conditional_price_raw = require_present(request.conditional_price_raw)?;
    let protection_bps = require_present(request.protection_bps)?;
    let advanced_spec = require_present(request.advanced_spec)?
        .map(into_advanced_spec)
        .transpose()?;
    Ok(CashOrderTicketFactoryInputV1 {
        mode: request.mode,
        account_id: request.account_id,
        instrument_id: request.instrument_id,
        generation_id: request.generation_id,
        market_tick: request.market_tick,
        ticket_type: request.ticket_type,
        quantity_units: request.quantity_units,
        time_in_force: request.time_in_force,
        idempotency_key: request.idempotency_key,
        margin_leverage_half_units: request.margin_leverage_half_units,
        quote,
        conditional_price_raw,
        protection_bps,
        advanced_spec,
    })
}

fn into_advanced_spec(
    request: AdvancedSpecRequest,
) -> Result<CashOrderTicketAdvancedSpecInputV1, &'static str> {
    let kind = require_present(request.kind)?;
    let expires_at_moment = require_present(request.expires_at_moment)?;
    let oco_group_id = require_present(request.oco_group_id)?;
    let trailing =
        require_present(request.trailing)?.map(|trailing| CashOrderTicketTrailingStopInputV1 {
            activation_price_raw: trailing.activation_price_raw,
            trailing_distance_bps: trailing.trailing_distance_bps,
            minimum_step_bps: trailing.minimum_step_bps,
        });
    Ok(CashOrderTicketAdvancedSpecInputV1 {
        kind,
        expires_at_moment,
        oco_group_id,
        trailing,
    })
}

fn require_present<T>(value: Option<PresentNullable<T>>) -> Result<Option<T>, &'static str> {
    value.map(|present| present.0).ok_or(REQUEST_DIAGNOSTIC)
}

#[cfg(test)]
fn serialize(response: Response) -> String {
    serde_json::to_string(&response).unwrap_or_else(|_| {
        format!(
            "{{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"diagnosticCode\":\"{SERIALIZE_DIAGNOSTIC}\",\"command\":null}}"
        )
    })
}

// @sxb-wire-bindings-begin live_runtime_cash_order_ticket_factory.rs
#[path = "wire_generated/live_runtime_cash_order_ticket_factory.rs"]
mod _sxb_wire_generated_live_runtime_cash_order_ticket_factory;
#[allow(unused_imports)]
pub(crate) use _sxb_wire_generated_live_runtime_cash_order_ticket_factory::*;
// @sxb-wire-bindings-end live_runtime_cash_order_ticket_factory.rs

#[cfg(test)]
mod tests {
    use super::create_json;
    use serde_json::Value;

    fn parse(source: &str) -> Value {
        serde_json::from_str(source).unwrap_or(Value::Null)
    }

    fn quoted_request() -> String {
        r#"{"mode":"QUOTED","accountId":"account-a","instrumentId":"equity:test","generationId":"0000000001","marketTick":17,"ticketType":"STOP_SELL","quantityUnits":3,"idempotencyKey":"ticket-1","timeInForce":"GTC","marginLeverageHalfUnits":4,"quote":{"bidRaw":100000,"askRaw":101000,"stopTriggerDiscountBps":5000000,"stopProtectionBps":5000000},"conditionalPriceRaw":null,"protectionBps":null,"advancedSpec":null}"#
            .to_owned()
    }

    fn custom_request() -> String {
        r#"{"mode":"CUSTOM","accountId":"account-a","instrumentId":"equity:test","generationId":"0000000001","marketTick":17,"ticketType":"LIMIT_SELL","quantityUnits":4,"idempotencyKey":"ticket-1","timeInForce":"GTC","marginLeverageHalfUnits":4,"quote":null,"conditionalPriceRaw":123456,"protectionBps":null,"advancedSpec":null}"#
            .to_owned()
    }

    fn advanced_request() -> String {
        r#"{"mode":"ADVANCED","accountId":"account-a","instrumentId":"equity:test","generationId":"0000000001","marketTick":17,"ticketType":"STOP_SELL","quantityUnits":4,"idempotencyKey":"ticket-1","timeInForce":"GTC","marginLeverageHalfUnits":10,"quote":null,"conditionalPriceRaw":108000,"protectionBps":5000000,"advancedSpec":{"kind":"TRAILING_STOP","expiresAtMoment":null,"ocoGroupId":null,"trailing":{"activationPriceRaw":108000,"trailingDistanceBps":5000000,"minimumStepBps":50000}}}"#
            .to_owned()
    }

    #[test]
    fn quoted_stop_returns_complete_rust_constructed_command() {
        let response = parse(&create_json(&quoted_request()));
        assert_eq!(response["schemaVersion"], 1);
        assert_eq!(response["status"], "CREATED");
        assert!(response["diagnosticCode"].is_null());
        let command = &response["command"];
        assert_eq!(command["accountId"], "account-a");
        assert_eq!(command["instrumentId"], "equity:test");
        assert_eq!(command["orderType"], "BASIC_STOP");
        assert_eq!(command["side"], "SELL");
        assert_eq!(command["requestedQuantityUnits"], 3);
        assert!(command["limitPriceRaw"].is_null());
        assert_eq!(command["triggerPriceRaw"], 95000);
        assert_eq!(command["protectionBps"], 5000000);
        assert_eq!(command["timeInForce"], "GTC");
        assert_eq!(command["generationId"], "0000000001");
        assert_eq!(command["idempotencyKey"], "ticket-1");
        assert_eq!(command["createdMoment"], 17);
        assert_eq!(command["globalSequenceNo"], 0);
        assert!(command["advancedSpec"].is_null());
        assert_eq!(command["marginLeverageHalfUnits"], 4);
        assert_eq!(command["fillPolicy"], "PARTIAL_CANCEL");
    }

    #[test]
    fn custom_and_advanced_modes_preserve_condition_fields_and_terms() {
        let custom = parse(&create_json(&custom_request()));
        assert_eq!(custom["status"], "CREATED");
        assert_eq!(custom["command"]["orderType"], "LIMIT");
        assert_eq!(custom["command"]["limitPriceRaw"], 123456);
        assert!(custom["command"]["triggerPriceRaw"].is_null());

        let advanced = parse(&create_json(&advanced_request()));
        assert_eq!(advanced["status"], "CREATED");
        let command = &advanced["command"];
        assert_eq!(command["marginLeverageHalfUnits"], 10);
        assert_eq!(command["advancedSpec"]["kind"], "TRAILING_STOP");
        assert_eq!(
            command["advancedSpec"]["trailing"]["activationPriceRaw"],
            108000
        );
        assert_eq!(
            command["advancedSpec"]["trailing"]["trailingDistanceBps"],
            5000000
        );
    }

    #[test]
    fn repeated_calls_are_stateless_and_byte_identical() {
        let request = advanced_request();
        assert_eq!(create_json(&request), create_json(&request));
    }

    #[test]
    fn missing_duplicate_unknown_and_nested_nullable_fields_fail_closed() {
        let missing = quoted_request().replace(r#","conditionalPriceRaw":null"#, "");
        assert_eq!(
            parse(&create_json(&missing))["diagnosticCode"],
            "SXB-ORDER-TICKET-REQUEST"
        );

        let duplicate =
            quoted_request().replace(r#""mode":"QUOTED""#, r#""mode":"QUOTED","mode":"QUOTED""#);
        assert_eq!(
            parse(&create_json(&duplicate))["diagnosticCode"],
            "SXB-ORDER-TICKET-REQUEST"
        );

        let unknown = quoted_request().replace(
            r#""advancedSpec":null"#,
            r#""advancedSpec":null,"extra":true"#,
        );
        assert_eq!(
            parse(&create_json(&unknown))["diagnosticCode"],
            "SXB-ORDER-TICKET-REQUEST"
        );

        let missing_nested = advanced_request().replace(r#","ocoGroupId":null"#, "");
        assert_eq!(
            parse(&create_json(&missing_nested))["diagnosticCode"],
            "SXB-ORDER-TICKET-REQUEST"
        );
    }

    #[test]
    fn invalid_domain_inputs_return_stable_ticket_diagnostics() {
        let crossed = quoted_request()
            .replace(r#""bidRaw":100000"#, r#""bidRaw":101000"#)
            .replace(r#""askRaw":101000"#, r#""askRaw":100000"#);
        assert_eq!(
            parse(&create_json(&crossed))["diagnosticCode"],
            "SXB-ORDER-TICKET-BID-ASK"
        );

        let negative_tick = quoted_request().replace(r#""marketTick":17"#, r#""marketTick":-1"#);
        assert_eq!(
            parse(&create_json(&negative_tick))["diagnosticCode"],
            "SXB-ORDER-TICKET-MARKET-TICK"
        );

        let zero_quantity =
            quoted_request().replace(r#""quantityUnits":3"#, r#""quantityUnits":0"#);
        assert_eq!(
            parse(&create_json(&zero_quantity))["diagnosticCode"],
            "SXB-ORDER-TICKET-QUANTITY"
        );

        let unknown_ticket =
            quoted_request().replace(r#""ticketType":"STOP_SELL""#, r#""ticketType":"BAD""#);
        assert_eq!(
            parse(&create_json(&unknown_ticket))["diagnosticCode"],
            "SXB-ORDER-TICKET-TYPE"
        );

        let bad_shape = quoted_request().replace(
            r#""conditionalPriceRaw":null"#,
            r#""conditionalPriceRaw":100000"#,
        );
        assert_eq!(
            parse(&create_json(&bad_shape))["diagnosticCode"],
            "SXB-ORDER-TICKET-QUOTE"
        );
    }
}
