// 单个 tick 对单个执行意图的不可变规划结果，最多含一个成交提案与一个剩余量指令。
// 不变式：必须有提案或剩余量之一；取消或保持活跃的剩余量必须伴随部分成交提案。
// 无剩余量的提案必须为 FILLED 且不得携带剩余量指令 id；提案与剩余量的意图 id、指令 id、原因码必须一致。
// 构造时校验上述组合，违反即抛出 IllegalArgumentException。

package org.sectorbourse.contracts.execution;

import java.util.Objects;
import java.util.Optional;

/**
 * 为一个 tick 规划一个执行意图的不可变结果。
 *
 * <p>结果最多包含一个成交提案和最多一个剩余量指令。完全成交 有提案且无剩余量。停滞、保护等待或部分成交有剩余量，且 部分成交还携带匹配的提案。
 */
public final class ExecutionPlanResultV1 {
  /** 可选的子成交提案。 */
  private final FillProposalV1 proposal;

  /** 针对未成交数量的可选指令。 */
  private final RemainderInstructionV1 remainderInstruction;

  /** 稳定的结果原因。 */
  private final ExecutionProjectionReasonCode reasonCode;

  /**
   * 创建一个配对一致的计划结果。
   *
   * @param proposal 可选的成交提案
   * @param remainderInstruction 可选的剩余量指令
   * @param reasonCode 稳定的结果原因
   * @throws NullPointerException 如果 {@code reasonCode} 为 {@code null}
   * @throws IllegalArgumentException 如果结果没有负载或其字段冲突
   */
  public ExecutionPlanResultV1(
      FillProposalV1 proposal,
      RemainderInstructionV1 remainderInstruction,
      ExecutionProjectionReasonCode reasonCode) {
    this.proposal = proposal;
    this.remainderInstruction = remainderInstruction;
    this.reasonCode = Objects.requireNonNull(reasonCode, "reasonCode");
    validateCombination();
  }

  /**
   * 返回可选的成交提案。
   *
   * @return 可选提案
   */
  public Optional<FillProposalV1> proposal() {
    return Optional.ofNullable(proposal);
  }

  /**
   * 返回可选的剩余量指令。
   *
   * @return 可选的剩余量指令
   */
  public Optional<RemainderInstructionV1> remainderInstruction() {
    return Optional.ofNullable(remainderInstruction);
  }

  /**
   * 返回稳定的结果原因。
   *
   * @return 原因代码
   */
  public ExecutionProjectionReasonCode reasonCode() {
    return reasonCode;
  }

  /**
   * 比较提案、剩余量和原因。
   *
   * @param other 候选对象
   * @return 当所有字段相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof ExecutionPlanResultV1)) {
      return false;
    }
    ExecutionPlanResultV1 that = (ExecutionPlanResultV1) other;
    return Objects.equals(proposal, that.proposal)
        && Objects.equals(remainderInstruction, that.remainderInstruction)
        && reasonCode == that.reasonCode;
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(proposal, remainderInstruction, reasonCode);
  }

  /** 强制提案、剩余量和原因的一致性。 */
  private void validateCombination() {
    if (proposal == null && remainderInstruction == null) {
      throw new IllegalArgumentException("execution plan result requires a proposal or remainder");
    }
    if (proposal == null
        && (remainderInstruction.action() == RemainderAction.CANCEL_REMAINDER
            || remainderInstruction.action() == RemainderAction.REMAIN_ACTIVE)) {
      throw new IllegalArgumentException(
          "cancel or active remainder requires a partial fill proposal");
    }
    if (proposal != null
        && remainderInstruction == null
        && reasonCode != ExecutionProjectionReasonCode.FILLED) {
      throw new IllegalArgumentException("a proposal without remainder must be fully filled");
    }
    if (proposal != null
        && remainderInstruction == null
        && proposal.remainderInstructionId().isPresent()) {
      throw new IllegalArgumentException(
          "a proposal without remainder must not carry a remainder instruction id");
    }
    if (proposal != null && remainderInstruction != null) {
      if (!proposal.intentId().equals(remainderInstruction.intentId())
          || !proposal
              .remainderInstructionId()
              .orElse("")
              .equals(remainderInstruction.remainderInstructionId())) {
        throw new IllegalArgumentException("proposal and remainder identities do not match");
      }
      if (reasonCode != remainderInstruction.reasonCode()) {
        throw new IllegalArgumentException("plan reason must match remainder reason");
      }
    }
  }
}
