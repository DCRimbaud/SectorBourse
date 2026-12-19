// 不可变的订单预览结果，携带保守预占或稳定的拒绝原因，二者互斥。
// 不变量：available 为 true 时 reservation 必填且 reasonCode 必为 null，反之亦然；
// 载荷与可用性不一致时构造器抛出 IllegalArgumentException。

package org.sectorbourse.contracts.order;

import java.util.Optional;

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

  /**
   * 创建一个预览结果。
   *
   * @param available 预占检查是否通过
   * @param reservation 可用时必填
   * @param reasonCode 不可用时必填
   * @throws IllegalArgumentException 当可用性与载荷不一致时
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
    this.available = available;
    this.reservation = reservation;
    this.reasonCode = reasonCode;
    this.marginLong = marginLong;
    if (available != (reservation != null) || available == (reasonCode != null)) {
      throw new IllegalArgumentException("preview payload is inconsistent");
    }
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
}
