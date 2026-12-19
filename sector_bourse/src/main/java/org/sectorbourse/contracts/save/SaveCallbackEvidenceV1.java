// 保存回调证据：记录回调结果为未报告、成功、失败或缺失。
// 不变量：FAILED 与 MISSING 必须携带稳定详情码，其余结果禁止详情码；构造时计算规范 evidenceHash。

package org.sectorbourse.contracts.save;

import java.util.Objects;
import java.util.Optional;

/** 不可变证据，表示某个保存回调已被报告、缺失或尚未观察到。 */
public final class SaveCallbackEvidenceV1 {
  private final SaveCallbackOutcomeV1 outcome;
  private final String detailCode;
  private final String evidenceHash;

  /**
   * 创建经过校验的回调证据。
   *
   * @param outcome 回调结果
   * @param detailCode 可选的稳定失败码或缺失回调码
   * @throws NullPointerException 如果 {@code outcome} 为 {@code null}
   * @throws IllegalArgumentException 如果结果与详情码组合无效
   */
  public SaveCallbackEvidenceV1(SaveCallbackOutcomeV1 outcome, String detailCode) {
    this.outcome = Objects.requireNonNull(outcome, "outcome");
    boolean requiresDetail =
        outcome == SaveCallbackOutcomeV1.FAILED || outcome == SaveCallbackOutcomeV1.MISSING;
    if (requiresDetail != (detailCode != null)) {
      throw new IllegalArgumentException("callback outcome has an invalid detail code");
    }
    this.detailCode =
        detailCode == null ? null : SaveContractText.requireIdentifier(detailCode, "detailCode");
    this.evidenceHash = SaveCanonicalHash.callbackEvidence(this);
  }

  /**
   * 为尚无回调的一次尝试创建证据。
   *
   * @return 不可变的未报告证据
   */
  public static SaveCallbackEvidenceV1 notReported() {
    return new SaveCallbackEvidenceV1(SaveCallbackOutcomeV1.NOT_REPORTED, null);
  }

  /**
   * 创建回调成功证据，不含持久晋升语义。
   *
   * @return 不可变的成功回调证据
   */
  public static SaveCallbackEvidenceV1 succeeded() {
    return new SaveCallbackEvidenceV1(SaveCallbackOutcomeV1.SUCCEEDED, null);
  }

  /**
   * 创建回调失败证据。
   *
   * @param detailCode 稳定失败码
   * @return 不可变的失败回调证据
   */
  public static SaveCallbackEvidenceV1 failed(String detailCode) {
    return new SaveCallbackEvidenceV1(SaveCallbackOutcomeV1.FAILED, detailCode);
  }

  /**
   * 创建缺失回调证据。
   *
   * @param detailCode 稳定的缺失回调码
   * @return 不可变的缺失回调证据
   */
  public static SaveCallbackEvidenceV1 missing(String detailCode) {
    return new SaveCallbackEvidenceV1(SaveCallbackOutcomeV1.MISSING, detailCode);
  }

  /**
   * 返回回调结果。
   *
   * @return 回调结果
   */
  public SaveCallbackOutcomeV1 outcome() {
    return outcome;
  }

  /**
   * 返回可选的稳定回调详情码。
   *
   * @return 可选详情码
   */
  public Optional<String> detailCode() {
    return Optional.ofNullable(detailCode);
  }

  /**
   * 返回规范证据哈希。
   *
   * @return 小写 SHA-256 证据哈希
   */
  public String evidenceHash() {
    return evidenceHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof SaveCallbackEvidenceV1)) {
      return false;
    }
    SaveCallbackEvidenceV1 that = (SaveCallbackEvidenceV1) other;
    return outcome == that.outcome && Objects.equals(detailCode, that.detailCode);
  }

  @Override
  public int hashCode() {
    return Objects.hash(outcome, detailCode);
  }
}
