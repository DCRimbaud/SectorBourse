/*
 * 职责：承载 Rust 订单预览结果的不可变 DTO，保存可用性、预占、原因与保证金预览。
 * 边界：Java 只映射互斥载荷，不重新判定可用性或拒绝原因。
 */

package org.sectorbourse.contracts.order;

import java.util.Optional;
import org.sectorbourse.contracts.market.Price;

/**
 * 不可变的订单预览，不包含任何已提交的变更。
 *
 * <p>可用的预览携带提交时将尝试的保守预占。一个 不可用的预览携带一个稳定的拒绝原因。
 */
public final class OrderPreviewV1 {
  /** 当前提交是否看起来可行。 */
  private final boolean available;

  /** 可选的保守预占。 */
  private final ReservationV1 reservation;

  /** 可选的拒绝原因。 */
  private final OrderReasonCode reasonCode;

  /** 可选保证金多头经济预览。 */
  private final MarginLongPreviewV1 marginLong;

  /** 当前买价；不可用预览为空。 */
  private final Price bidPrice;

  /** 当前卖价；不可用预览为空。 */
  private final Price askPrice;

  /** 预计成交冲击基点原始值。 */
  private final long estimatedImpactBpsMinorUnits;

  /** 显式滑点预算对应的最差成交价；不可用预览为空。 */
  private final Price worstFillPrice;

  /**
   * 创建一个预览结果。
   *
   * @param available 预占检查是否通过
   * @param reservation 可用时必填
   * @param reasonCode 不可用时必填
   */
  public OrderPreviewV1(boolean available, ReservationV1 reservation, OrderReasonCode reasonCode) {
    this(available, reservation, reasonCode, null);
  }

  /**
   * 创建带保证金多头经济预览的结果。
   *
   * @param available 预占检查是否通过
   * @param reservation 可用时必填
   * @param reasonCode 不可用时必填
   * @param marginLong 可选保证金多头经济预览
   */
  public OrderPreviewV1(
      boolean available,
      ReservationV1 reservation,
      OrderReasonCode reasonCode,
      MarginLongPreviewV1 marginLong) {
    this(available, reservation, reasonCode, marginLong, null, null, 0L, null);
  }

  /**
   * 创建带真实盘口、预计冲击和最差成交价的预览。
   *
   * @param available 预占检查是否通过
   * @param reservation 可用时必填
   * @param reasonCode 不可用时必填
   * @param marginLong 可选保证金多头经济预览
   * @param bidPrice 可用时当前买价
   * @param askPrice 可用时当前卖价
   * @param estimatedImpactBpsMinorUnits 预计冲击基点原始值
   * @param worstFillPrice 可用时滑点预算内的最差成交价
   */
  public OrderPreviewV1(
      boolean available,
      ReservationV1 reservation,
      OrderReasonCode reasonCode,
      MarginLongPreviewV1 marginLong,
      Price bidPrice,
      Price askPrice,
      long estimatedImpactBpsMinorUnits,
      Price worstFillPrice) {
    this.available = available;
    this.reservation = reservation;
    this.reasonCode = reasonCode;
    this.marginLong = marginLong;
    this.bidPrice = bidPrice;
    this.askPrice = askPrice;
    this.estimatedImpactBpsMinorUnits = estimatedImpactBpsMinorUnits;
    this.worstFillPrice = worstFillPrice;
  }

  /**
   * 返回当前提交是否看起来可行。
   *
   * @return 当预占符合已提交状态时为 {@code true}
   */
  public boolean available() {
    return available;
  }

  /**
   * 返回可选的预占预览。
   *
   * @return 可选的预占
   */
  public Optional<ReservationV1> reservation() {
    return Optional.ofNullable(reservation);
  }

  /**
   * 返回可选的拒绝原因。
   *
   * @return 可选的原因
   */
  public Optional<OrderReasonCode> reasonCode() {
    return Optional.ofNullable(reasonCode);
  }

  /**
   * 返回可选保证金多头经济预览。
   *
   * @return 可选保证金经济预览
   */
  public Optional<MarginLongPreviewV1> marginLong() {
    return Optional.ofNullable(marginLong);
  }

  /** 返回可用预览的当前买价。 */
  public Optional<Price> bidPrice() {
    return Optional.ofNullable(bidPrice);
  }

  /** 返回可用预览的当前卖价。 */
  public Optional<Price> askPrice() {
    return Optional.ofNullable(askPrice);
  }

  /** 返回预计成交冲击基点原始值。 */
  public long estimatedImpactBpsMinorUnits() {
    return estimatedImpactBpsMinorUnits;
  }

  /** 返回可用预览的滑点预算最差成交价。 */
  public Optional<Price> worstFillPrice() {
    return Optional.ofNullable(worstFillPrice);
  }
}
