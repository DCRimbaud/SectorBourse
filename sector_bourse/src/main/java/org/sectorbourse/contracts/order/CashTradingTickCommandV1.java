// 单次现金交易 tick 的不可变应用命令，携带账户/订单身份、乐观锁版本与保存代次。
// 关键输入：tick/日剩余预算、严格为正手数、两个小写 SHA-256 哈希、账本事务与幂等键、成交身份。
// 不变量：dayId、tick、账本版本、globalSequenceNo 非负，expectedOrderVersion 严格为正，构造时全部校验。
// globalSequenceNo 为零表示由屏障按顺序分配；dayTickFence 区分普通 tick 与最终 tick。
// 校验失败抛出 IllegalArgumentException 或 NullPointerException，不产生部分构造对象。

package org.sectorbourse.contracts.order;

import java.util.Objects;
import org.sectorbourse.contracts.execution.ExecutionDayTickFenceV1;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.persistence.GenerationId;

/**
 * 用于单次订单处理 tick 的不可变应用命令。
 *
 * <p>应用负责解析已提交的市场行情，而本命令提供确定性的 预算、时间、哈希与成交身份围栏。
 */
public final class CashTradingTickCommandV1 {
  /** 账户身份。 */
  private final String accountId;

  /** 订单身份。 */
  private final String orderId;

  /** 预期的乐观锁订单版本。 */
  private final long expectedOrderVersion;

  /** 保存代次。 */
  private final GenerationId generationId;

  /** 在任何成交结算之前预期的账户账本版本。 */
  private final long expectedLedgerVersion;

  /** 模拟日身份。 */
  private final long dayId;

  /** 当前执行 tick。 */
  private final long tick;

  /** 显式的普通 tick 或最终 tick 围栏。 */
  private final ExecutionDayTickFenceV1 dayTickFence;

  /** 当前 tick 剩余的玩家预算。 */
  private final Quantity tickBudgetRemaining;

  /** 当前日剩余的玩家预算。 */
  private final Quantity dayBudgetRemaining;

  /** 严格为正的手数。 */
  private final Quantity lotSize;

  /** 参与者流动性输入哈希。 */
  private final String participantLiquidityInputHash;

  /** 市场基础快照哈希。 */
  private final String marketBaseSnapshotHash;

  /** 计划中的账本事务身份。 */
  private final String transactionId;

  /** 计划中的账本幂等键。 */
  private final String transactionIdempotencyKey;

  /** 计划中的成交身份。 */
  private final String fillId;

  /** 预期的统一命令序列号，零表示按屏障顺序分配。 */
  private final long globalSequenceNo;

  /**
   * 创建一个确定性的现金交易 tick 命令。
   *
   * @param accountId 稳定的账户身份
   * @param orderId 稳定的订单身份
   * @param expectedOrderVersion 严格为正的订单版本
   * @param generationId 十位数字的代次
   * @param expectedLedgerVersion 非负的预期账户账本版本
   * @param dayId 非负的模拟日
   * @param tick 非负的执行 tick
   * @param dayTickFence 显式的日内/最终 tick 围栏
   * @param tickBudgetRemaining 非负的 tick 预算
   * @param dayBudgetRemaining 非负的日预算
   * @param lotSize 严格为正的手数
   * @param participantLiquidityInputHash 小写 SHA-256 哈希
   * @param marketBaseSnapshotHash 小写 SHA-256 哈希
   * @param transactionId 稳定的账本事务身份
   * @param transactionIdempotencyKey 稳定的账本幂等键
   * @param fillId 稳定的成交身份
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果预算、tick、哈希、身份或费用无效
   */
  public CashTradingTickCommandV1(
      String accountId,
      String orderId,
      long expectedOrderVersion,
      GenerationId generationId,
      long expectedLedgerVersion,
      long dayId,
      long tick,
      ExecutionDayTickFenceV1 dayTickFence,
      Quantity tickBudgetRemaining,
      Quantity dayBudgetRemaining,
      Quantity lotSize,
      String participantLiquidityInputHash,
      String marketBaseSnapshotHash,
      String transactionId,
      String transactionIdempotencyKey,
      String fillId) {
    this(
        accountId,
        orderId,
        expectedOrderVersion,
        generationId,
        expectedLedgerVersion,
        dayId,
        tick,
        dayTickFence,
        tickBudgetRemaining,
        dayBudgetRemaining,
        lotSize,
        participantLiquidityInputHash,
        marketBaseSnapshotHash,
        transactionId,
        transactionIdempotencyKey,
        fillId,
        0L);
  }

