/*
 * 职责：声明高密度双列卡片网格的不可变内容，包括标题、卡片顺序、进度和点击动作。
 * 输入/输出：业务层提供已格式化文字、语义色与回调，输出供共享 retained 网格消费的内容。
 * 不变量：卡片 ID 在组内唯一；进度只允许“无进度”或闭区间 [0,1]；动作与启用状态在构造期闭合。
 * 边界：不读取业务状态、不计算数值、不绘制像素，也不决定最终列数；列数只表达调用方偏好。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 订单卡片、摘要卡片等共享网格的声明式内容模型。 */
public final class UiCardGridViewContentV1 {
  /** 表示卡片不绘制进度条，避免把未知状态伪装成 0%。 */
  public static final float NO_PROGRESS = -1f;

  /** 单张卡片；所有文本均由调用方按当前语言格式化完成。 */
  public static final class CardV1 {
    private final String id;
    private final String badge;
    private final String title;
    private final String status;
    private final String metric;
    private final String value;
    private final String footerLeft;
    private final String footerRight;
    private final float progress;
    private final UiSemanticToneV1 tone;
    private final int titleColorArgb;
    private final boolean selected;
    private final boolean enabled;
    private final Runnable action;

    public CardV1(
        String id,
        String badge,
        String title,
        String status,
        String metric,
        String value,
        String footerLeft,
        String footerRight,
        float progress,
        UiSemanticToneV1 tone,
        int titleColorArgb,
        boolean selected,
        boolean enabled,
        Runnable action) {
      String checkedId = Objects.requireNonNull(id, "id").trim();
      if (checkedId.isEmpty()) {
        throw new IllegalArgumentException("card id must not be blank");
      }
      if (!Float.isFinite(progress)
          || (progress != NO_PROGRESS && (progress < 0f || progress > 1f))) {
        throw new IllegalArgumentException("card progress must be NO_PROGRESS or in [0,1]");
      }
      this.id = checkedId;
      this.badge = optionalText(badge);
      this.title = requireText(title, "title");
      this.status = optionalText(status);
      this.metric = optionalText(metric);
      this.value = optionalText(value);
      this.footerLeft = optionalText(footerLeft);
      this.footerRight = optionalText(footerRight);
      this.progress = progress;
      this.tone = Objects.requireNonNull(tone, "tone");
      this.titleColorArgb = titleColorArgb;
      this.selected = selected;
      this.enabled = enabled;
      this.action = Objects.requireNonNull(action, "action");
    }

    public String id() {
      return id;
    }

    public String badge() {
      return badge;
    }

    public String title() {
      return title;
    }

    public String status() {
      return status;
    }

    public String metric() {
      return metric;
    }

    public String value() {
      return value;
    }

    public String footerLeft() {
      return footerLeft;
    }

    public String footerRight() {
      return footerRight;
    }

    public float progress() {
      return progress;
    }

    public boolean hasProgress() {
      return progress >= 0f;
    }

    public UiSemanticToneV1 tone() {
      return tone;
    }

    public int titleColorArgb() {
      return titleColorArgb;
    }

    public boolean selected() {
      return selected;
    }

    public boolean enabled() {
      return enabled;
    }

    public Runnable action() {
      return action;
    }
  }

  private final String title;
  private final int preferredColumns;
  private final String controlId;
  private final List<CardV1> cards;

  /** 创建完整网格；空卡片集仍保留标题和空状态文案，由视图决定空状态展示。 */
  public UiCardGridViewContentV1(
      String title, int preferredColumns, String controlId, List<CardV1> cards) {
    if (preferredColumns < 1 || preferredColumns > 3) {
      throw new IllegalArgumentException("preferred columns must be in 1..3");
    }
    this.title = optionalText(title);
    this.preferredColumns = preferredColumns;
    this.controlId = optionalText(controlId);
    List<CardV1> copied = new ArrayList<CardV1>();
    Set<String> ids = new HashSet<String>();
    if (cards != null) {
      for (CardV1 card : cards) {
        CardV1 checked = Objects.requireNonNull(card, "card");
        if (!ids.add(checked.id)) {
          throw new IllegalArgumentException("duplicate card id: " + checked.id);
        }
        copied.add(checked);
      }
    }
    this.cards = Collections.unmodifiableList(copied);
  }

  public String title() {
    return title;
  }

  public int preferredColumns() {
    return preferredColumns;
  }

  /** 空串表示此网格只展示信息，不绑定交互控制；非空时所有卡片共享同一控制契约。 */
  public String controlId() {
    return controlId;
  }

  public List<CardV1> cards() {
    return cards;
  }

  private static String optionalText(String value) {
    return value == null ? "" : value.trim();
  }

  private static String requireText(String value, String label) {
    String checked = optionalText(value);
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }
}
