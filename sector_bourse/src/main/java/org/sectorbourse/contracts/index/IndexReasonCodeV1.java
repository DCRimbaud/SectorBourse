// 指数发布、降级与拒绝的稳定原因码枚举，覆盖层级更新、再平衡、证据缺失或过期、公司状态不匹配、除数与溢出等场景。
// 稳定契约：枚举名作为持久化与跨系统诊断依据，禁止改名、删除或重排；新增原因只能追加。

package org.sectorbourse.contracts.index;

/** 用于索引发布、降级和拒绝的稳定原因。 */
public enum IndexReasonCodeV1 {
  /** 新层级已发布。 */
  LEVEL_UPDATED,

  /** 成分集合或自由流通量输入因显式再平衡而发生变化。 */
  CONSTITUENTS_REBALANCED,

  /** 由于没有剩余的合格成分，索引已被暂停。 */
  NO_ELIGIBLE_CONSTITUENTS,

  /** 在未进行显式再平衡的情况下观察到成分变更。 */
  REBALANCE_REQUIRED,

  /** 源快照不完整或不可用。 */
  SOURCE_UNAVAILABLE,

  /** 所需的已提交标记不可用。 */
  MISSING_MARK,

  /** 标记未精确绑定到已提交的时钟。 */
  CLOCK_MISMATCH,

  /** 标记或时钟已过期。 */
  STALE_EVIDENCE,

  /** 源不认识该成分公司。 */
  UNKNOWN_COMPANY,

  /** 源公司字段与已提交的公司生命周期状态不匹配。 */
  COMPANY_STATE_MISMATCH,

  /** 自由流通量对索引计算无效。 */
  INVALID_FREE_FLOAT,

  /** 合格标记覆盖不足以支持所请求的时点或结构性再平衡。 */
  INSUFFICIENT_COVERAGE,

  /** 读取一个已提交标记时因适配器或运行时故障而失败。 */
  MARK_READ_FAILED,

  /** 计算出的除数为零或无效。 */
  DIVISOR_ZERO,

  /** 受检的索引计算发生溢出。 */
  OVERFLOW,

  /** 索引尚未完成其显式恢复窗口。 */
  RECOVERY_WINDOW,

  /** 命令或策略无效。 */
  INVALID_COMMAND,

  /** 策略标识与已提交的索引状态不匹配。 */
  POLICY_MISMATCH
}
