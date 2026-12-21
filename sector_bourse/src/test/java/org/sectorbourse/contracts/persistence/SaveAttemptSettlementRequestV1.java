// 针对单次保存尝试 sidecar 转换的不可变比较并交换请求，携带预期尝试 id、记录版本、裸记录哈希与活跃根。
// expectedRecordHash 必须为 64 位小写十六进制（无前缀），expectedRecordVersion 必须为正，nextRecord 为待持久化的确切下一条恢复记录。

package org.sectorbourse.contracts.persistence;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;

/** 针对单次保存尝试 sidecar 转换的不可变比较并交换（compare-and-set）请求。 */
public final class SaveAttemptSettlementRequestV1 {
  private final String attemptId;
  private final int expectedRecordVersion;
  private final String expectedRecordHash;
  private final RootCommitId expectedRootCommitId;
  private final SaveAttemptRecoveryRecordV1 nextRecord;

  /**
   * 创建一个显式的结算请求。
   *
   * @param attemptId 预期的尝试标识
   * @param expectedRecordVersion 预期的正数记录版本
   * @param expectedRecordHash 预期的裸小写记录哈希
   * @param expectedRootCommitId 预期的活跃根
   * @param nextRecord 要持久化的确切下一条记录
   * @throws NullPointerException 如果必需的参数为 {@code null}
   * @throws IllegalArgumentException 如果标识或哈希无效
   */
  public SaveAttemptSettlementRequestV1(
      String attemptId,
      int expectedRecordVersion,
      String expectedRecordHash,
      RootCommitId expectedRootCommitId,
      SaveAttemptRecoveryRecordV1 nextRecord) {
    this.attemptId = PersistenceContractText.requireIdentifier(attemptId, "attemptId");
    if (expectedRecordVersion < 1) {
      throw new IllegalArgumentException("expectedRecordVersion must be positive");
    }
    this.expectedRecordVersion = expectedRecordVersion;
    this.expectedRecordHash = requireBareSha256(expectedRecordHash);
    this.expectedRootCommitId =
        Objects.requireNonNull(expectedRootCommitId, "expectedRootCommitId");
    this.nextRecord = Objects.requireNonNull(nextRecord, "nextRecord");
  }

  /**
   * 返回预期的尝试标识。
   *
   * @return 尝试标识
   */
  public String attemptId() {
    return attemptId;
  }

  /**
   * 返回预期的记录版本。
   *
   * @return 正数版本
   */
  public int expectedRecordVersion() {
    return expectedRecordVersion;
  }

  /**
   * 返回预期的裸记录哈希。
   *
   * @return 不带前缀的小写 SHA-256
   */
  public String expectedRecordHash() {
    return expectedRecordHash;
  }

  /**
   * 返回预期的活跃根。
   *
   * @return 根提交标识
   */
  public RootCommitId expectedRootCommitId() {
    return expectedRootCommitId;
  }

  /**
   * 返回提议的下一条记录。
   *
   * @return 不可变的下一条记录
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "SaveAttemptRecoveryRecordV1 is deeply immutable.")
  public SaveAttemptRecoveryRecordV1 nextRecord() {
    return nextRecord;
  }

  private static String requireBareSha256(String value) {
    Objects.requireNonNull(value, "expectedRecordHash");
    if (value.length() != 64) {
      throw new IllegalArgumentException(
          "expectedRecordHash must contain 64 lower-case hexadecimal digits");
    }
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      if (!((character >= '0' && character <= '9') || (character >= 'a' && character <= 'f'))) {
        throw new IllegalArgumentException(
            "expectedRecordHash must contain 64 lower-case hexadecimal digits");
      }
    }
    return value;
  }
}
