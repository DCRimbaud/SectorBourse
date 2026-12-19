/*
 * 职责：保存不可变区域消息表，并提供逐键语言父级与 canonical 英文回退。
 * 输入/输出：请求区域和稳定键输出带 fallbackDepth/实际区域的 UiResolvedText。
 * 不变量：重复键拒绝；canonical 英文缺失不是可忽略回退；locale 不进入业务哈希。
 * 边界：只处理文本资源，不读取账本、订单、市场或持久化状态。
 */
package org.sectorbourse.ui.localization;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import org.sectorbourse.ui.UiResourceKey;

/** 带逐键 canonical 英文回退的不可变区域表。 */
public final class UiLocalizationCatalog {
  private final Map<String, Map<String, UiMessage>> messagesByLocale;

  private UiLocalizationCatalog(Map<String, Map<String, UiMessage>> messagesByLocale) {
    this.messagesByLocale = messagesByLocale;
  }

  /** 创建空目录构建器。 */
  public static Builder builder() {
    return new Builder();
  }

  /** 为请求区域解析稳定键；canonical 英文缺键时失败，并按语言父级逐键回退。 */
  public UiResolvedText resolve(String requestedLocale, String key) {
    String checkedKey = UiResourceKey.require(key);
    String requested = UiLocale.normalizeOrDefault(requestedLocale);
    String candidate = requested;
    int fallbackDepth = 0;
    while (candidate != null && !UiLocale.CANONICAL.equals(candidate)) {
      Map<String, UiMessage> candidateMessages = messagesByLocale.get(candidate);
      if (candidateMessages != null) {
        UiMessage exact = candidateMessages.get(checkedKey);
        if (exact != null) {
          int depth = requested.equals(candidate) ? 0 : Math.max(1, fallbackDepth);
          return new UiResolvedText(requested, candidate, depth, exact);
        }
        fallbackDepth++;
      }
      candidate = UiLocale.parentOrNull(candidate);
    }
    Map<String, UiMessage> canonical = messagesByLocale.get(UiLocale.CANONICAL);
    UiMessage fallback = canonical == null ? null : canonical.get(checkedKey);
    if (fallback == null) {
      throw new UiLocalizationException("canonical locale is missing key: " + checkedKey);
    }
    return new UiResolvedText(
        requested,
        UiLocale.CANONICAL,
        UiLocale.CANONICAL.equals(requested) ? 0 : Math.max(1, fallbackDepth),
        fallback);
  }

  /** 判断指定区域是否直接提供某键。 */
  public boolean contains(String locale, String key) {
    String normalized = UiLocale.normalizeOrDefault(locale);
    Map<String, UiMessage> messages = messagesByLocale.get(normalized);
    return messages != null && messages.containsKey(UiResourceKey.require(key));
  }

  /** 返回指定区域声明的全部键，按稳定顺序排序。 */
  public List<String> keys(String locale) {
    String normalized = UiLocale.normalizeOrDefault(locale);
    Map<String, UiMessage> messages = messagesByLocale.get(normalized);
    if (messages == null) {
      return Collections.emptyList();
    }
    return Collections.unmodifiableList(
        new ArrayList<String>(new TreeSet<String>(messages.keySet())));
  }

  /** 返回至少包含一条消息的全部区域标签。 */
  public List<String> supportedLocales() {
    return Collections.unmodifiableList(
        new ArrayList<String>(new TreeSet<String>(messagesByLocale.keySet())));
  }

  /** 拒绝非法或重复键的目录构建器。 */
  public static final class Builder {
    private final Map<String, Map<String, UiMessage>> tables =
        new LinkedHashMap<String, Map<String, UiMessage>>();

    private Builder() {}

    /** 向区域表加入消息；键非法或重复时拒绝。 */
    public Builder add(String locale, String key, UiMessage message) {
      String normalized = UiLocale.normalizeOrNull(locale);
      if (normalized == null) {
        throw new IllegalArgumentException("invalid locale: " + locale);
      }
      String checkedKey = UiResourceKey.require(key);
      Map<String, UiMessage> table = tables.get(normalized);
      if (table == null) {
        table = new LinkedHashMap<String, UiMessage>();
        tables.put(normalized, table);
      }
      if (table.containsKey(checkedKey)) {
        throw new IllegalArgumentException(
            "duplicate localization key for " + normalized + ": " + checkedKey);
      }
      table.put(checkedKey, Objects.requireNonNull(message, "message"));
      return this;
    }

    /** 构建不可变目录；canonical 英文缺失或为空时拒绝。 */
    public UiLocalizationCatalog build() {
      Map<String, UiMessage> canonical = tables.get(UiLocale.CANONICAL);
      if (canonical == null || canonical.isEmpty()) {
        throw new UiLocalizationException("canonical English catalog must not be empty");
      }
      Map<String, Map<String, UiMessage>> copied =
          new LinkedHashMap<String, Map<String, UiMessage>>();
      for (Map.Entry<String, Map<String, UiMessage>> entry : tables.entrySet()) {
        copied.put(
            entry.getKey(),
            Collections.unmodifiableMap(new LinkedHashMap<String, UiMessage>(entry.getValue())));
      }
      return new UiLocalizationCatalog(Collections.unmodifiableMap(copied));
    }
  }
}
