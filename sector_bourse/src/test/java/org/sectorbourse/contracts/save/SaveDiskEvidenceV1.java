// 不可变的外部磁盘证据值对象，供下次保存尝试裁决使用，由工厂方法按种类构造。
// 不变量：完整候选、完整旧根、孤儿候选三类必须同时携带已观察根与打开依据，否则构造失败。
// 证据哈希在构造时由规范序列化一次性计算，之后不可变。

package org.sectorbourse.contracts.save;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.persistence.RootCommitId;

/** 不可变的外部磁盘证据，供下次加载的保存尝试裁决使用。 */
public final class SaveDiskEvidenceV1 {
  private final String attemptId;
  private final SaveDiskEvidenceKindV1 kind;
  private final RootCommitId observedRootCommitId;
  private final String openingBasisId;
  private final String evidenceCode;
  private final String evidenceHash;

  /**
   * 创建经过校验的外部磁盘证据。
   *
   * @param attemptId 证据所描述的尝试标识
   * @param kind 由只读校验器准备的外部分类
   * @param observedRootCommitId 可选的已观察根标识
   * @param openingBasisId 可选的已观察打开依据
   * @param evidenceCode 可选的稳定诊断代码
   * @throws NullPointerException 如果 {@code kind} 为 {@code null}
   * @throws IllegalArgumentException 如果缺少必需的标识证据
   */
  public SaveDiskEvidenceV1(
      String attemptId,
      SaveDiskEvidenceKindV1 kind,
      RootCommitId observedRootCommitId,
      String openingBasisId,
      String evidenceCode) {
    this.attemptId = SaveContractText.requireIdentifier(attemptId, "attemptId");
    this.kind = Objects.requireNonNull(kind, "kind");
    boolean rootRequired =
        kind == SaveDiskEvidenceKindV1.CANDIDATE_COMPLETE
            || kind == SaveDiskEvidenceKindV1.OLD_ROOT_COMPLETE
            || kind == SaveDiskEvidenceKindV1.ORPHAN_CANDIDATE;
    if (rootRequired && observedRootCommitId == null) {
      throw new IllegalArgumentException("disk evidence kind has an invalid root payload");
    }
    if (rootRequired && openingBasisId == null) {
      throw new IllegalArgumentException("disk evidence kind has an invalid opening basis");
    }
    this.observedRootCommitId = observedRootCommitId;
    this.openingBasisId =
        openingBasisId == null
            ? null
            : SaveContractText.requireIdentifier(openingBasisId, "openingBasisId");
    this.evidenceCode =
        evidenceCode == null
            ? null
            : SaveContractText.requireIdentifier(evidenceCode, "evidenceCode");
    this.evidenceHash = SaveCanonicalHash.diskEvidence(this);
  }

  /**
   * 创建完整候选证据。
   *
   * @param attemptId 尝试标识
   * @param candidateRootCommitId 完整候选根
   * @param openingBasisId 已观察的打开依据
   * @return 不可变的完整候选证据
   */
  public static SaveDiskEvidenceV1 candidateComplete(
      String attemptId, RootCommitId candidateRootCommitId, String openingBasisId) {
    return new SaveDiskEvidenceV1(
        attemptId,
        SaveDiskEvidenceKindV1.CANDIDATE_COMPLETE,
        candidateRootCommitId,
        openingBasisId,
        null);
  }

  /**
   * 创建完整旧根证据。
   *
   * @param attemptId 尝试标识
   * @param oldRootCommitId 完整旧根
   * @param openingBasisId 已观察的打开依据
   * @return 不可变的完整旧根证据
   */
  public static SaveDiskEvidenceV1 oldRootComplete(
      String attemptId, RootCommitId oldRootCommitId, String openingBasisId) {
    return new SaveDiskEvidenceV1(
        attemptId, SaveDiskEvidenceKindV1.OLD_ROOT_COMPLETE, oldRootCommitId, openingBasisId, null);
  }

  /**
   * 在完整旧根下为不可达的候选部分创建证据。
   *
   * @param attemptId 尝试标识
   * @param oldRootCommitId 活动的旧根
   * @param openingBasisId 已观察的打开依据
   * @return 不可变的孤儿候选证据
   */
  public static SaveDiskEvidenceV1 orphanCandidate(
      String attemptId, RootCommitId oldRootCommitId, String openingBasisId) {
    return new SaveDiskEvidenceV1(
        attemptId,
        SaveDiskEvidenceKindV1.ORPHAN_CANDIDATE,
        oldRootCommitId,
        openingBasisId,
        "ORPHAN_CANDIDATE");
  }

  /**
   * 创建混合代际证据。
   *
   * @param attemptId 尝试标识
   * @param observedRootCommitId 可选的已解析根标识
   * @param openingBasisId 可选的已解析打开依据
   * @param evidenceCode 稳定的混合证据代码
   * @return 不可变的混合证据
   */
  public static SaveDiskEvidenceV1 mixed(
      String attemptId,
      RootCommitId observedRootCommitId,
      String openingBasisId,
      String evidenceCode) {
    return new SaveDiskEvidenceV1(
        attemptId,
        SaveDiskEvidenceKindV1.MIXED,
        observedRootCommitId,
        openingBasisId,
        evidenceCode);
  }

  /**
   * 创建截断证据。
   *
   * @param attemptId 尝试标识
   * @param evidenceCode 稳定的截断代码
   * @return 不可变的截断证据
   */
  public static SaveDiskEvidenceV1 truncated(String attemptId, String evidenceCode) {
    return new SaveDiskEvidenceV1(
        attemptId, SaveDiskEvidenceKindV1.TRUNCATED, null, null, evidenceCode);
  }

  /**
   * 返回尝试标识。
   *
   * @return 尝试标识
   */
  public String attemptId() {
    return attemptId;
  }

  /**
   * 返回外部磁盘分类。
   *
   * @return 磁盘证据种类
   */
  public SaveDiskEvidenceKindV1 kind() {
    return kind;
  }

  /**
   * 返回可选的已观察根。
   *
   * @return 可选的已观察根
   */
  public Optional<RootCommitId> observedRootCommitId() {
    return Optional.ofNullable(observedRootCommitId);
  }

  /**
   * 返回可选的已观察打开依据。
   *
   * @return 可选的打开依据
   */
  public Optional<String> openingBasisId() {
    return Optional.ofNullable(openingBasisId);
  }

  /**
   * 返回可选的稳定诊断代码。
   *
   * @return 可选的证据代码
   */
  public Optional<String> evidenceCode() {
    return Optional.ofNullable(evidenceCode);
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
    if (!(other instanceof SaveDiskEvidenceV1)) {
      return false;
    }
    SaveDiskEvidenceV1 that = (SaveDiskEvidenceV1) other;
    return attemptId.equals(that.attemptId)
        && kind == that.kind
        && Objects.equals(observedRootCommitId, that.observedRootCommitId)
        && Objects.equals(openingBasisId, that.openingBasisId)
        && Objects.equals(evidenceCode, that.evidenceCode);
  }

  @Override
  public int hashCode() {
    return Objects.hash(attemptId, kind, observedRootCommitId, openingBasisId, evidenceCode);
  }
}
