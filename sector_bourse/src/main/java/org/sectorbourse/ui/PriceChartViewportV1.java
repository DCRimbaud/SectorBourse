/*
 * 职责：以纯值对象管理 K 线图的可见样本范围、缩放倍率、历史回看和跟随最新状态。
 * 输入/输出：总样本数、期望可见数和平移/缩放操作输出新的不可变 viewport。
 * 不变量：可见范围始终位于 [0,totalPoints]；可见数受 8 点和实际总量约束；操作不得修改市场或持久化状态。
 * 失败语义：负数或非有限输入不进入模型；整数运算全部使用 long 中间值防止溢出。
 * 最近修改：2026-12-10。
 */
package org.sectorbourse.ui;

import java.util.Objects;

/** 交易图表使用的不可变可见窗口。 */
public final class PriceChartViewportV1 {
  /** 最小可读样本数；继续缩小不会改善蜡烛和命中区域。 */
  public static final int MIN_VISIBLE_POINTS = 20;

  /** 新打开图表时的默认可见样本数；完整历史按交易终端的高密度窗口显示约一百余根。 */
  public static final int DEFAULT_VISIBLE_POINTS = 120;

  /** 单次滚轮缩放的可见样本变化比例，避免半个窗口一跳。 */
  private static final double ZOOM_STEP_RATIO = 0.10d;

  /** 当前数据源总样本数。 */
  private final int totalPoints;

  /** 当前希望显示的样本数；总量不足时实际窗口会更小。 */
  private final int visiblePoints;

  /** 可见窗口右边界，采用半开区间。 */
  private final int endExclusive;

  private PriceChartViewportV1(int totalPoints, int visiblePoints, int endExclusive) {
    this.totalPoints = totalPoints;
    this.visiblePoints = visiblePoints;
    this.endExclusive = endExclusive;
  }

  /** 创建默认跟随最新点的视口。 */
  public static PriceChartViewportV1 initial(int totalPoints) {
    return create(totalPoints, DEFAULT_VISIBLE_POINTS);
  }

  /** 创建指定目标可见数的视口；结果始终贴合最新点并自动处理总量不足。 */
  public static PriceChartViewportV1 create(int totalPoints, int preferredVisiblePoints) {
    requireNonNegative(totalPoints, "totalPoints");
    if (preferredVisiblePoints <= 0) {
      throw new IllegalArgumentException("preferredVisiblePoints must be positive");
    }
    int visible = Math.max(MIN_VISIBLE_POINTS, preferredVisiblePoints);
    return new PriceChartViewportV1(totalPoints, visible, totalPoints);
  }

  /**
   * 在数据源追加或缩短后返回新视口。
   *
   * <p>原视口位于最新点时继续自动跟随；用户已经回看历史时保持右边界，不因后台新 tick 把画面强行拉回最新。
   */
  public PriceChartViewportV1 withTotalPoints(int nextTotalPoints) {
    requireNonNegative(nextTotalPoints, "nextTotalPoints");
    if (nextTotalPoints == totalPoints) {
      return this;
    }
    boolean followsLatest = isAtLatest();
    int nextVisible = visiblePoints;
    int nextEnd = followsLatest ? nextTotalPoints : Math.min(endExclusive, nextTotalPoints);
    nextEnd = Math.max(Math.min(nextVisible, nextTotalPoints), nextEnd);
    return new PriceChartViewportV1(nextTotalPoints, nextVisible, nextEnd);
  }

  /** 向更早数据平移指定样本数；非法或零步长返回当前实例。 */
  public PriceChartViewportV1 panOlder(int points) {
    if (points <= 0 || !canPanOlder()) {
      return this;
    }
    long nextEnd = (long) endExclusive - points;
    return new PriceChartViewportV1(
        totalPoints, visiblePoints, (int) Math.max(visiblePointCount(), nextEnd));
  }

  /** 向更新数据平移指定样本数；越界时仍返回合法窗口。 */
  public PriceChartViewportV1 panNewer(int points) {
    if (points <= 0 || !canPanNewer()) {
      return this;
    }
    long nextEnd = (long) endExclusive + points;
    return new PriceChartViewportV1(
        totalPoints, visiblePoints, (int) Math.min(totalPoints, nextEnd));
  }

  /** 放大到更少样本，最小为 {@link #MIN_VISIBLE_POINTS}。 */
  public PriceChartViewportV1 zoomIn() {
    return zoomAt(0.5f, true);
  }

