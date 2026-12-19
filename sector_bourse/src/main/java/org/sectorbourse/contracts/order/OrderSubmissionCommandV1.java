// 不可变的客户端现金订单提交意图，应用层用行情报价充实后交由生命周期端口。
// 校验账户/标的/幂等键为可见 ASCII，数量严格为正，并按订单类型强制限价、触发价、保护率的可选字段完全匹配。
// globalSequenceNo 为零表示按屏障顺序分配；客户端不可指定账户序列、预占记账或执行价格。
// 支持 MARKET/LIMIT/BASIC_STOP、DAY/GTC、逐单保证金杠杆和显式剩余量策略。

package org.sectorbourse.contracts.order;

import java.util.Objects;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 不可变的客户端订单提交意图。
 *
 * <p>应用服务会用一笔已提交的行情报价充实该命令，并调用 生命周期端口。客户端无法选择账户序列、预占账户记账或 执行价格。
 */
public final class OrderSubmissionCommandV1 {
  /** 持有账户标识。 */
  private final String accountId;

  /** 标的标识。 */
  private final String instrumentId;

  /** MVP 订单类型。 */
  private final OrderType orderType;

  /** 现金买入/卖出方向。 */
  private final OrderSide side;

  /** 严格为正的请求数量。 */
  private final Quantity requestedQuantity;

  /** 可选限价。 */
  private final Price limitPrice;

  /** 可选基础止损触发价。 */
  private final Price triggerPrice;

  /** 可选基础止损保护价。 */
  private final RateBps protectionBps;

  /** DAY 或 GTC 有效期。 */
  private final TimeInForce timeInForce;

  /** 保存代次隔离号。 */
  private final GenerationId generationId;

  /** 稳定的客户端幂等键。 */
  private final String idempotencyKey;

  /** 客户端命令创建时刻。 */
  private final long createdMoment;

  /** 期望的统一命令序列，零表示按屏障顺序分配。 */
  private final long globalSequenceNo;

  /** 可选高级订单条款。 */
  private final AdvancedOrderSpecV1 advancedSpec;

  /** 逐单保证金杠杆；现金订单固定为 1.0x。 */
  private final MarginLeverageV1 marginLeverage;

  /** 部分成交后的剩余数量策略。 */
  private final OrderFillPolicy fillPolicy;

  /**
   * 创建一个经过校验的现金订单意图。
   *
   * @param accountId 稳定的可见 ASCII 账户标识
   * @param instrumentId 稳定的可见 ASCII 标的标识
   * @param orderType MVP 订单类型
   * @param side 现金买入或卖出
   * @param requestedQuantity 严格为正的数量
   * @param limitPrice 可选限价
   * @param triggerPrice 可选止损触发价
   * @param protectionBps 可选止损保护价
   * @param timeInForce DAY 或 GTC
   * @param generationId 十位数字代次
   * @param idempotencyKey 稳定的可见 ASCII 幂等键
   * @param createdMoment 非负创建时刻
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果数量、标识或订单字段无效
   */
  public OrderSubmissionCommandV1(
      String accountId,
      String instrumentId,
      OrderType orderType,
      OrderSide side,
      Quantity requestedQuantity,
      Price limitPrice,
      Price triggerPrice,
      RateBps protectionBps,
      TimeInForce timeInForce,
      GenerationId generationId,
      String idempotencyKey,
      long createdMoment) {
    this(
        accountId,
        instrumentId,
        orderType,
        side,
        requestedQuantity,
        limitPrice,
        triggerPrice,
        protectionBps,
        timeInForce,
        generationId,
        idempotencyKey,
        createdMoment,
        0L);
  }

