/*
 * 职责：承载每日流动性率、完整买卖价差和单日数量上限 DTO。
 * 边界：Java 只保存不可变字段与协议常量，不重复范围校验或策略计算。
 */
package org.sectorbourse.contracts.market;

import java.util.Objects;

/** 单只股票的不可变每日流动性策略。 */
public final class MarketLiquidityPolicyV1 {
  /** 当前收盘公司流动性策略模型身份；算法或常量变化时必须同步提升。 */
  public static final String MODEL_ID = "equity-daily-liquidity-v4";

  /** 缺失公司画像时使用总股本百分之一的每日流动性。 */
  public static final RatePpm DEFAULT_DAILY_LIQUIDITY = RatePpm.ofUnitInterval(10_000L);

  /** 缺失公司画像时使用百分之一的完整买卖价差。 */
  public static final RatePpm DEFAULT_TOTAL_SPREAD = RatePpm.ofUnitInterval(10_000L);

  /** 单个金融工具每日活动量的硬性安全上限。 */
  public static final long DEFAULT_MAXIMUM_DAILY_VOLUME_UNITS = 1_000_000_000L;

  private final RatePpm dailyLiquidityRate;
  private final RatePpm totalSpreadRate;
  private final long maximumDailyVolumeUnits;

  /**
   * 承载单只股票流动性策略字段。
   *
   * @param dailyLiquidityRate 每日可交易量占总股本的比例
   * @param totalSpreadRate 完整买卖价差占参考价的比例
   * @param maximumDailyVolumeUnits 每日数量硬上限
   */
  public MarketLiquidityPolicyV1(
      RatePpm dailyLiquidityRate, RatePpm totalSpreadRate, long maximumDailyVolumeUnits) {
    this.dailyLiquidityRate = Objects.requireNonNull(dailyLiquidityRate, "dailyLiquidityRate");
    this.totalSpreadRate = Objects.requireNonNull(totalSpreadRate, "totalSpreadRate");
    this.maximumDailyVolumeUnits = maximumDailyVolumeUnits;
  }

  /** 返回 fallback 股票使用的中性策略。 */
  public static MarketLiquidityPolicyV1 defaults() {
    return new MarketLiquidityPolicyV1(
        DEFAULT_DAILY_LIQUIDITY, DEFAULT_TOTAL_SPREAD, DEFAULT_MAXIMUM_DAILY_VOLUME_UNITS);
  }

  /** 返回每日可交易量占总股本的比例。 */
  public RatePpm dailyLiquidityRate() {
    return dailyLiquidityRate;
  }

  /** 返回以干净参考价比例表示的完整买卖价差。 */
  public RatePpm totalSpreadRate() {
    return totalSpreadRate;
  }

  /** 返回每日数量硬上限。 */
  public long maximumDailyVolumeUnits() {
    return maximumDailyVolumeUnits;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof MarketLiquidityPolicyV1)) {
      return false;
    }
    MarketLiquidityPolicyV1 that = (MarketLiquidityPolicyV1) other;
    return maximumDailyVolumeUnits == that.maximumDailyVolumeUnits
        && dailyLiquidityRate.equals(that.dailyLiquidityRate)
        && totalSpreadRate.equals(that.totalSpreadRate);
  }

  @Override
  public int hashCode() {
    return Objects.hash(dailyLiquidityRate, totalSpreadRate, maximumDailyVolumeUnits);
  }
}
