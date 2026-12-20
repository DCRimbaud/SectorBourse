// 对一次规范化 StateStore 加载的不可变 UI 安全摘要，刻意排除根信封、生成部分文本、恢复载荷与游戏地图句柄。
// 通过 unavailable 创建未绑定摘要（必须提供诊断码），通过 bound 从 LoadOutcome 构建已绑定摘要并携带地图身份稳定性、物理原子性证明与写入管线接线标志。
// writeAllowed 仅对已绑定的 NEW 或 ACTIVE 结果为真；saveEvent 初始为 NOT_OBSERVED，可用 withSaveEvent
// 返回携带最新保存回调证据的副本。
// 保存事件诊断码经 requireIdentifier 校验为可见 ASCII；摘要可跨 UI 刷新安全保留，前提是权威状态仍留在 StateStore 中。

package org.sectorbourse.contracts.persistence;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * 对一次规范化 StateStore 加载观察的不可变、UI 安全的摘要。
 *
 * <p>该摘要刻意排除根信封、生成部分文本、恢复载荷 和游戏地图句柄。在权威状态保留于 {@link StateStore} 期间， 跨 UI 刷新保留它是安全的。
 */
public final class PersistenceStatusSummaryV1 {
  private final boolean bound;
  private final LoadStatus loadStatus;
  private final String generationId;
  private final Long rootCommitSequence;
  private final String diagnosticCode;
  private final boolean mapIdentityStable;
  private final boolean physicalAtomicityProven;
  private final boolean writeAllowed;
  private final boolean writePipelineEnabled;
  private final PersistenceSaveEventV1 saveEvent;
  private final String saveEventDiagnosticCode;

  private PersistenceStatusSummaryV1(
      boolean bound,
      LoadStatus loadStatus,
      String generationId,
      Long rootCommitSequence,
      String diagnosticCode,
      boolean mapIdentityStable,
      boolean physicalAtomicityProven,
      boolean writeAllowed,
      boolean writePipelineEnabled,
      PersistenceSaveEventV1 saveEvent,
      String saveEventDiagnosticCode) {
    this.bound = bound;
    this.loadStatus = loadStatus;
    this.generationId = generationId;
    this.rootCommitSequence = rootCommitSequence;
    this.diagnosticCode = diagnosticCode;
    this.mapIdentityStable = mapIdentityStable;
    this.physicalAtomicityProven = physicalAtomicityProven;
    this.writeAllowed = writeAllowed;
    this.writePipelineEnabled = writePipelineEnabled;
    this.saveEvent = Objects.requireNonNull(saveEvent, "saveEvent");
    this.saveEventDiagnosticCode =
        saveEventDiagnosticCode == null
            ? null
            : PersistenceContractText.requireIdentifier(
                saveEventDiagnosticCode, "saveEventDiagnosticCode");
  }

  /**
   * 为失败或尚未尝试的游戏绑定创建未绑定摘要。
   *
   * @param diagnosticCode 稳定的诊断代码
   * @return 不可变的未绑定摘要
   * @throws NullPointerException 如果 {@code diagnosticCode} 为 {@code null}
   */
  public static PersistenceStatusSummaryV1 unavailable(String diagnosticCode) {
    return new PersistenceStatusSummaryV1(
        false,
        null,
        null,
        null,
        Objects.requireNonNull(diagnosticCode, "diagnosticCode"),
        false,
        false,
        false,
        false,
        PersistenceSaveEventV1.NOT_OBSERVED,
        null);
  }

  /**
   * 根据一次规范化加载结果和适配器绑定证据创建摘要。
   *
   * @param outcome 规范化 StateStore 加载结果
   * @param mapIdentityStable 游戏地图是否保持身份稳定
   * @param physicalAtomicityProven 物理多键原子性是否已被证明
   * @param writePipelineEnabled 生产存档写入器是否已连接
   * @return 不可变的已绑定摘要
   * @throws NullPointerException 如果 {@code outcome} 为 {@code null}
   */
  public static PersistenceStatusSummaryV1 bound(
      LoadOutcome outcome,
      boolean mapIdentityStable,
      boolean physicalAtomicityProven,
      boolean writePipelineEnabled) {
    Objects.requireNonNull(outcome, "outcome");
    return new PersistenceStatusSummaryV1(
        true,
        outcome.status(),
        outcome.selectedGeneration().map(manifest -> manifest.generationId().value()).orElse(null),
        outcome.root().map(RootEnvelope::rootCommitSequence).orElse(null),
        outcome.diagnosticCode().orElse(null),
        mapIdentityStable,
        physicalAtomicityProven,
        outcome.writeAllowed(),
        writePipelineEnabled,
        PersistenceSaveEventV1.NOT_OBSERVED,
        null);
  }

