/*
 * 职责：保存简单或按复数分类的本地化文本及展示长度预算。
 * 边界：文本不可为空或超出预算；该对象不执行占位符替换和 locale 选择。
 */
package org.sectorbourse.ui.localization;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** 不可变本地化消息文本及其展示长度预算。 */
public final class UiMessage {
  private final Map<String, String> textVariants;
  private final int maxLength;

  /** 创建消息；文本变体非空，且任一文本不得超过 Unicode code point 预算。 */
  public UiMessage(Map<String, String> textVariants, int maxLength) {
    Objects.requireNonNull(textVariants, "textVariants");
    if (textVariants.isEmpty()) {
      throw new IllegalArgumentException("message requires text");
    }
    if (maxLength <= 0) {
      throw new IllegalArgumentException("maxLength must be positive");
    }
    Map<String, String> copied = new LinkedHashMap<String, String>();
    for (Map.Entry<String, String> entry : textVariants.entrySet()) {
      String category = Objects.requireNonNull(entry.getKey(), "plural category");
      if (!category.matches("[a-z]+")) {
        throw new IllegalArgumentException("invalid plural category: " + category);
      }
      String text = Objects.requireNonNull(entry.getValue(), "message text");
      if (text.trim().isEmpty()) {
        throw new IllegalArgumentException("message text must not be blank");
      }
      if (text.codePointCount(0, text.length()) > maxLength) {
        throw new IllegalArgumentException("message text exceeds declared maxLength");
      }
      copied.put(category, text);
    }
    this.textVariants = Collections.unmodifiableMap(copied);
    this.maxLength = maxLength;
  }

  /** 创建不带复数分类的简单消息。 */
  public static UiMessage simple(String text, int maxLength) {
    Map<String, String> variants = new LinkedHashMap<String, String>();
    variants.put("other", text);
    return new UiMessage(variants, maxLength);
  }

  public String text() {
    String other = textVariants.get("other");
    if (other != null) {
      return other;
    }
    String one = textVariants.get("one");
    if (one != null) {
      return one;
    }
    return textVariants.values().iterator().next();
  }

  public Map<String, String> textVariants() {
    return textVariants;
  }

  public int maxLength() {
    return maxLength;
  }
}
