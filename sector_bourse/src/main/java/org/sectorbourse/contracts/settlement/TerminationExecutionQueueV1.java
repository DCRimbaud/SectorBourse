// 单个已签发终止计划下某账户的不可变执行队列，仅持有已提交的执行进度
// 构造时校验计划引用与价格记录闭合（记录 ID、哈希、事件、标的、终止类型、游戏日一致），且计划必须为 ISSUED、记录必须为 CERTIFIED
// 数量守恒：settled + remaining 必须等于 preSettlementRemaining，且 preSettlementRemaining 为正
// 批次序列闭合：nextBatchSequence 必须等于 lastCommittedBatchSequence + 1；状态与数量联动校验（零剩余必须 SETTLED，有已结算量必须
// PARTIALLY_SETTLED）
// 构造末尾计算规范 queueHash，equals/hashCode 基于 queueHash

package org.sectorbourse.contracts.settlement;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import org.sectorbourse.contracts.market.Quantity;

/**
 * 针对单个已签发终止计划的不可变账户执行队列。
 *
 * <p>该队列仅持有已提交的执行进度。其数量与下一批次序列必须 与所引用的计划及价格记录闭合；计划头从不携带可变进度。
 */
public final class TerminationExecutionQueueV1 {
  private final String queueId;
  private final TerminationExecutionPlanRefV1 plan;
  private final String accountId;
  private final String priceRecordId;
  private final String recordSeriesId;
  private final int recordVersion;
  private final String recordHash;
  private final long gameDay;
  private final long collectionEndGameDay;
  private final String sampleWindowHash;
  private final long recordStateGeneration;
  private final long lastQuoteStateGeneration;
  private final long lastCommittedStateGeneration;
  private final Quantity preSettlementRemaining;
  private final Quantity settledQuantity;
  private final Quantity remainingQuantity;
  private final int nextBatchSequence;
  private final int lastCommittedBatchSequence;
  private final String lastQuoteId;
  private final TerminationQueueStatusV1 status;
  private final String queueHash;

  /**
   * 创建一个完全闭合的终止执行队列。
   *
   * @param queueId 稳定的队列标识
   * @param plan 精确的已签发计划引用
   * @param accountId 所属账户标识
   * @param record 绑定的已认证价格记录
   * @param lastQuoteStateGeneration 非负的最新报价代次
   * @param lastCommittedStateGeneration 非负的最新已提交代次
   * @param preSettlementRemaining 正的原始数量
   * @param settledQuantity 非负的已提交数量
   * @param remainingQuantity 非负的剩余数量
   * @param nextBatchSequence 正的下一个未提交序列
   * @param lastCommittedBatchSequence 非负的最新已提交序列
   * @param lastQuoteId 可选的最近一次报价标识，或 {@code null}
   * @param status 队列状态
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果数量、序列、代次或状态无法闭合
   */
  public TerminationExecutionQueueV1(
      String queueId,
      TerminationExecutionPlanRefV1 plan,
      String accountId,
      TerminationPriceRecordV1 record,
      long lastQuoteStateGeneration,
      long lastCommittedStateGeneration,
      Quantity preSettlementRemaining,
      Quantity settledQuantity,
      Quantity remainingQuantity,
      int nextBatchSequence,
      int lastCommittedBatchSequence,
      String lastQuoteId,
      TerminationQueueStatusV1 status) {
    this.queueId = SettlementText.requireIdentifier(queueId, "queueId", 160);
    this.plan = Objects.requireNonNull(plan, "plan");
    this.accountId = SettlementText.requireIdentifier(accountId, "accountId", 64);
    TerminationPriceRecordV1 checkedRecord = Objects.requireNonNull(record, "record");
    if (plan.status() != TerminationExecutionPlanStatusV1.ISSUED
        || checkedRecord.status() != TerminationPriceStatusV1.CERTIFIED
        || !plan.terminationPriceRecordId().equals(checkedRecord.recordId())
        || !plan.recordHash().equals(checkedRecord.recordHash())
        || !plan.terminationEventId().equals(checkedRecord.terminationEventId())
        || !plan.instrumentId().equals(checkedRecord.instrumentId())
        || plan.terminationKind() != checkedRecord.terminationKind()
        || plan.gameDay() != checkedRecord.gameDay()) {
      throw new IllegalArgumentException("queue plan and price record do not close");
    }
    this.priceRecordId = checkedRecord.recordId();
    this.recordSeriesId = checkedRecord.recordSeriesId();
    this.recordVersion = checkedRecord.recordVersion();
    this.recordHash = checkedRecord.recordHash();
    this.gameDay = checkedRecord.gameDay();
    this.collectionEndGameDay = checkedRecord.collectionEndGameDay();
    this.sampleWindowHash = checkedRecord.sampleWindowHash();
    this.recordStateGeneration = checkedRecord.stateGeneration();
    if (lastQuoteStateGeneration < 0L || lastCommittedStateGeneration < 0L) {
      throw new IllegalArgumentException("queue generations must be non-negative");
    }
    this.lastQuoteStateGeneration = lastQuoteStateGeneration;
    this.lastCommittedStateGeneration = lastCommittedStateGeneration;
    this.preSettlementRemaining =
        positive(Objects.requireNonNull(preSettlementRemaining, "preSettlementRemaining"));
    this.settledQuantity = Objects.requireNonNull(settledQuantity, "settledQuantity");
    this.remainingQuantity = Objects.requireNonNull(remainingQuantity, "remainingQuantity");
    if (settledQuantity.units() + remainingQuantity.units() != preSettlementRemaining.units()) {
      throw new IllegalArgumentException("queue settled and remaining quantities do not conserve");
    }
    if (nextBatchSequence <= 0
        || lastCommittedBatchSequence < 0
        || nextBatchSequence != lastCommittedBatchSequence + 1) {
      throw new IllegalArgumentException("queue batch sequences do not close");
    }
    this.nextBatchSequence = nextBatchSequence;
    this.lastCommittedBatchSequence = lastCommittedBatchSequence;
    this.lastQuoteId = SettlementText.optionalIdentifier(lastQuoteId, "lastQuoteId", 160);
    this.status = Objects.requireNonNull(status, "status");
    validateStatus();
    this.queueHash = SettlementHashV1.recomputeExecutionQueueHash(this);
  }

