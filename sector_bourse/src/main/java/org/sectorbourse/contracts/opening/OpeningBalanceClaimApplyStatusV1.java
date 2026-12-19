// 期初余额认领申请的稳定应用状态枚举，作为对外契约的一部分不得增删或改名。
// POSTED、POSTED_ZERO、REPLAYED、RECOVERED 表示成功路径，其余状态表示未产生认领投影。
// RECOVERY_REQUIRED 与 FAILED 区分需要人工恢复与账簿拒绝两种失败语义，调用方据此决定重试策略。

package org.sectorbourse.contracts.opening;

/** 应用一次显式期初余额请求的稳定结果。 */
public enum OpeningBalanceClaimApplyStatusV1 {
  /** 新发布了一条正数认领和一笔账簿事务。 */
  POSTED,

  /** 新发布了一条零认领，且没有账簿过账。 */
  POSTED_ZERO,

  /** 重放了一条完全相同的先前认领，未做任何变更。 */
  REPLAYED,

  /** 从确定性的已提交账簿事务中恢复了一条丢失的认领投影。 */
  RECOVERED,

  /** 冻结的意图在账簿工作之前被显式放弃。 */
  ABANDONED,

  /** 冲突的载荷在账簿变更之前被拒绝。 */
  CONFLICT,

  /** 账簿或认领存储的状态需要一次显式的恢复尝试。 */
  RECOVERY_REQUIRED,

  /** 账簿拒绝了该确定性的期初事务。 */
  FAILED
}
