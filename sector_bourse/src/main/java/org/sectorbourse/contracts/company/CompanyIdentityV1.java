/*
 * 职责：承载 Rust 已校验的公司身份不可变 DTO，并为旧公共工厂提供 ABI155 薄转发。
 * 边界：Java 只映射生成字段；公司编号派生、规范化、范围与身份闭包全部由 Rust 单源完成。
 */
package org.sectorbourse.contracts.company;

import java.util.Objects;
import java.util.Optional;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyCatalogOriginV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyIdentityRequestV1T;
import sxb.protocol.SxbCompanyEconomyEquityClosureContractCompanyIdentityV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T;
import sxb.protocol.SxbOp155ProjectCompanyEconomyEquityContractsResultV1T;

/** 稳定的 NPC 公司身份。 */
public final class CompanyIdentityV1 {
  private final String companyId;
  private final CompanyAggregationKindV1 aggregationKind;
  private final String factionId;
  private final String normalizedSector;
  private final Optional<String> independentMarketId;
  private final long generation;
  private final String displayNameKey;
  private final Optional<CompanyCatalogOriginV1> catalogOrigin;

  /** 通过 ABI155 校验并派生稳定公司身份。 */
  public CompanyIdentityV1(
      CompanyAggregationKindV1 aggregationKind,
      String factionId,
      String normalizedSector,
      Optional<String> independentMarketId,
      long generation,
      String displayNameKey) {
    this(
        project(
            "CREATE",
            encode(
                "",
                aggregationKind,
                factionId,
                normalizedSector,
                independentMarketId,
                generation,
                0L,
                displayNameKey,
                Optional.<CompanyCatalogOriginV1>empty())));
  }

  private CompanyIdentityV1(SxbCompanyEconomyEquityClosureContractCompanyIdentityV1T source) {
    Objects.requireNonNull(source, "source");
    this.companyId = Objects.requireNonNull(source.getCompanyId(), "companyId");
    this.aggregationKind =
        CompanyAggregationKindV1.valueOf(
            Objects.requireNonNull(source.getAggregationKind(), "aggregationKind"));
    this.factionId = Objects.requireNonNull(source.getFactionId(), "factionId");
    this.normalizedSector =
        Objects.requireNonNull(source.getNormalizedSector(), "normalizedSector");
    this.independentMarketId = Optional.ofNullable(source.getIndependentMarketId());
    this.generation = source.getGeneration();
    this.displayNameKey = Objects.requireNonNull(source.getDisplayNameKey(), "displayNameKey");
    SxbCompanyEconomyEquityClosureContractCompanyCatalogOriginV1T origin =
        source.getCatalogOrigin();
    this.catalogOrigin =
        origin == null
            ? Optional.<CompanyCatalogOriginV1>empty()
            : Optional.of(
                CompanyCatalogOriginV1.fromAuthoritativeFields(
                    origin.getSourceModId(),
                    origin.getFactionId(),
                    origin.getCategoryId(),
                    origin.getProfileId()));
  }

  private CompanyIdentityV1(
      String companyId,
      CompanyAggregationKindV1 aggregationKind,
      String factionId,
      String normalizedSector,
      Optional<String> independentMarketId,
      long generation,
      String displayNameKey,
      Optional<CompanyCatalogOriginV1> catalogOrigin) {
    this.companyId = Objects.requireNonNull(companyId, "companyId");
    this.aggregationKind = Objects.requireNonNull(aggregationKind, "aggregationKind");
    this.factionId = Objects.requireNonNull(factionId, "factionId");
    this.normalizedSector = Objects.requireNonNull(normalizedSector, "normalizedSector");
    this.independentMarketId = Objects.requireNonNull(independentMarketId, "independentMarketId");
    this.generation = generation;
    this.displayNameKey = Objects.requireNonNull(displayNameKey, "displayNameKey");
    this.catalogOrigin = Objects.requireNonNull(catalogOrigin, "catalogOrigin");
  }

  /** 原样映射 Rust 已校验的公司身份字段。 */
  public static CompanyIdentityV1 fromAuthoritativeFields(
      String companyId,
      CompanyAggregationKindV1 aggregationKind,
      String factionId,
      String normalizedSector,
      Optional<String> independentMarketId,
      long generation,
      String displayNameKey,
      Optional<CompanyCatalogOriginV1> catalogOrigin) {
    return new CompanyIdentityV1(
        companyId,
        aggregationKind,
        factionId,
        normalizedSector,
        independentMarketId,
        generation,
        displayNameKey,
        catalogOrigin);
  }

  /** 从正式目录来源创建可移植目录公司身份；派生与校验在 Rust ABI155 内完成。 */
  public static CompanyIdentityV1 fromCatalog(
      CompanyCatalogOriginV1 origin,
      String normalizedSector,
      long generation,
      String displayNameKey) {
    CompanyCatalogOriginV1 required = Objects.requireNonNull(origin, "origin");
    return new CompanyIdentityV1(
        project(
            "FROM_CATALOG",
            encode(
                "",
                CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY,
                required.factionId(),
                normalizedSector,
                Optional.<String>empty(),
                generation,
                0L,
                displayNameKey,
                Optional.of(required))));
  }

