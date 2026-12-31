/*
 * 职责：声明带标签、数值、归一化进度和语义色的进度面板内容。
 * 输入/输出：调用方提供已完成业务换算的 [0,1] 进度与格式化文案，输出不可变行集合。
 * 不变量：至少一行；每一行进度有限且位于闭区间 [0,1]；行对象全部非空。
 * 边界：不推导保证金率、覆盖率或评分，不读取业务模型，也不决定面板尺寸。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 账户风险、公司覆盖率和后续指标面板共用的声明式进度内容。 */
public final class UiProgressPanelContentV1 {
  /** 单行进度；进度条只复现调用方已经算好的比例。 */
  public static final class RowV1 {
    private final String label;
    private final String value;
    private final float progress;
    private final UiSemanticToneV1 tone;

    public RowV1(String label, String value, float progress, UiSemanticToneV1 tone) {
      this.label = requireText(label, "progress label");
      this.value = optionalText(value);
      if (!Float.isFinite(progress) || progress < 0f || progress > 1f) {
        throw new IllegalArgumentException("progress must be finite and in [0,1]");
      }
      this.progress = progress;
      this.tone = Objects.requireNonNull(tone, "tone");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public float progress() {
      return progress;
    }

    public UiSemanticToneV1 tone() {
      return tone;
    }
  }

  private final String title;
  private final List<RowV1> rows;

  public UiProgressPanelContentV1(String title, List<RowV1> rows) {
    this.title = optionalText(title);
    if (rows == null || rows.isEmpty()) {
      throw new IllegalArgumentException("progress panel requires at least one row");
    }
    List<RowV1> copied = new ArrayList<RowV1>(rows.size());
    for (RowV1 row : rows) {
      copied.add(Objects.requireNonNull(row, "progress row"));
    }
    this.rows = Collections.unmodifiableList(copied);
  }

  public String title() {
    return title;
  }

  public List<RowV1> rows() {
    return rows;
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
