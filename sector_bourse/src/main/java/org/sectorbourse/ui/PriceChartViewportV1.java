/*
 * 文件职责：承载 Rust ABI136 计算的时间轴视口规范投影，并通过协议入口执行缩放、平移和跟随操作。
 * 边界与不变量：所有范围、最小可见数、f32 锚点舍入与最新点跟随规则由 Rust 持有；
 * 本类只保存规范结果字段，并在无操作时返回当前实例。
 * 失败语义：负数总量、非正目标可见数、非有限锚点或畸形响应立即失败。
 * 线程与生命周期：实例不可变，可跨线程安全读取；静态入口无状态。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.ui;

import java.util.Objects;

/** 交易图表使用的不可变可见窗口。 */
public final class PriceChartViewportV1 {
  /** 最小可读样本数。 */
  public static final int MIN_VISIBLE_POINTS = 20;

  /** 默认可见样本数。 */
  public static final int DEFAULT_VISIBLE_POINTS = 120;

  private final int totalPoints;
  private final int configuredVisiblePoints;
  private final int visiblePointCount;
  private final int startIndex;
  private final int endExclusive;
  private final boolean atLatest;
  private final boolean canPanOlder;
  private final boolean canPanNewer;
  private final boolean canZoomIn;
  private final boolean canZoomOut;

  PriceChartViewportV1(
      int totalPoints,
      int configuredVisiblePoints,
      int visiblePointCount,
      int startIndex,
      int endExclusive,
      boolean atLatest,
      boolean canPanOlder,
      boolean canPanNewer,
      boolean canZoomIn,
      boolean canZoomOut) {
    this.totalPoints = totalPoints;
    this.configuredVisiblePoints = configuredVisiblePoints;
    this.visiblePointCount = visiblePointCount;
    this.startIndex = startIndex;
    this.endExclusive = endExclusive;
    this.atLatest = atLatest;
    this.canPanOlder = canPanOlder;
    this.canPanNewer = canPanNewer;
    this.canZoomIn = canZoomIn;
    this.canZoomOut = canZoomOut;
  }

  /** 创建默认跟随最新点的视口。 */
  public static PriceChartViewportV1 initial(int totalPoints) {
    return PriceChartProjectionNativeAdapterV1.viewportInitial(totalPoints);
  }

  /** 创建指定目标可见数的视口。 */
  public static PriceChartViewportV1 create(int totalPoints, int preferredVisiblePoints) {
    return PriceChartProjectionNativeAdapterV1.viewportCreate(totalPoints, preferredVisiblePoints);
  }

  /** 在数据源追加或缩短后返回新视口。 */
  public PriceChartViewportV1 withTotalPoints(int nextTotalPoints) {
    PriceChartViewportV1 next =
        PriceChartProjectionNativeAdapterV1.viewportWithTotalPoints(this, nextTotalPoints);
    return next.equals(this) ? this : next;
  }

  /** 向更早数据平移指定样本数。 */
  public PriceChartViewportV1 panOlder(int points) {
    PriceChartViewportV1 next = PriceChartProjectionNativeAdapterV1.viewportPanOlder(this, points);
    return next.equals(this) ? this : next;
  }

  /** 向更新数据平移指定样本数。 */
  public PriceChartViewportV1 panNewer(int points) {
    PriceChartViewportV1 next = PriceChartProjectionNativeAdapterV1.viewportPanNewer(this, points);
    return next.equals(this) ? this : next;
  }

  /** 放大到更少样本。 */
  public PriceChartViewportV1 zoomIn() {
    PriceChartViewportV1 next = PriceChartProjectionNativeAdapterV1.viewportZoomIn(this);
    return next.equals(this) ? this : next;
  }

  /** 缩小到更多样本。 */
  public PriceChartViewportV1 zoomOut() {
    PriceChartViewportV1 next = PriceChartProjectionNativeAdapterV1.viewportZoomOut(this);
    return next.equals(this) ? this : next;
  }

  /** 以鼠标在可见窗口中的相对位置为锚点缩放。 */
  public PriceChartViewportV1 zoomAt(float anchorRatio, boolean zoomIn) {
    PriceChartViewportV1 next =
        PriceChartProjectionNativeAdapterV1.viewportZoomAt(this, anchorRatio, zoomIn);
    return next.equals(this) ? this : next;
  }

  /** 保持当前缩放并重新贴合最新点。 */
  public PriceChartViewportV1 followLatest() {
    PriceChartViewportV1 next = PriceChartProjectionNativeAdapterV1.viewportFollowLatest(this);
    return next.equals(this) ? this : next;
  }

  /** 恢复默认可见样本数并贴合最新点。 */
  public PriceChartViewportV1 reset() {
    return PriceChartProjectionNativeAdapterV1.viewportReset(totalPoints);
  }

  public int totalPoints() {
    return totalPoints;
  }

  public int configuredVisiblePoints() {
    return configuredVisiblePoints;
  }

  public int visiblePointCount() {
    return visiblePointCount;
  }

  public int startIndex() {
    return startIndex;
  }

  public int endExclusive() {
    return endExclusive;
  }

  public boolean isAtLatest() {
    return atLatest;
  }

  public boolean canPanOlder() {
    return canPanOlder;
  }

  public boolean canPanNewer() {
    return canPanNewer;
  }

  public boolean canZoomIn() {
    return canZoomIn;
  }

  public boolean canZoomOut() {
    return canZoomOut;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof PriceChartViewportV1)) {
      return false;
    }
    PriceChartViewportV1 that = (PriceChartViewportV1) other;
    return totalPoints == that.totalPoints
        && configuredVisiblePoints == that.configuredVisiblePoints
        && endExclusive == that.endExclusive;
  }

  @Override
  public int hashCode() {
    return Objects.hash(totalPoints, configuredVisiblePoints, endExclusive);
  }
}
