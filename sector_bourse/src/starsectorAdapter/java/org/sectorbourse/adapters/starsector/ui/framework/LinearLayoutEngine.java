/*
 * 职责：实现 Row/Column 的确定性测量、权重分配和布局。
 * 输入/输出：父级宽高约束和子节点 style 输出主轴/交叉轴尺寸及父内容区内 bounds。
 * 不变量：先按固定/min 约束测量；空间不足时从尾部收缩、再压缩 gap；最终不越过父内容区。
 * 失败/性能：整数边界使用饱和计算，避免溢出；重复布局不累计偏移。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.List;

final class LinearLayoutEngine {
  private LinearLayoutEngine() {}

  static MeasureResult measure(
      UiContainer owner, MeasureSpec widthSpec, MeasureSpec heightSpec, boolean horizontal) {
    return measure(owner, widthSpec, heightSpec, horizontal, UiTextMeasureContext.FALLBACK);
  }

  static MeasureResult measure(
      UiContainer owner,
      MeasureSpec widthSpec,
      MeasureSpec heightSpec,
      boolean horizontal,
      UiTextMeasureContext context) {
    Plan plan = buildPlan(owner, widthSpec, heightSpec, horizontal, context);
    return MeasureResult.of(plan.width, plan.height);
  }

  static void arrange(UiContainer owner, UiRect bounds, boolean horizontal) {
    arrange(owner, bounds, horizontal, UiTextMeasureContext.FALLBACK);
  }

  static void arrange(
      UiContainer owner, UiRect bounds, boolean horizontal, UiTextMeasureContext context) {
    Plan plan =
        buildPlan(
            owner,
            MeasureSpec.exactly(Math.max(0, Math.round(bounds.width()))),
            MeasureSpec.exactly(Math.max(0, Math.round(bounds.height()))),
            horizontal,
            context);
    int padding = owner.style().padding();
    UiBoxes.Box content = UiBoxes.contentBox(bounds, padding);
    List<UiNode> children = owner.children();
    int cursor = horizontal ? content.x() : content.y();
    for (int index = 0; index < children.size(); index++) {
      UiNode child = children.get(index);
      int childWidth;
      int childHeight;
      int x;
      int y;
      if (horizontal) {
        childWidth = plan.mainSizes.get(index);
        childHeight = plan.crossSizes.get(index);
        x = cursor;
        y = content.y();
        cursor += childWidth + (index + 1 < children.size() ? plan.gap : 0);
      } else {
        childWidth = plan.crossSizes.get(index);
        childHeight = plan.mainSizes.get(index);
        x = content.x();
        y = cursor;
        cursor += childHeight + (index + 1 < children.size() ? plan.gap : 0);
      }
      UiLayoutPass.layoutChild(child, UiRect.of(x, y, childWidth, childHeight), context);
    }
  }

  private static Plan buildPlan(
      UiContainer owner,
      MeasureSpec widthSpec,
      MeasureSpec heightSpec,
      boolean horizontal,
      UiTextMeasureContext context) {
    UiStyle style = owner.style();
    int padding = style.padding();
    List<UiNode> children = owner.children();
    int innerWidth = UiBoxes.contentLimit(widthSpec, padding);
    int innerHeight = UiBoxes.contentLimit(heightSpec, padding);
    List<Integer> baseMain = new ArrayList<Integer>();
    List<Integer> minimumMain = new ArrayList<Integer>();
    List<Integer> maximumMain = new ArrayList<Integer>();
    List<Float> weights = new ArrayList<Float>();
    List<Boolean> canShrinkToMinimum = new ArrayList<Boolean>();
    List<Integer> initialCross = new ArrayList<Integer>();
    List<UiStyle> childStyles = new ArrayList<UiStyle>();

    for (UiNode child : children) {
      UiStyle childStyle = child.style();
      MeasureSpec childMainSpec =
          childMainSpec(childStyle, horizontal ? innerWidth : innerHeight, horizontal);
      MeasureSpec childCrossSpec =
          childCrossSpec(childStyle, horizontal ? innerHeight : innerWidth, horizontal);
      MeasureResult initial =
          horizontal
              ? child.measure(childMainSpec, childCrossSpec, context)
              : child.measure(childCrossSpec, childMainSpec, context);
      childStyles.add(childStyle);
      int base = baseMainSize(childStyle, initial, horizontal);
      baseMain.add(Integer.valueOf(base));
      minimumMain.add(Integer.valueOf(mainMinimum(childStyle, horizontal)));
      maximumMain.add(Integer.valueOf(horizontal ? childStyle.maxWidth() : childStyle.maxHeight()));
      weights.add(Float.valueOf(childStyle.weight()));
      canShrinkToMinimum.add(
          Boolean.valueOf(
              !(horizontal ? childStyle.hasFixedWidth() : childStyle.hasFixedHeight())));
      int measuredCross = horizontal ? initial.height() : initial.width();
      initialCross.add(
          Integer.valueOf(UiSizing.clampToStyle(childStyle, measuredCross, !horizontal)));
    }

    int requestedGap = style.gap();
    int gapTotal = UiBoxes.gapTotal(requestedGap, children.size());
    int desiredMain = UiBoxes.safeAdd(gapTotal, sum(baseMain));
    int desiredCross = max(initialCross);
    int desiredWidth = paddingWidth(horizontal ? desiredMain : desiredCross, padding);
    int desiredHeight = paddingWidth(horizontal ? desiredCross : desiredMain, padding);
    MeasureResult resolved =
        UiSizing.resolve(style, widthSpec, heightSpec, desiredWidth, desiredHeight);
    int targetInnerMain = innerAxis(resolved, padding, horizontal);
    int targetInnerCross = innerAxis(resolved, padding, !horizontal);
    LayoutSizing.Allocation allocation =
        LayoutSizing.allocate(
            targetInnerMain,
            requestedGap,
            baseMain,
            minimumMain,
            maximumMain,
            weights,
            canShrinkToMinimum);
    List<Integer> mainSizes = allocation.sizes();
    List<Integer> crossSizes = new ArrayList<Integer>();
    for (int index = 0; index < children.size(); index++) {
      UiNode child = children.get(index);
      UiStyle childStyle = childStyles.get(index);
      MeasureSpec mainSpec = MeasureSpec.exactly(mainSizes.get(index));
      MeasureSpec crossSpec = finalCrossSpec(childStyle, targetInnerCross, horizontal);
      MeasureResult finalMeasure =
          horizontal
              ? child.measure(mainSpec, crossSpec, context)
              : child.measure(crossSpec, mainSpec, context);
      int measuredCross = horizontal ? finalMeasure.height() : finalMeasure.width();
      int cross = UiSizing.clampToStyle(childStyle, measuredCross, !horizontal);
      cross = Math.min(targetInnerCross, Math.max(0, cross));
      crossSizes.add(Integer.valueOf(cross));
    }
    return new Plan(resolved.width(), resolved.height(), mainSizes, crossSizes, allocation.gap());
  }

  private static MeasureSpec childMainSpec(UiStyle childStyle, int inner, boolean horizontal) {
    if (childStyle.hasFixedWidth() && horizontal) {
      return MeasureSpec.exactly(childStyle.fixedWidth());
    }
    if (childStyle.hasFixedHeight() && !horizontal) {
      return MeasureSpec.exactly(childStyle.fixedHeight());
    }
    return inner == Integer.MAX_VALUE ? MeasureSpec.unspecified() : MeasureSpec.atMost(inner);
  }

  private static MeasureSpec childCrossSpec(UiStyle childStyle, int inner, boolean horizontal) {
    if (horizontal && childStyle.hasFixedHeight()) {
      return MeasureSpec.exactly(childStyle.fixedHeight());
    }
    if (!horizontal && childStyle.hasFixedWidth()) {
      return MeasureSpec.exactly(childStyle.fixedWidth());
    }
    if (horizontal && childStyle.fillHeight() && inner != Integer.MAX_VALUE) {
      return MeasureSpec.exactly(inner);
    }
    if (!horizontal && childStyle.fillWidth() && inner != Integer.MAX_VALUE) {
      return MeasureSpec.exactly(inner);
    }
    return inner == Integer.MAX_VALUE ? MeasureSpec.unspecified() : MeasureSpec.atMost(inner);
  }

  private static MeasureSpec finalCrossSpec(
      UiStyle style, int targetInnerCross, boolean horizontal) {
    if (horizontal && style.hasFixedHeight()) {
      return MeasureSpec.exactly(style.fixedHeight());
    }
    if (!horizontal && style.hasFixedWidth()) {
      return MeasureSpec.exactly(style.fixedWidth());
    }
    if ((horizontal && style.fillHeight()) || (!horizontal && style.fillWidth())) {
      return MeasureSpec.exactly(targetInnerCross);
    }
    return MeasureSpec.atMost(targetInnerCross);
  }

  private static int baseMainSize(UiStyle style, MeasureResult initial, boolean horizontal) {
    int fixed = horizontal ? style.fixedWidth() : style.fixedHeight();
    int size =
        style.weight() > 0f
            ? mainMinimum(style, horizontal)
            : (horizontal ? initial.width() : initial.height());
    if (fixed >= 0) {
      size = fixed;
    }
    int minimum = mainMinimum(style, horizontal);
    int maximum = horizontal ? style.maxWidth() : style.maxHeight();
    return clamp(size, minimum, maximum);
  }

  private static int mainMinimum(UiStyle style, boolean horizontal) {
    if (horizontal) {
      if (style.hasFixedWidth()) {
        return style.fixedWidth();
      }
      return style.hasMinWidth() ? style.minWidth() : 0;
    }
    if (style.hasFixedHeight()) {
      return style.fixedHeight();
    }
    return style.hasMinHeight() ? style.minHeight() : 0;
  }

  private static int paddingWidth(int content, int padding) {
    return UiBoxes.safeAdd(content, UiBoxes.safeAdd(padding, padding));
  }

  private static int innerAxis(MeasureResult size, int padding, boolean horizontal) {
    int outer = horizontal ? size.width() : size.height();
    int inset = Math.min(Math.max(0, padding), outer / 2);
    return Math.max(0, outer - inset * 2);
  }

  private static int clamp(int value, int minimum, int maximum) {
    int result = Math.max(0, value);
    if (minimum >= 0) {
      result = Math.max(result, minimum);
    }
    if (maximum >= 0) {
      result = Math.min(result, maximum);
    }
    return result;
  }

  private static int sum(List<Integer> values) {
    long total = 0L;
    for (Integer value : values) {
      total += Math.max(0, value.intValue());
      if (total >= Integer.MAX_VALUE) {
        return Integer.MAX_VALUE;
      }
    }
    return (int) total;
  }

  private static int max(List<Integer> values) {
    int result = 0;
    for (Integer value : values) {
      result = Math.max(result, value.intValue());
    }
    return result;
  }

  private static final class Plan {
    private final int width;
    private final int height;
    private final List<Integer> mainSizes;
    private final List<Integer> crossSizes;
    private final int gap;

    private Plan(
        int width, int height, List<Integer> mainSizes, List<Integer> crossSizes, int gap) {
      this.width = width;
      this.height = height;
      this.mainSizes = mainSizes;
      this.crossSizes = crossSizes;
      this.gap = gap;
    }
  }
}
