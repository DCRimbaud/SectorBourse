// 单次引擎保存回调生命周期的显式阶段枚举。
// 无阶段即物理确认：CALLBACK_SUCCEEDED 仅表示引擎报告成功，磁盘结果在下次加载判定前未知；CALLBACK_FAILED、UNKNOWN 与 RECOVERY_REQUIRED
// 均保持写入防火墙关闭。

package org.sectorbourse.contracts.save;

/**
 * 单次引擎保存回调生命周期的显式阶段。
 *
 * <p>无阶段即物理确认。{@link #CALLBACK_SUCCEEDED} 仅记录 Starsector 报告成功；持久状态在下次加载判定前仍未知。
 */
public enum SaveAttemptPhaseV1 {
  /** 尝试已创建，且业务写入在保存回调返回前已冻结。 */
  FROZEN,

  /** 引擎成功回调已报告，但磁盘结果未知。 */
  CALLBACK_SUCCEEDED,

  /** 引擎失败回调已报告，且写入防火墙保持关闭。 */
  CALLBACK_FAILED,

  /** 回调缺失或无法分类，且写入防火墙保持关闭。 */
  UNKNOWN,

  /** 重新加载后，外部磁盘证据选择了采纳、重放或丢弃操作。 */
  ADJUDICATED,

  /** 回滚或磁盘证据不安全，因此写入防火墙保持关闭。 */
  RECOVERY_REQUIRED
}
