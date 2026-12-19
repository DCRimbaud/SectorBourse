/*
 * 职责：绘制并命中加号、减号或方向符号按钮，维护按压与启用状态。
 * 输入/输出：符号、颜色和动作输出一个 retained 叶子节点；指针或键盘触发一次动作。
 * 不变量：禁用节点不激活；按下后只有仍在节点内的释放才激活；符号不依赖字体基线。
 * 边界：不读取业务状态、不排序、不创建 Tooltip/Label，也不执行交易或钱包命令。
 * 失败语义：非法符号、颜色透明度或动作立即拒绝；节点失败不修改外部业务状态。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 由共享 GL/Java2D 后端绘制的符号按钮。 */
public final class GlyphButton extends UiNode {
  /** 当前支持的稳定符号。 */
  public enum Kind {
    PLUS,
    MINUS,
    LEFT,
    RIGHT
  }

  /** 一次符号按钮激活。 */
  @FunctionalInterface
  public interface Activation {
    void activate();
  }

  private final String id;
  private Kind kind;
  private int colorArgb;
  private float opacity;
  private final float strokeWidth;
  private final Activation activation;
  private boolean enabled;
  private boolean pressed;

  /** 创建固定大小的符号按钮。 */
  public GlyphButton(
      String id,
      int width,
      int height,
      Kind kind,
      int colorArgb,
      float opacity,
      float strokeWidth,
      Activation activation) {
    super(UiStyle.fixed(width, height));
    String checkedId = Objects.requireNonNull(id, "id").trim();
    if (checkedId.isEmpty() || checkedId.length() > 96) {
      throw new IllegalArgumentException("id must contain 1 to 96 characters");
    }
    if (!Float.isFinite(opacity) || opacity < 0f || opacity > 1f) {
      throw new IllegalArgumentException("opacity must be finite and in [0, 1]");
    }
    if (!Float.isFinite(strokeWidth) || strokeWidth <= 0f) {
      throw new IllegalArgumentException("strokeWidth must be finite and positive");
    }
    this.id = checkedId;
    this.kind = Objects.requireNonNull(kind, "kind");
    this.colorArgb = colorArgb;
    this.opacity = opacity;
    this.strokeWidth = strokeWidth;
    this.activation = Objects.requireNonNull(activation, "activation");
    enabled = true;
  }

  public String id() {
    return id;
  }

  public Kind kind() {
    return kind;
  }

  public void setKind(Kind value) {
    Kind next = Objects.requireNonNull(value, "value");
    if (kind == next) {
      return;
    }
    kind = next;
    invalidate(bounds());
  }

  public void setColorArgb(int value) {
    if (colorArgb == value) {
      return;
    }
    colorArgb = value;
    invalidate(bounds());
  }

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean value) {
    if (enabled == value) {
      return;
    }
    enabled = value;
    pressed = false;
    invalidate(bounds());
  }

  public boolean isPressed() {
    return pressed;
  }

  @Override
  protected void onPointerCaptureCancelled() {
    if (!pressed) {
      return;
    }
    pressed = false;
    invalidate(bounds());
  }

  @Override
  protected void onPointerExit() {
    if (!pressed) {
      return;
    }
    pressed = false;
    invalidate(bounds());
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return UiSizing.resolve(
        style(),
        widthSpec,
        heightSpec,
        style().hasFixedWidth() ? style().fixedWidth() : 0,
        style().hasFixedHeight() ? style().fixedHeight() : 0);
  }

  @Override
  public void paint(UiRenderContext context) {
    if (!enabled || !bounds().isPositive()) {
      return;
    }
    float centerX = bounds().x() + bounds().width() * 0.5f;
    float centerY = bounds().y() + bounds().height() * 0.5f;
    float extent = Math.max(2f, Math.min(bounds().width(), bounds().height()) * 0.20f);
    float alpha = opacity * (pressed ? 1f : 0.92f);
    paintHorizontal(context, centerX, centerY, extent, alpha);
    if (kind == Kind.PLUS) {
      paintVertical(context, centerX, centerY, extent, alpha);
    } else if (kind == Kind.LEFT || kind == Kind.RIGHT) {
      paintChevron(context, centerX, centerY, extent, alpha, kind == Kind.RIGHT);
    }
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (!enabled) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN
        && bounds().contains(event.x(), event.y())) {
      pressed = true;
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP && pressed) {
      boolean activate = bounds().contains(event.x(), event.y());
      pressed = false;
      invalidate(bounds());
      if (activate) {
        activation.activate();
      }
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.KEY_DOWN
        && (event.keyCode() == UiInputEventV1.KEY_ENTER
            || event.keyCode() == UiInputEventV1.KEY_SPACE)) {
      activation.activate();
      return true;
    }
    return false;
  }

  private void paintHorizontal(
      UiRenderContext context, float centerX, float centerY, float extent, float alpha) {
    context.fill(
        UiRect.of(centerX - extent, centerY - strokeWidth * 0.5f, extent * 2f, strokeWidth),
        colorArgb,
        alpha);
  }

  private void paintVertical(
      UiRenderContext context, float centerX, float centerY, float extent, float alpha) {
    context.fill(
        UiRect.of(centerX - strokeWidth * 0.5f, centerY - extent, strokeWidth, extent * 2f),
        colorArgb,
        alpha);
  }

  private void paintChevron(
      UiRenderContext context,
      float centerX,
      float centerY,
      float extent,
      float alpha,
      boolean right) {
    // 方向符由五条等宽竖线组成，避免依赖字体 Unicode 箭头和宿主基线。
    int steps = 5;
    for (int step = 0; step < steps; step++) {
      float ratio = step / (float) (steps - 1);
      float x =
          right ? centerX - extent + ratio * extent * 2f : centerX + extent - ratio * extent * 2f;
      float halfHeight = extent * ratio;
      context.fill(
          UiRect.of(x - strokeWidth * 0.5f, centerY - halfHeight, strokeWidth, halfHeight * 2f),
          colorArgb,
          alpha);
    }
  }
}
