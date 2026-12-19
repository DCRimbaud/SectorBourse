/*
 * 职责：维护可重定向的标量过渡，供透明度、发光、位移和缩放使用。
 * 输入/输出：目标值和帧时间输入，当前值、进度和是否仍在动画输出。
 * 不变量：值为有限数，时间非负；重定向从当前值开始，不跳到旧目标。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 单个数值的短生命周期动画状态。 */
public final class UiAnimatedFloat {
  private final float durationSeconds;
  private final UiEasing easing;
  private float startValue;
  private float targetValue;
  private float currentValue;
  private float elapsedSeconds;
  private boolean animating;

  /** 创建立即处于目标值的动画。 */
  public UiAnimatedFloat(float initialValue, float durationSeconds, UiEasing easing) {
    requireFinite(initialValue, "initialValue");
    this.durationSeconds = requireNonNegative(durationSeconds, "durationSeconds");
    this.easing = Objects.requireNonNull(easing, "easing");
    this.startValue = initialValue;
    this.targetValue = initialValue;
    this.currentValue = initialValue;
  }

  /** 重定向到新目标；相同目标不重置正在进行的过渡。 */
  public void animateTo(float target) {
    requireFinite(target, "target");
    if (Float.compare(targetValue, target) == 0 && animating) {
      return;
    }
    startValue = currentValue;
    targetValue = target;
    elapsedSeconds = 0f;
    animating = Float.compare(startValue, targetValue) != 0 && durationSeconds > 0f;
    if (!animating) {
      currentValue = targetValue;
    }
  }

  /** 立即跳到目标值并结束当前过渡。 */
  public void snapTo(float value) {
    requireFinite(value, "value");
    startValue = value;
    targetValue = value;
    currentValue = value;
    elapsedSeconds = 0f;
    animating = false;
  }

  /** 推进动画；返回本帧是否改变了当前值。 */
  public boolean advance(float deltaSeconds) {
    if (Float.isNaN(deltaSeconds) || Float.isInfinite(deltaSeconds) || deltaSeconds < 0f) {
      throw new IllegalArgumentException("deltaSeconds must be finite and non-negative");
    }
    if (!animating || deltaSeconds == 0f) {
      return false;
    }
    elapsedSeconds = Math.min(durationSeconds, elapsedSeconds + deltaSeconds);
    float progress = durationSeconds == 0f ? 1f : elapsedSeconds / durationSeconds;
    float eased = easing.apply(UiEasing.clampProgress(progress));
    currentValue = startValue + (targetValue - startValue) * eased;
    if (progress >= 1f) {
      currentValue = targetValue;
      animating = false;
    }
    return true;
  }

  public float value() {
    return currentValue;
  }

  public float targetValue() {
    return targetValue;
  }

  public float progress() {
    return durationSeconds == 0f ? 1f : elapsedSeconds / durationSeconds;
  }

  public boolean isAnimating() {
    return animating;
  }

  private static void requireFinite(float value, String label) {
    if (Float.isNaN(value) || Float.isInfinite(value)) {
      throw new IllegalArgumentException(label + " must be finite");
    }
  }

  private static float requireNonNegative(float value, String label) {
    requireFinite(value, label);
    if (value < 0f) {
      throw new IllegalArgumentException(label + " must be non-negative");
    }
    return value;
  }
}
