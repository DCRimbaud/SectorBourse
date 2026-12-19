// 公司观测扫描完整性状态枚举。
// 失败语义：PARTIAL 仅可用于诊断，不得认证删除或最终转换；ABORTED 不得变更生命周期权威。

package org.sectorbourse.contracts.company;

/** 单个规范化公司观测扫描的完整性状态。 */
public enum CompanyScanStatus {
  /** 枚举和必填字段已成功完成。 */
  COMPLETE,

  /** 该扫描可用于诊断，但无法认证删除或最终转换。 */
  PARTIAL,

  /** 扫描已中止，且不得变更生命周期权威。 */
  ABORTED
}
