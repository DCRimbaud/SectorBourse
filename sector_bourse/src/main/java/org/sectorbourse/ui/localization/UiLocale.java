/*
 * 职责：规范化游戏/玩家 locale，并计算父语言和第一等资源区域。
 * 边界：locale 选择只影响资源呈现，不进入业务数据、排序、幂等键或存档。
 */
package org.sectorbourse.ui.localization;

import java.util.Locale;
import java.util.Objects;

/** UI 资源使用的确定性 BCP 47 风格区域规范化。 */
public final class UiLocale {
  /** canonical 英文区域。 */
  public static final String CANONICAL = "en-US";

  /** 第一等支持的简体中文区域。 */
  public static final String SIMPLIFIED_CHINESE = "zh-Hans";

  private UiLocale() {}

  /** 规范化受支持别名或合法区域标签；无有效输入返回空。 */
  public static String normalizeOrNull(String value) {
    if (value == null) {
      return null;
    }
    String trimmed = value.trim();
    if (trimmed.isEmpty()) {
      return null;
    }
    if ("english".equalsIgnoreCase(trimmed)) {
      return CANONICAL;
    }
    if ("simplified chinese".equalsIgnoreCase(trimmed)
        || "简体中文".equals(trimmed)
        || "chinese".equalsIgnoreCase(trimmed)) {
      return SIMPLIFIED_CHINESE;
    }
    String candidate = trimmed.replace('_', '-');
    String[] parts = candidate.split("-", -1);
    if (parts.length == 0 || parts[0].isEmpty()) {
      return null;
    }
    String language = parts[0].toLowerCase(Locale.ROOT);
    if (!language.matches("[a-z]{2,8}")) {
      return null;
    }
    if ("en".equals(language) && parts.length == 1) {
      return CANONICAL;
    }
    if ("en".equals(language) && parts.length == 2 && "us".equalsIgnoreCase(parts[1])) {
      return CANONICAL;
    }
    if ("zh".equals(language)) {
      if (parts.length == 1) {
        return SIMPLIFIED_CHINESE;
      }
      String variant = parts[1];
      if ("cn".equalsIgnoreCase(variant) || "hans".equalsIgnoreCase(variant)) {
        return SIMPLIFIED_CHINESE;
      }
    }
    StringBuilder normalized = new StringBuilder(language);
    for (int index = 1; index < parts.length; index++) {
      String part = parts[index];
      if (!part.matches("[A-Za-z0-9]{1,8}")) {
        return null;
      }
      normalized.append('-');
      if (part.length() == 4 && part.matches("[A-Za-z]+")) {
        normalized.append(part.substring(0, 1).toUpperCase(Locale.ROOT));
        normalized.append(part.substring(1).toLowerCase(Locale.ROOT));
      } else {
        normalized.append(part.toUpperCase(Locale.ROOT));
      }
    }
    return normalized.toString();
  }

  /** 规范化区域；无有效标签时回退到 canonical 英文。 */
  public static String normalizeOrDefault(String value) {
    String normalized = normalizeOrNull(value);
    return normalized == null ? CANONICAL : normalized;
  }

  /**
   * 解析 {@code auto} 模式下的有效 UI 区域。
   *
   * <p>中文汉化包通常把游戏 {@code localeOverride} 保持为 {@code en_US} 以兼容字体和原版资源，同时在 {@code
   * localization_version.json} 中声明 {@code zh-Hans}。因此任一来源明确表示简体中文时优先选择中文；
   * 否则优先采用本地化包声明，再回退到游戏覆盖值或英文。
   *
   * @param localeOverride 游戏 settings 中的区域覆盖值
   * @param localizationLanguage 本地化包版本文件中的语言声明
   * @return 可用于本地化目录查询的规范化区域
   */
  public static String resolveAutoLocale(String localeOverride, String localizationLanguage) {
    String override = normalizeOrNull(localeOverride);
    String localization = normalizeOrNull(localizationLanguage);
    if (SIMPLIFIED_CHINESE.equals(localization) || SIMPLIFIED_CHINESE.equals(override)) {
      return SIMPLIFIED_CHINESE;
    }
    if (localization != null) {
      return localization;
    }
    return override == null ? CANONICAL : override;
  }

  /** 返回逐键回退使用的父语言标签；只移除最后一个子标签，canonical 英文不产生额外父级。 */
  public static String parentOrNull(String normalizedTag) {
    Objects.requireNonNull(normalizedTag, "normalizedTag");
    if (CANONICAL.equals(normalizedTag)) {
      return null;
    }
    int separator = normalizedTag.lastIndexOf('-');
    if (separator <= 0) {
      return null;
    }
    return normalizedTag.substring(0, separator);
  }

  /**
   * 判断标签是否符合本地化目录接受的区域文法。
   *
   * <p>具体语言是否随包加载由 {@code catalog.json} 决定；这里只做语法验收，不能把“格式合法”当成“已有翻译”。
   */
  public static boolean isSupported(String normalizedTag) {
    Objects.requireNonNull(normalizedTag, "normalizedTag");
    return normalizeOrNull(normalizedTag) != null;
  }
}
