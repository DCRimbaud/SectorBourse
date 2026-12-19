// 不可变的已提交官方收盘价观测记录，仅用于历史终止价格计算。
// 校验标识长度、比赛日/tick/状态版本非负及来源哈希为小写SHA-256。
// 不是当前可执行报价，不能由最后一条tick或盘中标记合成；equals/hashCode基于全部字段。

package org.sectorbourse.contracts.settlement;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;

/**
 * 不可变的已提交官方收盘价观测记录。
 *
 * <p>该对象仅适用于历史终止价格计算。它不是当前 可执行报价，也不能由最后一条 tick 或盘中标记合成。
 */
public final class CommittedClosingPriceSnapshotV1 {
  private final String snapshotId;
  private final String instrumentId;
  private final long gameDay;
  private final Price officialClose;
  private final long committedTick;
  private final long stateVersion;
  private final String sourceHash;
  private final boolean certified;

  /**
   * 创建一个已提交的官方收盘价快照。
   *
   * @param snapshotId 稳定的已提交快照标识
   * @param instrumentId 绑定的股票标的标识
   * @param gameDay 非负的官方收盘比赛日
   * @param officialClose 官方收盘值
   * @param committedTick 非负的来源市场 tick
   * @param stateVersion 非负的已提交来源状态版本
   * @param sourceHash 小写 SHA-256 来源证据哈希
   * @param certified 该收盘价是否已认证可用于终止定价
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识、日期、版本或哈希无效
   */
  public CommittedClosingPriceSnapshotV1(
      String snapshotId,
      String instrumentId,
      long gameDay,
      Price officialClose,
      long committedTick,
      long stateVersion,
      String sourceHash,
      boolean certified) {
    this.snapshotId = SettlementText.requireIdentifier(snapshotId, "snapshotId", 160);
    this.instrumentId = SettlementText.requireIdentifier(instrumentId, "instrumentId", 128);
    if (gameDay < 0L || committedTick < 0L || stateVersion < 0L) {
      throw new IllegalArgumentException("closing snapshot time or version is negative");
    }
    this.gameDay = gameDay;
    this.officialClose = Objects.requireNonNull(officialClose, "officialClose");
    this.committedTick = committedTick;
    this.stateVersion = stateVersion;
    this.sourceHash = SettlementText.requireSha256(sourceHash, "sourceHash");
    this.certified = certified;
  }

  /**
   * 返回已提交的快照标识。
   *
   * @return 可见 ASCII 快照 id
   */
  public String snapshotId() {
    return snapshotId;
  }

  /**
   * 返回绑定的标的标识。
   *
   * @return 可见 ASCII 标的 id
   */
  public String instrumentId() {
    return instrumentId;
  }

  /**
   * 返回官方收盘比赛日。
   *
   * @return 非负比赛日
   */
  public long gameDay() {
    return gameDay;
  }

  /**
   * 返回官方收盘价。
   *
   * @return 正的官方收盘价
   */
  public Price officialClose() {
    return officialClose;
  }

  /**
   * 返回来源市场 tick。
   *
   * @return 非负的已提交 tick
   */
  public long committedTick() {
    return committedTick;
  }

  /**
   * 返回已提交的来源状态版本。
   *
   * @return 非负状态版本
   */
  public long stateVersion() {
    return stateVersion;
  }

  /**
   * 返回规范化的来源证据哈希。
   *
   * @return 小写 SHA-256 来源哈希
   */
  public String sourceHash() {
    return sourceHash;
  }

  /**
   * 返回该收盘价是否已认证可用于定价。
   *
   * @return 认证标志
   */
  public boolean certified() {
    return certified;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CommittedClosingPriceSnapshotV1)) {
      return false;
    }
    CommittedClosingPriceSnapshotV1 that = (CommittedClosingPriceSnapshotV1) other;
    return gameDay == that.gameDay
        && committedTick == that.committedTick
        && stateVersion == that.stateVersion
        && certified == that.certified
        && snapshotId.equals(that.snapshotId)
        && instrumentId.equals(that.instrumentId)
        && officialClose.equals(that.officialClose)
        && sourceHash.equals(that.sourceHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        snapshotId,
        instrumentId,
        gameDay,
        officialClose,
        committedTick,
        stateVersion,
        sourceHash,
        certified);
  }
}
