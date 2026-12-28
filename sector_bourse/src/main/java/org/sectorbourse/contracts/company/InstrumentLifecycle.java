// 金融工具生命周期枚举，独立跟踪活跃、暂停、退市审查与结算状态。
// 不变量：DELIST_PENDING 不得视为可正常交易；SETTLED 结束旧上市代，只有新的完整健康观察才能开启下一代上市。

package org.sectorbourse.contracts.company;

/** 独立跟踪的金融工具生命周期维度。 */
public enum InstrumentLifecycle {
  /** 该金融工具处于活跃状态，或在其他阻碍因素消除后有资格被激活。 */
  ACTIVE,

  /** 该金融工具已被暂停，但尚未进入最终结算路径。 */
  SUSPENDED,

  /** 该金融工具处于退市审查中，不得被视为可正常交易。 */
  DELIST_PENDING,

  /** 该金融工具已完成旧上市代结算；后续只能以新一代身份重新满足上市条件。 */
  SETTLED
}
