// 单个已签发终止计划下某账户的不可变执行队列 DTO；引用闭合、数量守恒与 queueHash 由 Rust ABI156 计算。

package org.sectorbourse.contracts.settlement;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import org.sectorbourse.contracts.market.Quantity;
import sxb.protocol.SxbContractClosureExecutionQueueRequestV1T;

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
    TerminationPriceRecordV1 checkedRecord = Objects.requireNonNull(record, "record");
    TerminationExecutionPlanRefV1 checkedPlan = Objects.requireNonNull(plan, "plan");
    SxbContractClosureExecutionQueueRequestV1T request =
        new SxbContractClosureExecutionQueueRequestV1T();
    request.setQueueId(Objects.requireNonNull(queueId, "queueId"));
    request.setPlan(SettlementContractProtocolV1.wirePlanRef(checkedPlan));
    request.setAccountId(Objects.requireNonNull(accountId, "accountId"));
    request.setRecord(SettlementContractProtocolV1.wirePriceRecord(checkedRecord));
    request.setLastQuoteStateGeneration(lastQuoteStateGeneration);
    request.setLastCommittedStateGeneration(lastCommittedStateGeneration);
    request.setPreSettlementRemainingUnits(
        Objects.requireNonNull(preSettlementRemaining, "preSettlementRemaining").units());
    request.setSettledQuantityUnits(
        Objects.requireNonNull(settledQuantity, "settledQuantity").units());
    request.setRemainingQuantityUnits(
        Objects.requireNonNull(remainingQuantity, "remainingQuantity").units());
    request.setNextBatchSequence(nextBatchSequence);
    request.setLastCommittedBatchSequence(lastCommittedBatchSequence);
    request.setLastQuoteId(lastQuoteId);
    request.setStatus(Objects.requireNonNull(status, "status").name());
    String projectedHash = SettlementContractProtocolV1.executionQueueHash(request);

    this.queueId = queueId;
    this.plan = checkedPlan;
    this.accountId = accountId;
    this.priceRecordId = checkedRecord.recordId();
    this.recordSeriesId = checkedRecord.recordSeriesId();
    this.recordVersion = checkedRecord.recordVersion();
    this.recordHash = checkedRecord.recordHash();
    this.gameDay = checkedRecord.gameDay();
    this.collectionEndGameDay = checkedRecord.collectionEndGameDay();
    this.sampleWindowHash = checkedRecord.sampleWindowHash();
    this.recordStateGeneration = checkedRecord.stateGeneration();
    this.lastQuoteStateGeneration = lastQuoteStateGeneration;
    this.lastCommittedStateGeneration = lastCommittedStateGeneration;
    this.preSettlementRemaining = preSettlementRemaining;
    this.settledQuantity = settledQuantity;
    this.remainingQuantity = remainingQuantity;
    this.nextBatchSequence = nextBatchSequence;
    this.lastCommittedBatchSequence = lastCommittedBatchSequence;
    this.lastQuoteId = lastQuoteId;
    this.status = status;
    this.queueHash = Objects.requireNonNull(projectedHash, "queueHash");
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
}
