/*
 * 职责：维护工作台浮层的 z 顺序、绝对边界、输入阻断和关闭清理。
 * 边界：不读取业务状态，不创建第二个 retained tree；每一层只包装一个 UiNode。
 * 失败语义：未布局视口、无边界节点、重复 Modal 或节点复用立即拒绝。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** 单根的 retained 浮层层栈。 */
public final class UiLayerStackV1 {
  private static final int MAX_TOASTS = 3;
  private static final Comparator<UiLayerV1> ORDER =
      Comparator.comparingInt((UiLayerV1 layer) -> layer.kind().z());

  private final List<UiLayerV1> layers = new ArrayList<UiLayerV1>();
  private UiRect viewport = UiRect.EMPTY;

  public int size() {
    return layers.size();
  }

  public boolean isEmpty() {
    return layers.isEmpty();
  }

  /**
   * 为新视口形成候选布局计划；只 measure，不移动现有层。
   *
   * <p>计划全部成功后才由 {@link #applyViewport(ViewportPlanV1)} 写入 bounds。缩小时旧请求边界会夹紧到
   * 新视口，视口恢复后仍可按原请求边界回到锚定位置。
   */
  ViewportPlanV1 prepareViewport(UiRect nextViewport) {
    return prepareViewport(nextViewport, UiTextMeasureContext.FALLBACK);
  }

  ViewportPlanV1 prepareViewport(UiRect nextViewport, UiTextMeasureContext context) {
    UiRect requiredViewport = Objects.requireNonNull(nextViewport, "nextViewport");
    UiTextMeasureContext measureContext = context == null ? UiTextMeasureContext.FALLBACK : context;
    if (!layers.isEmpty() && !requiredViewport.isPositive()) {
      throw new IllegalArgumentException("layer viewport must have positive area");
    }
    List<PreparedLayerV1> prepared = new ArrayList<PreparedLayerV1>(layers.size());
    if (requiredViewport.isPositive()) {
      for (UiLayerV1 layer : layers) {
        UiRect nextBounds = clampToViewport(layer.requestedBounds(), requiredViewport);
        layer
            .node()
            .measure(
                MeasureSpec.exactly(Math.round(nextBounds.width())),
                MeasureSpec.exactly(Math.round(nextBounds.height())),
                measureContext);
        prepared.add(new PreparedLayerV1(layer, nextBounds));
      }
    }
    return new ViewportPlanV1(requiredViewport, prepared);
  }

  /** 提交已经完成预检的视口计划。 */
  void applyViewport(ViewportPlanV1 plan) {
    applyViewport(plan, UiTextMeasureContext.FALLBACK);
  }

  void applyViewport(ViewportPlanV1 plan, UiTextMeasureContext context) {
    ViewportPlanV1 requiredPlan = Objects.requireNonNull(plan, "plan");
    viewport = requiredPlan.viewport;
    for (PreparedLayerV1 prepared : requiredPlan.layers) {
      UiLayoutPass.layoutAbsoluteOverlay(
          prepared.layer.node(),
          viewport,
          prepared.bounds,
          context == null ? UiTextMeasureContext.FALLBACK : context);
    }
  }

  /** 打开一个浮层。相同非 Toast 类型会替换旧层；Modal 永远只能有一个。 */
  public UiLayerV1 push(UiLayerKindV1 kind, UiNode node, UiRect requestedBounds, UiNode opener) {
    return pushWithResult(kind, node, requestedBounds, opener).opened();
  }

