/*
 * 文件职责：把 Campaign Sector 返回的 exact persistent-data map 注入共享 StateStore façade。
 * 关键输入输出：唯一游戏 Map 输入；load、save、save-attempt 结算和诊断输出。
 * 边界与线程：只在捕获的游戏主线程调用，保留外部 key，SXB 值仅接受精确 String。
 * 失败语义：map 替换、访问异常或非 String SXB 值永久 fail closed；root-last 和回滚不在此复制。
 * 已知风险：真实 Campaign map 的弱一致性、物理刷盘和崩溃原子性仍需游戏副本验证。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.starsector.persistence;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.adapters.persistence.PersistentDataMapSource;
import org.sectorbourse.adapters.persistence.PersistentDataStateStore;
import org.sectorbourse.adapters.persistence.projection.StringObjectMapProjectionV1;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.SaveAttemptControlStateV1;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementRequestV1;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementResultV1;
import org.sectorbourse.contracts.persistence.SaveAttemptStateStore;
import org.sectorbourse.contracts.persistence.SaveRequest;
import org.sectorbourse.contracts.persistence.StateStore;

/**
 * 基于唯一 Starsector persistent-data map 的轻量主线程桥接器。
 *
 * <p>{@link SectorAPI#getPersistentData()} 是唯一游戏持久化来源。构造时通过 {@link PersistentDataMapSource} 绑定的精确
 * map 对象，以及 map 身份、owner 线程、仅 String、 root-last、回滚和写锁策略都交给 {@link
 * PersistentDataStateStore}。本类不实现代际发布或回滚算法。
 *
 * <p>必须在游戏主线程构造和调用。保存与加载是同步操作并委托共享 façade。稳定校验只证明内存中 多次 root 读取一致，不证明 Starsector 物理刷盘或多键崩溃原子性。
 */
public final class StarsectorPersistentDataStateStore implements SaveAttemptStateStore {
  /** SXB 自有 persistent-data key 的必需命名空间前缀。 */
  public static final String SECTOR_BOURSE_PREFIX = PersistentDataStateStore.SECTOR_BOURSE_PREFIX;

  /** 稳定的 schema/类型阻断诊断。 */
  public static final String SCHEMA_DIAGNOSTIC = PersistentDataStateStore.SCHEMA_DIAGNOSTIC;

  /** 绑定 map 身份变化的稳定诊断。 */
  public static final String MAP_IDENTITY_DIAGNOSTIC =
      PersistentDataStateStore.MAP_IDENTITY_DIAGNOSTIC;

  /** persistent-data 访问失败的稳定诊断。 */
  public static final String MAP_ACCESS_DIAGNOSTIC = PersistentDataStateStore.MAP_ACCESS_DIAGNOSTIC;

  /** 弱一致 map 观测的稳定诊断。 */
  public static final String MAP_UNSTABLE_DIAGNOSTIC =
      PersistentDataStateStore.MAP_UNSTABLE_DIAGNOSTIC;

  /** 构造时只捕获一次的游戏 map 来源。 */
  private final SectorPersistentDataSource mapSource;

  /** 构造时绑定的精确 map 对象。 */
  private final Map<String, Object> persistentData;

  /** 构造期间捕获的游戏主线程。 */
  private final Thread ownerThread;

  /** 共享 physical-map StateStore façade。 */
  private final PersistentDataStateStore delegate;

  /** 适配器级永久阻断诊断；正常时为 {@code null}。 */
  private String blockingDiagnosticCode;

  /**
   * 将适配器绑定到一个活动游戏 map。
   *
   * @param sector 其 persistent data 是唯一游戏存储的 campaign sector
   * @throws NullPointerException sector 或返回 map 为 {@code null} 时抛出
   */
  public StarsectorPersistentDataStateStore(SectorAPI sector) {
    this.ownerThread = Thread.currentThread();
    this.mapSource = new SectorPersistentDataSource(sector);
    this.persistentData = mapSource.boundMap();
    this.delegate = new PersistentDataStateStore(mapSource);
  }

  /**
   * 将加载委托给共享 physical-map StateStore façade。
   *
   * @return 不可变加载结果
   * @throws IllegalStateException 非 owner/主线程调用时抛出
   */
  @Override
  public synchronized LoadOutcome load() {
    LoadOutcome outcome = delegate.load();
    rememberBlockingDiagnostic(outcome.diagnosticCode().orElse(null));
    return outcome;
  }

