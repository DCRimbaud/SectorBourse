// 不可变的已提交官方收盘价历史，样本按比赛日和快照标识排序。
// 构造时校验截止点非负、样本标的一致且不晚于截止日，并拒绝重复比赛日。
// 历史哈希绑定标的、截止点、完整性状态与各来源快照；非完整状态是结构化延迟证据，不得用当前报价修复。

package org.sectorbourse.contracts.settlement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 从已提交的官方收盘价读取的不可变结构化历史。
 *
 * <p>样本按比赛日和快照标识排序。历史哈希绑定金融工具、 请求的截止点、完整性状态以及每个已提交的来源快照。非完整状态 是结构化延迟的证据，不得用当前报价修复。
 */
public final class CommittedClosingPriceHistoryV1 {
  private static final Comparator<CommittedClosingPriceSnapshotV1> SNAPSHOT_ORDER =
      new Comparator<CommittedClosingPriceSnapshotV1>() {
        @Override
        public int compare(
            CommittedClosingPriceSnapshotV1 left, CommittedClosingPriceSnapshotV1 right) {
          int dayComparison = Long.compare(left.gameDay(), right.gameDay());
          return dayComparison != 0
              ? dayComparison
              : left.snapshotId().compareTo(right.snapshotId());
        }
      };

  private final String instrumentId;
  private final long throughGameDay;
  private final CommittedClosingPriceHistoryStatusV1 status;
  private final List<CommittedClosingPriceSnapshotV1> samples;
  private final String historyHash;

  /**
   * 创建一条不可变的已提交收盘价历史。
   *
   * @param instrumentId 绑定的股票金融工具标识
   * @param throughGameDay 非负的包含边界历史截止点
   * @param status 结构化完整性状态
   * @param samples 已提交的官方收盘快照
   * @throws NullPointerException 如果必需参数或样本为 {@code null}
   * @throws IllegalArgumentException 如果截止点为负或样本属于其他对象
   */
  public CommittedClosingPriceHistoryV1(
      String instrumentId,
      long throughGameDay,
      CommittedClosingPriceHistoryStatusV1 status,
      List<CommittedClosingPriceSnapshotV1> samples) {
    this.instrumentId = SettlementText.requireIdentifier(instrumentId, "instrumentId", 128);
    if (throughGameDay < 0L) {
      throw new IllegalArgumentException("throughGameDay must be non-negative");
    }
    this.throughGameDay = throughGameDay;
    this.status = Objects.requireNonNull(status, "status");
    Objects.requireNonNull(samples, "samples");
    List<CommittedClosingPriceSnapshotV1> copied =
        new ArrayList<CommittedClosingPriceSnapshotV1>(samples.size());
    for (CommittedClosingPriceSnapshotV1 sample : samples) {
      CommittedClosingPriceSnapshotV1 checked = Objects.requireNonNull(sample, "sample");
      if (!instrumentId.equals(checked.instrumentId())) {
        throw new IllegalArgumentException("history sample instrument does not close");
      }
      if (checked.gameDay() > throughGameDay) {
        throw new IllegalArgumentException("history sample is after the requested cutoff");
      }
      copied.add(checked);
    }
    Collections.sort(copied, SNAPSHOT_ORDER);
    for (int index = 1; index < copied.size(); index++) {
      if (copied.get(index - 1).gameDay() == copied.get(index).gameDay()) {
        throw new IllegalArgumentException("history contains duplicate game days");
      }
    }
    this.samples = Collections.unmodifiableList(copied);
    this.historyHash = SettlementHashV1.recomputeClosingPriceHistoryHash(this);
  }

  /**
   * 返回绑定的金融工具标识。
   *
   * @return 可见ASCII的金融工具id
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回包含边界的历史截止点。
   *
   * @return 非负的比赛日
   */
  public long throughGameDay() {
    return throughGameDay;
  }

  /**
   * 返回结构化完整性状态。
   *
   * @return 历史状态
   */
  public CommittedClosingPriceHistoryStatusV1 status() {
    return status;
  }

  /**
   * 返回按比赛日和快照标识排序的不可变样本。
   *
   * @return 已排序的已提交收盘样本
   */
  public List<CommittedClosingPriceSnapshotV1> samples() {
    return Collections.unmodifiableList(new ArrayList<CommittedClosingPriceSnapshotV1>(samples));
  }

  /**
   * 返回规范的历史哈希。
   *
   * @return 小写SHA-256哈希
   */
  public String historyHash() {
    return historyHash;
  }
}
