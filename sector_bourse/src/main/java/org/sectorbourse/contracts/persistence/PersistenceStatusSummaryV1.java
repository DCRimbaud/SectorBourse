/*
 * 职责：为单 key committed runtime 提供 UI 安全的不可变持久化状态摘要。
 * 边界：只携带绑定状态、generation、已提交序列、写入能力和最近保存事件，不读取旧多域正文或恢复载荷。
 * 失败语义：未绑定时必须显式不可用且禁止写入；保存事件诊断码必须为可见 ASCII 标识符。
 */
package org.sectorbourse.contracts.persistence;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/** 单 key committed runtime 的不可变、UI 安全状态摘要。 */
public final class PersistenceStatusSummaryV1 {
  private final boolean bound;
  private final String generationId;
  private final Long committedSequence;
  private final String diagnosticCode;
  private final boolean mapIdentityStable;
  private final boolean writeAllowed;
  private final boolean writePipelineEnabled;
  private final PersistenceSaveEventV1 saveEvent;
  private final String saveEventDiagnosticCode;

  private PersistenceStatusSummaryV1(
      boolean bound,
      String generationId,
      Long committedSequence,
      String diagnosticCode,
      boolean mapIdentityStable,
      boolean writeAllowed,
      boolean writePipelineEnabled,
      PersistenceSaveEventV1 saveEvent,
      String saveEventDiagnosticCode) {
    this.bound = bound;
    this.generationId = generationId;
    this.committedSequence = committedSequence;
    this.diagnosticCode = diagnosticCode;
    this.mapIdentityStable = mapIdentityStable;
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
   * 为失败或尚未绑定的游戏运行时创建未绑定摘要。
   *
   * @param diagnosticCode 稳定的诊断代码
   * @return 不可变的未绑定摘要
   */
  public static PersistenceStatusSummaryV1 unavailable(String diagnosticCode) {
    return new PersistenceStatusSummaryV1(
        false,
        null,
        null,
        Objects.requireNonNull(diagnosticCode, "diagnosticCode"),
        false,
        false,
        false,
        PersistenceSaveEventV1.NOT_OBSERVED,
        null);
  }

  /**
   * 根据当前单 key committed live handle 创建只读状态摘要。
   *
   * @param generationId 当前持久化 generation 标识
   * @param committedSequence 当前 Rust committed observation 序列
   * @param writePipelineEnabled 单 key 保存回调是否已绑定
   * @return 不可变的已绑定摘要
   */
  public static PersistenceStatusSummaryV1 singleKeyBound(
      String generationId, long committedSequence, boolean writePipelineEnabled) {
    return new PersistenceStatusSummaryV1(
        true,
        Objects.requireNonNull(generationId, "generationId"),
        Long.valueOf(committedSequence),
        null,
        true,
        writePipelineEnabled,
        writePipelineEnabled,
        PersistenceSaveEventV1.NOT_OBSERVED,
        null);
  }

  /** 当前单 key 运行时是否已绑定。 */
  public boolean bound() {
    return bound;
  }

  /** 返回稳定的状态代码：已绑定为 ACTIVE，未绑定为 UNAVAILABLE。 */
  public String statusCode() {
    return bound ? "ACTIVE" : "UNAVAILABLE";
  }

  /** 已绑定时返回当前 generation 标识。 */
  public Optional<String> generationId() {
    return Optional.ofNullable(generationId);
  }

  /** 已绑定时返回当前 Rust committed observation 序列。 */
  public OptionalLong committedSequence() {
    return committedSequence == null
        ? OptionalLong.empty()
        : OptionalLong.of(committedSequence.longValue());
  }

  /** 存在时返回绑定或状态诊断码。 */
  public Optional<String> diagnosticCode() {
    return Optional.ofNullable(diagnosticCode);
  }

  /** 本次绑定是否仍指向同一个游戏持久化 map。 */
  public boolean mapIdentityStable() {
    return mapIdentityStable;
  }

  /** 当前是否允许执行保存动作。 */
  public boolean writeAllowed() {
    return writeAllowed;
  }

  /** 生产单 key 写入回调是否已连接。 */
  public boolean writePipelineEnabled() {
    return writePipelineEnabled;
  }

  /** 返回最近一次引擎保存回调状态。 */
  public PersistenceSaveEventV1 saveEvent() {
    return saveEvent;
  }

  /** 存在时返回保存回调诊断码。 */
  public Optional<String> saveEventDiagnosticCode() {
    return Optional.ofNullable(saveEventDiagnosticCode);
  }

  /**
   * 返回携带最新保存回调证据的摘要副本。
   *
   * @param event 最新保存事件
   * @param diagnosticCode 可选的保存事件诊断
   * @return 不可变的状态副本
   */
  public PersistenceStatusSummaryV1 withSaveEvent(
      PersistenceSaveEventV1 event, String diagnosticCode) {
    return new PersistenceStatusSummaryV1(
        bound,
        generationId,
        committedSequence,
        this.diagnosticCode,
        mapIdentityStable,
        writeAllowed,
        writePipelineEnabled,
        Objects.requireNonNull(event, "event"),
        diagnosticCode);
  }
}
