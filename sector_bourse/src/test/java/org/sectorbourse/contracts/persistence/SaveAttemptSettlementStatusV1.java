// 保存尝试边车结算的结果类别枚举，覆盖已应用、重放、冲突、无记录、校验拒绝、存储失败与写入锁定。
// 边界：仅 APPLIED 与 REPLAYED 表示安全记录已生效并释放业务写入，其余状态写入保持锁定。

package org.sectorbourse.contracts.persistence;

/** 单次显式保存尝试 sidecar 结算的结果类别。 */
public enum SaveAttemptSettlementStatusV1 {
  /** 所请求的下一条记录已持久化并精确读回。 */
  APPLIED,

  /** 所请求的下一条记录此前已精确持久化。 */
  REPLAYED,

  /** 预期的记录版本或哈希不再与存储匹配。 */
  CAS_CONFLICT,

  /** 不存在保存尝试 sidecar。 */
  NO_RECORD,

  /** 所请求的转换或其根关系无效。 */
  VALIDATION_REJECTED,

  /** sidecar 写入或读回失败，旧记录已被恢复。 */
  STORAGE_FAILED,

  /** sidecar 状态未知，在重新加载之前写入保持锁定。 */
  WRITE_LOCKED
}
