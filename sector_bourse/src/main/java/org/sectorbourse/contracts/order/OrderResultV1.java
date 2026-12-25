/*
 * 职责：承载 Rust 订单生命周期命令结果的不可变 DTO。
 * 边界：Java 只保存状态、订单视图、原因与恢复证据，不重复配对或状态规则校验。
 */

package org.sectorbourse.contracts.order;

import java.util.Objects;
import java.util.Optional;

/**
 * 不可变的生命周期命令结果。
 *
 * <p>被拒绝的结果携带稳定原因且不含订单。已接受、已重放、已更新、已取消 以及已过期的结果携带完整的已提交读视图。
 */
public final class OrderResultV1 {
  /** 命令结果。 */
  private final OrderCommandStatusV1 status;

  /** 可选的已提交订单视图。 */
  private final OrderReadViewV1 orderView;

  /** 可选的稳定原因。 */
  private final OrderReasonCode reasonCode;

  /** 可选的进程本地恢复证据。 */
  private final String recoveryEvidence;

  /**
   * 创建一个一致配对的订单结果。
   *
   * @param status 命令结果
   * @param orderView 非拒绝结果的已提交订单视图
   * @param reasonCode 可选的稳定原因
   * @throws NullPointerException 如果 {@code status} 为 {@code null}
   */
  public OrderResultV1(
      OrderCommandStatusV1 status, OrderReadViewV1 orderView, OrderReasonCode reasonCode) {
    this(status, orderView, reasonCode, null);
  }

  /**
   * 创建一个一致配对且带可选恢复证据的订单结果。
   *
   * @param status 命令结果
   * @param orderView 非拒绝结果的已提交订单视图
   * @param reasonCode 可选的稳定原因
   * @param recoveryEvidence 仅当结果要求恢复时提供非空白证据
   * @throws NullPointerException 如果 {@code status} 为 {@code null}
   */
  public OrderResultV1(
      OrderCommandStatusV1 status,
      OrderReadViewV1 orderView,
      OrderReasonCode reasonCode,
      String recoveryEvidence) {
    this.status = Objects.requireNonNull(status, "status");
    this.orderView = orderView;
    this.reasonCode = reasonCode;
    this.recoveryEvidence = recoveryEvidence;
  }

  /**
   * 创建一个被拒绝的结果。
   *
   * @param reason 稳定的拒绝原因
   * @return 不可变的拒绝结果
   */
  public static OrderResultV1 rejected(OrderReasonCode reason) {
    return new OrderResultV1(OrderCommandStatusV1.REJECTED, null, reason);
  }

  /**
   * 创建一个要求恢复且带显式证据的结果。
   *
   * @param reason 稳定的恢复原因
   * @param evidence 非空白的归属方或回滚证据
   * @return 不可变的要求恢复的结果
   */
  public static OrderResultV1 recoveryRequired(OrderReasonCode reason, String evidence) {
    return new OrderResultV1(OrderCommandStatusV1.RECOVERY_REQUIRED, null, reason, evidence);
  }

  /**
   * 返回命令结果。
   *
   * @return 结果状态
   */
  public OrderCommandStatusV1 status() {
    return status;
  }

  /**
   * 返回可选的已提交订单视图。
   *
   * @return 可选的读视图
   */
  public Optional<OrderReadViewV1> orderView() {
    return Optional.ofNullable(orderView);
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
   * 存在时返回进程本地恢复证据。
   *
   * @return 可选的非空白证据
   */
  public Optional<String> recoveryEvidence() {
    return Optional.ofNullable(recoveryEvidence);
  }
}