  /**
   * 根据当前单 key committed live handle 创建只读状态摘要。
   *
   * @param generationId 当前十位 generation 标识
   * @param committedSequence 当前 Rust observation sequence
   * @param writePipelineEnabled 单 key 保存回调是否已绑定
   * @return 不可变的已绑定摘要
   */
  public static PersistenceStatusSummaryV1 singleKeyBound(
      String generationId, long committedSequence, boolean writePipelineEnabled) {
    return new PersistenceStatusSummaryV1(
        true,
        LoadStatus.ACTIVE,
        Objects.requireNonNull(generationId, "generationId"),
        Long.valueOf(committedSequence),
        null,
        true,
        false,
        writePipelineEnabled,
        writePipelineEnabled,
        PersistenceSaveEventV1.NOT_OBSERVED,
        null);
  }

  /**
   * 测试游戏持久化地图是否已绑定并被观察。
   *
   * @return 已绑定摘要时为 {@code true}
   */
  public boolean bound() {
    return bound;
  }

  /**
   * 已绑定时返回规范化加载状态。
   *
   * @return 可选的加载状态
   */
  public Optional<LoadStatus> loadStatus() {
    return Optional.ofNullable(loadStatus);
  }

  /**
   * 返回稳定的显示代码，未绑定摘要时为 {@code UNAVAILABLE}。
   *
   * @return 稳定的状态代码
   */
  public String statusCode() {
    return loadStatus == null ? "UNAVAILABLE" : loadStatus.name();
  }

  /**
   * 存在时返回所选生成标识。
   *
   * @return 可选的生成 id
   */
  public Optional<String> generationId() {
    return Optional.ofNullable(generationId);
  }

  /**
   * 存在根时返回根提交序列。
   *
   * @return 可选的非负根序列
   */
  public OptionalLong rootCommitSequence() {
    return rootCommitSequence == null
        ? OptionalLong.empty()
        : OptionalLong.of(rootCommitSequence.longValue());
  }

  /**
   * 存在时返回加载或绑定诊断。
   *
   * @return 可选的稳定诊断代码
   */
  public Optional<String> diagnosticCode() {
    return Optional.ofNullable(diagnosticCode);
  }

  /**
   * 测试观察期间游戏地图是否保持身份稳定。
   *
   * @return 稳定时为 {@code true}
   */
  public boolean mapIdentityStable() {
    return mapIdentityStable;
  }

  /**
   * 测试物理多键原子性是否已被证明。
   *
   * @return 仅在有明确证明时为 {@code true}
   */
  public boolean physicalAtomicityProven() {
    return physicalAtomicityProven;
  }

  /**
   * 测试规范化存储当前是否允许未来的保存。
   *
   * @return 仅对已绑定的 NEW 或 ACTIVE 结果为 {@code true}
   */
  public boolean writeAllowed() {
    return writeAllowed;
  }

  /**
   * 测试生产存档写入器是否已连接。
   *
   * @return 仅当游戏存档管线已接线时为 {@code true}
   */
  public boolean writePipelineEnabled() {
    return writePipelineEnabled;
  }

  /**
   * 返回最新的引擎保存回调事件。
   *
   * @return 保存事件
   */
  public PersistenceSaveEventV1 saveEvent() {
    return saveEvent;
  }

  /**
   * 存在时返回保存事件诊断。
   *
   * @return 可选的稳定诊断代码
   */
  public Optional<String> saveEventDiagnosticCode() {
    return Optional.ofNullable(saveEventDiagnosticCode);
  }

  /**
   * 返回携带最新保存回调证据的副本。
   *
   * @param event 最新保存事件
   * @param diagnosticCode 可选的保存事件诊断
   * @return 不可变的状态副本
   * @throws NullPointerException 如果 {@code event} 为 {@code null}
   */
  public PersistenceStatusSummaryV1 withSaveEvent(
      PersistenceSaveEventV1 event, String diagnosticCode) {
    return new PersistenceStatusSummaryV1(
        bound,
        loadStatus,
        generationId,
        rootCommitSequence,
        this.diagnosticCode,
        mapIdentityStable,
        physicalAtomicityProven,
        writeAllowed,
        writePipelineEnabled,
        Objects.requireNonNull(event, "event"),
        diagnosticCode);
  }
}
