/*
 * 职责：汇总 persistent-data map 身份、SXB key、外部 key、类型异常和阻断诊断。
 * 边界：诊断不可变且只读；不泄漏 map 内容，不修复错误，也不宣称物理多键原子性。
 */
package org.sectorbourse.adapters.starsector.persistence;

import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Starsector persistent-data StateStore 绑定的不可变只读诊断。
 *
 * <p>map identity hash 只是进程内引用诊断，不是存档身份、哈希链输入或持久值。SXB key 和 不支持值类型均排序，以保证渲染与测试稳定。
 */
public final class PersistentDataStateStoreDiagnosticsV1 {
  /** 诊断 schema 版本。 */
  public static final int SCHEMA_VERSION = 1;

  /** 原始绑定 map 的类名。 */
  private final String boundMapClassName;

  /** 当前 map 类名；不可用时为 {@code "unavailable"}。 */
  private final String currentMapClassName;

  /** 原始绑定 map 的进程内身份哈希。 */
  private final String boundMapIdentityHash;

  /** 当前 map 的进程内身份哈希；不可用时为 {@code "unavailable"}。 */
  private final String currentMapIdentityHash;

  /** 当前游戏 map 是否仍是精确绑定对象。 */
  private final boolean mapIdentityStable;

  /** 当前调用方是否为 owner/主线程。 */
  private final boolean mainThreadCaller;

  /** 被检查 map 当前可见的全部 SXB key。 */
  private final Set<String> sectorBourseKeys;

  /** 值为精确 Java String 的 SXB key。 */
  private final Set<String> stringSectorBourseKeys;

  /** 按 SXB key 索引的不支持值类型。 */
  private final Map<String, String> nonStringSectorBourseValueTypes;

  /** 旧只读 key 是否存在。 */
  private final boolean legacyStateKeyPresent;

  /** 旧值运行时类型；不存在时为 {@code null}。 */
  private final String legacyStateValueType;

  /** StateStore 命名空间之外保留的外部 key 数量。 */
  private final int foreignKeyCount;

  /** 永久阻断适配器的诊断；正常时为 {@code null}。 */
  private final String blockingDiagnosticCode;

  /** 创建一个完整复制的诊断摘要。 */
  PersistentDataStateStoreDiagnosticsV1(
      String boundMapClassName,
      String currentMapClassName,
      String boundMapIdentityHash,
      String currentMapIdentityHash,
      boolean mapIdentityStable,
      boolean mainThreadCaller,
      Set<String> sectorBourseKeys,
      Set<String> stringSectorBourseKeys,
      Map<String, String> nonStringSectorBourseValueTypes,
      boolean legacyStateKeyPresent,
      String legacyStateValueType,
      int foreignKeyCount,
      String blockingDiagnosticCode) {
    this.boundMapClassName = boundMapClassName;
    this.currentMapClassName = currentMapClassName;
    this.boundMapIdentityHash = boundMapIdentityHash;
    this.currentMapIdentityHash = currentMapIdentityHash;
    this.mapIdentityStable = mapIdentityStable;
    this.mainThreadCaller = mainThreadCaller;
    this.sectorBourseKeys = Collections.unmodifiableSet(new TreeSet<String>(sectorBourseKeys));
    this.stringSectorBourseKeys =
        Collections.unmodifiableSet(new TreeSet<String>(stringSectorBourseKeys));
    this.nonStringSectorBourseValueTypes =
        Collections.unmodifiableMap(new TreeMap<String, String>(nonStringSectorBourseValueTypes));
    this.legacyStateKeyPresent = legacyStateKeyPresent;
    this.legacyStateValueType = legacyStateValueType;
    this.foreignKeyCount = foreignKeyCount;
    this.blockingDiagnosticCode = blockingDiagnosticCode;
  }

  /**
   * 返回诊断 schema 版本。
   *
   * @return 固定 schema 版本
   */
  public int schemaVersion() {
    return SCHEMA_VERSION;
  }

  /**
   * 返回原始绑定 map 的运行时类。
   *
   * @return 类名
   */
  public String boundMapClassName() {
    return boundMapClassName;
  }

  /**
   * 返回当前 map 的运行时类。
   *
   * @return 当前类名或 {@code "unavailable"}
   */
  public String currentMapClassName() {
    return currentMapClassName;
  }

  /**
   * 返回原始 map 的进程内身份哈希。
   *
   * @return 十六进制身份诊断
   */
  public String boundMapIdentityHash() {
    return boundMapIdentityHash;
  }

  /**
   * 返回当前 map 的进程内身份哈希。
   *
   * @return 十六进制身份诊断或 {@code "unavailable"}
   */
  public String currentMapIdentityHash() {
    return currentMapIdentityHash;
  }

  /**
   * 判断当前 map 是否仍是精确绑定对象。
   *
   * @return 对象身份稳定时为 {@code true}
   */
  public boolean mapIdentityStable() {
    return mapIdentityStable;
  }

  /**
   * 判断诊断是否在 owner 游戏主线程请求。
   *
   * @return 位于 owner 线程时为 {@code true}
   */
  public boolean mainThreadCaller() {
    return mainThreadCaller;
  }

  /**
   * 返回当前全部 SXB key，包括不支持值。
   *
   * @return 不可变排序 key
   */
  public Set<String> sectorBourseKeys() {
    return sectorBourseKeys;
  }

  /**
   * 返回值为精确 String 的 SXB key。
   *
   * @return 不可变排序 key
   */
  public Set<String> stringSectorBourseKeys() {
    return stringSectorBourseKeys;
  }

  /**
   * 返回不支持的 SXB 值运行时类型。
   *
   * @return 不可变排序 key-to-type map
   */
  public Map<String, String> nonStringSectorBourseValueTypes() {
    return nonStringSectorBourseValueTypes;
  }

  /**
   * 判断旧 key 是否存在。
   *
   * @return 不做类型过滤且存在时为 {@code true}
   */
  public boolean legacyStateKeyPresent() {
    return legacyStateKeyPresent;
  }

  /**
   * 返回旧值运行时类型。
   *
   * @return 存在时的运行时类型
   */
  public Optional<String> legacyStateValueType() {
    return Optional.ofNullable(legacyStateValueType);
  }

  /**
   * 返回 StateStore 命名空间外保留的外部 key 数量。
   *
   * @return 非负 key 数量
   */
  public int foreignKeyCount() {
    return foreignKeyCount;
  }

  /**
   * 存在时返回永久阻断诊断。
   *
   * @return 可选稳定诊断码
   */
  public Optional<String> blockingDiagnosticCode() {
    return Optional.ofNullable(blockingDiagnosticCode);
  }

  /**
   * 报告物理多键原子性是否已经证明。
   *
   * <p>始终为 {@code false}：Starsector API 只暴露可变 Java map，除同步内存操作和稳定 root 回读外，没有已记录的崩溃、刷盘或多 entry
   * 事务保证。
   *
   * @return 始终为 {@code false}
   */
  public boolean physicalMultiKeyAtomicityProven() {
    return false;
  }

  /**
   * 报告适配器是否只允许同步 owner 线程调用。
   *
   * @return 始终为 {@code true}
   */
  public boolean synchronousMainThreadCallsOnly() {
    return true;
  }
}
