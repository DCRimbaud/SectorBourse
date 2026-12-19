// 离线市场测试固件的来源分类枚举。
// 目前仅含 NON_PRODUCTION_OFFLINE，表示不可变且不适用于生产执行的测试夹具。

package org.sectorbourse.contracts.market.offlinecycle;

/** 离线市场测试夹具的来源分类。 */
public enum OfflineFixtureSourceKindV1 {
  /** 不可变的测试夹具，不适用于生产执行。 */
  NON_PRODUCTION_OFFLINE
}
