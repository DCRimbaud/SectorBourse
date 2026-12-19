// 跨所有者原子提交的不可变结果，状态与载荷严格互斥：已提交/已重放不带任何载荷，
// 被拒绝必须携带结构化 LedgerError，需要恢复必须携带非空白恢复证据。
// 通过四个静态工厂构造，构造时校验状态与载荷组合，非法组合抛出 IllegalArgumentException。

package org.sectorbourse.contracts.ledger;

import java.util.Objects;
import java.util.Optional;

/**
 * 一次不可分割的账本与所有者发布回调的不可变结果。
 *
 * <p>已提交和已重放的结果不暴露失败载荷。被拒绝的结果暴露一个 结构化账本错误。需要恢复的结果额外暴露非空白证据，指明 无法证明最终状态的所有者或回滚步骤。
 */
public final class LedgerAtomicCommitResultV1 {
  /** 稳定的聚合结果。 */
  private final LedgerAtomicCommitStatusV1 status;

  /** 可选的结构化拒绝。 */
  private final LedgerError error;

  /** 可选的恢复证据。 */
  private final String recoveryEvidence;

  /** 创建一个完全校验的结果。 */
  private LedgerAtomicCommitResultV1(
      LedgerAtomicCommitStatusV1 status, LedgerError error, String recoveryEvidence) {
    this.status = Objects.requireNonNull(status, "status");
    this.error = error;
    this.recoveryEvidence = recoveryEvidence;
    validatePayload();
  }

  /**
   * 创建一个已提交的结果。
   *
   * @return 已提交的聚合结果
   */
  public static LedgerAtomicCommitResultV1 committed() {
    return new LedgerAtomicCommitResultV1(LedgerAtomicCommitStatusV1.COMMITTED, null, null);
  }

  /**
   * 创建一个精确重放的结果。
   *
   * @return 已重放的聚合结果
   */
  public static LedgerAtomicCommitResultV1 replayed() {
    return new LedgerAtomicCommitResultV1(LedgerAtomicCommitStatusV1.REPLAYED, null, null);
  }

  /**
   * 创建一个完全回滚的拒绝。
   *
   * @param error 稳定的账本失败
   * @return 被拒绝的聚合结果
   */
  public static LedgerAtomicCommitResultV1 rejected(LedgerError error) {
    return new LedgerAtomicCommitResultV1(
        LedgerAtomicCommitStatusV1.REJECTED, Objects.requireNonNull(error, "error"), null);
  }

  /**
   * 创建一个需要恢复的结果。
   *
   * @param error 导致恢复的结构化失败（如可用）
   * @param evidence 非空白的所有者或回滚证据
   * @return 需要恢复的聚合结果
   * @throws IllegalArgumentException 如果 {@code evidence} 为 null 或空白
   */
  public static LedgerAtomicCommitResultV1 recoveryRequired(LedgerError error, String evidence) {
    if (evidence == null || evidence.trim().isEmpty()) {
      throw new IllegalArgumentException("recovery evidence must not be blank");
    }
    return new LedgerAtomicCommitResultV1(
        LedgerAtomicCommitStatusV1.RECOVERY_REQUIRED, error, evidence);
  }

  /**
   * 返回聚合结果。
   *
   * @return 结果状态
   */
  public LedgerAtomicCommitStatusV1 status() {
    return status;
  }

  /**
   * 返回结构化失败（如存在）。
   *
   * @return 可选的账本错误
   */
  public Optional<LedgerError> error() {
    return Optional.ofNullable(error);
  }

  /**
   * 返回恢复证据（如存在）。
   *
   * @return 可选的非空白证据
   */
  public Optional<String> recoveryEvidence() {
    return Optional.ofNullable(recoveryEvidence);
  }

  /** 强制执行该结果允许的排他载荷。 */
  private void validatePayload() {
    switch (status) {
      case COMMITTED:
      case REPLAYED:
        requirePayload(error == null && recoveryEvidence == null);
        break;
      case REJECTED:
        requirePayload(error != null && recoveryEvidence == null);
        break;
      case RECOVERY_REQUIRED:
        requirePayload(recoveryEvidence != null);
        break;
      default:
        throw new AssertionError("unreachable atomic commit status");
    }
  }

  /** 拒绝不可能的状态与载荷组合。 */
  private static void requirePayload(boolean valid) {
    if (!valid) {
      throw new IllegalArgumentException("atomic commit result payload is inconsistent");
    }
  }
}