  /**
   * 创建一个带显式统一命令序列的现金订单意图。
   *
   * @param accountId 稳定的可见 ASCII 账户标识
   * @param instrumentId 稳定的可见 ASCII 标的标识
   * @param orderType MVP 订单类型
   * @param side 现金买入或卖出
   * @param requestedQuantity 严格为正的数量
   * @param limitPrice 可选限价
   * @param triggerPrice 可选止损触发价
   * @param protectionBps 可选止损保护价
   * @param timeInForce DAY 或 GTC
   * @param generationId 十位数字代次
   * @param idempotencyKey 稳定的可见 ASCII 幂等键
   * @param createdMoment 非负创建时刻
   * @param globalSequenceNo 期望的统一序列，零表示按顺序分配
   * @throws IllegalArgumentException 如果数量、标识或订单字段无效
   */
  public OrderSubmissionCommandV1(
      String accountId,
      String instrumentId,
      OrderType orderType,
      OrderSide side,
      Quantity requestedQuantity,
      Price limitPrice,
      Price triggerPrice,
      RateBps protectionBps,
      TimeInForce timeInForce,
      GenerationId generationId,
      String idempotencyKey,
      long createdMoment,
      long globalSequenceNo) {
    this(
        accountId,
        instrumentId,
        orderType,
        side,
        requestedQuantity,
        limitPrice,
        triggerPrice,
        protectionBps,
        timeInForce,
        generationId,
        idempotencyKey,
        createdMoment,
        globalSequenceNo,
        null);
  }

  /**
   * 创建带高级条款的订单意图。
   *
   * @param accountId 账户身份
   * @param instrumentId 标的身份
   * @param orderType 基础订单类型
   * @param side 方向
   * @param requestedQuantity 数量
   * @param limitPrice 可选限价
   * @param triggerPrice 可选触发价
   * @param protectionBps 可选保护率
   * @param timeInForce 基础有效期
   * @param generationId 保存代
   * @param idempotencyKey 幂等键
   * @param createdMoment 创建时刻
   * @param globalSequenceNo 初始序列
   * @param advancedSpec 可选高级条款
   */
  public OrderSubmissionCommandV1(
      String accountId,
      String instrumentId,
      OrderType orderType,
      OrderSide side,
      Quantity requestedQuantity,
      Price limitPrice,
      Price triggerPrice,
      RateBps protectionBps,
      TimeInForce timeInForce,
      GenerationId generationId,
      String idempotencyKey,
      long createdMoment,
      long globalSequenceNo,
      AdvancedOrderSpecV1 advancedSpec) {
    this(
        accountId,
        instrumentId,
        orderType,
        side,
        requestedQuantity,
        limitPrice,
        triggerPrice,
        protectionBps,
        timeInForce,
        generationId,
        idempotencyKey,
        createdMoment,
        globalSequenceNo,
        advancedSpec,
        MarginLeverageV1.defaults());
  }

  /**
   * 创建带逐单保证金杠杆的订单意图。
   *
   * @param accountId 账户身份
   * @param instrumentId 标的身份
   * @param orderType 基础订单类型
   * @param side 方向
   * @param requestedQuantity 数量
   * @param limitPrice 可选限价
   * @param triggerPrice 可选触发价
   * @param protectionBps 可选保护率
   * @param timeInForce 基础有效期
   * @param generationId 保存代
   * @param idempotencyKey 幂等键
   * @param createdMoment 创建时刻
   * @param globalSequenceNo 初始序列
   * @param advancedSpec 可选高级条款
   * @param marginLeverage 逐单保证金杠杆
   */
  public OrderSubmissionCommandV1(
      String accountId,
      String instrumentId,
      OrderType orderType,
      OrderSide side,
      Quantity requestedQuantity,
      Price limitPrice,
      Price triggerPrice,
      RateBps protectionBps,
      TimeInForce timeInForce,
      GenerationId generationId,
      String idempotencyKey,
      long createdMoment,
      long globalSequenceNo,
      AdvancedOrderSpecV1 advancedSpec,
      MarginLeverageV1 marginLeverage) {
    this(
        accountId,
        instrumentId,
        orderType,
        side,
        requestedQuantity,
        limitPrice,
        triggerPrice,
        protectionBps,
        timeInForce,
        generationId,
        idempotencyKey,
        createdMoment,
        globalSequenceNo,
        advancedSpec,
        marginLeverage,
        OrderFillPolicy.PARTIAL_CANCEL);
  }

