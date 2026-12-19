/*
 * 职责：为单棵 retained UI 树提供受控根布局、绘制、命中和帧失效排空入口。
 * 输入/输出：根内容节点、父级约束和视口产生布局边界；白名单浮层请求输出裁剪后 bounds。
 * 边界：普通组件不能直接写根坐标；绝对定位只保留给 Modal、tooltip、拖拽和图表覆盖层。
 * 线程/生命周期：必须由 UI 主线程调用；视口未布局时拒绝放置浮层。
 * 已知限制：这里统一浮层、焦点和输入路由，但不实现游戏后端裁剪、IME 宿主或原生窗口状态。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import java.util.Optional;

/** 单棵 retained UI 树的受控根布局表面。 */
public final class UiRoot {
  private final UiNode content;
  private final UiInvalidation invalidation = new UiInvalidation();
  private final UiLayerStackV1 layers = new UiLayerStackV1();
  private final UiFocusTraversalV1 focusTraversal = new UiFocusTraversalV1();
  private UiRect viewport = UiRect.EMPTY;
  private UiNode keyboardFocus;
  private UiNode pointerCapture;
  private UiNode pointerHover;
  private boolean focusVisible;

  /** 包装根内容节点并安装共享失效队列。 */
  public UiRoot(UiNode content) {
    this.content = Objects.requireNonNull(content, "content");
    content.setInvalidation(invalidation);
  }

