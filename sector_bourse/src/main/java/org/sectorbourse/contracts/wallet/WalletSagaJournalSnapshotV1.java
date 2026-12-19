// 钱包 Saga 日志快照：按钱包意图身份排序并重算规范哈希。
// 重复身份、未闭合状态或非规范编码必须拒绝；解码结果用于恢复而不是重新执行副作用。
package org.sectorbourse.contracts.wallet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** 不可变、按规范顺序排序的钱包-saga 意图快照。 */
public final class WalletSagaJournalSnapshotV1 {
  /** 单个快照中可接受的最大意图数量。 */
  public static final int MAX_INTENTS = 256;

  /** 按钱包意图标识排序的意图。 */
  private final List<WalletIntent> intents;

  /** 对排序后意图列表计算的规范哈希。 */
  private final String snapshotHash;

  /**
   * 创建一个去重后的钱包日志快照。
   *
   * @param intents 要复制的钱包意图
   * @throws NullPointerException 如果列表或某个元素为 {@code null}
   * @throws IllegalArgumentException 如果提供了重复标识或过多意图
   */
  public WalletSagaJournalSnapshotV1(List<WalletIntent> intents) {
    Objects.requireNonNull(intents, "intents");
    if (intents.size() > MAX_INTENTS) {
      throw new IllegalArgumentException("wallet journal has too many intents");
    }
    Map<String, WalletIntent> sorted = new TreeMap<String, WalletIntent>();
    for (WalletIntent intent : intents) {
      WalletIntent required = Objects.requireNonNull(intent, "walletIntent");
      if (sorted.put(required.walletIntentId(), required) != null) {
        throw new IllegalArgumentException("duplicate wallet intent identity");
      }
    }
    this.intents = Collections.unmodifiableList(new ArrayList<WalletIntent>(sorted.values()));
    this.snapshotHash = WalletSagaJournalCanonicalHash.snapshot(this);
  }

  /**
   * 返回不可变的规范意图列表。
   *
   * @return 按钱包意图标识排序的意图
   */
  public List<WalletIntent> intents() {
    return intents;
  }

  /**
   * 返回规范快照哈希。
   *
   * @return 不带前缀的小写 SHA-256 哈希
   */
  public String snapshotHash() {
    return snapshotHash;
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || (other instanceof WalletSagaJournalSnapshotV1
            && snapshotHash.equals(((WalletSagaJournalSnapshotV1) other).snapshotHash));
  }

  @Override
  public int hashCode() {
    return snapshotHash.hashCode();
  }
}
