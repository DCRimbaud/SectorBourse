/*
 * 职责：把终端票据输入序列化为无状态 ABI134 请求，并严格重建 Rust 返回的现金订单命令。
 * 边界：票据类型映射、字段组合校验、止损舍入、价格钳制、杠杆与高级条款错误只在 Rust 计算；
 * 本类仅做协议字段复制、原生桥调用、严格 JSON 校验和不可变 DTO 构造，不保留回退公式。
 * 失败语义：Rust 拒绝转为 IllegalArgumentException；原生不可用、畸形响应或 DTO 不闭合
 * 一律转为 IllegalStateException，绝不提交、修改或伪造订单状态。
 */
package org.sectorbourse.adapters.starsector.trading;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeOperationContextV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedInvocationV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.AdvancedOrderSpecV1;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbCashOrderTicketFactoryAdvancedSpecRequestV1T;
import sxb.protocol.SxbCashOrderTicketFactoryAdvancedSpecViewV1T;
import sxb.protocol.SxbCashOrderTicketFactoryCommandViewV1T;
import sxb.protocol.SxbCashOrderTicketFactoryQuoteRequestV1T;
import sxb.protocol.SxbCashOrderTicketFactoryTrailingStopRequestV1T;
import sxb.protocol.SxbCashOrderTicketFactoryTrailingStopViewV1T;
import sxb.protocol.SxbOp134CreateCashOrderTicketRequestV1T;

/** 使用 Rust ABI134 构造终端支持的现金订单 ticket。 */
public final class CashOrderTicketFactoryV1 {
  @FunctionalInterface
  interface Delivery {
    ResponseEnvelopeV1T invoke(SxbOp134CreateCashOrderTicketRequestV1T request);
  }

  private static final Delivery NATIVE_DELIVERY =
      request ->
          LiveRuntimeTypedInvocationV1.invoke(
              LiveOperation.CREATE_CASH_ORDER_TICKET,
              request,
              LiveRuntimeOperationContextV1.Origin.OBSERVER,
              "cash-order-ticket:" + request.getIdempotencyKey());

  private CashOrderTicketFactoryV1() {}

  /** 终端稳定暴露给玩家的现金订单 ticket 类型。 */
  public enum TicketType {
    /** 按当前卖价买入。 */
    MARKET_BUY,

    /** 按当前买价卖出已持有单位。 */
    MARKET_SELL,

    /** 以已提交买价挂买单。 */
    LIMIT_BUY,

    /** 以已提交卖价挂卖单。 */
    LIMIT_SELL,

    /** 使用配置折扣和保护率保护已持有单位。 */
    STOP_SELL,

    /** 按当前买价开立空头。 */
    OPEN_SHORT_MARKET,

    /** 以已提交买价挂空头开仓单。 */
    OPEN_SHORT_LIMIT,

    /** 按当前卖价买入回补空头。 */
    CLOSE_SHORT_MARKET,

    /** 以已提交卖价挂空头回补单。 */
    CLOSE_SHORT_LIMIT
  }

  /**
   * 使用已提交报价证据创建不可变订单命令。
   *
   * @param accountId 稳定玩家账户身份
   * @param instrumentId 已提交工具身份
   * @param generationId 活动代际身份
   * @param marketTick 命令创建时刻的已提交市场 tick
   * @param bid 已提交 bid 价格
   * @param ask 已提交 ask 价格
   * @param ticketType 玩家可见 ticket 类型
   * @param quantity 严格为正的请求数量
   * @param idempotencyKey 稳定客户端幂等 key
   * @return Rust 已校验的不可变订单命令
   */
  public static OrderSubmissionCommandV1 create(
      String accountId,
      String instrumentId,
      GenerationId generationId,
      long marketTick,
      Price bid,
      Price ask,
      TicketType ticketType,
      long quantity,
      String idempotencyKey) {
    return create(
        accountId,
        instrumentId,
        generationId,
        marketTick,
        bid,
        ask,
        ticketType,
        quantity,
        idempotencyKey,
        TimeInForce.GTC,
        TerminalTradingSettingsV1.defaults(),
        MarginLeverageV1.defaults());
  }