  /** 按父级约束测量根内容。 */
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  /** 使用共享文本度量按父级约束测量根内容。 */
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    return content.measure(widthSpec, heightSpec, context);
  }

  /** 先测量，再按解析后的精确尺寸执行根布局。 */
  public void layout(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    layout(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  /** 先测量，再使用同一文本度量完成根布局。 */
  public void layout(MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    MeasureResult measured = measure(widthSpec, heightSpec, context);
    layout(UiRect.viewport(measured.width(), measured.height()), context);
  }

  /** 写入根视口；这是普通组件无法调用的唯一公开自由边界入口。 */
  public void layout(UiRect nextViewport) {
    layout(nextViewport, UiTextMeasureContext.FALLBACK);
  }

  /** 写入根视口，并让所有容器使用同一文本度量二次布局。 */
  public void layout(UiRect nextViewport, UiTextMeasureContext context) {
    UiRect requiredViewport = Objects.requireNonNull(nextViewport, "nextViewport");
    UiLayerStackV1.ViewportPlanV1 layerPlan = layers.prepareViewport(requiredViewport, context);
    UiLayoutPass.layoutRoot(content, requiredViewport, context);
    viewport = requiredViewport;
    layers.applyViewport(layerPlan, context);
  }

  /** 放置白名单绝对浮层并裁剪到根视口；仅供 tooltip、Modal、拖拽和图表覆盖层宿主调用。 */
  public void placeOverlay(UiNode overlay, UiRect requestedBounds) {
    Objects.requireNonNull(overlay, "overlay");
    Objects.requireNonNull(requestedBounds, "requestedBounds");
    if (!viewport.isPositive()) {
      throw new IllegalStateException("root viewport must be laid out before an overlay is placed");
    }
    UiLayoutPass.layoutAbsoluteOverlay(overlay, viewport, requestedBounds);
  }

  /** 绘制一帧。 */
  public void paint(UiRenderContext context) {
    UiRenderContext requiredContext = Objects.requireNonNull(context, "context");
    content.paint(requiredContext);
    for (UiLayerV1 layer : layers.layers()) {
      layer.node().paint(requiredContext);
    }
    if (focusVisible
        && keyboardFocus != null
        && keyboardFocus.usesRootFocusRing()
        && keyboardFocus.bounds().isPositive()) {
      requiredContext.strokeRounded(
          keyboardFocus.bounds(),
          Math.max(0f, keyboardFocus.rootFocusRingRadius(requiredContext)),
          requiredContext.theme().colors().focus(),
          requiredContext.theme().borders().focusWidth(),
          1f);
    }
  }

  /** 返回当前视口内的最深层命中节点；视口外始终返回空。 */
  public UiNode hitTest(float pointX, float pointY) {
    if (!viewport.contains(pointX, pointY)) {
      return null;
    }
    UiNode layerHit = layers.hitTest(pointX, pointY);
    if (layerHit != null) {
      return layerHit;
    }
    return layers.blocksBase(pointX, pointY) ? null : content.hitTest(pointX, pointY);
  }

  /** 在当前根视口内打开一个 retained 浮层。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "The root intentionally owns retained nodes for input routing.")
  public UiLayerV1 openLayer(
      UiLayerKindV1 kind, UiNode node, UiRect requestedBounds, UiNode opener) {
    if (!viewport.isPositive()) {
      throw new IllegalStateException("root viewport must be laid out before opening a layer");
    }
    UiLayerStackV1.PushResultV1 result = layers.pushWithResult(kind, node, requestedBounds, opener);
    for (UiLayerV1 removed : result.removed()) {
      releasePointerCaptureWithin(removed.node());
      focusTraversal.removeWithin(removed.node());
      if (keyboardFocus != null && keyboardFocus.isDescendantOf(removed.node())) {
        restoreFocus(removed.opener().orElse(content));
      }
    }
    UiLayerV1 opened = result.opened();
    if (kind.modal()) {
      requestFocus(node);
    }
    invalidateLayers();
    return opened;
  }

  /** 打开一个自动上下翻转并水平夹紧的锚定 Popover/Tooltip。 */
  public UiLayerV1 openAnchoredLayer(
      UiLayerKindV1 kind,
      UiNode node,
      UiRect anchorBounds,
      float requestedWidth,
      float requestedHeight,
      UiNode opener) {
    UiRect placed =
        UiOverlayPlacementV1.belowOrAbove(
            viewport, anchorBounds, requestedWidth, requestedHeight, 4f);
    return openLayer(kind, node, placed, opener);
  }

  /** 关闭最上层非 Toast 浮层，并返回用于焦点恢复的打开者。 */
  public Optional<UiNode> closeTopLayer() {
    Optional<UiLayerV1> closed = layers.closeTop();
    if (closed.isPresent()) {
      releasePointerCaptureWithin(closed.get().node());
      focusTraversal.removeWithin(closed.get().node());
      restoreFocus(closed.get().opener().orElse(content));
      invalidateLayers();
    }
    return closed.flatMap(UiLayerV1::opener);
  }

  /** 将该点击交给层栈处理；外部点击只关闭最上层可关闭的非 Modal 浮层。 */
  public Optional<UiNode> outsideClick(float pointX, float pointY) {
    Optional<UiLayerV1> closed = layers.outsideClick(pointX, pointY);
    if (closed.isPresent()) {
      releasePointerCaptureWithin(closed.get().node());
      focusTraversal.removeWithin(closed.get().node());
      restoreFocus(closed.get().opener().orElse(content));
      invalidateLayers();
    }
    return closed.flatMap(UiLayerV1::opener);
  }

  /** 关闭全部浮层，返回按层级从高到低移除的层，供宿主清理输入和引用。 */
  public java.util.List<UiLayerV1> closeAllLayers() {
    java.util.List<UiLayerV1> closed = layers.closeAll();
    if (!closed.isEmpty()) {
      for (UiLayerV1 layer : closed) {
        releasePointerCaptureWithin(layer.node());
        focusTraversal.removeWithin(layer.node());
      }
      restoreFocus(content);
      invalidateLayers();
    }
    return closed;
  }

  public Optional<UiLayerV1> topLayer() {
    if (layers.layers().isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(layers.layers().get(layers.layers().size() - 1));
  }

  /** 当前根是否仍持有一次指针捕获。 */
  public boolean hasPointerCapture() {
    return pointerCapture != null;
  }

  /**
   * 主键已在宿主侧确认抬起时，强制结束丢失释放事件的指针捕获。
   *
   * <p>不伪造坐标，也不触发新的点击命中；捕获节点只完成自身拖动的收尾与提交。
   */
  public boolean releasePointerCapture() {
    if (pointerCapture == null) {
      return false;
    }
    UiNode target = pointerCapture;
    pointerCapture = null;
    target.notifyPointerCaptureCancelled();
    return true;
  }

  private void releasePointerCaptureWithin(UiNode scope) {
    if (pointerCapture == null || scope == null || !pointerCapture.isDescendantOf(scope)) {
      return;
    }
    releasePointerCapture();
  }

  public boolean hasModalLayer() {
    return layers.hasModal();
  }

  private UiNode topModalNode() {
    for (int index = layers.layers().size() - 1; index >= 0; index--) {
      UiLayerV1 layer = layers.layers().get(index);
      if (layer.kind().modal()) {
        return layer.node();
      }
    }
    return null;
  }

  public int layerCount() {
    return layers.size();
  }

  /** 显式设置键盘焦点；null 表示回到基础内容。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "The root intentionally owns retained nodes for input routing.")
  public void requestFocus(UiNode node) {
    UiNode modal = topModalNode();
    UiNode requested = node == null ? content : node;
    if (modal != null && !requested.isDescendantOf(modal)) {
      requested = modal;
    }
    setKeyboardFocus(requested, node != null || modal != null);
    if (node == null && modal == null) {
      focusTraversal.clearCurrent();
    }
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The root exposes the retained focus owner to its host.")
  public UiNode keyboardFocus() {
    return keyboardFocus;
  }

  /** 注册一个可用 Tab 到达的焦点目标。 */
  public void registerFocusTarget(UiNode node) {
    focusTraversal.add(node);
  }

  /** 取消一个焦点目标；节点已关闭时不能继续被 Tab 命中。 */
  public void unregisterFocusTarget(UiNode node) {
    boolean removedCurrent = keyboardFocus == node;
    focusTraversal.remove(node);
    if (removedCurrent) {
      restoreFocus(content);
    }
  }

  /**
   * 按当前层栈和焦点路由一个输入事件。
   *
   * @return 事件是否被处理
   */
  public boolean dispatchInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (event.kind() == UiInputEventV1.Kind.KEY_DOWN && event.keyCode() == UiInputEventV1.KEY_TAB) {
      boolean reverse = (event.modifiers() & UiInputEventV1.MODIFIER_SHIFT) != 0;
      UiNode modal = topModalNode();
      if (modal != null) {
        if (!focusTraversal.nextWithin(modal, reverse)) {
          setKeyboardFocus(modal, true);
          return true;
        }
        setKeyboardFocus(focusTraversal.current(), true);
        return true;
      }
      if (focusTraversal.next(reverse)) {
        setKeyboardFocus(focusTraversal.current(), true);
        return true;
      }
    }
    if (event.kind() == UiInputEventV1.Kind.KEY_DOWN
        && event.keyCode() == UiInputEventV1.KEY_ESCAPE
        && !layers.layers().isEmpty()) {
      int before = layerCount();
      closeTopLayer();
      return layerCount() < before;
    }
    if (event.isKey()) {
      UiNode target = keyboardFocus;
      UiNode modal = topModalNode();
      if (modal != null && (target == null || !target.isDescendantOf(modal))) {
        target = modal;
      }
      if (target != null && target.handleInput(event)) {
        return true;
      }
      if (target != null && target.bubbleInput(event)) {
        return true;
      }
      if (layers.hasModal()) {
        return true;
      }
      return content.handleInput(event);
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN) {
      int before = layerCount();
      outsideClick(event.x(), event.y());
      if (layerCount() < before) {
        return true;
      }
      if (pointerCapture != null) {
        releasePointerCapture();
      }
    }
    UiNode hit = hitTest(event.x(), event.y());
    if ((event.kind() == UiInputEventV1.Kind.POINTER_MOVE && pointerCapture == null)
        || event.kind() == UiInputEventV1.Kind.POINTER_DOWN) {
      updatePointerHover(hit);
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN && hit != null) {
      pointerCapture = hit;
      UiNode focusOwner = focusTraversal.ownerFor(hit);
      if (focusOwner != null) {
        requestFocus(focusOwner);
      } else {
        // 点击非焦点控件或空白区域必须让已聚焦输入框失焦，避免后续键盘输入继续写入旧字段。
        requestFocus(null);
      }
    }
    UiNode target = hit;
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE && pointerCapture != null) {
      target = pointerCapture;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP && pointerCapture != null) {
      target = pointerCapture;
      pointerCapture = null;
    }
    boolean handled = target != null && target.handleInput(event);
    if (!handled && target != null) {
      handled = target.bubbleInput(event);
    }
    if (handled) {
      return true;
    }
    return layers.hasModal();
  }

  private void updatePointerHover(UiNode nextHit) {
    if (pointerHover == nextHit) {
      return;
    }
    UiNode previous = pointerHover;
    pointerHover = nextHit;
    while (previous != null) {
      if (nextHit == null || !nextHit.isDescendantOf(previous)) {
        previous.notifyPointerExit();
      }
      previous = previous.parentNode();
    }
  }

  public UiRect viewport() {
    return viewport;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "UiRoot intentionally exposes the retained content tree root to its owner.")
  public UiNode content() {
    return content;
  }

  /** 在帧边界排空并合并脏区。 */
  public UiInvalidation.Frame flushInvalidation() {
    return invalidation.flush(viewport);
  }

  private void invalidateLayers() {
    if (viewport.isPositive()) {
      invalidation.invalidate(UiInvalidation.Kind.PAINT, viewport);
    }
  }

  private void restoreFocus(UiNode node) {
    setKeyboardFocus(node, node != content);
    if (node == content) {
      focusTraversal.clearCurrent();
    }
  }

  private void setKeyboardFocus(UiNode next, boolean visible) {
    UiNode previous = keyboardFocus;
    if (previous != null && previous != next) {
      previous.notifyFocusChanged(false);
    }
    keyboardFocus = next;
    focusVisible = visible;
    if (next == null) {
      focusTraversal.clearCurrent();
      return;
    }
    focusTraversal.focus(next);
    if (previous != next) {
      next.notifyFocusChanged(true);
    }
  }
}
