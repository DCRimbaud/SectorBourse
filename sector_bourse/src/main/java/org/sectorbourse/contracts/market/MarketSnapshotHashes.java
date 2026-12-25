/*
 * 职责：保存市场快照链使用的创世哨兵常量。
 * 边界：只承载协议常量，不校验哈希、不计算摘要，也不保存权威状态。
 */
package org.sectorbourse.contracts.market;

/** 市场快照哈希链的创世哨兵。 */
public final class MarketSnapshotHashes {
  /** 仅由首个已提交的市场基础数据或最终快照使用的哨兵值。 */
  public static final String GENESIS_SNAPSHOT_HASH =
      "0000000000000000000000000000000000000000000000000000000000000000";

  /** 禁止实例化。 */
  private MarketSnapshotHashes() {}
}