  /**
   * 使用显式 DAY 或 GTC 有效期创建不可变订单命令。
   *
   * @param accountId 稳定玩家账户身份
   * @param instrumentId 已提交工具身份
   * @param generationId 活动代际身份
   * @param marketTick 命令创建时刻的已提交市场 tick
   * @param bid 已提交 bid 价格
   * @param ask 已提交 ask 价格
   * @param ticketType 玩家可见 ticket 类型
   * @param quantity 严格为正的请求数量
   * @param idempotencyKey 稳定客户端幂等 key
   * @param timeInForce DAY 或 GTC 有效期
   * @return Rust 已校验的不可变订单命令
   */
  public static OrderSubmissionCommandV1 create(
      String accountId,
      String instrumentId,
      GenerationId generationId,
      long marketTick,
      Price bid,
      Price ask,
      TicketType ticketType,
      long quantity,
      String idempotencyKey,
      TimeInForce timeInForce) {
    return create(
        accountId,
        instrumentId,
        generationId,
        marketTick,
        bid,
        ask,
        ticketType,
        quantity,
        idempotencyKey,
        timeInForce,
        TerminalTradingSettingsV1.defaults(),
        MarginLeverageV1.defaults());
  }

  /**
   * 使用显式有效期和玩家止损设置创建不可变订单命令。
   *
   * @param accountId 稳定玩家账户身份
   * @param instrumentId 已提交工具身份
   * @param generationId 活动代际身份
   * @param marketTick 命令创建时刻的已提交市场 tick
   * @param bid 已提交 bid 价格
   * @param ask 已提交 ask 价格
   * @param ticketType 玩家可见 ticket 类型
   * @param quantity 严格为正的请求数量
   * @param idempotencyKey 稳定客户端幂等 key
   * @param timeInForce DAY 或 GTC 有效期
   * @param settings 不可变玩家交易设置
   * @return Rust 已校验的不可变订单命令
   */
  public static OrderSubmissionCommandV1 create(
      String accountId,
      String instrumentId,
      GenerationId generationId,
      long marketTick,
      Price bid,
      Price ask,
      TicketType ticketType,
      long quantity,
      String idempotencyKey,
      TimeInForce timeInForce,
      TerminalTradingSettingsV1 settings) {
    return create(
        accountId,
        instrumentId,
        generationId,
        marketTick,
        bid,
        ask,
        ticketType,
        quantity,
        idempotencyKey,
        timeInForce,
        settings,
        MarginLeverageV1.defaults());
  }

  /**
   * 使用显式有效期、玩家止损设置和逐单杠杆创建命令。
   *
   * @param accountId 稳定账户身份
   * @param instrumentId 已提交工具身份
   * @param generationId 活动代际
   * @param marketTick 已提交市场 tick
   * @param bid 已提交 bid
   * @param ask 已提交 ask
   * @param ticketType 票据类型
   * @param quantity 正数量
   * @param idempotencyKey 稳定幂等键
   * @param timeInForce DAY 或 GTC
   * @param settings 终端设置
   * @param marginLeverage 逐单杠杆
   * @return Rust 已校验的不可变订单命令
   */
  public static OrderSubmissionCommandV1 create(
      String accountId,
      String instrumentId,
      GenerationId generationId,
      long marketTick,
      Price bid,
      Price ask,
      TicketType ticketType,
      long quantity,
      String idempotencyKey,
      TimeInForce timeInForce,
      TerminalTradingSettingsV1 settings,
      MarginLeverageV1 marginLeverage) {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(bid, "bid");
    Objects.requireNonNull(ask, "ask");
    Objects.requireNonNull(ticketType, "ticketType");
    Objects.requireNonNull(idempotencyKey, "idempotencyKey");
    Objects.requireNonNull(timeInForce, "timeInForce");
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(marginLeverage, "marginLeverage");
    SxbOp134CreateCashOrderTicketRequestV1T request =
        quotedRequestJson(
            accountId,
            instrumentId,
            generationId,
            marketTick,
            bid,
            ask,
            ticketType,
            quantity,
            idempotencyKey,
            timeInForce,
            settings,
            marginLeverage);
    return execute(NATIVE_DELIVERY, request);
  }