  /** 打开浮层并返回同时被替换或 Toast 预算淘汰的旧层，供根清理焦点。 */
  public PushResultV1 pushWithResult(
      UiLayerKindV1 kind, UiNode node, UiRect requestedBounds, UiNode opener) {
    Objects.requireNonNull(kind, "kind");
    Objects.requireNonNull(node, "node");
    Objects.requireNonNull(requestedBounds, "requestedBounds");
    if (!viewport.isPositive()) {
      throw new IllegalStateException("root viewport must be laid out before opening a layer");
    }
    for (UiLayerV1 existing : layers) {
      if (existing.node() == node) {
        throw new IllegalArgumentException("layer node is already open");
      }
    }
    if (kind.modal() && hasModal()) {
      throw new IllegalStateException("only one modal layer is allowed");
    }
    UiLayerV1 layer = UiLayerV1.of(kind, node, requestedBounds, opener);
    layout(layer);
    List<UiLayerV1> removed = new ArrayList<UiLayerV1>();
    if (kind != UiLayerKindV1.TOAST) {
      Optional<UiLayerV1> replaced = removeFirstMatching(kind);
      if (replaced.isPresent()) {
        removed.add(replaced.get());
      }
    }
    if (kind.modal()) {
      removeFirstMatching(UiLayerKindV1.POPOVER).ifPresent(removed::add);
      removeFirstMatching(UiLayerKindV1.TOOLTIP).ifPresent(removed::add);
      removeFirstMatching(UiLayerKindV1.HOVER_CARD).ifPresent(removed::add);
    }
    layers.add(layer);
    layers.sort(ORDER);
    removed.addAll(enforceToastLimit());
    return new PushResultV1(layer, removed);
  }

  /** 关闭最上层可交互浮层；Toast/Tooltip 不参与 Esc/外部点击关闭。 */
  public Optional<UiLayerV1> closeTop() {
    for (int index = layers.size() - 1; index >= 0; index--) {
      UiLayerV1 layer = layers.get(index);
      if (layer.kind() != UiLayerKindV1.TOAST && layer.kind() != UiLayerKindV1.TOOLTIP) {
        layers.remove(index);
        return Optional.of(layer);
      }
    }
    return Optional.empty();
  }

  /** 关闭全部浮层并返回按层级从高到低移除的层。 */
  public List<UiLayerV1> closeAll() {
    List<UiLayerV1> removed = new ArrayList<UiLayerV1>(layers);
    Collections.reverse(removed);
    layers.clear();
    return Collections.unmodifiableList(removed);
  }

  /** 外部点击只关闭最上层可外部关闭的非 Modal 浮层。 */
  public Optional<UiLayerV1> outsideClick(float x, float y) {
    for (int index = layers.size() - 1; index >= 0; index--) {
      UiLayerV1 layer = layers.get(index);
      if (layer.kind() == UiLayerKindV1.TOAST || layer.kind() == UiLayerKindV1.TOOLTIP) {
        continue;
      }
      if (layer.kind() == UiLayerKindV1.MODAL) {
        return Optional.empty();
      }
      if (!layer.node().bounds().contains(x, y)) {
        if (layer.dismissOnOutsideClick()) {
          layers.remove(index);
          return Optional.of(layer);
        }
        // 浮动窗口和可停留悬停卡不因外部点击关闭，继续检查更低层是否存在可外部关闭的 Popover。
        continue;
      }
      return Optional.empty();
    }
    return Optional.empty();
  }

  /** 返回坐标命中的最高层节点；Modal 之外返回底层阻断标记由 {@link #blocksBase} 表达。 */
  public UiNode hitTest(float x, float y) {
    for (int index = layers.size() - 1; index >= 0; index--) {
      UiLayerV1 layer = layers.get(index);
      if (layer.kind() == UiLayerKindV1.TOAST || layer.kind() == UiLayerKindV1.TOOLTIP) {
        continue;
      }
      if (!layer.node().bounds().contains(x, y)) {
        continue;
      }
      UiNode hit = layer.node().hitTest(x, y);
      return hit == null ? layer.node() : hit;
    }
    return null;
  }

