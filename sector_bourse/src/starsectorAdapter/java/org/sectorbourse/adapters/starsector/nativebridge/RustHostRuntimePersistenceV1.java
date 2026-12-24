/*
 * 职责：把 ABI114 fresh handle、ABI121 单 key 恢复和 ABI120 committed 导出接到唯一 sector_bourse.save 存储。
 * 边界：只拥有 live handle 的获取与不透明快照写入，不解析业务状态、不维护第二份账户或市场数据。
 * 线程/生命周期：构造、恢复、启动和保存必须在同一游戏主线程调用；句柄归调用方所有并由其关闭。
 * 诊断接线：bootstrap/restore 创建 client 时转交当前 Campaign 诊断句柄，后续请求边界由 Rust 记录。
 * 失败语义：存储缺失、类型拒绝、恢复失败、导出失败和字段不一致都返回稳定诊断，不发布半恢复句柄或覆盖旧快照。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.nativebridge;

import java.util.Base64;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.adapters.starsector.persistence.StarsectorSingleKeySnapshotStoreV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorSingleKeySnapshotStoreV1.LoadResultV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorSingleKeySnapshotStoreV1.LoadStatusV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorSingleKeySnapshotStoreV1.SaveResultV1;

/**
 * 单 key committed 快照与 live host handle 的粗粒度持久化边界。
 *
 * <p>ABI114/120/121 已负责全部规范校验；本类只根据同一 owner 线程上的存储结果选择 fresh、restore 或保存失败路径，并把一次成功导出写入唯一 {@code
 * sector_bourse.save}。任何失败都不返回部分客户端，也不尝试回滚或创建第二套运行时。
 */
public final class RustHostRuntimePersistenceV1 {
  /** 宿主线程与句柄生命周期违反时的稳定诊断。 */
  public static final String THREAD_DIAGNOSTIC = "SXB-HOST-RUNTIME-THREAD";

  /** fresh bootstrap 在进入 native 前或返回不可归类运行时异常时的稳定诊断。 */
  public static final String BOOTSTRAP_FAILED_DIAGNOSTIC = "SXB-HOST-RUNTIME-BOOTSTRAP";

  /** 单 key 恢复出现不可归类运行时异常时的稳定诊断。 */
  public static final String RESTORE_FAILED_DIAGNOSTIC = "SXB-HOST-RUNTIME-RESTORE";

  /** committed 导出或物理写入出现不可归类运行时异常时的稳定诊断。 */
  public static final String SAVE_FAILED_DIAGNOSTIC = "SXB-HOST-RUNTIME-SAVE";

  /** 当前战役绑定的唯一物理存储。 */
  private final StarsectorSingleKeySnapshotStoreV1 store;

  /** 仅包内测试使用的注入传输；生产为 {@code null} 并走默认 native transport。 */
  private final LiveRuntimeTypedClientV1.Transport injectedTransport;

  /** 构造时绑定的游戏主线程。 */
  private final Thread ownerThread;

  /** 当前 Campaign 的显式诊断句柄；离线测试或原生不可用时为零。 */
  private final long diagnosticSessionHandleId;

  /**
   * 绑定游戏主线程上的唯一单 key 存储。
   *
   * @param store 当前 persistent-data map 上捕获的单 key 存储
   */
  public RustHostRuntimePersistenceV1(StarsectorSingleKeySnapshotStoreV1 store) {
    this(store, null, 0L);
  }

  /**
   * 绑定单 key 存储与当前 Campaign 的显式诊断句柄。
   *
   * @param store 当前 persistent-data map 上捕获的单 key 存储
   * @param diagnosticSessionHandleId 当前会话诊断句柄；零表示不可用
   */
  public RustHostRuntimePersistenceV1(
      StarsectorSingleKeySnapshotStoreV1 store, long diagnosticSessionHandleId) {
    this(store, null, diagnosticSessionHandleId);
  }

  /** 绑定注入传输，供同包契约测试使用。 */
  RustHostRuntimePersistenceV1(
      StarsectorSingleKeySnapshotStoreV1 store,
      LiveRuntimeTypedClientV1.Transport injectedTransport) {
    this(store, injectedTransport, 0L);
  }

  RustHostRuntimePersistenceV1(
      StarsectorSingleKeySnapshotStoreV1 store,
      LiveRuntimeTypedClientV1.Transport injectedTransport,
      long diagnosticSessionHandleId) {
    if (diagnosticSessionHandleId < 0L) {
      throw new IllegalArgumentException("diagnosticSessionHandleId must be non-negative");
    }
    this.store = Objects.requireNonNull(store, "store");
    this.injectedTransport = injectedTransport;
    this.diagnosticSessionHandleId = diagnosticSessionHandleId;
    this.ownerThread = Thread.currentThread();
  }