  /**
   * 创建一个带显式统一命令序列号的 tick 命令。
   *
   * @param accountId 稳定的账户身份
   * @param orderId 稳定的订单身份
   * @param expectedOrderVersion 严格为正的订单版本
   * @param generationId 十位数字的代次
   * @param expectedLedgerVersion 非负的预期账户账本版本
   * @param dayId 非负的模拟日
   * @param tick 非负的执行 tick
   * @param dayTickFence 显式的日内/最终 tick 围栏
   * @param tickBudgetRemaining 非负的 tick 预算
   * @param dayBudgetRemaining 非负的日预算
   * @param lotSize 严格为正的手数
   * @param participantLiquidityInputHash 小写 SHA-256 哈希
   * @param marketBaseSnapshotHash 小写 SHA-256 哈希
   * @param transactionId 稳定的账本事务身份
   * @param transactionIdempotencyKey 稳定的账本幂等键
   * @param fillId 稳定的成交身份
   * @param globalSequenceNo 预期的统一序列号，零表示按顺序分配
   * @throws IllegalArgumentException 如果预算、tick、哈希或身份无效
   */
  public CashTradingTickCommandV1(
      String accountId,
      String orderId,
      long expectedOrderVersion,
      GenerationId generationId,
      long expectedLedgerVersion,
      long dayId,
      long tick,
      ExecutionDayTickFenceV1 dayTickFence,
      Quantity tickBudgetRemaining,
      Quantity dayBudgetRemaining,
      Quantity lotSize,
      String participantLiquidityInputHash,
      String marketBaseSnapshotHash,
      String transactionId,
      String transactionIdempotencyKey,
      String fillId,
      long globalSequenceNo) {
    this.accountId = OrderContractText.requireIdentifier(accountId, "accountId", 64);
    this.orderId = OrderContractText.requireIdentifier(orderId, "orderId", 128);
    if (expectedOrderVersion <= 0L) {
      throw new IllegalArgumentException("expectedOrderVersion must be strictly positive");
    }
    this.expectedOrderVersion = expectedOrderVersion;
    this.generationId = Objects.requireNonNull(generationId, "generationId");
    if (expectedLedgerVersion < 0L) {
      throw new IllegalArgumentException("expectedLedgerVersion must be non-negative");
    }
    this.expectedLedgerVersion = expectedLedgerVersion;
    if (dayId < 0L || tick < 0L) {
      throw new IllegalArgumentException("dayId and tick must be non-negative");
    }
    this.dayId = dayId;
    this.tick = tick;
    this.dayTickFence = Objects.requireNonNull(dayTickFence, "dayTickFence");
    this.tickBudgetRemaining = Objects.requireNonNull(tickBudgetRemaining, "tickBudgetRemaining");
    this.dayBudgetRemaining = Objects.requireNonNull(dayBudgetRemaining, "dayBudgetRemaining");
    this.lotSize = Objects.requireNonNull(lotSize, "lotSize");
    if (lotSize.units() <= 0L) {
      throw new IllegalArgumentException("lotSize must be strictly positive");
    }
    this.participantLiquidityInputHash =
        OrderContractText.requireSha256(
            participantLiquidityInputHash, "participantLiquidityInputHash");
    this.marketBaseSnapshotHash =
        OrderContractText.requireSha256(marketBaseSnapshotHash, "marketBaseSnapshotHash");
    this.transactionId = OrderContractText.requireIdentifier(transactionId, "transactionId", 128);
    this.transactionIdempotencyKey =
        OrderContractText.requireIdentifier(
            transactionIdempotencyKey, "transactionIdempotencyKey", 256);
    this.fillId = OrderContractText.requireIdentifier(fillId, "fillId", 128);
    if (globalSequenceNo < 0L) {
      throw new IllegalArgumentException("globalSequenceNo must be non-negative");
    }
    this.globalSequenceNo = globalSequenceNo;
  }

