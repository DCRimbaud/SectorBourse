/*
 * 职责：把带 day/tick 身份的已提交价格样本聚合为指定周期 OHLC。
 * 输入输出：输入价格和可选模型市场活动量，输出同周期 K 线与活动量合计。
 * 边界：只使用真实样本；周期桶不插值，活动量为零时明确表示来源不可用。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 多周期图表 OHLC 聚合。 */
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
   * <p>极值只扩展 high/low，不改变 open、close 或成交量；没有对应 committed 样本的桶不会凭空生成蜡烛。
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
    Objects.requireNonNull(samples, "samples");
    Objects.requireNonNull(extremes, "extremes");
    Objects.requireNonNull(period, "period");
    if (maximumPoints <= 0) {
      throw new IllegalArgumentException("maximumPoints must be positive");
    }
    if (samples.isEmpty()) {
      return Collections.emptyList();
    }
    Map<Long, long[]> extremeRanges = new HashMap<Long, long[]>();
    for (ExtremumV1 extreme : extremes) {
      ExtremumV1 checked = Objects.requireNonNull(extreme, "extreme");
      long extremeBucket = bucket(checked.dayId(), checked.tick(), period);
      long[] range = extremeRanges.get(extremeBucket);
      if (range == null) {
        extremeRanges.put(extremeBucket, new long[] {checked.priceRaw(), checked.priceRaw()});
      } else {
        range[0] = Math.max(range[0], checked.priceRaw());
        range[1] = Math.min(range[1], checked.priceRaw());
      }
    }
    List<CandleV1> result = new ArrayList<CandleV1>();
    SampleV1 first = null;
    SampleV1 previous = null;
    long previousBucket = Long.MIN_VALUE;
    long open = 0L;
    long high = 0L;
    long low = 0L;
    long close = 0L;
    long volumeUnits = 0L;
    for (SampleV1 sample : samples) {
      SampleV1 value = Objects.requireNonNull(sample, "sample");
      if (previous != null && value.compareTo(previous) < 0) {
        throw new IllegalArgumentException("samples must be ordered");
      }
      long bucket = bucket(value, period);
      if (first == null || bucket != previousBucket) {
        if (first != null) {
          long[] bounded = applyExtremes(extremeRanges, previousBucket, high, low);
          result.add(candle(first, previous, open, bounded[0], bounded[1], close, volumeUnits));
        }
        first = value;
        // 股票生产市场每个游戏日只有一个提交样本。若日线直接使用样本自身作为开盘，
        // open/high/low/close 会完全相同，整段历史只能退化成不可辨认的十字线。
        // 连续周期以“上一提交价”作为本期开盘仍只使用真实序列，不插值也不生成假价格。
        open = previous == null ? value.priceRaw() : previous.priceRaw();
        high = Math.max(open, value.priceRaw());
        low = Math.min(open, value.priceRaw());
        previousBucket = bucket;
        volumeUnits = value.marketActivityVolumeUnits();
      } else {
        volumeUnits = addVolumeSaturated(volumeUnits, value.marketActivityVolumeUnits());
      }
      high = Math.max(high, value.priceRaw());
      low = Math.min(low, value.priceRaw());
      close = value.priceRaw();
      previous = value;
    }
    long[] bounded = applyExtremes(extremeRanges, previousBucket, high, low);
    result.add(candle(first, previous, open, bounded[0], bounded[1], close, volumeUnits));
    int from = Math.max(0, result.size() - maximumPoints);
    return Collections.unmodifiableList(
        new ArrayList<CandleV1>(result.subList(from, result.size())));
  }

  private static long bucket(SampleV1 sample, PriceChartPeriodV1 period) {
    return bucket(sample.dayId(), sample.tick(), period);
  }

  private static long bucket(long dayId, long tick, PriceChartPeriodV1 period) {
    switch (period) {
      case TICK:
        return dayId * 4096L + tick;
      case FIVE_DAY:
        return Math.floorDiv(dayId, 5L);
      case DAY:
        return dayId;
      case WEEK:
        return Math.floorDiv(dayId, 7L);
      case MONTH:
        return Math.floorDiv(dayId, 30L);
      case QUARTER:
        return Math.floorDiv(dayId, 90L);
      case HALF_YEAR:
        return Math.floorDiv(dayId, 180L);
      case YEAR:
        return Math.floorDiv(dayId, 360L);
      default:
        throw new AssertionError("unreachable chart period");
    }
  }

  private static long[] applyExtremes(
      Map<Long, long[]> extremeRanges, long bucket, long high, long low) {
    long[] range = extremeRanges.get(bucket);
    if (range == null) {
      return new long[] {high, low};
    }
    return new long[] {Math.max(high, range[0]), Math.min(low, range[1])};
  }

  /** 图表活动量只做展示聚合；极端输入饱和而不是让整个终端重绘失败。 */
  private static long addVolumeSaturated(long left, long right) {
    if (left >= Long.MAX_VALUE - right) {
      return Long.MAX_VALUE;
    }
    return left + right;
  }

  private static CandleV1 candle(
      SampleV1 first, SampleV1 last, long open, long high, long low, long close, long volumeUnits) {
    return new CandleV1(
        first.dayId(),
        first.tick(),
        last.dayId(),
        last.tick(),
        open,
        high,
        low,
        close,
        volumeUnits);
  }

  /** 输入样本。 */
  public static final class SampleV1 implements Comparable<SampleV1> {
    private final long dayId;
    private final long tick;
    private final long priceRaw;
    private final long marketActivityVolumeUnits;

    /** 创建样本。 */
    public SampleV1(long dayId, long tick, long priceRaw) {
      this(dayId, tick, priceRaw, 0L);
    }

    /** 创建带模型市场活动量的样本。 */
    public SampleV1(long dayId, long tick, long priceRaw, long marketActivityVolumeUnits) {
      if (dayId < 0L || tick < 0L || priceRaw <= 0L) {
        throw new IllegalArgumentException("sample day, tick, and price must be positive");
      }
      if (marketActivityVolumeUnits < 0L) {
        throw new IllegalArgumentException("marketActivityVolumeUnits must be non-negative");
      }
      this.dayId = dayId;
      this.tick = tick;
      this.priceRaw = priceRaw;
      this.marketActivityVolumeUnits = marketActivityVolumeUnits;
    }

    /** 返回游戏日。 */
    public long dayId() {
      return dayId;
    }

    /** 返回 tick。 */
    public long tick() {
      return tick;
    }

    /** 返回价格 raw。 */
    public long priceRaw() {
      return priceRaw;
    }

    /** 返回模型市场活动量；零表示来源不可用。 */
    public long marketActivityVolumeUnits() {
      return marketActivityVolumeUnits;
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
          && marketActivityVolumeUnits == that.marketActivityVolumeUnits;
    }

    @Override
    public int hashCode() {
      return Objects.hash(dayId, tick, priceRaw, marketActivityVolumeUnits);
    }
  }

  /** 不改变开收盘的真实价格极值观测，例如已提交成交价；用于补全周期高低点。 */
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

    private CandleV1(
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

    /** 返回桶起始游戏日。 */
    public long startDayId() {
      return startDayId;
    }

    /** 返回桶起始 tick。 */
    public long startTick() {
      return startTick;
    }

    /** 返回桶结束游戏日。 */
    public long endDayId() {
      return endDayId;
    }

    /** 返回桶结束 tick。 */
    public long endTick() {
      return endTick;
    }

    /** 返回开盘 raw。 */
    public long open() {
      return open;
    }

    /** 返回最高 raw。 */
    public long high() {
      return high;
    }

    /** 返回最低 raw。 */
    public long low() {
      return low;
    }

    /** 返回收盘 raw。 */
    public long close() {
      return close;
    }

    /** 返回聚合窗口的模型市场活动量合计；零表示来源不可用。 */
    public long volumeUnits() {
      return volumeUnits;
    }
  }
}
