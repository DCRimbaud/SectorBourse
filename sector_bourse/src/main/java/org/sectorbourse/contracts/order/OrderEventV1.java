/*
 * 职责：承载 Rust 已提交订单生命周期事件的不可变 DTO。
 * 边界：Java 只保存字段并做防御性空检查，不重复序列、标识或哈希校验。
 */

package org.sectorbourse.contracts.order;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.ledger.Money;

/**
 * 不可变的只追加订单生命周期事件。
 *
 * <p>事件仅通过订单读视图返回。对单个订单而言，更大的事件序列严格 单调递增，且任何 API 都不会更新或移除已提交的事件。
 */
public final class OrderEventV1 {
  /** 稳定的事件标识。 */
  private final String eventId;

  /** 所属订单标识。 */
  private final String orderId;

  /** 严格递增的订单事件序列。 */
  private final long eventSequence;

  /** 可选的前置状态。 */
  private final OrderStatus fromStatus;

  /** 必需的结果状态。 */
  private final OrderStatus toStatus;

  /** 事件 tick。 */
  private final long tick;

  /** 可选的执行尝试标识。 */
  private final String attemptId;

  /** 带符号的资金预占增量。 */
  private final Money reservationDelta;

  /** 可选的成交交易标识。 */
  private final String tradeId;

  /** 可选的稳定原因。 */
  private final OrderReasonCode reasonCode;

  /** 关联标识。 */
  private final String correlationId;

  /** 可选的已提交快照哈希。 */
  private final String snapshotHash;

  /**
   * 创建一个不可变的订单事件。
   *
   * @param eventId 稳定的可见 ASCII 事件标识
   * @param orderId 稳定的可见 ASCII 订单标识
   * @param eventSequence 严格为正的事件序列
   * @param fromStatus 可选的前置状态
   * @param toStatus 必需的结果状态
   * @param tick 非负的事件 tick
   * @param attemptId 可选的可见 ASCII 尝试标识
   * @param reservationDelta 带符号的预占资金增量
   * @param tradeId 可选的可见 ASCII 交易标识
   * @param reasonCode 可选的原因
   * @param correlationId 稳定的可见 ASCII 关联标识
   * @param snapshotHash 可选的小写 SHA-256 快照哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   */
  public OrderEventV1(
      String eventId,
      String orderId,
      long eventSequence,
      OrderStatus fromStatus,
      OrderStatus toStatus,
      long tick,
      String attemptId,
      Money reservationDelta,
      String tradeId,
      OrderReasonCode reasonCode,
      String correlationId,
      String snapshotHash) {
    this.eventId = Objects.requireNonNull(eventId, "eventId");
    this.orderId = Objects.requireNonNull(orderId, "orderId");
    this.eventSequence = eventSequence;
    this.fromStatus = fromStatus;
    this.toStatus = Objects.requireNonNull(toStatus, "toStatus");
    this.tick = tick;
    this.attemptId = attemptId;
    this.reservationDelta = Objects.requireNonNull(reservationDelta, "reservationDelta");
    this.tradeId = tradeId;
    this.reasonCode = reasonCode;
    this.correlationId = Objects.requireNonNull(correlationId, "correlationId");
    this.snapshotHash = snapshotHash;
  }

  /**
   * 返回稳定的事件标识。
   *
   * @return 可见 ASCII 事件 id
   */
  public String eventId() {
    return eventId;
  }

  /**
   * 返回所属订单标识。
   *
   * @return 可见 ASCII 订单 id
   */
  public String orderId() {
    return orderId;
  }

  /**
   * 返回事件序列。
   *
   * @return 严格为正的序列
   */
  public long eventSequence() {
    return eventSequence;
  }

  /**
   * 返回可选的前置状态。
   *
   * @return 可选的状态
   */
  public Optional<OrderStatus> fromStatus() {
    return Optional.ofNullable(fromStatus);
  }

  /**
   * 返回结果状态。
   *
   * @return 非空状态
   */
  public OrderStatus toStatus() {
    return toStatus;
  }

  /**
   * 返回事件 tick。
   *
   * @return 非负 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回可选的执行尝试标识。
   *
   * @return 可选的尝试 id
   */
  public Optional<String> attemptId() {
    return Optional.ofNullable(attemptId);
  }

  /**
   * 返回带符号的资金预占增量。
   *
   * @return 预占资金增量
   */
  public Money reservationDelta() {
    return reservationDelta;
  }

  /**
   * 返回可选的交易标识。
   *
   * @return 可选的交易 id
   */
  public Optional<String> tradeId() {
    return Optional.ofNullable(tradeId);
  }

  /**
   * 返回可选的稳定原因。
   *
   * @return 可选的原因
   */
  public Optional<OrderReasonCode> reasonCode() {
    return Optional.ofNullable(reasonCode);
  }

  /**
   * 返回关联标识。
   *
   * @return 可见 ASCII 关联 id
   */
  public String correlationId() {
    return correlationId;
  }

  /**
   * 返回可选的已提交快照哈希。
   *
   * @return 可选的小写 SHA-256 哈希
   */
  public Optional<String> snapshotHash() {
    return Optional.ofNullable(snapshotHash);
  }

  /** 比较每个事件字段。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OrderEventV1)) {
      return false;
    }
    OrderEventV1 that = (OrderEventV1) other;
    return eventSequence == that.eventSequence
        && tick == that.tick
        && eventId.equals(that.eventId)
        && orderId.equals(that.orderId)
        && fromStatus == that.fromStatus
        && toStatus == that.toStatus
        && Objects.equals(attemptId, that.attemptId)
        && reservationDelta.equals(that.reservationDelta)
        && Objects.equals(tradeId, that.tradeId)
        && reasonCode == that.reasonCode
        && correlationId.equals(that.correlationId)
        && Objects.equals(snapshotHash, that.snapshotHash);
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希值。 */
  @Override
  public int hashCode() {
    return Objects.hash(
        eventId,
        orderId,
        eventSequence,
        fromStatus,
        toStatus,
        tick,
        attemptId,
        reservationDelta,
        tradeId,
        reasonCode,
        correlationId,
        snapshotHash);
  }
}
