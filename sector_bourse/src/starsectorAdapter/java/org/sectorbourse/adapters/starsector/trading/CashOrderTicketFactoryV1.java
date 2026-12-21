/*
 * 职责：把终端票据输入序列化为无状态 ABI134 请求，并严格重建 Rust 返回的现金订单命令。
 * 边界：票据类型映射、字段组合校验、止损舍入、价格钳制、杠杆与高级条款错误只在 Rust 计算；
 * 本类仅做协议字段复制、原生桥调用、严格 JSON 校验和不可变 DTO 构造，不保留回退公式。
 * 失败语义：Rust 拒绝转为 IllegalArgumentException；原生不可用、畸形响应或 DTO 不闭合
 * 一律转为 IllegalStateException，绝不提交、修改或伪造订单状态。
 */
package org.sectorbourse.adapters.starsector.trading;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeJsonWriteV1;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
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

/** 使用 Rust ABI134 构造终端支持的现金订单 ticket。 */
public final class CashOrderTicketFactoryV1 {
  private static final long SCHEMA_VERSION = 1L;
  private static final Set<String> RESPONSE_FIELDS =
      fields("schemaVersion", "status", "diagnosticCode", "command");
  private static final Set<String> COMMAND_FIELDS =
      fields(
          "accountId",
          "instrumentId",
          "orderType",
          "side",
          "requestedQuantityUnits",
          "limitPriceRaw",
          "triggerPriceRaw",
          "protectionBps",
          "timeInForce",
          "generationId",
          "idempotencyKey",
          "createdMoment",
          "globalSequenceNo",
          "advancedSpec",
          "marginLeverageHalfUnits",
          "fillPolicy");
  private static final Set<String> ADVANCED_SPEC_FIELDS =
      fields("kind", "expiresAtMoment", "ocoGroupId", "trailing");
  private static final Set<String> TRAILING_FIELDS =
      fields("activationPriceRaw", "trailingDistanceBps", "minimumStepBps");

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
    String request =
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
    return execute(SectorBourseNativeBridge::createCashOrderTicket, request);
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
    String request =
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
    return execute(SectorBourseNativeBridge::createCashOrderTicket, request);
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
    String request =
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
    return execute(SectorBourseNativeBridge::createCashOrderTicket, request);
  }

  static String quotedRequestJson(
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
    Map<String, Object> quote = new LinkedHashMap<String, Object>();
    quote.put("bidRaw", Long.valueOf(bid.raw()));
    quote.put("askRaw", Long.valueOf(ask.raw()));
    quote.put(
        "stopTriggerDiscountBps", Long.valueOf(settings.stopTriggerDiscountBps().minorUnits()));
    quote.put("stopProtectionBps", Long.valueOf(settings.stopProtectionBps().minorUnits()));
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

  static String customRequestJson(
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

  private static String requestJson(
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
      Object quote,
      Object conditionalPriceRaw,
      Object protectionBps,
      Object advancedSpec) {
    Map<String, Object> request = new LinkedHashMap<String, Object>();
    request.put("mode", mode);
    request.put("accountId", accountId);
    request.put("instrumentId", instrumentId);
    request.put("generationId", generationId.toString());
    request.put("marketTick", Long.valueOf(marketTick));
    request.put("ticketType", ticketType.name());
    request.put("quantityUnits", Long.valueOf(quantity));
    request.put("idempotencyKey", idempotencyKey);
    request.put("timeInForce", timeInForce.name());
    request.put("marginLeverageHalfUnits", Long.valueOf(marginLeverage.halfUnits()));
    request.put("quote", quote);
    request.put("conditionalPriceRaw", conditionalPriceRaw);
    request.put("protectionBps", protectionBps);
    request.put("advancedSpec", advancedSpec);
    return LiveRuntimeJsonWriteV1.write(request);
  }

  private static Map<String, Object> advancedSpecMap(AdvancedOrderSpecV1 spec) {
    AdvancedOrderSpecV1.TrailingStopParameters trailing = spec.trailing();
    Map<String, Object> trailingMap = null;
    if (trailing != null) {
      trailingMap = new LinkedHashMap<String, Object>();
      trailingMap.put("activationPriceRaw", Long.valueOf(trailing.activationPrice().raw()));
      trailingMap.put(
          "trailingDistanceBps", Long.valueOf(trailing.trailingDistanceBps().minorUnits()));
      trailingMap.put("minimumStepBps", Long.valueOf(trailing.minimumStepBps().minorUnits()));
    }
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    result.put("kind", spec.kind() == null ? null : spec.kind().name());
    result.put("expiresAtMoment", spec.expiresAtMoment());
    result.put("ocoGroupId", spec.ocoGroupId());
    result.put("trailing", trailingMap);
    return result;
  }

  static OrderSubmissionCommandV1 execute(UnaryOperator<String> nativeCall, String request) {
    Objects.requireNonNull(nativeCall, "nativeCall");
    Objects.requireNonNull(request, "request");
    String response;
    try {
      response = nativeCall.apply(request);
    } catch (RuntimeException | LinkageError failure) {
      throw new IllegalStateException("cash order ticket native call failed", failure);
    }
    return parseResponse(response);
  }

  static OrderSubmissionCommandV1 parseResponse(String response) {
    if (response == null) {
      throw new IllegalStateException("cash order ticket response is null");
    }
    Map<String, Object> root;
    try {
      root = StrictJson.parseObject(response);
    } catch (RuntimeException failure) {
      throw new IllegalStateException("cash order ticket response is not strict JSON", failure);
    }
    requireExactFields(root, RESPONSE_FIELDS, "cash order ticket response");
    if (requireLong(root.get("schemaVersion"), "schemaVersion") != SCHEMA_VERSION) {
      throw new IllegalStateException("cash order ticket schema is unsupported");
    }
    Object status = root.get("status");
    Object diagnostic = root.get("diagnosticCode");
    Object command = root.get("command");
    if ("INVALID_INPUT".equals(status)) {
      if (!(diagnostic instanceof String)
          || ((String) diagnostic).trim().isEmpty()
          || command != null) {
        throw new IllegalStateException("cash order ticket failure payload is inconsistent");
      }
      throw new IllegalArgumentException((String) diagnostic);
    }
    if (!"CREATED".equals(status) || diagnostic != null || !(command instanceof Map)) {
      throw new IllegalStateException("cash order ticket success payload is inconsistent");
    }
    return parseCommand(requireMap(command, "command"));
  }

  private static OrderSubmissionCommandV1 parseCommand(Map<String, Object> values) {
    requireExactFields(values, COMMAND_FIELDS, "command");
    String accountId = requireText(values.get("accountId"), "accountId");
    String instrumentId = requireText(values.get("instrumentId"), "instrumentId");
    OrderType orderType = parseEnum(OrderType.class, values.get("orderType"), "orderType");
    OrderSide side = parseEnum(OrderSide.class, values.get("side"), "side");
    long requestedQuantityUnits =
        requireLong(values.get("requestedQuantityUnits"), "requestedQuantityUnits");
    Long limitPriceRaw = requireNullableLong(values.get("limitPriceRaw"), "limitPriceRaw");
    Long triggerPriceRaw = requireNullableLong(values.get("triggerPriceRaw"), "triggerPriceRaw");
    Long protectionBps = requireNullableLong(values.get("protectionBps"), "protectionBps");
    TimeInForce timeInForce =
        parseEnum(TimeInForce.class, values.get("timeInForce"), "timeInForce");
    String generationId = requireText(values.get("generationId"), "generationId");
    String idempotencyKey = requireText(values.get("idempotencyKey"), "idempotencyKey");
    long createdMoment = requireLong(values.get("createdMoment"), "createdMoment");
    long globalSequenceNo = requireLong(values.get("globalSequenceNo"), "globalSequenceNo");
    Object advancedValue = values.get("advancedSpec");
    AdvancedOrderSpecV1 advancedSpec =
        advancedValue == null ? null : parseAdvancedSpec(requireMap(advancedValue, "advancedSpec"));
    long marginLeverageHalfUnits =
        requireLong(values.get("marginLeverageHalfUnits"), "marginLeverageHalfUnits");
    OrderFillPolicy fillPolicy =
        parseEnum(OrderFillPolicy.class, values.get("fillPolicy"), "fillPolicy");
    try {
      return new OrderSubmissionCommandV1(
          accountId,
          instrumentId,
          orderType,
          side,
          Quantity.ofUnits(requestedQuantityUnits),
          limitPriceRaw == null ? null : Price.ofRaw(limitPriceRaw.longValue()),
          triggerPriceRaw == null ? null : Price.ofRaw(triggerPriceRaw.longValue()),
          protectionBps == null ? null : RateBps.ofMinorUnits(protectionBps.longValue()),
          timeInForce,
          new GenerationId(generationId),
          idempotencyKey,
          createdMoment,
          globalSequenceNo,
          advancedSpec,
          MarginLeverageV1.ofHalfUnits(Math.toIntExact(marginLeverageHalfUnits)),
          fillPolicy);
    } catch (IllegalArgumentException | NullPointerException | ArithmeticException failure) {
      throw new IllegalStateException(
          "cash order ticket response violates order command contract", failure);
    }
  }

  private static AdvancedOrderSpecV1 parseAdvancedSpec(Map<String, Object> values) {
    requireExactFields(values, ADVANCED_SPEC_FIELDS, "advancedSpec");
    String kind = requireNullableText(values.get("kind"), "advancedSpec.kind");
    Long expiresAtMoment =
        requireNullableLong(values.get("expiresAtMoment"), "advancedSpec.expiresAtMoment");
    String ocoGroupId = requireNullableText(values.get("ocoGroupId"), "advancedSpec.ocoGroupId");
    Object trailingValue = values.get("trailing");
    AdvancedOrderSpecV1.TrailingStopParameters trailing =
        trailingValue == null
            ? null
            : parseTrailing(requireMap(trailingValue, "advancedSpec.trailing"));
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
      Map<String, Object> values) {
    requireExactFields(values, TRAILING_FIELDS, "advancedSpec.trailing");
    try {
      return new AdvancedOrderSpecV1.TrailingStopParameters(
          Price.ofRaw(requireLong(values.get("activationPriceRaw"), "activationPriceRaw")),
          RateBps.ofMinorUnits(
              requireLong(values.get("trailingDistanceBps"), "trailingDistanceBps")),
          RateBps.ofMinorUnits(requireLong(values.get("minimumStepBps"), "minimumStepBps")));
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException(
          "cash order ticket trailing parameters violate DTO contract", failure);
    }
  }

  private static long requireLong(Object value, String label) {
    if (!(value instanceof Long)) {
      throw new IllegalStateException("cash order ticket " + label + " must be an integer");
    }
    return ((Long) value).longValue();
  }

  private static Long requireNullableLong(Object value, String label) {
    return value == null ? null : Long.valueOf(requireLong(value, label));
  }

  private static String requireText(Object value, String label) {
    if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
      throw new IllegalStateException("cash order ticket " + label + " must be non-empty text");
    }
    return (String) value;
  }

  private static String requireNullableText(Object value, String label) {
    return value == null ? null : requireText(value, label);
  }

  private static <E extends Enum<E>> E parseEnum(Class<E> type, Object value, String label) {
    String text = requireText(value, label);
    try {
      return Enum.valueOf(type, text);
    } catch (IllegalArgumentException failure) {
      throw new IllegalStateException("cash order ticket " + label + " is unsupported", failure);
    }
  }

  private static Map<String, Object> requireMap(Object value, String label) {
    if (!(value instanceof Map)) {
      throw new IllegalStateException("cash order ticket " + label + " must be an object");
    }
    Map<String, Object> result = new LinkedHashMap<String, Object>();
    for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
      if (!(entry.getKey() instanceof String)) {
        throw new IllegalStateException("cash order ticket " + label + " has a non-string field");
      }
      result.put((String) entry.getKey(), entry.getValue());
    }
    return result;
  }

  private static void requireExactFields(
      Map<String, Object> values, Set<String> expected, String label) {
    if (!values.keySet().equals(expected)) {
      throw new IllegalStateException("cash order ticket " + label + " fields are not canonical");
    }
  }

  private static Set<String> fields(String... names) {
    return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(names)));
  }
}
