/*
 * 职责：在构造时绑定的唯一游戏 persistent-data map 上读写 sector_bourse.save。
 * 边界：只接受 owner 线程与精确捕获的 map；每次读取一次 get，每次保存一次 get/put；不解析快照，也不维护其他 key。
 * 失败语义：线程错误立即抛出；非 String 值或 map 访问失败返回稳定诊断，且不尝试改写或回滚。
 */
package org.sectorbourse.adapters.starsector.persistence;

import com.fs.starfarer.api.campaign.SectorAPI;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 单 key committed snapshot 的薄物理适配器。
 *
 * <p>构造时捕获 {@link Map} 的精确对象引用与 owner 线程；之后不再调用 {@link SectorAPI}，也不解析不透明快照文本。 若战役替换
 * persistent-data map，调用方必须在新 map 上重新构造本适配器。
 */
public final class StarsectorSingleKeySnapshotStoreV1 {
  /** 唯一持久化 key。 */
  public static final String SNAPSHOT_KEY = "sector_bourse.save";

  /** 目标 key 的值不是精确 String 时的稳定诊断。 */
  public static final String SCHEMA_DIAGNOSTIC = "SXB-SNAPSHOT-STORE-SCHEMA";

  /** map 访问抛出运行时异常时的稳定诊断。 */
  public static final String MAP_ACCESS_DIAGNOSTIC = "SXB-SNAPSHOT-STORE-ACCESS";

  /** 游戏 API 返回的 map 不再是构造时绑定对象时的稳定诊断。 */
  public static final String MAP_IDENTITY_DIAGNOSTIC = "SXB-SNAPSHOT-STORE-MAP-IDENTITY";

  /** 构造时绑定的 sector 来源；离线 map 构造时为 {@code null}。 */
  private final SectorAPI sector;

  /** 构造时捕获的精确 persistent-data map。 */
  private final Map<String, Object> persistentData;

  /** 构造时捕获的 owner 线程。 */
  private final Thread ownerThread;

  /**
   * 绑定游戏 sector 当前返回的精确 persistent-data map。
   *
   * @param sector 提供唯一 persistent-data map 的 campaign sector
   * @throws NullPointerException sector 或当前 map 为 {@code null} 时抛出
   */
  public StarsectorSingleKeySnapshotStoreV1(SectorAPI sector) {
    this(Objects.requireNonNull(sector, "sector"), boundMap(sector));
  }

  /**
   * 绑定调用方提供的精确 persistent-data map，供游戏适配层与离线测试共用。
   *
   * @param persistentData 唯一 persistent-data map
   * @throws NullPointerException map 为 {@code null} 时抛出
   */
  public StarsectorSingleKeySnapshotStoreV1(Map<String, Object> persistentData) {
    this(null, Objects.requireNonNull(persistentData, "persistentData"));
  }

  private StarsectorSingleKeySnapshotStoreV1(SectorAPI sector, Map<String, Object> persistentData) {
    this.sector = sector;
    this.persistentData = Objects.requireNonNull(persistentData, "persistentData");
    this.ownerThread = Thread.currentThread();
  }

  /**
   * 从 sector_bourse.save 一次读取并核验值类型。
   *
   * @return 已加载文本、缺失或显式拒绝结果
   * @throws IllegalStateException 非 owner 线程调用时抛出
   */
  public LoadResultV1 load() {
    requireOwnerThread();
    BindingFailureV1 bindingFailure = checkBinding();
    if (bindingFailure != null) {
      return LoadResultV1.rejected(bindingFailure.diagnosticCode, bindingFailure.diagnostic);
    }
    final Object value;
    try {
      value = persistentData.get(SNAPSHOT_KEY);
    } catch (RuntimeException failure) {
      return LoadResultV1.rejected(MAP_ACCESS_DIAGNOSTIC, accessDiagnostic(failure));
    }
    if (value == null) {
      return LoadResultV1.absent();
    }
    if (!(value instanceof String)) {
      return LoadResultV1.rejected(
          SCHEMA_DIAGNOSTIC, "sector_bourse.save value type is " + value.getClass().getName());
    }
    return LoadResultV1.loaded((String) value);
  }

