// 单个指数更新命令的结果状态枚举，区分已应用、幂等重放、键冲突、拒绝、降级保留与证据不可用六种终态。
// 稳定契约：枚举名不得改名或重排，外部系统按名称持久化与对账。

package org.sectorbourse.contracts.index;

/** 单个索引更新命令的结果状态。 */
public enum IndexMutationStatusV1 {
  /** 新的索引状态或事件已发布。 */
  APPLIED,

  /** 相同的幂等命令已经发布过。 */
  REPLAYED,

  /** 命令键被以不同的载荷重复使用。 */
  CONFLICT,

  /** 命令在发布前被拒绝。 */
  REJECTED,

  /** 更新被保留为降级证据，但未发布任何点。 */
  DEGRADED,

  /** 无法形成当前索引证据。 */
  UNAVAILABLE
}
