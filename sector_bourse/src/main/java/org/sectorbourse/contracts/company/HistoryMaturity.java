// NPC 公司历史成熟度枚举，独立于其他生命周期维度跟踪。
// 语义：COLD_START 无可用历史，PARTIAL_HISTORY 为部分有效窗口，MATURE 表示达到配置的成熟窗口。

package org.sectorbourse.contracts.company;

/** 单个 NPC 公司的独立跟踪历史成熟度。 */
public enum HistoryMaturity {
  /** 尚无可用的成熟历史。 */
  COLD_START,

  /** 存在部分有效的历史窗口。 */
  PARTIAL_HISTORY,

  /** 已达到配置的成熟历史窗口。 */
  MATURE
}