  /**
   * 使用显式条件价格和保护率创建基础票据。
   *
   * @param accountId 稳定玩家账户身份
   * @param instrumentId 已提交工具身份
   * @param generationId 活动代际身份
   * @param marketTick 命令创建时刻的已提交市场 tick
   * @param ticketType 玩家可见 ticket 类型
   * @param quantity 严格为正的请求数量
   * @param conditionalPrice 自定义限价或止损触发价；不适用时为 {@code null}
   * @param protectionBps 止损保护率；不适用时为 {@code null}
   * @param timeInForce DAY 或 GTC 有效期
   * @param idempotencyKey 稳定客户端幂等 key
   * @return Rust 已校验的不可变订单命令
   */
  public static OrderSubmissionCommandV1 createCustom(
      String accountId,
      String instrumentId,
      GenerationId generationId,
      long marketTick,
      TicketType ticketType,
      long quantity,
      Price conditionalPrice,
      RateBps protectionBps,
      TimeInForce timeInForce,
      String idempotencyKey) {
    return createCustom(
        accountId,
        instrumentId,
        generationId,
        marketTick,
        ticketType,
        quantity,
        conditionalPrice,
        protectionBps,
        timeInForce,
        idempotencyKey,
        MarginLeverageV1.defaults());
  }

  /** 使用逐单杠杆创建自定义基础票据。 */
  public static OrderSubmissionCommandV1 createCustom(
      String accountId,
      String instrumentId,
      GenerationId generationId,
      long marketTick,
      TicketType ticketType,
      long quantity,
      Price conditionalPrice,
      RateBps protectionBps,
      TimeInForce timeInForce,
      String idempotencyKey,
      MarginLeverageV1 marginLeverage) {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(ticketType, "ticketType");
    Objects.requireNonNull(idempotencyKey, "idempotencyKey");
    Objects.requireNonNull(timeInForce, "timeInForce");
    Objects.requireNonNull(marginLeverage, "marginLeverage");
    SxbOp134CreateCashOrderTicketRequestV1T request =
        customRequestJson(
            "CUSTOM",
            accountId,
            instrumentId,
            generationId,
            marketTick,
            ticketType,
            quantity,
            conditionalPrice,
            protectionBps,
            timeInForce,
            idempotencyKey,
            marginLeverage,
            null);
    return execute(NATIVE_DELIVERY, request);
  }

  /**
   * 使用显式条件字段和高级条款创建订单命令。
   *
   * @param accountId 稳定玩家账户
   * @param instrumentId 已提交工具身份
   * @param generationId 活动代际
   * @param marketTick 已提交市场 tick
   * @param ticketType 基础票据类型
   * @param quantity 正数量
   * @param conditionalPrice 可选限价或触发价
   * @param protectionBps 可选止损保护率
   * @param timeInForce DAY 或 GTC
   * @param idempotencyKey 稳定幂等 key
   * @param advancedSpec 非空高级条款
   * @return 带高级条款的不可变订单命令
   */
  public static OrderSubmissionCommandV1 createCustomWithAdvanced(
      String accountId,
      String instrumentId,
      GenerationId generationId,
      long marketTick,
      TicketType ticketType,
      long quantity,
      Price conditionalPrice,
      RateBps protectionBps,
      TimeInForce timeInForce,
      String idempotencyKey,
      AdvancedOrderSpecV1 advancedSpec) {
    return createCustomWithAdvanced(
        accountId,
        instrumentId,
        generationId,
        marketTick,
        ticketType,
        quantity,
        conditionalPrice,
        protectionBps,
        timeInForce,
        idempotencyKey,
        advancedSpec,
        MarginLeverageV1.defaults());
  }

  /** 使用逐单杠杆创建带高级条款的订单命令。 */
  public static OrderSubmissionCommandV1 createCustomWithAdvanced(
      String accountId,
      String instrumentId,
      GenerationId generationId,
      long marketTick,
      TicketType ticketType,
      long quantity,
      Price conditionalPrice,
      RateBps protectionBps,
      TimeInForce timeInForce,
      String idempotencyKey,
      AdvancedOrderSpecV1 advancedSpec,
      MarginLeverageV1 marginLeverage) {
    Objects.requireNonNull(accountId, "accountId");
    Objects.requireNonNull(instrumentId, "instrumentId");
    Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(ticketType, "ticketType");
    Objects.requireNonNull(idempotencyKey, "idempotencyKey");
    Objects.requireNonNull(timeInForce, "timeInForce");
    Objects.requireNonNull(advancedSpec, "advancedSpec");
    Objects.requireNonNull(marginLeverage, "marginLeverage");
    SxbOp134CreateCashOrderTicketRequestV1T request =
        customRequestJson(
            "ADVANCED",
            accountId,
            instrumentId,
            generationId,
            marketTick,
            ticketType,
            quantity,
            conditionalPrice,
            protectionBps,
            timeInForce,
            idempotencyKey,
            marginLeverage,
            advancedSpec);
    return execute(NATIVE_DELIVERY, request);
  }

