/*
 * 职责：把终端 ticket、已提交报价和有效期映射为现金订单命令。
 * 边界：只生成命令，不修改订单或预占；ticket 类型与价格/保护字段不一致时 fail closed。
 */
package org.sectorbourse.application.trading;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;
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

/** 使用已提交报价证据构造终端支持的玩家现金订单 ticket。 */
public final class CashOrderTicketFactoryV1 {
  private CashOrderTicketFactoryV1() {}

  /** Stage 3 终端稳定暴露给玩家的现金订单 ticket 类型。 */
  public enum TicketType {
    /** 按当前 ask 买入一个或多个单位。 */
    MARKET_BUY(OrderType.MARKET, OrderSide.BUY),

    /** 按当前 bid 卖出一个或多个已持有单位。 */
    MARKET_SELL(OrderType.MARKET, OrderSide.SELL),

    /** 以已提交 bid 挂买单。 */
    LIMIT_BUY(OrderType.LIMIT, OrderSide.BUY),

    /** 以已提交 ask 挂卖单。 */
    LIMIT_SELL(OrderType.LIMIT, OrderSide.SELL),

    /** 使用低于 bid 百分之五的触发价保护已持有单位。 */
    STOP_SELL(OrderType.BASIC_STOP, OrderSide.SELL),

    /** 按当前 bid 开立空头。 */
    OPEN_SHORT_MARKET(OrderType.MARKET, OrderSide.SELL),

    /** 以已提交 bid 挂空头开仓单。 */
    OPEN_SHORT_LIMIT(OrderType.LIMIT, OrderSide.SELL),

    /** 按当前 ask 买入回补空头。 */
    CLOSE_SHORT_MARKET(OrderType.MARKET, OrderSide.BUY),

    /** 以已提交 ask 挂空头回补单。 */
    CLOSE_SHORT_LIMIT(OrderType.LIMIT, OrderSide.BUY);

    private final OrderType orderType;
    private final OrderSide side;

    TicketType(OrderType orderType, OrderSide side) {
      this.orderType = orderType;
      this.side = side;
    }

    /**
     * 返回该 ticket 对应的持久订单类型。
     *
     * @return market、limit 或 basic-stop 类型
     */
    public OrderType orderType() {
      return orderType;
    }

    /**
     * 返回该 ticket 对应的现金方向。
     *
     * @return buy 或 sell
     */
    public OrderSide side() {
      return side;
    }
  }

