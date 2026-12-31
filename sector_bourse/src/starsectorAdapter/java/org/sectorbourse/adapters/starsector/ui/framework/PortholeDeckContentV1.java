/*
 * 职责：声明观景台主内容所需的视觉设置控件、环境摘要、底部状态与返回动作。
 * 数据流：Presenter 从当前会话视觉设置和已提交环境信息构造本内容；预览使用同结构的样例内容。
 * 不变量：所有可见控件都有显式状态与唯一稳定身份；颜色只保存玩家选择的预置 RGB，不读取业务账务。
 * 边界：不读取游戏对象、不计算几何、不执行导航；回调只表达玩家的调整或返回意图。
 * 失败语义：缺失标题/标签、非法百分比或空动作在构造期拒绝，避免生成点了没有行为的假控件。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.sectorbourse.ui.PortholeVisualSettingsV1;

/** 观景台页面的不可变声明式内容。 */
public final class PortholeDeckContentV1 {
  /** 百分比滑杆变化；committed=true 表示拖动结束或键盘一次步进。 */
  @FunctionalInterface
  public interface PercentListenerV1 {
    void changed(int percent, boolean committed);
  }

  /** 玻璃反光/流光速度等 0..100 的滑杆定义。 */
  public static final class SliderV1 {
    private final String id;
    private final String label;
    private final int percent;
    private final PercentListenerV1 listener;

    public SliderV1(String id, String label, int percent, PercentListenerV1 listener) {
      this.id = requireText(id, "porthole slider id", 64);
      this.label = requireText(label, "porthole slider label", 64);
      this.percent = requirePercent(percent, "porthole slider value");
      this.listener = Objects.requireNonNull(listener, "porthole slider listener");
    }

    public String id() {
      return id;
    }

    public String label() {
      return label;
    }

    public int percent() {
      return percent;
    }

    public PercentListenerV1 listener() {
      return listener;
    }
  }

  /** 二进制光影设置开关。 */
  public static final class ToggleV1 {
    private final String id;
    private final String label;
    private final boolean on;
    private final Runnable onToggle;

    public ToggleV1(String id, String label, boolean on, Runnable onToggle) {
      this.id = requireText(id, "porthole toggle id", 64);
      this.label = requireText(label, "porthole toggle label", 64);
      this.on = on;
      this.onToggle = Objects.requireNonNull(onToggle, "porthole toggle action");
    }

    public String id() {
      return id;
    }

    public String label() {
      return label;
    }

    public boolean on() {
      return on;
    }

    public Runnable onToggle() {
      return onToggle;
    }
  }

  /** 玻璃色调卡片；swatchRgb 为不透明预置色。 */
  public static final class TintV1 {
    private final String id;
    private final String label;
    private final String selectedCaption;
    private final String presetCaption;
    private final int swatchRgb;
    private final boolean selected;
    private final Runnable onSelect;

    public TintV1(
        String id,
        String label,
        String selectedCaption,
        String presetCaption,
        int swatchRgb,
        boolean selected,
        Runnable onSelect) {
      this.id = requireText(id, "porthole tint id", 64);
      this.label = requireText(label, "porthole tint label", 64);
      this.selectedCaption = requireText(selectedCaption, "porthole tint selected caption", 48);
      this.presetCaption = requireText(presetCaption, "porthole tint preset caption", 48);
      this.swatchRgb = swatchRgb | 0xFF000000;
      this.selected = selected;
      this.onSelect = Objects.requireNonNull(onSelect, "porthole tint action");
    }

    public String id() {
      return id;
    }

    public String label() {
      return label;
    }

    public String captionFor(boolean active) {
      return active ? selectedCaption : presetCaption;
    }

    public int swatchRgb() {
      return swatchRgb;
    }

    public boolean selected() {
      return selected;
    }

    public Runnable onSelect() {
      return onSelect;
    }
  }

  /** 环境卡片的一行只读标签/数值。 */
  public static final class InfoRowV1 {
    private final String label;
    private final String value;

    public InfoRowV1(String label, String value) {
      this.label = requireText(label, "porthole environment label", 64);
      this.value = requireText(value, "porthole environment value", 120);
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }
  }

