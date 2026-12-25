/*
 * 职责：承载 Rust 已提交的阶段3 MVP 现金订单不可变 DTO。
 * 边界：Java 只保存订单字段；状态迁移矩阵、数量范围与完成态约束由 Rust 单源负责。
 */

package org.sectorbourse.contracts.order;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 不可变的阶段 3 MVP 现金订单。
 *
 * <p>仅接受现金买入/卖出、市价/限价/基本止损、DAY/GTC，以及 PARTIAL_CANCEL 或 REMAINING_ACTIVE。该 订单携带稳定的账户与全局序列标识、乐观版本号，以及
 * 当前的预占引用。它有意不提供杠杆、做空、商品、基金或 玩家 IPO 能力。
 */
public final class OrderV2 {
  /** 持有账户标识。 */
  private final String accountId;

  /** 持久化存档代次围栏。 */
  private final GenerationId generationId;

  /** 稳定订单标识。 */
  private final String orderId;

  /** 标的标识。 */
  private final String instrumentId;

  /** MVP 订单类型。 */
  private final OrderType orderType;

  /** 现金买入或卖出方向。 */
  private final OrderSide side;

  /** 原始请求数量。 */
  private final Quantity requestedQuantity;

  /** 未成交数量。 */
  private final Quantity remainingQuantity;

  /** 可选限价。 */
  private final Price limitPrice;

  /** 可选基本止损触发价。 */
  private final Price triggerPrice;

  /** 可选基本止损保护率。 */
  private final RateBps protectionBps;

  /** DAY 或 GTC 有效期。 */
  private final TimeInForce timeInForce;

  /** 当前生命周期状态。 */
  private final OrderStatus status;

  /** 可选的活跃预占标识。 */
  private final String reservationId;

  /** 冻结余量策略。 */
  private final OrderFillPolicy fillPolicy;

  /** 严格为正的乐观版本号。 */
  private final long version;

  /** 稳定的客户端幂等键。 */
  private final String idempotencyKey;

  /** 创建 tick。 */
  private final long createdMoment;

  /** 账户级稳定序列。 */
  private final long sequenceNo;

  /** 统一的全局命令序列。 */
  private final long globalSequenceNo;

  /** 可选的最新生命周期原因。 */
  private final OrderReasonCode reasonCode;

  /**
   * 承载 Rust 已提交的阶段 3 MVP 订单字段。
   *
   * @param accountId 稳定的可见 ASCII 账户标识
   * @param generationId 持久化存档代次
   * @param orderId 稳定的可见 ASCII 订单标识
   * @param instrumentId 稳定的可见 ASCII 标的标识
   * @param orderType MVP 订单类型
   * @param side 现金买入或卖出
   * @param requestedQuantity 严格为正的请求数量
   * @param remainingQuantity 非负且不大于请求数量的数量
   * @param limitPrice 可选限价
   * @param triggerPrice 可选基本止损触发价
   * @param protectionBps 可选基本止损保护
   * @param timeInForce DAY 或 GTC
   * @param status 生命周期状态
   * @param reservationId 可选预占标识
   * @param fillPolicy 冻结的 PARTIAL_CANCEL 策略
   * @param version 严格为正的乐观版本号
   * @param idempotencyKey 稳定的可见 ASCII 幂等键
   * @param createdMoment 非负创建 tick
   * @param sequenceNo 非负账户序列
   * @param globalSequenceNo 非负全局序列
   * @param reasonCode 可选原因
   * @throws NullPointerException 如果必需参数为 {@code null}
   */
  public OrderV2(
      String accountId,
      GenerationId generationId,
      String orderId,
      String instrumentId,
      OrderType orderType,
      OrderSide side,
      Quantity requestedQuantity,
      Quantity remainingQuantity,
      Price limitPrice,
      Price triggerPrice,
      RateBps protectionBps,
      TimeInForce timeInForce,
      OrderStatus status,
      String reservationId,
      OrderFillPolicy fillPolicy,
      long version,
      String idempotencyKey,
      long createdMoment,
      long sequenceNo,
      long globalSequenceNo,
      OrderReasonCode reasonCode) {
    this.accountId = Objects.requireNonNull(accountId, "accountId");
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.orderId = Objects.requireNonNull(orderId, "orderId");
    this.instrumentId = Objects.requireNonNull(instrumentId, "instrumentId");
    this.orderType = Objects.requireNonNull(orderType, "orderType");
    this.side = Objects.requireNonNull(side, "side");
    this.requestedQuantity = Objects.requireNonNull(requestedQuantity, "requestedQuantity");
    this.remainingQuantity = Objects.requireNonNull(remainingQuantity, "remainingQuantity");
    this.limitPrice = limitPrice;
    this.triggerPrice = triggerPrice;
    this.protectionBps = protectionBps;
    this.timeInForce = Objects.requireNonNull(timeInForce, "timeInForce");
    this.status = Objects.requireNonNull(status, "status");
    this.reservationId = reservationId;
    this.fillPolicy = Objects.requireNonNull(fillPolicy, "fillPolicy");
    this.version = version;
    this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey");
    this.createdMoment = createdMoment;
    this.sequenceNo = sequenceNo;
    this.globalSequenceNo = globalSequenceNo;
    this.reasonCode = reasonCode;
  }

