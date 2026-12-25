/*
 * 职责：承载 Rust ABI155 已规范化并计算 keyHash 的默认聚合键 DTO。
 * 边界：聚合范围、派系/行业规范化、稳定性校验与哈希全部由 Rust 单源完成。
 */
package org.sectorbourse.contracts.economy;

import java.util.Objects;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomyAggregationKeyRequestV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractEconomyAggregationKeyV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 稳定默认聚合标识。 */
public final class EconomyAggregationKeyV1 {
  private final EconomyAggregationKindV1 kind;
  private final String factionId;
  private final String normalizedFactionId;
  private final String aggregationIdentity;
  private final String keyHash;

  private EconomyAggregationKeyV1(
      EconomyAggregationKindV1 kind,
      String factionId,
      String normalizedFactionId,
      String aggregationIdentity,
      String keyHash) {
    this.kind = Objects.requireNonNull(kind, "kind");
    this.factionId = Objects.requireNonNull(factionId, "factionId");
    this.normalizedFactionId = Objects.requireNonNull(normalizedFactionId, "normalizedFactionId");
    this.aggregationIdentity = Objects.requireNonNull(aggregationIdentity, "aggregationIdentity");
    this.keyHash = Objects.requireNonNull(keyHash, "keyHash");
  }

  private EconomyAggregationKeyV1(
      SxbCompanyEconomyEquityClosureContractEconomyAggregationKeyV1T source) {
    this(
        EconomyAggregationKindV1.valueOf(source.getKind()),
        source.getFactionId(),
        source.getNormalizedFactionId(),
        source.getAggregationIdentity(),
        source.getKeyHash());
  }

  public static EconomyAggregationKeyV1 forFactionSector(String factionId, String sectorId) {
    return project("FACTION_SECTOR", EconomyAggregationKindV1.FACTION_SECTOR, factionId, sectorId);
  }

  public static EconomyAggregationKeyV1 forUnclassifiedIndustry(
      String factionId, String industryId) {
    return project(
        "UNCLASSIFIED_INDUSTRY",
        EconomyAggregationKindV1.FACTION_UNCLASSIFIED_INDUSTRY,
        factionId,
        industryId);
  }

  /** 原样映射 Rust 已校验的聚合键字段与哈希。 */
  public static EconomyAggregationKeyV1 fromCanonicalFields(
      EconomyAggregationKindV1 kind,
      String factionId,
      String normalizedFactionId,
      String aggregationIdentity,
      String keyHash) {
    return new EconomyAggregationKeyV1(
        kind, factionId, normalizedFactionId, aggregationIdentity, keyHash);
  }

  public EconomyAggregationKindV1 kind() {
    return kind;
  }

  public String factionId() {
    return factionId;
  }

  public String normalizedFactionId() {
    return normalizedFactionId;
  }

  public String aggregationIdentity() {
    return aggregationIdentity;
  }

  public String keyHash() {
    return keyHash;
  }

  static SxbCompanyEconomyEquityClosureContractEconomyAggregationKeyV1T encodeWire(
      EconomyAggregationKeyV1 value) {
    SxbCompanyEconomyEquityClosureContractEconomyAggregationKeyV1T target =
        new SxbCompanyEconomyEquityClosureContractEconomyAggregationKeyV1T();
    target.setKind(value.kind.name());
    target.setFactionId(value.factionId);
    target.setNormalizedFactionId(value.normalizedFactionId);
    target.setAggregationIdentity(value.aggregationIdentity);
    target.setKeyHash(value.keyHash);
    return target;
  }

  static EconomyAggregationKeyV1 fromWire(
      SxbCompanyEconomyEquityClosureContractEconomyAggregationKeyV1T source) {
    return new EconomyAggregationKeyV1(source);
  }

  @Override
  public boolean equals(Object other) {
    return this == other
        || other instanceof EconomyAggregationKeyV1
            && kind == ((EconomyAggregationKeyV1) other).kind
            && normalizedFactionId.equals(((EconomyAggregationKeyV1) other).normalizedFactionId)
            && aggregationIdentity.equals(((EconomyAggregationKeyV1) other).aggregationIdentity);
  }

  @Override
  public int hashCode() {
    return Objects.hash(kind, normalizedFactionId, aggregationIdentity);
  }

  private static EconomyAggregationKeyV1 project(
      String operation,
      EconomyAggregationKindV1 kind,
      String factionId,
      String aggregationIdentity) {
    SxbCompanyEconomyEquityClosureContractEconomyAggregationKeyV1T key =
        new SxbCompanyEconomyEquityClosureContractEconomyAggregationKeyV1T();
    key.setKind(Objects.requireNonNull(kind, "kind").name());
    key.setFactionId(Objects.requireNonNull(factionId, "factionId"));
    key.setAggregationIdentity(Objects.requireNonNull(aggregationIdentity, "aggregationIdentity"));
    SxbCompanyEconomyEquityClosureContractEconomyAggregationKeyRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractEconomyAggregationKeyRequestV1T();
    payload.setOperation(operation);
    payload.setKey(key);
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.request(
            "ECONOMY_AGGREGATION_KEY");
    request.setEconomyAggregationKey(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        org.sectorbourse.contracts.company.CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getAggregationKey() == null) {
      throw new IllegalStateException("economy aggregation key projection is missing");
    }
    return new EconomyAggregationKeyV1(result.getAggregationKey());
  }
}
