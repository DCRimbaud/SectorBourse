/*
 * 职责：在 String-only persistent-data 视图上对 generation domain 做透明 Deflate 文本包装。
 * 边界：只处理 sector_bourse.gen.* 六个 domain；root、recovery、sidecar 和外部 key 保持原样。
 * 失败语义：压缩值损坏时拒绝读取，不把损坏文本当作 canonical 状态。
 */
package org.sectorbourse.adapters.persistence.projection;

import java.util.AbstractMap;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.sectorbourse.contracts.persistence.GenerationDomain;

/** 物理 map 与 canonical StateStore 之间的透明 generation-domain 压缩视图。 */
public final class CompressedStringObjectMapLiveViewV1 extends AbstractMap<String, String> {
  private final Map<String, String> delegate;

  /**
   * 创建压缩包装视图。
   *
   * @param delegate String-only 命名空间视图
   */
  public CompressedStringObjectMapLiveViewV1(Map<String, String> delegate) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
  }

  @Override
  public String get(Object key) {
    String stored = delegate.get(key);
    return stored == null ? null : decodeIfDomain(key, stored);
  }

  @Override
  public boolean containsKey(Object key) {
    return delegate.containsKey(key);
  }

  @Override
  public String put(String key, String value) {
    Objects.requireNonNull(key, "key");
    Objects.requireNonNull(value, "value");
    String stored =
        shouldCompress(key) ? PersistentTextCompressionV1.encodeIfBeneficial(value) : value;
    String previousStored = delegate.put(key, stored);
    return previousStored == null ? null : decodeIfDomain(key, previousStored);
  }

  @Override
  public String remove(Object key) {
    String previousStored = delegate.remove(key);
    return previousStored == null ? null : decodeIfDomain(key, previousStored);
  }

  @Override
  public void clear() {
    throw new UnsupportedOperationException("compressed persistent-data view cannot be cleared");
  }

  @Override
  public Set<Entry<String, String>> entrySet() {
    LinkedHashSet<Entry<String, String>> entries = new LinkedHashSet<Entry<String, String>>();
    for (Entry<String, String> entry : delegate.entrySet()) {
      String key = entry.getKey();
      String stored = entry.getValue();
      String value = stored == null ? null : decodeIfDomain(key, stored);
      entries.add(new SimpleImmutableEntry<String, String>(key, value));
    }
    return Collections.unmodifiableSet(entries);
  }

  private static String decodeIfDomain(Object key, String stored) {
    return shouldCompress(key) ? PersistentTextCompressionV1.decode(stored) : stored;
  }

  private static boolean shouldCompress(Object key) {
    if (!(key instanceof String)) {
      return false;
    }
    String text = (String) key;
    if (!text.startsWith("sector_bourse.gen.")) {
      return false;
    }
    int suffixStart = text.lastIndexOf('.') + 1;
    if (suffixStart <= 0 || suffixStart >= text.length()) {
      return false;
    }
    String suffix = text.substring(suffixStart);
    for (GenerationDomain domain : GenerationDomain.values()) {
      if (domain.keySuffix().equals(suffix)) {
        return true;
      }
    }
    return false;
  }
}
