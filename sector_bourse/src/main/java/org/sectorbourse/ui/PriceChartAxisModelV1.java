/*
 * 职责：为可见 K 线窗口生成稳定、递增的时间轴锚点。
 * 边界：只选择已有蜡烛索引，不插值、不生成价格，也不依赖游戏 API 或本地化。
 * 失败语义：空窗口返回空列表；越界或非正锚点数在构造轴模型前被拒绝。
 * 最近修改：2026-12-06。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 价格图表时间轴的纯投影模型。 */
public final class PriceChartAxisModelV1 {
  private PriceChartAxisModelV1() {}

  /**
   * 从可见窗口选择按时间递增的锚点，首尾锚点始终对应可见窗口边界。
   *
   * @param candles 完整周期蜡烛
   * @param startIndex 可见窗口起点，包含
   * @param endExclusive 可见窗口终点，不包含
   * @param maximumTicks 期望锚点数
   * @return 不可变时间轴锚点
   */
  public static List<AxisTickV1> project(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      int startIndex,
      int endExclusive,
      int maximumTicks) {
    Objects.requireNonNull(candles, "candles");
    if (maximumTicks <= 0) {
      throw new IllegalArgumentException("maximumTicks must be positive");
    }
    if (startIndex < 0 || endExclusive > candles.size() || startIndex >= endExclusive) {
      throw new IllegalArgumentException("chart axis window is outside the candle list");
    }
    int visibleCount = endExclusive - startIndex;
    int tickCount = Math.min(maximumTicks, visibleCount);
    if (tickCount == 1) {
      return Collections.singletonList(tick(candles, startIndex));
    }
    List<AxisTickV1> result = new ArrayList<AxisTickV1>(tickCount);
    int previousIndex = -1;
    for (int tick = 0; tick < tickCount; tick++) {
      long numerator = (long) tick * (visibleCount - 1L);
      int candleIndex = startIndex + (int) ((numerator + (tickCount - 1L) / 2L) / (tickCount - 1L));
      if (candleIndex == previousIndex) {
        continue;
      }
      result.add(tick(candles, candleIndex));
      previousIndex = candleIndex;
    }
    return Collections.unmodifiableList(result);
  }

  private static AxisTickV1 tick(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, int candleIndex) {
    PriceChartProjectedSeriesV1.CandleV1 candle =
        Objects.requireNonNull(candles.get(candleIndex), "candle");
    return new AxisTickV1(candleIndex, candle.endDayId(), candle.endTick());
  }

  /** 一个时间轴锚点及其在完整蜡烛列表中的索引。 */
  public static final class AxisTickV1 {
    private final int candleIndex;
    private final long dayId;
    private final long tick;

    private AxisTickV1(int candleIndex, long dayId, long tick) {
      this.candleIndex = candleIndex;
      this.dayId = dayId;
      this.tick = tick;
    }

    public int candleIndex() {
      return candleIndex;
    }

    public long dayId() {
      return dayId;
    }

    public long tick() {
      return tick;
    }
  }
}
