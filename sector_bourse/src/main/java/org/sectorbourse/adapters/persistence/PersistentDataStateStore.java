/*
 * 文件职责：把游戏注入的唯一 Map<String,Object> 绑定为 String-only StateStore。
 * 关键契约：精确 map 身份、owner 线程、非 SXB key 保留、SXB 值只接受 String。
 * 发布语义：六域写入、root-last、稳定回读、回滚和永久写锁全部委托共享状态机。
 * 失败边界：预检失败或访问不确定时 fail closed，不静默修复，也不宣称物理多键原子性。
 * 最近修改：2026-12-13。
 */
package org.sectorbourse.adapters.persistence;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import org.sectorbourse.adapters.persistence.memory.InMemoryStateStore;
import org.sectorbourse.adapters.persistence.projection.CompressedStringObjectMapLiveViewV1;
import org.sectorbourse.adapters.persistence.projection.StringObjectMapLiveViewV1;
import org.sectorbourse.adapters.persistence.projection.StringObjectMapProjectionV1;
import org.sectorbourse.contracts.persistence.GenerationDomain;
import org.sectorbourse.contracts.persistence.LoadOutcome;
import org.sectorbourse.contracts.persistence.LoadStatus;
import org.sectorbourse.contracts.persistence.SaveAttemptControlStateV1;
import org.sectorbourse.contracts.persistence.SaveAttemptPhase;
import org.sectorbourse.contracts.persistence.SaveAttemptResult;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementRequestV1;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementResultV1;
import org.sectorbourse.contracts.persistence.SaveAttemptSettlementStatusV1;
import org.sectorbourse.contracts.persistence.SaveAttemptStateStore;
import org.sectorbourse.contracts.persistence.SaveRequest;
import org.sectorbourse.contracts.persistence.StateStore;
import org.sectorbourse.contracts.save.SaveAttemptV1;

/**
 * 基于一个注入 {@code Map<String,Object>} 绑定的纯 Java StateStore 适配器。
 *
 * <p>注入来源是唯一物理状态源。构造时绑定精确 map 对象和当前线程，之后每次调用都必须在同一 线程返回该对象。命名空间值必须是精确 Java String；外部 key 和旧 key
 * 不属于可写视图，绝不能 被转换或修改。
 *
 * <p>现有 {@link InMemoryStateStore} 负责代际域 key 构造、root-last 发布、稳定读回、回滚和写锁。 本适配器只增加注入游戏 map
 * 所需的物理绑定与预检；不直接访问游戏 API 或文件系统，也不宣称 物理多键原子性。
 */
public final class PersistentDataStateStore implements SaveAttemptStateStore {
  /** SXB 自有 persistent-data key 的必需命名空间前缀。 */
  public static final String SECTOR_BOURSE_PREFIX = "sector_bourse.";

  /** 稳定的 schema/类型阻断诊断。 */
  public static final String SCHEMA_DIAGNOSTIC = "SXB-SAVE-SCHEMA";

  /** 绑定 map 身份变化的稳定诊断。 */
  public static final String MAP_IDENTITY_DIAGNOSTIC = "SXB-SAVE-MAP-IDENTITY";

  /** persistent-data 访问失败的稳定诊断。 */
  public static final String MAP_ACCESS_DIAGNOSTIC = "SXB-SAVE-MAP-ACCESS";

  /** 弱一致 map 观测的稳定诊断。 */
  public static final String MAP_UNSTABLE_DIAGNOSTIC = "SXB-SAVE-MAP-UNSTABLE";

  /** 注入的 physical-map 来源。 */
  private final PersistentDataMapSource source;

  /** 构造时绑定的精确 map 对象。 */
  private final Map<String, Object> persistentData;

  /** 构造时捕获的 owner 线程。 */
  private final Thread ownerThread;

  /** 现有 canonical StateStore 实现。 */
  private final InMemoryStateStore delegate;

  /** 适配器级永久阻断诊断；正常时为 {@code null}。 */
  private String blockingDiagnosticCode;

