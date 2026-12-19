/*
 * 职责：提供纵向约束容器，委托共享引擎测量和分配子节点 bounds。
 * 边界：不解释子组件内容，不接受自由坐标或业务状态。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 纵向约束容器；子节点位置由 Column 布局阶段统一分配。 */
public final class Column extends UiContainer {
  /** 使用默认样式创建列。 */
  public Column(UiNode... children) {
    this(UiStyle.of(), children);
  }

  /** 使用显式样式创建列。 */
  public Column(UiStyle style, UiNode... children) {
    super(style, children);
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return LinearLayoutEngine.measure(this, widthSpec, heightSpec, false);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    return LinearLayoutEngine.measure(this, widthSpec, heightSpec, false, context);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    LinearLayoutEngine.arrange(this, assignedBounds, false);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    LinearLayoutEngine.arrange(this, assignedBounds, false, context);
  }
}
