// 在一次保存尝试开始时冻结的不可变身份：谱系 ID、随保存复制的开局依据 ID、可选旧根与候选根提交 ID。
// 构造时校验标识符非空，并强制候选根不得等于旧根；作为裁决与候选丢弃回调的输入。

package org.sectorbourse.contracts.save;

import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.persistence.RootCommitId;

/** 在一次保存尝试开始时冻结的不可变身份。 */
public final class SaveAttemptBasisV1 {
  private final String lineageId;
  private final String openingBasisId;
  private final RootCommitId oldRootCommitId;
  private final RootCommitId candidateRootCommitId;

  /**
   * 创建经过校验的尝试身份。
   *
   * @param lineageId 稳定的活动谱系
   * @param openingBasisId 随保存一起复制的已持久化开局依据
   * @param oldRootCommitId 此尝试之前可选的根
   * @param candidateRootCommitId 由保存调用方组装的候选根
   * @throws IllegalArgumentException 如果标识符无效或根相等
   */
  public SaveAttemptBasisV1(
      String lineageId,
      String openingBasisId,
      RootCommitId oldRootCommitId,
      RootCommitId candidateRootCommitId) {
    this.lineageId = SaveContractText.requireIdentifier(lineageId, "lineageId");
    this.openingBasisId = SaveContractText.requireIdentifier(openingBasisId, "openingBasisId");
    this.oldRootCommitId = oldRootCommitId;
    this.candidateRootCommitId =
        Objects.requireNonNull(candidateRootCommitId, "candidateRootCommitId");
    if (candidateRootCommitId.equals(oldRootCommitId)) {
      throw new IllegalArgumentException("candidate root must differ from the old root");
    }
  }

  /**
   * 返回稳定的活动谱系。
   *
   * @return 谱系身份
   */
  public String lineageId() {
    return lineageId;
  }

  /**
   * 返回已持久化的开局依据。
   *
   * @return 开局依据身份
   */
  public String openingBasisId() {
    return openingBasisId;
  }

  /**
   * 返回可选的旧根。
   *
   * @return 存在时的旧根
   */
  public Optional<RootCommitId> oldRootCommitId() {
    return Optional.ofNullable(oldRootCommitId);
  }

  /**
   * 返回候选根。
   *
   * @return 候选根身份
   */
  public RootCommitId candidateRootCommitId() {
    return candidateRootCommitId;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof SaveAttemptBasisV1)) {
      return false;
    }
    SaveAttemptBasisV1 that = (SaveAttemptBasisV1) other;
    return lineageId.equals(that.lineageId)
        && openingBasisId.equals(that.openingBasisId)
        && Objects.equals(oldRootCommitId, that.oldRootCommitId)
        && candidateRootCommitId.equals(that.candidateRootCommitId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(lineageId, openingBasisId, oldRootCommitId, candidateRootCommitId);
  }
}
