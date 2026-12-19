// 投影 NPC 公司保留的不可变来源证据：市场标识、分类哈希、行业种类与运营证据。
// 不变量：marketId 为 1-256 字符非空标识符，classificationHash 为小写 SHA-256，kind 与运营证据非 null。
// 运营证据对象本身不可变，故直接暴露引用；equals/hashCode 覆盖全部四个字段。

package org.sectorbourse.contracts.equity;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.Objects;
import org.sectorbourse.contracts.economy.EconomyIndustryKindV1;
import org.sectorbourse.contracts.economy.EconomyIndustryOperationalEvidenceV1;

/** 由一个投影 NPC 公司保留的不可变来源证据。 */
public final class EconomyCompanyProjectionSourceV1 {
  private final String marketId;
  private final String classificationHash;
  private final EconomyIndustryKindV1 kind;
  private final EconomyIndustryOperationalEvidenceV1 operationalEvidence;

  /**
   * 创建一条投影来源证据记录。
   *
   * @param marketId 来源市场标识
   * @param classificationHash 来源分类哈希
   * @param kind 来源行业种类
   * @param operationalEvidence 来源所有权与生命周期证据
   */
  public EconomyCompanyProjectionSourceV1(
      String marketId,
      String classificationHash,
      EconomyIndustryKindV1 kind,
      EconomyIndustryOperationalEvidenceV1 operationalEvidence) {
    this.marketId = requireText(marketId, "marketId");
    this.classificationHash = requireSha256(classificationHash, "classificationHash");
    this.kind = Objects.requireNonNull(kind, "kind");
    this.operationalEvidence = Objects.requireNonNull(operationalEvidence, "operationalEvidence");
  }

  /**
   * 返回来源市场标识。
   *
   * @return 市场标识
   */
  public String marketId() {
    return marketId;
  }

  /**
   * 返回来源分类哈希。
   *
   * @return 小写 SHA-256 分类哈希
   */
  public String classificationHash() {
    return classificationHash;
  }

  /**
   * 返回来源行业种类。
   *
   * @return 行业种类
   */
  public EconomyIndustryKindV1 kind() {
    return kind;
  }

  /**
   * 返回来源运营证据。
   *
   * @return 运营证据
   */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "EconomyIndustryOperationalEvidenceV1 is immutable.")
  public EconomyIndustryOperationalEvidenceV1 operationalEvidence() {
    return operationalEvidence;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EconomyCompanyProjectionSourceV1)) {
      return false;
    }
    EconomyCompanyProjectionSourceV1 that = (EconomyCompanyProjectionSourceV1) other;
    return marketId.equals(that.marketId)
        && classificationHash.equals(that.classificationHash)
        && kind == that.kind
        && operationalEvidence.equals(that.operationalEvidence);
  }

  @Override
  public int hashCode() {
    return Objects.hash(marketId, classificationHash, kind, operationalEvidence);
  }

  private static String requireText(String value, String field) {
    Objects.requireNonNull(value, field);
    String trimmed = value.trim();
    if (trimmed.isEmpty() || trimmed.length() > 256) {
      throw new IllegalArgumentException(field + " must be a non-empty stable identifier");
    }
    return trimmed;
  }

  private static String requireSha256(String value, String field) {
    Objects.requireNonNull(value, field);
    if (!value.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException(field + " must be a lower-case SHA-256 hash");
    }
    return value;
  }
}
