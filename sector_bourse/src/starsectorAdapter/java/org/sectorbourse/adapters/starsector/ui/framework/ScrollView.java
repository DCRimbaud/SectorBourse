/*
 * 职责：为单子节点提供纵向滚动、viewport/content 几何区分和裁剪命中。
 * 输入/输出：父级约束和子内容输出视口尺寸、内容尺寸、滚动偏移及子节点 bounds。
 * 不变量：必须恰好一个子节点；滚动偏移夹紧到内容范围；视口外不命中。
 * 绘制：paint 期间压入内容裁剪，异常路径也必须在 finally 中弹出。
 * 最近修改：2026-12-14。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.Objects;

/** 强制单子节点的纵向视口，明确区分 viewport、content、clip 和命中边界。 */
public final class ScrollView extends UiContainer {
  private int scrollY;
  private int childHeight;
  private int contentHeight;
  private int contentWidth;
  private UiTextMeasureContext lastTextContext = UiTextMeasureContext.FALLBACK;

  /** 使用默认样式创建单子节点滚动视口。 */
  public ScrollView(UiNode child) {
    this(UiStyle.of(), child);
  }

  /** 使用显式样式创建单子节点滚动视口。 */
  public ScrollView(UiStyle style, UiNode child) {
    super(style, Objects.requireNonNull(child, "child"));
  }

  public int scrollY() {
    return scrollY;
  }

  public int contentHeight() {
    return contentHeight;
  }

  public UiRect viewportBounds() {
    return bounds();
  }

  public UiRect contentViewport() {
    return bounds().inset(style().padding());
  }

  public UiRect contentBounds() {
    UiBoxes.Box content = UiBoxes.contentBox(bounds(), style().padding());
    return UiRect.of(content.x(), content.y(), content.width(), contentHeight);
  }

  /** 设置纵向滚动偏移并夹紧到当前内容范围；只触发局部重绘。 */
  public void scrollTo(int value) {
    int next = clampScroll(value);
    if (next == scrollY) {
      return;
    }
    int delta = next - scrollY;
    scrollY = next;
    child().translateTree(0f, -delta);
    invalidate(contentViewport());
  }

  /** 按相对量滚动，使用扩展整数计算避免溢出回绕。 */
  public void scrollBy(int delta) {
    long requested = (long) scrollY + (long) delta;
    if (requested > Integer.MAX_VALUE) {
      requested = Integer.MAX_VALUE;
    } else if (requested < Integer.MIN_VALUE) {
      requested = Integer.MIN_VALUE;
    }
    scrollTo((int) requested);
  }

  /** 滚轮和上下方向键只滚动当前视口，不把事件继续传给页面。 */
  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (!contentViewport().contains(event.x(), event.y())
        && event.kind() != UiInputEventV1.Kind.KEY_DOWN) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.WHEEL) {
      int delta = Math.round(-event.wheelDelta() * 24f);
      if (delta != 0) {
        scrollBy(delta);
      }
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.KEY_DOWN) {
      if (event.keyCode() == UiInputEventV1.KEY_UP) {
        scrollBy(-24);
        return true;
      }
      if (event.keyCode() == UiInputEventV1.KEY_DOWN) {
        scrollBy(24);
        return true;
      }
    }
    return false;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    lastTextContext = context == null ? UiTextMeasureContext.FALLBACK : context;
    int padding = style().padding();
    int widthLimit = UiBoxes.contentLimit(widthSpec, padding);
    UiNode child = child();
    MeasureResult childSize =
        child.measure(
            widthLimit == Integer.MAX_VALUE
                ? MeasureSpec.unspecified()
                : MeasureSpec.atMost(widthLimit),
            MeasureSpec.unspecified(),
            lastTextContext);
    contentWidth = Math.max(0, childSize.width());
    childHeight = Math.max(0, childSize.height());
    contentHeight = UiBoxes.safeAdd(childHeight, UiBoxes.safeAdd(padding, padding));
    return UiSizing.resolve(
        style(),
        widthSpec,
        heightSpec,
        UiBoxes.safeAdd(contentWidth, UiBoxes.safeAdd(padding, padding)),
        contentHeight);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    lastTextContext = context == null ? UiTextMeasureContext.FALLBACK : context;
    UiBoxes.Box content = UiBoxes.contentBox(assignedBounds, style().padding());
    UiNode child = child();
    MeasureResult childSize =
        child.measure(
            MeasureSpec.exactly(content.width()), MeasureSpec.unspecified(), lastTextContext);
    contentWidth = Math.max(0, childSize.width());
    childHeight = Math.max(0, childSize.height());
    contentHeight =
        UiBoxes.safeAdd(childHeight, UiBoxes.safeAdd(style().padding(), style().padding()));
    scrollY = clampScroll(scrollY);
    applyChildBounds(lastTextContext);
  }

  @Override
  public UiNode hitTest(float pointX, float pointY) {
    if (!contentViewport().contains(pointX, pointY)) {
      return null;
    }
    UiNode hit = child().hitTest(pointX, pointY);
    return hit == null ? this : hit;
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    context.pushClip(contentViewport());
    try {
      child().paint(context);
    } finally {
      context.popClip();
    }
  }

  @Override
  protected void validateChildAddition(int currentSize, UiNode child) {
    Objects.requireNonNull(child, "child");
    if (currentSize >= 1) {
      throw new IllegalStateException("ScrollView accepts exactly one child");
    }
  }

  @Override
  protected void validateChildRemoval(int currentSize, UiNode child) {
    if (currentSize <= 1) {
      throw new IllegalStateException("ScrollView requires one child");
    }
  }

  private int clampScroll(int requested) {
    int viewportHeight = Math.max(0, Math.round(contentViewport().height()));
    int maximum = Math.max(0, contentHeight - viewportHeight);
    return Math.max(0, Math.min(requested, maximum));
  }

  private void applyChildBounds(UiTextMeasureContext context) {
    if (bounds().width() <= 0f || bounds().height() <= 0f) {
      return;
    }
    UiBoxes.Box content = UiBoxes.contentBox(bounds(), style().padding());
    UiLayoutPass.layoutChild(
        child(),
        UiRect.of(content.x(), content.y() - scrollY, content.width(), Math.max(0, childHeight)),
        context);
  }

  private UiNode child() {
    return children().get(0);
  }
}
