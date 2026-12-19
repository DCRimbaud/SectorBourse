/*
 * 文件职责：承载保存尝试结算所需的当前 root 与 sidecar 控制证据。
 * 边界：只包含持久化控制对象，不包含业务 generation 文本、运行时快照或账户状态。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.contracts.persistence;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;

/** 保存回调结算使用的最小不可变控制状态。 */
public final class SaveAttemptControlStateV1 {
  private final RootEnvelope root;
  private final SaveAttemptRecoveryRecordV1 record;

  /**
   * 创建一个已校验的保存控制状态。
   *
   * @param root 当前 root 信封
   * @param record 当前 save-attempt 恢复记录
   * @throws NullPointerException 任一参数为 {@code null} 时抛出
   */
  public SaveAttemptControlStateV1(RootEnvelope root, SaveAttemptRecoveryRecordV1 record) {
    this.root = Objects.requireNonNull(root, "root");
    this.record = Objects.requireNonNull(record, "record");
  }

  /** 返回当前 root 信封。 */
  @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "RootEnvelope 是不可变值对象。")
  public RootEnvelope root() {
    return root;
  }

  /** 返回当前 save-attempt 恢复记录。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "SaveAttemptRecoveryRecordV1 是深度不可变值对象。")
  public SaveAttemptRecoveryRecordV1 record() {
    return record;
  }
}
