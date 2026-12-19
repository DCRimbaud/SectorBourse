// 单个指数的显式发布状态枚举：活跃、降级、过期、暂停与永久停止。
// 不变量：DEGRADED 与 SUSPENDED 状态下不得发布新点位；STOPPED 需显式重启策略方可恢复。

package org.sectorbourse.contracts.index;

/** 单个指数的显式发布状态。 */
public enum IndexStatus {
  /** 该指数处于最新且已完全验证的级别。 */
  ACTIVE,

  /** 输入证据不完整或无效，因此不得发布新点位。 */
  DEGRADED,

  /** 保留最后一个点位，但当前输入已过期。 */
  STALE,

  /** 没有可用的合格成分集合，该指数已暂停。 */
  SUSPENDED,

  /** 该指数已永久停止，需要明确的重启策略。 */
  STOPPED
}
