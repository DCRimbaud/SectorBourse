// 一次离线根先最后保存尝试的不可变请求，封装尝试标识、各代次域精确文本与可选恢复源。
// 不变量：强制代次域必须已存在，所有域文本与元数据非空，映射不可修改。
// 失败条件：缺少强制域、尝试标识非可见 ASCII 或必需参数为 null 时构造抛出异常。

package org.sectorbourse.contracts.persistence;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * 一次离线根先最后保存尝试的不可变请求。
 *
 * <p>在适配器分配 generation 之前，强制域必须已存在。历史保持 可选。恢复源 String 对普通保存是可选的；若存在，适配器 必须在根之前暂存它，并包含精确引用。
 */
public final class SaveRequest {
  /** 本次保存尝试的稳定标识。 */
  private final String saveAttemptId;

  /** 候选 generation 域的精确 Java String。 */
  private final Map<GenerationDomain, String> partTexts;

  /** 可选的精确恢复源 String。 */
  private final String recoveryText;

  /** 可选的精确独立保存尝试恢复 sidecar String。 */
  private final String saveAttemptRecoveryText;

  /** 候选的根元数据和扩展封印。 */
  private final RootMetadata metadata;

  /** 显式的普通保存或 Save As 分支切换意图。 */
  private final SaveWriteModeV1 writeMode;

  /**
   * 创建一个经过校验的保存请求。
   *
   * @param saveAttemptId 可见 ASCII 的保存尝试标识
   * @param partTexts 精确的域源 String
   * @param recoveryText 可选的精确恢复源 String
   * @param metadata 根元数据和封印
   * @throws NullPointerException 如果必需参数或部分文本为 {@code null}
   * @throws IllegalArgumentException 如果缺少强制域或尝试 id 无效
   */
  public SaveRequest(
      String saveAttemptId,
      Map<GenerationDomain, String> partTexts,
      String recoveryText,
      RootMetadata metadata) {
    this(saveAttemptId, partTexts, recoveryText, metadata, SaveWriteModeV1.ORDINARY);
  }

  /**
   * 创建一个带显式分支切换模式的经过校验的保存请求。
   *
   * @param saveAttemptId 可见 ASCII 的保存尝试标识
   * @param partTexts 精确的域源 String
   * @param recoveryText 可选的精确恢复源 String
   * @param metadata 根元数据和扩展封印
   * @param writeMode 普通保存或复制式 Save As
   * @throws NullPointerException 如果必需参数或部分文本为 {@code null}
   * @throws IllegalArgumentException 如果缺少强制域或尝试 id 无效
   */
  public SaveRequest(
      String saveAttemptId,
      Map<GenerationDomain, String> partTexts,
      String recoveryText,
      RootMetadata metadata,
      SaveWriteModeV1 writeMode) {
    this(saveAttemptId, partTexts, recoveryText, metadata, writeMode, null);
  }

  /**
   * 创建一个带独立保存尝试恢复证据的经过校验的保存请求。
   *
   * @param saveAttemptId 可见 ASCII 的保存尝试标识
   * @param partTexts 精确的域源 String
   * @param recoveryText 可选的精确恢复源 String
   * @param metadata 根元数据和扩展封印
   * @param writeMode 普通保存或复制式 Save As
   * @param saveAttemptRecoveryText 可选的精确 sidecar 源 String
   * @throws NullPointerException 如果必需参数或部分文本为 {@code null}
   * @throws IllegalArgumentException 如果缺少强制域或尝试 id 无效
   */
  public SaveRequest(
      String saveAttemptId,
      Map<GenerationDomain, String> partTexts,
      String recoveryText,
      RootMetadata metadata,
      SaveWriteModeV1 writeMode,
      String saveAttemptRecoveryText) {
    this.saveAttemptId = PersistenceContractText.requireIdentifier(saveAttemptId, "saveAttemptId");
    Objects.requireNonNull(partTexts, "partTexts");
    EnumMap<GenerationDomain, String> copied =
        new EnumMap<GenerationDomain, String>(GenerationDomain.class);
    for (Map.Entry<GenerationDomain, String> entry : partTexts.entrySet()) {
      GenerationDomain domain = Objects.requireNonNull(entry.getKey(), "domain");
      copied.put(domain, Objects.requireNonNull(entry.getValue(), "part text"));
    }
    for (GenerationDomain domain : GenerationDomain.values()) {
      if (domain.isRequired() && !copied.containsKey(domain)) {
        throw new IllegalArgumentException("required domain is missing: " + domain.keySuffix());
      }
    }
    this.partTexts = Collections.unmodifiableMap(copied);
    this.recoveryText = recoveryText;
    this.saveAttemptRecoveryText = saveAttemptRecoveryText;
    this.metadata = Objects.requireNonNull(metadata, "metadata");
    this.writeMode = Objects.requireNonNull(writeMode, "writeMode");
  }

  /**
   * 返回保存尝试标识。
   *
   * @return 可见 ASCII 的尝试 id
   */
  public String saveAttemptId() {
    return saveAttemptId;
  }

  /**
   * 返回候选 generation 的精确源 String。
   *
   * @return 不可修改的域到文本映射
   */
  public Map<GenerationDomain, String> partTexts() {
    return partTexts;
  }

  /**
   * 返回可选的精确恢复源 String。
   *
   * @return 可选的恢复文本
   */
  public java.util.Optional<String> recoveryText() {
    return java.util.Optional.ofNullable(recoveryText);
  }

  /**
   * 返回可选的精确独立保存尝试恢复 sidecar。
   *
   * @return 可选的 sidecar 源 String
   */
  public java.util.Optional<String> saveAttemptRecoveryText() {
    return java.util.Optional.ofNullable(saveAttemptRecoveryText);
  }

  /**
   * 返回根元数据和扩展封印。
   *
   * @return 不可变的根元数据
   */
  public RootMetadata metadata() {
    return metadata;
  }

  /**
   * 返回显式的普通保存或 Save As 模式。
   *
   * @return 写入模式
   */
  public SaveWriteModeV1 writeMode() {
    return writeMode;
  }
}