  /**
   * 将适配器绑定到当前 physical map 与调用线程。
   *
   * @param source 当前 physical-map 来源
   * @throws NullPointerException 来源或当前 map 为 {@code null} 时抛出
   */
  public PersistentDataStateStore(PersistentDataMapSource source) {
    this.source = Objects.requireNonNull(source, "source");
    this.ownerThread = Thread.currentThread();
    this.persistentData = Objects.requireNonNull(source.getPersistentData(), "persistentData");
    this.delegate =
        new InMemoryStateStore(
            new CompressedStringObjectMapLiveViewV1(
                new StringObjectMapLiveViewV1(
                    persistentData, SECTOR_BOURSE_PREFIX, StateStore.LEGACY_STATE_KEY)));
  }

  /**
   * 仅在 physical-map 身份和值类型预检通过后加载。
   *
   * @return 不可变加载结果
   * @throws IllegalStateException 非 owner 线程调用时抛出
   */
  @Override
  public synchronized LoadOutcome load() {
    requireOwnerThread();
    String blocking = preflight();
    if (blocking != null) {
      return blockedLoad(blocking);
    }
    try {
      return delegate.load();
    } catch (RuntimeException exception) {
      return blockedLoad(block(MAP_ACCESS_DIAGNOSTIC));
    }
  }

  /**
   * 仅在 physical-map 身份和值类型预检通过后保存。
   *
   * @param request 不可变保存请求
   * @return 不可变 save-attempt 结果
   * @throws NullPointerException request 为 {@code null} 时抛出
   * @throws IllegalStateException 非 owner 线程调用时抛出
   */
  @Override
  public synchronized SaveAttemptResult save(SaveRequest request) {
    requireOwnerThread();
    Objects.requireNonNull(request, "request");
    String blocking = preflight();
    if (blocking != null) {
      return blockedSave(request.saveAttemptId(), blocking);
    }
    try {
      return delegate.save(request);
    } catch (RuntimeException exception) {
      return accessLockedSave(request.saveAttemptId(), block(MAP_ACCESS_DIAGNOSTIC));
    }
  }

  /**
   * 通过 façade 保存，并在共享状态机内创建 save-attempt sidecar。
   *
   * @param request 不含调用方 sidecar 的不可变保存请求
   * @param sessionNonce 稳定进程会话 nonce
   * @param ordinal 正 save-attempt ordinal
   * @return 不可变 save-attempt 结果
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   * @throws IllegalStateException 非 owner 线程调用时抛出
   */
  @Override
  public synchronized SaveAttemptResult saveWithAttempt(
      SaveRequest request, String sessionNonce, long ordinal) {
    requireOwnerThread();
    Objects.requireNonNull(request, "request");
    Objects.requireNonNull(sessionNonce, "sessionNonce");
    String attemptId = SaveAttemptV1.attemptId(sessionNonce, ordinal);
    String blocking = preflight();
    if (blocking != null) {
      return blockedSave(attemptId, blocking);
    }
    try {
      return delegate.saveWithAttempt(request, sessionNonce, ordinal);
    } catch (RuntimeException exception) {
      return accessLockedSave(attemptId, block(MAP_ACCESS_DIAGNOSTIC));
    }
  }

  /** {@inheritDoc} */
  @Override
  public synchronized SaveAttemptControlStateV1 loadControlState() {
    requireOwnerThread();
    String blocking = preflight();
    if (blocking != null) {
      throw new IllegalStateException("save control state is blocked: " + blocking);
    }
    try {
      return delegate.loadControlState();
    } catch (RuntimeException failure) {
      throw new IllegalStateException(
          "save control state read failed: " + block(MAP_ACCESS_DIAGNOSTIC), failure);
    }
  }

  /**
   * 仅在 physical-map 预检通过后结算 save-attempt sidecar。
   *
   * @param request 不可变结算请求
   * @return 结构化结算结果
   * @throws NullPointerException request 为 {@code null} 时抛出
   * @throws IllegalStateException 非 owner 线程调用时抛出
   */
  @Override
  public synchronized SaveAttemptSettlementResultV1 settleSaveAttempt(
      SaveAttemptSettlementRequestV1 request) {
    requireOwnerThread();
    Objects.requireNonNull(request, "request");
    String blocking = preflight();
    if (blocking != null) {
      return blockedSettlement(blocking);
    }
    try {
      return delegate.settleSaveAttempt(request);
    } catch (RuntimeException exception) {
      return blockedSettlement(block(MAP_ACCESS_DIAGNOSTIC));
    }
  }

