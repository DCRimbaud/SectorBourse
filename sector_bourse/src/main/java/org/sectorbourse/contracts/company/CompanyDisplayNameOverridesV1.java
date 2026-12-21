/*
 * 职责：保存已由 Rust 校验的中英文公司显示名覆盖表，并按当前语言返回覆盖名或默认名。
 * 边界：只保存不可变映射和前三个语言前缀回退，不解析外部配置文本，不写入公司 ID 或业务哈希。
 */
package org.sectorbourse.contracts.company;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** 按公司 ID 或显示名别名解析玩家配置的中英文显示名覆盖。 */
public final class CompanyDisplayNameOverridesV1 {
  private final Map<String, String> chinese;
  private final Map<String, String> english;

  private CompanyDisplayNameOverridesV1(Map<String, String> chinese, Map<String, String> english) {
    this.chinese = chinese;
    this.english = english;
  }

  /** 从 Rust 严格投影结果构造只读覆盖表。 */
  public static CompanyDisplayNameOverridesV1 ofCanonicalMaps(
      Map<String, String> chinese, Map<String, String> english) {
    return new CompanyDisplayNameOverridesV1(
        copyCanonical(chinese, "chinese"), copyCanonical(english, "english"));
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

  private static Map<String, String> copyCanonical(Map<String, String> source, String label) {
    Objects.requireNonNull(source, label);
    Map<String, String> copied = new LinkedHashMap<String, String>();
    for (Map.Entry<String, String> entry : source.entrySet()) {
      String key = Objects.requireNonNull(entry.getKey(), label + " key");
      String value = Objects.requireNonNull(entry.getValue(), label + " value");
      if (key.isEmpty() || value.isEmpty()) {
        throw new IllegalArgumentException(label + " entries must be non-empty");
      }
      copied.put(key, value);
    }
    return Collections.unmodifiableMap(copied);
  }
}