  static SxbOp134CreateCashOrderTicketRequestV1T quotedRequestJson(
      String accountId,
      String instrumentId,
      GenerationId generationId,
      long marketTick,
      Price bid,
      Price ask,
      TicketType ticketType,
      long quantity,
      String idempotencyKey,
      TimeInForce timeInForce,
      TerminalTradingSettingsV1 settings,
      MarginLeverageV1 marginLeverage) {
    SxbCashOrderTicketFactoryQuoteRequestV1T quote = new SxbCashOrderTicketFactoryQuoteRequestV1T();
    quote.setBidRaw(bid.raw());
    quote.setAskRaw(ask.raw());
    quote.setStopTriggerDiscountBps(settings.stopTriggerDiscountBps().minorUnits());
    quote.setStopProtectionBps(settings.stopProtectionBps().minorUnits());
    return requestJson(
        "QUOTED",
        accountId,
        instrumentId,
        generationId,
        marketTick,
        ticketType,
        quantity,
        timeInForce,
        idempotencyKey,
        marginLeverage,
        quote,
        null,
        null,
        null);
  }

  static SxbOp134CreateCashOrderTicketRequestV1T customRequestJson(
      String mode,
      String accountId,
      String instrumentId,
      GenerationId generationId,
      long marketTick,
      TicketType ticketType,
      long quantity,
      Price conditionalPrice,
      RateBps protectionBps,
      TimeInForce timeInForce,
      String idempotencyKey,
      MarginLeverageV1 marginLeverage,
      AdvancedOrderSpecV1 advancedSpec) {
    return requestJson(
        Objects.requireNonNull(mode, "mode"),
        accountId,
        instrumentId,
        generationId,
        marketTick,
        ticketType,
        quantity,
        timeInForce,
        idempotencyKey,
        marginLeverage,
        null,
        conditionalPrice == null ? null : Long.valueOf(conditionalPrice.raw()),
        protectionBps == null ? null : Long.valueOf(protectionBps.minorUnits()),
        advancedSpec == null ? null : advancedSpecMap(advancedSpec));
  }

  private static SxbOp134CreateCashOrderTicketRequestV1T requestJson(
      String mode,
      String accountId,
      String instrumentId,
      GenerationId generationId,
      long marketTick,
      TicketType ticketType,
      long quantity,
      TimeInForce timeInForce,
      String idempotencyKey,
      MarginLeverageV1 marginLeverage,
      SxbCashOrderTicketFactoryQuoteRequestV1T quote,
      Long conditionalPriceRaw,
      Long protectionBps,
      SxbCashOrderTicketFactoryAdvancedSpecRequestV1T advancedSpec) {
    SxbOp134CreateCashOrderTicketRequestV1T request = new SxbOp134CreateCashOrderTicketRequestV1T();
    request.setMode(mode);
    request.setAccountId(accountId);
    request.setInstrumentId(instrumentId);
    request.setGenerationId(generationId.toString());
    request.setMarketTick(marketTick);
    request.setTicketType(ticketType.name());
    request.setQuantityUnits(quantity);
    request.setIdempotencyKey(idempotencyKey);
    request.setTimeInForce(timeInForce.name());
    request.setMarginLeverageHalfUnits(marginLeverage.halfUnits());
    request.setHasQuote(true);
    request.setQuoteIsNull(quote == null);
    request.setQuote(quote);
    request.setHasConditionalPriceRaw(true);
    request.setConditionalPriceRawIsNull(conditionalPriceRaw == null);
    if (conditionalPriceRaw != null) {
      request.setConditionalPriceRaw(conditionalPriceRaw.longValue());
    }
    request.setHasProtectionBps(true);
    request.setProtectionBpsIsNull(protectionBps == null);
    if (protectionBps != null) {
      request.setProtectionBps(protectionBps.longValue());
    }
    request.setHasAdvancedSpec(true);
    request.setAdvancedSpecIsNull(advancedSpec == null);
    request.setAdvancedSpec(advancedSpec);
    return request;
  }

