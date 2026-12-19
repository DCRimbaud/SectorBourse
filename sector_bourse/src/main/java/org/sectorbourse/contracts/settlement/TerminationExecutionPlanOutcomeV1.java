// 终止计划签发请求的稳定结果枚举。
// CREATED 为新建不可变计划，EXISTING 为返回与之前完全相同的计划，CONFLICT 表示计划标识被复用但载荷不同，REJECTED 表示创建前失败。

package org.sectorbourse.contracts.settlement;

/** 一次终止计划签发请求的稳定结果。 */
public enum TerminationExecutionPlanOutcomeV1 {
  /** 创建了一个新的不可变计划。 */
  CREATED,

  /** 返回了一个与之前完全相同的已创建计划。 */
  EXISTING,

  /** 计划标识被复用但载荷不同。 */
  CONFLICT,

  /** 请求在计划创建之前失败。 */
  REJECTED
}
