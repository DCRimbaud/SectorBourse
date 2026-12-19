// 未成交剩余数量的显式处理动作枚举：CANCEL_REMAINDER、REMAIN_ACTIVE、EXPIRE、WAIT。
// WAIT 表示等待且不消耗数量也不产生成交；各动作与投影原因代码存在固定配对约束。

package org.sectorbourse.contracts.execution;

/** 对未成交订单剩余部分的显式处理。 */
public enum RemainderAction {
  /** 部分成交后取消剩余部分。 */
  CANCEL_REMAINDER,

  /** 保留剩余部分以便在后续 tick 处理。 */
  REMAIN_ACTIVE,

  /** 在有效期结束时使剩余部分过期。 */
  EXPIRE,

  /** 等待，不消耗数量也不产生成交。 */
  WAIT
}
