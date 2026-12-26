/*
 * 文件职责：把提交价格样本序列化为 ABI136 请求，并重建 Rust 投影出的不可变周期 OHLC 蜡烛。
 * 边界与不变量：周期桶、极值合并、顺序校验、活动量饱和与输出裁剪全部由 Rust 持有；
 * 本类只保留输入输出 DTO 的不可变集合和结构校验。
 * 失败语义：空集合、非法样本、乱序输入、非正输出上限或畸形协议响应立即失败，不返回部分结果。
 * 线程与生命周期：静态入口无状态；嵌套 DTO 构造后不可变。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.ui;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 多周期图表 OHLC 聚合的协议入口与不可变 DTO。 */
public final class PriceChartProjectedSeriesV1 {
  private PriceChartProjectedSeriesV1() {}

  /**
   * 聚合最后若干个周期桶。
   *
   * @param samples 从旧到新的 committed 样本
   * @param period 周期
   * @param maximumPoints 正输出上限
   * @return 不可变周期 OHLC
   */
  public static List<CandleV1> project(
      List<SampleV1> samples, PriceChartPeriodV1 period, int maximumPoints) {
    return projectWithExtremes(samples, Collections.<ExtremumV1>emptyList(), period, maximumPoints);
  }

  /**
   * 聚合 committed 样本，并把真实成交等价格极值并入对应周期的高/低点。
   *
   * @param samples 从旧到新的 committed 样本
   * @param extremes 只贡献高低点的真实价格观测
   * @param period 周期
   * @param maximumPoints 正输出上限
   * @return 不可变周期 OHLC
   */
  public static List<CandleV1> projectWithExtremes(
      List<SampleV1> samples,
      List<ExtremumV1> extremes,
      PriceChartPeriodV1 period,
      int maximumPoints) {
    return PriceChartProjectionNativeAdapterV1.projectedSeries(
        samples, extremes, period, maximumPoints);
  }

  /** 输入样本。 */
  public static final class SampleV1 implements Comparable<SampleV1> {
    private final long dayId;
    private final long tick;
    private final long priceRaw;
    private final long marketActivityVolumeUnits;
    private final long sessionOpenRaw;

    /** 创建样本。 */
    public SampleV1(long dayId, long tick, long priceRaw) {
      this(dayId, tick, priceRaw, 0L);
    }

    /** 创建带模型市场活动量的样本。 */
    public SampleV1(long dayId, long tick, long priceRaw, long marketActivityVolumeUnits) {
      this(dayId, tick, priceRaw, marketActivityVolumeUnits, 0L);
    }

    /** 创建带真实交易日开盘的样本；零表示旧样本没有路径证据。 */
    public SampleV1(
        long dayId, long tick, long priceRaw, long marketActivityVolumeUnits, long sessionOpenRaw) {
      if (dayId < 0L || tick < 0L || priceRaw <= 0L) {
        throw new IllegalArgumentException("sample day, tick, and price must be positive");
      }
      if (marketActivityVolumeUnits < 0L) {
        throw new IllegalArgumentException("marketActivityVolumeUnits must be non-negative");
      }
      if (sessionOpenRaw < 0L) {
        throw new IllegalArgumentException("sessionOpenRaw must be non-negative");
      }
      this.dayId = dayId;
      this.tick = tick;
      this.priceRaw = priceRaw;
      this.marketActivityVolumeUnits = marketActivityVolumeUnits;
      this.sessionOpenRaw = sessionOpenRaw;
    }

    public long dayId() {
      return dayId;
    }

    public long tick() {
      return tick;
    }

    public long priceRaw() {
      return priceRaw;
    }

    public long marketActivityVolumeUnits() {
      return marketActivityVolumeUnits;
    }

    public long sessionOpenRaw() {
      return sessionOpenRaw;
    }

    @Override
    public int compareTo(SampleV1 other) {
      int day = Long.compare(dayId, other.dayId);
      return day != 0 ? day : Long.compare(tick, other.tick);
    }

    @Override
    public boolean equals(Object other) {
      if (this == other) {
        return true;
      }
      if (!(other instanceof SampleV1)) {
        return false;
      }
      SampleV1 that = (SampleV1) other;
      return dayId == that.dayId
          && tick == that.tick
          && priceRaw == that.priceRaw
          && marketActivityVolumeUnits == that.marketActivityVolumeUnits
          && sessionOpenRaw == that.sessionOpenRaw;
    }

    @Override
    public int hashCode() {
      return Objects.hash(dayId, tick, priceRaw, marketActivityVolumeUnits, sessionOpenRaw);
    }
  }

  /** 不改变开收盘的真实价格极值观测。 */
  public static final class ExtremumV1 {
    private final long dayId;
    private final long tick;
    private final long priceRaw;

    /** 创建极值观测；day/tick 必须非负，价格必须为正。 */
    public ExtremumV1(long dayId, long tick, long priceRaw) {
      if (dayId < 0L || tick < 0L || priceRaw <= 0L) {
        throw new IllegalArgumentException("extremum day, tick, and price must be valid");
      }
      this.dayId = dayId;
      this.tick = tick;
      this.priceRaw = priceRaw;
    }

    public long dayId() {
      return dayId;
    }

    public long tick() {
      return tick;
    }

    public long priceRaw() {
      return priceRaw;
    }
  }

  /** 周期 OHLC。 */
  public static final class CandleV1 {
    private final long startDayId;
    private final long startTick;
    private final long endDayId;
    private final long endTick;
    private final long open;
    private final long high;
    private final long low;
    private final long close;
    private final long volumeUnits;

    CandleV1(
        long startDayId,
        long startTick,
        long endDayId,
        long endTick,
        long open,
        long high,
        long low,
        long close,
        long volumeUnits) {
      this.startDayId = startDayId;
      this.startTick = startTick;
      this.endDayId = endDayId;
      this.endTick = endTick;
      this.open = open;
      this.high = high;
      this.low = low;
      this.close = close;
      this.volumeUnits = volumeUnits;
    }

    /** 构造预览与框架夹具使用的合法不可变 OHLC 周期。 */
    public static CandleV1 of(
        long startDayId,
        long startTick,
        long endDayId,
        long endTick,
        long open,
        long high,
        long low,
        long close,
        long volumeUnits) {
      if (startDayId < 0L
          || startTick < 0L
          || endDayId < startDayId
          || endDayId == startDayId && endTick < startTick
          || open <= 0L
          || high < open
          || high < close
          || low <= 0L
          || low > open
          || low > close
          || close <= 0L
          || volumeUnits < 0L) {
        throw new IllegalArgumentException("invalid projected candle");
      }
      return new CandleV1(
          startDayId, startTick, endDayId, endTick, open, high, low, close, volumeUnits);
    }

    public long startDayId() {
      return startDayId;
    }

    public long startTick() {
      return startTick;
    }

    public long endDayId() {
      return endDayId;
    }

    public long endTick() {
      return endTick;
    }

    public long open() {
      return open;
    }

    public long high() {
      return high;
    }

    public long low() {
      return low;
    }

    public long close() {
      return close;
    }

    public long volumeUnits() {
      return volumeUnits;
    }
  }
}
