/*
 * 职责：在图表面板高度内优先保证主价格区，再按可用空间分配指标和活动量副图。
 * 边界：只处理垂直像素预算，不读取行情、不决定颜色，也不替代 GL 裁剪和命中测试。
 * 最近修改：2026-12-11。
 */
package org.sectorbourse.ui;

/** 价格图表主图、指标和活动量的确定性垂直预算。 */
public final class PriceChartVerticalBudgetV1 {
  private static final float TOP_MIN = 78f;
  private static final float TOP_MAX = 88f;
  private static final float BOTTOM_MIN = 52f;
  private static final float BOTTOM_MAX = 68f;
  private static final float MINIMUM_PRIMARY_PLOT = 72f;
  private static final float PANEL_GAP = 6f;

  private final float topInset;
  private final float bottomInset;
  private final float indicatorHeight;
  private final float volumeHeight;
  private final float primaryPlotHeight;

  private PriceChartVerticalBudgetV1(
      float topInset,
      float bottomInset,
      float indicatorHeight,
      float volumeHeight,
      float primaryPlotHeight) {
    this.topInset = topInset;
    this.bottomInset = bottomInset;
    this.indicatorHeight = indicatorHeight;
    this.volumeHeight = volumeHeight;
    this.primaryPlotHeight = primaryPlotHeight;
  }

  /** 按主图优先级分配高度；空间不足时先关闭活动量，再关闭技术指标。 */
  public static PriceChartVerticalBudgetV1 resolve(
      float panelHeight, boolean indicatorRequested, boolean volumeRequested) {
    if (!Float.isFinite(panelHeight) || panelHeight <= 0f) {
      throw new IllegalArgumentException("panelHeight must be positive and finite");
    }
    float topInset = clamp(panelHeight * 0.20f, TOP_MIN, TOP_MAX);
    float bottomInset = clamp(panelHeight * 0.14f, BOTTOM_MIN, BOTTOM_MAX);
    float available = Math.max(0f, panelHeight - topInset - bottomInset);

    float indicatorHeight = indicatorRequested ? clamp(available * 0.25f, 36f, 72f) : 0f;
    if (indicatorHeight > 0f && available - indicatorHeight - PANEL_GAP < MINIMUM_PRIMARY_PLOT) {
      indicatorHeight = 0f;
    }

    float volumeHeight = volumeRequested ? clamp(available * 0.16f, 30f, 56f) : 0f;
    if (volumeHeight > 0f) {
      float gaps = PANEL_GAP * (indicatorHeight > 0f ? 2f : 1f);
      float primary = available - indicatorHeight - volumeHeight - gaps;
      if (primary < MINIMUM_PRIMARY_PLOT) {
        volumeHeight = 0f;
      }
    }

    float gapCount = (indicatorHeight > 0f ? 1f : 0f) + (volumeHeight > 0f ? 1f : 0f);
    float primaryPlotHeight =
        Math.max(0f, available - indicatorHeight - volumeHeight - PANEL_GAP * gapCount);
    return new PriceChartVerticalBudgetV1(
        topInset, bottomInset, indicatorHeight, volumeHeight, primaryPlotHeight);
  }

  public float topInset() {
    return topInset;
  }

  public float bottomInset() {
    return bottomInset;
  }

  public float indicatorHeight() {
    return indicatorHeight;
  }

  public float volumeHeight() {
    return volumeHeight;
  }

  public float primaryPlotHeight() {
    return primaryPlotHeight;
  }

  private static float clamp(float value, float minimum, float maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }
}