  private static SxbCashOrderTicketFactoryAdvancedSpecRequestV1T advancedSpecMap(
      AdvancedOrderSpecV1 spec) {
    AdvancedOrderSpecV1.TrailingStopParameters trailing = spec.trailing();
    SxbCashOrderTicketFactoryTrailingStopRequestV1T trailingWire = null;
    if (trailing != null) {
      trailingWire = new SxbCashOrderTicketFactoryTrailingStopRequestV1T();
      trailingWire.setActivationPriceRaw(trailing.activationPrice().raw());
      trailingWire.setTrailingDistanceBps(trailing.trailingDistanceBps().minorUnits());
      trailingWire.setMinimumStepBps(trailing.minimumStepBps().minorUnits());
    }
    SxbCashOrderTicketFactoryAdvancedSpecRequestV1T result =
        new SxbCashOrderTicketFactoryAdvancedSpecRequestV1T();
    result.setHasKind(true);
    result.setKindIsNull(spec.kind() == null);
    if (spec.kind() != null) {
      result.setKind(spec.kind().name());
    }
    result.setHasExpiresAtMoment(true);
    result.setExpiresAtMomentIsNull(spec.expiresAtMoment() == null);
    if (spec.expiresAtMoment() != null) {
      result.setExpiresAtMoment(spec.expiresAtMoment().longValue());
    }
    result.setHasOcoGroupId(true);
    result.setOcoGroupIdIsNull(spec.ocoGroupId() == null);
    if (spec.ocoGroupId() != null) {
      result.setOcoGroupId(spec.ocoGroupId());
    }
    result.setHasTrailing(true);
    result.setTrailingIsNull(trailingWire == null);
    result.setTrailing(trailingWire);
    return result;
  }

  static OrderSubmissionCommandV1 execute(
      Delivery delivery, SxbOp134CreateCashOrderTicketRequestV1T request) {
    Objects.requireNonNull(delivery, "delivery");
    Objects.requireNonNull(request, "request");
    final ResponseEnvelopeV1T response;
    try {
      response = Objects.requireNonNull(delivery.invoke(request), "cash order ticket response");
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("cash order ticket native call failed", failure);
    }
    return parseResponse(response);
  }

  static OrderSubmissionCommandV1 parseResponse(ResponseEnvelopeV1T response) {
    Objects.requireNonNull(response, "cash order ticket response");
    if (response.getStatus() == LiveStatus.INVALID_INPUT) {
      String diagnostic = response.getDiagnosticCode();
      if (diagnostic == null || diagnostic.trim().isEmpty()) {
        diagnostic = response.getDiagnostic();
      }
      if (diagnostic == null || diagnostic.trim().isEmpty()) {
        throw new IllegalStateException("cash order ticket failure payload is inconsistent");
      }
      throw new IllegalArgumentException(diagnostic);
    }
    if (response.getStatus() != LiveStatus.CREATED || response.getDiagnosticCode() != null) {
      throw new IllegalStateException("cash order ticket success payload is inconsistent");
    }
    SxbCashOrderTicketFactoryCommandViewV1T command =
        GeneratedLiveOperationBindingsV1.requireResultOp134(response).getCommand();
    if (command == null) {
      throw new IllegalStateException("cash order ticket command is missing");
    }
    return parseCommand(command);
  }

  @SuppressFBWarnings(
      value = "DCN_NULLPOINTER_EXCEPTION",
      justification = "生成 typed 票据字段缺失会传播净空引用，此处统一封装为票据契约错误。")
  private static OrderSubmissionCommandV1 parseCommand(
      SxbCashOrderTicketFactoryCommandViewV1T values) {
    String accountId = requireText(values.getAccountId(), "accountId");
    String instrumentId = requireText(values.getInstrumentId(), "instrumentId");
    OrderType orderType = parseEnum(OrderType.class, values.getOrderType(), "orderType");
    OrderSide side = parseEnum(OrderSide.class, values.getSide(), "side");
    Long limitPriceRaw =
        values.getHasLimitPriceRaw() ? Long.valueOf(values.getLimitPriceRaw()) : null;
    Long triggerPriceRaw =
        values.getHasTriggerPriceRaw() ? Long.valueOf(values.getTriggerPriceRaw()) : null;
    Long protectionBps =
        values.getHasProtectionBps() ? Long.valueOf(values.getProtectionBps()) : null;
    TimeInForce timeInForce = parseEnum(TimeInForce.class, values.getTimeInForce(), "timeInForce");
    String generationId = requireText(values.getGenerationId(), "generationId");
    String idempotencyKey = requireText(values.getIdempotencyKey(), "idempotencyKey");
    AdvancedOrderSpecV1 advancedSpec =
        values.getAdvancedSpec() == null ? null : parseAdvancedSpec(values.getAdvancedSpec());
    OrderFillPolicy fillPolicy =
        parseEnum(OrderFillPolicy.class, values.getFillPolicy(), "fillPolicy");
    try {
      return new OrderSubmissionCommandV1(
          accountId,
          instrumentId,
          orderType,
          side,
          Quantity.ofUnits(values.getRequestedQuantityUnits()),
          limitPriceRaw == null ? null : Price.ofRaw(limitPriceRaw.longValue()),
          triggerPriceRaw == null ? null : Price.ofRaw(triggerPriceRaw.longValue()),
          protectionBps == null ? null : RateBps.ofMinorUnits(protectionBps.longValue()),
          timeInForce,
          new GenerationId(generationId),
          idempotencyKey,
          values.getCreatedMoment(),
          values.getGlobalSequenceNo(),
          advancedSpec,
          MarginLeverageV1.ofHalfUnits(Math.toIntExact(values.getMarginLeverageHalfUnits())),
          fillPolicy);
    } catch (IllegalArgumentException | NullPointerException | ArithmeticException failure) {
      throw new IllegalStateException(
          "cash order ticket response violates order command contract", failure);
    }
  }

