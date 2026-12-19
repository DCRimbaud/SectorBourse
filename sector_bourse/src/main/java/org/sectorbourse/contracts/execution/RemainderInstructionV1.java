// 未成交数量的不可变余量指令投影，携带指令 id、父意图 id、剩余数量、动作与原因代码。
// 仅为投影：不取消持久化订单也不释放预留，Stage 3 能力在 Stage 2 中不存在。
// 不变量：剩余数量严格为正，标识符为不超过 128 字符的可见 ASCII；动作与原因代码必须一一配对（如 EXPIRE 对应 DAY_EXPIRED，WAIT
// 对应流动性停滞或待触发/待保护），否则构造抛出异常。

package org.sectorbourse.contracts.execution;

import java.util.Objects;
import org.sectorbourse.contracts.market.Quantity;

/**
 * 不可变的指令，表示未提议执行的数量。
 *
 * <p>该指令仅为投影。它不会取消持久化订单或释放预留， 因为这些 Stage 3 能力在 Stage 2 中不存在。
 */
public final class RemainderInstructionV1 {
  /** 稳定的余量指令标识。 */
  private final String remainderInstructionId;

  /** 父执行意图标识。 */
  private final String intentId;

  /** 严格为正的剩余数量。 */
  private final Quantity remainingQuantity;

  /** 显式的余量动作。 */
  private final RemainderAction action;

  /** 稳定的投影原因。 */
  private final ExecutionProjectionReasonCode reasonCode;

  /**
   * 创建一个不可变的余量指令。
   *
   * @param remainderInstructionId 稳定的可见 ASCII 指令标识
   * @param intentId 父执行意图标识
   * @param remainingQuantity 严格为正的剩余数量
   * @param action 显式的余量动作
   * @param reasonCode 稳定的投影原因
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果数量、标识或动作/原因配对无效
   */
  public RemainderInstructionV1(
      String remainderInstructionId,
      String intentId,
      Quantity remainingQuantity,
      RemainderAction action,
      ExecutionProjectionReasonCode reasonCode) {
    this.remainderInstructionId =
        ExecutionContractText.requireIdentifier(
            remainderInstructionId, "remainderInstructionId", 128);
    this.intentId = ExecutionContractText.requireIdentifier(intentId, "intentId", 128);
    this.remainingQuantity = Objects.requireNonNull(remainingQuantity, "remainingQuantity");
    if (remainingQuantity.units() <= 0L) {
      throw new IllegalArgumentException("remainingQuantity must be strictly positive");
    }
    this.action = Objects.requireNonNull(action, "action");
    this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
    validateActionReason();
  }

  /**
   * 返回稳定的指令标识。
   *
   * @return 可见 ASCII 的余量指令 id
   */
  public String remainderInstructionId() {
    return remainderInstructionId;
  }

  /**
   * 返回父意图标识。
   *
   * @return 可见 ASCII 的意图 id
   */
  public String intentId() {
    return intentId;
  }

  /**
   * 返回剩余数量。
   *
   * @return 严格为正的数量
   */
  public Quantity remainingQuantity() {
    return remainingQuantity;
  }

  /**
   * 返回显式的余量动作。
   *
   * @return 余量动作
   */
  public RemainderAction action() {
    return action;
  }

  /**
   * 返回稳定的投影原因。
   *
   * @return 原因代码
   */
  public ExecutionProjectionReasonCode reasonCode() {
    return reasonCode;
  }

  /**
   * 比较每一个指令字段。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RemainderInstructionV1)) {
      return false;
    }
    RemainderInstructionV1 that = (RemainderInstructionV1) other;
    return remainderInstructionId.equals(that.remainderInstructionId)
        && intentId.equals(that.intentId)
        && remainingQuantity.equals(that.remainingQuantity)
        && action == that.action
        && reasonCode == that.reasonCode;
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(remainderInstructionId, intentId, remainingQuantity, action, reasonCode);
  }

  /** 要求有一对稳定的动作和原因。 */
  private void validateActionReason() {
    final boolean valid;
    switch (action) {
      case CANCEL_REMAINDER:
        valid = reasonCode == ExecutionProjectionReasonCode.REMAINDER_CANCELLED;
        break;
      case REMAIN_ACTIVE:
        valid = reasonCode == ExecutionProjectionReasonCode.REMAINDER_ACTIVE;
        break;
      case EXPIRE:
        valid = reasonCode == ExecutionProjectionReasonCode.DAY_EXPIRED;
        break;
      case WAIT:
        valid =
            reasonCode == ExecutionProjectionReasonCode.LIQUIDITY_STALL
                || reasonCode == ExecutionProjectionReasonCode.PENDING_TRIGGER
                || reasonCode == ExecutionProjectionReasonCode.PENDING_PROTECTION;
        break;
      default:
        throw new AssertionError("unreachable remainder action");
    }
    if (!valid) {
      throw new IllegalArgumentException("remainder action does not match reason code");
    }
  }
}
