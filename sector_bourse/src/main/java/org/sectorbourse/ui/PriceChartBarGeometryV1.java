/*
 * 职责：统一计算 K 线、成交量柱和周期指标共享的横向间距、右对齐中心点与实体宽度。
 * 输入输出：画布宽度、可见点数、样本索引产生确定像素几何；不读取市场值或绘制状态。
 * 边界：只服务按样本等距排列的日 K/周 K 视图，不负责价格轴、时间轴或鼠标业务解释。
 * 失败语义：非有限或非正画布、非正点数、越界索引直接拒绝，避免中心线与实体静默错位。
 * 最近修改：2026-12-27。
 */
package org.sectorbourse.ui;

/** 交易图表共享的等距横向几何。 */
public final class PriceChartBarGeometryV1 {
  /** 单根蜡烛中心距上限；真实历史不足一屏时维持稳定的最小阅读密度。 */
  public static final float MAX_BAR_SPACING = 40f;

  /** 实体占中心距的比例；贴近真实 K 线相邻实体几乎相接的密度，同时保留细暗缝。 */
  public static final float CANDLE_BODY_FILL_RATIO = 0.76f;

  /** 成交量柱略窄于蜡烛实体，保持与 K 线的从属关系。 */
  public static final float VOLUME_BAR_FILL_RATIO = 0.64f;

  // 最大宽度必须由最大中心距按同一比例推导，禁止另设更小的绝对像素上限。
  public static final float MAX_CANDLE_BODY_WIDTH = MAX_BAR_SPACING * CANDLE_BODY_FILL_RATIO;
  public static final float MAX_VOLUME_BAR_WIDTH = MAX_BAR_SPACING * VOLUME_BAR_FILL_RATIO;
  public static final float MIN_CANDLE_BODY_WIDTH = 2f;
  public static final float MIN_VOLUME_BAR_WIDTH = 1f;

  private PriceChartBarGeometryV1() {}

  /** 返回一个可见样本占用的横向步长；历史不足时封顶并靠右排列。 */
  public static float spacing(float chartWidth, int visibleCount) {
    requirePositiveFinite(chartWidth, "chartWidth");
    if (visibleCount <= 0) {
      throw new IllegalArgumentException("visibleCount must be positive");
    }
    return Math.min(chartWidth / visibleCount, MAX_BAR_SPACING);
  }

  /** 返回指定样本的柱中心 X；所有图表覆盖层必须使用同一中心。 */
  public static float centerX(float chartX, float chartWidth, int visibleCount, int index) {
    requireFinite(chartX, "chartX");
    if (index < 0 || index >= visibleCount) {
      throw new IllegalArgumentException("index must be inside the visible window");
    }
    float step = spacing(chartWidth, visibleCount);
    float startX = chartX + chartWidth - step * visibleCount;
    return startX + step * (index + 0.5f);
  }

  /** 返回蜡烛实体宽度；中心距离不变，只减少相邻实体之间的空白。 */
  public static float candleBodyWidth(float spacing) {
    return boundedWidth(
        spacing,
        CANDLE_BODY_FILL_RATIO,
        MIN_CANDLE_BODY_WIDTH,
        MAX_CANDLE_BODY_WIDTH,
        "candle spacing");
  }

  /** 返回成交量柱宽度；与蜡烛共享步长，但保留稍大的视觉间隔。 */
  public static float volumeBarWidth(float spacing) {
    return boundedWidth(
        spacing,
        VOLUME_BAR_FILL_RATIO,
        MIN_VOLUME_BAR_WIDTH,
        MAX_VOLUME_BAR_WIDTH,
        "volume spacing");
  }

  private static float boundedWidth(
      float spacing, float fillRatio, float minimum, float maximum, String label) {
    requirePositiveFinite(spacing, label);
    return Math.max(minimum, Math.min(maximum, spacing * fillRatio));
  }

  private static void requirePositiveFinite(float value, String label) {
    requireFinite(value, label);
    if (value <= 0f) {
      throw new IllegalArgumentException(label + " must be positive");
    }
  }

  private static void requireFinite(float value, String label) {
    if (!Float.isFinite(value)) {
      throw new IllegalArgumentException(label + " must be finite");
    }
  }
}
