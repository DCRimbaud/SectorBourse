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
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.sectorbourse.ui.UiDataChainBindingV1;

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
  private UiDataChainObserverV1 dataChainObserver;
  private long frameRevision;

  /** 包装根内容节点并安装共享失效队列。 */
  public UiRoot(UiNode content) {
    this.content = Objects.requireNonNull(content, "content");
    content.setInvalidation(invalidation);
  }

  /** 安装当前根的运行时数据链观察器；不安装时保持现有布局与输入语义不变。 */
  public void setDataChainObserver(UiDataChainObserverV1 observer) {
    dataChainObserver = Objects.requireNonNull(observer, "observer");
    // 安装即扫描当前树，让未绑定控件在首帧绘制前就进入诊断，而不是等到玩家点击才暴露。
    reportUnboundInteractiveNodes(content, "content");
    for (UiLayerV1 layer : layers.layers()) {
      reportUnboundInteractiveNodes(layer.node(), "layer");
    }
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
      // 焦点环与控件外轮廓共用同一交错切角公式，避免键盘焦点在装甲按钮/卡片上退化成圆角胶囊。
      UiRect focusBounds = keyboardFocus.bounds();
      float requestedRadius = Math.max(0f, keyboardFocus.rootFocusRingRadius(requiredContext));
      float largeCut = UiRoundedGlassPaintV1.armorLargeCut(focusBounds, requestedRadius);
      float smallCut = UiRoundedGlassPaintV1.armorSmallCut(largeCut);
      requiredContext.strokeChamfered(
          focusBounds,
          largeCut,
          smallCut,
          largeCut,
          smallCut,
          requiredContext.theme().colors().focus(),
          requiredContext.theme().borders().focusWidth(),
          1f);
    }
    if (dataChainObserver != null) {
      frameRevision++;
      if (dataChainObserver.requiresFrameObservation()) {
        Set<String> painted = new HashSet<String>();
        collectDataChainBindings(content, painted);
        for (UiLayerV1 layer : layers.layers()) {
          collectDataChainBindings(layer.node(), painted);
        }
        dataChainObserver.onFrame(this, frameRevision, painted);
      }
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
    requestFocus(node, true);
  }

  /**
   * 更新键盘焦点，并决定是否把新焦点滚入最近的可滚动祖先。
   *
   * <p>Tab、程序化聚焦和浮层关闭恢复焦点都需要显示目标；鼠标点击命中的节点本来就在视口内， 传 {@code false} 可避免部分可见行被强制滚到顶或底造成指针下方的列表跳动。
   */
  private void requestFocus(UiNode node, boolean reveal) {
    UiNode modal = topModalNode();
    UiNode requested = node == null ? content : node;
    if (modal != null && !requested.isDescendantOf(modal)) {
      requested = modal;
    }
    setKeyboardFocus(requested, node != null || modal != null, reveal);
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
          setKeyboardFocus(modal, true, true);
          return true;
        }
        setKeyboardFocus(focusTraversal.current(), true, true);
        return true;
      }
      if (focusTraversal.next(reverse)) {
        setKeyboardFocus(focusTraversal.current(), true, true);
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
      if (target != null && shouldObserveKeyAction(target, event)) {
        observeInteractiveAction(target, "keyboard");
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
        requestFocus(focusOwner, false);
      } else {
        // 点击非焦点控件或空白区域必须让已聚焦输入框失焦，避免后续键盘输入继续写入旧字段。
        requestFocus(null, false);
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
    observePointerAction(target, event);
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

  private void observePointerAction(UiNode node, UiInputEventV1 event) {
    if (dataChainObserver == null || node == null) {
      return;
    }
    boolean observes =
        event.kind() == UiInputEventV1.Kind.POINTER_UP
                && activatesOnPointerUp(node, event.x(), event.y())
            || event.kind() == UiInputEventV1.Kind.POINTER_DOWN
                && activatesOnPointerDown(node, event.x(), event.y())
            || event.kind() == UiInputEventV1.Kind.WHEEL && node instanceof PriceChartCanvasV1
            || event.kind() == UiInputEventV1.Kind.POINTER_MOVE
                && event.primaryButtonDown()
                && node instanceof PriceChartCanvasV1;
    if (observes) {
      observeInteractiveAction(node, "pointer");
    }
  }

  /**
   * 判断 pointer-up 是否真正闭合了一次控件动作。
   *
   * <p>只检查“点在范围内”对行表和复合按钮还不够：表格、持仓行、委托卡、热力图与开关都要求同一次按下的释放点仍落在原目标， 否则取消捕获、拖出或宿主先用 release-move 再补 up
   * 时，会把失败点击误记成生产动作。
   */
  private static boolean activatesOnPointerUp(UiNode node, float x, float y) {
    return (node instanceof Button
            && ((Button) node).isPressed()
            && ((Button) node).bounds().contains(x, y))
        || (node instanceof GlyphButton
            && ((GlyphButton) node).isPressed()
            && ((GlyphButton) node).bounds().contains(x, y))
        || (node instanceof TradingSliderV1 && ((TradingSliderV1) node).isDragging())
        || (node instanceof TradingTextFieldV1 && ((TradingTextFieldV1) node).isDraggingSelection())
        || (node instanceof SectorHeatmapV1 && ((SectorHeatmapV1) node).activatesAt(x, y))
        || (node instanceof Table && ((Table) node).activatesRowAt(x, y))
        || (node instanceof AccountPositionRowsViewV1
            && ((AccountPositionRowsViewV1) node).activatesAt(x, y))
        || (node instanceof OrdersDashboardViewV1.CardsBody
            && ((OrdersDashboardViewV1.CardsBody) node).activatesAt(x, y))
        || (node instanceof UiToggleSwitchV1 && ((UiToggleSwitchV1) node).activatesAt(x, y));
  }

  /**
   * 判断 pointer-down 是否本身就是已完成动作。
   *
   * <p>页签与日历格保持“按下即选择”的原生交互；日历只在可用的真实日期格上记录，禁用格和空槽位不计入。
   */
  private static boolean activatesOnPointerDown(UiNode node, float x, float y) {
    return (node instanceof Tabs && ((Tabs) node).hitsTabAt(x, y))
        || (node instanceof AccountCalendarBodyViewsV1.MonthBody
            && ((AccountCalendarBodyViewsV1.MonthBody) node).activatesAt(x, y))
        || (node instanceof AccountCalendarBodyViewsV1.YearBody
            && ((AccountCalendarBodyViewsV1.YearBody) node).activatesAt(x, y));
  }

  private void observeInteractiveAction(UiNode node, String path) {
    UiNode current = node;
    while (current != null) {
      if (isInteractiveNode(current)) {
        if (!isActionEnabled(current)) {
          return;
        }
        UiDataChainBindingV1 binding = controlBinding(current);
        if (binding == null) {
          dataChainObserver.onUnboundControl(this, current, path);
        } else {
          dataChainObserver.onAction(this, current, binding);
        }
        return;
      }
      current = current.parentNode();
    }
  }

  private boolean shouldObserveKeyAction(UiNode node, UiInputEventV1 event) {
    if (dataChainObserver == null || event.kind() != UiInputEventV1.Kind.KEY_DOWN) {
      return false;
    }
    int key = event.keyCode();
    if (node instanceof Button || node instanceof GlyphButton) {
      return key == UiInputEventV1.KEY_ENTER || key == UiInputEventV1.KEY_SPACE;
    }
    if (node instanceof Tabs) {
      return ((Tabs) node).willSelectionChangeForKey(key);
    }
    if (node instanceof SectorHeatmapV1) {
      return (key == UiInputEventV1.KEY_ENTER || key == UiInputEventV1.KEY_SPACE)
          && ((SectorHeatmapV1) node).hasFocusedTile();
    }
    if (node instanceof UiToggleSwitchV1) {
      return ((UiToggleSwitchV1) node).isEnabled()
          && (key == UiInputEventV1.KEY_ENTER || key == UiInputEventV1.KEY_SPACE);
    }
    return false;
  }

  private static boolean isActionEnabled(UiNode node) {
    if (node instanceof Button) {
      return ((Button) node).isEnabled();
    }
    if (node instanceof GlyphButton) {
      return ((GlyphButton) node).isEnabled();
    }
    if (node instanceof TradingTextFieldV1) {
      return ((TradingTextFieldV1) node).isEnabled();
    }
    if (node instanceof TradingSliderV1) {
      return ((TradingSliderV1) node).isEnabled();
    }
    if (node instanceof UiToggleSwitchV1) {
      return ((UiToggleSwitchV1) node).isEnabled();
    }
    return true;
  }

  private void collectDataChainBindings(UiNode node, Set<String> painted) {
    for (UiDataChainBindingV1 binding : node.dataChainBindings()) {
      painted.add(binding.id);
    }
    if (isInteractiveNode(node) && controlBinding(node) == null) {
      dataChainObserver.onUnboundControl(this, node, "paint");
    }
    if (node instanceof UiContainer) {
      List<UiNode> children = ((UiContainer) node).children();
      for (int index = 0; index < children.size(); index++) {
        collectDataChainBindings(children.get(index), painted);
      }
    }
  }

  private static boolean isInteractiveNode(UiNode node) {
    // 复合控制节点必须在这里与 UiProductionDataChainV1.INPUT_OVERRIDE_TYPES 保持同步：
    // 漏列会让未绑定节点逃过首次绘制体检，也会让真实动作无法沿 retained 父链归到绑定。
    return node instanceof Button
        || node instanceof GlyphButton
        || node instanceof Tabs
        || node instanceof TradingTextFieldV1
        || node instanceof TradingSliderV1
        || node instanceof PriceChartCanvasV1
        || node instanceof Table && ((Table) node).isInteractive()
        || node instanceof SectorHeatmapV1 && ((SectorHeatmapV1) node).isInteractive()
        || node instanceof AccountPositionRowsViewV1
        || node instanceof OrdersDashboardViewV1.CardsBody
        || node instanceof UiToggleSwitchV1
        || node instanceof AccountCalendarBodyViewsV1.MonthBody
        || node instanceof AccountCalendarBodyViewsV1.YearBody;
  }

  private static UiDataChainBindingV1 controlBinding(UiNode node) {
    for (UiDataChainBindingV1 binding : node.dataChainBindings()) {
      if (binding.kind == org.sectorbourse.ui.UiDataChainInventoryV1.Kind.INTERACTIVE_CONTROL) {
        return binding;
      }
    }
    return null;
  }

  /** 遍历当前 retained 树并同步报告缺少交互契约的节点；仅在安装 observer 时调用。 */
  private void reportUnboundInteractiveNodes(UiNode node, String path) {
    if (dataChainObserver == null) {
      return;
    }
    if (isInteractiveNode(node) && controlBinding(node) == null) {
      dataChainObserver.onUnboundControl(this, node, path);
    }
    if (node instanceof UiContainer) {
      List<UiNode> children = ((UiContainer) node).children();
      for (int index = 0; index < children.size(); index++) {
        reportUnboundInteractiveNodes(children.get(index), path + "." + index);
      }
    }
  }

  public UiRect viewport() {
    return viewport;
  }

  /** 返回该根累计收到的内容失效序号，供动作后置条件区分真实刷新与静默重绘。 */
  public long invalidationSequence() {
    return invalidation.sequence();
  }

  /** 返回当前树是否处于点击脉冲、滑条过渡或输入光标闪烁等瞬时动画状态。 */
  public boolean hasTransientAnimation(long nowNanos) {
    if (content.hasTransientAnimation(nowNanos)) {
      return true;
    }
    for (UiLayerV1 layer : layers.layers()) {
      if (layer.node().hasTransientAnimation(nowNanos)) {
        return true;
      }
    }
    return false;
  }

  /**
   * 计算指定生产绑定字段当前可见 ViewModel 状态指纹。
   *
   * <p>只读取 retained 节点的标签、选中、值和文本，不把 hover/pressed 等瞬时视觉态当成 committed refresh。
   */
  public long dataChainFingerprint(Collection<String> entryIds) {
    Set<String> wanted = new LinkedHashSet<String>(entryIds);
    long hash = 1469598103934665603L;
    hash = hashDataChainNode(content, wanted, hash);
    for (UiLayerV1 layer : layers.layers()) {
      hash = hashDataChainNode(layer.node(), wanted, hash);
    }
    return hash;
  }

  private static long hashDataChainNode(UiNode node, Set<String> wanted, long seed) {
    long hash = seed;
    for (UiDataChainBindingV1 binding : node.dataChainBindings()) {
      if (wanted.contains(binding.id)) {
        hash ^= binding.id.hashCode();
        hash *= 1099511628211L;
        hash ^= node.getClass().getName().hashCode();
        hash *= 1099511628211L;
        hash = hashVisibleSubtreeState(node, hash);
      }
    }
    if (node instanceof UiContainer) {
      List<UiNode> children = ((UiContainer) node).children();
      hash = mixFingerprint(hash, children.size());
      for (UiNode child : children) {
        hash = hashDataChainNode(child, wanted, hash);
      }
    }
    return hash;
  }

  private static long hashVisibleSubtreeState(UiNode node, long seed) {
    // Tabs/Table 的内部 selectedIndex 不是外部 committed ViewModel 刷新，不能用来满足动作后置条件。
    long hash = seed;
    if (node instanceof Button) {
      Button button = (Button) node;
      hash = mixFingerprint(hash, button.label().hashCode());
      hash = mixFingerprint(hash, button.isEnabled() ? 1 : 0);
      hash = mixFingerprint(hash, button.isSelected() ? 1 : 0);
    } else if (node instanceof Text) {
      hash = mixFingerprint(hash, ((Text) node).text().hashCode());
    } else if (node instanceof TradingTextFieldV1) {
      hash = mixFingerprint(hash, ((TradingTextFieldV1) node).text().hashCode());
    } else if (node instanceof TradingSliderV1) {
      hash = mixFingerprint(hash, ((TradingSliderV1) node).value());
      hash = mixFingerprint(hash, ((TradingSliderV1) node).isEnabled() ? 1 : 0);
    } else if (node instanceof GlyphButton) {
      GlyphButton glyph = (GlyphButton) node;
      hash = mixFingerprint(hash, glyph.kind().ordinal());
      hash = mixFingerprint(hash, glyph.isEnabled() ? 1 : 0);
    } else if (node instanceof PriceChartCanvasV1) {
      PriceChartCanvasV1 canvas = (PriceChartCanvasV1) node;
      hash = mixFingerprint(hash, canvas.viewport().hashCode());
      hash = mixFingerprint(hash, canvas.priceViewport().hashCode());
    }
    if (node instanceof UiContainer) {
      for (UiNode child : ((UiContainer) node).children()) {
        hash = hashVisibleSubtreeState(child, hash);
      }
    }
    return hash;
  }

  private static long mixFingerprint(long hash, int value) {
    long next = hash ^ (long) value;
    return next * 1099511628211L;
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
    setKeyboardFocus(node, node != content, true);
    if (node == content) {
      focusTraversal.clearCurrent();
    }
  }

  private void setKeyboardFocus(UiNode next, boolean visible, boolean reveal) {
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
    if (reveal) {
      ensureFocusVisible(next);
    }
  }

  /**
   * 将键盘焦点节点逐层滚入所有祖先 ScrollView 的可见视口。
   *
   * <p>滚动会让 ScrollView 整个子树同时平移，所以从内到外逐层处理时，内层滚动后的最新 node.bounds()
   * 会直接参与外层视口差额计算。高度超过视口的节点（例如整张公司热力图）只要与视口有交集就不强行回顶或沉底， 避免 Tab
   * 到容器本身时把用户正在看的区域整页滚走；完全位于视口之外时才对齐最近边缘。
   */
  private void ensureFocusVisible(UiNode node) {
    if (node == null) {
      return;
    }
    UiContainer parent = node.parentNode();
    while (parent != null) {
      if (parent instanceof ScrollView) {
        revealInScrollView((ScrollView) parent, node);
      }
      parent = parent.parentNode();
    }
  }

  private static void revealInScrollView(ScrollView scroll, UiNode target) {
    UiRect viewport = scroll.contentViewport();
    UiRect bounds = target.bounds();
    if (!viewport.isPositive() || !bounds.isPositive()) {
      return;
    }
    int delta = 0;
    if (bounds.height() > viewport.height()) {
      if (bounds.bottom() <= viewport.y()) {
        delta = (int) Math.floor(bounds.bottom() - viewport.y());
      } else if (bounds.y() >= viewport.bottom()) {
        delta = (int) Math.ceil(bounds.y() - viewport.bottom());
      }
    } else if (bounds.y() < viewport.y()) {
      delta = (int) Math.floor(bounds.y() - viewport.y());
    } else if (bounds.bottom() > viewport.bottom()) {
      delta = (int) Math.ceil(bounds.bottom() - viewport.bottom());
    }
    if (delta != 0) {
      scroll.scrollBy(delta);
    }
  }
}
