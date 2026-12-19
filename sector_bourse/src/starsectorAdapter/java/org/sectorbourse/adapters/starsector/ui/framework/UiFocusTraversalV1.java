/*
 * 职责：维护 retained UI 的确定性焦点目标和 Tab 顺序。
 * 边界：只管理节点引用和循环顺序，不读取控件业务状态，不移动布局。
 * 最近修改：2026-12-12。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 单根 retained UI 的焦点目标顺序。 */
public final class UiFocusTraversalV1 {
  private final List<UiNode> targets = new ArrayList<UiNode>();
  private UiNode current;

  public void add(UiNode node) {
    UiNode required = Objects.requireNonNull(node, "node");
    if (!targets.contains(required)) {
      targets.add(required);
    }
  }

  public void remove(UiNode node) {
    targets.remove(node);
    if (current == node) {
      current = targets.isEmpty() ? null : targets.get(0);
    }
  }

  /** 移除指定 retained 子树内的全部焦点目标，避免浮层替换后留下迟到焦点。 */
  public List<UiNode> removeWithin(UiNode scope) {
    UiNode requiredScope = Objects.requireNonNull(scope, "scope");
    List<UiNode> removed = new ArrayList<UiNode>();
    for (int index = targets.size() - 1; index >= 0; index--) {
      UiNode target = targets.get(index);
      if (target.isDescendantOf(requiredScope)) {
        removed.add(target);
        targets.remove(index);
      }
    }
    if (current != null && current.isDescendantOf(requiredScope)) {
      current = targets.isEmpty() ? null : targets.get(0);
    }
    return Collections.unmodifiableList(removed);
  }

  public void clear() {
    targets.clear();
    current = null;
  }

  /** 保留已注册目标，只清除当前焦点游标。 */
  public void clearCurrent() {
    current = null;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "The traversal intentionally retains host-owned focusable nodes.")
  public void focus(UiNode node) {
    if (node == null) {
      current = null;
      return;
    }
    add(node);
    current = node;
  }

  public boolean next(boolean reverse) {
    if (targets.isEmpty()) {
      current = null;
      return false;
    }
    int currentIndex = targets.indexOf(current);
    if (currentIndex < 0) {
      current = targets.get(reverse ? targets.size() - 1 : 0);
      return true;
    }
    int delta = reverse ? -1 : 1;
    current = targets.get(Math.floorMod(currentIndex + delta, targets.size()));
    return true;
  }

  /** 只遍历指定 retained 子树内的目标，供 Modal 独占焦点时使用。 */
  public boolean nextWithin(UiNode scope, boolean reverse) {
    UiNode requiredScope = Objects.requireNonNull(scope, "scope");
    List<UiNode> scoped = new ArrayList<UiNode>();
    for (UiNode target : targets) {
      if (target.isDescendantOf(requiredScope)) {
        scoped.add(target);
      }
    }
    if (scoped.isEmpty()) {
      current = null;
      return false;
    }
    int currentIndex = scoped.indexOf(current);
    if (currentIndex < 0) {
      current = scoped.get(reverse ? scoped.size() - 1 : 0);
      return true;
    }
    int delta = reverse ? -1 : 1;
    current = scoped.get(Math.floorMod(currentIndex + delta, scoped.size()));
    return true;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The traversal intentionally exposes the current retained focus owner.")
  public UiNode current() {
    return current;
  }

  /** 返回指针命中节点所属的最近注册焦点 owner；未命中返回 null。 */
  UiNode ownerFor(UiNode hit) {
    if (hit == null) {
      return null;
    }
    UiNode owner = null;
    for (UiNode target : targets) {
      if (hit.isDescendantOf(target)) {
        if (owner == null || target.isDescendantOf(owner)) {
          owner = target;
        }
      }
    }
    return owner;
  }

  public int size() {
    return targets.size();
  }

  public List<UiNode> targets() {
    return Collections.unmodifiableList(targets);
  }
}
