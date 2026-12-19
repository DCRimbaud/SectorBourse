/*
 * 职责：提供横向约束容器，委托共享引擎测量和分配子节点 bounds。
 * 边界：不解释子组件内容，不接受自由坐标或业务状态。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

/** 横向约束容器；子节点位置由 Row 布局阶段统一分配。 */
public final class Row extends UiContainer {
  private boolean buttonGroup;

  /** 使用默认样式创建行。 */
  public Row(UiNode... children) {
    this(UiStyle.of(), children);
  }

  /** 使用显式样式创建行。 */
  public Row(UiStyle style, UiNode... children) {
    super(style, children);
  }

  void setButtonGroup(boolean value) {
    buttonGroup = value;
    invalidate(bounds());
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return LinearLayoutEngine.measure(this, widthSpec, heightSpec, true);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    return LinearLayoutEngine.measure(this, widthSpec, heightSpec, true, context);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    LinearLayoutEngine.arrange(this, assignedBounds, true);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    LinearLayoutEngine.arrange(this, assignedBounds, true, context);
  }

  @Override
  public void paint(UiRenderContext context) {
    if (buttonGroup && bounds().isPositive()) {
      UiRoundedGlassPaintV1.groove(
          context, bounds(), Math.max(1f, UiRoundedGlassPaintV1.controlRadius(context)));
    }
    super.paint(context);
  }
}
