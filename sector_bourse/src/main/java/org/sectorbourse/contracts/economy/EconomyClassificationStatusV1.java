// 单条观测经分类策略处理后的三种稳定终态。
// CLASSIFIED 表示最高有效优先级上恰有一个语义定义胜出；CONFLICT 表示同级并列，二者互斥且均不隐含回退。

package org.sectorbourse.contracts.economy;

/** 将经济分类策略应用于单条观测的稳定结果。 */
public enum EconomyClassificationStatusV1 {
  /** 在最高有效优先级上恰好有一个语义定义胜出。 */
  CLASSIFIED,

  /** 没有已注册的规则匹配该观测。 */
  UNCLASSIFIED,

  /** 多个不同的语义定义在最高有效优先级上并列。 */
  CONFLICT
}
