/*
 * 职责：携带稳定原因码、严重度、资产影响、写锁和显式恢复动作。
 * 边界：只描述已发生的错误与可执行下一步，不自动重试、回滚或修改业务状态。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** 携带资产影响、写锁和显式恢复意图的不可变错误横幅。 */
public final class ErrorBannerModel {
  private static final Pattern CODE_PATTERN = Pattern.compile("^[A-Z][A-Z0-9_]+$");

  /** 错误横幅严重度。 */
  public enum Severity {
    /** 提示信息。 */
    INFO,
    /** 不必阻断全部动作的警告。 */
    WARNING,
    /** 需要玩家关注的错误。 */
    ERROR,
    /** 必须锁定写操作的严重错误。 */
    CRITICAL
  }

  private final String code;
  private final Severity severity;
  private final String messageKey;
  private final String detailKey;
  private final boolean assetChanged;
  private final boolean readOnly;
  private final List<CommandDescriptor> recoveryActions;

  /** 创建错误横幅；原因码和至少一个类型化恢复动作必须有效。 */
  public ErrorBannerModel(
      String code,
      Severity severity,
      String messageKey,
      String detailKey,
      boolean assetChanged,
      boolean readOnly,
      List<CommandDescriptor> recoveryActions) {
    Objects.requireNonNull(code, "code");
    if (!CODE_PATTERN.matcher(code).matches()) {
      throw new IllegalArgumentException("invalid stable error code: " + code);
    }
    Objects.requireNonNull(recoveryActions, "recoveryActions");
    if (recoveryActions.isEmpty()) {
      throw new IllegalArgumentException("error banner requires a recovery action");
    }
    List<CommandDescriptor> copied = new ArrayList<CommandDescriptor>(recoveryActions.size());
    for (CommandDescriptor action : recoveryActions) {
      copied.add(Objects.requireNonNull(action, "recovery action"));
    }
    this.code = code;
    this.severity = Objects.requireNonNull(severity, "severity");
    this.messageKey = UiResourceKey.require(messageKey);
    this.detailKey = UiResourceKey.require(detailKey);
    this.assetChanged = assetChanged;
    this.readOnly = readOnly;
    this.recoveryActions = Collections.unmodifiableList(copied);
  }

  public String code() {
    return code;
  }

  public Severity severity() {
    return severity;
  }

  public String messageKey() {
    return messageKey;
  }

  public String detailKey() {
    return detailKey;
  }

  public boolean assetChanged() {
    return assetChanged;
  }

  public boolean isReadOnly() {
    return readOnly;
  }

  public List<CommandDescriptor> recoveryActions() {
    return Collections.unmodifiableList(new ArrayList<CommandDescriptor>(recoveryActions));
  }
}
