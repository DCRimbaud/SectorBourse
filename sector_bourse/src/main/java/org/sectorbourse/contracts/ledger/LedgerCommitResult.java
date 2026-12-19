// 单次账本提交的不可变结果，三个工厂强制事务与错误载荷互斥：
// committed 携带新事务，replayed 携带原始事务，rejected 仅携带结构化 LedgerError。
// accepted() 对提交与重放均返回 true；equals/hashCode 基于状态与载荷字段。

package org.sectorbourse.contracts.ledger;

import java.util.Objects;
import java.util.Optional;

/**
 * 一次账本提交的不可变结果。
 *
 * <p>三个工厂方法强制成功或失败载荷互斥。
 */
public final class LedgerCommitResult {
  /** 稳定的提交结果。 */
  private final LedgerCommitStatus status;

  /** 成功结果对应的原始或新提交的事务。 */
  private final LedgerTransaction transaction;

  /** 被拒绝结果的结构化失败。 */
  private final LedgerError error;

  /** 根据状态创建带有必需载荷的结果。 */
  private LedgerCommitResult(
      LedgerCommitStatus status, LedgerTransaction transaction, LedgerError error) {
    this.status = Objects.requireNonNull(status, "status");
    this.transaction = transaction;
    this.error = error;
  }

  /**
   * 为新追加的事务创建结果。
   *
   * @param transaction 已提交的事务
   * @return 成功的提交结果
   * @throws NullPointerException 如果 {@code transaction} 为 {@code null}
   */
  public static LedgerCommitResult committed(LedgerTransaction transaction) {
    return new LedgerCommitResult(
        LedgerCommitStatus.COMMITTED, Objects.requireNonNull(transaction, "transaction"), null);
  }

  /**
   * 为完全相同的幂等重放创建结果。
   *
   * @param originalTransaction 最初提交的事务
   * @return 成功的重放结果
   * @throws NullPointerException 如果 {@code originalTransaction} 为 {@code null}
   */
  public static LedgerCommitResult replayed(LedgerTransaction originalTransaction) {
    return new LedgerCommitResult(
        LedgerCommitStatus.IDEMPOTENT_REPLAY,
        Objects.requireNonNull(originalTransaction, "originalTransaction"),
        null);
  }

  /**
   * 创建不带事务载荷的被拒绝结果。
   *
   * @param error 结构化的账本失败
   * @return 被拒绝的结果
   * @throws NullPointerException 如果 {@code error} 为 {@code null}
   */
  public static LedgerCommitResult rejected(LedgerError error) {
    return new LedgerCommitResult(
        LedgerCommitStatus.REJECTED, null, Objects.requireNonNull(error, "error"));
  }

  /**
   * 返回稳定的提交结果。
   *
   * @return 提交状态
   */
  public LedgerCommitStatus status() {
    return status;
  }

  /**
   * 测试提交是被提交还是被重放。
   *
   * @return 除非结果被拒绝，否则为 {@code true}
   */
  public boolean accepted() {
    return status != LedgerCommitStatus.REJECTED;
  }

  /**
   * 当被接受时返回已提交或原始事务。
   *
   * @return 可选的事务载荷
   */
  public Optional<LedgerTransaction> transaction() {
    return Optional.ofNullable(transaction);
  }

  /**
   * 当被拒绝时返回结构化失败。
   *
   * @return 可选的失败载荷
   */
  public Optional<LedgerError> error() {
    return Optional.ofNullable(error);
  }

  /**
   * 比较结果与载荷。
   *
   * @param other 候选对象
   * @return 当状态与互斥载荷相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof LedgerCommitResult)) {
      return false;
    }
    LedgerCommitResult that = (LedgerCommitResult) other;
    return status == that.status
        && Objects.equals(transaction, that.transaction)
        && Objects.equals(error, that.error);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 基于字段的哈希
   */
  @Override
  public int hashCode() {
    return Objects.hash(status, transaction, error);
  }

  /**
   * 返回诊断性表示。
   *
   * @return 结果摘要
   */
  @Override
  public String toString() {
    return "LedgerCommitResult{"
        + "status="
        + status
        + ", transaction="
        + transaction
        + ", error="
        + error
        + '}';
  }
}
