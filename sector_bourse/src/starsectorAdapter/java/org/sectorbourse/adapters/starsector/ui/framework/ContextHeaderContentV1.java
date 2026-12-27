/*
 * 职责：声明工作台顶部上下文信息条的已格式化标题、主值、辅助说明、状态和可选单一动作。
 * 输入/输出：业务层提供玩家可读文案、语义色、稳定动作 ID 与回调；视图输出同一内容规格。
 * 不变量：所有文本有界且允许为空；动作 ID 和标签非空；视图不读取业务状态或重新格式化单位。
 * 边界：不测量、不布局、不执行交易或导航，也不包含隐藏字段、诊断码或第二条滚动/覆盖路径。
 * 失败语义：超长文本、非法动作 ID/标签或空回调在构造期拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 运行时和 Java2D 预览共同消费的顶部上下文信息条规格。 */
public final class ContextHeaderContentV1 {
  /** 信息条文本和动作的语义色。 */
  public enum ToneV1 {
    TEXT,
    MUTED,
    ACCENT,
    INFO,
    POSITIVE,
    NEGATIVE,
    WARNING,
    SUCCESS,
    CRITICAL;

    public int argb() {
      UiTheme.Colors colors = UiTheme.defaults().colors();
      switch (this) {
        case MUTED:
          return colors.mutedText();
        case ACCENT:
          return colors.focus();
        case INFO:
          return colors.info();
        case POSITIVE:
          return colors.positive();
        case NEGATIVE:
          return colors.negative();
        case WARNING:
          return colors.warning();
        case SUCCESS:
          return colors.success();
        case CRITICAL:
          return colors.critical();
        case TEXT:
        default:
          return colors.text();
      }
    }
  }

  /** 信息条内唯一可选动作；由共享 Button 持有命中、焦点和激活。 */
  public static final class ActionV1 {
    private final String id;
    private final String label;
    private final boolean enabled;
    private final boolean selected;
    private final ToneV1 tone;
    private final Runnable activation;

    public ActionV1(
        String id,
        String label,
        boolean enabled,
        boolean selected,
        ToneV1 tone,
        Runnable activation) {
      this.id = requireText(id, "action id", 96);
      this.label = requireText(label, "action label", 120);
      this.enabled = enabled;
      this.selected = selected;
      this.tone = Objects.requireNonNull(tone, "tone");
      this.activation = Objects.requireNonNull(activation, "activation");
    }

    public String id() {
      return id;
    }

    public String label() {
      return label;
    }

    public boolean enabled() {
      return enabled;
    }

    public boolean selected() {
      return selected;
    }

    public ToneV1 tone() {
      return tone;
    }

    public Runnable activation() {
      return activation;
    }
  }

  /** 受控 builder，默认所有文本为空、色调为正文。 */
  public static final class BuilderV1 {
    private String leading = "";
    private ToneV1 leadingTone = ToneV1.TEXT;
    private List<UiTextHighlightV1> leadingHighlights = Collections.emptyList();
    private String trailingValue = "";
    private String trailingMeta = "";
    private ToneV1 trailingTone = ToneV1.TEXT;
    private String detail = "";
    private ToneV1 detailTone = ToneV1.MUTED;
    private String detailRight = "";
    private ToneV1 detailRightTone = ToneV1.INFO;
    private List<UiTextHighlightV1> detailRightHighlights = Collections.emptyList();
    private ActionV1 action;

    public BuilderV1 leading(String value, ToneV1 tone) {
      leading = optionalText(value, "leading", 240);
      leadingTone = Objects.requireNonNull(tone, "leading tone");
      return this;
    }

    /** 指定 leading 文本内需要独立着色的精确子串。 */
    public BuilderV1 leadingHighlights(UiTextHighlightV1... values) {
      leadingHighlights = copyHighlights(values);
      return this;
    }

    /** 指定 detailRight 文本内需要独立着色的精确子串。 */
    public BuilderV1 detailRightHighlights(UiTextHighlightV1... values) {
      detailRightHighlights = copyHighlights(values);
      return this;
    }

