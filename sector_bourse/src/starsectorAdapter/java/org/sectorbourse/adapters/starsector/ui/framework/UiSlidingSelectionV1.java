/*
 * 职责：为单选分段控件绘制平滑移动的选中高亮，沿用当前帧动画时钟。
 * 边界：只负责高亮矩形插值，不修改按钮布局、命中区或业务状态。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 单选按钮组共享的滑动选中高亮。 */
final class UiSlidingSelectionV1 {
  private static final long SLIDE_NANOS = 180_000_000L;

  private boolean initialized;
  private Object selectionKey;
  private UiRect from = UiRect.EMPTY;
  private UiRect to = UiRect.EMPTY;
  private UiRect lastTarget = UiRect.EMPTY;
  private long startNanos;

  boolean paint(
      UiRenderContext context,
      Object key,
      UiRect target,
      float radius,
      int fillArgb,
      float opacity) {
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(target, "target");
    if (!target.isPositive()) {
      reset();
      return false;
    }
    long now = context.animationTimeNanos();
    if (!initialized) {
      initialized = true;
      selectionKey = key;
      from = target;
      to = target;
      lastTarget = target;
      startNanos = now;
      return paintRect(context, target, radius, fillArgb, opacity, false);
    }
    if (!Objects.equals(selectionKey, key)) {
      from = currentRect(now);
      to = target;
      lastTarget = target;
      selectionKey = key;
      startNanos = now;
    } else if (!target.equals(lastTarget)) {
      // 同一选中项因视口尺寸变化而移动时直接贴齐，避免缩放期间产生吸附动画。
      from = target;
      to = target;
      lastTarget = target;
      startNanos = now;
    }
    return paintRect(context, currentRect(now), radius, fillArgb, opacity, isAnimating(now));
  }

  boolean paintTransition(
      UiRenderContext context,
      Object key,
      UiRect fromBounds,
      UiRect targetBounds,
      long startTimeNanos,
      float radius,
      int fillArgb,
      float opacity) {
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(fromBounds, "fromBounds");
    Objects.requireNonNull(targetBounds, "targetBounds");
    if (!targetBounds.isPositive()) {
      reset();
      return false;
    }
    initialized = true;
    selectionKey = key;
    from = fromBounds.isPositive() ? fromBounds : targetBounds;
    to = targetBounds;
    lastTarget = targetBounds;
    startNanos = startTimeNanos == Long.MIN_VALUE ? context.animationTimeNanos() : startTimeNanos;
    long now = context.animationTimeNanos();
    return paintRect(context, currentRect(now), radius, fillArgb, opacity, isAnimating(now));
  }

  void reset() {
    initialized = false;
    selectionKey = null;
    from = UiRect.EMPTY;
    to = UiRect.EMPTY;
    lastTarget = UiRect.EMPTY;
    startNanos = 0L;
  }

  boolean hasTransientAnimation(long nowNanos) {
    return initialized && isAnimating(nowNanos);
  }

  private boolean paintRect(
      UiRenderContext context,
      UiRect rect,
      float radius,
      int fillArgb,
      float opacity,
      boolean animating) {
    if (rect.isPositive()) {
      // 滑动选中块与普通按钮共用同一套实体装甲倒角；外圈使用压暗的语义色而不是另叠一条 1px 轮廓，
      // 这样动画停在中途时也不会出现两个错位的细线框。
      float large = UiRoundedGlassPaintV1.armorLargeCut(rect, radius);
      float small = UiRoundedGlassPaintV1.armorSmallCut(large);
      UiRoundedGlassPaintV1.fillArmorControl(
          context,
          rect,
          large,
          small,
          large,
          small,
          fillArgb,
          opacity,
          darken(fillArgb, 0.18f),
          0.45f * opacity);
    }
    return animating;
  }

  private static int darken(int argb, float amount) {
    float ratio = Math.max(0f, Math.min(1f, amount));
    int red = Math.round(((argb >> 16) & 0xff) * (1f - ratio));
    int green = Math.round(((argb >> 8) & 0xff) * (1f - ratio));
    int blue = Math.round((argb & 0xff) * (1f - ratio));
    return 0xff000000 | (red << 16) | (green << 8) | blue;
  }

  private boolean isAnimating(long now) {
    long elapsed = now - startNanos;
    return elapsed >= 0L && elapsed < SLIDE_NANOS;
  }

  private UiRect currentRect(long now) {
    long elapsed = now - startNanos;
    if (elapsed <= 0L) {
      return from;
    }
    if (elapsed >= SLIDE_NANOS) {
      return to;
    }
    float progress = elapsed / (float) SLIDE_NANOS;
    float eased = 1f - (1f - progress) * (1f - progress) * (1f - progress);
    return UiRect.of(
        lerp(from.x(), to.x(), eased),
        lerp(from.y(), to.y(), eased),
        lerp(from.width(), to.width(), eased),
        lerp(from.height(), to.height(), eased));
  }

  private static float lerp(float from, float to, float progress) {
    return from + (to - from) * progress;
  }
}
