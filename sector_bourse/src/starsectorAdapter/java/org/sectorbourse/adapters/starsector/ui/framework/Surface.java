/*
 * 职责：实现可绘制的矩形叶子节点。
 * 边界：测量只依赖 style；绘制只提交 UiPaint，不读取业务状态。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 一个没有子节点的可绘制表面。 */
public final class Surface extends UiNode {
  private final UiPaint paint;

  /** 创建固定尺寸表面。 */
  public Surface(int width, int height, UiPaint paint) {
    this(UiStyle.fixed(width, height), paint);
  }

  /** 使用显式布局样式创建表面。 */
  public Surface(UiStyle style, UiPaint paint) {
    super(style);
    this.paint = Objects.requireNonNull(paint, "paint");
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    int desiredWidth = style().hasFixedWidth() ? style().fixedWidth() : 0;
    int desiredHeight = style().hasFixedHeight() ? style().fixedHeight() : 0;
    return UiSizing.resolve(style(), widthSpec, heightSpec, desiredWidth, desiredHeight);
  }

  @Override
  public void paint(UiRenderContext context) {
    paint.paint(context, bounds());
  }
}