  /** 创建带显式剩余量策略的订单意图。 */
  public OrderSubmissionCommandV1(
      String accountId,
      String instrumentId,
      OrderType orderType,
      OrderSide side,
      Quantity requestedQuantity,
      Price limitPrice,
      Price triggerPrice,
      RateBps protectionBps,
      TimeInForce timeInForce,
      GenerationId generationId,
      String idempotencyKey,
      long createdMoment,
      long globalSequenceNo,
      AdvancedOrderSpecV1 advancedSpec,
      MarginLeverageV1 marginLeverage,
      OrderFillPolicy fillPolicy) {
    this.accountId = OrderContractText.requireIdentifier(accountId, "accountId", 64);
    this.instrumentId = OrderContractText.requireIdentifier(instrumentId, "instrumentId", 128);
    this.orderType = Objects.requireNonNull(orderType, "orderType");
    this.side = Objects.requireNonNull(side, "side");
    this.requestedQuantity = Objects.requireNonNull(requestedQuantity, "requestedQuantity");
    if (requestedQuantity.units() <= 0L) {
      throw new IllegalArgumentException("requestedQuantity must be strictly positive");
    }
    this.limitPrice = limitPrice;
    this.triggerPrice = triggerPrice;
    this.protectionBps = protectionBps;
    validateOrderFields(orderType, limitPrice, triggerPrice, protectionBps);
    this.timeInForce = Objects.requireNonNull(timeInForce, "timeInForce");
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.idempotencyKey =
        OrderContractText.requireIdentifier(idempotencyKey, "idempotencyKey", 256);
    if (createdMoment < 0L) {
      throw new IllegalArgumentException("createdMoment must be non-negative");
    }
    if (globalSequenceNo < 0L) {
      throw new IllegalArgumentException("globalSequenceNo must be non-negative");
    }
    this.createdMoment = createdMoment;
    this.globalSequenceNo = globalSequenceNo;
    this.advancedSpec = advancedSpec;
    this.marginLeverage = Objects.requireNonNull(marginLeverage, "marginLeverage");
    this.fillPolicy = Objects.requireNonNull(fillPolicy, "fillPolicy");
    if (fillPolicy == OrderFillPolicy.REMAINING_ACTIVE
        && (timeInForce != TimeInForce.GTC
            || advancedSpec != null
            || orderType == OrderType.BASIC_STOP)) {
      throw new IllegalArgumentException(
          "REMAINING_ACTIVE requires a GTC market or limit order without advanced terms");
    }
    if (fillPolicy == OrderFillPolicy.DAY) {
      throw new IllegalArgumentException("DAY fill policy is not supported by order submission");
    }
  }

  /**
   * 返回账户标识。
   *
   * @return 可见 ASCII 账户 ID
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回标的标识。
   *
   * @return 可见 ASCII 标的 ID
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回 MVP 订单类型。
   *
   * @return 订单类型
   */
  public OrderType orderType() {
    return orderType;
  }

  /**
   * 返回现金方向。
   *
   * @return 买入或卖出
   */
  public OrderSide side() {
    return side;
  }

  /**
   * 返回请求的数量。
   *
   * @return 严格为正的数量
   */
  public Quantity requestedQuantity() {
    return requestedQuantity;
  }

  /**
   * 返回可选限价。
   *
   * @return 可选限价
   */
  public java.util.Optional<Price> limitPrice() {
    return java.util.Optional.ofNullable(limitPrice);
  }

  /**
   * 返回可选触发价。
   *
   * @return 可选触发价
   */
  public java.util.Optional<Price> triggerPrice() {
    return java.util.Optional.ofNullable(triggerPrice);
  }

  /**
   * 返回可选保护比率。
   *
   * @return 可选保护价
   */
  public java.util.Optional<RateBps> protectionBps() {
    return java.util.Optional.ofNullable(protectionBps);
  }

  /**
   * 返回 DAY 或 GTC 有效期。
   *
   * @return 有效期
   */
  public TimeInForce timeInForce() {
    return timeInForce;
  }