  /**
   * 使用已提交报价证据创建一个不可变订单命令。
   *
   * @param accountId 稳定的玩家账户身份
   * @param instrumentId 已提交工具身份
   * @param generationId 活动代际身份
   * @param marketTick 作为命令创建时刻的已提交市场 tick
   * @param bid 已提交 bid 价格
   * @param ask 已提交 ask 价格
   * @param ticketType 玩家可见 ticket 类型
   * @param quantity 严格为正的请求数量
   * @param idempotencyKey 稳定客户端幂等 key
   * @return 不可变且已校验的订单命令
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   * @throws IllegalArgumentException 数量或报价顺序非法时抛出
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
        TimeInForce.GTC);
  }

  /**
   * 使用显式 DAY 或 GTC 有效期创建不可变订单命令。
   *
   * @param accountId 稳定的玩家账户身份
   * @param instrumentId 已提交工具身份
   * @param generationId 活动代际身份
   * @param marketTick 作为命令创建时刻的已提交市场 tick
   * @param bid 已提交 bid 价格
   * @param ask 已提交 ask 价格
   * @param ticketType 玩家可见 ticket 类型
   * @param quantity 严格为正的请求数量
   * @param idempotencyKey 稳定客户端幂等 key
   * @param timeInForce DAY 或 GTC 有效期
   * @return 不可变且已校验的订单命令
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   * @throws IllegalArgumentException 数量或报价顺序非法时抛出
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
        TerminalTradingSettingsV1.defaults());
  }

  /**
   * 使用显式有效期和玩家止损设置创建不可变订单命令。
   *
   * @param accountId 稳定的玩家账户身份
   * @param instrumentId 已提交工具身份
   * @param generationId 活动代际身份
   * @param marketTick 作为命令创建时刻的已提交市场 tick
   * @param bid 已提交 bid 价格
   * @param ask 已提交 ask 价格
   * @param ticketType 玩家可见 ticket 类型
   * @param quantity 严格为正的请求数量
   * @param idempotencyKey 稳定客户端幂等 key
   * @param timeInForce DAY 或 GTC 有效期
   * @param settings 不可变玩家交易设置
   * @return 不可变且已校验的订单命令
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   * @throws IllegalArgumentException 数量、报价顺序或设置非法时抛出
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
   * @return 不可变订单命令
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
    Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(bid, "bid");
    Objects.requireNonNull(ask, "ask");
    Objects.requireNonNull(ticketType, "ticketType");
    Objects.requireNonNull(timeInForce, "timeInForce");
    Objects.requireNonNull(settings, "settings");
    Objects.requireNonNull(marginLeverage, "marginLeverage");
    if (marketTick < 0L) {
      throw new IllegalArgumentException("marketTick must be non-negative");
    }
    if (quantity <= 0L) {
      throw new IllegalArgumentException("quantity must be strictly positive");
    }
    if (bid.raw() > ask.raw()) {
      throw new IllegalArgumentException("bid must not exceed ask");
    }

    Price limitPrice = limitPrice(ticketType, bid, ask);
    Price triggerPrice =
        ticketType == TicketType.STOP_SELL
            ? basicStopTrigger(bid, settings.stopTriggerDiscountBps())
            : null;
    RateBps protectionBps =
        ticketType == TicketType.STOP_SELL ? settings.stopProtectionBps() : null;
    return new OrderSubmissionCommandV1(
        accountId,
        instrumentId,
        ticketType.orderType(),
        ticketType.side(),
        Quantity.ofUnits(quantity),
        limitPrice,
        triggerPrice,
        protectionBps,
        timeInForce,
        generationId,
        idempotencyKey,
        marketTick,
        0L,
        null,
        marginLeverage);
  }

  /**
   * 使用显式输入的限价或止损触发价创建 ticket。
   *
   * <p>Market ticket 不得传入条件价格；limit ticket 只能传入限价；basic-stop ticket 只能传入 触发价及其配置的保护比例。字段与 ticket
   * 类型不一致时整条命令 fail closed。
   *
   * @param accountId 稳定的玩家账户身份
   * @param instrumentId 已提交工具身份
   * @param generationId 活动代际身份
   * @param marketTick 作为命令创建时刻的已提交市场 tick
   * @param ticketType 玩家可见 ticket 类型
   * @param quantity 严格为正的请求数量
   * @param conditionalPrice 自定义限价或止损触发价；不适用时为 {@code null}
   * @param protectionBps 止损保护率；不适用时为 {@code null}
   * @param timeInForce DAY 或 GTC 有效期
   * @param idempotencyKey 稳定客户端幂等 key
   * @return 不可变且已校验的订单命令
   * @throws IllegalArgumentException ticket 类型与条件字段不一致时抛出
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
    Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(ticketType, "ticketType");
    Objects.requireNonNull(timeInForce, "timeInForce");
    Objects.requireNonNull(marginLeverage, "marginLeverage");
    if (marketTick < 0L) {
      throw new IllegalArgumentException("marketTick must be non-negative");
    }
    if (quantity <= 0L) {
      throw new IllegalArgumentException("quantity must be strictly positive");
    }
    Price limitPrice = null;
    Price triggerPrice = null;
    RateBps stopProtectionBps = null;
    switch (ticketType) {
      case MARKET_BUY:
      case MARKET_SELL:
        if (conditionalPrice != null || protectionBps != null) {
          throw new IllegalArgumentException("market tickets cannot have conditional prices");
        }
        break;
      case LIMIT_BUY:
      case LIMIT_SELL:
      case OPEN_SHORT_LIMIT:
      case CLOSE_SHORT_LIMIT:
        if (conditionalPrice == null || protectionBps != null) {
          throw new IllegalArgumentException("limit tickets require one conditional price");
        }
        limitPrice = conditionalPrice;
        break;
      case OPEN_SHORT_MARKET:
      case CLOSE_SHORT_MARKET:
        if (conditionalPrice != null || protectionBps != null) {
          throw new IllegalArgumentException("short market tickets cannot have conditional prices");
        }
        break;
      case STOP_SELL:
        if (conditionalPrice == null || protectionBps == null) {
          throw new IllegalArgumentException("stop tickets require a trigger and protection rate");
        }
        triggerPrice = conditionalPrice;
        stopProtectionBps = protectionBps;
        break;
      default:
        throw new IllegalArgumentException("unsupported custom ticket type");
    }
    return new OrderSubmissionCommandV1(
        accountId,
        instrumentId,
        ticketType.orderType(),
        ticketType.side(),
        Quantity.ofUnits(quantity),
        limitPrice,
        triggerPrice,
        stopProtectionBps,
        timeInForce,
        generationId,
        idempotencyKey,
        marketTick,
        0L,
        null,
        marginLeverage);
  }

  /**
   * 使用显式条件字段和高级条款创建订单命令，保留 GTD、止盈、移动止损或 OCO 身份。
   *
   * <p>本方法不改变基础票据校验；高级条款是否可用于该订单类型仍由 Rust owner 权威校验。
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
    Objects.requireNonNull(generationId, "generationId");
    Objects.requireNonNull(ticketType, "ticketType");
    Objects.requireNonNull(timeInForce, "timeInForce");
    Objects.requireNonNull(advancedSpec, "advancedSpec");
    Objects.requireNonNull(marginLeverage, "marginLeverage");
    if (marketTick < 0L) {
      throw new IllegalArgumentException("marketTick must be non-negative");
    }
    if (quantity <= 0L) {
      throw new IllegalArgumentException("quantity must be strictly positive");
    }
    Price limitPrice = null;
    Price triggerPrice = null;
    RateBps stopProtectionBps = null;
    switch (ticketType) {
      case MARKET_BUY:
      case MARKET_SELL:
      case OPEN_SHORT_MARKET:
      case CLOSE_SHORT_MARKET:
        if (conditionalPrice != null || protectionBps != null) {
          throw new IllegalArgumentException("market tickets cannot have conditional prices");
        }
        break;
      case LIMIT_BUY:
      case LIMIT_SELL:
      case OPEN_SHORT_LIMIT:
      case CLOSE_SHORT_LIMIT:
        if (conditionalPrice == null || protectionBps != null) {
          throw new IllegalArgumentException("limit tickets require one conditional price");
        }
        limitPrice = conditionalPrice;
        break;
      case STOP_SELL:
        if (conditionalPrice == null || protectionBps == null) {
          throw new IllegalArgumentException("stop tickets require a trigger and protection rate");
        }
        triggerPrice = conditionalPrice;
        stopProtectionBps = protectionBps;
        break;
      default:
        throw new IllegalArgumentException("unsupported advanced ticket type");
    }
    return new OrderSubmissionCommandV1(
        accountId,
        instrumentId,
        ticketType.orderType(),
        ticketType.side(),
        Quantity.ofUnits(quantity),
        limitPrice,
        triggerPrice,
        stopProtectionBps,
        timeInForce,
        generationId,
        idempotencyKey,
        marketTick,
        0L,
        advancedSpec,
        marginLeverage);
  }

  private static Price limitPrice(TicketType ticketType, Price bid, Price ask) {
    if (ticketType == TicketType.LIMIT_BUY || ticketType == TicketType.OPEN_SHORT_LIMIT) {
      return bid;
    }
    return ticketType == TicketType.LIMIT_SELL || ticketType == TicketType.CLOSE_SHORT_LIMIT
        ? ask
        : null;
  }

  private static Price basicStopTrigger(Price bid, RateBps discountBps) {
    long remainingRatio = RateBps.RATIO_DENOMINATOR - discountBps.minorUnits();
    long raw =
        BigDecimal.valueOf(bid.raw())
            .multiply(BigDecimal.valueOf(remainingRatio))
            .divide(BigDecimal.valueOf(RateBps.RATIO_DENOMINATOR), 0, RoundingMode.HALF_UP)
            .longValueExact();
    return Price.ofRaw(Math.max(1L, Math.min(raw, Price.MAX_RAW)));
  }
}