  /** 使用已发布的规范字段重建公司身份，不重复派生或校验。 */
  public static CompanyIdentityV1 fromCanonicalFields(
      String companyId,
      CompanyAggregationKindV1 aggregationKind,
      String factionId,
      String normalizedSector,
      Optional<String> independentMarketId,
      long generation,
      String displayNameKey,
      Optional<CompanyCatalogOriginV1> catalogOrigin) {
    return new CompanyIdentityV1(
        companyId,
        aggregationKind,
        factionId,
        normalizedSector,
        independentMarketId,
        generation,
        displayNameKey,
        catalogOrigin);
  }

  public String companyId() {
    return companyId;
  }

  public CompanyAggregationKindV1 aggregationKind() {
    return aggregationKind;
  }

  public String factionId() {
    return factionId;
  }

  public String normalizedSector() {
    return normalizedSector;
  }

  public Optional<String> independentMarketId() {
    return independentMarketId;
  }

  public long generation() {
    return generation;
  }

  public String displayNameKey() {
    return displayNameKey;
  }

  public Optional<CompanyCatalogOriginV1> catalogOrigin() {
    return catalogOrigin;
  }

  /** 返回指定新代际下的同一业务身份；代际范围与闭包由 Rust 校验。 */
  public CompanyIdentityV1 withGeneration(long nextGeneration) {
    return new CompanyIdentityV1(
        project(
            "WITH_GENERATION",
            encode(
                companyId,
                aggregationKind,
                factionId,
                normalizedSector,
                independentMarketId,
                generation,
                nextGeneration,
                displayNameKey,
                catalogOrigin)));
  }

  @Override
  public boolean equals(Object other) {
    if (this == other) {
      return true;
    }
    if (!(other instanceof CompanyIdentityV1)) {
      return false;
    }
    CompanyIdentityV1 that = (CompanyIdentityV1) other;
    return generation == that.generation
        && companyId.equals(that.companyId)
        && aggregationKind == that.aggregationKind
        && factionId.equals(that.factionId)
        && normalizedSector.equals(that.normalizedSector)
        && independentMarketId.equals(that.independentMarketId)
        && displayNameKey.equals(that.displayNameKey)
        && catalogOrigin.equals(that.catalogOrigin);
  }

  @Override
  public int hashCode() {
    return Objects.hash(
        companyId,
        aggregationKind,
        factionId,
        normalizedSector,
        independentMarketId,
        generation,
        displayNameKey,
        catalogOrigin);
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyIdentityV1T encode(
      String companyId,
      CompanyAggregationKindV1 aggregationKind,
      String factionId,
      String normalizedSector,
      Optional<String> independentMarketId,
      long generation,
      long nextGeneration,
      String displayNameKey,
      Optional<CompanyCatalogOriginV1> catalogOrigin) {
    SxbCompanyEconomyEquityClosureContractCompanyIdentityV1T target =
        new SxbCompanyEconomyEquityClosureContractCompanyIdentityV1T();
    target.setCompanyId(Objects.requireNonNull(companyId, "companyId"));
    target.setAggregationKind(Objects.requireNonNull(aggregationKind, "aggregationKind").name());
    target.setFactionId(Objects.requireNonNull(factionId, "factionId"));
    target.setNormalizedSector(Objects.requireNonNull(normalizedSector, "normalizedSector"));
    target.setIndependentMarketId(
        Objects.requireNonNull(independentMarketId, "independentMarketId").orElse(null));
    target.setGeneration(generation);
    target.setNextGeneration(nextGeneration);
    target.setDisplayNameKey(Objects.requireNonNull(displayNameKey, "displayNameKey"));
    Objects.requireNonNull(catalogOrigin, "catalogOrigin")
        .ifPresent(
            origin -> {
              SxbCompanyEconomyEquityClosureContractCompanyCatalogOriginV1T encoded =
                  new SxbCompanyEconomyEquityClosureContractCompanyCatalogOriginV1T();
              encoded.setSourceModId(origin.sourceModId());
              encoded.setFactionId(origin.factionId());
              encoded.setCategoryId(origin.categoryId());
              encoded.setProfileId(origin.profileId());
              target.setCatalogOrigin(encoded);
            });
    return target;
  }

  private static SxbCompanyEconomyEquityClosureContractCompanyIdentityV1T project(
      String operation, SxbCompanyEconomyEquityClosureContractCompanyIdentityV1T identity) {
    SxbCompanyEconomyEquityClosureContractCompanyIdentityRequestV1T payload =
        new SxbCompanyEconomyEquityClosureContractCompanyIdentityRequestV1T();
    payload.setOperation(Objects.requireNonNull(operation, "operation"));
    payload.setIdentity(Objects.requireNonNull(identity, "identity"));
    SxbOp155ProjectCompanyEconomyEquityContractsRequestV1T request =
        CompanyEconomyEquityContractProtocolV1.request("COMPANY_IDENTITY");
    request.setCompanyIdentity(payload);
    SxbOp155ProjectCompanyEconomyEquityContractsResultV1T result =
        CompanyEconomyEquityContractProtocolV1.project(request);
    if (result.getCompanyIdentity() == null) {
      throw new IllegalStateException("company identity projection is missing");
    }
    return result.getCompanyIdentity();
  }
}
