// 乐观取消或 DAY 到期命令，目标状态仅允许 CANCELLED 与 EXPIRED，构造时强制校验。
// 关键输入：账户/订单标识、严格为正的预期订单版本、原因码、非负 tick、十位数字保存代次、幂等键。
// 不变量：不触发清算或直接账户变更；globalSequenceNo 为零表示按屏障顺序分配。
// 校验失败抛出 IllegalArgumentException 或 NullPointerException。

package org.sectorbourse.contracts.order;

import java.util.Objects;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 不可变的乐观取消或 DAY 到期命令。
 *
 * <p>仅 CANCELLED 和 EXPIRED 目标状态有效。该命令绝不表示 清算或直接的账户变更。
 */
public final class OrderCancelCommandV1 {
  /** 账户标识。 */
  private final String accountId;

  /** 订单标识。 */
  private final String orderId;

  /** 预期的乐观订单版本。 */
  private final long expectedVersion;

  /** 目标 CANCELLED 或 EXPIRED 状态。 */
  private final OrderStatus targetStatus;

  /** 稳定的取消原因。 */
  private final OrderReasonCode reasonCode;

  /** 命令 tick。 */
  private final long tick;

  /** 保存代次。 */
  private final GenerationId generationId;

  /** 稳定的命令幂等键。 */
  private final String idempotencyKey;

  /** 预期的统一命令序列，零表示按屏障顺序分配。 */
  private final long globalSequenceNo;

  /**
   * 创建一个经过校验的终态取消命令。
   *
   * @param accountId 稳定的账户标识
   * @param orderId 稳定的订单标识
   * @param expectedVersion 严格为正的预期订单版本
   * @param targetStatus CANCELLED 或 EXPIRED
   * @param reasonCode 稳定的原因
   * @param tick 非负的命令 tick
   * @param generationId 十位数字的代次
   * @param idempotencyKey 稳定的命令幂等键
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果状态、版本、tick 或标识无效
   */
  public OrderCancelCommandV1(
      String accountId,
      String orderId,
      long expectedVersion,
      OrderStatus targetStatus,
      OrderReasonCode reasonCode,
      long tick,
      GenerationId generationId,
      String idempotencyKey) {
    this(
        accountId,
        orderId,
        expectedVersion,
        targetStatus,
        reasonCode,
        tick,
        generationId,
        idempotencyKey,
        0L);
  }

  /**
   * 创建一个带显式统一命令序列的取消命令。
   *
   * @param accountId 稳定的账户标识
   * @param orderId 稳定的订单标识
   * @param expectedVersion 严格为正的预期订单版本
   * @param targetStatus CANCELLED 或 EXPIRED
   * @param reasonCode 稳定的原因
   * @param tick 非负的命令 tick
   * @param generationId 十位数字的代次
   * @param idempotencyKey 稳定的命令幂等键
   * @param globalSequenceNo 预期的统一序列，零表示按顺序分配
   * @throws IllegalArgumentException 如果状态、版本、tick 或标识无效
   */
  public OrderCancelCommandV1(
      String accountId,
      String orderId,
      long expectedVersion,
      OrderStatus targetStatus,
      OrderReasonCode reasonCode,
      long tick,
      GenerationId generationId,
      String idempotencyKey,
      long globalSequenceNo) {
    this.accountId = OrderContractText.requireIdentifier(accountId, "accountId", 64);
    this.orderId = OrderContractText.requireIdentifier(orderId, "orderId", 128);
    if (expectedVersion <= 0L) {
      throw new IllegalArgumentException("expectedVersion must be strictly positive");
    }
    this.expectedVersion = expectedVersion;
    this.targetStatus = Objects.requireNonNull(targetStatus, "targetStatus");
    if (targetStatus != OrderStatus.CANCELLED && targetStatus != OrderStatus.EXPIRED) {
      throw new IllegalArgumentException("cancel targetStatus must be CANCELLED or EXPIRED");
    }
    this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
    if (tick < 0L) {
      throw new IllegalArgumentException("tick must be non-negative");
    }
    this.tick = tick;
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.idempotencyKey =
        OrderContractText.requireIdentifier(idempotencyKey, "idempotencyKey", 256);
    if (globalSequenceNo < 0L) {
      throw new IllegalArgumentException("globalSequenceNo must be non-negative");
    }
    this.globalSequenceNo = globalSequenceNo;
  }

  /**
   * 返回账户标识。
   *
   * @return 可见 ASCII 账户 id
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回订单标识。
   *
   * @return 可见 ASCII 订单 id
   */
  public String orderId() {
    return orderId;
  }

  /**
   * 返回预期的订单版本。
   *
   * @return 严格为正的版本
   */
  public long expectedVersion() {
    return expectedVersion;
  }

  /**
   * 返回 CANCELLED 或 EXPIRED 目标。
   *
   * @return 终态目标状态
   */
  public OrderStatus targetStatus() {
    return targetStatus;
  }

  /**
   * 返回取消原因。
   *
   * @return 稳定的原因
   */
  public OrderReasonCode reasonCode() {
    return reasonCode;
  }

  /**
   * 返回命令 tick。
   *
   * @return 非负的 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回保存代次。
   *
   * @return 十位数字的代次
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回命令幂等键。
   *
   * @return 可见 ASCII 键
   */
  public String idempotencyKey() {
    return idempotencyKey;
  }

  /**
   * 返回预期的统一命令序列。
   *
   * @return 非负的序列，其中零表示请求按顺序分配
   */
  public long globalSequenceNo() {
    return globalSequenceNo;
  }
}
