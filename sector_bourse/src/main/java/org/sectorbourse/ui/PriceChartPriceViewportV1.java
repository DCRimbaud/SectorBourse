/*
 * 文件职责：承载 Rust ABI136 计算的价格轴缩放状态与规范化价格范围 DTO。
 * 边界与不变量：缩放倍率、中心偏移、锚点缩放、自动状态与 Math.round 语义全部由 Rust 持有；
 * 本类只保存双精度位状态和协议返回的范围字段。
 * 失败语义：原生失败或畸形响应立即抛出异常，不生成局部结果或替代公式。
 * 线程与生命周期：实例和 RangeV1 均不可变，可跨线程安全读取。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.ui;

import java.util.Objects;

/** 交易图表价格轴的不可变缩放状态。 */
public final class PriceChartPriceViewportV1 {
  public static final double MIN_ZOOM = 0.5d;
  public static final double MAX_ZOOM = 8.0d;

  private final double zoom;
  private final double centerOffsetRatio;
  private final boolean automatic;

  PriceChartPriceViewportV1(double zoom, double centerOffsetRatio, boolean automatic) {
    this.zoom = zoom;
    this.centerOffsetRatio = centerOffsetRatio;
    this.automatic = automatic;
  }

  public static PriceChartPriceViewportV1 initial() {
    return PriceChartProjectionNativeAdapterV1.priceViewportInitial();
  }

  /** 以鼠标纵向相对位置为锚点调整价格轴缩放。 */
  public PriceChartPriceViewportV1 zoomAt(
      float anchorRatio, boolean zoomIn, long baseMinimum, long baseMaximum) {
    PriceChartPriceViewportV1 next =
        PriceChartProjectionNativeAdapterV1.priceViewportZoomAt(
            this, anchorRatio, zoomIn, baseMinimum, baseMaximum);
    return next.equals(this) ? this : next;
  }

  /** 应用当前缩放与中心偏移。 */
  public RangeV1 apply(long baseMinimum, long baseMaximum) {
    return PriceChartProjectionNativeAdapterV1.priceViewportApply(this, baseMinimum, baseMaximum);
  }

  public boolean isAutomatic() {
    return automatic;
  }

  double zoomValue() {
    return zoom;
  }

  double centerOffsetRatioValue() {
    return centerOffsetRatio;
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
    private final long span;

    RangeV1(long minimum, long maximum, long span) {
      this.minimum = minimum;
      this.maximum = maximum;
      this.span = span;
    }

    public long minimum() {
      return minimum;
    }

    public long maximum() {
      return maximum;
    }

    public long span() {
      return span;
    }
  }
}
