/*
 * 职责：把 1月/3月/1年/全部 纯显示范围映射为现有图表的可见窗口。
 * 边界：只读取已投影蜡烛日期并返回 PriceChartViewportV1，不生成新周期或改写价格样本。
 * 失败语义：空列表保持零窗口；负日期或未知范围拒绝执行。
 */
package org.sectorbourse.ui;

import java.util.List;
import java.util.Objects;

/** 交易图表纯视口范围预设。 */
public final class PriceChartViewportPresetV1 {
  /** 可选显示范围；时间跨度按当前图表周期的蜡烛结束日计算。 */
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

  /** 解析范围并始终贴合最新蜡烛；不足最小可读宽度时由视口模型自动夹紧。 */
  public static PriceChartViewportV1 resolve(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, RangeV1 range) {
    Objects.requireNonNull(candles, "candles");
    Objects.requireNonNull(range, "range");
    int total = candles.size();
    if (total == 0) {
      return PriceChartViewportV1.initial(0);
    }
    if (range == RangeV1.ALL) {
      return PriceChartViewportV1.create(total, total);
    }
    long latestDay = candles.get(total - 1).endDayId();
    if (latestDay < 0L) {
      throw new IllegalArgumentException("candle end day must be non-negative");
    }
    long cutoff = Math.max(0L, latestDay - range.days() + 1L);
    int start = 0;
    while (start < total && candles.get(start).endDayId() < cutoff) {
      start++;
    }
    int visible = Math.max(1, total - start);
    return PriceChartViewportV1.create(total, visible);
  }
}
