// 终止执行计划作用域种类的稳定枚举，用于计划与标的的绑定分类。
// 当前仅含 INSTRUMENT，表示计划适用于单个股票标的；新增种类需保持序列化兼容。

package org.sectorbourse.contracts.settlement;

/** 单个终止执行计划的稳定作用域种类。 */
public enum TerminationPlanScopeKindV1 {
  /** 该计划适用于一个股票标的。 */
  INSTRUMENT
}