  /**
   * 用 ABI114 原始宿主请求创建一个新的 committed live handle。
   *
   * @param request 生成的 ABI114 宿主 bootstrap 请求
   * @return 启动成功或稳定拒绝结果
   */
  public BootstrapResultV1 bootstrap(sxb.protocol.SxbOp114BootstrapHostRuntimeRequestV1T request) {
    requireOwnerThread();
    Objects.requireNonNull(request, "request");
    try {
      LiveRuntimeTypedClientV1 core =
          injectedTransport == null
              ? LiveRuntimeTypedClientV1.bootstrap(request, diagnosticSessionHandleId)
              : LiveRuntimeTypedClientV1.bootstrap(
                  request, injectedTransport, diagnosticSessionHandleId);
      LiveRuntimeDomainAdapterV1 client = LiveRuntimeDomainAdapterV1.fromTypedCore(core);
      return BootstrapResultV1.bootstrapped(client, client.observation());
    } catch (LiveRuntimeClientException failure) {
      return BootstrapResultV1.rejected(
          failure.diagnosticCode(), diagnostic(failure.diagnostic(), failure));
    } catch (RuntimeException failure) {
      return BootstrapResultV1.rejected(
          BOOTSTRAP_FAILED_DIAGNOSTIC, diagnostic(Optional.empty(), failure));
    }
  }

  /**
   * 从唯一 {@code sector_bourse.save} 读取并在存在时通过 ABI121 恢复 live handle。
   *
   * @return 缺失、已恢复或稳定拒绝结果
   */
  public RestoreResultV1 restoreIfPresent() {
    requireOwnerThread();
    LoadResultV1 loaded = store.load();
    if (loaded.status() == LoadStatusV1.ABSENT) {
      return RestoreResultV1.absent();
    }
    if (loaded.status() == LoadStatusV1.REJECTED) {
      return RestoreResultV1.rejected(
          loaded.diagnosticCode().orElse(RESTORE_FAILED_DIAGNOSTIC),
          loaded.diagnostic().orElse("sector_bourse.save was rejected before restore"));
    }
    String snapshotStorageText =
        loaded
            .snapshotText()
            .orElseThrow(
                () -> new IllegalStateException("loaded single-key snapshot text is missing"));
    try {
      byte[] snapshotBinary = Base64.getDecoder().decode(snapshotStorageText);
      sxb.protocol.SxbOp121RestoreCommittedSnapshotRequestV1T request =
          new sxb.protocol.SxbOp121RestoreCommittedSnapshotRequestV1T();
      request.setSnapshotEnvelope(toUnsignedInts(snapshotBinary));
      LiveRuntimeTypedClientV1 core =
          injectedTransport == null
              ? LiveRuntimeTypedClientV1.restore(request, diagnosticSessionHandleId)
              : LiveRuntimeTypedClientV1.restore(
                  request, injectedTransport, diagnosticSessionHandleId);
      LiveRuntimeDomainAdapterV1 client = LiveRuntimeDomainAdapterV1.fromTypedCore(core);
      return RestoreResultV1.restored(client, client.observation());
    } catch (LiveRuntimeClientException failure) {
      return RestoreResultV1.rejected(
          failure.diagnosticCode(), diagnostic(failure.diagnostic(), failure));
    } catch (RuntimeException failure) {
      return RestoreResultV1.rejected(
          RESTORE_FAILED_DIAGNOSTIC, diagnostic(Optional.empty(), failure));
    }
  }

  /**
   * 导出 Rust committed 单 key 快照并原样写入唯一 {@code sector_bourse.save}。
   *
   * @param client 当前 owner 线程持有的 live handle
   * @return 已保存或稳定拒绝结果
   */
  public SaveOutcomeV1 save(LiveRuntimeDomainAdapterV1 client) {
    requireOwnerThread();
    Objects.requireNonNull(client, "client");
    final LiveRuntimeDomainAdapterV1.CommittedSnapshotExportResultV1 exported;
    try {
      exported = client.exportCommittedSnapshot();
    } catch (LiveRuntimeClientException failure) {
      return SaveOutcomeV1.rejected(
          failure.diagnosticCode(), diagnostic(failure.diagnostic(), failure));
    } catch (RuntimeException failure) {
      return SaveOutcomeV1.rejected(SAVE_FAILED_DIAGNOSTIC, diagnostic(Optional.empty(), failure));
    }
    if (!StarsectorSingleKeySnapshotStoreV1.SNAPSHOT_KEY.equals(exported.snapshotKey())) {
      return SaveOutcomeV1.rejected(
          SAVE_FAILED_DIAGNOSTIC,
          "committed snapshot key differs from " + StarsectorSingleKeySnapshotStoreV1.SNAPSHOT_KEY);
    }
    SaveResultV1 saved =
        store.save(Base64.getEncoder().encodeToString(exported.snapshotEnvelope()));
    if (saved.status() == StarsectorSingleKeySnapshotStoreV1.SaveStatusV1.REJECTED) {
      return SaveOutcomeV1.rejected(
          saved.diagnosticCode().orElse(SAVE_FAILED_DIAGNOSTIC),
          saved.diagnostic().orElse("sector_bourse.save rejected the committed snapshot"));
    }
    return SaveOutcomeV1.saved(exported);
  }

