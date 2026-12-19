// 公司聚合形式的稳定枚举，属于与游戏无关的 NPC 生命周期内核契约。
// 含按扇区划分的财团、独立市场公司和目录可移植公司三种取值。
// 取值顺序即序列化顺序，新增取值只能追加，不得重命名或删除。

package org.sectorbourse.contracts.company;

/** 供与游戏无关的 NPC 生命周期内核使用的稳定公司聚合形式。 */
public enum CompanyAggregationKindV1 {
  /** 默认的按扇区划分的 NPC 财团或贸易集团。 */
  FACTION_SECTOR_CONSORTIUM,

  /** 从一个符合条件的市场中拆分出的独立建模公司。 */
  INDEPENDENT_MARKET_COMPANY,

  /** 由正式公司目录的可移植编号确定身份的目录公司。 */
  CATALOG_PORTABLE_COMPANY
}
