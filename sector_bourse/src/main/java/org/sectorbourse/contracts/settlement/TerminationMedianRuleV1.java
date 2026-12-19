// 认证闭包样本的中位数选取规则枚举：LOWER_CENTER 偶数样本取两中间值较小者，AVERAGE_CENTER 取两者平均。
// 规则一经选定须在样本窗口内保持一致，否则认证结果不可比。

package org.sectorbourse.contracts.settlement;

/** 用于认证闭包样本的稳定中位数选取规则。 */
public enum TerminationMedianRuleV1 {
  /** 当样本数量为偶数时，选取两个中间值中较小的一个。 */
  LOWER_CENTER,

  /** 当样本数量为偶数时，对两个中间值取平均。 */
  AVERAGE_CENTER
}
