// 指数成分快照：保存稳定有序的成分、权重和来源证据。
// 重复标的、非正权重总和或来源版本不一致必须拒绝；快照哈希覆盖完整有序集合。
package org.sectorbourse.contracts.index;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

/** 单个指数和游戏日的不可变来源快照。 */
public final class IndexConstituentSnapshotV1 {
  private static final Comparator<IndexConstituentInputV1> INPUT_ORDER =
      Comparator.comparing(IndexConstituentInputV1::companyId);

  private final String indexId;
  private final long gameDay;
  private final boolean complete;
  private final String sourceHash;
  private final List<IndexConstituentInputV1> constituents;
  private final String snapshotHash;

  /**
   * 创建一个来源快照。
   *
   * @param indexId 稳定的指数标识
   * @param gameDay 非负的游戏日
   * @param complete 来源扫描是否完整
   * @param sourceHash 来源证据哈希
   * @param constituents 规范化的公司输入
   * @throws IllegalArgumentException 如果快照标识、日期、哈希或成分 无效
   */
  public IndexConstituentSnapshotV1(
      String indexId,
      long gameDay,
      boolean complete,
      String sourceHash,
      List<IndexConstituentInputV1> constituents) {
    this.indexId = IndexContractText.requireIdentifier(indexId, "indexId", 32);
    if (gameDay < 0L) {
      throw new IllegalArgumentException("snapshot gameDay must be non-negative");
    }
    this.gameDay = gameDay;
    this.complete = complete;
    this.sourceHash = IndexContractText.requireSha256(sourceHash, "sourceHash");
    Objects.requireNonNull(constituents, "constituents");
    List<IndexConstituentInputV1> copied =
        new ArrayList<IndexConstituentInputV1>(constituents.size());
    TreeSet<String> companyIds = new TreeSet<String>();
    TreeSet<String> instrumentIds = new TreeSet<String>();
    for (IndexConstituentInputV1 constituent : constituents) {
      IndexConstituentInputV1 checked = Objects.requireNonNull(constituent, "constituent");
      if (!companyIds.add(checked.companyId())) {
        throw new IllegalArgumentException("snapshot has duplicate company identities");
      }
      if (!instrumentIds.add(checked.instrumentId())) {
        throw new IllegalArgumentException("snapshot has duplicate instrument identities");
      }
      copied.add(checked);
    }
    Collections.sort(copied, INPUT_ORDER);
    this.constituents = Collections.unmodifiableList(copied);
    this.snapshotHash = IndexHashV1.recomputeSnapshotHash(this);
  }

  /**
   * 返回稳定的指数标识。
   *
   * @return 指数标识
   */
  public String indexId() {
    return indexId;
  }

  /**
   * 返回来源游戏日。
   *
   * @return 非负的游戏日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回来源扫描是否完整。
   *
   * @return 完整扫描标志
   */
  public boolean complete() {
    return complete;
  }

  /**
   * 返回来源证据哈希。
   *
   * @return 小写 SHA-256 来源哈希
   */
  public String sourceHash() {
    return sourceHash;
  }

  /**
   * 返回规范化的成分输入。
   *
   * @return 按公司排序的不可变输入
   */
  public List<IndexConstituentInputV1> constituents() {
    return Collections.unmodifiableList(new ArrayList<IndexConstituentInputV1>(constituents));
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
    if (!(other instanceof IndexConstituentSnapshotV1)) {
      return false;
    }
    IndexConstituentSnapshotV1 that = (IndexConstituentSnapshotV1) other;
    return gameDay == that.gameDay
        && complete == that.complete
        && indexId.equals(that.indexId)
        && sourceHash.equals(that.sourceHash)
        && constituents.equals(that.constituents)
        && snapshotHash.equals(that.snapshotHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(indexId, gameDay, complete, sourceHash, constituents, snapshotHash);
  }
}
