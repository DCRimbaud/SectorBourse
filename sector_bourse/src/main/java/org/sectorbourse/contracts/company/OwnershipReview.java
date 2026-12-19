// 所有权评审生命周期维度，独立于市场存在性与观测质量跟踪。
// 不变量：REVIEW 表示高风险所有权变更被冻结等待解决，只有显式生命周期事件才能推进到 RESOLVED。

package org.sectorbourse.contracts.company;

/** 独立跟踪的所有权评审维度。 */
public enum OwnershipReview {
  /** 没有处于活动状态的所有权评审。 */
  NONE,

  /** 所有权已变更，高风险变更被冻结，等待解决。 */
  REVIEW,

  /** 通过显式生命周期事件完成了一个稳定的所有权评审窗口。 */
  RESOLVED
}