  /** 判断该坐标是否应阻断基础工作区输入。 */
  public boolean blocksBase(float x, float y) {
    for (int index = layers.size() - 1; index >= 0; index--) {
      UiLayerV1 layer = layers.get(index);
      if (layer.kind() == UiLayerKindV1.TOAST || layer.kind() == UiLayerKindV1.TOOLTIP) {
        continue;
      }
      if (layer.kind().modal() && !layer.node().bounds().contains(x, y)) {
        return true;
      }
      if (layer.node().bounds().contains(x, y)) {
        return true;
      }
    }
    return false;
  }

  public List<UiLayerV1> layers() {
    return Collections.unmodifiableList(layers);
  }

  public boolean hasModal() {
    for (UiLayerV1 layer : layers) {
      if (layer.kind().modal()) {
        return true;
      }
    }
    return false;
  }

  private void layout(UiLayerV1 layer) {
    UiRect clipped = layer.requestedBounds().intersection(viewport);
    if (!clipped.isPositive()) {
      throw new IllegalArgumentException("layer bounds are outside the root viewport");
    }
    layer
        .node()
        .measure(
            MeasureSpec.exactly(Math.round(clipped.width())),
            MeasureSpec.exactly(Math.round(clipped.height())));
    UiLayoutPass.layoutAbsoluteOverlay(layer.node(), viewport, clipped);
  }

  private static UiRect clampToViewport(UiRect requested, UiRect targetViewport) {
    float width = Math.min(requested.width(), targetViewport.width());
    float height = Math.min(requested.height(), targetViewport.height());
    float maximumX = Math.max(targetViewport.x(), targetViewport.right() - width);
    float maximumY = Math.max(targetViewport.y(), targetViewport.bottom() - height);
    float x = Math.max(targetViewport.x(), Math.min(maximumX, requested.x()));
    float y = Math.max(targetViewport.y(), Math.min(maximumY, requested.y()));
    return UiRect.of(x, y, width, height);
  }

  private Optional<UiLayerV1> removeFirstMatching(UiLayerKindV1 kind) {
    for (int index = 0; index < layers.size(); index++) {
      if (layers.get(index).kind() == kind) {
        return Optional.of(layers.remove(index));
      }
    }
    return Optional.empty();
  }

  private List<UiLayerV1> enforceToastLimit() {
    List<UiLayerV1> removed = new ArrayList<UiLayerV1>();
    int toastCount = 0;
    for (int index = 0; index < layers.size(); index++) {
      if (layers.get(index).kind() == UiLayerKindV1.TOAST) {
        toastCount++;
      }
    }
    while (toastCount > MAX_TOASTS) {
      for (int index = 0; index < layers.size(); index++) {
        if (layers.get(index).kind() == UiLayerKindV1.TOAST) {
          removed.add(layers.remove(index));
          toastCount--;
          break;
        }
      }
    }
    return removed;
  }

  /** 预检完成且尚未提交的根视口层布局。 */
  static final class ViewportPlanV1 {
    private final UiRect viewport;
    private final List<PreparedLayerV1> layers;

    private ViewportPlanV1(UiRect viewport, List<PreparedLayerV1> layers) {
      this.viewport = viewport;
      this.layers = Collections.unmodifiableList(new ArrayList<PreparedLayerV1>(layers));
    }
  }

  private static final class PreparedLayerV1 {
    private final UiLayerV1 layer;
    private final UiRect bounds;

    private PreparedLayerV1(UiLayerV1 layer, UiRect bounds) {
      this.layer = layer;
      this.bounds = bounds;
    }
  }

  /** 一次 push 的打开层与被移除层。 */
  public static final class PushResultV1 {
    private final UiLayerV1 opened;
    private final List<UiLayerV1> removed;

    private PushResultV1(UiLayerV1 opened, List<UiLayerV1> removed) {
      this.opened = opened;
      this.removed = Collections.unmodifiableList(new ArrayList<UiLayerV1>(removed));
    }

    public UiLayerV1 opened() {
      return opened;
    }

    public List<UiLayerV1> removed() {
      return removed;
    }
  }
}
