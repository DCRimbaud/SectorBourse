/*
 * 职责：校验并返回结构稳定的点分 UI 本地化键。
 * 边界：不解析资源、不拼接玩家文案，也不读取 locale 或业务状态。
 */
package org.sectorbourse.ui;

import java.util.Objects;
import java.util.regex.Pattern;

/** 稳定本地化键的校验与构造辅助。 */
public final class UiResourceKey {
  private static final Pattern KEY_PATTERN =
      Pattern.compile("^sxb\\.[a-z0-9_]+(\\.[a-z0-9_]+){2,}$");

  private UiResourceKey() {}

  /** 判断键是否符合稳定本地化键文法。 */
  public static boolean isValid(String key) {
    return key != null && KEY_PATTERN.matcher(key).matches();
  }

  /** 校验并返回稳定本地化键；空值或非小写点分 ASCII 键会被拒绝。 */
  public static String require(String key) {
    Objects.requireNonNull(key, "key");
    if (!KEY_PATTERN.matcher(key).matches()) {
      throw new IllegalArgumentException("invalid ui resource key: " + key);
    }
    return key;
  }
}
