/*
 * 职责：组合顶栏状态片段、整体视图状态和终端只读标志。
 * 边界：片段必须显式携带本地化键和非颜色语义，不在渲染时推导业务健康状态。
 */
package org.sectorbourse.ui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** 由非空展示片段组成的不可变终端状态栏。 */
public final class StatusLineModel {
  /** 状态片段的语义严重度。 */
  public enum Severity {
    /** 中性信息。 */
    INFO,
    /** 健康状态。 */
    OK,
    /** 降级或陈旧状态。 */
    WARNING,
    /** 阻断或失败状态。 */
    CRITICAL
  }

  private final List<StatusItem> items;
  private final UiViewState state;
  private final boolean readOnly;

  /** 创建状态栏；必须提供至少一个状态片段，并复制为不可变列表。 */
  public StatusLineModel(List<StatusItem> items, UiViewState state, boolean readOnly) {
    Objects.requireNonNull(items, "items");
    if (items.isEmpty()) {
      throw new IllegalArgumentException("status line requires at least one item");
    }
    List<StatusItem> copied = new ArrayList<StatusItem>(items.size());
    for (StatusItem item : items) {
      copied.add(Objects.requireNonNull(item, "status item"));
    }
    this.items = Collections.unmodifiableList(copied);
    this.state = Objects.requireNonNull(state, "state");
    this.readOnly = readOnly;
  }

  public List<StatusItem> items() {
    return Collections.unmodifiableList(new ArrayList<StatusItem>(items));
  }

  public UiViewState state() {
    return state;
  }

  public boolean isReadOnly() {
    return readOnly;
  }

  /** 单个本地化状态栏片段。 */
  public static final class StatusItem {
    private final String labelKey;
    private final String valueText;
    private final Severity severity;
    private final Optional<String> tooltipKey;

    /** 创建状态片段；标签键、展示值和工具提示键在构造时校验。 */
    public StatusItem(
        String labelKey, String valueText, Severity severity, Optional<String> tooltipKey) {
      this.labelKey = UiResourceKey.require(labelKey);
      this.valueText = requireText(valueText, "valueText");
      this.severity = Objects.requireNonNull(severity, "severity");
      this.tooltipKey = Objects.requireNonNull(tooltipKey, "tooltipKey");
      if (tooltipKey.isPresent()) {
        UiResourceKey.require(tooltipKey.get());
      }
    }

    private static String requireText(String value, String name) {
      Objects.requireNonNull(value, name);
      if (value.trim().isEmpty()) {
        throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
    }

    public String labelKey() {
      return labelKey;
    }

    public String valueText() {
      return valueText;
    }

    public Severity severity() {
      return severity;
    }

    public Optional<String> tooltipKey() {
      return tooltipKey;
    }
  }
}