  /**
   * 返回持有账户标识。
   *
   * @return 可见 ASCII 账户 id
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回持久化存档代次。
   *
   * @return 十位数字代次
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回稳定订单标识。
   *
   * @return 可见 ASCII 订单 id
   */
  public String orderId() {
    return orderId;
  }

  /**
   * 返回标的标识。
   *
   * @return 可见 ASCII 标的 id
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
   * 返回原始请求数量。
   *
   * @return 严格为正的数量
   */
  public Quantity requestedQuantity() {
    return requestedQuantity;
  }

  /**
   * 返回剩余数量。
   *
   * @return 非负数量
   */
  public Quantity remainingQuantity() {
    return remainingQuantity;
  }

  /**
   * 返回可选限价。
   *
   * @return 可选限价
   */
  public Optional<Price> limitPrice() {
    return Optional.ofNullable(limitPrice);
  }

  /**
   * 返回可选基本止损触发价。
   *
   * @return 可选触发价
   */
  public Optional<Price> triggerPrice() {
    return Optional.ofNullable(triggerPrice);
  }

  /**
   * 返回可选基本止损保护。
   *
   * @return 可选保护率
   */
  public Optional<RateBps> protectionBps() {
    return Optional.ofNullable(protectionBps);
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
   * 返回生命周期状态。
   *
   * @return 当前状态
   */
  public OrderStatus status() {
    return status;
  }

  /**
   * 返回可选预占标识。
   *
   * @return 可选预占 id
   */
  public Optional<String> reservationId() {
    return Optional.ofNullable(reservationId);
  }

  /**
   * 返回冻结余量策略。
   *
   * @return PARTIAL_CANCEL
   */
  public OrderFillPolicy fillPolicy() {
    return fillPolicy;
  }

  /**
   * 返回乐观订单版本号。
   *
   * @return 严格为正的版本号
   */
  public long version() {
    return version;
  }

  /**
   * 返回稳定幂等键。
   *
   * @return 可见 ASCII 键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回创建 tick。
   *
   * @return 非负 tick
   */
  public long createdMoment() {
    return createdMoment;
  }

  /**
   * 返回账户序列。
   *
   * @return 非负序列
   */
  public long sequenceNo() {
    return sequenceNo;
  }

  /**
   * 返回全局命令序列。
   *
   * @return 非负序列
   */
  public long globalSequenceNo() {
    return globalSequenceNo;
  }

  /**
   * 返回可选最新原因。
   *
   * @return 可选稳定原因
   */
  public Optional<OrderReasonCode> reasonCode() {
    return Optional.ofNullable(reasonCode);
  }

  /** 比较所有持久化的订单字段。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OrderV2)) {
      return false;
    }
    OrderV2 that = (OrderV2) other;
    return version == that.version
        && createdMoment == that.createdMoment
        && sequenceNo == that.sequenceNo
        && globalSequenceNo == that.globalSequenceNo
        && accountId.equals(that.accountId)
        && generationId.equals(that.generationId)
        && orderId.equals(that.orderId)
        && instrumentId.equals(that.instrumentId)
        && orderType == that.orderType
        && side == that.side
        && requestedQuantity.equals(that.requestedQuantity)
        && remainingQuantity.equals(that.remainingQuantity)
        && Objects.equals(limitPrice, that.limitPrice)
        && Objects.equals(triggerPrice, that.triggerPrice)
        && Objects.equals(protectionBps, that.protectionBps)
        && timeInForce == that.timeInForce
        && status == that.status
        && Objects.equals(reservationId, that.reservationId)
        && fillPolicy == that.fillPolicy
        && idempotencyKey.equals(that.idempotencyKey)
        && reasonCode == that.reasonCode;
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希值。 */
  @Override
  public int hashCode() {
    return Objects.hash(
        accountId,
        generationId,
        orderId,
        instrumentId,
        orderType,
        side,
        requestedQuantity,
        remainingQuantity,
        limitPrice,
        triggerPrice,
        protectionBps,
        timeInForce,
        status,
        reservationId,
        fillPolicy,
        version,
        idempotencyKey,
        createdMoment,
        sequenceNo,
        globalSequenceNo,
        reasonCode);
  }
}
