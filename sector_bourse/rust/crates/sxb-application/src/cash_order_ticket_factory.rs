//! 现金订单票据工厂规则。
//!
//! 职责：把终端票据类型、已提交双边报价或显式条件字段映射为完整且已校验的
//! `OrderSubmissionCommandV1`，集中执行止损触发价整数舍入、价格边界钳制、高级条款、
//! 有效期和逐单杠杆校验。
//!
//! 边界与不变量：本模块只构造不可变命令值，不读取账户、市场、持久化或 JNI 状态，
//! 也不提交订单；所有拒绝必须在构造命令前完成，失败不得产生任何外部副作用。
//!
//! 最近修改：2026-12-22

use sxb_math::mul_div_half_away;
use sxb_orders::{
    AdvancedOrderKindV1, AdvancedOrderSpecV1, OrderError, OrderErrorCode, OrderFillPolicy,
    OrderSide, OrderSubmissionCommandV1, OrderType, TimeInForce, TrailingStopParametersV1,
};
use sxb_types::{
    GenerationId, MarginLeverageV1, Price, Quantity, RateBps, MAX_PRICE_RAW,
    RATE_BPS_RATIO_DENOMINATOR,
};

/// 票据工厂的稳定失败类别。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum CashOrderTicketFactoryErrorV1 {
    /// 请求模式不是 QUOTED、CUSTOM 或 ADVANCED。
    RequestMode,
    /// 票据类型不在九种受支持名称内。
    TicketType,
    /// 有效期不是 DAY 或 GTC。
    TimeInForce,
    /// 市场 tick 为负。
    MarketTick,
    /// 请求数量非正、超出数量范围或无法表示为规范数量。
    Quantity,
    /// 报价或条件价格为非正或超出价格上限。
    Price,
    /// 买价高于卖价。
    BidAskOrder,
    /// 请求模式对应的报价字段形状不一致。
    QuoteShape,
    /// 票据类型对应的条件价格或保护率字段组合不一致。
    ConditionalShape,
    /// 止损触发折扣超出规范基点范围。
    StopDiscountRate,
    /// 止损保护率超出规范基点范围或为负。
    StopProtectionRate,
    /// 逐单杠杆超出当前玩法范围。
    MarginLeverage,
    /// 保存代不是恰好十位 ASCII 十进制数字。
    GenerationId,
    /// 账户、标的或幂等键不符合可见 ASCII 标识符契约。
    OrderIdentity,
    /// 基础订单字段或创建时刻不符合订单命令契约。
    OrderFields,
    /// 高级条款的字段、时间、触发价或移动止损参数无效。
    AdvancedSpec,
    /// 止损触发价宽中间算术失败。
    Arithmetic,
}

impl CashOrderTicketFactoryErrorV1 {
    /// 返回稳定的 ABI 诊断码。
    #[must_use]
    pub const fn diagnostic_code(self) -> &'static str {
        match self {
            Self::RequestMode => "SXB-ORDER-TICKET-MODE",
            Self::TicketType => "SXB-ORDER-TICKET-TYPE",
            Self::TimeInForce => "SXB-ORDER-TICKET-TIME-IN-FORCE",
            Self::MarketTick => "SXB-ORDER-TICKET-MARKET-TICK",
            Self::Quantity => "SXB-ORDER-TICKET-QUANTITY",
            Self::Price => "SXB-ORDER-TICKET-PRICE",
            Self::BidAskOrder => "SXB-ORDER-TICKET-BID-ASK",
            Self::QuoteShape => "SXB-ORDER-TICKET-QUOTE",
            Self::ConditionalShape => "SXB-ORDER-TICKET-CONDITIONAL",
            Self::StopDiscountRate => "SXB-ORDER-TICKET-STOP-DISCOUNT",
            Self::StopProtectionRate => "SXB-ORDER-TICKET-STOP-PROTECTION",
            Self::MarginLeverage => "SXB-ORDER-TICKET-LEVERAGE",
            Self::GenerationId => "SXB-ORDER-TICKET-GENERATION",
            Self::OrderIdentity => "SXB-ORDER-TICKET-IDENTITY",
            Self::OrderFields => "SXB-ORDER-TICKET-FIELDS",
            Self::AdvancedSpec => "SXB-ORDER-TICKET-ADVANCED",
            Self::Arithmetic => "SXB-ORDER-TICKET-ARITHMETIC",
        }
    }
}

