// 保存尝试边车结算结果的不可变值对象，携带状态、当前记录与诊断代码。
// 不变量：writesAllowed 为真时状态必须是 APPLIED 或 REPLAYED 且存在允许写入的安全记录，否则构造抛出 IllegalArgumentException。

package org.sectorbourse.contracts.persistence;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;

/** 一次显式保存尝试边车结算的不可变结果。 */
public final class SaveAttemptSettlementResultV1 {
  private final SaveAttemptSettlementStatusV1 status;
  private final SaveAttemptRecoveryRecordV1 currentRecord;
  private final String diagnosticCode;
  private final boolean writesAllowed;

  /**
   * 创建一个结算结果。
   *
   * @param status 结果类别
   * @param currentRecord 当前在存储中观察到的可选精确记录
   * @param diagnosticCode 可选的稳定诊断代码
   * @param writesAllowed 观察到的安全记录是否释放业务写入
   * @throws NullPointerException 如果 {@code status} 为 {@code null}
   * @throws IllegalArgumentException 如果未应用的结果声称释放写入
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "SaveAttemptRecoveryRecordV1 is deeply immutable.")
  public SaveAttemptSettlementResultV1(
      SaveAttemptSettlementStatusV1 status,
      SaveAttemptRecoveryRecordV1 currentRecord,
      String diagnosticCode,
      boolean writesAllowed) {
    this.status = Objects.requireNonNull(status, "status");
    this.currentRecord = currentRecord;
    this.diagnosticCode = diagnosticCode;
    this.writesAllowed = writesAllowed;
    boolean applied =
        status == SaveAttemptSettlementStatusV1.APPLIED
            || status == SaveAttemptSettlementStatusV1.REPLAYED;
    if (writesAllowed && (!applied || currentRecord == null || !currentRecord.writesAllowed())) {
      throw new IllegalArgumentException("write release requires an applied safe tombstone record");
    }
  }

  /**
   * 返回结算结果类别。
   *
   * @return 结果状态
   */
  public SaveAttemptSettlementStatusV1 status() {
    return status;
  }

  /**
   * 返回当前在存储中观察到的记录。
   *
   * @return 可选的当前记录
   */
  public Optional<SaveAttemptRecoveryRecordV1> currentRecord() {
    return Optional.ofNullable(currentRecord);
  }

  /**
   * 返回可选的稳定诊断代码。
   *
   * @return 可选的诊断代码
   */
  public Optional<String> diagnosticCode() {
    return Optional.ofNullable(diagnosticCode);
  }

  /**
   * 测试此结算之后业务写入是否被释放。
   *
   * @return 仅当为已应用或重放的安全墓碑时为 {@code true}
   */
  public boolean writesAllowed() {
    return writesAllowed;
  }
}