  /**
   * 返回保存代次。
   *
   * @return 十位数字代次
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回客户端幂等键。
   *
   * @return 可见 ASCII 键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回命令创建时刻。
   *
   * @return 非负时刻
   */
  public long createdMoment() {
    return createdMoment;
  }

  /**
   * 返回期望的统一命令序列。
   *
   * @return 非负序列，零表示请求按顺序分配
   */
  public long globalSequenceNo() {
    return globalSequenceNo;
  }

  /** 返回可选高级条款。 */
  public java.util.Optional<AdvancedOrderSpecV1> advancedSpec() {
    return java.util.Optional.ofNullable(advancedSpec);
  }

  /**
   * 返回逐单保证金杠杆。
   *
   * @return 已校验杠杆
   */
  public MarginLeverageV1 marginLeverage() {
    return marginLeverage;
  }

  /** 返回部分成交后的剩余量策略。 */
  public OrderFillPolicy fillPolicy() {
    return fillPolicy;
  }

  /** 返回替换剩余量策略后的不可变命令。 */
  public OrderSubmissionCommandV1 withFillPolicy(OrderFillPolicy nextFillPolicy) {
    return new OrderSubmissionCommandV1(
        accountId,
        instrumentId,
        orderType,
        side,
        requestedQuantity,
        limitPrice,
        triggerPrice,
        protectionBps,
        timeInForce,
        generationId,
        idempotencyKey,
        createdMoment,
        globalSequenceNo,
        advancedSpec,
        marginLeverage,
        nextFillPolicy);
  }

  /** 比较完整的客户端意图。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OrderSubmissionCommandV1)) {
      return false;
    }
    OrderSubmissionCommandV1 that = (OrderSubmissionCommandV1) other;
    return createdMoment == that.createdMoment
        && accountId.equals(that.accountId)
        && instrumentId.equals(that.instrumentId)
        && orderType == that.orderType
        && side == that.side
        && requestedQuantity.equals(that.requestedQuantity)
        && Objects.equals(limitPrice, that.limitPrice)
        && Objects.equals(triggerPrice, that.triggerPrice)
        && Objects.equals(protectionBps, that.protectionBps)
        && timeInForce == that.timeInForce
        && generationId.equals(that.generationId)
        && idempotencyKey.equals(that.idempotencyKey)
        && globalSequenceNo == that.globalSequenceNo
        && Objects.equals(advancedSpec, that.advancedSpec)
        && marginLeverage.equals(that.marginLeverage)
        && fillPolicy == that.fillPolicy;
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希值。 */
  @Override
  public int hashCode() {
    return Objects.hash(
        accountId,
        instrumentId,
        orderType,
        side,
        requestedQuantity,
        limitPrice,
        triggerPrice,
        protectionBps,
        timeInForce,
        generationId,
        idempotencyKey,
        createdMoment,
        globalSequenceNo,
        advancedSpec,
        marginLeverage,
        fillPolicy);
  }

  /** 对单一订单类型强制要求可选价格的存在性完全匹配。 */
  private static void validateOrderFields(
      OrderType orderType, Price limitPrice, Price triggerPrice, RateBps protectionBps) {
    final boolean hasLimit;
    final boolean hasTrigger;
    final boolean hasProtection;
    switch (orderType) {
      case MARKET:
        hasLimit = false;
        hasTrigger = false;
        hasProtection = false;
        break;
      case LIMIT:
        hasLimit = true;
        hasTrigger = false;
        hasProtection = false;
        break;
      case BASIC_STOP:
        hasLimit = false;
        hasTrigger = true;
        hasProtection = true;
        break;
      default:
        throw new AssertionError("unreachable order type");
    }
    if ((limitPrice != null) != hasLimit
        || (triggerPrice != null) != hasTrigger
        || (protectionBps != null) != hasProtection) {
      throw new IllegalArgumentException("order fields do not match the MVP order type");
    }
    if (protectionBps != null && protectionBps.minorUnits() < 0L) {
      throw new IllegalArgumentException("basic-stop protection must be non-negative");
    }
  }
}
