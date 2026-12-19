/*
 * 职责：把混合 String/Object 游戏 map 中指定 namespace 暴露为实时 String-only 视图。
 * 边界：非 String SXB 值拒绝读写替换，旧 key 和外部 key 只读保留，整 map 修改被禁止。
 */
package org.sectorbourse.adapters.persistence.projection;

import java.util.AbstractMap;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 面向 {@code Map<String,Object>} 命名空间子集的实时 String-only 视图。
 *
 * <p>命名空间内的 String entry 暴露给旧 String-only store；配置的旧 key 仅以存在性只读暴露。 命名空间内的非 String 值仍可作为 key
 * 观察到，但本视图拒绝读取、替换或删除；外部 key 完全省略 且绝不被修改。调用方必须把全部操作限制在同一游戏主线程，并在进入业务逻辑前预检不支持值类型。
 */
public final class StringObjectMapLiveViewV1 extends AbstractMap<String, String> {
  /** 游戏持有的源 map。 */
  private final Map<String, Object> source;

  /** 必需的命名空间前缀。 */
  private final String namespacePrefix;

  /** 仅用于检测的只读旧 key。 */
  private final String legacyKey;

  /**
   * 创建一个实时受限视图。
   *
   * @param source 游戏持有的源 map
   * @param namespacePrefix 允许写入的 key 前缀
   * @param legacyKey 可选只读旧 key
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   * @throws IllegalArgumentException 命名空间或旧 key 为空白时抛出
   */
  public StringObjectMapLiveViewV1(
      Map<String, Object> source, String namespacePrefix, String legacyKey) {
    this.source = Objects.requireNonNull(source, "source");
    this.namespacePrefix = requireText(namespacePrefix, "namespacePrefix");
    this.legacyKey = requireText(legacyKey, "legacyKey");
  }

  /** {@inheritDoc} */
  @Override
  public String get(Object key) {
    if (!(key instanceof String)) {
      return null;
    }
    String text = (String) key;
    if (!isNamespaceKey(text) && !legacyKey.equals(text)) {
      return null;
    }
    Object value = source.get(text);
    return value instanceof String ? (String) value : null;
  }

  /** {@inheritDoc} */
  @Override
  public boolean containsKey(Object key) {
    if (!(key instanceof String)) {
      return false;
    }
    String text = (String) key;
    return (isNamespaceKey(text) || legacyKey.equals(text)) && source.containsKey(text);
  }

  /**
   * 写入一个命名空间 String；若已有非 String 值则拒绝，绝不强制转换。
   *
   * @param key 命名空间 String key
   * @param value 精确 String 值
   * @return 先前的 String 值；原本不存在时为 {@code null}
   * @throws UnsupportedOperationException 写入旧 key 或外部 key 时抛出
   * @throws IllegalArgumentException 已存在的命名空间值不是 String 时抛出
   */
  @Override
  public String put(String key, String value) {
    Objects.requireNonNull(key, "key");
    Objects.requireNonNull(value, "value");
    if (!isNamespaceKey(key)) {
      throw new UnsupportedOperationException("only namespaced keys are writable");
    }
    Object existing = source.get(key);
    if (existing != null && !(existing instanceof String)) {
      throw new IllegalArgumentException(
          "namespaced non-String value cannot be overwritten: " + key);
    }
    source.put(key, value);
    return existing == null ? null : (String) existing;
  }

  /** {@inheritDoc} */
  @Override
  public String remove(Object key) {
    if (!(key instanceof String) || !isNamespaceKey((String) key)) {
      throw new UnsupportedOperationException("only namespaced keys are removable");
    }
    String text = (String) key;
    Object existing = source.get(text);
    if (existing != null && !(existing instanceof String)) {
      throw new IllegalArgumentException("namespaced non-String value cannot be removed: " + text);
    }
    source.remove(text);
    return existing == null ? null : (String) existing;
  }

  /**
   * 拒绝整 map 修改，避免破坏外部 key 与旧 key 的保留契约。
   *
   * @throws UnsupportedOperationException 始终抛出
   */
  @Override
  public void clear() {
    throw new UnsupportedOperationException("restricted persistent-data view cannot be cleared");
  }

  /**
   * 返回当前可见命名空间 key 与旧 key 证据的动态快照。
   *
   * @return 不可变快照集合
   */
  @Override
  public Set<Entry<String, String>> entrySet() {
    LinkedHashSet<Entry<String, String>> entries = new LinkedHashSet<Entry<String, String>>();
    for (Map.Entry<String, Object> entry : source.entrySet()) {
      String key = entry.getKey();
      if (key != null && key.startsWith(namespacePrefix)) {
        Object value = entry.getValue();
        entries.add(
            new SimpleImmutableEntry<String, String>(
                key, value instanceof String ? (String) value : null));
      } else if (legacyKey.equals(key)) {
        Object value = entry.getValue();
        entries.add(
            new SimpleImmutableEntry<String, String>(
                key, value instanceof String ? (String) value : null));
      }
    }
    return Collections.unmodifiableSet(entries);
  }

  /** 判断 key 是否属于配置的命名空间。 */
  private boolean isNamespaceKey(String key) {
    return key.startsWith(namespacePrefix);
  }

  /** 要求文本非空白。 */
  private static String requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return value;
  }
}
