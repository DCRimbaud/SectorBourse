// 无修复加载选择的不可变结果，携带状态、可选根信封、所选 active/previous manifest 及其精确源文本。
// 保存尝试恢复记录必须伴随精确 sidecar 源字符串，否则构造抛出异常；previous 选择保持只读不重写根指针。
// writeAllowed() 仅在 NEW/ACTIVE 且恢复记录允许写入时为真，用于门控后续普通保存。

package org.sectorbourse.contracts.persistence;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.save.SaveAttemptRecoveryRecordV1;

/**
 * 无修复加载选择的不可变结果。
 *
 * <p>所选 manifest 要么是 active 要么是 previous。previous
 * 选择从不重写根指针，因此保持只读。所选部分的精确源字符串会被复制到一个不可修改的映射中，用于诊断和一次性重建。
 * 根指针，因此保持只读。所选部分的精确源字符串会被复制到一个不可修改的映射中，用于诊断和一次性重建。 不可修改的映射中，用于诊断和一次性重建。
 */
public final class LoadOutcome {
  /** 稳定的加载结果类别。 */
  private final LoadStatus status;

  /** 可选的已解析根信封。 */
  private final RootEnvelope root;

  /** 可选的所选 active 或 previous manifest。 */
  private final GenerationManifest selectedGeneration;

  /** 所选 generation 的精确字符串。 */
  private final Map<GenerationDomain, String> selectedPartTexts;

  /** 可选的精确恢复源字符串。 */
  private final String recoveryText;

  /** 可选的已验证的独立保存尝试恢复记录。 */
  private final SaveAttemptRecoveryRecordV1 saveAttemptRecoveryRecord;

  /** 可选的精确独立保存尝试恢复源字符串。 */
  private final String saveAttemptRecoveryText;

  /** 可选的稳定诊断代码。 */
  private final String diagnosticCode;

  /**
   * 创建一个不可变的加载结果。
   *
   * @param status 稳定的加载类别
   * @param root 可选的已解析根
   * @param selectedGeneration 可选的所选 generation
   * @param selectedPartTexts 所选部分的精确字符串
   * @param recoveryText 可选的精确恢复文本
   * @param diagnosticCode 可选的稳定诊断代码
   * @throws NullPointerException 如果必需参数为 {@code null}
   */
  public LoadOutcome(
      LoadStatus status,
      RootEnvelope root,
      GenerationManifest selectedGeneration,
      Map<GenerationDomain, String> selectedPartTexts,
      String recoveryText,
      String diagnosticCode) {
    this(
        status,
        root,
        selectedGeneration,
        selectedPartTexts,
        recoveryText,
        diagnosticCode,
        null,
        null);
  }

  /**
   * 创建一个带有独立保存尝试恢复证据的不可变加载结果。
   *
   * @param status 稳定的加载类别
   * @param root 可选的已解析根
   * @param selectedGeneration 可选的所选 generation
   * @param selectedPartTexts 所选部分的精确字符串
   * @param recoveryText 可选的精确恢复文本
   * @param diagnosticCode 可选的稳定诊断代码
   * @param saveAttemptRecoveryRecord 可选的已验证的保存尝试记录
   * @param saveAttemptRecoveryText 可选的精确保存尝试 sidecar 字符串
   * @throws IllegalArgumentException 如果已验证的记录没有精确的源字符串
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "SaveAttemptRecoveryRecordV1 is deeply immutable.")
  public LoadOutcome(
      LoadStatus status,
      RootEnvelope root,
      GenerationManifest selectedGeneration,
      Map<GenerationDomain, String> selectedPartTexts,
      String recoveryText,
      String diagnosticCode,
      SaveAttemptRecoveryRecordV1 saveAttemptRecoveryRecord,
      String saveAttemptRecoveryText) {
    this.status = Objects.requireNonNull(status, "status");
    this.root = root;
    this.selectedGeneration = selectedGeneration;
    Objects.requireNonNull(selectedPartTexts, "selectedPartTexts");
    EnumMap<GenerationDomain, String> copied =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    for (Map.Entry<GenerationDomain, String> entry : selectedPartTexts.entrySet()) {
      copied.put(
          Objects.requireNonNull(entry.getKey(), "domain"),
          Objects.requireNonNull(entry.getValue(), "part text"));
    }
    this.selectedPartTexts = Collections.unmodifiableMap(copied);
    this.recoveryText = recoveryText;
    this.diagnosticCode = diagnosticCode;
    this.saveAttemptRecoveryRecord = saveAttemptRecoveryRecord;
    this.saveAttemptRecoveryText = saveAttemptRecoveryText;
    if (saveAttemptRecoveryRecord != null && saveAttemptRecoveryText == null) {
      throw new IllegalArgumentException("validated save-attempt record requires source text");
    }
  }

  /**
   * 返回稳定的加载类别。
   *
   * @return 加载状态
   */
  public LoadStatus status() {
    return status;
  }

  /**
   * 返回可选的已解析根信封。
   *
   * @return 存在且结构可读时的已解析根
   */
  public Optional<RootEnvelope> root() {
    return Optional.ofNullable(root);
  }

  /**
   * 返回可选的所选 active 或 previous generation。
   *
   * @return 所选的不可变 manifest
   */
  public Optional<GenerationManifest> selectedGeneration() {
    return Optional.ofNullable(selectedGeneration);
  }

  /**
   * 返回所选 generation 的精确源字符串。
   *
   * @return 不可修改的领域到文本映射
   */
  public Map<GenerationDomain, String> selectedPartTexts() {
    return selectedPartTexts;
  }

  /**
   * 返回可选的精确恢复源字符串。
   *
   * @return 可选的恢复文本
   */
  public Optional<String> recoveryText() {
    return Optional.ofNullable(recoveryText);
  }

  /**
   * 返回可选的已验证的独立保存尝试恢复记录。
   *
   * @return 可选的恢复记录
   */
  public Optional<SaveAttemptRecoveryRecordV1> saveAttemptRecoveryRecord() {
    return Optional.ofNullable(saveAttemptRecoveryRecord);
  }

  /**
   * 返回可选的精确独立保存尝试恢复源字符串。
   *
   * @return 可选的 sidecar 文本
   */
  public Optional<String> saveAttemptRecoveryText() {
    return Optional.ofNullable(saveAttemptRecoveryText);
  }

  /**
   * 返回可选的稳定诊断代码。
   *
   * @return 可选的诊断代码
   */
  public Optional<String> diagnosticCode() {
    return Optional.ofNullable(diagnosticCode);
  }

  /**
   * 测试未来的普通保存是否可以开始。
   *
   * @return 仅对 NEW 或 ACTIVE 结果返回 {@code true}
   */
  public boolean writeAllowed() {
    if (saveAttemptRecoveryRecord != null && !saveAttemptRecoveryRecord.writesAllowed()) {
      return false;
    }
    return status == LoadStatus.NEW || status == LoadStatus.ACTIVE;
  }
}
