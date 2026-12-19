// 保存尝试协调器单次操作的稳定状态枚举。
// 覆盖启动、重放、回调上报与升级、裁定、冲突及需恢复七种结果；CONFLICT 可省略当前尝试，RECOVERY_REQUIRED 必须冻结写入。

package org.sectorbourse.contracts.save;

/** 单次保存尝试协调器操作的稳定状态。 */
public enum SaveAttemptResultStatusV1 {
  /** 已创建一个新的冻结尝试。 */
  STARTED,

  /** 所请求的操作是一次完全相同的重放。 */
  REPLAYED,

  /** 已记录一个成功或失败回调。 */
  CALLBACK_REPORTED,

  /** 后续的失败回调升级了先前的成功回调，同时保持 fail-closed。 */
  CALLBACK_ESCALATED,

  /** 外部证据产生了下一次加载的裁定决定。 */
  ADJUDICATED,

  /** 请求与不可变的尝试或证据标识冲突。 */
  CONFLICT,

  /** 回滚或不安全的磁盘证据需要显式恢复。 */
  RECOVERY_REQUIRED
}
