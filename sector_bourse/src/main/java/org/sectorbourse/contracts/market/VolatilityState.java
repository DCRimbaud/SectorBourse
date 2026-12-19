// 随市场基础快照发布的波动率分类枚举，取值为 LOW、NORMAL、HIGH、EXTREME。
// 枚举顺序参与规范编码，新增取值只能追加在末尾。

package org.sectorbourse.contracts.market;

/** 随市场基础快照一起发布的波动率分类。 */
public enum VolatilityState {
  /** 低波动率。 */
  LOW,

  /** 正常波动率。 */
  NORMAL,

  /** 高波动率。 */
  HIGH,

  /** 极端波动率。 */
  EXTREME
}
