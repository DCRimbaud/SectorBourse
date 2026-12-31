/*
 * 职责：定义玩家势力公司名可选预设色及其稳定配置标识。
 * 边界：仅影响玩家势力公司名呈现，不改变其他势力运行时颜色、存档或业务结果。
 */
package org.sectorbourse.ui;

import java.util.Locale;
import java.util.Optional;

/** 玩家势力公司名预设色；默认紫色。 */
public enum PlayerFactionColorPresetV1 {
  /** 默认紫色。 */
  PURPLE("purple", 0xffb58cff, "Purple", "紫色"),

  /** 蓝色。 */
  BLUE("blue", 0xff73a7ff, "Blue", "蓝色"),

  /** 青色。 */
  CYAN("cyan", 0xff58d6e6, "Cyan", "青色"),

  /** 绿色。 */
  GREEN("green", 0xff72d58a, "Green", "绿色"),

  /** 琥珀色。 */
  AMBER("amber", 0xffffc266, "Amber", "琥珀色"),

  /** 红色。 */
  RED("red", 0xffff7d7d, "Red", "红色");

  /** 默认预设色。 */
  public static final PlayerFactionColorPresetV1 DEFAULT = PURPLE;

  private final String id;
  private final int argb;
  private final String englishLabel;
  private final String chineseLabel;

  PlayerFactionColorPresetV1(String id, int argb, String englishLabel, String chineseLabel) {
    this.id = id;
    this.argb = argb;
    this.englishLabel = englishLabel;
    this.chineseLabel = chineseLabel;
  }

  /** 返回稳定配置标识。 */
  public String id() {
    return id;
  }

  /** 返回不透明 ARGB 文本色。 */
  public int argb() {
    return argb;
  }

  /**
   * 返回当前主题面板上可直接绘制的高对比度文本色。
   *
   * <p>预设常量只定义色相种子；真正绘制前必须由 {@link CompanyNameColorV1} 按当前深浅面板计算
   * 可读亮度，避免白底浅色看不清、黑底又被错误压暗。离线预览和测试夹具只能调用本方法，不能把 原始 {@link #argb()} 直接当作显示色。
   */
  public int displayArgb() {
    return CompanyNameColorV1.correctForCurrentPalette(argb);
  }

  /** 返回 LunaLib 英文显示标签。 */
  public String englishLabel() {
    return englishLabel;
  }

  /** 返回 LunaLib 简体中文显示标签。 */
  public String chineseLabel() {
    return chineseLabel;
  }

  /** 返回当前语言的显示标签。 */
  public String displayLabel(boolean chinese) {
    return chinese ? chineseLabel : englishLabel;
  }

  /** 解析稳定标识或本地化标签；未知值返回空。 */
  public static Optional<PlayerFactionColorPresetV1> fromValue(String value) {
    if (value == null) {
      return Optional.empty();
    }
    String normalized = value.trim().toLowerCase(Locale.ROOT);
    for (PlayerFactionColorPresetV1 preset : values()) {
      if (preset.id.equals(normalized)
          || preset.englishLabel.toLowerCase(Locale.ROOT).equals(normalized)
          || preset.chineseLabel.equals(value.trim())) {
        return Optional.of(preset);
      }
    }
    return Optional.empty();
  }

  /** 返回指定语言的 LunaLib 单选选项串。 */
  public static String options(boolean chinese) {
    StringBuilder result = new StringBuilder();
    for (PlayerFactionColorPresetV1 preset : values()) {
      if (result.length() > 0) {
        result.append(',');
      }
      result.append(preset.displayLabel(chinese));
    }
    return result.toString();
  }
}