  /** 底部状态条的一列小标签/数值。 */
  public static final class StatusItemV1 {
    private final String label;
    private final String value;

    public StatusItemV1(String label, String value) {
      this.label = requireText(label, "porthole status label", 64);
      this.value = requireText(value, "porthole status value", 120);
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }
  }

  private final PortholeVisualSettingsV1 visualSettings;
  private final String controlsTitle;
  private final String modeLabel;
  private final List<SliderV1> sliders;
  private final List<ToggleV1> toggles;
  private final String environmentTitle;
  private final List<InfoRowV1> environmentRows;
  private final String tintTitle;
  private final List<TintV1> tints;
  private final List<StatusItemV1> statusItems;
  private final String returnLabel;
  private final Runnable returnAction;

  public PortholeDeckContentV1(
      PortholeVisualSettingsV1 visualSettings,
      String controlsTitle,
      String modeLabel,
      List<SliderV1> sliders,
      List<ToggleV1> toggles,
      String environmentTitle,
      List<InfoRowV1> environmentRows,
      String tintTitle,
      List<TintV1> tints,
      List<StatusItemV1> statusItems,
      String returnLabel,
      Runnable returnAction) {
    this.visualSettings = Objects.requireNonNull(visualSettings, "visualSettings");
    this.controlsTitle = requireText(controlsTitle, "controlsTitle", 64);
    this.modeLabel = requireText(modeLabel, "modeLabel", 48);
    this.sliders = copied(sliders, "porthole slider");
    this.toggles = copied(toggles, "porthole toggle");
    this.environmentTitle = requireText(environmentTitle, "environmentTitle", 64);
    this.environmentRows = copied(environmentRows, "porthole environment row");
    this.tintTitle = requireText(tintTitle, "tintTitle", 64);
    this.tints = copied(tints, "porthole tint");
    this.statusItems = copied(statusItems, "porthole status item");
    this.returnLabel = requireText(returnLabel, "returnLabel", 64);
    this.returnAction = Objects.requireNonNull(returnAction, "returnAction");
    if (this.sliders.size() != 2) {
      throw new IllegalArgumentException("porthole controls require exactly two sliders");
    }
    if (this.toggles.size() != 2) {
      throw new IllegalArgumentException("porthole controls require exactly two toggles");
    }
    if (this.tints.size() != 3) {
      throw new IllegalArgumentException("porthole controls require exactly three tint presets");
    }
  }

  public PortholeVisualSettingsV1 visualSettings() {
    return visualSettings;
  }

  public String controlsTitle() {
    return controlsTitle;
  }

  public String modeLabel() {
    return modeLabel;
  }

  public List<SliderV1> sliders() {
    return sliders;
  }

  public List<ToggleV1> toggles() {
    return toggles;
  }

  public String environmentTitle() {
    return environmentTitle;
  }

  public List<InfoRowV1> environmentRows() {
    return environmentRows;
  }

  public String tintTitle() {
    return tintTitle;
  }

  public List<TintV1> tints() {
    return tints;
  }

  public List<StatusItemV1> statusItems() {
    return statusItems;
  }

  public String returnLabel() {
    return returnLabel;
  }

  public Runnable returnAction() {
    return returnAction;
  }

  private static <T> List<T> copied(List<T> values, String label) {
    if (values == null) {
      throw new IllegalArgumentException(label + " list is required");
    }
    List<T> result = new ArrayList<T>(values.size());
    for (T value : values) {
      result.add(Objects.requireNonNull(value, label));
    }
    return Collections.unmodifiableList(result);
  }

  private static int requirePercent(int value, String label) {
    if (value < 0 || value > 100) {
      throw new IllegalArgumentException(label + " must be in [0,100]: " + value);
    }
    return value;
  }

  private static String requireText(String value, String label, int maximumLength) {
    String checked = value == null ? "" : value.trim();
    if (checked.isEmpty() || checked.codePointCount(0, checked.length()) > maximumLength) {
      throw new IllegalArgumentException(
          label + " must contain 1 to " + maximumLength + " code points");
    }
    return checked;
  }
}
