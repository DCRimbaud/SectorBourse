/*
 * 职责：为 retained 列表提供可悬停、点击跳转和按住拖动的共享滚动条交互状态。
 * 输入/输出：鼠标坐标、轨道几何与归一化滚动比例，输出滚动目标回调和轨道/滑块绘制。
 * 不变量：拖动期间按比例夹紧在 0..1；滚轮数量统一收敛为有限档位；滑块高度不短于可点击下限。
 * 边界：不拥有业务行集或滚动位置；调用方负责把比例转换为行偏移或像素偏移并刷新内容。
 * 失败语义：非正轨道不处理输入；指数无效时按零处理，不产生越界滚动比例。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 左侧轨道和筛选浮窗共用的可交互滚动条控制器。 */
final class UiScrollbarV1 {
  @FunctionalInterface
  interface FractionConsumer {
    void accept(float fraction);
  }

  static final float TRACK_WIDTH = 5f;
  private static final float MIN_THUMB_HEIGHT = 24f;
  private static final float DRAG_EPSILON = 0.0005f;
  private static final int MAX_WHEEL_NOTCHES = 8;

  private boolean hovered;
  private boolean dragging;
  private float dragOffset;
  private float lastRequestedFraction;

  boolean hovered() {
    return hovered;
  }

  boolean dragging() {
    return dragging;
  }

  void reset() {
    hovered = false;
    dragging = false;
    dragOffset = 0f;
    lastRequestedFraction = 0f;
  }

  /** 更新非拖动状态的悬停态，返回是否发生变化。 */
  boolean updateHover(UiRect hitBounds, float x, float y) {
    boolean next = hitBounds != null && hitBounds.contains(x, y);
    if (hovered == next) {
      return false;
    }
    hovered = next;
    return true;
  }

  /**
   * 处理滚动条按下：滑块内保持抓取偏移，轨道空白处直接把滑块中心跳到指针位置。
   *
   * @return 事件是否由滚动条消费
   */
  boolean handlePointerDown(
      UiRect hitBounds,
      UiRect track,
      float visibleFraction,
      float scrollFraction,
      float x,
      float y,
      FractionConsumer onScroll) {
    Objects.requireNonNull(onScroll, "onScroll");
    if (hitBounds == null
        || track == null
        || !hitBounds.isPositive()
        || !track.isPositive()
        || !hitBounds.contains(x, y)) {
      return false;
    }
    dragging = true;
    hovered = true;
    float visible = clampFraction(visibleFraction);
    float scroll = clampFraction(scrollFraction);
    float thumbHeight = thumbHeight(track, visible);
    float travel = Math.max(1f, track.height() - thumbHeight);
    float thumbTop = track.y() + travel * scroll;
    if (y >= thumbTop && y <= thumbTop + thumbHeight) {
      dragOffset = y - thumbTop;
      lastRequestedFraction = scroll;
    } else {
      dragOffset = thumbHeight * 0.5f;
      lastRequestedFraction = fractionForPointer(track, thumbHeight, y);
      onScroll.accept(lastRequestedFraction);
    }
    return true;
  }

  /** 处理拖动或悬停；拖动时只把归一化目标回传调用方，不直接改业务滚动位置。 */
  boolean handlePointerMove(
      UiRect hitBounds,
      UiRect track,
      float visibleFraction,
      float scrollFraction,
      float x,
      float y,
      FractionConsumer onScroll) {
    Objects.requireNonNull(onScroll, "onScroll");
    if (dragging) {
      if (track == null || !track.isPositive()) {
        dragging = false;
        return true;
      }
      float visible = clampFraction(visibleFraction);
      float thumbHeight = thumbHeight(track, visible);
      float next = fractionForPointer(track, thumbHeight, y);
      if (Math.abs(next - lastRequestedFraction) >= DRAG_EPSILON) {
        lastRequestedFraction = next;
        onScroll.accept(next);
      }
      return true;
    }
    boolean changed = updateHover(hitBounds, x, y);
    return changed || hovered;
  }

  /**
   * 结束拖动并按释放位置刷新悬停态。
   *
   * <p>指针捕获允许在轨道外松手；此时不能继续保留滑块 hover 高亮到下一次鼠标移动， 所以释放点命中轨道才保持 hovered，轨道外释放立即清除。
   */
  boolean handlePointerUp(UiRect hitBounds, float x, float y) {
    if (!dragging) {
      return false;
    }
    dragging = false;
    dragOffset = 0f;
    hovered = hitBounds != null && hitBounds.contains(x, y);
    return true;
  }

  void cancelDrag() {
    dragging = false;
    dragOffset = 0f;
    hovered = false;
  }

  /** 绘制真实可见轨道和滑块；命中区可以比 5px 轨道更宽，但视觉仍保持紧凑。 */
  void paint(UiRenderContext context, UiRect track, float visibleFraction, float scrollFraction) {
    Objects.requireNonNull(context, "context");
    if (track == null || !track.isPositive()) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    float visible = clampFraction(visibleFraction);
    float scroll = clampFraction(scrollFraction);
    float thumbHeight = thumbHeight(track, visible);
    float travel = Math.max(1f, track.height() - thumbHeight);
    float thumbY = track.y() + travel * scroll;
    // 轨道和滑块沿用紧凑切角几何；实际切口会按 5px 可视宽度夹紧，不会撑大滚动条命中区。
    UiRoundedGlassPaintV1.fillArmor(
        context, track, colors.border(), dragging ? 0.52f : 0.32f, TRACK_WIDTH * 0.5f);
    UiRoundedGlassPaintV1.fillArmor(
        context,
        UiRect.of(track.x(), thumbY, track.width(), thumbHeight),
        colors.mutedText(),
        dragging ? 0.96f : hovered ? 0.82f : 0.62f,
        TRACK_WIDTH * 0.5f);
  }

  /**
   * 把宿主滚轮数量归一化为行数。
   *
   * <p>Starsector/LWJGL 在不同输入设备上可能报告 ±1 或 ±120 一类数量；直接乘行数会让一次
   * 滚轮跳完整张表。这里按档位收敛并限制单次最多八档，保证可重复、可预测地遍历所有行。
   */
  static int wheelRows(float wheelDelta, int rowsPerNotch) {
    if (!Float.isFinite(wheelDelta) || wheelDelta == 0f || rowsPerNotch <= 0) {
      return 0;
    }
    float magnitude = Math.abs(wheelDelta);
    float normalized = magnitude > 10f ? magnitude / 120f : magnitude;
    int notches = Math.max(1, Math.min(MAX_WHEEL_NOTCHES, Math.round(normalized)));
    int rows = notches * rowsPerNotch;
    return wheelDelta > 0f ? -rows : rows;
  }

  private float fractionForPointer(UiRect track, float thumbHeight, float pointerY) {
    float travel = Math.max(1f, track.height() - thumbHeight);
    float thumbTop = Math.max(track.y(), Math.min(track.y() + travel, pointerY - dragOffset));
    return clampFraction((thumbTop - track.y()) / travel);
  }

  private static float thumbHeight(UiRect track, float visibleFraction) {
    float scaled = track.height() * visibleFraction;
    return Math.max(Math.min(MIN_THUMB_HEIGHT, track.height()), Math.min(track.height(), scaled));
  }

  private static float clampFraction(float value) {
    if (!Float.isFinite(value)) {
      return 0f;
    }
    return Math.max(0f, Math.min(1f, value));
  }
}
