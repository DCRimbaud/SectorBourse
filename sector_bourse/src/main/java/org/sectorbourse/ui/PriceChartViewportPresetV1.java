/*
 * 文件职责：把 1月/3月/1年/全部显示范围委托为 ABI136 视口预设投影。
 * 边界与不变量：范围到日期窗口及最终视口夹紧全部由 Rust 持有，本类只保留范围枚举和 DTO 入口。
 * 失败语义：空/null 蜡烛列表、空范围或负最新日期由协议结果显式失败。
 * 线程与生命周期：无状态静态入口。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.ui;

import java.util.List;

/** 交易图表纯视口范围预设。 */
public final class PriceChartViewportPresetV1 {
  /** 可选显示范围。 */
  public enum RangeV1 {
    ONE_MONTH(30L),
    THREE_MONTHS(90L),
    ONE_YEAR(360L),
    ALL(0L);

    private final long days;

    RangeV1(long days) {
      this.days = days;
    }

    public long days() {
      return days;
    }
  }

  private PriceChartViewportPresetV1() {}

  /** 解析范围并始终贴合最新蜡烛。 */
  public static PriceChartViewportV1 resolve(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, RangeV1 range) {
    return PriceChartProjectionNativeAdapterV1.viewportPreset(candles, range);
  }
}
