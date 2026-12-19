/*
 * 职责：把真实公开信号的游戏日聚合为可见图表蜡烛上的事件标记。
 * 边界：只接收不可变蜡烛和信号数值；不生成事件、不修改价格、不读取游戏 API。
 * 失败语义：非法日、空来源或空蜡烛拒绝；越界事件安全跳过。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 公开事件到图表桶索引的确定性投影。 */
public final class PriceChartEventMarkerProjectionV1 {
  private PriceChartEventMarkerProjectionV1() {}

  /** 将事件投影到可见蜡烛；同一蜡烛的多个事件合并为一个标记。 */
  public static List<MarkerV1> project(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, List<InputV1> inputs) {
    Objects.requireNonNull(candles, "candles");
    Objects.requireNonNull(inputs, "inputs");
    if (candles.isEmpty() || inputs.isEmpty()) {
      return Collections.emptyList();
    }
    Accumulator[] accumulators = new Accumulator[candles.size()];
    for (InputV1 input : inputs) {
      InputV1 value = Objects.requireNonNull(input, "input");
      int candleIndex = candleIndexForDay(candles, value.sourceDay());
      if (candleIndex < 0) {
        continue;
      }
      Accumulator accumulator = accumulators[candleIndex];
      if (accumulator == null) {
        accumulator = new Accumulator(value.sourceDay(), value.sourceId());
        accumulators[candleIndex] = accumulator;
      }
      accumulator.add(value.pressureDeltaBps());
    }
    List<MarkerV1> result = new ArrayList<MarkerV1>();
    for (int index = 0; index < accumulators.length; index++) {
      Accumulator accumulator = accumulators[index];
      if (accumulator != null) {
        result.add(
            new MarkerV1(
                index,
                accumulator.sourceDay,
                accumulator.count,
                accumulator.netPressureBps,
                accumulator.sourceId));
      }
    }
    return Collections.unmodifiableList(result);
  }

  private static int candleIndexForDay(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, long sourceDay) {
    for (int index = 0; index < candles.size(); index++) {
      PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
      if (sourceDay >= candle.startDayId() && sourceDay <= candle.endDayId()) {
        return index;
      }
    }
    return -1;
  }

  /** 一个真实公开信号输入；压力应使用来源权重缩放后的模型数值。 */
  public static final class InputV1 {
    private final long sourceDay;
    private final long pressureDeltaBps;
    private final String sourceId;

    public InputV1(long sourceDay, long pressureDeltaBps, String sourceId) {
      if (sourceDay < 0L) {
        throw new IllegalArgumentException("sourceDay must be non-negative");
      }
      this.sourceDay = sourceDay;
      this.pressureDeltaBps = pressureDeltaBps;
      this.sourceId = requireText(sourceId, "sourceId");
    }

    public long sourceDay() {
      return sourceDay;
    }

    public long pressureDeltaBps() {
      return pressureDeltaBps;
    }

    public String sourceId() {
      return sourceId;
    }
  }

  /** 同一蜡烛上的聚合事件标记。 */
  public static final class MarkerV1 {
    private final int candleIndex;
    private final long sourceDay;
    private final int count;
    private final long netPressureBps;
    private final String sourceId;

    private MarkerV1(
        int candleIndex, long sourceDay, int count, long netPressureBps, String sourceId) {
      this.candleIndex = candleIndex;
      this.sourceDay = sourceDay;
      this.count = count;
      this.netPressureBps = netPressureBps;
      this.sourceId = sourceId;
    }

    public int candleIndex() {
      return candleIndex;
    }

    public long sourceDay() {
      return sourceDay;
    }

    public int count() {
      return count;
    }

    public long netPressureBps() {
      return netPressureBps;
    }

    public String sourceId() {
      return sourceId;
    }
  }

  private static final class Accumulator {
    private final long sourceDay;
    private final String sourceId;
    private int count;
    private long netPressureBps;

    private Accumulator(long sourceDay, String sourceId) {
      this.sourceDay = sourceDay;
      this.sourceId = sourceId;
    }

    private void add(long pressure) {
      count = count == Integer.MAX_VALUE ? count : count + 1;
      if (pressure > 0L && netPressureBps > Long.MAX_VALUE - pressure) {
        netPressureBps = Long.MAX_VALUE;
      } else if (pressure < 0L && netPressureBps < Long.MIN_VALUE - pressure) {
        netPressureBps = Long.MIN_VALUE;
      } else {
        netPressureBps += pressure;
      }
    }
  }

  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return trimmed;
  }
}