  /**
   * 导出当前交易权威的 committed 快照并写入唯一 {@code sector_bourse.save}。
   *
   * @param authority 当前 owner 线程持有的同一交易权威
   * @return 已保存或稳定拒绝结果
   */
  public SaveOutcomeV1 save(RustTradingAuthorityV1 authority) {
    requireOwnerThread();
    Objects.requireNonNull(authority, "authority");
    return save(authority.liveRuntimeClient());
  }

  private void requireOwnerThread() {
    if (Thread.currentThread() != ownerThread) {
      throw new IllegalStateException(
          THREAD_DIAGNOSTIC + ": host runtime persistence is owner-thread only");
    }
  }

  private static String diagnostic(Optional<String> nativeDiagnostic, Throwable failure) {
    if (nativeDiagnostic.isPresent() && !nativeDiagnostic.get().trim().isEmpty()) {
      return nativeDiagnostic.get().trim();
    }
    String message = failure.getMessage();
    return failure.getClass().getName()
        + (message == null || message.trim().isEmpty() ? "" : ": " + message.trim());
  }

  private static int[] toUnsignedInts(byte[] source) {
    int[] output = new int[source.length];
    for (int index = 0; index < source.length; index++) {
      output[index] = source[index] & 0xff;
    }
    return output;
  }

  /** ABI114 宿主启动结果状态。 */
  public enum BootstrapStatusV1 {
    /** 已创建且全部元数据校验通过。 */
    BOOTSTRAPPED,
    /** 未创建句柄，调用方只能展示失败。 */
    REJECTED
  }

  /** ABI114 启动结果；成功时必须携带客户端与 observation。 */
  public static final class BootstrapResultV1 {
    private final BootstrapStatusV1 status;
    private final LiveRuntimeDomainAdapterV1 client;
    private final LiveRuntimeDomainAdapterV1.ObservationV1 observation;
    private final String diagnosticCode;
    private final String diagnostic;

    private BootstrapResultV1(
        BootstrapStatusV1 status,
        LiveRuntimeDomainAdapterV1 client,
        LiveRuntimeDomainAdapterV1.ObservationV1 observation,
        String diagnosticCode,
        String diagnostic) {
      this.status = Objects.requireNonNull(status, "status");
      this.client = client;
      this.observation = observation;
      this.diagnosticCode = diagnosticCode;
      this.diagnostic = diagnostic;
    }

    private static BootstrapResultV1 bootstrapped(
        LiveRuntimeDomainAdapterV1 client, LiveRuntimeDomainAdapterV1.ObservationV1 observation) {
      return new BootstrapResultV1(
          BootstrapStatusV1.BOOTSTRAPPED,
          Objects.requireNonNull(client, "client"),
          Objects.requireNonNull(observation, "observation"),
          null,
          null);
    }

    private static BootstrapResultV1 rejected(String diagnosticCode, String diagnostic) {
      return new BootstrapResultV1(
          BootstrapStatusV1.REJECTED,
          null,
          null,
          Objects.requireNonNull(diagnosticCode, "diagnosticCode"),
          Objects.requireNonNull(diagnostic, "diagnostic"));
    }

    /** 返回结果状态。 */
    public BootstrapStatusV1 status() {
      return status;
    }

    /** 成功时返回新 live 客户端。 */
    public Optional<LiveRuntimeDomainAdapterV1> client() {
      return Optional.ofNullable(client);
    }

    /** 成功时返回已校验 observation。 */
    public Optional<LiveRuntimeDomainAdapterV1.ObservationV1> observation() {
      return Optional.ofNullable(observation);
    }

    /** 失败时返回稳定诊断码。 */
    public Optional<String> diagnosticCode() {
      return Optional.ofNullable(diagnosticCode);
    }

    /** 失败时返回诊断文本。 */
    public Optional<String> diagnostic() {
      return Optional.ofNullable(diagnostic);
    }
  }

  /** ABI121 单 key 恢复结果状态。 */
  public enum RestoreStatusV1 {
    /** 已恢复 owner-thread 客户端。 */
    RESTORED,
    /** 唯一保存 key 不存在，调用方转入 fresh bootstrap。 */
    ABSENT,
    /** 存储或恢复被拒绝，不得创建新运行时覆盖。 */
    REJECTED
  }

