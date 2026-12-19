// 不可变的默认聚合键，仅作标识用途，不创建也不估值公司。
// 输入：聚合范围、稳定派系标识、语义行业或原始行业标识；构造时规范化并预计算小写 SHA-256 键哈希。
// 不变量：相等性只基于 kind、规范化派系标识与聚合标识，原始 factionId 不参与比较；
// 未分类键保留原始行业标识，禁止将不相关未知行业合并为合成行业；
// 失败语义：空标识或非法行业标识在构造时立即抛出，不产生半有效键。

package org.sectorbourse.contracts.economy;

import java.util.Objects;

/** 在不创建或不估值公司的情况下发出的稳定默认聚合标识。 */
public final class EconomyAggregationKeyV1 {
  private final EconomyAggregationKindV1 kind;
  private final String factionId;
  private final String normalizedFactionId;
  private final String aggregationIdentity;
  private final String keyHash;

  /**
   * 创建一个规范聚合键。
   *
   * @param kind 聚合范围
   * @param factionId 原始稳定派系标识符
   * @param aggregationIdentity 规范化语义行业或原始行业标识
   */
  private EconomyAggregationKeyV1(
      EconomyAggregationKindV1 kind, String factionId, String aggregationIdentity) {
    this(kind, factionId, null, aggregationIdentity, null);
  }

  private EconomyAggregationKeyV1(
      EconomyAggregationKindV1 kind,
      String factionId,
      String normalizedFactionId,
      String aggregationIdentity,
      String keyHash) {
    this.kind = Objects.requireNonNull(kind, "kind");
    this.factionId = EconomyContractText.requireIdentifier(factionId, "factionId");
    String derivedFaction = EconomyContractText.normalizeToken(factionId, "factionId");
    this.normalizedFactionId =
        normalizedFactionId == null
            ? derivedFaction
            : EconomyContractText.requireIdentifier(normalizedFactionId, "normalizedFactionId");
    if (!this.normalizedFactionId.equals(derivedFaction)) {
      throw new IllegalArgumentException("normalizedFactionId must match factionId");
    }
    String derivedIdentity =
        EconomyContractText.normalizeToken(aggregationIdentity, "aggregationIdentity");
    this.aggregationIdentity =
        keyHash == null
            ? derivedIdentity
            : EconomyContractText.requireIdentifier(aggregationIdentity, "aggregationIdentity");
    if (!this.aggregationIdentity.equals(derivedIdentity)) {
      throw new IllegalArgumentException("aggregationIdentity must already be normalized");
    }
    if (kind == EconomyAggregationKindV1.FACTION_SECTOR) {
      EconomyContractText.requireStableSectorId(this.aggregationIdentity, "aggregationIdentity");
    }
    this.keyHash =
        keyHash == null
            ? EconomyCanonicalHash.aggregationKey(this)
            : requireSha256(keyHash, "keyHash");
  }

  /**
   * 创建跨市场使用的默认派系与行业聚合键。
   *
   * @param factionId 稳定派系标识符
   * @param sectorId 稳定语义行业标识符
   * @return 规范聚合键
   */
  public static EconomyAggregationKeyV1 forFactionSector(String factionId, String sectorId) {
    return new EconomyAggregationKeyV1(
        EconomyAggregationKindV1.FACTION_SECTOR,
        factionId,
        EconomyContractText.requireStableSectorId(sectorId, "sectorId"));
  }

  /**
   * 创建一个保守的未分类聚合键。
   *
   * <p>该键保留原始行业标识，因此不相关的未知行业不会被 合并为一个合成行业。
   *
   * @param factionId 稳定派系标识符
   * @param industryId 稳定原始行业标识符
   * @return 规范未分类聚合键
   */
  public static EconomyAggregationKeyV1 forUnclassifiedIndustry(
      String factionId, String industryId) {
    return new EconomyAggregationKeyV1(
        EconomyAggregationKindV1.FACTION_UNCLASSIFIED_INDUSTRY, factionId, industryId);
  }

  /**
   * 使用 Rust 产出的聚合键字段重建值对象，不重新计算键哈希。
   *
   * @param kind 聚合范围
   * @param factionId 原始稳定派系标识符
   * @param normalizedFactionId 规范化派系标识符
   * @param aggregationIdentity 规范化聚合身份
   * @param keyHash Rust 产出的规范键哈希
   * @return 通过格式与归一化校验的聚合键
   */
  public static EconomyAggregationKeyV1 fromCanonicalFields(
      EconomyAggregationKindV1 kind,
      String factionId,
      String normalizedFactionId,
      String aggregationIdentity,
      String keyHash) {
    return new EconomyAggregationKeyV1(
        kind,
        factionId,
        Objects.requireNonNull(normalizedFactionId, "normalizedFactionId"),
        Objects.requireNonNull(aggregationIdentity, "aggregationIdentity"),
        Objects.requireNonNull(keyHash, "keyHash"));
  }

  /**
   * 返回聚合范围。
   *
   * @return 聚合范围
   */
  public EconomyAggregationKindV1 kind() {
    return kind;
  }

  /**
   * 返回原始稳定派系标识符。
   *
   * @return 派系标识符
   */
  public String factionId() {
    return factionId;
  }

  /**
   * 返回规范化派系标识符。
   *
   * @return 规范化派系标识符
   */
  public String normalizedFactionId() {
    return normalizedFactionId;
  }

  /**
   * 返回规范化行业或原始行业标识。
   *
   * @return 规范化聚合标识
   */
  public String aggregationIdentity() {
    return aggregationIdentity;
  }

  /**
   * 返回规范的哈希聚合键。
   *
   * @return 小写 SHA-256 聚合键
   */
  public String keyHash() {
    return keyHash;
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof EconomyAggregationKeyV1)) {
      return false;
    }
    EconomyAggregationKeyV1 that = (EconomyAggregationKeyV1) other;
    return kind == that.kind
        && normalizedFactionId.equals(that.normalizedFactionId)
        && aggregationIdentity.equals(that.aggregationIdentity);
  }

  @Override
  public int hashCode() {
    return Objects.hash(kind, normalizedFactionId, aggregationIdentity);
  }

  private static String requireSha256(String value, String field) {
    Objects.requireNonNull(value, field);
    if (!value.matches("[0-9a-f]{64}")) {
      throw new IllegalArgumentException(field + " must be a lower-case SHA-256 hash");
    }
    return value;
  }
}
