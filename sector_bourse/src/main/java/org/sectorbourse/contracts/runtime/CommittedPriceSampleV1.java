/* 职责：承载 Rust 已校验的 committed 价格样本，并委托 Rust 执行规范时间顺序比较。 */
package org.sectorbourse.contracts.runtime;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;

/** 图表多周期所需的有时间身份 committed 价格样本。 */
public final class CommittedPriceSampleV1 implements Comparable<CommittedPriceSampleV1> {
  private final long dayId;
  private final long tick;
  private final Price price;
  private final long marketActivityVolumeUnits;
  private final long sessionHighRaw;
  private final long sessionLowRaw;

  /**
   * 创建样本。
   *
   * @param dayId 非负市场日
   * @param tick 非负日内 tick
   * @param price 正已提交价格
   */
  public CommittedPriceSampleV1(long dayId, long tick, Price price) {
    this(dayId, tick, price, 0L, 0L, 0L);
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
    this(dayId, tick, price, marketActivityVolumeUnits, 0L, 0L);
  }

  /**
   * 创建带模型日线高/低点的样本。
   *
   * @param dayId 非负市场日
   * @param tick 非负日内 tick
   * @param price 正已提交价格
   * @param marketActivityVolumeUnits 非负模型活动量；零表示未知
   * @param sessionHighRaw 模型日线高点 raw；零表示未知，必须与低点同时提供
   * @param sessionLowRaw 模型日线低点 raw；零表示未知，必须与高点同时提供
   */
  public CommittedPriceSampleV1(
      long dayId,
      long tick,
      Price price,
      long marketActivityVolumeUnits,
      long sessionHighRaw,
      long sessionLowRaw) {
    this.dayId = dayId;
    this.tick = tick;
    this.price = Objects.requireNonNull(price, "price");
    this.marketActivityVolumeUnits = marketActivityVolumeUnits;
    this.sessionHighRaw = sessionHighRaw;
    this.sessionLowRaw = sessionLowRaw;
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

  /** 返回模型日线高点 raw；零表示旧样本或尚无区间证据。 */
  public long sessionHighRaw() {
    return sessionHighRaw;
  }

  /** 返回模型日线低点 raw；零表示旧样本或尚无区间证据。 */
  public long sessionLowRaw() {
    return sessionLowRaw;
  }

  @Override
  public int compareTo(CommittedPriceSampleV1 other) {
    Objects.requireNonNull(other, "other");
    return RuntimeContractProtocolV1.comparePriceSample(dayId, tick, other.dayId, other.tick);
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
        && marketActivityVolumeUnits == that.marketActivityVolumeUnits
        && sessionHighRaw == that.sessionHighRaw
        && sessionLowRaw == that.sessionLowRaw;
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        dayId, tick, price, marketActivityVolumeUnits, sessionHighRaw, sessionLowRaw);
  }
}
