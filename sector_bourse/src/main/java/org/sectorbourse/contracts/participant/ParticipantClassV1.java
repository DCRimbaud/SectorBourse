// 聚合参与者的三个稳定策略类别：零售、机构、派系战略基金。
// 枚举顺序即规范排序，覆盖列表必须按此顺序去重排列，不得插入新值或调整顺序。

package org.sectorbourse.contracts.participant;

/** 稳定的聚合参与者策略类。 */
public enum ParticipantClassV1 {
  /** 聚合的零售活动。 */
  RETAIL,

  /** 聚合的机构活动。 */
  INSTITUTION,

  /** 聚合的派系战略基金活动。 */
  FACTION_FUND
}