  /**
   * 将保存委托给共享 physical-map StateStore façade。
   *
   * @param request 不可变保存请求
   * @return 不可变 save-attempt 结果
   * @throws NullPointerException request 为 {@code null} 时抛出
   * @throws IllegalStateException 非 owner/主线程调用时抛出
   */
  @Override
  public synchronized SaveAttemptResult save(SaveRequest request) {
    SaveAttemptResult result = delegate.save(request);
    rememberBlockingDiagnostic(result.diagnosticCode().orElse(null));
    return result;
  }

  /**
   * 将 sidecar-aware 保存委托给共享 physical-map façade。
   *
   * @param request 不含调用方 sidecar 的不可变保存请求
   * @param sessionNonce 稳定进程会话 nonce
   * @param ordinal 正 save-attempt ordinal
   * @return 不可变 save-attempt 结果
   */
  @Override
  public synchronized SaveAttemptResult saveWithAttempt(
      SaveRequest request, String sessionNonce, long ordinal) {
    SaveAttemptResult result = delegate.saveWithAttempt(request, sessionNonce, ordinal);
    rememberBlockingDiagnostic(result.diagnosticCode().orElse(null));
    return result;
  }

  /** {@inheritDoc} */
  @Override
  public synchronized SaveAttemptControlStateV1 loadControlState() {
    requireOwnerThread();
    return delegate.loadControlState();
  }

  /**
   * 将 CAS 结算委托给共享 physical-map StateStore façade。
   *
   * @param request 不可变结算请求
   * @return 不可变结构化结算结果
   * @throws NullPointerException request 为 {@code null} 时抛出
   * @throws IllegalStateException 非 owner/主线程调用时抛出
   */
  @Override
  public synchronized SaveAttemptSettlementResultV1 settleSaveAttempt(
      SaveAttemptSettlementRequestV1 request) {
    SaveAttemptSettlementResultV1 result = delegate.settleSaveAttempt(request);
    rememberBlockingDiagnostic(result.diagnosticCode().orElse(null));
    return result;
  }

  /**
   * 返回只读 map 身份与 SXB key 诊断摘要。
   *
   * @return 不可变诊断
   * @throws IllegalStateException 非 owner/主线程调用时抛出
   */
  public synchronized PersistentDataStateStoreDiagnosticsV1 diagnostics() {
    requireOwnerThread();
    StringObjectMapProjectionV1 bound;
    try {
      bound =
          StringObjectMapProjectionV1.capture(
              persistentData, SECTOR_BOURSE_PREFIX, StateStore.LEGACY_STATE_KEY);
    } catch (RuntimeException exception) {
      return unavailableDiagnostics();
    }
    MapRead read = readPersistentData();
    StringObjectMapProjectionV1 observed = read.available ? read.projection : bound;
    boolean identityStable = read.available && read.identityStable;
    String diagnosticCode =
        blockingDiagnosticCode != null ? blockingDiagnosticCode : bindingDiagnostic(read);
    return new PersistentDataStateStoreDiagnosticsV1(
        bound.mapClassName(),
        read.available ? read.projection.mapClassName() : "unavailable",
        bound.mapIdentityHash(),
        read.available ? read.projection.mapIdentityHash() : "unavailable",
        identityStable,
        true,
        observed.namespaceKeys(),
        observed.namespaceStringValues().keySet(),
        observed.nonStringNamespaceValueTypes(),
        observed.legacyKeyPresent(),
        observed.legacyValueType().orElse(null),
        observed.foreignKeyCount(),
        diagnosticCode);
  }

  /** 连绑定 map 都无法遍历时构造稳定诊断。 */
  private PersistentDataStateStoreDiagnosticsV1 unavailableDiagnostics() {
    block(MAP_ACCESS_DIAGNOSTIC);
    return new PersistentDataStateStoreDiagnosticsV1(
        persistentData.getClass().getName(),
        "unavailable",
        identityHash(persistentData),
        "unavailable",
        false,
        true,
        Collections.<String>emptySet(),
        Collections.<String>emptySet(),
        Collections.<String, String>emptyMap(),
        false,
        null,
        0,
        blockingDiagnosticCode);
  }

  /** 锁定第一个不可逆绑定或访问诊断。 */
  private void block(String diagnosticCode) {
    if (blockingDiagnosticCode == null) {
      blockingDiagnosticCode = diagnosticCode;
    }
  }

  /** 要求线程与构造线程完全一致。 */
  private void requireOwnerThread() {
    if (Thread.currentThread() != ownerThread) {
      throw new IllegalStateException(
          "Starsector persistent-data StateStore must run on its owner game-main thread");
    }
  }

