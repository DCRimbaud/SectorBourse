// 成交暂存提交效果的三值可见性分类：明确可见、明确不存在、证据不足无法区分。
// UNKNOWN 时调用方必须按保守路径处理，不得将效果当作可见或不存在。

package org.sectorbourse.contracts.execution.fill;

/** 对不明确的填充提交效果采取保守的可见性分类。 */
public enum FillStagedCommitVisibilityV1 {
  /** 该效果被明确认定为可见。 */
  KNOWN_VISIBLE,

  /** 该效果被明确认定为不存在。 */
  KNOWN_ABSENT,

  /** 现有证据无法区分该效果是可见还是不存在。 */
  UNKNOWN
}
