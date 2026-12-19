// 离线保存尝试的显式阶段与终态枚举，覆盖从组装、暂存、根写入到验证/失败/回滚的完整生命周期。
// 关键语义：仅 CONFIRMED 表示完整回读验证通过；FAILED_BEFORE_ROOT 保留旧根，WRITE_LOCKED_UNTIL_RELOAD
// 表示回读不稳定、重新加载前禁止再次写入。

package org.sectorbourse.contracts.persistence;

/**
 * 显式的离线保存尝试阶段与终态结果。
 *
 * <p>写屏障在候选验证和未决结果期间保持持有。只有 完整的回读与验证才能产生 {@link #CONFIRMED}。
 */
public enum SaveAttemptPhase {
  /** 没有活动的保存尝试。 */
  IDLE,

  /** 不可变的 generation 文本已组装完成。 */
  GENERATION_BUILT,

  /** 候选领域键已暂存。 */
  DOMAIN_KEYS_STAGED,

  /** 可选的恢复已暂存或被有意省略。 */
  RECOVERY_STAGED_OPTIONAL,

  /** 尚未尝试根写入。 */
  ROOT_WRITE_NOT_ATTEMPTED,

  /** 已尝试根写入。 */
  ROOT_WRITE_ATTEMPTED,

  /** 存储报告了肯定的候选信号，但未经确认。 */
  CANDIDATE_REPORTED,

  /** 正在验证稳定的根回读。 */
  VERIFYING_CANDIDATE_ROOT,

  /** 候选根及所有必需证据均已验证通过。 */
  CONFIRMED,

  /** 在根写入开始之前发生失败；旧根被保留。 */
  FAILED_BEFORE_ROOT,

  /** 已尝试根写入，且稳定回读选择了旧根。 */
  FAILED_AFTER_ROOT,

  /** 没有回读时无法对根写入结果进行分类。 */
  UNKNOWN,

  /** 在稳定的旧根回滚之后，候选运行时引用已被丢弃。 */
  ROLLED_BACK,

  /** 由于加载选择了只读状态，保存被有意跳过。 */
  SAVE_SKIPPED_READ_ONLY,

  /** 回读不稳定或混合，因此在重新加载之前不允许第二次写入。 */
  WRITE_LOCKED_UNTIL_RELOAD
}