  /** 在不修改 map 的前提下读取并分类当前 API map。 */
  private MapRead readPersistentData() {
    try {
      Map<String, Object> current = mapSource.getPersistentData();
      if (current == null) {
        return MapRead.unavailable();
      }
      StringObjectMapProjectionV1 projection =
          StringObjectMapProjectionV1.capture(
              current, SECTOR_BOURSE_PREFIX, StateStore.LEGACY_STATE_KEY);
      return MapRead.available(projection, current == persistentData);
    } catch (RuntimeException exception) {
      return MapRead.unavailable();
    }
  }

  /** 记录 façade 级绑定故障，但不永久锁定普通 canonical schema 错误。 */
  private void rememberBlockingDiagnostic(String diagnosticCode) {
    if (blockingDiagnosticCode == null && diagnosticCode != null) {
      if (MAP_ACCESS_DIAGNOSTIC.equals(diagnosticCode)
          || MAP_IDENTITY_DIAGNOSTIC.equals(diagnosticCode)
          || MAP_UNSTABLE_DIAGNOSTIC.equals(diagnosticCode)) {
        blockingDiagnosticCode = diagnosticCode;
      } else if (SCHEMA_DIAGNOSTIC.equals(diagnosticCode)
          && SCHEMA_DIAGNOSTIC.equals(bindingDiagnostic(readPersistentData()))) {
        blockingDiagnosticCode = diagnosticCode;
      }
    }
  }

  /** 为诊断分类当前 physical-map 绑定状态。 */
  private static String bindingDiagnostic(MapRead read) {
    if (!read.available) {
      return MAP_ACCESS_DIAGNOSTIC;
    }
    if (!read.identityStable) {
      return MAP_IDENTITY_DIAGNOSTIC;
    }
    if (read.projection.hasNonStringNamespaceValue()) {
      return SCHEMA_DIAGNOSTIC;
    }
    return null;
  }

  /** 使用不受 locale 影响的格式输出进程内 map 身份。 */
  private static String identityHash(Object value) {
    String hex = Integer.toHexString(System.identityHashCode(value));
    StringBuilder result = new StringBuilder(8);
    for (int index = hex.length(); index < 8; index++) {
      result.append('0');
    }
    return result.append(hex).toString();
  }

  /** 单个不可变 map 预检结果。 */
  private static final class MapRead {
    /** API map 是否可读。 */
    private final boolean available;

    /** 当前对象是否仍是构造时的精确 map。 */
    private final boolean identityStable;

    /** 当前 map 的类型安全投影。 */
    private final StringObjectMapProjectionV1 projection;

    /** 创建一个完整结果。 */
    private MapRead(
        boolean available, boolean identityStable, StringObjectMapProjectionV1 projection) {
      this.available = available;
      this.identityStable = identityStable;
      this.projection = projection;
    }

    /** 创建不可用结果。 */
    private static MapRead unavailable() {
      return new MapRead(false, false, null);
    }

    /** 创建可用结果。 */
    private static MapRead available(
        StringObjectMapProjectionV1 projection, boolean identityStable) {
      return new MapRead(true, identityStable, projection);
    }
  }

  /**
   * 第一次返回构造时的精确 map，之后返回 sector 的当前绑定。
   *
   * <p>缓存首次结果，保证 façade 绑定与包装器观测到同一对象，避免第二次构造期 API 调用。
   */
  private static final class SectorPersistentDataSource implements PersistentDataMapSource {
    /** 提供唯一游戏持久化 map 的 campaign sector。 */
    private final SectorAPI sector;

    /** 第一次构造期 API 调用返回的精确 map。 */
    private final Map<String, Object> boundMap;

    /** façade 的一次构造期读取是否仍未发生。 */
    private boolean initialReadPending = true;

    /** 捕获一个精确 map 绑定。 */
    private SectorPersistentDataSource(SectorAPI sector) {
      this.sector = Objects.requireNonNull(sector, "sector");
      this.boundMap = Objects.requireNonNull(sector.getPersistentData(), "persistentData");
    }

    /** 首次返回缓存的构造 map，之后返回 sector 当前 map。 */
    @Override
    public Map<String, Object> getPersistentData() {
      if (initialReadPending) {
        initialReadPending = false;
        return boundMap;
      }
      return sector.getPersistentData();
    }

    /** 返回用于诊断的构造期精确 map。 */
    private Map<String, Object> boundMap() {
      return boundMap;
    }
  }
}
