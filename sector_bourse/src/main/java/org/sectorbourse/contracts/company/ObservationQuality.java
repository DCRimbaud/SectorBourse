// 最近一次已提交公司观测的质量分级，与存在性和所有权维度独立评估。
// 不变量：INVALID 表示必填字段或哈希无效，观测不得进入正常宇宙；STALE 由配置的新鲜度窗口判定。

package org.sectorbourse.contracts.company;

/** 独立跟踪的最近一次已提交公司观测的质量。 */
public enum ObservationQuality {
  /** 必填字段可读且已配置的覆盖范围充足。 */
  VALID,

  /** 观测仍可使用，但未知或不完整的内容会降低置信度。 */
  DEGRADED,

  /** 最近一次已提交的观测早于配置的新鲜度窗口。 */
  STALE,

  /** 必填字段或哈希无效，因此观测无法进入正常宇宙。 */
  INVALID
}