    public BuilderV1 trailing(String value, String meta, ToneV1 tone) {
      trailingValue = optionalText(value, "trailing value", 96);
      trailingMeta = optionalText(meta, "trailing meta", 160);
      trailingTone = Objects.requireNonNull(tone, "trailing tone");
      return this;
    }

    public BuilderV1 detail(String value, ToneV1 tone) {
      detail = optionalText(value, "detail", 512);
      detailTone = Objects.requireNonNull(tone, "detail tone");
      return this;
    }

    public BuilderV1 detailRight(String value, ToneV1 tone) {
      detailRight = optionalText(value, "detail right", 256);
      detailRightTone = Objects.requireNonNull(tone, "detail right tone");
      return this;
    }

    public BuilderV1 action(ActionV1 value) {
      action = value;
      return this;
    }

    public ContextHeaderContentV1 build() {
      return new ContextHeaderContentV1(this);
    }

    private static List<UiTextHighlightV1> copyHighlights(UiTextHighlightV1... values) {
      if (values == null || values.length == 0) {
        return Collections.emptyList();
      }
      List<UiTextHighlightV1> copied = new ArrayList<UiTextHighlightV1>(values.length);
      for (UiTextHighlightV1 value : values) {
        copied.add(Objects.requireNonNull(value, "highlight"));
      }
      return Collections.unmodifiableList(copied);
    }
  }

  private final String leading;
  private final ToneV1 leadingTone;
  private final List<UiTextHighlightV1> leadingHighlights;
  private final String trailingValue;
  private final String trailingMeta;
  private final ToneV1 trailingTone;
  private final String detail;
  private final ToneV1 detailTone;
  private final String detailRight;
  private final ToneV1 detailRightTone;
  private final List<UiTextHighlightV1> detailRightHighlights;
  private final ActionV1 action;

  private ContextHeaderContentV1(BuilderV1 builder) {
    leading = builder.leading;
    leadingTone = builder.leadingTone;
    leadingHighlights = builder.leadingHighlights;
    trailingValue = builder.trailingValue;
    trailingMeta = builder.trailingMeta;
    trailingTone = builder.trailingTone;
    detail = builder.detail;
    detailTone = builder.detailTone;
    detailRight = builder.detailRight;
    detailRightTone = builder.detailRightTone;
    detailRightHighlights = builder.detailRightHighlights;
    action = builder.action;
  }

  public static BuilderV1 builder() {
    return new BuilderV1();
  }

  public String leading() {
    return leading;
  }

  public ToneV1 leadingTone() {
    return leadingTone;
  }

  public List<UiTextHighlightV1> leadingHighlights() {
    return leadingHighlights;
  }

  public String trailingValue() {
    return trailingValue;
  }

  public String trailingMeta() {
    return trailingMeta;
  }

  public ToneV1 trailingTone() {
    return trailingTone;
  }

  public String detail() {
    return detail;
  }

  public ToneV1 detailTone() {
    return detailTone;
  }

  public String detailRight() {
    return detailRight;
  }

  public ToneV1 detailRightTone() {
    return detailRightTone;
  }

  public List<UiTextHighlightV1> detailRightHighlights() {
    return detailRightHighlights;
  }

  public ActionV1 action() {
    return action;
  }

  private static String optionalText(String value, String field, int maximumLength) {
    String checked = value == null ? "" : value;
    if (checked.length() > maximumLength) {
      throw new IllegalArgumentException(
          field + " must contain at most " + maximumLength + " characters");
    }
    return checked;
  }

  private static String requireText(String value, String field, int maximumLength) {
    String checked = Objects.requireNonNull(value, field).trim();
    if (checked.isEmpty() || checked.length() > maximumLength) {
      throw new IllegalArgumentException(
          field + " must contain 1 to " + maximumLength + " characters");
    }
    return checked;
  }
}