/// 已提交双边报价及终端止损配置的原始输入。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CashOrderTicketQuoteInputV1 {
    /// 已提交买价，规范价格原始单位。
    pub bid_raw: i64,
    /// 已提交卖价，规范价格原始单位。
    pub ask_raw: i64,
    /// 低于买价的止损触发折扣，规范基点原始单位。
    pub stop_trigger_discount_bps: i64,
    /// 触发后的止损保护率，规范基点原始单位。
    pub stop_protection_bps: i64,
}

/// 移动止损参数的原始输入。
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct CashOrderTicketTrailingStopInputV1 {
    /// 初始激活价格，规范价格原始单位。
    pub activation_price_raw: i64,
    /// 回撤或回升距离，规范基点原始单位。
    pub trailing_distance_bps: i64,
    /// 参考价继续推进所需的最小步长，规范基点原始单位。
    pub minimum_step_bps: i64,
}

/// 高级订单条款的原始输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CashOrderTicketAdvancedSpecInputV1 {
    /// 可空高级类型名称。
    pub kind: Option<String>,
    /// 可空明确到期时刻。
    pub expires_at_moment: Option<i64>,
    /// 可空 OCO 组标识。
    pub oco_group_id: Option<String>,
    /// 可空移动止损参数。
    pub trailing: Option<CashOrderTicketTrailingStopInputV1>,
}

/// 一次现金订单票据构造的全部原始输入。
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CashOrderTicketFactoryInputV1 {
    /// QUOTED、CUSTOM 或 ADVANCED。
    pub mode: String,
    /// 稳定账户标识。
    pub account_id: String,
    /// 工具标识。
    pub instrument_id: String,
    /// 十位保存代字符串。
    pub generation_id: String,
    /// 命令创建时刻对应的已提交市场 tick。
    pub market_tick: i64,
    /// 九种终端票据类型之一。
    pub ticket_type: String,
    /// 请求数量，单位为单位份额。
    pub quantity_units: i64,
    /// DAY 或 GTC。
    pub time_in_force: String,
    /// 稳定客户端幂等键。
    pub idempotency_key: String,
    /// 逐单杠杆半倍值。
    pub margin_leverage_half_units: i64,
    /// QUOTED 模式必须提供的双边报价。
    pub quote: Option<CashOrderTicketQuoteInputV1>,
    /// CUSTOM 与 ADVANCED 模式可空的自定义限价或止损触发价。
    pub conditional_price_raw: Option<i64>,
    /// CUSTOM 与 ADVANCED 模式可空的止损保护率。
    pub protection_bps: Option<i64>,
    /// ADVANCED 模式必须提供的高级条款。
    pub advanced_spec: Option<CashOrderTicketAdvancedSpecInputV1>,
}

