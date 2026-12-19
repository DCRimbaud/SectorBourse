// 非终态订单观测命令：仅切换触发/保护/激活状态并追加事件，不改预占。
// 不变量：targetStatus 必须非终态且不得为 PARTIALLY_FILLED，expectedVersion 严格为正。
// 失败条件：目标状态为终态或部分成交、tick 为负、快照哈希缺失时抛异常。

package org.sectorbourse.contracts.order;

import java.util.Objects;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 不可变的非终态订单状态观测。
 *
 * <p>此命令仅更改触发/保护/激活状态并追加一个事件。它不能 成交、撤销、过期或更改预占。
 */
public final class OrderObservationCommandV1 {
  /** 账户标识。 */
  private final String accountId;

  /** 订单标识。 */
  private final String orderId;

  /** 预期的乐观版本。 */
  private final long expectedVersion;

  /** 持久化保存代（save-generation）栅栏。 */
  private final GenerationId generationId;

  /** 非终态目标状态。 */
  private final OrderStatus targetStatus;

  /** 稳定的观测原因。 */
  private final OrderReasonCode reasonCode;

  /** 观测 tick。 */
  private final long tick;

  /** 尝试标识。 */
  private final String attemptId;

  /** 可选的已提交快照哈希。 */
  private final String snapshotHash;

  /** 预期的统一命令序列，为零表示按屏障顺序分配。 */
  private final long globalSequenceNo;

  /**
   * 创建一个非终态观测命令。
   *
   * @param accountId 稳定的账户标识
   * @param orderId 稳定的订单标识
   * @param expectedVersion 严格为正的预期订单版本
   * @param generationId 预期的保存代
   * @param targetStatus PENDING_TRIGGER、ACTIVE、SUSPENDED 或 PENDING_PROTECTION
   * @param reasonCode 稳定的观测原因
   * @param tick 非负 tick
   * @param attemptId 稳定的尝试标识
   * @param snapshotHash 必需的小写 SHA-256 快照哈希
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果目标状态为终态或标识无效
   */
  public OrderObservationCommandV1(
      String accountId,
      String orderId,
      long expectedVersion,
      GenerationId generationId,
      OrderStatus targetStatus,
      OrderReasonCode reasonCode,
      long tick,
      String attemptId,
      String snapshotHash) {
    this(
        accountId,
        orderId,
        expectedVersion,
        generationId,
        targetStatus,
        reasonCode,
        tick,
        attemptId,
        snapshotHash,
        0L);
  }

  /**
   * 创建一个带显式统一命令序列的观测命令。
   *
   * @param accountId 稳定的账户标识
   * @param orderId 稳定的订单标识
   * @param expectedVersion 严格为正的预期订单版本
   * @param generationId 预期的保存代
   * @param targetStatus 非终态观测目标，但 PARTIALLY_FILLED 除外
   * @param reasonCode 稳定的观测原因
   * @param tick 非负 tick
   * @param attemptId 稳定的尝试标识
   * @param snapshotHash 必需的小写 SHA-256 快照哈希
   * @param globalSequenceNo 预期的统一序列，为零表示按顺序分配
   * @throws IllegalArgumentException 如果目标状态或标识无效
   */
  public OrderObservationCommandV1(
      String accountId,
      String orderId,
      long expectedVersion,
      GenerationId generationId,
      OrderStatus targetStatus,
      OrderReasonCode reasonCode,
      long tick,
      String attemptId,
      String snapshotHash,
      long globalSequenceNo) {
    this.accountId = OrderContractText.requireIdentifier(accountId, "accountId", 64);
    this.orderId = OrderContractText.requireIdentifier(orderId, "orderId", 128);
    if (expectedVersion <= 0L) {
      throw new IllegalArgumentException("expectedVersion must be strictly positive");
    }
    this.expectedVersion = expectedVersion;
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    this.targetStatus = Objects.requireNonNull(targetStatus, "targetStatus");
    if (targetStatus.isTerminal() || targetStatus == OrderStatus.PARTIALLY_FILLED) {
      throw new IllegalArgumentException(
          "PARTIALLY_FILLED is reserved for fill publication and targetStatus must be "
              + "non-terminal");
    }
    this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
    if (tick < 0L) {
      throw new IllegalArgumentException("tick must be non-negative");
    }
    this.tick = tick;
    this.attemptId = OrderContractText.requireIdentifier(attemptId, "attemptId", 128);
    this.snapshotHash = OrderContractText.requireSha256(snapshotHash, "snapshotHash");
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
   * 返回预期订单版本。
   *
   * @return 严格为正的版本
   */
  public long expectedVersion() {
    return expectedVersion;
  }

  /**
   * 返回持久化保存代。
   *
   * @return 十位数字的代
   */
  public GenerationId generationId() {
    return generationId;
  }

  /**
   * 返回非终态目标状态。
   *
   * @return 目标状态
   */
  public OrderStatus targetStatus() {
    return targetStatus;
  }

  /**
   * 返回观测原因。
   *
   * @return 稳定原因
   */
  public OrderReasonCode reasonCode() {
    return reasonCode;
  }

  /**
   * 返回观测 tick。
   *
   * @return 非负 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回尝试标识。
   *
   * @return 可见 ASCII 尝试 id
   */
  public String attemptId() {
    return attemptId;
  }

  /**
   * 返回可选的快照哈希。
   *
   * @return 可选的小写 SHA-256 哈希
   */
  public java.util.Optional<String> snapshotHash() {
    return java.util.Optional.ofNullable(snapshotHash);
  }

  /**
   * 返回预期的统一命令序列。
   *
   * @return 非负序列，其中零表示请求按顺序分配
   */
  public long globalSequenceNo() {
    return globalSequenceNo;
  }
}
