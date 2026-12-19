// 账本暂存操作的不可变结果值对象，五种状态各由对应工厂方法构造。
// 不变量：prepared 携带令牌与结果分区版本；committed 额外携带状态为 COMMITTED 的原始提交结果；replayed 无令牌且提交结果必须为
// IDEMPOTENT_REPLAY。
// rejected 只携带结构化错误，discarded 只携带令牌；构造时通过 validatePayload 强制状态与载荷的排他组合，非法组合抛出
// IllegalArgumentException。

package org.sectorbourse.contracts.ledger;

import java.util.Objects;
import java.util.Optional;

/**
 * 账本暂存操作的不可变结果。
 *
 * <p>工厂方法强制每种状态使用相应的载荷。prepared 结果暴露 不透明令牌和产生的分区版本。committed 结果额外暴露
 * 原始账本提交结果，使重复的暂存提交无需再次发布即可返回相同结果。 rejected 和 discarded 结果从不暴露账本事务。
 */
public final class LedgerStagingResult {
  /** 稳定的操作结果。 */
  private final LedgerStagingStatus status;

  /** prepared、committed 和 discarded 结果的不透明暂存令牌。 */
  private final LedgerStagingToken token;

  /** 适用时产生的或观察到的账户分区版本。 */
  private final LedgerPartitionVersion version;

  /** committed 或已提交结果的原始账本结果。 */
  private final LedgerCommitResult commitResult;

  /** rejected 结果的结构化失败信息。 */
  private final LedgerError error;

  /** 通过私有工厂创建完全校验的结果。 */
  private LedgerStagingResult(
      LedgerStagingStatus status,
      LedgerStagingToken token,
      LedgerPartitionVersion version,
      LedgerCommitResult commitResult,
      LedgerError error) {
    this.status = Objects.requireNonNull(status, "status");
    this.token = token;
    this.version = version;
    this.commitResult = commitResult;
    this.error = error;
    validatePayload();
  }

  /**
   * 创建 prepared 暂存结果。
   *
   * @param token 不透明候选令牌
   * @param resultingVersion 候选发布后的已提交分区版本
   * @return 不可变的 prepared 结果
   * @throws NullPointerException 如果参数为 {@code null}
   */
  public static LedgerStagingResult prepared(
      LedgerStagingToken token, LedgerPartitionVersion resultingVersion) {
    return new LedgerStagingResult(
        LedgerStagingStatus.PREPARED,
        Objects.requireNonNull(token, "token"),
        Objects.requireNonNull(resultingVersion, "resultingVersion"),
        null,
        null);
  }

  /**
   * 创建新提交的暂存结果。
   *
   * @param token 已发布的候选令牌
   * @param commitResult 原始账本提交结果
   * @param version 已提交的分区版本
   * @return 不可变的 committed 结果
   * @throws NullPointerException 如果参数为 {@code null}
   */
  public static LedgerStagingResult committed(
      LedgerStagingToken token, LedgerCommitResult commitResult, LedgerPartitionVersion version) {
    return new LedgerStagingResult(
        LedgerStagingStatus.COMMITTED,
        Objects.requireNonNull(token, "token"),
        Objects.requireNonNull(version, "version"),
        Objects.requireNonNull(commitResult, "commitResult"),
        null);
  }

  /**
   * 创建已提交的重放结果，不创建暂存令牌。
   *
   * @param commitResult 原始事务的重放结果
   * @param currentVersion 当前已提交的分区版本
   * @return 不可变的重放结果
   * @throws NullPointerException 如果参数为 {@code null}
   */
  public static LedgerStagingResult replayed(
      LedgerCommitResult commitResult, LedgerPartitionVersion currentVersion) {
    return new LedgerStagingResult(
        LedgerStagingStatus.REPLAYED,
        null,
        Objects.requireNonNull(currentVersion, "currentVersion"),
        Objects.requireNonNull(commitResult, "commitResult"),
        null);
  }