  /**
   * 返回稳定的队列标识。
   *
   * @return 稳定的队列标识
   */
  public String queueId() {
    return queueId;
  }

  /**
   * 返回精确的已签发计划引用。
   *
   * @return 精确的已签发计划引用
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "TerminationExecutionPlanRefV1 is an immutable value object.")
  public TerminationExecutionPlanRefV1 plan() {
    return plan;
  }

  /**
   * 返回所属账户标识。
   *
   * @return 所属账户标识
   */
  public String accountId() {
    return accountId;
  }

  /**
   * 返回绑定的价格记录标识。
   *
   * @return 绑定的价格记录标识
   */
  public String priceRecordId() {
    return priceRecordId;
  }

  /**
   * 返回绑定的价格记录系列标识。
   *
   * @return 绑定的价格记录系列标识
   */
  public String recordSeriesId() {
    return recordSeriesId;
  }

  /**
   * 返回绑定的价格记录版本。
   *
   * @return 绑定的价格记录版本
   */
  public int recordVersion() {
    return recordVersion;
  }

  /**
   * 返回绑定的价格记录哈希。
   *
   * @return 绑定的价格记录哈希
   */
  public String recordHash() {
    return recordHash;
  }

  /**
   * 返回定价截止日。
   *
   * @return 定价截止的游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回最终样本采集日。
   *
   * @return 最终样本采集的游戏日
   */
  public long collectionEndGameDay() {
    return collectionEndGameDay;
  }

  /**
   * 返回绑定的样本窗口哈希。
   *
   * @return 绑定的样本窗口哈希
   */
  public String sampleWindowHash() {
    return sampleWindowHash;
  }

  /**
   * 返回历史价格记录代次。
   *
   * @return 历史价格记录代次
   */
  public long recordStateGeneration() {
    return recordStateGeneration;
  }

  /**
   * 返回最新报价代次。
   *
   * @return 最新报价状态代次
   */
  public long lastQuoteStateGeneration() {
    return lastQuoteStateGeneration;
  }

  /**
   * 返回最新已提交代次。
   *
   * @return 最新已提交状态代次
   */
  public long lastCommittedStateGeneration() {
    return lastCommittedStateGeneration;
  }

  /**
   * 返回原始结算前数量。
   *
   * @return 原始结算前数量
   */
  public Quantity preSettlementRemaining() {
    return preSettlementRemaining;
  }

  /**
   * 返回已提交的已结算数量。
   *
   * @return 已提交的已结算数量
   */
  public Quantity settledQuantity() {
    return settledQuantity;
  }

  /**
   * 返回剩余数量。
   *
   * @return 剩余未结算数量
   */
  public Quantity remainingQuantity() {
    return remainingQuantity;
  }

  /**
   * 返回下一个未提交批次序列。
   *
   * @return 下一个未提交批次序列
   */
  public int nextBatchSequence() {
    return nextBatchSequence;
  }

  /**
   * 返回最新已提交批次序列。
   *
   * @return 最新已提交批次序列
   */
  public int lastCommittedBatchSequence() {
    return lastCommittedBatchSequence;
  }

  /**
   * 返回可选的最新报价标识。
   *
   * @return 最新报价标识，未绑定报价时为空值
   */
  public java.util.Optional<String> lastQuoteId() {
    return java.util.Optional.ofNullable(lastQuoteId);
  }

  /**
   * 返回队列状态。
   *
   * @return 队列状态
   */
  public TerminationQueueStatusV1 status() {
    return status;
  }

  /**
   * 返回规范队列哈希。
   *
   * @return 规范队列哈希
   */
  public String queueHash() {
    return queueHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof TerminationExecutionQueueV1
            && queueHash.equals(((TerminationExecutionQueueV1) other).queueHash));
  }

  @Override
  public int hashCode() {
    return queueHash.hashCode();
  }

  private void validateStatus() {
    if (remainingQuantity.units() == 0L) {
      if (status != TerminationQueueStatusV1.SETTLED) {
        throw new IllegalArgumentException("zero remaining quantity requires SETTLED status");
      }
    } else if (settledQuantity.units() > 0L) {
      if (status != TerminationQueueStatusV1.PARTIALLY_SETTLED) {
        throw new IllegalArgumentException("positive settled quantity requires partial status");
      }
    } else if (status != TerminationQueueStatusV1.QUEUED
        && status != TerminationQueueStatusV1.DEFERRED
        && status != TerminationQueueStatusV1.FENCED) {
      throw new IllegalArgumentException("unsettled zero-progress queue status is invalid");
    }
  }

  private static Quantity positive(Quantity quantity) {
    if (quantity.units() <= 0L) {
      throw new IllegalArgumentException("pre-settlement quantity must be positive");
    }
    return quantity;
  }
}
