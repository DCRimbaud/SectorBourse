// 终止价格评估与持久化的稳定原因代码枚举。
// 覆盖认证成功、请求非法、历史缺失/不完整/有缺口/过旧、样本不足或过旧、
// 候选冲突与哈希校验失败；代码值对外稳定，不得重命名或复用。

package org.sectorbourse.contracts.settlement;

/** 用于终止价格评估与持久化的稳定原因。 */
public enum TerminationPriceReasonCodeV1 {
  /** 所选窗口产生了一个经认证的参考价格。 */
  CERTIFIED,

  /** 策略或请求违反了契约不变量。 */
  INVALID_REQUEST,

  /** 已提交的收盘价历史源无法提供有效结果。 */
  HISTORY_UNAVAILABLE,

  /** 历史不完整。 */
  HISTORY_PARTIAL,

  /** 历史中存在缺口。 */
  HISTORY_GAPPED,

  /** 最新的经认证样本过旧。 */
  HISTORY_STALE,

  /** 可用的经认证样本数量少于最小数量。 */
  SAMPLE_INSUFFICIENT,

  /** 最新选定的样本超过了新鲜度围栏。 */
  SAMPLE_STALE,

  /** 完全相同的候选记录已以不同证据存储。 */
  CONFLICT,

  /** 某条持久化记录未通过规范哈希校验。 */
  HASH_MISMATCH
}
