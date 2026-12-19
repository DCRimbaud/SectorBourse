/*
 * 职责：维护当前一级工作区和有界后退历史，并保证重复导航不增加历史。
 * 边界：导航状态只存在于 UI 会话，不写入经济状态或存档。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 带有限后退历史的不可变终端导航状态。 */
public final class NavigationState {
  private static final int MAX_HISTORY_SIZE = 32;

  private final WorkspaceId current;
  private final List<WorkspaceId> history;

  /** 创建导航状态；历史按从旧到新保存，超过最大深度时拒绝构造。 */
  public NavigationState(WorkspaceId current, List<WorkspaceId> history) {
    this.current = Objects.requireNonNull(current, "current");
    Objects.requireNonNull(history, "history");
    if (history.size() > MAX_HISTORY_SIZE) {
      throw new IllegalArgumentException("history exceeds " + MAX_HISTORY_SIZE + " entries");
    }
    List<WorkspaceId> copied = new ArrayList<WorkspaceId>(history.size());
    for (WorkspaceId workspace : history) {
      copied.add(Objects.requireNonNull(workspace, "history workspace"));
    }
    this.history = Collections.unmodifiableList(copied);
  }

  /** 创建位于交易页且无历史的默认状态。 */
  public static NavigationState initial() {
    return initial(WorkspaceId.INSTRUMENT);
  }

  /** 创建位于指定初始工作区且无历史的状态；历史总览别名折叠到交易页。 */
  public static NavigationState initial(WorkspaceId initialWorkspace) {
    return new NavigationState(
        WorkspaceId.canonicalForNavigation(
            Objects.requireNonNull(initialWorkspace, "initialWorkspace")),
        Collections.<WorkspaceId>emptyList());
  }

  public WorkspaceId current() {
    return current;
  }

  public List<WorkspaceId> history() {
    return Collections.unmodifiableList(new ArrayList<WorkspaceId>(history));
  }

  public boolean canGoBack() {
    return !history.isEmpty();
  }

  /** 导航到目标工作区；目标已激活时返回当前实例。 */
  public NavigationState select(WorkspaceId target) {
    WorkspaceId canonical =
        WorkspaceId.canonicalForNavigation(Objects.requireNonNull(target, "target"));
    if (canonical == current) {
      return this;
    }
    List<WorkspaceId> nextHistory = new ArrayList<WorkspaceId>(history);
    nextHistory.add(current);
    if (nextHistory.size() > MAX_HISTORY_SIZE) {
      nextHistory.remove(0);
    }
    return new NavigationState(canonical, nextHistory);
  }

  /** 返回上一工作区；无历史时拒绝导航。 */
  public NavigationState back() {
    if (!canGoBack()) {
      throw new IllegalStateException("navigation history is empty");
    }
    WorkspaceId target = history.get(history.size() - 1);
    List<WorkspaceId> nextHistory = new ArrayList<WorkspaceId>(history);
    nextHistory.remove(nextHistory.size() - 1);
    return new NavigationState(target, nextHistory);
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof NavigationState)) {
      return false;
    }
    NavigationState that = (NavigationState) other;
    return current == that.current && history.equals(that.history);
  }

  @Override
  public int hashCode() {
    return 31 * current.hashCode() + history.hashCode();
  }
}
