/*
 * 职责：定义交易终端当前支持的黑白两种外观模式及其稳定配置标识。
 * 边界：只选择预设色板，不接受任意玩家色值，也不影响账本、订单、风险或存档。
 * 失败语义：未知标识返回空，由设置解析器回退到默认深色模式。
 */
package org.sectorbourse.ui;

import java.util.Locale;
import java.util.Optional;

/** 交易终端外观模式；当前只维护深色和浅色两套完整适配。 */
public enum TerminalThemeModeV1 {
  /** 默认炭黑终端：暗色面板、蓝色主按钮、自动浅色文字。 */
  DARK("dark", "Dark", "深色"),

  /** 白色终端：浅色面板、深蓝主按钮、自动深色文字。 */
  LIGHT("light", "Light", "浅色");

  public static final TerminalThemeModeV1 DEFAULT = LIGHT;

  private final String id;
  private final String englishLabel;
  private final String chineseLabel;

  TerminalThemeModeV1(String id, String englishLabel, String chineseLabel) {
    this.id = id;
    this.englishLabel = englishLabel;
    this.chineseLabel = chineseLabel;
  }

  public String id() {
    return id;
  }

  public String englishLabel() {
    return englishLabel;
  }

  public String chineseLabel() {
    return chineseLabel;
  }

  public String displayLabel(boolean chinese) {
    return chinese ? chineseLabel : englishLabel;
  }

  /** 解析稳定标识或 LunaLib 的本地化显示值；未知值返回空。 */
  public static Optional<TerminalThemeModeV1> fromValue(String value) {
    if (value == null) {
      return Optional.empty();
    }
    String normalized = value.trim().toLowerCase(Locale.ROOT);
    for (TerminalThemeModeV1 mode : values()) {
      if (mode.id.equals(normalized)
          || mode.englishLabel.toLowerCase(Locale.ROOT).equals(normalized)
          || mode.chineseLabel.equals(value.trim())) {
        return Optional.of(mode);
      }
    }
    return Optional.empty();
  }
}
