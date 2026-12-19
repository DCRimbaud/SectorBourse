// 引擎回调结果枚举，与保存尝试阶段相互独立。
// SUCCEEDED 仅为回调上报，不构成持久化提交声明；MISSING 表示进程结束前未收到任何回调。

package org.sectorbourse.contracts.save;

/** 引擎回调结果与保存尝试阶段相互独立地保留。 */
public enum SaveCallbackOutcomeV1 {
  /** 尚未观察到任何回调。 */
  NOT_REPORTED,

  /** 引擎报告回调成功；这不是持久化提交声明。 */
  SUCCEEDED,

  /** 引擎报告回调失败。 */
  FAILED,

  /** 在进程结束或尝试变得无法分类之前未收到任何回调。 */
  MISSING
}
