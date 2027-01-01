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
  private static final int SCROLLBAR_GUTTER = 10;

  /**
   * 是否把唯一子节点的可用高度锁定为当前视口高度。
   *
   * <p>普通滚动视图仍按子节点自然高度撑出内容并显示滚动条；公司热力图使用固定视口模式，把全部色块压进
   * 当前可见区域，避免公司数量增长时把中间面板无限拉长。该模式不会裁剪子节点数据，只改变测量和布局约束。
   */
  private final boolean fitChildToViewport;

  private int scrollY;
  private int childHeight;
  private int contentHeight;
  private int contentWidth;
  private int layoutContentWidth;
  private UiTextMeasureContext lastTextContext = UiTextMeasureContext.FALLBACK;
  private final UiScrollbarV1 scrollbar = new UiScrollbarV1();

  /** 使用默认样式创建单子节点滚动视口。 */
  public ScrollView(UiNode child) {
    this(UiStyle.of(), child);
  }

  /** 使用显式样式创建单子节点滚动视口。 */
  public ScrollView(UiStyle style, UiNode child) {
    this(style, child, false);
  }

  /**
   * 创建固定视口高度的单子节点容器。
   *
   * <p>仅在父级给本节点明确高度时生效：子节点收到同样的精确高度，内容高度等于视口高度，滚动偏移保持 0。 没有明确高度约束的测量阶段仍退回自然高度，避免在未知视口下把内容压成 0。
   */
  ScrollView(UiStyle style, UiNode child, boolean fitChildToViewport) {
    super(style, Objects.requireNonNull(child, "child"));
    this.fitChildToViewport = fitChildToViewport;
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
    // 视口内容相对静止指针移动后，旧 hover/pressed 已不对应鼠标下的对象；只清子内容，不影响正在悬停的滚动条。
    child().clearPointerHoverTree();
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
    UiRect track = scrollbarTrackBounds();
    UiRect hit = scrollbarHitBounds(track);
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      boolean wasHovered = scrollbar.hovered();
      boolean wasDragging = scrollbar.dragging();
      boolean active =
          scrollable()
              && scrollbar.handlePointerMove(
                  hit,
                  track,
                  visibleFraction(),
                  scrollFraction(),
                  event.x(),
                  event.y(),
                  this::scrollToFraction);
      // 仍处于悬停态时继续消费事件避免穿透到正文，但只有悬停变化、拖动开始/结束或拖动滚动才请求整树重绘。
      if (active && (wasDragging || scrollbar.dragging() || wasHovered != scrollbar.hovered())) {
        invalidate(bounds());
      }
      return active;
    }
    if (scrollable()
        && event.kind() == UiInputEventV1.Kind.POINTER_DOWN
        && scrollbar.handlePointerDown(
            hit,
            track,
            visibleFraction(),
            scrollFraction(),
            event.x(),
            event.y(),
            this::scrollToFraction)) {
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP
        && scrollbar.handlePointerUp(hit, event.x(), event.y())) {
      invalidate(bounds());
      return true;
    }
    if (!contentViewport().contains(event.x(), event.y())
        && event.kind() != UiInputEventV1.Kind.KEY_DOWN) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.WHEEL) {
      // 宿主可能上报 ±1、±120 或其他离散档位；统一按档位换算像素，避免一次滚轮跳过整页。
      int delta = UiScrollbarV1.wheelRows(event.wheelDelta(), 24);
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
    // 固定视口必须等父级先给出精确高度，再把同一高度交给唯一子节点；
    // 这样 Column 的权重布局和树图都能按当前可用空间压缩，而不是沿用名义行高。
    boolean hasExactFitHeight = fitChildToViewport && heightSpec.mode() == MeasureSpec.Mode.EXACTLY;
    MeasureSpec childHeightSpec =
        hasExactFitHeight
            ? MeasureSpec.exactly(Math.max(0, heightSpec.size() - padding * 2))
            : MeasureSpec.unspecified();
    MeasureResult childSize =
        child.measure(
            widthLimit == Integer.MAX_VALUE
                ? MeasureSpec.unspecified()
                : MeasureSpec.atMost(widthLimit),
            childHeightSpec,
            lastTextContext);
    contentWidth = Math.max(0, childSize.width());
    childHeight =
        hasExactFitHeight
            ? Math.max(0, heightSpec.size() - padding * 2)
            : Math.max(0, childSize.height());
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
    if (fitChildToViewport) {
      // 父级已经确定红框对应的真实可见高度；不再用子节点的自然高度扩表，
      // 直接把这块内容区交给 Column/树图，滚动条自然消失且所有色块共享同一视口。
      int candidateWidth = Math.max(0, content.width());
      int candidateHeight = Math.max(0, content.height());
      child.measure(
          MeasureSpec.exactly(candidateWidth),
          MeasureSpec.exactly(candidateHeight),
          lastTextContext);
      layoutContentWidth = candidateWidth;
      contentWidth = candidateWidth;
      childHeight = candidateHeight;
      contentHeight =
          UiBoxes.safeAdd(candidateHeight, UiBoxes.safeAdd(style().padding(), style().padding()));
      scrollY = 0;
      UiLayoutPass.layoutChild(child, content.toRect(), lastTextContext);
      return;
    }
    int candidateWidth = Math.max(0, content.width());
    MeasureResult childSize =
        child.measure(
            MeasureSpec.exactly(candidateWidth), MeasureSpec.unspecified(), lastTextContext);
    int candidateHeight = Math.max(0, childSize.height());
    int candidateContentHeight =
        UiBoxes.safeAdd(candidateHeight, UiBoxes.safeAdd(style().padding(), style().padding()));
    if (candidateContentHeight > content.height() && candidateWidth > SCROLLBAR_GUTTER) {
      // 内容溢出时才从正文宽度中留出滚动条槽位；命中区因此不会覆盖按钮或表格单元格，
      // 指针拖动、轨道点击和滚轮共享同一份 contentHeight/scrollY 状态。
      candidateWidth -= SCROLLBAR_GUTTER;
      childSize =
          child.measure(
              MeasureSpec.exactly(candidateWidth), MeasureSpec.unspecified(), lastTextContext);
      candidateHeight = Math.max(0, childSize.height());
    }
    layoutContentWidth = candidateWidth;
    contentWidth = Math.max(0, childSize.width());
    childHeight = candidateHeight;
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
    if (scrollable() && scrollbarHitBounds(scrollbarTrackBounds()).contains(pointX, pointY)) {
      return this;
    }
    UiNode hit = child().hitTest(pointX, pointY);
    return hit == null ? this : hit;
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    // 标记滚动视口：边界处可能只露出下一行的一部分，不能与此前“文字节点自身过小”的削字混淆。
    context.pushScrollClip(contentViewport());
    try {
      child().paint(context);
    } finally {
      context.popClip();
    }
    scrollbar.paint(context, scrollbarTrackBounds(), visibleFraction(), scrollFraction());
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

  @Override
  protected void onPointerCaptureCancelled() {
    if (scrollbar.dragging()) {
      scrollbar.cancelDrag();
      invalidate(bounds());
    }
  }

  @Override
  protected void onPointerExit() {
    if (!scrollbar.hovered() && !scrollbar.dragging()) {
      return;
    }
    scrollbar.reset();
    invalidate(bounds());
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
    int width = layoutContentWidth > 0 ? layoutContentWidth : content.width();
    UiLayoutPass.layoutChild(
        child(),
        UiRect.of(content.x(), content.y() - scrollY, width, Math.max(0, childHeight)),
        context);
  }

  private boolean scrollable() {
    return contentHeight > Math.max(0, Math.round(contentViewport().height()));
  }

  private float visibleFraction() {
    int viewportHeight = Math.max(1, Math.round(contentViewport().height()));
    return contentHeight <= viewportHeight ? 1f : viewportHeight / (float) contentHeight;
  }

  private float scrollFraction() {
    int viewportHeight = Math.max(1, Math.round(contentViewport().height()));
    int maximum = contentHeight - viewportHeight;
    return maximum <= 0 ? 0f : Math.max(0f, Math.min(1f, scrollY / (float) maximum));
  }

  private void scrollToFraction(float fraction) {
    int viewportHeight = Math.max(1, Math.round(contentViewport().height()));
    int maximum = Math.max(0, contentHeight - viewportHeight);
    float clamped = Math.max(0f, Math.min(1f, fraction));
    scrollTo(Math.round(clamped * maximum));
  }

  private UiRect scrollbarTrackBounds() {
    UiRect viewport = contentViewport();
    if (!scrollable() || !viewport.isPositive()) {
      return UiRect.EMPTY;
    }
    return UiRect.of(
        viewport.right() - UiScrollbarV1.TRACK_WIDTH - 1f,
        viewport.y() + 1f,
        UiScrollbarV1.TRACK_WIDTH,
        Math.max(1f, viewport.height() - 2f));
  }

  private UiRect scrollbarHitBounds(UiRect track) {
    if (track == null || !track.isPositive()) {
      return UiRect.EMPTY;
    }
    return UiRect.of(
        contentViewport().right() - SCROLLBAR_GUTTER, track.y(), SCROLLBAR_GUTTER, track.height());
  }

  private UiNode child() {
    return children().get(0);
  }
}
