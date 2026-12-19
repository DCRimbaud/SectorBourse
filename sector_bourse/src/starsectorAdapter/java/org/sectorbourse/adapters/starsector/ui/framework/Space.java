/*
 * 职责：提供不绘制、不交互的空白布局叶子。
 * 边界：尺寸只来自 style 和父级约束；不承载业务值或视觉内容。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 仅参与布局、不绘制内容的空白叶子节点。 */
public final class Space extends UiNode {
  /** 创建默认空白节点，尺寸由父布局和样式决定。 */
  public Space() {
    this(UiStyle.of());
  }

  /** 创建固定尺寸空白节点。 */
  public Space(int width, int height) {
    this(UiStyle.fixed(width, height));
  }

  /** 使用显式布局样式创建空白节点。 */
  public Space(UiStyle style) {
    super(style);
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    int desiredWidth = style().hasFixedWidth() ? style().fixedWidth() : 0;
    int desiredHeight = style().hasFixedHeight() ? style().fixedHeight() : 0;
    return UiSizing.resolve(style(), widthSpec, heightSpec, desiredWidth, desiredHeight);
  }
}
