/*
 * 职责：定义 retained UI 节点的测量、父级布局、绘制和命中契约。
 * 输入/输出：父级 MeasureSpec 产生 MeasureResult；父容器写入 UiRect；输入点返回深层命中节点。
 * 边界：节点不选择屏幕绝对坐标，不在绘制阶段读取业务状态或发交易命令。
 * 线程/生命周期：只在 UI 主线程访问；父链决定生命周期，结构变化通过共享失效队列上报。
 * 失败语义：空参数和结构环立即拒绝；未挂根节点的失效不产生宿主副作用。
 * 最近修改：2026-12-17。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.UiDataChainBindingV1;

/** retained UI 树节点基类，固定测量、布局、绘制和命中的职责边界。 */
public abstract class UiNode {
  private UiStyle style;
  private UiRect bounds = UiRect.EMPTY;
  private UiContainer parent;
  private UiInvalidation invalidation;
  private final List<UiDataChainBindingV1> dataChainBindings =
      new ArrayList<UiDataChainBindingV1>();
  private final List<UiDataChainBindingV1> dataChainBindingsView =
      Collections.unmodifiableList(dataChainBindings);

  /** 使用不可变样式创建节点。 */
  protected UiNode(UiStyle style) {
    this.style = Objects.requireNonNull(style, "style");
  }

  public final UiStyle style() {
    return style;
  }

  /** 替换样式；布局属性变化发局部 LAYOUT，仅主题键变化发局部 PAINT。 */
  public final void setStyle(UiStyle nextStyle) {
    UiStyle checked = Objects.requireNonNull(nextStyle, "nextStyle");
    if (style.equals(checked)) {
      return;
    }
    boolean layoutChanged = !style.hasSameLayout(checked);
    style = checked;
    if (layoutChanged) {
      invalidate(UiInvalidation.Kind.LAYOUT, bounds);
    } else {
      invalidate(UiInvalidation.Kind.PAINT, bounds);
    }
  }

  public final UiRect bounds() {
    return bounds;
  }

  /**
   * 绑定当前节点对应的生产字段或交互控件声明。
   *
   * <p>同一节点只能绑定一个入口；重复绑定不同契约会在构造期失败，防止后挂契约覆盖真实来源。
   */
  public final void bindDataChain(UiDataChainBindingV1 binding) {
    UiDataChainBindingV1 checked = Objects.requireNonNull(binding, "binding");
    for (UiDataChainBindingV1 existing : dataChainBindings) {
      if (existing.id.equals(checked.id)) {
        if (existing.kind != checked.kind) {
          throw new IllegalStateException(
              "UI node already has a different data-chain binding: " + existing.id);
        }
        return;
      }
    }
    dataChainBindings.add(checked);
  }

  /** 返回当前生产绑定；未登记的真实控件由根观察器上报 mismatch。 */
  public final UiDataChainBindingV1 dataChainBinding() {
    for (UiDataChainBindingV1 binding : dataChainBindings) {
      if (binding.kind == org.sectorbourse.ui.UiDataChainInventoryV1.Kind.INTERACTIVE_CONTROL) {
        return binding;
      }
    }
    return dataChainBindings.isEmpty() ? null : dataChainBindings.get(0);
  }

  /** 返回节点承载的全部动态字段或交互控制绑定。 */
  public final List<UiDataChainBindingV1> dataChainBindings() {
    return dataChainBindingsView;
  }

  /** 滚动位置变化时仅平移已有几何，不重新测量文本或子布局。 */
  void translateTree(float deltaX, float deltaY) {
    if ((deltaX == 0f && deltaY == 0f) || !Float.isFinite(deltaX) || !Float.isFinite(deltaY)) {
      return;
    }
    bounds = UiRect.of(bounds.x() + deltaX, bounds.y() + deltaY, bounds.width(), bounds.height());
  }

  /** 是否仍有人工计时动画需要逐帧重绘；宿主可据此暂时绕过静态绘制缓存。 */
  boolean hasTransientAnimation(long nowNanos) {
    return false;
  }

  /** 应用父布局分配的边界；普通组件不能自行选择屏幕绝对坐标。 */
  final void assignBounds(UiRect nextBounds) {
    assignBounds(nextBounds, UiTextMeasureContext.FALLBACK);
  }

  /** 应用父布局分配的边界，并允许容器使用同一文本度量完成二次布局。 */
  final void assignBounds(UiRect nextBounds, UiTextMeasureContext context) {
    bounds = Objects.requireNonNull(nextBounds, "nextBounds");
    onLayout(bounds, context == null ? UiTextMeasureContext.FALLBACK : context);
  }

  /** 容器在获得边界后安排子节点的布局钩子。 */
  protected void onLayout(UiRect assignedBounds) {}