  @SuppressFBWarnings(
      value = "DCN_NULLPOINTER_EXCEPTION",
      justification = "生成 typed 高级订单字段缺失会传播净空引用，此处统一封装为票据契约错误。")
  private static AdvancedOrderSpecV1 parseAdvancedSpec(
      SxbCashOrderTicketFactoryAdvancedSpecViewV1T values) {
    String kind = nullableText(values.getKind(), "advancedSpec.kind");
    Long expiresAtMoment =
        values.getHasExpiresAtMoment() ? Long.valueOf(values.getExpiresAtMoment()) : null;
    String ocoGroupId = nullableText(values.getOcoGroupId(), "advancedSpec.ocoGroupId");
    SxbCashOrderTicketFactoryTrailingStopViewV1T trailingWire = values.getTrailing();
    AdvancedOrderSpecV1.TrailingStopParameters trailing =
        trailingWire == null ? null : parseTrailing(trailingWire);
    try {
      if (kind == null) {
        if (trailing != null) {
          throw new IllegalArgumentException("trailing parameters require TRAILING_STOP");
        }
        if (ocoGroupId != null) {
          return AdvancedOrderSpecV1.ocoBasicStop(ocoGroupId, expiresAtMoment);
        }
        if (expiresAtMoment == null) {
          throw new IllegalArgumentException("advancedSpec cannot be empty");
        }
        return AdvancedOrderSpecV1.gtd(expiresAtMoment.longValue());
      }
      if ("TAKE_PROFIT".equals(kind)) {
        if (trailing != null) {
          throw new IllegalArgumentException("take-profit clauses do not carry trailing data");
        }
        return AdvancedOrderSpecV1.takeProfit(expiresAtMoment, ocoGroupId);
      }
      if ("TRAILING_STOP".equals(kind)) {
        if (trailing == null) {
          throw new IllegalArgumentException("trailing-stop clauses require parameters");
        }
        return AdvancedOrderSpecV1.trailingStop(trailing, expiresAtMoment, ocoGroupId);
      }
      throw new IllegalArgumentException("advancedSpec kind is unsupported");
    } catch (IllegalArgumentException | NullPointerException failure) {
      throw new IllegalStateException(
          "cash order ticket advancedSpec violates DTO contract", failure);
    }
  }

  private static AdvancedOrderSpecV1.TrailingStopParameters parseTrailing(
      SxbCashOrderTicketFactoryTrailingStopViewV1T values) {
    try {
      return new AdvancedOrderSpecV1.TrailingStopParameters(
          Price.ofRaw(values.getActivationPriceRaw()),
          RateBps.ofMinorUnits(values.getTrailingDistanceBps()),
          RateBps.ofMinorUnits(values.getMinimumStepBps()));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "cash order ticket trailing parameters violate DTO contract", failure);
    }
  }

  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalStateException("cash order ticket " + label + " must be non-empty text");
    }
    return value;
  }

  private static String nullableText(String value, String label) {
    return value == null ? null : requireText(value, label);
  }

  private static <E extends Enum<E>> E parseEnum(Class<E> type, String value, String label) {
    String text = requireText(value, label);
    try {
      return Enum.valueOf(type, text);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("cash order ticket " + label + " is unsupported", failure);
    }
  }
}