  /**
   * 返回账户身份。
   *
   * @return 可见 ASCII 账户 id
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回订单身份。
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
  public long expectedOrderVersion() {
    return expectedOrderVersion;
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
   * 返回预期的账户账本版本。
   *
   * @return 非负的版本
   */
  public long expectedLedgerVersion() {
    return expectedLedgerVersion;
  }

  /**
   * 返回模拟日。
   *
   * @return 非负的日
   */
  public long dayId() {
    return dayId;
  }

  /**
   * 返回执行 tick。
   *
   * @return 非负的 tick
   */
  public long tick() {
    return tick;
  }

  /**
   * 返回显式的日-tick 围栏。
   *
   * @return 日-tick 围栏
   */
  public ExecutionDayTickFenceV1 dayTickFence() {
    return dayTickFence;
  }

  /**
   * 返回剩余的 tick 预算。
   *
   * @return 非负的数量
   */
  public Quantity tickBudgetRemaining() {
    return tickBudgetRemaining;
  }

  /**
   * 返回剩余的日预算。
   *
   * @return 非负的数量
   */
  public Quantity dayBudgetRemaining() {
    return dayBudgetRemaining;
  }

  /**
   * 返回执行手数。
   *
   * @return 严格为正的数量
   */
  public Quantity lotSize() {
    return lotSize;
  }

  /**
   * 返回参与者流动性输入哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String participantLiquidityInputHash() {
    return participantLiquidityInputHash;
  }

  /**
   * 返回市场基础快照哈希。
   *
   * @return 小写 SHA-256 哈希
   */
  public String marketBaseSnapshotHash() {
    return marketBaseSnapshotHash;
  }

  /**
   * 返回计划中的账本事务身份。
   *
   * @return 可见 ASCII id
   */
  public String transactionId() {
    return transactionId;
  }

  /**
   * 返回计划中的账本幂等键。
   *
   * @return 可见 ASCII 键
   */
  public String transactionIdempotencyKey() {
    return transactionIdempotencyKey;
  }

  /**
   * 返回计划中的成交身份。
   *
   * @return 可见 ASCII id
   */
  public String fillId() {
    return fillId;
  }

  /**
   * 返回预期的统一命令序列号。
   *
   * @return 非负的序列号，零表示请求按顺序分配
   */
  public long globalSequenceNo() {
    return globalSequenceNo;
  }

  /** 比较所有不可变 tick 命令字段。 */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CashTradingTickCommandV1)) {
      return false;
    }
    CashTradingTickCommandV1 that = (CashTradingTickCommandV1) other;
    return expectedOrderVersion == that.expectedOrderVersion
        && expectedLedgerVersion == that.expectedLedgerVersion
        && dayId == that.dayId
        && tick == that.tick
        && globalSequenceNo == that.globalSequenceNo
        && accountId.equals(that.accountId)
        && orderId.equals(that.orderId)
        && generationId.equals(that.generationId)
        && dayTickFence == that.dayTickFence
        && tickBudgetRemaining.equals(that.tickBudgetRemaining)
        && dayBudgetRemaining.equals(that.dayBudgetRemaining)
        && lotSize.equals(that.lotSize)
        && participantLiquidityInputHash.equals(that.participantLiquidityInputHash)
        && marketBaseSnapshotHash.equals(that.marketBaseSnapshotHash)
        && transactionId.equals(that.transactionId)
        && transactionIdempotencyKey.equals(that.transactionIdempotencyKey)
        && fillId.equals(that.fillId);
  }

  /** 返回与 {@link #equals(Object)} 一致的哈希值。 */
  @Override
  public int hashCode() {
    return Objects.hash(
        accountId,
        orderId,
        expectedOrderVersion,
        generationId,
        expectedLedgerVersion,
        dayId,
        tick,
        dayTickFence,
        tickBudgetRemaining,
        dayBudgetRemaining,
        lotSize,
        participantLiquidityInputHash,
        marketBaseSnapshotHash,
        transactionId,
        transactionIdempotencyKey,
        fillId,
        globalSequenceNo);
  }
}
