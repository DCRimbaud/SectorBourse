// 纯现金终止结算批次的不可变结构化结果，状态为 APPLIED/REPLAYED/DEFERRED/REJECTED/CONFLICT/RECOVERY_REQUIRED。
// 通过静态工厂构造：成功与重放必须同时携带批次、现金流和队列且无原因码；失败类必须无载荷且带原因码。
// RECOVERY_REQUIRED 必须携带非空恢复证据，CONFLICT 固定为 IDEMPOTENCY_CONFLICT 原因码。
// 私有构造器中 validatePayload 强制状态与载荷的一致性不变量，违反即抛 IllegalArgumentException。
// 各载荷字段以 Optional 暴露，成功结果之外均为空值。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import java.util.Optional;

/** 仅现金终止结算批次的不可变结构化结果。 */
public final class TerminationSettlementResultV1 {
  private final TerminationSettlementStatusV1 status;
  private final TerminationExecutionBatchV1 batch;
  private final SettlementCashflowV1 cashflow;
  private final TerminationExecutionQueueV1 queue;
  private final TerminationSettlementReasonCodeV1 reasonCode;
  private final String recoveryEvidence;

  private TerminationSettlementResultV1(
      TerminationSettlementStatusV1 status,
      TerminationExecutionBatchV1 batch,
      SettlementCashflowV1 cashflow,
      TerminationExecutionQueueV1 queue,
      TerminationSettlementReasonCodeV1 reasonCode,
      String recoveryEvidence) {
    this.status = Objects.requireNonNull(status, "status");
    this.batch = batch;
    this.cashflow = cashflow;
    this.queue = queue;
    this.reasonCode = reasonCode;
    this.recoveryEvidence = recoveryEvidence;
    validatePayload();
  }

  /**
   * 创建一个已应用结果。
   *
   * @param batch 已提交批次
   * @param cashflow 已提交现金流
   * @param queue 产生的已提交队列
   * @return 已应用结果
   */
  public static TerminationSettlementResultV1 applied(
      TerminationExecutionBatchV1 batch,
      SettlementCashflowV1 cashflow,
      TerminationExecutionQueueV1 queue) {
    return new TerminationSettlementResultV1(
        TerminationSettlementStatusV1.APPLIED,
        Objects.requireNonNull(batch, "batch"),
        Objects.requireNonNull(cashflow, "cashflow"),
        Objects.requireNonNull(queue, "queue"),
        null,
        null);
  }

  /**
   * 创建一个精确重放结果。
   *
   * @param batch 原始已提交批次
   * @param cashflow 原始已提交现金流
   * @param queue 原始已提交队列
   * @return 重放结果
   */
  public static TerminationSettlementResultV1 replayed(
      TerminationExecutionBatchV1 batch,
      SettlementCashflowV1 cashflow,
      TerminationExecutionQueueV1 queue) {
    return new TerminationSettlementResultV1(
        TerminationSettlementStatusV1.REPLAYED,
        Objects.requireNonNull(batch, "batch"),
        Objects.requireNonNull(cashflow, "cashflow"),
        Objects.requireNonNull(queue, "queue"),
        null,
        null);
  }

  /**
   * 创建一个预算递延，不做变更。
   *
   * @param reasonCode 稳定的递延原因
   * @return 递延结果
   */
  public static TerminationSettlementResultV1 deferred(
      TerminationSettlementReasonCodeV1 reasonCode) {
    return new TerminationSettlementResultV1(
        TerminationSettlementStatusV1.DEFERRED,
        null,
        null,
        null,
        Objects.requireNonNull(reasonCode, "reasonCode"),
        null);
  }

  /**
   * 创建一个经过完整校验的拒绝。
   *
   * @param reasonCode 稳定的拒绝原因
   * @return 拒绝结果
   */
  public static TerminationSettlementResultV1 rejected(
      TerminationSettlementReasonCodeV1 reasonCode) {
    return new TerminationSettlementResultV1(
        TerminationSettlementStatusV1.REJECTED,
        null,
        null,
        null,
        Objects.requireNonNull(reasonCode, "reasonCode"),
        null);
  }

  /**
   * 创建一个身份冲突。
   *
   * @return 冲突结果
   */
  public static TerminationSettlementResultV1 conflict() {
    return new TerminationSettlementResultV1(
        TerminationSettlementStatusV1.CONFLICT,
        null,
        null,
        null,
        TerminationSettlementReasonCodeV1.IDEMPOTENCY_CONFLICT,
        null);
  }

  /**
   * 创建一个需要恢复的结果。
   *
   * @param evidence 非空的所有者或回滚证据
   * @return 需要恢复的结果
   * @throws IllegalArgumentException 如果证据为空
   */
  public static TerminationSettlementResultV1 recoveryRequired(String evidence) {
    if (evidence == null || evidence.trim().isEmpty()) {
      throw new IllegalArgumentException("recovery evidence must not be blank");
    }
    return new TerminationSettlementResultV1(
        TerminationSettlementStatusV1.RECOVERY_REQUIRED,
        null,
        null,
        null,
        TerminationSettlementReasonCodeV1.RECOVERY_REQUIRED,
        evidence);
  }

  /**
   * 返回结算状态。
   *
   * @return 结算状态
   */
  public TerminationSettlementStatusV1 status() {
    return status;
  }

  /**
   * 返回已提交批次（如存在）。
   *
   * @return 已提交批次，若未返回批次则为空值
   */
  public Optional<TerminationExecutionBatchV1> batch() {
    return Optional.ofNullable(batch);
  }

  /**
   * 返回已提交现金流（如存在）。
   *
   * @return 已提交现金流，若未返回现金流则为空值
   */
  public Optional<SettlementCashflowV1> cashflow() {
    return Optional.ofNullable(cashflow);
  }

  /**
   * 返回产生的队列（如存在）。
   *
   * @return 产生的队列，若未返回队列则为空值
   */
  public Optional<TerminationExecutionQueueV1> queue() {
    return Optional.ofNullable(queue);
  }

  /**
   * 返回稳定的失败或递延原因。
   *
   * @return 原因，对于已应用或已重放结果则为空值
   */
  public Optional<TerminationSettlementReasonCodeV1> reasonCode() {
    return Optional.ofNullable(reasonCode);
  }

  /**
   * 返回恢复证据（如存在）。
   *
   * @return 恢复证据，若不需要恢复则为空值
   */
  public Optional<String> recoveryEvidence() {
    return Optional.ofNullable(recoveryEvidence);
  }

  private void validatePayload() {
    boolean success =
        status == TerminationSettlementStatusV1.APPLIED
            || status == TerminationSettlementStatusV1.REPLAYED;
    if (success) {
      if (batch == null || cashflow == null || queue == null || reasonCode != null) {
        throw new IllegalArgumentException("successful settlement result payload is incomplete");
      }
      return;
    }
    if (batch != null || cashflow != null || queue != null || reasonCode == null) {
      throw new IllegalArgumentException("failed settlement result payload is inconsistent");
    }
    if ((status == TerminationSettlementStatusV1.RECOVERY_REQUIRED) != (recoveryEvidence != null)) {
      throw new IllegalArgumentException("settlement recovery evidence is inconsistent");
    }
  }
}
