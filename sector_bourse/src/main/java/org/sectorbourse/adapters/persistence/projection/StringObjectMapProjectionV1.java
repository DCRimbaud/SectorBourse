/*
 * 职责：对 Map<String,Object> 做无转换、无修改的 namespace 分类快照。
 * 边界：精确 String 才进入 String-only 值集，其他值仅记录运行时类型，外部键永不写入。
 */
package org.sectorbourse.adapters.persistence.projection;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 一个 {@code Map<String,Object>} 命名空间的不可变类型安全投影。
 *
 * <p>只复制 key 使用指定前缀且值为 String 的 entry。其他命名空间值仅按运行时类型登记， 不调用 {@code toString()}，不做强制转换、反射或修改。旧 key
 * 与外部 key 只作为源 map 事实 记录，本对象绝不写入它们。
 */
public final class StringObjectMapProjectionV1 {
  /** 运行时 map 类名。 */
  private final String mapClassName;

  /** 进程内 map 身份诊断；跨 JVM 会话不稳定。 */
  private final String mapIdentityHash;

  /** 全部命名空间 key，包括值类型不受支持的 key。 */
  private final Set<String> namespaceKeys;

  /** 可安全进入 String-only StateStore 视图的命名空间 String 值。 */
  private final Map<String, String> namespaceStringValues;

  /** 不受支持的命名空间值及其稳定运行时类型名。 */
  private final Map<String, String> nonStringNamespaceValueTypes;

  /** 配置的旧 key 是否存在，与值类型无关。 */
  private final boolean legacyKeyPresent;

  /** 旧值运行时类型；不存在时为 {@code null}。 */
  private final String legacyValueType;

  /** 命名空间和旧 key 之外的外部 key 数量。 */
  private final int foreignKeyCount;

  /** 创建一个已完成复制的投影。 */
  private StringObjectMapProjectionV1(
      String mapClassName,
      String mapIdentityHash,
      Set<String> namespaceKeys,
      Map<String, String> namespaceStringValues,
      Map<String, String> nonStringNamespaceValueTypes,
      boolean legacyKeyPresent,
      String legacyValueType,
      int foreignKeyCount) {
    this.mapClassName = mapClassName;
    this.mapIdentityHash = mapIdentityHash;
    this.namespaceKeys = Collections.unmodifiableSet(new TreeSet<String>(namespaceKeys));
    this.namespaceStringValues =
        Collections.unmodifiableMap(new TreeMap<String, String>(namespaceStringValues));
    this.nonStringNamespaceValueTypes =
        Collections.unmodifiableMap(new TreeMap<String, String>(nonStringNamespaceValueTypes));
    this.legacyKeyPresent = legacyKeyPresent;
    this.legacyValueType = legacyValueType;
    this.foreignKeyCount = foreignKeyCount;
  }

  /**
   * 在不修改源 map 的前提下捕获一次精确视图。
   *
   * @param source 待检查的活动 map
   * @param namespacePrefix 必需的可写命名空间前缀
   * @param legacyKey 可选只读旧 key
   * @return 不可变分类结果
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   * @throws IllegalArgumentException 命名空间或旧 key 为空白时抛出
   */
  public static StringObjectMapProjectionV1 capture(
      Map<String, Object> source, String namespacePrefix, String legacyKey) {
    Objects.requireNonNull(source, "source");
    requireText(namespacePrefix, "namespacePrefix");
    requireText(legacyKey, "legacyKey");
    TreeSet<String> namespaceKeys = new TreeSet<String>();
    TreeMap<String, String> values = new TreeMap<String, String>();
    TreeMap<String, String> unsupported = new TreeMap<String, String>();
    boolean legacyPresent = false;
    String legacyType = null;
    int foreign = 0;
    for (Map.Entry<String, Object> entry : source.entrySet()) {
      String key = entry.getKey();
      Object value = entry.getValue();
      if (key != null && key.startsWith(namespacePrefix)) {
        namespaceKeys.add(key);
        if (value instanceof String) {
          values.put(key, (String) value);
        } else {
          unsupported.put(key, typeName(value));
        }
      } else if (legacyKey.equals(key)) {
        legacyPresent = true;
        legacyType = typeName(value);
      } else {
        foreign++;
      }
    }
    return new StringObjectMapProjectionV1(
        source.getClass().getName(),
        identityHash(source),
        namespaceKeys,
        values,
        unsupported,
        legacyPresent,
        legacyType,
        foreign);
  }

  /** 返回源 map 的运行时类名。 用途：区分 LinkedHashMap 等真实游戏容器。 该文本不是持久化类型标识。 */
  public String mapClassName() {
    return mapClassName;
  }

  /** 返回进程内 map 身份哈希。 格式：8 位十六进制 identity hash。 不得用于跨 JVM 去重或持久化比较。 */
  public String mapIdentityHash() {
    return mapIdentityHash;
  }

  /** 返回全部 SXB namespace key。 包含值类型不受支持的 key。 返回集合不可变且按字典序排序。 */
  public Set<String> namespaceKeys() {
    return namespaceKeys;
  }

  /** 返回精确 String 的 namespace 值。 其他 Object 类型不会进入该 map。 返回 map 不可变并按 key 稳定排序。 */
  public Map<String, String> namespaceStringValues() {
    return namespaceStringValues;
  }

  /** 返回不受支持的 namespace 值类型。 每项 map 为 key 到运行时类名。 不调用对象 toString 或任何业务转换。 */
  public Map<String, String> nonStringNamespaceValueTypes() {
    return nonStringNamespaceValueTypes;
  }

  /** 返回是否存在非 String SXB 值。 true 时 StateStore 必须按 schema/type 故障 fail closed。 本方法只报告事实，不尝试修复。 */
  public boolean hasNonStringNamespaceValue() {
    return !nonStringNamespaceValueTypes.isEmpty();
  }

  /** 返回 legacy key 是否存在。 判断与 legacy 值类型无关。 该 key 始终位于可写 namespace 之外。 */
  public boolean legacyKeyPresent() {
    return legacyKeyPresent;
  }

  /** 返回可选 legacy 值运行时类型。 empty 表示 key 不存在，而非值为 null。 该信息只用于诊断，不参与值转换。 */
  public java.util.Optional<String> legacyValueType() {
    return java.util.Optional.ofNullable(legacyValueType);
  }

  /** 返回 namespace 和 legacy key 之外的外部 key 数。 范围：大于等于 0。 不变量：投影不得修改这些 key。 */
  public int foreignKeyCount() {
    return foreignKeyCount;
  }

  /** 要求文本非空白。 */
  private static void requireText(String value, String label) {
    if (value == null || value.trim().isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
  }

  /** 返回稳定类型标签，不调用值自身的转换逻辑。 */
  private static String typeName(Object value) {
    return value == null ? "null" : value.getClass().getName();
  }

  /** 使用不受 locale 影响的格式输出进程内身份哈希。 */
  private static String identityHash(Object source) {
    String hex = Integer.toHexString(System.identityHashCode(source));
    StringBuilder result = new StringBuilder(8);
    for (int index = hex.length(); index < 8; index++) {
      result.append('0');
    }
    return result.append(hex).toString();
  }
}
