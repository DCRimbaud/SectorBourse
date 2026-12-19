// 股票风险评估不可用时的稳定原因代码枚举，取值固定为缺标记、标记过期、标记不一致和计算溢出四种。
// 枚举顺序即序列化契约的一部分，新增取值只能追加在末尾。

package org.sectorbourse.contracts.risk;

/** 针对不可用的股票风险评估的稳定原因代码。 */
public enum StockRiskReasonCodeV1 {
  /** 至少一个持仓没有估值标记。 */
  MISSING_MARK,

  /** 至少一个估值标记早于策略允许的时限。 */
  STALE_MARK,

  /** 估值标记证据内部不一致或来自未来。 */
  INCONSISTENT_MARK,

  /** 精确风险计算发生溢出。 */
  OVERFLOW
}
