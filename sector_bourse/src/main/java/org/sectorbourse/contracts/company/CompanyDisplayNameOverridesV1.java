/*
 * 职责：解析按稳定公司 ID 保存的中英文显示名覆盖，并在渲染时返回当前语言名称。
 * 输入/输出：分号分隔的 companyId=name 或 name:原显示名=新名 文本输出不可变名称表；
 * resolve 先按稳定公司 ID、再按当前显示名返回覆盖名或调用方默认名。
 * 边界：显示名不进入公司 ID、业务哈希、市场身份或存档主键；非法条目被忽略，不阻断终端。
 * 最近修改：2026-12-07。
 */
package org.sectorbourse.contracts.company;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** 按公司 ID 解析玩家配置的中英文显示名覆盖。 */
public final class CompanyDisplayNameOverridesV1 {
  private final Map<String, String> chinese;
  private final Map<String, String> english;

  private CompanyDisplayNameOverridesV1(Map<String, String> chinese, Map<String, String> english) {
    this.chinese = chinese;
    this.english = english;
  }

  /**
   * 解析两条外部设置字符串。
   *
   * <p>格式为 {@code companyId=新名;name:目录原名=新名}。公司 ID 覆盖优先于名称覆盖。
   */
  public static CompanyDisplayNameOverridesV1 parse(
      String chineseOverrides, String englishOverrides) {
    return new CompanyDisplayNameOverridesV1(
        parseEntries(chineseOverrides), parseEntries(englishOverrides));
  }

  /** 返回当前语言的玩家覆盖名；没有有效覆盖时返回调用方提供的默认显示名。 */
  public String resolve(String companyId, String locale, String fallback) {
    Objects.requireNonNull(companyId, "companyId");
    Objects.requireNonNull(fallback, "fallback");
    boolean chinese = locale != null && locale.toLowerCase(Locale.ROOT).startsWith("zh");
    Map<String, String> selected = chinese ? this.chinese : this.english;
    String override = selected.get(companyId);
    if (override == null) {
      override = selected.get("name:" + fallback.trim());
    }
    return override == null || override.isEmpty() ? fallback : override;
  }

  private static Map<String, String> parseEntries(String raw) {
    if (raw == null || raw.trim().isEmpty()) {
      return Collections.emptyMap();
    }
    Map<String, String> parsed = new LinkedHashMap<String, String>();
    for (String entry : raw.split("[;\\r\\n]+")) {
      String trimmed = entry.trim();
      int separator = trimmed.indexOf('=');
      if (separator <= 0 || separator == trimmed.length() - 1) {
        continue;
      }
      String companyId = trimmed.substring(0, separator).trim();
      String name = trimmed.substring(separator + 1).trim();
      if (!isOverrideKey(companyId) || name.isEmpty() || !validName(name)) {
        continue;
      }
      parsed.put(companyId, name);
    }
    return Collections.unmodifiableMap(parsed);
  }

  private static boolean isCompanyId(String value) {
    return value.startsWith("company.") || value.matches("[0-9a-f]{64}");
  }

  private static boolean isOverrideKey(String value) {
    if (isCompanyId(value)) {
      return true;
    }
    if (!value.startsWith("name:")) {
      return false;
    }
    String displayName = value.substring("name:".length()).trim();
    return !displayName.isEmpty() && displayName.length() <= 64 && noControl(displayName);
  }

  private static boolean validName(String value) {
    return value.length() <= 64 && noControl(value);
  }

  private static boolean noControl(String value) {
    for (int index = 0; index < value.length(); index++) {
      if (Character.isISOControl(value.charAt(index))) {
        return false;
      }
    }
    return true;
  }
}
