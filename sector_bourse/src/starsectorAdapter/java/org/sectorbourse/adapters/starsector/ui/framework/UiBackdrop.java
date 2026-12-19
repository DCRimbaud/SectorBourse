/*
 * 职责：组合静态星云底图和低开销视差星光层。
 * 边界：不加载资源、不计算像素；每帧只提交一到两个纹理四边形。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;
import java.util.Optional;

/** 整体界面背景的低开销视觉组件。 */
public final class UiBackdrop {
  private final UiTexture base;
  private final Optional<UiTexture> accent;
  private final float driftSpeed;
  private final float driftAmplitude;
  private float elapsedSeconds;

  private UiBackdrop(
      UiTexture base, Optional<UiTexture> accent, float driftSpeed, float driftAmplitude) {
    this.base = Objects.requireNonNull(base, "base");
    this.accent = Objects.requireNonNull(accent, "accent");
    this.driftSpeed = requireFiniteNonNegative(driftSpeed, "driftSpeed");
    this.driftAmplitude = requireFraction(driftAmplitude, "driftAmplitude");
  }

  /** 创建只有静态底图的背景。 */
  public static UiBackdrop staticBackdrop(UiTexture base) {
    return new UiBackdrop(base, Optional.empty(), 0f, 0f);
  }

  /** 创建底图加缓慢视差层的背景。 */
  public static UiBackdrop parallax(
      UiTexture base, UiTexture accent, float driftSpeed, float driftAmplitude) {
    return new UiBackdrop(
        base, Optional.of(Objects.requireNonNull(accent, "accent")), driftSpeed, driftAmplitude);
  }

  /** 推进低频漂移；不做任何像素级 CPU 计算。 */
  public void advance(float deltaSeconds) {
    if (Float.isNaN(deltaSeconds) || Float.isInfinite(deltaSeconds) || deltaSeconds < 0f) {
      throw new IllegalArgumentException("deltaSeconds must be finite and non-negative");
    }
    elapsedSeconds = (elapsedSeconds + deltaSeconds) % 10000f;
  }

  /** 绘制背景；accent 只移动少量像素并裁剪在 bounds 内。 */
  public void paint(UiRenderContext context, UiRect bounds) {
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(bounds, "bounds");
    if (!bounds.isPositive()) {
      return;
    }
    context.pushClip(bounds);
    try {
      base.paint(context, bounds);
      if (accent.isPresent()) {
        float amplitude = bounds.width() * driftAmplitude;
        float shift = (float) Math.sin(elapsedSeconds * driftSpeed) * amplitude;
        UiRect target =
            UiRect.hostBounds(
                bounds.x() - amplitude + shift,
                bounds.y() - amplitude * 0.15f,
                bounds.width() + amplitude * 2f,
                bounds.height() + amplitude * 0.3f);
        accent.get().paint(context, target);
      }
    } finally {
      context.popClip();
    }
  }

  private static float requireFiniteNonNegative(float value, String label) {
    if (Float.isNaN(value) || Float.isInfinite(value) || value < 0f) {
      throw new IllegalArgumentException(label + " must be finite and non-negative");
    }
    return value;
  }

  private static float requireFraction(float value, String label) {
    if (Float.isNaN(value) || Float.isInfinite(value) || value < 0f || value > 0.5f) {
      throw new IllegalArgumentException(label + " must be in [0, 0.5]");
    }
    return value;
  }
}