  /** 缩小到更多样本，最大为当前总量。 */
  public PriceChartViewportV1 zoomOut() {
    return zoomAt(0.5f, false);
  }

  /**
   * 以鼠标在可见窗口中的相对位置为锚点缩放。
   *
   * <p>锚点保留玩家正在查看的蜡烛，而不是每次都围绕窗口中心缩放；锚点位于最右侧时仍保持最新跟随。
   *
   * @param anchorRatio 0 表示最左侧，1 表示最右侧
   * @param zoomIn true 放大，false 缩小
   * @return 新的合法视口；没有可缩放空间时返回当前实例
   */
  public PriceChartViewportV1 zoomAt(float anchorRatio, boolean zoomIn) {
    if (!Float.isFinite(anchorRatio)) {
      throw new IllegalArgumentException("anchorRatio must be finite");
    }
    float anchor = Math.max(0f, Math.min(1f, anchorRatio));
    int currentVisible = visiblePointCount();
    int step = Math.max(1, (int) Math.round(currentVisible * ZOOM_STEP_RATIO));
    int nextVisible =
        zoomIn
            ? Math.max(MIN_VISIBLE_POINTS, currentVisible - step)
            : Math.min(totalPoints, currentVisible + step);
    return withVisiblePoints(nextVisible, anchor);
  }

  /** 保持当前缩放并重新贴合最新点。 */
  public PriceChartViewportV1 followLatest() {
    return endExclusive == totalPoints
        ? this
        : new PriceChartViewportV1(totalPoints, visiblePoints, totalPoints);
  }

  /** 恢复默认可见样本数并贴合最新点。 */
  public PriceChartViewportV1 reset() {
    return create(totalPoints, DEFAULT_VISIBLE_POINTS);
  }

  /** 返回数据源总样本数。 */
  public int totalPoints() {
    return totalPoints;
  }

  /** 返回当前配置的目标可见数，可能大于实际可见数。 */
  public int configuredVisiblePoints() {
    return visiblePoints;
  }

  /** 返回实际可见样本数。 */
  public int visiblePointCount() {
    return Math.min(visiblePoints, totalPoints);
  }

  /** 返回可见窗口起始索引。 */
  public int startIndex() {
    return endExclusive - visiblePointCount();
  }

  /** 返回可见窗口半开区间右边界。 */
  public int endExclusive() {
    return endExclusive;
  }

  /** 判断当前窗口是否贴合最新样本。 */
  public boolean isAtLatest() {
    return endExclusive == totalPoints;
  }

  /** 判断是否还能向更早数据平移。 */
  public boolean canPanOlder() {
    return startIndex() > 0;
  }

  /** 判断是否还能向更新数据平移。 */
  public boolean canPanNewer() {
    return endExclusive < totalPoints;
  }

  /** 判断当前是否还能放大。 */
  public boolean canZoomIn() {
    return visiblePointCount() > MIN_VISIBLE_POINTS;
  }

  /** 判断当前是否还能缩小。 */
  public boolean canZoomOut() {
    return visiblePointCount() < totalPoints;
  }

  private PriceChartViewportV1 withVisiblePoints(int nextVisiblePoints, float anchorRatio) {
    int clamped = clampVisible(totalPoints, nextVisiblePoints);
    if (clamped == visiblePoints) {
      return this;
    }
    int currentStart = startIndex();
    float anchor = Math.max(0f, Math.min(1f, anchorRatio));
    float anchorIndex = currentStart + Math.max(0, visiblePointCount() - 1) * anchor;
    int nextStart = Math.round(anchorIndex - Math.max(0, clamped - 1) * anchor);
    nextStart = Math.min(Math.max(0, totalPoints - clamped), nextStart);
    int nextEnd = nextStart + clamped;
    if (isAtLatest() && anchor >= 0.95f) {
      nextEnd = totalPoints;
    }
    return new PriceChartViewportV1(totalPoints, clamped, nextEnd);
  }

  private static int clampVisible(int totalPoints, int requested) {
    if (totalPoints == 0) {
      return 0;
    }
    int minimum = Math.min(MIN_VISIBLE_POINTS, totalPoints);
    return Math.max(minimum, Math.min(totalPoints, requested));
  }

  private static void requireNonNegative(int value, String name) {
    if (value < 0) {
      throw new IllegalArgumentException(name + " must be non-negative");
    }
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
        && visiblePoints == that.visiblePoints
        && endExclusive == that.endExclusive;
  }

  @Override
  public int hashCode() {
    return Objects.hash(totalPoints, visiblePoints, endExclusive);
  }
}
