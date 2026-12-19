/*
 * 职责：定义单个交易标的当前生效的熔断模式。
 * 边界：模式只描述当前权威状态，不代表历史触发次数，也不替代订单执行侧门禁。
 */
package org.sectorbourse.contracts.risk;

/** 单个交易标的当前生效的熔断模式。 */
public enum CircuitBreakerModeV1 {
  /** 风险价可正常用于新开仓。 */
  NORMAL,

  /** 异常 tick 造成的短时报价暂停。 */
  PAUSED,

  /** 当前游戏日只允许限价新开仓和降低风险。 */
  DAILY_LIMIT_ONLY,

  /** 三日窗口触发的多日冷却，只允许限价新开仓和降低风险。 */
  MULTI_DAY_COOLDOWN
}
