// 行业来源类型的稳定枚举，用于默认可交易公司资格判定。
// UNKNOWN 与 OTHER 必须按保守路径处理，不得默认视为经营性行业。

package org.sectorbourse.contracts.economy;

/** 保留的稳定来源类型，用于默认可交易公司资格判定。 */
public enum EconomyIndustryKindV1 {
  /** 生产性或商业行业实例。 */
  INDUSTRY,

  /** 附加于市场的非经营性结构。 */
  STRUCTURE,

  /** 需要保守处理的另一种公共行业 API 类型。 */
  OTHER,

  /** 无法安全地确定来源类型。 */
  UNKNOWN
}