/// 依据已提交报价构造现金订单提交命令。
pub fn create_cash_order_ticket(
    input: CashOrderTicketFactoryInputV1,
) -> Result<OrderSubmissionCommandV1, CashOrderTicketFactoryErrorV1> {
    let mode = parse_mode(input.mode.as_str())?;
    let definition = ticket_definition(input.ticket_type.as_str())?;
    let time_in_force = parse_time_in_force(input.time_in_force.as_str())?;
    if input.market_tick < 0 {
        return Err(CashOrderTicketFactoryErrorV1::MarketTick);
    }
    if input.quantity_units <= 0 {
        return Err(CashOrderTicketFactoryErrorV1::Quantity);
    }
    let quantity = Quantity::from_units(input.quantity_units)
        .map_err(|_| CashOrderTicketFactoryErrorV1::Quantity)?;
    let generation_id = GenerationId::parse(input.generation_id.as_str())
        .map_err(|_| CashOrderTicketFactoryErrorV1::GenerationId)?;
    let margin_leverage = MarginLeverageV1::from_half_units(input.margin_leverage_half_units)
        .map_err(|_| CashOrderTicketFactoryErrorV1::MarginLeverage)?;

    let fields = match mode {
        TicketRequestMode::Quoted => quoted_fields(&input, definition)?,
        TicketRequestMode::Custom => custom_fields(&input, definition, false)?,
        TicketRequestMode::Advanced => custom_fields(&input, definition, true)?,
    };
    let ResolvedTicketFields {
        limit_price,
        trigger_price,
        protection_bps,
        advanced_spec,
    } = fields;
    let advanced_present = advanced_spec.is_some();
    OrderSubmissionCommandV1::new_with_advanced_spec_leverage_and_fill_policy(
        input.account_id,
        input.instrument_id,
        definition.order_type,
        definition.side,
        quantity,
        limit_price,
        trigger_price,
        protection_bps,
        time_in_force,
        generation_id,
        input.idempotency_key,
        input.market_tick as u64,
        0,
        advanced_spec,
        margin_leverage,
        OrderFillPolicy::PartialCancel,
    )
    .map_err(|failure| map_order_error(failure, advanced_present))
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum TicketRequestMode {
    Quoted,
    Custom,
    Advanced,
}

fn parse_mode(value: &str) -> Result<TicketRequestMode, CashOrderTicketFactoryErrorV1> {
    match value {
        "QUOTED" => Ok(TicketRequestMode::Quoted),
        "CUSTOM" => Ok(TicketRequestMode::Custom),
        "ADVANCED" => Ok(TicketRequestMode::Advanced),
        _ => Err(CashOrderTicketFactoryErrorV1::RequestMode),
    }
}

fn parse_time_in_force(value: &str) -> Result<TimeInForce, CashOrderTicketFactoryErrorV1> {
    match value {
        "DAY" => Ok(TimeInForce::Day),
        "GTC" => Ok(TimeInForce::Gtc),
        _ => Err(CashOrderTicketFactoryErrorV1::TimeInForce),
    }
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum TicketShape {
    Market,
    Limit,
    StopSell,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
enum LimitSource {
    Bid,
    Ask,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
struct TicketDefinition {
    order_type: OrderType,
    side: OrderSide,
    shape: TicketShape,
    limit_source: Option<LimitSource>,
}

const fn market_ticket(order_type: OrderType, side: OrderSide) -> TicketDefinition {
    TicketDefinition {
        order_type,
        side,
        shape: TicketShape::Market,
        limit_source: None,
    }
}

const fn limit_ticket(
    order_type: OrderType,
    side: OrderSide,
    limit_source: LimitSource,
) -> TicketDefinition {
    TicketDefinition {
        order_type,
        side,
        shape: TicketShape::Limit,
        limit_source: Some(limit_source),
    }
}

fn ticket_definition(name: &str) -> Result<TicketDefinition, CashOrderTicketFactoryErrorV1> {
    match name {
        "MARKET_BUY" => Ok(market_ticket(OrderType::Market, OrderSide::Buy)),
        "MARKET_SELL" => Ok(market_ticket(OrderType::Market, OrderSide::Sell)),
        "LIMIT_BUY" => Ok(limit_ticket(
            OrderType::Limit,
            OrderSide::Buy,
            LimitSource::Bid,
        )),
        "LIMIT_SELL" => Ok(limit_ticket(
            OrderType::Limit,
            OrderSide::Sell,
            LimitSource::Ask,
        )),
        "STOP_SELL" => Ok(TicketDefinition {
            order_type: OrderType::BasicStop,
            side: OrderSide::Sell,
            shape: TicketShape::StopSell,
            limit_source: None,
        }),
        "OPEN_SHORT_MARKET" => Ok(market_ticket(OrderType::Market, OrderSide::Sell)),
        "OPEN_SHORT_LIMIT" => Ok(limit_ticket(
            OrderType::Limit,
            OrderSide::Sell,
            LimitSource::Bid,
        )),
        "CLOSE_SHORT_MARKET" => Ok(market_ticket(OrderType::Market, OrderSide::Buy)),
        "CLOSE_SHORT_LIMIT" => Ok(limit_ticket(
            OrderType::Limit,
            OrderSide::Buy,
            LimitSource::Ask,
        )),
        _ => Err(CashOrderTicketFactoryErrorV1::TicketType),
    }
}

struct ResolvedTicketFields {
    limit_price: Option<Price>,
    trigger_price: Option<Price>,
    protection_bps: Option<RateBps>,
    advanced_spec: Option<AdvancedOrderSpecV1>,
}

fn quoted_fields(
    input: &CashOrderTicketFactoryInputV1,
    definition: TicketDefinition,
) -> Result<ResolvedTicketFields, CashOrderTicketFactoryErrorV1> {
    if input.conditional_price_raw.is_some()
        || input.protection_bps.is_some()
        || input.advanced_spec.is_some()
    {
        return Err(CashOrderTicketFactoryErrorV1::QuoteShape);
    }
    let quote = input
        .quote
        .ok_or(CashOrderTicketFactoryErrorV1::QuoteShape)?;
    let bid = Price::from_raw(quote.bid_raw).map_err(|_| CashOrderTicketFactoryErrorV1::Price)?;
    let ask = Price::from_raw(quote.ask_raw).map_err(|_| CashOrderTicketFactoryErrorV1::Price)?;
    if bid.raw() > ask.raw() {
        return Err(CashOrderTicketFactoryErrorV1::BidAskOrder);
    }
    let stop_discount = RateBps::from_minor_units(quote.stop_trigger_discount_bps)
        .map_err(|_| CashOrderTicketFactoryErrorV1::StopDiscountRate)?;
    let stop_protection = RateBps::from_minor_units(quote.stop_protection_bps)
        .map_err(|_| CashOrderTicketFactoryErrorV1::StopProtectionRate)?;

    match definition.shape {
        TicketShape::Market => Ok(ResolvedTicketFields {
            limit_price: None,
            trigger_price: None,
            protection_bps: None,
            advanced_spec: None,
        }),
        TicketShape::Limit => {
            let limit = match definition.limit_source {
                Some(LimitSource::Bid) => bid,
                Some(LimitSource::Ask) => ask,
                None => return Err(CashOrderTicketFactoryErrorV1::TicketType),
            };
            Ok(ResolvedTicketFields {
                limit_price: Some(limit),
                trigger_price: None,
                protection_bps: None,
                advanced_spec: None,
            })
        }
        TicketShape::StopSell => {
            if stop_protection.minor_units() < 0 {
                return Err(CashOrderTicketFactoryErrorV1::StopProtectionRate);
            }
            let trigger_raw = basic_stop_trigger_raw(bid.raw(), stop_discount.minor_units())?;
            let trigger = Price::from_raw(trigger_raw)
                .map_err(|_| CashOrderTicketFactoryErrorV1::Arithmetic)?;
            Ok(ResolvedTicketFields {
                limit_price: None,
                trigger_price: Some(trigger),
                protection_bps: Some(stop_protection),
                advanced_spec: None,
            })
        }
    }
}

fn custom_fields(
    input: &CashOrderTicketFactoryInputV1,
    definition: TicketDefinition,
    advanced: bool,
) -> Result<ResolvedTicketFields, CashOrderTicketFactoryErrorV1> {
    if input.quote.is_some() {
        return Err(CashOrderTicketFactoryErrorV1::QuoteShape);
    }
    let conditional = input
        .conditional_price_raw
        .map(Price::from_raw)
        .transpose()
        .map_err(|_| CashOrderTicketFactoryErrorV1::Price)?;
    let protection = input
        .protection_bps
        .map(RateBps::from_minor_units)
        .transpose()
        .map_err(|_| CashOrderTicketFactoryErrorV1::StopProtectionRate)?;
    let advanced_spec = if advanced {
        Some(build_advanced_spec(
            input
                .advanced_spec
                .as_ref()
                .ok_or(CashOrderTicketFactoryErrorV1::AdvancedSpec)?,
        )?)
    } else {
        if input.advanced_spec.is_some() {
            return Err(CashOrderTicketFactoryErrorV1::AdvancedSpec);
        }
        None
    };

    match definition.shape {
        TicketShape::Market => {
            if conditional.is_some() || protection.is_some() {
                return Err(CashOrderTicketFactoryErrorV1::ConditionalShape);
            }
            Ok(ResolvedTicketFields {
                limit_price: None,
                trigger_price: None,
                protection_bps: None,
                advanced_spec,
            })
        }
        TicketShape::Limit => {
            if conditional.is_none() || protection.is_some() {
                return Err(CashOrderTicketFactoryErrorV1::ConditionalShape);
            }
            Ok(ResolvedTicketFields {
                limit_price: conditional,
                trigger_price: None,
                protection_bps: None,
                advanced_spec,
            })
        }
        TicketShape::StopSell => {
            let protection = protection.ok_or(CashOrderTicketFactoryErrorV1::ConditionalShape)?;
            if protection.minor_units() < 0 {
                return Err(CashOrderTicketFactoryErrorV1::StopProtectionRate);
            }
            let trigger = conditional.ok_or(CashOrderTicketFactoryErrorV1::ConditionalShape)?;
            Ok(ResolvedTicketFields {
                limit_price: None,
                trigger_price: Some(trigger),
                protection_bps: Some(protection),
                advanced_spec,
            })
        }
    }
}

fn build_advanced_spec(
    input: &CashOrderTicketAdvancedSpecInputV1,
) -> Result<AdvancedOrderSpecV1, CashOrderTicketFactoryErrorV1> {
    let kind = match input.kind.as_deref() {
        None => None,
        Some("TAKE_PROFIT") => Some(AdvancedOrderKindV1::TakeProfit),
        Some("TRAILING_STOP") => Some(AdvancedOrderKindV1::TrailingStop),
        Some(_) => return Err(CashOrderTicketFactoryErrorV1::AdvancedSpec),
    };
    let expires_at_moment = input
        .expires_at_moment
        .map(|value| u64::try_from(value).map_err(|_| CashOrderTicketFactoryErrorV1::AdvancedSpec))
        .transpose()?;
    let trailing = input
        .trailing
        .map(|value| {
            let activation_price = Price::from_raw(value.activation_price_raw)
                .map_err(|_| CashOrderTicketFactoryErrorV1::AdvancedSpec)?;
            let trailing_distance = RateBps::from_minor_units(value.trailing_distance_bps)
                .map_err(|_| CashOrderTicketFactoryErrorV1::AdvancedSpec)?;
            let minimum_step = RateBps::from_minor_units(value.minimum_step_bps)
                .map_err(|_| CashOrderTicketFactoryErrorV1::AdvancedSpec)?;
            TrailingStopParametersV1::new(activation_price, trailing_distance, minimum_step)
                .map_err(|_| CashOrderTicketFactoryErrorV1::AdvancedSpec)
        })
        .transpose()?;
    AdvancedOrderSpecV1::new(
        kind,
        expires_at_moment,
        input.oco_group_id.clone(),
        trailing,
    )
    .map_err(|_| CashOrderTicketFactoryErrorV1::AdvancedSpec)
}

fn map_order_error(failure: OrderError, advanced: bool) -> CashOrderTicketFactoryErrorV1 {
    match failure.code() {
        OrderErrorCode::InvalidIdentifier => CashOrderTicketFactoryErrorV1::OrderIdentity,
        OrderErrorCode::InvalidQuantity => CashOrderTicketFactoryErrorV1::Quantity,
        OrderErrorCode::InvalidOrderShape
        | OrderErrorCode::InvalidPolicy
        | OrderErrorCode::NegativeValue
        | OrderErrorCode::Overflow
            if advanced =>
        {
            CashOrderTicketFactoryErrorV1::AdvancedSpec
        }
        OrderErrorCode::InvalidOrderShape
        | OrderErrorCode::InvalidPolicy
        | OrderErrorCode::NegativeValue
        | OrderErrorCode::Overflow => CashOrderTicketFactoryErrorV1::OrderFields,
        _ => CashOrderTicketFactoryErrorV1::OrderFields,
    }
}

fn basic_stop_trigger_raw(
    bid_raw: i64,
    discount_minor_units: i64,
) -> Result<i64, CashOrderTicketFactoryErrorV1> {
    let remaining_ratio = RATE_BPS_RATIO_DENOMINATOR
        .checked_sub(discount_minor_units)
        .ok_or(CashOrderTicketFactoryErrorV1::Arithmetic)?;
    let raw = mul_div_half_away(bid_raw, remaining_ratio, RATE_BPS_RATIO_DENOMINATOR)
        .map_err(|_| CashOrderTicketFactoryErrorV1::Arithmetic)?;
    Ok(raw.clamp(1, MAX_PRICE_RAW))
}

#[cfg(test)]
mod tests {
    use super::{
        basic_stop_trigger_raw, create_cash_order_ticket, CashOrderTicketAdvancedSpecInputV1,
        CashOrderTicketFactoryErrorV1, CashOrderTicketFactoryInputV1, CashOrderTicketQuoteInputV1,
        CashOrderTicketTrailingStopInputV1,
    };
    use sxb_orders::{AdvancedOrderKindV1, OrderFillPolicy, OrderSide, OrderType, TimeInForce};
    use sxb_types::{MAX_PRICE_RAW, RATE_BPS_RATIO_DENOMINATOR};

    const ACCOUNT: &str = "account-a";
    const INSTRUMENT: &str = "equity:test";
    const GENERATION: &str = "0000000001";
    const IDEMPOTENCY: &str = "ticket-1";
    const BID: i64 = 100_000;
    const ASK: i64 = 101_000;

    fn quoted(ticket_type: &str, duration: &str, leverage: i64) -> CashOrderTicketFactoryInputV1 {
        CashOrderTicketFactoryInputV1 {
            mode: "QUOTED".to_owned(),
            account_id: ACCOUNT.to_owned(),
            instrument_id: INSTRUMENT.to_owned(),
            generation_id: GENERATION.to_owned(),
            market_tick: 17,
            ticket_type: ticket_type.to_owned(),
            quantity_units: 3,
            time_in_force: duration.to_owned(),
            idempotency_key: IDEMPOTENCY.to_owned(),
            margin_leverage_half_units: leverage,
            quote: Some(CashOrderTicketQuoteInputV1 {
                bid_raw: BID,
                ask_raw: ASK,
                stop_trigger_discount_bps: 5_000_000,
                stop_protection_bps: 5_000_000,
            }),
            conditional_price_raw: None,
            protection_bps: None,
            advanced_spec: None,
        }
    }

    fn custom(
        ticket_type: &str,
        conditional: Option<i64>,
        protection: Option<i64>,
    ) -> CashOrderTicketFactoryInputV1 {
        CashOrderTicketFactoryInputV1 {
            mode: "CUSTOM".to_owned(),
            account_id: ACCOUNT.to_owned(),
            instrument_id: INSTRUMENT.to_owned(),
            generation_id: GENERATION.to_owned(),
            market_tick: 17,
            ticket_type: ticket_type.to_owned(),
            quantity_units: 4,
            time_in_force: "GTC".to_owned(),
            idempotency_key: IDEMPOTENCY.to_owned(),
            margin_leverage_half_units: 4,
            quote: None,
            conditional_price_raw: conditional,
            protection_bps: protection,
            advanced_spec: None,
        }
    }

    #[test]
    fn quoted_mode_maps_all_nine_ticket_types_without_field_drift() {
        let cases = [
            ("MARKET_BUY", OrderType::Market, OrderSide::Buy, None, None),
            (
                "MARKET_SELL",
                OrderType::Market,
                OrderSide::Sell,
                None,
                None,
            ),
            (
                "LIMIT_BUY",
                OrderType::Limit,
                OrderSide::Buy,
                Some(BID),
                None,
            ),
            (
                "LIMIT_SELL",
                OrderType::Limit,
                OrderSide::Sell,
                Some(ASK),
                None,
            ),
            (
                "STOP_SELL",
                OrderType::BasicStop,
                OrderSide::Sell,
                None,
                Some(95_000),
            ),
            (
                "OPEN_SHORT_MARKET",
                OrderType::Market,
                OrderSide::Sell,
                None,
                None,
            ),
            (
                "OPEN_SHORT_LIMIT",
                OrderType::Limit,
                OrderSide::Sell,
                Some(BID),
                None,
            ),
            (
                "CLOSE_SHORT_MARKET",
                OrderType::Market,
                OrderSide::Buy,
                None,
                None,
            ),
            (
                "CLOSE_SHORT_LIMIT",
                OrderType::Limit,
                OrderSide::Buy,
                Some(ASK),
                None,
            ),
        ];
        for (name, order_type, side, limit, trigger) in cases {
            for (duration, expected_duration) in
                [("GTC", TimeInForce::Gtc), ("DAY", TimeInForce::Day)]
            {
                let command = create_cash_order_ticket(quoted(name, duration, 4)).expect(name);
                assert_eq!(command.order_type(), order_type, "{name}");
                assert_eq!(command.side(), side, "{name}");
                assert_eq!(
                    command.limit_price().map(|price| price.raw()),
                    limit,
                    "{name}"
                );
                assert_eq!(
                    command.trigger_price().map(|price| price.raw()),
                    trigger,
                    "{name}"
                );
                assert_eq!(command.time_in_force(), expected_duration, "{name}");
                assert_eq!(
                    command.fill_policy(),
                    OrderFillPolicy::PartialCancel,
                    "{name}"
                );
                assert_eq!(command.global_sequence_no(), 0, "{name}");
                assert!(command.advanced_spec().is_none(), "{name}");
            }
        }
    }

    #[test]
    fn custom_mode_maps_all_nine_ticket_types_with_exact_conditional_fields() {
        let cases = [
            ("MARKET_BUY", OrderType::Market, OrderSide::Buy, None, None),
            (
                "MARKET_SELL",
                OrderType::Market,
                OrderSide::Sell,
                None,
                None,
            ),
            (
                "LIMIT_BUY",
                OrderType::Limit,
                OrderSide::Buy,
                Some(123_456),
                None,
            ),
            (
                "LIMIT_SELL",
                OrderType::Limit,
                OrderSide::Sell,
                Some(123_456),
                None,
            ),
            (
                "STOP_SELL",
                OrderType::BasicStop,
                OrderSide::Sell,
                Some(91_234),
                Some(2_500_000),
            ),
            (
                "OPEN_SHORT_MARKET",
                OrderType::Market,
                OrderSide::Sell,
                None,
                None,
            ),
            (
                "OPEN_SHORT_LIMIT",
                OrderType::Limit,
                OrderSide::Sell,
                Some(123_456),
                None,
            ),
            (
                "CLOSE_SHORT_MARKET",
                OrderType::Market,
                OrderSide::Buy,
                None,
                None,
            ),
            (
                "CLOSE_SHORT_LIMIT",
                OrderType::Limit,
                OrderSide::Buy,
                Some(123_456),
                None,
            ),
        ];
        for (name, order_type, side, conditional, protection) in cases {
            let command =
                create_cash_order_ticket(custom(name, conditional, protection)).expect(name);
            assert_eq!(command.order_type(), order_type, "{name}");
            assert_eq!(command.side(), side, "{name}");
            assert_eq!(
                command.limit_price().map(|price| price.raw()),
                (order_type == OrderType::Limit).then_some(123_456),
                "{name}"
            );
            assert_eq!(
                command.trigger_price().map(|price| price.raw()),
                (order_type == OrderType::BasicStop).then_some(91_234),
                "{name}"
            );
            assert_eq!(
                command.protection_bps().map(|rate| rate.minor_units()),
                protection,
                "{name}"
            );
        }
    }

    #[test]
    fn quoted_stop_uses_half_up_rounding_and_clamps_price_bounds() {
        assert_eq!(basic_stop_trigger_raw(BID, 5_000_000), Ok(95_000));
        assert_eq!(
            basic_stop_trigger_raw(3, RATE_BPS_RATIO_DENOMINATOR / 2),
            Ok(2)
        );
        assert_eq!(
            basic_stop_trigger_raw(3, RATE_BPS_RATIO_DENOMINATOR / 2 + 1),
            Ok(1)
        );
        assert_eq!(basic_stop_trigger_raw(1, 99_999_999), Ok(1));
        assert_eq!(
            basic_stop_trigger_raw(MAX_PRICE_RAW, -RATE_BPS_RATIO_DENOMINATOR),
            Ok(MAX_PRICE_RAW)
        );
        assert_eq!(
            basic_stop_trigger_raw(MAX_PRICE_RAW, RATE_BPS_RATIO_DENOMINATOR),
            Ok(1)
        );

        let mut maximum = quoted("STOP_SELL", "DAY", 4);
        maximum.quote = Some(CashOrderTicketQuoteInputV1 {
            bid_raw: MAX_PRICE_RAW,
            ask_raw: MAX_PRICE_RAW,
            stop_trigger_discount_bps: -RATE_BPS_RATIO_DENOMINATOR,
            stop_protection_bps: 5_000_000,
        });
        let clamped = create_cash_order_ticket(maximum).expect("upper clamp");
        assert_eq!(
            clamped.trigger_price().map(|price| price.raw()),
            Some(MAX_PRICE_RAW)
        );

        let mut minimum = quoted("STOP_SELL", "GTC", 4);
        minimum.quote = Some(CashOrderTicketQuoteInputV1 {
            bid_raw: 1,
            ask_raw: 1,
            stop_trigger_discount_bps: RATE_BPS_RATIO_DENOMINATOR / 2,
            stop_protection_bps: 0,
        });
        let clamped = create_cash_order_ticket(minimum).expect("lower clamp");
        assert_eq!(clamped.trigger_price().map(|price| price.raw()), Some(1));
    }

    #[test]
    fn custom_mode_validates_each_ticket_field_shape() {
        let limit =
            create_cash_order_ticket(custom("LIMIT_SELL", Some(123_456), None)).expect("limit");
        assert_eq!(limit.order_type(), OrderType::Limit);
        assert_eq!(limit.side(), OrderSide::Sell);
        assert_eq!(limit.limit_price().map(|price| price.raw()), Some(123_456));

        let stop = create_cash_order_ticket(custom("STOP_SELL", Some(91_234), Some(2_500_000)))
            .expect("stop");
        assert_eq!(stop.order_type(), OrderType::BasicStop);
        assert_eq!(stop.trigger_price().map(|price| price.raw()), Some(91_234));
        assert_eq!(
            stop.protection_bps().map(|rate| rate.minor_units()),
            Some(2_500_000)
        );

        assert_eq!(
            create_cash_order_ticket(custom("MARKET_BUY", Some(10_000), None)),
            Err(CashOrderTicketFactoryErrorV1::ConditionalShape)
        );
        assert_eq!(
            create_cash_order_ticket(custom("LIMIT_BUY", None, None)),
            Err(CashOrderTicketFactoryErrorV1::ConditionalShape)
        );
        assert_eq!(
            create_cash_order_ticket(custom("STOP_SELL", Some(10_000), None)),
            Err(CashOrderTicketFactoryErrorV1::ConditionalShape)
        );
        assert_eq!(
            create_cash_order_ticket(custom("STOP_SELL", Some(10_000), Some(-1))),
            Err(CashOrderTicketFactoryErrorV1::StopProtectionRate)
        );
    }

    #[test]
    fn advanced_mode_preserves_gtd_take_profit_trailing_and_leverage() {
        let mut gtd = custom("STOP_SELL", Some(90_000), Some(5_000_000));
        gtd.mode = "ADVANCED".to_owned();
        // 20 个半倍单位就是 10.0x 新硬上限；21 个（10.5x）随后必须在票据构造处拒绝，
        // 防止只改配置默认值却仍让订单工厂沿用旧的 5.0x 边界。
        gtd.margin_leverage_half_units = 20;
        gtd.advanced_spec = Some(CashOrderTicketAdvancedSpecInputV1 {
            kind: None,
            expires_at_moment: Some(123),
            oco_group_id: None,
            trailing: None,
        });
        let gtd_command = create_cash_order_ticket(gtd).expect("gtd");
        assert_eq!(gtd_command.margin_leverage().half_units(), 20);
        assert_eq!(
            gtd_command
                .advanced_spec()
                .and_then(|spec| spec.expires_at_moment()),
            Some(123)
        );

        let mut take_profit = custom("STOP_SELL", Some(110_000), Some(5_000_000));
        take_profit.mode = "ADVANCED".to_owned();
        take_profit.advanced_spec = Some(CashOrderTicketAdvancedSpecInputV1 {
            kind: Some("TAKE_PROFIT".to_owned()),
            expires_at_moment: None,
            oco_group_id: Some("pair-a".to_owned()),
            trailing: None,
        });
        let take_profit_command = create_cash_order_ticket(take_profit).expect("take profit");
        let spec = take_profit_command.advanced_spec().expect("advanced spec");
        assert_eq!(spec.kind(), Some(AdvancedOrderKindV1::TakeProfit));
        assert_eq!(spec.oco_group_id(), Some("pair-a"));

        let mut trailing = custom("STOP_SELL", Some(108_000), Some(5_000_000));
        trailing.mode = "ADVANCED".to_owned();
        trailing.advanced_spec = Some(CashOrderTicketAdvancedSpecInputV1 {
            kind: Some("TRAILING_STOP".to_owned()),
            expires_at_moment: None,
            oco_group_id: None,
            trailing: Some(CashOrderTicketTrailingStopInputV1 {
                activation_price_raw: 108_000,
                trailing_distance_bps: 5_000_000,
                minimum_step_bps: 50_000,
            }),
        });
        let trailing_command = create_cash_order_ticket(trailing).expect("trailing");
        assert_eq!(
            trailing_command
                .advanced_spec()
                .and_then(|spec| spec.kind()),
            Some(AdvancedOrderKindV1::TrailingStop)
        );
    }

    #[test]
    fn invalid_quotes_identity_quantity_dates_and_advanced_terms_fail_closed() {
        let mut zero = quoted("MARKET_BUY", "GTC", 4);
        zero.quantity_units = 0;
        assert_eq!(
            create_cash_order_ticket(zero),
            Err(CashOrderTicketFactoryErrorV1::Quantity)
        );

        let mut crossed = quoted("LIMIT_BUY", "GTC", 4);
        crossed.quote.as_mut().expect("quote").bid_raw = ASK;
        crossed.quote.as_mut().expect("quote").ask_raw = BID;
        assert_eq!(
            create_cash_order_ticket(crossed),
            Err(CashOrderTicketFactoryErrorV1::BidAskOrder)
        );

        let mut negative_tick = quoted("MARKET_BUY", "GTC", 4);
        negative_tick.market_tick = -1;
        assert_eq!(
            create_cash_order_ticket(negative_tick),
            Err(CashOrderTicketFactoryErrorV1::MarketTick)
        );

        let mut bad_leverage = quoted("MARKET_BUY", "GTC", 21);
        bad_leverage.market_tick = 0;
        assert_eq!(
            create_cash_order_ticket(bad_leverage),
            Err(CashOrderTicketFactoryErrorV1::MarginLeverage)
        );

        let mut wrong_shape = quoted("MARKET_BUY", "GTC", 4);
        wrong_shape.conditional_price_raw = Some(BID);
        assert_eq!(
            create_cash_order_ticket(wrong_shape),
            Err(CashOrderTicketFactoryErrorV1::QuoteShape)
        );

        let mut invalid_advanced = custom("STOP_SELL", Some(90_000), Some(5_000_000));
        invalid_advanced.mode = "ADVANCED".to_owned();
        invalid_advanced.advanced_spec = Some(CashOrderTicketAdvancedSpecInputV1 {
            kind: Some("TRAILING_STOP".to_owned()),
            expires_at_moment: None,
            oco_group_id: None,
            trailing: None,
        });
        assert_eq!(
            create_cash_order_ticket(invalid_advanced),
            Err(CashOrderTicketFactoryErrorV1::AdvancedSpec)
        );

        let mut bad_account = quoted("MARKET_BUY", "GTC", 4);
        bad_account.account_id = "contains space".to_owned();
        assert_eq!(
            create_cash_order_ticket(bad_account),
            Err(CashOrderTicketFactoryErrorV1::OrderIdentity)
        );
    }
}