  /** ABI121 恢复结果；成功时必须携带客户端与 observation。 */
  public static final class RestoreResultV1 {
    private final RestoreStatusV1 status;
    private final LiveRuntimeDomainAdapterV1 client;
    private final LiveRuntimeDomainAdapterV1.ObservationV1 observation;
    private final String diagnosticCode;
    private final String diagnostic;

    private RestoreResultV1(
        RestoreStatusV1 status,
        LiveRuntimeDomainAdapterV1 client,
        LiveRuntimeDomainAdapterV1.ObservationV1 observation,
        String diagnosticCode,
        String diagnostic) {
      this.status = Objects.requireNonNull(status, "status");
      this.client = client;
      this.observation = observation;
      this.diagnosticCode = diagnosticCode;
      this.diagnostic = diagnostic;
    }

    private static RestoreResultV1 restored(
        LiveRuntimeDomainAdapterV1 client, LiveRuntimeDomainAdapterV1.ObservationV1 observation) {
      return new RestoreResultV1(
          RestoreStatusV1.RESTORED,
          Objects.requireNonNull(client, "client"),
          Objects.requireNonNull(observation, "observation"),
          null,
          null);
    }

    private static RestoreResultV1 absent() {
      return new RestoreResultV1(RestoreStatusV1.ABSENT, null, null, null, null);
    }

    private static RestoreResultV1 rejected(String diagnosticCode, String diagnostic) {
      return new RestoreResultV1(
          RestoreStatusV1.REJECTED,
          null,
          null,
          Objects.requireNonNull(diagnosticCode, "diagnosticCode"),
          Objects.requireNonNull(diagnostic, "diagnostic"));
    }

    /** 返回恢复状态。 */
    public RestoreStatusV1 status() {
      return status;
    }

    /** 恢复成功时返回 live 客户端。 */
    public Optional<LiveRuntimeDomainAdapterV1> client() {
      return Optional.ofNullable(client);
    }

    /** 恢复成功时返回已校验 observation。 */
    public Optional<LiveRuntimeDomainAdapterV1.ObservationV1> observation() {
      return Optional.ofNullable(observation);
    }

    /** 拒绝时返回稳定诊断码。 */
    public Optional<String> diagnosticCode() {
      return Optional.ofNullable(diagnosticCode);
    }

    /** 拒绝时返回诊断文本。 */
    public Optional<String> diagnostic() {
      return Optional.ofNullable(diagnostic);
    }
  }

  /** 单 key 保存结果状态。 */
  public enum SaveStatusV1 {
    /** 导出和唯一 key 写入均已完成。 */
    SAVED,
    /** 未写入或写入被拒绝，旧值保持不变。 */
    REJECTED
  }

  /** 单 key 保存结果；成功时携带原始导出元数据。 */
  public static final class SaveOutcomeV1 {
    private final SaveStatusV1 status;
    private final LiveRuntimeDomainAdapterV1.CommittedSnapshotExportResultV1 exported;
    private final String diagnosticCode;
    private final String diagnostic;

    private SaveOutcomeV1(
        SaveStatusV1 status,
        LiveRuntimeDomainAdapterV1.CommittedSnapshotExportResultV1 exported,
        String diagnosticCode,
        String diagnostic) {
      this.status = Objects.requireNonNull(status, "status");
      this.exported = exported;
      this.diagnosticCode = diagnosticCode;
      this.diagnostic = diagnostic;
    }

    private static SaveOutcomeV1 saved(
        LiveRuntimeDomainAdapterV1.CommittedSnapshotExportResultV1 exported) {
      return new SaveOutcomeV1(
          SaveStatusV1.SAVED, Objects.requireNonNull(exported, "exported"), null, null);
    }

    private static SaveOutcomeV1 rejected(String diagnosticCode, String diagnostic) {
      return new SaveOutcomeV1(
          SaveStatusV1.REJECTED,
          null,
          Objects.requireNonNull(diagnosticCode, "diagnosticCode"),
          Objects.requireNonNull(diagnostic, "diagnostic"));
    }

    /** 返回保存状态。 */
    public SaveStatusV1 status() {
      return status;
    }

    /** 成功时返回 ABI120 导出结果。 */
    public Optional<LiveRuntimeDomainAdapterV1.CommittedSnapshotExportResultV1> exported() {
      return Optional.ofNullable(exported);
    }

    /** 拒绝时返回稳定诊断码。 */
    public Optional<String> diagnosticCode() {
      return Optional.ofNullable(diagnosticCode);
    }

    /** 拒绝时返回诊断文本。 */
    public Optional<String> diagnostic() {
      return Optional.ofNullable(diagnostic);
    }
  }
}
