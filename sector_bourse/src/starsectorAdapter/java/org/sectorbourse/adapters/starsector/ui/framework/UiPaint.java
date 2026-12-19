/*
 * 职责：表达一个矩形表面的填充、边框和透明度，并提交给绘制上下文。
 * 边界：不持有纹理、不读取主题、不访问业务状态。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 可由任意 UiRenderContext 实现的矩形表面样式。 */
public final class UiPaint {
  private final int fillArgb;
  private final int borderArgb;
  private final float borderWidth;
  private final float opacity;

  private UiPaint(int fillArgb, int borderArgb, float borderWidth, float opacity) {
    this.fillArgb = fillArgb;
    this.borderArgb = borderArgb;
    this.borderWidth = requireNonNegative(borderWidth, "borderWidth");
    this.opacity = requireOpacity(opacity);
  }

  /** 创建无填充、无边框的透明表面。 */
  public static UiPaint none() {
    return new UiPaint(0, 0, 0f, 1f);
  }

  /** 创建只填充的矩形表面。 */
  public static UiPaint fill(int argb) {
    return new UiPaint(argb, 0, 0f, 1f);
  }

  /** 创建填充并描边的矩形表面。 */
  public static UiPaint panel(int fillArgb, int borderArgb, float borderWidth) {
    return new UiPaint(fillArgb, borderArgb, borderWidth, 1f);
  }

  /** 返回替换整体透明度后的副本。 */
  public UiPaint opacity(float value) {
    return new UiPaint(fillArgb, borderArgb, borderWidth, value);
  }

  /** 返回替换填充色后的副本。 */
  public UiPaint fillColor(int argb) {
    return new UiPaint(argb, borderArgb, borderWidth, opacity);
  }

  /** 返回替换边框色后的副本。 */
  public UiPaint borderColor(int argb) {
    return new UiPaint(fillArgb, argb, borderWidth, opacity);
  }

  public int fillArgb() {
    return fillArgb;
  }

  public int borderArgb() {
    return borderArgb;
  }

  public float borderWidth() {
    return borderWidth;
  }

  public float opacity() {
    return opacity;
  }

  /** 将表面提交给绘制上下文；空填充和零边框不会产生绘制调用。 */
  public void paint(UiRenderContext context, UiRect bounds) {
    Objects.requireNonNull(context, "context");
    Objects.requireNonNull(bounds, "bounds");
    if (!bounds.isPositive()) {
      return;
    }
    if (fillArgb != 0) {
      context.fill(bounds, fillArgb, opacity);
    }
    if (borderArgb != 0 && borderWidth > 0f) {
      context.stroke(bounds, borderArgb, borderWidth, opacity);
    }
  }

  private static float requireNonNegative(float value, String label) {
    if (Float.isNaN(value) || Float.isInfinite(value) || value < 0f) {
      throw new IllegalArgumentException(label + " must be finite and non-negative");
    }
    return value;
  }

  private static float requireOpacity(float value) {
    if (Float.isNaN(value) || Float.isInfinite(value) || value < 0f || value > 1f) {
      throw new IllegalArgumentException("opacity must be in [0, 1]");
    }
    return value;
  }
}