  /** 当前 map 绑定仍可用时返回空阻断诊断。 */
  private String preflight() {
    if (blockingDiagnosticCode != null) {
      return blockingDiagnosticCode;
    }
    MapRead first = readPersistentData();
    if (!first.available) {
      return block(MAP_ACCESS_DIAGNOSTIC);
    }
    if (!first.identityStable) {
      return block(MAP_IDENTITY_DIAGNOSTIC);
    }
    MapRead second = readPersistentData();
    if (!second.available) {
      return block(MAP_ACCESS_DIAGNOSTIC);
    }
    if (!second.identityStable) {
      return block(MAP_IDENTITY_DIAGNOSTIC);
    }
    if (!sameProjection(first.projection, second.projection)) {
      return block(MAP_UNSTABLE_DIAGNOSTIC);
    }
    if (first.projection.hasNonStringNamespaceValue()
        || second.projection.hasNonStringNamespaceValue()) {
      return block(SCHEMA_DIAGNOSTIC);
    }
    return null;
  }

  /** 比较两次 map 遍历得到的完整只读命名空间分类。 */
  private static boolean sameProjection(
      StringObjectMapProjectionV1 first, StringObjectMapProjectionV1 second) {
    return first.mapClassName().equals(second.mapClassName())
        && first.mapIdentityHash().equals(second.mapIdentityHash())
        && first.namespaceKeys().equals(second.namespaceKeys())
        && first.namespaceStringValues().equals(second.namespaceStringValues())
        && first.nonStringNamespaceValueTypes().equals(second.nonStringNamespaceValueTypes())
        && first.legacyKeyPresent() == second.legacyKeyPresent()
        && first.legacyValueType().equals(second.legacyValueType())
        && first.foreignKeyCount() == second.foreignKeyCount();
  }

  /** 要求线程与构造线程完全一致。 */
  private void requireOwnerThread() {
    if (Thread.currentThread() != ownerThread) {
      throw new IllegalStateException("persistent-data StateStore must run on its owner thread");
    }
  }

  /** 在不修改来源 map 的前提下读取并分类当前绑定。 */
  private MapRead readPersistentData() {
    try {
      Map<String, Object> current = source.getPersistentData();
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

  /** 锁定第一个永久绑定、访问或类型故障并返回诊断。 */
  private String block(String diagnosticCode) {
    if (blockingDiagnosticCode == null) {
      blockingDiagnosticCode = diagnosticCode;
    }
    return blockingDiagnosticCode;
  }

  /** 构造不修改状态的只读加载结果。 */
  private static LoadOutcome blockedLoad(String diagnosticCode) {
    return new LoadOutcome(
        LoadStatus.READ_ONLY_BLOCKED,
        null,
        null,
        Collections.<GenerationDomain, String>emptyMap(),
        null,
        diagnosticCode);
  }

  /** 构造不修改状态的只读保存结果。 */
  private static SaveAttemptResult blockedSave(String attemptId, String diagnosticCode) {
    return new SaveAttemptResult(
        attemptId,
        SaveAttemptPhase.SAVE_SKIPPED_READ_ONLY,
        null,
        null,
        null,
        true,
        false,
        diagnosticCode);
  }

  /** map 访问不确定后构造保守的写锁保存结果。 */
  private static SaveAttemptResult accessLockedSave(String attemptId, String diagnosticCode) {
    return new SaveAttemptResult(
        attemptId,
        SaveAttemptPhase.WRITE_LOCKED_UNTIL_RELOAD,
        null,
        null,
        null,
        true,
        false,
        diagnosticCode);
  }

  /** 构造不修改状态的写锁结算结果。 */
  private static SaveAttemptSettlementResultV1 blockedSettlement(String diagnosticCode) {
    return new SaveAttemptSettlementResultV1(
        SaveAttemptSettlementStatusV1.WRITE_LOCKED, null, diagnosticCode, false);
  }

  /** 单个不可变 physical-map 预检结果。 */
  private static final class MapRead {
    /** 来源 map 是否可读。 */
    private final boolean available;

    /** 来源是否仍返回构造时的精确 map。 */
    private final boolean identityStable;

    /** 当前 map 的类型安全投影。 */
    private final StringObjectMapProjectionV1 projection;

    /** 创建完整结果。 */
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
}
