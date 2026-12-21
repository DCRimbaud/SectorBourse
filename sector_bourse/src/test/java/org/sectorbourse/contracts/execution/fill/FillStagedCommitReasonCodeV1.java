// 分阶段成交拒绝的稳定、机器可读原因码枚举。
// 覆盖上下文无效、零成交、代次/哈希/标识不匹配、数量/价格/预算守恒不符、影响状态不一致、账本暂存拒绝与令牌过期、归属与日志冲突、组件过期、注入失败、清理失败、需恢复及内部不变量失败。
// 值须保持向后兼容，不得重命名或重排语义。

package org.sectorbourse.contracts.execution.fill;

/** 用于分阶段成交拒绝的稳定、机器可读的原因。 */
public enum FillStagedCommitReasonCodeV1 {
  /** 必需的上下文字段或组件无效。 */
  INVALID_CONTEXT,

  /** 提议的成交数量为零。 */
  ZERO_FILL,

  /** 上下文、对象或账本使用了不同的代际。 */
  GENERATION_MISMATCH,

  /** 存储或引用的哈希无法一致地重新计算。 */
  HASH_MISMATCH,

  /** 合约、tick、日期或快照的标识不一致。 */
  IDENTITY_MISMATCH,

  /** 实际成交数量与提议或手数/预算约束不符。 */
  FILL_QUANTITY_MISMATCH,

  /** 实际成交价格与提议不符。 */
  FILL_PRICE_MISMATCH,

  /** 成交超出或未精确推进 tick 或当日预算。 */
  BUDGET_CONSERVATION_MISMATCH,

  /** 所请求的 ImpactState 或其派生投影不一致。 */
  IMPACT_MISMATCH,

  /** 账本暂存拒绝了所提供的交易。 */
  LEDGER_PREPARE_REJECTED,

  /** 已准备的账本令牌在最终发布前变得过期或未知。 */
  LEDGER_TOKEN_STALE,

  /** 归因标识或载荷与已有的暂存记录冲突。 */
  ATTRIBUTION_CONFLICT,

  /** 日志标识或载荷与已提交的成交冲突。 */
  JOURNAL_CONFLICT,

  /** 暂存的组件候选在发布前变得过期。 */
  STALE_COMPONENT,

  /** 在最终发布边界之前注入了普通故障。 */
  INJECTED_FAILURE,

  /** 普通失败后无法清理私有候选。 */
  CLEANUP_FAILED,

  /** 发布步骤失败，而另一个所有者可能已经可见。 */
  RECOVERY_REQUIRED,

  /** 最终阶段的不变量校验失败。 */
  INTERNAL_INVARIANT_FAILURE
}
