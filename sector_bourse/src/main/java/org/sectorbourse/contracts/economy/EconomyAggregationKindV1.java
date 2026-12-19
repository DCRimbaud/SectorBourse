// 语义分类层发出的聚合范围枚举，仅两种保守模式。
// 不变量：FACTION_SECTOR 要求稳定语义行业标识；FACTION_UNCLASSIFIED_INDUSTRY 按原始行业身份聚合，不做行业合并。

package org.sectorbourse.contracts.economy;

/** 由语义分类层发出的稳定聚合范围。 */
public enum EconomyAggregationKindV1 {
  /** 跨市场的默认派系与语义板块聚合。 */
  FACTION_SECTOR,

  /** 未分类时按派系与原始行业身份进行的保守聚合。 */
  FACTION_UNCLASSIFIED_INDUSTRY
}
