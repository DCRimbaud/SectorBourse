// 根提交涵盖的非生成元数据：生产者版本、谱系/分支/开局基准标识、扩展 schema、四类封印与写入日。
// 标识经 requireIdentifier 校验为可见 ASCII；扩展 schema 键排序且必须恰好包含 compatibility、diagnostics、economy_sample
// 三键，版本须为正。
// 无开局基准的旧构造器仅用于保持 schema-1 根可读可升级，新存档必须使用带 openingBasisId 的构造器。
// writtenAtGameDay 非负；compatibility() 返回防御性副本，其余封印按不可变对象直接暴露。

package org.sectorbourse.contracts.persistence;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 由规范根提交标识所涵盖的非生成元数据。
 *
 * <p>扩展 schema 键不可变且已排序。兼容性、风险、经济、诊断、 谱系、分支、生产者版本和写入日均为规范根字段，而非 仅诊断用的别名。
 */
public final class RootMetadata {
  /** 生产者模组版本。 */
  private final String producerModVersion;

  /** 稳定的谱系标识。 */
  private final String lineageId;

  /** 稳定的分支标识。 */
  private final String branchId;

  /** 持久化的开局基准标识，仅在旧版根 schema 1 中缺失。 */
  private final String openingBasisId;

  /** 已排序的扩展 schema 版本。 */
  private final Map<String, Integer> extensionSchema;

  /** 兼容性证据封印。 */
  private final CompatibilitySeal compatibility;

  /** 风险策略封印。 */
  private final RiskPolicy riskPolicy;

  /** 经济样本封印。 */
  private final EconomySampleSeal economySample;

  /** 诊断摘要封印。 */
  private final DiagnosticsSummary diagnosticsSummary;

  /** 写入根时的游戏日。 */
  private final long writtenAtGameDay;

  /**
   * 创建不带开局基准的旧版根元数据。
   *
   * <p>此构造器仅用于让 schema-1 根保持可读且可升级。新的存档 必须使用要求 {@code openingBasisId} 的构造器。
   *
   * @param producerModVersion 可见 ASCII 生产者版本
   * @param lineageId 可见 ASCII 谱系标识
   * @param branchId 可见 ASCII 分支标识
   * @param extensionSchema 扩展 schema 版本
   * @param compatibility 兼容性封印
   * @param riskPolicy 风险策略封印
   * @param economySample 经济样本封印
   * @param diagnosticsSummary 诊断摘要
   * @param writtenAtGameDay 非负写入日
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识、schema 映射或写入日无效
   */
  public RootMetadata(
      String producerModVersion,
      String lineageId,
      String branchId,
      Map<String, Integer> extensionSchema,
      CompatibilitySeal compatibility,
      RiskPolicy riskPolicy,
      EconomySampleSeal economySample,
      DiagnosticsSummary diagnosticsSummary,
      long writtenAtGameDay) {
    this(
        producerModVersion,
        lineageId,
        branchId,
        null,
        extensionSchema,
        compatibility,
        riskPolicy,
        economySample,
        diagnosticsSummary,
        writtenAtGameDay);
  }

  /**
   * 创建带持久化开局基准的已验证当前根元数据。
   *
   * @param producerModVersion 可见 ASCII 生产者版本
   * @param lineageId 可见 ASCII 谱系标识
   * @param branchId 可见 ASCII 分支标识
   * @param openingBasisId 持久化的开局基准标识
   * @param extensionSchema 扩展 schema 版本
   * @param compatibility 兼容性封印
   * @param riskPolicy 风险策略封印
   * @param economySample 经济样本封印
   * @param diagnosticsSummary 诊断摘要
   * @param writtenAtGameDay 非负写入日
   * @throws NullPointerException 如果必需参数为 {@code null}
   * @throws IllegalArgumentException 如果标识、schema 映射或写入日无效
   */
  public RootMetadata(
      String producerModVersion,
      String lineageId,
      String branchId,
      String openingBasisId,
      Map<String, Integer> extensionSchema,
      CompatibilitySeal compatibility,
      RiskPolicy riskPolicy,
      EconomySampleSeal economySample,
      DiagnosticsSummary diagnosticsSummary,
      long writtenAtGameDay) {
    this.producerModVersion =
        PersistenceContractText.requireIdentifier(producerModVersion, "producerModVersion");
    this.lineageId = PersistenceContractText.requireIdentifier(lineageId, "lineageId");
    this.branchId = PersistenceContractText.requireIdentifier(branchId, "branchId");
    this.openingBasisId =
        openingBasisId == null
            ? null
            : PersistenceContractText.requireIdentifier(openingBasisId, "openingBasisId");
    Objects.requireNonNull(extensionSchema, "extensionSchema");
    TreeMap<String, Integer> sorted = new TreeMap<String, Integer>();
    for (Map.Entry<String, Integer> entry : extensionSchema.entrySet()) {
      String key = PersistenceContractText.requireIdentifier(entry.getKey(), "extensionKey");
      Integer version = Objects.requireNonNull(entry.getValue(), "extensionVersion");
      if (version.intValue() < 1) {
        throw new IllegalArgumentException("extension versions must be positive");
      }
      sorted.put(key, version);
    }
    if (!sorted.keySet().equals(expectedExtensionKeys())) {
      throw new IllegalArgumentException(
          "extension schema must contain compatibility, diagnostics, and economy_sample");
    }
    this.extensionSchema = Collections.unmodifiableMap(sorted);
    this.compatibility = Objects.requireNonNull(compatibility, "compatibility");
    this.riskPolicy = Objects.requireNonNull(riskPolicy, "riskPolicy");
    this.economySample = Objects.requireNonNull(economySample, "economySample");
    this.diagnosticsSummary = Objects.requireNonNull(diagnosticsSummary, "diagnosticsSummary");
    if (writtenAtGameDay < 0L) {
      throw new IllegalArgumentException("writtenAtGameDay must be non-negative");
    }
    this.writtenAtGameDay = writtenAtGameDay;
  }

