// 参与者市场输入的质量分类枚举。
// VALID 为正常输入，DEGRADED 为保守降级，INVALID 不允许授权正常执行。

package org.sectorbourse.contracts.market;

/** 参与者市场输入的质量分类。 */
public enum DataQuality {
  /** 完整的正常输入。 */
  VALID,

  /** 保守降级的输入。 */
  DEGRADED,

  /** 无法授权正常执行的无效输入。 */
  INVALID
}
