// 保存尝试协调器单次操作的不可变结果，含状态、可选尝试与裁决、写入门及诊断码。
// 载荷校验严格：ADJUDICATED 需安全决定且与尝试一致，RECOVERY_REQUIRED 必须冻结写入，未落定结果不得释放写入，CONFLICT 不得携带决定。
// 构造时计算规范 SHA-256 resultHash；equals/hashCode 覆盖全部字段。

package org.sectorbourse.contracts.save;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import java.util.Optional;

/** 一次保存尝试协调器操作的不可变结果。 */
public final class SaveAttemptResultV1 {
  private final SaveAttemptResultStatusV1 status;
  private final SaveAttemptV1 attempt;
  private final SaveAdjudicationDecisionV1 decision;
  private final boolean writesAllowed;
  private final String diagnosticCode;
  private final String resultHash;

  /**
   * 创建一个经过校验的操作结果。
   *
   * @param status 操作状态
   * @param attempt 可选的当前尝试
   * @param decision 可选的裁定决定
   * @param writesAllowed 当前是否允许业务写入
   * @param diagnosticCode 可选的稳定诊断码
   * @throws NullPointerException 如果 {@code status} 为 {@code null}
   * @throws IllegalArgumentException 如果状态负载不一致
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "SaveAttemptV1 is deeply immutable and exposes no mutable collections.")
  public SaveAttemptResultV1(
      SaveAttemptResultStatusV1 status,
      SaveAttemptV1 attempt,
      SaveAdjudicationDecisionV1 decision,
      boolean writesAllowed,
      String diagnosticCode) {
    this.status = Objects.requireNonNull(status, "status");
    this.attempt = attempt;
    this.decision = decision;
    this.writesAllowed = writesAllowed;
    this.diagnosticCode =
        diagnosticCode == null
            ? null
            : SaveContractText.requireIdentifier(diagnosticCode, "diagnosticCode");
    validatePayload();
    this.resultHash = SaveCanonicalHash.result(this);
  }

  /**
   * 返回操作状态。
   *
   * @return 操作状态
   */
  public SaveAttemptResultStatusV1 status() {
    return status;
  }

  /**
   * 返回可选的当前尝试。
   *
   * @return 可选的尝试
   */
  public Optional<SaveAttemptV1> attempt() {
    return Optional.ofNullable(attempt);
  }

  /**
   * 返回可选的下一次加载决定。
   *
   * @return 可选的裁定决定
   */
  public Optional<SaveAdjudicationDecisionV1> decision() {
    return Optional.ofNullable(decision);
  }

  /**
   * 返回此操作之后是否允许业务写入。
   *
   * @return 仅在安全裁定之后为 {@code true}
   */
  public boolean writesAllowed() {
    return writesAllowed;
  }

  /**
   * 返回可选的稳定诊断码。
   *
   * @return 可选的诊断码
   */
  public Optional<String> diagnosticCode() {
    return Optional.ofNullable(diagnosticCode);
  }

  /**
   * 返回规范的结果哈希。
   *
   * @return 小写 SHA-256 结果哈希
   */
  public String resultHash() {
    return resultHash;
  }

  private void validatePayload() {
    if (attempt == null && status != SaveAttemptResultStatusV1.CONFLICT) {
      throw new IllegalArgumentException("only a conflict may omit the current attempt");
    }
    if (status == SaveAttemptResultStatusV1.ADJUDICATED) {
      if (decision == null
          || decision == SaveAdjudicationDecisionV1.RECOVERY_REQUIRED
          || !writesAllowed
          || attempt.phase() != SaveAttemptPhaseV1.ADJUDICATED
          || !attempt.decision().isPresent()
          || attempt.decision().get() != decision) {
        throw new IllegalArgumentException("adjudicated result needs a safe decision");
      }
    } else if (status == SaveAttemptResultStatusV1.RECOVERY_REQUIRED) {
      if (decision != SaveAdjudicationDecisionV1.RECOVERY_REQUIRED
          || writesAllowed
          || attempt.phase() != SaveAttemptPhaseV1.RECOVERY_REQUIRED
          || !attempt.decision().isPresent()
          || attempt.decision().get() != SaveAdjudicationDecisionV1.RECOVERY_REQUIRED) {
        throw new IllegalArgumentException("recovery result must keep writes frozen");
      }
    } else if (status == SaveAttemptResultStatusV1.STARTED) {
      if (attempt.phase() != SaveAttemptPhaseV1.FROZEN) {
        throw new IllegalArgumentException("started result requires a frozen attempt");
      }
    } else if (status == SaveAttemptResultStatusV1.CALLBACK_REPORTED) {
      SaveAttemptPhaseV1 phase = attempt.phase();
      if (phase != SaveAttemptPhaseV1.CALLBACK_SUCCEEDED
          && phase != SaveAttemptPhaseV1.CALLBACK_FAILED
          && phase != SaveAttemptPhaseV1.UNKNOWN) {
        throw new IllegalArgumentException("callback result requires callback evidence");
      }
    } else if (status == SaveAttemptResultStatusV1.CALLBACK_ESCALATED
        && attempt.phase() != SaveAttemptPhaseV1.CALLBACK_FAILED) {
      throw new IllegalArgumentException("escalated result requires a failed callback");
    } else if (status == SaveAttemptResultStatusV1.REPLAYED) {
      boolean settled = attempt.settled();
      boolean decisionPresent = attempt.decision().isPresent();
      if (writesAllowed != settled
          || (settled && (!decisionPresent || attempt.decision().get() != decision))
          || (!settled && (decisionPresent || decision != null))) {
        throw new IllegalArgumentException("replayed result disagrees with the attempt state");
      }
    }
    if (status == SaveAttemptResultStatusV1.STARTED
        || status == SaveAttemptResultStatusV1.CALLBACK_REPORTED
        || status == SaveAttemptResultStatusV1.CALLBACK_ESCALATED) {
      if (decision != null || writesAllowed) {
        throw new IllegalArgumentException("unsettled result cannot release writes");
      }
    } else if (status == SaveAttemptResultStatusV1.CONFLICT) {
      if (decision != null) {
        throw new IllegalArgumentException("conflict cannot claim a decision");
      }
    }
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof SaveAttemptResultV1)) {
      return false;
    }
    SaveAttemptResultV1 that = (SaveAttemptResultV1) other;
    return writesAllowed == that.writesAllowed
        && status == that.status
        && Objects.equals(attempt, that.attempt)
        && decision == that.decision
        && Objects.equals(diagnosticCode, that.diagnosticCode);
  }

  @Override
  public int hashCode() {
    return Objects.hash(status, attempt, decision, writesAllowed, diagnosticCode);
  }
}
