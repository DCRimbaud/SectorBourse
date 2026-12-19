// 公司生命周期命令或观察的四种稳定终态：新提交、幂等重放、幂等键冲突、本地校验拒绝。
// 枚举值顺序即契约序，序列化依赖名称而非序号，新增状态只能追加不能改名。

package org.sectorbourse.contracts.company;

/** 单次公司生命周期观察或命令的稳定结果。 */
public enum CompanyLifecycleMutationStatusV1 {
  /** 新的生命周期事件或事件批次已提交。 */
  APPLIED,

  /** 完全相同的幂等载荷已提交过。 */
  REPLAYED,

  /** 幂等键被复用但载荷不同。 */
  CONFLICT,

  /** 本地校验拒绝了该命令，未发布状态。 */
  REJECTED
}
