// 单笔现金成交执行的不可变结果，按状态严格配对载荷。
// COMMITTED/REPLAYED 必须携带完整订单视图且无原因码；REJECTED 必须携带稳定原因码且无订单视图；RECOVERY_REQUIRED 必须携带非空白恢复证据。
// 提供 rejected 静态工厂；构造时校验状态与载荷一致性，不一致抛 IllegalArgumentException。

package org.sectorbourse.contracts.order;

import java.util.Objects;
import java.util.Optional;

/**
 * 一次窄口径现金成交执行的不可变结果。
 *
 * <p>已提交与重放的结果会暴露完整的已提交订单视图。被拒绝与 需要恢复的结果会暴露稳定原因且不暴露订单视图。
 */
public final class CashFillExecutionResultV1 {
  /** 执行结果。 */
  private final CashFillExecutionStatusV1 status;

  /** 可选的已提交订单视图。 */
  private final OrderReadViewV1 orderView;

  /** 可选的稳定原因。 */
  private final OrderReasonCode reasonCode;

  /** 可选的进程本地恢复证据。 */
  private final String recoveryEvidence;

  /**
   * 创建一个一致配对的现金成交结果。
   *
   * @param status 执行结果
   * @param orderView 成功结果对应的已提交视图
   * @param reasonCode 可选的稳定原因
   * @throws NullPointerException 当 {@code status} 为 {@code null} 时
   * @throws IllegalArgumentException 当 status 与载荷不一致时
   */
  public CashFillExecutionResultV1(
      CashFillExecutionStatusV1 status, OrderReadViewV1 orderView, OrderReasonCode reasonCode) {
    this(status, orderView, reasonCode, null);
  }

  /**
   * 创建一个带可选恢复证据的现金成交结果。
   *
   * @param status 执行结果
   * @param orderView 成功结果对应的已提交视图
   * @param reasonCode 可选的稳定原因
   * @param recoveryEvidence 仅需要恢复的结果才允许非空白证据
   * @throws NullPointerException 当 {@code status} 为 {@code null} 时
   * @throws IllegalArgumentException 当 status 与载荷不一致时
   */
  public CashFillExecutionResultV1(
      CashFillExecutionStatusV1 status,
      OrderReadViewV1 orderView,
      OrderReasonCode reasonCode,
      String recoveryEvidence) {
    this.status = Objects.requireNonNull(status, "status");
    this.orderView = orderView;
    this.reasonCode = reasonCode;
    this.recoveryEvidence = recoveryEvidence;
    boolean successful =
        status == CashFillExecutionStatusV1.COMMITTED
            || status == CashFillExecutionStatusV1.REPLAYED;
    if (successful != (orderView != null) || (!successful && reasonCode == null)) {
      throw new IllegalArgumentException("cash-fill result payload is inconsistent");
    }
    if (status == CashFillExecutionStatusV1.RECOVERY_REQUIRED) {
      if (recoveryEvidence == null || recoveryEvidence.trim().isEmpty()) {
        throw new IllegalArgumentException("cash-fill recovery result requires evidence");
      }
    } else if (recoveryEvidence != null) {
      throw new IllegalArgumentException("cash-fill recovery evidence requires recovery status");
    }
  }

  /**
   * 创建一个被拒绝的结果。
   *
   * @param reason 稳定的拒绝原因
   * @return 不可变的拒绝
   */
  public static CashFillExecutionResultV1 rejected(OrderReasonCode reason) {
    return new CashFillExecutionResultV1(CashFillExecutionStatusV1.REJECTED, null, reason);
  }

  /**
   * 返回执行结果。
   *
   * @return 结果状态
   */
  public CashFillExecutionStatusV1 status() {
    return status;
  }

  /**
   * 返回可选的已提交订单视图。
   *
   * @return 可选的订单视图
   */
  public Optional<OrderReadViewV1> orderView() {
    return Optional.ofNullable(orderView);
  }

  /**
   * 返回可选的稳定原因。
   *
   * @return 可选的原因代码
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
