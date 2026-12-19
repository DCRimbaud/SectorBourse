/*
 * 职责：定义文本终端可显示和执行的显式测试动作及持久化场景摘要。
 * 边界：正常玩法使用 Disabled 实现；测试动作不得成为生产交易依赖。
 */
package org.sectorbourse.adapters.starsector.ui;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** 文本终端使用的窄接口，仅承载显式测试动作。 */
public interface TerminalTestToolHost {
  /** 判断玩家或测试配置是否允许显示和执行测试工具。 */
  boolean enabled();

  /** 返回当前战役可用动作；禁测时返回空列表。 */
  List<Action> actions();

  /** 按稳定 ID 执行动作；不可用或失败时返回空，结果文本由宿主提供。 */
  Optional<String> execute(String actionId);

  /** 返回当前持久化验收场景进度；无活动场景时为空。 */
  default Optional<String> activeScenarioSummary() {
    return Optional.empty();
  }

  /** 单个测试动作的不可变展示描述。 */
  final class Action {
    private final String id;
    private final String labelKey;
    private final String fallbackLabel;
    private final Object[] formatArgs;

    /** 创建动作描述；ID、标签键和回退文本必须非空，格式参数会防御性复制。 */
    public Action(String id, String labelKey, String fallbackLabel, Object... formatArgs) {
      this.id = requireText(id, "id");
      this.labelKey = requireText(labelKey, "labelKey");
      this.fallbackLabel = requireText(fallbackLabel, "fallbackLabel");
      this.formatArgs = formatArgs == null ? new Object[0] : formatArgs.clone();
      for (Object value : this.formatArgs) {
        Objects.requireNonNull(value, "formatArgs element");
      }
    }

    public String id() {
      return id;
    }

    public String labelKey() {
      return labelKey;
    }

    public String fallbackLabel() {
      return fallbackLabel;
    }

    public Object[] formatArgs() {
      return formatArgs.clone();
    }

    private static String requireText(String value, String label) {
      Objects.requireNonNull(value, label);
      String trimmed = value.trim();
      if (trimmed.isEmpty()) {
        throw new IllegalArgumentException(label + " must not be blank");
      }
      return trimmed;
    }
  }

  /** 非测试终端和未显式启用测试的测试用例使用的禁用实现。 */
  final class Disabled implements TerminalTestToolHost {
    @Override
    public boolean enabled() {
      return false;
    }

    @Override
    public List<Action> actions() {
      return Collections.emptyList();
    }

    @Override
    public Optional<String> execute(String actionId) {
      return Optional.empty();
    }
  }
}
