/*
 * 职责：描述一个 UI 命令的稳定 ID、本地化标签、可用性、禁用原因和目标工作区。
 * 边界：该对象只供 Presenter/渲染层展示和选择，不执行命令，也不读取账本或订单状态。
 */
package org.sectorbourse.ui;

import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/** 不可变命令可用性、导航和本地化元数据。 */
public final class CommandDescriptor {
  private static final Pattern ID_PATTERN = Pattern.compile("^[a-z0-9_.-]+$");
  private static final Pattern SHORTCUT_PATTERN = Pattern.compile("^[A-Z0-9+_-]+$");

  /** 命令的稳定机器标识，用于选项回调和测试定位。 */
  private final String id;

  /** 呈现层意图，不代表业务实现。 */
  private final CommandIntent intent;

  /** 默认本地化标签键。 */
  private final String labelKey;

  /** 键盘与读屏使用的无障碍标签键。 */
  private final String accessibilityKey;

  /** 由 Presenter 或后端显式提供的可用性。 */
  private final boolean enabled;

  /** 禁用时必须存在的本地化原因键。 */
  private final Optional<String> disabledReasonKey;

  /** 仅导航命令使用的目标工作区。 */
  private final Optional<WorkspaceId> destination;

  /** 可选的稳定键盘快捷键机器标签。 */
  private final Optional<String> keyboardShortcut;

  /** 创建命令描述符；启用状态、禁用原因和导航目标必须保持一致。 */
  public CommandDescriptor(
      String id,
      CommandIntent intent,
      String labelKey,
      String accessibilityKey,
      boolean enabled,
      Optional<String> disabledReasonKey,
      Optional<WorkspaceId> destination,
      Optional<String> keyboardShortcut) {
    Objects.requireNonNull(id, "id");
    if (!ID_PATTERN.matcher(id).matches()) {
      throw new IllegalArgumentException("invalid command id: " + id);
    }
    this.id = id;
    this.intent = Objects.requireNonNull(intent, "intent");
    this.labelKey = UiResourceKey.require(labelKey);
    this.accessibilityKey = UiResourceKey.require(accessibilityKey);
    this.enabled = enabled;
    this.disabledReasonKey = Objects.requireNonNull(disabledReasonKey, "disabledReasonKey");
    this.destination = Objects.requireNonNull(destination, "destination");
    this.keyboardShortcut = Objects.requireNonNull(keyboardShortcut, "keyboardShortcut");
    if (enabled && this.disabledReasonKey.isPresent()) {
      throw new IllegalArgumentException("enabled command cannot carry a disabled reason");
    }
    if (!enabled && !this.disabledReasonKey.isPresent()) {
      throw new IllegalArgumentException("disabled command requires a disabled reason");
    }
    if (this.disabledReasonKey.isPresent()) {
      UiResourceKey.require(this.disabledReasonKey.get());
    }
    if (intent == CommandIntent.NAVIGATE && !this.destination.isPresent()) {
      throw new IllegalArgumentException("navigation command requires a destination");
    }
    if (intent != CommandIntent.NAVIGATE && this.destination.isPresent()) {
      throw new IllegalArgumentException("only navigation commands may carry a destination");
    }
    if (this.keyboardShortcut.isPresent()
        && !SHORTCUT_PATTERN.matcher(this.keyboardShortcut.get()).matches()) {
      throw new IllegalArgumentException(
          "invalid keyboard shortcut: " + this.keyboardShortcut.get());
    }
  }

  /** 使用意图默认标签创建可用命令。 */
  public static CommandDescriptor enabled(
      String id, CommandIntent intent, Optional<WorkspaceId> destination) {
    Objects.requireNonNull(intent, "intent");
    return new CommandDescriptor(
        id,
        intent,
        intent.labelKey(),
        intent.accessibilityKey(),
        true,
        Optional.<String>empty(),
        destination,
        Optional.<String>empty());
  }

  /** 使用意图默认标签创建禁用命令，并强制携带禁用原因键。 */
  public static CommandDescriptor disabled(
      String id,
      CommandIntent intent,
      String disabledReasonKey,
      Optional<WorkspaceId> destination) {
    Objects.requireNonNull(intent, "intent");
    return new CommandDescriptor(
        id,
        intent,
        intent.labelKey(),
        intent.accessibilityKey(),
        false,
        Optional.of(UiResourceKey.require(disabledReasonKey)),
        destination,
        Optional.<String>empty());
  }

  /** 创建指向指定工作区的可用导航命令。 */
  public static CommandDescriptor navigation(WorkspaceId workspace) {
    Objects.requireNonNull(workspace, "workspace");
    return new CommandDescriptor(
        "nav." + workspace.id(),
        CommandIntent.NAVIGATE,
        workspace.labelKey(),
        workspace.labelKey(),
        true,
        Optional.<String>empty(),
        Optional.of(workspace),
        Optional.<String>empty());
  }

  /** 返回保留全部元数据的禁用副本及本地化原因。 */
  public CommandDescriptor withDisabledReason(String reasonKey) {
    return new CommandDescriptor(
        id,
        intent,
        labelKey,
        accessibilityKey,
        false,
        Optional.of(UiResourceKey.require(reasonKey)),
        destination,
        keyboardShortcut);
  }

  public String id() {
    return id;
  }

  public CommandIntent intent() {
    return intent;
  }

  public String labelKey() {
    return labelKey;
  }

  public String accessibilityKey() {
    return accessibilityKey;
  }

  public boolean isEnabled() {
    return enabled;
  }

  public Optional<String> disabledReasonKey() {
    return disabledReasonKey;
  }

  public Optional<WorkspaceId> destination() {
    return destination;
  }

  public Optional<String> keyboardShortcut() {
    return keyboardShortcut;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CommandDescriptor)) {
      return false;
    }
    CommandDescriptor that = (CommandDescriptor) other;
    return enabled == that.enabled
        && id.equals(that.id)
        && intent == that.intent
        && labelKey.equals(that.labelKey)
        && accessibilityKey.equals(that.accessibilityKey)
        && disabledReasonKey.equals(that.disabledReasonKey)
        && destination.equals(that.destination)
        && keyboardShortcut.equals(that.keyboardShortcut);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        id,
        intent,
        labelKey,
        accessibilityKey,
        Boolean.valueOf(enabled),
        disabledReasonKey,
        destination,
        keyboardShortcut);
  }
}
