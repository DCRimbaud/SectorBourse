// 离线市场 DAG 校验结果状态枚举，仅含 VALID 与 INVALID 两个值。
// VALID 表示完整对象图满足全部 DAG 不变式，INVALID 表示至少违反一条。

package org.sectorbourse.contracts.market.offlinecycle;

/** 一次完整离线市场 DAG 校验的结果状态。 */
public enum OfflineMarketDagStatusV1 {
  /** 完整对象图满足所需的 DAG 契约。 */
  VALID,

  /** 完整对象图违反至少一条 DAG 不变式。 */
  INVALID
}
