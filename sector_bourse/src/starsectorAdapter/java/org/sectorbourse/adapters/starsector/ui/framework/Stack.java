/*
 * 职责：按子节点顺序叠放内容，顺序即 z-order。
 * 边界：浮层、tooltip 和拖拽的位置由白名单和父内容区约束决定。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.List;

/** 子节点顺序即绘制层级的叠放容器。 */
public final class Stack extends UiContainer {
  /** 使用默认样式创建叠放容器。 */
  public Stack(UiNode... children) {
    this(UiStyle.of(), children);
  }

  /** 使用显式样式创建叠放容器；靠后的子节点位于更高层。 */
  public Stack(UiStyle style, UiNode... children) {
    super(style, children);
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    int padding = style().padding();
    int innerWidth = UiBoxes.contentLimit(widthSpec, padding);
    int innerHeight = UiBoxes.contentLimit(heightSpec, padding);
    int maxWidth = 0;
    int maxHeight = 0;
    List<UiNode> children = children();
    for (UiNode child : children) {
      MeasureResult childSize =
          child.measure(
              specFor(child.style(), innerWidth, true),
              specFor(child.style(), innerHeight, false),
              context);
      maxWidth = Math.max(maxWidth, UiSizing.clampToStyle(child.style(), childSize.width(), true));
      maxHeight =
          Math.max(maxHeight, UiSizing.clampToStyle(child.style(), childSize.height(), false));
    }
    return UiSizing.resolve(
        style(),
        widthSpec,
        heightSpec,
        UiBoxes.safeAdd(maxWidth, UiBoxes.safeAdd(padding, padding)),
        UiBoxes.safeAdd(maxHeight, UiBoxes.safeAdd(padding, padding)));
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int padding = style().padding();
    UiBoxes.Box content = UiBoxes.contentBox(assignedBounds, padding);
    for (UiNode child : children()) {
      MeasureResult measured =
          child.measure(
              specFor(child.style(), content.width(), true),
              specFor(child.style(), content.height(), false),
              context);
      int childWidth =
          Math.min(content.width(), UiSizing.clampToStyle(child.style(), measured.width(), true));
      int childHeight =
          Math.min(
              content.height(), UiSizing.clampToStyle(child.style(), measured.height(), false));
      UiLayoutPass.layoutChild(
          child,
          UiRect.of(content.x(), content.y(), Math.max(0, childWidth), Math.max(0, childHeight)),
          context);
    }
  }

  private static MeasureSpec specFor(UiStyle style, int limit, boolean widthAxis) {
    if (widthAxis && style.hasFixedWidth()) {
      return MeasureSpec.exactly(style.fixedWidth());
    }
    if (!widthAxis && style.hasFixedHeight()) {
      return MeasureSpec.exactly(style.fixedHeight());
    }
    return limit == Integer.MAX_VALUE ? MeasureSpec.unspecified() : MeasureSpec.atMost(limit);
  }
}
