// 已提交终止参考价记录的发布状态枚举。
// CERTIFIED 表示记录携带可消费的已认证中位数；DEFERRED 表示结算必须保持递延的不可变证据。

package org.sectorbourse.contracts.settlement;

/** 一条已提交的终止参考价格的发布状态。 */
public enum TerminationPriceStatusV1 {
  /** 该记录携带一个可消费的已认证中位数。 */
  CERTIFIED,

  /** 该记录是不可变的证据，表明结算必须保持递延。 */
  DEFERRED
}
