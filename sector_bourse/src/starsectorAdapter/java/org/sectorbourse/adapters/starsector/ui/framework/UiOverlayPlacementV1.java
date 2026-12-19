/*
 * 职责：为锚定 Popover/Tooltip 计算视口内的上下翻转和水平夹紧边界。
 * 边界：只做几何计算，不读取锚点控件、焦点或业务状态。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** retained 浮层的确定性锚点放置。 */
public final class UiOverlayPlacementV1 {
  private UiOverlayPlacementV1() {}

  /**
   * 优先放在锚点下方；下方空间不足时翻到上方，最终夹紧到视口。
   *
   * @param viewport 根视口
   * @param anchor 锚点逻辑边界
   * @param requestedWidth 请求宽度
   * @param requestedHeight 请求高度
   * @param gap 锚点与浮层间距
   * @return 视口内的最终边界
   */
  public static UiRect belowOrAbove(
      UiRect viewport, UiRect anchor, float requestedWidth, float requestedHeight, float gap) {
    Objects.requireNonNull(viewport, "viewport");
    Objects.requireNonNull(anchor, "anchor");
    if (!viewport.isPositive()) {
      throw new IllegalArgumentException("viewport must have positive area");
    }
    requirePositiveFinite(requestedWidth, "requestedWidth");
    requirePositiveFinite(requestedHeight, "requestedHeight");
    if (!Float.isFinite(gap) || gap < 0f) {
      throw new IllegalArgumentException("gap must be finite and non-negative");
    }
    float width = Math.min(requestedWidth, viewport.width());
    float height = Math.min(requestedHeight, viewport.height());
    float maximumX = Math.max(viewport.x(), viewport.right() - width);
    float x = clamp(anchor.x(), viewport.x(), maximumX);
    float below = anchor.bottom() + gap;
    float above = anchor.y() - gap - height;
    float y;
    if (below + height <= viewport.bottom()) {
      y = below;
    } else if (above >= viewport.y()) {
      y = above;
    } else {
      y = clamp(above, viewport.y(), Math.max(viewport.y(), viewport.bottom() - height));
    }
    return UiRect.of(x, y, width, height);
  }

  private static float clamp(float value, float minimum, float maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }

  private static void requirePositiveFinite(float value, String field) {
    if (!Float.isFinite(value) || value <= 0f) {
      throw new IllegalArgumentException(field + " must be positive and finite");
    }
  }
}
