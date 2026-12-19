// 不可变排除诊断记录：记录一个分类被排除出默认 NPC 权益的原因与来源定位。
// 不变量：marketId/industryId 为 1-256 字符非空标识符，两个哈希字段必须为小写 SHA-256 十六进制。
// exclusionHash 在构造时由规范序列化计算，用于审计追踪；equals 基于业务字段而非哈希。
// 失败语义：null 参数抛 NullPointerException，格式非法抛 IllegalArgumentException。

package org.sectorbourse.contracts.equity;

import java.util.Objects;

/** 不可变的诊断记录，表示从默认 NPC 权益中排除的一个分类。 */
public final class EconomyCompanyExclusionV1 {
  private final EconomyCompanyExclusionReasonV1 reason;
  private final String marketId;
  private final String industryId;
  private final String classificationHash;
  private final String aggregationKeyHash;
  private final String exclusionHash;

  /**
   * 创建一条显式的排除记录。
   *
   * @param reason 稳定的排除原因
   * @param marketId 来源市场标识
   * @param industryId 来源行业标识
   * @param classificationHash 来源分类哈希
   * @param aggregationKeyHash 来源聚合键哈希
   */
  public EconomyCompanyExclusionV1(
      EconomyCompanyExclusionReasonV1 reason,
      String marketId,
      String industryId,
      String classificationHash,
      String aggregationKeyHash,
      String exclusionHash) {
    this.reason = Objects.requireNonNull(reason, "reason");
    this.marketId = requireText(marketId, "marketId");
    this.industryId = requireText(industryId, "industryId");
    this.classificationHash = requireSha256(classificationHash, "classificationHash");
    this.aggregationKeyHash = requireSha256(aggregationKeyHash, "aggregationKeyHash");
    this.exclusionHash = requireSha256(exclusionHash, "exclusionHash");
  }

  /**
   * 返回稳定的排除原因。
   *
   * @return 排除原因
   */
  public EconomyCompanyExclusionReasonV1 reason() {
    return reason;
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
   * 返回来源行业标识。
   *
   * @return 行业标识
   */
  public String industryId() {
    return industryId;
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
   * 返回来源聚合键哈希。
   *
   * @return 小写 SHA-256 聚合键哈希
   */
  public String aggregationKeyHash() {
    return aggregationKeyHash;
  }

  /**
   * 返回规范化的排除哈希。
   *
   * @return 小写 SHA-256 排除哈希
   */
  public String exclusionHash() {
    return exclusionHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EconomyCompanyExclusionV1)) {
      return false;
    }
    EconomyCompanyExclusionV1 that = (EconomyCompanyExclusionV1) other;
    return reason == that.reason
        && marketId.equals(that.marketId)
        && industryId.equals(that.industryId)
        && classificationHash.equals(that.classificationHash)
        && aggregationKeyHash.equals(that.aggregationKeyHash);
  }

  @Override
  public int hashCode() {
    return Objects.hash(reason, marketId, industryId, classificationHash, aggregationKeyHash);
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
