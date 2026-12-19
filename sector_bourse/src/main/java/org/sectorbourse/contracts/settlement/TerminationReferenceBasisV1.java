// 终止参考价认证源窗口分类，仅两个枚举值。
// OBSERVED_WINDOW 表示全部样本在定价截止日当天或之前认证；POST_CUTOFF_DEFERRED_MEDIAN 表示存在截止后认证样本。

package org.sectorbourse.contracts.settlement;

/** 用于认证终止价格的稳定源窗口分类。 */
public enum TerminationReferenceBasisV1 {
  /** 每个选定样本均在定价截止日当天或之前观测。 */
  OBSERVED_WINDOW,

  /** 至少有一个选定样本在定价截止日之后获得认证。 */
  POST_CUTOFF_DEFERRED_MEDIAN
}