  /**
   * 创建幂等的丢弃结果。
   *
   * @param token 已丢弃的候选令牌
   * @return 不可变的 discarded 结果
   * @throws NullPointerException 如果 {@code token} 为 {@code null}
   */
  public static LedgerStagingResult discarded(LedgerStagingToken token) {
    return new LedgerStagingResult(
        LedgerStagingStatus.DISCARDED, Objects.requireNonNull(token, "token"), null, null, null);
  }

  /**
   * 创建 rejected 暂存结果。
   *
   * @param error 结构化账本失败信息
   * @return 不可变的拒绝结果
   * @throws NullPointerException 如果 {@code error} 为 {@code null}
   */
  public static LedgerStagingResult rejected(LedgerError error) {
    return new LedgerStagingResult(
        LedgerStagingStatus.REJECTED, null, null, null, Objects.requireNonNull(error, "error"));
  }

  /**
   * 返回稳定的操作结果。
   *
   * @return 暂存状态
   */
  public LedgerStagingStatus status() {
    return status;
  }

  /**
   * 返回不透明暂存令牌（如存在）。
   *
   * @return 可选的暂存令牌
   */
  public Optional<LedgerStagingToken> token() {
    return Optional.ofNullable(token);
  }

  /**
   * 当结果暴露分区版本时返回该版本。
   *
   * @return 可选的已提交分区版本
   */
  public Optional<LedgerPartitionVersion> version() {
    return Optional.ofNullable(version);
  }

  /**
   * 返回 committed 或重放结果的原始账本结果。
   *
   * @return 可选的账本提交结果
   */
  public Optional<LedgerCommitResult> commitResult() {
    return Optional.ofNullable(commitResult);
  }

  /**
   * 返回 rejected 结果的结构化失败信息。
   *
   * @return 可选的账本错误
   */
  public Optional<LedgerError> error() {
    return Optional.ofNullable(error);
  }

  /**
   * 比较所有结果字段。
   *
   * @param other 候选对象
   * @return 当状态和载荷相等时为 {@code true}
   */
  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof LedgerStagingResult)) {
      return false;
    }
    LedgerStagingResult that = (LedgerStagingResult) other;
    return status == that.status
        && Objects.equals(token, that.token)
        && Objects.equals(version, that.version)
        && Objects.equals(commitResult, that.commitResult)
        && Objects.equals(error, that.error);
  }

  /**
   * 返回与 {@link #equals(Object)} 一致的哈希值。
   *
   * @return 基于字段的哈希值
   */
  @Override
  public int hashCode() {
    return Objects.hash(status, token, version, commitResult, error);
  }

  /**
   * 返回诊断表示。
   *
   * @return 暂存结果摘要
   */
  @Override
  public String toString() {
    return "LedgerStagingResult{"
        + "status="
        + status
        + ", token="
        + token
        + ", version="
        + version
        + ", commitResult="
        + commitResult
        + ", error="
        + error
        + '}';
  }

  /** 强制该状态允许的排他载荷。 */
  private void validatePayload() {
    switch (status) {
      case PREPARED:
        requirePayload(token != null && version != null && commitResult == null && error == null);
        break;
      case COMMITTED:
        requirePayload(
            token != null
                && version != null
                && commitResult != null
                && commitResult.status() == LedgerCommitStatus.COMMITTED
                && error == null);
        break;
      case REPLAYED:
        requirePayload(
            token == null
                && version != null
                && commitResult != null
                && commitResult.status() == LedgerCommitStatus.IDEMPOTENT_REPLAY
                && error == null);
        break;
      case DISCARDED:
        requirePayload(token != null && version == null && commitResult == null && error == null);
        break;
      case REJECTED:
        requirePayload(token == null && version == null && commitResult == null && error != null);
        break;
      default:
        throw new AssertionError("unreachable staging status");
    }
  }

  /** 拒绝不可能的状态与载荷组合。 */
  private static void requirePayload(boolean valid) {
    if (!valid) {
      throw new IllegalArgumentException("staging status has an invalid payload combination");
    }
  }
}
