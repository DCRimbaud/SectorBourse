/*
 * 职责：维护价格轴的独立缩放倍率和围绕鼠标价格锚点的可见范围。
 * 边界：只处理价格范围，不读取行情、时间轴、UI 或游戏对象。
 * 失败语义：非法范围按稳定下限修正；所有结果保持在 Price raw 合法区间。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.ui;

import java.util.Objects;
import org.sectorbourse.contracts.market.Price;

/** 交易图表价格轴的不可变缩放状态。 */
public final class PriceChartPriceViewportV1 {
  public static final double MIN_ZOOM = 0.5d;
  public static final double MAX_ZOOM = 8.0d;
  private static final double ZOOM_STEP = 1.15d;
  private static final double MAX_CENTER_OFFSET_RATIO = 4.0d;

  private final double zoom;
  private final double centerOffsetRatio;

  private PriceChartPriceViewportV1(double zoom, double centerOffsetRatio) {
    this.zoom = clamp(zoom, MIN_ZOOM, MAX_ZOOM);
    this.centerOffsetRatio =
        clamp(centerOffsetRatio, -MAX_CENTER_OFFSET_RATIO, MAX_CENTER_OFFSET_RATIO);
  }

  public static PriceChartPriceViewportV1 initial() {
    return new PriceChartPriceViewportV1(1d, 0d);
  }

  /**
   * 以鼠标纵向相对位置为锚点调整价格轴缩放。
   *
   * @param anchorRatio 0 表示绘图区底部，1 表示顶部
   * @param zoomIn true 放大价格范围细节
   * @param baseMinimum 自动价格范围下限
   * @param baseMaximum 自动价格范围上限
   */
  public PriceChartPriceViewportV1 zoomAt(
      float anchorRatio, boolean zoomIn, long baseMinimum, long baseMaximum) {
    RangeV1 base = normalize(baseMinimum, baseMaximum);
    RangeV1 current = apply(base.minimum, base.maximum);
    float anchor = Math.max(0f, Math.min(1f, anchorRatio));
    double nextZoom =
        zoomIn ? Math.min(MAX_ZOOM, zoom * ZOOM_STEP) : Math.max(MIN_ZOOM, zoom / ZOOM_STEP);
    if (Math.abs(nextZoom - zoom) < 1.0e-9d) {
      return this;
    }
    double anchorPrice = current.minimum + current.span() * anchor;
    double nextSpan = base.span() / nextZoom;
    double nextCenter = anchorPrice + (0.5d - anchor) * nextSpan;
    double baseCenter = base.minimum + base.span() * 0.5d;
    return new PriceChartPriceViewportV1(nextZoom, (nextCenter - baseCenter) / base.span());
  }

  public RangeV1 apply(long baseMinimum, long baseMaximum) {
    RangeV1 base = normalize(baseMinimum, baseMaximum);
    double targetSpan = base.span() / zoom;
    double baseCenter = base.minimum + base.span() * 0.5d;
    double center = baseCenter + centerOffsetRatio * base.span();
    double requestedMinimum = center - targetSpan * 0.5d;
    double requestedMaximum = requestedMinimum + targetSpan;
    long minimum = Math.max(1L, Math.min(Price.MAX_RAW - 1L, Math.round(requestedMinimum)));
    long maximum = Math.max(minimum + 1L, Math.min(Price.MAX_RAW, Math.round(requestedMaximum)));
    if (maximum - minimum < 1L) {
      maximum = Math.min(Price.MAX_RAW, minimum + 1L);
      minimum = Math.max(1L, maximum - 1L);
    }
    return new RangeV1(minimum, maximum);
  }

  public boolean isAutomatic() {
    return Math.abs(zoom - 1d) < 1.0e-9d && Math.abs(centerOffsetRatio) < 1.0e-9d;
  }

  private static RangeV1 normalize(long minimum, long maximum) {
    long checkedMinimum = Math.max(1L, Math.min(Price.MAX_RAW - 1L, minimum));
    long checkedMaximum = Math.max(checkedMinimum + 1L, Math.min(Price.MAX_RAW, maximum));
    return new RangeV1(checkedMinimum, checkedMaximum);
  }

  private static double clamp(double value, double minimum, double maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof PriceChartPriceViewportV1)) {
      return false;
    }
    PriceChartPriceViewportV1 that = (PriceChartPriceViewportV1) other;
    return Double.compare(that.zoom, zoom) == 0
        && Double.compare(that.centerOffsetRatio, centerOffsetRatio) == 0;
  }

  @Override
  public int hashCode() {
    return Objects.hash(zoom, centerOffsetRatio);
  }

  /** 已校正的价格范围。 */
  public static final class RangeV1 {
    private final long minimum;
    private final long maximum;

    private RangeV1(long minimum, long maximum) {
      this.minimum = minimum;
      this.maximum = maximum;
    }

    public long minimum() {
      return minimum;
    }

    public long maximum() {
      return maximum;
    }

    public long span() {
      return maximum - minimum;
    }
  }
}
