// 不可变排除诊断记录的薄 DTO。
// 字段规范化、哈希计算与来源闭包由 Rust ABI102/155 单源完成；本 DTO 只原样承载权威结果。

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
   * 映射一条由 Rust 计算的排除记录。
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
    this.marketId = Objects.requireNonNull(marketId, "marketId");
    this.industryId = Objects.requireNonNull(industryId, "industryId");
    this.classificationHash = Objects.requireNonNull(classificationHash, "classificationHash");
    this.aggregationKeyHash = Objects.requireNonNull(aggregationKeyHash, "aggregationKeyHash");
    this.exclusionHash = Objects.requireNonNull(exclusionHash, "exclusionHash");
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
}