  /** 带文本度量的布局钩子；默认兼容只处理几何的旧节点。 */
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    onLayout(assignedBounds);
  }

  /** 按父级宽高约束测量节点。 */
  public abstract MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec);

  /** 带共享文本度量的测量入口；旧节点默认忽略度量上下文。 */
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    return measure(widthSpec, heightSpec);
  }

  /** 在当前绘制阶段绘制节点；不得在此发交易命令或读取可变领域状态。 */
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
  }

  /**
   * 处理已由根层栈路由到本节点的输入。
   *
   * @param event 标准化输入事件
   * @return 本节点是否消费事件
   */
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    return false;
  }

  /** 根焦点发生变化时通知叶节点；默认无状态节点忽略该事件。 */
  protected void onFocusChanged(boolean focused) {}

  final void notifyFocusChanged(boolean focused) {
    onFocusChanged(focused);
  }

  /**
   * 根层是否叠加通用键盘焦点环。
   *
   * <p>已有自绘焦点边框、模态轮廓或逐项焦点表达的节点返回 false，避免外层再套一层不同几何。
   */
  protected boolean usesRootFocusRing() {
    return true;
  }

  /** 根层通用焦点环采用的圆角半径；默认与共享控件的圆角一致。 */
  protected float rootFocusRingRadius(UiRenderContext context) {
    return context.theme().borders().controlRadius();
  }

  /** 根指针离开节点命中链时通知可交互叶节点清理 hover 或游标状态。 */
  protected void onPointerExit() {}

  /**
   * 清除节点子树中依赖指针位置的临时悬停/按压状态。
   *
   * <p>滚动只平移 retained 子树，不改变指针坐标；移动前命中的子控件在移动后已不在鼠标下。 默认只通知当前节点，容器覆写后递归子节点，调用方不必了解具体控件类型。
   */
  void clearPointerHoverTree() {
    onPointerExit();
  }

  final void notifyPointerExit() {
    onPointerExit();
  }

  /** 宿主确认主键已抬起且释放事件丢失时，通知捕获节点收尾拖动状态。 */
  protected void onPointerCaptureCancelled() {}

  final void notifyPointerCaptureCancelled() {
    onPointerCaptureCancelled();
  }

  /**
   * 将未消费事件沿 retained 父链冒泡，不重复调用当前节点。
   *
   * @param event 标准化输入事件
   * @return 是否有祖先消费事件
   */
  public final boolean bubbleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    UiNode current = parent;
    while (current != null) {
      if (current.handleInput(event)) {
        return true;
      }
      current = current.parent;
    }
    return false;
  }

  /** 返回最深层命中节点；当前节点自身为终点时返回自身。 */
  public UiNode hitTest(float pointX, float pointY) {
    return bounds.contains(pointX, pointY) ? this : null;
  }

  /** 安装由根统一持有的失效队列。 */
  final void setInvalidation(UiInvalidation sink) {
    invalidation = Objects.requireNonNull(sink, "sink");
  }

  /** 标记一个局部重绘矩形。 */
  public final void invalidate(UiRect region) {
    invalidate(UiInvalidation.Kind.PAINT, region);
  }

  final void invalidate(UiInvalidation.Kind kind, UiRect region) {
    UiInvalidation sink = resolveInvalidation();
    if (sink != null) {
      sink.invalidate(kind, Objects.requireNonNull(region, "region"));
    }
  }

  final void invalidateTree() {
    invalidate(UiInvalidation.Kind.TREE, bounds);
  }

  final void invalidateLayout() {
    invalidate(UiInvalidation.Kind.LAYOUT, bounds);
  }

  private UiInvalidation resolveInvalidation() {
    UiNode current = this;
    while (current != null) {
      if (current.invalidation != null) {
        return current.invalidation;
      }
      current = current.parent;
    }
    return null;
  }

  /** 返回父容器；根节点返回空。 */
  protected final UiContainer parentNode() {
    return parent;
  }

  final void attachTo(UiContainer nextParent) {
    if (parent != null && parent != nextParent) {
      throw new IllegalStateException("UI node already belongs to another container");
    }
    if (nextParent.hasAncestorOrSelf(this)) {
      throw new IllegalArgumentException("UI node attachment would create a cycle");
    }
    parent = nextParent;
  }

  final void detachFrom(UiContainer expectedParent) {
    if (parent == expectedParent) {
      parent = null;
    }
  }

  /** 沿父链检查节点是否会造成结构环。 */
  final boolean hasAncestorOrSelf(UiNode candidate) {
    UiNode current = this;
    while (current != null) {
      if (current == candidate) {
        return true;
      }
      current = current.parent;
    }
    return false;
  }

  /** 判断当前节点是否位于指定焦点 owner 的子树中。 */
  final boolean isDescendantOf(UiNode owner) {
    UiNode current = this;
    while (current != null) {
      if (current == owner) {
        return true;
      }
      current = current.parent;
    }
    return false;
  }
}
