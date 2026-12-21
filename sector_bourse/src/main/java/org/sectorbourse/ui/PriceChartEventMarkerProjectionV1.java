/*
 * 文件职责：把公开信号输入交给 ABI136 聚合为可见蜡烛桶事件标记，并重建不可变 DTO。
 * 边界与不变量：首匹配桶、计数、压力饱和、字符串规范化和升序输出全部由 Rust 持有。
 * 失败语义：空集合、非法游戏日、空来源或畸形响应立即失败，不生成假事件。
 * 线程与生命周期：静态入口无状态；InputV1/MarkerV1 构造后不可变。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.ui;

import java.util.List;
import java.util.Objects;

/** 公开事件到图表桶索引的协议入口与不可变 DTO。 */
public final class PriceChartEventMarkerProjectionV1 {
  private PriceChartEventMarkerProjectionV1() {}

  public static List<MarkerV1> project(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, List<InputV1> inputs) {
    return PriceChartProjectionNativeAdapterV1.eventMarkers(candles, inputs);
  }

  /** 一个真实公开信号输入。 */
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

    MarkerV1(int candleIndex, long sourceDay, int count, long netPressureBps, String sourceId) {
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

  private static String requireText(String value, String label) {
    Objects.requireNonNull(value, label);
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return trimmed;
  }
}
