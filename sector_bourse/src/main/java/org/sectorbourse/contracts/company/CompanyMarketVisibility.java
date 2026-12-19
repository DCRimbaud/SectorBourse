// 市场可见性与叙事分类枚举，控制市场是否进入正常 NPC 聚合。
// 不变量：HIDDEN 仅用于诊断，TEMPORARY 不得创建永久 NPC 公司，STORY 不得进入默认 NPC 宇宙。

package org.sectorbourse.contracts.company;

/** 附加到单个被观测市场的可见性与叙事类。 */
public enum CompanyMarketVisibility {
  /** 当其他门控通过时，该市场可见并有资格参与正常的 NPC 聚合。 */
  VISIBLE,

  /** 该市场隐藏，仅保留用于诊断。 */
  HIDDEN,

  /** 该市场是临时的，其自身不得创建永久的 NPC 公司。 */
  TEMPORARY,

  /** 该市场仅用于剧情，不得进入默认 NPC 宇宙。 */
  STORY
}
