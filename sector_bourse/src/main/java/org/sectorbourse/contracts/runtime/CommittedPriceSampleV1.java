/*
 * 职责：表示一个带市场和游戏日/tick 身份的已提交 clean-mark 样本。
 * 输入输出：保存价格、时间身份和可选的模型市场活动量。
 * 边界：活动量只用于图表解释，不包含可成交预算；旧样本缺失活动量时用零表示未知。
 * 不变量：day/tick 与活动量非负，价格为正；对象不可变且不持有市场或 UI 对象。
 */
package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.Price;

/** 图表多周期所需的有时间身份 committed 价格样本。 */
public final class CommittedPriceSampleV1 implements Comparable<CommittedPriceSampleV1> {
  private final long dayId;
  private final long tick;
  private final Price price;
  private final long marketActivityVolumeUnits;

  /**
   * 创建样本。
   *
   * @param dayId 非负市场日
   * @param tick 非负日内 tick
   * @param price 正已提交价格
   */
  public CommittedPriceSampleV1(long dayId, long tick, Price price) {
    this(dayId, tick, price, 0L);
  }

  /**
   * 创建带模型市场活动量的样本。
   *
   * @param dayId 非负市场日
   * @param tick 非负日内 tick
   * @param price 正已提交价格
   * @param marketActivityVolumeUnits 非负模型活动量；旧数据可用零表示未知
   */
  public CommittedPriceSampleV1(
      long dayId, long tick, Price price, long marketActivityVolumeUnits) {
    if (dayId < 0L || tick < 0L) {
      throw new IllegalArgumentException("dayId and tick must be non-negative");
    }
    if (marketActivityVolumeUnits < 0L) {
      throw new IllegalArgumentException("marketActivityVolumeUnits must be non-negative");
    }
    this.dayId = dayId;
    this.tick = tick;
    this.price = Objects.requireNonNull(price, "price");
    this.marketActivityVolumeUnits = marketActivityVolumeUnits;
  }

  /**
   * 从同一已提交市场状态创建图表样本。
   *
   * @param market 已提交市场状态
   * @return 带时间身份、价格与模型活动量的不可变样本
   */
  public static CommittedPriceSampleV1 fromMarketState(FillStagedCommitMarketStateV1 market) {
    Objects.requireNonNull(market, "market");
    return new CommittedPriceSampleV1(
        market.snapshot().dayId(),
        market.snapshot().tick(),
        market.snapshot().cleanMark(),
        MarketActivityProjectionV1.estimateTick(market));
  }

  /** 返回市场日。 */
  public long dayId() {
    return dayId;
  }

  /** 返回日内 tick。 */
  public long tick() {
    return tick;
  }

  /** 返回已提交价格。 */
  public Price price() {
    return price;
  }

  /** 返回模型市场活动量；零表示旧样本或来源不可用。 */
  public long marketActivityVolumeUnits() {
    return marketActivityVolumeUnits;
  }

  @Override
  public int compareTo(CommittedPriceSampleV1 other) {
    Objects.requireNonNull(other, "other");
    int dayComparison = Long.compare(dayId, other.dayId);
    return dayComparison != 0 ? dayComparison : Long.compare(tick, other.tick);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CommittedPriceSampleV1)) {
      return false;
    }
    CommittedPriceSampleV1 that = (CommittedPriceSampleV1) other;
    return dayId == that.dayId
        && tick == that.tick
        && price.equals(that.price)
        && marketActivityVolumeUnits == that.marketActivityVolumeUnits;
  }

  @Override
  public int hashCode() {
    return Objects.hash(dayId, tick, price, marketActivityVolumeUnits);
  }
}
