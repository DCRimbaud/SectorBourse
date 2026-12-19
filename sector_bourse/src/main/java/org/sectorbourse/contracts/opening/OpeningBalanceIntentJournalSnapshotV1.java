// 开盘余额意图日志快照：按意图身份排序并绑定冻结证据、认领和日志哈希。
// 构造时要求所属开盘依据一致、身份唯一和哈希可重算；解码必须拒绝非规范顺序。
package org.sectorbourse.contracts.opening;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 一个期初余额意图日志的不可变、确定性排序快照。
 *
 * <p>该快照是日志面向持久化的视图。每个意图必须属于同一个 持久化期初基础，且快照哈希绑定完整的有序意图集合。
 */
public final class OpeningBalanceIntentJournalSnapshotV1 {
  private static final Comparator<OpeningBalanceIntentV1> INTENT_ORDER =
      Comparator.comparing(OpeningBalanceIntentV1::intentId);

  private final String openingBasisId;
  private final List<OpeningBalanceIntentV1> intents;
  private final String snapshotHash;

  /**
   * 创建一个经过校验的期初日志快照。
   *
   * @param openingBasisId 持久化期初基础标识
   * @param intents 完整意图集合
   * @throws NullPointerException 如果参数或意图为 {@code null}
   * @throws IllegalArgumentException 如果意图标识重复或使用了其他基础
   */
  public OpeningBalanceIntentJournalSnapshotV1(
      String openingBasisId, List<OpeningBalanceIntentV1> intents) {
    this.openingBasisId =
        OpeningBalanceContractText.requireIdentifier(openingBasisId, "openingBasisId", 128);
    Objects.requireNonNull(intents, "intents");
    List<OpeningBalanceIntentV1> copied = new ArrayList<OpeningBalanceIntentV1>(intents.size());
    Set<String> ids = new HashSet<String>();
    for (OpeningBalanceIntentV1 intent : intents) {
      OpeningBalanceIntentV1 checked = Objects.requireNonNull(intent, "intent");
      if (!this.openingBasisId.equals(checked.request().openingBasisId())) {
        throw new IllegalArgumentException("intent uses another opening basis");
      }
      if (!ids.add(checked.intentId())) {
        throw new IllegalArgumentException("duplicate opening intent identity");
      }
      copied.add(checked);
    }
    Collections.sort(copied, INTENT_ORDER);
    this.intents = Collections.unmodifiableList(copied);
    this.snapshotHash = OpeningBalanceCanonicalHash.journalSnapshot(this);
  }

  /**
   * 返回持久化期初基础标识。
   *
   * @return 期初基础 id
   */
  public String openingBasisId() {
    return openingBasisId;
  }

  /**
   * 返回按确定性意图标识排序的意图。
   *
   * @return 不可变意图列表
   */
  public List<OpeningBalanceIntentV1> intents() {
    return intents;
  }

  /**
   * 返回规范快照哈希。
   *
   * @return 小写 SHA-256 快照哈希
   */
  public String snapshotHash() {
    return snapshotHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof OpeningBalanceIntentJournalSnapshotV1)) {
      return false;
    }
    return snapshotHash.equals(((OpeningBalanceIntentJournalSnapshotV1) other).snapshotHash);
  }

  @Override
  public int hashCode() {
    return snapshotHash.hashCode();
  }
}
