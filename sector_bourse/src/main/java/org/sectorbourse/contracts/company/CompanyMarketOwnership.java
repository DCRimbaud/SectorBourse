// 市场所有权分类枚举，标记单个被观测市场归 NPC 派系、玩家所有或所有权未知。
// 不变量：UNKNOWN 不得被消费方当作普通 NPC 市场处理，玩家市场必须从默认 NPC 聚合中排除。

package org.sectorbourse.contracts.company;

/** 附加到单个被观测市场的所有权类。 */
public enum CompanyMarketOwnership {
  /** 该市场由一个 NPC 派系控制。 */
  NPC,

  /** 该市场为玩家所有，并从默认的 NPC 聚合中排除。 */
  PLAYER,

  /** 所有权尚不可知，且不得被视为普通 NPC 市场。 */
  UNKNOWN
}
