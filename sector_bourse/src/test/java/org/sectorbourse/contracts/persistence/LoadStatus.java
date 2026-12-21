// 离线加载选择结果的稳定状态枚举，覆盖从全新创建到终结复活阻断的八种情形。
// NEW/ACTIVE 允许写入；READ_ONLY_PREVIOUS、ORPHAN_READ_ONLY、MIGRATION_REQUIRED_READ_ONLY 为只读降级。
// REVIVAL_BLOCKED 表示终结根与遗留键或保留代冲突；READ_ONLY_BLOCKED 表示所有候选损坏或不受支持。

package org.sectorbourse.contracts.persistence;

/** 稳定的离线加载选择结果。 */
public enum LoadStatus {
  /** 不存在状态证据且首次创建是安全的。 */
  NEW,

  /** 规范根与活动代完全校验通过。 */
  ACTIVE,

  /** 活动代无效，但前一个 manifest 完整且为只读。 */
  READ_ONLY_PREVIOUS,

  /** 规范终结根存在且无冲突的状态证据。 */
  DECOMMISSIONED,

  /** 终结根与遗留键或保留的代冲突。 */
  REVIVAL_BLOCKED,

  /** 根缺失但存在代、恢复或未知 SXB 证据。 */
  ORPHAN_READ_ONLY,

  /** 存在遗留状态但没有规范根。 */
  MIGRATION_REQUIRED_READ_ONLY,

  /** 根或所有可用候选损坏、混杂或不受支持。 */
  READ_ONLY_BLOCKED
}