  /**
   * 返回生产者模组版本。
   *
   * @return 可见 ASCII 生产者版本
   */
  public String producerModVersion() {
    return producerModVersion;
  }

  /**
   * 返回稳定的谱系标识。
   *
   * @return 可见 ASCII 谱系 id
   */
  public String lineageId() {
    return lineageId;
  }

  /**
   * 返回稳定的分支标识。
   *
   * @return 可见 ASCII 分支 id
   */
  public String branchId() {
    return branchId;
  }

  /**
   * 返回持久化的开局基准标识（如存在）。
   *
   * @return 可选的开局基准标识
   */
  public java.util.Optional<String> openingBasisId() {
    return java.util.Optional.ofNullable(openingBasisId);
  }

  /**
   * 返回已排序的扩展 schema 版本。
   *
   * @return 不可修改的已排序映射
   */
  public Map<String, Integer> extensionSchema() {
    return extensionSchema;
  }

  /**
   * 返回兼容性证据。
   *
   * @return 兼容性封印
   */
  public CompatibilitySeal compatibility() {
    return new CompatibilitySeal(
        compatibility.extensionVersion(),
        compatibility.decision(),
        compatibility.hostVersion(),
        compatibility.environmentHash(),
        compatibility.modOrderHash(),
        compatibility.settingsHash());
  }

  /**
   * 返回风险策略封印。
   *
   * @return 风险策略
   */
  public RiskPolicy riskPolicy() {
    return riskPolicy;
  }

  /**
   * 返回经济样本封印。
   *
   * @return 经济样本
   */
  public EconomySampleSeal economySample() {
    return economySample;
  }

  /**
   * 返回诊断摘要。
   *
   * @return 诊断摘要
   */
  public DiagnosticsSummary diagnosticsSummary() {
    return diagnosticsSummary;
  }

  /**
   * 返回写入根时的游戏日。
   *
   * @return 非负写入日
   */
  public long writtenAtGameDay() {
    return writtenAtGameDay;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof RootMetadata)) {
      return false;
    }
    RootMetadata that = (RootMetadata) other;
    return writtenAtGameDay == that.writtenAtGameDay
        && producerModVersion.equals(that.producerModVersion)
        && lineageId.equals(that.lineageId)
        && branchId.equals(that.branchId)
        && java.util.Objects.equals(openingBasisId, that.openingBasisId)
        && extensionSchema.equals(that.extensionSchema)
        && compatibility.equals(that.compatibility)
        && riskPolicy.equals(that.riskPolicy)
        && economySample.equals(that.economySample)
        && diagnosticsSummary.equals(that.diagnosticsSummary);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        producerModVersion,
        lineageId,
        branchId,
        openingBasisId,
        extensionSchema,
        compatibility,
        riskPolicy,
        economySample,
        diagnosticsSummary,
        writtenAtGameDay);
  }

  private static java.util.Set<String> expectedExtensionKeys() {
    java.util.Set<String> keys = new java.util.TreeSet<String>();
    keys.add("compatibility");
    keys.add("diagnostics");
    keys.add("economy_sample");
    return keys;
  }
}
