/*
 * 文件职责：把可见蜡烛窗口序列化为 ABI135 请求，并重建 Rust 选定的不可变时间轴锚点。
 * 边界与不变量：锚点舍入、首尾覆盖、重复索引跳过和参数校验由 Rust 持有；未选中的空蜡烛保持跳过，
 * 仅当选中索引对应空蜡烛时失败。
 * 失败语义：非法锚点数或窗口映射为 IllegalArgumentException；选中空蜡烛映射为 NullPointerException。
 * 线程与生命周期：无状态静态入口；AxisTickV1 不可变。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.ui;

import java.util.List;

/** 价格图表时间轴的纯 ABI135 投影入口。 */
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
    return PriceChartCalculationNativeAdapterV1.projectAxisModel(
        candles, startIndex, endExclusive, maximumTicks);
  }

  /** 一个时间轴锚点及其在完整蜡烛列表中的索引。 */
  public static final class AxisTickV1 {
    private final int candleIndex;
    private final long dayId;
    private final long tick;

    AxisTickV1(int candleIndex, long dayId, long tick) {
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
