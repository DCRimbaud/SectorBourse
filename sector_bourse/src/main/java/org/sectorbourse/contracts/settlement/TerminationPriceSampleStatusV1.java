// 终止价格样本的认证状态枚举，当前仅含 CERTIFIED。
// 样本必须来自已提交且经认证的官方收盘价，其他状态不允许进入价格记录。

package org.sectorbourse.contracts.settlement;

/** 单个收盘价样本的稳定认证状态。 */
public enum TerminationPriceSampleStatusV1 {
  /** 该样本来自已提交的经认证的官方收盘价。 */
  CERTIFIED
}
