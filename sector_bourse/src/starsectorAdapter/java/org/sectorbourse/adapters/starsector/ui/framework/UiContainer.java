/*
 * 职责：维护 retained tree 的有序直接子节点，并提供默认绘制与命中遍历。
 * 输入/输出：子节点增删输出稳定结构顺序和 TREE 失效；输入点输出最上层命中的子节点。
 * 不变量：同一节点只能有一个父容器；父子附加形成环时拒绝；子节点列表对外只读。
 * 线程/生命周期：只在 UI 主线程操作；容器不拥有业务状态或持久化句柄。
 * 失败语义：非法结构变更立即拒绝；没有根失效队列时失效请求不产生宿主副作用。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** retained tree 容器基类，维护有序子节点并负责默认绘制和命中遍历。 */
public abstract class UiContainer extends UiNode {
  private final List<UiNode> children = new ArrayList<UiNode>();
  private final List<UiNode> childrenView = Collections.unmodifiableList(children);

  /** 创建容器并附加初始有序子节点。 */
  @SuppressFBWarnings(
      value = "CT_CONSTRUCTOR_THROW",
      justification = "UiContainer is abstract and never exposes a partially constructed instance.")
  protected UiContainer(UiStyle style, UiNode... initialChildren) {
    super(style);
    Objects.requireNonNull(initialChildren, "initialChildren");
    for (UiNode child : initialChildren) {
      appendChild(child);
    }
  }

  /** 添加直接子节点；结构变化升级为整树失效。 */
  public final UiContainer addChild(UiNode child) {
    validateChildAddition(children.size(), child);
    appendChild(child);
    return this;
  }

  private void appendChild(UiNode child) {
    Objects.requireNonNull(child, "child");
    if (child == this) {
      throw new IllegalArgumentException("a container cannot contain itself");
    }
    if (!children.contains(child)) {
      child.attachTo(this);
      children.add(child);
      invalidateTree();
    }
  }

  /** 移除直接子节点；结构变化升级为整树失效。 */
  public final boolean removeChild(UiNode child) {
    if (children.contains(child)) {
      validateChildRemoval(children.size(), child);
    }
    boolean removed = children.remove(child);
    if (removed) {
      child.detachFrom(this);
      invalidateTree();
    }
    return removed;
  }

  /** 固定容量容器在此拒绝超额子节点。 */
  protected void validateChildAddition(int currentSize, UiNode child) {}

  /** 至少保留一个子节点的容器在此拒绝非法删除。 */
  protected void validateChildRemoval(int currentSize, UiNode child) {}

  /** 返回不可变的有序子节点快照。 */
  public final List<UiNode> children() {
    return childrenView;
  }

  @Override
  void translateTree(float deltaX, float deltaY) {
    super.translateTree(deltaX, deltaY);
    for (int index = 0; index < children.size(); index++) {
      children.get(index).translateTree(deltaX, deltaY);
    }
  }

  @Override
  void clearPointerHoverTree() {
    super.clearPointerHoverTree();
    for (int index = 0; index < children.size(); index++) {
      children.get(index).clearPointerHoverTree();
    }
  }

  @Override
  boolean hasTransientAnimation(long nowNanos) {
    if (super.hasTransientAnimation(nowNanos)) {
      return true;
    }
    for (int index = 0; index < children.size(); index++) {
      if (children.get(index).hasTransientAnimation(nowNanos)) {
        return true;
      }
    }
    return false;
  }

  /** 从最上层子节点向下执行命中测试。 */
  @Override
  public UiNode hitTest(float pointX, float pointY) {
    if (!bounds().contains(pointX, pointY)) {
      return null;
    }
    for (int index = children.size() - 1; index >= 0; index--) {
      UiNode hit = children.get(index).hitTest(pointX, pointY);
      if (hit != null) {
        return hit;
      }
    }
    return this;
  }

  /** 按子节点顺序绘制。 */
  @Override
  public void paint(UiRenderContext context) {
    super.paint(context);
    for (UiNode child : children) {
      if (context.intersectsClip(child.bounds())) {
        child.paint(context);
      }
    }
  }
}