  /**
   * 先核验现有值类型，再向 sector_bourse.save 一次写入不透明文本。
   *
   * @param snapshotText 不透明快照文本
   * @return 已保存或显式拒绝结果
   * @throws NullPointerException snapshotText 为 {@code null} 时抛出
   * @throws IllegalStateException 非 owner 线程调用时抛出
   */
  public SaveResultV1 save(String snapshotText) {
    requireOwnerThread();
    Objects.requireNonNull(snapshotText, "snapshotText");
    BindingFailureV1 bindingFailure = checkBinding();
    if (bindingFailure != null) {
      return SaveResultV1.rejected(bindingFailure.diagnosticCode, bindingFailure.diagnostic);
    }
    final Object current;
    try {
      current = persistentData.get(SNAPSHOT_KEY);
    } catch (RuntimeException failure) {
      return SaveResultV1.rejected(MAP_ACCESS_DIAGNOSTIC, accessDiagnostic(failure));
    }
    if (current != null && !(current instanceof String)) {
      return SaveResultV1.rejected(
          SCHEMA_DIAGNOSTIC, "sector_bourse.save value type is " + current.getClass().getName());
    }
    try {
      persistentData.put(SNAPSHOT_KEY, snapshotText);
    } catch (RuntimeException failure) {
      return SaveResultV1.rejected(MAP_ACCESS_DIAGNOSTIC, accessDiagnostic(failure));
    }
    return SaveResultV1.saved();
  }

  private void requireOwnerThread() {
    if (Thread.currentThread() != ownerThread) {
      throw new IllegalStateException(
          "Starsector single-key snapshot store must run on its owner game-main thread");
    }
  }

  private BindingFailureV1 checkBinding() {
    if (sector == null) {
      return null;
    }
    try {
      if (sector.getPersistentData() != persistentData) {
        return new BindingFailureV1(
            MAP_IDENTITY_DIAGNOSTIC, "persistent-data map identity changed");
      }
    } catch (RuntimeException failure) {
      return new BindingFailureV1(MAP_ACCESS_DIAGNOSTIC, accessDiagnostic(failure));
    }
    return null;
  }

  private static Map<String, Object> boundMap(SectorAPI sector) {
    return Objects.requireNonNull(sector.getPersistentData(), "persistentData");
  }

  private static String accessDiagnostic(RuntimeException failure) {
    String message = failure.getMessage();
    return failure.getClass().getName()
        + (message == null || message.trim().isEmpty() ? "" : ": " + message);
  }

  /** 一次读取结果的稳定状态。 */
  public enum LoadStatusV1 {
    LOADED,
    ABSENT,
    REJECTED
  }

  /** 一次写入结果的稳定状态。 */
  public enum SaveStatusV1 {
    SAVED,
    REJECTED
  }

  private static final class BindingFailureV1 {
    private final String diagnosticCode;
    private final String diagnostic;

    private BindingFailureV1(String diagnosticCode, String diagnostic) {
      this.diagnosticCode = diagnosticCode;
      this.diagnostic = diagnostic;
    }
  }

  /** sector_bourse.save 的不可变读取结果。 */
  public static final class LoadResultV1 {
    private final LoadStatusV1 status;
    private final String snapshotText;
    private final String diagnosticCode;
    private final String diagnostic;

    private LoadResultV1(
        LoadStatusV1 status, String snapshotText, String diagnosticCode, String diagnostic) {
      this.status = Objects.requireNonNull(status, "status");
      this.snapshotText = snapshotText;
      this.diagnosticCode = diagnosticCode;
      this.diagnostic = diagnostic;
    }

    private static LoadResultV1 loaded(String snapshotText) {
      return new LoadResultV1(LoadStatusV1.LOADED, snapshotText, null, null);
    }

    private static LoadResultV1 absent() {
      return new LoadResultV1(LoadStatusV1.ABSENT, null, null, null);
    }

    private static LoadResultV1 rejected(String diagnosticCode, String diagnostic) {
      return new LoadResultV1(
          LoadStatusV1.REJECTED, null, Objects.requireNonNull(diagnosticCode), diagnostic);
    }

    public LoadStatusV1 status() {
      return status;
    }

    public Optional<String> snapshotText() {
      return Optional.ofNullable(snapshotText);
    }

    public Optional<String> diagnosticCode() {
      return Optional.ofNullable(diagnosticCode);
    }

    public Optional<String> diagnostic() {
      return Optional.ofNullable(diagnostic);
    }
  }

  /** sector_bourse.save 的不可变写入结果。 */
  public static final class SaveResultV1 {
    private final SaveStatusV1 status;
    private final String diagnosticCode;
    private final String diagnostic;

    private SaveResultV1(SaveStatusV1 status, String diagnosticCode, String diagnostic) {
      this.status = Objects.requireNonNull(status, "status");
      this.diagnosticCode = diagnosticCode;
      this.diagnostic = diagnostic;
    }

    private static SaveResultV1 saved() {
      return new SaveResultV1(SaveStatusV1.SAVED, null, null);
    }

    private static SaveResultV1 rejected(String diagnosticCode, String diagnostic) {
      return new SaveResultV1(
          SaveStatusV1.REJECTED, Objects.requireNonNull(diagnosticCode), diagnostic);
    }

    public SaveStatusV1 status() {
      return status;
    }

    public Optional<String> diagnosticCode() {
      return Optional.ofNullable(diagnosticCode);
    }

    public Optional<String> diagnostic() {
      return Optional.ofNullable(diagnostic);
    }
  }
}
