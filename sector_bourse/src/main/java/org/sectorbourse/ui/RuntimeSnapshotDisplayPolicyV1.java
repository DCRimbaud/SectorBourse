/*
 * 职责：区分当前权威运行时快照与最后一次可展示快照，稳定表达过期只读状态。
 * 边界：不读取运行时、不构造命令，也不改变快照内容；调用方仍负责写入路径的 fail-closed。
 * 最近修改：2026-12-11。
 */
package org.sectorbourse.ui;

import java.util.Objects;
import java.util.Optional;

/** 运行时快照展示策略。 */
public final class RuntimeSnapshotDisplayPolicyV1 {
  private RuntimeSnapshotDisplayPolicyV1() {}

  /** 当前快照可用时优先使用它，否则回退到最后一次成功展示的快照。 */
  public static <T> Optional<T> display(Optional<T> current, Optional<T> lastDisplayed) {
    Objects.requireNonNull(current, "current");
    Objects.requireNonNull(lastDisplayed, "lastDisplayed");
    return current.isPresent() ? current : lastDisplayed;
  }

  /** 当前权威快照缺失但仍有旧画面可展示时，界面必须进入过期只读状态。 */
  public static <T> boolean isStale(Optional<T> current, Optional<T> lastDisplayed) {
    Objects.requireNonNull(current, "current");
    Objects.requireNonNull(lastDisplayed, "lastDisplayed");
    return !current.isPresent() && lastDisplayed.isPresent();
  }
}
